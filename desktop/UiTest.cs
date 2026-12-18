using System;
using System.Drawing;
using System.Drawing.Imaging;
using System.IO;
using System.Net;
using System.Text;
using System.Windows.Forms;

// 无窗口 UI 测试：临时目录 + 回环 Bridge，不显示窗口、不用托盘/剪贴板/输入。
static class UiTest
{
    static int fails;
    static void Check(bool ok, string what) { Console.WriteLine((ok ? "PASS " : "FAIL ") + what); if (!ok) fails++; }

    [STAThread]
    static int Main(string[] args)
    {
        Application.SetUnhandledExceptionMode(UnhandledExceptionMode.ThrowException);
        AppDomain.CurrentDomain.UnhandledException += delegate(object s, UnhandledExceptionEventArgs e) { Console.WriteLine("FAIL 未处理异常 " + e.ExceptionObject); Environment.Exit(3); };
        string outDir = args.Length > 0 ? args[0] : ".";
        string root = Path.Combine(Path.GetFullPath(outDir), "pl-ui-" + Guid.NewGuid().ToString("N"));
        Bridge b = null;
        try
        {
            string tmp = Path.Combine(root, "src"); Directory.CreateDirectory(tmp);
            b = new Bridge(Path.Combine(root, "data"), Path.Combine(root, "inbox"), IPAddress.Loopback, 0);
            string txt = Path.Combine(tmp, "会议纪要.txt");
            File.WriteAllText(txt, "第一行：示例文字\r\n第二行 PocketLink 随传预览", new UTF8Encoding(false));
            string png = Path.Combine(tmp, "截图.png");
            using (var bmp = new Bitmap(3000, 1800))
            {
                using (var g = Graphics.FromImage(bmp)) { g.Clear(Color.FromArgb(0, 137, 123)); g.FillEllipse(Brushes.White, 900, 400, 1200, 1000); }
                bmp.Save(png, ImageFormat.Png);
            }
            string bin = Path.Combine(tmp, "安装包.zip"); File.WriteAllBytes(bin, new byte[4096]);
            string big = Path.Combine(tmp, "长文本.log");
            File.WriteAllText(big, new string('字', 900000), new UTF8Encoding(false));
            b.SendFile(bin); b.SendFile(big); b.SendFile(png); b.SendText("你好，这是一段从电脑发到手机的文字。"); b.SendFile(txt);

            // 预览加载：图片缩放、文字截断、不锁文件
            var im = PanelWindow.LoadPreview(png, "image") as Image;
            Check(im != null && Math.Max(im.Width, im.Height) <= PanelWindow.MaxPreviewPixels, "大图缩放预览");
            if (im != null) im.Dispose();
            File.Move(png, png + ".moved"); File.Move(png + ".moved", png);
            Check(true, "预览后文件未被锁定");
            var lt = PanelWindow.LoadPreview(big, "file") as string[];
            Check(lt != null && lt[0].Length <= PanelWindow.MaxPreviewText && lt[1] == "1", "长文本截断");
            Check(PanelWindow.LoadPreview(bin, "file") is PanelWindow.FileCard, "压缩包显示信息卡片");
            Check(PanelWindow.LoadPreview(Path.Combine(tmp, "无.txt"), "text") is string, "缺失文件提示");
            Check(PanelWindow.DecodeText(new byte[] { 65, 0xE4, 0xBD }, true) == "A", "截断 UTF-8 不误判为 GBK");
            Check(PanelWindow.DecodeText(Encoding.GetEncoding(936).GetBytes("中文预览")) == "中文预览", "GBK 中文预览");
            Check(PanelWindow.DecodeText(Encoding.GetEncoding(54936).GetBytes("中文🌿")) == "中文🌿", "GB18030 扩展字符");
            Check(PanelWindow.DecodeText(Encoding.UTF8.GetBytes("中文🌿")) == "中文🌿", "UTF-8 优先");
            Check(PanelWindow.DecodeText(Encoding.BigEndianUnicode.GetBytes("\uFEFF中文")) == "中文", "UTF-16 BE");
            string pdf = Path.Combine(tmp, "三页.pdf"); WritePdf(pdf, 3);
            Check(DocumentPreview.PdfPageCount(pdf) == 3, "PDF 页数 3");
            using (var p2 = DocumentPreview.PdfPage(pdf, 2)) Check(p2 != null && p2.Width > 10, "PDF 第 3 页渲染");
            using (var p0 = DocumentPreview.PdfFirstPage(pdf)) Check(p0 != null, "PdfFirstPage 兼容");
            bool oor = false; try { DocumentPreview.PdfPage(pdf, 3).Dispose(); } catch (ArgumentOutOfRangeException) { oor = true; }
            Check(oor, "PDF 页码越界拒绝");
            File.Move(pdf, pdf + ".m"); File.Move(pdf + ".m", pdf);
            Check(true, "PDF 渲染后文件句柄已释放");
            var pv = PanelWindow.LoadPreview(pdf, "file", 1) as PanelWindow.PdfView;
            Check(pv != null && pv.Index == 1 && pv.Count == 3, "预览加载指定页");
            if (pv != null) pv.Page.Dispose();
            foreach (var e in new[] { ".py", ".yaml", ".rs", ".xml", ".sql", ".go" }) Check(PanelWindow.IsTextExt(e), "文本后缀 " + e);
            string mp4 = Path.Combine(tmp, "录像.mp4"); File.WriteAllBytes(mp4, new byte[100]);
            var fc = PanelWindow.LoadPreview(mp4, "file") as PanelWindow.FileCard;
            Check(fc != null && fc.Type == "视频" && fc.Info.Contains("修改于"), "视频显示类型卡片");
            Check(PanelWindow.ConfirmOpenNeeded("a.EXE") && PanelWindow.ConfirmOpenNeeded("x.ps1") && PanelWindow.ConfirmOpenNeeded("y.lnk") && !PanelWindow.ConfirmOpenNeeded("z.pdf") && !PanelWindow.ConfirmOpenNeeded("v.mp4"), "可执行后缀打开前确认");
            string inbox = b.MainFolder; Directory.CreateDirectory(inbox);
            File.Copy(pdf, Path.Combine(inbox, "合同.pdf")); File.Copy(png, Path.Combine(inbox, "照片.png")); File.Copy(txt, Path.Combine(inbox, "笔记.txt"));
            File.WriteAllBytes(Path.Combine(inbox, ".x.part"), new byte[1]);            string sample = Path.GetFullPath(Path.Combine(outDir, "..", "..", "qa", "tmp_docpreview"));
            if (File.Exists(Path.Combine(sample, "a.docx"))) {
                foreach(string ext in new[]{"docx","xlsx","pptx"}) {
                    var t = PanelWindow.LoadPreview(Path.Combine(sample,"a."+ext), "file") as string[];
                    Check(t != null && t[0].Length > 0, "文档文字预览 "+ext);
                }
            }

            Application.EnableVisualStyles();
            // 空状态截图：独立空 Bridge
            Bridge eb = new Bridge(Path.Combine(root, "edata"), Path.Combine(root, "einbox"), IPAddress.Loopback, 0);
            try
            {
                using (var ef = new PanelWindow(eb, true))
                {
                    ef.CreateControl(); var eh = ef.Handle;
                    Check(ef.ChatForTest.Count == 0 && ef.ChatForTest.EmptyShown, "空记录显示空状态");
                    Shot(ef, new Size(1120, 720), Path.Combine(outDir, "preview-empty.png"));
                }
            }
            finally { eb.Dispose(); }
            using (var f = new PanelWindow(b, true))
            {
                f.CreateControl();
                var h = f.Handle;
                f.FolderDisplay = @"D:\随传";
                f.RefreshHistory(true);
                var cv = f.ChatForTest;
                Check(cv.Count == 5, "聊天流 5 条");
                Check(cv.Items[0].E.Name == "安装包.zip" && cv.Items[4].E.Name == "会议纪要.txt", "按时间升序，最新在底部");
                ChatItem textItem = null; foreach (var it in cv.Items) if (it.E.Kind == "text") textItem = it;
                Check(textItem != null && textItem.Box != null && textItem.Box.ReadOnly && textItem.Box.Text.Contains("电脑发到手机"), "文字是可选中只读气泡");
                ChatItem txtFile = null; foreach (var it in cv.Items) if (it.E.Name == "会议纪要.txt") txtFile = it;
                Check(txtFile != null && txtFile.Box == null, "真正的 txt 文件仍是文件卡片");
                Check(!f.PreviewOpen, "默认不展开预览");
                f.OpenPreviewForTest(txtFile.E);
                f.PreviewNowForTest();
                Check(f.PreviewOpen && f.PreviewText.Contains("第二行"), "点开文件卡片显示预览");
                Check(f.LayoutProblem() == null, "预览打开时布局正常");
                // 发送键
                Check(PanelWindow.IsSendKey(Keys.Enter, Keys.None, false) && !PanelWindow.IsSendKey(Keys.Enter, Keys.Shift, false), "Enter 发送，Shift+Enter 换行");
                Check(PanelWindow.IsSendKey(Keys.Enter, Keys.Control, true) && !PanelWindow.IsSendKey(Keys.Enter, Keys.None, true), "可切换为 Ctrl+Enter 发送");
                // 附件：可移除后再发
                f.AddAttachments(new[] { bin, png });
                Check(f.AttachmentCount == 2, "拖入两个附件");
                f.RemoveAttachment(0);
                f.SetInputForTest("附带一句话");
                f.SendForTest();
                f.RefreshHistory(true);
                Check(f.AttachmentCount == 0 && f.InputText == "" && cv.Count == 7, "移除一个附件后发送文字与剩余附件");
                // 多选删除记录 + 5 秒撤销
                cv.ClearSel(); cv.Pick(cv.Items[0], Keys.None); cv.Pick(cv.Items[1], Keys.Control);
                var two = cv.Selected();
                Check(two.Length == 2, "Ctrl 多选");
                f.HideTargets(two);
                Check(cv.Count == 5 && f.UndoShown && File.Exists(bin), "删除记录仅隐藏，文件保留，可撤销");
                f.UndoHide();
                Check(cv.Count == 7 && !f.UndoShown, "撤销恢复记录");
                f.HideTargets(new[] { cv.Items[1].E });
                f.ExpireUndoForTest();
                Check(!f.UndoShown && cv.Count == 6, "5 秒后撤销按钮消失");
                // 撤回：未回执可撤回，外部原件保留
                TransferEntry pngE = null; foreach (var it in cv.Items) if (it.E.Name == "截图.png" && !it.E.Incoming) pngE = it.E;
                Check(PanelWindow.CanRevoke(pngE), "未回执发出项可撤回");
                int asked = 0; f.ConfirmHook = delegate(string m) { asked++; return true; };
                f.RevokeTargets(new[] { pngE });
                f.RefreshHistory(true);
                bool rvd = false; foreach (var it in cv.Items) if (it.E.Id == pngE.Id) rvd = it.E.Revoked && it.StatusText() == "已撤回";
                Check(asked == 1 && rvd && File.Exists(png), "撤回需确认，显示已撤回，外部原件保留");
                Check(!PanelWindow.CanDeleteFile(pngE, b.MainFolder), "发出的外部原件不可删除");
                // 删除本机文件：须确认，成功按 ID 清记录；取消则不动
                string tokU = b.TokenHex;
                File.WriteAllBytes(Path.Combine(inbox, "收件.txt"), new byte[] { 1 });
                b.FileRemoved(Path.Combine(inbox, "不存在"));
                var inc = new TransferEntry { Incoming = true, Path = Path.Combine(inbox, "收件.txt"), Kind = "file", Name = "收件.txt" };
                Check(PanelWindow.CanDeleteFile(inc, b.MainFolder) && !PanelWindow.CanDeleteFile(new TransferEntry { Incoming = true, Path = txt }, b.MainFolder), "仅主文件夹内收件可删文件");
                f.ConfirmHook = delegate(string m) { return false; };
                f.DeleteTargets(new[] { inc });
                Check(File.Exists(inc.Path), "取消二次确认不删除");
                f.ConfirmHook = null;
                Check(!f.SendPhoneShown, "消息模式不显示发给手机");
                Check(f.TrayChecked && b.CloseToTray, "托盘选项默认勾选");
                f.SetCloseToTray(false);
                Check(!f.TrayChecked && !b.CloseToTray, "取消勾选同步到设置");
                f.SetCloseToTray(true);
                f.SetMode(true);
                Check(f.ListCount == 4, "主文件夹列出 4 个文件（跳过临时文件）");
                Check(f.SendPhoneShown, "主文件夹显示发给手机");
                for (int i = 0; i < f.ListCount; i++) { f.SelectIndexForTest(i); if (f.Selected.Name == "合同.pdf") break; }
                f.PreviewNowForTest();
                Check(f.PdfCountShown == 3 && f.PdfPageShown == 0 && f.PagerShown, "多页 PDF 显示翻页条");
                f.PageForTest(2);
                Check(f.PdfPageShown == 2, "PDF 翻到第 3 页");
                Check(f.OpenEnabled && f.DeleteEnabled, "主文件夹可打开/删除");
                File.WriteAllText(Path.Combine(inbox, "新增.md"), "# hi");
                f.RefreshFolderList(false);
                Check(f.ListCount == 5, "主文件夹变动自动刷新");
                f.SetMode(false);
                Check(cv.Count == 6 && !f.PreviewOpen, "切回消息");
                cv.Sync = true;
                ChatItem img2 = null; foreach (var it in cv.Items) if (it.E.Name == "截图.png" && !it.E.Revoked) img2 = it;
                if (img2 != null) { Check(cv.Thumb(img2.E) != null, "图片消息生成缩略图"); }
                TransferEntry zip = null; foreach (var it in cv.Items) if (it.E.Name == "安装包.zip") zip = it.E;
                Check(zip != null && !PanelWindow.CanDeleteFile(zip, b.MainFolder), "发出记录不可删除本地文件");
                f.OpenPreviewForTest(zip);
                f.PreviewNowForTest();
                Check(f.CardShown, "压缩包显示打开卡片");
                foreach (var sz in new[] { new Size(1120, 720), new Size(800, 540), new Size(780, 520) })
                {
                    f.ClientSize = sz; f.PerformLayout();
                    string lp = f.LayoutProblem();
                    Check(lp == null, "布局无截断/重叠 " + sz.Width + "x" + sz.Height + (lp == null ? "" : "：" + lp));
                }
                f.OpenPreviewForTest(txtFile.E);
                f.PreviewNowForTest();
                f.SetStatusForTest("就绪 · 可拖入文件 · Ctrl+Alt+V 发送剪贴板");
                Shot(f, new Size(1120, 720), Path.Combine(outDir, "preview-history.png"));
                f.SetMode(true);
                for (int i = 0; i < f.ListCount; i++) { f.SelectIndexForTest(i); if (f.Selected.Name == "合同.pdf") break; }
                f.PreviewNowForTest();
                f.SetStatusForTest("就绪 · 可拖入文件 · Ctrl+Alt+V 发送剪贴板");
                Shot(f, new Size(1120, 720), Path.Combine(outDir, "preview.png"));
                Shot(f, new Size(800, 540), Path.Combine(outDir, "preview-small.png"));

                // 回归：频繁切换、清空/更新、缩放、排版重入均不得抛“集合已修改”
                var cv2 = f.ChatForTest;
                var snap = b.Entries();
                int before = cv2.RelayoutCount;
                for (int r = 0; r < 40; r++)
                {
                    f.SetMode(r % 2 == 0);
                    f.Size = new Size(700 + (r * 37) % 600, 480 + (r * 53) % 400);
                    cv2.Size = new Size(200 + (r * 71) % 700, 100 + (r * 29) % 500);
                    if (r % 3 == 0) cv2.SetEntries(new TransferEntry[0]);
                    cv2.SetEntries(snap);
                    cv2.Relayout();
                    Application.DoEvents();
                }
                f.SetMode(false);
                Check(cv2.RelayoutCount > before && cv2.Count > 0, "频繁切换/清空/缩放后聊天流正常");
            }

            // 回归：销毁过程中及销毁后排版、缩放不报错
            for (int r = 0; r < 5; r++)
            {
                var f3 = new PanelWindow(b);
                f3.Size = new Size(900, 600);
                f3.CreateControl();
                var c3 = f3.ChatForTest;
                c3.SetEntries(b.Entries());
                f3.Size = new Size(600, 400);
                Application.DoEvents();
                f3.Dispose();
                c3.Relayout();
                Check(c3.IsDisposed, "窗体销毁后排版安全 " + r);
            }
        }
        catch (Exception ex) { Console.WriteLine("FAIL 异常 " + ex); fails++; }
        finally { if (b != null) b.Dispose(); try { Directory.Delete(root, true); } catch (Exception) { } }
        Console.WriteLine(fails == 0 ? "ALL PASS" : fails + " FAILED");
        return fails == 0 ? 0 : 1;
    }

    static void Shot(Form f, Size sz, string p)
    {
        f.ClientSize = sz; f.PerformLayout();
        Handles(f); f.PerformLayout(); Application.DoEvents();
        using (var shot = new Bitmap(f.ClientSize.Width, f.ClientSize.Height))
        {
            using (var g = Graphics.FromImage(shot)) g.Clear(f.BackColor);
            Paint(f, shot, Point.Empty);
            shot.Save(p, ImageFormat.Png);
        }
        Check(File.Exists(p), "截图 " + Path.GetFileName(p));
    }

    // 生成多页最小 PDF（每页一行文字），xref 偏移精确计算。
    static void WritePdf(string path, int pages)
    {
        var objs = new System.Collections.Generic.List<string>();
        objs.Add("<< /Type /Catalog /Pages 2 0 R >>");
        var kids = new StringBuilder();
        for (int i = 0; i < pages; i++) kids.Append(4 + i * 2).Append(" 0 R ");
        objs.Add("<< /Type /Pages /Kids [" + kids + "] /Count " + pages + " >>");
        objs.Add("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>");
        for (int i = 0; i < pages; i++)
        {
            objs.Add("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 300 400] /Resources << /Font << /F1 3 0 R >> >> /Contents " + (5 + i * 2) + " 0 R >>");
            string s = "BT /F1 36 Tf 60 200 Td (Page " + (i + 1) + ") Tj ET";
            objs.Add("<< /Length " + s.Length + " >>\nstream\n" + s + "\nendstream");
        }
        var sb = new StringBuilder("%PDF-1.4\n");
        var off = new long[objs.Count];
        for (int i = 0; i < objs.Count; i++) { off[i] = sb.Length; sb.Append(i + 1).Append(" 0 obj\n").Append(objs[i]).Append("\nendobj\n"); }
        long x = sb.Length;
        sb.Append("xref\n0 ").Append(objs.Count + 1).Append("\n0000000000 65535 f \n");
        foreach (long o in off) sb.Append(o.ToString("D10")).Append(" 00000 n \n");
        sb.Append("trailer\n<< /Size ").Append(objs.Count + 1).Append(" /Root 1 0 R >>\nstartxref\n").Append(x).Append("\n%%EOF\n");
        File.WriteAllBytes(path, Encoding.ASCII.GetBytes(sb.ToString()));
    }
    // 窗口不可见时 DrawToBitmap 不画子控件，逐个强制建句柄绘制。
    static void Paint(Control parent, Bitmap shot, Point off)
    {
        var kids = new Control[parent.Controls.Count];
        parent.Controls.CopyTo(kids, 0);
        for (int i = kids.Length - 1; i >= 0; i--)
        {
            Control c = kids[i];
            if (!IsOn(c)) continue;
            var p = new Point(off.X + c.Left, off.Y + c.Top);
            if (c.Width <= 0 || c.Height <= 0) continue;
            using (var bm = new Bitmap(c.Width, c.Height))
            {
                c.DrawToBitmap(bm, new Rectangle(0, 0, c.Width, c.Height));
                using (var g = Graphics.FromImage(shot)) { g.SetClip(new Rectangle(off, parent.ClientSize)); g.DrawImage(bm, p); }
            }
            if (c is ChatItem) continue;
            Paint(c, shot, p);
        }
    }

    static void Handles(Control c)
    {
        var h = c.Handle;
        var kids = new Control[c.Controls.Count];
        c.Controls.CopyTo(kids, 0);
        foreach (var k in kids) Handles(k);
    }

    static bool IsOn(Control c)
    {
        var m = typeof(Control).GetMethod("GetState", System.Reflection.BindingFlags.NonPublic | System.Reflection.BindingFlags.Instance);
        return (bool)m.Invoke(c, new object[] { 2 }); // STATE_VISIBLE
    }
}
