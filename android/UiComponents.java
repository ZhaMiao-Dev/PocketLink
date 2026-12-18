package app.pocketlink;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/**
 * Theme-aware reusable view builders for PocketLink 0.4.0.
 * Zero androidx and zero res/ dependencies.
 */
final class UiComponents {

    private UiComponents() {
    }

    static LinearLayout createCard(Context ctx, int padHDp, int padVDp) {
        UiKit.Palette p = UiKit.palette(ctx);
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(UiKit.roundedRect(ctx, p.surface, p.border, 16));
        card.setElevation(p.dark ? 0f : UiKit.dpf(ctx, 1f));
        card.setPadding(UiKit.dp(ctx, padHDp), UiKit.dp(ctx, padVDp),
                UiKit.dp(ctx, padHDp), UiKit.dp(ctx, padVDp));
        return card;
    }

    static TextView createSectionLabel(Context ctx, String text) {
        UiKit.Palette p = UiKit.palette(ctx);
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(p.textSecondary);
        tv.setTextSize(12.5f);
        tv.setTypeface(UiKit.mediumTypeface());
        tv.setPadding(UiKit.dp(ctx, 4), UiKit.dp(ctx, 4), UiKit.dp(ctx, 4), UiKit.dp(ctx, 7));
        return tv;
    }

    static View createDivider(Context ctx, int marginVDp) {
        UiKit.Palette p = UiKit.palette(ctx);
        View v = new View(ctx);
        v.setBackgroundColor(p.divider);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, UiKit.dp(ctx, 1)));
        lp.topMargin = UiKit.dp(ctx, marginVDp);
        lp.bottomMargin = UiKit.dp(ctx, marginVDp);
        v.setLayoutParams(lp);
        return v;
    }

    static LinearLayout createActionButton(Context ctx, String text, int iconType, boolean primary) {
        UiKit.Palette p = UiKit.palette(ctx);
        LinearLayout btn = new LinearLayout(ctx);
        btn.setOrientation(LinearLayout.HORIZONTAL);
        btn.setGravity(Gravity.CENTER);
        btn.setClickable(true);
        btn.setFocusable(true);
        btn.setPadding(UiKit.dp(ctx, 16), UiKit.dp(ctx, 11), UiKit.dp(ctx, 16), UiKit.dp(ctx, 11));
        btn.setMinimumHeight(UiKit.dp(ctx, 46));

        int fg = primary ? p.onPrimary : p.primary;
        int bg = primary ? p.primaryButton : p.primarySoft;
        int stroke = primary ? Color.TRANSPARENT : p.primarySoftBorder;
        int ripple = primary ? p.rippleLight : p.rippleTeal;
        btn.setBackground(UiKit.rippleRect(ctx, bg, ripple, stroke, 13));

        if (iconType > 0) {
            ImageView iv = new ImageView(ctx);
            iv.setImageDrawable(UiKit.makeIcon(ctx, iconType, fg, 18));
            LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(
                    UiKit.dp(ctx, 18), UiKit.dp(ctx, 18));
            iLp.rightMargin = UiKit.dp(ctx, 7);
            btn.addView(iv, iLp);
        }

        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(fg);
        tv.setTextSize(14.5f);
        tv.setTypeface(UiKit.mediumTypeface());
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        btn.addView(tv);
        return btn;
    }

    static TextView createSmallPill(Context ctx, String text, int textColor, int bgColor, int strokeColor) {
        UiKit.Palette p = UiKit.palette(ctx);
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(textColor);
        tv.setTextSize(12.5f);
        tv.setTypeface(UiKit.mediumTypeface());
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setPadding(UiKit.dp(ctx, 12), UiKit.dp(ctx, 6), UiKit.dp(ctx, 12), UiKit.dp(ctx, 6));
        int ripple = (bgColor == p.primaryButton || bgColor == UiKit.COLOR_PRIMARY) ? p.rippleLight : p.rippleTeal;
        tv.setBackground(UiKit.ripplePill(ctx, bgColor, ripple, strokeColor));
        tv.setClickable(true);
        tv.setFocusable(true);
        return tv;
    }

    static LinearLayout createIconPill(Context ctx, String text, int iconType, int textColor, int bgColor) {
        UiKit.Palette p = UiKit.palette(ctx);
        LinearLayout pill = new LinearLayout(ctx);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER);
        pill.setClickable(true);
        pill.setFocusable(true);
        pill.setPadding(UiKit.dp(ctx, 11), UiKit.dp(ctx, 6), UiKit.dp(ctx, 12), UiKit.dp(ctx, 6));
        int ripple = (bgColor == p.primaryButton || bgColor == UiKit.COLOR_PRIMARY) ? p.rippleLight : p.rippleTeal;
        pill.setBackground(UiKit.ripplePill(ctx, bgColor, ripple, Color.TRANSPARENT));

        if (iconType > 0) {
            ImageView iv = new ImageView(ctx);
            iv.setImageDrawable(UiKit.makeIcon(ctx, iconType, textColor, 14));
            LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(
                    UiKit.dp(ctx, 14), UiKit.dp(ctx, 14));
            iLp.rightMargin = UiKit.dp(ctx, 4);
            pill.addView(iv, iLp);
        }

        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(textColor);
        tv.setTextSize(12.5f);
        tv.setTypeface(UiKit.mediumTypeface());
        tv.setSingleLine(true);
        pill.addView(tv);
        return pill;
    }

    static ImageView createCircleIconButton(Context ctx, int iconType, int iconColor, int bgColor,
                                            int strokeColor, int sizeDp, String contentDesc) {
        UiKit.Palette p = UiKit.palette(ctx);
        ImageView btn = new ImageView(ctx);
        int iconDp = sizeDp <= 34 ? 18 : 19;
        int pad = Math.max(UiKit.dp(ctx, 6), (UiKit.dp(ctx, sizeDp) - UiKit.dp(ctx, iconDp)) / 2);
        btn.setPadding(pad, pad, pad, pad);
        btn.setImageDrawable(UiKit.makeIcon(ctx, iconType, iconColor, iconDp));
        btn.setBackground(UiKit.ripplePill(ctx, bgColor, p.rippleTeal, strokeColor));
        btn.setContentDescription(contentDesc);
        btn.setClickable(true);
        btn.setFocusable(true);
        btn.setLayoutParams(new LinearLayout.LayoutParams(UiKit.dp(ctx, sizeDp), UiKit.dp(ctx, sizeDp)));
        return btn;
    }

    static TextView createStatusChip(Context ctx) {
        TextView chip = new TextView(ctx);
        chip.setTextSize(11);
        chip.setTypeface(UiKit.mediumTypeface());
        chip.setSingleLine(true);
        chip.setEllipsize(TextUtils.TruncateAt.END);
        chip.setPadding(UiKit.dp(ctx, 7), UiKit.dp(ctx, 2), UiKit.dp(ctx, 7), UiKit.dp(ctx, 2));
        return chip;
    }

    static void styleAutoSaveChip(Context ctx, TextView chip, String statusText, boolean hasSavedUri) {
        if (chip == null) {
            return;
        }
        UiKit.Palette p = UiKit.palette(ctx);
        String s = statusText == null ? "" : statusText.trim();
        if (hasSavedUri) {
            chip.setText("✓ 已保存");
            chip.setTextColor(p.success);
            chip.setBackground(UiKit.pillRect(ctx, p.successSoft, Color.TRANSPARENT));
            chip.setVisibility(View.VISIBLE);
            return;
        }
        if (s.isEmpty()) {
            chip.setVisibility(View.GONE);
            return;
        }
        chip.setText(s);
        chip.setVisibility(View.VISIBLE);
        if (s.contains("失败") || s.contains("错误") || s.contains("变更") || s.contains("失效")) {
            chip.setTextColor(p.danger);
            chip.setBackground(UiKit.pillRect(ctx, p.dangerSoft, Color.TRANSPARENT));
        } else if (s.contains("已保存") || s.contains("完成")) {
            chip.setText("✓ " + s);
            chip.setTextColor(p.success);
            chip.setBackground(UiKit.pillRect(ctx, p.successSoft, Color.TRANSPARENT));
        } else if (s.contains("等待") || s.contains("关闭") || s.contains("未自动")) {
            chip.setTextColor(p.textSecondary);
            chip.setBackground(UiKit.pillRect(ctx, p.surfaceTint, Color.TRANSPARENT));
        } else {
            chip.setTextColor(p.primary);
            chip.setBackground(UiKit.pillRect(ctx, p.primarySoft, Color.TRANSPARENT));
        }
    }

    /** Unpaired hero card with custom brand graphic (teal rounded square + white bidirectional arrows). */
    static View createUnpairedHero(Context ctx, String headline, String subtext,
                                   View.OnClickListener onScan, View.OnClickListener onManual) {
        UiKit.Palette p = UiKit.palette(ctx);
        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setGravity(Gravity.CENTER);
        int side = UiKit.isCompactScreen(ctx) ? 16 : 20;
        wrap.setPadding(UiKit.dp(ctx, side), UiKit.dp(ctx, 20), UiKit.dp(ctx, side), UiKit.dp(ctx, 24));

        LinearLayout card = createCard(ctx, 22, 26);
        card.setGravity(Gravity.CENTER_HORIZONTAL);

        ImageView heroArt = new ImageView(ctx);
        heroArt.setImageDrawable(UiArt.illustration(ctx, UiArt.ART_UNPAIRED, 88, 88));
        card.addView(heroArt, new LinearLayout.LayoutParams(UiKit.dp(ctx, 88), UiKit.dp(ctx, 88)));

        TextView title = new TextView(ctx);
        title.setText(headline);
        title.setTextColor(p.textPrimary);
        title.setTextSize(19);
        title.setTypeface(null, Typeface.BOLD);
        title.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tLp.topMargin = UiKit.dp(ctx, 18);
        card.addView(title, tLp);

        TextView desc = new TextView(ctx);
        desc.setText(subtext);
        desc.setTextColor(p.textSecondary);
        desc.setTextSize(13.5f);
        desc.setGravity(Gravity.CENTER);
        desc.setLineSpacing(UiKit.dpf(ctx, 3.5f), 1f);
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dLp.topMargin = UiKit.dp(ctx, 7);
        card.addView(desc, dLp);

        LinearLayout scanBtn = createActionButton(ctx, "扫码配对电脑", UiKit.ICON_QR, true);
        scanBtn.setOnClickListener(onScan);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sLp.topMargin = UiKit.dp(ctx, 22);
        card.addView(scanBtn, sLp);

        TextView manualLink = new TextView(ctx);
        manualLink.setText("改用配对码连接");
        manualLink.setTextColor(p.primary);
        manualLink.setTextSize(13.5f);
        manualLink.setTypeface(UiKit.mediumTypeface());
        manualLink.setGravity(Gravity.CENTER);
        manualLink.setPadding(UiKit.dp(ctx, 16), UiKit.dp(ctx, 10), UiKit.dp(ctx, 16), UiKit.dp(ctx, 10));
        manualLink.setBackground(UiKit.ripplePill(ctx, Color.TRANSPARENT, p.rippleTeal, Color.TRANSPARENT));
        manualLink.setOnClickListener(onManual);
        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mLp.topMargin = UiKit.dp(ctx, 8);
        card.addView(manualLink, mLp);

        wrap.addView(card, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return wrap;
    }

    /** Craft empty-state view with custom vector artwork and up to two clear actions. */
    static final class EmptyStateHolder {
        final LinearLayout root;
        final ImageView artView;
        final TextView titleView;
        final TextView subtitleView;
        final LinearLayout actionsRow;
        final TextView primaryAction;
        final TextView secondaryAction;

        EmptyStateHolder(Context ctx, int initialArt) {
            UiKit.Palette p = UiKit.palette(ctx);
            root = new LinearLayout(ctx);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setGravity(Gravity.CENTER);
            root.setPadding(UiKit.dp(ctx, 28), UiKit.dp(ctx, 24), UiKit.dp(ctx, 28), UiKit.dp(ctx, 40));

            artView = new ImageView(ctx);
            artView.setImageDrawable(UiArt.illustration(ctx, initialArt, 84, 84));
            root.addView(artView, new LinearLayout.LayoutParams(UiKit.dp(ctx, 84), UiKit.dp(ctx, 84)));

            titleView = new TextView(ctx);
            titleView.setTextColor(p.textPrimary);
            titleView.setTextSize(16);
            titleView.setTypeface(null, Typeface.BOLD);
            titleView.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tLp.topMargin = UiKit.dp(ctx, 14);
            root.addView(titleView, tLp);

            subtitleView = new TextView(ctx);
            subtitleView.setTextColor(p.textSecondary);
            subtitleView.setTextSize(13);
            subtitleView.setGravity(Gravity.CENTER);
            subtitleView.setLineSpacing(UiKit.dpf(ctx, 3), 1f);
            LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            sLp.topMargin = UiKit.dp(ctx, 6);
            root.addView(subtitleView, sLp);

            actionsRow = new LinearLayout(ctx);
            actionsRow.setOrientation(LinearLayout.HORIZONTAL);
            actionsRow.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            aLp.topMargin = UiKit.dp(ctx, 16);

            primaryAction = createSmallPill(ctx, "", p.primary, p.primarySoft, p.primarySoftBorder);
            primaryAction.setTextSize(13.5f);
            primaryAction.setPadding(UiKit.dp(ctx, 16), UiKit.dp(ctx, 8), UiKit.dp(ctx, 16), UiKit.dp(ctx, 8));
            actionsRow.addView(primaryAction);

            secondaryAction = createSmallPill(ctx, "", p.textSecondary, p.surface, p.border);
            secondaryAction.setTextSize(13.5f);
            secondaryAction.setPadding(UiKit.dp(ctx, 16), UiKit.dp(ctx, 8), UiKit.dp(ctx, 16), UiKit.dp(ctx, 8));
            LinearLayout.LayoutParams secLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            secLp.leftMargin = UiKit.dp(ctx, 10);
            actionsRow.addView(secondaryAction, secLp);

            root.addView(actionsRow, aLp);
        }

        void bind(Context ctx, int artType, String title, String subtitle,
                  String primaryText, View.OnClickListener primaryClick,
                  String secondaryText, View.OnClickListener secondaryClick) {
            artView.setImageDrawable(UiArt.illustration(ctx, artType, 84, 84));
            titleView.setText(title);
            if (subtitle == null || subtitle.isEmpty()) {
                subtitleView.setVisibility(View.GONE);
            } else {
                subtitleView.setText(subtitle);
                subtitleView.setVisibility(View.VISIBLE);
            }
            boolean hasPrimary = primaryText != null && !primaryText.isEmpty() && primaryClick != null;
            boolean hasSecondary = secondaryText != null && !secondaryText.isEmpty() && secondaryClick != null;
            if (hasPrimary) {
                primaryAction.setText(primaryText);
                primaryAction.setOnClickListener(primaryClick);
                primaryAction.setVisibility(View.VISIBLE);
            } else {
                primaryAction.setVisibility(View.GONE);
            }
            if (hasSecondary) {
                secondaryAction.setText(secondaryText);
                secondaryAction.setOnClickListener(secondaryClick);
                secondaryAction.setVisibility(View.VISIBLE);
            } else {
                secondaryAction.setVisibility(View.GONE);
            }
            actionsRow.setVisibility((hasPrimary || hasSecondary) ? View.VISIBLE : View.GONE);
        }
    }

    static LinearLayout createSendTile(Context ctx, String title, String subtitle,
                                       int iconType, int iconColor, int iconBg) {
        UiKit.Palette p = UiKit.palette(ctx);
        LinearLayout tile = new LinearLayout(ctx);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        tile.setBackground(UiKit.rippleRect(ctx, p.surface, p.rippleTeal, p.border, 16));
        tile.setElevation(p.dark ? 0f : UiKit.dpf(ctx, 1f));
        int pad = UiKit.isCompactScreen(ctx) ? 13 : 15;
        tile.setPadding(UiKit.dp(ctx, pad), UiKit.dp(ctx, 15), UiKit.dp(ctx, pad), UiKit.dp(ctx, 15));
        tile.setClickable(true);
        tile.setFocusable(true);

        FrameLayout badge = new FrameLayout(ctx);
        badge.setBackground(UiKit.roundedRect(ctx, iconBg, Color.TRANSPARENT, 12));
        ImageView iv = new ImageView(ctx);
        iv.setImageDrawable(UiKit.makeIcon(ctx, iconType, iconColor, 21));
        badge.addView(iv, new FrameLayout.LayoutParams(UiKit.dp(ctx, 21), UiKit.dp(ctx, 21), Gravity.CENTER));
        tile.addView(badge, new LinearLayout.LayoutParams(UiKit.dp(ctx, 42), UiKit.dp(ctx, 42)));

        TextView t1 = new TextView(ctx);
        t1.setText(title);
        t1.setTextColor(p.textPrimary);
        t1.setTextSize(15.5f);
        t1.setTypeface(null, Typeface.BOLD);
        t1.setMaxLines(1);
        t1.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams t1Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        t1Lp.topMargin = UiKit.dp(ctx, 12);
        tile.addView(t1, t1Lp);

        TextView t2 = new TextView(ctx);
        t2.setText(subtitle);
        t2.setTextColor(p.textSecondary);
        t2.setTextSize(12);
        t2.setMaxLines(2);
        t2.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams t2Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        t2Lp.topMargin = UiKit.dp(ctx, 3);
        tile.addView(t2, t2Lp);

        return tile;
    }

    static LinearLayout createActionRow(Context ctx, String title, String subtitle,
                                        int iconType, int iconColor, int iconBg, String trailText) {
        UiKit.Palette p = UiKit.palette(ctx);
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(UiKit.rippleRect(ctx, p.surface, p.rippleTeal, p.border, 16));
        row.setElevation(p.dark ? 0f : UiKit.dpf(ctx, 1f));
        row.setPadding(UiKit.dp(ctx, 14), UiKit.dp(ctx, 13), UiKit.dp(ctx, 14), UiKit.dp(ctx, 13));
        row.setClickable(true);
        row.setFocusable(true);

        FrameLayout badge = new FrameLayout(ctx);
        badge.setBackground(UiKit.roundedRect(ctx, iconBg, Color.TRANSPARENT, 11));
        ImageView iv = new ImageView(ctx);
        iv.setImageDrawable(UiKit.makeIcon(ctx, iconType, iconColor, 19));
        badge.addView(iv, new FrameLayout.LayoutParams(UiKit.dp(ctx, 19), UiKit.dp(ctx, 19), Gravity.CENTER));
        row.addView(badge, new LinearLayout.LayoutParams(UiKit.dp(ctx, 40), UiKit.dp(ctx, 40)));

        LinearLayout textCol = new LinearLayout(ctx);
        textCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        colLp.leftMargin = UiKit.dp(ctx, 12);
        colLp.rightMargin = UiKit.dp(ctx, 10);

        TextView t1 = new TextView(ctx);
        t1.setText(title);
        t1.setTextColor(p.textPrimary);
        t1.setTextSize(14.5f);
        t1.setTypeface(null, Typeface.BOLD);
        textCol.addView(t1);

        if (subtitle != null && !subtitle.isEmpty()) {
            TextView t2 = new TextView(ctx);
            t2.setText(subtitle);
            t2.setTextColor(p.textSecondary);
            t2.setTextSize(12);
            LinearLayout.LayoutParams t2Lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            t2Lp.topMargin = UiKit.dp(ctx, 2);
            textCol.addView(t2, t2Lp);
        }

        row.addView(textCol, colLp);

        if (trailText != null && !trailText.isEmpty()) {
            TextView trail = new TextView(ctx);
            trail.setText(trailText);
            trail.setTextColor(p.primary);
            trail.setTextSize(12.5f);
            trail.setTypeface(UiKit.mediumTypeface());
            trail.setPadding(UiKit.dp(ctx, 11), UiKit.dp(ctx, 5), UiKit.dp(ctx, 11), UiKit.dp(ctx, 5));
            trail.setBackground(UiKit.pillRect(ctx, p.primarySoft, Color.TRANSPARENT));
            row.addView(trail);
        }

        return row;
    }

    static void bindFileExtBadge(Context ctx, FrameLayout badgeBox, TextView extTv, ImageView iconIv, String fileName) {
        UiKit.Palette p = UiKit.palette(ctx);
        String ext = extractExtension(fileName);
        if (ext.isEmpty()) {
            badgeBox.setBackground(UiKit.roundedRect(ctx, p.blueSoft, Color.TRANSPARENT, 12));
            extTv.setVisibility(View.GONE);
            iconIv.setVisibility(View.VISIBLE);
            iconIv.setImageDrawable(UiKit.makeIcon(ctx, UiKit.ICON_FILE, p.blue, 20));
            return;
        }
        int fg;
        int bg;
        if ("PDF".equals(ext)) {
            fg = p.danger;
            bg = p.dangerSoft;
        } else if ("ZIP".equals(ext) || "RAR".equals(ext) || "7Z".equals(ext) || "TAR".equals(ext) || "GZ".equals(ext)) {
            fg = p.amber;
            bg = p.amberSoft;
        } else if ("MP4".equals(ext) || "MOV".equals(ext) || "MKV".equals(ext) || "MP3".equals(ext)
                || "WAV".equals(ext) || "FLAC".equals(ext) || "M4A".equals(ext)) {
            fg = p.purple;
            bg = p.purpleSoft;
        } else if ("DOC".equals(ext) || "DOCX".equals(ext) || "PPT".equals(ext) || "PPTX".equals(ext)
                || "XLS".equals(ext) || "XLSX".equals(ext) || "CSV".equals(ext) || "WPS".equals(ext)) {
            fg = p.blue;
            bg = p.blueSoft;
        } else if ("JPG".equals(ext) || "JPEG".equals(ext) || "PNG".equals(ext) || "WEBP".equals(ext)
                || "GIF".equals(ext) || "HEIC".equals(ext) || "BMP".equals(ext)) {
            fg = p.primary;
            bg = p.primarySoft;
            badgeBox.setBackground(UiKit.roundedRect(ctx, bg, Color.TRANSPARENT, 12));
            extTv.setVisibility(View.GONE);
            iconIv.setVisibility(View.VISIBLE);
            iconIv.setImageDrawable(UiKit.makeIcon(ctx, UiKit.ICON_IMAGE, fg, 20));
            return;
        } else if ("TXT".equals(ext) || "MD".equals(ext) || "JSON".equals(ext) || "LOG".equals(ext)) {
            fg = p.amber;
            bg = p.amberSoft;
        } else {
            fg = p.primary;
            bg = p.primarySoft;
        }
        badgeBox.setBackground(UiKit.roundedRect(ctx, bg, Color.TRANSPARENT, 12));
        iconIv.setVisibility(View.GONE);
        extTv.setVisibility(View.VISIBLE);
        extTv.setText(ext.length() > 4 ? ext.substring(0, 4) : ext);
        extTv.setTextColor(fg);
    }

    static String extractExtension(String fileName) {
        if (fileName == null) {
            return "";
        }
        int dot = fileName.lastIndexOf('.');
        if (dot <= 0 || dot + 1 >= fileName.length()) {
            return "";
        }
        String raw = fileName.substring(dot + 1).trim();
        if (raw.isEmpty() || raw.length() > 6) {
            return "";
        }
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (!Character.isLetterOrDigit(c)) {
                return "";
            }
        }
        return raw.toUpperCase(Locale.US);
    }

    /** Mint-selected bottom navigation item, adaptive for Chinese large fonts and compact screens. */
    static final class NavTabHolder {
        final LinearLayout container;
        final FrameLayout pill;
        final ImageView icon;
        final TextView label;
        final int iconType;

        NavTabHolder(Context ctx, int iconType, String text) {
            UiKit.Palette p = UiKit.palette(ctx);
            this.iconType = iconType;
            this.container = new LinearLayout(ctx);
            this.container.setOrientation(LinearLayout.VERTICAL);
            this.container.setGravity(Gravity.CENTER);
            this.container.setClickable(true);
            this.container.setFocusable(true);
            this.container.setPadding(UiKit.dp(ctx, 2), UiKit.dp(ctx, 6), UiKit.dp(ctx, 2), UiKit.dp(ctx, 4));
            this.container.setBackground(UiKit.rippleRect(
                    ctx, Color.TRANSPARENT, p.rippleTeal, Color.TRANSPARENT, 14));

            this.pill = new FrameLayout(ctx);
            LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                    UiKit.dp(ctx, 54), UiKit.dp(ctx, 29));
            this.icon = new ImageView(ctx);
            this.pill.addView(this.icon, new FrameLayout.LayoutParams(
                    UiKit.dp(ctx, 20), UiKit.dp(ctx, 20), Gravity.CENTER));
            this.container.addView(this.pill, pLp);

            this.label = new TextView(ctx);
            this.label.setText(text);
            this.label.setTextSize(11.5f);
            this.label.setSingleLine(true);
            this.label.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lLp.topMargin = UiKit.dp(ctx, 3);
            this.container.addView(this.label, lLp);
        }

        void setSelected(Context ctx, boolean selected) {
            UiKit.Palette p = UiKit.palette(ctx);
            if (selected) {
                pill.setBackground(UiKit.pillRect(ctx, p.primarySoft, Color.TRANSPARENT));
                icon.setImageDrawable(UiKit.makeIcon(ctx, iconType, p.primary, 20));
                label.setTextColor(p.primary);
                label.setTypeface(null, Typeface.BOLD);
            } else {
                pill.setBackground(null);
                icon.setImageDrawable(UiKit.makeIcon(ctx, iconType, p.navInactive, 20));
                label.setTextColor(p.navInactive);
                label.setTypeface(UiKit.mediumTypeface());
            }
        }
    }
}
