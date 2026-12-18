using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;

// 主文件夹的阅览与管理：列出、打开、重命名、移至回收站。界面和自测共用。
public static class FileOps
{
    public const int MaxList = 5000;

    static readonly string[] Danger = { ".exe", ".msi", ".bat", ".cmd", ".ps1", ".vbs", ".js", ".jse", ".wsf", ".scr", ".com", ".pif", ".lnk", ".reg", ".hta" };

    // 可执行或脚本类文件：打开前需要用户确认。
    public static bool IsDangerous(string path)
    {
        string ext = (Path.GetExtension(path ?? "") ?? "").ToLowerInvariant();
        return Array.IndexOf(Danger, ext) >= 0;
    }

    // 只列主文件夹第一层的普通文件，跳过隐藏/系统文件和接收中的临时文件；按修改时间倒序。
    public static FileInfo[] List(string dir)
    {
        var r = new List<FileInfo>();
        if (string.IsNullOrEmpty(dir) || !Directory.Exists(dir)) return r.ToArray();
        foreach (var f in new DirectoryInfo(dir).EnumerateFiles())
        {
            try
            {
                if ((f.Attributes & (FileAttributes.Hidden | FileAttributes.System)) != 0) continue;
                if (f.Name.StartsWith(".") || f.Name.EndsWith(".part", StringComparison.OrdinalIgnoreCase)) continue;
                r.Add(f);
            }
            catch (Exception) { }
            if (r.Count >= MaxList) break;
        }
        r.Sort(delegate(FileInfo a, FileInfo b) { return b.LastWriteTimeUtc.CompareTo(a.LastWriteTimeUtc); });
        return r.ToArray();
    }

    public static bool IsInside(string dir, string path)
    {
        if (string.IsNullOrEmpty(dir) || string.IsNullOrEmpty(path)) return false;
        try
        {
            string d = Path.GetFullPath(dir).TrimEnd('\\') + "\\";
            return Path.GetFullPath(path).StartsWith(d, StringComparison.OrdinalIgnoreCase);
        }
        catch (Exception) { return false; }
    }

    // 校验新文件名；返回 null 表示合法，否则返回中文原因。
    public static string CheckName(string name)
    {
        if (name == null || name.Trim().Length == 0) return "文件名不能为空";
        if (name != name.Trim() || name.EndsWith(".")) return "文件名首尾不能是空格或点";
        if (name.IndexOfAny(Path.GetInvalidFileNameChars()) >= 0) return "文件名不能包含 \\ / : * ? \" < > | 等字符";
        if (name.Length > 200) return "文件名过长";
        string stem = Path.GetFileNameWithoutExtension(name).ToUpperInvariant();
        foreach (var dev in new[] { "CON", "PRN", "AUX", "NUL", "COM1", "COM2", "COM3", "COM4", "LPT1", "LPT2", "LPT3" })
            if (stem == dev) return "这是 Windows 保留名称";
        return null;
    }

    // 同目录内重命名，不覆盖已有文件；返回新完整路径。
    public static string Rename(string path, string newName)
    {
        string why = CheckName(newName);
        if (why != null) throw new ArgumentException(why);
        if (!File.Exists(path)) throw new FileNotFoundException("文件已不存在", path);
        string target = Path.Combine(Path.GetDirectoryName(Path.GetFullPath(path)), newName);
        if (string.Equals(Path.GetFullPath(path), target, StringComparison.Ordinal)) return target;
        bool caseOnly = string.Equals(Path.GetFullPath(path), target, StringComparison.OrdinalIgnoreCase);
        if (!caseOnly && (File.Exists(target) || Directory.Exists(target))) throw new IOException("已存在同名文件：" + newName);
        if (caseOnly)
        {
            string tmp = target + "." + Guid.NewGuid().ToString("N") + ".tmp";
            File.Move(path, tmp); File.Move(tmp, target);
        }
        else File.Move(path, target);
        return target;
    }

    // 移至回收站，绝不永久删除。
    public static void Recycle(string path)
    {
        if (!File.Exists(path)) throw new FileNotFoundException("文件已不存在", path);
        Microsoft.VisualBasic.FileIO.FileSystem.DeleteFile(Path.GetFullPath(path),
            Microsoft.VisualBasic.FileIO.UIOption.OnlyErrorDialogs,
            Microsoft.VisualBasic.FileIO.RecycleOption.SendToRecycleBin);
    }

    // 用 Windows 默认程序打开；是否需要确认由调用方根据 IsDangerous 决定。
    public static void Open(string path)
    {
        if (!File.Exists(path)) throw new FileNotFoundException("文件已不存在", path);
        Process.Start(new ProcessStartInfo(Path.GetFullPath(path)) { UseShellExecute = true });
    }
}
