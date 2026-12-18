package app.pocketlink;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.ProgressBar;

import java.io.InputStream;

/** Full-screen in-app image viewer for a saved Uri, with 系统打开 / 分享 / 删除. */
final class ImageFileViewer {

    private static final int MAX_EDGE = 2048;

    private ImageFileViewer() {
    }

    static void show(final Activity a, final Uri uri, final String name, long size,
                     final LocalFiles.Actions actions) {
        final ViewerChrome chrome = ViewerChrome.create(a, name, true);
        if (size > 0) {
            chrome.subtitle.setText(TransferItem.formatSize(size));
            chrome.subtitle.setVisibility(android.view.View.VISIBLE);
        }
        final ImageView iv = new ZoomImageView(a, false);
        chrome.content.addView(iv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        final ProgressBar spinner = new ProgressBar(a);
        chrome.content.addView(spinner, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        chrome.addCommonActions(a, uri, name, TransferItem.KIND_IMAGE, actions);
        final Bitmap[] holder = new Bitmap[1];
        chrome.dialog.setOnDismissListener(d -> {
            iv.setImageDrawable(null);
            if (holder[0] != null && !holder[0].isRecycled()) holder[0].recycle();
            holder[0] = null;
        });
        chrome.dialog.show();

        final Handler main = new Handler(Looper.getMainLooper());
        ViewerChrome.IO.execute(() -> {
            final Bitmap bmp = decode(a, uri);
            main.post(() -> {
                if (!chrome.dialog.isShowing()) {
                    if (bmp != null) bmp.recycle();
                    return;
                }
                spinner.setVisibility(android.view.View.GONE);
                if (bmp == null) {
                    chrome.content.addView(ViewerChrome.message(a, "无法在应用内预览此图片，可尝试「系统打开」。",
                            0xCCFFFFFF));
                    return;
                }
                holder[0] = bmp;
                iv.setImageBitmap(bmp);
            });
        });
    }

    static Bitmap decode(Activity a, Uri uri) {
        try {
            ImageDecoder.Source src = ImageDecoder.createSource(a.getContentResolver(), uri);
            return ImageDecoder.decodeBitmap(src, (decoder, info, s) -> {
                int w = info.getSize().getWidth();
                int h = info.getSize().getHeight();
                int edge = Math.max(w, h);
                if (edge > MAX_EDGE) {
                    float f = (float) MAX_EDGE / edge;
                    decoder.setTargetSize(Math.max(1, (int) (w * f)), Math.max(1, (int) (h * f)));
                }
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            });
        } catch (Exception | OutOfMemoryError e) {
            // Fall back to BitmapFactory with sampling.
        }
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            try (InputStream in = a.getContentResolver().openInputStream(uri)) {
                if (in == null) return null;
                BitmapFactory.decodeStream(in, null, o);
            }
            int sample = 1;
            while (Math.max(o.outWidth, o.outHeight) / sample > MAX_EDGE) sample *= 2;
            BitmapFactory.Options d = new BitmapFactory.Options();
            d.inSampleSize = sample;
            try (InputStream in = a.getContentResolver().openInputStream(uri)) {
                return in == null ? null : BitmapFactory.decodeStream(in, null, d);
            }
        } catch (Exception | OutOfMemoryError e) {
            return null;
        }
    }
}
