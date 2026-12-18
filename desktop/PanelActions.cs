using System;
using System.Drawing;
using System.Drawing.Imaging;
using System.IO;
using System.Windows.Forms;

public sealed partial class PanelWindow
{
    // ---------- 文件操作 ----------
    bool InMain(TransferEntry x)
    {
        if (x == null || string.IsNullOrEmpty(x.Path)) return false;
        string d; try { d = api.MainFolder; } catch (Exception) { return false; }
        return FileOps.IsInside(d, x.Path);
    }

    void TakeWarning()
    {
        string w; try { w = api.TakeWarning(); } catch (Exception) { return; }
        if (!string.IsNullOrEmpty(w)) SetStatus(w);
    }

    void UpdateActions()
    {
        var x = current;
        bool has = x != null && !string.IsNullOrEmpty(x.Path) && File.Exists(x.Path);
        bool manage = has && (folderMode || x.Incoming && InMain(x));
        btnOpen.Enabled = btnReveal.Enabled = has;
        btnMore.Enabled = x != null;
        bool sp = folderMode;
        if (Theme.On(btnSendPhone) != sp) { btnSendPhone.Visible = sp; LayoutAll(); }
        btnSendPhone.Enabled = has;
        mRename.Enabled = manage;
        mDelete.Enabled = folderMode ? manage : CanDeleteFile(x, MainOrNull());
        mReveal.Enabled = has;
        mDelete.Text = folderMode ? "删除文件…" : "删除本机文件并清除记录…";
        mHide.Visible = !folderMode; mHide.Enabled = x != null && !folderMode;
        mHide.Text = "删除记录";
        mRevoke.Visible = !folderMode; mRevoke.Enabled = CanRevoke(x);
        mClear.Enabled = !folderMode || all.Length > 0;
        if (miOpen != null)
        {
            miOpen.Enabled = miReveal.Enabled = has;
            miSend.Visible = folderMode; miSend.Enabled = has;
            miRename.Enabled = miDelete.Enabled = manage;
            miDelete.Text = mDelete.Text;
            miHide.Visible = mHide.Visible; miHide.Enabled = mHide.Enabled;
        }
    }

    const string KeepNote = "\r\n\r\n只从这台电脑的列表中移除，不会删除任何文件：\r\n· 主文件夹和原文件保留\r\n· 手机上的记录保留\r\n· 尚未被手机取走的内容仍可接收";

    void HideCurrent()
    {
        var x = current;
        if (x == null || folderMode) return;
        HideTargets(new[] { x });
    }

    void HideAllRecords()
    {
        if (MessageBox.Show(this, "清空本机全部传输记录？" + KeepNote + "\r\n\r\n之后收到或发出的新内容会照常显示。", "随传", MessageBoxButtons.YesNo, MessageBoxIcon.Question, MessageBoxDefaultButton.Button2) != DialogResult.Yes) return;
        if (Safe("清空本机记录", delegate { api.HideAllEntries(); })) { current = null; ShowPreview(null); RefreshHistory(true); SetStatus("本机记录已清空，文件未改动"); }
    }

    // 双击、打开按钮共用；可执行与脚本先确认，默认“取消”。
    internal static bool ConfirmOpenNeeded(string path) { return FileOps.IsDangerous(path); }

    void OpenCurrent()
    {
        var x = current;
        if (x == null || string.IsNullOrEmpty(x.Path)) return;
        if (!File.Exists(x.Path)) { SetStatus("文件已不存在或已被移动"); return; }
        if (ConfirmOpenNeeded(x.Path))
        {
            var r = MessageBox.Show(this, "“" + x.Name + "”是程序或脚本，打开会直接运行它。\r\n只在确认来源可信时继续。仍要打开吗？", "随传 · 安全提示",
                MessageBoxButtons.OKCancel, MessageBoxIcon.Warning, MessageBoxDefaultButton.Button2);
            if (r != DialogResult.OK) return;
        }
        if (Safe("打开文件", delegate { FileOps.Open(x.Path); })) SetStatus("已打开 " + x.Name);
    }

    void RevealCurrent() { var x = current; if (x != null) Safe("定位文件", delegate { api.Reveal(x.Path); }); }

    void SendCurrent()
    {
        var x = current;
        if (x == null) return;
        if (Safe("发给手机", delegate { api.SendFile(x.Path); })) { SetStatus("已加入待收：" + x.Name); RefreshHistory(true); }
    }

    void RenameCurrent()
    {
        var x = current;
        if (x == null || !(folderMode || InMain(x))) return;
        string name = RenameDialog.Ask(this, x.Name);
        if (name == null || name == x.Name) return;
        string np = null;
        if (!Safe("重命名", delegate { np = FileOps.Rename(x.Path, name); })) return;
        string oldPath = x.Path;
        bool synced = Safe("同步收件记录", delegate { api.FileRenamed(oldPath, np); });
        SetStatus(synced ? "已重命名为 " + name : "已重命名，但收件记录未能更新");
        if (folderMode) { current = null; RefreshFolderList(true); SelectPath(np); }
        else { x.Path = np; x.Name = name; RefreshHistory(true); SelectPath(np); list.Invalidate(); ShowPreview(current ?? x); }
    }

    void DeleteCurrent()
    {
        var x = current;
        if (x == null) return;
        if (!folderMode) { DeleteTargets(new[] { x }); return; }
        if (!Confirm("删除文件“" + x.Name + "”？\r\n\r\n只把这一个文件移至回收站（可在回收站中还原），不影响其他文件。", "删除文件")) return;
        if (!Safe("删除", delegate { FileOps.Recycle(x.Path); })) return;
        string gone = x.Path;
        bool synced = Safe("同步收件记录", delegate { api.FileRemoved(gone); });
        SetStatus(synced ? "已移至回收站：" + x.Name : "已移至回收站，但收件记录未能更新");
        RefreshFolderList(true);
    }

    void SelectPath(string p)
    {
        for (int i = 0; i < list.Items.Count; i++)
            if (string.Equals(((TransferEntry)list.Items[i]).Path, p, StringComparison.OrdinalIgnoreCase)) { list.SelectedIndex = i; return; }
    }

    void CopyText()
    {
        string s = textView.SelectionLength > 0 ? textView.SelectedText : textView.Text;
        if (s.Length == 0) return;
        try { Clipboard.SetText(s); SetStatus("已复制文字"); } catch (Exception ex) { SetStatus("复制失败：" + ex.Message); }
    }

    // ---------- 发送 ----------
    void PickFiles()
    {
        using (var d = new OpenFileDialog { Multiselect = true, Title = "选择要发送到手机的文件" })
            if (d.ShowDialog(this) == DialogResult.OK) AddAttachments(d.FileNames);
    }

    void SendFiles(string[] list2)
    {
        int ok = 0;
        foreach (var f in list2)
        {
            if (Directory.Exists(f)) { SetStatus("不支持发送文件夹，请选择具体文件"); continue; }
            string p = f;
            if (Safe("发送文件", delegate { api.SendFile(p); })) ok++;
        }
        if (ok > 0) { SetStatus("已加入待收 " + ok + " 个文件"); RefreshHistory(true); }
    }

    // 仅在用户按下快捷键或按钮时读取剪贴板一次
    void SendClipboard()
    {
        try
        {
            if (Clipboard.ContainsFileDropList())
            {
                var l = Clipboard.GetFileDropList();
                var a = new string[l.Count]; l.CopyTo(a, 0); SendFiles(a); return;
            }
            if (Clipboard.ContainsImage())
            {
                using (var img = Clipboard.GetImage())
                using (var ms = new MemoryStream())
                {
                    if (img == null) { SetStatus("剪贴板图片无法读取"); return; }
                    img.Save(ms, ImageFormat.Png);
                    byte[] png = ms.ToArray();
                    if (Safe("发送截图", delegate { api.SendPng(png); })) { SetStatus("截图已加入待收"); RefreshHistory(true); }
                }
                return;
            }
            if (Clipboard.ContainsText())
            {
                string s = Clipboard.GetText();
                if (Safe("发送剪贴板文字", delegate { api.SendText(s); })) { SetStatus("剪贴板文字已加入待收"); RefreshHistory(true); }
                return;
            }
            SetStatus("剪贴板中没有可发送的文字、文件或图片");
        }
        catch (Exception ex) { SetStatus("读取剪贴板失败：" + ex.Message); }
    }

    // ---------- 主文件夹 / 设置 ----------
    internal string FolderDisplay = null;   // 测试截图用：显示模拟路径

    void RefreshFolder()
    {
        string f = "";
        try { f = api.MainFolder; } catch (Exception) { }
        string shown = FolderDisplay ?? f;
        tip.SetToolTip(btnFolder, "主文件夹：" + shown + "\r\n手机发来的文件保存在这里");
        if (folderMenu.Items.Count > 0) folderMenu.Items[0].ToolTipText = shown;
    }

    // 复选框、设置菜单与托盘菜单共用，实时同步并持久化。
    internal void SetCloseToTray(bool on)
    {
        if (chkTray.Checked != on) chkTray.Checked = on;
        if (mTraySet.Checked != on) mTraySet.Checked = on;
        if (miTray != null && miTray.Checked != on) miTray.Checked = on;
        try { if (api.CloseToTray != on) { api.CloseToTray = on; SetStatus(on ? "点关闭按钮将最小化到托盘" : "点关闭按钮将直接退出随传"); } }
        catch (Exception ex) { SetStatus("保存设置失败：" + ex.Message); }
    }
    internal bool TrayChecked { get { return chkTray.Checked && mTraySet.Checked; } }

    void ChangeFolder()
    {
        using (var d = new FolderBrowserDialog { Description = "选择主文件夹：之后收到的文件保存到这里，已有文件不会移动。", ShowNewFolderButton = true })
        {
            try { d.SelectedPath = api.MainFolder; } catch (Exception) { }
            if (d.ShowDialog(this) != DialogResult.OK) return;
            string p = d.SelectedPath;
            if (Safe("更改主文件夹", delegate { api.SetMainFolder(p); }))
            {
                RefreshFolder(); SetStatus("主文件夹已更改，已有文件保留在原处");
                if (folderMode) RefreshFolderList(true);
            }
        }
    }

    void ClearHistory()
    {
        if (MessageBox.Show(this, "撤回全部待取内容并清空历史？\r\n手机将无法再取走尚未接收的内容，此操作不可撤销。\r\n主文件夹中已收到的文件不会被删除。", "随传", MessageBoxButtons.YesNo, MessageBoxIcon.Warning, MessageBoxDefaultButton.Button2) != DialogResult.Yes) return;
        if (Safe("撤回并清空", delegate { api.ClearSent(); })) { current = null; ShowPreview(null); RefreshHistory(true); SetStatus("已撤回待取内容并清空历史"); }
    }

    void ShowPairing() { using (var d = new PairingDialog(api)) d.ShowDialog(this); }

    // ---------- 窗口 / 托盘 / 快捷键 ----------
    internal void RestoreWindow()
    {
        Show();
        if (WindowState == FormWindowState.Minimized) WindowState = FormWindowState.Normal;
        ShowInTaskbar = true;
        Activate();
    }

    protected override void OnHandleCreated(EventArgs e)
    {
        base.OnHandleCreated(e);
        if (!headless) hotkeyOk = RegisterHotKey(Handle, HOTKEY_ID, 0x4003, (uint)Keys.V);
    }

    protected override void OnShown(EventArgs e)
    {
        base.OnShown(e);
        if (!hotkeyOk && !headless) SetStatus("快捷键 Ctrl+Alt+V 被其他程序占用，可用输入条上的粘贴按钮");
    }

    protected override void WndProc(ref Message m)
    {
        if (m.Msg == WM_HOTKEY && (int)m.WParam == HOTKEY_ID) { SendClipboard(); return; }
        if (WM_SHOWME != 0 && m.Msg == (int)WM_SHOWME) { RestoreWindow(); return; }
        base.WndProc(ref m);
    }

    protected override void OnResize(EventArgs e)
    {
        base.OnResize(e);
        if (WindowState == FormWindowState.Minimized && tray != null) Hide();
    }

    protected override void OnFormClosing(FormClosingEventArgs e)
    {
        bool toTray;
        try { toTray = api.CloseToTray; } catch (Exception) { toTray = true; }
        if (!exiting && toTray && e.CloseReason == CloseReason.UserClosing && tray != null)
        {
            e.Cancel = true; Hide();
            tray.ShowBalloonTip(2000, "随传", "仍在后台运行，可从托盘打开或退出。", ToolTipIcon.Info);
            return;
        }
        base.OnFormClosing(e);
    }

    protected override void Dispose(bool disposing)
    {
        if (disposing)
        {
            previewGen++;
            if (timer != null) timer.Dispose();
            if (hotkeyOk && IsHandleCreated) UnregisterHotKey(Handle, HOTKEY_ID);
            if (tray != null) { tray.Visible = false; tray.Dispose(); }
            tip.Dispose();
            ClearPicture();
            foreach (var v in thumbs.Values) if (v != null) v.Dispose();
            thumbs.Clear();
        }
        base.Dispose(disposing);
    }

    // ---------- 工具 ----------
    void SetStatus(string s) { status.Text = s; }

    delegate void Act();
    bool Safe(string what, Act a)
    {
        try { a(); return true; }
        catch (Exception ex) { SetStatus(what + "失败：" + ex.Message); if (!headless) MessageBox.Show(this, what + "失败：\r\n" + ex.Message, "随传", MessageBoxButtons.OK, MessageBoxIcon.Warning); return false; }
    }

    internal static string KindText(string kd) { return kd == "text" ? "文字" : kd == "image" ? "图片" : "文件"; }

    internal static string SizeText(long n)
    {
        if (n < 1024) return n + " B";
        if (n < 1024 * 1024) return (n / 1024.0).ToString("0.#") + " KB";
        if (n < 1024L * 1024 * 1024) return (n / 1048576.0).ToString("0.#") + " MB";
        return (n / 1073741824.0).ToString("0.##") + " GB";
    }

    internal static string TimeText(long ms)
    {
        DateTime t = DateTimeOffset.FromUnixTimeMilliseconds(ms).LocalDateTime;
        return t.Date == DateTime.Today ? t.ToString("HH:mm") : t.Date == DateTime.Today.AddDays(-1) ? "昨天 " + t.ToString("HH:mm") : t.Year == DateTime.Today.Year ? t.ToString("M月d日") : t.ToString("yyyy-MM-dd");
    }

    static Icon MakeIcon()
    {
        using (var bmp = new Bitmap(32, 32))
        {
            using (var g = Graphics.FromImage(bmp)) Glyphs.Brand(g, new RectangleF(1, 1, 30, 30));
            IntPtr h = bmp.GetHicon();
            using (var tmp = Icon.FromHandle(h)) { var ic = (Icon)tmp.Clone(); DestroyIcon(h); return ic; }
        }
    }
    [System.Runtime.InteropServices.DllImport("user32.dll")] static extern bool DestroyIcon(IntPtr h);

    // ---------- 测试钩子 ----------
    internal void PreviewNowForTest()
    {
        if (current == null) return;
        int gen = ++previewGen; ApplyPreview(gen, LoadPreview(current.Path, current.Kind, 0));
    }
    internal int ListCount { get { return list.Items.Count; } }
    internal int PdfPageShown { get { return pdfCount > 0 ? pdfPage : -1; } }
    internal int PdfCountShown { get { return pdfCount; } }
    internal bool PagerShown { get { return pdfCount > 1 && Theme.On(pager) && pager.Label.Text.StartsWith("第"); } }
    internal bool CardShown { get { return Theme.On(card) && Theme.On(card.Action); } }
    internal bool OpenEnabled { get { return btnOpen.Enabled; } }
    internal bool DeleteEnabled { get { return mDelete.Enabled; } }
    internal bool SendPhoneShown { get { return Theme.On(btnSendPhone); } }
    internal bool ListEmptyShown { get { return Theme.On(listEmpty); } }
    internal string FilterText { get { return btnFilter.Text; } }
    internal void FilterForTest(int i) { SetFilter(i); }
    internal void SearchForTest(string s) { search.Box.Text = s; }
    internal void SelectIndexForTest(int i) { list.SelectedIndex = i; }
    internal void PageForTest(int i)
    {
        if (current == null) return;
        int gen = ++previewGen;
        ApplyPreview(gen, LoadPreview(current.Path, current.Kind, i));
    }
    internal TransferEntry Selected { get { return current; } }
    internal string PreviewText { get { return textView.Text; } }
    internal bool PreviewHasImage { get { return picture.Image != null; } }
    internal void WarmThumbsForTest() { foreach (TransferEntry x in list.Items) Thumb(x, EntryKind(x)); }
    internal int ThumbCount { get { int n = 0; foreach (var v in thumbs.Values) if (v != null) n++; return n; } }
    internal void SetStatusForTest(string s) { SetStatus(s); }
    // 检查关键控件是否越界或互相重叠（用于小尺寸响应测试）
    internal string LayoutProblem()
    {
        LayoutAll();
        Control[] head = { pvName, btnOpen, btnSendPhone, btnCopy, btnReveal, btnMore, btnClosePv };
        foreach (var c in head) if (Theme.On(c) && (c.Left < 0 || c.Right > right.Width)) return c == pvName ? "标题" : "动作按钮越界";
        if (Theme.On(btnOpen) && btnOpen.Top != btnMore.Top) return "动作栏换行";
        if (Theme.On(btnOpen) && pvName.Right > btnOpen.Left) return "标题压住按钮";
        if (folderMode && search.Right > btnFilter.Left) return "搜索框压住筛选";
        if (btnFolder.Left < seg.Right + S(8)) return "顶栏拥挤";
        if (input.Right > btnSend.Left) return "输入框压住发送";
        if (status.Right > chkTray.Left) return "状态栏重叠";
        if (Theme.On(stage) && stage.Height < S(120)) return "预览区过小";
        if (!folderMode && chat.Height < S(160)) return "聊天区过小";
        foreach (var b in new[] { btnSend, btnOpen, btnPair, btnFolder })
            if (TextRenderer.MeasureText(b.Text, b.Font).Width > b.Width) return b.Text + " 文字截断";
        return null;
    }
}

// 配对码敏感，只在用户打开时显示。
sealed class PairingDialog : Form
{
    readonly Bridge api;
    readonly ComboBox ips;
    readonly PictureBox qr;
    readonly TextBox code;

    public PairingDialog(Bridge api)
    {
        this.api = api;
        AutoScaleMode = AutoScaleMode.Dpi; AutoScaleDimensions = new SizeF(96F, 96F);
        Font = new Font("Microsoft YaHei UI", 10F);
        Text = "配对手机 · 随传"; BackColor = Color.White; ForeColor = Theme.Ink; FormBorderStyle = FormBorderStyle.FixedDialog;
        MaximizeBox = MinimizeBox = false; ShowInTaskbar = false; StartPosition = FormStartPosition.CenterParent;
        var t = new TableLayoutPanel { Dock = DockStyle.Fill, AutoSize = true, ColumnCount = 1, Padding = new Padding(24, 20, 24, 20) };
        t.Controls.Add(new Label { Text = "用手机上的随传扫描二维码", AutoSize = true, Font = new Font(Font.FontFamily, 13F, FontStyle.Bold), Margin = new Padding(0, 0, 0, 4) });
        t.Controls.Add(new Label { Text = "二维码和配对码等同于钥匙，请勿分享给他人。", AutoSize = true, MaximumSize = new Size(360, 0), ForeColor = Theme.Muted, Margin = new Padding(0, 0, 0, 12) });
        var row = new FlowLayoutPanel { AutoSize = true, WrapContents = false, Margin = new Padding(0) };
        row.Controls.Add(new Label { Text = "电脑地址", AutoSize = true, ForeColor = Theme.Muted, Margin = new Padding(0, 6, 8, 0) });
        ips = new ComboBox { DropDownStyle = ComboBoxStyle.DropDownList, Width = 290, FlatStyle = FlatStyle.Flat };
        row.Controls.Add(ips); t.Controls.Add(row);
        qr = new PictureBox { Size = new Size(360, 360), SizeMode = PictureBoxSizeMode.Zoom, Margin = new Padding(0, 12, 0, 12) };
        t.Controls.Add(qr);
        t.Controls.Add(new Label { Text = "无法扫码时，复制下方长码到手机手动配对", AutoSize = true, ForeColor = Theme.Muted, Margin = new Padding(0, 0, 0, 6) });
        code = new TextBox { ReadOnly = true, Width = 360, BorderStyle = BorderStyle.FixedSingle, BackColor = Theme.Bg };
        t.Controls.Add(code);
        var btns = new FlowLayoutPanel { AutoSize = true, WrapContents = false, Margin = new Padding(0, 16, 0, 0) };
        var copy = new FlatButton("复制配对码", "copy", BtnKind.Primary, delegate { try { Clipboard.SetText(code.Text); } catch (Exception ex) { Warn(ex); } });
        var rev = new FlatButton("撤销旧手机…", null, BtnKind.Secondary, delegate { DoRevoke(); });
        var close = new FlatButton("关闭", null, BtnKind.Secondary, delegate { Close(); });
        foreach (var b in new[] { copy, rev, close }) { b.Font = Font; b.Size = b.GetPreferredSize(Size.Empty); b.Margin = new Padding(0, 0, 8, 0); btns.Controls.Add(b); }
        t.Controls.Add(btns);
        Controls.Add(t); AutoSize = true; AutoSizeMode = AutoSizeMode.GrowAndShrink;
        KeyPreview = true; KeyDown += delegate(object s, KeyEventArgs e) { if (e.KeyCode == Keys.Escape) Close(); };
        try { foreach (var a in api.Addresses()) ips.Items.Add(a); } catch (Exception ex) { Warn(ex); }
        ips.SelectedIndexChanged += delegate { Reload(); };
        if (ips.Items.Count > 0) ips.SelectedIndex = 0; else code.Text = "未找到可用网络地址";
    }

    void Reload()
    {
        string ip = ips.SelectedItem as string;
        if (ip == null) return;
        try
        {
            var old = qr.Image; qr.Image = api.Pairing(ip); if (old != null) old.Dispose();
            code.Text = api.PairText(ip);
        }
        catch (Exception ex) { Warn(ex); }
    }

    void DoRevoke()
    {
        if (MessageBox.Show(this, "撤销后，已配对的旧手机将无法连接，需要重新扫码。确定撤销？", "随传", MessageBoxButtons.YesNo, MessageBoxIcon.Warning, MessageBoxDefaultButton.Button2) != DialogResult.Yes) return;
        try { api.Revoke(); Reload(); } catch (Exception ex) { Warn(ex); }
    }

    void Warn(Exception ex) { MessageBox.Show(this, ex.Message, "随传", MessageBoxButtons.OK, MessageBoxIcon.Warning); }

    protected override void Dispose(bool disposing)
    {
        if (disposing && qr.Image != null) { var i = qr.Image; qr.Image = null; i.Dispose(); }
        base.Dispose(disposing);
    }
}

// 轻量重命名弹窗：实时校验非法字符。
sealed class RenameDialog : Form
{
    readonly TextBox box;
    readonly Label err;
    readonly FlatButton ok;

    RenameDialog(string name)
    {
        AutoScaleMode = AutoScaleMode.Dpi; AutoScaleDimensions = new SizeF(96F, 96F);
        Font = new Font("Microsoft YaHei UI", 10F);
        Text = "重命名 · 随传"; BackColor = Color.White; ForeColor = Theme.Ink; FormBorderStyle = FormBorderStyle.FixedDialog;
        MaximizeBox = MinimizeBox = false; ShowInTaskbar = false; StartPosition = FormStartPosition.CenterParent;
        var t = new TableLayoutPanel { Dock = DockStyle.Fill, AutoSize = true, ColumnCount = 1, Padding = new Padding(22, 18, 22, 18) };
        t.Controls.Add(new Label { Text = "新文件名", AutoSize = true, ForeColor = Theme.Muted, Margin = new Padding(0, 0, 0, 6) });
        box = new TextBox { Width = 360, Text = name, BorderStyle = BorderStyle.FixedSingle };
        t.Controls.Add(box);
        err = new Label { AutoSize = true, ForeColor = Theme.Danger, Margin = new Padding(0, 6, 0, 0) };
        t.Controls.Add(err);
        var btns = new FlowLayoutPanel { AutoSize = true, WrapContents = false, Margin = new Padding(0, 12, 0, 0) };
        ok = new FlatButton("确定", null, BtnKind.Primary, delegate { if (ok.Enabled) DialogResult = DialogResult.OK; });
        var cancel = new FlatButton("取消", null, BtnKind.Secondary, delegate { DialogResult = DialogResult.Cancel; });
        foreach (var b in new[] { ok, cancel }) { b.Font = Font; b.Size = b.GetPreferredSize(Size.Empty); b.Width = Math.Max(b.Width, 84); b.Margin = new Padding(0, 0, 8, 0); btns.Controls.Add(b); }
        t.Controls.Add(btns);
        Controls.Add(t); AutoSize = true; AutoSizeMode = AutoSizeMode.GrowAndShrink;
        KeyPreview = true;
        KeyDown += delegate(object s, KeyEventArgs e)
        {
            if (e.KeyCode == Keys.Enter && ok.Enabled) { e.SuppressKeyPress = true; DialogResult = DialogResult.OK; }
            else if (e.KeyCode == Keys.Escape) DialogResult = DialogResult.Cancel;
        };
        box.TextChanged += delegate { Validate2(); };
        Shown += delegate
        {
            box.Focus();
            int dot = name.LastIndexOf('.');
            box.Select(0, dot > 0 ? dot : name.Length);
        };
        Validate2();
    }

    void Validate2() { string w = FileOps.CheckName(box.Text); err.Text = w ?? ""; ok.Enabled = w == null; }

    internal static string Ask(IWin32Window owner, string name)
    {
        using (var d = new RenameDialog(name))
            return d.ShowDialog(owner) == DialogResult.OK ? d.box.Text : null;
    }
}
