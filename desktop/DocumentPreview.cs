// DocumentPreview.cs - .NET Framework 4.8 / C# 5, single file, no namespace.
// PDF first page via WinRT Windows.Data.Pdf; Office text via ZipArchive + XmlReader.
// Call from a worker thread (methods block synchronously). Throws on invalid input.
using System;
using System.Collections.Generic;
using System.Drawing;
using System.IO;
using System.IO.Compression;
using System.Text;
using System.Text.RegularExpressions;
using System.Xml;

public static class DocumentPreview
{
    public const long MaxFileBytes = 100L * 1024 * 1024;      // 100 MiB input
    public const int MaxRenderSide = 1500;                     // longest rendered edge
    public const long MaxEntryBytes = 32L * 1024 * 1024;       // per XML part, decompressed
    public const long MaxTotalBytes = 128L * 1024 * 1024;      // all parts, decompressed
    public const int MaxEntries = 20000;
    public const int MaxParts = 500;                           // slides / sheets read
    public const int MaxChars = 200000;                        // output text cap

    // ---------------- PDF ----------------
    public static Bitmap PdfFirstPage(string path) { return PdfPage(path, 0); }

    public static int PdfPageCount(string path)
    {
        byte[] data = ReadPdf(path);
        using (MemoryStream src = new MemoryStream(data, false))
        {
            Windows.Data.Pdf.PdfDocument doc = LoadPdf(src);
            return (int)doc.PageCount;
        }
    }

    // pageIndex 从 0 开始；文件读入内存后立即关闭句柄。
    public static Bitmap PdfPage(string path, int pageIndex)
    {
        byte[] data = ReadPdf(path);
        using (MemoryStream src = new MemoryStream(data, false))
        {
            Windows.Data.Pdf.PdfDocument doc = LoadPdf(src);
            if (doc.PageCount < 1) throw new InvalidDataException("PDF has no pages.");
            if (pageIndex < 0 || pageIndex >= doc.PageCount) throw new ArgumentOutOfRangeException("pageIndex");
            using (Windows.Data.Pdf.PdfPage page = doc.GetPage((uint)pageIndex))
                return Render(page);
        }
    }

    static byte[] ReadPdf(string path)
    {
        byte[] data = ReadInput(path);
        if (data.Length < 8 || data[0] != '%' || data[1] != 'P' || data[2] != 'D' || data[3] != 'F')
            throw new InvalidDataException("Not a PDF file.");
        return data;
    }

    static Windows.Data.Pdf.PdfDocument LoadPdf(MemoryStream src)
    {
        Windows.Storage.Streams.IRandomAccessStream ras =
            System.IO.WindowsRuntimeStreamExtensions.AsRandomAccessStream(src);
        return Wait(Windows.Data.Pdf.PdfDocument.LoadFromStreamAsync(ras));
    }

    static Bitmap Render(Windows.Data.Pdf.PdfPage page)
    {
        double w = page.Size.Width, h = page.Size.Height;
        if (!(w > 0) || !(h > 0)) throw new InvalidDataException("Invalid PDF page size.");
        double scale = Math.Min(MaxRenderSide / Math.Max(w, h), 2.0);
        uint dw = (uint)Math.Max(1, Math.Min(MaxRenderSide, Math.Round(w * scale)));
        uint dh = (uint)Math.Max(1, Math.Min(MaxRenderSide, Math.Round(h * scale)));

        Windows.Data.Pdf.PdfPageRenderOptions opt = new Windows.Data.Pdf.PdfPageRenderOptions();
        opt.DestinationWidth = dw;
        opt.DestinationHeight = dh;
        opt.BackgroundColor = Windows.UI.Color.FromArgb(255, 255, 255, 255);

        using (Windows.Storage.Streams.InMemoryRandomAccessStream outRas =
            new Windows.Storage.Streams.InMemoryRandomAccessStream())
        {
            WaitAction(page.RenderToStreamAsync(outRas, opt));
            outRas.Seek(0);
            using (Stream png = System.IO.WindowsRuntimeStreamExtensions.AsStreamForRead(outRas))
            using (MemoryStream ms = new MemoryStream())
            {
                png.CopyTo(ms);
                ms.Position = 0;
                using (Image img = Image.FromStream(ms))
                {
                    // Renderer may apply system DPI scaling; enforce the cap here.
                    int iw = img.Width, ih = img.Height;
                    double k = Math.Min(1.0, (double)MaxRenderSide / Math.Max(iw, ih));
                    int ow = Math.Max(1, (int)Math.Round(iw * k)), oh = Math.Max(1, (int)Math.Round(ih * k));
                    Bitmap bmp = new Bitmap(ow, oh, System.Drawing.Imaging.PixelFormat.Format32bppArgb);
                    try
                    {
                        using (Graphics g = Graphics.FromImage(bmp))
                        {
                            g.InterpolationMode = System.Drawing.Drawing2D.InterpolationMode.HighQualityBicubic;
                            g.Clear(Color.White);
                            g.DrawImage(img, 0, 0, ow, oh);
                        }
                    }
                    catch { bmp.Dispose(); throw; }
                    return bmp; // detached copy, streams can close
                }
            }
        }
    }

    static T Wait<T>(Windows.Foundation.IAsyncOperation<T> op)
    {
        System.Threading.Tasks.Task<T> t = System.WindowsRuntimeSystemExtensions.AsTask(op);
        try { return t.Result; }
        catch (AggregateException ex) { throw Unwrap(ex); }
    }

    static void WaitAction(Windows.Foundation.IAsyncAction op)
    {
        System.Threading.Tasks.Task t = System.WindowsRuntimeSystemExtensions.AsTask(op);
        try { t.Wait(); }
        catch (AggregateException ex) { throw Unwrap(ex); }
    }

    static Exception Unwrap(AggregateException ex)
    {
        Exception inner = ex.Flatten().InnerException ?? ex;
        return new InvalidDataException("PDF render failed: " + inner.Message, inner);
    }

    static byte[] ReadInput(string path)
    {
        FileInfo fi = CheckFile(path);
        using (FileStream fs = new FileStream(fi.FullName, FileMode.Open, FileAccess.Read, FileShare.Read))
        {
            long len = fs.Length;
            if (len <= 0) throw new InvalidDataException("File is empty.");
            if (len > MaxFileBytes) throw new InvalidDataException("File larger than 100 MiB.");
            byte[] buf = new byte[len];
            int off = 0;
            while (off < buf.Length)
            {
                int n = fs.Read(buf, off, buf.Length - off);
                if (n <= 0) throw new IOException("Unexpected end of file.");
                off += n;
            }
            return buf;
        }
    }

    static FileInfo CheckFile(string path)
    {
        if (string.IsNullOrWhiteSpace(path)) throw new ArgumentException("Path is empty.", "path");
        FileInfo fi = new FileInfo(path);
        if (!fi.Exists) throw new FileNotFoundException("File not found.", path);
        if (fi.Length <= 0) throw new InvalidDataException("File is empty.");
        if (fi.Length > MaxFileBytes) throw new InvalidDataException("File larger than 100 MiB.");
        return fi;
    }

    // ---------------- Office ----------------
    public static string OfficeText(string path)
    {
        FileInfo fi = CheckFile(path);
        string ext = fi.Extension.ToLowerInvariant();
        if (ext != ".docx" && ext != ".xlsx" && ext != ".pptx")
            throw new NotSupportedException("Only .docx, .xlsx, .pptx are supported.");

        using (FileStream fs = new FileStream(fi.FullName, FileMode.Open, FileAccess.Read, FileShare.Read))
        using (ZipArchive zip = new ZipArchive(fs, ZipArchiveMode.Read, false))
        {
            if (zip.Entries.Count > MaxEntries) throw new InvalidDataException("Too many archive entries.");
            Ctx c = new Ctx(zip);
            if (ext == ".docx") Docx(c);
            else if (ext == ".xlsx") Xlsx(c);
            else Pptx(c);
            return c.Result();
        }
    }

    sealed class Ctx
    {
        public readonly ZipArchive Zip;
        public readonly StringBuilder Sb = new StringBuilder();
        public long Total;
        public bool Full;
        public Ctx(ZipArchive z) { Zip = z; }

        public void Add(string s)
        {
            if (Full || string.IsNullOrEmpty(s)) return;
            int room = MaxChars - Sb.Length;
            if (s.Length >= room) { Sb.Append(s, 0, Math.Max(0, room)); Full = true; }
            else Sb.Append(s);
        }

        public void Line()
        {
            if (Sb.Length > 0 && Sb[Sb.Length - 1] != '\n') Add("\n");
        }

        public string Result()
        {
            string s = Regex.Replace(Sb.ToString(), "[ \t]+\n", "\n");
            s = Regex.Replace(s, "\n{3,}", "\n\n").Trim();
            if (Full) s += "\n…";
            return s;
        }
    }

    static ZipArchiveEntry Find(ZipArchive zip, string name)
    {
        foreach (ZipArchiveEntry e in zip.Entries)
            if (string.Equals(e.FullName.Replace('\\', '/'), name, StringComparison.OrdinalIgnoreCase)) return e;
        return null;
    }

    static List<KeyValuePair<int, ZipArchiveEntry>> Numbered(ZipArchive zip, string prefix)
    {
        Regex rx = new Regex("^" + Regex.Escape(prefix) + "(\\d{1,6})\\.xml$", RegexOptions.IgnoreCase);
        List<KeyValuePair<int, ZipArchiveEntry>> list = new List<KeyValuePair<int, ZipArchiveEntry>>();
        foreach (ZipArchiveEntry e in zip.Entries)
        {
            Match m = rx.Match(e.FullName.Replace('\\', '/'));
            if (m.Success) list.Add(new KeyValuePair<int, ZipArchiveEntry>(int.Parse(m.Groups[1].Value), e));
        }
        list.Sort(delegate(KeyValuePair<int, ZipArchiveEntry> a, KeyValuePair<int, ZipArchiveEntry> b) { return a.Key.CompareTo(b.Key); });
        if (list.Count > MaxParts) list.RemoveRange(MaxParts, list.Count - MaxParts);
        return list;
    }

    static XmlReader Open(Ctx c, ZipArchiveEntry e, out Stream raw)
    {
        if (e.Length > MaxEntryBytes) throw new InvalidDataException("Archive part too large: " + e.FullName);
        if (c.Total + e.Length > MaxTotalBytes) throw new InvalidDataException("Archive decompressed size too large.");
        raw = new LimitedStream(e.Open(), Math.Min(MaxEntryBytes, MaxTotalBytes - c.Total), c);
        XmlReaderSettings s = new XmlReaderSettings();
        s.DtdProcessing = DtdProcessing.Prohibit;
        s.XmlResolver = null;
        s.IgnoreComments = true;
        s.IgnoreProcessingInstructions = true;
        s.MaxCharactersFromEntities = 0;
        s.MaxCharactersInDocument = MaxEntryBytes;
        s.CloseInput = true;
        return XmlReader.Create(raw, s);
    }

    static void Docx(Ctx c)
    {
        ZipArchiveEntry e = Find(c.Zip, "word/document.xml");
        if (e == null) throw new InvalidDataException("word/document.xml missing.");
        Stream raw;
        using (XmlReader r = Open(c, e, out raw))
        {
            bool inText = false;
            while (!c.Full && r.Read())
            {
                if (r.NodeType == XmlNodeType.Element)
                {
                    string n = r.LocalName;
                    if (n == "t" && !r.IsEmptyElement) inText = true;
                    else if (n == "tab") c.Add("\t");
                    else if (n == "br" || n == "cr") c.Add("\n");
                    else if (n == "tc" && !r.IsEmptyElement) { }
                }
                else if (r.NodeType == XmlNodeType.EndElement)
                {
                    string n = r.LocalName;
                    if (n == "t") inText = false;
                    else if (n == "p") c.Line();
                    else if (n == "tc") c.Add("\t");
                    else if (n == "tr") c.Line();
                    else if (n == "tbl") c.Add("\n");
                }
                else if (inText && (r.NodeType == XmlNodeType.Text || r.NodeType == XmlNodeType.SignificantWhitespace || r.NodeType == XmlNodeType.Whitespace))
                    c.Add(r.Value);
            }
        }
    }

    static void Pptx(Ctx c)
    {
        List<KeyValuePair<int, ZipArchiveEntry>> slides = Numbered(c.Zip, "ppt/slides/slide");
        if (slides.Count == 0) throw new InvalidDataException("No slides found.");
        foreach (KeyValuePair<int, ZipArchiveEntry> kv in slides)
        {
            if (c.Full) break;
            c.Line();
            c.Add("[Slide " + kv.Key + "]\n");
            Stream raw;
            using (XmlReader r = Open(c, kv.Value, out raw))
            {
                bool inText = false;
                while (!c.Full && r.Read())
                {
                    if (r.NodeType == XmlNodeType.Element)
                    {
                        if (r.LocalName == "t" && !r.IsEmptyElement) inText = true;
                        else if (r.LocalName == "br") c.Add("\n");
                    }
                    else if (r.NodeType == XmlNodeType.EndElement)
                    {
                        if (r.LocalName == "t") inText = false;
                        else if (r.LocalName == "p") c.Line();
                        else if (r.LocalName == "tc") c.Add("\t");
                    }
                    else if (inText && (r.NodeType == XmlNodeType.Text || r.NodeType == XmlNodeType.SignificantWhitespace || r.NodeType == XmlNodeType.Whitespace))
                        c.Add(r.Value);
                }
            }
            c.Add("\n");
        }
    }

    static void Xlsx(Ctx c)
    {
        List<string> shared = new List<string>();
        ZipArchiveEntry sse = Find(c.Zip, "xl/sharedStrings.xml");
        if (sse != null)
        {
            Stream raw;
            using (XmlReader r = Open(c, sse, out raw))
            {
                StringBuilder cur = null; bool inT = false, inRph = false; long chars = 0;
                while (r.Read())
                {
                    if (r.NodeType == XmlNodeType.Element)
                    {
                        if (r.LocalName == "si") { cur = new StringBuilder(); if (r.IsEmptyElement) { shared.Add(""); cur = null; } }
                        else if (r.LocalName == "rPh" && !r.IsEmptyElement) inRph = true;
                        else if (r.LocalName == "t" && !r.IsEmptyElement) inT = true;
                    }
                    else if (r.NodeType == XmlNodeType.EndElement)
                    {
                        if (r.LocalName == "si" && cur != null) { shared.Add(cur.ToString()); cur = null; }
                        else if (r.LocalName == "rPh") inRph = false;
                        else if (r.LocalName == "t") inT = false;
                    }
                    else if (inT && !inRph && cur != null && chars < MaxChars * 4L &&
                        (r.NodeType == XmlNodeType.Text || r.NodeType == XmlNodeType.SignificantWhitespace || r.NodeType == XmlNodeType.Whitespace))
                    {
                        cur.Append(r.Value); chars += r.Value.Length;
                    }
                }
            }
        }

        List<KeyValuePair<int, ZipArchiveEntry>> sheets = Numbered(c.Zip, "xl/worksheets/sheet");
        if (sheets.Count == 0) throw new InvalidDataException("No worksheets found.");
        foreach (KeyValuePair<int, ZipArchiveEntry> kv in sheets)
        {
            if (c.Full) break;
            c.Line();
            c.Add("[Sheet " + kv.Key + "]\n");
            Stream raw;
            using (XmlReader r = Open(c, kv.Value, out raw))
            {
                string type = null; bool inV = false, inIs = false, firstCell = true;
                StringBuilder val = new StringBuilder();
                while (!c.Full && r.Read())
                {
                    if (r.NodeType == XmlNodeType.Element)
                    {
                        string n = r.LocalName;
                        if (n == "row") { firstCell = true; if (r.IsEmptyElement) c.Line(); }
                        else if (n == "c") { type = r.GetAttribute("t"); val.Length = 0; if (r.IsEmptyElement) { if (!firstCell) c.Add("\t"); firstCell = false; } }
                        else if ((n == "v") && !r.IsEmptyElement) inV = true;
                        else if (n == "is" && !r.IsEmptyElement) inIs = true;
                        else if (n == "t" && inIs && !r.IsEmptyElement) inV = true;
                    }
                    else if (r.NodeType == XmlNodeType.EndElement)
                    {
                        string n = r.LocalName;
                        if (n == "v" || (n == "t" && inIs)) inV = false;
                        else if (n == "is") inIs = false;
                        else if (n == "c")
                        {
                            string s = val.ToString();
                            if (type == "s")
                            {
                                int i;
                                s = int.TryParse(s, out i) && i >= 0 && i < shared.Count ? shared[i] : "";
                            }
                            else if (type == "b") s = s == "1" ? "TRUE" : (s == "0" ? "FALSE" : s);
                            if (!firstCell) c.Add("\t");
                            c.Add(s.Replace("\r", " ").Replace("\n", " ").Replace("\t", " "));
                            firstCell = false;
                        }
                        else if (n == "row") c.Add("\n");
                    }
                    else if (inV && val.Length < 32768 && (r.NodeType == XmlNodeType.Text || r.NodeType == XmlNodeType.SignificantWhitespace || r.NodeType == XmlNodeType.Whitespace))
                        val.Append(r.Value);
                }
            }
            c.Add("\n");
        }
    }

    // Counts real decompressed bytes (entry headers can lie) and enforces limits.
    sealed class LimitedStream : Stream
    {
        readonly Stream inner; readonly long limit; readonly Ctx ctx; long read;
        public LimitedStream(Stream s, long limit, Ctx ctx) { inner = s; this.limit = limit; this.ctx = ctx; }
        public override int Read(byte[] buffer, int offset, int count)
        {
            int n = inner.Read(buffer, offset, count);
            read += n; ctx.Total += n;
            if (read > limit || ctx.Total > MaxTotalBytes) throw new InvalidDataException("Archive decompressed size limit exceeded.");
            return n;
        }
        public override bool CanRead { get { return true; } }
        public override bool CanSeek { get { return false; } }
        public override bool CanWrite { get { return false; } }
        public override long Length { get { throw new NotSupportedException(); } }
        public override long Position { get { return read; } set { throw new NotSupportedException(); } }
        public override void Flush() { }
        public override long Seek(long o, SeekOrigin so) { throw new NotSupportedException(); }
        public override void SetLength(long v) { throw new NotSupportedException(); }
        public override void Write(byte[] b, int o, int c) { throw new NotSupportedException(); }
        protected override void Dispose(bool disposing) { if (disposing) inner.Dispose(); base.Dispose(disposing); }
    }
}
