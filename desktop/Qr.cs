using System;
using System.Collections.Generic;
using System.Drawing;
using System.Text;

// Minimal QR Code encoder (byte mode, ECC level M, versions 1-20), after Nayuki's reference design.
internal static class QrCode
{
    static readonly int[] EccM = { -1, 10, 16, 26, 18, 24, 16, 18, 22, 22, 26, 30, 22, 22, 24, 24, 28, 28, 26, 26, 26 };
    static readonly int[] BlocksM = { -1, 1, 1, 1, 2, 2, 4, 4, 4, 5, 5, 5, 8, 9, 9, 10, 10, 11, 13, 14, 16 };

    public static Bitmap Render(string text, int px)
    {
        bool[,] m = Encode(text);
        int size = m.GetLength(0);
        int scale = Math.Max(1, px / (size + 8));
        int dim = Math.Max(px, (size + 8) * scale);
        int off = (dim - size * scale) / 2;
        var bmp = new Bitmap(dim, dim);
        using (var g = Graphics.FromImage(bmp))
        {
            g.Clear(Color.White);
            for (int y = 0; y < size; y++)
                for (int x = 0; x < size; x++)
                    if (m[y, x]) g.FillRectangle(Brushes.Black, off + x * scale, off + y * scale, scale, scale);
        }
        return bmp;
    }

    static int RawModules(int ver)
    {
        int r = (16 * ver + 128) * ver + 64;
        if (ver >= 2)
        {
            int n = ver / 7 + 2;
            r -= (25 * n - 10) * n - 55;
            if (ver >= 7) r -= 36;
        }
        return r;
    }

    static int DataCodewords(int ver) { return RawModules(ver) / 8 - EccM[ver] * BlocksM[ver]; }

    static void Append(List<bool> bits, int val, int len)
    {
        for (int i = len - 1; i >= 0; i--) bits.Add(((val >> i) & 1) != 0);
    }

    internal static bool[,] Encode(string text)
    {
        byte[] data = Encoding.UTF8.GetBytes(text);
        int ver, cap = 0;
        for (ver = 1; ver <= 20; ver++)
        {
            cap = DataCodewords(ver) * 8;
            if (4 + (ver < 10 ? 8 : 16) + data.Length * 8 <= cap) break;
        }
        if (ver > 20) throw new ArgumentException("二维码内容过长");
        var bits = new List<bool>();
        Append(bits, 4, 4);
        Append(bits, data.Length, ver < 10 ? 8 : 16);
        foreach (byte b in data) Append(bits, b, 8);
        Append(bits, 0, Math.Min(4, cap - bits.Count));
        Append(bits, 0, (8 - bits.Count % 8) % 8);
        for (int pad = 0xEC; bits.Count < cap; pad ^= 0xEC ^ 0x11) Append(bits, pad, 8);
        var cw = new byte[bits.Count / 8];
        for (int i = 0; i < bits.Count; i++) if (bits[i]) cw[i >> 3] |= (byte)(1 << (7 - (i & 7)));

        var q = new Matrix(ver);
        q.DrawFunction();
        q.DrawCodewords(AddEcc(cw, ver));
        int best = 0; long bestP = long.MaxValue;
        for (int mask = 0; mask < 8; mask++)
        {
            q.ApplyMask(mask); q.DrawFormat(mask);
            long p = q.Penalty();
            if (p < bestP) { bestP = p; best = mask; }
            q.ApplyMask(mask);
        }
        q.ApplyMask(best); q.DrawFormat(best);
        return q.M;
    }

    static byte[] AddEcc(byte[] data, int ver)
    {
        int nb = BlocksM[ver], ecl = EccM[ver], raw = RawModules(ver) / 8;
        int nShort = nb - raw % nb, shortLen = raw / nb;
        byte[] div = RsDivisor(ecl);
        var blocks = new List<byte[]>();
        for (int i = 0, k = 0; i < nb; i++)
        {
            int dl = shortLen - ecl + (i < nShort ? 0 : 1);
            var dat = new byte[dl];
            Array.Copy(data, k, dat, 0, dl); k += dl;
            byte[] ecc = RsRemainder(dat, div);
            var blk = new byte[shortLen + 1];
            Array.Copy(dat, 0, blk, 0, dl);
            Array.Copy(ecc, 0, blk, i < nShort ? dl + 1 : dl, ecl);
            blocks.Add(blk);
        }
        var res = new List<byte>();
        for (int i = 0; i < shortLen + 1; i++)
            for (int j = 0; j < nb; j++)
                if (i != shortLen - ecl || j >= nShort) res.Add(blocks[j][i]);
        return res.ToArray();
    }

    static byte Mul(int x, int y)
    {
        int z = 0;
        for (int i = 7; i >= 0; i--) { z = (z << 1) ^ ((z >> 7) * 0x11D); z ^= ((y >> i) & 1) * x; }
        return (byte)z;
    }

    internal static byte[] RsDivisor(int degree)
    {
        var r = new byte[degree];
        r[degree - 1] = 1;
        int root = 1;
        for (int i = 0; i < degree; i++)
        {
            for (int j = 0; j < r.Length; j++)
            {
                r[j] = Mul(r[j], root);
                if (j + 1 < r.Length) r[j] ^= r[j + 1];
            }
            root = Mul(root, 2);
        }
        return r;
    }

    internal static byte[] RsRemainder(byte[] data, byte[] div)
    {
        var r = new byte[div.Length];
        foreach (byte b in data)
        {
            int f = b ^ r[0];
            Array.Copy(r, 1, r, 0, r.Length - 1);
            r[r.Length - 1] = 0;
            for (int i = 0; i < r.Length; i++) r[i] ^= Mul(div[i], f);
        }
        return r;
    }

    sealed class Matrix
    {
        public readonly bool[,] M;
        readonly bool[,] fn;
        readonly int ver, size;

        public Matrix(int v) { ver = v; size = v * 4 + 17; M = new bool[size, size]; fn = new bool[size, size]; }

        void Set(int x, int y, bool dark) { M[y, x] = dark; fn[y, x] = true; }

        public void DrawFunction()
        {
            for (int i = 0; i < size; i++) { Set(6, i, i % 2 == 0); Set(i, 6, i % 2 == 0); }
            Finder(3, 3); Finder(size - 4, 3); Finder(3, size - 4);
            if (ver > 1)
            {
                int n = ver / 7 + 2;
                int step = (ver * 8 + n * 3 + 5) / (n * 4 - 4) * 2;
                var pos = new int[n];
                pos[0] = 6;
                for (int i = n - 1, p = size - 7; i >= 1; i--, p -= step) pos[i] = p;
                for (int i = 0; i < n; i++)
                    for (int j = 0; j < n; j++)
                        if (!(i == 0 && j == 0 || i == 0 && j == n - 1 || i == n - 1 && j == 0))
                            for (int dy = -2; dy <= 2; dy++)
                                for (int dx = -2; dx <= 2; dx++)
                                    Set(pos[i] + dx, pos[j] + dy, Math.Max(Math.Abs(dx), Math.Abs(dy)) != 1);
            }
            DrawFormat(0);
            if (ver >= 7)
            {
                int rem = ver;
                for (int i = 0; i < 12; i++) rem = (rem << 1) ^ ((rem >> 11) * 0x1F25);
                int bits = ver << 12 | rem;
                for (int i = 0; i < 18; i++)
                {
                    bool b = ((bits >> i) & 1) != 0;
                    int a = size - 11 + i % 3, c = i / 3;
                    Set(a, c, b); Set(c, a, b);
                }
            }
        }

        void Finder(int x, int y)
        {
            for (int dy = -4; dy <= 4; dy++)
                for (int dx = -4; dx <= 4; dx++)
                {
                    int d = Math.Max(Math.Abs(dx), Math.Abs(dy)), xx = x + dx, yy = y + dy;
                    if (xx >= 0 && xx < size && yy >= 0 && yy < size) Set(xx, yy, d != 2 && d != 4);
                }
        }

        public void DrawFormat(int mask)
        {
            int data = 0 << 3 | mask; // ECC M = 00
            int rem = data;
            for (int i = 0; i < 10; i++) rem = (rem << 1) ^ ((rem >> 9) * 0x537);
            int bits = (data << 10 | rem) ^ 0x5412;
            for (int i = 0; i <= 5; i++) Set(8, i, Bit(bits, i));
            Set(8, 7, Bit(bits, 6)); Set(8, 8, Bit(bits, 7)); Set(7, 8, Bit(bits, 8));
            for (int i = 9; i < 15; i++) Set(14 - i, 8, Bit(bits, i));
            for (int i = 0; i < 8; i++) Set(size - 1 - i, 8, Bit(bits, i));
            for (int i = 8; i < 15; i++) Set(8, size - 15 + i, Bit(bits, i));
            Set(8, size - 8, true);
        }

        static bool Bit(int v, int i) { return ((v >> i) & 1) != 0; }

        public void DrawCodewords(byte[] data)
        {
            int i = 0;
            for (int right = size - 1; right >= 1; right -= 2)
            {
                if (right == 6) right = 5;
                for (int v = 0; v < size; v++)
                    for (int j = 0; j < 2; j++)
                    {
                        int x = right - j;
                        bool up = ((right + 1) & 2) == 0;
                        int y = up ? size - 1 - v : v;
                        if (!fn[y, x] && i < data.Length * 8)
                        {
                            M[y, x] = Bit(data[i >> 3], 7 - (i & 7));
                            i++;
                        }
                    }
            }
        }

        public void ApplyMask(int mask)
        {
            for (int y = 0; y < size; y++)
                for (int x = 0; x < size; x++)
                {
                    bool inv;
                    switch (mask)
                    {
                        case 0: inv = (x + y) % 2 == 0; break;
                        case 1: inv = y % 2 == 0; break;
                        case 2: inv = x % 3 == 0; break;
                        case 3: inv = (x + y) % 3 == 0; break;
                        case 4: inv = (x / 3 + y / 2) % 2 == 0; break;
                        case 5: inv = x * y % 2 + x * y % 3 == 0; break;
                        case 6: inv = (x * y % 2 + x * y % 3) % 2 == 0; break;
                        default: inv = ((x + y) % 2 + x * y % 3) % 2 == 0; break;
                    }
                    if (inv && !fn[y, x]) M[y, x] = !M[y, x];
                }
        }

        public long Penalty()
        {
            long p = 0; int dark = 0;
            for (int a = 0; a < size; a++)
            {
                int runR = 1, runC = 1;
                for (int b = 1; b < size; b++)
                {
                    if (M[a, b] == M[a, b - 1]) { runR++; if (runR == 5) p += 3; else if (runR > 5) p++; } else runR = 1;
                    if (M[b, a] == M[b - 1, a]) { runC++; if (runC == 5) p += 3; else if (runC > 5) p++; } else runC = 1;
                }
            }
            for (int y = 0; y < size; y++)
                for (int x = 0; x < size; x++)
                {
                    if (M[y, x]) dark++;
                    if (x > 0 && y > 0 && M[y, x] == M[y, x - 1] && M[y, x] == M[y - 1, x] && M[y, x] == M[y - 1, x - 1]) p += 3;
                }
            int total = size * size;
            int k = (Math.Abs(dark * 20 - total * 10) + total - 1) / total - 1;
            return p + k * 10;
        }
    }
}
