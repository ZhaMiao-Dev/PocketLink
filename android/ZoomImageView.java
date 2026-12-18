package app.pocketlink;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.drawable.Drawable;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.widget.ImageView;

/** Reuse the decoded bitmap. Photos initially fit the viewport, documents fit its width. */
final class ZoomImageView extends ImageView {
    private final Matrix matrix = new Matrix();
    private final boolean document;
    private final ScaleGestureDetector pinch;
    private final GestureDetector gestures;
    private float base, scale, x, y;

    ZoomImageView(Context context, boolean document) {
        super(context);
        this.document = document;
        setScaleType(ScaleType.MATRIX);
        setContentDescription((document ? "文档页面" : "图片") + "，双击缩放，双指调整大小");
        setOnClickListener(v -> toggle(getWidth() / 2f, getHeight() / 2f));
        pinch = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector d) {
                zoom(scale * d.getScaleFactor(), d.getFocusX(), d.getFocusY());
                return true;
            }
        });
        pinch.setQuickScaleEnabled(false);
        gestures = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }
            @Override public boolean onDoubleTap(MotionEvent e) {
                toggle(e.getX(), e.getY());
                return true;
            }
            @Override public boolean onScroll(MotionEvent first, MotionEvent e, float dx, float dy) {
                if (e.getPointerCount() == 1 && !pinch.isInProgress()) {
                    x -= dx;
                    y -= dy;
                    position();
                }
                return true;
            }
        });
        gestures.setIsLongpressEnabled(false);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (getDrawable() == null) return false;
        pinch.onTouchEvent(e);
        gestures.onTouchEvent(e);
        return true;
    }

    @Override public void setImageBitmap(Bitmap bitmap) {
        super.setImageBitmap(bitmap);
        reset();
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        reset();
    }

    private void reset() {
        Drawable d = getDrawable();
        if (d == null || getWidth() == 0 || getHeight() == 0) return;
        base = (float) getWidth() / d.getIntrinsicWidth();
        if (!document) base = Math.min(base, (float) getHeight() / d.getIntrinsicHeight());
        scale = base;
        x = y = 0;
        position();
    }

    private void toggle(float fx, float fy) {
        zoom(scale > base * 1.01f ? base : base * 2.5f, fx, fy);
    }

    private void zoom(float target, float fx, float fy) {
        if (scale <= 0) return;
        float next = Math.max(base, Math.min(base * 5f, target));
        x = fx + (x - fx) * next / scale;
        y = fy + (y - fy) * next / scale;
        scale = next;
        position();
    }

    private static float clamp(float offset, float spare) {
        return spare >= 0 ? spare / 2 : Math.max(spare, Math.min(0, offset));
    }

    private void position() {
        Drawable d = getDrawable();
        if (d == null) return;
        x = clamp(x, getWidth() - d.getIntrinsicWidth() * scale);
        y = clamp(y, getHeight() - d.getIntrinsicHeight() * scale);
        matrix.setScale(scale, scale);
        matrix.postTranslate(x, y);
        setImageMatrix(matrix);
    }
}
