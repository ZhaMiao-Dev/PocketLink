package app.pocketlink;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 「文件」tab (0.4.0): home folder card & path, search/filter, refined file rows, and management actions. */
final class FilesTab {

    interface Host {
        /** Upload a local file back to the computer (reuses the existing upload pipeline). */
        void sendToComputer(Uri uri);
    }

    private static final String[] FILTERS = {"全部", "图片", "文档", "文字", "其他"};

    private final Activity a;
    private final Host host;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService thumbExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "pocketlink-files-thumb");
        t.setDaemon(true);
        return t;
    });
    private final LruCache<String, Bitmap> thumbCache = new LruCache<String, Bitmap>(3 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value != null ? value.getByteCount() : 0;
        }
    };
    private final Set<String> inFlightThumbs = Collections.synchronizedSet(new HashSet<String>());
    private final Set<String> failedThumbs = Collections.synchronizedSet(new HashSet<String>());

    private final List<LocalFiles.Entry> all = new ArrayList<>();
    private final List<LocalFiles.Entry> shown = new ArrayList<>();
    private final TextView[] chips = new TextView[FILTERS.length];
    private final View root;

    private TextView folderPathTv;
    private TextView statsTv;
    private FrameLayout folderBadgeWrap;
    private ImageView folderBadgeIv;
    private EditText searchInput;
    private ImageView searchClearBtn;
    private TextView loadingTv;
    private UiComponents.EmptyStateHolder emptyHolder;
    private Adapter adapter;

    private int filter = LocalFiles.TYPE_ALL;
    private String query = "";
    private int loadSeq = 0;

    FilesTab(Activity a, Host host) {
        this.a = a;
        this.host = host;
        this.root = build();
    }

    View view() {
        return root;
    }

    void release() {
        thumbExecutor.shutdownNow();
        thumbCache.evictAll();
        inFlightThumbs.clear();
        failedThumbs.clear();
    }

    // ------------------------------------------------------------------ UI

    private View build() {
        final UiKit.Palette p = UiKit.palette(a);
        final int sideDp = UiKit.isCompactScreen(a) ? 12 : 15;

        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setBackgroundColor(p.bg);

        // 1) Main Folder Card (clear folder path, stats, change folder & refresh actions)
        LinearLayout folderCard = UiComponents.createCard(a, 14, 12);
        LinearLayout r1 = new LinearLayout(a);
        r1.setOrientation(LinearLayout.HORIZONTAL);
        r1.setGravity(Gravity.CENTER_VERTICAL);

        folderBadgeWrap = new FrameLayout(a);
        folderBadgeWrap.setBackground(UiKit.roundedRect(a, p.primarySoft, Color.TRANSPARENT, 12));
        folderBadgeIv = new ImageView(a);
        folderBadgeIv.setImageDrawable(UiKit.makeIcon(a, UiKit.ICON_FOLDER, p.primary, 20));
        folderBadgeWrap.addView(folderBadgeIv, new FrameLayout.LayoutParams(
                UiKit.dp(a, 20), UiKit.dp(a, 20), Gravity.CENTER));
        r1.addView(folderBadgeWrap, new LinearLayout.LayoutParams(UiKit.dp(a, 40), UiKit.dp(a, 40)));

        LinearLayout tcol = new LinearLayout(a);
        tcol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tLp.leftMargin = UiKit.dp(a, 11);
        tLp.rightMargin = UiKit.dp(a, 8);

        TextView headLabel = new TextView(a);
        headLabel.setText("主文件夹");
        headLabel.setTextColor(p.textPrimary);
        headLabel.setTextSize(14.5f);
        headLabel.setTypeface(null, Typeface.BOLD);
        headLabel.setSingleLine(true);
        tcol.addView(headLabel);

        folderPathTv = new TextView(a);
        folderPathTv.setTextColor(p.primary);
        folderPathTv.setTextSize(12.5f);
        folderPathTv.setTypeface(UiKit.mediumTypeface());
        folderPathTv.setSingleLine(true);
        folderPathTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        LinearLayout.LayoutParams fpLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fpLp.topMargin = UiKit.dp(a, 2);
        tcol.addView(folderPathTv, fpLp);

        r1.addView(tcol, tLp);

        ImageView refresh = UiComponents.createCircleIconButton(a, UiKit.ICON_REFRESH, p.textSecondary,
                p.surfaceTint, Color.TRANSPARENT, 34, "刷新");
        refresh.setOnClickListener(v -> reload());
        r1.addView(refresh, new LinearLayout.LayoutParams(UiKit.dp(a, 34), UiKit.dp(a, 34)));

        folderCard.addView(r1);
        folderCard.addView(UiComponents.createDivider(a, 9));

        LinearLayout r2 = new LinearLayout(a);
        r2.setOrientation(LinearLayout.HORIZONTAL);
        r2.setGravity(Gravity.CENTER_VERTICAL);

        statsTv = new TextView(a);
        statsTv.setTextColor(p.textSecondary);
        statsTv.setTextSize(12);
        statsTv.setSingleLine(true);
        statsTv.setEllipsize(TextUtils.TruncateAt.END);
        r2.addView(statsTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView changeBtn = UiComponents.createSmallPill(a, "更换文件夹",
                p.primary, p.primarySoft, p.primarySoftBorder);
        changeBtn.setPadding(UiKit.dp(a, 11), UiKit.dp(a, 5), UiKit.dp(a, 11), UiKit.dp(a, 5));
        changeBtn.setOnClickListener(v -> AutoSave.openFolderPicker(a));
        LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cbLp.leftMargin = UiKit.dp(a, 8);
        r2.addView(changeBtn, cbLp);

        folderCard.addView(r2);

        LinearLayout.LayoutParams headLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        headLp.setMargins(UiKit.dp(a, sideDp), UiKit.dp(a, 2), UiKit.dp(a, sideDp), UiKit.dp(a, 8));
        col.addView(folderCard, headLp);

        // 2) Search bar with icon & clear button
        LinearLayout searchBox = new LinearLayout(a);
        searchBox.setOrientation(LinearLayout.HORIZONTAL);
        searchBox.setGravity(Gravity.CENTER_VERTICAL);
        searchBox.setBackground(UiKit.roundedRect(a, p.surface, p.border, 13));
        searchBox.setPadding(UiKit.dp(a, 12), UiKit.dp(a, 3), UiKit.dp(a, 6), UiKit.dp(a, 3));

        ImageView sIcon = new ImageView(a);
        sIcon.setImageDrawable(UiKit.makeIcon(a, UiKit.ICON_SEARCH, p.textMuted, 17));
        searchBox.addView(sIcon, new LinearLayout.LayoutParams(UiKit.dp(a, 17), UiKit.dp(a, 17)));

        searchInput = new EditText(a);
        searchInput.setHint("搜索主文件夹中的文件…");
        searchInput.setSingleLine(true);
        searchInput.setInputType(InputType.TYPE_CLASS_TEXT);
        searchInput.setTextSize(14);
        searchInput.setTextColor(p.textPrimary);
        searchInput.setHintTextColor(p.textMuted);
        searchInput.setBackground(null);
        searchInput.setPadding(UiKit.dp(a, 9), UiKit.dp(a, 7), UiKit.dp(a, 6), UiKit.dp(a, 7));

        searchClearBtn = new ImageView(a);
        searchClearBtn.setImageDrawable(UiKit.makeIcon(a, UiKit.ICON_CLOSE, p.textMuted, 15));
        searchClearBtn.setPadding(UiKit.dp(a, 6), UiKit.dp(a, 6), UiKit.dp(a, 6), UiKit.dp(a, 6));
        searchClearBtn.setVisibility(View.GONE);
        searchClearBtn.setContentDescription("清空搜索");
        searchClearBtn.setOnClickListener(v -> searchInput.setText(""));

        searchInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int st, int c, int af) {
            }

            @Override
            public void onTextChanged(CharSequence s, int st, int b, int c) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                query = s == null ? "" : s.toString().trim().toLowerCase(Locale.ROOT);
                if (searchClearBtn != null) {
                    searchClearBtn.setVisibility(query.isEmpty() ? View.GONE : View.VISIBLE);
                }
                apply();
            }
        });

        searchBox.addView(searchInput, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        searchBox.addView(searchClearBtn, new LinearLayout.LayoutParams(UiKit.dp(a, 28), UiKit.dp(a, 28)));

        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sbLp.setMargins(UiKit.dp(a, sideDp), 0, UiKit.dp(a, sideDp), UiKit.dp(a, 8));
        col.addView(searchBox, sbLp);

        // 3) Mint-selected filter chips bar
        HorizontalScrollView hs = new HorizontalScrollView(a);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setClipToPadding(false);
        hs.setPadding(UiKit.dp(a, sideDp), 0, UiKit.dp(a, sideDp), UiKit.dp(a, 6));
        LinearLayout chipRow = new LinearLayout(a);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < FILTERS.length; i++) {
            final int type = i;
            TextView chip = new TextView(a);
            chip.setText(FILTERS[i]);
            chip.setTextSize(12.5f);
            chip.setGravity(Gravity.CENTER);
            chip.setSingleLine(true);
            chip.setPadding(UiKit.dp(a, 13), UiKit.dp(a, 6), UiKit.dp(a, 13), UiKit.dp(a, 6));
            chip.setOnClickListener(v -> {
                filter = type;
                styleChips();
                apply();
            });
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) {
                cLp.leftMargin = UiKit.dp(a, 7);
            }
            chipRow.addView(chip, cLp);
            chips[i] = chip;
        }
        hs.addView(chipRow);
        col.addView(hs, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        styleChips();

        // 4) List + empty state + subtle initial loading label
        FrameLayout listBox = new FrameLayout(a);
        ListView list = new ListView(a);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setSelector(android.R.color.transparent);
        list.setClipToPadding(false);
        list.setPadding(0, UiKit.dp(a, 2), 0, UiKit.dp(a, 18));
        list.setScrollBarStyle(View.SCROLLBARS_OUTSIDE_OVERLAY);
        adapter = new Adapter();
        list.setAdapter(adapter);
        listBox.addView(list, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        emptyHolder = new UiComponents.EmptyStateHolder(a, UiArt.ART_EMPTY_FILES);
        emptyHolder.root.setVisibility(View.GONE);
        listBox.addView(emptyHolder.root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        loadingTv = ViewerChrome.message(a, "正在读取主文件夹…", p.textSecondary);
        loadingTv.setVisibility(View.GONE);
        listBox.addView(loadingTv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        col.addView(listBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return col;
    }

    private void styleChips() {
        UiKit.Palette p = UiKit.palette(a);
        int[] counts = new int[FILTERS.length];
        counts[LocalFiles.TYPE_ALL] = all.size();
        for (int i = 0; i < all.size(); i++) {
            int t = LocalFiles.typeOf(all.get(i).name);
            if (t > 0 && t < counts.length) {
                counts[t]++;
            }
        }
        for (int i = 0; i < chips.length; i++) {
            TextView chip = chips[i];
            if (chip == null) continue;
            chip.setText(counts[i] > 0 ? (FILTERS[i] + " " + counts[i]) : FILTERS[i]);
            boolean on = (i == filter);
            if (on) {
                chip.setTextColor(p.primary);
                chip.setTypeface(null, Typeface.BOLD);
                chip.setBackground(UiKit.ripplePill(a, p.primarySoft, p.rippleTeal, p.primarySoftBorder));
            } else {
                chip.setTextColor(p.textSecondary);
                chip.setTypeface(UiKit.mediumTypeface());
                chip.setBackground(UiKit.ripplePill(a, p.surface, p.rippleTeal, p.border));
            }
        }
    }

    private void updateFolderHeader() {
        UiKit.Palette p = UiKit.palette(a);
        boolean avail = AutoSave.homeAvailable(a);
        folderPathTv.setText(AutoSave.homeLabel(a));
        folderPathTv.setTextColor(avail ? p.primary : p.amber);
        folderBadgeWrap.setBackground(UiKit.roundedRect(a,
                avail ? p.primarySoft : p.amberSoft, Color.TRANSPARENT, 12));
        folderBadgeIv.setImageDrawable(UiKit.makeIcon(a, UiKit.ICON_FOLDER,
                avail ? p.primary : p.amber, 20));
    }

    // ------------------------------------------------------------------ data

    /** Re-lists the home folder on a background thread. Safe to call often. */
    void reload() {
        updateFolderHeader();
        final int seq = ++loadSeq;
        if (all.isEmpty()) {
            emptyHolder.root.setVisibility(View.GONE);
            loadingTv.setVisibility(View.VISIBLE);
        }
        ViewerChrome.IO.execute(() -> {
            final List<LocalFiles.Entry> res = LocalFiles.list(a);
            main.post(() -> {
                if (seq != loadSeq || a.isFinishing() || a.isDestroyed()) return;
                loadingTv.setVisibility(View.GONE);
                all.clear();
                all.addAll(res);
                long total = 0;
                for (LocalFiles.Entry e : all) {
                    if (e.size > 0) total += e.size;
                }
                statsTv.setText(all.isEmpty()
                        ? "0 个文件"
                        : (all.size() + " 项 · " + TransferItem.formatSize(total)));
                apply();
            });
        });
    }

    private void apply() {
        shown.clear();
        for (LocalFiles.Entry e : all) {
            if (filter != LocalFiles.TYPE_ALL && LocalFiles.typeOf(e.name) != filter) continue;
            if (!query.isEmpty() && !e.name.toLowerCase(Locale.ROOT).contains(query)) continue;
            shown.add(e);
        }
        styleChips();
        if (adapter != null) {
            adapter.notifyDataSetChanged();
        }
        if (shown.isEmpty()) {
            emptyHolder.root.setVisibility(View.VISIBLE);
            if (!AutoSave.homeAvailable(a)) {
                emptyHolder.bind(a, UiArt.ART_EMPTY_FILES,
                        "尚未设置主文件夹",
                        "选择一个文件夹，收到的内容会自动保存在里面",
                        "选择主文件夹", v -> AutoSave.openFolderPicker(a),
                        null, null);
            } else if (all.isEmpty()) {
                emptyHolder.bind(a, UiArt.ART_EMPTY_FILES,
                        "主文件夹暂无文件",
                        "从电脑收到的照片、文档会自动归档到这里",
                        "刷新列表", v -> reload(),
                        "更换文件夹", v -> AutoSave.openFolderPicker(a));
            } else {
                emptyHolder.bind(a, UiArt.ART_EMPTY_SEARCH,
                        "没有匹配的文件",
                        "试试切换分类或清空搜索关键词",
                        "清除筛选", v -> {
                            filter = LocalFiles.TYPE_ALL;
                            if (searchInput != null) searchInput.setText("");
                            styleChips();
                            apply();
                        },
                        null, null);
            }
        } else {
            emptyHolder.root.setVisibility(View.GONE);
        }
    }

    // ------------------------------------------------------------------ thumbnails

    private void loadThumbAsync(final LocalFiles.Entry e, final ImageView thumbIv,
                                final TextView extTv, final ImageView iconIv) {
        final String key = e.uri.toString();
        Bitmap mem = thumbCache.get(key);
        if (mem != null && !mem.isRecycled()) {
            thumbIv.setImageBitmap(mem);
            thumbIv.setVisibility(View.VISIBLE);
            extTv.setVisibility(View.GONE);
            iconIv.setVisibility(View.GONE);
            return;
        }
        thumbIv.setImageDrawable(null);
        thumbIv.setVisibility(View.GONE);
        if (failedThumbs.contains(key) || !inFlightThumbs.add(key)) {
            return;
        }
        thumbExecutor.execute(() -> {
            Bitmap bmp = decodeMiniThumb(e.uri, 120);
            inFlightThumbs.remove(key);
            if (bmp != null) {
                thumbCache.put(key, bmp);
            } else {
                failedThumbs.add(key);
            }
            final Bitmap result = bmp;
            main.post(() -> {
                if (result != null && !a.isFinishing() && !a.isDestroyed() && key.equals(thumbIv.getTag())) {
                    thumbIv.setImageBitmap(result);
                    thumbIv.setVisibility(View.VISIBLE);
                    extTv.setVisibility(View.GONE);
                    iconIv.setVisibility(View.GONE);
                }
            });
        });
    }

    private Bitmap decodeMiniThumb(Uri uri, int maxDimPx) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            try (InputStream in = a.getContentResolver().openInputStream(uri)) {
                if (in == null) return null;
                BitmapFactory.decodeStream(in, null, o);
            }
            if (o.outWidth <= 0 || o.outHeight <= 0) return null;
            int sample = 1;
            int maxSide = Math.max(o.outWidth, o.outHeight);
            while (maxSide / sample > maxDimPx) sample *= 2;
            BitmapFactory.Options d = new BitmapFactory.Options();
            d.inSampleSize = sample;
            try (InputStream in = a.getContentResolver().openInputStream(uri)) {
                return in == null ? null : BitmapFactory.decodeStream(in, null, d);
            }
        } catch (OutOfMemoryError | Exception ignored) {
            return null;
        }
    }

    // ------------------------------------------------------------------ actions

    private final LocalFiles.Actions deleteAction = this::deleteUri;

    private void open(LocalFiles.Entry e) {
        LocalFiles.preview(a, e.uri, e.name, null, e.size, deleteAction);
    }

    private void showMenu(final LocalFiles.Entry e) {
        final String[] items = {"打开 / 预览", "用其他应用打开", "分享", "发回电脑", "重命名", "删除文件"};
        new AlertDialog.Builder(a, UiKit.dialogTheme(a))
                .setTitle(e.name)
                .setItems(items, (d, which) -> {
                    switch (which) {
                        case 0:
                            open(e);
                            break;
                        case 1:
                            LocalFiles.openExternal(a, e.uri, e.name, null, true);
                            break;
                        case 2:
                            LocalFiles.share(a, e.uri, e.name, null);
                            break;
                        case 3:
                            if (host != null) host.sendToComputer(e.uri);
                            break;
                        case 4:
                            promptRename(e);
                            break;
                        default:
                            confirmDelete(e);
                            break;
                    }
                })
                .show();
    }

    private void promptRename(final LocalFiles.Entry e) {
        UiKit.Palette p = UiKit.palette(a);
        final EditText input = new EditText(a);
        input.setSingleLine(true);
        input.setText(e.name);
        input.setTextColor(p.textPrimary);
        input.setHintTextColor(p.textMuted);
        input.setBackground(UiKit.roundedRect(a, p.inputBg, p.border, 11));
        input.setPadding(UiKit.dp(a, 12), UiKit.dp(a, 10), UiKit.dp(a, 12), UiKit.dp(a, 10));
        int dot = e.name.lastIndexOf('.');
        input.setSelection(0, dot > 0 ? dot : e.name.length());
        FrameLayout box = new FrameLayout(a);
        int pad = UiKit.dp(a, 20);
        box.setPadding(pad, UiKit.dp(a, 10), pad, UiKit.dp(a, 4));
        box.addView(input);
        new AlertDialog.Builder(a, UiKit.dialogTheme(a))
                .setTitle("重命名")
                .setView(box)
                .setNegativeButton("取消", null)
                .setPositiveButton("确定", (d, w) -> {
                    final String name = input.getText().toString().trim();
                    if (LocalFiles.sanitize(name) == null) {
                        ViewerChrome.toast(a, "文件名无效（不能为空、过长或含有特殊字符）");
                        return;
                    }
                    if (name.equals(e.name)) return;
                    ViewerChrome.IO.execute(() -> {
                        final Uri nu = LocalFiles.rename(a, e.uri, name);
                        if (nu != null && !nu.equals(e.uri)) AutoSave.replaceUri(a, e.uri, nu);
                        main.post(() -> {
                            ViewerChrome.toast(a, nu != null ? "已重命名"
                                    : "重命名失败：可能已有同名文件，或该文件不是随传创建的");
                            reload();
                        });
                    });
                })
                .show();
    }

    private void confirmDelete(final LocalFiles.Entry e) {
        final AlertDialog dlg = new AlertDialog.Builder(a, UiKit.dialogTheme(a))
                .setTitle("删除文件")
                .setMessage("将永久删除手机上的真实文件「" + e.name + "」，不会删除其他文件与接收记录。此操作不可恢复，确定删除吗？")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除文件", (d, w) -> deleteUri(e.uri))
                .create();
        dlg.setOnShowListener(d -> {
            View cancel = dlg.getButton(AlertDialog.BUTTON_NEGATIVE);
            if (cancel != null) cancel.requestFocus();
        });
        dlg.show();
    }

    private void deleteUri(final Uri uri) {
        ViewerChrome.IO.execute(() -> {
            final boolean ok = LocalFiles.delete(a, uri);
            if (ok) AutoSave.forgetUri(a, uri);
            main.post(() -> {
                ViewerChrome.toast(a, ok ? "已删除" : "删除失败：没有权限或文件已不存在");
                reload();
            });
        });
    }

    // ------------------------------------------------------------------ list adapter

    private static final class Holder {
        View card;
        FrameLayout badge;
        TextView ext;
        ImageView icon;
        ImageView thumb;
        TextView title;
        TextView meta;
        ImageView more;
    }

    private final class Adapter extends BaseAdapter {

        @Override
        public int getCount() {
            return shown.size();
        }

        @Override
        public Object getItem(int i) {
            return shown.get(i);
        }

        @Override
        public long getItemId(int i) {
            return i;
        }

        @Override
        public View getView(int pos, View cv, ViewGroup parent) {
            UiKit.Palette p = UiKit.palette(a);
            int sideDp = UiKit.isCompactScreen(a) ? 12 : 15;
            Holder h;
            if (cv == null) {
                h = new Holder();
                FrameLayout outer = new FrameLayout(a);
                outer.setPadding(UiKit.dp(a, sideDp), UiKit.dp(a, 3.5f),
                        UiKit.dp(a, sideDp), UiKit.dp(a, 3.5f));

                LinearLayout card = new LinearLayout(a);
                card.setOrientation(LinearLayout.HORIZONTAL);
                card.setGravity(Gravity.CENTER_VERTICAL);
                card.setBackground(UiKit.rippleRect(a, p.surface, p.rippleTeal, p.border, 15));
                card.setElevation(p.dark ? 0f : UiKit.dpf(a, 0.8f));
                card.setPadding(UiKit.dp(a, 12), UiKit.dp(a, 11), UiKit.dp(a, 6), UiKit.dp(a, 11));

                h.badge = new FrameLayout(a);
                UiKit.clipRounded(h.badge, 11);

                h.ext = new TextView(a);
                h.ext.setTextSize(10.5f);
                h.ext.setTypeface(null, Typeface.BOLD);
                h.ext.setGravity(Gravity.CENTER);
                h.badge.addView(h.ext, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                h.icon = new ImageView(a);
                h.badge.addView(h.icon, new FrameLayout.LayoutParams(
                        UiKit.dp(a, 20), UiKit.dp(a, 20), Gravity.CENTER));

                h.thumb = new ImageView(a);
                h.thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
                h.thumb.setVisibility(View.GONE);
                h.badge.addView(h.thumb, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                card.addView(h.badge, new LinearLayout.LayoutParams(UiKit.dp(a, 44), UiKit.dp(a, 44)));

                LinearLayout tc = new LinearLayout(a);
                tc.setOrientation(LinearLayout.VERTICAL);

                h.title = new TextView(a);
                h.title.setTextColor(p.textPrimary);
                h.title.setTextSize(14.5f);
                h.title.setTypeface(null, Typeface.BOLD);
                h.title.setMaxLines(2);
                h.title.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                tc.addView(h.title);

                h.meta = new TextView(a);
                h.meta.setTextColor(p.textSecondary);
                h.meta.setTextSize(12);
                h.meta.setSingleLine(true);
                h.meta.setEllipsize(TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                mLp.topMargin = UiKit.dp(a, 2.5f);
                tc.addView(h.meta, mLp);

                LinearLayout.LayoutParams tcLp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                tcLp.leftMargin = UiKit.dp(a, 12);
                tcLp.rightMargin = UiKit.dp(a, 4);
                card.addView(tc, tcLp);

                h.more = moreButton(a);
                card.addView(h.more, new LinearLayout.LayoutParams(UiKit.dp(a, 38), UiKit.dp(a, 38)));

                outer.addView(card, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                h.card = card;
                outer.setTag(h);
                cv = outer;
            } else {
                h = (Holder) cv.getTag();
            }

            final LocalFiles.Entry e = shown.get(pos);
            UiComponents.bindFileExtBadge(a, h.badge, h.ext, h.icon, e.name);
            if (LocalFiles.isImage(e.name)) {
                h.thumb.setTag(e.uri.toString());
                loadThumbAsync(e, h.thumb, h.ext, h.icon);
            } else {
                h.thumb.setTag(null);
                h.thumb.setImageDrawable(null);
                h.thumb.setVisibility(View.GONE);
            }

            h.title.setText(e.name);
            String sizeStr = e.size >= 0 ? TransferItem.formatSize(e.size) : "";
            String timeStr = e.modified > 0 ? TransferItem.formatTime(e.modified) : "";
            String meta = sizeStr;
            if (!timeStr.isEmpty()) {
                meta = meta.isEmpty() ? timeStr : (meta + " · " + timeStr);
            }
            h.meta.setText(meta);

            h.card.setOnClickListener(v -> open(e));
            h.card.setOnLongClickListener(v -> {
                showMenu(e);
                return true;
            });
            h.more.setOnClickListener(v -> showMenu(e));
            return cv;
        }
    }

    /** A compact "⋮" button used on file and receive cards. */
    static ImageView moreButton(Activity a) {
        UiKit.Palette p = UiKit.palette(a);
        ImageView more = new ImageView(a);
        more.setImageDrawable(UiKit.makeIcon(a, UiKit.ICON_MORE, p.textSecondary, 19));
        more.setScaleType(ImageView.ScaleType.CENTER);
        more.setBackground(UiKit.ripplePill(a, Color.TRANSPARENT, p.rippleTeal, Color.TRANSPARENT));
        more.setContentDescription("更多");
        return more;
    }
}
