using System;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Windows.Forms;

class DoubleBufferedPanel : Panel
{
    public DoubleBufferedPanel() { SetStyle(ControlStyles.OptimizedDoubleBuffer | ControlStyles.AllPaintingInWmPaint | ControlStyles.ResizeRedraw | ControlStyles.UserPaint, true); }
}

// 菜单外观：白底、圆角选中、薄荷高亮。
sealed class MenuLook : ToolStripProfessionalRenderer
{
    public MenuLook() : base(new MenuColors()) { RoundedEdges = true; }
    protected override void OnRenderMenuItemBackground(ToolStripItemRenderEventArgs e)
    {
        if (!e.Item.Selected || !e.Item.Enabled) return;
        var g = e.Graphics; Theme.Smooth(g);
        var r = new RectangleF(2, 0, e.Item.Width - 4, e.Item.Height);
        using (var gp = Theme.Round(r, 6)) using (var b = new SolidBrush(Theme.Mint)) g.FillPath(b, gp);
    }
    protected override void OnRenderItemText(ToolStripItemTextRenderEventArgs e)
    {
        e.TextColor = !e.Item.Enabled ? Theme.Faint : e.Text.StartsWith("删除") ? Theme.Danger : Theme.Ink;
        base.OnRenderItemText(e);
    }
    protected override void OnRenderItemCheck(ToolStripItemImageRenderEventArgs e)
    {
        var r = e.ImageRectangle; r.Inflate(2, 2);
        Glyphs.Draw(e.Graphics, "check", r, Theme.Accent, 2.4f);
    }
    sealed class MenuColors : ProfessionalColorTable
    {
        public override Color ToolStripDropDownBackground { get { return Color.White; } }
        public override Color MenuBorder { get { return Theme.Line; } }
        public override Color ImageMarginGradientBegin { get { return Color.White; } }
        public override Color ImageMarginGradientMiddle { get { return Color.White; } }
        public override Color ImageMarginGradientEnd { get { return Color.White; } }
        public override Color SeparatorDark { get { return Theme.Line; } }
        public override Color SeparatorLight { get { return Color.White; } }
        public override Color MenuItemBorder { get { return Color.Transparent; } }
        public override Color MenuItemSelected { get { return Theme.Mint; } }
        public override Color CheckBackground { get { return Color.White; } }
        public override Color CheckSelectedBackground { get { return Theme.Mint; } }
        public override Color CheckPressedBackground { get { return Theme.Mint; } }
    }
}

public sealed partial class PanelWindow
{
    int hotIndex = -1;
    Rectangle headerTile;
    string headerKind;

    // ---------- 布局 ----------
    void LayoutAll()
    {
        if (top == null || composer == null) return;
        int W = ClientSize.Width, H = ClientSize.Height;
        if (W <= 0 || H <= 0) return;
        int topH = S(56);
        top.SetBounds(0, 0, W, topH);
        // 顶栏
        int bx = S(20) + S(28) + S(10);
        brandText.Location = new Point(bx, (topH - brandText.Height) / 2);
        int bh = S(34);
        seg.SetBounds(brandText.Right + S(18), (topH - bh) / 2, S(190), bh);
        btnSettings.SetBounds(W - S(16) - bh, (topH - bh) / 2, bh, bh);
        btnPair.Height = bh; btnPair.FitWidth();
        btnPair.Location = new Point(btnSettings.Left - S(8) - btnPair.Width, (topH - bh) / 2);
        btnFolder.Height = bh; btnFolder.FitWidth();
        btnFolder.Location = new Point(btnPair.Left - S(6) - btnFolder.Width, (topH - bh) / 2);
        int lx = seg.Right + S(18) + S(12);
        linkLabel.Location = new Point(lx, (topH - linkLabel.Height) / 2);
        linkLabel.Visible = lx + linkLabel.Width < btnFolder.Left - S(8);

        // 主文件夹：左栏文件列表；消息：整宽聊天流，点开预览时右侧分出预览栏。
        int lw = folderMode ? Math.Max(S(250), Math.Min(S(340), W * 30 / 100)) : 0;
        left.Visible = folderMode;
        left.SetBounds(0, topH, lw, H - topH);
        int pad = S(16), x = pad, iw = lw - pad * 2, y = S(14);
        int sh = S(36);
        btnFilter.Height = sh; btnFilter.FitWidth(); btnFilter.Width = Math.Max(btnFilter.Width, S(78));
        btnFilter.Location = new Point(x + iw - btnFilter.Width, y);
        search.SetBounds(x, y, iw - btnFilter.Width - S(8), sh); y += sh + S(10);
        int rb = S(26);
        btnRefresh.SetBounds(x + iw - rb, y, rb, rb);
        countLabel.SetBounds(x + S(2), y, iw - (Theme.On(btnRefresh) ? rb + S(4) : 0), rb); y += rb + S(4);
        list.SetBounds(S(8), y, lw - S(16) - 1, left.Height - y - S(8));
        listEmpty.Bounds = list.Bounds;

        // 右栏
        int rw = W - lw;
        right.SetBounds(lw, topH, rw, H - topH);
        int rp = rw < S(560) ? S(16) : S(24);
        // 消息模式：聊天区在左，预览栏在右（打开时）。
        int pvLeft = 0;
        if (!folderMode)
        {
            int pw = previewOpen ? Math.Min(rw - S(320), Math.Max(S(440), Math.Min(S(560), rw * 45 / 100))) : 0;
            pvLeft = rw - pw;
        }
        bool showPv = folderMode || previewOpen;
        foreach (Control c in new Control[] { pvName, pvMeta, btnOpen, btnCopy, btnReveal, btnMore, stage }) c.Visible = showPv;
        btnClosePv.Visible = !folderMode && previewOpen;
        chat.Visible = !folderMode;
        int cw = (folderMode ? rw : rw - pvLeft) - rp * 2;
        int ry = S(18);
        int tile = S(44);
        int px0 = pvLeft + rp;
        headerTile = showPv ? new Rectangle(px0, ry, tile, tile) : Rectangle.Empty;
        int ab = S(36);
        // 动作栏（从右向左）
        int ax = rw - rp;
        foreach (var b in new[] { btnClosePv, btnMore, btnReveal, btnCopy, btnSendPhone })
        {
            if (!Theme.On(b)) continue;
            ax -= ab; b.SetBounds(ax, ry + (tile - ab) / 2, ab, ab); ax -= S(4);
        }
        btnOpen.Height = ab; btnOpen.FitWidth();
        ax -= S(4) + btnOpen.Width; btnOpen.Location = new Point(ax, ry + (tile - ab) / 2);
        int tx = px0 + tile + S(14);
        int tw = Math.Max(S(60), ax - S(16) - tx);
        pvName.SetBounds(tx, ry - S(2), tw, fName.Height + S(4));
        pvMeta.SetBounds(tx, ry + fName.Height + S(2), tw, Font.Height + S(4));
        ry += tile + S(16);

        // 底部：状态行 + 输入条
        int statusH = fSmall.Height + S(8);
        int compH = S(64);
        int by = right.Height - S(12) - statusH;
        chkTray.Location = new Point(rw - rp - chkTray.Width, by + (statusH - chkTray.Height) / 2);
        int ux = chkTray.Left - S(8);
        if (Theme.On(btnUndo)) { btnUndo.Height = statusH + S(2); btnUndo.FitWidth(); ux -= btnUndo.Width; btnUndo.Location = new Point(ux, by - S(1)); ux -= S(8); }
        status.SetBounds(rp + S(4), by, Math.Max(10, ux - rp - S(4)), statusH);
        status.TextAlign = ContentAlignment.MiddleLeft;
        if (Theme.On(attachBar)) compH += S(34);
        int cy = by - S(6) - compH;
        int compW = folderMode ? cw : pvLeft - rp * 2;
        if (!folderMode && !previewOpen) compW = rw - rp * 2;
        composer.SetBounds(rp, cy, compW, compH);
        LayoutComposer();
        if (!folderMode)
        {
            chat.SetBounds(0, 0, previewOpen ? pvLeft : rw, cy - S(8));
            stage.SetBounds(px0, ry, rw - px0 - rp, Math.Max(S(80), by - S(10) - ry));
        }
        else stage.SetBounds(rp, ry, cw, Math.Max(S(80), cy - S(14) - ry));
        LayoutStage();
        right.Invalidate(); top.Invalidate();
    }

    void LayoutComposer()
    {
        int extra = Theme.On(attachBar) ? S(34) : 0;
        if (extra > 0) attachBar.SetBounds(S(12), S(8), composer.Width - S(24), S(28));
        int h = composer.Height - extra, ib = S(36), m = extra + (h - ib) / 2;
        btnAttach.SetBounds(S(10), m, ib, ib);
        btnPaste.SetBounds(S(10) + ib + S(2), m, ib, ib);
        btnSend.Height = ib; btnSend.FitWidth(); btnSend.Width = Math.Max(btnSend.Width, S(92));
        btnSend.Location = new Point(composer.Width - S(12) - btnSend.Width, m);
        int ix = btnPaste.Right + S(10);
        int lh = input.Font.Height;
        int ih = Math.Min(h - S(16), lh * 2 + S(4));
        input.SetBounds(ix, extra + (h - ih) / 2 + 1, Math.Max(S(40), btnSend.Left - S(12) - ix), ih);
        inputHint.Bounds = input.Bounds;
    }

    void LayoutStage()
    {
        int p = S(2);
        var inner = new Rectangle(p, p, stage.Width - 2 * p, stage.Height - 2 * p);
        card.Bounds = inner;
        var pic = new Rectangle(S(16), S(16), stage.Width - S(32), stage.Height - S(32));
        if (Theme.On(pager))
        {
            int ph = S(38), pw = S(190);
            pager.SetBounds((stage.Width - pw) / 2, stage.Height - S(14) - ph, pw, ph);
            pic.Height -= ph + S(10);
        }
        picture.Bounds = pic;
        textView.SetBounds(S(22), S(18), stage.Width - S(30), stage.Height - S(30));
    }

    void PaintTop(object s, PaintEventArgs e)
    {
        var g = e.Graphics; Theme.Smooth(g);
        int sz = S(28);
        Glyphs.Brand(g, new RectangleF(S(20), (top.Height - sz) / 2f, sz, sz));
        using (var p = new Pen(Theme.Line)) g.DrawLine(p, 0, top.Height - 1, top.Width, top.Height - 1);
        if (Theme.On(linkLabel))
        {
            float d = S(8);
            using (var b = new SolidBrush(linkOnline ? Theme.Accent : Theme.Hex(0xB7C2C5)))
                g.FillEllipse(b, linkLabel.Left - S(12), top.Height / 2f - d / 2, d, d);
        }
    }

    void PaintHeaderTile(object s, PaintEventArgs e)
    {
        var g = e.Graphics; Theme.Smooth(g);
        if (headerTile.IsEmpty) return;
        if (!folderMode && previewOpen)
            using (var p = new Pen(Theme.Line)) g.DrawLine(p, headerTile.X - S(24), 0, headerTile.X - S(24), right.Height);
        if (current == null)
        {
            using (var gp = Theme.Round(headerTile, headerTile.Width * 0.24f)) using (var b = new SolidBrush(Theme.Track)) g.FillPath(b, gp);
            return;
        }
        Glyphs.Tile(g, headerTile, headerKind ?? "file");
    }

    void InvalidateItem(int i)
    {
        if (i < 0 || i >= list.Items.Count) return;
        try { list.Invalidate(list.GetItemRectangle(i)); } catch (Exception) { }
    }

    string EntryKind(TransferEntry x) { return Theme.KindOf(x.Name, folderMode ? null : x.Kind); }

    // ---------- 列表项 ----------
    void DrawEntry(object sender, DrawItemEventArgs e)
    {
        if (e.Index < 0 || e.Index >= list.Items.Count) return;
        var x = (TransferEntry)list.Items[e.Index];
        var g = e.Graphics; Theme.Smooth(g);
        bool sel = (e.State & DrawItemState.Selected) != 0;
        Rectangle r = e.Bounds;
        using (var b = new SolidBrush(Theme.Surface)) g.FillRectangle(b, r);
        var inner = new RectangleF(r.X + S(4), r.Y + S(2), r.Width - S(8), r.Height - S(4));
        if (sel || e.Index == hotIndex)
            using (var gp = Theme.Round(inner, S(10))) using (var b = new SolidBrush(sel ? Theme.Mint : Theme.Hover)) g.FillPath(b, gp);
        string kind = EntryKind(x);
        int ts = S(40);
        var tr = new Rectangle(r.X + S(14), r.Y + (r.Height - ts) / 2, ts, ts);
        Image th = Thumb(x, kind);
        if (th != null)
        {
            using (var gp = Theme.Round(tr, S(9)))
            {
                var st = g.Save(); g.SetClip(gp); g.InterpolationMode = InterpolationMode.HighQualityBicubic;
                g.DrawImage(th, Cover(th.Size, tr)); g.Restore(st);
                using (var p = new Pen(Color.FromArgb(24, 23, 43, 49))) g.DrawPath(p, gp);
            }
        }
        else Glyphs.Tile(g, tr, kind);
        int tx = tr.Right + S(12);
        string time = TimeText(x.Time);
        int timeW = TextRenderer.MeasureText(time, fSmall).Width;
        int rowH = r.Height;
        var nameR = new Rectangle(tx, r.Y + rowH / 2 - fItem.Height - S(1), r.Right - tx - S(14) - timeW - S(6), fItem.Height + S(2));
        TextRenderer.DrawText(g, x.Name ?? "", sel ? fTitle : fItem, nameR, Theme.Ink, TextFormatFlags.EndEllipsis | TextFormatFlags.NoPrefix | TextFormatFlags.VerticalCenter | TextFormatFlags.NoPadding);
        TextRenderer.DrawText(g, time, fSmall, new Rectangle(r.Right - S(14) - timeW, nameR.Y, timeW, nameR.Height), Theme.Faint, TextFormatFlags.NoPrefix | TextFormatFlags.VerticalCenter | TextFormatFlags.NoPadding);
        int my = r.Y + rowH / 2 + S(3);
        int mx = tx;
        if (!folderMode)
        {
            // 收发小标记：箭头 + 文字
            Color dc = x.Incoming ? Theme.Accent : Theme.Hex(0x3F6FB5);
            int ic = fSmall.Height - S(2);
            Glyphs.Draw(g, x.Incoming ? "down" : "up", new RectangleF(mx - S(1), my + (fSmall.Height - ic) / 2f, ic, ic), dc, 2.2f);
            mx += ic + S(2);
            string d = x.Incoming ? "收到" : "发出";
            TextRenderer.DrawText(g, d, fSmall, new Point(mx, my), dc, TextFormatFlags.NoPrefix | TextFormatFlags.NoPadding);
            mx += TextRenderer.MeasureText(d, fSmall, Size.Empty, TextFormatFlags.NoPadding).Width + S(8);
            if (!x.Incoming)
            {
                string st = x.Acked ? "手机已保存" : x.SourceChanged ? "原文件已变更" : "待确认";
                Color sc = x.Acked ? Theme.Accent : x.SourceChanged ? Theme.Hex(0xC0532F) : Theme.Hex(0xA06A00);
                int sw = TextRenderer.MeasureText(st, fSmall, Size.Empty, TextFormatFlags.NoPadding).Width;
                var pr = new RectangleF(mx - S(5), my - S(1), sw + S(10), fSmall.Height + S(2));
                using (var gp = Theme.Round(pr, pr.Height / 2)) using (var b = new SolidBrush(Color.FromArgb(28, sc))) g.FillPath(b, gp);
                TextRenderer.DrawText(g, st, fSmall, new Point(mx, my), sc, TextFormatFlags.NoPrefix | TextFormatFlags.NoPadding);
                mx += sw + S(14);
            }
        }
        string meta = Theme.KindName(kind) + (kind == "note" ? "" : " · " + SizeText(x.Size));
        TextRenderer.DrawText(g, meta, fSmall, new Rectangle(mx, my, r.Right - mx - S(14), fSmall.Height + S(2)), Theme.Muted, TextFormatFlags.EndEllipsis | TextFormatFlags.NoPrefix | TextFormatFlags.NoPadding);
    }

    static Rectangle Cover(Size s, Rectangle r)
    {
        double f = Math.Max((double)r.Width / s.Width, (double)r.Height / s.Height);
        int w = (int)Math.Ceiling(s.Width * f), h = (int)Math.Ceiling(s.Height * f);
        return new Rectangle(r.X + (r.Width - w) / 2, r.Y + (r.Height - h) / 2, w, h);
    }
}
