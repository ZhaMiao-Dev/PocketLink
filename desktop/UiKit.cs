using System;
using System.Collections.Generic;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Windows.Forms;

// 随传 0.4 视觉基础：配色、矢量图标与自绘控件（无第三方依赖）。
static class Theme
{
    public static readonly Color Bg = Hex(0xF5F7F8);
    public static readonly Color Surface = Color.White;
    public static readonly Color Ink = Hex(0x172B31);
    public static readonly Color Muted = Hex(0x5F7178);
    public static readonly Color Faint = Hex(0x93A2A8);
    public static readonly Color Line = Hex(0xE3E9EB);
    public static readonly Color Accent = Hex(0x007F73);
    public static readonly Color AccentHover = Hex(0x006A60);
    public static readonly Color AccentOff = Hex(0xA8D2CD);
    public static readonly Color Mint = Hex(0xE2F4F1);
    public static readonly Color Track = Hex(0xEDF1F2);
    public static readonly Color Stage = Hex(0xF4F7F8);
    public static readonly Color Hover = Hex(0xEDF3F4);
    public static readonly Color Danger = Hex(0xC43B2E);

    // 读取控件“自身是否设为可见”，窗口未显示时 Control.Visible 恒为 false。
    static readonly System.Reflection.MethodInfo getState = typeof(Control).GetMethod("GetState", System.Reflection.BindingFlags.NonPublic | System.Reflection.BindingFlags.Instance);
    public static bool On(Control c) { try { return (bool)getState.Invoke(c, new object[] { 2 }); } catch (Exception) { return c.Visible; } }

    public static Color BackOf(Control c) { var p = c as RoundPanel; return p != null ? p.Fill : c.BackColor; }

    public static Color Hex(int v) { return Color.FromArgb((v >> 16) & 255, (v >> 8) & 255, v & 255); }

    public static GraphicsPath Round(RectangleF r, float rad)
    {
        var p = new GraphicsPath();
        float d = Math.Min(rad * 2, Math.Min(r.Width, r.Height));
        if (d <= 0.5f) { p.AddRectangle(r); return p; }
        p.AddArc(r.X, r.Y, d, d, 180, 90); p.AddArc(r.Right - d, r.Y, d, d, 270, 90);
        p.AddArc(r.Right - d, r.Bottom - d, d, d, 0, 90); p.AddArc(r.X, r.Bottom - d, d, d, 90, 90);
        p.CloseFigure(); return p;
    }

    public static void Smooth(Graphics g)
    {
        g.SmoothingMode = SmoothingMode.AntiAlias;
        g.PixelOffsetMode = PixelOffsetMode.HighQuality;
        g.TextRenderingHint = System.Drawing.Text.TextRenderingHint.ClearTypeGridFit;
    }

    // 文件类型：image pdf doc sheet slide text note video audio archive app file
    public static string KindOf(string name, string entryKind)
    {
        if (entryKind == "text" && string.IsNullOrEmpty(System.IO.Path.GetExtension(name ?? ""))) return "note";
        string e = (System.IO.Path.GetExtension(name ?? "") ?? "").ToLowerInvariant();
        if (entryKind == "image" || Bridge.IsImageExt(e)) return "image";
        if (e == ".pdf") return "pdf";
        if (e == ".doc" || e == ".docx" || e == ".rtf") return "doc";
        if (e == ".xls" || e == ".xlsx" || e == ".csv") return "sheet";
        if (e == ".ppt" || e == ".pptx") return "slide";
        if (Has(e, ".mp4", ".mkv", ".mov", ".avi", ".wmv", ".webm", ".flv", ".m4v", ".3gp")) return "video";
        if (Has(e, ".mp3", ".wav", ".flac", ".aac", ".m4a", ".ogg", ".wma", ".amr", ".opus")) return "audio";
        if (Has(e, ".zip", ".rar", ".7z", ".tar", ".gz", ".bz2", ".xz", ".tgz")) return "archive";
        if (e == ".apk" || FileOps.IsDangerous(name ?? "")) return "app";
        if (entryKind == "text" || PanelWindow.IsTextExt(e)) return "text";
        return "file";
    }
    static bool Has(string e, params string[] a) { return Array.IndexOf(a, e) >= 0; }

    public static Color KindColor(string k)
    {
        switch (k)
        {
            case "image": return Hex(0x2F7FD0);
            case "pdf": return Hex(0xD9503F);
            case "doc": return Hex(0x2F62C9);
            case "sheet": return Hex(0x1F8A4C);
            case "slide": return Hex(0xD9722B);
            case "note": return Hex(0x007F73);
            case "text": return Hex(0x4E6E78);
            case "video": return Hex(0x7A55D6);
            case "audio": return Hex(0xC9821A);
            case "archive": return Hex(0x8A6A3E);
            case "app": return Hex(0x4D5E66);
            default: return Hex(0x6B7D85);
        }
    }

    public static string KindGlyph(string k)
    {
        switch (k)
        {
            case "image": return "image";
            case "pdf": case "doc": case "sheet": case "slide": return "doc";
            case "note": return "note";
            case "text": return "textfile";
            case "video": return "video";
            case "audio": return "audio";
            case "archive": return "archive";
            case "app": return "app";
            default: return "file";
        }
    }

    public static string KindName(string k)
    {
        switch (k)
        {
            case "image": return "图片"; case "pdf": return "PDF"; case "doc": return "文档"; case "sheet": return "表格";
            case "slide": return "演示文稿"; case "note": return "文字"; case "text": return "文本"; case "video": return "视频";
            case "audio": return "音频"; case "archive": return "压缩包"; case "app": return "程序"; default: return "文件";
        }
    }

    public static Color Mix(Color a, Color b, float t)
    {
        return Color.FromArgb((int)(a.R + (b.R - a.R) * t), (int)(a.G + (b.G - a.G) * t), (int)(a.B + (b.B - a.B) * t));
    }
}

// 24 单位网格的线性图标，按目标矩形缩放绘制。
static class Glyphs
{
    public static void Draw(Graphics g, string name, RectangleF r, Color c) { Draw(g, name, r, c, 1.75f); }

    public static void Draw(Graphics g, string name, RectangleF r, Color c, float stroke)
    {
        var st = g.Save();
        Theme.Smooth(g);
        float s = Math.Min(r.Width, r.Height) / 24f;
        g.TranslateTransform(r.X + (r.Width - 24 * s) / 2, r.Y + (r.Height - 24 * s) / 2);
        g.ScaleTransform(s, s);
        using (var p = new Pen(c, stroke) { StartCap = LineCap.Round, EndCap = LineCap.Round, LineJoin = LineJoin.Round })
        using (var b = new SolidBrush(c))
        {
            switch (name)
            {
                case "search": g.DrawEllipse(p, 4, 4, 13, 13); g.DrawLine(p, 15.5f, 15.5f, 20, 20); break;
                case "folder": Poly(g, p, true, 3, 6.5f, 9.5f, 6.5f, 11.5f, 8.5f, 21, 8.5f, 21, 18.5f, 3, 18.5f); break;
                case "phone": RR(g, p, 7, 2.5f, 10, 19, 2.5f); g.DrawLine(p, 11, 17, 13, 17); break;
                case "open":
                    Poly(g, p, false, 13, 4, 20, 4, 20, 11); g.DrawLine(p, 20, 4, 11, 13);
                    Poly(g, p, false, 17, 14.5f, 17, 20, 4, 20, 4, 7, 9.5f, 7); break;
                case "send": Poly(g, p, true, 3, 10.5f, 21, 3, 14, 21, 11, 13); g.DrawLine(p, 11, 13, 21, 3); break;
                case "attach":
                    g.DrawLine(p, 12, 6, 12, 18); g.DrawLine(p, 6, 12, 18, 12); break;
                case "paste": RR(g, p, 5, 5, 14, 16, 2.5f); RR(g, p, 9, 3, 6, 4, 1.2f); g.DrawLine(p, 9, 12, 15, 12); g.DrawLine(p, 9, 16, 13, 16); break;
                case "copy": RR(g, p, 8.5f, 8.5f, 11.5f, 11.5f, 2.2f); Poly(g, p, false, 15.5f, 8.5f, 15.5f, 4, 4, 4, 4, 15.5f, 8.5f, 15.5f); break;
                case "more": g.FillEllipse(b, 4.4f, 10.4f, 3.2f, 3.2f); g.FillEllipse(b, 10.4f, 10.4f, 3.2f, 3.2f); g.FillEllipse(b, 16.4f, 10.4f, 3.2f, 3.2f); break;
                case "refresh":
                    g.DrawArc(p, 5, 5, 14, 14, 40, 290);
                    Poly(g, p, false, 18.6f, 3.8f, 18.1f, 8.5f, 13.5f, 8.2f); break;
                case "prev": Poly(g, p, false, 15, 5, 8, 12, 15, 19); break;
                case "next": Poly(g, p, false, 9, 5, 16, 12, 9, 19); break;
                case "trash":
                    g.DrawLine(p, 4, 7, 20, 7); Poly(g, p, false, 9, 7, 9, 4, 15, 4, 15, 7);
                    Poly(g, p, false, 6, 7, 7, 20, 17, 20, 18, 7); g.DrawLine(p, 10, 11, 10, 16); g.DrawLine(p, 14, 11, 14, 16); break;
                case "rename": Poly(g, p, true, 4, 20, 5, 15, 15.5f, 4.5f, 19.5f, 8.5f, 9, 19); g.DrawLine(p, 13.5f, 6.5f, 17.5f, 10.5f); break;
                case "brand":
                    g.DrawLine(p, 5, 9, 19, 9); Poly(g, p, false, 15, 5, 19, 9, 15, 13);
                    g.DrawLine(p, 19, 15, 5, 15); Poly(g, p, false, 9, 11, 5, 15, 9, 19); break;
                case "down": g.DrawLine(p, 12, 4, 12, 19); Poly(g, p, false, 6, 13, 12, 19, 18, 13); break;
                case "up": g.DrawLine(p, 12, 20, 12, 5); Poly(g, p, false, 6, 11, 12, 5, 18, 11); break;
                case "image":
                    RR(g, p, 3.5f, 5, 17, 14, 2.5f); g.DrawEllipse(p, 7.5f, 8.5f, 3, 3);
                    Poly(g, p, false, 3.5f, 17, 9.5f, 12.5f, 13.5f, 15.5f, 16, 13.5f, 20.5f, 17); break;
                case "doc": FileShape(g, p); g.DrawLine(p, 9, 13, 15, 13); g.DrawLine(p, 9, 16.5f, 13.5f, 16.5f); break;
                case "textfile": FileShape(g, p); g.DrawLine(p, 9, 11.5f, 15, 11.5f); g.DrawLine(p, 9, 14.5f, 15, 14.5f); g.DrawLine(p, 9, 17.5f, 12.5f, 17.5f); break;
                case "file": FileShape(g, p); break;
                case "note":
                    using (var gp = Theme.Round(new RectangleF(3.5f, 4.5f, 17, 12.5f), 3.5f)) g.DrawPath(p, gp);
                    Poly(g, p, false, 8, 17, 8, 20.5f, 12, 17); g.DrawLine(p, 8, 9, 16, 9); g.DrawLine(p, 8, 12.5f, 13.5f, 12.5f); break;
                case "video": RR(g, p, 3, 6, 13, 12, 2.5f); Poly(g, p, true, 16, 10.5f, 21, 7.5f, 21, 16.5f, 16, 13.5f); break;
                case "audio":
                    Poly(g, p, false, 9, 17, 9, 5.5f, 19, 3.5f, 19, 15); g.DrawEllipse(p, 4.5f, 14.5f, 4.5f, 4.5f); g.DrawEllipse(p, 14.5f, 12.5f, 4.5f, 4.5f); break;
                case "archive":
                    RR(g, p, 5, 3, 14, 18, 2.5f); g.DrawLine(p, 12, 3, 12, 5); g.DrawLine(p, 12, 7, 12, 9);
                    RR(g, p, 10.5f, 11, 3, 4, 0.8f); break;
                case "app": RR(g, p, 4, 4, 16, 16, 3.5f); Poly(g, p, false, 10, 9, 7, 12, 10, 15); Poly(g, p, false, 14, 9, 17, 12, 14, 15); break;
                case "check": Poly(g, p, false, 5, 12.5f, 10, 17, 19, 7); break;
                case "inbox":
                    Poly(g, p, true, 3, 13, 6.5f, 5, 17.5f, 5, 21, 13, 21, 19, 3, 19);
                    Poly(g, p, false, 3, 13, 8, 13, 9.8f, 15.8f, 14.2f, 15.8f, 16, 13, 21, 13); break;
                case "chevdown": Poly(g, p, false, 7, 10, 12, 15, 17, 10); break;
                case "close": g.DrawLine(p, 7, 7, 17, 17); g.DrawLine(p, 17, 7, 7, 17); break;
                case "gear":
                    g.DrawEllipse(p, 9, 9, 6, 6);
                    for (int i = 0; i < 8; i++)
                    {
                        double a = i * Math.PI / 4;
                        g.DrawLine(p, 12 + (float)Math.Cos(a) * 6.5f, 12 + (float)Math.Sin(a) * 6.5f, 12 + (float)Math.Cos(a) * 8.5f, 12 + (float)Math.Sin(a) * 8.5f);
                    }
                    g.DrawEllipse(p, 5.5f, 5.5f, 13, 13); break;
                default: FileShape(g, p); break;
            }
        }
        g.Restore(st);
    }

    static void FileShape(Graphics g, Pen p)
    {
        Poly(g, p, true, 13.5f, 3, 6.5f, 3, 5.5f, 4, 5.5f, 20, 6.5f, 21, 17.5f, 21, 18.5f, 20, 18.5f, 8);
        Poly(g, p, false, 13.5f, 3, 13.5f, 8, 18.5f, 8);
        g.DrawLine(p, 13.5f, 3, 18.5f, 8);
    }

    static void RR(Graphics g, Pen p, float x, float y, float w, float h, float r)
    {
        using (var gp = Theme.Round(new RectangleF(x, y, w, h), r)) g.DrawPath(p, gp);
    }

    static void Poly(Graphics g, Pen p, bool close, params float[] xy)
    {
        var pts = new PointF[xy.Length / 2];
        for (int i = 0; i < pts.Length; i++) pts[i] = new PointF(xy[i * 2], xy[i * 2 + 1]);
        if (close) g.DrawPolygon(p, pts); else g.DrawLines(p, pts);
    }

    // 品牌图标：青绿圆角方块内双向白箭头。
    public static void Brand(Graphics g, RectangleF r)
    {
        var st = g.Save();
        Theme.Smooth(g);
        using (var gp = Theme.Round(r, r.Width * 0.26f))
        using (var b = new LinearGradientBrush(r, Theme.Hex(0x12A08F), Theme.Accent, 60f))
            g.FillPath(b, gp);
        float pad = r.Width * 0.18f;
        Draw(g, "brand", new RectangleF(r.X + pad, r.Y + pad, r.Width - 2 * pad, r.Height - 2 * pad), Color.White, 2.6f);
        g.Restore(st);
    }

    // 类型图块：浅色底 + 彩色图标。
    public static void Tile(Graphics g, Rectangle r, string kind)
    {
        Color c = Theme.KindColor(kind);
        using (var gp = Theme.Round(r, r.Width * 0.24f))
        using (var b = new SolidBrush(Theme.Mix(Color.White, c, 0.13f))) g.FillPath(b, gp);
        float pad = r.Width * 0.22f;
        Draw(g, Theme.KindGlyph(kind), new RectangleF(r.X + pad, r.Y + pad, r.Width - 2 * pad, r.Height - 2 * pad), c, 1.9f);
    }
}
