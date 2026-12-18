using System;
using System.Collections.Generic;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.IO;
using System.Text;
using System.Threading;
using System.Windows.Forms;

// 随传 0.6 聊天流：收发记录按时间升序排列，最新在底部；文字是可选中的气泡，图片和文件是卡片。
// 只显示本机记录（Bridge.Entries），不读取剪贴板，不执行任何文件。
sealed class ChatView : Panel
{
    internal const int MaxShown = 300;
    internal const int MaxBubbleText = 20000;
    readonly float k;
    internal readonly Font FText, FSmall, FName;
    readonly Dictionary<string, ChatItem> items = new Dictionary<string, ChatItem>();
    readonly List<ChatItem> order = new List<ChatItem>();
    readonly List<Label> stamps = new List<Label>();
    internal readonly HashSet<string> Sel = new HashSet<string>();
    readonly Dictionary<string, Image> thumbs = new Dictionary<string, Image>();
    readonly HashSet<string> thumbPending = new HashSet<string>();
    readonly Dictionary<string, string> texts = new Dictionary<string, string>();
    readonly EmptyView empty;
    string anchor;
    internal bool Sync;                         // 测试：同步生成缩略图
    internal ContextMenuStrip ItemMenu;
    internal TextBox MenuBox;                   // 打开菜单时所在的文字气泡
    public event EventHandler<ChatEventArgs> Activate;
    public event EventHandler SelectionChanged;

    public ChatView(float k, Font text, Font small, Font name)
    {
        this.k = k; FText = text; FSmall = small; FName = name;
        AutoScroll = true; BackColor = Theme.Bg; DoubleBuffered = true;
        empty = new EmptyView { Font = small, BackColor = Theme.Bg, Visible = false };
        empty.Set(null, "还没有消息", "在下方输入文字、粘贴截图或拖入文件，发到已配对的手机");
        empty.Brand = true;
        Controls.Add(empty);
        MouseDown += delegate { Focus(); if (ModifierKeys == Keys.None) ClearSel(); };
    }

    internal int S(int v) { return (int)Math.Round(v * k); }
    internal int Count { get { return order.Count; } }
    internal bool EmptyShown { get { return Theme.On(empty); } }
    internal IList<ChatItem> Items { get { return order; } }

    // 选中的记录，按时间升序。
    internal TransferEntry[] Selected()
    {
        var r = new List<TransferEntry>();
        foreach (var it in order) if (Sel.Contains(it.E.Id)) r.Add(it.E);
        return r.ToArray();
    }

    internal void ClearSel() { if (Sel.Count == 0) return; Sel.Clear(); anchor = null; Repaint(); }

    internal void SelectAll() { foreach (var it in order) Sel.Add(it.E.Id); Repaint(); }

    void Repaint() { foreach (var it in order) it.Invalidate(); var h = SelectionChanged; if (h != null) h(this, EventArgs.Empty); }

    // 普通点击单选，Ctrl 切换，Shift 连选。
    internal void Pick(ChatItem it, Keys mods)
    {
        string id = it.E.Id;
        if ((mods & Keys.Shift) != 0 && anchor != null)
        {
            int a = order.FindIndex(delegate(ChatItem c) { return c.E.Id == anchor; }), b = order.IndexOf(it);
            if (a >= 0 && b >= 0) { if ((mods & Keys.Control) == 0) Sel.Clear(); for (int i = Math.Min(a, b); i <= Math.Max(a, b); i++) Sel.Add(order[i].E.Id); Repaint(); return; }
        }
        if ((mods & Keys.Control) != 0) { if (!Sel.Remove(id)) Sel.Add(id); }
        else { Sel.Clear(); Sel.Add(id); }
        anchor = id;
        Repaint();
    }

    // 右键：未选中的条目改为只选它。
    internal void PickForMenu(ChatItem it) { if (!Sel.Contains(it.E.Id)) { Sel.Clear(); Sel.Add(it.E.Id); anchor = it.E.Id; Repaint(); } }

    internal void Open(ChatItem it) { var h = Activate; if (h != null) h(this, new ChatEventArgs(it.E)); }

    // 用最新的记录（最新在前）更新聊天流；保留已有控件与滚动位置，新消息到达时滚到底部。
    internal bool SetEntries(TransferEntry[] newestFirst)
    {
        var want = new List<TransferEntry>();
        for (int i = 0; i < newestFirst.Length && want.Count < MaxShown; i++) want.Add(newestFirst[i]);
        want.Reverse();
        bool atBottom = order.Count == 0 || VerticalScroll.Value + ClientSize.Height >= DisplayHeight() - S(24);
        string oldLast = order.Count > 0 ? order[order.Count - 1].E.Id : null;
        var keep = new HashSet<string>();
        foreach (var e in want) keep.Add(e.Id);
        foreach (var it in new List<ChatItem>(order))
            if (!keep.Contains(it.E.Id)) { order.Remove(it); items.Remove(it.E.Id); Sel.Remove(it.E.Id); Controls.Remove(it); it.Dispose(); }
        SuspendLayout();
        var next = new List<ChatItem>();
        foreach (var e in want)
        {
            ChatItem it;
            if (items.TryGetValue(e.Id, out it)) it.Update(e);
            else { it = new ChatItem(this, e); items[e.Id] = it; Controls.Add(it); }
            next.Add(it);
        }
        order.Clear(); order.AddRange(next);
        ResumeLayout(false);
        Relayout();
        string newLast = order.Count > 0 ? order[order.Count - 1].E.Id : null;
        bool arrived = newLast != null && newLast != oldLast;
        if (arrived || atBottom) ScrollBottom();
        return arrived && oldLast != null;
    }

    int contentH;
    int DisplayHeight() { return Math.Max(contentH, ClientSize.Height); }

    internal void ScrollBottom()
    {
        if (order.Count == 0) return;
        ScrollControlIntoView(order[order.Count - 1]);
        AutoScrollPosition = new Point(0, Math.Max(0, contentH - ClientSize.Height));
    }

    protected override void OnResize(EventArgs e) { base.OnResize(e); Relayout(); }

    bool laying, again;
    internal int RelayoutCount;   // 测试：实际排版次数

    // 手工排版：时间分隔（间隔超过 5 分钟）+ 气泡行。
    // 设置子控件位置、滚动范围或移除控件会同步触发 OnResize（滚动条出现/消失），因此禁止重入：
    // 排版中再次请求只记一次，当前一轮结束后再排；遍历使用快照，避免“集合已修改”。
    internal void Relayout()
    {
        if (IsDisposed || Disposing) return;
        if (laying) { again = true; return; }
        laying = true;
        try
        {
            for (int round = 0; round < 3; round++)
            {
                again = false;
                DoRelayout();
                if (!again || IsDisposed) break;
            }
        }
        finally { laying = false; }
    }

    void DoRelayout()
    {
        int w = ClientSize.Width;
        if (w <= 0) return;
        RelayoutCount++;
        var oldStamps = stamps.ToArray();
        stamps.Clear();
        foreach (var l in oldStamps) { Controls.Remove(l); l.Dispose(); }
        int scroll = -AutoScrollPosition.Y;
        int y = S(12);
        long prev = 0;
        SuspendLayout();
        try
        {
        foreach (var it in order.ToArray())
        {
            if (it.IsDisposed) continue;
            if (prev == 0 || it.E.Time - prev > 5 * 60 * 1000)
            {
                var l = new Label { Text = PanelWindow.TimeText(it.E.Time), AutoSize = false, TextAlign = ContentAlignment.MiddleCenter, Font = FSmall, ForeColor = Theme.Faint, BackColor = Theme.Bg, UseMnemonic = false };
                l.SetBounds(0, y - scroll, w, FSmall.Height + S(8));
                Controls.Add(l); stamps.Add(l);
                y += l.Height + S(4);
            }
            prev = it.E.Time;
            int h = it.Measure(w);
            it.SetBounds(0, y - scroll, w, h);
            y += h + S(6);
        }
        contentH = y + S(8);
        }
        finally { ResumeLayout(false); }
        if (IsDisposed) return;
        if (AutoScrollMinSize.Height != contentH) AutoScrollMinSize = new Size(0, contentH);
        empty.Visible = order.Count == 0;
        if (empty.Visible) empty.SetBounds(0, 0, ClientSize.Width, ClientSize.Height);
    }

    // ---------- 缩略图与文字缓存 ----------
    internal Image Thumb(TransferEntry e)
    {
        if (string.IsNullOrEmpty(e.Path)) return null;
        string key = e.Path + "|" + e.Size;
        Image im;
        if (thumbs.TryGetValue(key, out im)) return im;
        if (thumbPending.Contains(key) || thumbPending.Count > 6) return null;
        thumbPending.Add(key);
        string path = e.Path; int px = S(240);
        if (Sync) { StoreThumb(key, PanelWindow.MakeThumb(path, px)); return thumbs.TryGetValue(key, out im) ? im : null; }
        ThreadPool.QueueUserWorkItem(delegate
        {
            Image t = PanelWindow.MakeThumb(path, px);
            try
            {
                if (IsDisposed || !IsHandleCreated) { if (t != null) t.Dispose(); return; }
                BeginInvoke((MethodInvoker)delegate { StoreThumb(key, t); if (!IsDisposed) Invalidate(true); });
            }
            catch (Exception) { if (t != null) t.Dispose(); }
        });
        return null;
    }

    void StoreThumb(string key, Image t)
    {
        thumbPending.Remove(key);
        if (IsDisposed) { if (t != null) t.Dispose(); return; }
        if (thumbs.Count >= 200) { foreach (var v in thumbs.Values) if (v != null) v.Dispose(); thumbs.Clear(); }
        thumbs[key] = t;
    }

    internal int ThumbCount { get { int n = 0; foreach (var v in thumbs.Values) if (v != null) n++; return n; } }

    // 文字消息的正文：只读开头，超长时提示点开查看全文。
    internal string TextOf(TransferEntry e)
    {
        if (e.Revoked) return "（已撤回）";
        string key = e.Id + "|" + e.Size;
        string s;
        if (texts.TryGetValue(key, out s)) return s;
        try
        {
            var fi = new FileInfo(e.Path ?? "");
            if (!fi.Exists) s = "（文字文件已不存在）";
            else
            {
                long n = Math.Min(fi.Length, 65536);
                byte[] b;
                using (var fs = new FileStream(fi.FullName, FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete))
                { b = new byte[n]; int off = 0, r; while (off < n && (r = fs.Read(b, off, (int)n - off)) > 0) off += r; }
                s = PanelWindow.DecodeText(b, fi.Length > n);
                if (s.Length > MaxBubbleText) s = s.Substring(0, MaxBubbleText);
                if (fi.Length > n || s.Length >= MaxBubbleText) s += "\n…（内容较长，点开查看全文）";
                s = s.Replace("\r\n", "\n").Replace("\n", "\r\n");
            }
        }
        catch (Exception) { s = "（无法读取文字）"; }
        if (texts.Count > 400) texts.Clear();
        texts[key] = s;
        return s;
    }

    protected override void Dispose(bool disposing)
    {
        if (disposing)
        {
            laying = true;   // 销毁期间子控件移除触发的 OnResize 不再排版
            foreach (var v in thumbs.Values) if (v != null) v.Dispose();
            thumbs.Clear(); order.Clear(); items.Clear(); stamps.Clear(); Sel.Clear();
        }
        base.Dispose(disposing);
    }
}

sealed class ChatEventArgs : EventArgs
{
    public readonly TransferEntry Entry;
    public ChatEventArgs(TransferEntry e) { Entry = e; }
}
