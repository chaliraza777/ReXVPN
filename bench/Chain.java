import com.jcraft.jsch.*;
import java.io.*; import java.net.*; import java.util.concurrent.atomic.*;
/** The app's SSH path as it is in Ssh.kt: local SOCKS5 with login, one channel per connection, FlowInput, 64 KB pumps. */
public class Chain {
  static int WIN;
  public static void main(String[] a) throws Exception {   // host port listen windowMB
    WIN=(int)(Double.parseDouble(a[3])*1048576);
    JSch j=new JSch(); Session s=j.getSession("rexbench",a[0],Integer.parseInt(a[1])); s.setPassword("rexbench");
    s.setSocketFactory(new com.jcraft.jsch.SocketFactory(){
      public Socket createSocket(String h,int p) throws IOException { Socket k=new Socket(); k.setTcpNoDelay(true); k.connect(new InetSocketAddress(h,p),10000); return k; }
      public InputStream getInputStream(Socket k) throws IOException { return new BufferedInputStream(k.getInputStream(),65536); }
      public OutputStream getOutputStream(Socket k) throws IOException { return k.getOutputStream(); } });
    s.setConfig("StrictHostKeyChecking","no"); s.setConfig("PreferredAuthentications","password,keyboard-interactive"); s.setConfig("compression.s2c","none"); s.setConfig("compression.c2s","none");
    s.setConfig("cipher.s2c","aes128-gcm@openssh.com"); s.setConfig("cipher.c2s","aes128-gcm@openssh.com"); s.setServerAliveInterval(30000); s.connect(20000);
    ServerSocket ss=new ServerSocket(Integer.parseInt(a[2]),64,InetAddress.getByName("127.0.0.1"));
    while(true){ Socket k=ss.accept(); new Thread(()->client(s,k)).start(); }
  }
  static void client(Session ses, Socket s){
    try { s.setTcpNoDelay(true); InputStream i=s.getInputStream(); OutputStream o=s.getOutputStream();
      i.read(); int n=i.read(); for(int k=0;k<n;k++) i.read(); o.write(new byte[]{5,2}); o.flush(); i.read(); int l=i.read(); for(int k=0;k<l;k++) i.read(); l=i.read(); for(int k=0;k<l;k++) i.read(); o.write(new byte[]{1,0}); o.flush();
      i.read(); i.read(); i.read(); i.read(); String h=i.read()+"."+i.read()+"."+i.read()+"."+i.read(); int p=(i.read()<<8)|i.read();
      ChannelDirectTCPIP ch=(ChannelDirectTCPIP)ses.openChannel("direct-tcpip"); InputStream ci=FlowInput.attach(ch,WIN); ch.setHost(h); ch.setPort(p); OutputStream co=ch.getOutputStream(); ch.connect(20000);
      o.write(new byte[]{5,0,0,1,0,0,0,0,0,0}); o.flush();
      Thread t=new Thread(()->{ pump(ci,o); try{ s.shutdownOutput(); }catch(Exception e){} }); t.start(); pump(i,co); try{ co.close(); }catch(Exception e){} t.join(3000); ci.close(); ch.disconnect();
    } catch(Exception e){} finally { try{ s.close(); }catch(Exception e){} } }
  static void pump(InputStream a, OutputStream b){ byte[] buf=new byte[65536]; try{ int k; while((k=a.read(buf))>=0){ b.write(buf,0,k); b.flush(); } }catch(Exception e){} }
}
