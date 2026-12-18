using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.Globalization;
using System.IO;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using System.Threading;
using Org.BouncyCastle.Crypto;
using Org.BouncyCastle.Crypto.Parameters;
using Org.BouncyCastle.Tls;
using Org.BouncyCastle.Tls.Crypto;
using Org.BouncyCastle.Tls.Crypto.Impl.BC;

// 界面使用的历史条目（收到或发出）。
public sealed class TransferEntry
{
    public string Id, Name, Kind, Path;
    public bool Incoming;
    // 发出项：手机已回执确认保存；原文件（引用的普通文件）已变更或丢失。
    public bool Acked, SourceChanged;
    // 发出项已被电脑撤回（不再可领取；手机已落盘的副本不受影响）。
    public bool Revoked;
    // 发出项正在被手机下载时已发送的字节数；无在途下载为 -1。
    public long Sent = -1;
    public long Size, Time;
}

// PocketLink v1 server. Windows side is HTTPS server on port 43786.
public sealed class Bridge : IDisposable
{
    public const int DefaultPort = 43786;
    const int MaxItems = 500, LegacyItems = 100, MaxReceived = 500, MaxConn = 16, MaxHeader = 16384;
    internal const long OnlineMs = 45000;
    const long MaxUpload = 2147483648L;
    const int MaxText = 1048576;

    sealed class Item
    {
        public string Id, Name, Kind, Path; public long Size, Time, Modified; public bool Owned, Acked;
    }

    // 已撤回的发出项：只保留显示所需信息，最近 500 条。
    sealed class Gone { public string Id, Name, Kind; public long Size, Time; }

    readonly object gate = new object();
    readonly List<Item> outbox = new List<Item>();
    readonly List<Item> received = new List<Item>();
    readonly List<Gone> revoked = new List<Gone>();   // 最新在前
    readonly Dictionary<string, long> sending = new Dictionary<string, long>();
    long revokeGen;
    readonly string dataDir, outDir, indexPath, recvPath, settingsPath, ackPath, hidePath, revokedPath;
    readonly HashSet<string> hidden = new HashSet<string>();
    string inboxDir;
    long revision = 1;
    RsaPrivateCrtKeyParameters tlsKey;
    byte[] certDer;
    readonly BcTlsCrypto tlsCrypto = new BcTlsCrypto(new Org.BouncyCastle.Security.SecureRandom());
    readonly string fingerprint;
    readonly TcpListener listener;
    readonly SemaphoreSlim slots = new SemaphoreSlim(MaxConn);
    readonly int port;
    byte[] token;
    long tokenGen;
    readonly HashSet<TcpClient> authed = new HashSet<TcpClient>();
    string warning;
    long lastContact;  // 当前令牌下最近一次认证请求（UTC ticks），撤销清零
    int waiting;       // 当前令牌下挂起中的 /v1/wait 数
    volatile bool stopped;
    internal int WaitMs = 20000;
    internal int HeadMs = 10000;

    public Bridge() : this(DefaultDataDir(), DefaultInbox(), IPAddress.Any, DefaultPort) { }

    static string PortableRoot()
    {
        string baseDir = AppDomain.CurrentDomain.BaseDirectory;
        return Path.Combine(baseDir, "随传数据");
    }

    static string CheckedFolder(string requested, string portable)
    {
        string alt = Path.Combine(PortableRoot(), portable);
        if (Directory.Exists(alt) || File.Exists(Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "portable.flag")))
            return alt;
        try {
            Directory.CreateDirectory(requested);
            using (var probe = new FileStream(Path.Combine(requested, ".probe-" + Guid.NewGuid().ToString("N")),
                FileMode.CreateNew, FileAccess.Write, FileShare.None, 1, FileOptions.DeleteOnClose)) { }
            return requested;
        }
        catch (UnauthorizedAccessException) { return alt; }
        catch (IOException) { return alt; }
    }

    internal Bridge(string dataDir, string inboxDir, IPAddress bind, int port)
    {
        this.dataDir = dataDir; this.inboxDir = inboxDir; this.port = port;
        outDir = System.IO.Path.Combine(dataDir, "outbox");
        indexPath = System.IO.Path.Combine(dataDir, "outbox.idx");
        recvPath = System.IO.Path.Combine(dataDir, "received.idx");
        settingsPath = System.IO.Path.Combine(dataDir, "settings.txt");
        ackPath = System.IO.Path.Combine(dataDir, "acks.idx");
        hidePath = System.IO.Path.Combine(dataDir, "hidden.idx");
        revokedPath = System.IO.Path.Combine(dataDir, "revoked.idx");
        Directory.CreateDirectory(outDir);
        LoadSettings();
        if (!File.Exists(settingsPath)) Directory.CreateDirectory(this.inboxDir);
        LoadCert();
        using (var sha = SHA256.Create()) fingerprint = Hex(sha.ComputeHash(certDer));
        token = LoadSecret("token.bin", 32);
        CleanPartials();
        LoadIndex();
        LoadAcks();
        LoadReceived();
        LoadRevoked();
        LoadHidden();
        listener = new TcpListener(bind, port);
        listener.Start(64);
        var t = new Thread(AcceptLoop) { IsBackground = true, Name = "PocketLink" };
        t.Start();
    }

    static string DefaultDataDir()
    {
        return CheckedFolder(System.IO.Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "PocketLink"), "data");
    }

    static string DefaultInbox()
    {
        return CheckedFolder(System.IO.Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), "Downloads", "随传"), "收件箱");
    }

    internal string Fingerprint { get { return fingerprint; } }
    internal string TokenHex { get { lock (gate) return Hex(token); } }

    // ---------- public API for PanelWindow ----------

    public string[] Addresses()
    {
        var list = new List<string>();
        foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
        {
            if (ni.OperationalStatus != OperationalStatus.Up || ni.NetworkInterfaceType == NetworkInterfaceType.Loopback) continue;
            foreach (var ua in ni.GetIPProperties().UnicastAddresses)
            {
                var a = ua.Address;
                if (a.AddressFamily == AddressFamily.InterNetwork && IsPrivate(a) && !list.Contains(a.ToString()))
                    list.Add(a.ToString());
            }
        }
        return list.ToArray();
    }

    public Image Pairing(string ip) { return QrCode.Render(PairText(ip), 360); }

    public string PairText(string ip)
    {
        IPAddress a;
        if (!IPAddress.TryParse(ip, out a) || a.AddressFamily != AddressFamily.InterNetwork || !IsPrivate(a))
            throw new ArgumentException("只能使用私网 IPv4 地址");
        return "pl1:" + a + ":" + port + ":" + fingerprint + ":" + TokenHex;
    }

    public void SendText(string s)
    {
        if (string.IsNullOrEmpty(s)) throw new ArgumentException("文字为空");
        byte[] b = new UTF8Encoding(false).GetBytes(s);
        if (b.Length > MaxText) throw new ArgumentException("文字超过 1MiB");
        AddOwned("text", "文字 " + DateTime.Now.ToString("yyyy-MM-dd HHmmss") + ".txt", ".txt", b);
    }

    public void SendPng(byte[] png)
    {
        if (png == null || png.Length == 0) throw new ArgumentException("图片为空");
        AddOwned("image", "截图 " + DateTime.Now.ToString("yyyy-MM-dd HHmmss") + ".png", ".png", png);
    }

    public void SendFile(string path)
    {
        var fi = new FileInfo(path);
        if (!fi.Exists) throw new FileNotFoundException("文件不存在");
        if (fi.Length > MaxUpload) throw new ArgumentException("文件超过 2GiB");
        string kind = IsImageExt(fi.Extension) ? "image" : "file";
        Add(new Item { Id = NewId(), Name = fi.Name, Kind = kind, Path = fi.FullName, Size = fi.Length, Modified = fi.LastWriteTimeUtc.Ticks, Time = Now(), Owned = false });
    }

    // 待手机确认保存的发出项数量。
    public int PendingCount { get { lock (gate) { int n = 0; foreach (var x in outbox) if (!x.Acked) n++; return n; } } }

    // 最近一次认证联系时间（本地时间）；撤销后或从未联系为 null。
    public DateTime? LastContact { get { lock (gate) return lastContact == 0 ? (DateTime?)null : new DateTime(lastContact, DateTimeKind.Utc).ToLocalTime(); } }

    // 估计在线：有挂起的等待请求，或 45 秒内有认证请求。
    public bool PhoneOnline
    {
        get { lock (gate) return waiting > 0 || (lastContact != 0 && (DateTime.UtcNow.Ticks - lastContact) < OnlineMs * TimeSpan.TicksPerMillisecond); }
    }

    public string[] History()
    {
        var r = new List<string>();
        foreach (var e in Entries())
            r.Add(Stamp(e.Time) + "  " + (e.Incoming ? "收到" : "发出") + "  " + e.Name + "  " + SizeText(e.Size));
        return r.ToArray();
    }

    // 收发历史，最新在前。
    public TransferEntry[] Entries()
    {
        var r = new List<TransferEntry>();
        lock (gate)
        {
            foreach (var it in received) if (!hidden.Contains(it.Id)) r.Add(new TransferEntry { Id = it.Id, Name = it.Name, Kind = it.Kind, Path = it.Path, Size = it.Size, Time = it.Time, Incoming = true });
            foreach (var it in outbox) if (!hidden.Contains(it.Id))
            {
                long sent; if (!sending.TryGetValue(it.Id, out sent)) sent = -1;
                r.Add(new TransferEntry { Id = it.Id, Name = it.Name, Kind = it.Kind, Path = it.Path, Size = it.Size, Time = it.Time, Incoming = false, Acked = it.Acked, SourceChanged = !it.Owned && !it.Acked && Changed(it), Sent = sent });
            }
            foreach (var g in revoked) if (!hidden.Contains(g.Id)) r.Add(new TransferEntry { Id = g.Id, Name = g.Name, Kind = g.Kind, Size = g.Size, Time = g.Time, Incoming = false, Revoked = true });
        }
        r.Sort(delegate(TransferEntry a, TransferEntry b) { return b.Time.CompareTo(a.Time); });
        return r.ToArray();
    }

    // 历史每次变化递增，供界面低成本轮询。
    public long Revision { get { lock (gate) return revision; } }

    public string MainFolder { get { lock (gate) return inboxDir; } }

    // 是否有手机正在下载发出项（界面据此刷新进度）。
    public bool Busy { get { lock (gate) return sending.Count > 0; } }

    // 在途下载已发送字节；无在途下载返回 -1。
    public long SentBytes(string id) { lock (gate) { long v; return id != null && sending.TryGetValue(id, out v) ? v : -1; } }

    // 更改主文件夹：持久化，之后收到的文件存入新位置，旧文件不移动。
    public void SetMainFolder(string path)
    {
        if (string.IsNullOrEmpty(path)) throw new ArgumentException("路径为空");
        string full = System.IO.Path.GetFullPath(path);
        Directory.CreateDirectory(full);
        using (new FileStream(System.IO.Path.Combine(full, ".probe-" + Guid.NewGuid().ToString("N")),
            FileMode.CreateNew, FileAccess.Write, FileShare.None, 1, FileOptions.DeleteOnClose)) { }
        lock (gate)
        {
            inboxDir = full;
            mainSet = true;
            SaveSettings();
            revision++;
        }
    }

    bool mainSet, closeToTray = true, ctrlEnter;

    // 输入框发送键：false = Enter 发送、Shift+Enter 换行（默认）；true = Ctrl+Enter 发送、Enter 换行。
    public bool SendWithCtrlEnter
    {
        get { lock (gate) return ctrlEnter; }
        set { lock (gate) { if (ctrlEnter == value) return; ctrlEnter = value; SaveSettings(); } }
    }

    // 点窗口关闭按钮时隐藏到托盘（默认）还是直接退出。
    public bool CloseToTray
    {
        get { lock (gate) return closeToTray; }
        set { lock (gate) { if (closeToTray == value) return; closeToTray = value; SaveSettings(); } }
    }

    void SaveSettings()
    {
        var sb = new StringBuilder();
        if (mainSet) sb.Append("main=").Append(B64(inboxDir)).Append('\n');
        sb.Append("closeToTray=").Append(closeToTray ? "1" : "0").Append('\n');
        if (ctrlEnter) sb.Append("ctrlEnter=1\n");
        WriteAtomic(settingsPath, sb.ToString());
    }

    public void OpenInbox()
    {
        string d = MainFolder;
        Directory.CreateDirectory(d);
        Process.Start(new ProcessStartInfo("explorer.exe", "\"" + d + "\"") { UseShellExecute = false });
    }

    // 在资源管理器中定位文件，不执行文件本身。
    public void Reveal(string path)
    {
        if (string.IsNullOrEmpty(path) || !File.Exists(path)) throw new FileNotFoundException("文件已不存在");
        string full = System.IO.Path.GetFullPath(path);
        Process.Start(new ProcessStartInfo("explorer.exe", "/select,\"" + full + "\"") { UseShellExecute = false });
    }

    public void Revoke()
    {
        var t = new byte[32];
        using (var rng = RandomNumberGenerator.Create()) rng.GetBytes(t);
        SaveSecret("token.bin", t);
        TcpClient[] old;
        lock (gate)
        {
            token = t; tokenGen++;
            lastContact = 0;
            old = new TcpClient[authed.Count]; authed.CopyTo(old); authed.Clear();
            Monitor.PulseAll(gate);
        }
        foreach (var c in old) { try { c.Close(); } catch (Exception) { } }
    }

    // 后台出现需要用户知道的问题（例如收件记录未能保存），取出后清空。
    public string TakeWarning() { lock (gate) { string w = warning; warning = null; return w; } }

    // 界面重命名了已收到的文件：同步收件记录。
    public void FileRenamed(string oldPath, string newPath)
    {
        if (string.IsNullOrEmpty(oldPath) || string.IsNullOrEmpty(newPath)) return;
        lock (gate)
        {
            var copy = CloneList(received); bool hit = false;
            for (int i = 0; i < copy.Count; i++)
                if (SamePath(copy[i].Path, oldPath))
                {
                    var o = copy[i];
                    copy[i] = new Item { Id = o.Id, Name = System.IO.Path.GetFileName(newPath), Kind = o.Kind, Path = newPath, Size = o.Size, Time = o.Time };
                    hit = true;
                }
            if (!hit) return;
            WriteAtomic(recvPath, ReceivedText(copy));
            received.Clear(); received.AddRange(copy); revision++;
        }
    }

    // 界面把已收到的文件移至回收站：移除对应收件记录。
    public void FileRemoved(string path)
    {
        if (string.IsNullOrEmpty(path)) return;
        lock (gate)
        {
            var copy = CloneList(received);
            if (copy.RemoveAll(delegate(Item x) { return SamePath(x.Path, path); }) == 0) return;
            WriteAtomic(recvPath, ReceivedText(copy));
            received.Clear(); received.AddRange(copy); revision++;
        }
    }

    // 按 ID 移除一条收件记录（本机文件已由界面移至回收站后调用）；未找到返回 false。写盘失败抛出，记录保留。
    public bool RemoveReceived(string id)
    {
        if (!IsId(id)) throw new ArgumentException("记录无效");
        lock (gate)
        {
            var copy = CloneList(received);
            if (copy.RemoveAll(delegate(Item x) { return x.Id == id; }) == 0) return false;
            WriteAtomic(recvPath, ReceivedText(copy));
            received.Clear(); received.AddRange(copy); revision++;
            return true;
        }
    }

    // 撤回一条尚未回执的发出项：从 list/wait 移除，拒绝新的下载并中断在途下载。
    // 只删除随传自己保存的副本（文字、截图），外部原文件不动；手机已落盘的副本不受影响。
    public void RevokeEntry(string id)
    {
        if (!IsId(id)) throw new ArgumentException("记录无效");
        Item gone;
        lock (gate)
        {
            int k = outbox.FindIndex(delegate(Item x) { return x.Id == id; });
            if (k < 0)
            {
                if (revoked.Exists(delegate(Gone g) { return g.Id == id; })) return;
                throw new InvalidOperationException("这条记录不在待收中，无法撤回");
            }
            gone = outbox[k];
            if (gone.Acked) throw new InvalidOperationException("手机已确认保存这条内容，无法撤回");
            var copy = CloneList(outbox); copy.RemoveAt(k);
            var rv = new List<Gone>(revoked);
            rv.Insert(0, new Gone { Id = gone.Id, Name = gone.Name, Kind = gone.Kind, Size = gone.Size, Time = gone.Time });
            while (rv.Count > MaxItems) rv.RemoveAt(rv.Count - 1);
            // 先记撤回，再改索引：中途失败时重启也不会把撤回项重新下发。
            WriteAtomic(revokedPath, RevokedText(rv));
            try { WriteAtomic(indexPath, IndexText(copy)); }
            catch (Exception) { try { WriteAtomic(revokedPath, RevokedText(revoked)); } catch (Exception) { } throw; }
            try { WriteAtomic(ackPath, AckText(copy)); } catch (Exception) { }
            outbox.Clear(); outbox.AddRange(copy);
            revoked.Clear(); revoked.AddRange(rv);
            revokeGen++; revision++;
            Monitor.PulseAll(gate);
        }
        if (gone.Owned) TryDelete(gone.Path);
    }

    // 最近撤回的 ID（最新在前）。
    public string[] RevokedIds() { lock (gate) { var a = new string[revoked.Count]; for (int i = 0; i < a.Length; i++) a[i] = revoked[i].Id; return a; } }

    static string RevokedText(List<Gone> l)
    {
        var sb = new StringBuilder();
        foreach (var g in l)
            sb.Append(g.Id).Append('\t').Append(B64(g.Name)).Append('\t').Append(g.Kind).Append('\t')
              .Append(g.Size).Append('\t').Append(g.Time).Append('\n');
        return sb.ToString();
    }

    void LoadRevoked()
    {
        try
        {
            if (!File.Exists(revokedPath)) return;
            bool bad = false;
            foreach (var line in File.ReadAllLines(revokedPath))
            {
                if (line.Length == 0) continue;
                var f = line.Split('\t'); long sz, t;
                if (f.Length != 5 || !IsId(f[0]) || !long.TryParse(f[3], NumberStyles.Integer, CultureInfo.InvariantCulture, out sz)
                    || !long.TryParse(f[4], NumberStyles.Integer, CultureInfo.InvariantCulture, out t)) { bad = true; continue; }
                string name; try { name = UnB64(f[1]); } catch (Exception) { bad = true; continue; }
                if (revoked.Count < MaxItems) revoked.Add(new Gone { Id = f[0], Name = name, Kind = f[2], Size = sz, Time = t });
            }
            if (bad) Backup(revokedPath);
            // 旧版或中途失败遗留：撤回过的 ID 绝不再出现在待收中。
            var set = new HashSet<string>(); foreach (var g in revoked) set.Add(g.Id);
            if (outbox.RemoveAll(delegate(Item x) { return set.Contains(x.Id); }) > 0) { try { WriteAtomic(indexPath, IndexText(outbox)); } catch (Exception) { } }
        }
        catch (Exception) { Backup(revokedPath); }
    }

    static List<Item> CloneList(List<Item> l) { return new List<Item>(l); }

    static bool SamePath(string a, string b)
    {
        try { return string.Equals(System.IO.Path.GetFullPath(a), System.IO.Path.GetFullPath(b), StringComparison.OrdinalIgnoreCase); }
        catch (Exception) { return false; }
    }

    public void ClearSent()
    {
        lock (gate)
        {
            // 未回执的待收项记为撤回，新版手机据此清理待收；已回执的不算撤回。
            var rv = new List<Gone>();
            foreach (var it in outbox) if (!it.Acked) rv.Add(new Gone { Id = it.Id, Name = it.Name, Kind = it.Kind, Size = it.Size, Time = it.Time });
            foreach (var g in revoked) if (rv.Count < MaxItems && !rv.Exists(delegate(Gone y) { return y.Id == g.Id; })) rv.Add(g);
            WriteAtomic(revokedPath, RevokedText(rv));
            WriteAtomic(indexPath, "");
            WriteAtomic(recvPath, "");
            WriteAtomic(ackPath, "");
            foreach (var it in outbox) if (it.Owned) TryDelete(it.Path);
            outbox.Clear();
            revoked.Clear(); revoked.AddRange(rv); revokeGen++;
            // 清空历史：撤回记录只留给手机同步，本机列表不再显示。
            var hid = new HashSet<string>(); foreach (var g in rv) hid.Add(g.Id);
            try { SaveHidden(hid); } catch (Exception) { hidden.Clear(); hidden.UnionWith(hid); }
            received.Clear(); // 只清记录，主文件夹中已接收的文件保留
            revision++;
            Monitor.PulseAll(gate);
        }
    }

    // 仅从本机列表隐藏一条记录（按 ID 持久化）；不删文件、不动索引、待收与回执。
    public void HideEntry(string id)
    {
        if (!IsId(id)) throw new ArgumentException("记录无效");
        lock (gate)
        {
            if (hidden.Contains(id)) return;
            var next = new HashSet<string>(hidden); next.Add(id);
            SaveHidden(next);
        }
    }

    // 隐藏当前全部记录；之后的新记录照常显示。
    public void HideAllEntries()
    {
        lock (gate)
        {
            var next = new HashSet<string>(hidden);
            foreach (var it in received) next.Add(it.Id);
            foreach (var it in outbox) next.Add(it.Id);
            foreach (var g in revoked) next.Add(g.Id);
            SaveHidden(next);
        }
    }

    // 批量隐藏（多选删除记录）；一次写盘。
    public void HideEntries(string[] ids)
    {
        if (ids == null) return;
        foreach (var id in ids) if (!IsId(id)) throw new ArgumentException("记录无效");
        lock (gate)
        {
            var next = new HashSet<string>(hidden); int n = next.Count;
            foreach (var id in ids) next.Add(id);
            if (next.Count != n) SaveHidden(next);
        }
    }

    // 撤销隐藏（删除记录后的 5 秒撤销）。
    public void UnhideEntries(string[] ids)
    {
        if (ids == null) return;
        lock (gate)
        {
            var next = new HashSet<string>(hidden); int n = next.Count;
            foreach (var id in ids) next.Remove(id);
            if (next.Count != n) SaveHidden(next);
        }
    }

    // 先写盘再换内存；只保留仍存在的 ID，避免文件无限增长。调用方持有 gate。
    void SaveHidden(HashSet<string> next)
    {
        var live = new HashSet<string>();
        foreach (var it in received) live.Add(it.Id);
        foreach (var it in outbox) live.Add(it.Id);
        foreach (var g in revoked) live.Add(g.Id);
        next.IntersectWith(live);
        var sb = new StringBuilder();
        foreach (var id in next) sb.Append(id).Append('\n');
        WriteAtomic(hidePath, sb.ToString());
        hidden.Clear(); hidden.UnionWith(next);
        revision++;
    }

    void LoadHidden()
    {
        try { if (File.Exists(hidePath)) foreach (var line in File.ReadAllLines(hidePath)) { string t = line.Trim(); if (IsId(t)) hidden.Add(t); } }
        catch (Exception) { Backup(hidePath); }
    }

    public void Dispose()
    {
        stopped = true;
        try { listener.Stop(); } catch (Exception) { }
    }

    // ---------- storage ----------

    void AddOwned(string kind, string name, string ext, byte[] data)
    {
        string id = NewId();
        string p = System.IO.Path.Combine(outDir, id + ext);
        File.WriteAllBytes(p, data);
        try { Add(new Item { Id = id, Name = name, Kind = kind, Path = p, Size = data.Length, Time = Now(), Owned = true }); }
        catch (Exception) { TryDelete(p); throw; }
    }

    // 先写索引，成功后才改内存并删除被挤出的旧文件；写失败时内存和磁盘都保持原样。
    // 满 500 项时只淘汰最早的已确认项；全部未确认则拒绝，不丢待收条目。
    void Add(Item it)
    {
        lock (gate)
        {
            var copy = CloneList(outbox);
            var dropped = new List<Item>();
            while (copy.Count >= MaxItems)
            {
                int k = copy.FindLastIndex(delegate(Item x) { return x.Acked; });
                if (k < 0) throw new InvalidOperationException("待收已满 " + MaxItems + " 条且都未被手机确认，请先在手机上接收部分内容，或清空记录后再发送");
                dropped.Add(copy[k]); copy.RemoveAt(k);
            }
            if (copy.Count > 0 && it.Time <= copy[0].Time) it.Time = copy[0].Time + 1;
            copy.Insert(0, it);
            WriteAtomic(indexPath, IndexText(copy));
            if (dropped.Count > 0) { try { WriteAtomic(ackPath, AckText(copy)); } catch (Exception) { } }
            outbox.Clear(); outbox.AddRange(copy);
            foreach (var old in dropped) if (old.Owned) TryDelete(old.Path);
            revision++;
            Monitor.PulseAll(gate);
        }
    }

    internal static void WriteAtomic(string path, string text) { WriteAtomic(path, new UTF8Encoding(false).GetBytes(text)); }

    // 写临时文件并刷盘后整体替换；失败时抛出，原文件不受影响。
    internal static void WriteAtomic(string path, byte[] data)
    {
        string tmp = path + "." + Guid.NewGuid().ToString("N") + ".tmp";
        try
        {
            using (var fs = new FileStream(tmp, FileMode.CreateNew, FileAccess.Write, FileShare.None))
            { fs.Write(data, 0, data.Length); fs.Flush(true); }
            if (!File.Exists(path)) File.Move(tmp, path);
            else File.Replace(tmp, path, null, true);
        }
        finally { TryDelete(tmp); }
    }

    void LoadSettings()
    {
        try
        {
            if (!File.Exists(settingsPath)) return;
            foreach (var line in File.ReadAllLines(settingsPath))
                if (line.StartsWith("main="))
                {
                    string p = UnB64(line.Substring(5));
                    if (System.IO.Path.IsPathRooted(p)) { inboxDir = p; mainSet = true; }
                }
                else if (line.StartsWith("closeToTray=")) closeToTray = line.Substring(12).Trim() != "0";
                else if (line.StartsWith("ctrlEnter=")) ctrlEnter = line.Substring(10).Trim() == "1";
        }
        catch (Exception) { }
    }

    void SaveReceived() { WriteAtomic(recvPath, ReceivedText(received)); }

    static string ReceivedText(List<Item> l)
    {
        var sb = new StringBuilder();
        foreach (var it in l)
            sb.Append(it.Id).Append('\t').Append(B64(it.Name)).Append('\t').Append(it.Kind).Append('\t')
              .Append(B64(it.Path)).Append('\t').Append(it.Size).Append('\t').Append(it.Time).Append('\n');
        return sb.ToString();
    }

    // 逐行读取：坏行跳过，原文件另存一份 .bad 备份以便排查。
    static List<string[]> ReadRows(string path, int fields)
    {
        var rows = new List<string[]>();
        if (!File.Exists(path)) return rows;
        string[] lines;
        try { lines = File.ReadAllLines(path); } catch (Exception) { Backup(path); return rows; }
        bool bad = false;
        foreach (var line in lines)
        {
            if (line.Length == 0) continue;
            var f = line.Split('\t');
            long n;
            if (f.Length != fields || !IsId(f[0]) || !long.TryParse(f[4], NumberStyles.Integer, CultureInfo.InvariantCulture, out n)
                || !long.TryParse(f[5], NumberStyles.Integer, CultureInfo.InvariantCulture, out n)
                || (fields == 8 && !long.TryParse(f[7], NumberStyles.Integer, CultureInfo.InvariantCulture, out n)))
            { bad = true; continue; }
            try { f[1] = UnB64(f[1]); f[3] = UnB64(f[3]); } catch (Exception) { bad = true; continue; }
            rows.Add(f);
        }
        if (bad) Backup(path);
        return rows;
    }

    static void Backup(string path) { try { File.Copy(path, path + ".bad", true); } catch (Exception) { } }

    void LoadReceived()
    {
        foreach (var f in ReadRows(recvPath, 6))
            received.Add(new Item { Id = f[0], Name = f[1], Kind = f[2], Path = f[3],
                Size = long.Parse(f[4], CultureInfo.InvariantCulture), Time = long.Parse(f[5], CultureInfo.InvariantCulture) });
    }

    static string IndexText(List<Item> l)
    {
        var sb = new StringBuilder();
        foreach (var it in l)
            sb.Append(it.Id).Append('\t').Append(B64(it.Name)).Append('\t').Append(it.Kind).Append('\t')
              .Append(B64(it.Path)).Append('\t').Append(it.Size).Append('\t').Append(it.Time).Append('\t')
              .Append(it.Owned ? "1" : "0").Append('\t').Append(it.Modified).Append('\n');
        return sb.ToString();
    }

    void LoadIndex()
    {
        foreach (var f in ReadRows(indexPath, 8))
            outbox.Add(new Item { Id = f[0], Name = f[1], Kind = f[2], Path = f[3],
                Size = long.Parse(f[4], CultureInfo.InvariantCulture), Time = long.Parse(f[5], CultureInfo.InvariantCulture), Owned = f[6] == "1", Modified = long.Parse(f[7], CultureInfo.InvariantCulture) });
    }

    // 回执独立存放在 acks.idx（每行一个 id），旧版索引格式不变。
    static string AckText(List<Item> l)
    {
        var sb = new StringBuilder();
        foreach (var it in l) if (it.Acked) sb.Append(it.Id).Append('\n');
        return sb.ToString();
    }

    void LoadAcks()
    {
        try
        {
            if (!File.Exists(ackPath)) return;
            var set = new HashSet<string>();
            foreach (var line in File.ReadAllLines(ackPath)) { string t = line.Trim(); if (IsId(t)) set.Add(t); }
            foreach (var it in outbox) if (set.Contains(it.Id)) it.Acked = true;
        }
        catch (Exception) { Backup(ackPath); }
    }

    static bool Changed(Item it)
    {
        try { var fi = new FileInfo(it.Path); return !fi.Exists || fi.Length != it.Size || fi.LastWriteTimeUtc.Ticks != it.Modified; }
        catch (Exception) { return true; }
    }

    // 接收中的临时文件登记在 partials.lst；只清理登记过、且名字符合本程序格式的文件，不做通配删除。
    string PartialsPath { get { return System.IO.Path.Combine(dataDir, "partials.lst"); } }
    readonly object partLock = new object();

    static bool IsOwnPartial(string p)
    {
        string n = System.IO.Path.GetFileName(p ?? "");
        return n.Length == 38 && n[0] == '.' && n.EndsWith(".part", StringComparison.Ordinal) && IsHex32(n.Substring(1, 32));
    }

    void TrackPartial(string p, bool add)
    {
        lock (partLock)
        {
            var l = new List<string>();
            try { if (File.Exists(PartialsPath)) l.AddRange(File.ReadAllLines(PartialsPath)); } catch (Exception) { }
            string line = B64(p);
            l.RemoveAll(delegate(string s) { return s == line || s.Length == 0; });
            if (add) l.Add(line);
            WriteAtomic(PartialsPath, string.Join("\n", l.ToArray()));
        }
    }

    void CleanPartials()
    {
        lock (partLock)
        {
            try
            {
                if (!File.Exists(PartialsPath)) return;
                foreach (var line in File.ReadAllLines(PartialsPath))
                {
                    string p; try { p = UnB64(line.Trim()); } catch (Exception) { continue; }
                    if (IsOwnPartial(p)) TryDelete(p);
                }
                WriteAtomic(PartialsPath, "");
            }
            catch (Exception) { }
        }
    }

    // 自签 RSA 证书：私钥只在内存，落盘为 DPAPI(CurrentUser) 加密的 PKCS#8；证书 DER 明文存放。
    void LoadCert()
    {
        string kp = System.IO.Path.Combine(dataDir, "tls-key.bin"), cp = System.IO.Path.Combine(dataDir, "tls-cert.der");
        if (File.Exists(kp) && File.Exists(cp))
        {
            try
            {
                byte[] pk = ProtectedData.Unprotect(File.ReadAllBytes(kp), null, DataProtectionScope.CurrentUser);
                var key = (RsaPrivateCrtKeyParameters)Org.BouncyCastle.Security.PrivateKeyFactory.CreateKey(pk);
                byte[] der = File.ReadAllBytes(cp);
                var x = new Org.BouncyCastle.X509.X509CertificateParser().ReadCertificate(der);
                var pub = (RsaKeyParameters)x.GetPublicKey();
                if (pub.Modulus.Equals(key.Modulus)) { tlsKey = key; certDer = der; return; }
            }
            catch (Exception) { }
        }
        var gen = new Org.BouncyCastle.Crypto.Generators.RsaKeyPairGenerator();
        gen.Init(new Org.BouncyCastle.Crypto.KeyGenerationParameters(new Org.BouncyCastle.Security.SecureRandom(), 2048));
        var pair = gen.GenerateKeyPair();
        var cg = new Org.BouncyCastle.X509.X509V3CertificateGenerator();
        var serial = new byte[16];
        using (var rng = RandomNumberGenerator.Create()) rng.GetBytes(serial);
        serial[0] &= 0x7f; serial[0] |= 0x01;
        var dn = new Org.BouncyCastle.Asn1.X509.X509Name("CN=PocketLink");
        cg.SetSerialNumber(new Org.BouncyCastle.Math.BigInteger(1, serial));
        cg.SetIssuerDN(dn); cg.SetSubjectDN(dn);
        cg.SetNotBefore(DateTime.UtcNow.AddDays(-1)); cg.SetNotAfter(DateTime.UtcNow.AddYears(20));
        cg.SetPublicKey(pair.Public);
        cg.AddExtension(Org.BouncyCastle.Asn1.X509.X509Extensions.BasicConstraints, true, new Org.BouncyCastle.Asn1.X509.BasicConstraints(false));
        cg.AddExtension(Org.BouncyCastle.Asn1.X509.X509Extensions.KeyUsage, true,
            new Org.BouncyCastle.Asn1.X509.KeyUsage(Org.BouncyCastle.Asn1.X509.KeyUsage.DigitalSignature | Org.BouncyCastle.Asn1.X509.KeyUsage.KeyEncipherment));
        var xc = cg.Generate(new Org.BouncyCastle.Crypto.Operators.Asn1SignatureFactory("SHA256WITHRSA", pair.Private));
        tlsKey = (RsaPrivateCrtKeyParameters)pair.Private;
        certDer = xc.GetEncoded();
        byte[] pkcs8 = Org.BouncyCastle.Pkcs.PrivateKeyInfoFactory.CreatePrivateKeyInfo(tlsKey).GetEncoded();
        File.WriteAllBytes(kp, ProtectedData.Protect(pkcs8, null, DataProtectionScope.CurrentUser));
        Array.Clear(pkcs8, 0, pkcs8.Length);
        File.WriteAllBytes(cp, certDer);
    }

    sealed class PlTlsServer : DefaultTlsServer
    {
        readonly BcTlsCrypto crypto; readonly AsymmetricKeyParameter key; readonly byte[] der;
        public PlTlsServer(BcTlsCrypto c, AsymmetricKeyParameter k, byte[] d) : base(c) { crypto = c; key = k; der = d; }
        protected override ProtocolVersion[] GetSupportedVersions() { return ProtocolVersion.TLSv12.Only(); }
        protected override TlsCredentialedSigner GetRsaSignerCredentials()
        {
            var cert = new Certificate(new TlsCertificate[] { crypto.CreateCertificate(der) });
            return new BcDefaultTlsCredentialedSigner(new TlsCryptoParameters(m_context), crypto, key, cert,
                new SignatureAndHashAlgorithm(Org.BouncyCastle.Tls.HashAlgorithm.sha256, SignatureAlgorithm.rsa));
        }
        protected override int[] GetSupportedCipherSuites()
        {
            return new int[] { CipherSuite.TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384, CipherSuite.TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256,
                CipherSuite.TLS_ECDHE_RSA_WITH_CHACHA20_POLY1305_SHA256 };
        }
    }
    byte[] LoadSecret(string name, int len)
    {
        string p = System.IO.Path.Combine(dataDir, name);
        if (File.Exists(p))
        {
            try
            {
                var b = ProtectedData.Unprotect(File.ReadAllBytes(p), null, DataProtectionScope.CurrentUser);
                if (b.Length == len) return b;
            }
            catch (Exception) { }
        }
        var t = new byte[len];
        using (var rng = RandomNumberGenerator.Create()) rng.GetBytes(t);
        SaveSecret(name, t);
        return t;
    }

    void SaveSecret(string name, byte[] b)
    {
        WriteAtomic(System.IO.Path.Combine(dataDir, name), ProtectedData.Protect(b, null, DataProtectionScope.CurrentUser));
    }

    // ---------- HTTPS server ----------

    void AcceptLoop()
    {
        while (!stopped)
        {
            TcpClient c;
            try { c = listener.AcceptTcpClient(); }
            catch (Exception) { if (stopped) return; Thread.Sleep(200); continue; }
            var ep = c.Client.RemoteEndPoint as IPEndPoint;
            IPAddress ra = ep == null ? null : ep.Address;
            if (ra != null && ra.IsIPv4MappedToIPv6) ra = ra.MapToIPv4();
            if (ra == null || !(IPAddress.IsLoopback(ra) || (ra.AddressFamily == AddressFamily.InterNetwork && IsPrivate(ra))) || !slots.Wait(0))
            { c.Close(); continue; }
            var th = new Thread(delegate() { try { Serve(c); } catch (Exception) { } finally { c.Close(); slots.Release(); } });
            th.IsBackground = true;
            th.Start();
        }
    }

    sealed class Req { public string Method, Path, Query; public Dictionary<string, string> H = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase); }

    void Serve(TcpClient c)
    {
        c.ReceiveTimeout = 30000; c.SendTimeout = 60000;
        // 握手与请求头合计限时，超时直接断开，防止慢连接占满连接槽。
        var deadline = new Timer(delegate { try { c.Close(); } catch (Exception) { } }, null, HeadMs, Timeout.Infinite);
        var proto = new TlsServerProtocol(c.GetStream());
        long gen = -1;
        try
        {
            Stream ssl; Req r;
            try
            {
                proto.Accept(new PlTlsServer(tlsCrypto, tlsKey, certDer));
                ssl = proto.Stream;
                r = ReadHead(ssl);
            }
            finally { deadline.Dispose(); }
            if (r == null) { Status(ssl, 400, "bad request"); return; }
            string auth;
            if (!r.H.TryGetValue("Authorization", out auth) || (gen = CheckToken(auth, c)) < 0) { Status(ssl, 401, "unauthorized"); return; }
            int cv = ClientVersion(r), cap = cv >= 5 ? MaxItems : LegacyItems;
            bool rv = cv >= 6;
            if (r.Method == "GET" && r.Path == "/v1/list") { Json(ssl, 200, ListJson(cap, rv)); return; }
            if (r.Method == "GET" && r.Path == "/v1/wait") { DoWait(ssl, Param(r.Query, "after") ?? "", gen, cap, rv); return; }
            if (r.Method == "POST" && r.Path == "/v1/ack") { DoAck(ssl, r, gen); return; }
            if (r.Method == "GET" && r.Path.StartsWith("/v1/file/")) { DoFile(ssl, r, r.Path.Substring(9)); return; }
            if (r.Method == "POST" && r.Path == "/v1/upload") { DoUpload(ssl, r, gen); return; }
            Status(ssl, 404, "not found");
        }
        finally
        {
            if (gen >= 0) lock (gate) authed.Remove(c);
            try { proto.Close(); } catch (Exception) { }
        }
    }

    // 校验通过时登记连接并返回当时的令牌代号；失败返回 -1。
    long CheckToken(string auth, TcpClient c)
    {
        if (!auth.StartsWith("Bearer ")) return -1;
        string given = auth.Substring(7).Trim();
        lock (gate)
        {
            string want = Hex(token);
            if (given.Length != want.Length) return -1;
            int d = 0;
            for (int i = 0; i < want.Length; i++) d |= given[i] ^ want[i];
            if (d != 0) return -1;
            authed.Add(c);
            lastContact = DateTime.UtcNow.Ticks;
            return tokenGen;
        }
    }

    static Req ReadHead(Stream s)
    {
        var buf = new List<byte>();
        int st = 0;
        while (st < 4)
        {
            int b = s.ReadByte();
            if (b < 0 || buf.Count >= MaxHeader) return null;
            buf.Add((byte)b);
            st = (b == '\r' && (st == 0 || st == 2)) || (b == '\n' && (st == 1 || st == 3)) ? st + 1 : (b == '\r' ? 1 : 0);
        }
        var lines = Encoding.ASCII.GetString(buf.ToArray()).Split(new[] { "\r\n" }, StringSplitOptions.None);
        var p = lines[0].Split(' ');
        if (p.Length != 3) return null;
        var r = new Req { Method = p[0] };
        int q = p[1].IndexOf('?');
        r.Path = q < 0 ? p[1] : p[1].Substring(0, q);
        r.Query = q < 0 ? "" : p[1].Substring(q + 1);
        for (int i = 1; i < lines.Length; i++)
        {
            int k = lines[i].IndexOf(':');
            if (k > 0) r.H[lines[i].Substring(0, k).Trim()] = lines[i].Substring(k + 1).Trim();
        }
        return r;
    }

    static string Param(string query, string key)
    {
        foreach (var kv in query.Split('&'))
        {
            int e = kv.IndexOf('=');
            string k = e < 0 ? kv : kv.Substring(0, e);
            if (k == key) return Uri.UnescapeDataString((e < 0 ? "" : kv.Substring(e + 1)).Replace('+', ' '));
        }
        return null;
    }

    // X-PocketLink-Client：5 及以上可取 500 条（旧客户端只下发最新 100 条）；6 及以上另附 revoked 撤回列表。
    static int ClientVersion(Req r)
    {
        string v; int n;
        if (r.H.TryGetValue("X-PocketLink-Client", out v) && int.TryParse(v, NumberStyles.None, CultureInfo.InvariantCulture, out n)) return n;
        return 0;
    }

    string ListJson(int cap, bool withRevoked)
    {
        var sb = new StringBuilder("{\"items\":[");
        lock (gate)
        {
            for (int i = 0; i < outbox.Count && i < cap; i++)
            {
                var it = outbox[i];
                if (i > 0) sb.Append(',');
                sb.Append("{\"id\":\"").Append(it.Id).Append("\",\"name\":").Append(JStr(it.Name))
                  .Append(",\"kind\":\"").Append(it.Kind).Append("\",\"size\":").Append(it.Size)
                  .Append(",\"time\":").Append(it.Time).Append('}');
            }
            if (withRevoked)
            {
                sb.Append("],\"revoked\":[");
                for (int i = 0; i < revoked.Count; i++) { if (i > 0) sb.Append(','); sb.Append('"').Append(revoked[i].Id).Append('"'); }
            }
        }
        return sb.Append("]}").ToString();
    }

    void DoWait(Stream s, string after, long gen, int cap, bool withRevoked)
    {
        var until = DateTime.UtcNow.AddMilliseconds(WaitMs);
        lock (gate)
        {
            waiting++;
            long rg = revokeGen;
            try
            {
                while (!stopped)
                {
                    if (tokenGen != gen) return;
                    string latest = outbox.Count > 0 ? outbox[0].Id : "";
                    if (latest != after || rg != revokeGen) break;
                    int left = (int)(until - DateTime.UtcNow).TotalMilliseconds;
                    if (left <= 0) break;
                    Monitor.Wait(gate, left);
                }
            }
            finally
            {
                waiting--;
                if (tokenGen == gen) lastContact = DateTime.UtcNow.Ticks;
            }
        }
        Json(s, 200, ListJson(cap, withRevoked));
    }

    // 手机最终保存后回执：核对 id 与长度，持久化后 200；重复幂等；未知 404；长度不符 409。
    void DoAck(Stream s, Req r, long gen)
    {
        string id = Param(r.Query, "id"), sz = Param(r.Query, "size"), cl;
        long size, len;
        if (r.H.TryGetValue("Content-Length", out cl) && (!long.TryParse(cl, NumberStyles.None, CultureInfo.InvariantCulture, out len) || len != 0))
        { Status(s, 400, "body not allowed"); return; }
        if (id == null || !IsId(id) || sz == null || !long.TryParse(sz, NumberStyles.None, CultureInfo.InvariantCulture, out size))
        { Status(s, 400, "bad ack"); return; }
        int code;
        lock (gate)
        {
            if (tokenGen != gen) code = 401;
            else
            {
                int k = outbox.FindIndex(delegate(Item x) { return x.Id == id; });
                if (k < 0) code = 404;
                else if (outbox[k].Size != size) code = 409;
                else if (outbox[k].Acked) code = 200;
                else
                {
                    var copy = new List<Item>();
                    foreach (var x in outbox) copy.Add(x.Id == id ? new Item { Id = x.Id, Name = x.Name, Kind = x.Kind, Path = x.Path, Size = x.Size, Time = x.Time, Modified = x.Modified, Owned = x.Owned, Acked = true } : x);
                    try { WriteAtomic(ackPath, AckText(copy)); code = 200; }
                    catch (Exception) { code = 503; }
                    if (code == 200) { outbox.Clear(); outbox.AddRange(copy); revision++; }
                }
            }
        }
        if (code == 200) Json(s, 200, "{\"ok\":true}");
        else Status(s, code, code == 404 ? "unknown id" : code == 409 ? "size mismatch" : code == 401 ? "unauthorized" : "retry later");
    }

    void DoFile(Stream s, Req r, string id)
    {
        Item it = null;
        lock (gate) foreach (var x in outbox) if (x.Id == id) { it = x; break; }
        if (it == null || !IsId(id)) { Status(s, 404, "not found"); return; }
        FileStream fs;
        try { fs = new FileStream(it.Path, FileMode.Open, FileAccess.Read, FileShare.Read, 65536); }
        catch (Exception) { Status(s, 410, "gone"); return; }
        using (fs)
        {
            long len = fs.Length, start = 0;
            if (len != it.Size || (!it.Owned && File.GetLastWriteTimeUtc(it.Path).Ticks != it.Modified))
            { Status(s, 410, "file changed"); return; }
            string range;
            bool partial = r.H.TryGetValue("Range", out range);
            if (partial)
            {
                if (!range.StartsWith("bytes=") || !range.EndsWith("-") ||
                    !long.TryParse(range.Substring(6, range.Length - 7), NumberStyles.None, CultureInfo.InvariantCulture, out start))
                { Status(s, 416, "bad range"); return; }
                if (start >= len && !(start == 0 && len == 0)) { Head(s, 416, "text/plain", 0, "Content-Range: bytes */" + len + "\r\n"); return; }
            }
            fs.Position = start;
            string extra = "Accept-Ranges: bytes\r\n" + (partial ? "Content-Range: bytes " + start + "-" + (len - 1) + "/" + len + "\r\n" : "");
            Head(s, partial ? 206 : 200, "application/octet-stream", len - start, extra);
            // 逐块发送并登记进度；条目被撤回后立即中断，手机得到不完整的下载。
            var buf = new byte[65536]; long done = start; bool cut = false;
            try
            {
                lock (gate) sending[id] = done;
                int n;
                while ((n = fs.Read(buf, 0, buf.Length)) > 0)
                {
                    lock (gate)
                    {
                        if (!outbox.Exists(delegate(Item x) { return x.Id == id; })) { cut = true; break; }
                        sending[id] = done;
                    }
                    s.Write(buf, 0, n); done += n;
                }
                if (!cut) s.Flush();
            }
            finally { lock (gate) { sending.Remove(id); revision++; } }
            if (cut) { fs.Dispose(); if (it.Owned) TryDelete(it.Path); throw new IOException("revoked"); }
        }
    }

    void DoUpload(Stream s, Req r, long gen)
    {
        string kind = Param(r.Query, "kind"), name = Param(r.Query, "name") ?? "";
        string cl;
        long len;
        if (kind != "text" && kind != "file" && kind != "image") { Status(s, 400, "bad kind"); return; }
        if (!r.H.TryGetValue("Content-Length", out cl) || !long.TryParse(cl, NumberStyles.None, CultureInfo.InvariantCulture, out len)) { Status(s, 411, "length required"); return; }
        if (len > MaxUpload || (kind == "text" && len > MaxText)) { Status(s, 413, "too large"); return; }
        string dir = MainFolder;
        Directory.CreateDirectory(dir);
        string safe = SafeName(name, kind);
        string tmp = System.IO.Path.Combine(dir, "." + NewId() + ".part");
        bool tracked = false;
        try
        {
            TrackPartial(tmp, true); tracked = true;
            using (var fs = new FileStream(tmp, FileMode.CreateNew, FileAccess.Write, FileShare.None, 65536))
            {
                var buf = new byte[65536];
                long left = len;
                while (left > 0)
                {
                    int n = s.Read(buf, 0, (int)Math.Min(buf.Length, left));
                    if (n <= 0) throw new IOException("truncated");
                    fs.Write(buf, 0, n); left -= n;
                }
            }
            if (kind == "text")
            {
                try { new UTF8Encoding(false, true).GetString(File.ReadAllBytes(tmp)); }
                catch (Exception) { Status(s, 400, "invalid utf8"); return; }
            }
            string final;
            lock (gate)
            {
                // 撤销后旧手机的上传不提交。
                if (tokenGen != gen) { Status(s, 401, "unauthorized"); return; }
                final = MoveUnique(dir, tmp, safe);
                string fname = System.IO.Path.GetFileName(final);
                string k = kind == "file" && IsImageExt(System.IO.Path.GetExtension(fname)) ? "image" : kind;
                long t = Now();
                if (received.Count > 0 && t <= received[0].Time) t = received[0].Time + 1;
                received.Insert(0, new Item { Id = NewId(), Name = fname, Kind = k, Path = final, Size = len, Time = t });
                while (received.Count > MaxReceived) received.RemoveAt(received.Count - 1);
                try { SaveReceived(); }
                catch (Exception) { warning = "已收到“" + fname + "”，但收件记录未能保存，重启后可能不显示该记录"; }
                revision++;
            }
            Json(s, 200, "{\"ok\":true}");
        }
        catch (Exception) { try { Status(s, 400, "upload failed"); } catch (Exception) { } }
        finally
        {
            if (File.Exists(tmp)) TryDelete(tmp);
            if (tracked) { try { TrackPartial(tmp, false); } catch (Exception) { } }
        }
    }

    static string MoveUnique(string dir, string tmp, string safe)
    {
        string bas = System.IO.Path.GetFileNameWithoutExtension(safe), ext = System.IO.Path.GetExtension(safe);
        for (int i = 0; i < 10000; i++)
        {
            string p = System.IO.Path.Combine(dir, i == 0 ? safe : bas + " (" + i + ")" + ext);
            if (File.Exists(p) || Directory.Exists(p)) continue;
            try { File.Move(tmp, p); return p; } catch (IOException) { }
        }
        throw new IOException("name exhausted");
    }

    static readonly string[] Risky = { ".exe", ".com", ".bat", ".cmd", ".ps1", ".vbs", ".vbe", ".js", ".jse", ".wsf", ".wsh", ".msi", ".msp", ".scr", ".pif", ".lnk", ".url", ".hta", ".cpl", ".reg", ".jar", ".dll", ".appref-ms", ".library-ms", ".settingcontent-ms" };

    internal static string SafeName(string name, string kind)
    {
        var sb = new StringBuilder();
        foreach (char ch in name)
            sb.Append(ch < 32 || "<>:\"/\\|?*".IndexOf(ch) >= 0 ? '_' : ch);
        string n = sb.ToString().Trim().TrimEnd('.', ' ').TrimStart('.');
        if (n.Length > 120) { string e = System.IO.Path.GetExtension(n); if (e.Length > 16) e = ""; n = n.Substring(0, 120 - e.Length) + e; }
        if (n.Length > 0 && char.IsLowSurrogate(n[n.Length - 1]) == false && char.IsHighSurrogate(n[n.Length - 1])) n = n.Substring(0, n.Length - 1);
        if (n.Length == 0) n = (kind == "text" ? "文字 " : kind == "image" ? "图片 " : "文件 ") + DateTime.Now.ToString("yyyy-MM-dd HHmmss");
        string stem = System.IO.Path.GetFileNameWithoutExtension(n).ToUpperInvariant();
        if (System.Text.RegularExpressions.Regex.IsMatch(stem, "^(CON|PRN|AUX|NUL|COM[0-9]|LPT[0-9])$")) n = "_" + n;
        string ext = System.IO.Path.GetExtension(n).ToLowerInvariant();
        if (kind == "text" && ext != ".txt") n += ".txt";
        else if (Array.IndexOf(Risky, ext) >= 0) n += ".download";
        return n;
    }

    static void Head(Stream s, int code, string type, long len, string extra)
    {
        string h = "HTTP/1.1 " + code + " " + (code < 300 ? "OK" : "Error") + "\r\nContent-Type: " + type +
            "\r\nContent-Length: " + len + "\r\nCache-Control: no-store\r\nConnection: close\r\n" + extra + "\r\n";
        var b = Encoding.ASCII.GetBytes(h);
        s.Write(b, 0, b.Length);
    }

    static void Json(Stream s, int code, string body)
    {
        var b = new UTF8Encoding(false).GetBytes(body);
        Head(s, code, "application/json; charset=utf-8", b.Length, "");
        s.Write(b, 0, b.Length); s.Flush();
    }

    static void Status(Stream s, int code, string msg) { Json(s, code, "{\"ok\":false,\"error\":" + JStr(msg) + "}"); }

    // ---------- helpers ----------

    internal static bool IsPrivate(IPAddress a)
    {
        var b = a.GetAddressBytes();
        if (b.Length != 4) return false;
        return b[0] == 10 || (b[0] == 172 && b[1] >= 16 && b[1] <= 31) || (b[0] == 192 && b[1] == 168) ||
               (b[0] == 100 && b[1] >= 64 && b[1] <= 127);
    }

    static string NewId()
    {
        var b = new byte[16];
        using (var rng = RandomNumberGenerator.Create()) rng.GetBytes(b);
        return Hex(b);
    }

    static bool IsId(string s)
    {
        if (s == null) return false;
        return IsHex32(s);
    }

    internal static bool IsImageExt(string ext)
    {
        ext = (ext ?? "").ToLowerInvariant();
        return ext == ".png" || ext == ".jpg" || ext == ".jpeg" || ext == ".gif" || ext == ".webp" || ext == ".bmp";
    }

    static bool IsHex32(string s)
    {
        if (s == null || s.Length != 32) return false;
        foreach (char ch in s) if (!((ch >= '0' && ch <= '9') || (ch >= 'a' && ch <= 'f'))) return false;
        return true;
    }

    static string Hex(byte[] b)
    {
        var sb = new StringBuilder(b.Length * 2);
        foreach (byte x in b) sb.Append(x.ToString("x2"));
        return sb.ToString();
    }

    static string JStr(string s)
    {
        var sb = new StringBuilder("\"");
        foreach (char ch in s)
        {
            if (ch == '"' || ch == '\\') sb.Append('\\').Append(ch);
            else if (ch < 32 || ch == '\u2028' || ch == '\u2029') sb.Append("\\u").Append(((int)ch).ToString("x4"));
            else sb.Append(ch);
        }
        return sb.Append('"').ToString();
    }

    static string B64(string s) { return Convert.ToBase64String(Encoding.UTF8.GetBytes(s)); }
    static string UnB64(string s) { return Encoding.UTF8.GetString(Convert.FromBase64String(s)); }
    static long Now() { return (long)(DateTime.UtcNow - new DateTime(1970, 1, 1, 0, 0, 0, DateTimeKind.Utc)).TotalMilliseconds; }
    static string Stamp(long ms) { return new DateTime(1970, 1, 1, 0, 0, 0, DateTimeKind.Utc).AddMilliseconds(ms).ToLocalTime().ToString("yyyy-MM-dd HH:mm:ss"); }

    static string SizeText(long n)
    {
        if (n < 1024) return n + " B";
        if (n < 1048576) return (n / 1024.0).ToString("0.#") + " KB";
        if (n < 1073741824) return (n / 1048576.0).ToString("0.#") + " MB";
        return (n / 1073741824.0).ToString("0.##") + " GB";
    }

    static void TryDelete(string p) { try { File.Delete(p); } catch (Exception) { } }
}
