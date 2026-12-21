package app.pocketlink;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.res.AssetFileDescriptor;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import javax.net.ssl.HttpsURLConnection;

/**
 * Main screen of PocketLink (随传) 0.6.0.
 * 3-tab layout (随传 bidirectional chat stream with bottom composer / 文件 home folder / 设置),
 * desktop-aligned teal & ink palette, system light/dark mode, and AutoSave integration.
 */
public final class MainActivity extends Activity {

    private static final int REQ_SCAN_QR = 2001;
    private static final int REQ_PICK_IMAGES = 2002;
    private static final int REQ_PICK_FILES = 2003;
    private static final int REQ_SAVE_DOCUMENT = 2004;
    private static final int REQ_POST_NOTIFICATIONS = 2005;

    private static final String ACTION_AUTOSAVE_CHANGED = "app.pocketlink.AUTOSAVE_CHANGED";

    private static final String STATE_TAB = "pl_tab";
    private static final String STATE_FILTER = "pl_filter";
    private static final String STATE_SEARCH_VISIBLE = "pl_search_visible";
    private static final String STATE_SEARCH_QUERY = "pl_search_query";
    private static final String STATE_DRAFT_TEXT = "pl_draft_text";
    private static final String STATE_PENDING_SAVE_JSON = "pl_pending_save_json";
    private static final String STATE_PENDING_WATCH_PERM = "pl_pending_watch_perm";

    private static final int TAB_CHAT = 0;
    private static final int TAB_FILES = 1;
    private static final int TAB_SETTINGS = 2;

    private static final int FILTER_ALL = 0;
    private static final int FILTER_IMAGE = 1;
    private static final int FILTER_TEXT = 2;
    private static final int FILTER_FILE = 3;

    private static final long MAX_AUTO_THUMB_BYTES = 10L * 1024L * 1024L;
    private static final long MAX_AUTO_TEXT_PREVIEW_BYTES = 256L * 1024L;
    private static final long FOREGROUND_TICK_MS = 3000L;
    private static final long UNDO_TIMEOUT_MS = 5000L;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService listExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService transferExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService previewExecutor = Executors.newFixedThreadPool(2);

    private final Map<String, String> textMemoryCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Object> previewFileLocks = new ConcurrentHashMap<>();
    private final Set<String> inFlightPreviews = Collections.synchronizedSet(new HashSet<String>());
    private final Set<String> failedPreviews = Collections.synchronizedSet(new HashSet<String>());
    private final LruCache<String, Bitmap> thumbCache = new LruCache<String, Bitmap>(12 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return (value != null) ? value.getByteCount() : 0;
        }
    };

    private final AtomicBoolean transferBusy = new AtomicBoolean(false);
    private final AtomicBoolean transferCancelled = new AtomicBoolean(false);
    private final AtomicReference<HttpsURLConnection> activeTransferConn = new AtomicReference<>(null);
    private final AtomicReference<String> activeTransferItemId = new AtomicReference<>(null);
    private final Map<String, long[]> liveOutgoingProgress = new ConcurrentHashMap<>();
    private final Set<String> cancelledOutgoingIds = Collections.synchronizedSet(new HashSet<String>());

    private PairingConfig pairingConfig;
    private final List<ChatMessage> allMessages = new ArrayList<>();
    private final List<ChatMessage> filteredMessages = new ArrayList<>();
    private final Set<String> hiddenItemIds = new HashSet<>();
    private final Set<String> revokedItemIds = new HashSet<>();
    private boolean multiSelectMode = false;
    private final LinkedHashSet<String> selectedIds = new LinkedHashSet<>();
    private boolean hasScrolledInitialBottom = false;
    private boolean imeVisible = false;
    private boolean attachPanelVisible = false;

    // 5-second undo state for "删除记录" (hide only)
    private String undoCert = null;
    private final List<String> undoInIds = new ArrayList<>();
    private final List<String> undoOutIds = new ArrayList<>();
    private final Runnable undoExpireRunnable = new Runnable() {
        @Override
        public void run() {
            commitPendingUndoAndHideBar();
        }
    };

    private TransferItem pendingSaveItem;
    private boolean pendingStartWatchAfterPerm = false;
    private boolean updatingSwitch = false;
    private boolean receiverRegistered = false;
    private boolean isRefreshing = false;
    private boolean isForeground = false;
    private boolean lastNetworkError = false;
    private boolean lastAuthError = false;
    private long lastConnectedElapsedMs = 0L;
    private LiveInbox liveInbox;

    private int currentTab = TAB_CHAT;
    private int currentFilter = FILTER_ALL;
    private String searchQuery = "";
    private boolean searchVisible = false;

    // Top bar & selection top bar & shared progress views
    private View normalTopBar;
    private View selectionTopBar;
    private TextView selectionCountView;
    private ImageView topBrandView;
    private TextView topTitleView;
    private TextView topConnPill;
    private ImageView topSearchBtn;
    private ImageView topRefreshBtn;
    private View progressCard;
    private TextView progressTitleView;
    private TextView progressDetailView;
    private ProgressBar progressBar;

    // Tab containers & bottom nav / selection bottom bar / undo bar
    private View chatTabView;
    private View settingsTabView;
    private View filesTabView;
    private FilesTab filesTab;
    private View bottomNavBar;
    private View selectionBottomBar;
    private TextView selDeleteFileBtn;
    private View undoBarView;
    private TextView undoBarText;
    private UiComponents.NavTabHolder navChat;
    private UiComponents.NavTabHolder navFiles;
    private UiComponents.NavTabHolder navSettings;

    // Chat tab views
    private View receiveUnpairedView;
    private View receivePairedContainer;
    private View searchBarBox;
    private EditText searchInput;
    private ImageView searchClearBtn;
    private final TextView[] filterChips = new TextView[4];
    private TextView errorBannerView;
    private ListView chatListView;
    private ChatAdapter chatAdapter;
    private UiComponents.EmptyStateHolder emptyStateHolder;
    private View composerBar;
    private View attachPanel;
    private ImageView composerPlusBtn;
    private EditText composerInput;
    private TextView composerSendBtn;

    // Settings tab views
    private View settingsUnpairedCard;
    private View settingsPairedCard;
    private TextView settingsHostView;
    private TextView settingsCodeView;
    private Switch watchSwitch;
    private TextView watchSubtitleView;
    private TextView cacheSummaryView;
    private View clearLocalRecordsDivider;
    private View clearLocalRecordsRow;
    private TextView localRecordsSummaryView;
    private TextView clearLocalRecordsBtn;

    private final BroadcastReceiver appReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null) {
                return;
            }
            String action = intent.getAction();
            if (WatchService.BROADCAST_ITEMS_UPDATED.equals(action)) {
                ArrayList<String> newlyRevoked = intent.getStringArrayListExtra(WatchService.EXTRA_REVOKED_IDS);
                if (newlyRevoked != null && !newlyRevoked.isEmpty()) {
                    handleRevokedInUi(newlyRevoked);
                }
                reloadChatFromStore(false);
                AutoSave.enqueue(MainActivity.this);
                lastConnectedElapsedMs = android.os.SystemClock.elapsedRealtime();
                hideErrorBanner();
            } else if (WatchService.BROADCAST_STATE_CHANGED.equals(action)) {
                syncWatchUiState();
            } else if (ACTION_AUTOSAVE_CHANGED.equals(action)) {
                boolean progressOnly = intent.getBooleanExtra(AutoSave.EXTRA_PROGRESS_ONLY, false);
                String itemId = intent.getStringExtra(AutoSave.EXTRA_ITEM_ID);
                onAutoSaveStateChanged(progressOnly, itemId);
            }
        }
    };

    private final Runnable foregroundTickRunnable = new Runnable() {
        @Override
        public void run() {
            if (!isForeground || isFinishing() || isDestroyed()) {
                return;
            }
            if (pairingConfig != null && currentTab == TAB_CHAT && errorBannerView != null && !lastAuthError) {
                if (errorBannerView.getVisibility() == View.VISIBLE && !isRefreshing && !transferBusy.get()) {
                    refreshList(false);
                }
            }
            mainHandler.postDelayed(this, FOREGROUND_TICK_MS);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LanNetworkRouter.init(this);
        UiKit.setupEdgeToEdge(this, !UiKit.isDark(this));
        buildUi();

        pairingConfig = LocalStore.loadPairing(this);
        reloadChatFromStore(true);
        updatePairingUi();
        restoreUiState(savedInstanceState);
        registerReceivers();

        AutoSave.enqueue(this);
        AckQueue.flush(this, false);

        if (pairingConfig != null) {
            refreshList(false);
        }

        if (savedInstanceState == null) {
            handleShareIntent(getIntent());
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt(STATE_TAB, currentTab);
        outState.putInt(STATE_FILTER, currentFilter);
        outState.putBoolean(STATE_SEARCH_VISIBLE, searchVisible);
        outState.putString(STATE_SEARCH_QUERY, searchQuery);
        outState.putBoolean(STATE_PENDING_WATCH_PERM, pendingStartWatchAfterPerm);
        if (composerInput != null && composerInput.getText() != null) {
            outState.putString(STATE_DRAFT_TEXT, composerInput.getText().toString());
        }
        if (pendingSaveItem != null) {
            try {
                outState.putString(STATE_PENDING_SAVE_JSON, pendingSaveItem.toJson().toString());
            } catch (Exception ignored) {
            }
        }
    }

    private void restoreUiState(Bundle savedInstanceState) {
        if (savedInstanceState == null) {
            return;
        }
        pendingStartWatchAfterPerm = savedInstanceState.getBoolean(STATE_PENDING_WATCH_PERM, false);
        String pendingJson = savedInstanceState.getString(STATE_PENDING_SAVE_JSON, null);
        if (pendingJson != null) {
            try {
                org.json.JSONObject obj = new org.json.JSONObject(pendingJson);
                String id = obj.optString("id", "");
                if (PairingConfig.isLowerHex(id, 32)) {
                    pendingSaveItem = new TransferItem(
                            id,
                            obj.optString("name", ""),
                            obj.optString("kind", TransferItem.KIND_FILE),
                            Math.max(0L, obj.optLong("size", 0L)),
                            Math.max(0L, obj.optLong("time", 0L)));
                }
            } catch (Exception ignored) {
            }
        }
        String draft = savedInstanceState.getString(STATE_DRAFT_TEXT, null);
        if (draft != null && composerInput != null) {
            composerInput.setText(draft);
        }
        currentFilter = savedInstanceState.getInt(STATE_FILTER, FILTER_ALL);
        searchVisible = savedInstanceState.getBoolean(STATE_SEARCH_VISIBLE, false);
        searchQuery = savedInstanceState.getString(STATE_SEARCH_QUERY, "");
        if (searchBarBox != null) {
            searchBarBox.setVisibility(searchVisible && pairingConfig != null ? View.VISIBLE : View.GONE);
        }
        if (searchInput != null && !searchQuery.isEmpty()) {
            searchInput.setText(searchQuery);
        }
        int savedTab = savedInstanceState.getInt(STATE_TAB, TAB_CHAT);
        if (savedTab < TAB_CHAT || savedTab > TAB_SETTINGS) savedTab = TAB_CHAT;
        selectTab(savedTab);
        applyFilterAndRefreshAdapter(false);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleShareIntent(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        isForeground = true;
        if (liveInbox == null) liveInbox = new LiveInbox(this);
        syncWatchUiState();
        updateCacheSummary();
        AutoSave.refreshSettingsView();
        if (currentTab == TAB_FILES && filesTab != null) {
            filesTab.reload();
        }
        if (pairingConfig != null) {
            reloadChatFromStore(false);
            AckQueue.flush(this, true);
            refreshList(false);
        }
        mainHandler.removeCallbacks(foregroundTickRunnable);
        mainHandler.postDelayed(foregroundTickRunnable, FOREGROUND_TICK_MS);
    }

    @Override
    protected void onPause() {
        if (liveInbox != null) { liveInbox.close(); liveInbox = null; }
        isForeground = false;
        mainHandler.removeCallbacks(foregroundTickRunnable);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (liveInbox != null) {
            liveInbox.close();
            liveInbox = null;
        }
        isForeground = false;
        mainHandler.removeCallbacks(undoExpireRunnable);
        mainHandler.removeCallbacksAndMessages(null);
        cancelActiveTransfer();
        if (receiverRegistered) {
            try {
                unregisterReceiver(appReceiver);
            } catch (Exception ignored) {
            }
            receiverRegistered = false;
        }
        if (filesTab != null) {
            filesTab.release();
        }
        listExecutor.shutdownNow();
        transferExecutor.shutdownNow();
        previewExecutor.shutdownNow();
        thumbCache.evictAll();
        super.onDestroy();
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        if (multiSelectMode) {
            exitMultiSelect();
            return;
        }
        if (currentTab == TAB_CHAT && attachPanelVisible) {
            toggleAttachPanel(false);
            return;
        }
        if (currentTab == TAB_CHAT && searchVisible) {
            toggleSearchBar(false);
            return;
        }
        if (currentTab != TAB_CHAT) {
            selectTab(TAB_CHAT);
            return;
        }
        super.onBackPressed();
    }

    private void registerReceivers() {
        IntentFilter filter = new IntentFilter();
        filter.addAction(WatchService.BROADCAST_ITEMS_UPDATED);
        filter.addAction(WatchService.BROADCAST_STATE_CHANGED);
        filter.addAction(ACTION_AUTOSAVE_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(appReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(appReceiver, filter);
        }
        receiverRegistered = true;
    }

    private void onAutoSaveStateChanged(boolean progressOnly, String itemId) {
        if (progressOnly) {
            updateVisibleRowStatus(itemId);
            return;
        }
        failedPreviews.clear();
        if (itemId != null && pairingConfig != null) {
            reloadChatFromStore(false);
        } else if (chatAdapter != null) {
            chatAdapter.notifyDataSetChanged();
        }
        if (currentTab == TAB_FILES && filesTab != null) {
            filesTab.reload();
        }
        AutoSave.refreshSettingsView();
        updateCacheSummary();
    }

    private void updateVisibleRowStatus(String msgId) {
        if (chatListView == null || chatAdapter == null) {
            return;
        }
        int first = chatListView.getFirstVisiblePosition();
        int count = chatListView.getChildCount();
        for (int i = 0; i < count; i++) {
            int pos = first + i;
            if (pos < 0 || pos >= chatAdapter.getCount()) {
                continue;
            }
            ChatMessage m = chatAdapter.getItem(pos);
            if (msgId != null && !msgId.equals(m.id)) {
                continue;
            }
            chatAdapter.updateVisibleRowStatus(chatListView.getChildAt(i), m);
        }
    }

    // -------------------------------------------------------------------------
    // Root Shell: Top Bar + Shared Transfer Progress + 3 Tab Pages + Bottom Nav
    // -------------------------------------------------------------------------

    private void buildUi() {
        UiKit.Palette p = UiKit.palette(this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(p.bg);

        normalTopBar = buildTopBar();
        selectionTopBar = buildSelectionTopBar();
        selectionTopBar.setVisibility(View.GONE);
        root.addView(normalTopBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(selectionTopBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(buildProgressCard());

        FrameLayout contentHost = new FrameLayout(this);
        chatTabView = buildChatTab();
        filesTab = new FilesTab(this, new FilesTab.Host() {
            @Override
            public void sendToComputer(Uri uri) {
                sendLocalFileToComputer(uri);
            }
        });
        filesTabView = filesTab.view();
        settingsTabView = buildSettingsTab();

        contentHost.addView(chatTabView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        contentHost.addView(filesTabView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        contentHost.addView(settingsTabView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 5-second undo bar overlaid cleanly at bottom of content area
        undoBarView = buildUndoBar();
        undoBarView.setVisibility(View.GONE);
        FrameLayout.LayoutParams undoLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        int uMargin = UiKit.dp(this, 12);
        undoLp.setMargins(uMargin, 0, uMargin, UiKit.dp(this, 10));
        contentHost.addView(undoBarView, undoLp);

        root.addView(contentHost, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        selectionBottomBar = buildSelectionBottomBar();
        selectionBottomBar.setVisibility(View.GONE);
        root.addView(selectionBottomBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        bottomNavBar = buildBottomNavBar();
        root.addView(bottomNavBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        UiKit.applyImeBottomPadding(root, new UiKit.ImeListener() {
            @Override
            public void onImeChanged(boolean visible, int imeBottomPx) {
                if (imeVisible != visible) {
                    imeVisible = visible;
                    updateBottomBarsVisibility();
                    if (visible && attachPanelVisible) {
                        toggleAttachPanel(false);
                    }
                    if (visible && currentTab == TAB_CHAT && chatListView != null && chatAdapter != null
                            && chatAdapter.getCount() > 0) {
                        chatListView.post(() -> {
                            if (chatListView != null && chatAdapter != null && chatAdapter.getCount() > 0) {
                                chatListView.setSelection(chatAdapter.getCount() - 1);
                            }
                        });
                    }
                }
            }
        });

        setContentView(root);
        selectTab(TAB_CHAT);
    }

    private View buildSelectionTopBar() {
        UiKit.Palette p = UiKit.palette(this);
        int sideDp = UiKit.isCompactScreen(this) ? 13 : 16;

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(p.primarySoft);
        UiKit.applySafeAreaPadding(bar, true, false, sideDp, 8, sideDp, 8);

        ImageView closeBtn = UiComponents.createCircleIconButton(
                this, UiKit.ICON_CLOSE, p.textPrimary, p.surface, p.border, 34, "退出多选");
        closeBtn.setOnClickListener(v -> exitMultiSelect());
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(UiKit.dp(this, 34), UiKit.dp(this, 34));
        cLp.rightMargin = UiKit.dp(this, 10);
        bar.addView(closeBtn, cLp);

        selectionCountView = new TextView(this);
        selectionCountView.setText("已选 0 项");
        selectionCountView.setTextColor(p.textPrimary);
        selectionCountView.setTextSize(17);
        selectionCountView.setTypeface(null, Typeface.BOLD);
        selectionCountView.setSingleLine(true);
        bar.addView(selectionCountView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView selectAllBtn = UiComponents.createSmallPill(
                this, "全选", p.primary, p.surface, p.primarySoftBorder);
        selectAllBtn.setOnClickListener(v -> selectAllOrNoneVisible());
        bar.addView(selectAllBtn);
        return bar;
    }

    private View buildSelectionBottomBar() {
        UiKit.Palette p = UiKit.palette(this);
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackgroundColor(p.surface);
        outer.setElevation(p.dark ? 0f : UiKit.dpf(this, 6));

        View topLine = new View(this);
        topLine.setBackgroundColor(p.border);
        outer.addView(topLine, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, UiKit.dp(this, 1))));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        UiKit.applySafeAreaPadding(row, false, true, 14, 10, 14, 10);

        TextView delRecBtn = new TextView(this);
        delRecBtn.setText("删除记录");
        delRecBtn.setTextColor(p.textPrimary);
        delRecBtn.setTextSize(14);
        delRecBtn.setTypeface(UiKit.mediumTypeface());
        delRecBtn.setGravity(Gravity.CENTER);
        delRecBtn.setMinHeight(UiKit.dp(this, 44));
        delRecBtn.setBackground(UiKit.rippleRect(this, p.surfaceTint, p.rippleTeal, p.border, 12));
        delRecBtn.setOnClickListener(v -> confirmMultiDeleteRecords());
        row.addView(delRecBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        selDeleteFileBtn = new TextView(this);
        selDeleteFileBtn.setText("删文件并清记录");
        selDeleteFileBtn.setTextColor(p.danger);
        selDeleteFileBtn.setTextSize(14);
        selDeleteFileBtn.setTypeface(UiKit.mediumTypeface());
        selDeleteFileBtn.setGravity(Gravity.CENTER);
        selDeleteFileBtn.setMinHeight(UiKit.dp(this, 44));
        selDeleteFileBtn.setBackground(UiKit.rippleRect(this, p.dangerSoft, 0x22CF3F3F, p.dangerBorder, 12));
        selDeleteFileBtn.setOnClickListener(v -> confirmMultiDeleteFilesAndRecords());
        LinearLayout.LayoutParams dfLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        dfLp.leftMargin = UiKit.dp(this, 10);
        row.addView(selDeleteFileBtn, dfLp);

        outer.addView(row);
        return outer;
    }

    private View buildUndoBar() {
        UiKit.Palette p = UiKit.palette(this);
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackground(UiKit.roundedRect(this, p.snackbarBg, Color.TRANSPARENT, 12));
        bar.setElevation(UiKit.dpf(this, 6));
        bar.setPadding(UiKit.dp(this, 14), UiKit.dp(this, 11), UiKit.dp(this, 10), UiKit.dp(this, 11));

        undoBarText = new TextView(this);
        undoBarText.setTextColor(p.snackbarText);
        undoBarText.setTextSize(13.5f);
        undoBarText.setSingleLine(true);
        undoBarText.setEllipsize(TextUtils.TruncateAt.END);
        bar.addView(undoBarText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView undoBtn = new TextView(this);
        undoBtn.setText("撤销");
        undoBtn.setTextColor(0xFF4BE2D2);
        undoBtn.setTextSize(14);
        undoBtn.setTypeface(null, Typeface.BOLD);
        undoBtn.setPadding(UiKit.dp(this, 12), UiKit.dp(this, 5), UiKit.dp(this, 10), UiKit.dp(this, 5));
        undoBtn.setBackground(UiKit.ripplePill(this, Color.TRANSPARENT, 0x33FFFFFF, Color.TRANSPARENT));
        undoBtn.setOnClickListener(v -> performUndoHide());
        bar.addView(undoBtn);
        return bar;
    }

    private void updateBottomBarsVisibility() {
        if (selectionBottomBar != null) {
            selectionBottomBar.setVisibility(multiSelectMode && currentTab == TAB_CHAT ? View.VISIBLE : View.GONE);
        }
        if (bottomNavBar != null) {
            boolean hide = imeVisible || (multiSelectMode && currentTab == TAB_CHAT);
            bottomNavBar.setVisibility(hide ? View.GONE : View.VISIBLE);
        }
        if (composerBar != null) {
            composerBar.setVisibility(multiSelectMode ? View.GONE : View.VISIBLE);
        }
        if (attachPanel != null && (multiSelectMode || imeVisible)) {
            attachPanel.setVisibility(View.GONE);
            attachPanelVisible = false;
        }
    }

    private View buildTopBar() {
        UiKit.Palette p = UiKit.palette(this);
        int sideDp = UiKit.isCompactScreen(this) ? 13 : 16;

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(p.bg);
        UiKit.applySafeAreaPadding(bar, true, false, sideDp, 8, sideDp, 8);

        topBrandView = new ImageView(this);
        topBrandView.setImageDrawable(UiArt.brandMark(this, 26));
        topBrandView.setContentDescription("随传");
        LinearLayout.LayoutParams brandLp = new LinearLayout.LayoutParams(
                UiKit.dp(this, 26), UiKit.dp(this, 26));
        brandLp.rightMargin = UiKit.dp(this, 9);
        bar.addView(topBrandView, brandLp);

        topTitleView = new TextView(this);
        topTitleView.setText("随传");
        topTitleView.setTextColor(p.textPrimary);
        topTitleView.setTextSize(21);
        topTitleView.setTypeface(null, Typeface.BOLD);
        topTitleView.setSingleLine(true);
        topTitleView.setEllipsize(TextUtils.TruncateAt.END);
        bar.addView(topTitleView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        topSearchBtn = UiComponents.createCircleIconButton(
                this, UiKit.ICON_SEARCH, p.textPrimary,
                p.surface, p.border, 36, "搜索");
        topSearchBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleSearchBar(!searchVisible);
            }
        });
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(UiKit.dp(this, 36), UiKit.dp(this, 36));
        sLp.rightMargin = UiKit.dp(this, 7);
        bar.addView(topSearchBtn, sLp);

        topRefreshBtn = UiComponents.createCircleIconButton(
                this, UiKit.ICON_REFRESH, p.primary,
                p.surface, p.border, 36, "刷新");
        topRefreshBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                refreshList(true);
            }
        });
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(UiKit.dp(this, 36), UiKit.dp(this, 36));
        rLp.rightMargin = UiKit.dp(this, 7);
        bar.addView(topRefreshBtn, rLp);

        topConnPill = new TextView(this);
        topConnPill.setTextSize(12);
        topConnPill.setTypeface(UiKit.mediumTypeface());
        topConnPill.setGravity(Gravity.CENTER);
        topConnPill.setSingleLine(true);
        topConnPill.setEllipsize(TextUtils.TruncateAt.END);
        topConnPill.setPadding(UiKit.dp(this, 11), UiKit.dp(this, 6), UiKit.dp(this, 11), UiKit.dp(this, 6));
        topConnPill.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (pairingConfig == null) {
                    launchScanner();
                } else if (lastAuthError) {
                    showRebindChoices();
                } else if (lastNetworkError || lastConnectedElapsedMs == 0L) {
                    refreshList(true);
                } else {
                    selectTab(TAB_SETTINGS);
                }
            }
        });
        bar.addView(topConnPill);

        return bar;
    }

    private View buildProgressCard() {
        UiKit.Palette p = UiKit.palette(this);
        int sideDp = UiKit.isCompactScreen(this) ? 12 : 15;

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(UiKit.roundedRect(this, p.primarySoft, p.primarySoftBorder, 14));
        card.setPadding(UiKit.dp(this, 14), UiKit.dp(this, 10), UiKit.dp(this, 14), UiKit.dp(this, 10));
        card.setVisibility(View.GONE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(UiKit.dp(this, sideDp), UiKit.dp(this, 2), UiKit.dp(this, sideDp), UiKit.dp(this, 8));
        card.setLayoutParams(lp);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        progressTitleView = new TextView(this);
        progressTitleView.setTextColor(p.primaryDark);
        progressTitleView.setTextSize(13.5f);
        progressTitleView.setTypeface(UiKit.mediumTypeface());
        progressTitleView.setSingleLine(true);
        progressTitleView.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        top.addView(progressTitleView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView cancelBtn = UiComponents.createSmallPill(
                this, "取消", p.danger, p.surface, Color.TRANSPARENT);
        cancelBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cancelActiveTransfer();
            }
        });
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cLp.leftMargin = UiKit.dp(this, 8);
        top.addView(cancelBtn, cLp);
        card.addView(top);

        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(1000);
        progressBar.setProgressTintList(ColorStateList.valueOf(p.primary));
        progressBar.setProgressBackgroundTintList(ColorStateList.valueOf(p.primarySoftBorder));
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(this, 6));
        pbLp.topMargin = UiKit.dp(this, 7);
        card.addView(progressBar, pbLp);

        progressDetailView = new TextView(this);
        progressDetailView.setTextColor(p.textSecondary);
        progressDetailView.setTextSize(11.5f);
        LinearLayout.LayoutParams pdLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pdLp.topMargin = UiKit.dp(this, 4);
        card.addView(progressDetailView, pdLp);

        progressCard = card;
        return card;
    }

    private View buildBottomNavBar() {
        UiKit.Palette p = UiKit.palette(this);

        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackgroundColor(p.surface);
        outer.setElevation(p.dark ? 0f : UiKit.dpf(this, 6));

        View topLine = new View(this);
        topLine.setBackgroundColor(p.border);
        outer.addView(topLine, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, UiKit.dp(this, 1))));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        UiKit.applySafeAreaPadding(row, false, true, 8, 4, 8, 6);

        navChat = new UiComponents.NavTabHolder(this, UiKit.ICON_CHAT, "随传");
        navChat.container.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                selectTab(TAB_CHAT);
            }
        });
        row.addView(navChat.container, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        navFiles = new UiComponents.NavTabHolder(this, UiKit.ICON_FOLDER, "文件");
        navFiles.container.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                selectTab(TAB_FILES);
            }
        });
        row.addView(navFiles.container, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        navSettings = new UiComponents.NavTabHolder(this, UiKit.ICON_SETTINGS, "设置");
        navSettings.container.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                selectTab(TAB_SETTINGS);
            }
        });
        row.addView(navSettings.container, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        outer.addView(row);
        return outer;
    }

    private void selectTab(int tab) {
        if (multiSelectMode && tab != TAB_CHAT) {
            exitMultiSelect();
        }
        currentTab = tab;
        if (chatTabView != null) chatTabView.setVisibility(tab == TAB_CHAT ? View.VISIBLE : View.GONE);
        if (settingsTabView != null) settingsTabView.setVisibility(tab == TAB_SETTINGS ? View.VISIBLE : View.GONE);
        if (filesTabView != null) filesTabView.setVisibility(tab == TAB_FILES ? View.VISIBLE : View.GONE);

        if (navChat != null) navChat.setSelected(this, tab == TAB_CHAT);
        if (navFiles != null) navFiles.setSelected(this, tab == TAB_FILES);
        if (navSettings != null) navSettings.setSelected(this, tab == TAB_SETTINGS);

        if (tab != TAB_CHAT) {
            hideKeyboard(searchInput);
            hideKeyboard(composerInput);
            if (attachPanelVisible) toggleAttachPanel(false);
        }
        if (tab == TAB_SETTINGS) {
            syncWatchUiState();
            updateCacheSummary();
            updateLocalRecordsRow();
            AutoSave.refreshSettingsView();
        }
        if (tab == TAB_FILES && filesTab != null) {
            filesTab.reload();
        }
        updateTopBarForTab();
        updateBottomBarsVisibility();
    }

    private void updateTopBarForTab() {
        if (topTitleView == null || topSearchBtn == null || topRefreshBtn == null) {
            return;
        }
        if (normalTopBar != null) {
            normalTopBar.setVisibility(multiSelectMode && currentTab == TAB_CHAT ? View.GONE : View.VISIBLE);
        }
        if (selectionTopBar != null) {
            selectionTopBar.setVisibility(multiSelectMode && currentTab == TAB_CHAT ? View.VISIBLE : View.GONE);
        }
        boolean paired = (pairingConfig != null);
        if (topBrandView != null) {
            topBrandView.setVisibility(currentTab == TAB_CHAT ? View.VISIBLE : View.GONE);
        }
        if (currentTab == TAB_CHAT) {
            topTitleView.setText("随传");
            topSearchBtn.setVisibility(paired ? View.VISIBLE : View.GONE);
            topRefreshBtn.setVisibility(paired ? View.VISIBLE : View.GONE);
        } else if (currentTab == TAB_FILES) {
            topTitleView.setText("文件");
            topSearchBtn.setVisibility(View.GONE);
            topRefreshBtn.setVisibility(View.GONE);
        } else {
            topTitleView.setText("设置");
            topSearchBtn.setVisibility(View.GONE);
            topRefreshBtn.setVisibility(View.GONE);
        }
    }

    private void updateConnectionPill() {
        UiKit.Palette p = UiKit.palette(this);
        if (topConnPill != null) {
            if (pairingConfig == null) {
                topConnPill.setText("未配对");
                topConnPill.setTextColor(p.primary);
                topConnPill.setBackground(UiKit.ripplePill(this, p.primarySoft, p.rippleTeal, p.primarySoftBorder));
            } else if (lastAuthError) {
                topConnPill.setText("需重配");
                topConnPill.setTextColor(p.danger);
                topConnPill.setBackground(UiKit.ripplePill(this, p.dangerSoft, p.rippleTeal, p.dangerBorder));
            } else if (lastNetworkError) {
                topConnPill.setText("已断开");
                topConnPill.setTextColor(p.amber);
                topConnPill.setBackground(UiKit.ripplePill(this, p.amberSoft, p.rippleTeal, p.amberBorder));
            } else if (lastConnectedElapsedMs > 0L) {
                topConnPill.setText("已连接");
                topConnPill.setTextColor(p.success);
                topConnPill.setBackground(UiKit.ripplePill(this, p.successSoft, p.rippleTeal, p.primarySoftBorder));
            } else {
                // Paired locally, awaiting first verified response from PC; never assume online.
                topConnPill.setText(isRefreshing ? "连接中" : "未连接");
                topConnPill.setTextColor(p.textSecondary);
                topConnPill.setBackground(UiKit.ripplePill(this, p.surfaceTint, p.rippleTeal, p.border));
            }
        }
    }

    // -------------------------------------------------------------------------
    // Tab 0: Chat (随传) — Bidirectional Chronological Stream + Bottom Composer
    // -------------------------------------------------------------------------

    private View buildChatTab() {
        UiKit.Palette p = UiKit.palette(this);
        int sideDp = UiKit.isCompactScreen(this) ? 12 : 15;
        FrameLayout host = new FrameLayout(this);

        // Unpaired brand-first hero
        ScrollView unpairedScroll = new ScrollView(this);
        unpairedScroll.setFillViewport(true);
        View hero = UiComponents.createUnpairedHero(
                this,
                "配对你的电脑",
                "打开电脑端「随传」，扫码即可互传照片、文字和文件。",
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        launchScanner();
                    }
                },
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        showImportLongCodeDialog();
                    }
                }
        );
        unpairedScroll.addView(hero);
        receiveUnpairedView = unpairedScroll;
        host.addView(unpairedScroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Paired receive area
        LinearLayout pairedCol = new LinearLayout(this);
        pairedCol.setOrientation(LinearLayout.VERTICAL);

        // Collapsible search bar
        LinearLayout sBox = new LinearLayout(this);
        sBox.setOrientation(LinearLayout.HORIZONTAL);
        sBox.setGravity(Gravity.CENTER_VERTICAL);
        sBox.setBackground(UiKit.roundedRect(this, p.surface, p.border, 13));
        sBox.setPadding(UiKit.dp(this, 12), UiKit.dp(this, 3), UiKit.dp(this, 6), UiKit.dp(this, 3));
        sBox.setVisibility(View.GONE);
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sbLp.setMargins(UiKit.dp(this, sideDp), UiKit.dp(this, 2), UiKit.dp(this, sideDp), UiKit.dp(this, 8));

        ImageView sIcon = new ImageView(this);
        sIcon.setImageDrawable(UiKit.makeIcon(this, UiKit.ICON_SEARCH, p.textMuted, 17));
        sBox.addView(sIcon, new LinearLayout.LayoutParams(UiKit.dp(this, 17), UiKit.dp(this, 17)));

        searchClearBtn = new ImageView(this);
        searchClearBtn.setImageDrawable(UiKit.makeIcon(this, UiKit.ICON_CLOSE, p.textMuted, 15));
        searchClearBtn.setPadding(UiKit.dp(this, 6), UiKit.dp(this, 6), UiKit.dp(this, 6), UiKit.dp(this, 6));
        searchClearBtn.setVisibility(View.GONE);
        searchClearBtn.setContentDescription("清空搜索");

        searchInput = new EditText(this);
        searchInput.setHint("搜索文件名或文字内容…");
        searchInput.setHintTextColor(p.textMuted);
        searchInput.setTextColor(p.textPrimary);
        searchInput.setTextSize(14);
        searchInput.setSingleLine(true);
        searchInput.setBackground(null);
        searchInput.setPadding(UiKit.dp(this, 9), UiKit.dp(this, 7), UiKit.dp(this, 6), UiKit.dp(this, 7));
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                searchQuery = (s != null) ? s.toString().trim() : "";
                if (searchClearBtn != null) {
                    searchClearBtn.setVisibility(searchQuery.isEmpty() ? View.GONE : View.VISIBLE);
                }
                applyFilterAndRefreshAdapter(false);
            }
        });
        sBox.addView(searchInput, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        searchClearBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                searchInput.setText("");
            }
        });
        sBox.addView(searchClearBtn, new LinearLayout.LayoutParams(UiKit.dp(this, 28), UiKit.dp(this, 28)));
        searchBarBox = sBox;
        pairedCol.addView(sBox, sbLp);

        // Mint-selected filter chips bar
        HorizontalScrollView chipScroll = new HorizontalScrollView(this);
        chipScroll.setHorizontalScrollBarEnabled(false);
        chipScroll.setClipToPadding(false);
        chipScroll.setPadding(UiKit.dp(this, sideDp), UiKit.dp(this, 2), UiKit.dp(this, sideDp), UiKit.dp(this, 8));

        LinearLayout chipRow = new LinearLayout(this);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] chipNames = new String[]{"全部", "图片", "文字", "文件"};
        for (int i = 0; i < chipNames.length; i++) {
            final int filterIdx = i;
            TextView chip = new TextView(this);
            chip.setText(chipNames[i]);
            chip.setTextSize(12.5f);
            chip.setGravity(Gravity.CENTER);
            chip.setSingleLine(true);
            chip.setPadding(UiKit.dp(this, 14), UiKit.dp(this, 6), UiKit.dp(this, 14), UiKit.dp(this, 6));
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    currentFilter = filterIdx;
                    updateFilterChipStyles();
                    applyFilterAndRefreshAdapter(false);
                }
            });
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) {
                cLp.leftMargin = UiKit.dp(this, 7);
            }
            chipRow.addView(chip, cLp);
            filterChips[i] = chip;
        }
        chipScroll.addView(chipRow);
        pairedCol.addView(chipScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        updateFilterChipStyles();

        // Subtle error / offline banner
        errorBannerView = new TextView(this);
        errorBannerView.setTextSize(12.5f);
        errorBannerView.setPadding(UiKit.dp(this, 13), UiKit.dp(this, 9), UiKit.dp(this, 13), UiKit.dp(this, 9));
        errorBannerView.setVisibility(View.GONE);
        errorBannerView.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                refreshList(true);
            }
        });
        LinearLayout.LayoutParams errLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        errLp.setMargins(UiKit.dp(this, sideDp), 0, UiKit.dp(this, sideDp), UiKit.dp(this, 8));
        pairedCol.addView(errorBannerView, errLp);

        // Chat list + crafted empty state
        FrameLayout listArea = new FrameLayout(this);

        chatListView = new ListView(this);
        chatListView.setDivider(null);
        chatListView.setDividerHeight(0);
        chatListView.setSelector(android.R.color.transparent);
        chatListView.setClipToPadding(false);
        chatListView.setPadding(0, UiKit.dp(this, 4), 0, UiKit.dp(this, 10));
        chatListView.setScrollBarStyle(View.SCROLLBARS_OUTSIDE_OVERLAY);
        chatListView.setTranscriptMode(AbsListView.TRANSCRIPT_MODE_NORMAL);

        chatAdapter = new ChatAdapter(this, filteredMessages, createChatCallbacks());
        chatListView.setAdapter(chatAdapter);
        listArea.addView(chatListView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        emptyStateHolder = new UiComponents.EmptyStateHolder(this, UiArt.ART_EMPTY_INBOX);
        emptyStateHolder.root.setVisibility(View.GONE);
        listArea.addView(emptyStateHolder.root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        pairedCol.addView(listArea, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Same-page bottom composer + inline attach panel
        composerBar = buildComposerBar();
        pairedCol.addView(composerBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        attachPanel = buildAttachPanel();
        attachPanel.setVisibility(View.GONE);
        pairedCol.addView(attachPanel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        receivePairedContainer = pairedCol;
        host.addView(pairedCol, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        return host;
    }

    private View buildComposerBar() {
        final UiKit.Palette p = UiKit.palette(this);
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackgroundColor(p.surface);

        View topDiv = new View(this);
        topDiv.setBackgroundColor(p.border);
        outer.addView(topDiv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, UiKit.dp(this, 1))));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.BOTTOM);
        row.setPadding(UiKit.dp(this, 10), UiKit.dp(this, 7), UiKit.dp(this, 10), UiKit.dp(this, 7));

        composerPlusBtn = UiComponents.createCircleIconButton(
                this, UiKit.ICON_PLUS, p.textPrimary, p.surfaceTint, p.border, 38, "添加图片或文件");
        composerPlusBtn.setOnClickListener(v -> toggleAttachPanel(!attachPanelVisible));
        LinearLayout.LayoutParams plLp = new LinearLayout.LayoutParams(UiKit.dp(this, 38), UiKit.dp(this, 38));
        plLp.rightMargin = UiKit.dp(this, 8);
        plLp.bottomMargin = UiKit.dp(this, 1);
        row.addView(composerPlusBtn, plLp);

        composerInput = new EditText(this);
        composerInput.setHint("发文字给电脑…");
        composerInput.setHintTextColor(p.textMuted);
        composerInput.setTextColor(p.textPrimary);
        composerInput.setTextSize(15);
        composerInput.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        composerInput.setMinLines(1);
        composerInput.setMaxLines(4);
        composerInput.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        composerInput.setBackground(UiKit.roundedRect(this, p.inputBg, p.border, 19));
        composerInput.setPadding(UiKit.dp(this, 14), UiKit.dp(this, 8), UiKit.dp(this, 14), UiKit.dp(this, 8));
        composerInput.setMinHeight(UiKit.dp(this, 40));
        composerInput.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus && attachPanelVisible) {
                toggleAttachPanel(false);
            }
        });
        composerInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                updateComposerSendButton(s == null ? "" : s.toString());
            }
        });
        LinearLayout.LayoutParams inLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        inLp.rightMargin = UiKit.dp(this, 8);
        row.addView(composerInput, inLp);

        composerSendBtn = new TextView(this);
        composerSendBtn.setText("发送");
        composerSendBtn.setTextSize(14);
        composerSendBtn.setTypeface(null, Typeface.BOLD);
        composerSendBtn.setGravity(Gravity.CENTER);
        composerSendBtn.setSingleLine(true);
        composerSendBtn.setPadding(UiKit.dp(this, 15), UiKit.dp(this, 8), UiKit.dp(this, 15), UiKit.dp(this, 8));
        composerSendBtn.setMinHeight(UiKit.dp(this, 38));
        composerSendBtn.setOnClickListener(v -> submitComposerText());
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, UiKit.dp(this, 38));
        sbLp.bottomMargin = UiKit.dp(this, 1);
        row.addView(composerSendBtn, sbLp);
        updateComposerSendButton("");

        outer.addView(row);
        return outer;
    }

    private View buildAttachPanel() {
        UiKit.Palette p = UiKit.palette(this);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.HORIZONTAL);
        panel.setGravity(Gravity.CENTER);
        panel.setBackgroundColor(p.surface);
        panel.setPadding(UiKit.dp(this, 16), UiKit.dp(this, 10), UiKit.dp(this, 16), UiKit.dp(this, 14));

        panel.addView(createAttachTile("图片", UiKit.ICON_IMAGE, p.primary, p.primarySoft, v -> {
            toggleAttachPanel(false);
            launchDocumentPicker("image/*", REQ_PICK_IMAGES);
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        panel.addView(createAttachTile("文件", UiKit.ICON_FILE, p.blue, p.blueSoft, v -> {
            toggleAttachPanel(false);
            launchDocumentPicker("*/*", REQ_PICK_FILES);
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        panel.addView(createAttachTile("剪贴板", UiKit.ICON_CLIPBOARD, p.amber, p.amberSoft, v -> {
            toggleAttachPanel(false);
            String clip = readClipboardText();
            if (clip == null || clip.isEmpty()) {
                toast("剪贴板中没有文字");
                return;
            }
            if (composerInput != null) {
                composerInput.setText(clip);
                composerInput.setSelection(clip.length());
                composerInput.requestFocus();
                showKeyboard(composerInput);
            }
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        return panel;
    }

    private View createAttachTile(String label, int iconType, int fg, int bg, View.OnClickListener click) {
        UiKit.Palette p = UiKit.palette(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER);
        col.setClickable(true);
        col.setFocusable(true);
        col.setBackground(UiKit.rippleRect(this, Color.TRANSPARENT, p.rippleTeal, Color.TRANSPARENT, 14));
        col.setPadding(UiKit.dp(this, 6), UiKit.dp(this, 6), UiKit.dp(this, 6), UiKit.dp(this, 6));
        col.setOnClickListener(click);

        FrameLayout badge = new FrameLayout(this);
        badge.setBackground(UiKit.roundedRect(this, bg, Color.TRANSPARENT, 16));
        ImageView iv = new ImageView(this);
        iv.setImageDrawable(UiKit.makeIcon(this, iconType, fg, 22));
        badge.addView(iv, new FrameLayout.LayoutParams(UiKit.dp(this, 22), UiKit.dp(this, 22), Gravity.CENTER));
        col.addView(badge, new LinearLayout.LayoutParams(UiKit.dp(this, 50), UiKit.dp(this, 50)));

        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(p.textSecondary);
        tv.setTextSize(12);
        tv.setTypeface(UiKit.mediumTypeface());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = UiKit.dp(this, 5);
        col.addView(tv, lp);
        return col;
    }

    private void toggleAttachPanel(boolean show) {
        attachPanelVisible = show;
        if (attachPanel != null) {
            attachPanel.setVisibility(show ? View.VISIBLE : View.GONE);
        }
        if (show) {
            hideKeyboard(composerInput);
            if (composerPlusBtn != null) composerPlusBtn.setRotation(45f);
        } else {
            if (composerPlusBtn != null) composerPlusBtn.setRotation(0f);
        }
    }

    private void updateComposerSendButton(String text) {
        if (composerSendBtn == null) return;
        UiKit.Palette p = UiKit.palette(this);
        boolean enabled = text != null && !text.trim().isEmpty();
        composerSendBtn.setEnabled(enabled);
        if (enabled) {
            composerSendBtn.setTextColor(p.onPrimary);
            composerSendBtn.setBackground(UiKit.ripplePill(this, p.primaryButton, p.rippleLight, Color.TRANSPARENT));
        } else {
            composerSendBtn.setTextColor(p.textMuted);
            composerSendBtn.setBackground(UiKit.pillRect(this, p.surfaceTint, p.border));
        }
    }

    private void submitComposerText() {
        if (pairingConfig == null) {
            toast("请先配对电脑");
            return;
        }
        String text = (composerInput != null && composerInput.getText() != null)
                ? composerInput.getText().toString() : "";
        if (text.trim().isEmpty()) {
            return;
        }
        uploadTextContent(text, true);
    }

    private void toggleSearchBar(boolean show) {
        searchVisible = show;
        if (searchBarBox != null) {
            searchBarBox.setVisibility(show ? View.VISIBLE : View.GONE);
        }
        if (searchInput == null) {
            return;
        }
        if (show) {
            searchInput.requestFocus();
            showKeyboard(searchInput);
        } else {
            searchInput.setText("");
            hideKeyboard(searchInput);
        }
    }

    private void updateFilterChipStyles() {
        UiKit.Palette p = UiKit.palette(this);
        int imgCount = 0;
        int txtCount = 0;
        int fileCount = 0;
        for (int i = 0; i < allMessages.size(); i++) {
            ChatMessage m = allMessages.get(i);
            if (m.hidden || (m.isIncoming() && hiddenItemIds.contains(m.id))) {
                continue;
            }
            if (m.isImage()) {
                imgCount++;
            } else if (m.isText()) {
                txtCount++;
            } else {
                fileCount++;
            }
        }
        int visibleTotal = imgCount + txtCount + fileCount;
        String[] labels = new String[]{
                visibleTotal == 0 ? "全部" : ("全部 " + visibleTotal),
                imgCount == 0 ? "图片" : ("图片 " + imgCount),
                txtCount == 0 ? "文字" : ("文字 " + txtCount),
                fileCount == 0 ? "文件" : ("文件 " + fileCount)
        };
        for (int i = 0; i < filterChips.length; i++) {
            TextView chip = filterChips[i];
            if (chip == null) {
                continue;
            }
            chip.setText(labels[i]);
            boolean selected = (i == currentFilter);
            if (selected) {
                chip.setTextColor(p.primary);
                chip.setTypeface(null, Typeface.BOLD);
                chip.setBackground(UiKit.ripplePill(this, p.primarySoft, p.rippleTeal, p.primarySoftBorder));
            } else {
                chip.setTextColor(p.textSecondary);
                chip.setTypeface(UiKit.mediumTypeface());
                chip.setBackground(UiKit.ripplePill(this, p.surface, p.rippleTeal, p.border));
            }
        }
    }

    // -------------------------------------------------------------------------
    // Tab 2: Settings (设置) — Home Dir & AutoSave, Lock-Screen Tips, Pairing, Cache
    // -------------------------------------------------------------------------

    private View buildSettingsTab() {
        UiKit.Palette p = UiKit.palette(this);
        int sideDp = UiKit.isCompactScreen(this) ? 12 : 15;

        ScrollView scroll = new ScrollView(this);
        scroll.setClipToPadding(false);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(UiKit.dp(this, sideDp), UiKit.dp(this, 4), UiKit.dp(this, sideDp), UiKit.dp(this, 28));

        // Section 1: Home Directory & AutoSave (emphasized first)
        View autoSaveView = AutoSave.settingsView(this);
        if (autoSaveView != null) {
            col.addView(UiComponents.createSectionLabel(this, "主目录与自动保存"));
            LinearLayout.LayoutParams asLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            asLp.bottomMargin = UiKit.dp(this, 14);
            col.addView(autoSaveView, asLp);
        }

        // Section 2: Lock-screen receive & concise practical tips
        col.addView(UiComponents.createSectionLabel(this, "锁屏接收与提醒"));
        LinearLayout watchCard = UiComponents.createCard(this, 15, 14);
        LinearLayout watchRow = new LinearLayout(this);
        watchRow.setOrientation(LinearLayout.HORIZONTAL);
        watchRow.setGravity(Gravity.CENTER_VERTICAL);

        FrameLayout bellBadge = new FrameLayout(this);
        bellBadge.setBackground(UiKit.roundedRect(this, p.primarySoft, Color.TRANSPARENT, 11));
        ImageView bellIv = new ImageView(this);
        bellIv.setImageDrawable(UiKit.makeIcon(this, UiKit.ICON_BELL, p.primary, 19));
        bellBadge.addView(bellIv, new FrameLayout.LayoutParams(UiKit.dp(this, 19), UiKit.dp(this, 19), Gravity.CENTER));
        watchRow.addView(bellBadge, new LinearLayout.LayoutParams(UiKit.dp(this, 38), UiKit.dp(this, 38)));

        LinearLayout watchTextCol = new LinearLayout(this);
        watchTextCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams wtLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        wtLp.leftMargin = UiKit.dp(this, 11);
        wtLp.rightMargin = UiKit.dp(this, 8);

        TextView watchTitle = new TextView(this);
        watchTitle.setText("锁屏后台接收");
        watchTitle.setTextColor(p.textPrimary);
        watchTitle.setTextSize(14.5f);
        watchTitle.setTypeface(null, Typeface.BOLD);
        watchTextCol.addView(watchTitle);

        watchSubtitleView = new TextView(this);
        watchSubtitleView.setText("锁屏时自动接收并通知提醒");
        watchSubtitleView.setTextColor(p.textSecondary);
        watchSubtitleView.setTextSize(12);
        LinearLayout.LayoutParams wsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wsLp.topMargin = UiKit.dp(this, 2);
        watchTextCol.addView(watchSubtitleView, wsLp);
        watchRow.addView(watchTextCol, wtLp);

        watchSwitch = new Switch(this);
        UiKit.styleSwitch(watchSwitch);
        watchSwitch.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                if (updatingSwitch) {
                    return;
                }
                onWatchToggleRequested(isChecked);
            }
        });
        watchRow.addView(watchSwitch);
        watchCard.addView(watchRow);

        // Concise lock-screen reliability tip
        LinearLayout lockTip = new LinearLayout(this);
        lockTip.setOrientation(LinearLayout.HORIZONTAL);
        lockTip.setGravity(Gravity.CENTER_VERTICAL);
        lockTip.setBackground(UiKit.roundedRect(this, p.surfaceTint, Color.TRANSPARENT, 11));
        lockTip.setPadding(UiKit.dp(this, 11), UiKit.dp(this, 9), UiKit.dp(this, 11), UiKit.dp(this, 9));
        LinearLayout.LayoutParams ltLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ltLp.topMargin = UiKit.dp(this, 12);

        ImageView ltIv = new ImageView(this);
        ltIv.setImageDrawable(UiKit.makeIcon(this, UiKit.ICON_INFO, p.primary, 15));
        LinearLayout.LayoutParams ltiLp = new LinearLayout.LayoutParams(UiKit.dp(this, 15), UiKit.dp(this, 15));
        ltiLp.rightMargin = UiKit.dp(this, 8);
        lockTip.addView(ltIv, ltiLp);

        TextView ltTv = new TextView(this);
        ltTv.setText("锁屏提示：需允许通知权限；若息屏中断，请在系统电池管理中设为「无限制」。");
        ltTv.setTextColor(p.textSecondary);
        ltTv.setTextSize(12);
        ltTv.setLineSpacing(UiKit.dpf(this, 2.5f), 1f);
        lockTip.addView(ltTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        watchCard.addView(lockTip, ltLp);

        LinearLayout.LayoutParams wcLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wcLp.bottomMargin = UiKit.dp(this, 14);
        col.addView(watchCard, wcLp);

        // Section 3: Paired PC
        col.addView(UiComponents.createSectionLabel(this, "配对设备"));

        // Unpaired card
        LinearLayout uCard = UiComponents.createCard(this, 15, 15);
        TextView uTitle = new TextView(this);
        uTitle.setText("尚未配对电脑");
        uTitle.setTextColor(p.textPrimary);
        uTitle.setTextSize(15);
        uTitle.setTypeface(null, Typeface.BOLD);
        uCard.addView(uTitle);

        TextView uSub = new TextView(this);
        uSub.setText("扫描电脑端随传二维码即可配对。");
        uSub.setTextColor(p.textSecondary);
        uSub.setTextSize(12.5f);
        LinearLayout.LayoutParams usLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        usLp.topMargin = UiKit.dp(this, 3);
        uCard.addView(uSub, usLp);

        LinearLayout uBtns = new LinearLayout(this);
        uBtns.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams ubLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ubLp.topMargin = UiKit.dp(this, 13);

        LinearLayout uScanBtn = UiComponents.createActionButton(this, "扫码配对", UiKit.ICON_QR, true);
        uScanBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                launchScanner();
            }
        });
        uBtns.addView(uScanBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout uCodeBtn = UiComponents.createActionButton(this, "配对码", UiKit.ICON_KEY, false);
        uCodeBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showImportLongCodeDialog();
            }
        });
        LinearLayout.LayoutParams ucLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        ucLp.leftMargin = UiKit.dp(this, 10);
        uBtns.addView(uCodeBtn, ucLp);
        uCard.addView(uBtns, ubLp);

        LinearLayout.LayoutParams cardMargin = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardMargin.bottomMargin = UiKit.dp(this, 14);
        settingsUnpairedCard = uCard;
        col.addView(uCard, cardMargin);

        // Paired card
        LinearLayout pCard = UiComponents.createCard(this, 15, 14);
        LinearLayout pTop = new LinearLayout(this);
        pTop.setOrientation(LinearLayout.HORIZONTAL);
        pTop.setGravity(Gravity.CENTER_VERTICAL);

        FrameLayout pIconBox = new FrameLayout(this);
        pIconBox.setBackground(UiKit.roundedRect(this, p.primarySoft, Color.TRANSPARENT, 11));
        ImageView pIv = new ImageView(this);
        pIv.setImageDrawable(UiKit.makeIcon(this, UiKit.ICON_DESKTOP, p.primary, 20));
        pIconBox.addView(pIv, new FrameLayout.LayoutParams(UiKit.dp(this, 20), UiKit.dp(this, 20), Gravity.CENTER));
        pTop.addView(pIconBox, new LinearLayout.LayoutParams(UiKit.dp(this, 40), UiKit.dp(this, 40)));

        LinearLayout pInfo = new LinearLayout(this);
        pInfo.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams piLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        piLp.leftMargin = UiKit.dp(this, 11);

        settingsHostView = new TextView(this);
        settingsHostView.setTextColor(p.textPrimary);
        settingsHostView.setTextSize(15);
        settingsHostView.setTypeface(null, Typeface.BOLD);
        settingsHostView.setSingleLine(true);
        settingsHostView.setEllipsize(TextUtils.TruncateAt.END);
        pInfo.addView(settingsHostView);

        settingsCodeView = new TextView(this);
        settingsCodeView.setTextColor(p.textSecondary);
        settingsCodeView.setTextSize(12);
        settingsCodeView.setSingleLine(true);
        settingsCodeView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        scLp.topMargin = UiKit.dp(this, 2);
        pInfo.addView(settingsCodeView, scLp);

        pTop.addView(pInfo, piLp);
        pCard.addView(pTop);

        pCard.addView(UiComponents.createDivider(this, 12));

        LinearLayout pBtns = new LinearLayout(this);
        pBtns.setOrientation(LinearLayout.HORIZONTAL);

        LinearLayout rebindBtn = UiComponents.createActionButton(this, "重新配对", UiKit.ICON_QR, false);
        rebindBtn.setMinimumHeight(UiKit.dp(this, 44));
        rebindBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showRebindChoices();
            }
        });
        pBtns.addView(rebindBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView unbindBtn = new TextView(this);
        unbindBtn.setText("解除配对");
        unbindBtn.setTextColor(p.danger);
        unbindBtn.setTextSize(14.5f);
        unbindBtn.setTypeface(UiKit.mediumTypeface());
        unbindBtn.setGravity(Gravity.CENTER);
        unbindBtn.setMinimumHeight(UiKit.dp(this, 44));
        unbindBtn.setPadding(UiKit.dp(this, 12), UiKit.dp(this, 11), UiKit.dp(this, 12), UiKit.dp(this, 11));
        unbindBtn.setBackground(UiKit.rippleRect(this, p.dangerSoft,
                0x22CF3F3F, Color.TRANSPARENT, 13));
        unbindBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmUnbind();
            }
        });
        LinearLayout.LayoutParams unbLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        unbLp.leftMargin = UiKit.dp(this, 10);
        pBtns.addView(unbindBtn, unbLp);
        pCard.addView(pBtns);

        LinearLayout.LayoutParams pCardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pCardLp.bottomMargin = UiKit.dp(this, 14);
        settingsPairedCard = pCard;
        col.addView(pCard, pCardLp);

        // Section 4: Records & cache management
        col.addView(UiComponents.createSectionLabel(this, "记录与缓存"));
        LinearLayout cacheCard = UiComponents.createCard(this, 15, 13);
        LinearLayout cacheRow = new LinearLayout(this);
        cacheRow.setOrientation(LinearLayout.HORIZONTAL);
        cacheRow.setGravity(Gravity.CENTER_VERTICAL);

        FrameLayout cacheBadge = new FrameLayout(this);
        cacheBadge.setBackground(UiKit.roundedRect(this, p.surfaceTint, Color.TRANSPARENT, 11));
        ImageView cacheIv = new ImageView(this);
        cacheIv.setImageDrawable(UiKit.makeIcon(this, UiKit.ICON_TRASH, p.textSecondary, 18));
        cacheBadge.addView(cacheIv, new FrameLayout.LayoutParams(UiKit.dp(this, 18), UiKit.dp(this, 18), Gravity.CENTER));
        cacheRow.addView(cacheBadge, new LinearLayout.LayoutParams(UiKit.dp(this, 38), UiKit.dp(this, 38)));

        LinearLayout cacheTextCol = new LinearLayout(this);
        cacheTextCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams ctLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        ctLp.leftMargin = UiKit.dp(this, 11);
        ctLp.rightMargin = UiKit.dp(this, 8);

        TextView cacheTitle = new TextView(this);
        cacheTitle.setText("预览缓存");
        cacheTitle.setTextColor(p.textPrimary);
        cacheTitle.setTextSize(14.5f);
        cacheTitle.setTypeface(null, Typeface.BOLD);
        cacheTextCol.addView(cacheTitle);

        cacheSummaryView = new TextView(this);
        cacheSummaryView.setText("已缓存 0 条记录");
        cacheSummaryView.setTextColor(p.textSecondary);
        cacheSummaryView.setTextSize(12);
        LinearLayout.LayoutParams csLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        csLp.topMargin = UiKit.dp(this, 2);
        cacheTextCol.addView(cacheSummaryView, csLp);
        cacheRow.addView(cacheTextCol, ctLp);

        TextView clearCacheBtn = UiComponents.createSmallPill(
                this, "清理", p.primary, p.primarySoft, p.primarySoftBorder);
        clearCacheBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                clearPreviewCachesOnly();
                toast("已清理预览缓存");
            }
        });
        cacheRow.addView(clearCacheBtn);
        cacheCard.addView(cacheRow);

        clearLocalRecordsDivider = UiComponents.createDivider(this, 12);
        cacheCard.addView(clearLocalRecordsDivider);

        LinearLayout recRow = new LinearLayout(this);
        recRow.setOrientation(LinearLayout.HORIZONTAL);
        recRow.setGravity(Gravity.CENTER_VERTICAL);

        FrameLayout recBadge = new FrameLayout(this);
        recBadge.setBackground(UiKit.roundedRect(this, p.dangerSoft, Color.TRANSPARENT, 11));
        ImageView recIv = new ImageView(this);
        recIv.setImageDrawable(UiKit.makeIcon(this, UiKit.ICON_RECEIVE, p.danger, 18));
        recBadge.addView(recIv, new FrameLayout.LayoutParams(UiKit.dp(this, 18), UiKit.dp(this, 18), Gravity.CENTER));
        recRow.addView(recBadge, new LinearLayout.LayoutParams(UiKit.dp(this, 38), UiKit.dp(this, 38)));

        LinearLayout recTextCol = new LinearLayout(this);
        recTextCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams rtLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        rtLp.leftMargin = UiKit.dp(this, 11);
        rtLp.rightMargin = UiKit.dp(this, 8);

        TextView recTitle = new TextView(this);
        recTitle.setText("清空本机记录");
        recTitle.setTextColor(p.textPrimary);
        recTitle.setTextSize(14.5f);
        recTitle.setTypeface(null, Typeface.BOLD);
        recTextCol.addView(recTitle);

        localRecordsSummaryView = new TextView(this);
        localRecordsSummaryView.setText("仅隐藏手机接收列表中的记录，不删文件");
        localRecordsSummaryView.setTextColor(p.textSecondary);
        localRecordsSummaryView.setTextSize(12);
        LinearLayout.LayoutParams rsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rsLp.topMargin = UiKit.dp(this, 2);
        recTextCol.addView(localRecordsSummaryView, rsLp);
        recRow.addView(recTextCol, rtLp);

        clearLocalRecordsBtn = UiComponents.createSmallPill(
                this, "清空记录", p.danger, p.dangerSoft, p.dangerBorder);
        clearLocalRecordsBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmClearAllLocalRecords();
            }
        });
        recRow.addView(clearLocalRecordsBtn);
        clearLocalRecordsRow = recRow;
        cacheCard.addView(recRow);

        col.addView(cacheCard, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        scroll.addView(col);
        return scroll;
    }

    // -------------------------------------------------------------------------
    // UI State Synchronization
    // -------------------------------------------------------------------------

    private void updatePairingUi() {
        boolean paired = (pairingConfig != null);

        if (receiveUnpairedView != null) receiveUnpairedView.setVisibility(paired ? View.GONE : View.VISIBLE);
        if (receivePairedContainer != null) receivePairedContainer.setVisibility(paired ? View.VISIBLE : View.GONE);
        if (settingsUnpairedCard != null) settingsUnpairedCard.setVisibility(paired ? View.GONE : View.VISIBLE);
        if (settingsPairedCard != null) settingsPairedCard.setVisibility(paired ? View.VISIBLE : View.GONE);

        if (paired) {
            if (settingsHostView != null) {
                settingsHostView.setText("电脑 · " + pairingConfig.getIp());
            }
            if (settingsCodeView != null) {
                settingsCodeView.setText("校验码 " + pairingConfig.getShortFingerprint());
            }
        } else {
            lastConnectedElapsedMs = 0L;
            lastNetworkError = false;
            lastAuthError = false;
            hideErrorBanner();
            if (multiSelectMode) {
                exitMultiSelect();
            }
            if (searchVisible) {
                toggleSearchBar(false);
            }
            if (attachPanelVisible) {
                toggleAttachPanel(false);
            }
        }

        updateConnectionPill();
        updateTopBarForTab();
        updateBottomBarsVisibility();
        syncWatchUiState();
        updateCacheSummary();
        AutoSave.refreshSettingsView();
        applyFilterAndRefreshAdapter(false);
    }

    private void syncWatchUiState() {
        if (watchSwitch == null || watchSubtitleView == null) {
            return;
        }
        UiKit.Palette p = UiKit.palette(this);
        boolean running = WatchService.isRunning();
        updatingSwitch = true;
        watchSwitch.setChecked(running);
        updatingSwitch = false;
        if (running) {
            String status = WatchService.getLastStatusText();
            watchSubtitleView.setText("运行中 · " + status);
            watchSubtitleView.setTextColor(p.success);
            if (pairingConfig != null && status != null) {
                if (status.contains("安全校验失败")) {
                    lastAuthError = true;
                    lastNetworkError = false;
                    updateConnectionPill();
                } else if (status.contains("断开") || status.contains("中断") || status.contains("异常")) {
                    lastNetworkError = true;
                    lastAuthError = false;
                    updateConnectionPill();
                }
            }
        } else {
            watchSubtitleView.setText("锁屏时自动接收并通知提醒");
            watchSubtitleView.setTextColor(p.textSecondary);
        }
    }

    private void reloadHiddenIds() {
        hiddenItemIds.clear();
        revokedItemIds.clear();
        if (pairingConfig != null) {
            String cert = pairingConfig.getCertSha256Hex();
            hiddenItemIds.addAll(LocalStore.loadHiddenIds(this, cert));
            revokedItemIds.addAll(LocalStore.loadRevokedIds(this, cert));
        }
    }

    private int countVisibleMessages() {
        int n = 0;
        for (int i = 0; i < allMessages.size(); i++) {
            ChatMessage m = allMessages.get(i);
            if (!m.hidden && !(m.isIncoming() && hiddenItemIds.contains(m.id))) {
                n++;
            }
        }
        return n;
    }

    private void updateLocalRecordsRow() {
        boolean paired = (pairingConfig != null);
        if (clearLocalRecordsDivider != null) {
            clearLocalRecordsDivider.setVisibility(paired ? View.VISIBLE : View.GONE);
        }
        if (clearLocalRecordsRow != null) {
            clearLocalRecordsRow.setVisibility(paired ? View.VISIBLE : View.GONE);
        }
        if (!paired) {
            return;
        }
        int visible = countVisibleMessages();
        if (localRecordsSummaryView != null) {
            localRecordsSummaryView.setText(visible > 0
                    ? ("当前显示 " + visible + " 条收发记录 · 仅隐藏，不删文件")
                    : "本机聊天记录为空（主文件夹文件不受影响）");
        }
        if (clearLocalRecordsBtn != null) {
            clearLocalRecordsBtn.setAlpha(visible > 0 ? 1f : 0.45f);
        }
    }

    private void reloadChatFromStore(boolean initialLoad) {
        reloadHiddenIds();
        allMessages.clear();
        if (pairingConfig != null) {
            String cert = pairingConfig.getCertSha256Hex();
            List<TransferItem> cached = LocalStore.loadItems(this);
            if (!cached.isEmpty()) {
                ChatStore.mergeIncoming(this, cert, cached, revokedItemIds, AutoSave.savedChecker(this, cert), false);
            }
            List<ChatMessage> loaded = ChatStore.loadVisible(this, cert, hiddenItemIds);
            for (ChatMessage m : loaded) {
                long[] prog = liveOutgoingProgress.get(m.id);
                if (prog != null && m.isSending()) {
                    m.progressDone = prog[0];
                    m.progressTotal = prog[1];
                }
            }
            allMessages.addAll(loaded);
        }
        boolean scrollBottom = initialLoad && !hasScrolledInitialBottom && !allMessages.isEmpty();
        if (scrollBottom) {
            hasScrolledInitialBottom = true;
        }
        applyFilterAndRefreshAdapter(scrollBottom);
        updateCacheSummary();
    }

    private void applyFilterAndRefreshAdapter(final boolean scrollToBottom) {
        filteredMessages.clear();
        String q = searchQuery.toLowerCase(Locale.ROOT);
        int visibleTotal = 0;
        for (int i = 0; i < allMessages.size(); i++) {
            ChatMessage m = allMessages.get(i);
            if (m.hidden || (m.isIncoming() && hiddenItemIds.contains(m.id))) {
                continue;
            }
            visibleTotal++;
            if (currentFilter == FILTER_IMAGE && !m.isImage()) {
                continue;
            }
            if (currentFilter == FILTER_TEXT && !m.isText()) {
                continue;
            }
            if (currentFilter == FILTER_FILE && !m.isFile()) {
                continue;
            }
            if (!q.isEmpty()) {
                String name = m.getDisplayName().toLowerCase(Locale.ROOT);
                String textBody = m.isText()
                        ? (m.textBody != null ? m.textBody : textMemoryCache.get(m.id))
                        : null;
                boolean matchName = name.contains(q);
                boolean matchBody = textBody != null && textBody.toLowerCase(Locale.ROOT).contains(q);
                if (!matchName && !matchBody) {
                    continue;
                }
            }
            filteredMessages.add(m);
        }

        if (multiSelectMode) {
            Set<String> valid = new HashSet<>();
            for (ChatMessage m : filteredMessages) valid.add(m.id);
            selectedIds.retainAll(valid);
            updateSelectionUi();
        }

        updateFilterChipStyles();
        updateLocalRecordsRow();
        if (emptyStateHolder != null) {
            if (pairingConfig != null && filteredMessages.isEmpty()) {
                emptyStateHolder.root.setVisibility(View.VISIBLE);
                if (visibleTotal == 0) {
                    emptyStateHolder.bind(
                            this, UiArt.ART_EMPTY_INBOX,
                            "开始与电脑互传",
                            "在下方输入文字、点「+」发图片或文件，\n电脑端发来的内容也会按时间出现在这里",
                            "立即刷新", v -> refreshList(true),
                            null, null);
                } else {
                    emptyStateHolder.bind(
                            this, UiArt.ART_EMPTY_SEARCH,
                            "没有找到匹配项",
                            "试试切换分类或修改搜索关键词",
                            "清除筛选", v -> {
                                currentFilter = FILTER_ALL;
                                if (searchInput != null) {
                                    searchInput.setText("");
                                }
                                updateFilterChipStyles();
                                applyFilterAndRefreshAdapter(false);
                            },
                            null, null);
                }
            } else {
                emptyStateHolder.root.setVisibility(View.GONE);
            }
        }
        if (chatAdapter != null) {
            chatAdapter.notifyDataSetChanged();
        }
        if (scrollToBottom && chatListView != null && chatAdapter != null && chatAdapter.getCount() > 0) {
            chatListView.post(() -> {
                if (chatListView != null && chatAdapter != null && chatAdapter.getCount() > 0) {
                    chatListView.setSelection(chatAdapter.getCount() - 1);
                }
            });
        }
    }

    private void updateCacheSummary() {
        if (cacheSummaryView == null || previewExecutor.isShutdown()) {
            return;
        }
        final int itemCount = allMessages.size();
        final Context app = getApplicationContext();
        previewExecutor.execute(new Runnable() {
            @Override
            public void run() {
                final long previewBytes = dirSize(LocalStore.getPreviewDir(app)) + dirSize(getTextCacheDir());
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (cacheSummaryView == null || isFinishing() || isDestroyed()) {
                            return;
                        }
                        cacheSummaryView.setText("已缓存 " + itemCount + " 条记录 · 预览占用 "
                                + TransferItem.formatSize(previewBytes));
                    }
                });
            }
        });
    }

    private void showErrorBanner(String msg, boolean isAuthOrCert) {
        lastAuthError = isAuthOrCert;
        lastNetworkError = !isAuthOrCert;
        updateConnectionPill();
        if (errorBannerView == null) {
            return;
        }
        UiKit.Palette p = UiKit.palette(this);
        if (isAuthOrCert) {
            errorBannerView.setText(msg + " · 点此重新配对");
            errorBannerView.setTextColor(p.danger);
            errorBannerView.setBackground(UiKit.roundedRect(this, p.dangerSoft, p.dangerBorder, 13));
            errorBannerView.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    showRebindChoices();
                }
            });
        } else {
            String hint = allMessages.isEmpty() ? msg : "暂未连上电脑，当前显示本机缓存 · 点此重试";
            errorBannerView.setText(hint);
            errorBannerView.setTextColor(p.amber);
            errorBannerView.setBackground(UiKit.roundedRect(this, p.amberSoft, p.amberBorder, 13));
            errorBannerView.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    refreshList(true);
                }
            });
        }
        errorBannerView.setVisibility(View.VISIBLE);
    }

    private void hideErrorBanner() {
        lastNetworkError = false;
        lastAuthError = false;
        updateConnectionPill();
        if (errorBannerView != null) {
            errorBannerView.setVisibility(View.GONE);
        }
    }

    // -------------------------------------------------------------------------
    // Pairing, Rebind, Unbind
    // -------------------------------------------------------------------------

    private void launchScanner() {
        startActivityForResult(new Intent(this, ScanActivity.class), REQ_SCAN_QR);
    }

    private void showRebindChoices() {
        new AlertDialog.Builder(this, UiKit.dialogTheme(this))
                .setTitle("配对电脑")
                .setItems(new String[]{"扫描二维码", "手动输入配对码"}, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which == 0) {
                            launchScanner();
                        } else {
                            showImportLongCodeDialog();
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showImportLongCodeDialog() {
        UiKit.Palette p = UiKit.palette(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(UiKit.dp(this, 20), UiKit.dp(this, 12), UiKit.dp(this, 20), UiKit.dp(this, 4));

        TextView tip = new TextView(this);
        tip.setText("粘贴电脑端复制的配对码即可完成配对。");
        tip.setTextColor(p.textSecondary);
        tip.setTextSize(13);
        content.addView(tip);

        final EditText input = new EditText(this);
        input.setHint("pl1:192.168.x.x:43786:...");
        input.setHintTextColor(p.textMuted);
        input.setTextColor(p.textPrimary);
        input.setTextSize(13);
        input.setMinLines(3);
        input.setMaxLines(5);
        input.setGravity(Gravity.TOP | Gravity.START);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setBackground(UiKit.roundedRect(this, p.inputBg, p.border, 12));
        input.setPadding(UiKit.dp(this, 12), UiKit.dp(this, 10), UiKit.dp(this, 12), UiKit.dp(this, 10));
        LinearLayout.LayoutParams inLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        inLp.topMargin = UiKit.dp(this, 12);
        content.addView(input, inLp);

        final TextView errText = new TextView(this);
        errText.setTextColor(p.danger);
        errText.setTextSize(12);
        errText.setVisibility(View.GONE);
        LinearLayout.LayoutParams errLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        errLp.topMargin = UiKit.dp(this, 8);
        content.addView(errText, errLp);

        final AlertDialog dialog = new AlertDialog.Builder(this, UiKit.dialogTheme(this))
                .setTitle("输入配对码")
                .setView(content)
                .setNeutralButton("粘贴", null)
                .setNegativeButton("取消", null)
                .setPositiveButton("配对", null)
                .create();

        dialog.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override
            public void onShow(DialogInterface d) {
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        String clip = readClipboardText();
                        if (clip != null && !clip.trim().isEmpty()) {
                            input.setText(clip.trim());
                            input.setSelection(input.getText().length());
                            errText.setVisibility(View.GONE);
                        } else {
                            toast("剪贴板中没有文本");
                        }
                    }
                });
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        String raw = input.getText().toString();
                        try {
                            PairingConfig parsed = PairingConfig.parse(raw);
                            applyNewPairing(parsed);
                            dialog.dismiss();
                        } catch (IllegalArgumentException e) {
                            errText.setText(e.getMessage());
                            errText.setVisibility(View.VISIBLE);
                        }
                    }
                });
            }
        });
        dialog.show();
    }

    private void applyNewPairing(PairingConfig newConfig) {
        PairingConfig oldConfig = pairingConfig;
        try {
            LocalStore.savePairing(this, newConfig);
        } catch (IOException e) {
            toast("保存配对信息失败，保留原配对");
            return;
        }
        if (oldConfig != null && !oldConfig.getCertSha256Hex().equals(newConfig.getCertSha256Hex())) {
            AutoSave.reset(this);
        }
        if (WatchService.isRunning()) {
            WatchService.stopWatch(this);
        }
        cancelActiveTransfer();
        clearPreviewCachesOnly();
        LocalStore.clearCachedDataOnly(this);
        pairingConfig = newConfig;
        lastConnectedElapsedMs = 0L;
        lastNetworkError = false;
        lastAuthError = false;
        hasScrolledInitialBottom = false;
        currentFilter = FILTER_ALL;
        searchQuery = "";
        WatchService.updateKnownLatestId("");
        reloadChatFromStore(true);
        updatePairingUi();
        selectTab(TAB_CHAT);
        toast("已配对电脑 " + newConfig.getIp());
        refreshList(true);
    }

    private void confirmUnbind() {
        new AlertDialog.Builder(this, UiKit.dialogTheme(this))
                .setTitle("解除配对")
                .setMessage("解除后将清除配对信息与缓存记录，并停止锁屏接收。主文件夹里已保存的文件不会被删除。")
                .setNegativeButton("取消", null)
                .setPositiveButton("确认解除", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        AutoSave.reset(MainActivity.this);
                        WatchService.stopWatch(MainActivity.this);
                        cancelActiveTransfer();
                        clearPreviewCachesOnly();
                        LocalStore.clearPairingAndData(MainActivity.this);
                        ChatStore.clearAll(MainActivity.this);
                        pairingConfig = null;
                        hiddenItemIds.clear();
                        revokedItemIds.clear();
                        allMessages.clear();
                        filteredMessages.clear();
                        selectedIds.clear();
                        multiSelectMode = false;
                        hasScrolledInitialBottom = false;
                        currentFilter = FILTER_ALL;
                        searchQuery = "";
                        WatchService.updateKnownLatestId("");
                        updatePairingUi();
                        selectTab(TAB_CHAT);
                        toast("已解除配对");
                    }
                })
                .show();
    }

    // -------------------------------------------------------------------------
    // Lock-Screen Receive Service Toggle (Android 13+ POST_NOTIFICATIONS)
    // -------------------------------------------------------------------------

    private void onWatchToggleRequested(boolean enable) {
        if (!enable) {
            WatchService.stopWatch(this);
            syncWatchUiState();
            return;
        }
        if (pairingConfig == null) {
            syncWatchUiState();
            toast("请先配对电脑");
            return;
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            updatingSwitch = true;
            watchSwitch.setChecked(false);
            updatingSwitch = false;
            pendingStartWatchAfterPerm = true;
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_POST_NOTIFICATIONS);
            return;
        }
        startWatchServiceSafely();
    }

    private void startWatchServiceSafely() {
        try {
            WatchService.startWatch(this);
            toast("已开启锁屏接收");
        } catch (RuntimeException e) {
            toast("无法启动后台服务，请检查系统通知与后台运行权限");
        }
        syncWatchUiState();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_POST_NOTIFICATIONS) {
            boolean granted = grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            if (granted && pendingStartWatchAfterPerm) {
                pendingStartWatchAfterPerm = false;
                startWatchServiceSafely();
            } else {
                pendingStartWatchAfterPerm = false;
                syncWatchUiState();
                new AlertDialog.Builder(this, UiKit.dialogTheme(this))
                        .setTitle("需要通知权限")
                        .setMessage("开启锁屏接收需要允许随传发送通知，通知仅提示“收到新内容”，不会展示文件名或文本内容。")
                        .setNegativeButton("暂不开启", null)
                        .setPositiveButton("去设置开启", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                Intent intent = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
                                intent.putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
                                startActivity(intent);
                            }
                        })
                        .show();
            }
        }
    }

    // -------------------------------------------------------------------------
    // History List Refresh & Auto-Refresh
    // -------------------------------------------------------------------------

    private void refreshList(final boolean userInitiated) {
        final PairingConfig cfg = pairingConfig;
        if (cfg == null || isRefreshing) {
            return;
        }
        isRefreshing = true;
        updateConnectionPill();
        if (topRefreshBtn != null) {
            topRefreshBtn.setEnabled(false);
            topRefreshBtn.setAlpha(0.45f);
        }

        listExecutor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    PocketLinkClient client = new PocketLinkClient(cfg);
                    final TransferItem.ListResult resp = client.fetchListWithRevoked();
                    final List<TransferItem> fresh = resp.items;
                    final String cert = cfg.getCertSha256Hex();
                    AckQueue.flush(MainActivity.this, true);
                    if (!LocalStore.saveIfBound(MainActivity.this, cfg, fresh)) {
                        mainHandler.post(() -> {
                            isRefreshing = false;
                            if (topRefreshBtn != null) {
                                topRefreshBtn.setEnabled(true);
                                topRefreshBtn.setAlpha(1f);
                            }
                            if (pairingConfig != null && pairingConfig != cfg) {
                                refreshList(false);
                            } else if (pairingConfig == cfg) {
                                lastConnectedElapsedMs = android.os.SystemClock.elapsedRealtime();
                                hideErrorBanner();
                                if (userInitiated) {
                                    toast("本地缓存保存失败，请检查存储空间");
                                }
                            }
                        });
                        return;
                    }
                    final List<String> newlyRevoked = LocalStore.recordRevokedIds(MainActivity.this, cert, resp.revoked);
                    if (!resp.revoked.isEmpty()) {
                        AutoSave.handleRevokedIds(MainActivity.this, cert, resp.revoked);
                    }
                    Set<String> allRevoked = LocalStore.loadRevokedIds(MainActivity.this, cert);
                    ChatStore.mergeIncoming(MainActivity.this, cert, fresh, allRevoked,
                            AutoSave.savedChecker(MainActivity.this, cert), true);
                    AutoSave.enqueueFromServer(MainActivity.this);
                    if (!fresh.isEmpty()) {
                        WatchService.updateKnownLatestId(fresh.get(0).id);
                    } else {
                        WatchService.updateKnownLatestId("");
                    }
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            isRefreshing = false;
                            if (topRefreshBtn != null) {
                                topRefreshBtn.setEnabled(true);
                                topRefreshBtn.setAlpha(1f);
                            }
                            if (pairingConfig == cfg) {
                                lastConnectedElapsedMs = android.os.SystemClock.elapsedRealtime();
                                hideErrorBanner();
                                if (!newlyRevoked.isEmpty()) {
                                    handleRevokedInUi(newlyRevoked);
                                }
                                reloadChatFromStore(!hasScrolledInitialBottom);
                                if (userInitiated) {
                                    toast("已刷新（共 " + countVisibleMessages() + " 条记录）");
                                }
                            }
                        }
                    });
                } catch (final PocketLinkClient.ApiException e) {
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            isRefreshing = false;
                            if (topRefreshBtn != null) {
                                topRefreshBtn.setEnabled(true);
                                topRefreshBtn.setAlpha(1f);
                            }
                            if (pairingConfig == cfg) {
                                showErrorBanner(e.getMessage(), e.isAuthError() || e.isCertError());
                                if (userInitiated) {
                                    toast(e.getMessage());
                                }
                            }
                        }
                    });
                }
            }
        });
    }

    private void handleRevokedInUi(List<String> newlyRevoked) {
        if (newlyRevoked == null || newlyRevoked.isEmpty()) return;
        String activeId = activeTransferItemId.get();
        for (String id : newlyRevoked) {
            revokedItemIds.add(id);
            if (AutoSave.savedUri(this, id) == null) {
                thumbCache.remove(id);
                textMemoryCache.remove(id);
                failedPreviews.add(id);
                if (id.equals(activeId)) {
                    cancelActiveTransfer();
                    toast("电脑端已撤回该内容，已取消当前下载");
                }
            }
        }
    }

    private void loadOutgoingThumbAsync(final ChatMessage msg, final ImageView targetView, final View placeholderView) {
        final String key = msg.id;
        Bitmap mem = thumbCache.get(key);
        if (mem != null && !mem.isRecycled()) {
            targetView.setImageBitmap(mem);
            targetView.setVisibility(View.VISIBLE);
            placeholderView.setVisibility(View.GONE);
            return;
        }
        targetView.setImageDrawable(null);
        targetView.setVisibility(View.INVISIBLE);
        placeholderView.setVisibility(View.VISIBLE);
        if (msg.localUri == null || msg.localUri.isEmpty() || failedPreviews.contains(key) || !inFlightPreviews.add(key)) {
            return;
        }
        final Uri uri = Uri.parse(msg.localUri);
        previewExecutor.execute(() -> {
            Bitmap bmp = null;
            try {
                bmp = decodeDownsampledBitmapFromUri(uri, 640);
                if (bmp != null) {
                    thumbCache.put(key, bmp);
                } else {
                    failedPreviews.add(key);
                }
            } catch (Exception ignored) {
                failedPreviews.add(key);
            } finally {
                inFlightPreviews.remove(key);
            }
            final Bitmap result = bmp;
            mainHandler.post(() -> {
                if (result != null && key.equals(targetView.getTag())) {
                    targetView.setImageBitmap(result);
                    targetView.setVisibility(View.VISIBLE);
                    placeholderView.setVisibility(View.GONE);
                }
            });
        });
    }

    private void loadOutgoingTextAsync(final ChatMessage msg, final TextView previewTv) {
        UiKit.Palette p = UiKit.palette(this);
        if (msg.textBody != null && !msg.textBody.isEmpty()) {
            previewTv.setText(msg.textBody);
            previewTv.setTextColor(p.bubbleOutText);
            return;
        }
        String mem = textMemoryCache.get(msg.id);
        if (mem != null) {
            previewTv.setText(mem);
            previewTv.setTextColor(p.bubbleOutText);
            return;
        }
        if (!msg.textOffloaded) {
            previewTv.setText("");
            previewTv.setTextColor(p.bubbleOutText);
            return;
        }
        previewTv.setText("正在读取文字…");
        previewTv.setTextColor(p.textMuted);
        if (!inFlightPreviews.add(msg.id)) return;
        previewExecutor.execute(() -> {
            String text = null;
            try {
                text = ChatStore.readOutgoingText(MainActivity.this, msg);
                if (text != null) textMemoryCache.put(msg.id, text);
            } finally {
                inFlightPreviews.remove(msg.id);
            }
            final String loaded = text;
            mainHandler.post(() -> {
                if (msg.id.equals(previewTv.getTag())) {
                    previewTv.setText(loaded != null ? loaded : "文字内容不可用");
                    previewTv.setTextColor(loaded != null ? UiKit.palette(MainActivity.this).bubbleOutText
                            : UiKit.palette(MainActivity.this).textMuted);
                }
            });
        });
    }

    // -------------------------------------------------------------------------
    // Inline Preview Loading (Images & Text, Offline-First via AutoSave + Cache)
    // -------------------------------------------------------------------------

    private void loadImageThumbAsync(final TransferItem item, final ImageView targetView, final View placeholderView) {
        final String id = item.id;
        Bitmap mem = thumbCache.get(id);
        if (mem != null && !mem.isRecycled()) {
            targetView.setImageBitmap(mem);
            targetView.setVisibility(View.VISIBLE);
            placeholderView.setVisibility(View.GONE);
            return;
        }

        targetView.setImageDrawable(null);
        targetView.setVisibility(View.INVISIBLE);
        placeholderView.setVisibility(View.VISIBLE);

        if (failedPreviews.contains(id) || !inFlightPreviews.add(id)) {
            return;
        }
        final PairingConfig cfg = pairingConfig;
        if (revokedItemIds.contains(id) && AutoSave.savedUri(this, id) == null) {
            inFlightPreviews.remove(id);
            return;
        }
        previewExecutor.execute(new Runnable() {
            @Override
            public void run() {
                Bitmap bmp = null;
                try {
                    Uri saved = AutoSave.savedUri(MainActivity.this, id);
                    if (saved != null) {
                        bmp = decodeDownsampledBitmapFromUri(saved, 720);
                    }
                    if (bmp == null) {
                        File cacheFile = LocalStore.getPreviewFile(MainActivity.this, id);
                        Object lock = previewFileLocks.computeIfAbsent(id, k -> new Object());
                        synchronized (lock) {
                            if (cacheFile.isFile() && (item.size <= 0L || cacheFile.length() == item.size)) {
                                bmp = decodeDownsampledBitmap(cacheFile, 720);
                            } else if (cfg != null && item.size > 0L && item.size <= MAX_AUTO_THUMB_BYTES) {
                                PocketLinkClient client = new PocketLinkClient(cfg);
                                client.downloadToFile(id, cacheFile, item.size, null, null, null);
                                LocalStore.trimPreviewCache(MainActivity.this);
                                bmp = decodeDownsampledBitmap(cacheFile, 720);
                            }
                        }
                    }
                    if (bmp != null) {
                        thumbCache.put(id, bmp);
                    } else if (cfg == null || item.size > MAX_AUTO_THUMB_BYTES) {
                        // Do not mark permanent failure if simply waiting for network or too large
                    } else {
                        failedPreviews.add(id);
                    }
                } catch (Exception ignored) {
                    // Transient network failure; keep retryable next time
                } finally {
                    inFlightPreviews.remove(id);
                }

                final Bitmap result = bmp;
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (result != null && id.equals(targetView.getTag())) {
                            targetView.setImageBitmap(result);
                            targetView.setVisibility(View.VISIBLE);
                            placeholderView.setVisibility(View.GONE);
                        }
                    }
                });
            }
        });
    }

    private void loadTextPreviewAsync(final TransferItem item, final TextView previewTv) {
        final UiKit.Palette p = UiKit.palette(this);
        final String id = item.id;
        String cached = textMemoryCache.get(id);
        if (cached != null) {
            previewTv.setText(cached);
            previewTv.setTextColor(p.textPrimary);
            return;
        }

        previewTv.setText(item.size > MAX_AUTO_TEXT_PREVIEW_BYTES ? "文字较长，点击查看全文" : "正在加载预览…");
        previewTv.setTextColor(p.textMuted);

        if (item.size > MAX_AUTO_TEXT_PREVIEW_BYTES || failedPreviews.contains(id) || !inFlightPreviews.add(id)) {
            return;
        }
        final PairingConfig cfg = pairingConfig;
        if (revokedItemIds.contains(id) && AutoSave.savedUri(this, id) == null) {
            inFlightPreviews.remove(id);
            return;
        }
        previewExecutor.execute(new Runnable() {
            @Override
            public void run() {
                String text = null;
                try {
                    text = readLocalTextCache(id);
                    if (text == null) {
                        Uri saved = AutoSave.savedUri(MainActivity.this, id);
                        if (saved != null) {
                            text = readUtf8FromUri(saved, (int) MAX_AUTO_TEXT_PREVIEW_BYTES);
                        }
                    }
                    if (text == null && cfg != null) {
                        PocketLinkClient client = new PocketLinkClient(cfg);
                        text = client.downloadText(id, MAX_AUTO_TEXT_PREVIEW_BYTES + 4096L);
                        writeLocalTextCache(id, text);
                    }
                    if (text != null) {
                        textMemoryCache.put(id, text);
                    }
                } catch (Exception ignored) {
                } finally {
                    inFlightPreviews.remove(id);
                }

                final String loaded = text;
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        UiKit.Palette pal = UiKit.palette(MainActivity.this);
                        if (loaded != null && id.equals(previewTv.getTag())) {
                            previewTv.setText(loaded);
                            previewTv.setTextColor(pal.textPrimary);
                        } else if (loaded == null && id.equals(previewTv.getTag())) {
                            previewTv.setText("点击查看文字内容");
                            previewTv.setTextColor(pal.textMuted);
                        }
                    }
                });
            }
        });
    }

    // -------------------------------------------------------------------------
    // Chat Stream Callbacks, Open/Preview, In-Place Menu, Undo & Multi-Select
    // -------------------------------------------------------------------------

    private ChatAdapter.Callbacks createChatCallbacks() {
        return new ChatAdapter.Callbacks() {
            @Override
            public Uri getSavedUri(String itemId) {
                return AutoSave.savedUri(MainActivity.this, itemId);
            }

            @Override
            public String getAutoSaveStatus(String itemId) {
                return AutoSave.status(MainActivity.this, itemId);
            }

            @Override
            public int getAutoSaveProgress(String itemId) {
                return AutoSave.progressPercent(itemId);
            }

            @Override
            public boolean isDownloading(String itemId) {
                return AutoSave.isDownloading(itemId);
            }

            @Override
            public boolean isMultiSelectMode() {
                return multiSelectMode;
            }

            @Override
            public boolean isSelected(String msgId) {
                return selectedIds.contains(msgId);
            }

            @Override
            public void onToggleSelect(ChatMessage msg) {
                toggleSelect(msg);
            }

            @Override
            public void onEnterMultiSelect(ChatMessage msg) {
                enterMultiSelect(msg);
            }

            @Override
            public void onOpenMessage(ChatMessage msg) {
                openMessage(msg);
            }

            @Override
            public void onShowMenu(ChatMessage msg) {
                showMessageMenu(msg, null);
            }

            @Override
            public void onCancelSending(ChatMessage msg) {
                cancelOutgoingMessage(msg);
            }

            @Override
            public void onCancelDownloading(ChatMessage msg) {
                if (msg != null && msg.isIncoming()) {
                    AutoSave.cancelItem(MainActivity.this, msg.id, true);
                    toast("已取消接收");
                }
            }

            @Override
            public void onRetrySending(ChatMessage msg) {
                retryOutgoingMessage(msg);
            }

            @Override
            public void onLoadIncomingText(ChatMessage msg, TextView targetTv) {
                TransferItem it = msg.toTransferItem();
                if (it != null) loadTextPreviewAsync(it, targetTv);
            }

            @Override
            public void onLoadOutgoingText(ChatMessage msg, TextView targetTv) {
                loadOutgoingTextAsync(msg, targetTv);
            }

            @Override
            public void onLoadIncomingThumb(ChatMessage msg, ImageView thumbIv, View placeholder) {
                TransferItem it = msg.toTransferItem();
                if (it != null) loadImageThumbAsync(it, thumbIv, placeholder);
            }

            @Override
            public void onLoadOutgoingThumb(ChatMessage msg, ImageView thumbIv, View placeholder) {
                loadOutgoingThumbAsync(msg, thumbIv, placeholder);
            }
        };
    }

    private ChatMessage findMessageById(String id) {
        if (id == null) return null;
        for (int i = 0; i < allMessages.size(); i++) {
            ChatMessage m = allMessages.get(i);
            if (id.equals(m.id)) return m;
        }
        return null;
    }

    private void openMessage(final ChatMessage msg) {
        if (msg == null) return;
        if (msg.isIncoming()) {
            if (msg.isRevoked() && AutoSave.savedUri(this, msg.id) == null) {
                toast("电脑端已撤回此内容");
                return;
            }
            TransferItem it = msg.toTransferItem();
            if (it == null) return;
            if (msg.isImage()) {
                if (AutoSave.savedUri(this, it.id) != null) {
                    previewSavedItem(it);
                } else if (ChatMessage.STATUS_GONE.equals(msg.status)) {
                    openImagePreview(it);
                } else {
                    openImagePreview(it);
                }
                return;
            }
            if (msg.isText()) {
                openTextItem(it, false);
                return;
            }
            if (ChatMessage.STATUS_GONE.equals(msg.status) && AutoSave.savedUri(this, it.id) == null) {
                toast("电脑端已清理且手机未保存此文件");
                return;
            }
            openItem(it);
            return;
        }

        // Outgoing (Phone -> PC)
        if (msg.isText()) {
            String cached = msg.textBody != null ? msg.textBody : textMemoryCache.get(msg.id);
            if (cached != null) {
                showOutgoingTextViewerDialog(msg, cached);
                return;
            }
            previewExecutor.execute(() -> {
                final String loaded = ChatStore.readOutgoingText(MainActivity.this, msg);
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (loaded != null) {
                        textMemoryCache.put(msg.id, loaded);
                        showOutgoingTextViewerDialog(msg, loaded);
                    } else {
                        toast("无法读取该文字内容");
                    }
                });
            });
            return;
        }
        if (msg.localUri != null && !msg.localUri.isEmpty()) {
            final Uri uri = Uri.parse(msg.localUri);
            LocalFiles.MenuActions actions = new LocalFiles.MenuActions() {
                @Override
                public void onDelete(Uri u) {
                    // External sender originals are never deleted from here.
                }

                @Override
                public void onMore(Runnable dismissViewer) {
                    showMessageMenu(msg, dismissViewer);
                }
            };
            LocalFiles.preview(this, uri, msg.getDisplayName(), msg.kind, Math.max(0L, msg.size), actions);
        } else {
            toast("无法定位本机原文件");
        }
    }

    /** Default click for incoming items: save to the home folder if needed, then preview/open. */
    private void openItem(final TransferItem item) {
        if (item == null) {
            return;
        }
        if (item.isText()) {
            openTextItem(item, false);
            return;
        }
        if (revokedItemIds.contains(item.id) && AutoSave.savedUri(this, item.id) == null) {
            toast("电脑端已撤回此内容");
            return;
        }
        if (pairingConfig == null && AutoSave.savedUri(this, item.id) == null) {
            toast("请先配对电脑");
            return;
        }
        AutoSave.saveNowAndOpen(this, item, () -> previewSavedItem(item));
    }

    private void previewSavedItem(final TransferItem item) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        Uri uri = AutoSave.savedUri(this, item.id);
        if (uri == null) {
            toast("文件尚未保存");
            return;
        }
        if (chatAdapter != null) {
            chatAdapter.notifyDataSetChanged();
        }
        ChatMessage existing = findMessageById(item.id);
        final ChatMessage msg = existing != null ? existing : ChatMessage.fromTransferItem(item);
        LocalFiles.MenuActions viewerActions = new LocalFiles.MenuActions() {
            @Override
            public void onDelete(Uri u) {
                confirmDeleteFileAndRecordSingle(msg, null);
            }

            @Override
            public void onMore(Runnable dismissViewer) {
                showMessageMenu(msg, dismissViewer);
            }
        };
        LocalFiles.preview(this, uri, AutoSaveWriter.safeName(item), item.kind, item.size, viewerActions);
    }

    /** Unified in-place menu for both chat cards (⋮) and preview dialogs. */
    private void showMessageMenu(final ChatMessage msg, final Runnable dismissViewer) {
        if (msg == null || isFinishing() || isDestroyed()) return;
        final List<String> labels = new ArrayList<>();
        final List<Runnable> actions = new ArrayList<>();

        if (msg.isIncoming()) {
            final TransferItem item = msg.toTransferItem();
            final Uri savedUri = AutoSave.savedUri(this, msg.id);
            final boolean isRevokedUnsaved = msg.isRevoked() && savedUri == null;
            final boolean isGoneUnsaved = ChatMessage.STATUS_GONE.equals(msg.status) && savedUri == null;

            if (!isRevokedUnsaved && item != null) {
                if (msg.isText()) {
                    labels.add("复制文字");
                    actions.add(() -> openTextItem(item, true));
                    labels.add("查看全文");
                    actions.add(() -> {
                        if (dismissViewer != null) dismissViewer.run();
                        openTextItem(item, false);
                    });
                } else {
                    if (dismissViewer == null && !isGoneUnsaved) {
                        labels.add("打开 / 预览");
                        actions.add(() -> openMessage(msg));
                    }
                    if (!isGoneUnsaved || savedUri != null) {
                        labels.add("用其他应用打开");
                        actions.add(() -> AutoSave.saveNowAndOpen(this, item, () -> {
                            Uri u = AutoSave.savedUri(this, item.id);
                            if (u != null) LocalFiles.openExternal(this, u, AutoSaveWriter.safeName(item), item.kind, true);
                        }));
                        labels.add("分享");
                        actions.add(() -> AutoSave.saveNowAndOpen(this, item, () -> {
                            Uri u = AutoSave.savedUri(this, item.id);
                            if (u != null) LocalFiles.share(this, u, AutoSaveWriter.safeName(item), item.kind);
                        }));
                        labels.add("另存为…");
                        actions.add(() -> promptSaveItem(item));
                    }
                }
                if (AutoSave.isDownloading(msg.id)) {
                    labels.add("取消接收");
                    actions.add(() -> {
                        AutoSave.cancelItem(this, msg.id, true);
                        toast("已取消接收");
                    });
                }
            }

            if (dismissViewer == null) {
                labels.add("多选");
                actions.add(() -> enterMultiSelect(msg));
            }
            labels.add("删除记录（保留文件）");
            actions.add(() -> {
                if (dismissViewer != null) dismissViewer.run();
                hideMessagesWithUndo(Collections.singletonList(msg), false);
            });
            if (savedUri != null && AutoSave.canDeleteSavedById(this, msg.id)) {
                labels.add("删除本机文件并清除记录");
                actions.add(() -> confirmDeleteFileAndRecordSingle(msg, dismissViewer));
            }
        } else {
            // Outgoing (Phone -> PC): NEVER delete external sender originals; NO remote recall after sent.
            if (msg.isText()) {
                labels.add("复制文字");
                actions.add(() -> {
                    String t = msg.textBody != null ? msg.textBody : textMemoryCache.get(msg.id);
                    if (t != null) {
                        copyToClipboard(t);
                    } else {
                        previewExecutor.execute(() -> {
                            final String loaded = ChatStore.readOutgoingText(MainActivity.this, msg);
                            mainHandler.post(() -> {
                                if (loaded != null) copyToClipboard(loaded);
                                else toast("无法读取文字内容");
                            });
                        });
                    }
                });
                if (dismissViewer == null) {
                    labels.add("查看全文");
                    actions.add(() -> openMessage(msg));
                }
            } else if (dismissViewer == null && msg.localUri != null && !msg.localUri.isEmpty()) {
                labels.add("打开原文件预览");
                actions.add(() -> openMessage(msg));
            }
            if (msg.isSending()) {
                labels.add("取消发送");
                actions.add(() -> cancelOutgoingMessage(msg));
            } else if (!msg.isSent()) {
                labels.add("重试发送");
                actions.add(() -> retryOutgoingMessage(msg));
            }
            if (dismissViewer == null) {
                labels.add("多选");
                actions.add(() -> enterMultiSelect(msg));
            }
            labels.add("删除记录（不删原件）");
            actions.add(() -> {
                if (dismissViewer != null) dismissViewer.run();
                hideMessagesWithUndo(Collections.singletonList(msg), false);
            });
        }

        new AlertDialog.Builder(this, UiKit.dialogTheme(this))
                .setTitle(msg.isText() ? "文字消息" : msg.getDisplayName())
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    if (which >= 0 && which < actions.size()) {
                        actions.get(which).run();
                    }
                })
                .show();
    }

    private void showItemMenu(final TransferItem item) {
        if (item == null) return;
        ChatMessage existing = findMessageById(item.id);
        showMessageMenu(existing != null ? existing : ChatMessage.fromTransferItem(item), null);
    }

    // -------------------------------------------------------------------------
    // Hide Records (Default Delete) + 5-Second Undo
    // -------------------------------------------------------------------------

    private void hideMessagesWithUndo(final List<ChatMessage> targets, final boolean fromClearAll) {
        final PairingConfig cfg = pairingConfig;
        if (cfg == null || targets == null || targets.isEmpty()) return;
        commitPendingUndoAndHideBar();

        final String cert = cfg.getCertSha256Hex();
        final List<String> inIds = new ArrayList<>();
        final List<String> outIds = new ArrayList<>();
        final List<String> allIds = new ArrayList<>();
        for (ChatMessage m : targets) {
            if (m == null) continue;
            allIds.add(m.id);
            if (m.isIncoming()) inIds.add(m.id);
            else outIds.add(m.id);
        }
        if (allIds.isEmpty()) return;

        previewExecutor.execute(() -> {
            boolean ok = true;
            if (!inIds.isEmpty()) {
                ok = LocalStore.hideItemIds(MainActivity.this, cert, inIds);
            }
            if (ok) {
                ok = ChatStore.setHidden(MainActivity.this, cert, allIds, true);
            }
            final boolean persisted = ok;
            mainHandler.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (!persisted) {
                    toast("删除本机记录失败，请检查存储空间");
                    return;
                }
                if (pairingConfig == null || !cert.equals(pairingConfig.getCertSha256Hex())) {
                    return;
                }
                hiddenItemIds.addAll(inIds);
                reloadChatFromStore(false);

                undoCert = cert;
                undoInIds.clear();
                undoInIds.addAll(inIds);
                undoOutIds.clear();
                undoOutIds.addAll(outIds);
                if (undoBarText != null) {
                    undoBarText.setText(fromClearAll
                            ? ("已清空 " + allIds.size() + " 条记录（文件与传输已保留）")
                            : (allIds.size() == 1
                                    ? "已删除记录（文件与传输已保留）"
                                    : ("已删除 " + allIds.size() + " 条记录（文件与传输已保留）")));
                }
                if (undoBarView != null) {
                    undoBarView.setVisibility(View.VISIBLE);
                }
                mainHandler.removeCallbacks(undoExpireRunnable);
                mainHandler.postDelayed(undoExpireRunnable, UNDO_TIMEOUT_MS);
            });
        });
    }

    private void performUndoHide() {
        mainHandler.removeCallbacks(undoExpireRunnable);
        if (undoBarView != null) {
            undoBarView.setVisibility(View.GONE);
        }
        final String cert = undoCert;
        if (cert == null || (undoInIds.isEmpty() && undoOutIds.isEmpty())) {
            undoCert = null;
            return;
        }
        final List<String> inIds = new ArrayList<>(undoInIds);
        final List<String> allIds = new ArrayList<>(undoInIds);
        allIds.addAll(undoOutIds);
        undoCert = null;
        undoInIds.clear();
        undoOutIds.clear();

        previewExecutor.execute(() -> {
            if (!inIds.isEmpty()) {
                LocalStore.unhideItemIds(MainActivity.this, cert, inIds);
            }
            ChatStore.setHidden(MainActivity.this, cert, allIds, false);
            mainHandler.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (pairingConfig != null && cert.equals(pairingConfig.getCertSha256Hex())) {
                    hiddenItemIds.removeAll(inIds);
                    reloadChatFromStore(false);
                    toast("已撤销删除");
                }
            });
        });
    }

    private void commitPendingUndoAndHideBar() {
        mainHandler.removeCallbacks(undoExpireRunnable);
        if (undoBarView != null) {
            undoBarView.setVisibility(View.GONE);
        }
        final String cert = undoCert;
        final List<String> outToPurge = new ArrayList<>(undoOutIds);
        undoCert = null;
        undoInIds.clear();
        undoOutIds.clear();
        if (cert != null && !outToPurge.isEmpty()) {
            previewExecutor.execute(() -> ChatStore.purgeHiddenOutgoing(MainActivity.this, cert, outToPurge));
        }
    }

    private void confirmClearAllLocalRecords() {
        if (pairingConfig == null) {
            toast("请先配对电脑");
            return;
        }
        final List<ChatMessage> visible = new ArrayList<>();
        for (int i = 0; i < allMessages.size(); i++) {
            ChatMessage m = allMessages.get(i);
            if (!m.hidden && !(m.isIncoming() && hiddenItemIds.contains(m.id))) {
                visible.add(m);
            }
        }
        if (visible.isEmpty()) {
            toast("当前没有可清空的本机记录");
            return;
        }
        new AlertDialog.Builder(this, UiKit.dialogTheme(this))
                .setTitle("清空本机记录")
                .setMessage("只隐藏手机上的全部 " + visible.size()
                        + " 条收发记录，绝不删除任何本地文件或发件原件，也不影响电脑端记录与进行中的传输。")
                .setNegativeButton("取消", null)
                .setPositiveButton("清空记录", (d, w) -> hideMessagesWithUndo(visible, true))
                .show();
    }

    // -------------------------------------------------------------------------
    // Delete Local File AND Clear Record (Explicit Two-Step Confirmation)
    // -------------------------------------------------------------------------

    private void confirmDeleteFileAndRecordSingle(final ChatMessage msg, final Runnable dismissViewer) {
        if (msg == null || !msg.isIncoming() || msg.externalSource) {
            toast("受保护的发件原件不能通过此操作删除");
            return;
        }
        if (!AutoSave.canDeleteSavedById(this, msg.id)) {
            toast("此记录没有可删除的随传本机保存文件");
            return;
        }
        TransferItem it = msg.toTransferItem();
        final String displayName = it != null ? AutoSaveWriter.safeName(it) : msg.getDisplayName();
        showCancelFocusedDialog(
                "删除本机文件并清除记录",
                "将永久删除手机上由随传保存的本机文件「" + displayName
                        + "」，并在删除成功后按记录 ID 清除本条记录（重启不回流）。\n\n"
                        + "• 不会删除外部发件原件、其他同名文件或电脑端文件。\n"
                        + "• 若文件删除失败，本条记录将被保留。\n"
                        + "• 此操作不可撤销。",
                "继续",
                () -> showCancelFocusedDialog(
                        "再次确认永久删除",
                        "此操作无法撤销！确定永久删除本机文件「" + displayName + "」并清除本条记录吗？",
                        "确认永久删除",
                        () -> {
                            if (dismissViewer != null) dismissViewer.run();
                            executeDeleteFileAndRecordBatch(Collections.singletonList(msg));
                        }));
    }

    private void confirmMultiDeleteFilesAndRecords() {
        List<ChatMessage> selected = getSelectedMessages();
        if (selected.isEmpty()) return;
        final DeleteGuard.BatchPlan plan = DeleteGuard.planBatchDelete(selected,
                m -> AutoSave.canDeleteSavedById(MainActivity.this, m.id));
        if (plan.deletable.isEmpty()) {
            StringBuilder sb = new StringBuilder("所选 ").append(selected.size()).append(" 项均没有可删除的随传本机文件：");
            if (!plan.protectedOutgoing.isEmpty()) {
                sb.append("\n• ").append(plan.protectedOutgoing.size()).append(" 项为手机发出的原件（受保护，不删除原文件）");
            }
            if (!plan.skippedUnsavedOrUnmanaged.isEmpty()) {
                sb.append("\n• ").append(plan.skippedUnsavedOrUnmanaged.size()).append(" 项未保存或不在随传托管目录内");
            }
            sb.append("\n\n如仅需从列表移除，请使用「删除记录」。");
            new AlertDialog.Builder(this, UiKit.dialogTheme(this))
                    .setTitle("无可删除的本机文件")
                    .setMessage(sb.toString())
                    .setPositiveButton("知道了", null)
                    .show();
            return;
        }
        StringBuilder msg = new StringBuilder();
        msg.append("将永久删除 ").append(plan.deletable.size()).append(" 个由随传保存的本机文件，并按 ID 清除对应记录（重启不回流）。");
        if (!plan.protectedOutgoing.isEmpty()) {
            msg.append("\n• 已保护 ").append(plan.protectedOutgoing.size()).append(" 条本机发出记录的原件（保持原样）。");
        }
        if (!plan.skippedUnsavedOrUnmanaged.isEmpty()) {
            msg.append("\n• 已跳过 ").append(plan.skippedUnsavedOrUnmanaged.size()).append(" 条未保存或非托管文件（保持原样）。");
        }
        msg.append("\n• 仅删除成功的条目会被清除；失败项将保留记录并提示。");
        msg.append("\n• 此操作不可撤销。");

        showCancelFocusedDialog(
                "删除本机文件并清除记录",
                msg.toString(),
                "继续",
                () -> showCancelFocusedDialog(
                        "再次确认永久删除",
                        "此操作无法撤销！确定永久删除这 " + plan.deletable.size() + " 个本机文件并清除对应记录吗？",
                        "确认永久删除",
                        () -> {
                            exitMultiSelect();
                            executeDeleteFileAndRecordBatch(plan.deletable);
                        }));
    }

    private void executeDeleteFileAndRecordBatch(final List<ChatMessage> targets) {
        final PairingConfig cfg = pairingConfig;
        if (cfg == null || targets == null || targets.isEmpty()) return;
        final String cert = cfg.getCertSha256Hex();
        transferExecutor.execute(() -> {
            final List<String> deletedIds = new ArrayList<>();
            int failed = 0;
            String firstFailedName = null;
            for (ChatMessage m : targets) {
                if (m == null || !m.isIncoming() || m.externalSource) {
                    failed++;
                    if (firstFailedName == null && m != null) firstFailedName = m.getDisplayName();
                    continue;
                }
                boolean fileDeleted = AutoSave.deleteSavedById(MainActivity.this, m.id);
                if (fileDeleted) {
                    deletedIds.add(m.id);
                    // Clean preview caches for this deleted incoming item ID only.
                    File pf = new File(LocalStore.getPreviewDir(MainActivity.this), m.id);
                    if (pf.isFile()) pf.delete();
                    File pp = new File(LocalStore.getPreviewDir(MainActivity.this), m.id + ".part");
                    if (pp.isFile()) pp.delete();
                    File tf = getTextCacheFile(m.id);
                    if (tf.isFile()) tf.delete();
                    thumbCache.remove(m.id);
                    textMemoryCache.remove(m.id);
                } else {
                    failed++;
                    if (firstFailedName == null) firstFailedName = m.getDisplayName();
                }
            }
            boolean recordClearOk = true;
            if (!deletedIds.isEmpty()) {
                recordClearOk = LocalStore.hideItemIds(MainActivity.this, cert, deletedIds)
                        && ChatStore.setHidden(MainActivity.this, cert, deletedIds, true);
            }
            final int okCount = deletedIds.size();
            final int failCount = failed;
            final String failName = firstFailedName;
            final boolean cleared = recordClearOk;
            mainHandler.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (pairingConfig != null && cert.equals(pairingConfig.getCertSha256Hex()) && cleared && okCount > 0) {
                    hiddenItemIds.addAll(deletedIds);
                }
                reloadChatFromStore(false);
                if (currentTab == TAB_FILES && filesTab != null) {
                    filesTab.reload();
                }
                if (okCount > 0 && !cleared) {
                    toast("文件已删除，但清除记录索引失败（请检查存储空间）");
                } else if (okCount > 0 && failCount == 0) {
                    toast(okCount == 1 ? "已删除本机文件并清除记录" : ("已删除 " + okCount + " 个本机文件并清除记录"));
                } else if (okCount == 0) {
                    toast("删除失败" + (failName != null ? ("：「" + failName + "」") : "")
                            + "，已保留记录");
                } else {
                    toast("已删除 " + okCount + " 项；" + failCount + " 项删除失败，已保留记录");
                }
            });
        });
    }

    private void showCancelFocusedDialog(String title, String message, String positiveLabel, final Runnable onConfirm) {
        final AlertDialog dlg = new AlertDialog.Builder(this, UiKit.dialogTheme(this))
                .setTitle(title)
                .setMessage(message)
                .setNegativeButton("取消", null)
                .setPositiveButton(positiveLabel, (d, w) -> {
                    if (onConfirm != null) onConfirm.run();
                })
                .create();
        dlg.setOnShowListener(d -> {
            View cancelBtn = dlg.getButton(AlertDialog.BUTTON_NEGATIVE);
            if (cancelBtn != null) cancelBtn.requestFocus();
            android.widget.Button posBtn = dlg.getButton(AlertDialog.BUTTON_POSITIVE);
            if (posBtn != null && positiveLabel != null && positiveLabel.contains("永久删除")) {
                posBtn.setTextColor(UiKit.palette(this).danger);
            }
        });
        dlg.show();
    }

    // -------------------------------------------------------------------------
    // Multi-Select Mode
    // -------------------------------------------------------------------------

    private void enterMultiSelect(ChatMessage initial) {
        if (pairingConfig == null || currentTab != TAB_CHAT) return;
        multiSelectMode = true;
        selectedIds.clear();
        if (initial != null) {
            selectedIds.add(initial.id);
        }
        hideKeyboard(composerInput);
        hideKeyboard(searchInput);
        updateTopBarForTab();
        updateBottomBarsVisibility();
        updateSelectionUi();
        if (chatAdapter != null) {
            chatAdapter.notifyDataSetChanged();
        }
    }

    private void toggleSelect(ChatMessage msg) {
        if (!multiSelectMode || msg == null) return;
        if (!selectedIds.remove(msg.id)) {
            selectedIds.add(msg.id);
        }
        if (selectedIds.isEmpty()) {
            exitMultiSelect();
            return;
        }
        updateSelectionUi();
        if (chatAdapter != null) {
            chatAdapter.notifyDataSetChanged();
        }
    }

    private void exitMultiSelect() {
        multiSelectMode = false;
        selectedIds.clear();
        updateTopBarForTab();
        updateBottomBarsVisibility();
        if (chatAdapter != null) {
            chatAdapter.notifyDataSetChanged();
        }
    }

    private void selectAllOrNoneVisible() {
        if (!multiSelectMode) return;
        boolean allSelected = !filteredMessages.isEmpty() && selectedIds.size() >= filteredMessages.size();
        selectedIds.clear();
        if (!allSelected) {
            for (ChatMessage m : filteredMessages) {
                selectedIds.add(m.id);
            }
        }
        updateSelectionUi();
        if (chatAdapter != null) {
            chatAdapter.notifyDataSetChanged();
        }
    }

    private List<ChatMessage> getSelectedMessages() {
        List<ChatMessage> out = new ArrayList<>();
        for (ChatMessage m : allMessages) {
            if (selectedIds.contains(m.id)) {
                out.add(m);
            }
        }
        return out;
    }

    private void updateSelectionUi() {
        if (selectionCountView != null) {
            selectionCountView.setText("已选 " + selectedIds.size() + " 项");
        }
        if (selDeleteFileBtn != null) {
            int managedCount = 0;
            for (ChatMessage m : allMessages) {
                if (selectedIds.contains(m.id) && m.isIncoming() && !m.externalSource
                        && AutoSave.savedUri(this, m.id) != null) {
                    managedCount++;
                }
            }
            selDeleteFileBtn.setText(managedCount > 0
                    ? ("删文件并清记录 (" + managedCount + ")")
                    : "删文件并清记录");
            selDeleteFileBtn.setAlpha(managedCount > 0 ? 1f : 0.45f);
        }
    }

    private void confirmMultiDeleteRecords() {
        final List<ChatMessage> selected = getSelectedMessages();
        if (selected.isEmpty()) return;
        new AlertDialog.Builder(this, UiKit.dialogTheme(this))
                .setTitle("删除所选记录")
                .setMessage("仅隐藏手机上选中的 " + selected.size()
                        + " 条记录，保留所有本机文件、发件原件及进行中的传输。删除后 5 秒内可撤销。")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除记录", (d, w) -> {
                    exitMultiSelect();
                    hideMessagesWithUndo(selected, false);
                })
                .show();
    }

    private void showOutgoingTextViewerDialog(final ChatMessage msg, final String text) {
        if (isFinishing() || isDestroyed()) return;
        UiKit.Palette p = UiKit.palette(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(this, 20), UiKit.dp(this, 10), UiKit.dp(this, 20), UiKit.dp(this, 6));

        String timeStr = TransferItem.formatTime(msg.time);
        TextView meta = new TextView(this);
        meta.setText(TransferItem.formatSize(Math.max(0L, msg.size))
                + (timeStr.isEmpty() ? "" : (" · " + timeStr))
                + (msg.isSent() ? " · 已发送到电脑" : ""));
        meta.setTextColor(p.textSecondary);
        meta.setTextSize(12);
        box.addView(meta);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackground(UiKit.roundedRect(this, p.inputBg, p.border, 13));
        scroll.setPadding(UiKit.dp(this, 14), UiKit.dp(this, 12), UiKit.dp(this, 14), UiKit.dp(this, 12));
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(this, 290));
        scLp.topMargin = UiKit.dp(this, 10);

        TextView body = new TextView(this);
        body.setText(text);
        body.setTextColor(p.textPrimary);
        body.setTextSize(15);
        body.setLineSpacing(UiKit.dpf(this, 4), 1f);
        body.setTextIsSelectable(true);
        scroll.addView(body);
        box.addView(scroll, scLp);

        final AlertDialog[] holder = new AlertDialog[1];
        AlertDialog dlg = new AlertDialog.Builder(this, UiKit.dialogTheme(this))
                .setTitle("我发送的文字")
                .setView(box)
                .setNeutralButton("更多", (d, w) -> showMessageMenu(msg, null))
                .setNegativeButton("关闭", null)
                .setPositiveButton("一键复制", (d, w) -> copyToClipboard(text))
                .create();
        holder[0] = dlg;
        dlg.show();
    }

    /** 「文件」tab → 发回电脑. */
    private void sendLocalFileToComputer(Uri uri) {
        if (pairingConfig == null) {
            toast("请先配对电脑");
            return;
        }
        List<Uri> list = new ArrayList<>();
        list.add(uri);
        uploadUrisStreaming(list, null);
    }

    private void openTextItem(final TransferItem item, final boolean copyImmediately) {
        String cached = textMemoryCache.get(item.id);
        if (cached != null) {
            if (copyImmediately) {
                copyToClipboard(cached);
            } else {
                showTextViewerDialog(item, cached);
            }
            return;
        }
        final Uri savedUri = AutoSave.savedUri(this, item.id);
        previewExecutor.execute(new Runnable() {
            @Override
            public void run() {
                String local = readLocalTextCache(item.id);
                if (local == null && savedUri != null) {
                    local = readUtf8FromUri(savedUri, (int) (PocketLinkClient.MAX_TEXT_BYTES + 65536L));
                }
                final String found = local;
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing() || isDestroyed()) {
                            return;
                        }
                        if (found != null) {
                            textMemoryCache.put(item.id, found);
                            if (copyImmediately) {
                                copyToClipboard(found);
                            } else {
                                showTextViewerDialog(item, found);
                            }
                            return;
                        }
                        downloadAndOpenTextItem(item, copyImmediately);
                    }
                });
            }
        });
    }

    private void downloadAndOpenTextItem(final TransferItem item, final boolean copyImmediately) {
        final PairingConfig cfg = pairingConfig;
        if (cfg == null) {
            return;
        }
        if (!beginTransfer("读取文字 · " + item.getDisplayName(), item.id)) {
            return;
        }
        transferExecutor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    PocketLinkClient client = new PocketLinkClient(cfg);
                    final String text = client.downloadText(item.id, PocketLinkClient.MAX_TEXT_BYTES + 65536L);
                    writeLocalTextCache(item.id, text);
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            endTransfer();
                            if (isFinishing() || isDestroyed()) {
                                return;
                            }
                            textMemoryCache.put(item.id, text);
                            if (chatAdapter != null) {
                                chatAdapter.notifyDataSetChanged();
                            }
                            if (copyImmediately) {
                                copyToClipboard(text);
                            } else {
                                showTextViewerDialog(item, text);
                            }
                        }
                    });
                } catch (final PocketLinkClient.ApiException e) {
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            endTransfer();
                            if (!isFinishing() && !isDestroyed()) {
                                toast(e.getMessage());
                            }
                        }
                    });
                }
            }
        });
    }

    private void showTextViewerDialog(final TransferItem item, final String text) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        UiKit.Palette p = UiKit.palette(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(this, 20), UiKit.dp(this, 10), UiKit.dp(this, 20), UiKit.dp(this, 6));

        String timeStr = TransferItem.formatTime(item.time);
        TextView meta = new TextView(this);
        meta.setText(TransferItem.formatSize(item.size) + (timeStr.isEmpty() ? "" : (" · " + timeStr)));
        meta.setTextColor(p.textSecondary);
        meta.setTextSize(12);
        box.addView(meta);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackground(UiKit.roundedRect(this, p.inputBg, p.border, 13));
        scroll.setPadding(UiKit.dp(this, 14), UiKit.dp(this, 12), UiKit.dp(this, 14), UiKit.dp(this, 12));
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(this, 290));
        scLp.topMargin = UiKit.dp(this, 10);

        TextView body = new TextView(this);
        body.setText(text);
        body.setTextColor(p.textPrimary);
        body.setTextSize(15);
        body.setLineSpacing(UiKit.dpf(this, 4), 1f);
        body.setTextIsSelectable(true);
        scroll.addView(body);
        box.addView(scroll, scLp);

        new AlertDialog.Builder(this, UiKit.dialogTheme(this))
                .setTitle(item.isText() ? "文字消息" : item.getDisplayName())
                .setView(box)
                .setNeutralButton("更多", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        showItemMenu(item);
                    }
                })
                .setNegativeButton("关闭", null)
                .setPositiveButton("一键复制", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        copyToClipboard(text);
                    }
                })
                .show();
    }

    private void openImagePreview(final TransferItem item) {
        final Uri savedUri = AutoSave.savedUri(this, item.id);
        if (savedUri != null) {
            decodeUriAndShowImageDialog(item, savedUri);
            return;
        }
        final File cacheFile = LocalStore.getPreviewFile(this, item.id);
        if (cacheFile.isFile() && (item.size <= 0L || cacheFile.length() == item.size)) {
            decodeFileAndShowImageDialog(item, cacheFile);
            return;
        }
        if (revokedItemIds.contains(item.id)) {
            toast("电脑端已撤回此内容");
            return;
        }
        final PairingConfig cfg = pairingConfig;
        if (cfg == null) {
            return;
        }
        if (!beginTransfer("加载图片 · " + item.getDisplayName(), item.id)) {
            return;
        }
        transferExecutor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    Object lock = previewFileLocks.computeIfAbsent(item.id, k -> new Object());
                    synchronized (lock) {
                        if (transferCancelled.get()) {
                            throw new PocketLinkClient.ApiException("已取消下载", -1, false, false, null);
                        }
                        if (!cacheFile.isFile() || (item.size > 0L && cacheFile.length() != item.size)) {
                            PocketLinkClient client = new PocketLinkClient(cfg);
                            client.downloadToFile(
                                    item.id,
                                    cacheFile,
                                    item.size,
                                    createThrottledProgressListener(),
                                    transferCancelled,
                                    activeTransferConn
                            );
                            LocalStore.trimPreviewCache(MainActivity.this);
                        }
                    }
                    Bitmap thumb = decodeDownsampledBitmap(cacheFile, 720);
                    if (thumb != null) {
                        thumbCache.put(item.id, thumb);
                    }
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            endTransfer();
                            if (isFinishing() || isDestroyed()) {
                                return;
                            }
                            if (chatAdapter != null) {
                                chatAdapter.notifyDataSetChanged();
                            }
                            decodeFileAndShowImageDialog(item, cacheFile);
                        }
                    });
                } catch (final PocketLinkClient.ApiException e) {
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            endTransfer();
                            if (!isFinishing() && !isDestroyed()) {
                                toast(e.getMessage());
                            }
                        }
                    });
                }
            }
        });
    }

    private void decodeUriAndShowImageDialog(final TransferItem item, final Uri uri) {
        transferExecutor.execute(new Runnable() {
            @Override
            public void run() {
                final Bitmap bmp = decodeDownsampledBitmapFromUri(uri, 2048);
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing() || isDestroyed()) {
                            if (bmp != null && !bmp.isRecycled()) bmp.recycle();
                            return;
                        }
                        if (bmp == null) {
                            if (!AutoSave.open(MainActivity.this, item)) {
                                toast("无法预览该图片格式");
                                showItemMenu(item);
                            }
                            return;
                        }
                        showImagePreviewDialog(item, bmp);
                    }
                });
            }
        });
    }

    private void decodeFileAndShowImageDialog(final TransferItem item, final File imageFile) {
        transferExecutor.execute(new Runnable() {
            @Override
            public void run() {
                final Bitmap bmp = decodeDownsampledBitmap(imageFile, 2048);
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing() || isDestroyed()) {
                            if (bmp != null && !bmp.isRecycled()) bmp.recycle();
                            return;
                        }
                        if (bmp == null) {
                            toast("正在保存原图后打开…");
                            openItem(item);
                            return;
                        }
                        showImagePreviewDialog(item, bmp);
                    }
                });
            }
        });
    }

    private void showImagePreviewDialog(final TransferItem item, final Bitmap bitmap) {
        if (isFinishing() || isDestroyed()) {
            if (bitmap != null && !bitmap.isRecycled()) {
                bitmap.recycle();
            }
            return;
        }
        final Dialog dialog = new Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF0A1114);

        final ImageView imageView = new ImageView(this);
        imageView.setImageBitmap(bitmap);
        imageView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        imageView.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dialog.dismiss();
            }
        });
        root.addView(imageView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Top bar
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(0xB80B1317);
        UiKit.applySafeAreaPadding(topBar, true, false, 16, 12, 14, 12);

        TextView nameTv = new TextView(this);
        nameTv.setText(item.getDisplayName() + "  ·  " + TransferItem.formatSize(item.size));
        nameTv.setTextColor(Color.WHITE);
        nameTv.setTextSize(14);
        nameTv.setSingleLine(true);
        nameTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        topBar.addView(nameTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView closeTv = UiComponents.createSmallPill(this, "关闭", Color.WHITE, 0x2EFFFFFF, 0x33FFFFFF);
        closeTv.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dialog.dismiss();
            }
        });
        LinearLayout.LayoutParams clLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clLp.leftMargin = UiKit.dp(this, 10);
        topBar.addView(closeTv, clLp);

        root.addView(topBar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        // Bottom action bar
        LinearLayout bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.HORIZONTAL);
        bottomBar.setGravity(Gravity.CENTER);
        bottomBar.setBackgroundColor(0xB80B1317);
        UiKit.applySafeAreaPadding(bottomBar, false, true, 16, 12, 16, 16);

        boolean hasSaved = (AutoSave.savedUri(this, item.id) != null);
        if (hasSaved) {
            LinearLayout openBtn = UiComponents.createActionButton(this, "系统打开", UiKit.ICON_OPEN, true);
            openBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    dialog.dismiss();
                    LocalFiles.openExternal(MainActivity.this,
                            AutoSave.savedUri(MainActivity.this, item.id),
                            AutoSaveWriter.safeName(item), item.kind, false);
                }
            });
            bottomBar.addView(openBtn, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            LinearLayout shareBtn = UiComponents.createIconPill(
                    this, "分享", UiKit.ICON_SHARE, Color.WHITE, 0x2EFFFFFF);
            shareBtn.setPadding(UiKit.dp(this, 16), UiKit.dp(this, 11), UiKit.dp(this, 16), UiKit.dp(this, 11));
            shareBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    dialog.dismiss();
                    LocalFiles.share(MainActivity.this,
                            AutoSave.savedUri(MainActivity.this, item.id),
                            AutoSaveWriter.safeName(item), item.kind);
                }
            });
            LinearLayout.LayoutParams shLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            shLp.leftMargin = UiKit.dp(this, 10);
            bottomBar.addView(shareBtn, shLp);

            LinearLayout moreBtn = UiComponents.createIconPill(
                    this, "更多", UiKit.ICON_MORE, Color.WHITE, 0x2EFFFFFF);
            moreBtn.setPadding(UiKit.dp(this, 14), UiKit.dp(this, 11), UiKit.dp(this, 14), UiKit.dp(this, 11));
            moreBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    dialog.dismiss();
                    showItemMenu(item);
                }
            });
            LinearLayout.LayoutParams saLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            saLp.leftMargin = UiKit.dp(this, 10);
            bottomBar.addView(moreBtn, saLp);
        } else {
            LinearLayout saveBtn = UiComponents.createActionButton(this, "保存并查看", UiKit.ICON_DOWNLOAD, true);
            saveBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    dialog.dismiss();
                    openItem(item);
                }
            });
            bottomBar.addView(saveBtn, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            LinearLayout moreBtn = UiComponents.createIconPill(
                    this, "更多", UiKit.ICON_MORE, Color.WHITE, 0x2EFFFFFF);
            moreBtn.setPadding(UiKit.dp(this, 14), UiKit.dp(this, 11), UiKit.dp(this, 14), UiKit.dp(this, 11));
            moreBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    dialog.dismiss();
                    showItemMenu(item);
                }
            });
            LinearLayout.LayoutParams mbLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            mbLp.leftMargin = UiKit.dp(this, 10);
            bottomBar.addView(moreBtn, mbLp);
        }

        root.addView(bottomBar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface d) {
                imageView.setImageDrawable(null);
                if (!bitmap.isRecycled()) {
                    bitmap.recycle();
                }
            }
        });

        dialog.setContentView(root);
        Window win = dialog.getWindow();
        if (win != null) {
            win.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
            UiKit.setupWindowEdgeToEdge(win, false);
        }
        dialog.show();
    }

    private void promptSaveItem(TransferItem item) {
        if (pairingConfig == null && AutoSave.savedUri(this, item.id) == null) {
            toast("请先配对电脑");
            return;
        }
        pendingSaveItem = item;
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType(TransferItem.guessMimeType(item.getDisplayName(), item.kind));
        intent.putExtra(Intent.EXTRA_TITLE, item.getDisplayName());
        try {
            startActivityForResult(intent, REQ_SAVE_DOCUMENT);
        } catch (Exception e) {
            pendingSaveItem = null;
            toast("无法打开系统文件保存选择器");
        }
    }

    private void startSaveItemToUri(final TransferItem item, final Uri destUri) {
        final PairingConfig cfg = pairingConfig;
        final Uri existingSaved = AutoSave.savedUri(this, item.id);
        if (cfg == null && existingSaved == null) {
            return;
        }
        if (!beginTransfer("正在保存 · " + item.getDisplayName(), item.id)) {
            return;
        }
        transferExecutor.execute(new Runnable() {
            @Override
            public void run() {
                boolean succeeded = false;
                try {
                    File cachedPreview = LocalStore.getPreviewFile(MainActivity.this, item.id);
                    boolean canCopyCache = item.isImage()
                            && cachedPreview.isFile()
                            && cachedPreview.length() == item.size;

                    long existingSize = existingSaved != null
                            ? AutoSave.committedSize(MainActivity.this, existingSaved) : -1L;
                    boolean canCopySaved = existingSaved != null && (existingSize < 0L || existingSize == item.size);

                    try (OutputStream out = getContentResolver().openOutputStream(destUri, "w")) {
                        if (out == null) {
                            throw new IOException("无法打开目标文件写入流");
                        }
                        if (canCopySaved && tryCopyUriToStream(existingSaved, out, item.size)) {
                            // Copied offline from already auto-saved document
                        } else if (canCopyCache) {
                            copyFileToStream(cachedPreview, out, item.size, createThrottledProgressListener());
                        } else if (cfg != null) {
                            PocketLinkClient client = new PocketLinkClient(cfg);
                            client.downloadToStream(
                                    item.id,
                                    out,
                                    item.size,
                                    createThrottledProgressListener(),
                                    transferCancelled,
                                    activeTransferConn
                            );
                        } else {
                            throw new IOException("未连上电脑，无法下载该文件");
                        }
                    }
                    // OutputStream is closed; verify committed file length on disk before acking.
                    long committed = AutoSave.committedSize(MainActivity.this, destUri);
                    if (committed >= 0L && committed != item.size) {
                        throw new IOException("已保存文件长度与清单不一致，请重试");
                    }
                    succeeded = true;
                    if (cfg != null && committed == item.size) {
                        AckQueue.enqueue(MainActivity.this, cfg, item.id, item.size);
                    }
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            endTransfer();
                            toast("已保存：" + item.getDisplayName());
                        }
                    });
                } catch (final Exception e) {
                    if (!succeeded) {
                        try {
                            DocumentsContract.deleteDocument(getContentResolver(), destUri);
                        } catch (Exception ignored) {
                        }
                    }
                    final String msg = (e.getMessage() != null && !e.getMessage().isEmpty()
                            && (e instanceof PocketLinkClient.ApiException || e instanceof IOException))
                            ? e.getMessage() : "保存文件失败";
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            endTransfer();
                            toast(msg);
                        }
                    });
                }
            }
        });
    }

    private boolean tryCopyUriToStream(Uri srcUri, OutputStream out, long expectedSize) throws IOException {
        long copied = 0L;
        try (InputStream in = getContentResolver().openInputStream(srcUri)) {
            if (in == null) {
                return false;
            }
            PocketLinkClient.ProgressListener listener = createThrottledProgressListener();
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) != -1) {
                if (transferCancelled.get()) {
                    throw new PocketLinkClient.ApiException("已取消保存", -1, false, false, null);
                }
                if (expectedSize >= 0L && copied + n > expectedSize) {
                    throw new IOException("本地已保存文件长度超出预期");
                }
                out.write(buf, 0, n);
                copied += n;
                if (listener != null) {
                    listener.onProgress(copied, expectedSize);
                }
            }
            if (expectedSize >= 0L && copied != expectedSize) {
                throw new IOException("本地已保存文件不完整");
            }
            out.flush();
            return true;
        } catch (PocketLinkClient.ApiException e) {
            throw e;
        } catch (Exception e) {
            if (copied > 0L) {
                throw new IOException("复制本地已保存文件失败", e);
            }
            return false;
        }
    }

    private void copyFileToStream(File src, OutputStream out, long expectedSize,
                                  PocketLinkClient.ProgressListener listener)
            throws IOException {
        long total = src.length();
        long copied = 0L;
        try (FileInputStream in = new FileInputStream(src)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) != -1) {
                if (transferCancelled.get()) {
                    throw new PocketLinkClient.ApiException("已取消保存", -1, false, false, null);
                }
                if (expectedSize >= 0L && copied + n > expectedSize) {
                    throw new IOException("本地缓存文件长度超出预期");
                }
                out.write(buf, 0, n);
                copied += n;
                if (listener != null) {
                    listener.onProgress(copied, total);
                }
            }
            if (expectedSize >= 0L && copied != expectedSize) {
                throw new IOException("本地缓存文件不完整");
            }
            out.flush();
        }
    }

    // -------------------------------------------------------------------------
    // Send Actions (Phone -> PC): Direct Composer, Dialog (Share), Images, Files
    // -------------------------------------------------------------------------

    private void showSendTextDialog(String initialText) {
        if (pairingConfig == null) {
            toast("请先配对电脑");
            return;
        }
        final UiKit.Palette p = UiKit.palette(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(this, 20), UiKit.dp(this, 10), UiKit.dp(this, 20), UiKit.dp(this, 4));

        final EditText input = new EditText(this);
        input.setHint("输入或粘贴要发送到电脑的文字…");
        input.setHintTextColor(p.textMuted);
        input.setTextColor(p.textPrimary);
        input.setTextSize(15);
        input.setMinLines(5);
        input.setMaxLines(10);
        input.setGravity(Gravity.TOP | Gravity.START);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setBackground(UiKit.roundedRect(this, p.inputBg, p.border, 13));
        input.setPadding(UiKit.dp(this, 12), UiKit.dp(this, 10), UiKit.dp(this, 12), UiKit.dp(this, 10));
        if (initialText != null) {
            input.setText(initialText);
            input.setSelection(initialText.length());
        }
        box.addView(input);

        final TextView counter = new TextView(this);
        counter.setTextSize(12);
        counter.setTextColor(p.textSecondary);
        LinearLayout.LayoutParams cntLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cntLp.topMargin = UiKit.dp(this, 8);
        box.addView(counter, cntLp);

        Runnable updateCounter = new Runnable() {
            @Override
            public void run() {
                int len = input.getText().toString().getBytes(StandardCharsets.UTF_8).length;
                counter.setText("大小：" + TransferItem.formatSize(len) + " / 1.00 MB");
                counter.setTextColor(len > PocketLinkClient.MAX_TEXT_BYTES ? p.danger : p.textSecondary);
            }
        };
        updateCounter.run();
        input.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                int len = s.toString().getBytes(StandardCharsets.UTF_8).length;
                counter.setText("大小：" + TransferItem.formatSize(len) + " / 1.00 MB");
                counter.setTextColor(len > PocketLinkClient.MAX_TEXT_BYTES ? p.danger : p.textSecondary);
            }
        });

        final AlertDialog dialog = new AlertDialog.Builder(this, UiKit.dialogTheme(this))
                .setTitle("发送文字到电脑")
                .setView(box)
                .setNeutralButton("粘贴剪贴板", null)
                .setNegativeButton("取消", null)
                .setPositiveButton("发送", null)
                .create();

        dialog.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override
            public void onShow(DialogInterface d) {
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        String clip = readClipboardText();
                        if (clip != null && !clip.isEmpty()) {
                            input.setText(clip);
                            input.setSelection(clip.length());
                        } else {
                            toast("剪贴板为空");
                        }
                    }
                });
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        String text = input.getText().toString();
                        if (text.isEmpty()) {
                            toast("请输入文字内容");
                            return;
                        }
                        if (text.getBytes(StandardCharsets.UTF_8).length > PocketLinkClient.MAX_TEXT_BYTES) {
                            toast("文字内容超过 1 MB 限制");
                            return;
                        }
                        dialog.dismiss();
                        uploadTextContent(text, false);
                    }
                });
            }
        });
        dialog.show();
    }

    private void cancelOutgoingMessage(final ChatMessage msg) {
        if (msg == null || !msg.isSending()) return;
        cancelledOutgoingIds.add(msg.id);
        if (msg.id.equals(activeTransferItemId.get())) {
            cancelActiveTransfer();
        } else {
            final PairingConfig cfg = pairingConfig;
            liveOutgoingProgress.remove(msg.id);
            if (cfg != null) {
                ChatStore.updateOutgoingStatus(this, cfg.getCertSha256Hex(), msg.id,
                        ChatMessage.STATUS_CANCELLED, null, -1L);
                reloadChatFromStore(false);
            }
        }
        toast("已取消发送");
    }

    private void retryOutgoingMessage(final ChatMessage msg) {
        if (msg == null || !msg.isOutgoing() || msg.isSent() || msg.isSending()) return;
        if (pairingConfig == null) {
            toast("请先配对电脑");
            return;
        }
        if (msg.isText()) {
            String cached = msg.textBody != null ? msg.textBody : textMemoryCache.get(msg.id);
            if (cached != null) {
                uploadTextContentWithExisting(msg, cached, false);
                return;
            }
            previewExecutor.execute(() -> {
                final String loaded = ChatStore.readOutgoingText(MainActivity.this, msg);
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (loaded != null) {
                        textMemoryCache.put(msg.id, loaded);
                        uploadTextContentWithExisting(msg, loaded, false);
                    } else {
                        toast("无法读取原文字内容，请重新输入");
                    }
                });
            });
            return;
        }
        if (msg.localUri == null || msg.localUri.isEmpty()) {
            toast("无法定位原文件，请重新选择");
            return;
        }
        uploadUrisStreamingWithIds(Collections.singletonList(Uri.parse(msg.localUri)), msg.kind,
                Collections.singletonList(msg));
    }

    private PocketLinkClient.ProgressListener createOutgoingProgressListener(final String msgId) {
        final PocketLinkClient.ProgressListener barListener = createThrottledProgressListener();
        final long[] lastCardTick = {0L};
        return new PocketLinkClient.ProgressListener() {
            @Override
            public void onProgress(final long transferred, final long total) {
                barListener.onProgress(transferred, total);
                liveOutgoingProgress.put(msgId, new long[]{transferred, total});
                long now = System.currentTimeMillis();
                if (now - lastCardTick[0] < 200L && (total <= 0L || transferred < total)) {
                    return;
                }
                lastCardTick[0] = now;
                mainHandler.post(() -> {
                    ChatMessage m = findMessageById(msgId);
                    if (m != null) {
                        m.progressDone = transferred;
                        m.progressTotal = total;
                        updateVisibleRowStatus(msgId);
                    }
                });
            }
        };
    }

    private void uploadTextContent(final String text, final boolean clearComposerOnSuccess) {
        uploadTextContentWithExisting(null, text, clearComposerOnSuccess);
    }

    private void uploadTextContentWithExisting(final ChatMessage existing, final String text,
                                               final boolean clearComposerOnSuccess) {
        final PairingConfig cfg = pairingConfig;
        if (cfg == null) {
            return;
        }
        byte[] utf8 = text.getBytes(StandardCharsets.UTF_8);
        if (utf8.length > PocketLinkClient.MAX_TEXT_BYTES) {
            toast("文字内容超过 1 MB 限制");
            return;
        }
        final String cert = cfg.getCertSha256Hex();
        final String name = (existing != null && existing.name != null && !existing.name.isEmpty())
                ? existing.name
                : ("文字_" + new SimpleDateFormat("HHmmss", Locale.CHINA).format(new Date()) + ".txt");
        final String msgId = existing != null ? existing.id : ChatMessage.newOutgoingId();
        final long now = System.currentTimeMillis();

        if (!beginTransfer("正在发送文字…", msgId)) {
            return;
        }
        cancelledOutgoingIds.remove(msgId);
        ChatMessage outMsg = new ChatMessage(msgId, ChatMessage.DIR_OUT, ChatMessage.KIND_TEXT,
                name, utf8.length, existing != null ? existing.time : now);
        outMsg.textBody = text;
        outMsg.status = ChatMessage.STATUS_SENDING;
        outMsg.externalSource = true;
        textMemoryCache.put(msgId, text);
        ChatStore.upsertOutgoing(this, cert, outMsg);
        reloadChatFromStore(false);
        scrollChatToBottom();

        if (clearComposerOnSuccess && composerInput != null
                && text.equals(composerInput.getText().toString())) {
            composerInput.setText("");
        }

        transferExecutor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    PocketLinkClient client = new PocketLinkClient(cfg);
                    client.uploadText(
                            name,
                            text,
                            createOutgoingProgressListener(msgId),
                            transferCancelled,
                            activeTransferConn
                    );
                    liveOutgoingProgress.remove(msgId);
                    ChatStore.updateOutgoingStatus(MainActivity.this, cert, msgId,
                            ChatMessage.STATUS_SENT, null, utf8.length);
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            endTransfer();
                            if (pairingConfig == cfg) {
                                lastConnectedElapsedMs = android.os.SystemClock.elapsedRealtime();
                                hideErrorBanner();
                                reloadChatFromStore(false);
                            }
                            toast("文字已发送到电脑");
                        }
                    });
                } catch (final PocketLinkClient.ApiException e) {
                    liveOutgoingProgress.remove(msgId);
                    boolean wasCancelled = transferCancelled.get() || cancelledOutgoingIds.remove(msgId);
                    ChatStore.updateOutgoingStatus(MainActivity.this, cert, msgId,
                            wasCancelled ? ChatMessage.STATUS_CANCELLED : ChatMessage.STATUS_FAILED,
                            wasCancelled ? null : e.getMessage(), -1L);
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            endTransfer();
                            if (pairingConfig == cfg) {
                                reloadChatFromStore(false);
                                if (!wasCancelled && (e.isAuthError() || e.isCertError() || e.isNetworkError())) {
                                    showErrorBanner(e.getMessage(), e.isAuthError() || e.isCertError());
                                }
                            }
                            if (!wasCancelled) {
                                toast(e.getMessage());
                            }
                        }
                    });
                }
            }
        });
    }

    private void scrollChatToBottom() {
        if (chatListView != null && chatAdapter != null && chatAdapter.getCount() > 0) {
            chatListView.post(() -> {
                if (chatListView != null && chatAdapter != null && chatAdapter.getCount() > 0) {
                    chatListView.setSelection(chatAdapter.getCount() - 1);
                }
            });
        }
    }

    private void launchDocumentPicker(String mimeType, int requestCode) {
        if (pairingConfig == null) {
            toast("请先配对电脑");
            return;
        }
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType(mimeType);
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try {
            startActivityForResult(intent, requestCode);
        } catch (Exception e) {
            toast("无法打开系统文件选择器");
        }
    }

    private void uploadUrisStreaming(final List<Uri> uris, final String forcedKind) {
        uploadUrisStreamingWithIds(uris, forcedKind, null);
    }

    private void uploadUrisStreamingWithIds(final List<Uri> uris, final String forcedKind,
                                            final List<ChatMessage> existingRecords) {
        final PairingConfig cfg = pairingConfig;
        if (cfg == null || uris == null || uris.isEmpty()) {
            return;
        }
        final String cert = cfg.getCertSha256Hex();
        if (!beginTransfer("准备发送（共 " + uris.size() + " 项）…", null)) {
            return;
        }

        // Pre-create real outgoing history entries (status=sending, externalSource=true to protect originals).
        final List<ChatMessage> records = new ArrayList<>(uris.size());
        final List<UriMeta> metas = new ArrayList<>(uris.size());
        long baseTime = System.currentTimeMillis();
        for (int i = 0; i < uris.size(); i++) {
            Uri uri = uris.get(i);
            UriMeta meta = resolveUriMeta(uri, forcedKind, i + 1);
            metas.add(meta);
            ChatMessage reuse = (existingRecords != null && i < existingRecords.size()) ? existingRecords.get(i) : null;
            String id = reuse != null ? reuse.id : ChatMessage.newOutgoingId();
            cancelledOutgoingIds.remove(id);
            ChatMessage rec = new ChatMessage(id, ChatMessage.DIR_OUT, meta.kind, meta.name,
                    meta.size, reuse != null ? reuse.time : (baseTime + i));
            rec.localUri = uri.toString();
            rec.externalSource = true;
            rec.status = ChatMessage.STATUS_SENDING;
            records.add(rec);
            ChatStore.upsertOutgoing(this, cert, rec);
        }
        reloadChatFromStore(false);
        scrollChatToBottom();

        transferExecutor.execute(new Runnable() {
            @Override
            public void run() {
                int successCount = 0;
                int cancelledCount = 0;
                String lastError = null;
                PocketLinkClient.ApiException apiErr = null;
                try {
                    PocketLinkClient client = new PocketLinkClient(cfg);
                    for (int i = 0; i < uris.size(); i++) {
                        final ChatMessage rec = records.get(i);
                        final UriMeta meta = metas.get(i);
                        if (transferCancelled.get() || cancelledOutgoingIds.remove(rec.id)) {
                            liveOutgoingProgress.remove(rec.id);
                            ChatStore.updateOutgoingStatus(MainActivity.this, cert, rec.id,
                                    ChatMessage.STATUS_CANCELLED, null, -1L);
                            cancelledCount++;
                            if (transferCancelled.get()) {
                                // Mark remaining queued items as cancelled when global bar cancel was pressed.
                                for (int j = i + 1; j < records.size(); j++) {
                                    ChatMessage rem = records.get(j);
                                    liveOutgoingProgress.remove(rem.id);
                                    ChatStore.updateOutgoingStatus(MainActivity.this, cert, rem.id,
                                            ChatMessage.STATUS_CANCELLED, null, -1L);
                                    cancelledCount++;
                                }
                                lastError = "已取消发送";
                                break;
                            }
                            mainHandler.post(() -> {
                                if (pairingConfig == cfg) reloadChatFromStore(false);
                            });
                            continue;
                        }

                        activeTransferItemId.set(rec.id);
                        Uri uri = uris.get(i);
                        final String label = (uris.size() > 1)
                                ? ("发送 (" + (i + 1) + "/" + uris.size() + ") · " + meta.name)
                                : ("正在发送 · " + meta.name);
                        mainHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                progressTitleView.setText(label);
                                progressBar.setProgress(0);
                                progressDetailView.setText("准备中…");
                            }
                        });

                        long uploadedSize = meta.size;
                        PocketLinkClient.ProgressListener progListener = createOutgoingProgressListener(rec.id);
                        if (meta.size >= 0L) {
                            if (meta.size > PocketLinkClient.MAX_UPLOAD_BYTES) {
                                String err = meta.name + " 超过 2 GB 限制";
                                liveOutgoingProgress.remove(rec.id);
                                ChatStore.updateOutgoingStatus(MainActivity.this, cert, rec.id,
                                        ChatMessage.STATUS_FAILED, err, -1L);
                                lastError = err;
                                break;
                            }
                            try (InputStream in = getContentResolver().openInputStream(uri)) {
                                if (in == null) {
                                    throw new IOException("无法读取所选文件");
                                }
                                client.uploadStream(
                                        meta.kind,
                                        meta.name,
                                        in,
                                        meta.size,
                                        progListener,
                                        transferCancelled,
                                        activeTransferConn
                                );
                            }
                        } else {
                            File tempFile = File.createTempFile("upload_", ".tmp", getCacheDir());
                            try {
                                long exactLen = copyUriToTempFile(uri, tempFile);
                                uploadedSize = exactLen;
                                try (InputStream in = new FileInputStream(tempFile)) {
                                    client.uploadStream(
                                            meta.kind,
                                            meta.name,
                                            in,
                                            exactLen,
                                            progListener,
                                            transferCancelled,
                                            activeTransferConn
                                    );
                                }
                            } finally {
                                tempFile.delete();
                            }
                        }
                        liveOutgoingProgress.remove(rec.id);
                        ChatStore.updateOutgoingStatus(MainActivity.this, cert, rec.id,
                                ChatMessage.STATUS_SENT, null, uploadedSize);
                        successCount++;
                        mainHandler.post(() -> {
                            if (pairingConfig == cfg) reloadChatFromStore(false);
                        });
                    }
                } catch (PocketLinkClient.ApiException e) {
                    lastError = e.getMessage();
                    apiErr = e;
                    boolean wasCancelled = transferCancelled.get();
                    for (ChatMessage rec : records) {
                        ChatMessage cur = ChatStore.get(MainActivity.this, cert, rec.id);
                        if (cur != null && cur.isSending()) {
                            liveOutgoingProgress.remove(rec.id);
                            boolean itemCancelled = wasCancelled || cancelledOutgoingIds.remove(rec.id);
                            ChatStore.updateOutgoingStatus(MainActivity.this, cert, rec.id,
                                    itemCancelled ? ChatMessage.STATUS_CANCELLED : ChatMessage.STATUS_FAILED,
                                    itemCancelled ? null : e.getMessage(), -1L);
                        }
                    }
                } catch (Exception e) {
                    lastError = "读取或发送文件失败";
                    for (ChatMessage rec : records) {
                        ChatMessage cur = ChatStore.get(MainActivity.this, cert, rec.id);
                        if (cur != null && cur.isSending()) {
                            liveOutgoingProgress.remove(rec.id);
                            ChatStore.updateOutgoingStatus(MainActivity.this, cert, rec.id,
                                    ChatMessage.STATUS_FAILED, lastError, -1L);
                        }
                    }
                }

                final int finalCount = successCount;
                final int finalCancelled = cancelledCount;
                final String finalErr = lastError;
                final PocketLinkClient.ApiException finalApiErr = apiErr;
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        endTransfer();
                        if (pairingConfig == cfg) {
                            reloadChatFromStore(false);
                            if (finalApiErr != null && (finalApiErr.isAuthError() || finalApiErr.isCertError()
                                    || finalApiErr.isNetworkError())) {
                                showErrorBanner(finalApiErr.getMessage(),
                                        finalApiErr.isAuthError() || finalApiErr.isCertError());
                            } else if (finalCount > 0 && finalErr == null) {
                                lastConnectedElapsedMs = android.os.SystemClock.elapsedRealtime();
                                hideErrorBanner();
                            }
                        }
                        if (finalErr != null) {
                            if (finalCount > 0) {
                                toast("已发送 " + finalCount + " 项，其余中止：" + finalErr);
                            } else {
                                toast(finalErr);
                            }
                        } else if (finalCancelled > 0) {
                            toast(finalCount > 0
                                    ? ("已发送 " + finalCount + " 项，已取消 " + finalCancelled + " 项")
                                    : "已取消发送");
                        } else {
                            toast(finalCount == 1 ? "已发送到电脑" : ("已成功发送 " + finalCount + " 项到电脑"));
                        }
                    }
                });
            }
        });
    }

    private long copyUriToTempFile(Uri uri, File tempFile) throws IOException {
        long total = 0L;
        try (InputStream in = getContentResolver().openInputStream(uri);
             FileOutputStream out = new FileOutputStream(tempFile)) {
            if (in == null) {
                throw new IOException("无法打开分享内容");
            }
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) != -1) {
                if (transferCancelled.get()) {
                    throw new PocketLinkClient.ApiException("已取消发送", -1, false, false, null);
                }
                total += n;
                if (total > PocketLinkClient.MAX_UPLOAD_BYTES) {
                    throw new PocketLinkClient.ApiException("文件超过 2 GB 大小限制", 413, false, false, null);
                }
                out.write(buf, 0, n);
            }
            out.flush();
        }
        return total;
    }

    private static final class UriMeta {
        final String name;
        final String kind;
        final long size;

        UriMeta(String name, String kind, long size) {
            this.name = name;
            this.kind = kind;
            this.size = size;
        }
    }

    private UriMeta resolveUriMeta(Uri uri, String forcedKind, int index) {
        ContentResolver cr = getContentResolver();
        String name = null;
        long size = -1L;

        try (Cursor cursor = cr.query(
                uri, new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                    name = cursor.getString(nameIdx);
                }
                int sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE);
                if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                    size = cursor.getLong(sizeIdx);
                }
            }
        } catch (Exception ignored) {
        }

        if (size < 0L) {
            try (AssetFileDescriptor afd = cr.openAssetFileDescriptor(uri, "r")) {
                if (afd != null && afd.getLength() >= 0L) {
                    size = afd.getLength();
                }
            } catch (Exception ignored) {
            }
        }

        String mime = null;
        try {
            mime = cr.getType(uri);
        } catch (Exception ignored) {
        }

        String kind;
        if (TransferItem.KIND_IMAGE.equals(forcedKind)) {
            kind = TransferItem.KIND_IMAGE;
        } else if (TransferItem.KIND_FILE.equals(forcedKind)) {
            kind = TransferItem.KIND_FILE;
        } else if (mime != null && mime.startsWith("image/")) {
            kind = TransferItem.KIND_IMAGE;
        } else {
            kind = TransferItem.KIND_FILE;
        }

        if (name == null || name.trim().isEmpty()) {
            String seg = uri.getLastPathSegment();
            String ext = TransferItem.KIND_IMAGE.equals(kind) ? ".jpg" : "";
            name = TransferItem.sanitizeFileName(seg, "file_" + index + ext);
        } else {
            name = TransferItem.sanitizeFileName(name, "file_" + index);
        }

        return new UriMeta(name, kind, size);
    }

    // -------------------------------------------------------------------------
    // System Share Intent Receiver (ACTION_SEND / ACTION_SEND_MULTIPLE)
    // -------------------------------------------------------------------------

    @SuppressWarnings("deprecation")
    private void handleShareIntent(Intent intent) {
        if (intent == null) {
            return;
        }
        String action = intent.getAction();
        if (!Intent.ACTION_SEND.equals(action) && !Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            return;
        }
        intent.setAction(Intent.ACTION_MAIN);

        final List<Uri> sharedUris = new ArrayList<>();
        String sharedText = null;

        if (Intent.ACTION_SEND.equals(action)) {
            Uri streamUri = (Build.VERSION.SDK_INT >= 33)
                    ? intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class)
                    : (Uri) intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (streamUri != null) {
                sharedUris.add(streamUri);
            } else {
                List<Uri> clipUris = extractSelectedUris(intent);
                if (!clipUris.isEmpty()) {
                    sharedUris.addAll(clipUris);
                } else {
                    CharSequence cs = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
                    if (cs != null) {
                        sharedText = cs.toString();
                    }
                }
            }
        } else {
            ArrayList<Uri> list = (Build.VERSION.SDK_INT >= 33)
                    ? intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri.class)
                    : intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (list != null) {
                sharedUris.addAll(list);
            } else {
                sharedUris.addAll(extractSelectedUris(intent));
            }
        }

        for (Object candidate : sharedUris) {
            if (!(candidate instanceof Uri) || !"content".equals(((Uri) candidate).getScheme())) {
                Toast.makeText(this, "请通过系统文件选择器分享文件", Toast.LENGTH_SHORT).show();
                return;
            }
        }
        if (sharedUris.isEmpty() && (sharedText == null || sharedText.isEmpty())) {
            return;
        }

        selectTab(TAB_CHAT);

        if (pairingConfig == null) {
            new AlertDialog.Builder(this, UiKit.dialogTheme(this))
                    .setTitle("尚未配对电脑")
                    .setMessage("请先扫描电脑端二维码完成配对，再通过系统分享发送内容。")
                    .setPositiveButton("去扫码", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            launchScanner();
                        }
                    })
                    .setNegativeButton("知道了", null)
                    .show();
            return;
        }

        if (!sharedUris.isEmpty()) {
            StringBuilder summary = new StringBuilder();
            summary.append("即将发送到电脑（").append(pairingConfig.getIp()).append("）：\n\n");
            int previewCount = Math.min(sharedUris.size(), 4);
            for (int i = 0; i < previewCount; i++) {
                UriMeta m = resolveUriMeta(sharedUris.get(i), null, i + 1);
                summary.append("• ").append(m.name);
                if (m.size >= 0L) {
                    summary.append("（").append(TransferItem.formatSize(m.size)).append("）");
                }
                summary.append("\n");
            }
            if (sharedUris.size() > previewCount) {
                summary.append("… 等共 ").append(sharedUris.size()).append(" 个文件");
            }

            new AlertDialog.Builder(this, UiKit.dialogTheme(this))
                    .setTitle("发送分享内容")
                    .setMessage(summary.toString().trim())
                    .setNegativeButton("取消", null)
                    .setPositiveButton("立即发送", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            uploadUrisStreaming(sharedUris, null);
                        }
                    })
                    .show();
        } else {
            showSendTextDialog(sharedText);
        }
    }

    // -------------------------------------------------------------------------
    // Activity Results
    // -------------------------------------------------------------------------

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (AutoSave.handleResult(this, requestCode, resultCode, data)) return;
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_SCAN_QR) {
            if (resultCode == RESULT_OK && data != null) {
                String code = data.getStringExtra(ScanActivity.EXTRA_PAIRING_CODE);
                try {
                    applyNewPairing(PairingConfig.parse(code));
                } catch (IllegalArgumentException e) {
                    toast(e.getMessage());
                }
            } else if (data != null && data.getBooleanExtra(ScanActivity.EXTRA_SWITCH_MANUAL, false)) {
                showImportLongCodeDialog();
            }
            return;
        }

        if (resultCode != RESULT_OK || data == null) {
            if (requestCode == REQ_SAVE_DOCUMENT) {
                pendingSaveItem = null;
            }
            return;
        }

        if (requestCode == REQ_PICK_IMAGES || requestCode == REQ_PICK_FILES) {
            List<Uri> uris = extractSelectedUris(data);
            String forcedKind = (requestCode == REQ_PICK_IMAGES)
                    ? TransferItem.KIND_IMAGE : TransferItem.KIND_FILE;
            uploadUrisStreaming(uris, forcedKind);
        } else if (requestCode == REQ_SAVE_DOCUMENT) {
            Uri dest = data.getData();
            TransferItem item = pendingSaveItem;
            pendingSaveItem = null;
            if (dest != null && item != null) {
                startSaveItemToUri(item, dest);
            } else if (dest != null) {
                final Uri orphan = dest;
                previewExecutor.execute(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            DocumentsContract.deleteDocument(getContentResolver(), orphan);
                        } catch (Exception ignored) {
                        }
                    }
                });
                toast("保存状态已重置，请重新点击另存为");
            }
        }
    }

    private static List<Uri> extractSelectedUris(Intent data) {
        List<Uri> list = new ArrayList<>();
        ClipData clip = data.getClipData();
        if (clip != null && clip.getItemCount() > 0) {
            for (int i = 0; i < clip.getItemCount(); i++) {
                Uri u = clip.getItemAt(i).getUri();
                if (u != null) {
                    list.add(u);
                }
            }
        } else if (data.getData() != null) {
            list.add(data.getData());
        }
        return list;
    }

    // -------------------------------------------------------------------------
    // Transfer Progress, Cache & Decoding Helpers
    // -------------------------------------------------------------------------

    private boolean beginTransfer(String title) {
        return beginTransfer(title, null);
    }

    private boolean beginTransfer(String title, String itemId) {
        if (!transferBusy.compareAndSet(false, true)) {
            toast("当前有传输任务正在进行，请稍候或先取消");
            return false;
        }
        transferCancelled.set(false);
        activeTransferItemId.set(itemId);
        progressTitleView.setText(title);
        progressBar.setIndeterminate(true);
        progressBar.setProgress(0);
        progressDetailView.setText("连接中…");
        progressCard.setVisibility(View.VISIBLE);
        return true;
    }

    private void endTransfer() {
        transferBusy.set(false);
        transferCancelled.set(false);
        activeTransferConn.set(null);
        activeTransferItemId.set(null);
        if (progressCard != null) {
            progressCard.setVisibility(View.GONE);
        }
        updateCacheSummary();
    }

    private void cancelActiveTransfer() {
        transferCancelled.set(true);
        final HttpsURLConnection conn = activeTransferConn.getAndSet(null);
        if (conn != null) {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    PocketLinkClient.disconnectQuietly(conn);
                }
            }, "TransferStop").start();
        }
    }

    private PocketLinkClient.ProgressListener createThrottledProgressListener() {
        final long[] lastUiUpdate = new long[]{0L};
        return new PocketLinkClient.ProgressListener() {
            @Override
            public void onProgress(final long transferred, final long total) {
                long now = System.currentTimeMillis();
                if (now - lastUiUpdate[0] < 90L && (total <= 0L || transferred < total)) {
                    return;
                }
                lastUiUpdate[0] = now;
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (total > 0L) {
                            progressBar.setIndeterminate(false);
                            int permille = (int) Math.min(1000L, (transferred * 1000L) / total);
                            progressBar.setProgress(permille);
                            int pct = permille / 10;
                            progressDetailView.setText(TransferItem.formatSize(transferred)
                                    + " / " + TransferItem.formatSize(total) + "  (" + pct + "%)");
                        } else {
                            progressBar.setIndeterminate(true);
                            progressDetailView.setText("已传输 " + TransferItem.formatSize(transferred));
                        }
                    }
                });
            }
        };
    }

    private File getTextCacheDir() {
        File dir = new File(getCacheDir(), "text_preview");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    private File getTextCacheFile(String itemId) {
        return new File(getTextCacheDir(), itemId + ".txt");
    }

    private String readLocalTextCache(String itemId) {
        if (!PairingConfig.isLowerHex(itemId, 32)) {
            return null;
        }
        File f = getTextCacheFile(itemId);
        if (!f.isFile() || f.length() > PocketLinkClient.MAX_TEXT_BYTES + 65536L) {
            return null;
        }
        try (FileInputStream in = new FileInputStream(f);
             ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) {
                baos.write(buf, 0, n);
            }
            return new String(baos.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    private void writeLocalTextCache(String itemId, String text) {
        if (!PairingConfig.isLowerHex(itemId, 32) || text == null) {
            return;
        }
        try (FileOutputStream fos = new FileOutputStream(getTextCacheFile(itemId))) {
            fos.write(text.getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {
        }
    }

    private String readUtf8FromUri(Uri uri, int maxBytes) {
        try (InputStream in = getContentResolver().openInputStream(uri);
             ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            if (in == null) {
                return null;
            }
            byte[] buf = new byte[4096];
            int total = 0;
            int n;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > maxBytes) {
                    return null;
                }
                baos.write(buf, 0, n);
            }
            return new String(baos.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    private void clearPreviewCachesOnly() {
        textMemoryCache.clear();
        thumbCache.evictAll();
        inFlightPreviews.clear();
        failedPreviews.clear();
        deleteFilesInDir(LocalStore.getPreviewDir(this));
        deleteFilesInDir(getTextCacheDir());
        updateCacheSummary();
        if (chatAdapter != null) {
            chatAdapter.notifyDataSetChanged();
        }
    }

    private static void deleteFilesInDir(File dir) {
        if (dir == null || !dir.isDirectory()) {
            return;
        }
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.isFile()) {
                    f.delete();
                }
            }
        }
    }

    private static long dirSize(File dir) {
        if (dir == null || !dir.isDirectory()) {
            return 0L;
        }
        long sum = 0L;
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.isFile()) {
                    sum += f.length();
                }
            }
        }
        return sum;
    }

    private static Bitmap decodeDownsampledBitmap(File file, int maxDimPx) {
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
            if (opts.outWidth <= 0 || opts.outHeight <= 0) {
                return null;
            }
            int sample = computeSampleSize(opts.outWidth, opts.outHeight, maxDimPx);
            BitmapFactory.Options decodeOpts = new BitmapFactory.Options();
            decodeOpts.inSampleSize = sample;
            return BitmapFactory.decodeFile(file.getAbsolutePath(), decodeOpts);
        } catch (OutOfMemoryError | Exception e) {
            return null;
        }
    }

    private Bitmap decodeDownsampledBitmapFromUri(Uri uri, int maxDimPx) {
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) {
                    return null;
                }
                BitmapFactory.decodeStream(in, null, opts);
            }
            if (opts.outWidth <= 0 || opts.outHeight <= 0) {
                return null;
            }
            BitmapFactory.Options decodeOpts = new BitmapFactory.Options();
            decodeOpts.inSampleSize = computeSampleSize(opts.outWidth, opts.outHeight, maxDimPx);
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) {
                    return null;
                }
                return BitmapFactory.decodeStream(in, null, decodeOpts);
            }
        } catch (OutOfMemoryError | Exception e) {
            return null;
        }
    }

    private static int computeSampleSize(int w, int h, int maxDimPx) {
        int sample = 1;
        int maxSide = Math.max(w, h);
        while (maxSide / sample > maxDimPx) {
            sample *= 2;
        }
        return sample;
    }

    private void copyToClipboard(String text) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("随传文本", text));
            toast("已复制到剪贴板");
        }
    }

    private String readClipboardText() {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null || !cm.hasPrimaryClip()) {
            return null;
        }
        ClipData clip = cm.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) {
            return null;
        }
        CharSequence cs = clip.getItemAt(0).coerceToText(this);
        return (cs != null) ? cs.toString() : null;
    }

    private void showKeyboard(View v) {
        if (v == null) {
            return;
        }
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.showSoftInput(v, InputMethodManager.SHOW_IMPLICIT);
        }
    }

    private void hideKeyboard(View v) {
        if (v == null) {
            return;
        }
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
        }
    }

    private void toast(String msg) {
        if (msg != null && !msg.isEmpty()) {
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
        }
    }

}
