using System;
using System.IO;
using System.Net;
using System.Net.Security;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text;

// 后台协议自测：只绑定 127.0.0.1 的随机端口，数据在临时目录，不弹窗、不联网。
static class SelfTest
{
    static int fails;
    static string fp;
    static Bridge b;
    static int port;

    static void Check(bool ok, string what) { Console.WriteLine((ok ? "PASS " : "FAIL ") + what); if (!ok) fails++; }

    static int Main(string[] args)
    {
        string root = Path.Combine(args.Length > 0 ? args[0] : Path.GetTempPath(), "pl-selftest-" + Guid.NewGuid().ToString("N"));
        var l = new System.Net.Sockets.TcpListener(IPAddress.Loopback, 0); l.Start();
        port = ((IPEndPoint)l.LocalEndpoint).Port; l.Stop();
        try
        {
            b = new Bridge(Path.Combine(root, "data"), Path.Combine(root, "inbox"), IPAddress.Loopback, port);
            b.WaitMs = 1500;
            fp = b.Fingerprint;
            string tok = b.TokenHex;
            string pair = b.PairText("192.168.1.5");
            Check(pair == "pl1:192.168.1.5:" + port + ":" + fp + ":" + tok && fp.Length == 64 && tok.Length == 64, "配对长码格式");
            bool rej = false; try { b.PairText("8.8.8.8"); } catch (ArgumentException) { rej = true; }
            Check(rej && Bridge.IsPrivate(IPAddress.Parse("100.100.1.1")) && !Bridge.IsPrivate(IPAddress.Parse("100.128.0.1")), "仅私网/CGNAT 地址");
            using (var img = b.Pairing("10.0.0.2")) Check(img.Width >= 360, "二维码生成");
            string fixedCode = "pl1:192.168.1.23:43786:" + new string('a', 64) + ":" + new string('b', 64);
            using (var q = QrCode.Render(fixedCode, 360)) q.Save(Path.Combine(args.Length > 0 ? args[0] : ".", "qr-test.png"), System.Drawing.Imaging.ImageFormat.Png);
            File.WriteAllText(Path.Combine(args.Length > 0 ? args[0] : ".", "qr-test.txt"), fixedCode);

            Check(Code("GET", "/v1/list", null, null, null) == 401, "无令牌 401");
            Check(Code("GET", "/v1/list", "0000", null, null) == 401, "错误令牌 401");
            Check(Get("/v1/list", tok).Contains("\"items\":[]"), "空列表");

            b.SendText("你好 😀 PocketLink");
            string list = Get("/v1/list", tok);
            string id = list.Substring(list.IndexOf("\"id\":\"") + 6, 32);
            Check(list.Contains("\"kind\":\"text\"") && list.Contains("\"time\":"), "列表含文字条目");
            byte[] all = GetBytes("/v1/file/" + id, tok, null);
            Check(Encoding.UTF8.GetString(all) == "你好 😀 PocketLink", "下载中文/emoji 文本");
            byte[] part = GetBytes("/v1/file/" + id, tok, 7);
            Check(part.Length == all.Length - 7 && part[0] == all[7], "Range bytes=7- 返回 206 尾部");
            Check(Code("GET", "/v1/file/" + id, tok, null, "bytes=99999-") == 416, "越界 Range 416");
            Check(Code("GET", "/v1/file/ffffffffffffffffffffffffffffffff", tok, null, null) == 404, "未知 id 404");

            string src = Path.Combine(root, "big.bin");
            var rnd = new byte[300000]; new Random(1).NextBytes(rnd); File.WriteAllBytes(src, rnd);
            b.SendFile(src);
            list = Get("/v1/list", tok);
            string id2 = list.Substring(list.IndexOf("\"id\":\"") + 6, 32);
            Check(id2 != id && list.IndexOf(id2) < list.IndexOf(id), "最新在前");
            byte[] p2 = GetBytes("/v1/file/" + id2, tok, 123456);
            Check(p2.Length == rnd.Length - 123456 && p2[100] == rnd[123556], "大文件流式 Range");

            var sw = System.Diagnostics.Stopwatch.StartNew();
            string w = Get("/v1/wait?after=" + id2, tok);
            Check(sw.ElapsedMilliseconds >= 1300 && w.Contains(id2), "长轮询超时返回列表");
            Check(Get("/v1/wait?after=", tok).Contains(id2), "after 不同立即返回");
            var th = new System.Threading.Thread(delegate() { System.Threading.Thread.Sleep(300); b.SendText("新消息"); });
            sw.Restart(); th.Start();
            w = Get("/v1/wait?after=" + id2, tok);
            Check(sw.ElapsedMilliseconds < 1300 && w.Substring(w.IndexOf("\"id\":\"") + 6, 32) != id2, "新内容唤醒长轮询");

            Check(Code("POST", "/v1/upload?kind=file&name=" + Uri.EscapeDataString("报告😀.pdf"), tok, Encoding.UTF8.GetBytes("pdfdata"), null) == 200, "上传中文文件名");
            Check(Code("POST", "/v1/upload?kind=file&name=" + Uri.EscapeDataString("报告😀.pdf"), tok, Encoding.UTF8.GetBytes("second"), null) == 200, "同名上传");
            string inbox = Path.Combine(root, "inbox");
            Check(File.ReadAllText(Path.Combine(inbox, "报告😀.pdf")) == "pdfdata" && File.Exists(Path.Combine(inbox, "报告😀 (1).pdf")), "不覆盖已有文件");
            Check(Code("POST", "/v1/upload?kind=file&name=" + Uri.EscapeDataString("..\\..\\evil.exe"), tok, new byte[] { 1 }, null) == 200
                && File.Exists(Path.Combine(inbox, "_.._evil.exe.download")) && !File.Exists(Path.Combine(root, "evil.exe")), "路径穿越与可执行名过滤");
            Check(Code("POST", "/v1/upload?kind=text&name=", tok, Encoding.UTF8.GetBytes("手机文字"), null) == 200
                && Directory.GetFiles(inbox, "文字 *.txt").Length == 1, "上传文字存为 txt");
            Check(Code("POST", "/v1/upload?kind=text&name=a", tok, new byte[] { 0xff, 0xfe }, null) == 400, "非法 UTF-8 拒绝");
            Check(Raw("POST /v1/upload?kind=text&name=a HTTP/1.1\r\nAuthorization: Bearer " + tok + "\r\nContent-Length: 1048577\r\n\r\n").StartsWith("HTTP/1.1 413"), "文字超 1MiB 413");
            Check(Raw("POST /v1/upload?kind=bad&name=a HTTP/1.1\r\nAuthorization: Bearer " + tok + "\r\nContent-Length: 1\r\n\r\n").StartsWith("HTTP/1.1 400"), "未知 kind 400");
            Check(Raw("POST /v1/upload?kind=image&name=a.png HTTP/1.1\r\nContent-Length: 1\r\n\r\n").StartsWith("HTTP/1.1 401"), "上传需鉴权");
            Check(Directory.GetFiles(inbox, "*.part").Length == 0, "无残留临时文件");
            Check(b.History().Length >= 6, "历史含收发记录");

            string huge = Path.Combine(root, "huge.bin");
            using (var fs = new FileStream(huge, FileMode.CreateNew))
            { fs.SetLength(2147483648L); fs.Position = 2147483648L - 8; fs.Write(Encoding.ASCII.GetBytes("TAILEND!"), 0, 8); }
            b.SendFile(huge);
            list = Get("/v1/list", tok);
            string id3 = list.Substring(list.IndexOf("\"id\":\"") + 6, 32);
            Check(list.Contains("\"size\":2147483648"), "2GiB 文件大小");
            Check(Encoding.ASCII.GetString(GetBytes("/v1/file/" + id3, tok, 2147483648L - 8)) == "TAILEND!", "2GiB 末尾 Range bytes=2147483640-");
            Check(Raw("POST /v1/upload?kind=file&name=x HTTP/1.1\r\nAuthorization: Bearer " + tok + "\r\nContent-Length: 2147483649\r\n\r\n").StartsWith("HTTP/1.1 413"), "上传超 2GiB 413");
            Check(Raw("POST /v1/upload?kind=file&name=x HTTP/1.1\r\nAuthorization: Bearer " + tok + "\r\n\r\n").StartsWith("HTTP/1.1 411"), "缺 Content-Length 411");
            Check(Raw("GET /v1/list HTTP/1.1\r\nAuthorization: Basic " + tok + "\r\n\r\n").StartsWith("HTTP/1.1 401"), "非 Bearer 401");
            Check(Raw("GET /v1/nope HTTP/1.1\r\nAuthorization: Bearer " + tok + "\r\n\r\n").StartsWith("HTTP/1.1 404"), "未知路径 404");
            Check(Raw("GET /v1/file/" + id3 + " HTTP/1.1\r\nAuthorization: Bearer " + tok + "\r\nRange: bytes=0-10\r\n\r\n").StartsWith("HTTP/1.1 416"), "不支持的 Range 形式 416");
            Check(PlainHttp().Length == 0 || !PlainHttp().StartsWith("HTTP/1.1 200"), "明文 HTTP 不被接受");
            int recvCount = 0; foreach (var e in b.Entries()) if (e.Incoming) recvCount++;
            var firstIn = b.Entries();
            Check(recvCount >= 4 && firstIn.Length > 0, "收到记录进入 Entries");
            bool sorted = true; for (int i = 1; i < firstIn.Length; i++) if (firstIn[i].Time > firstIn[i - 1].Time) sorted = false;
            Check(sorted, "Entries 最新在前");
            long rev0 = b.Revision;
            Check(Code("POST", "/v1/upload?kind=image&name=a.png", tok, new byte[] { 1, 2 }, null) == 200 && b.Revision > rev0, "收到后 Revision 递增");
            b.Dispose();
            var bp = new Bridge(Path.Combine(root, "data"), Path.Combine(root, "inbox"), IPAddress.Loopback, port);
            int recv2 = 0; foreach (var e in bp.Entries()) if (e.Incoming) recv2++;
            Check(recv2 == recvCount + 1, "收到记录重启后保留");
            string other = Path.Combine(root, "主文件夹二");
            bp.SetMainFolder(other);
            Check(Code("POST", "/v1/upload?kind=file&name=" + Uri.EscapeDataString("报告😀.pdf"), bp.TokenHex, Encoding.UTF8.GetBytes("x"), null) == 200
                && File.Exists(Path.Combine(other, "报告😀.pdf")) && File.Exists(Path.Combine(inbox, "报告😀 (1).pdf")), "切换主文件夹后新文件存新位置，旧文件不动");
            Check(Code("POST", "/v1/upload?kind=file&name=" + Uri.EscapeDataString("报告😀.pdf"), bp.TokenHex, Encoding.UTF8.GetBytes("y"), null) == 200
                && File.ReadAllText(Path.Combine(other, "报告😀.pdf")) == "x" && File.Exists(Path.Combine(other, "报告😀 (1).pdf")), "新主文件夹同名不覆盖");
            bp.Dispose();
            b = new Bridge(Path.Combine(root, "data"), Path.Combine(root, "inbox"), IPAddress.Loopback, port);
            Check(b.MainFolder == Path.GetFullPath(other), "主文件夹设置重启后生效");
            Check(b.CloseToTray, "CloseToTray 默认 true");
            b.CloseToTray = false;
            b.Dispose();
            b = new Bridge(Path.Combine(root, "data"), Path.Combine(root, "inbox"), IPAddress.Loopback, port);
            Check(!b.CloseToTray && b.MainFolder == Path.GetFullPath(other), "CloseToTray=false 持久化且不丢主文件夹");
            b.CloseToTray = true;
            Check(File.ReadAllText(Path.Combine(root, "data", "settings.txt")).Contains("closeToTray=1"), "CloseToTray 写入 settings.txt");
            tok = b.TokenHex;
            // 0.3 文件管理
            var listed = FileOps.List(other);
            Check(listed.Length == 2 && listed[0].LastWriteTimeUtc >= listed[1].LastWriteTimeUtc, "主文件夹列出且按时间倒序");
            File.WriteAllBytes(Path.Combine(other, ".tmp1.part"), new byte[1]);
            Check(FileOps.List(other).Length == 2, "列表跳过接收中的临时文件"); File.Delete(Path.Combine(other, ".tmp1.part"));
            string ren = FileOps.Rename(Path.Combine(other, "报告😀 (1).pdf"), "改名后.pdf");
            Check(File.Exists(ren) && !File.Exists(Path.Combine(other, "报告😀 (1).pdf")), "重命名");
            bool clash = false; try { FileOps.Rename(ren, "报告😀.pdf"); } catch (IOException) { clash = true; }
            Check(clash && File.Exists(ren), "重命名不覆盖同名文件");
            bool bad = false; try { FileOps.Rename(ren, "a:b?.pdf"); } catch (ArgumentException) { bad = true; }
            Check(bad && FileOps.CheckName("con.txt") != null && FileOps.CheckName("正常.txt") == null, "非法文件名拒绝");
            FileOps.Recycle(ren);
            Check(!File.Exists(ren), "删除移至回收站");
            Check(FileOps.IsDangerous("x.EXE") && FileOps.IsDangerous("a.hta") && FileOps.IsDangerous("b.reg") && !FileOps.IsDangerous("c.zip") && !FileOps.IsDangerous("d.docx"), "可执行后缀识别");
            Check(FileOps.IsInside(other, Path.Combine(other, "a.txt")) && !FileOps.IsInside(other, Path.Combine(other + "x", "a.txt")), "主文件夹范围判断");
            // 0.4.2 收件记录同步
            string rp = Path.Combine(other, "报告😀.pdf");
            string rn = FileOps.Rename(rp, "同步改名.pdf");
            b.FileRenamed(rp, rn);
            bool found = false; foreach (var e in b.Entries()) if (e.Incoming && e.Path == rn && e.Name == "同步改名.pdf") found = true;
            Check(found, "改名同步收件记录");
            b.Dispose();
            b = new Bridge(Path.Combine(root, "data"), Path.Combine(root, "inbox"), IPAddress.Loopback, port); b.WaitMs = 1500;
            found = false; foreach (var e in b.Entries()) if (e.Path == rn) found = true;
            Check(found, "改名记录持久化");
            int before = b.Entries().Length;
            b.FileRemoved(rn);
            Check(b.Entries().Length == before - 1, "删除同步移除收件记录");
            File.Move(rn, rp); // 保留给后面的清空测试
            // 坏行容错
            b.Dispose();
            string ridx = Path.Combine(root, "data", "received.idx");
            var lines = new System.Collections.Generic.List<string>(File.ReadAllLines(ridx));
            int good = lines.Count;
            lines.Insert(1, new string('a', 32) + "\tAA==\tfile\tAA==\tNaN\t1");
            File.WriteAllLines(ridx, lines.ToArray());
            b = new Bridge(Path.Combine(root, "data"), Path.Combine(root, "inbox"), IPAddress.Loopback, port); b.WaitMs = 1500;
            int inc = 0; foreach (var e in b.Entries()) if (e.Incoming) inc++;
            Check(inc == good && File.Exists(ridx + ".bad"), "坏行跳过、其余保留并备份");
            // 发件写入失败回滚
            string oidx = Path.Combine(root, "data", "outbox.idx");
            int out0 = 0; foreach (var e in b.Entries()) if (!e.Incoming) out0++;
            int files0 = Directory.GetFiles(Path.Combine(root, "data", "outbox")).Length;
            bool threw = false;
            using (new FileStream(oidx, FileMode.Open, FileAccess.Read, FileShare.None))
                try { b.SendText("失败的一条"); } catch (Exception) { threw = true; }
            int out1 = 0; foreach (var e in b.Entries()) if (!e.Incoming) out1++;
            Check(threw && out1 == out0 && Directory.GetFiles(Path.Combine(root, "data", "outbox")).Length == files0, "发件索引写失败回滚，无重复无残留");
            // 收件索引失败提示
            using (new FileStream(ridx, FileMode.Open, FileAccess.Read, FileShare.None))
                Code("POST", "/v1/upload?kind=file&name=w.bin", b.TokenHex, new byte[] { 1 }, null);
            string warn = b.TakeWarning();
            Check(warn != null && warn.Contains("未能保存"), "收件记录保存失败有提示");
            // 上传中断清理临时文件
            Check(Truncated(b.TokenHex) && Directory.GetFiles(other, ".*.part").Length == 0, "上传中断后临时文件被清理");
            string orphan = Path.Combine(other, "." + new string('c', 32) + ".part");
            string foreign = Path.Combine(other, ".mine.part");
            File.WriteAllBytes(orphan, new byte[1]); File.WriteAllBytes(foreign, new byte[1]);
            b.Dispose();
            File.WriteAllText(Path.Combine(root, "data", "partials.lst"), Convert.ToBase64String(Encoding.UTF8.GetBytes(orphan)));
            b = new Bridge(Path.Combine(root, "data"), Path.Combine(root, "inbox"), IPAddress.Loopback, port); b.WaitMs = 1500;
            Check(!File.Exists(orphan) && File.Exists(foreign), "启动只清理登记过的临时文件");
            File.Delete(foreign);
            // 慢连接期限
            b.HeadMs = 800;
            var idle = new System.Collections.Generic.List<System.Net.Sockets.TcpClient>();
            for (int i = 0; i < 16; i++) idle.Add(new System.Net.Sockets.TcpClient("127.0.0.1", port));
            System.Threading.Thread.Sleep(1500);
            Check(Code("GET", "/v1/list", b.TokenHex, null, null) == 200, "慢连接超时释放，合法请求可用");
            foreach (var c in idle) c.Close();
            b.HeadMs = 10000;
            Check(AckSuite(root), "0.5 回执与容量");
            Check(HideSuite(root), "0.5.1 仅删除本机记录");
            Check(RevokeSuite(root), "0.6 撤回与按 ID 删除");
            // 撤销中断等待请求
            b.WaitMs = 8000;
            string wtok = b.TokenHex; int wcode = 0;
            var wt = new System.Threading.Thread(delegate() { wcode = Code("GET", "/v1/wait?after=" + LatestId(b), wtok, null, null); });
            wt.Start(); System.Threading.Thread.Sleep(600);
            var rsw = System.Diagnostics.Stopwatch.StartNew();
            b.Revoke(); tok = wtok;
            wt.Join(5000);
            Check(!wt.IsAlive && rsw.ElapsedMilliseconds < 4000 && wcode != 200, "撤销立即断开等待中的旧连接");
            b.WaitMs = 1500;
            Check(SlowUploadRevoked(b, other), "撤销后旧上传不提交");
            b.Revoke();
            Check(Code("GET", "/v1/list", tok, null, null) == 401 && b.TokenHex != tok, "撤销后旧令牌失效");
            b.ClearSent();
            Check(Get("/v1/list", b.TokenHex).Contains("\"items\":[]"), "清空发件记录");
            Check(b.Entries().Length == 0 && File.Exists(Path.Combine(other, "报告😀.pdf")) && File.Exists(Path.Combine(inbox, "报告😀.pdf")), "清空历史不删已收文件");
            b.Dispose();
            var b2 = new Bridge(Path.Combine(root, "data"), Path.Combine(root, "inbox"), IPAddress.Loopback, port);
            Check(b2.Fingerprint == fp, "证书持久化（DPAPI）");
            b2.Dispose();
        }
        catch (Exception ex) { Console.WriteLine("FAIL 异常 " + ex); fails++; }
        finally { if (b != null) b.Dispose(); try { Directory.Delete(root, true); } catch (Exception) { } }
        Console.WriteLine(fails == 0 ? "ALL PASS" : fails + " FAILED");
        return fails == 0 ? 0 : 1;
    }

    static int Ack(string id, long size, string tok) { return Code("POST", "/v1/ack?id=" + id + "&size=" + size, tok, new byte[0], null); }

    static string ListWith(string path, string tok, string header)
    {
        var r = Send(HeadOf("GET", path, tok, null, null) + (header ?? ""), null);
        return Encoding.UTF8.GetString(r.Body);
    }

    // 0.6：单条撤回（list/wait 移除、file 拒绝、revoked 下发仅新客户端、持久化、已回执禁撤回、外部原件不删）、按 ID 删收件、批量隐藏与撤销。
    static bool RevokeSuite(string root)
    {
        string oldFp = fp; int oldPort = port; int f0 = fails;
        string dir = Path.Combine(root, "rv-data"), inb = Path.Combine(root, "rv-inbox");
        port = oldPort + 11;
        Bridge br = new Bridge(dir, inb, IPAddress.Loopback, port);
        try
        {
            fp = br.Fingerprint; br.WaitMs = 3000;
            string tok = br.TokenHex;
            string ext = Path.Combine(root, "外部原件.bin"); File.WriteAllBytes(ext, new byte[300000]);
            br.SendFile(ext); string fileId = LatestId(br);
            br.SendText("要撤回的文字"); string textId = LatestId(br);
            br.SendText("保留"); string keepId = LatestId(br);
            string ownPath = null; foreach (var e in br.Entries()) if (e.Id == textId) ownPath = e.Path;
            br.RevokeEntry(textId);
            Check(ListWith("/v1/list", tok, null).IndexOf(textId) < 0 && ListWith("/v1/list", tok, null).IndexOf("revoked") < 0, "撤回后 list 移除，旧客户端无 revoked 字段");
            string l6 = ListWith("/v1/list", tok, "X-PocketLink-Client: 6\r\n");
            Check(l6.Contains("\"revoked\":[\"" + textId + "\"]") && l6.Contains(keepId), "客户端 6 收到 revoked 列表");
            Check(ListWith("/v1/list", tok, "X-PocketLink-Client: 5\r\n").IndexOf("revoked") < 0, "客户端 5 兼容无 revoked");
            Check(Code("GET", "/v1/file/" + textId, tok, null, null) == 404, "撤回后拒绝下载");
            Check(ownPath != null && !File.Exists(ownPath), "撤回删除随传自存副本");
            Check(Ack(textId, 18, tok) == 404, "撤回后回执 404");
            bool revShown = false; foreach (var e in br.Entries()) if (e.Id == textId && e.Revoked && !e.Incoming) revShown = true;
            Check(revShown, "本机显示为已撤回");
            Check(Ack(keepId, 6, tok) == 200, "回执保留项");
            bool threw = false; try { br.RevokeEntry(keepId); } catch (InvalidOperationException) { threw = true; }
            Check(threw && ListWith("/v1/list", tok, null).Contains(keepId), "已回执禁止撤回");
            // wait 在撤回时被唤醒
            string after = LatestId(br); string wres = null;
            var wt = new System.Threading.Thread(delegate() { wres = ListWith("/v1/wait?after=" + after, tok, "X-PocketLink-Client: 6\r\n"); });
            var sw = System.Diagnostics.Stopwatch.StartNew(); wt.Start(); System.Threading.Thread.Sleep(400);
            br.RevokeEntry(fileId); wt.Join(5000);
            Check(wres != null && sw.ElapsedMilliseconds < 2500 && wres.Contains(fileId) && wres.IndexOf("\"id\":\"" + fileId) < 0, "撤回唤醒 wait 并下发撤回 ID");
            Check(File.Exists(ext) && new FileInfo(ext).Length == 300000, "撤回不删外部原件");
            // 在途下载被中断
            string big = Path.Combine(root, "在途.bin"); File.WriteAllBytes(big, new byte[8 << 20]);
            br.SendFile(big); string bigId = LatestId(br); int got = -1;
            var dt = new System.Threading.Thread(delegate() { try { got = GetBytes("/v1/file/" + bigId, tok, null).Length; } catch (Exception) { got = -2; } });
            dt.Start();
            for (int i = 0; i < 100 && br.SentBytes(bigId) < 0; i++) System.Threading.Thread.Sleep(10);
            br.RevokeEntry(bigId); dt.Join(10000);
            Check(got != (8 << 20) && File.Exists(big), "撤回中断在途下载，原件保留");
            br.Dispose();
            br = new Bridge(dir, inb, IPAddress.Loopback, port); tok = br.TokenHex;
            string after2 = ListWith("/v1/list", tok, "X-PocketLink-Client: 6\r\n");
            Check(after2.IndexOf("\"id\":\"" + textId) < 0 && after2.Contains(textId) && after2.Contains(bigId), "重启后撤回持久化，不回流");
            // 按 ID 删除收件，同名文件不受影响
            Check(Code("POST", "/v1/upload?kind=file&name=" + Uri.EscapeDataString("同名.txt"), tok, new byte[] { 65 }, null) == 200, "收到同名 1");
            Check(Code("POST", "/v1/upload?kind=file&name=" + Uri.EscapeDataString("同名.txt"), tok, new byte[] { 66 }, null) == 200, "收到同名 2");
            string firstIn = null, secondIn = null; string secondPath = null;
            foreach (var e in br.Entries()) if (e.Incoming) { if (firstIn == null) { firstIn = e.Id; } else { secondIn = e.Id; secondPath = e.Path; } }
            Check(br.RemoveReceived(firstIn) && !br.RemoveReceived(firstIn), "按 ID 删除收件记录，重复返回 false");
            bool keep2 = false; foreach (var e in br.Entries()) if (e.Id == secondIn) keep2 = true;
            Check(keep2 && File.Exists(secondPath), "同名另一条记录与文件保留");
            // 批量隐藏与撤销
            int n0 = br.Entries().Length;
            br.HideEntries(new[] { keepId, secondIn });
            Check(br.Entries().Length == n0 - 2, "批量删除记录");
            br.UnhideEntries(new[] { keepId, secondIn });
            Check(br.Entries().Length == n0, "撤销删除记录");
            br.SendWithCtrlEnter = true; br.Dispose();
            br = new Bridge(dir, inb, IPAddress.Loopback, port);
            Check(br.SendWithCtrlEnter, "发送键设置持久化");
            br.ClearSent();
            Check(br.RevokedIds().Length >= 3, "撤回全部后保留撤回 ID");
        }
        catch (Exception ex) { Console.WriteLine("FAIL 撤回异常 " + ex); fails++; }
        finally { br.Dispose(); fp = oldFp; port = oldPort; }
        return fails == f0;
    }

    static int CountItems(string tok, string clientHeader)
    {
        var r = Send(HeadOf("GET", "/v1/list", tok, null, null) + (clientHeader ?? ""), null);
        return System.Text.RegularExpressions.Regex.Matches(Encoding.UTF8.GetString(r.Body), "\"id\":").Count;
    }

    static int Outgoing(Bridge br) { int n = 0; foreach (var e in br.Entries()) if (!e.Incoming) n++; return n; }

    static bool Shown(Bridge br, string id) { foreach (var e in br.Entries()) if (e.Id == id) return true; return false; }

    // 0.5.1：隐藏只影响本机列表；文件、待收、回执、主文件夹不受影响；刷新/重启不复活。
    static bool HideSuite(string root)
    {
        string oldFp = fp; int oldPort = port; int f0 = fails;
        string dir = Path.Combine(root, "hide-data"), inb = Path.Combine(root, "hide-inbox");
        port = oldPort + 9;
        Bridge br = new Bridge(dir, inb, IPAddress.Loopback, port);
        try
        {
            fp = br.Fingerprint;
            string tok = br.TokenHex;
            br.SendText("同名"); string a = LatestId(br);
            br.SendText("同名"); string bId = LatestId(br);
            Check(Code("POST", "/v1/upload?kind=file&name=" + Uri.EscapeDataString("收到.txt"), tok, new byte[] { 65, 66 }, null) == 200, "收到一个文件");
            string inId = null; foreach (var e in br.Entries()) if (e.Incoming) inId = e.Id;
            string inFile = Path.Combine(inb, "收到.txt");
            long rev = br.Revision; int pend = br.PendingCount;
            br.HideEntry(a);
            Check(!Shown(br, a) && Shown(br, bId) && br.Revision > rev, "隐藏按 ID，同名另一条保留");
            Check(br.PendingCount == pend && CountItems(tok, null) == 2, "待收计数与手机列表不变");
            Check(Code("GET", "/v1/file/" + a, tok, null, null) == 200, "隐藏后手机仍可取");
            Check(Ack(a, 6, tok) == 200 && br.PendingCount == pend - 1, "隐藏后回执仍有效");
            br.HideEntry(inId);
            Check(!Shown(br, inId) && File.Exists(inFile) && FileOps.List(inb).Length == 1, "隐藏收件不删文件，主文件夹照常");
            br.HideEntry(a);
            Check(br.Entries().Length == 1, "重复隐藏幂等，刷新不复活");
            br.Dispose();
            br = new Bridge(dir, inb, IPAddress.Loopback, port); tok = br.TokenHex;
            Check(br.Entries().Length == 1 && Shown(br, bId) && br.PendingCount == pend - 1, "重启后仍隐藏，回执保留");
            br.HideAllEntries();
            Check(br.Entries().Length == 0 && CountItems(tok, null) == 2 && br.PendingCount == pend - 1, "清空本机记录不动待收");
            Check(File.Exists(inFile) && FileOps.List(inb).Length == 1, "清空本机记录不删文件");
            br.SendText("新消息"); string nId = LatestId(br);
            Check(br.Entries().Length == 1 && Shown(br, nId), "清空后新消息照常显示");
            Check(Code("POST", "/v1/upload?kind=text&name=n", tok, new byte[] { 67 }, null) == 200 && br.Entries().Length == 2, "清空后新收件照常显示");
            br.Dispose();
            br = new Bridge(dir, inb, IPAddress.Loopback, port);
            Check(br.Entries().Length == 2, "重启后新记录在，旧记录不复活");
        }
        catch (Exception ex) { Console.WriteLine("FAIL 隐藏异常 " + ex.Message); fails++; }
        finally { br.Dispose(); fp = oldFp; port = oldPort; }
        return fails == f0;
    }

    // 0.5：/v1/ack 鉴权、长度核对、幂等、持久化、新旧客户端条数、500 满载淘汰与拒绝、撤销后失效、在线状态。
    static bool AckSuite(string root)
    {
        string oldFp = fp; int oldPort = port; int f0 = fails;
        string dir = Path.Combine(root, "ack-data"), inb = Path.Combine(root, "ack-inbox");
        port = oldPort + 7;
        Bridge br = new Bridge(dir, inb, IPAddress.Loopback, port);
        try
        {
            fp = br.Fingerprint;
            Check(!br.PhoneOnline && br.LastContact == null, "未联系时显示未连接");
            br.SendText("回执");
            string tok = br.TokenHex, id = LatestId(br);
            Check(br.PhoneOnline && br.LastContact != null, "认证请求后估计在线");
            Check(br.PendingCount == 1, "待收数 1");
            Check(Ack(id, 6, null) == 401, "回执需鉴权");
            Check(Ack(id, 5, tok) == 409, "长度不符 409");
            Check(Ack("0123456789abcdef0123456789abcdef", 6, tok) == 404, "未知 id 404");
            Check(Ack("XYZ", 6, tok) == 400, "非法 id 400");
            Check(Code("POST", "/v1/ack?id=" + id + "&size=6", tok, new byte[] { 1 }, null) == 400, "回执带正文 400");
            Check(br.PendingCount == 1, "错误回执不改状态");
            Check(Ack(id, 6, tok) == 200 && Ack(id, 6, tok) == 200, "回执 200 且重复幂等");
            Check(br.PendingCount == 0 && br.Entries()[0].Acked, "记录标为手机已保存");
            br.Dispose();
            br = new Bridge(dir, inb, IPAddress.Loopback, port);
            Check(br.Entries().Length == 1 && br.Entries()[0].Acked && br.PendingCount == 0, "回执重启后保留");
            tok = br.TokenHex;
            for (int i = 0; i < 119; i++) br.SendText("条目 " + i);
            Check(CountItems(tok, null) == 100, "旧客户端只下发最新 100 条");
            Check(CountItems(tok, "x-pocketlink-client: 5\r\n") == 120, "新客户端（头不区分大小写）取全部 120 条");
            for (int i = 0; i < 380; i++) br.SendText("满载 " + i);
            Check(Outgoing(br) == 500, "上限 500 条");
            br.SendText("挤出已确认");
            Check(Outgoing(br) == 500 && Ack(id, 6, tok) == 404, "满载时淘汰最早的已确认项");
            bool threw = false;
            try { br.SendText("应被拒绝"); } catch (InvalidOperationException ex) { threw = ex.Message.Contains("待收已满"); }
            Check(threw && Outgoing(br) == 500 && br.PendingCount == 500, "全部未确认时拒绝发送并提示，不丢待收");
            string last = LatestId(br);
            br.Revoke();
            Check(Ack(last, 6, tok) == 401 && br.PendingCount == 500, "撤销后旧令牌回执无效");
            Check(br.LastContact == null && !br.PhoneOnline, "撤销后连接状态清零");
            br.ClearSent();
            Check(!File.Exists(Path.Combine(dir, "acks.idx")) || new FileInfo(Path.Combine(dir, "acks.idx")).Length == 0, "清空时清理回执索引");
        }
        catch (Exception ex) { Console.WriteLine("FAIL 回执异常 " + ex.Message); fails++; }
        finally { br.Dispose(); fp = oldFp; port = oldPort; }
        return fails == f0;
    }

    // 测试客户端：BouncyCastle TLS1.2，显式比对服务端证书 SHA256 指纹（与安卓端相同的信任模型）。
    sealed class PinClient : Org.BouncyCastle.Tls.DefaultTlsClient
    {
        public PinClient() : base(new Org.BouncyCastle.Tls.Crypto.Impl.BC.BcTlsCrypto(new Org.BouncyCastle.Security.SecureRandom())) { }
        protected override Org.BouncyCastle.Tls.ProtocolVersion[] GetSupportedVersions() { return Org.BouncyCastle.Tls.ProtocolVersion.TLSv12.Only(); }
        public override Org.BouncyCastle.Tls.TlsAuthentication GetAuthentication() { return new PinAuth(); }
    }

    sealed class PinAuth : Org.BouncyCastle.Tls.TlsAuthentication
    {
        public void NotifyServerCertificate(Org.BouncyCastle.Tls.TlsServerCertificate sc)
        {
            byte[] der = sc.Certificate.GetCertificateAt(0).GetEncoded();
            using (var sha = SHA256.Create())
                if (Hex(sha.ComputeHash(der)) != fp) throw new Org.BouncyCastle.Tls.TlsFatalAlert(Org.BouncyCastle.Tls.AlertDescription.bad_certificate);
        }
        public Org.BouncyCastle.Tls.TlsCredentials GetClientCredentials(Org.BouncyCastle.Tls.CertificateRequest r) { return null; }
    }

    sealed class Resp { public int Code; public string Head = ""; public byte[] Body = new byte[0]; }

    static Resp Send(string head, byte[] body)
    {
        using (var c = new System.Net.Sockets.TcpClient("127.0.0.1", port))
        {
            c.ReceiveTimeout = 15000;
            var proto = new Org.BouncyCastle.Tls.TlsClientProtocol(c.GetStream());
            proto.Connect(new PinClient());
            var s = proto.Stream;
            var hb = Encoding.UTF8.GetBytes(head + "\r\n");
            s.Write(hb, 0, hb.Length);
            if (body != null) s.Write(body, 0, body.Length);
            s.Flush();
            var r = new Resp();
            var hdr = new MemoryStream();
            int st = 0;
            while (st < 4)
            {
                int x = s.ReadByte();
                if (x < 0) break;
                hdr.WriteByte((byte)x);
                st = (x == '\r' && (st == 0 || st == 2)) || (x == '\n' && (st == 1 || st == 3)) ? st + 1 : (x == '\r' ? 1 : 0);
            }
            r.Head = Encoding.ASCII.GetString(hdr.ToArray());
            if (r.Head.Length < 12) { try { proto.Close(); } catch (Exception) { } return r; }
            r.Code = int.Parse(r.Head.Substring(9, 3));
            var m = System.Text.RegularExpressions.Regex.Match(r.Head, "Content-Length: (\\d+)");
            long len = m.Success ? long.Parse(m.Groups[1].Value) : 0;
            var ms = new MemoryStream();
            var buf = new byte[65536];
            while (len > 0) { int n = s.Read(buf, 0, (int)Math.Min(buf.Length, len)); if (n <= 0) break; ms.Write(buf, 0, n); len -= n; }
            r.Body = ms.ToArray();
            try { proto.Close(); } catch (Exception) { }
            return r;
        }
    }

    static string HeadOf(string method, string path, string tok, string range, long? len)
    {
        var sb = new StringBuilder(method + " " + path + " HTTP/1.1\r\nHost: 127.0.0.1\r\n");
        if (tok != null) sb.Append("Authorization: Bearer " + tok + "\r\n");
        if (range != null) sb.Append("Range: " + range + "\r\n");
        if (len.HasValue) sb.Append("Content-Length: " + len.Value + "\r\n");
        return sb.ToString();
    }

    static int Code(string method, string path, string tok, byte[] body, string range)
    {
        try { return Send(HeadOf(method, path, tok, range, body == null ? (long?)null : body.Length), body).Code; }
        catch (Exception) { return -1; }
    }

    static string Get(string path, string tok) { return Encoding.UTF8.GetString(GetBytes(path, tok, null)); }

    static byte[] GetBytes(string path, string tok, long? from)
    {
        var r = Send(HeadOf("GET", path, tok, from.HasValue ? "bytes=" + from.Value + "-" : null, null), null);
        if (r.Code != (from.HasValue ? 206 : 200)) throw new Exception("unexpected status " + r.Code);
        return r.Body;
    }

    static string Raw(string req)
    {
        int k = req.IndexOf("\r\n\r\n");
        return Send(req.Substring(0, k + 2), null).Head;
    }

    static string PlainHttp()
    {
        try
        {
            using (var c = new System.Net.Sockets.TcpClient("127.0.0.1", port))
            {
                c.ReceiveTimeout = 5000;
                var s = c.GetStream(); var q = Encoding.ASCII.GetBytes("GET /v1/list HTTP/1.1\r\n\r\n"); s.Write(q, 0, q.Length);
                var buf = new byte[512]; int n = s.Read(buf, 0, buf.Length);
                return Encoding.ASCII.GetString(buf, 0, Math.Max(0, n));
            }
        }
        catch (Exception) { return ""; }
    }

    static string Hex(byte[] b) { var sb = new StringBuilder(); foreach (byte x in b) sb.Append(x.ToString("x2")); return sb.ToString(); }

    static string LatestId(Bridge br)
    {
        string l = Get("/v1/list", br.TokenHex);
        int k = l.IndexOf("\"id\":\"");
        return k < 0 ? "" : l.Substring(k + 6, 32);
    }

    // 打开已认证的上传连接，只发出部分正文。
    static Org.BouncyCastle.Tls.TlsClientProtocol OpenUpload(System.Net.Sockets.TcpClient c, string name, string tok, int total, int sent)
    {
        c.ReceiveTimeout = 5000;
        var proto = new Org.BouncyCastle.Tls.TlsClientProtocol(c.GetStream());
        proto.Connect(new PinClient());
        var hb = Encoding.UTF8.GetBytes(HeadOf("POST", "/v1/upload?kind=file&name=" + name, tok, null, total) + "\r\n");
        proto.Stream.Write(hb, 0, hb.Length);
        proto.Stream.Write(new byte[sent], 0, sent);
        proto.Stream.Flush();
        return proto;
    }

    static bool Truncated(string tok)
    {
        try
        {
            using (var c = new System.Net.Sockets.TcpClient("127.0.0.1", port))
            { OpenUpload(c, "cut.bin", tok, 100000, 1000); System.Threading.Thread.Sleep(300); }
        }
        catch (Exception) { return false; }
        for (int i = 0; i < 30; i++)
        {
            System.Threading.Thread.Sleep(100);
            bool any = false;
            foreach (var d in new[] { b.MainFolder }) if (Directory.GetFiles(d, ".*.part").Length > 0) any = true;
            if (!any) return true;
        }
        return false;
    }

    static bool SlowUploadRevoked(Bridge br, string dir)
    {
        try
        {
            using (var c = new System.Net.Sockets.TcpClient("127.0.0.1", port))
            {
                var proto = OpenUpload(c, "slow.bin", br.TokenHex, 2000, 1000);
                System.Threading.Thread.Sleep(300);
                br.Revoke();
                try { proto.Stream.Write(new byte[1000], 0, 1000); proto.Stream.Flush(); proto.Stream.ReadByte(); } catch (Exception) { }
            }
        }
        catch (Exception) { return false; }
        System.Threading.Thread.Sleep(500);
        return !File.Exists(Path.Combine(dir, "slow.bin")) && Directory.GetFiles(dir, ".*.part").Length == 0;
    }
}
