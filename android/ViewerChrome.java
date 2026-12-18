package app.pocketlink;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.graphics.Color;
import android.net.Uri;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Shared full-screen chrome (top title bar + bottom action bar) for the in-app viewers. */
final class ViewerChrome {

    /** Background decode/render thread for viewers (never the main thread or the save queue). */
    static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "pocketlink-viewer");
        t.setDaemon(true);
        return t;
    });

    final Dialog dialog;
    final FrameLayout content;
    final TextView title;
    final TextView subtitle;
    final LinearLayout bottom;
    private final boolean dark;

    private ViewerChrome(Dialog dialog, FrameLayout content, TextView title,
                         TextView subtitle, LinearLayout bottom, boolean dark) {
        this.dialog = dialog;
        this.content = content;
        this.title = title;
        this.subtitle = subtitle;
        this.bottom = bottom;
        this.dark = dark;
    }

    static ViewerChrome create(final Activity a, String name, boolean forceDark) {
        final boolean dark = forceDark || UiKit.isDark(a);
        final Dialog dialog = new Dialog(a, dark ? android.R.style.Theme_Black_NoTitleBar_Fullscreen
                : android.R.style.Theme_DeviceDefault_Light_NoActionBar_Fullscreen);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        int bg = dark ? 0xFF0A1114 : UiKit.COLOR_BG;
        int barBg = dark ? 0xD90E171B : UiKit.COLOR_SURFACE;
        int ink = dark ? Color.WHITE : UiKit.COLOR_TEXT_PRIMARY;
        int dividerColor = dark ? 0x22FFFFFF : UiKit.COLOR_BORDER;

        LinearLayout root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(bg);

        LinearLayout top = new LinearLayout(a);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setBackgroundColor(barBg);
        UiKit.applySafeAreaPadding(top, true, false, 16, 10, 12, 10);

        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(a);
        title.setText(name);
        title.setTextColor(ink);
        title.setTextSize(15);
        title.setTypeface(UiKit.mediumTypeface());
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        col.addView(title);

        TextView sub = new TextView(a);
        sub.setTextColor(dark ? 0xB8FFFFFF : UiKit.COLOR_TEXT_SECONDARY);
        sub.setTextSize(12);
        sub.setSingleLine(true);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        sub.setVisibility(View.GONE);
        col.addView(sub);

        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        colLp.rightMargin = UiKit.dp(a, 10);
        top.addView(col, colLp);

        TextView close = UiComponents.createSmallPill(a, "关闭",
                dark ? Color.WHITE : UiKit.COLOR_PRIMARY,
                dark ? 0x2EFFFFFF : UiKit.COLOR_PRIMARY_SOFT,
                dark ? 0x33FFFFFF : UiKit.COLOR_PRIMARY_SOFT_BORDER);
        close.setOnClickListener(v -> dialog.dismiss());
        top.addView(close);

        root.addView(top, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View topDiv = new View(a);
        topDiv.setBackgroundColor(dividerColor);
        root.addView(topDiv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, UiKit.dp(a, 1))));

        FrameLayout content = new FrameLayout(a);
        root.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        View bottomDiv = new View(a);
        bottomDiv.setBackgroundColor(dividerColor);
        root.addView(bottomDiv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, UiKit.dp(a, 1))));

        // NOTE: bottom MUST remain a direct child of root (PdfViewerDialog attaches its 2nd row to bottom.getParent()).
        LinearLayout bottom = new LinearLayout(a);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        bottom.setGravity(Gravity.CENTER);
        bottom.setBackgroundColor(barBg);
        UiKit.applySafeAreaPadding(bottom, false, true, 12, 10, 12, 14);
        root.addView(bottom, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        dialog.setContentView(root);
        Window win = dialog.getWindow();
        if (win != null) {
            win.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
            UiKit.setupWindowEdgeToEdge(win, !dark);
        }
        return new ViewerChrome(dialog, content, title, sub, bottom, dark);
    }

    TextView addButton(Activity a, String text, boolean primary, View.OnClickListener l) {
        int fg;
        int bg;
        int stroke;
        if (primary) {
            fg = Color.WHITE;
            bg = UiKit.COLOR_PRIMARY;
            stroke = Color.TRANSPARENT;
        } else if (dark) {
            fg = Color.WHITE;
            bg = 0x26FFFFFF;
            stroke = 0x33FFFFFF;
        } else {
            fg = UiKit.COLOR_PRIMARY;
            bg = UiKit.COLOR_PRIMARY_SOFT;
            stroke = UiKit.COLOR_PRIMARY_SOFT_BORDER;
        }
        if (text != null && text.startsWith("删除")) {
            fg = dark ? 0xFFFFBEBB : UiKit.COLOR_DANGER;
            bg = dark ? 0x40A33535 : UiKit.COLOR_DANGER_SOFT;
            stroke = Color.TRANSPARENT;
        }
        TextView b = UiComponents.createSmallPill(a, text, fg, bg, stroke);
        b.setTextSize(13.5f);
        b.setPadding(UiKit.dp(a, 5), UiKit.dp(a, 8), UiKit.dp(a, 5), UiKit.dp(a, 8));
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(UiKit.dp(a, 44));
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, text.length() > 2 ? 1.55f : 1f);
        lp.leftMargin = UiKit.dp(a, 3);
        lp.rightMargin = UiKit.dp(a, 3);
        bottom.addView(b, lp);
        return b;
    }

    /** Adds the common 系统打开 / 分享 / 删除 buttons. */
    void addCommonActions(final Activity a, final Uri uri, final String name, final String kind,
                          final LocalFiles.Actions actions) {
        addButton(a, "系统打开", false, v -> LocalFiles.openExternal(a, uri, name, kind, false));
        addButton(a, "分享", false, v -> LocalFiles.share(a, uri, name, kind));
        if (actions instanceof LocalFiles.MenuActions) {
            addButton(a, "更多", false, v -> ((LocalFiles.MenuActions) actions).onMore(dialog::dismiss));
        } else if (actions != null) {
            addButton(a, "删除文件", false, v -> {
                final AlertDialog dlg = new AlertDialog.Builder(a, UiKit.dialogTheme(a))
                        .setTitle("删除文件")
                        .setMessage("将永久删除手机上的本地文件「" + name + "」，不会删除其他文件与接收记录。此操作不可恢复，确定删除吗？")
                        .setNegativeButton("取消", null)
                        .setPositiveButton("删除文件", (d, w) -> {
                            dialog.dismiss();
                            actions.onDelete(uri);
                        })
                        .create();
                dlg.setOnShowListener(d -> {
                    View cancel = dlg.getButton(AlertDialog.BUTTON_NEGATIVE);
                    if (cancel != null) cancel.requestFocus();
                });
                dlg.show();
            });
        }
    }

    static TextView message(Activity a, String text, int color) {
        TextView tv = new TextView(a);
        tv.setText(text);
        tv.setTextColor(color);
        tv.setTextSize(14);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(UiKit.dp(a, 24), UiKit.dp(a, 24), UiKit.dp(a, 24), UiKit.dp(a, 24));
        return tv;
    }

    static void toast(Activity a, String s) {
        Toast.makeText(a, s, Toast.LENGTH_SHORT).show();
    }
}
