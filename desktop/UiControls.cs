using System;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Windows.Forms;

enum BtnKind { Primary, Secondary, Ghost, Icon }

// 自绘按钮：圆角、可带矢量图标，悬停与禁用态。
sealed class FlatButton : Control
{
    public BtnKind Kind;
    public string Glyph;
    bool hover, down;
    public int Radius = 8;
    public bool Compact, GlyphAfter;

    public FlatButton(string text, string glyph, BtnKind kind, EventHandler click)
    {
        SetStyle(ControlStyles.AllPaintingInWmPaint | ControlStyles.OptimizedDoubleBuffer | ControlStyles.UserPaint | ControlStyles.ResizeRedraw | ControlStyles.SupportsTransparentBackColor, true);
        SetStyle(ControlStyles.Selectable, true);
        Text = text; Glyph = glyph; Kind = kind;
        Cursor = Cursors.Hand; TabStop = true;
        Margin = new Padding(0);
        if (click != null) Click += click;
    }

    public override Size GetPreferredSize(Size proposed)
    {
        int h = Math.Max(32, Font.Height + 14);
        if (Kind == BtnKind.Icon || string.IsNullOrEmpty(Text)) return new Size(h, h);
        int w = TextRenderer.MeasureText(Text, Font).Width + (Compact ? 18 : 26);
        if (Glyph != null) w += (int)(Font.Height * 1.05f) + 6;
        return new Size(w, h);
    }

    public void FitWidth() { var s = GetPreferredSize(Size.Empty); Width = s.Width; }

    protected override void OnMouseEnter(EventArgs e) { hover = true; Invalidate(); base.OnMouseEnter(e); }
    protected override void OnMouseLeave(EventArgs e) { hover = down = false; Invalidate(); base.OnMouseLeave(e); }
    protected override void OnMouseDown(MouseEventArgs e) { if (e.Button == MouseButtons.Left) { down = true; Invalidate(); } base.OnMouseDown(e); }
    protected override void OnMouseUp(MouseEventArgs e) { down = false; Invalidate(); base.OnMouseUp(e); }
    protected override void OnEnabledChanged(EventArgs e) { Cursor = Enabled ? Cursors.Hand : Cursors.Default; Invalidate(); base.OnEnabledChanged(e); }
    protected override void OnTextChanged(EventArgs e) { Invalidate(); base.OnTextChanged(e); }
    protected override void OnGotFocus(EventArgs e) { Invalidate(); base.OnGotFocus(e); }
    protected override void OnLostFocus(EventArgs e) { Invalidate(); base.OnLostFocus(e); }
    protected override bool IsInputKey(Keys k) { return k == Keys.Enter || k == Keys.Space || base.IsInputKey(k); }
    protected override void OnKeyDown(KeyEventArgs e) { if (e.KeyCode == Keys.Enter || e.KeyCode == Keys.Space) { e.Handled = true; OnClick(EventArgs.Empty); } base.OnKeyDown(e); }

    protected override void OnPaint(PaintEventArgs e)
    {
        var g = e.Graphics; if (Parent != null) g.Clear(Theme.BackOf(Parent)); Theme.Smooth(g);
        var r = new RectangleF(0.5f, 0.5f, Width - 1.5f, Height - 1.5f);
        Color fill, fg, border = Color.Empty;
        bool en = Enabled;
        switch (Kind)
        {
            case BtnKind.Primary:
                fill = !en ? Theme.AccentOff : down ? Theme.Hex(0x005C53) : hover ? Theme.AccentHover : Theme.Accent; fg = Color.White; break;
            case BtnKind.Secondary:
                fill = down ? Theme.Mint : hover ? Theme.Hover : Theme.Surface; fg = en ? Theme.Ink : Theme.Faint; border = Theme.Line; break;
            default:
                fill = down ? Theme.Mint : hover && en ? Theme.Hover : Color.Transparent; fg = en ? Theme.Ink : Theme.Faint; break;
        }
        if (fill.A > 0) using (var gp = Theme.Round(r, Radius)) using (var b = new SolidBrush(fill)) g.FillPath(b, gp);
        if (!border.IsEmpty) using (var gp = Theme.Round(r, Radius)) using (var p = new Pen(border)) g.DrawPath(p, gp);
        if (Focused && ShowFocusCues) using (var gp = Theme.Round(new RectangleF(1.5f, 1.5f, Width - 3.5f, Height - 3.5f), Radius - 1)) using (var p = new Pen(Theme.Mix(Theme.Accent, Color.White, 0.35f), 1.5f)) g.DrawPath(p, gp);
        float ic = Font.Height * 1.05f;
        bool iconOnly = Kind == BtnKind.Icon || string.IsNullOrEmpty(Text);
        if (iconOnly)
        {
            if (Glyph != null) Glyphs.Draw(g, Glyph, new RectangleF((Width - ic) / 2f, (Height - ic) / 2f, ic, ic), Kind == BtnKind.Primary ? Color.White : en ? Theme.Muted : Theme.Faint);
            return;
        }
        int tw = TextRenderer.MeasureText(Text, Font).Width;
        float total = tw + (Glyph != null ? ic + 6 : 0);
        float x = (Width - total) / 2f;
        if (Glyph != null && !GlyphAfter) { Glyphs.Draw(g, Glyph, new RectangleF(x, (Height - ic) / 2f, ic, ic), fg); x += ic + 6; }
        TextRenderer.DrawText(g, Text, Font, new Rectangle((int)x, 0, tw + 4, Height), fg, TextFormatFlags.VerticalCenter | TextFormatFlags.NoPrefix | TextFormatFlags.NoPadding);
        if (Glyph != null && GlyphAfter) Glyphs.Draw(g, Glyph, new RectangleF(x + tw + 6, (Height - ic) / 2f, ic, ic), Theme.Muted);
    }
}

// 分段控件：浅灰轨道 + 白色选中块。
sealed class Segmented : Control
{
    readonly string[] items;
    int sel, hot = -1;
    public event EventHandler SelectedChanged;

    public Segmented(params string[] items)
    {
        SetStyle(ControlStyles.AllPaintingInWmPaint | ControlStyles.OptimizedDoubleBuffer | ControlStyles.UserPaint | ControlStyles.ResizeRedraw, true);
        this.items = items; Cursor = Cursors.Hand; Margin = new Padding(0);
    }

    public int Selected
    {
        get { return sel; }
        set { if (value == sel) return; sel = value; Invalidate(); if (SelectedChanged != null) SelectedChanged(this, EventArgs.Empty); }
    }

    public override Size GetPreferredSize(Size p) { return new Size(240, Math.Max(34, Font.Height + 16)); }

    int At(int x) { return Math.Max(0, Math.Min(items.Length - 1, x * items.Length / Math.Max(1, Width))); }
    protected override void OnMouseMove(MouseEventArgs e) { int h = At(e.X); if (h != hot) { hot = h; Invalidate(); } base.OnMouseMove(e); }
    protected override void OnMouseLeave(EventArgs e) { hot = -1; Invalidate(); base.OnMouseLeave(e); }
    protected override void OnMouseDown(MouseEventArgs e) { if (e.Button == MouseButtons.Left) Selected = At(e.X); base.OnMouseDown(e); }

    protected override void OnPaint(PaintEventArgs e)
    {
        var g = e.Graphics; if (Parent != null) g.Clear(Theme.BackOf(Parent)); Theme.Smooth(g);
        var r = new RectangleF(0, 0, Width - 1, Height - 1);
        using (var gp = Theme.Round(r, 9)) using (var b = new SolidBrush(Theme.Track)) g.FillPath(b, gp);
        float w = (Width - 6f) / items.Length;
        for (int i = 0; i < items.Length; i++)
        {
            var c = new RectangleF(3 + i * w, 3, w, Height - 7);
            if (i == sel)
            {
                using (var gp = Theme.Round(new RectangleF(c.X, c.Y + 1, c.Width, c.Height), 7)) using (var b = new SolidBrush(Color.FromArgb(18, 23, 43, 49))) g.FillPath(b, gp);
                using (var gp = Theme.Round(c, 7)) using (var b = new SolidBrush(Theme.Surface)) g.FillPath(b, gp);
            }
            Color fg = i == sel ? Theme.Accent : i == hot ? Theme.Ink : Theme.Muted;
            using (var f = new Font(Font, i == sel ? FontStyle.Bold : FontStyle.Regular))
                TextRenderer.DrawText(g, items[i], f, Rectangle.Round(c), fg, TextFormatFlags.HorizontalCenter | TextFormatFlags.VerticalCenter | TextFormatFlags.NoPrefix);
        }
    }
}

// 圆角容器：白底细边，可选聚焦描边。
class RoundPanel : Panel
{
    public int Radius = 10;
    public Color Fill = Theme.Surface;
    public Color Border = Theme.Line;
    public bool Focus2;

    public RoundPanel()
    {
        SetStyle(ControlStyles.AllPaintingInWmPaint | ControlStyles.OptimizedDoubleBuffer | ControlStyles.UserPaint | ControlStyles.ResizeRedraw, true);
    }

    protected override void OnPaint(PaintEventArgs e)
    {
        var g = e.Graphics; if (Parent != null) g.Clear(Theme.BackOf(Parent)); Theme.Smooth(g);
        var r = new RectangleF(0.5f, 0.5f, Width - 1.5f, Height - 1.5f);
        using (var gp = Theme.Round(r, Radius)) using (var b = new SolidBrush(Fill)) g.FillPath(b, gp);
        Color bc = Focus2 ? Theme.Mix(Theme.Accent, Color.White, 0.3f) : Border;
        if (bc.A > 0) using (var gp = Theme.Round(r, Radius)) using (var p = new Pen(bc, Focus2 ? 1.5f : 1f)) g.DrawPath(p, gp);
        base.OnPaint(e);
    }
}

// 带放大镜图标的搜索框。
sealed class SearchBox : RoundPanel
{
    public readonly TextBox Box;
    public SearchBox(string cue)
    {
        Radius = 9; Fill = Theme.Surface;
        Box = new TextBox { BorderStyle = BorderStyle.None, BackColor = Theme.Surface, ForeColor = Theme.Ink };
        Controls.Add(Box);
        Box.GotFocus += delegate { Focus2 = true; Invalidate(); };
        Box.LostFocus += delegate { Focus2 = false; Invalidate(); };
        Box.HandleCreated += delegate { NativeCue(Box.Handle, cue); };
        Cursor = Cursors.IBeam;
        Click += delegate { Box.Focus(); };
    }
    [System.Runtime.InteropServices.DllImport("user32.dll", CharSet = System.Runtime.InteropServices.CharSet.Unicode)]
    static extern IntPtr SendMessage(IntPtr h, int msg, IntPtr w, string l);
    internal static void NativeCue(IntPtr h, string cue) { SendMessage(h, 0x1501, (IntPtr)1, cue); }

    protected override void OnLayout(LayoutEventArgs e)
    {
        base.OnLayout(e);
        int ic = Font.Height + 2;
        int x = 10 + ic + 6;
        Box.SetBounds(x, (Height - Box.Height) / 2, Math.Max(10, Width - x - 10), Box.Height);
    }

    protected override void OnPaint(PaintEventArgs e)
    {
        base.OnPaint(e);
        int ic = Font.Height + 2;
        Glyphs.Draw(e.Graphics, "search", new RectangleF(10, (Height - ic) / 2f, ic, ic), Theme.Faint);
    }
}

// 空状态 / 不可预览卡片：大图块 + 标题 + 说明 + 可选按钮。
sealed class EmptyView : Control
{
    public string Kind = "file", Glyph, Title = "", Sub = "";
    public bool Brand;
    public readonly FlatButton Action;
    Font fTitle;

    public EmptyView()
    {
        SetStyle(ControlStyles.AllPaintingInWmPaint | ControlStyles.OptimizedDoubleBuffer | ControlStyles.UserPaint | ControlStyles.ResizeRedraw, true);
        Action = new FlatButton("", "open", BtnKind.Primary, null) { Visible = false };
        Controls.Add(Action);
    }

    public void Set(string kind, string title, string sub) { Kind = kind; Glyph = null; Title = title ?? ""; Sub = sub ?? ""; Brand = false; Action.Visible = false; PerformLayout(); Invalidate(); }

    protected override void OnFontChanged(EventArgs e) { if (fTitle != null) fTitle.Dispose(); fTitle = null; base.OnFontChanged(e); }
    Font TitleFont { get { return fTitle ?? (fTitle = new Font(Font.FontFamily, Font.Size * 1.25f, FontStyle.Bold)); } }

    int TileSize { get { return (int)(Font.Height * 3.4f); } }

    Rectangle Block(Graphics g, out int titleH, out int subH)
    {
        int w = Math.Min(Width - 40, Font.Height * 26);
        titleH = TextRenderer.MeasureText(g, Title.Length == 0 ? " " : Title, TitleFont, new Size(w, 999), TextFormatFlags.WordBreak | TextFormatFlags.NoPrefix).Height;
        subH = Sub.Length == 0 ? 0 : TextRenderer.MeasureText(g, Sub, Font, new Size(w, 999), TextFormatFlags.WordBreak | TextFormatFlags.NoPrefix).Height;
        int h = TileSize + 16 + titleH + (subH > 0 ? 6 + subH : 0) + (Theme.On(Action) ? 18 + Action.Height : 0);
        return new Rectangle((Width - w) / 2, Math.Max(10, (Height - h) / 2 - Font.Height / 2), w, h);
    }

    protected override void OnLayout(LayoutEventArgs e)
    {
        base.OnLayout(e);
        if (!Theme.On(Action) || Width <= 0) return;
        Action.FitWidth(); Action.Width += 12;
        using (var g = CreateGraphics())
        {
            int th, sh; var b = Block(g, out th, out sh);
            Action.Location = new Point((Width - Action.Width) / 2, b.Bottom - Action.Height);
        }
    }

    protected override void OnPaint(PaintEventArgs e)
    {
        var g = e.Graphics; if (Parent != null) g.Clear(Theme.BackOf(Parent)); Theme.Smooth(g);
        int th, sh; var b = Block(g, out th, out sh);
        int ts = TileSize;
        var tile = new Rectangle((Width - ts) / 2, b.Y, ts, ts);
        if (Brand) Glyphs.Brand(g, tile);
        else if (Glyph != null)
        {
            using (var gp = Theme.Round(tile, ts * 0.26f)) using (var br = new SolidBrush(Theme.Mint)) g.FillPath(br, gp);
            float p = ts * 0.26f; Glyphs.Draw(g, Glyph, new RectangleF(tile.X + p, tile.Y + p, ts - 2 * p, ts - 2 * p), Theme.Accent, 1.7f);
        }
        else Glyphs.Tile(g, tile, Kind);
        int y = tile.Bottom + 16;
        TextRenderer.DrawText(g, Title, TitleFont, new Rectangle(b.X, y, b.Width, th), Theme.Ink, TextFormatFlags.HorizontalCenter | TextFormatFlags.WordBreak | TextFormatFlags.NoPrefix);
        y += th + 6;
        if (sh > 0) TextRenderer.DrawText(g, Sub, Font, new Rectangle(b.X, y, b.Width, sh), Theme.Muted, TextFormatFlags.HorizontalCenter | TextFormatFlags.WordBreak | TextFormatFlags.NoPrefix);
    }

    protected override void Dispose(bool d) { if (d && fTitle != null) fTitle.Dispose(); base.Dispose(d); }
}

// 浮动翻页条：上一页 · 第 x / y 页 · 下一页。
sealed class PagerBar : RoundPanel
{
    public readonly FlatButton Prev, Next;
    public readonly Label Label;
    public PagerBar(EventHandler prev, EventHandler next)
    {
        Radius = 18; Fill = Theme.Surface; Border = Theme.Line;
        Prev = new FlatButton("", "prev", BtnKind.Ghost, prev) { Radius = 14 };
        Next = new FlatButton("", "next", BtnKind.Ghost, next) { Radius = 14 };
        Label = new Label { AutoSize = false, TextAlign = ContentAlignment.MiddleCenter, ForeColor = Theme.Ink, BackColor = Theme.Surface };
        Controls.Add(Prev); Controls.Add(Label); Controls.Add(Next);
    }
    protected override void OnLayout(LayoutEventArgs e)
    {
        base.OnLayout(e);
        int h = Height - 8;
        Prev.SetBounds(4, 4, h, h); Next.SetBounds(Width - 4 - h, 4, h, h);
        Label.SetBounds(4 + h, 4, Math.Max(10, Width - 8 - 2 * h), h);
    }
}
