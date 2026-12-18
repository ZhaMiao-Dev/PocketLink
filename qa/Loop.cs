using System;
using System.IO;
using System.Net;
using System.Diagnostics;
class Loop {
 static int Main(string[] args) {
   var work=Path.Combine(Environment.CurrentDirectory, "probe"+Guid.NewGuid().ToString("N"));
   string inbox=Path.Combine(work,"inbox");
   using(var b=new Bridge(work,inbox,IPAddress.Loopback,int.Parse(args[1]))){
     using(var qr=b.Pairing("192.168.1.5"))qr.Save(Path.Combine(work,"dummy.png"),System.Drawing.Imaging.ImageFormat.Png);
     // Simulate an offline backlog before the three items below.
     for(int i=0;i<99;i++) b.SendText("offline-"+i);
     var moved=Path.Combine(work,"moved.txt");
     File.WriteAllText(moved,"original"); b.SendFile(moved);
     File.Move(moved,moved+".renamed");
     string large=Path.Combine(work,"large.bin");
     using(var f=new FileStream(large,FileMode.CreateNew,FileAccess.Write,FileShare.Read)){
       f.WriteByte(90);f.Position=2147483647L;f.WriteByte(165);
     }
     b.SendFile(large);
     b.SendText("随传 · 你好 🌿");
     var data=new byte[1024*1024*3+1];for(int i=0;i<data.Length;i++)data[i]=(byte)(i%251);
     var origin=Path.Combine(work,"测试 图.bin");File.WriteAllBytes(origin,data);b.SendFile(origin);
     string mode=args.Length>2 ? args[2] : "current";
     var start=new ProcessStartInfo(args[0],"-Djava.awt.headless=true -cp .;../../toolchain/zxing.jar;../../toolchain/qa-json.jar app.pocketlink.Probe "+mode) {UseShellExecute=false,CreateNoWindow=true,RedirectStandardInput=true};
     using(var p=Process.Start(start)){
        p.StandardInput.WriteLine(Path.GetFileName(work));
        p.StandardInput.Close();
        if(!p.WaitForExit(300000)){p.Kill();return 124;}
        if(p.ExitCode!=0)return p.ExitCode;
     }
     File.Delete(large);
     bool valid=false,bytes=false;
     foreach(string s in Directory.GetFiles(inbox)){
       if(new FileInfo(s).Length==data.Length)bytes=System.Linq.Enumerable.SequenceEqual(File.ReadAllBytes(s),data);
       else if(File.ReadAllText(s)=="来自手机 🌱")valid=true;
     }
     Console.WriteLine("PC received text={0}, file={1}",valid,bytes);
     b.Revoke();
     return valid && bytes?0:3;
   }
 }
}
