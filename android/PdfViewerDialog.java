package app.pocketlink;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

/**
 * In-app PDF viewer using the platform PdfRenderer. All renderer calls run on {@link ViewerChrome#IO}
 * (single thread, as PdfRenderer is not thread-safe); renderer and descriptor are closed on dismiss.
 */
final class PdfViewerDialog {

    private final Activity a;
    private final Uri uri;
    private final ViewerChrome chrome;
    private final ImageView page;
    private final ProgressBar spinner;
    private final TextView pageLabel;
    private final Handler main = new Handler(Looper.getMainLooper());

    // Accessed only on ViewerChrome.IO
    private ParcelFileDescriptor pfd;
    private PdfRenderer renderer;
    private volatile boolean closed;
    private volatile int count;
    private int index;
    private Bitmap current;

    private PdfViewerDialog(Activity a, Uri uri, String name, LocalFiles.Actions actions) {
        this.a = a;
        this.uri = uri;
        chrome = ViewerChrome.create(a, name, false);

        page = new ZoomImageView(a, true);
        page.setBackgroundColor(Color.WHITE);
        int pad = UiKit.dp(a, 8);
        FrameLayout.LayoutParams layout = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        layout.setMargins(pad, pad, pad, pad);
        chrome.content.addView(page, layout);
        spinner = new ProgressBar(a);
        chrome.content.addView(spinner, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        chrome.addButton(a, "上一页", false, v -> go(-1));
        pageLabel = new TextView(a);
        pageLabel.setTextColor(UiKit.palette(a).textPrimary);
        pageLabel.setTextSize(14);
        pageLabel.setPadding(UiKit.dp(a, 6), 0, UiKit.dp(a, 6), 0);
        pageLabel.setText("第 - / - 页");
        chrome.bottom.addView(pageLabel);
        chrome.addButton(a, "下一页", false, v -> go(1));

        // Second row for open/share
        android.widget.LinearLayout row2 = new android.widget.LinearLayout(a);
        row2.setGravity(Gravity.CENTER);
        ViewGroup parent = (ViewGroup) chrome.bottom.getParent();
        parent.addView(row2, new android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        row2.setBackgroundColor(UiKit.palette(a).surface);
        row2.setPadding(0, 0, 0, UiKit.dp(a, 6));
        // Move safe-area padding to the last row: keep simple by reusing chrome helpers on a temp chrome bottom
        final android.widget.LinearLayout firstRow = chrome.bottom;
        addTo(row2, "系统打开", v -> LocalFiles.openExternal(a, uri, name, TransferItem.KIND_FILE, false));
        addTo(row2, "分享", v -> LocalFiles.share(a, uri, name, TransferItem.KIND_FILE));
        if (actions instanceof LocalFiles.MenuActions) {
            addTo(row2, "更多", v -> ((LocalFiles.MenuActions) actions).onMore(chrome.dialog::dismiss));
        } else if (actions != null) {
            addTo(row2, "删除文件", v -> {
                final android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(a, UiKit.dialogTheme(a))
                        .setTitle("删除文件")
                        .setMessage("将永久删除手机上的本地文件「" + name + "」，不会删除其他文件与接收记录。此操作不可恢复，确定删除吗？")
                        .setNegativeButton("取消", null)
                        .setPositiveButton("删除文件", (d, w) -> {
                            chrome.dialog.dismiss();
                            actions.onDelete(uri);
                        })
                        .create();
                dlg.setOnShowListener(d -> {
                    View cancel = dlg.getButton(android.app.AlertDialog.BUTTON_NEGATIVE);
                    if (cancel != null) cancel.requestFocus();
                });
                dlg.show();
            });
        }
        UiKit.applySafeAreaPadding(firstRow, false, false, 12, 8, 12, 4);
        UiKit.applySafeAreaPadding(row2, false, true, 12, 2, 12, 12);

        chrome.dialog.setOnDismissListener(d -> {
            closed = true;
            page.setImageDrawable(null);
            ViewerChrome.IO.execute(this::closeAll);
        });
    }

    private void addTo(android.widget.LinearLayout row, String text, View.OnClickListener l) {
        UiKit.Palette palette = UiKit.palette(a);
        boolean danger = text != null && text.startsWith("删除");
        TextView b = UiComponents.createSmallPill(a, text, danger ? palette.danger : palette.primary,
                danger ? palette.dangerSoft : palette.primarySoft,
                Color.TRANSPARENT);
        b.setTextSize(14);
        b.setPadding(UiKit.dp(a, 8), UiKit.dp(a, 9), UiKit.dp(a, 8), UiKit.dp(a, 9));
        b.setMinHeight(UiKit.dp(a, 44));
        b.setGravity(Gravity.CENTER);
        b.setOnClickListener(l);
        android.widget.LinearLayout.LayoutParams lp = new android.widget.LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, text.length() > 2 ? 1.4f : 1f);
        lp.leftMargin = UiKit.dp(a, 5);
        lp.rightMargin = UiKit.dp(a, 5);
        row.addView(b, lp);
    }

    static void show(Activity a, Uri uri, String name, LocalFiles.Actions actions) {
        PdfViewerDialog v = new PdfViewerDialog(a, uri, name, actions);
        v.chrome.dialog.show();
        final int width = Math.max(720, Math.min(2000, a.getResources().getDisplayMetrics().widthPixels * 2));
        ViewerChrome.IO.execute(() -> v.openAndRender(width));
    }

    private void openAndRender(int width) {
        try {
            pfd = a.getContentResolver().openFileDescriptor(uri, "r");
            if (pfd == null) throw new java.io.IOException("无法读取");
            renderer = new PdfRenderer(pfd);
            count = renderer.getPageCount();
            if (count <= 0) throw new java.io.IOException("空文档");
            renderPage(0, width);
        } catch (Exception | OutOfMemoryError e) {
            closeAll();
            main.post(() -> {
                if (closed) return;
                spinner.setVisibility(View.GONE);
                chrome.content.addView(ViewerChrome.message(a,
                        "无法在应用内打开此 PDF（可能已加密或损坏），请用「系统打开」。", UiKit.palette(a).textSecondary));
            });
        }
    }

    private void go(final int delta) {
        final int width = Math.max(720, Math.min(2000, a.getResources().getDisplayMetrics().widthPixels * 2));
        spinner.setVisibility(View.VISIBLE);
        ViewerChrome.IO.execute(() -> {
            if (renderer == null || closed) return;
            int target = index + delta;
            if (target < 0 || target >= count) {
                main.post(() -> spinner.setVisibility(View.GONE));
                return;
            }
            try {
                renderPage(target, width);
            } catch (Exception | OutOfMemoryError e) {
                main.post(() -> {
                    spinner.setVisibility(View.GONE);
                    ViewerChrome.toast(a, "该页渲染失败");
                });
            }
        });
    }

    /** IO thread only. */
    private void renderPage(int i, int width) {
        if (closed || renderer == null) return;
        Bitmap bmp;
        try (PdfRenderer.Page p = renderer.openPage(i)) {
            int w = width;
            int h = (int) ((long) w * p.getHeight() / Math.max(1, p.getWidth()));
            if ((long) w * h > 12_000_000L) { // memory guard for very tall pages
                double s = Math.sqrt(12_000_000.0 / ((double) w * h));
                w = (int) (w * s);
                h = (int) (h * s);
            }
            bmp = Bitmap.createBitmap(Math.max(1, w), Math.max(1, h), Bitmap.Config.ARGB_8888);
            bmp.eraseColor(Color.WHITE);
            p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
        }
        index = i;
        final Bitmap shown = bmp;
        final int total = count;
        final int no = i + 1;
        main.post(() -> {
            if (closed) {
                shown.recycle();
                return;
            }
            Bitmap old = current;
            current = shown;
            page.setImageBitmap(shown);
            if (old != null && old != shown) old.recycle();
            spinner.setVisibility(View.GONE);
            pageLabel.setText("第 " + no + " / " + total + " 页");
        });
    }

    /** IO thread only. */
    private void closeAll() {
        try {
            if (renderer != null) renderer.close();
        } catch (RuntimeException ignored) {
        }
        renderer = null;
        try {
            if (pfd != null) pfd.close();
        } catch (java.io.IOException ignored) {
        }
        pfd = null;
        main.post(() -> {
            if (closed && current != null) {
                current.recycle();
                current = null;
            }
        });
    }
}
