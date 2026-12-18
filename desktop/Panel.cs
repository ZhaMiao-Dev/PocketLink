using System;
using System.Collections.Generic;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;
using System.Windows.Forms;

// 随传 0.6 主窗口：消息模式是双向聊天流（点开在右侧预览），主文件夹模式是左侧文件列表 + 右侧预览；底部输入条。布局在 LayoutAll 中手工计算，随 DPI 缩放。
public sealed partial class PanelWindow : Form
{
    [DllImport("user32.dll")] static extern bool RegisterHotKey(IntPtr h, int id, uint mod, uint vk);
    [DllImport("user32.dll")] static extern bool UnregisterHotKey(IntPtr h, int id);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern uint RegisterWindowMessage(string s);
    const int WM_HOTKEY = 0x0312, HOTKEY_ID = 0x5C01;
    internal static readonly uint WM_SHOWME = RegisterWindowMessage("PocketLink.Desktop.ShowWindow");

    // 兼容旧名称
    internal static readonly Color Accent = Theme.Accent, Muted = Theme.Muted, Ink = Theme.Ink, Line = Theme.Line, Bg = Theme.Bg;

    readonly Bridge api;
    readonly bool headless;
    readonly float k;                      // DPI 系数
    readonly Font fName, fTitle, fSmall, fBrand, fItem;
    // 顶栏
    readonly Panel top;
    readonly Label brandText, linkLabel;
    readonly FlatButton btnFolder, btnPair, btnSettings;
    // 左栏
    readonly Panel left;
    readonly Segmented seg;
    readonly SearchBox search;
    readonly FlatButton btnFilter, btnRefresh;
    readonly Label countLabel;
    readonly ListBox list;
    readonly EmptyView listEmpty;
    // 右栏
    readonly Panel right;
    readonly Label pvName, pvMeta;
    readonly FlatButton btnOpen, btnSendPhone, btnCopy, btnReveal, btnMore;
    readonly RoundPanel stage;
    readonly PictureBox picture;
    readonly TextBox textView;
    readonly EmptyView card;
    readonly PagerBar pager;
    // 输入条
    readonly RoundPanel composer;
    readonly TextBox input;
    readonly Label inputHint;
    readonly FlatButton btnAttach, btnPaste, btnSend;
    readonly Label status;
    readonly CheckBox chkTray;
    readonly ContextMenuStrip listMenu, moreMenu, filterMenu, folderMenu, settingsMenu;
    readonly ToolTip tip = new ToolTip();
    ToolStripItem miOpen, miSend, miRename, miDelete, miHide, miReveal;
    ToolStripMenuItem mRename, mDelete, mHide, mReveal, mClear, mTraySet, miTray;
    // 0.6 聊天流
    readonly ChatView chat;
    readonly ContextMenuStrip chatMenu;
    ToolStripMenuItem cOpen, cCopy, cReveal, cRevoke, cHide, cDelete, cSelectAll, mRevoke, mCtrlEnter;
    readonly FlatButton btnClosePv, btnUndo;
    readonly FlowLayoutPanel attachBar;
    readonly List<string> pendingFiles = new List<string>();
    readonly List<byte[]> pendingPngs = new List<byte[]>();
    bool previewOpen, ctrlEnter;
    string[] undoIds; DateTime undoUntil;
    readonly NotifyIcon tray;
    readonly System.Windows.Forms.Timer timer;

    bool exiting, hotkeyOk;
    long lastRev = -1;
    string newestIncoming;
    volatile int previewGen;
    readonly object previewLock = new object();
    TransferEntry[] all = new TransferEntry[0];
    TransferEntry current;
    bool folderMode;
    TransferEntry[] files = new TransferEntry[0];
    string folderStamp = "";
    int folderTick, filterIndex;
    int pdfPage, pdfCount;
    string baseMeta = "";
    static readonly string[] HistFilters = { "全部", "收到", "发出", "文字", "图片", "文件" };
    static readonly string[] FolderFilters = { "全部", "图片", "文档", "文字", "其他" };

    public PanelWindow(Bridge api) : this(api, false) { }

    internal PanelWindow(Bridge api, bool headless)
    {
        this.api = api; this.headless = headless;
        AutoScaleMode = AutoScaleMode.Dpi;
        AutoScaleDimensions = new SizeF(96F, 96F);
        Font = new Font("Microsoft YaHei UI", 10F);
        using (var g = CreateGraphics()) k = Math.Max(1f, g.DpiX / 96f);
        fName = new Font(Font.FontFamily, 14F, FontStyle.Bold);
        fTitle = new Font(Font.FontFamily, 10.5F, FontStyle.Bold);
        fItem = new Font(Font.FontFamily, 10.5F);
        fSmall = new Font(Font.FontFamily, 9F);
        fBrand = new Font(Font.FontFamily, 13F, FontStyle.Bold);
        Text = "随传";
        BackColor = Theme.Bg; ForeColor = Theme.Ink;
        Icon = MakeIcon();
        MinimumSize = new Size(S(780), S(540));
        Size ws = Screen.PrimaryScreen.WorkingArea.Size;
        ClientSize = new Size(Math.Min(S(1180), ws.Width - 40), Math.Min(S(760), ws.Height - 60));
        StartPosition = FormStartPosition.CenterScreen;
        SetStyle(ControlStyles.OptimizedDoubleBuffer | ControlStyles.AllPaintingInWmPaint, true);

        // ---------- 顶栏 ----------
        top = new DoubleBufferedPanel { BackColor = Theme.Surface };
        top.Paint += PaintTop;
        brandText = new Label { Text = "随传", AutoSize = true, Font = fBrand, ForeColor = Theme.Ink, BackColor = Theme.Surface };
        linkLabel = new Label { AutoSize = true, Font = fSmall, ForeColor = Theme.Muted, BackColor = Theme.Surface, UseMnemonic = false };
        btnFolder = new FlatButton("主文件夹", "folder", BtnKind.Ghost, null) { GlyphAfter = false };
        btnFolder.Click += delegate { folderMenu.Show(btnFolder, new Point(0, btnFolder.Height + S(4))); };
        btnPair = new FlatButton("配对手机", "phone", BtnKind.Primary, delegate { ShowPairing(); });
        btnSettings = new FlatButton("", "gear", BtnKind.Icon, null);
        btnSettings.Click += delegate { settingsMenu.Show(btnSettings, new Point(btnSettings.Width - settingsMenu.Width, btnSettings.Height + S(4))); };
        tip.SetToolTip(btnSettings, "设置");
        seg = new Segmented("消息", "主文件夹") { Font = Font };
        seg.SelectedChanged += delegate { SetMode(seg.Selected == 1); };
        top.Controls.AddRange(new Control[] { brandText, seg, linkLabel, btnFolder, btnPair, btnSettings });

        folderMenu = MakeMenu();
        folderMenu.Items.Add("打开主文件夹", null, delegate { Safe("打开主文件夹", delegate { api.OpenInbox(); }); });
        folderMenu.Items.Add("更改主文件夹…", null, delegate { ChangeFolder(); });
        folderMenu.Items.Add(new ToolStripSeparator());
        folderMenu.Items.Add("在左侧浏览主文件夹", null, delegate { seg.Selected = 1; });

        settingsMenu = MakeMenu();
        mTraySet = new ToolStripMenuItem("关闭时最小化到托盘") { CheckOnClick = true };
        mTraySet.CheckedChanged += delegate { SetCloseToTray(mTraySet.Checked); };
        settingsMenu.Items.Add(mTraySet);
        try { ctrlEnter = api.SendWithCtrlEnter; } catch (Exception) { }
        mCtrlEnter = new ToolStripMenuItem("用 Ctrl+Enter 发送（Enter 换行）") { CheckOnClick = true, Checked = ctrlEnter };
        mCtrlEnter.CheckedChanged += delegate { SetCtrlEnter(mCtrlEnter.Checked); };
        settingsMenu.Items.Add(mCtrlEnter);
        settingsMenu.Items.Add(new ToolStripSeparator());
        mClear = new ToolStripMenuItem("清空本机传输记录…", null, delegate { HideAllRecords(); });
        settingsMenu.Items.Add(mClear);
        settingsMenu.Items.Add(new ToolStripSeparator());
        settingsMenu.Items.Add(new ToolStripMenuItem("撤回全部待取内容并清空历史…", null, delegate { ClearHistory(); }));

        // ---------- 左栏 ----------
        left = new DoubleBufferedPanel { BackColor = Theme.Surface };
        left.Paint += delegate(object s, PaintEventArgs e) { using (var p = new Pen(Theme.Line)) e.Graphics.DrawLine(p, left.Width - 1, 0, left.Width - 1, left.Height); };
        search = new SearchBox("搜索名称") { Font = Font };
        search.Box.Font = Font;
        search.Box.TextChanged += delegate { ApplyFilter(); };
        btnFilter = new FlatButton("全部", "chevdown", BtnKind.Secondary, null) { GlyphAfter = true, Compact = true, Radius = 9 };
        btnFilter.Click += delegate { filterMenu.Show(btnFilter, new Point(0, btnFilter.Height + S(4))); };
        tip.SetToolTip(btnFilter, "按类型筛选");
        filterMenu = MakeMenu();
        countLabel = new Label { AutoSize = false, ForeColor = Theme.Faint, Font = fSmall, BackColor = Theme.Surface, TextAlign = ContentAlignment.MiddleLeft };
        btnRefresh = new FlatButton("", "refresh", BtnKind.Icon, delegate { RefreshFolderList(true); SetStatus("已刷新主文件夹"); }) { Visible = false };
        tip.SetToolTip(btnRefresh, "刷新");
        list = new ListBox { BorderStyle = BorderStyle.None, DrawMode = DrawMode.OwnerDrawFixed, IntegralHeight = false, BackColor = Theme.Surface, ForeColor = Theme.Ink };
        list.ItemHeight = S(64);
        list.DrawItem += DrawEntry;
        list.SelectedIndexChanged += delegate { ShowPreview(list.SelectedItem as TransferEntry); };
        list.DoubleClick += delegate { if (list.SelectedItem != null) OpenCurrent(); };
        list.MouseDown += delegate(object s, MouseEventArgs e)
        {
            if (e.Button != MouseButtons.Right) return;
            int i = list.IndexFromPoint(e.Location);
            if (i >= 0) list.SelectedIndex = i;
        };
        list.MouseMove += delegate(object s, MouseEventArgs e) { int i = list.IndexFromPoint(e.Location); if (i != hotIndex) { InvalidateItem(hotIndex); hotIndex = i; InvalidateItem(i); } };
        list.MouseLeave += delegate { InvalidateItem(hotIndex); hotIndex = -1; };
        listMenu = MakeMenu();
        miOpen = listMenu.Items.Add("打开文件", null, delegate { OpenCurrent(); });
        miSend = listMenu.Items.Add("发给手机", null, delegate { SendCurrent(); });
        miRename = listMenu.Items.Add("重命名…", null, delegate { RenameCurrent(); });
        miHide = listMenu.Items.Add("删除记录…", null, delegate { HideCurrent(); });
        miDelete = listMenu.Items.Add("删除文件…", null, delegate { DeleteCurrent(); });
        listMenu.Items.Add(new ToolStripSeparator());
        miReveal = listMenu.Items.Add("在文件夹中显示", null, delegate { RevealCurrent(); });
        listMenu.Opening += delegate(object s, System.ComponentModel.CancelEventArgs e) { if (current == null) { e.Cancel = true; return; } UpdateActions(); };
        list.ContextMenuStrip = listMenu;
        // Delete 键在传输记录中只删除记录（仍需确认），绝不删文件。
        list.KeyDown += delegate(object s, KeyEventArgs e) { if (e.KeyCode == Keys.Delete && e.Modifiers == Keys.None && !folderMode && current != null) { e.Handled = true; HideCurrent(); } };
        listEmpty = new EmptyView { Font = fSmall, BackColor = Theme.Surface, Visible = false };
        left.Controls.AddRange(new Control[] { search, btnFilter, countLabel, btnRefresh, listEmpty, list });

        // ---------- 右栏 ----------
        right = new DoubleBufferedPanel { BackColor = Theme.Bg };
        right.Paint += PaintHeaderTile;
        pvName = new Label { AutoSize = false, AutoEllipsis = true, Font = fName, ForeColor = Theme.Ink, BackColor = Theme.Bg, UseMnemonic = false };
        pvMeta = new Label { AutoSize = false, AutoEllipsis = true, ForeColor = Theme.Muted, BackColor = Theme.Bg, UseMnemonic = false };
        btnOpen = new FlatButton("打开", "open", BtnKind.Primary, delegate { OpenCurrent(); });
        btnSendPhone = new FlatButton("", "phone", BtnKind.Icon, delegate { SendCurrent(); });
        btnCopy = new FlatButton("", "copy", BtnKind.Icon, delegate { CopyText(); });
        btnReveal = new FlatButton("", "folder", BtnKind.Icon, delegate { RevealCurrent(); });
        btnMore = new FlatButton("", "more", BtnKind.Icon, null);
        btnMore.Click += delegate { UpdateActions(); moreMenu.Show(btnMore, new Point(btnMore.Width - moreMenu.Width, btnMore.Height + S(4))); };
        tip.SetToolTip(btnOpen, "用默认程序打开（双击列表也可）");
        tip.SetToolTip(btnSendPhone, "发给手机");
        tip.SetToolTip(btnCopy, "复制文字");
        tip.SetToolTip(btnReveal, "在文件夹中显示");
        tip.SetToolTip(btnMore, "更多操作");
        moreMenu = MakeMenu();
        mRename = new ToolStripMenuItem("重命名…", null, delegate { RenameCurrent(); });
        mDelete = new ToolStripMenuItem("删除（移至回收站）…", null, delegate { DeleteCurrent(); });
        mReveal = new ToolStripMenuItem("在文件夹中显示", null, delegate { RevealCurrent(); });
        mHide = new ToolStripMenuItem("删除记录…", null, delegate { HideCurrent(); });
        mRevoke = new ToolStripMenuItem("撤回（手机不再领取）…", null, delegate { RevokeTargets(CurrentTargets()); });
        moreMenu.Items.AddRange(new ToolStripItem[] { mRename, mReveal, mRevoke, new ToolStripSeparator(), mHide, mDelete });
        btnClosePv = new FlatButton("", "close", BtnKind.Icon, delegate { ClosePreview(); }) { Visible = false };
        tip.SetToolTip(btnClosePv, "关闭预览（Esc）");

        stage = new RoundPanel { Radius = S(14), Fill = Theme.Surface, Border = Theme.Line };
        picture = new PictureBox { SizeMode = PictureBoxSizeMode.Zoom, Visible = false, BackColor = Theme.Surface };
        textView = new TextBox { Multiline = true, ReadOnly = true, ScrollBars = ScrollBars.Vertical, BorderStyle = BorderStyle.None, BackColor = Theme.Surface, ForeColor = Theme.Ink, Visible = false, Font = new Font("Microsoft YaHei UI", 11F) };
        card = new EmptyView { BackColor = Theme.Surface, Font = Font };
        card.Action.Text = "直接打开文件"; card.Action.Click += delegate { OpenCurrent(); };
        pager = new PagerBar(delegate { GoPage(pdfPage - 1); }, delegate { GoPage(pdfPage + 1); }) { Visible = false, Font = fSmall };
        stage.Controls.AddRange(new Control[] { pager, picture, textView, card });
        right.Controls.AddRange(new Control[] { pvName, pvMeta, btnOpen, btnSendPhone, btnCopy, btnReveal, btnMore, btnClosePv, stage });

        // ---------- 聊天流 ----------
        chat = new ChatView(k, fItem, fSmall, fTitle);
        chat.Activate += delegate(object s, ChatEventArgs e) { OpenPreview(e.Entry); };
        chat.SelectionChanged += delegate { var sel = chat.Selected(); if (sel.Length == 1 && previewOpen && (current == null || current.Id != sel[0].Id)) OpenPreview(sel[0]); };
        chatMenu = MakeMenu();
        cOpen = new ToolStripMenuItem("预览", null, delegate { var t = ChatTargets(); if (t.Length > 0) OpenPreview(t[t.Length - 1]); });
        cCopy = new ToolStripMenuItem("复制文字", null, delegate { CopyChatText(); });
        cReveal = new ToolStripMenuItem("在文件夹中显示", null, delegate { var t = ChatTargets(); if (t.Length > 0) Safe("定位文件", delegate { api.Reveal(t[0].Path); }); });
        cRevoke = new ToolStripMenuItem("撤回…", null, delegate { RevokeTargets(ChatTargets()); });
        cHide = new ToolStripMenuItem("删除记录", null, delegate { HideTargets(ChatTargets()); });
        cDelete = new ToolStripMenuItem("删除本机文件并清除记录…", null, delegate { DeleteTargets(ChatTargets()); });
        cSelectAll = new ToolStripMenuItem("全选", null, delegate { chat.SelectAll(); });
        chatMenu.Items.AddRange(new ToolStripItem[] { cOpen, cCopy, cReveal, new ToolStripSeparator(), cRevoke, cHide, cDelete, new ToolStripSeparator(), cSelectAll });
        chatMenu.Opening += delegate(object s, System.ComponentModel.CancelEventArgs e) { if (ChatTargets().Length == 0) { e.Cancel = true; return; } UpdateChatMenu(); };
        chat.ItemMenu = chatMenu;
        chat.KeyDown += delegate(object s, KeyEventArgs e) { ChatKey(e); };
        right.Controls.Add(chat);

        // ---------- 输入条 ----------
        composer = new RoundPanel { Radius = S(14), Fill = Theme.Surface, Border = Theme.Line };
        input = new TextBox { Multiline = true, BorderStyle = BorderStyle.None, AcceptsReturn = true, BackColor = Theme.Surface, ForeColor = Theme.Ink, Font = fItem, ScrollBars = ScrollBars.None };
        // Windows' native cue banner only supports single-line editors.
        input.AccessibleName = "发送到手机的文字";
        inputHint = new Label { Text = ctrlEnter ? "输入文字，Ctrl+Enter 发送，Enter 换行" : "输入文字，Enter 发送，Shift+Enter 换行", Font = fItem, BackColor = Theme.Surface,
            ForeColor = Theme.Muted, TextAlign = ContentAlignment.MiddleLeft, AutoEllipsis = true, Cursor = Cursors.IBeam };
        inputHint.MouseDown += delegate { input.Focus(); };
        input.KeyDown += delegate(object s, KeyEventArgs e) { InputKey(e); };
        input.TextChanged += delegate { UpdateSendEnabled(); inputHint.Visible = !input.Focused && input.TextLength == 0; };
        input.GotFocus += delegate { inputHint.Visible = false; composer.Focus2 = true; composer.Invalidate(); };
        input.LostFocus += delegate { inputHint.Visible = input.TextLength == 0; composer.Focus2 = false; composer.Invalidate(); };
        btnAttach = new FlatButton("", "attach", BtnKind.Icon, delegate { PickFiles(); });
        btnPaste = new FlatButton("", "paste", BtnKind.Icon, delegate { PasteAttachments(true); });
        btnSend = new FlatButton("发送", "send", BtnKind.Primary, delegate { SendInputText(); }) { Enabled = false };
        tip.SetToolTip(btnAttach, "添加文件（也可拖入窗口），发送前可移除");
        tip.SetToolTip(btnPaste, "粘贴剪贴板里的文字、截图或文件（Ctrl+V）；Ctrl+Alt+V 直接发送剪贴板");
        attachBar = new FlowLayoutPanel { BackColor = Theme.Surface, WrapContents = false, AutoScroll = false, Visible = false, Margin = new Padding(0), Padding = new Padding(0) };
        composer.Controls.AddRange(new Control[] { btnAttach, btnPaste, attachBar, inputHint, input, btnSend });
        status = new Label { AutoSize = false, AutoEllipsis = true, ForeColor = Theme.Faint, Font = fSmall, BackColor = Theme.Bg, Text = ReadyText, UseMnemonic = false };
        btnUndo = new FlatButton("撤销", null, BtnKind.Secondary, delegate { UndoHide(); }) { Visible = false, Compact = true, Font = fSmall };
        chkTray = new CheckBox { Text = "关闭时最小化到托盘", AutoSize = true, Font = fSmall, ForeColor = Theme.Muted, BackColor = Theme.Bg, FlatStyle = FlatStyle.System };
        try { chkTray.Checked = api.CloseToTray; } catch (Exception) { chkTray.Checked = true; }
        mTraySet.Checked = chkTray.Checked;
        chkTray.CheckedChanged += delegate { SetCloseToTray(chkTray.Checked); };
        right.Controls.AddRange(new Control[] { composer, status, btnUndo, chkTray });

        Controls.Add(right); Controls.Add(left); Controls.Add(top);
        Layout += delegate { LayoutAll(); };
        Load += delegate { LayoutAll(); };

        AllowDrop = true;
        DragEnter += delegate(object s, DragEventArgs e) { e.Effect = e.Data.GetDataPresent(DataFormats.FileDrop) ? DragDropEffects.Copy : DragDropEffects.None; };
        DragDrop += delegate(object s, DragEventArgs e) { var f = e.Data.GetData(DataFormats.FileDrop) as string[]; if (f != null) AddAttachments(f); };
        KeyPreview = true;
        KeyDown += delegate(object s, KeyEventArgs e) { if (e.KeyCode == Keys.Escape && previewOpen && !folderMode) { e.Handled = true; ClosePreview(); } };

        if (!headless)
        {
            var menu = MakeMenu();
            menu.Items.Add("显示随传", null, delegate { RestoreWindow(); });
            menu.Items.Add("打开主文件夹", null, delegate { Safe("打开主文件夹", delegate { api.OpenInbox(); }); });
            menu.Items.Add(new ToolStripSeparator());
            miTray = new ToolStripMenuItem("关闭时最小化到托盘") { CheckOnClick = true, Checked = chkTray.Checked };
            miTray.CheckedChanged += delegate { SetCloseToTray(miTray.Checked); };
            menu.Items.Add(miTray);
            menu.Items.Add(new ToolStripSeparator());
            menu.Items.Add("退出", null, delegate { exiting = true; Close(); });
            tray = new NotifyIcon { Icon = Icon, Text = "随传", ContextMenuStrip = menu, Visible = true };
            tray.DoubleClick += delegate { RestoreWindow(); };
        }
        timer = new System.Windows.Forms.Timer { Interval = 1000 };
        timer.Tick += delegate { bool busy = false; try { busy = api.Busy; } catch (Exception) { } RefreshHistory(busy); TakeWarning(); RefreshLink(); TickUndo(); if (folderMode && ++folderTick % 2 == 0) RefreshFolderList(false); };
        RefreshLink();
        RefreshFolder();
        RefreshHistory(true);
        SetMode(false);
        LayoutAll();
        if (!headless) timer.Start();
    }

    int S(int v) { return (int)Math.Round(v * k); }

    ContextMenuStrip MakeMenu()
    {
        var m = new ContextMenuStrip { Font = Font, ShowImageMargin = false, Renderer = new MenuLook() };
        m.Padding = new Padding(S(4));
        return m;
    }
}
