using System;
using System.Collections.Generic;
using System.Drawing;
using System.Drawing.Imaging;
using System.IO;
using System.Windows.Forms;

// 0.6：聊天流操作——预览、复制、撤回、删除记录（5 秒撤销）、删除本机文件、附件、发送键。
public sealed partial class PanelWindow
{
    const string ReadyText = "就绪 · Enter 发送 · 可拖入或粘贴文件 · Ctrl+Alt+V 发送剪贴板";

    // ---------- 预览 ----------
    void OpenPreview(TransferEntry x)
    {
        if (x == null) return;
        if (x.Revoked) { SetStatus("这条内容已撤回，本机没有可预览的副本"); return; }
        previewOpen = true;
        ShowPreview(x);
        LayoutAll();
    }

    void ClosePreview()
    {
        if (!previewOpen) return;
        previewOpen = false;
        ShowPreview(null);
        LayoutAll();
        chat.Focus();
    }

    TransferEntry[] ChatTargets() { return chat.Selected(); }

    // 预览区“更多”菜单作用于当前预览项。
    TransferEntry[] CurrentTargets() { return current == null || folderMode ? new TransferEntry[0] : new[] { current }; }

    // ---------- 可执行性判断（逻辑测试直接调用） ----------
    internal static bool CanRevoke(TransferEntry x) { return x != null && !x.Incoming && !x.Revoked && !x.Acked; }

    // 只有随传保存在主文件夹里的收件副本可删除；发出的外部原件、主文件夹外的文件一律不删。
    internal static bool CanDeleteFile(TransferEntry x, string mainFolder)
    {
        return x != null && x.Incoming && !x.Revoked && !string.IsNullOrEmpty(x.Path) && File.Exists(x.Path)
            && !string.IsNullOrEmpty(mainFolder) && FileOps.IsInside(mainFolder, x.Path);
    }

    string MainOrNull() { try { return api.MainFolder; } catch (Exception) { return null; } }

    void UpdateChatMenu()
    {
        var t = ChatTargets();
        bool one = t.Length == 1, file = one && !t[0].Revoked && !string.IsNullOrEmpty(t[0].Path) && File.Exists(t[0].Path);
        cOpen.Enabled = one && !t[0].Revoked;
        cCopy.Enabled = chat.MenuBox != null && chat.MenuBox.SelectionLength > 0 || t.Length > 0 && Array.TrueForAll(t, delegate(TransferEntry e) { return e.Kind == "text" && !e.Revoked; });
        cCopy.Text = chat.MenuBox != null && chat.MenuBox.SelectionLength > 0 ? "复制选中文字" : "复制文字";
        cReveal.Enabled = file;
        int rv = 0, del = 0; string main = MainOrNull();
        foreach (var e in t) { if (CanRevoke(e)) rv++; if (CanDeleteFile(e, main)) del++; }
        cRevoke.Enabled = rv > 0; cRevoke.Text = rv > 1 ? "撤回 " + rv + " 条…" : "撤回…";
        cHide.Text = t.Length > 1 ? "删除 " + t.Length + " 条记录" : "删除记录";
        cDelete.Enabled = del > 0; cDelete.Text = del > 1 ? "删除 " + del + " 个本机文件并清除记录…" : "删除本机文件并清除记录…";
    }

    void ChatKey(KeyEventArgs e)
    {
        if (e.KeyCode == Keys.Delete && e.Modifiers == Keys.None) { e.Handled = true; HideTargets(ChatTargets()); }
        else if (e.KeyCode == Keys.A && e.Modifiers == Keys.Control) { e.Handled = true; chat.SelectAll(); }
        else if (e.KeyCode == Keys.C && e.Modifiers == Keys.Control) { e.Handled = true; CopyChatText(); }
        else if (e.KeyCode == Keys.Enter && e.Modifiers == Keys.None) { var t = ChatTargets(); if (t.Length == 1) { e.Handled = true; OpenPreview(t[0]); } }
    }

    void CopyChatText()
    {
        if (chat.MenuBox != null && chat.MenuBox.SelectionLength > 0) { SetClip(chat.MenuBox.SelectedText); return; }
        var sb = new System.Text.StringBuilder();
        foreach (var e in ChatTargets())
        {
            if (e.Kind != "text" || e.Revoked) continue;
            string s = null;
            try { var r = LoadPreview(e.Path, "text") as string[]; if (r != null) s = r[0]; } catch (Exception) { }
            if (s == null) continue;
            if (sb.Length > 0) sb.Append("\r\n\r\n");
            sb.Append(s.Replace("\r\n", "\n").Replace("\n", "\r\n"));
        }
        if (sb.Length == 0) { SetStatus("所选内容中没有可复制的文字"); return; }
        SetClip(sb.ToString());
    }

    void SetClip(string s)
    {
        if (headless) { SetStatus("已复制文字"); return; }
        try { Clipboard.SetText(s); SetStatus("已复制文字"); } catch (Exception ex) { SetStatus("复制失败：" + ex.Message); }
    }

    // ---------- 删除记录：仅隐藏本机，5 秒内可撤销 ----------
    internal void HideTargets(TransferEntry[] t)
    {
        if (t == null || t.Length == 0) return;
        var ids = new string[t.Length];
        for (int i = 0; i < t.Length; i++) ids[i] = t[i].Id;
        if (!Safe("删除记录", delegate { api.HideEntries(ids); })) return;
        if (current != null && Array.IndexOf(ids, current.Id) >= 0) ClosePreview();
        chat.ClearSel();
        RefreshHistory(true);
        undoIds = ids; undoUntil = DateTime.UtcNow.AddSeconds(5);
        SetStatus("已删除 " + ids.Length + " 条记录（文件和传输不受影响）");
        btnUndo.Visible = true; LayoutAll();
    }

    internal void UndoHide()
    {
        var ids = undoIds;
        undoIds = null; btnUndo.Visible = false; LayoutAll();
        if (ids == null) return;
        if (Safe("撤销删除", delegate { api.UnhideEntries(ids); })) { RefreshHistory(true); SetStatus("已恢复 " + ids.Length + " 条记录"); }
    }

    void TickUndo()
    {
        if (undoIds != null && DateTime.UtcNow > undoUntil) { undoIds = null; btnUndo.Visible = false; LayoutAll(); SetStatus(ReadyText); }
    }

    internal bool UndoShown { get { return undoIds != null && Theme.On(btnUndo); } }
    internal void ExpireUndoForTest() { undoUntil = DateTime.UtcNow.AddSeconds(-1); TickUndo(); }

    // ---------- 撤回 ----------
    internal Func<string, bool> ConfirmHook;   // 测试：替代确认框

    bool Confirm(string text, string title)
    {
        if (ConfirmHook != null) return ConfirmHook(text);
        if (headless) return false;
        return MessageBox.Show(this, text, title, MessageBoxButtons.OKCancel, MessageBoxIcon.Warning, MessageBoxDefaultButton.Button2) == DialogResult.OK;
    }

    internal void RevokeTargets(TransferEntry[] t)
    {
        var list2 = new List<TransferEntry>();
        int acked = 0;
        foreach (var e in t) { if (CanRevoke(e)) list2.Add(e); else if (!e.Incoming && e.Acked) acked++; }
        if (list2.Count == 0) { SetStatus(acked > 0 ? "手机已保存的内容无法撤回，只能删除本机记录" : "所选内容不能撤回"); return; }
        string msg = "撤回 " + (list2.Count == 1 ? "“" + list2[0].Name + "”" : list2.Count + " 条内容") + "？\r\n\r\n"
            + "· 手机之后不能再领取，正在下载的会被中断\r\n"
            + "· 手机尚未回执不代表没有保存；如果手机已经存下，那份副本不会被删除\r\n"
            + "· 电脑上的原文件不会被删除" + (acked > 0 ? "\r\n· 另有 " + acked + " 条手机已保存，不会撤回" : "");
        if (!Confirm(msg, "撤回")) return;
        int ok = 0;
        foreach (var e in list2) { var id = e.Id; if (Safe("撤回", delegate { api.RevokeEntry(id); })) ok++; }
        RefreshHistory(true);
        if (ok > 0) SetStatus("已撤回 " + ok + " 条，手机不会再领取");
    }

    // ---------- 删除本机文件并清除记录：二次确认，成功才按 ID 清记录 ----------
    internal void DeleteTargets(TransferEntry[] t)
    {
        string main = MainOrNull();
        var list2 = new List<TransferEntry>();
        foreach (var e in t) if (CanDeleteFile(e, main)) list2.Add(e);
        if (list2.Count == 0) { SetStatus("只有保存在主文件夹里的收件可删除文件；发出的原文件不会被删除"); return; }
        int skipped = t.Length - list2.Count;
        string msg = "删除本机文件并清除记录？\r\n\r\n" + (list2.Count == 1 ? "“" + list2[0].Name + "”" : list2.Count + " 个文件") + "将移至回收站（可还原），对应记录一并清除。\r\n"
            + "手机上的副本不受影响。" + (skipped > 0 ? "\r\n另有 " + skipped + " 条不是主文件夹里的收件，只会保留，不做任何改动。" : "")
            + "\r\n\r\n只想从列表移除请用“删除记录”。";
        if (!Confirm(msg, "删除文件")) return;
        int ok = 0, fail = 0;
        foreach (var e in list2)
        {
            string path = e.Path, id = e.Id;
            try { FileOps.Recycle(path); }
            catch (Exception) { fail++; continue; }
            if (File.Exists(path)) { fail++; continue; }
            try { api.RemoveReceived(id); ok++; }
            catch (Exception) { fail++; }
        }
        if (current != null && list2.Exists(delegate(TransferEntry e) { return e.Id == current.Id; })) ClosePreview();
        chat.ClearSel();
        RefreshHistory(true);
        SetStatus(fail == 0 ? "已删除 " + ok + " 个文件并清除记录" : "已删除 " + ok + " 个；" + fail + " 个未能删除，记录已保留");
    }

    // ---------- 输入与附件 ----------
    internal void SetCtrlEnter(bool on)
    {
        ctrlEnter = on;
        if (mCtrlEnter.Checked != on) mCtrlEnter.Checked = on;
        try { api.SendWithCtrlEnter = on; } catch (Exception ex) { SetStatus("保存设置失败：" + ex.Message); }
        inputHint.Text = on ? "输入文字，Ctrl+Enter 发送，Enter 换行" : "输入文字，Enter 发送，Shift+Enter 换行";
    }

    // 返回 true 表示这次按键是“发送”。
    internal static bool IsSendKey(Keys code, Keys mods, bool ctrlEnterMode)
    {
        if (code != Keys.Enter) return false;
        return ctrlEnterMode ? mods == Keys.Control : mods == Keys.None;
    }

    void InputKey(KeyEventArgs e)
    {
        if (IsSendKey(e.KeyCode, e.Modifiers, ctrlEnter)) { e.SuppressKeyPress = true; e.Handled = true; SendInputText(); return; }
        if (e.KeyCode == Keys.V && e.Modifiers == Keys.Control)
        {
            // 剪贴板是文件或图片时作为附件；纯文字交给文本框默认粘贴。
            bool handled = false;
            try { handled = !headless && (Clipboard.ContainsFileDropList() || Clipboard.ContainsImage()); } catch (Exception) { }
            if (handled) { e.SuppressKeyPress = true; e.Handled = true; PasteAttachments(false); }
        }
    }

    // 读取一次剪贴板：文件和图片进附件条；withText 时文字插入输入框。
    void PasteAttachments(bool withText)
    {
        try
        {
            if (Clipboard.ContainsFileDropList()) { var l = Clipboard.GetFileDropList(); var a = new string[l.Count]; l.CopyTo(a, 0); AddAttachments(a); return; }
            if (Clipboard.ContainsImage())
            {
                using (var img = Clipboard.GetImage())
                using (var ms = new MemoryStream())
                {
                    if (img == null) { SetStatus("剪贴板图片无法读取"); return; }
                    img.Save(ms, ImageFormat.Png); AddPng(ms.ToArray());
                }
                return;
            }
            if (withText && Clipboard.ContainsText()) { input.SelectedText = Clipboard.GetText(); input.Focus(); return; }
            SetStatus("剪贴板中没有可粘贴的文字、图片或文件");
        }
        catch (Exception ex) { SetStatus("读取剪贴板失败：" + ex.Message); }
    }

    internal void AddAttachments(string[] paths)
    {
        int n = 0;
        foreach (var p in paths)
        {
            if (Directory.Exists(p)) { SetStatus("不支持发送文件夹，请选择具体文件"); continue; }
            if (!File.Exists(p)) continue;
            if (pendingFiles.Exists(delegate(string q) { return string.Equals(q, p, StringComparison.OrdinalIgnoreCase); })) continue;
            pendingFiles.Add(p); n++;
        }
        if (n > 0) { RebuildAttachBar(); SetStatus("已添加 " + n + " 个附件，按发送一起发出"); input.Focus(); }
    }

    internal void AddPng(byte[] png)
    {
        if (png == null || png.Length == 0) return;
        pendingPngs.Add(png); RebuildAttachBar(); SetStatus("已添加截图，按发送发出"); input.Focus();
    }

    internal int AttachmentCount { get { return pendingFiles.Count + pendingPngs.Count; } }

    internal void RemoveAttachment(int i)
    {
        if (i < pendingFiles.Count) pendingFiles.RemoveAt(i);
        else if (i - pendingFiles.Count < pendingPngs.Count) pendingPngs.RemoveAt(i - pendingFiles.Count);
        RebuildAttachBar();
    }

    void RebuildAttachBar()
    {
        foreach (Control c in attachBar.Controls) c.Dispose();
        attachBar.Controls.Clear();
        int idx = 0;
        var names = new List<string>();
        foreach (var f in pendingFiles) names.Add(Path.GetFileName(f));
        for (int i = 0; i < pendingPngs.Count; i++) names.Add("截图 " + (i + 1) + ".png");
        foreach (var nm in names)
        {
            int at = idx++;
            var chip = new FlatButton(nm.Length > 24 ? nm.Substring(0, 22) + "…" : nm, "close", BtnKind.Secondary, delegate { RemoveAttachment(at); }) { GlyphAfter = true, Compact = true, Radius = 8, Font = fSmall };
            chip.Height = S(26); chip.FitWidth(); chip.Margin = new Padding(0, 0, S(6), 0);
            tip.SetToolTip(chip, "移除 " + nm);
            attachBar.Controls.Add(chip);
        }
        attachBar.Visible = names.Count > 0;
        UpdateSendEnabled();
        LayoutAll();
    }

    void UpdateSendEnabled() { btnSend.Enabled = input.Text.Trim().Length > 0 || AttachmentCount > 0; }

    // 发送：先发附件（文件、截图），再发文字；失败的附件留在附件条里。
    void SendInputText()
    {
        string s = input.Text;
        if (s.Trim().Length == 0 && AttachmentCount == 0) { SetStatus("请先输入文字或添加附件"); return; }
        int ok = 0;
        foreach (var f in new List<string>(pendingFiles)) { string p = f; if (Safe("发送文件", delegate { api.SendFile(p); })) { pendingFiles.Remove(f); ok++; } }
        foreach (var png in new List<byte[]>(pendingPngs)) { byte[] b = png; if (Safe("发送截图", delegate { api.SendPng(b); })) { pendingPngs.Remove(png); ok++; } }
        bool textOk = s.Trim().Length == 0 || Safe("发送文字", delegate { api.SendText(s); });
        if (textOk && s.Trim().Length > 0) { input.Clear(); ok++; }
        RebuildAttachBar();
        if (ok > 0) { SetStatus("已发出 " + ok + " 项，等待手机接收"); RefreshHistory(true); chat.ScrollBottom(); }
    }

    internal void SetInputForTest(string s) { input.Text = s; }
    internal string InputText { get { return input.Text; } }
    internal void SendForTest() { SendInputText(); }
    internal ChatView ChatForTest { get { return chat; } }
    internal bool PreviewOpen { get { return previewOpen; } }
    internal void OpenPreviewForTest(TransferEntry e) { OpenPreview(e); }
    internal string StatusText { get { return status.Text; } }
}
