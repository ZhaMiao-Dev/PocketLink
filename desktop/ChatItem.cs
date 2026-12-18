using System;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Windows.Forms;

// 聊天流中的一行：发出的靠右（薄荷色），收到的靠左（白色）。文字是可选中复制的只读文本框，图片是缩略图，其他是文件卡片。
sealed class ChatItem : Control
{
    readonly ChatView v;
    internal TransferEntry E;
    internal readonly TextBox Box;     // 仅文字消息
    Rectangle bubble;
    bool hover;

    public ChatItem(ChatView v, TransferEntry e)
    {
        this.v = v; E = e;
        SetStyle(ControlStyles.OptimizedDoubleBuffer | ControlStyles.AllPaintingInWmPaint | ControlStyles.UserPaint | ControlStyles.ResizeRedraw, true);
        BackColor = Theme.Bg; Cursor = Cursors.Default;
        if (IsText)
        {
            Box = new TextBox { Multiline = true, ReadOnly = true, BorderStyle = BorderStyle.None, WordWrap = true, ScrollBars = ScrollBars.None,
                Font = v.FText, ForeColor = Theme.Ink, TabStop = false, AccessibleName = "文字消息" };
            Box.Text = v.TextOf(e);
            Box.MouseDown += delegate(object s, MouseEventArgs m)
            {
                if (m.Button == MouseButtons.Right) { v.MenuBox = Box; v.PickForMenu(this); }
                else if (ModifierKeys != Keys.None) v.Pick(this, ModifierKeys);
                else if (!v.Sel.Contains(E.Id) || v.Sel.Count > 1) v.Pick(this, Keys.None);
            };
            Box.DoubleClick += delegate { if (Box.SelectionLength == 0) v.Open(this); };
            Box.KeyDown += delegate(object s, KeyEventArgs k) { if (k.Control && k.KeyCode == Keys.A) { Box.SelectAll(); k.SuppressKeyPress = true; } };
            Controls.Add(Box);
        }
        AccessibleName = Describe();
    }

    internal bool IsText { get { return E.Kind == "text"; } }
    bool IsImage { get { return !IsText && Theme.KindOf(E.Name, E.Kind) == "image"; } }

    internal void Update(TransferEntry e)
    {
        bool textChanged = IsText && (e.Revoked != E.Revoked || e.Path != E.Path);
        E = e;
        if (textChanged && Box != null) Box.Text = v.TextOf(e);
        AccessibleName = Describe();
        if (Box != null) ApplyBoxColor();
        Invalidate();
    }

    string Describe() { return (E.Incoming ? "收到 " : "发出 ") + Theme.KindName(Theme.KindOf(E.Name, E.Kind)) + " " + E.Name + " " + StatusText(); }

    internal string StatusText()
    {
        if (E.Incoming) return "";
        if (E.Revoked) return "已撤回";
        if (E.Acked) return "手机已保存";
        if (E.Sent >= 0 && E.Size > 0) return "手机下载中 " + (int)Math.Min(99, E.Sent * 100 / E.Size) + "%";
        if (E.SourceChanged) return "原文件已变更，手机无法下载";
        return "等待手机接收";
    }

    Color Fill { get { bool sel = v.Sel.Contains(E.Id); Color b = E.Incoming ? Color.White : Theme.Mint; return sel ? Theme.Mix(b, Theme.Accent, 0.16f) : hover ? Theme.Mix(b, Theme.Ink, 0.03f) : b; } }

    void ApplyBoxColor() { Color f = Fill; if (Box.BackColor != f) Box.BackColor = f; Box.ForeColor = E.Revoked ? Theme.Faint : Theme.Ink; }

    int MaxBubble(int w) { return Math.Max(v.S(160), Math.Min(v.S(560), (w - v.S(48)) * 72 / 100)); }

    // 计算行高并定好气泡位置。
    internal int Measure(int w)
    {
        int pad = v.S(12), side = v.S(16), mb = MaxBubble(w), statusH = E.Incoming && !E.Revoked ? 0 : v.FSmall.Height + v.S(4);
        int bw, bh;
        if (IsText)
        {
            var sz = TextRenderer.MeasureText(Box.Text.Length == 0 ? " " : Box.Text, v.FText, new Size(mb - pad * 2, int.MaxValue), TextFormatFlags.WordBreak | TextFormatFlags.TextBoxControl | TextFormatFlags.NoPrefix);
            bw = Math.Max(v.S(56), Math.Min(mb, sz.Width + pad * 2 + v.S(6)));
            int th = Math.Min(sz.Height + v.S(4), v.S(420));
            bh = th + pad * 2 - v.S(4);
        }
        else if (IsImage && !E.Revoked) { bw = Math.Min(mb, v.S(240)); bh = v.S(180) + v.S(44); }
        else { bw = Math.Min(mb, v.S(300)); bh = v.S(72); }
        int x = E.Incoming ? side : w - side - bw;
        bubble = new Rectangle(x, v.S(2), bw, bh);
        if (Box != null)
        {
            Box.SetBounds(x + pad, bubble.Y + pad - v.S(2), bw - pad * 2, bh - pad * 2 + v.S(4));
            Box.ScrollBars = Box.Height >= v.S(416) ? ScrollBars.Vertical : ScrollBars.None;
            ApplyBoxColor();
        }
        return bubble.Bottom + statusH + v.S(2);
    }

    protected override void OnMouseEnter(EventArgs e) { hover = true; if (Box != null) ApplyBoxColor(); Invalidate(); base.OnMouseEnter(e); }
    protected override void OnMouseLeave(EventArgs e) { hover = false; if (Box != null) ApplyBoxColor(); Invalidate(); base.OnMouseLeave(e); }
    protected override void OnMouseDown(MouseEventArgs e)
    {
        Focus();
        if (!bubble.Contains(e.Location)) { if (e.Button == MouseButtons.Left && ModifierKeys == Keys.None) v.ClearSel(); base.OnMouseDown(e); return; }
        v.MenuBox = null;
        if (e.Button == MouseButtons.Right) v.PickForMenu(this);
        else if (e.Button == MouseButtons.Left) v.Pick(this, ModifierKeys);
        base.OnMouseDown(e);
    }
    protected override void OnMouseUp(MouseEventArgs e)
    {
        if (e.Button == MouseButtons.Right && bubble.Contains(e.Location) && v.ItemMenu != null) v.ItemMenu.Show(this, e.Location);
        base.OnMouseUp(e);
    }
    protected override void OnDoubleClick(EventArgs e) { if (bubble.Contains(PointToClient(MousePosition))) v.Open(this); base.OnDoubleClick(e); }

    protected override void OnPaint(PaintEventArgs e)
    {
        var g = e.Graphics; g.Clear(Theme.Bg); Theme.Smooth(g);
        bool sel = v.Sel.Contains(E.Id);
        using (var gp = Theme.Round(bubble, v.S(12)))
        {
            using (var b = new SolidBrush(Fill)) g.FillPath(b, gp);
            using (var p = new Pen(sel ? Theme.Accent : E.Incoming ? Theme.Line : Theme.Mix(Theme.Mint, Theme.Accent, 0.18f), sel ? 1.6f : 1f)) g.DrawPath(p, gp);
        }
        if (!IsText)
        {
            string kind = Theme.KindOf(E.Name, E.Kind);
            int pad = v.S(10);
            if (IsImage && !E.Revoked)
            {
                var ir = new Rectangle(bubble.X + pad, bubble.Y + pad, bubble.Width - pad * 2, v.S(180) - pad);
                Image th = v.Thumb(E);
                using (var gp = Theme.Round(ir, v.S(8)))
                {
                    if (th != null)
                    {
                        var st = g.Save(); g.SetClip(gp); g.InterpolationMode = InterpolationMode.HighQualityBicubic;
                        double f = Math.Max((double)ir.Width / th.Width, (double)ir.Height / th.Height);
                        int w = (int)Math.Ceiling(th.Width * f), h = (int)Math.Ceiling(th.Height * f);
                        g.DrawImage(th, new Rectangle(ir.X + (ir.Width - w) / 2, ir.Y + (ir.Height - h) / 2, w, h)); g.Restore(st);
                    }
                    else { using (var b = new SolidBrush(Theme.Track)) g.FillPath(b, gp); Glyphs.Draw(g, "image", new RectangleF(ir.X + ir.Width / 2f - v.S(14), ir.Y + ir.Height / 2f - v.S(14), v.S(28), v.S(28)), Theme.Faint); }
                }
                var nr = new Rectangle(bubble.X + pad, ir.Bottom + v.S(6), bubble.Width - pad * 2, v.FSmall.Height + v.S(4));
                TextRenderer.DrawText(g, E.Name + " · " + PanelWindow.SizeText(E.Size), v.FSmall, nr, Theme.Muted, TextFormatFlags.EndEllipsis | TextFormatFlags.NoPrefix | TextFormatFlags.VerticalCenter);
            }
            else
            {
                int ts = v.S(44);
                var tr = new Rectangle(bubble.X + pad + v.S(2), bubble.Y + (bubble.Height - ts) / 2, ts, ts);
                Glyphs.Tile(g, tr, kind);
                int tx = tr.Right + v.S(12), tw = bubble.Right - pad - tx;
                TextRenderer.DrawText(g, E.Name ?? "", v.FName, new Rectangle(tx, bubble.Y + v.S(14), tw, v.FName.Height + v.S(2)), E.Revoked ? Theme.Faint : Theme.Ink, TextFormatFlags.EndEllipsis | TextFormatFlags.NoPrefix);
                string meta = Theme.KindName(kind) + " · " + PanelWindow.SizeText(E.Size);
                TextRenderer.DrawText(g, meta, v.FSmall, new Rectangle(tx, bubble.Y + v.S(16) + v.FName.Height, tw, v.FSmall.Height + v.S(2)), Theme.Muted, TextFormatFlags.EndEllipsis | TextFormatFlags.NoPrefix);
                if (!E.Incoming && !E.Acked && !E.Revoked && E.Sent >= 0 && E.Size > 0)
                {
                    var pr = new RectangleF(tx, bubble.Bottom - v.S(10), tw, v.S(4));
                    using (var gp = Theme.Round(pr, pr.Height / 2)) using (var b = new SolidBrush(Theme.Track)) g.FillPath(b, gp);
                    var fr = new RectangleF(pr.X, pr.Y, Math.Max(pr.Height, pr.Width * Math.Min(1f, (float)E.Sent / E.Size)), pr.Height);
                    using (var gp = Theme.Round(fr, fr.Height / 2)) using (var b = new SolidBrush(Theme.Accent)) g.FillPath(b, gp);
                }
            }
        }
        string st2 = StatusText();
        if (st2.Length > 0)
        {
            Color sc = E.Revoked ? Theme.Faint : E.Acked ? Theme.Accent : E.SourceChanged ? Theme.Hex(0xC0532F) : Theme.Hex(0xA06A00);
            int sw = TextRenderer.MeasureText(st2, v.FSmall, Size.Empty, TextFormatFlags.NoPadding).Width;
            int sx = E.Incoming ? bubble.X : bubble.Right - sw;
            TextRenderer.DrawText(g, st2, v.FSmall, new Point(sx, bubble.Bottom + v.S(3)), sc, TextFormatFlags.NoPrefix | TextFormatFlags.NoPadding);
        }
    }
}
