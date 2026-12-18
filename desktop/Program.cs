using System;
using System.Runtime.InteropServices;
using System.Threading;
using System.Windows.Forms;

[assembly: System.Reflection.AssemblyTitle("随传")]
[assembly: System.Reflection.AssemblyProduct("随传 PocketLink")]
[assembly: System.Reflection.AssemblyVersion("0.6.0.0")]
[assembly: System.Reflection.AssemblyFileVersion("0.6.0.0")]

static class Program
{
    [DllImport("user32.dll")] static extern bool PostMessage(IntPtr h, uint msg, IntPtr w, IntPtr l);
    [DllImport("user32.dll")] static extern bool AllowSetForegroundWindow(int pid);

    [STAThread]
    static void Main()
    {
        bool first;
        using (var m = new Mutex(true, "Local\\PocketLink.Desktop", out first))
        {
            if (!first)
            {
                // 已在运行：通知现有实例恢复窗口（含隐藏到托盘的情况）
                foreach (var p in System.Diagnostics.Process.GetProcessesByName("随传"))
                    using (p) if (p.Id != System.Diagnostics.Process.GetCurrentProcess().Id)
                        AllowSetForegroundWindow(p.Id);
                if (PanelWindow.WM_SHOWME == 0 || !PostMessage((IntPtr)0xFFFF, PanelWindow.WM_SHOWME, IntPtr.Zero, IntPtr.Zero))
                    MessageBox.Show("随传已在运行，请从任务栏托盘图标打开。", "随传");
                return;
            }
            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);
            Application.SetUnhandledExceptionMode(UnhandledExceptionMode.CatchException);
            Application.ThreadException += delegate(object s, ThreadExceptionEventArgs e)
            { MessageBox.Show("发生错误：" + e.Exception.Message, "随传", MessageBoxButtons.OK, MessageBoxIcon.Warning); };
            Bridge api;
            try { api = new Bridge(); }
            catch (Exception ex)
            {
                MessageBox.Show("无法启动随传：" + ex.Message, "随传", MessageBoxButtons.OK, MessageBoxIcon.Error);
                return;
            }
            using (api)
            using (var f = new PanelWindow(api)) Application.Run(f);
        }
    }
}
