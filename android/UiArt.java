package app.pocketlink;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/**
 * Custom Canvas-drawn brand mark and minimalist empty-state illustrations for PocketLink 0.4.0.
 * Zero res/ dependencies; crisp at all screen densities and light/dark themes.
 */
final class UiArt {

    static final int ART_BRAND = 0;
    static final int ART_UNPAIRED = 1;
    static final int ART_EMPTY_INBOX = 2;
    static final int ART_EMPTY_FILES = 3;
    static final int ART_EMPTY_SEARCH = 4;

    private UiArt() {
    }

    /** Teal rounded-square brand mark (#007F73) with crisp white bidirectional transfer arrows. */
    static Drawable brandMark(Context ctx, float sizeDp) {
        int px = UiKit.dp(ctx, sizeDp);
        return new ArtDrawable(ART_BRAND, UiKit.palette(ctx), px, px);
    }

    /** Refined small illustration for unpaired hero or empty states. */
    static Drawable illustration(Context ctx, int artType, float widthDp, float heightDp) {
        return new ArtDrawable(artType, UiKit.palette(ctx), UiKit.dp(ctx, widthDp), UiKit.dp(ctx, heightDp));
    }

    private static final class ArtDrawable extends Drawable {
        private final int type;
        private final UiKit.Palette p;
        private final int wPx;
        private final int hPx;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);

        ArtDrawable(int type, UiKit.Palette p, int wPx, int hPx) {
            this.type = type;
            this.p = p;
            this.wPx = wPx;
            this.hPx = hPx;
            fill.setStyle(Paint.Style.FILL);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            stroke.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override
        public int getIntrinsicWidth() {
            return wPx;
        }

        @Override
        public int getIntrinsicHeight() {
            return hPx;
        }

        @Override
        public void draw(Canvas c) {
            Rect b = getBounds();
            float w = b.width();
            float h = b.height();
            if (w <= 0f || h <= 0f) {
                return;
            }
            c.save();
            c.translate(b.left, b.top);
            switch (type) {
                case ART_BRAND:
                    drawBrandSquare(c, 0f, 0f, Math.min(w, h));
                    break;
                case ART_UNPAIRED:
                    drawUnpaired(c, w, h);
                    break;
                case ART_EMPTY_INBOX:
                    drawEmptyInbox(c, w, h);
                    break;
                case ART_EMPTY_FILES:
                    drawEmptyFiles(c, w, h);
                    break;
                case ART_EMPTY_SEARCH:
                    drawEmptySearch(c, w, h);
                    break;
                default:
                    drawBrandSquare(c, 0f, 0f, Math.min(w, h));
                    break;
            }
            c.restore();
        }

        private void drawBrandSquare(Canvas c, float x, float y, float size) {
            float r = size * 0.27f;
            RectF box = new RectF(x, y, x + size, y + size);
            fill.setShader(new LinearGradient(
                    x, y, x + size * 0.35f, y + size,
                    0xFF008B7E, 0xFF006F64, Shader.TileMode.CLAMP));
            c.drawRoundRect(box, r, r, fill);
            fill.setShader(null);

            // Subtle inner highlight border for polish
            stroke.setColor(0x28FFFFFF);
            stroke.setStrokeWidth(Math.max(1f, size * 0.025f));
            RectF inset = new RectF(x + size * 0.02f, y + size * 0.02f,
                    x + size * 0.98f, y + size * 0.98f);
            c.drawRoundRect(inset, r * 0.95f, r * 0.95f, stroke);

            // Crisp white bidirectional arrows
            float u = size / 24f;
            stroke.setColor(Color.WHITE);
            stroke.setStrokeWidth(Math.max(1.8f, 2.25f * u));

            // Top arrow -> right
            c.drawLine(x + 5.6f * u, y + 9.2f * u, x + 18.2f * u, y + 9.2f * u, stroke);
            c.drawLine(x + 14.3f * u, y + 5.6f * u, x + 18.2f * u, y + 9.2f * u, stroke);
            c.drawLine(x + 14.3f * u, y + 12.8f * u, x + 18.2f * u, y + 9.2f * u, stroke);

            // Bottom arrow <- left
            c.drawLine(x + 18.4f * u, y + 14.8f * u, x + 5.8f * u, y + 14.8f * u, stroke);
            c.drawLine(x + 9.7f * u, y + 11.2f * u, x + 5.8f * u, y + 14.8f * u, stroke);
            c.drawLine(x + 9.7f * u, y + 18.4f * u, x + 5.8f * u, y + 14.8f * u, stroke);
        }

        private void drawUnpaired(Canvas c, float w, float h) {
            float u = Math.min(w, h) / 88f;
            float cx = w / 2f;
            float cy = h / 2f;

            // Soft mint halo rings
            fill.setColor(p.primarySoft);
            c.drawCircle(cx, cy, 41f * u, fill);

            stroke.setColor(p.primarySoftBorder);
            stroke.setStrokeWidth(1.2f * u);
            c.drawCircle(cx, cy, 34f * u, stroke);

            // Decorative subtle floating dots
            fill.setColor(p.primary);
            fill.setAlpha(90);
            c.drawCircle(cx - 33f * u, cy - 16f * u, 2.5f * u, fill);
            c.drawCircle(cx + 34f * u, cy + 14f * u, 3.0f * u, fill);
            fill.setAlpha(55);
            c.drawCircle(cx + 28f * u, cy - 26f * u, 2.0f * u, fill);
            fill.setAlpha(255);

            // Center brand square
            float brandSize = 48f * u;
            drawBrandSquare(c, cx - brandSize / 2f, cy - brandSize / 2f, brandSize);
        }

        private void drawEmptyInbox(Canvas c, float w, float h) {
            float u = Math.min(w, h) / 84f;
            float cx = w / 2f;
            float cy = h / 2f;

            // Soft backdrop disc
            fill.setColor(p.primarySoft);
            c.drawCircle(cx, cy, 38f * u, fill);

            // Subtle tilted back card
            c.save();
            c.rotate(-7f, cx, cy);
            fill.setColor(p.surface);
            stroke.setColor(p.primarySoftBorder);
            stroke.setStrokeWidth(1.5f * u);
            RectF backCard = new RectF(cx - 21f * u, cy - 20f * u, cx + 19f * u, cy + 10f * u);
            c.drawRoundRect(backCard, 7f * u, 7f * u, fill);
            c.drawRoundRect(backCard, 7f * u, 7f * u, stroke);
            c.restore();

            // Front inbox tray card
            fill.setColor(p.surface);
            stroke.setColor(p.primary);
            stroke.setStrokeWidth(2.0f * u);
            RectF frontCard = new RectF(cx - 23f * u, cy - 8f * u, cx + 23f * u, cy + 22f * u);
            c.drawRoundRect(frontCard, 9f * u, 9f * u, fill);
            c.drawRoundRect(frontCard, 9f * u, 9f * u, stroke);

            // Tray notch line
            Path notch = new Path();
            notch.moveTo(cx - 22f * u, cy + 5f * u);
            notch.lineTo(cx - 8f * u, cy + 5f * u);
            notch.quadTo(cx - 6f * u, cy + 12f * u, cx, cy + 12f * u);
            notch.quadTo(cx + 6f * u, cy + 12f * u, cx + 8f * u, cy + 5f * u);
            notch.lineTo(cx + 22f * u, cy + 5f * u);
            stroke.setColor(p.primarySoftBorder);
            stroke.setStrokeWidth(1.8f * u);
            c.drawPath(notch, stroke);

            // Clean downward receive arrow floating above tray
            stroke.setColor(p.primary);
            stroke.setStrokeWidth(2.2f * u);
            c.drawLine(cx, cy - 24f * u, cx, cy - 11f * u, stroke);
            c.drawLine(cx - 5f * u, cy - 15.5f * u, cx, cy - 10.5f * u, stroke);
            c.drawLine(cx + 5f * u, cy - 15.5f * u, cx, cy - 10.5f * u, stroke);
        }

        private void drawEmptyFiles(Canvas c, float w, float h) {
            float u = Math.min(w, h) / 84f;
            float cx = w / 2f;
            float cy = h / 2f;

            fill.setColor(p.primarySoft);
            c.drawCircle(cx, cy, 38f * u, fill);

            // Peeking paper sheet inside folder
            fill.setColor(p.surface);
            stroke.setColor(p.primarySoftBorder);
            stroke.setStrokeWidth(1.6f * u);
            RectF sheet = new RectF(cx - 14f * u, cy - 22f * u, cx + 16f * u, cy + 6f * u);
            c.drawRoundRect(sheet, 5f * u, 5f * u, fill);
            c.drawRoundRect(sheet, 5f * u, 5f * u, stroke);

            // Subtle text lines on sheet
            stroke.setColor(p.primarySoftBorder);
            stroke.setStrokeWidth(1.8f * u);
            c.drawLine(cx - 8f * u, cy - 14f * u, cx + 9f * u, cy - 14f * u, stroke);
            c.drawLine(cx - 8f * u, cy - 8.5f * u, cx + 4f * u, cy - 8.5f * u, stroke);

            // Folder body
            Path folder = new Path();
            folder.moveTo(cx - 24f * u, cy - 8f * u);
            folder.quadTo(cx - 24f * u, cy - 13f * u, cx - 19f * u, cy - 13f * u);
            folder.lineTo(cx - 7f * u, cy - 13f * u);
            folder.lineTo(cx - 2f * u, cy - 7f * u);
            folder.lineTo(cx + 19f * u, cy - 7f * u);
            folder.quadTo(cx + 24f * u, cy - 7f * u, cx + 24f * u, cy - 2f * u);
            folder.lineTo(cx + 24f * u, cy + 17f * u);
            folder.quadTo(cx + 24f * u, cy + 22f * u, cx + 19f * u, cy + 22f * u);
            folder.lineTo(cx - 19f * u, cy + 22f * u);
            folder.quadTo(cx - 24f * u, cy + 22f * u, cx - 24f * u, cy + 17f * u);
            folder.close();

            fill.setColor(p.surface);
            c.drawPath(folder, fill);
            stroke.setColor(p.primary);
            stroke.setStrokeWidth(2.0f * u);
            c.drawPath(folder, stroke);

            // Small teal accent bar on folder
            fill.setColor(p.primarySoft);
            c.drawRoundRect(new RectF(cx - 16f * u, cy + 10f * u, cx + 2f * u, cy + 14.5f * u),
                    2.5f * u, 2.5f * u, fill);
        }

        private void drawEmptySearch(Canvas c, float w, float h) {
            float u = Math.min(w, h) / 76f;
            float cx = w / 2f;
            float cy = h / 2f;

            fill.setColor(p.surfaceTint);
            c.drawCircle(cx, cy, 34f * u, fill);

            // Magnifier lens
            fill.setColor(p.surface);
            c.drawCircle(cx - 4f * u, cy - 4f * u, 16f * u, fill);
            stroke.setColor(p.primary);
            stroke.setStrokeWidth(2.3f * u);
            c.drawCircle(cx - 4f * u, cy - 4f * u, 16f * u, stroke);

            // Handle
            stroke.setStrokeWidth(3.0f * u);
            c.drawLine(cx + 8f * u, cy + 8f * u, cx + 19f * u, cy + 19f * u, stroke);

            // Subtle inner dash
            stroke.setColor(p.textMuted);
            stroke.setStrokeWidth(2.0f * u);
            c.drawLine(cx - 9f * u, cy - 4f * u, cx + 1f * u, cy - 4f * u, stroke);
        }

        @Override
        public void setAlpha(int alpha) {
            fill.setAlpha(alpha);
            stroke.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            fill.setColorFilter(colorFilter);
            stroke.setColorFilter(colorFilter);
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
