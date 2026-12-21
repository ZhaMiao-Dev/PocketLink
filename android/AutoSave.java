package app.pocketlink;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.ConnectivityManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import javax.net.ssl.HttpsURLConnection;

/**
 * Automatic saving of received items to public storage. All network and disk work runs on one
 * shared single-thread queue ({@link #executor()}); public methods are safe on the main thread.
 */
public final class AutoSave {

    public static final String ACTION_CHANGED = "app.pocketlink.AUTOSAVE_CHANGED";
    public static final String EXTRA_ITEM_ID = "itemId";
    public static final String EXTRA_PROGRESS_ONLY = "progressOnly";
    public static final int REQUEST_PICK_FOLDER = 0x5A17;

    private static final String PREFS = "autosave";
    private static final String K_ENABLED = "enabled";
    private static final String K_TREE = "tree";
    private static final String K_ALLOW_MOBILE = "allowMobile";
    private static final String K_ASKED_PICK = "askedPick";
    private static final String K_TMPS = "tmps";

    private static final long MAX_BYTES = PocketLinkClient.MAX_UPLOAD_BYTES; // 2 GiB
    private static final long LARGE_BYTES = 50L * 1024L * 1024L;
    private static final long MAX_TEXT = PocketLinkClient.MAX_TEXT_BYTES;
    private static final int MAX_ATTEMPTS = 3;
    private static final long RETRY_BASE_MS = 30_000L;

    private static final ExecutorService QUEUE = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "pocketlink-queue");
        t.setDaemon(true);
        return t;
    });
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final AtomicBoolean SCAN_PENDING = new AtomicBoolean(false);
    private static final AtomicBoolean SCAN_FROM_SERVER = new AtomicBoolean(false);
    private static final AtomicBoolean TEMPS_CLEANED = new AtomicBoolean(false);
    private static final AtomicInteger GENERATION = new AtomicInteger(0);
    private static final AtomicReference<AtomicBoolean> CANCEL = new AtomicReference<>(new AtomicBoolean(false));
    private static final AtomicReference<HttpsURLConnection> ACTIVE_CONN = new AtomicReference<>();
    private static final AtomicReference<String> ACTIVE_QUEUE_ID = new AtomicReference<>();
    private static final Map<String, AtomicBoolean> QUEUE_CANCEL_BY_ID = new ConcurrentHashMap<>();
    private static final Map<String, Uri> TEMP_BY_ID = new ConcurrentHashMap<>();
    private static final Map<String, Integer> PROGRESS_PCT = new ConcurrentHashMap<>();
    private static final Set<String> QUEUED = ConcurrentHashMap.newKeySet();
    private static final Set<String> FORCED_BACKFILL = ConcurrentHashMap.newKeySet();
    private static final Set<String> ACTIVE_TMPS = ConcurrentHashMap.newKeySet();
    private static final Map<String, String> STATUS = new ConcurrentHashMap<>();
    private static final Object PREF_LOCK = new Object();
    private static volatile WeakReference<Runnable> settingsRefresher = new WeakReference<>(null);

    /** Lightweight single thread for fast local readability/count checks (never waits on downloads). */
    private static final ExecutorService CHECK_IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "pocketlink-check");
        t.setDaemon(true);
        return t;
    });

    /** User-initiated "save now" work runs on its own thread so a click never waits behind auto-save/backfill. */
    private static final ExecutorService MANUAL = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "pocketlink-savenow");
        t.setDaemon(true);
        return t;
    });
    private static final AtomicReference<HttpsURLConnection> MANUAL_CONN = new AtomicReference<>();
    private static final AtomicReference<String> ACTIVE_MANUAL_ID = new AtomicReference<>();
    private static final Set<AtomicBoolean> MANUAL_CANCELS = ConcurrentHashMap.newKeySet();
    private static final Object SAVE_LOCK = new Object();
    private static final Set<String> SAVING = new HashSet<>();
    private static final Map<String, AtomicBoolean> MANUAL_CANCEL_BY_ID = new HashMap<>();
    private static final Map<String, List<SaveCallback>> WAITERS = new HashMap<>();

    /** Callbacks are always delivered on the main thread. */
    public interface SaveCallback {
        void onProgress(long done, long total);

        void onSaved(Uri uri);

        void onFailed(String message);
    }

    private AutoSave() {
    }

    /** Shared single-thread background queue (may also be used by the lock-screen/background worker). */
    public static ExecutorService executor() {
        return QUEUE;
    }

    // ------------------------------------------------------------------ public API

    /** Schedules a scan of LocalStore's latest cached items. Coalesces frequent calls. */
    public static void enqueue(Context context) {
        enqueueInternal(context, false);
    }

    /** Schedules a scan after a confirmed server sync (safe to establish an empty baseline). */
    public static void enqueueFromServer(Context context) {
        enqueueInternal(context, true);
    }

    private static void enqueueInternal(Context context, boolean fromServer) {
        final Context app = context.getApplicationContext();
        LanNetworkRouter.init(app);
        if (fromServer) {
            SCAN_FROM_SERVER.set(true);
        }
        if (!SCAN_PENDING.compareAndSet(false, true)) {
            return;
        }
        final int gen = GENERATION.get();
        QUEUE.execute(() -> {
            boolean synced = SCAN_FROM_SERVER.getAndSet(false);
            SCAN_PENDING.set(false);
            try {
                scan(app, gen, synced);
            } catch (Throwable ignored) {
                // Never crash the shared queue.
            }
        });
    }

    /**
     * Marks every currently cached item as "history" for the current pairing so it is not
     * downloaded automatically. Called automatically by enqueue the first time a pairing is seen;
     * call explicitly right after a successful pairing + first list fetch for a precise baseline.
     */
    public static void seed(Context context) {
        final Context app = context.getApplicationContext();
        QUEUE.execute(() -> {
            String cert = currentCert(app);
            if (cert != null) {
                seedNow(app, cert, LocalStore.loadItems(app));
                broadcast(app, null);
            }
        });
    }

    /** Clears the index (on unpair), cancels running downloads. Saved files are kept. */
    public static void reset(Context context) {
        final Context app = context.getApplicationContext();
        GENERATION.incrementAndGet();
        AckQueue.reset(app);
        AtomicBoolean old = CANCEL.getAndSet(new AtomicBoolean(false));
        old.set(true);
        for (AtomicBoolean c : QUEUE_CANCEL_BY_ID.values()) c.set(true);
        QUEUE_CANCEL_BY_ID.clear();
        ACTIVE_QUEUE_ID.set(null);
        PROGRESS_PCT.clear();
        HttpsURLConnection conn = ACTIVE_CONN.getAndSet(null);
        if (conn != null) new Thread(() -> PocketLinkClient.disconnectQuietly(conn), "SaveStop").start();
        QUEUED.clear();
        FORCED_BACKFILL.clear();
        STATUS.clear();
        synchronized (SAVE_LOCK) {
            for (AtomicBoolean c : MANUAL_CANCEL_BY_ID.values()) c.set(true);
        }
        for (AtomicBoolean c : MANUAL_CANCELS) c.set(true);
        final HttpsURLConnection mconn = MANUAL_CONN.getAndSet(null);
        if (mconn != null) new Thread(() -> PocketLinkClient.disconnectQuietly(mconn), "SaveStop2").start();
        QUEUE.execute(() -> {
            SharedPreferences p = prefs(app);
            synchronized (PREF_LOCK) {
                SharedPreferences.Editor e = p.edit();
                for (String k : p.getAll().keySet()) {
                    if (k.startsWith("s:") || k.startsWith("f:") || k.startsWith("ft:") || k.startsWith("b:") || k.startsWith("seeded:")) {
                        e.remove(k);
                    }
                }
                e.apply();
            }
            cleanTemps(app);
            broadcast(app, null);
        });
    }

    public static Uri savedUri(Context context, String itemId) {
        return savedUriForCert(context, currentCert(context), itemId);
    }

    static Uri savedUriForCert(Context context, String cert, String itemId) {
        if (context == null || cert == null || itemId == null) {
            return null;
        }
        String s = prefs(context).getString("s:" + cert + ":" + itemId, null);
        return s == null ? null : Uri.parse(s);
    }

    static ChatStore.SavedChecker savedChecker(Context context, final String cert) {
        final Context app = context.getApplicationContext();
        return new ChatStore.SavedChecker() {
            @Override
            public boolean isSaved(String itemId) {
                return savedUriForCert(app, cert, itemId) != null;
            }
        };
    }

    /** True if the item currently has an active or queued download in AutoSave (auto or manual). */
    public static boolean isDownloading(String itemId) {
        if (itemId == null) return false;
        synchronized (SAVE_LOCK) {
            if (SAVING.contains(itemId)) return true;
        }
        return QUEUED.contains(itemId);
    }

    /** Returns download progress 0..100 for an active download, or -1 if unknown/inactive. */
    public static int progressPercent(String itemId) {
        if (itemId == null) return -1;
        Integer v = PROGRESS_PCT.get(itemId);
        return v == null ? -1 : v;
    }

    /**
     * Cancels an in-flight or queued download for a single item, cleans its unfinished temp file,
     * and optionally marks it as baseline so AutoSave does not immediately restart it.
     * Never deletes an already-saved file.
     */
    public static void cancelItem(Context context, final String itemId, final boolean markBaseline) {
        if (context == null || !PairingConfig.isLowerHex(itemId, 32)) {
            return;
        }
        final Context app = context.getApplicationContext();
        QUEUED.remove(itemId);
        FORCED_BACKFILL.remove(itemId);
        AtomicBoolean qCancel = QUEUE_CANCEL_BY_ID.get(itemId);
        if (qCancel != null) {
            qCancel.set(true);
        }
        if (itemId.equals(ACTIVE_QUEUE_ID.get())) {
            final HttpsURLConnection qConn = ACTIVE_CONN.getAndSet(null);
            if (qConn != null) {
                new Thread(() -> PocketLinkClient.disconnectQuietly(qConn), "SaveCancelQ").start();
            }
        }
        AtomicBoolean mCancel;
        boolean disconnectManual;
        synchronized (SAVE_LOCK) {
            mCancel = MANUAL_CANCEL_BY_ID.get(itemId);
            disconnectManual = itemId.equals(ACTIVE_MANUAL_ID.get());
        }
        if (mCancel != null) {
            mCancel.set(true);
        }
        if (disconnectManual) {
            final HttpsURLConnection mConn = MANUAL_CONN.getAndSet(null);
            if (mConn != null) {
                new Thread(() -> PocketLinkClient.disconnectQuietly(mConn), "SaveCancelM").start();
            }
        }
        STATUS.remove(itemId);
        PROGRESS_PCT.remove(itemId);
        if (markBaseline) {
            String cert = currentCert(app);
            if (cert != null && savedUriForCert(app, cert, itemId) == null) {
                prefs(app).edit().putBoolean("b:" + cert + ":" + itemId, true).apply();
            }
        }
        final Uri tmp = TEMP_BY_ID.remove(itemId);
        CHECK_IO.execute(() -> {
            if (tmp != null) {
                AutoSaveWriter.removeIfUnfinished(app, tmp);
                removeTemp(app, tmp);
            }
            File part = new File(LocalStore.getPreviewDir(app), itemId + ".part");
            if (part.isFile()) {
                part.delete();
            }
        });
        broadcast(app, itemId);
    }

    /**
     * Applies desktop-reported revoked IDs: cancels in-flight downloads and cleans temp/preview files
     * for unsaved items. NEVER deletes already-saved (committed) files.
     */
    public static void handleRevokedIds(Context context, String cert, Collection<String> revokedIds) {
        if (context == null || cert == null || revokedIds == null || revokedIds.isEmpty()) {
            return;
        }
        final Context app = context.getApplicationContext();
        final List<String> unsavedRevoked = new ArrayList<>();
        for (String id : revokedIds) {
            if (!PairingConfig.isLowerHex(id, 32)) continue;
            if (savedUriForCert(app, cert, id) != null) {
                // Already saved on disk: leave completely untouched.
                continue;
            }
            unsavedRevoked.add(id);
            cancelItem(app, id, true);
        }
        if (unsavedRevoked.isEmpty()) {
            return;
        }
        CHECK_IO.execute(() -> {
            File previewDir = LocalStore.getPreviewDir(app);
            File textDir = new File(app.getCacheDir(), "text_preview");
            for (String id : unsavedRevoked) {
                if (savedUriForCert(app, cert, id) != null) continue;
                File pf = new File(previewDir, id);
                if (pf.isFile()) pf.delete();
                File pp = new File(previewDir, id + ".part");
                if (pp.isFile()) pp.delete();
                File tf = new File(textDir, id + ".txt");
                if (tf.isFile()) tf.delete();
            }
        });
    }

    public static String status(Context context, String itemId) {
        if (itemId == null) {
            return "";
        }
        if (savedUri(context, itemId) != null) {
            return "已保存";
        }
        String s = STATUS.get(itemId);
        if (s != null) {
            return s;
        }
        String cert = currentCert(context);
        if (cert == null) {
            return "";
        }
        SharedPreferences p = prefs(context);
        if (p.getBoolean("b:" + cert + ":" + itemId, false)) {
            return "未自动保存";
        }
        if (!isEnabled(context)) {
            return "自动保存已关闭";
        }
        if (failCount(p, cert, itemId) >= MAX_ATTEMPTS) {
            return "保存失败";
        }
        return "";
    }

    /** Opens a saved file read-only with a system app. Executables are never opened. */
    public static boolean open(Activity activity, TransferItem item) {
        if (item == null) {
            return false;
        }
        Uri uri = savedUri(activity, item.id);
        if (uri == null) {
            return false;
        }
        return LocalFiles.openExternal(activity, uri, AutoSaveWriter.safeName(item), item.kind, false);
    }

    public static boolean handleResult(Activity activity, int requestCode, int resultCode, Intent data) {
        if (requestCode != REQUEST_PICK_FOLDER) {
            return false;
        }
        if (resultCode == Activity.RESULT_OK && data != null && data.getData() != null) {
            Uri tree = data.getData();
            try {
                activity.getContentResolver().takePersistableUriPermission(tree,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                // Old folder permission is kept so earlier saved files remain openable.
                prefs(activity).edit().putString(K_TREE, tree.toString()).apply();
                Toast.makeText(activity, "之后的新记录将保存到所选文件夹", Toast.LENGTH_SHORT).show();
                retryWaiting(activity, true);
            } catch (SecurityException e) {
                Toast.makeText(activity, "无法获得该文件夹的长期访问权限", Toast.LENGTH_LONG).show();
            }
        }
        refreshSettings();
        broadcast(activity, null);
        return true;
    }

    public static View settingsView(final Activity activity) {
        final UiKit.Palette p = UiKit.palette(activity);
        LinearLayout card = UiComponents.createCard(activity, 16, 15);

        // 1) Home directory highlight card inside AutoSave settings
        final LinearLayout dirBox = new LinearLayout(activity);
        dirBox.setOrientation(LinearLayout.VERTICAL);
        dirBox.setPadding(UiKit.dp(activity, 13), UiKit.dp(activity, 12),
                UiKit.dp(activity, 13), UiKit.dp(activity, 12));

        LinearLayout dirTop = new LinearLayout(activity);
        dirTop.setOrientation(LinearLayout.HORIZONTAL);
        dirTop.setGravity(Gravity.CENTER_VERTICAL);

        final FrameLayout dirIconWrap = new FrameLayout(activity);
        final ImageView dirIcon = new ImageView(activity);
        dirIconWrap.addView(dirIcon, new FrameLayout.LayoutParams(
                UiKit.dp(activity, 19), UiKit.dp(activity, 19), Gravity.CENTER));
        dirTop.addView(dirIconWrap, new LinearLayout.LayoutParams(
                UiKit.dp(activity, 36), UiKit.dp(activity, 36)));

        LinearLayout dirTextCol = new LinearLayout(activity);
        dirTextCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams dtLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        dtLp.leftMargin = UiKit.dp(activity, 10);

        TextView dirLabel = new TextView(activity);
        dirLabel.setText("主文件夹");
        dirLabel.setTextColor(p.textSecondary);
        dirLabel.setTextSize(12);
        dirLabel.setTypeface(UiKit.mediumTypeface());
        dirTextCol.addView(dirLabel);

        final TextView where = new TextView(activity);
        where.setTextColor(p.textPrimary);
        where.setTextSize(14.5f);
        where.setTypeface(null, Typeface.BOLD);
        where.setMaxLines(2);
        where.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        LinearLayout.LayoutParams wLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wLp.topMargin = UiKit.dp(activity, 2);
        dirTextCol.addView(where, wLp);

        dirTop.addView(dirTextCol, dtLp);
        dirBox.addView(dirTop);

        LinearLayout dirBtns = new LinearLayout(activity);
        dirBtns.setOrientation(LinearLayout.HORIZONTAL);
        dirBtns.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams dbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dbLp.topMargin = UiKit.dp(activity, 11);

        TextView pick = UiComponents.createSmallPill(activity, "更改文件夹",
                p.onPrimary, p.primaryButton, Color.TRANSPARENT);
        pick.setPadding(UiKit.dp(activity, 14), UiKit.dp(activity, 7),
                UiKit.dp(activity, 14), UiKit.dp(activity, 7));
        pick.setOnClickListener(v -> pickFolder(activity));
        dirBtns.addView(pick);

        final TextView reset = UiComponents.createSmallPill(activity, "恢复默认",
                p.primary, p.surface, p.primarySoftBorder);
        reset.setPadding(UiKit.dp(activity, 13), UiKit.dp(activity, 7),
                UiKit.dp(activity, 13), UiKit.dp(activity, 7));
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rLp.leftMargin = UiKit.dp(activity, 8);
        reset.setOnClickListener(v -> {
            prefs(activity).edit().remove(K_TREE).apply();
            retryWaiting(activity, true);
            refreshSettings();
            broadcast(activity, null);
        });
        dirBtns.addView(reset, rLp);
        dirBox.addView(dirBtns, dbLp);

        card.addView(dirBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        card.addView(UiComponents.createDivider(activity, 13));

        // 2) Auto-save main switch
        final Switch enabled = new Switch(activity);
        UiKit.styleSwitch(enabled);
        enabled.setChecked(isEnabled(activity));
        enabled.setOnCheckedChangeListener((b, on) -> {
            prefs(activity).edit().putBoolean(K_ENABLED, on).apply();
            if (on) {
                retryWaiting(activity, true);
            }
            broadcast(activity, null);
        });
        card.addView(makeSwitchRow(activity, p, "自动保存新内容",
                "文字、图片和文件自动存入主文件夹", enabled));

        card.addView(UiComponents.createDivider(activity, 12));

        // 3) Mobile network large file switch
        final Switch mobile = new Switch(activity);
        UiKit.styleSwitch(mobile);
        mobile.setChecked(prefs(activity).getBoolean(K_ALLOW_MOBILE, false));
        mobile.setOnCheckedChangeListener((b, on) -> {
            prefs(activity).edit().putBoolean(K_ALLOW_MOBILE, on).apply();
            if (on) {
                retryWaiting(activity, true);
            }
        });
        card.addView(makeSwitchRow(activity, p, "移动网络保存大文件",
                "允许自动保存超过 50 MB 的文件", mobile));

        card.addView(UiComponents.createDivider(activity, 12));

        // 4) Backfill unsaved records row
        LinearLayout bfRow = new LinearLayout(activity);
        bfRow.setOrientation(LinearLayout.HORIZONTAL);
        bfRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout bfTextCol = new LinearLayout(activity);
        bfTextCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams bftLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        bftLp.rightMargin = UiKit.dp(activity, 10);

        TextView bfTitle = new TextView(activity);
        bfTitle.setText("补存历史记录");
        bfTitle.setTextColor(p.textPrimary);
        bfTitle.setTextSize(14.5f);
        bfTitle.setTypeface(null, Typeface.BOLD);
        bfTextCol.addView(bfTitle);

        final TextView bfSub = new TextView(activity);
        bfSub.setTextColor(p.textSecondary);
        bfSub.setTextSize(12);
        LinearLayout.LayoutParams bfsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bfsLp.topMargin = UiKit.dp(activity, 2);
        bfTextCol.addView(bfSub, bfsLp);
        bfRow.addView(bfTextCol, bftLp);

        TextView backfillBtn = UiComponents.createSmallPill(activity, "补存",
                p.primary, p.primarySoft, p.primarySoftBorder);
        backfillBtn.setOnClickListener(v -> {
            if (!homeAvailable(activity)) {
                Toast.makeText(activity, "请先选择主文件夹", Toast.LENGTH_SHORT).show();
                return;
            }
            QUEUE.execute(() -> {
                final int n = saveAllUnsaved(activity);
                MAIN.post(() -> {
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    Toast.makeText(activity,
                            n == 0 ? "没有需要补存的记录" : ("开始补存 " + n + " 条记录"), Toast.LENGTH_SHORT).show();
                    refreshSettings();
                });
            });
        });
        bfRow.addView(backfillBtn);
        card.addView(bfRow);

        final Runnable refresh = () -> {
            Uri tree = treeUri(activity);
            boolean warn = false;
            if (tree != null) {
                where.setText(describeTree(tree));
            } else if (prefs(activity).contains(K_TREE)) {
                where.setText("权限已失效，请重新选择文件夹");
                warn = true;
            } else if (Build.VERSION.SDK_INT >= 29) {
                where.setText("下载 / " + AutoSaveWriter.PUBLIC_SUBDIR + "（默认）");
            } else {
                where.setText("尚未选择，请先指定保存位置");
                warn = true;
            }
            dirBox.setBackground(UiKit.roundedRect(activity,
                    warn ? p.amberSoft : p.primarySoft,
                    warn ? p.amberBorder : p.primarySoftBorder, 13));
            dirIconWrap.setBackground(UiKit.roundedRect(activity,
                    p.surface, Color.TRANSPARENT, 10));
            dirIcon.setImageDrawable(UiKit.makeIcon(activity, UiKit.ICON_FOLDER,
                    warn ? p.amber : p.primary, 19));
            where.setTextColor(warn ? p.amber : p.textPrimary);

            reset.setVisibility(prefs(activity).contains(K_TREE) && Build.VERSION.SDK_INT >= 29
                    ? View.VISIBLE : View.GONE);

            final Context appCtx = activity.getApplicationContext();
            CHECK_IO.execute(() -> {
                final int unsaved = unsavedCount(appCtx);
                MAIN.post(() -> {
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    bfSub.setText(unsaved > 0
                            ? ("当前有 " + unsaved + " 条未保存到主文件夹")
                            : "已缓存的记录均在主文件夹中");
                });
            });
        };
        card.setTag(refresh);
        settingsRefresher = new WeakReference<>(refresh);
        refresh.run();

        if (Build.VERSION.SDK_INT < 29 && treeUri(activity) == null
                && !prefs(activity).getBoolean(K_ASKED_PICK, false)) {
            prefs(activity).edit().putBoolean(K_ASKED_PICK, true).apply();
            MAIN.post(() -> {
                if (activity.isFinishing()) {
                    return;
                }
                new AlertDialog.Builder(activity, UiKit.dialogTheme(activity))
                        .setTitle("选择自动保存位置")
                        .setMessage("本机系统需要你先选择一个文件夹，随传才能自动保存收到的内容。")
                        .setPositiveButton("选择文件夹", (d, w) -> pickFolder(activity))
                        .setNegativeButton("稍后", null)
                        .show();
            });
        }
        return card;
    }

    private static LinearLayout makeSwitchRow(Context ctx, UiKit.Palette p,
                                              String title, String subtitle, Switch sw) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cLp.rightMargin = UiKit.dp(ctx, 10);

        TextView t = new TextView(ctx);
        t.setText(title);
        t.setTextColor(p.textPrimary);
        t.setTextSize(14.5f);
        t.setTypeface(null, Typeface.BOLD);
        col.addView(t);

        TextView s = new TextView(ctx);
        s.setText(subtitle);
        s.setTextColor(p.textSecondary);
        s.setTextSize(12);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sLp.topMargin = UiKit.dp(ctx, 2);
        col.addView(s, sLp);

        row.addView(col, cLp);
        row.addView(sw);
        return row;
    }

    /** Allows FilesTab to open the same system folder picker directly. */
    static void openFolderPicker(Activity a) {
        pickFolder(a);
    }

    /** Refreshes the AutoSave settings panel if currently mounted. */
    static void refreshSettingsView() {
        refreshSettings();
    }

    // ------------------------------------------------------------------ queue work

    private static void scan(Context app, int gen, boolean fromServer) {
        if (gen != GENERATION.get()) {
            return;
        }
        if (TEMPS_CLEANED.compareAndSet(false, true)) {
            cleanTemps(app);
        }
        String cert = currentCert(app);
        if (cert == null) {
            return;
        }
        List<TransferItem> items = LocalStore.loadItems(app);
        SharedPreferences p = prefs(app);
        if (!p.getBoolean("seeded:" + cert, false)) {
            if (fromServer || !items.isEmpty()) {
                seedNow(app, cert, items);
            }
            return;
        }
        if (!isEnabled(app)) {
            return;
        }
        long now = System.currentTimeMillis();
        Set<String> revoked = LocalStore.loadRevokedIds(app, cert);
        for (int i = items.size() - 1; i >= 0; i--) { // oldest first
            final TransferItem it = items.get(i);
            String base = cert + ":" + it.id;
            if (p.contains("s:" + base) || p.getBoolean("b:" + base, false) || revoked.contains(it.id)) {
                continue;
            }
            int fails = failCount(p, cert, it.id);
            if (fails >= MAX_ATTEMPTS) {
                continue;
            }
            if (fails > 0 && now - p.getLong("ft:" + base, 0L) < RETRY_BASE_MS * fails) {
                setStatus(app, it.id, "等待重试");
                continue;
            }
            if (!QUEUED.add(it.id)) {
                continue;
            }
            setStatus(app, it.id, "排队中");
            QUEUE.execute(() -> {
                try {
                    process(app, gen, cert, it, false);
                } catch (Throwable ignored) {
                    // keep queue alive
                } finally {
                    QUEUED.remove(it.id);
                    FORCED_BACKFILL.remove(it.id);
                }
            });
        }
    }

    private static void process(final Context app, final int gen, final String cert,
                                final TransferItem it, final boolean forced) {
        boolean isForced = forced || FORCED_BACKFILL.contains(it.id);
        if (gen != GENERATION.get() || (!isForced && !isEnabled(app)) || !cert.equals(currentCert(app))) {
            STATUS.remove(it.id);
            return;
        }
        SharedPreferences p = prefs(app);
        if (p.contains("s:" + cert + ":" + it.id)) {
            return;
        }
        if (LocalStore.isRevoked(app, cert, it.id)) {
            STATUS.remove(it.id);
            PROGRESS_PCT.remove(it.id);
            return;
        }
        if (it.size > MAX_BYTES) {
            p.edit().putBoolean("b:" + cert + ":" + it.id, true).apply();
            setStatus(app, it.id, "超过 2 GiB，未自动保存");
            return;
        }
        Uri tree = treeUri(app);
        if (tree == null && (p.contains(K_TREE) || Build.VERSION.SDK_INT < 29)) {
            setStatus(app, it.id, "请先选择保存文件夹");
            return;
        }
        if (!isForced && !it.isText() && it.size > LARGE_BYTES && !p.getBoolean(K_ALLOW_MOBILE, false) && isMetered(app)) {
            setStatus(app, it.id, "等待 Wi‑Fi");
            return;
        }
        PairingConfig cfg = LocalStore.loadPairing(app);
        if (cfg == null || !cert.equals(cfg.getCertSha256Hex()) || gen != GENERATION.get()) {
            return;
        }
        if (!QUEUED.contains(it.id) || !claim(it.id)) {
            return; // cancelled while queued, or a user-initiated save of the same item is running
        }
        AtomicBoolean itemCancel = new AtomicBoolean(CANCEL.get().get());
        QUEUE_CANCEL_BY_ID.put(it.id, itemCancel);
        ACTIVE_QUEUE_ID.set(it.id);
        Uri result = null;
        String error = null;
        try {
            if (itemCancel.get() || CANCEL.get().get() || LocalStore.isRevoked(app, cert, it.id)) {
                error = "已取消";
            } else {
                result = saveCore(app, gen, cert, cfg, tree, it, itemCancel, ACTIVE_CONN, new SaveCallback() {
                    @Override
                    public void onProgress(long done, long total) {
                        for (SaveCallback c : waitersSnapshot(it.id)) c.onProgress(done, total);
                    }

                    @Override
                    public void onSaved(Uri uri) {
                    }

                    @Override
                    public void onFailed(String message) {
                    }
                });
            }
        } catch (Exception e) {
            error = e.getMessage() != null && !e.getMessage().isEmpty() ? e.getMessage() : "保存失败";
        } finally {
            ACTIVE_QUEUE_ID.compareAndSet(it.id, null);
            QUEUE_CANCEL_BY_ID.remove(it.id, itemCancel);
            PROGRESS_PCT.remove(it.id);
            release(app, it.id, result, error);
        }
    }

    // ------------------------------------------------------------------ save now (user click)

    /**
     * Ensures the item is saved in the home folder (never shows a "save as" picker), then calls
     * {@code onSaved} on the main thread. Runs immediately on a dedicated thread, independent of
     * the auto-save switch, history baseline, retry limits and the Wi‑Fi wait (the user asked for it).
     */
    public static void saveNow(Context context, final TransferItem item, final SaveCallback cb) {
        final Context app = context.getApplicationContext();
        if (item == null) {
            deliverFail(cb, "无效记录");
            return;
        }
        final Uri existing = savedUri(app, item.id);
        if (existing != null) {
            CHECK_IO.execute(() -> {
                if (isReadable(app, existing)) {
                    MAIN.post(() -> { if (cb != null) cb.onSaved(existing); });
                } else {
                    if (homeAvailable(app)) {
                        forgetItem(app, item.id);
                    }
                    startManual(app, item, cb);
                }
            });
            return;
        }
        startManual(app, item, cb);
    }

    private static void startManual(final Context app, final TransferItem item, final SaveCallback cb) {
        final String cert = currentCert(app);
        final PairingConfig cfg = LocalStore.loadPairing(app);
        if (cert == null || cfg == null) {
            deliverFail(cb, "请先连接电脑");
            return;
        }
        if (LocalStore.isRevoked(app, cert, item.id) && savedUriForCert(app, cert, item.id) == null) {
            deliverFail(cb, "电脑端已撤回此内容");
            return;
        }
        if (item.size > MAX_BYTES) {
            deliverFail(cb, "文件超过 2 GiB，无法保存");
            return;
        }
        final Uri tree = treeUri(app);
        if (tree == null && (prefs(app).contains(K_TREE) || Build.VERSION.SDK_INT < 29)) {
            deliverFail(cb, "请先在设置中选择主文件夹");
            return;
        }
        final AtomicBoolean cancel = new AtomicBoolean(false);
        synchronized (SAVE_LOCK) {
            if (SAVING.contains(item.id)) {
                if (cb != null) {
                    List<SaveCallback> l = WAITERS.get(item.id);
                    if (l == null) {
                        l = new ArrayList<>();
                        WAITERS.put(item.id, l);
                    }
                    l.add(cb);
                }
                return;
            }
            SAVING.add(item.id);
            MANUAL_CANCEL_BY_ID.put(item.id, cancel);
            if (cb != null) {
                List<SaveCallback> l = new ArrayList<>();
                l.add(cb);
                WAITERS.put(item.id, l);
            }
        }
        final int gen = GENERATION.get();
        MANUAL_CANCELS.add(cancel);
        MANUAL.execute(() -> {
            Uri result = null;
            String error = null;
            ACTIVE_MANUAL_ID.set(item.id);
            try {
                if (cancel.get() || gen != GENERATION.get()) {
                    error = "已取消";
                } else {
                    result = saveCore(app, gen, cert, cfg, tree, item, cancel, MANUAL_CONN, new SaveCallback() {
                        @Override
                        public void onProgress(long done, long total) {
                            for (SaveCallback c : waitersSnapshot(item.id)) c.onProgress(done, total);
                        }

                        @Override
                        public void onSaved(Uri uri) {
                        }

                        @Override
                        public void onFailed(String message) {
                        }
                    });
                    if (result == null) error = "已取消";
                }
            } catch (Exception e) {
                error = e.getMessage() != null && !e.getMessage().isEmpty() ? e.getMessage() : "保存失败";
            } finally {
                ACTIVE_MANUAL_ID.compareAndSet(item.id, null);
                MANUAL_CANCELS.remove(cancel);
                release(app, item.id, result, error);
            }
        });
    }

    /** Saves then opens/previews via the given opener (main thread). Shows a small progress dialog. */
    public static void saveNowAndOpen(final Activity activity, final TransferItem item, final Runnable onSaved) {
        if (item == null) return;
        final android.app.ProgressDialog[] dlg = new android.app.ProgressDialog[1];
        final boolean[] dismissed = {false};
        final SaveCallback[] cbRef = new SaveCallback[1];
        final Runnable showDlg = () -> {
            if (dismissed[0] || activity.isFinishing() || activity.isDestroyed()) return;
            android.app.ProgressDialog d = new android.app.ProgressDialog(activity);
            d.setMessage("正在保存到主文件夹…\n" + item.getDisplayName());
            d.setIndeterminate(true);
            d.setCancelable(true);
            d.setCanceledOnTouchOutside(false);
            d.setProgressStyle(android.app.ProgressDialog.STYLE_HORIZONTAL);
            d.setProgressNumberFormat(null);
            d.setMax(100);
            d.setOnCancelListener(dialog -> {
                dismissed[0] = true;
                dlg[0] = null;
                cancelWaiter(item.id, cbRef[0]);
            });
            d.show();
            dlg[0] = d;
        };
        // Only show the dialog if saving takes noticeable time.
        MAIN.postDelayed(showDlg, 350L);
        SaveCallback cb = new SaveCallback() {
            @Override
            public void onProgress(long done, long total) {
                if (dismissed[0]) return;
                android.app.ProgressDialog d = dlg[0];
                if (d != null && total > 0) {
                    d.setIndeterminate(false);
                    d.setProgress((int) Math.min(100L, done * 100L / total));
                }
            }

            @Override
            public void onSaved(Uri uri) {
                finish();
                if (dismissed[0] || activity.isFinishing() || activity.isDestroyed()) return;
                if (onSaved != null) onSaved.run();
                else open(activity, item);
            }

            @Override
            public void onFailed(String message) {
                finish();
                if (dismissed[0] || activity.isFinishing() || activity.isDestroyed()) return;
                Toast.makeText(activity, message, Toast.LENGTH_LONG).show();
            }

            private void finish() {
                MAIN.removeCallbacks(showDlg);
                android.app.ProgressDialog d = dlg[0];
                dlg[0] = null;
                if (d != null) {
                    try { d.dismiss(); } catch (RuntimeException ignored) { }
                }
            }
        };
        cbRef[0] = cb;
        saveNow(activity, item, cb);
    }

    /** Backfills every cached record not yet saved on the background queue (never blocks manual clicks). */
    public static int saveAllUnsaved(Context context) {
        final Context app = context.getApplicationContext();
        final String cert = currentCert(app);
        if (cert == null || !homeAvailable(app)) return 0;
        final int gen = GENERATION.get();
        SharedPreferences p = prefs(app);
        List<TransferItem> items = LocalStore.loadItems(app);
        Set<String> revoked = LocalStore.loadRevokedIds(app, cert);
        int n = 0;
        synchronized (PREF_LOCK) {
            SharedPreferences.Editor e = p.edit();
            for (int i = items.size() - 1; i >= 0; i--) { // oldest first
                final TransferItem it = items.get(i);
                String base = cert + ":" + it.id;
                if (!p.contains("s:" + base) && !revoked.contains(it.id) && it.size <= MAX_BYTES) {
                    e.remove("b:" + base).remove("f:" + base).remove("ft:" + base);
                    FORCED_BACKFILL.add(it.id);
                    if (QUEUED.add(it.id)) {
                        setStatus(app, it.id, "排队中");
                        QUEUE.execute(() -> {
                            try {
                                process(app, gen, cert, it, true);
                            } catch (Throwable ignored) {
                                // keep queue alive
                            } finally {
                                QUEUED.remove(it.id);
                                FORCED_BACKFILL.remove(it.id);
                            }
                        });
                    }
                    n++;
                }
            }
            e.apply();
        }
        return n;
    }

    /** Number of cached records that are not saved in the home folder. */
    public static int unsavedCount(Context context) {
        String cert = currentCert(context);
        if (cert == null) return 0;
        SharedPreferences p = prefs(context);
        Set<String> revoked = LocalStore.loadRevokedIds(context, cert);
        int n = 0;
        for (TransferItem it : LocalStore.loadItems(context)) {
            if (!p.contains("s:" + cert + ":" + it.id) && !revoked.contains(it.id)) n++;
        }
        return n;
    }

    /** Custom SAF home folder with a still-valid persisted permission, or null for default Download/随传. */
    public static Uri homeTree(Context context) {
        return treeUri(context);
    }

    /** True when the home folder is usable (Android 10+ default or a valid picked tree). */
    public static boolean homeAvailable(Context context) {
        return treeUri(context) != null || (!prefs(context).contains(K_TREE) && Build.VERSION.SDK_INT >= 29);
    }

    /** Human readable home folder name. */
    public static String homeLabel(Context context) {
        Uri tree = treeUri(context);
        if (tree != null) return describeTree(tree);
        if (prefs(context).contains(K_TREE)) return "文件夹权限已失效";
        if (Build.VERSION.SDK_INT >= 29) return "下载/" + AutoSaveWriter.PUBLIC_SUBDIR;
        return "未选择";
    }

    /** Removes any index entry pointing at the given file Uri (after delete). */
    public static void forgetUri(Context context, Uri uri) {
        if (uri == null) return;
        String target = uri.toString();
        SharedPreferences p = prefs(context);
        synchronized (PREF_LOCK) {
            SharedPreferences.Editor e = p.edit();
            boolean changed = false;
            for (Map.Entry<String, ?> en : p.getAll().entrySet()) {
                if (en.getKey().startsWith("s:") && target.equals(String.valueOf(en.getValue()))) {
                    e.remove(en.getKey());
                    // Keep it out of automatic re-download.
                    e.putBoolean("b:" + en.getKey().substring(2), true);
                    changed = true;
                }
            }
            if (changed) e.apply();
        }
        broadcast(context.getApplicationContext(), null);
    }

    /** Updates index entries after a rename that changed the Uri (SAF rename can return a new Uri). */
    public static void replaceUri(Context context, Uri oldUri, Uri newUri) {
        if (oldUri == null || newUri == null || oldUri.equals(newUri)) return;
        String target = oldUri.toString();
        SharedPreferences p = prefs(context);
        synchronized (PREF_LOCK) {
            SharedPreferences.Editor e = p.edit();
            for (Map.Entry<String, ?> en : p.getAll().entrySet()) {
                if (en.getKey().startsWith("s:") && target.equals(String.valueOf(en.getValue()))) {
                    e.putString(en.getKey(), newUri.toString());
                }
            }
            e.apply();
        }
        broadcast(context.getApplicationContext(), null);
    }

    /** True if the saved Uri is a manageable local file (MediaStore Download/随传 or writable persisted SAF tree). */
    public static boolean canManageSavedUri(Context context, Uri uri) {
        return checkManagedUri(context, uri, 1);
    }

    /** Strict check for deleting a specific incoming item's saved file (protects shared URIs & external files). */
    public static boolean canDeleteSavedById(Context context, String itemId) {
        if (context == null || !PairingConfig.isLowerHex(itemId, 32)) {
            return false;
        }
        Uri uri = savedUri(context, itemId);
        if (uri == null) {
            return false;
        }
        int refs = countItemsReferencingUri(context, uri);
        return checkManagedUri(context, uri, refs);
    }

    private static boolean checkManagedUri(Context context, Uri uri, int refCount) {
        if (context == null || uri == null) {
            return false;
        }
        String scheme = uri.getScheme();
        String auth = uri.getAuthority();
        String relPath = null;
        if ("content".equals(scheme) && "media".equals(auth)) {
            relPath = queryMediaRelativePath(context, uri);
        }
        boolean isDoc = "content".equals(scheme) && android.provider.DocumentsContract.isDocumentUri(context, uri);
        String docId = null;
        if (isDoc) {
            try {
                docId = android.provider.DocumentsContract.getDocumentId(uri);
            } catch (RuntimeException ignored) {
                docId = null;
            }
        }
        Set<String> trees = new HashSet<>();
        try {
            for (android.content.UriPermission perm : context.getContentResolver().getPersistedUriPermissions()) {
                if (perm.isWritePermission() && perm.getUri() != null) {
                    Uri pu = perm.getUri();
                    String pa = pu.getAuthority();
                    if (pa != null && android.provider.DocumentsContract.isTreeUri(pu)) {
                        try {
                            String td = android.provider.DocumentsContract.getTreeDocumentId(pu);
                            if (td != null && !td.isEmpty()) {
                                trees.add(pa + "|" + td);
                            }
                        } catch (RuntimeException ignored) {
                        }
                    }
                }
            }
        } catch (RuntimeException ignored) {
        }
        return DeleteGuard.isSafeManagedFile(true, false, scheme, auth, relPath, isDoc, docId, trees, refCount);
    }

    private static String queryMediaRelativePath(Context context, Uri uri) {
        if (Build.VERSION.SDK_INT < 29) {
            return null;
        }
        try (android.database.Cursor c = context.getContentResolver().query(
                uri, new String[]{android.provider.MediaStore.MediaColumns.RELATIVE_PATH}, null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) {
                return c.getString(0);
            }
        } catch (RuntimeException ignored) {
        }
        return null;
    }

    /** Counts how many AutoSave index entries (across all certs) point to the exact same URI string. */
    static int countItemsReferencingUri(Context context, Uri uri) {
        if (context == null || uri == null) return 0;
        String target = uri.toString();
        int count = 0;
        SharedPreferences p = prefs(context);
        synchronized (PREF_LOCK) {
            for (Map.Entry<String, ?> en : p.getAll().entrySet()) {
                if (en.getKey().startsWith("s:") && target.equals(String.valueOf(en.getValue()))) {
                    count++;
                }
            }
        }
        return count;
    }

    /**
     * Strictly deletes the saved file of a single incoming item by ID and clears ONLY that item's index
     * on confirmed deletion. Protects external originals, files outside PocketLink's folder, and shared URIs.
     * Call off the main thread.
     */
    public static boolean deleteSavedById(Context context, String itemId) {
        if (context == null || !PairingConfig.isLowerHex(itemId, 32)) return false;
        String cert = currentCert(context);
        if (cert == null) return false;
        Uri u = savedUriForCert(context, cert, itemId);
        if (u == null) return false;
        if (!checkManagedUri(context, u, countItemsReferencingUri(context, u))) {
            return false;
        }
        boolean ok = LocalFiles.delete(context, u);
        if (ok) {
            String key = cert + ":" + itemId;
            SharedPreferences p = prefs(context);
            synchronized (PREF_LOCK) {
                p.edit().remove("s:" + key).putBoolean("b:" + key, true).apply();
            }
            broadcast(context.getApplicationContext(), itemId);
        }
        return ok;
    }

    /** Deletes a saved file of an item and clears its index. Returns true if deleted. Call off the main thread. */
    public static boolean deleteSaved(Context context, TransferItem item) {
        return item != null && deleteSavedById(context, item.id);
    }

    private static void forgetItem(Context app, String id) {
        String cert = currentCert(app);
        if (cert == null) return;
        prefs(app).edit().remove("s:" + cert + ":" + id).apply();
    }

    static boolean isReadable(Context c, Uri u) {
        try (android.os.ParcelFileDescriptor pfd = c.getContentResolver().openFileDescriptor(u, "r")) {
            return pfd != null;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean claim(String id) {
        synchronized (SAVE_LOCK) {
            if (SAVING.contains(id)) return false;
            SAVING.add(id);
            return true;
        }
    }

    private static List<SaveCallback> waitersSnapshot(String id) {
        synchronized (SAVE_LOCK) {
            List<SaveCallback> l = WAITERS.get(id);
            return l == null ? new ArrayList<SaveCallback>() : new ArrayList<>(l);
        }
    }

    private static void cancelWaiter(String itemId, SaveCallback cb) {
        AtomicBoolean cancelToTrip = null;
        boolean disconnectManual = false;
        synchronized (SAVE_LOCK) {
            List<SaveCallback> l = WAITERS.get(itemId);
            if (l != null) {
                l.remove(cb);
                if (l.isEmpty()) {
                    WAITERS.remove(itemId);
                }
            }
            if (l == null || l.isEmpty()) {
                cancelToTrip = MANUAL_CANCEL_BY_ID.get(itemId);
                disconnectManual = itemId.equals(ACTIVE_MANUAL_ID.get());
            }
        }
        if (cancelToTrip != null) {
            cancelToTrip.set(true);
        }
        if (disconnectManual) {
            final HttpsURLConnection conn = MANUAL_CONN.getAndSet(null);
            if (conn != null) {
                new Thread(() -> PocketLinkClient.disconnectQuietly(conn), "SaveCancel").start();
            }
        }
    }

    private static void release(Context app, String id, final Uri result, final String error) {
        final List<SaveCallback> l;
        synchronized (SAVE_LOCK) {
            SAVING.remove(id);
            MANUAL_CANCEL_BY_ID.remove(id);
            l = WAITERS.remove(id);
        }
        if (l == null || l.isEmpty()) return;
        MAIN.post(() -> {
            for (SaveCallback c : l) {
                if (result != null) c.onSaved(result);
                else c.onFailed(error == null ? "保存失败" : error);
            }
        });
    }

    private static void deliverFail(final SaveCallback cb, final String msg) {
        if (cb != null) MAIN.post(() -> cb.onFailed(msg));
    }

    /** Downloads and writes one item, records the index. Returns null when cancelled/unpaired. */
    private static Uri saveCore(final Context app, final int gen, final String cert, PairingConfig cfg, Uri tree,
                                final TransferItem it, final AtomicBoolean cancel,
                                final AtomicReference<HttpsURLConnection> connRef,
                                final SaveCallback progress) throws Exception {
        SharedPreferences p = prefs(app);
        final String name = AutoSaveWriter.safeName(it);
        final String mime = AutoSaveWriter.mimeFor(name, it.kind);
        final Uri[] tmpHolder = new Uri[1];
        if (LocalStore.isRevoked(app, cert, it.id)) {
            STATUS.remove(it.id);
            PROGRESS_PCT.remove(it.id);
            return null;
        }
        setStatus(app, it.id, "保存中");
        PROGRESS_PCT.put(it.id, 0);
        try {
            final PocketLinkClient client = new PocketLinkClient(cfg);
            final long[] lastTick = {0L};
            final long[] writtenBytes = {-1L};
            AutoSaveWriter.Body body;
            if (it.isText()) {
                body = out -> {
                    LimitedOutput lim = new LimitedOutput(out, MAX_TEXT);
                    client.downloadToStream(it.id, lim, it.size, null, cancel, connRef);
                    writtenBytes[0] = lim.written();
                };
            } else {
                body = out -> {
                    LimitedOutput lim = new LimitedOutput(out, MAX_BYTES);
                    client.downloadToStream(it.id, lim, it.size,
                            (done, total) -> {
                                long t = System.currentTimeMillis();
                                if (total > 0 && t - lastTick[0] > 400L) {
                                    lastTick[0] = t;
                                    int pct = (int) Math.min(100L, done * 100L / total);
                                    PROGRESS_PCT.put(it.id, pct);
                                    setStatus(app, it.id, "保存中 " + pct + "%", true);
                                }
                                if (progress != null) {
                                    MAIN.post(() -> progress.onProgress(done, total));
                                }
                            }, cancel, connRef);
                    writtenBytes[0] = lim.written();
                };
            }
            Uri saved = AutoSaveWriter.save(app, tree, name, mime, body, tmp -> {
                tmpHolder[0] = tmp;
                TEMP_BY_ID.put(it.id, tmp);
                addTemp(app, tmp);
            });
            long actualSize = committedSize(app, saved);
            if (writtenBytes[0] != it.size || (actualSize >= 0L && actualSize != it.size)) {
                AutoSaveWriter.deleteQuietly(app, saved);
                throw new IOException("已保存文件长度与清单不一致，请重试");
            }
            if (gen != GENERATION.get()) {
                // Unpaired mid-save: keep the completed file, but do not index or ack it.
                TEMP_BY_ID.remove(it.id);
                removeTemp(app, tmpHolder[0]);
                STATUS.remove(it.id);
                PROGRESS_PCT.remove(it.id);
                return null;
            }
            p.edit().putString("s:" + cert + ":" + it.id, saved.toString())
                    .remove("f:" + cert + ":" + it.id).remove("ft:" + cert + ":" + it.id)
                    .remove("b:" + cert + ":" + it.id).apply();
            TEMP_BY_ID.remove(it.id);
            removeTemp(app, tmpHolder[0]);
            STATUS.remove(it.id);
            PROGRESS_PCT.remove(it.id);
            if (actualSize == it.size) {
                AckQueue.enqueue(app, cfg, it.id, it.size);
            }
            broadcast(app, it.id);
            return saved;
        } catch (Exception e) {
            TEMP_BY_ID.remove(it.id);
            removeTemp(app, tmpHolder[0]);
            PROGRESS_PCT.remove(it.id);
            if (cancel.get() || gen != GENERATION.get() || LocalStore.isRevoked(app, cert, it.id)) {
                STATUS.remove(it.id);
                broadcast(app, it.id);
                return null;
            }
            String base = cert + ":" + it.id;
            int sc = (e instanceof PocketLinkClient.ApiException)
                    ? ((PocketLinkClient.ApiException) e).getStatusCode() : -1;
            if (sc == 409 || sc == 404) {
                p.edit().putInt("f:" + base, MAX_ATTEMPTS).putLong("ft:" + base, System.currentTimeMillis()).apply();
                setStatus(app, it.id, sc == 409 ? "原文件已变更" : "原文件已失效");
            } else {
                int fails = failCount(p, cert, it.id) + 1;
                p.edit().putInt("f:" + base, fails).putLong("ft:" + base, System.currentTimeMillis()).apply();
                setStatus(app, it.id, fails >= MAX_ATTEMPTS ? "保存失败" : "保存失败，稍后重试");
            }
            throw e;
        }
    }

    private static void seedNow(Context app, String cert, List<TransferItem> items) {
        synchronized (PREF_LOCK) {
            SharedPreferences p = prefs(app);
            SharedPreferences.Editor e = p.edit();
            for (TransferItem it : items) {
                if (!p.contains("s:" + cert + ":" + it.id)) {
                    e.putBoolean("b:" + cert + ":" + it.id, true);
                }
            }
            e.putBoolean("seeded:" + cert, true).apply();
        }
    }

    // ------------------------------------------------------------------ helpers

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static boolean isEnabled(Context c) {
        return prefs(c).getBoolean(K_ENABLED, true);
    }

    private static int failCount(SharedPreferences p, String cert, String id) {
        return p.getInt("f:" + cert + ":" + id, 0);
    }

    /** Pairing identity: certificate fingerprint only (never the token). */
    private static String currentCert(Context c) {
        PairingConfig cfg = LocalStore.loadPairing(c);
        if (cfg == null) {
            return null;
        }
        String h = cfg.getCertSha256Hex();
        return h == null || h.isEmpty() ? null : h;
    }

    private static Uri treeUri(Context c) {
        String s = prefs(c).getString(K_TREE, null);
        if (s == null) {
            return null;
        }
        Uri u = Uri.parse(s);
        for (android.content.UriPermission perm : c.getContentResolver().getPersistedUriPermissions()) {
            if (perm.getUri().equals(u) && perm.isWritePermission()) {
                return u;
            }
        }
        return null;
    }

    private static String describeTree(Uri tree) {
        String seg = tree.getLastPathSegment();
        if (seg == null) {
            return "自定义文件夹";
        }
        int colon = seg.indexOf(':');
        String path = colon >= 0 ? seg.substring(colon + 1) : seg;
        return path.isEmpty() ? "存储根目录" : path;
    }

    private static boolean isMetered(Context c) {
        ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
        return cm == null || cm.isActiveNetworkMetered();
    }

    private static void pickFolder(Activity a) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        try {
            a.startActivityForResult(i, REQUEST_PICK_FOLDER);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(a, "系统不支持选择文件夹", Toast.LENGTH_SHORT).show();
        }
    }

    private static void retryWaiting(Context c, final boolean clearFailures) {
        final Context app = c.getApplicationContext();
        STATUS.clear();
        if (clearFailures) {
            QUEUE.execute(() -> {
                String cert = currentCert(app);
                if (cert != null) {
                    SharedPreferences p = prefs(app);
                    synchronized (PREF_LOCK) {
                        SharedPreferences.Editor e = p.edit();
                        String fp = "f:" + cert + ":";
                        String ftp = "ft:" + cert + ":";
                        boolean changed = false;
                        for (String k : p.getAll().keySet()) {
                            if (k.startsWith(fp) || k.startsWith(ftp)) {
                                e.remove(k);
                                changed = true;
                            }
                        }
                        if (changed) e.apply();
                    }
                }
                enqueue(app);
            });
        } else {
            enqueue(app);
        }
    }

    private static void setStatus(Context app, String id, String text) {
        setStatus(app, id, text, false);
    }

    private static void setStatus(Context app, String id, String text, boolean progressOnly) {
        String old = STATUS.put(id, text);
        if (!text.equals(old)) {
            broadcast(app, id, progressOnly);
        }
    }

    private static void broadcast(Context c, String itemId) {
        broadcast(c, itemId, false);
    }

    private static void broadcast(Context c, String itemId, boolean progressOnly) {
        Intent i = new Intent(ACTION_CHANGED).setPackage(c.getPackageName());
        if (itemId != null) {
            i.putExtra(EXTRA_ITEM_ID, itemId);
        }
        if (progressOnly) {
            i.putExtra(EXTRA_PROGRESS_ONLY, true);
        }
        c.sendBroadcast(i);
    }

    private static void refreshSettings() {
        final Runnable r = settingsRefresher.get();
        if (r != null) {
            MAIN.post(r);
        }
    }

    private static void addTemp(Context c, Uri u) {
        String sUri = u.toString();
        ACTIVE_TMPS.add(sUri);
        synchronized (PREF_LOCK) {
            Set<String> s = new HashSet<>(prefs(c).getStringSet(K_TMPS, new HashSet<String>()));
            s.add(sUri);
            prefs(c).edit().putStringSet(K_TMPS, s).commit();
        }
    }

    private static void removeTemp(Context c, Uri u) {
        if (u == null) {
            return;
        }
        String sUri = u.toString();
        ACTIVE_TMPS.remove(sUri);
        synchronized (PREF_LOCK) {
            Set<String> s = new HashSet<>(prefs(c).getStringSet(K_TMPS, new HashSet<String>()));
            if (s.remove(sUri)) {
                prefs(c).edit().putStringSet(K_TMPS, s).apply();
            }
        }
    }

    /** Deletes leftovers of interrupted saves (pending MediaStore rows / *.pltmp documents). */
    private static void cleanTemps(Context c) {
        List<String> toClean = new ArrayList<>();
        synchronized (PREF_LOCK) {
            Set<String> stored = prefs(c).getStringSet(K_TMPS, new HashSet<String>());
            Set<String> keep = new HashSet<>();
            for (String s : stored) {
                if (ACTIVE_TMPS.contains(s)) {
                    keep.add(s);
                } else {
                    toClean.add(s);
                }
            }
            if (keep.isEmpty()) {
                prefs(c).edit().remove(K_TMPS).apply();
            } else {
                prefs(c).edit().putStringSet(K_TMPS, keep).apply();
            }
        }
        for (String s : toClean) {
            AutoSaveWriter.removeIfUnfinished(c, Uri.parse(s));
        }
    }

    /** Returns the actual committed byte length of a public Uri, or -1 if unavailable. */
    static long committedSize(Context ctx, Uri uri) {
        if (ctx == null || uri == null) {
            return -1L;
        }
        try (android.os.ParcelFileDescriptor pfd = ctx.getContentResolver().openFileDescriptor(uri, "r")) {
            if (pfd != null) {
                long sz = pfd.getStatSize();
                if (sz >= 0L) {
                    return sz;
                }
            }
        } catch (Exception ignored) {
        }
        try (android.database.Cursor c = ctx.getContentResolver().query(
                uri, new String[]{android.provider.OpenableColumns.SIZE}, null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) {
                long sz = c.getLong(0);
                if (sz >= 0L) {
                    return sz;
                }
            }
        } catch (Exception ignored) {
        }
        return -1L;
    }

    /** Enforces the 2 GiB cap even if the peer sends more than announced. */
    private static final class LimitedOutput extends OutputStream {
        private final OutputStream out;
        private final long max;
        private long n;

        LimitedOutput(OutputStream out, long max) {
            this.out = out;
            this.max = max;
        }

        long written() {
            return n;
        }

        @Override
        public void write(int b) throws IOException {
            check(1);
            out.write(b);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            check(len);
            out.write(b, off, len);
        }

        @Override
        public void flush() throws IOException {
            out.flush();
        }

        private void check(int len) throws IOException {
            n += len;
            if (n > max) {
                throw new IOException("超过大小上限");
            }
        }
    }
}
