using System;
using System.Collections.Generic;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using System.IO;
using System.Text;
using System.Threading;
using System.Windows.Forms;

public sealed partial class PanelWindow
{
    // ---------- 缩略图：后台生成，内存缓存，最多 300 张 ----------
    readonly Dictionary<string, Image> thumbs = new Dictionary<string, Image>(StringComparer.OrdinalIgnoreCase);
    readonly HashSet<string> thumbPending = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
    const long MaxThumbSource = 25L << 20;

    Image Thumb(TransferEntry x, string kind)
    {
        if (kind != "image" || string.IsNullOrEmpty(x.Path)) return null;
        string key = x.Path + "|" + x.Size;
        Image im;
        if (thumbs.TryGetValue(key, out im)) return im;
        if (thumbPending.Contains(key) || thumbPending.Count > 8) return null;
        thumbPending.Add(key);
        string path = x.Path; int px = S(80);
        if (headless) { StoreThumb(key, MakeThumb(path, px)); return thumbs.TryGetValue(key, out im) ? im : null; }
        ThreadPool.QueueUserWorkItem(delegate
        {
            Image t = MakeThumb(path, px);
            try { BeginInvoke((MethodInvoker)delegate { StoreThumb(key, t); list.Invalidate(); }); }
            catch (Exception) { if (t != null) t.Dispose(); }
        });
        return null;
    }

    void StoreThumb(string key, Image t)
    {
        thumbPending.Remove(key);
        if (IsDisposed) { if (t != null) t.Dispose(); return; }
        if (thumbs.Count >= 300) { foreach (var v in thumbs.Values) if (v != null) v.Dispose(); thumbs.Clear(); }
        thumbs[key] = t; // null 也缓存，避免反复尝试
    }

    internal static Image MakeThumb(string path, int px)
    {
        try
        {
            var fi = new FileInfo(path);
            if (!fi.Exists || fi.Length > MaxThumbSource) return null;
            byte[] data = ReadShared(path, fi.Length);
            using (var ms = new MemoryStream(data))
            using (var src = Image.FromStream(ms, false, false))
            {
                double f = Math.Max((double)px / src.Width, (double)px / src.Height);
                f = Math.Min(1.0, f);
                int w = Math.Max(1, (int)(src.Width * f)), h = Math.Max(1, (int)(src.Height * f));
                var bmp = new Bitmap(w, h, PixelFormat.Format32bppArgb);
                using (var g = Graphics.FromImage(bmp)) { g.InterpolationMode = InterpolationMode.HighQualityBicubic; g.DrawImage(src, 0, 0, w, h); }
                return bmp;
            }
        }
        catch (Exception) { return null; }
    }

    // ---------- 历史 ----------
    bool linkOnline; string linkText;

    // 顶栏连接状态：在线/离线、上次联系、待收数；文本不变时不重绘，不打断输入。
    internal void RefreshLink()
    {
        bool on; DateTime? last; int pend;
        try { on = api.PhoneOnline; last = api.LastContact; pend = api.PendingCount; } catch (Exception) { return; }
        string t = on ? "手机在线" : last == null ? "手机未连接" : "手机离线 · 上次联系 " + TimeText((long)(last.Value.ToUniversalTime() - new DateTime(1970, 1, 1, 0, 0, 0, DateTimeKind.Utc)).TotalMilliseconds);
        if (pend > 0) t += " · 待收 " + pend;
        if (t == linkText && on == linkOnline) return;
        linkText = t; linkOnline = on; linkLabel.Text = t;
        LayoutAll(); top.Invalidate();
    }

    internal void RefreshHistory(bool force)
    {
        long rev;
        try { rev = api.Revision; } catch (Exception) { return; }
        if (!force && rev == lastRev) return;
        lastRev = rev;
        TransferEntry[] e;
        try { e = api.Entries(); } catch (Exception ex) { SetStatus("读取历史失败：" + ex.Message); return; }
        all = e ?? new TransferEntry[0];
        string newest = null;
        foreach (var x in all) if (x.Incoming) { newest = x.Id; break; }
        bool jump = newest != null && newestIncoming != null && newest != newestIncoming;
        newestIncoming = newest;
        chat.SetEntries(all);
        if (!folderMode && current != null)
        {
            TransferEntry now = null;
            foreach (var x in all) if (x.Id == current.Id) { now = x; break; }
            if (now == null || now.Revoked) { if (previewOpen) ClosePreview(); }
            else { now.Path = now.Path ?? current.Path; current = now; }
        }
        if (jump && !folderMode) SetStatus("收到新内容");
    }

    void ApplyFilter()
    {
        string keep = current != null ? current.Id : null;
        TransferEntry[] src = folderMode ? files : all;
        string q = search.Box.Text.Trim();
        int f = filterIndex;
        list.BeginUpdate();
        list.Items.Clear();
        foreach (var x in src)
        {
            if (q.Length > 0 && (x.Name ?? "").IndexOf(q, StringComparison.OrdinalIgnoreCase) < 0) continue;
            if (folderMode)
            {
                string kd = FolderKind(x.Name);
                if (f == 1 && kd != "image") continue;
                if (f == 2 && kd != "doc") continue;
                if (f == 3 && kd != "text") continue;
                if (f == 4 && kd != "file") continue;
            }
            else
            {
                if (f == 1 && !x.Incoming) continue;
                if (f == 2 && x.Incoming) continue;
                if (f == 3 && x.Kind != "text") continue;
                if (f == 4 && x.Kind != "image") continue;
                if (f == 5 && x.Kind != "file") continue;
            }
            list.Items.Add(x);
        }
        list.EndUpdate();
        string unit = folderMode ? " 个文件" : " 条记录";
        countLabel.Text = list.Items.Count == src.Length ? "共 " + src.Length + unit : "筛选出 " + list.Items.Count + " / " + src.Length + unit;
        bool empty = list.Items.Count == 0;
        listEmpty.Visible = empty;
        if (empty)
        {
            if (src.Length > 0) listEmpty.Set(null, "没有匹配的内容", "换个关键词或筛选条件试试");
            else if (folderMode) listEmpty.Set(null, "主文件夹还是空的", "手机发来的文件会保存在这里");
            else listEmpty.Set(null, "还没有传输记录", "拖入文件、输入文字，或在手机上分享到随传");
            listEmpty.Glyph = folderMode ? "inbox" : "brand";
        }
        int sel = -1;
        for (int i = 0; i < list.Items.Count && keep != null; i++) if (((TransferEntry)list.Items[i]).Id == keep) { sel = i; break; }
        if (sel >= 0) { if (list.SelectedIndex != sel) list.SelectedIndex = sel; }
        else if (list.Items.Count > 0) list.SelectedIndex = 0;
        else ShowPreview(null);
    }

    // ---------- 传输记录 / 主文件夹 切换 ----------
    internal void SetMode(bool folder)
    {
        folderMode = folder;
        if (seg.Selected != (folder ? 1 : 0)) { seg.Selected = folder ? 1 : 0; return; }
        btnRefresh.Visible = folder;
        string[] items = folder ? FolderFilters : HistFilters;
        filterMenu.Items.Clear();
        for (int i = 0; i < items.Length; i++)
        {
            int idx = i;
            var mi = new ToolStripMenuItem(items[i], null, delegate { SetFilter(idx); });
            filterMenu.Items.Add(mi);
        }
        SetFilter(0, false);
        current = null;
        previewOpen = false;
        if (folder) RefreshFolderList(true); else { ShowPreview(null); chat.SetEntries(all); }
        LayoutAll();
    }

    void SetFilter(int i) { SetFilter(i, true); }
    void SetFilter(int i, bool apply)
    {
        filterIndex = i;
        string[] items = folderMode ? FolderFilters : HistFilters;
        btnFilter.Text = i == 0 ? "全部" : items[i];
        btnFilter.Kind = i == 0 ? BtnKind.Secondary : BtnKind.Secondary;
        for (int j = 0; j < filterMenu.Items.Count; j++) ((ToolStripMenuItem)filterMenu.Items[j]).Checked = j == i;
        LayoutAll();
        if (apply) ApplyFilter();
    }

    internal void RefreshFolderList(bool force)
    {
        string dir;
        try { dir = api.MainFolder; } catch (Exception) { return; }
        FileInfo[] fs;
        try { fs = FileOps.List(dir); } catch (Exception ex) { SetStatus("读取主文件夹失败：" + ex.Message); return; }
        var sb = new StringBuilder(dir);
        foreach (var f in fs) sb.Append('|').Append(f.Name).Append(f.Length).Append(f.LastWriteTimeUtc.Ticks);
        string stamp = sb.ToString();
        if (!force && stamp == folderStamp) return;
        folderStamp = stamp;
        var r = new TransferEntry[fs.Length];
        for (int i = 0; i < fs.Length; i++)
            r[i] = new TransferEntry { Id = fs[i].FullName, Name = fs[i].Name, Path = fs[i].FullName, Size = fs[i].Length, Incoming = true,
                Kind = FolderKind(fs[i].Name) == "image" ? "image" : FolderKind(fs[i].Name) == "text" ? "text" : "file",
                Time = (long)(fs[i].LastWriteTimeUtc - new DateTime(1970, 1, 1, 0, 0, 0, DateTimeKind.Utc)).TotalMilliseconds };
        files = r;
        if (folderMode) ApplyFilter();
    }

    internal static string FolderKind(string name)
    {
        string ext = (Path.GetExtension(name ?? "") ?? "").ToLowerInvariant();
        if (Bridge.IsImageExt(ext)) return "image";
        if (ext == ".pdf" || ext == ".docx" || ext == ".xlsx" || ext == ".pptx" || ext == ".doc" || ext == ".xls" || ext == ".ppt" || ext == ".rtf") return "doc";
        if (IsTextExt(ext)) return "text";
        return "file";
    }

    // ---------- 预览 ----------
    internal const int MaxPreviewText = 200000;
    internal const long MaxPreviewTextBytes = 1 << 20;
    internal const long MaxPreviewImageBytes = 40L << 20;
    internal const int MaxPreviewPixels = 1600;

    void ShowPreview(TransferEntry x) { ShowPreview(x, 0); }

    void ShowPreview(TransferEntry x, int page)
    {
        bool keepPage = x != null && x == current && pdfCount > 1 && Theme.On(picture);
        int gen = ++previewGen;
        current = x;
        headerKind = x == null ? null : EntryKind(x);
        if (!keepPage) ClearPicture();
        textView.Text = "";
        textView.Visible = false;
        if (!keepPage) { picture.Visible = false; pager.Visible = false; }
        btnCopy.Enabled = false;
        UpdateActions();
        right.Invalidate();
        if (x == null)
        {
            pvName.Text = folderMode ? "未选择文件" : "未选择记录";
            pvMeta.Text = folderMode ? "从左侧选择一个文件" : "从左侧选择一条记录";
            card.Set(null, folderMode ? "选择文件即可预览" : "随传已就绪", folderMode ? "图片、PDF、文档和文本都能直接在这里查看" : "拖入文件或在下方输入文字，发到已配对的手机");
            card.Brand = !folderMode; card.Glyph = folderMode ? "inbox" : null;
            card.Visible = true; card.Invalidate(); LayoutStage();
            return;
        }
        pvName.Text = x.Name;
        string kn = Theme.KindName(headerKind);
        pvMeta.Text = (folderMode ? "主文件夹" : x.Incoming ? "从手机收到" : "发往手机") + " · " + kn + (headerKind == "note" ? "" : " · " + SizeText(x.Size)) + " · " + TimeText(x.Time) + (x.Incoming || folderMode ? "" : x.Acked ? " · 手机已保存" : x.SourceChanged ? " · 原文件已变更，手机将无法下载" : " · 等待手机确认");
        baseMeta = pvMeta.Text;
        tip.SetToolTip(pvName, MaskPath(x.Path));
        if (!keepPage) { card.Set(headerKind, "正在加载预览…", ""); card.Visible = true; }
        else pager.Label.Text = "加载中…";
        string path = x.Path, kind = x.Kind;
        ThreadPool.QueueUserWorkItem(delegate
        {
            object result;
            lock (previewLock)
            {
                if (gen != previewGen || IsDisposed) return;
                result = LoadPreview(path, kind, page);
            }
            if (IsDisposed || headless && !IsHandleCreated) { DisposeResult(result); return; }
            try { BeginInvoke((MethodInvoker)delegate { ApplyPreview(gen, result); }); }
            catch (Exception) { DisposeResult(result); }
        });
    }

    static string MaskPath(string p) { return p ?? ""; }

    static void DisposeResult(object o)
    {
        var i = o as Image; if (i != null) i.Dispose();
        var p = o as PdfView; if (p != null && p.Page != null) p.Page.Dispose();
    }

    internal sealed class PdfView { public Bitmap Page; public int Index, Count; }
    internal sealed class FileCard { public string Type, Info; }

    internal static object LoadPreview(string path, string kind) { return LoadPreview(path, kind, 0); }

    // 后台线程：只读打开、读完即关闭，不锁文件，不执行任何内容。
    internal static object LoadPreview(string path, string kind, int page)
    {
        try
        {
            if (string.IsNullOrEmpty(path) || !File.Exists(path)) return "文件已不存在或已被移动";
            var fi = new FileInfo(path);
            string ext = fi.Extension.ToLowerInvariant();
            if (ext == ".pdf" || ext == ".docx" || ext == ".xlsx" || ext == ".pptx")
            {
                if (fi.Length > DocumentPreview.MaxFileBytes) return "文档超过 100 MiB，请直接打开查看";
                try
                {
                    if (ext == ".pdf")
                    {
                        int n = DocumentPreview.PdfPageCount(path);
                        int i = Math.Max(0, Math.Min(page, n - 1));
                        return new PdfView { Page = DocumentPreview.PdfPage(path, i), Index = i, Count = n };
                    }
                    string body = DocumentPreview.OfficeText(path);
                    if (string.IsNullOrWhiteSpace(body)) return MakeCard(fi, "文档（无可预览文字）");
                    return new string[] { body, body.Length >= MaxPreviewText ? "1" : "0", "文档文字预览" };
                }
                catch (Exception) { return MakeCard(fi, "文档（无法内嵌预览，可能已加密或损坏）"); }
            }
            if (kind == "image" || Bridge.IsImageExt(fi.Extension))
            {
                if (fi.Length > MaxPreviewImageBytes) return "图片过大，不预览（" + SizeText(fi.Length) + "）";
                byte[] data = ReadShared(path, fi.Length);
                using (var ms = new MemoryStream(data))
                using (var src = Image.FromStream(ms, false, false))
                {
                    double f = Math.Min(1.0, (double)MaxPreviewPixels / Math.Max(src.Width, src.Height));
                    int w = Math.Max(1, (int)(src.Width * f)), h = Math.Max(1, (int)(src.Height * f));
                    var bmp = new Bitmap(w, h, PixelFormat.Format32bppArgb);
                    using (var g = Graphics.FromImage(bmp)) { g.InterpolationMode = InterpolationMode.HighQualityBicubic; g.DrawImage(src, 0, 0, w, h); }
                    return bmp;
                }
            }
            if (kind == "text" || IsTextExt(fi.Extension))
            {
                long n = Math.Min(fi.Length, MaxPreviewTextBytes);
                string s = DecodeText(ReadShared(path, n), fi.Length > n);
                bool cut = fi.Length > n || s.Length > MaxPreviewText;
                if (s.Length > MaxPreviewText) s = s.Substring(0, MaxPreviewText);
                return new string[] { s, cut ? "1" : "0" };
            }
            return MakeCard(fi, null);
        }
        catch (Exception ex) { return "无法预览：" + ex.Message; }
    }

    static FileCard MakeCard(FileInfo fi, string type)
    {
        string ext = fi.Extension.ToLowerInvariant();
        if (type == null)
        {
            if (Array.IndexOf(new[] { ".mp4", ".mkv", ".mov", ".avi", ".wmv", ".webm", ".flv", ".m4v", ".3gp" }, ext) >= 0) type = "视频";
            else if (Array.IndexOf(new[] { ".mp3", ".wav", ".flac", ".aac", ".m4a", ".ogg", ".wma", ".amr", ".opus" }, ext) >= 0) type = "音频";
            else if (Array.IndexOf(new[] { ".zip", ".rar", ".7z", ".tar", ".gz", ".bz2", ".xz", ".tgz" }, ext) >= 0) type = "压缩包";
            else if (ext == ".apk") type = "安卓安装包";
            else if (FileOps.IsDangerous(fi.Name)) type = "程序或脚本（打开前会确认）";
            else if (ext == ".doc" || ext == ".xls" || ext == ".ppt" || ext == ".rtf") type = "旧版 Office 文档";
            else type = ext.Length > 1 ? ext.Substring(1).ToUpperInvariant() + " 文件" : "文件";
        }
        return new FileCard { Type = type, Info = "大小 " + SizeText(fi.Length) + " · 修改于 " + fi.LastWriteTime.ToString("yyyy-MM-dd HH:mm") + "\r\n此类型不能在随传内预览，可用默认程序打开" };
    }

    static byte[] ReadShared(string path, long max)
    {
        using (var fs = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete))
        {
            var buf = new byte[(int)Math.Min(max, fs.Length)];
            int off = 0, r;
            while (off < buf.Length && (r = fs.Read(buf, off, buf.Length - off)) > 0) off += r;
            if (off < buf.Length) Array.Resize(ref buf, off);
            return buf;
        }
    }

    internal static string DecodeText(byte[] b, bool truncated = false)
    {
        if (b.Length >= 2 && b[0] == 0xFF && b[1] == 0xFE) return DecodePrefix(b, 2, Encoding.Unicode, truncated);
        if (b.Length >= 2 && b[0] == 0xFE && b[1] == 0xFF) return DecodePrefix(b, 2, Encoding.BigEndianUnicode, truncated);
        if (b.Length >= 3 && b[0] == 0xEF && b[1] == 0xBB && b[2] == 0xBF) return DecodePrefix(b, 3, Encoding.UTF8, truncated);
        try { return DecodePrefix(b, 0, new UTF8Encoding(false, true), truncated); }
        catch (DecoderFallbackException) {
            var gb = Encoding.GetEncoding(54936, EncoderFallback.ExceptionFallback, DecoderFallback.ExceptionFallback);
            try { return DecodePrefix(b, 0, gb, truncated); }
            catch (DecoderFallbackException) { return DecodePrefix(b, 0, Encoding.UTF8, truncated); }
        }
    }

    // A preview may stop in the middle of a character. Leave its pending bytes in the decoder.
    static string DecodePrefix(byte[] b, int start, Encoding encoding, bool truncated)
    {
        if (!truncated) return encoding.GetString(b, start, b.Length - start);
        var chars = new char[encoding.GetMaxCharCount(b.Length - start)];
        int count = encoding.GetDecoder().GetChars(b, start, b.Length - start, chars, 0, false);
        return new string(chars, 0, count);
    }

    static readonly string[] TextExts = { ".txt", ".md", ".json", ".xml", ".csv", ".log", ".ini", ".yaml", ".yml", ".cs", ".java", ".py", ".js", ".ts", ".html", ".htm", ".css", ".sql", ".sh", ".ps1", ".bat", ".c", ".cpp", ".h", ".go", ".rs" };
    internal static bool IsTextExt(string ext) { return Array.IndexOf(TextExts, (ext ?? "").ToLowerInvariant()) >= 0; }

    void ApplyPreview(int gen, object result)
    {
        if (gen != previewGen || IsDisposed) { DisposeResult(result); return; }
        var img = result as Image;
        var txt = result as string[];
        var pdf = result as PdfView;
        var fc = result as FileCard;
        pager.Visible = false; pdfCount = 0;
        card.Visible = false; textView.Visible = false;
        if (pdf != null)
        {
            ClearPicture();
            picture.Image = pdf.Page; picture.Visible = true;
            pdfPage = pdf.Index; pdfCount = pdf.Count;
            pvMeta.Text = baseMeta + " · 共 " + pdf.Count + " 页";
            pager.Label.Text = "第 " + (pdf.Index + 1) + " / " + pdf.Count + " 页";
            pager.Prev.Enabled = pdf.Index > 0; pager.Next.Enabled = pdf.Index < pdf.Count - 1;
            pager.Visible = pdf.Count > 1;
        }
        else if (img != null) { ClearPicture(); picture.Image = img; picture.Visible = true; }
        else if (txt != null)
        {
            ClearPicture(); picture.Visible = false;
            textView.Text = txt[0].Replace("\r\n", "\n").Replace("\n", "\r\n");
            textView.Visible = true; btnCopy.Enabled = true;
            if (txt.Length > 2) pvMeta.Text += " · " + txt[2];
            if (txt[1] == "1") pvMeta.Text += " · 仅显示开头";
        }
        else if (fc != null)
        {
            ClearPicture(); picture.Visible = false;
            card.Set(headerKind, fc.Type, fc.Info);
            card.Action.Visible = true; card.Visible = true; card.PerformLayout();
        }
        else
        {
            ClearPicture(); picture.Visible = false;
            card.Set(headerKind, result as string ?? "", ""); card.Visible = true;
        }
        LayoutStage();
        UpdateActions();
    }

    void GoPage(int i)
    {
        if (current == null || pdfCount <= 1 || i < 0 || i >= pdfCount) return;
        pager.Prev.Enabled = pager.Next.Enabled = false;
        ShowPreview(current, i);
    }

    void ClearPicture() { var old = picture.Image; picture.Image = null; if (old != null) old.Dispose(); }
}
