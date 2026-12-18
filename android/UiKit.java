package app.pocketlink;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.Switch;

/**
 * Native UI design tokens (0.4.0), light/dark theme palette, drawable helpers,
 * vector-drawn icons, and edge-to-edge safe-area insets.
 * Zero androidx and zero res/ dependencies.
 */
public final class UiKit {

    // Core 0.4.0 light palette (desktop-aligned: #007F73 primary, #172B31 ink, #F5F7F8 canvas)
    public static final int COLOR_BG = 0xFFF5F7F8;
    public static final int COLOR_SURFACE = 0xFFFFFFFF;
    public static final int COLOR_SURFACE_TINT = 0xFFECF1F3;
    public static final int COLOR_BORDER = 0xFFE2E9EC;
    public static final int COLOR_DIVIDER = 0xFFEDF2F4;

    public static final int COLOR_PRIMARY = 0xFF007F73;
    public static final int COLOR_PRIMARY_DARK = 0xFF00645B;
    public static final int COLOR_PRIMARY_SOFT = 0xFFE0F3F0;
    public static final int COLOR_PRIMARY_SOFT_BORDER = 0xFFB5E0DA;
    public static final int COLOR_ACCENT = 0xFF009B8D;

    public static final int COLOR_TEXT_PRIMARY = 0xFF172B31;
    public static final int COLOR_TEXT_SECONDARY = 0xFF566B72;
    public static final int COLOR_TEXT_MUTED = 0xFF83969D;
    public static final int COLOR_NAV_INACTIVE = 0xFF687A82;

    public static final int COLOR_SUCCESS = 0xFF0C8765;
    public static final int COLOR_SUCCESS_SOFT = 0xFFE1F5EE;
    public static final int COLOR_DANGER = 0xFFCF3F3F;
    public static final int COLOR_DANGER_SOFT = 0xFFFDECEC;
    public static final int COLOR_AMBER = 0xFFB56800;
    public static final int COLOR_AMBER_SOFT = 0xFFFFF4E2;
    public static final int COLOR_BLUE = 0xFF2568AD;
    public static final int COLOR_BLUE_SOFT = 0xFFEAF3FF;
    public static final int COLOR_PURPLE = 0xFF6A45BE;
    public static final int COLOR_PURPLE_SOFT = 0xFFF3EDFF;

    public static final int COLOR_RIPPLE_TEAL = 0x22007F73;
    public static final int COLOR_RIPPLE_LIGHT = 0x44FFFFFF;

    public static final int ICON_QR = 1;
    public static final int ICON_KEY = 2;
    public static final int ICON_TEXT = 3;
    public static final int ICON_IMAGE = 4;
    public static final int ICON_FILE = 5;
    public static final int ICON_REFRESH = 6;
    public static final int ICON_LINK = 7;
    public static final int ICON_BACK = 8;
    public static final int ICON_TORCH = 9;
    public static final int ICON_RECEIVE = 10;
    public static final int ICON_SEND = 11;
    public static final int ICON_SETTINGS = 12;
    public static final int ICON_COPY = 13;
    public static final int ICON_SEARCH = 14;
    public static final int ICON_CHECK = 15;
    public static final int ICON_OPEN = 16;
    public static final int ICON_DOWNLOAD = 17;
    public static final int ICON_DESKTOP = 18;
    public static final int ICON_CLIPBOARD = 19;
    public static final int ICON_CLOSE = 20;
    public static final int ICON_TRASH = 21;
    public static final int ICON_BELL = 22;
    public static final int ICON_FOLDER = 23;
    public static final int ICON_MORE = 24;
    public static final int ICON_SHARE = 25;
    public static final int ICON_CHEVRON = 26;
    public static final int ICON_INFO = 27;
    public static final int ICON_PLUS = 28;
    public static final int ICON_CHAT = 29;

    /** Theme-aware color tokens supporting system Light & Dark modes. */
    public static final class Palette {
        public final boolean dark;
        public final int bg;
        public final int surface;
        public final int surfaceTint;
        public final int inputBg;
        public final int border;
        public final int divider;

        public final int primary;
        public final int primaryButton;
        public final int primaryDark;
        public final int primarySoft;
        public final int primarySoftBorder;
        public final int onPrimary;

        public final int textPrimary;
        public final int textSecondary;
        public final int textMuted;
        public final int navInactive;

        public final int success;
        public final int successSoft;
        public final int danger;
        public final int dangerSoft;
        public final int dangerBorder;
        public final int amber;
        public final int amberSoft;
        public final int amberBorder;
        public final int blue;
        public final int blueSoft;
        public final int purple;
        public final int purpleSoft;

        public final int rippleTeal;
        public final int rippleLight;
        public final int switchThumbOff;
        public final int switchTrackOn;
        public final int switchTrackOff;

        public final int bubbleOutBg;
        public final int bubbleOutBorder;
        public final int bubbleOutText;
        public final int bubbleInBg;
        public final int bubbleInBorder;
        public final int selectedBg;
        public final int selectedBorder;
        public final int snackbarBg;
        public final int snackbarText;

        private Palette(boolean dark) {
            this.dark = dark;
            if (!dark) {
                this.bg = COLOR_BG;
                this.surface = COLOR_SURFACE;
                this.surfaceTint = COLOR_SURFACE_TINT;
                this.inputBg = 0xFFF5F7F8;
                this.border = COLOR_BORDER;
                this.divider = COLOR_DIVIDER;

                this.primary = COLOR_PRIMARY;
                this.primaryButton = COLOR_PRIMARY;
                this.primaryDark = COLOR_PRIMARY_DARK;
                this.primarySoft = COLOR_PRIMARY_SOFT;
                this.primarySoftBorder = COLOR_PRIMARY_SOFT_BORDER;
                this.onPrimary = Color.WHITE;

                this.textPrimary = COLOR_TEXT_PRIMARY;
                this.textSecondary = COLOR_TEXT_SECONDARY;
                this.textMuted = COLOR_TEXT_MUTED;
                this.navInactive = COLOR_NAV_INACTIVE;

                this.success = COLOR_SUCCESS;
                this.successSoft = COLOR_SUCCESS_SOFT;
                this.danger = COLOR_DANGER;
                this.dangerSoft = COLOR_DANGER_SOFT;
                this.dangerBorder = 0xFFF2C4C4;
                this.amber = COLOR_AMBER;
                this.amberSoft = COLOR_AMBER_SOFT;
                this.amberBorder = 0xFFF0D7AF;
                this.blue = COLOR_BLUE;
                this.blueSoft = COLOR_BLUE_SOFT;
                this.purple = COLOR_PURPLE;
                this.purpleSoft = COLOR_PURPLE_SOFT;

                this.rippleTeal = COLOR_RIPPLE_TEAL;
                this.rippleLight = COLOR_RIPPLE_LIGHT;
                this.switchThumbOff = 0xFFFFFFFF;
                this.switchTrackOn = 0xFF7CC7BF;
                this.switchTrackOff = 0xFFD0DADE;

                this.bubbleOutBg = 0xFFD7F2EE;
                this.bubbleOutBorder = 0xFFB2DFD8;
                this.bubbleOutText = 0xFF102A2E;
                this.bubbleInBg = 0xFFFFFFFF;
                this.bubbleInBorder = 0xFFE2E9EC;
                this.selectedBg = 0x1A007F73;
                this.selectedBorder = 0xFF007F73;
                this.snackbarBg = 0xFF1A2D33;
                this.snackbarText = 0xFFFFFFFF;
            } else {
                this.bg = 0xFF0E1518;
                this.surface = 0xFF162126;
                this.surfaceTint = 0xFF1E2D33;
                this.inputBg = 0xFF111A1E;
                this.border = 0xFF26373E;
                this.divider = 0xFF203036;

                this.primary = 0xFF2EC4B4;
                this.primaryButton = 0xFF008578;
                this.primaryDark = 0xFF56D8CA;
                this.primarySoft = 0xFF143533;
                this.primarySoftBorder = 0xFF21524E;
                this.onPrimary = Color.WHITE;

                this.textPrimary = 0xFFEDF3F5;
                this.textSecondary = 0xFF9EB0B7;
                this.textMuted = 0xFF6D8189;
                this.navInactive = 0xFF81959D;

                this.success = 0xFF3AD0A3;
                this.successSoft = 0xFF13362C;
                this.danger = 0xFFF27272;
                this.dangerSoft = 0xFF391E21;
                this.dangerBorder = 0xFF5B2C30;
                this.amber = 0xFFECAA4F;
                this.amberSoft = 0xFF362815;
                this.amberBorder = 0xFF563F1F;
                this.blue = 0xFF6EACEE;
                this.blueSoft = 0xFF182C41;
                this.purple = 0xFFA98DFC;
                this.purpleSoft = 0xFF28203F;

                this.rippleTeal = 0x332EC4B4;
                this.rippleLight = 0x33FFFFFF;
                this.switchThumbOff = 0xFFDCE4E7;
                this.switchTrackOn = 0xFF1D6E66;
                this.switchTrackOff = 0xFF33454C;

                this.bubbleOutBg = 0xFF143E3A;
                this.bubbleOutBorder = 0xFF21625B;
                this.bubbleOutText = 0xFFE9F6F4;
                this.bubbleInBg = 0xFF162126;
                this.bubbleInBorder = 0xFF26373E;
                this.selectedBg = 0x2A2EC4B4;
                this.selectedBorder = 0xFF2EC4B4;
                this.snackbarBg = 0xFF24363D;
                this.snackbarText = 0xFFEDF3F5;
            }
        }
    }

    private static final Palette LIGHT_PALETTE = new Palette(false);
    private static final Palette DARK_PALETTE = new Palette(true);

    private UiKit() {
    }

    public static boolean isDark(Context ctx) {
        if (ctx == null) {
            return false;
        }
        int mode = ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return mode == Configuration.UI_MODE_NIGHT_YES;
    }

    public static Palette palette(Context ctx) {
        return isDark(ctx) ? DARK_PALETTE : LIGHT_PALETTE;
    }

    public static int dialogTheme(Context ctx) {
        return isDark(ctx)
                ? android.R.style.Theme_Material_Dialog_Alert
                : android.R.style.Theme_Material_Light_Dialog_Alert;
    }

    public static boolean isCompactScreen(Context ctx) {
        if (ctx == null) {
            return false;
        }
        Configuration cfg = ctx.getResources().getConfiguration();
        return cfg.screenWidthDp > 0 && cfg.screenWidthDp < 360;
    }

    public static boolean isLargeFont(Context ctx) {
        if (ctx == null) {
            return false;
        }
        return ctx.getResources().getConfiguration().fontScale >= 1.15f;
    }

    public static int dp(Context ctx, float dp) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, dp, ctx.getResources().getDisplayMetrics()));
    }

    public static float dpf(Context ctx, float dp) {
        return TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, dp, ctx.getResources().getDisplayMetrics());
    }

    public static Typeface mediumTypeface() {
        return Typeface.create("sans-serif-medium", Typeface.NORMAL);
    }

    public static GradientDrawable roundedRect(Context ctx, int fillColor, int strokeColor, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(fillColor);
        d.setCornerRadius(dpf(ctx, radiusDp));
        if (strokeColor != Color.TRANSPARENT) {
            d.setStroke(Math.max(1, dp(ctx, 1)), strokeColor);
        }
        return d;
    }

    public static GradientDrawable roundedRectRadii(Context ctx, int fillColor, int strokeColor,
                                                    float tlDp, float trDp, float brDp, float blDp) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(fillColor);
        float tl = dpf(ctx, tlDp);
        float tr = dpf(ctx, trDp);
        float br = dpf(ctx, brDp);
        float bl = dpf(ctx, blDp);
        d.setCornerRadii(new float[]{tl, tl, tr, tr, br, br, bl, bl});
        if (strokeColor != Color.TRANSPARENT) {
            d.setStroke(Math.max(1, dp(ctx, 1)), strokeColor);
        }
        return d;
    }

    public static GradientDrawable pillRect(Context ctx, int fillColor, int strokeColor) {
        return roundedRect(ctx, fillColor, strokeColor, 999f);
    }

    public static Drawable rippleRect(Context ctx, int fillColor, int rippleColor, int strokeColor, float radiusDp) {
        GradientDrawable content = roundedRect(ctx, fillColor, strokeColor, radiusDp);
        GradientDrawable mask = roundedRect(ctx, Color.WHITE, Color.TRANSPARENT, radiusDp);
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask);
    }

    public static Drawable ripplePill(Context ctx, int fillColor, int rippleColor, int strokeColor) {
        return rippleRect(ctx, fillColor, rippleColor, strokeColor, 999f);
    }

    public static void clipRounded(final View view, final float radiusDp) {
        view.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline outline) {
                outline.setRoundRect(0, 0, v.getWidth(), v.getHeight(), dpf(v.getContext(), radiusDp));
            }
        });
        view.setClipToOutline(true);
    }

    public static void styleSwitch(Switch sw) {
        if (sw == null) {
            return;
        }
        Palette p = palette(sw.getContext());
        int[][] states = new int[][]{
                new int[]{android.R.attr.state_checked},
                new int[]{-android.R.attr.state_checked}
        };
        ColorStateList thumbTint = new ColorStateList(states, new int[]{p.primary, p.switchThumbOff});
        ColorStateList trackTint = new ColorStateList(states, new int[]{p.switchTrackOn, p.switchTrackOff});
        sw.setThumbTintList(thumbTint);
        sw.setTrackTintList(trackTint);
    }

    /**
     * Enables edge-to-edge transparent system bars with proper light/dark bar icon contrast.
     * Preserves Android 16 PhoneWindow decor initialization fix.
     */
    @SuppressWarnings("deprecation")
    public static void setupEdgeToEdge(Activity activity, boolean lightBars) {
        if (activity == null) {
            return;
        }
        setupWindowEdgeToEdge(activity.getWindow(), lightBars);
    }

    @SuppressWarnings("deprecation")
    public static void setupWindowEdgeToEdge(Window window, boolean lightBars) {
        if (window == null) {
            return;
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 29) {
            window.setNavigationBarContrastEnforced(false);
        }

        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false);
            // Android 16 PhoneWindow can still have a null decor during onCreate.
            View decor = window.getDecorView();
            if (decor != null) {
                WindowInsetsController ctrl = decor.getWindowInsetsController();
                if (ctrl != null) {
                    int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                            | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                    ctrl.setSystemBarsAppearance(lightBars ? mask : 0, mask);
                }
            }
        } else {
            View decor = window.getDecorView();
            if (decor != null) {
                int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
                if (lightBars) {
                    flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                            | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                }
                decor.setSystemUiVisibility(flags);
            }
        }
    }

    /**
     * Applies safe-area padding for status bar, navigation bar, and display cutouts.
     */
    @SuppressWarnings("deprecation")
    public static void applySafeAreaPadding(
            final View view,
            final boolean applyTop,
            final boolean applyBottom,
            final int extraLeftDp,
            final int extraTopDp,
            final int extraRightDp,
            final int extraBottomDp
    ) {
        final Context ctx = view.getContext();
        final int baseLeft = dp(ctx, extraLeftDp);
        final int baseTop = dp(ctx, extraTopDp);
        final int baseRight = dp(ctx, extraRightDp);
        final int baseBottom = dp(ctx, extraBottomDp);

        view.setPadding(baseLeft, baseTop, baseRight, baseBottom);
        view.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                int topInset;
                int bottomInset;
                int leftInset;
                int rightInset;
                if (Build.VERSION.SDK_INT >= 30) {
                    android.graphics.Insets sys = insets.getInsets(
                            WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                    topInset = sys.top;
                    bottomInset = sys.bottom;
                    leftInset = sys.left;
                    rightInset = sys.right;
                } else {
                    topInset = insets.getSystemWindowInsetTop();
                    bottomInset = insets.getSystemWindowInsetBottom();
                    leftInset = insets.getSystemWindowInsetLeft();
                    rightInset = insets.getSystemWindowInsetRight();
                }
                v.setPadding(
                        baseLeft + leftInset,
                        baseTop + (applyTop ? topInset : 0),
                        baseRight + rightInset,
                        baseBottom + (applyBottom ? bottomInset : 0)
                );
                return insets;
            }
        });
        view.requestApplyInsets();
    }

    public interface ImeListener {
        void onImeChanged(boolean visible, int imeBottomPx);
    }

    /** Applies bottom inset accounting for both navigation bar and soft keyboard (IME) on edge-to-edge windows. */
    @SuppressWarnings("deprecation")
    public static void applyImeBottomPadding(final View view, final ImeListener listener) {
        view.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                int imeBottom = 0;
                int sysBottom = 0;
                if (Build.VERSION.SDK_INT >= 30) {
                    android.graphics.Insets sys = insets.getInsets(
                            WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                    android.graphics.Insets ime = insets.getInsets(WindowInsets.Type.ime());
                    sysBottom = sys.bottom;
                    imeBottom = ime.bottom;
                } else {
                    sysBottom = insets.getSystemWindowInsetBottom();
                }
                int extraIme = Math.max(0, imeBottom - sysBottom);
                boolean imeVisible = Build.VERSION.SDK_INT >= 30 && imeBottom > sysBottom;
                v.setPadding(v.getPaddingLeft(), v.getPaddingTop(), v.getPaddingRight(),
                        imeVisible ? imeBottom : 0);
                if (listener != null) {
                    listener.onImeChanged(imeVisible, extraIme);
                }
                return insets;
            }
        });
        view.requestApplyInsets();
    }

    public static Drawable makeIcon(Context ctx, int iconType, int color, float sizeDp) {
        int px = dp(ctx, sizeDp);
        return new VectorCanvasDrawable(iconType, color, px);
    }

    /**
     * Monochrome white-on-transparent icon bitmap for Notification.Builder.setSmallIcon(Icon).
     */
    public static Bitmap createNotificationIconBitmap(Context ctx) {
        int size = dp(ctx, 24);
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Drawable d = new VectorCanvasDrawable(ICON_LINK, Color.WHITE, size);
        d.setBounds(0, 0, size, size);
        d.draw(c);
        return bmp;
    }

    private static final class VectorCanvasDrawable extends Drawable {
        private final int type;
        private final int sizePx;
        private final Paint strokePaint;
        private final Paint fillPaint;

        VectorCanvasDrawable(int type, int color, int sizePx) {
            this.type = type;
            this.sizePx = sizePx;
            this.strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            this.strokePaint.setColor(color);
            this.strokePaint.setStyle(Paint.Style.STROKE);
            this.strokePaint.setStrokeCap(Paint.Cap.ROUND);
            this.strokePaint.setStrokeJoin(Paint.Join.ROUND);

            this.fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            this.fillPaint.setColor(color);
            this.fillPaint.setStyle(Paint.Style.FILL);
        }

        @Override
        public int getIntrinsicWidth() {
            return sizePx;
        }

        @Override
        public int getIntrinsicHeight() {
            return sizePx;
        }

        @Override
        public void draw(Canvas c) {
            Rect b = getBounds();
            float w = b.width();
            float h = b.height();
            if (w <= 0 || h <= 0) {
                return;
            }
            float u = Math.min(w, h) / 24f;
            float ox = b.left + (w - 24f * u) / 2f;
            float oy = b.top + (h - 24f * u) / 2f;
            strokePaint.setStrokeWidth(Math.max(1.5f, 1.95f * u));

            c.save();
            c.translate(ox, oy);
            switch (type) {
                case ICON_QR:
                    drawQr(c, u);
                    break;
                case ICON_KEY:
                    drawKey(c, u);
                    break;
                case ICON_TEXT:
                    drawText(c, u);
                    break;
                case ICON_IMAGE:
                    drawImage(c, u);
                    break;
                case ICON_FILE:
                    drawFile(c, u);
                    break;
                case ICON_REFRESH:
                    drawRefresh(c, u);
                    break;
                case ICON_LINK:
                    drawLink(c, u);
                    break;
                case ICON_BACK:
                    drawBack(c, u);
                    break;
                case ICON_TORCH:
                    drawTorch(c, u);
                    break;
                case ICON_RECEIVE:
                    drawReceive(c, u);
                    break;
                case ICON_SEND:
                    drawSend(c, u);
                    break;
                case ICON_SETTINGS:
                    drawSettings(c, u);
                    break;
                case ICON_COPY:
                    drawCopy(c, u);
                    break;
                case ICON_SEARCH:
                    drawSearch(c, u);
                    break;
                case ICON_CHECK:
                    drawCheck(c, u);
                    break;
                case ICON_OPEN:
                    drawOpen(c, u);
                    break;
                case ICON_DOWNLOAD:
                    drawDownload(c, u);
                    break;
                case ICON_DESKTOP:
                    drawDesktop(c, u);
                    break;
                case ICON_CLIPBOARD:
                    drawClipboard(c, u);
                    break;
                case ICON_CLOSE:
                    drawClose(c, u);
                    break;
                case ICON_TRASH:
                    drawTrash(c, u);
                    break;
                case ICON_BELL:
                    drawBell(c, u);
                    break;
                case ICON_FOLDER:
                    drawFolder(c, u);
                    break;
                case ICON_MORE:
                    c.drawCircle(12 * u, 5.5f * u, 1.65f * u, fillPaint);
                    c.drawCircle(12 * u, 12 * u, 1.65f * u, fillPaint);
                    c.drawCircle(12 * u, 18.5f * u, 1.65f * u, fillPaint);
                    break;
                case ICON_SHARE:
                    drawShare(c, u);
                    break;
                case ICON_CHEVRON:
                    drawChevron(c, u);
                    break;
                case ICON_INFO:
                    drawInfo(c, u);
                    break;
                case ICON_PLUS:
                    c.drawLine(12 * u, 5 * u, 12 * u, 19 * u, strokePaint);
                    c.drawLine(5 * u, 12 * u, 19 * u, 12 * u, strokePaint);
                    break;
                case ICON_CHAT:
                    drawChat(c, u);
                    break;
                default:
                    drawLink(c, u);
                    break;
            }
            c.restore();
        }

        private void drawQr(Canvas c, float u) {
            c.drawRoundRect(new RectF(3 * u, 3 * u, 10 * u, 10 * u), 1.5f * u, 1.5f * u, strokePaint);
            c.drawRoundRect(new RectF(14 * u, 3 * u, 21 * u, 10 * u), 1.5f * u, 1.5f * u, strokePaint);
            c.drawRoundRect(new RectF(3 * u, 14 * u, 10 * u, 21 * u), 1.5f * u, 1.5f * u, strokePaint);
            c.drawRect(5.5f * u, 5.5f * u, 7.5f * u, 7.5f * u, fillPaint);
            c.drawRect(16.5f * u, 5.5f * u, 18.5f * u, 7.5f * u, fillPaint);
            c.drawRect(5.5f * u, 16.5f * u, 7.5f * u, 18.5f * u, fillPaint);
            c.drawLine(14 * u, 14 * u, 14 * u, 17 * u, strokePaint);
            c.drawLine(14 * u, 21 * u, 17 * u, 21 * u, strokePaint);
            c.drawLine(18 * u, 14 * u, 21 * u, 14 * u, strokePaint);
            c.drawLine(21 * u, 18 * u, 21 * u, 21 * u, strokePaint);
        }

        private void drawKey(Canvas c, float u) {
            c.drawCircle(8 * u, 12 * u, 4 * u, strokePaint);
            c.drawLine(12 * u, 12 * u, 21 * u, 12 * u, strokePaint);
            c.drawLine(18 * u, 12 * u, 18 * u, 15.5f * u, strokePaint);
            c.drawLine(21 * u, 12 * u, 21 * u, 15 * u, strokePaint);
        }

        private void drawText(Canvas c, float u) {
            c.drawRoundRect(new RectF(4 * u, 3.5f * u, 20 * u, 20.5f * u), 2.5f * u, 2.5f * u, strokePaint);
            c.drawLine(8 * u, 9 * u, 16 * u, 9 * u, strokePaint);
            c.drawLine(8 * u, 13 * u, 16 * u, 13 * u, strokePaint);
            c.drawLine(8 * u, 17 * u, 13 * u, 17 * u, strokePaint);
        }

        private void drawImage(Canvas c, float u) {
            c.drawRoundRect(new RectF(3.5f * u, 4.5f * u, 20.5f * u, 19.5f * u), 2.5f * u, 2.5f * u, strokePaint);
            c.drawCircle(8.5f * u, 9.2f * u, 1.5f * u, fillPaint);
            Path p = new Path();
            p.moveTo(4.5f * u, 17.5f * u);
            p.lineTo(10 * u, 12.2f * u);
            p.lineTo(13.5f * u, 15.5f * u);
            p.lineTo(16.5f * u, 13f * u);
            p.lineTo(19.8f * u, 17.5f * u);
            c.drawPath(p, strokePaint);
        }

        private void drawFile(Canvas c, float u) {
            Path p = new Path();
            p.moveTo(6 * u, 3 * u);
            p.lineTo(14 * u, 3 * u);
            p.lineTo(19 * u, 8 * u);
            p.lineTo(19 * u, 21 * u);
            p.lineTo(6 * u, 21 * u);
            p.close();
            c.drawPath(p, strokePaint);
            c.drawLine(14 * u, 3 * u, 14 * u, 8 * u, strokePaint);
            c.drawLine(14 * u, 8 * u, 19 * u, 8 * u, strokePaint);
        }

        private void drawRefresh(Canvas c, float u) {
            RectF arc = new RectF(4.5f * u, 4.5f * u, 19.5f * u, 19.5f * u);
            c.drawArc(arc, -55, 295, false, strokePaint);
            Path arrow = new Path();
            arrow.moveTo(15.2f * u, 4.2f * u);
            arrow.lineTo(19.6f * u, 4.6f * u);
            arrow.lineTo(18.6f * u, 9.0f * u);
            c.drawPath(arrow, strokePaint);
        }

        private void drawLink(Canvas c, float u) {
            c.drawLine(4.5f * u, 8.8f * u, 19 * u, 8.8f * u, strokePaint);
            c.drawLine(14.8f * u, 4.8f * u, 19 * u, 8.8f * u, strokePaint);
            c.drawLine(14.8f * u, 12.8f * u, 19 * u, 8.8f * u, strokePaint);

            c.drawLine(19.5f * u, 15.2f * u, 5 * u, 15.2f * u, strokePaint);
            c.drawLine(9.2f * u, 11.2f * u, 5 * u, 15.2f * u, strokePaint);
            c.drawLine(9.2f * u, 19.2f * u, 5 * u, 15.2f * u, strokePaint);
        }

        private void drawBack(Canvas c, float u) {
            c.drawLine(19 * u, 12 * u, 5.5f * u, 12 * u, strokePaint);
            c.drawLine(11.5f * u, 6 * u, 5.5f * u, 12 * u, strokePaint);
            c.drawLine(11.5f * u, 18 * u, 5.5f * u, 12 * u, strokePaint);
        }

        private void drawTorch(Canvas c, float u) {
            Path bolt = new Path();
            bolt.moveTo(13.5f * u, 3 * u);
            bolt.lineTo(6.5f * u, 13 * u);
            bolt.lineTo(12 * u, 13 * u);
            bolt.lineTo(10.5f * u, 21 * u);
            bolt.lineTo(17.5f * u, 11 * u);
            bolt.lineTo(12 * u, 11 * u);
            bolt.close();
            c.drawPath(bolt, strokePaint);
        }

        private void drawReceive(Canvas c, float u) {
            c.drawLine(12 * u, 3.5f * u, 12 * u, 14.5f * u, strokePaint);
            c.drawLine(7.5f * u, 10.5f * u, 12 * u, 15 * u, strokePaint);
            c.drawLine(16.5f * u, 10.5f * u, 12 * u, 15 * u, strokePaint);
            Path tray = new Path();
            tray.moveTo(4 * u, 15.5f * u);
            tray.lineTo(4 * u, 18.5f * u);
            tray.quadTo(4 * u, 20.5f * u, 6 * u, 20.5f * u);
            tray.lineTo(18 * u, 20.5f * u);
            tray.quadTo(20 * u, 20.5f * u, 20 * u, 18.5f * u);
            tray.lineTo(20 * u, 15.5f * u);
            c.drawPath(tray, strokePaint);
        }

        private void drawSend(Canvas c, float u) {
            Path plane = new Path();
            plane.moveTo(20.5f * u, 3.8f * u);
            plane.lineTo(3.5f * u, 10.5f * u);
            plane.lineTo(10.6f * u, 13.4f * u);
            plane.lineTo(13.5f * u, 20.5f * u);
            plane.close();
            c.drawPath(plane, strokePaint);
            c.drawLine(20.2f * u, 4.1f * u, 10.6f * u, 13.4f * u, strokePaint);
        }

        private void drawSettings(Canvas c, float u) {
            c.drawLine(4 * u, 7 * u, 20 * u, 7 * u, strokePaint);
            c.drawLine(4 * u, 12 * u, 20 * u, 12 * u, strokePaint);
            c.drawLine(4 * u, 17 * u, 20 * u, 17 * u, strokePaint);
            c.drawCircle(9 * u, 7 * u, 2.2f * u, fillPaint);
            c.drawCircle(15.5f * u, 12 * u, 2.2f * u, fillPaint);
            c.drawCircle(10.5f * u, 17 * u, 2.2f * u, fillPaint);
        }

        private void drawCopy(Canvas c, float u) {
            c.drawRoundRect(new RectF(9 * u, 9 * u, 19.5f * u, 19.5f * u), 2.2f * u, 2.2f * u, strokePaint);
            Path back = new Path();
            back.moveTo(15 * u, 9 * u);
            back.lineTo(15 * u, 6.2f * u);
            back.quadTo(15 * u, 4.5f * u, 13.3f * u, 4.5f * u);
            back.lineTo(6.2f * u, 4.5f * u);
            back.quadTo(4.5f * u, 4.5f * u, 4.5f * u, 6.2f * u);
            back.lineTo(4.5f * u, 13.3f * u);
            back.quadTo(4.5f * u, 15 * u, 6.2f * u, 15 * u);
            back.lineTo(9 * u, 15 * u);
            c.drawPath(back, strokePaint);
        }

        private void drawSearch(Canvas c, float u) {
            c.drawCircle(10.5f * u, 10.5f * u, 6.2f * u, strokePaint);
            c.drawLine(15.2f * u, 15.2f * u, 20 * u, 20 * u, strokePaint);
        }

        private void drawCheck(Canvas c, float u) {
            Path p = new Path();
            p.moveTo(5 * u, 12.5f * u);
            p.lineTo(9.8f * u, 17.2f * u);
            p.lineTo(19.2f * u, 7.2f * u);
            c.drawPath(p, strokePaint);
        }

        private void drawOpen(Canvas c, float u) {
            Path box = new Path();
            box.moveTo(14 * u, 5 * u);
            box.lineTo(6.5f * u, 5 * u);
            box.quadTo(4.5f * u, 5 * u, 4.5f * u, 7 * u);
            box.lineTo(4.5f * u, 17.5f * u);
            box.quadTo(4.5f * u, 19.5f * u, 6.5f * u, 19.5f * u);
            box.lineTo(17 * u, 19.5f * u);
            box.quadTo(19 * u, 19.5f * u, 19 * u, 17.5f * u);
            box.lineTo(19 * u, 10 * u);
            c.drawPath(box, strokePaint);
            c.drawLine(11.5f * u, 12.5f * u, 19.5f * u, 4.5f * u, strokePaint);
            c.drawLine(14.5f * u, 4.5f * u, 19.5f * u, 4.5f * u, strokePaint);
            c.drawLine(19.5f * u, 4.5f * u, 19.5f * u, 9.5f * u, strokePaint);
        }

        private void drawDownload(Canvas c, float u) {
            c.drawLine(12 * u, 4 * u, 12 * u, 15 * u, strokePaint);
            c.drawLine(7.5f * u, 11 * u, 12 * u, 15.5f * u, strokePaint);
            c.drawLine(16.5f * u, 11 * u, 12 * u, 15.5f * u, strokePaint);
            c.drawLine(5 * u, 19.5f * u, 19 * u, 19.5f * u, strokePaint);
        }

        private void drawDesktop(Canvas c, float u) {
            c.drawRoundRect(new RectF(3.5f * u, 4.5f * u, 20.5f * u, 15.5f * u), 2.2f * u, 2.2f * u, strokePaint);
            c.drawLine(12 * u, 15.5f * u, 12 * u, 19.5f * u, strokePaint);
            c.drawLine(8 * u, 19.5f * u, 16 * u, 19.5f * u, strokePaint);
        }

        private void drawClipboard(Canvas c, float u) {
            c.drawRoundRect(new RectF(5 * u, 5.5f * u, 19 * u, 20.5f * u), 2.2f * u, 2.2f * u, strokePaint);
            c.drawRoundRect(new RectF(9 * u, 3.5f * u, 15 * u, 7.2f * u), 1.4f * u, 1.4f * u, strokePaint);
            c.drawLine(8.5f * u, 11.5f * u, 15.5f * u, 11.5f * u, strokePaint);
            c.drawLine(8.5f * u, 15.5f * u, 13.5f * u, 15.5f * u, strokePaint);
        }

        private void drawClose(Canvas c, float u) {
            c.drawLine(6.5f * u, 6.5f * u, 17.5f * u, 17.5f * u, strokePaint);
            c.drawLine(17.5f * u, 6.5f * u, 6.5f * u, 17.5f * u, strokePaint);
        }

        private void drawTrash(Canvas c, float u) {
            c.drawLine(4.5f * u, 7 * u, 19.5f * u, 7 * u, strokePaint);
            c.drawLine(9 * u, 4.2f * u, 15 * u, 4.2f * u, strokePaint);
            Path body = new Path();
            body.moveTo(6.5f * u, 7 * u);
            body.lineTo(7.5f * u, 18.8f * u);
            body.quadTo(7.7f * u, 20.2f * u, 9.2f * u, 20.2f * u);
            body.lineTo(14.8f * u, 20.2f * u);
            body.quadTo(16.3f * u, 20.2f * u, 16.5f * u, 18.8f * u);
            body.lineTo(17.5f * u, 7 * u);
            c.drawPath(body, strokePaint);
            c.drawLine(10.2f * u, 10.5f * u, 10.2f * u, 16.5f * u, strokePaint);
            c.drawLine(13.8f * u, 10.5f * u, 13.8f * u, 16.5f * u, strokePaint);
        }

        private void drawBell(Canvas c, float u) {
            Path bell = new Path();
            bell.moveTo(6 * u, 15.5f * u);
            bell.lineTo(6 * u, 10.5f * u);
            bell.arcTo(new RectF(6 * u, 4.5f * u, 18 * u, 16.5f * u), 180, 180, false);
            bell.lineTo(18 * u, 15.5f * u);
            bell.lineTo(19.5f * u, 17.5f * u);
            bell.lineTo(4.5f * u, 17.5f * u);
            bell.close();
            c.drawPath(bell, strokePaint);
            c.drawArc(new RectF(10 * u, 18 * u, 14 * u, 21 * u), 0, 180, false, strokePaint);
        }

        private void drawFolder(Canvas c, float u) {
            Path p = new Path();
            p.moveTo(4 * u, 7.5f * u);
            p.quadTo(4 * u, 5.5f * u, 6 * u, 5.5f * u);
            p.lineTo(10 * u, 5.5f * u);
            p.lineTo(12 * u, 8 * u);
            p.lineTo(18 * u, 8 * u);
            p.quadTo(20 * u, 8 * u, 20 * u, 10 * u);
            p.lineTo(20 * u, 17.5f * u);
            p.quadTo(20 * u, 19.5f * u, 18 * u, 19.5f * u);
            p.lineTo(6 * u, 19.5f * u);
            p.quadTo(4 * u, 19.5f * u, 4 * u, 17.5f * u);
            p.close();
            c.drawPath(p, strokePaint);
        }

        private void drawShare(Canvas c, float u) {
            c.drawCircle(17.5f * u, 6 * u, 2.3f * u, strokePaint);
            c.drawCircle(6.5f * u, 12 * u, 2.3f * u, strokePaint);
            c.drawCircle(17.5f * u, 18 * u, 2.3f * u, strokePaint);
            c.drawLine(8.6f * u, 10.9f * u, 15.4f * u, 7.1f * u, strokePaint);
            c.drawLine(8.6f * u, 13.1f * u, 15.4f * u, 16.9f * u, strokePaint);
        }

        private void drawChevron(Canvas c, float u) {
            Path p = new Path();
            p.moveTo(9.5f * u, 6.5f * u);
            p.lineTo(15 * u, 12 * u);
            p.lineTo(9.5f * u, 17.5f * u);
            c.drawPath(p, strokePaint);
        }

        private void drawInfo(Canvas c, float u) {
            c.drawCircle(12 * u, 12 * u, 8.5f * u, strokePaint);
            c.drawLine(12 * u, 11 * u, 12 * u, 16 * u, strokePaint);
            c.drawCircle(12 * u, 8 * u, 1.1f * u, fillPaint);
        }

        private void drawChat(Canvas c, float u) {
            Path p = new Path();
            p.moveTo(4 * u, 6.5f * u);
            p.quadTo(4 * u, 4 * u, 6.5f * u, 4 * u);
            p.lineTo(17.5f * u, 4 * u);
            p.quadTo(20 * u, 4 * u, 20 * u, 6.5f * u);
            p.lineTo(20 * u, 15 * u);
            p.quadTo(20 * u, 17.5f * u, 17.5f * u, 17.5f * u);
            p.lineTo(10 * u, 17.5f * u);
            p.lineTo(6 * u, 20.5f * u);
            p.lineTo(6 * u, 17.5f * u);
            p.quadTo(4 * u, 17.5f * u, 4 * u, 15 * u);
            p.close();
            c.drawPath(p, strokePaint);
            c.drawLine(8 * u, 9.2f * u, 16 * u, 9.2f * u, strokePaint);
            c.drawLine(8 * u, 12.8f * u, 13.5f * u, 12.8f * u, strokePaint);
        }

        @Override
        public void setAlpha(int alpha) {
            strokePaint.setAlpha(alpha);
            fillPaint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            strokePaint.setColorFilter(colorFilter);
            fillPaint.setColorFilter(colorFilter);
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
