package app.pocketlink;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

/** In-app viewer for text / code / config files (max 1 MiB shown, then truncated with a notice). */
final class TextFileViewer {

    private TextFileViewer() {
    }

    static void show(final Activity a, final Uri uri, final String name, final LocalFiles.Actions actions) {
        final ViewerChrome chrome = ViewerChrome.create(a, name, false);
        final ProgressBar spinner = new ProgressBar(a);
        chrome.content.addView(spinner, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        final String[] loaded = new String[1];
        chrome.addButton(a, "复制", true, v -> {
            if (loaded[0] == null) return;
            ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText(name, loaded[0]));
                ViewerChrome.toast(a, "已复制");
            }
        });
        chrome.addCommonActions(a, uri, name, TransferItem.KIND_FILE, actions);
        chrome.dialog.show();

        final Handler main = new Handler(Looper.getMainLooper());
        ViewerChrome.IO.execute(() -> {
            String text = null;
            final boolean[] truncated = {false};
            try {
                text = LocalFiles.readText(a, uri, LocalFiles.TEXT_VIEW_LIMIT, truncated);
            } catch (Exception | OutOfMemoryError ignored) {
                // shown below
            }
            final String result = text;
            main.post(() -> {
                if (!chrome.dialog.isShowing()) return;
                chrome.content.removeView(spinner);
                if (result == null) {
                    chrome.content.addView(ViewerChrome.message(a, "无法读取此文件，可尝试「系统打开」。",
                            UiKit.palette(a).textSecondary));
                    return;
                }
                loaded[0] = result;
                if (truncated[0]) {
                    chrome.subtitle.setText("文件超过 1 MiB，仅显示前 1 MiB 内容");
                    chrome.subtitle.setVisibility(android.view.View.VISIBLE);
                }
                ScrollView sv = new ScrollView(a);
                HorizontalScrollView hs = new HorizontalScrollView(a);
                TextView body = new TextView(a);
                body.setText(result);
                body.setTextColor(UiKit.palette(a).textPrimary);
                body.setTextSize(13.5f);
                body.setTypeface(Typeface.MONOSPACE);
                body.setTextIsSelectable(true);
                body.setLineSpacing(UiKit.dpf(a, 3), 1f);
                int p = UiKit.dp(a, 14);
                body.setPadding(p, p, p, p);
                hs.addView(body);
                sv.addView(hs);
                sv.setBackground(UiKit.roundedRect(a, UiKit.palette(a).surface, UiKit.palette(a).border, 14));
                FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT);
                int m = UiKit.dp(a, 10);
                lp.setMargins(m, m, m, m);
                chrome.content.addView(sv, lp);
            });
        });
    }
}
