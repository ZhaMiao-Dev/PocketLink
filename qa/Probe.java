package app.pocketlink;
import java.io.*;
import java.util.*;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import com.google.zxing.*;
import com.google.zxing.common.HybridBinarizer;
public class Probe {
 public static void main(String[] args)throws Exception{
  for(String encoding:new String[]{"GB18030","UTF-8","UTF-16"}) {
   String sample="中文🌿";
   if(!PreviewText.decode(sample.getBytes(encoding),false).equals(sample))throw new IOException(encoding);
  }
  if(!PreviewText.decode("中文预览".getBytes("GBK"),false).equals("中文预览") ||
     !PreviewText.decode(new byte[]{65,(byte)0xe4,(byte)0xbd},true).equals("A"))throw new IOException("preview");
  System.out.println("Chinese text preview PASS");
  String dir=new BufferedReader(new InputStreamReader(System.in)).readLine();
  BufferedImage im=ImageIO.read(new File(dir,"dummy.png"));
  int w=im.getWidth(),h=im.getHeight();
  RGBLuminanceSource src=new RGBLuminanceSource(w,h,im.getRGB(0,0,w,h,null,0,w));
  String raw=new MultiFormatReader().decode(new BinaryBitmap(new HybridBinarizer(src))).getText();
  PairingConfig cfg=PairingConfig.parse(raw);
  if(!"192.168.1.5".equals(cfg.getIp()))throw new IOException();
  System.out.println("ZXing pairing PASS");
  String local=raw.replace("192.168.1.5","127.0.0.1");
  String bad=local.replace(cfg.getCertSha256Hex(),"0".repeat(64));
  try{new PocketLinkClient(PairingConfig.parse(bad)).fetchList();throw new IOException("bad pin trusted");}
  catch(PocketLinkClient.ApiException expected){if(!expected.isCertError())throw expected;}
  PocketLinkClient pc=new PocketLinkClient(PairingConfig.parse(local));
  List<TransferItem> list=pc.fetchList();
  boolean legacyServer=args.length>0 && "legacy-server".equals(args[0]);
  boolean legacyClient=args.length>0 && "legacy-client".equals(args[0]);
  int expect=legacyServer||legacyClient?100:103;
  if(list.size()!=expect||!pc.downloadText(list.get(1).id,1048576).equals("随传 · 你好 🌿"))throw new IOException("list size="+list.size());
  if(pc.waitUpdates("",null).size()!=expect)throw new IOException("wait/list mismatch");
  if(expect==103 && !"offline-0".equals(pc.downloadText(list.get(102).id,1048576)))throw new IOException("oldest pending missing");
  System.out.println("Offline backlog list + wait PASS count="+expect);
  if(!legacyClient){
   try {
    pc.downloadText(list.get(3).id,1048576);
    throw new IOException("missing source returned content");
   }catch(PocketLinkClient.ApiException expected){
    if(expected.getStatusCode()!=410 || !expected.getMessage().contains("重新发送"))throw expected;
   }
   System.out.println("Moved source recovery prompt PASS");
  }
  ByteArrayOutputStream out=new ByteArrayOutputStream();
  pc.downloadToStream(list.get(0).id,out,list.get(0).size,null,null,null);
  byte[] data=out.toByteArray();
  if(data.length!=3145729)throw new IOException();
  for(int i=0;i<data.length;i++)if(data[i]!=(byte)(i%251))throw new IOException();
  // A storage failure must not be retried as a network interruption or reported as success.
  for(boolean onFlush:new boolean[]{false,true}){
   class BrokenSink extends OutputStream {
    int failures;
    public void write(int v)throws IOException{if(!onFlush)fail();}
    public void write(byte[] b,int off,int len)throws IOException{if(!onFlush)fail();}
    public void flush()throws IOException{if(onFlush)fail();}
    void fail()throws IOException{failures++;throw new IOException("simulated storage failure");}
   }
   BrokenSink broken=new BrokenSink();
   try{
    pc.downloadToStream(list.get(0).id,broken,list.get(0).size,null,null,null);
    throw new IOException("storage failure treated as successful download");
   }catch(PocketLinkClient.ApiException expected){
    if(broken.failures!=1 || !expected.getMessage().contains("写入本地"))throw expected;
   }
  }
  System.out.println("Write and flush failure handling PASS");
  // Reflection keeps this same probe compilable against the unmodified 0.4.2 client.
  if(!legacyClient){
   java.lang.reflect.Method ack=PocketLinkClient.class.getMethod("acknowledgeSaved",String.class,long.class);
   String id=list.get(0).id;
   if(!legacyServer){
    try{
     ack.invoke(pc,id,(long)data.length-1);
     throw new IOException("wrong byte count accepted");
    }catch(java.lang.reflect.InvocationTargetException e){
     if(!(e.getCause() instanceof PocketLinkClient.ApiException) ||
        ((PocketLinkClient.ApiException)e.getCause()).getStatusCode()!=409)throw e;
    }
   }
   for(int i=0;i<2;i++) if((boolean)ack.invoke(pc,id,(long)data.length)==legacyServer)
      throw new IOException("receipt result mismatch");
   System.out.println(legacyServer?"Legacy server without receipts PASS":"Length check + duplicate receipt PASS");
  }
  pc.uploadText("中文.txt","来自手机 🌱",null,null,null);
  pc.uploadStream("file","测试 图.bin",new ByteArrayInputStream(data),data.length,null,null,null);
  System.out.println("TLS pin, UTF8 and 3 MiB roundtrip PASS");
  if(list.get(2).size!=2147483648L)throw new IOException();
  class Check extends OutputStream {
   long n;
   public void write(int v)throws IOException {
    if((v&255)!=(n==0?90:n==2147483647L?165:0))throw new IOException("Mismatch at "+n);
    ++n;
   }
   public void write(byte[] b,int off,int len)throws IOException{for(int i=off;i<off+len;i++) write(b[i]);}
  }
  Check sink=new Check();
  pc.downloadToStream(list.get(2).id,sink,list.get(2).size,null,null,null);
  if(sink.n!=2147483648L)throw new IOException();
  System.out.println("2 GiB stream verified bytes="+sink.n);
 }
}
