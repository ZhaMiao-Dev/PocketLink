package app.pocketlink;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.IBinder;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import javax.net.ssl.HttpsURLConnection;

/**
 * User-initiated specialUse foreground service for lock-screen receiving.
 * Performs long-polling against GET /v1/wait with exponential backoff, network recovery,
 * clean stop, and privacy-safe notifications (never leaks filenames, text, or tokens).
 */
public final class WatchService extends Service {

    public static final String ACTION_START = "app.pocketlink.action.WATCH_START";
    public static final String ACTION_STOP = "app.pocketlink.action.WATCH_STOP";
    public static final String BROADCAST_ITEMS_UPDATED = "app.pocketlink.broadcast.ITEMS_UPDATED";
    public static final String BROADCAST_STATE_CHANGED = "app.pocketlink.broadcast.WATCH_STATE";
    public static final String EXTRA_REVOKED_IDS = "revokedIds";

    private static final String CHANNEL_STATUS = "pocketlink_watch_status";
    private static final String CHANNEL_ALERT = "pocketlink_new_content";
    private static final int NOTIF_ID_STATUS = 101;
    private static final int NOTIF_ID_ALERT = 102;

    private static final long[] BACKOFF_MS = new long[]{2_000L, 4_000L, 8_000L, 15_000L, 30_000L, 60_000L};

    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);
    private static final AtomicReference<String> KNOWN_LATEST_ID = new AtomicReference<>("");
    private static volatile String lastStatusText = "未开启";

    private final Object sleepLock = new Object();
    private final AtomicReference<HttpsURLConnection> activeConnRef = new AtomicReference<>(null);
    private final AtomicReference<AtomicBoolean> workerStopRef = new AtomicReference<>(new AtomicBoolean(true));
    private final AtomicBoolean forceQueueCheck = new AtomicBoolean(false);
    private final Random random = new Random();

    private Thread workerThread;
    private volatile boolean networkWoke = false;
    private LanRoutePolicy.Debouncer reconnectDebouncer;
    private LanNetworkRouter.NetworkChangeListener networkListener;
    private Icon cachedSmallIcon;

    public static boolean isRunning() {
        return RUNNING.get();
    }

    public static String getLastStatusText() {
        return lastStatusText;
    }

    public static void updateKnownLatestId(String id) {
        if (id != null && (id.isEmpty() || PairingConfig.isLowerHex(id, 32))) {
            KNOWN_LATEST_ID.set(id);
        }
    }

    public static void startWatch(Context context) {
        Intent intent = new Intent(context, WatchService.class);
        intent.setAction(ACTION_START);
        context.startForegroundService(intent);
    }

    public static void stopWatch(Context context) {
        context.stopService(new Intent(context, WatchService.class));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        LanNetworkRouter.init(this);
        ensureNotificationChannels();
        Bitmap iconBmp = UiKit.createNotificationIconBitmap(this);
        cachedSmallIcon = Icon.createWithBitmap(iconBmp);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = (intent != null) ? intent.getAction() : ACTION_START;

        if (ACTION_STOP.equals(action)) {
            shutdownNow();
            return START_NOT_STICKY;
        }

        // Always enter foreground immediately on START to satisfy Android FGS startup requirements.
        enterForeground("正在等待电脑端新内容");

        PairingConfig config = LocalStore.loadPairing(this);
        if (config == null) {
            shutdownNow();
            return START_NOT_STICKY;
        }

        if (RUNNING.compareAndSet(false, true)) {
            registerNetworkWatcher();
            startPollLoop();
            broadcastState();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        cleanupInternal();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void enterForeground(String statusText) {
        lastStatusText = statusText;
        Notification notif = buildStatusNotification(statusText);
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID_STATUS, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIF_ID_STATUS, notif);
        }
    }

    private void updateStatusNotification(String statusText) {
        if (workerStopRef.get().get() || !RUNNING.get()) {
            return;
        }
        if (statusText.equals(lastStatusText)) {
            return;
        }
        lastStatusText = statusText;
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.notify(NOTIF_ID_STATUS, buildStatusNotification(statusText));
        }
        broadcastState();
    }

    private void shutdownNow() {
        cleanupInternal();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private void cleanupInternal() {
        workerStopRef.getAndSet(new AtomicBoolean(true)).set(true);
        boolean wasRunning = RUNNING.getAndSet(false);
        lastStatusText = "已停止";

        unregisterNetworkWatcher();
        final HttpsURLConnection conn = activeConnRef.getAndSet(null);
        if (conn != null) {
            LanNetworkRouter.disconnectAsync(conn);
        }

        synchronized (sleepLock) {
            sleepLock.notifyAll();
        }
        Thread t = workerThread;
        workerThread = null;
        if (t != null) {
            t.interrupt();
        }

        if (wasRunning) {
            broadcastState();
        }
    }

    private void startPollLoop() {
        final AtomicBoolean myStop = new AtomicBoolean(false);
        workerStopRef.set(myStop);
        workerThread = new Thread(new Runnable() {
            @Override
            public void run() {
                runLongPollLoop(myStop);
            }
        }, "PocketLinkWatch");
        workerThread.start();
    }

    private void runLongPollLoop(AtomicBoolean myStop) {
        List<TransferItem> cached = LocalStore.loadItems(this);
        // Empty is a valid baseline. The first item can arrive during the first long poll.
        String lastSeenId = cached.isEmpty() ? "" : cached.get(0).id;
        String lastFp = TransferItem.listFingerprint(cached);
        Set<String> seenIds = new HashSet<>();
        for (TransferItem it : cached) {
            seenIds.add(it.id);
        }
        KNOWN_LATEST_ID.set(lastSeenId);

        int backoffIdx = 0;
        long lastQueueCheck = 0;

        while (!myStop.get() && RUNNING.get()) {
            PairingConfig config = LocalStore.loadPairing(this);
            if (config == null) {
                shutdownNow();
                return;
            }
            String cert = config.getCertSha256Hex();

            synchronized (sleepLock) {
                networkWoke = false;
            }
            if (!isNetworkConnected(config.getIp())) {
                updateStatusNotification("网络已断开，等待网络恢复");
                long delay = BACKOFF_MS[Math.min(backoffIdx, BACKOFF_MS.length - 1)];
                boolean woke = waitWithBackoff(delay, myStop);
                backoffIdx = woke ? 0 : Math.min(backoffIdx + 1, BACKOFF_MS.length - 1);
                continue;
            }

            // Sync with any newer top ID fetched by MainActivity in the foreground.
            String externallyKnown = KNOWN_LATEST_ID.get();
            if (externallyKnown != null && !externallyKnown.isEmpty()) {
                lastSeenId = externallyKnown;
            }

            try {
                PocketLinkClient client = new PocketLinkClient(config);
                updateStatusNotification("正在等待电脑端新内容");

                TransferItem.ListResult resp = client.waitUpdatesWithRevoked(lastSeenId, myStop, activeConnRef);
                if (myStop.get()) {
                    break;
                }

                PairingConfig currentCfg = LocalStore.loadPairing(this);
                if (currentCfg == null || !cert.equals(currentCfg.getCertSha256Hex())
                        || !config.getTokenHex().equals(currentCfg.getTokenHex())) {
                    continue;
                }

                List<String> newlyRevoked = LocalStore.recordRevokedIds(this, cert, resp.revoked);
                if (!resp.revoked.isEmpty()) {
                    AutoSave.handleRevokedIds(this, cert, resp.revoked);
                }
                Set<String> allRevoked = LocalStore.loadRevokedIds(this, cert);

                List<TransferItem> items = resp.items;
                String newTopId = items.isEmpty() ? "" : items.get(0).id;
                String nextFp = TransferItem.listFingerprint(items);
                boolean changed = !nextFp.equals(lastFp) || !newlyRevoked.isEmpty();

                if (changed) {
                    if (!LocalStore.saveIfBound(this, config, items)) {
                        if (LocalStore.loadPairing(this) != null) {
                            updateStatusNotification("本地缓存保存失败，稍后重试");
                            long delay = BACKOFF_MS[Math.min(backoffIdx, BACKOFF_MS.length - 1)];
                            boolean woke = waitWithBackoff(delay, myStop);
                            backoffIdx = woke ? 0 : Math.min(backoffIdx + 1, BACKOFF_MS.length - 1);
                        }
                        continue;
                    }
                    ChatStore.mergeIncoming(this, cert, items, allRevoked, AutoSave.savedChecker(this, cert), true);
                    backoffIdx = 0;
                    String currentKnown = KNOWN_LATEST_ID.getAndSet(newTopId);
                    lastSeenId = newTopId;
                    lastFp = nextFp;
                    AutoSave.enqueueFromServer(this);
                    AckQueue.flush(this, false);
                    lastQueueCheck = android.os.SystemClock.elapsedRealtime();
                    forceQueueCheck.set(false);

                    boolean genuinelyNewTop = !newTopId.isEmpty()
                            && !newTopId.equals(currentKnown)
                            && !seenIds.contains(newTopId)
                            && !allRevoked.contains(newTopId)
                            && !LocalStore.loadHiddenIds(this, cert).contains(newTopId);
                    for (TransferItem it : items) {
                        seenIds.add(it.id);
                    }
                    if (genuinelyNewTop) {
                        postPrivacySafeNewContentAlert();
                    }
                    broadcastItemsUpdated(newlyRevoked);
                } else {
                    backoffIdx = 0;
                    if (lastQueueCheck == 0 || forceQueueCheck.getAndSet(false)
                            || android.os.SystemClock.elapsedRealtime() - lastQueueCheck > 60000) {
                        // Retry deferred downloads when connectivity returns, even if the list hasn't changed.
                        AutoSave.enqueueFromServer(this);
                        AckQueue.flush(this, false);
                        lastQueueCheck = android.os.SystemClock.elapsedRealtime();
                    }
                }
            } catch (PocketLinkClient.ApiException e) {
                if (myStop.get()) {
                    break;
                }
                if (e.isAuthError() || e.isCertError()) {
                    updateStatusNotification("安全校验失败，请打开随传重新配对");
                    if (waitWithBackoff(60_000L, myStop)) {
                        backoffIdx = 0;
                    }
                } else {
                    updateStatusNotification("连接中断，正在自动重连");
                    long delay = BACKOFF_MS[Math.min(backoffIdx, BACKOFF_MS.length - 1)];
                    boolean woke = waitWithBackoff(delay, myStop);
                    backoffIdx = woke ? 0 : Math.min(backoffIdx + 1, BACKOFF_MS.length - 1);
                }
            } catch (Exception e) {
                if (myStop.get()) {
                    break;
                }
                updateStatusNotification("连接异常，正在自动重试");
                long delay = BACKOFF_MS[Math.min(backoffIdx, BACKOFF_MS.length - 1)];
                boolean woke = waitWithBackoff(delay, myStop);
                backoffIdx = woke ? 0 : Math.min(backoffIdx + 1, BACKOFF_MS.length - 1);
            }
        }
    }

    private boolean waitWithBackoff(long baseDelayMs, AtomicBoolean myStop) {
        long jitter = random.nextInt(800);
        long end = android.os.SystemClock.elapsedRealtime() + baseDelayMs + jitter;
        synchronized (sleepLock) {
            while (!myStop.get() && !networkWoke) {
                long rem = end - android.os.SystemClock.elapsedRealtime();
                if (rem <= 0L) {
                    return false;
                }
                try {
                    sleepLock.wait(rem);
                } catch (InterruptedException e) {
                    return false;
                }
            }
            boolean woke = networkWoke;
            networkWoke = false;
            return woke;
        }
    }

    private boolean isNetworkConnected(String targetIp) {
        LanNetworkRouter router = LanNetworkRouter.get(this);
        return router == null || router.hasAnyUsableNetwork(targetIp);
    }

    private void registerNetworkWatcher() {
        unregisterNetworkWatcher();
        final LanNetworkRouter router = LanNetworkRouter.get(this);
        if (router == null) {
            return;
        }
        final LanRoutePolicy.Debouncer debouncer = new LanRoutePolicy.Debouncer(
                LanRoutePolicy.DEFAULT_DEBOUNCE_MS,
                LanNetworkRouter.debounceScheduler(),
                new Runnable() {
                    @Override
                    public void run() {
                        handleDebouncedNetworkSwitch();
                    }
                }
        );
        LanNetworkRouter.NetworkChangeListener listener = new LanNetworkRouter.NetworkChangeListener() {
            @Override
            public void onNetworkTopologyChanged(boolean hasAnyUsableNetwork) {
                if (!workerStopRef.get().get() && RUNNING.get()) {
                    debouncer.trigger();
                }
            }
        };
        reconnectDebouncer = debouncer;
        networkListener = listener;
        router.addListener(listener);
    }

    private void handleDebouncedNetworkSwitch() {
        if (workerStopRef.get().get() || !RUNNING.get()) {
            return;
        }
        PairingConfig cfg = LocalStore.loadPairing(WatchService.this);
        String targetIp = cfg != null ? cfg.getIp() : null;
        boolean connected = isNetworkConnected(targetIp);
        synchronized (sleepLock) {
            networkWoke = true;
            sleepLock.notifyAll();
        }
        HttpsURLConnection conn = activeConnRef.getAndSet(null);
        if (conn != null) {
            LanNetworkRouter.disconnectAsync(conn);
        }
        if (connected) {
            forceQueueCheck.set(true);
            if (cfg != null) {
                AckQueue.flush(WatchService.this, true);
                AutoSave.enqueue(WatchService.this);
            }
        } else {
            updateStatusNotification("网络已断开，等待网络恢复");
        }
    }

    private void unregisterNetworkWatcher() {
        LanNetworkRouter.NetworkChangeListener listener = networkListener;
        networkListener = null;
        LanRoutePolicy.Debouncer debouncer = reconnectDebouncer;
        reconnectDebouncer = null;
        if (listener != null) {
            LanNetworkRouter router = LanNetworkRouter.get(this);
            if (router != null) {
                router.removeListener(listener);
            }
        }
        if (debouncer != null) {
            debouncer.close();
        }
    }

    private void ensureNotificationChannels() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        NotificationChannel statusCh = new NotificationChannel(
                CHANNEL_STATUS, "锁屏接收状态", NotificationManager.IMPORTANCE_LOW);
        statusCh.setDescription("显示随传后台锁屏接收运行状态");
        statusCh.setShowBadge(false);
        nm.createNotificationChannel(statusCh);

        NotificationChannel alertCh = new NotificationChannel(
                CHANNEL_ALERT, "新内容提醒", NotificationManager.IMPORTANCE_HIGH);
        alertCh.setDescription("电脑端发来新内容时提醒（不包含文件名或文本内容）");
        alertCh.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        nm.createNotificationChannel(alertCh);
    }

    private Notification buildStatusNotification(String statusText) {
        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent openPi = PendingIntent.getActivity(
                this, 1, openIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Intent stopIntent = new Intent(this, WatchService.class);
        stopIntent.setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(
                this, 2, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Action stopAction = new Notification.Action.Builder(
                cachedSmallIcon, "停止", stopPi).build();

        return new Notification.Builder(this, CHANNEL_STATUS)
                .setSmallIcon(cachedSmallIcon)
                .setContentTitle("随传 · 锁屏接收已开启")
                .setContentText(statusText)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openPi)
                .addAction(stopAction)
                .setColor(UiKit.COLOR_PRIMARY)
                .build();
    }

    /**
     * Privacy-safe alert: strictly notifies that new content arrived without any filename or text.
     */
    private void postPrivacySafeNewContentAlert() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent openPi = PendingIntent.getActivity(
                this, 3, openIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification notif = new Notification.Builder(this, CHANNEL_ALERT)
                .setSmallIcon(cachedSmallIcon)
                .setContentTitle("随传")
                .setContentText("收到新的传输内容，点击查看")
                .setAutoCancel(true)
                .setContentIntent(openPi)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setColor(UiKit.COLOR_PRIMARY)
                .build();

        nm.notify(NOTIF_ID_ALERT, notif);
    }

    private void broadcastItemsUpdated(List<String> newlyRevoked) {
        Intent intent = new Intent(BROADCAST_ITEMS_UPDATED);
        intent.setPackage(getPackageName());
        if (newlyRevoked != null && !newlyRevoked.isEmpty()) {
            intent.putStringArrayListExtra(EXTRA_REVOKED_IDS, new ArrayList<>(newlyRevoked));
        }
        sendBroadcast(intent);
    }

    private void broadcastState() {
        Intent intent = new Intent(BROADCAST_STATE_CHANGED);
        intent.setPackage(getPackageName());
        sendBroadcast(intent);
    }
}
