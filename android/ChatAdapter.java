package app.pocketlink;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.util.Calendar;
import java.util.List;

/**
 * Bidirectional chronological chat stream adapter (QQ "My Phone" style, PocketLink 0.6.0).
 * - Incoming (PC -> Phone): left-aligned.
 * - Outgoing (Phone -> PC): right-aligned.
 * - Text bubbles (kind == "text") are selectable and copyable; real .txt files (kind == "file")
 *   remain file cards.
 * - Supports inline progress bars, multi-select mode, time separators, and revoked tombstones.
 */
final class ChatAdapter extends BaseAdapter {

    private static final int TYPE_IN_TEXT = 0;
    private static final int TYPE_OUT_TEXT = 1;
    private static final int TYPE_IN_IMAGE = 2;
    private static final int TYPE_OUT_IMAGE = 3;
    private static final int TYPE_IN_FILE = 4;
    private static final int TYPE_OUT_FILE = 5;
    private static final int TYPE_REVOKED = 6;

    private static final long TIME_GAP_MS = 5L * 60_000L;

    interface Callbacks {
        Uri getSavedUri(String itemId);

        String getAutoSaveStatus(String itemId);

        int getAutoSaveProgress(String itemId);

        boolean isDownloading(String itemId);

        boolean isMultiSelectMode();

        boolean isSelected(String msgId);

        void onToggleSelect(ChatMessage msg);

        void onEnterMultiSelect(ChatMessage msg);

        void onOpenMessage(ChatMessage msg);

        void onShowMenu(ChatMessage msg);

        void onCancelSending(ChatMessage msg);

        void onCancelDownloading(ChatMessage msg);

        void onRetrySending(ChatMessage msg);

        void onLoadIncomingText(ChatMessage msg, TextView targetTv);

        void onLoadOutgoingText(ChatMessage msg, TextView targetTv);

        void onLoadIncomingThumb(ChatMessage msg, ImageView thumbIv, View placeholder);

        void onLoadOutgoingThumb(ChatMessage msg, ImageView thumbIv, View placeholder);
    }

    private final Activity activity;
    private final List<ChatMessage> messages;
    private final Callbacks cb;

    ChatAdapter(Activity activity, List<ChatMessage> messages, Callbacks cb) {
        this.activity = activity;
        this.messages = messages;
        this.cb = cb;
    }

    @Override
    public int getCount() {
        return messages.size();
    }

    @Override
    public ChatMessage getItem(int position) {
        return messages.get(position);
    }

    @Override
    public long getItemId(int position) {
        return position;
    }

    @Override
    public int getViewTypeCount() {
        return 7;
    }

    @Override
    public int getItemViewType(int position) {
        ChatMessage m = messages.get(position);
        if (m.isIncoming() && m.isRevoked() && cb.getSavedUri(m.id) == null) {
            return TYPE_REVOKED;
        }
        boolean out = m.isOutgoing();
        if (m.isText()) {
            return out ? TYPE_OUT_TEXT : TYPE_IN_TEXT;
        }
        if (m.isImage()) {
            return out ? TYPE_OUT_IMAGE : TYPE_IN_IMAGE;
        }
        return out ? TYPE_OUT_FILE : TYPE_IN_FILE;
    }

    private boolean shouldShowTimeHeader(int pos) {
        if (pos == 0) return messages.get(0).time > 0L;
        ChatMessage cur = messages.get(pos);
        ChatMessage prev = messages.get(pos - 1);
        if (cur.time <= 0L) return false;
        if (Math.abs(cur.time - prev.time) >= TIME_GAP_MS) return true;
        Calendar c1 = Calendar.getInstance();
        c1.setTimeInMillis(prev.time);
        Calendar c2 = Calendar.getInstance();
        c2.setTimeInMillis(cur.time);
        return c1.get(Calendar.YEAR) != c2.get(Calendar.YEAR)
                || c1.get(Calendar.DAY_OF_YEAR) != c2.get(Calendar.DAY_OF_YEAR);
    }

    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
        int type = getItemViewType(position);
        ChatMessage msg = messages.get(position);
        boolean showTime = shouldShowTimeHeader(position);
        if (type == TYPE_REVOKED) {
            return bindRevoked(msg, showTime, convertView);
        }
        boolean out = (type == TYPE_OUT_TEXT || type == TYPE_OUT_IMAGE || type == TYPE_OUT_FILE);
        if (type == TYPE_IN_TEXT || type == TYPE_OUT_TEXT) {
            return bindText(msg, out, showTime, convertView);
        }
        if (type == TYPE_IN_IMAGE || type == TYPE_OUT_IMAGE) {
            return bindImage(msg, out, showTime, convertView);
        }
        return bindFile(msg, out, showTime, convertView);
    }

    /** Updates progress bar and status chip on an already-visible row without rebuilding the list. */
    void updateVisibleRowStatus(View child, ChatMessage msg) {
        if (child == null || msg == null) return;
        Object tag = child.getTag();
        if (tag instanceof BubbleHolder) {
            bindStatusAndProgress((BubbleHolder) tag, msg);
        }
    }

    // ------------------------------------------------------------------ shared row shell

    private static final class RowShell {
        final LinearLayout root;
        final TextView timeTv;
        final LinearLayout line;
        final FrameLayout checkBox;
        final ImageView checkIcon;

        RowShell(LinearLayout root, TextView timeTv, LinearLayout line, FrameLayout checkBox, ImageView checkIcon) {
            this.root = root;
            this.timeTv = timeTv;
            this.line = line;
            this.checkBox = checkBox;
            this.checkIcon = checkIcon;
        }
    }

    private RowShell createRowShell(boolean outgoing, boolean centered) {
        UiKit.Palette p = UiKit.palette(activity);
        int side = UiKit.dp(activity, UiKit.isCompactScreen(activity) ? 10 : 12);

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(side, UiKit.dp(activity, 3), side, UiKit.dp(activity, 4));

        TextView timeTv = new TextView(activity);
        timeTv.setTextColor(p.textMuted);
        timeTv.setTextSize(11);
        timeTv.setGravity(Gravity.CENTER);
        timeTv.setPadding(0, UiKit.dp(activity, 7), 0, UiKit.dp(activity, 5));
        timeTv.setVisibility(View.GONE);
        root.addView(timeTv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout line = new LinearLayout(activity);
        line.setOrientation(LinearLayout.HORIZONTAL);
        line.setGravity(Gravity.CENTER_VERTICAL | (centered ? Gravity.CENTER_HORIZONTAL
                : (outgoing ? Gravity.END : Gravity.START)));

        FrameLayout checkBox = new FrameLayout(activity);
        checkBox.setVisibility(View.GONE);
        ImageView checkIcon = new ImageView(activity);
        checkIcon.setImageDrawable(UiKit.makeIcon(activity, UiKit.ICON_CHECK, Color.WHITE, 13));
        checkBox.addView(checkIcon, new FrameLayout.LayoutParams(
                UiKit.dp(activity, 13), UiKit.dp(activity, 13), Gravity.CENTER));
        LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(
                UiKit.dp(activity, 22), UiKit.dp(activity, 22));
        cbLp.rightMargin = UiKit.dp(activity, 9);
        line.addView(checkBox, cbLp);

        root.addView(line, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return new RowShell(root, timeTv, line, checkBox, checkIcon);
    }

    private void bindShellCommon(RowShell shell, final ChatMessage msg, boolean showTime, boolean multi, boolean selected) {
        UiKit.Palette p = UiKit.palette(activity);
        if (showTime && msg.time > 0L) {
            shell.timeTv.setText(TransferItem.formatTime(msg.time));
            shell.timeTv.setVisibility(View.VISIBLE);
        } else {
            shell.timeTv.setVisibility(View.GONE);
        }
        shell.root.setBackgroundColor(multi && selected ? p.selectedBg : Color.TRANSPARENT);
        shell.root.setDescendantFocusability(multi
                ? ViewGroup.FOCUS_BLOCK_DESCENDANTS : ViewGroup.FOCUS_AFTER_DESCENDANTS);
        if (multi) {
            shell.checkBox.setVisibility(View.VISIBLE);
            if (selected) {
                shell.checkBox.setBackground(UiKit.pillRect(activity, p.primary, Color.TRANSPARENT));
                shell.checkIcon.setVisibility(View.VISIBLE);
            } else {
                shell.checkBox.setBackground(UiKit.pillRect(activity, Color.TRANSPARENT, p.textMuted));
                shell.checkIcon.setVisibility(View.GONE);
            }
            shell.root.setOnClickListener(v -> cb.onToggleSelect(msg));
            shell.root.setOnLongClickListener(null);
        } else {
            shell.checkBox.setVisibility(View.GONE);
            shell.root.setOnClickListener(null);
            shell.root.setClickable(false);
            shell.root.setOnLongClickListener(v -> {
                cb.onEnterMultiSelect(msg);
                return true;
            });
        }
    }

    private ImageView createMoreBtn() {
        UiKit.Palette p = UiKit.palette(activity);
        ImageView more = new ImageView(activity);
        more.setImageDrawable(UiKit.makeIcon(activity, UiKit.ICON_MORE, p.textMuted, 17));
        more.setScaleType(ImageView.ScaleType.CENTER);
        more.setBackground(UiKit.ripplePill(activity, Color.TRANSPARENT, p.rippleTeal, Color.TRANSPARENT));
        more.setContentDescription("更多");
        return more;
    }

    private ProgressBar createInlineProgress() {
        UiKit.Palette p = UiKit.palette(activity);
        ProgressBar pb = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        pb.setMax(100);
        pb.setProgressTintList(ColorStateList.valueOf(p.primary));
        pb.setProgressBackgroundTintList(ColorStateList.valueOf(p.primarySoftBorder));
        pb.setVisibility(View.GONE);
        return pb;
    }

    private int maxBubbleWidthPx(float fraction) {
        int sw = activity.getResources().getDisplayMetrics().widthPixels;
        return Math.max(UiKit.dp(activity, 200), Math.round(sw * fraction));
    }

    private static class BubbleHolder {
        final RowShell shell;
        final LinearLayout bubble;
        final TextView statusTv;
        final TextView actionPill;
        final ProgressBar progressBar;
        final ImageView moreBtn;

        BubbleHolder(RowShell shell, LinearLayout bubble, TextView statusTv,
                     TextView actionPill, ProgressBar progressBar, ImageView moreBtn) {
            this.shell = shell;
            this.bubble = bubble;
            this.statusTv = statusTv;
            this.actionPill = actionPill;
            this.progressBar = progressBar;
            this.moreBtn = moreBtn;
        }
    }

    private void bindStatusAndProgress(BubbleHolder h, final ChatMessage msg) {
        UiKit.Palette p = UiKit.palette(activity);
        h.actionPill.setVisibility(View.GONE);
        h.actionPill.setOnClickListener(null);

        if (msg.isOutgoing()) {
            if (ChatMessage.STATUS_SENDING.equals(msg.status)) {
                if (msg.progressTotal > 0L && msg.progressDone >= 0L) {
                    int pct = (int) Math.min(100L, msg.progressDone * 100L / msg.progressTotal);
                    h.statusTv.setText("发送中 " + pct + "%");
                    h.progressBar.setIndeterminate(false);
                    h.progressBar.setProgress(pct);
                } else {
                    h.statusTv.setText("发送中…");
                    h.progressBar.setIndeterminate(true);
                }
                h.statusTv.setTextColor(p.primary);
                h.progressBar.setVisibility(View.VISIBLE);
                h.actionPill.setText("取消");
                h.actionPill.setTextColor(p.danger);
                h.actionPill.setBackground(UiKit.ripplePill(activity, p.dangerSoft, p.rippleTeal, Color.TRANSPARENT));
                h.actionPill.setVisibility(View.VISIBLE);
                h.actionPill.setOnClickListener(v -> cb.onCancelSending(msg));
            } else if (ChatMessage.STATUS_SENT.equals(msg.status)) {
                h.statusTv.setText("已发送到电脑");
                h.statusTv.setTextColor(p.success);
                h.progressBar.setVisibility(View.GONE);
            } else if (ChatMessage.STATUS_CANCELLED.equals(msg.status)) {
                h.statusTv.setText("已取消");
                h.statusTv.setTextColor(p.textMuted);
                h.progressBar.setVisibility(View.GONE);
                showRetryPill(h, msg, p);
            } else {
                String err = msg.errorMsg != null && !msg.errorMsg.isEmpty() ? msg.errorMsg : "发送失败";
                h.statusTv.setText(err);
                h.statusTv.setTextColor(p.danger);
                h.progressBar.setVisibility(View.GONE);
                showRetryPill(h, msg, p);
            }
            return;
        }

        // Incoming (PC -> Phone)
        Uri saved = cb.getSavedUri(msg.id);
        if (saved != null) {
            h.statusTv.setText("✓ 已保存");
            h.statusTv.setTextColor(p.success);
            h.progressBar.setVisibility(View.GONE);
            return;
        }
        boolean dl = cb.isDownloading(msg.id);
        if (dl) {
            int pct = cb.getAutoSaveProgress(msg.id);
            String st = cb.getAutoSaveStatus(msg.id);
            h.statusTv.setText(st != null && !st.isEmpty() ? st : "保存中…");
            h.statusTv.setTextColor(p.primary);
            h.progressBar.setVisibility(View.VISIBLE);
            if (pct >= 0) {
                h.progressBar.setIndeterminate(false);
                h.progressBar.setProgress(pct);
            } else {
                h.progressBar.setIndeterminate(true);
            }
            h.actionPill.setText("取消");
            h.actionPill.setTextColor(p.danger);
            h.actionPill.setBackground(UiKit.ripplePill(activity, p.dangerSoft, p.rippleTeal, Color.TRANSPARENT));
            h.actionPill.setVisibility(View.VISIBLE);
            h.actionPill.setOnClickListener(v -> cb.onCancelDownloading(msg));
            return;
        }
        h.progressBar.setVisibility(View.GONE);
        if (ChatMessage.STATUS_GONE.equals(msg.status)) {
            h.statusTv.setText("电脑端已清理");
            h.statusTv.setTextColor(p.textMuted);
            return;
        }
        String st = cb.getAutoSaveStatus(msg.id);
        if (st == null || st.isEmpty()) {
            h.statusTv.setText("未保存");
            h.statusTv.setTextColor(p.textSecondary);
        } else {
            h.statusTv.setText(st);
            if (st.contains("失败") || st.contains("错误") || st.contains("变更") || st.contains("失效")) {
                h.statusTv.setTextColor(p.danger);
            } else if (st.contains("等待") || st.contains("关闭") || st.contains("未自动")) {
                h.statusTv.setTextColor(p.textSecondary);
            } else {
                h.statusTv.setTextColor(p.primary);
            }
        }
    }

    private void showRetryPill(BubbleHolder h, final ChatMessage msg, UiKit.Palette p) {
        h.actionPill.setText("重试");
        h.actionPill.setTextColor(p.primary);
        h.actionPill.setBackground(UiKit.ripplePill(activity, p.primarySoft, p.rippleTeal, Color.TRANSPARENT));
        h.actionPill.setVisibility(View.VISIBLE);
        h.actionPill.setOnClickListener(v -> cb.onRetrySending(msg));
    }

    private LinearLayout createFooterRow(TextView statusTv, TextView actionPill) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        sLp.rightMargin = UiKit.dp(activity, 6);
        row.addView(statusTv, sLp);
        row.addView(actionPill);
        return row;
    }

    private TextView createSmallActionPill() {
        TextView tv = new TextView(activity);
        tv.setTextSize(11);
        tv.setTypeface(UiKit.mediumTypeface());
        tv.setPadding(UiKit.dp(activity, 8), UiKit.dp(activity, 2.5f), UiKit.dp(activity, 8), UiKit.dp(activity, 2.5f));
        tv.setSingleLine(true);
        tv.setVisibility(View.GONE);
        return tv;
    }

    private void attachBubbleWithMore(RowShell shell, View bubble, ImageView moreBtn, boolean outgoing) {
        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(
                UiKit.dp(activity, 30), UiKit.dp(activity, 30));
        if (outgoing) {
            View spacer = new View(activity);
            shell.line.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));
            mLp.rightMargin = UiKit.dp(activity, 2);
            shell.line.addView(moreBtn, mLp);
            shell.line.addView(bubble, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        } else {
            shell.line.addView(bubble, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            mLp.leftMargin = UiKit.dp(activity, 2);
            shell.line.addView(moreBtn, mLp);
            View spacer = new View(activity);
            shell.line.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));
        }
    }

    // ------------------------------------------------------------------ text bubble

    private static final class TextBubbleHolder extends BubbleHolder {
        final TextView bodyTv;

        TextBubbleHolder(RowShell shell, LinearLayout bubble, TextView bodyTv,
                         TextView statusTv, TextView actionPill, ProgressBar progressBar, ImageView moreBtn) {
            super(shell, bubble, statusTv, actionPill, progressBar, moreBtn);
            this.bodyTv = bodyTv;
        }
    }

    private View bindText(final ChatMessage msg, boolean out, boolean showTime, View cv) {
        UiKit.Palette p = UiKit.palette(activity);
        TextBubbleHolder h;
        if (cv == null) {
            RowShell shell = createRowShell(out, false);
            LinearLayout bubble = new LinearLayout(activity);
            bubble.setOrientation(LinearLayout.VERTICAL);
            bubble.setPadding(UiKit.dp(activity, 13), UiKit.dp(activity, 9.5f),
                    UiKit.dp(activity, 13), UiKit.dp(activity, 8));
            bubble.setBackground(out
                    ? UiKit.roundedRectRadii(activity, p.bubbleOutBg, p.bubbleOutBorder, 16, 4, 16, 16)
                    : UiKit.roundedRectRadii(activity, p.bubbleInBg, p.bubbleInBorder, 4, 16, 16, 16));
            bubble.setElevation(p.dark ? 0f : UiKit.dpf(activity, 0.8f));

            TextView bodyTv = new TextView(activity);
            bodyTv.setTextSize(15);
            bodyTv.setTextColor(out ? p.bubbleOutText : p.textPrimary);
            bodyTv.setLineSpacing(UiKit.dpf(activity, 3), 1f);
            bodyTv.setMaxWidth(maxBubbleWidthPx(0.72f));
            bodyTv.setMaxLines(14);
            bodyTv.setEllipsize(TextUtils.TruncateAt.END);
            bubble.addView(bodyTv, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            ProgressBar pb = createInlineProgress();
            LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(activity, 3.5f));
            pbLp.topMargin = UiKit.dp(activity, 5);
            bubble.addView(pb, pbLp);

            TextView statusTv = new TextView(activity);
            statusTv.setTextSize(10.5f);
            statusTv.setSingleLine(true);
            statusTv.setEllipsize(TextUtils.TruncateAt.END);
            TextView actionPill = createSmallActionPill();
            LinearLayout footer = createFooterRow(statusTv, actionPill);
            LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            fLp.topMargin = UiKit.dp(activity, 4);
            bubble.addView(footer, fLp);

            ImageView moreBtn = createMoreBtn();
            attachBubbleWithMore(shell, bubble, moreBtn, out);

            h = new TextBubbleHolder(shell, bubble, bodyTv, statusTv, actionPill, pb, moreBtn);
            shell.root.setTag(h);
            cv = shell.root;
        } else {
            h = (TextBubbleHolder) cv.getTag();
        }

        boolean multi = cb.isMultiSelectMode();
        boolean selected = multi && cb.isSelected(msg.id);
        bindShellCommon(h.shell, msg, showTime, multi, selected);

        h.bodyTv.setTag(msg.id);
        h.bodyTv.setTextIsSelectable(!multi);
        if (out) {
            cb.onLoadOutgoingText(msg, h.bodyTv);
        } else {
            cb.onLoadIncomingText(msg, h.bodyTv);
        }

        bindStatusAndProgress(h, msg);
        h.moreBtn.setVisibility(multi ? View.GONE : View.VISIBLE);
        h.moreBtn.setOnClickListener(multi ? null : v -> cb.onShowMenu(msg));

        if (multi) {
            h.bubble.setOnClickListener(v -> cb.onToggleSelect(msg));
            h.bubble.setOnLongClickListener(null);
            h.bodyTv.setOnClickListener(v -> cb.onToggleSelect(msg));
        } else {
            h.bubble.setOnClickListener(v -> cb.onOpenMessage(msg));
            h.bubble.setOnLongClickListener(v -> {
                cb.onEnterMultiSelect(msg);
                return true;
            });
            h.bodyTv.setOnClickListener(v -> {
                if (!h.bodyTv.hasSelection()) {
                    cb.onOpenMessage(msg);
                }
            });
        }
        return cv;
    }

    // ------------------------------------------------------------------ image bubble

    private static final class ImageBubbleHolder extends BubbleHolder {
        final FrameLayout previewBox;
        final ImageView thumbIv;
        final View placeholder;
        final TextView metaTv;

        ImageBubbleHolder(RowShell shell, LinearLayout bubble, FrameLayout previewBox, ImageView thumbIv,
                          View placeholder, TextView metaTv, TextView statusTv,
                          TextView actionPill, ProgressBar progressBar, ImageView moreBtn) {
            super(shell, bubble, statusTv, actionPill, progressBar, moreBtn);
            this.previewBox = previewBox;
            this.thumbIv = thumbIv;
            this.placeholder = placeholder;
            this.metaTv = metaTv;
        }
    }

    private View bindImage(final ChatMessage msg, boolean out, boolean showTime, View cv) {
        UiKit.Palette p = UiKit.palette(activity);
        ImageBubbleHolder h;
        int cardW = maxBubbleWidthPx(0.66f);
        if (cv == null) {
            RowShell shell = createRowShell(out, false);
            LinearLayout bubble = new LinearLayout(activity);
            bubble.setOrientation(LinearLayout.VERTICAL);
            bubble.setPadding(UiKit.dp(activity, 7), UiKit.dp(activity, 7),
                    UiKit.dp(activity, 7), UiKit.dp(activity, 8));
            bubble.setBackground(out
                    ? UiKit.roundedRectRadii(activity, p.bubbleOutBg, p.bubbleOutBorder, 16, 4, 16, 16)
                    : UiKit.roundedRectRadii(activity, p.bubbleInBg, p.bubbleInBorder, 4, 16, 16, 16));
            bubble.setElevation(p.dark ? 0f : UiKit.dpf(activity, 0.8f));

            FrameLayout previewBox = new FrameLayout(activity);
            previewBox.setBackground(UiKit.roundedRect(activity, p.surfaceTint, Color.TRANSPARENT, 11));
            UiKit.clipRounded(previewBox, 11);

            LinearLayout placeholder = new LinearLayout(activity);
            placeholder.setOrientation(LinearLayout.VERTICAL);
            placeholder.setGravity(Gravity.CENTER);
            ImageView phIcon = new ImageView(activity);
            phIcon.setImageDrawable(UiKit.makeIcon(activity, UiKit.ICON_IMAGE, p.textMuted, 26));
            placeholder.addView(phIcon, new LinearLayout.LayoutParams(
                    UiKit.dp(activity, 26), UiKit.dp(activity, 26)));
            TextView phLabel = new TextView(activity);
            phLabel.setText("点击预览");
            phLabel.setTextColor(p.textMuted);
            phLabel.setTextSize(11.5f);
            LinearLayout.LayoutParams plLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            plLp.topMargin = UiKit.dp(activity, 4);
            placeholder.addView(phLabel, plLp);
            previewBox.addView(placeholder, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            ImageView thumbIv = new ImageView(activity);
            thumbIv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            previewBox.addView(thumbIv, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            int imgH = UiKit.dp(activity, UiKit.isCompactScreen(activity) ? 148 : 168);
            bubble.addView(previewBox, new LinearLayout.LayoutParams(cardW - UiKit.dp(activity, 14), imgH));

            TextView metaTv = new TextView(activity);
            metaTv.setTextColor(p.textSecondary);
            metaTv.setTextSize(11.5f);
            metaTv.setSingleLine(true);
            metaTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            mLp.topMargin = UiKit.dp(activity, 5);
            mLp.leftMargin = UiKit.dp(activity, 2);
            mLp.rightMargin = UiKit.dp(activity, 2);
            bubble.addView(metaTv, mLp);

            ProgressBar pb = createInlineProgress();
            LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(activity, 3.5f));
            pbLp.topMargin = UiKit.dp(activity, 4);
            bubble.addView(pb, pbLp);

            TextView statusTv = new TextView(activity);
            statusTv.setTextSize(10.5f);
            statusTv.setSingleLine(true);
            statusTv.setEllipsize(TextUtils.TruncateAt.END);
            TextView actionPill = createSmallActionPill();
            LinearLayout footer = createFooterRow(statusTv, actionPill);
            LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            fLp.topMargin = UiKit.dp(activity, 3);
            fLp.leftMargin = UiKit.dp(activity, 2);
            fLp.rightMargin = UiKit.dp(activity, 2);
            bubble.addView(footer, fLp);

            ImageView moreBtn = createMoreBtn();
            attachBubbleWithMore(shell, bubble, moreBtn, out);

            h = new ImageBubbleHolder(shell, bubble, previewBox, thumbIv, placeholder, metaTv,
                    statusTv, actionPill, pb, moreBtn);
            shell.root.setTag(h);
            cv = shell.root;
        } else {
            h = (ImageBubbleHolder) cv.getTag();
        }

        boolean multi = cb.isMultiSelectMode();
        boolean selected = multi && cb.isSelected(msg.id);
        bindShellCommon(h.shell, msg, showTime, multi, selected);

        String sz = msg.size >= 0L ? TransferItem.formatSize(msg.size) : "";
        h.metaTv.setText(sz.isEmpty() ? msg.getDisplayName() : (msg.getDisplayName() + " · " + sz));

        h.thumbIv.setTag(msg.id);
        if (out) {
            cb.onLoadOutgoingThumb(msg, h.thumbIv, h.placeholder);
        } else {
            cb.onLoadIncomingThumb(msg, h.thumbIv, h.placeholder);
        }

        bindStatusAndProgress(h, msg);
        h.moreBtn.setVisibility(multi ? View.GONE : View.VISIBLE);
        h.moreBtn.setOnClickListener(multi ? null : v -> cb.onShowMenu(msg));

        View.OnClickListener click = multi ? v -> cb.onToggleSelect(msg) : v -> cb.onOpenMessage(msg);
        View.OnLongClickListener lclick = multi ? null : v -> {
            cb.onEnterMultiSelect(msg);
            return true;
        };
        h.bubble.setOnClickListener(click);
        h.bubble.setOnLongClickListener(lclick);
        h.previewBox.setOnClickListener(click);
        h.previewBox.setOnLongClickListener(lclick);
        return cv;
    }

    // ------------------------------------------------------------------ file card

    private static final class FileBubbleHolder extends BubbleHolder {
        final FrameLayout badgeBox;
        final TextView extTv;
        final ImageView iconIv;
        final TextView titleTv;
        final TextView sizeTv;

        FileBubbleHolder(RowShell shell, LinearLayout bubble, FrameLayout badgeBox, TextView extTv,
                         ImageView iconIv, TextView titleTv, TextView sizeTv, TextView statusTv,
                         TextView actionPill, ProgressBar progressBar, ImageView moreBtn) {
            super(shell, bubble, statusTv, actionPill, progressBar, moreBtn);
            this.badgeBox = badgeBox;
            this.extTv = extTv;
            this.iconIv = iconIv;
            this.titleTv = titleTv;
            this.sizeTv = sizeTv;
        }
    }

    private View bindFile(final ChatMessage msg, boolean out, boolean showTime, View cv) {
        UiKit.Palette p = UiKit.palette(activity);
        FileBubbleHolder h;
        int cardW = maxBubbleWidthPx(0.75f);
        if (cv == null) {
            RowShell shell = createRowShell(out, false);
            LinearLayout bubble = new LinearLayout(activity);
            bubble.setOrientation(LinearLayout.VERTICAL);
            bubble.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 10),
                    UiKit.dp(activity, 12), UiKit.dp(activity, 9));
            bubble.setBackground(out
                    ? UiKit.roundedRectRadii(activity, p.bubbleOutBg, p.bubbleOutBorder, 16, 4, 16, 16)
                    : UiKit.roundedRectRadii(activity, p.bubbleInBg, p.bubbleInBorder, 4, 16, 16, 16));
            bubble.setElevation(p.dark ? 0f : UiKit.dpf(activity, 0.8f));
            bubble.setMinimumWidth(Math.min(cardW, UiKit.dp(activity, 210)));

            LinearLayout top = new LinearLayout(activity);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);

            FrameLayout badgeBox = new FrameLayout(activity);
            TextView extTv = new TextView(activity);
            extTv.setTextSize(10.5f);
            extTv.setTypeface(null, Typeface.BOLD);
            extTv.setGravity(Gravity.CENTER);
            badgeBox.addView(extTv, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            ImageView iconIv = new ImageView(activity);
            badgeBox.addView(iconIv, new FrameLayout.LayoutParams(
                    UiKit.dp(activity, 20), UiKit.dp(activity, 20), Gravity.CENTER));
            top.addView(badgeBox, new LinearLayout.LayoutParams(UiKit.dp(activity, 42), UiKit.dp(activity, 42)));

            LinearLayout tCol = new LinearLayout(activity);
            tCol.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams tcLp = new LinearLayout.LayoutParams(
                    cardW - UiKit.dp(activity, 78), ViewGroup.LayoutParams.WRAP_CONTENT);
            tcLp.leftMargin = UiKit.dp(activity, 10);

            TextView titleTv = new TextView(activity);
            titleTv.setTextColor(out ? p.bubbleOutText : p.textPrimary);
            titleTv.setTextSize(14);
            titleTv.setTypeface(null, Typeface.BOLD);
            titleTv.setMaxLines(2);
            titleTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            tCol.addView(titleTv);

            TextView sizeTv = new TextView(activity);
            sizeTv.setTextColor(p.textSecondary);
            sizeTv.setTextSize(11.5f);
            sizeTv.setSingleLine(true);
            LinearLayout.LayoutParams szLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            szLp.topMargin = UiKit.dp(activity, 2);
            tCol.addView(sizeTv, szLp);

            top.addView(tCol, tcLp);
            bubble.addView(top);

            ProgressBar pb = createInlineProgress();
            LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(activity, 3.5f));
            pbLp.topMargin = UiKit.dp(activity, 7);
            bubble.addView(pb, pbLp);

            TextView statusTv = new TextView(activity);
            statusTv.setTextSize(10.5f);
            statusTv.setSingleLine(true);
            statusTv.setEllipsize(TextUtils.TruncateAt.END);
            TextView actionPill = createSmallActionPill();
            LinearLayout footer = createFooterRow(statusTv, actionPill);
            LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            fLp.topMargin = UiKit.dp(activity, 6);
            bubble.addView(footer, fLp);

            ImageView moreBtn = createMoreBtn();
            attachBubbleWithMore(shell, bubble, moreBtn, out);

            h = new FileBubbleHolder(shell, bubble, badgeBox, extTv, iconIv, titleTv, sizeTv,
                    statusTv, actionPill, pb, moreBtn);
            shell.root.setTag(h);
            cv = shell.root;
        } else {
            h = (FileBubbleHolder) cv.getTag();
        }

        boolean multi = cb.isMultiSelectMode();
        boolean selected = multi && cb.isSelected(msg.id);
        bindShellCommon(h.shell, msg, showTime, multi, selected);

        UiComponents.bindFileExtBadge(activity, h.badgeBox, h.extTv, h.iconIv, msg.getDisplayName());
        h.titleTv.setText(msg.getDisplayName());
        h.sizeTv.setText(msg.size >= 0L ? TransferItem.formatSize(msg.size) : "大小未知");

        bindStatusAndProgress(h, msg);
        h.moreBtn.setVisibility(multi ? View.GONE : View.VISIBLE);
        h.moreBtn.setOnClickListener(multi ? null : v -> cb.onShowMenu(msg));

        h.bubble.setOnClickListener(multi ? v -> cb.onToggleSelect(msg) : v -> cb.onOpenMessage(msg));
        h.bubble.setOnLongClickListener(multi ? null : v -> {
            cb.onEnterMultiSelect(msg);
            return true;
        });
        return cv;
    }

    // ------------------------------------------------------------------ revoked tombstone

    private static final class RevokedHolder {
        final RowShell shell;
        final TextView labelTv;

        RevokedHolder(RowShell shell, TextView labelTv) {
            this.shell = shell;
            this.labelTv = labelTv;
        }
    }

    private View bindRevoked(final ChatMessage msg, boolean showTime, View cv) {
        UiKit.Palette p = UiKit.palette(activity);
        RevokedHolder h;
        if (cv == null) {
            RowShell shell = createRowShell(false, true);
            TextView labelTv = new TextView(activity);
            labelTv.setTextColor(p.textMuted);
            labelTv.setTextSize(12);
            labelTv.setSingleLine(true);
            labelTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            labelTv.setMaxWidth(maxBubbleWidthPx(0.84f));
            labelTv.setBackground(UiKit.pillRect(activity, p.surfaceTint, Color.TRANSPARENT));
            labelTv.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 5),
                    UiKit.dp(activity, 12), UiKit.dp(activity, 5));
            shell.line.addView(labelTv);
            h = new RevokedHolder(shell, labelTv);
            shell.root.setTag(h);
            cv = shell.root;
        } else {
            h = (RevokedHolder) cv.getTag();
        }

        boolean multi = cb.isMultiSelectMode();
        boolean selected = multi && cb.isSelected(msg.id);
        bindShellCommon(h.shell, msg, showTime, multi, selected);

        h.labelTv.setText("电脑端已撤回 · " + msg.getDisplayName());
        if (multi) {
            h.labelTv.setOnClickListener(v -> cb.onToggleSelect(msg));
            h.labelTv.setOnLongClickListener(null);
        } else {
            h.labelTv.setOnClickListener(v -> cb.onShowMenu(msg));
            h.labelTv.setOnLongClickListener(v -> {
                cb.onEnterMultiSelect(msg);
                return true;
            });
        }
        return cv;
    }
}
