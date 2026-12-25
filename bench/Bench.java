import com.jcraft.jsch.*;
import java.io.*; import java.util.*; import java.util.concurrent.atomic.*;
public class Bench {
  // args: window MB, channels, sessions, seconds, cipher
  public static void main(String[] a) throws Exception {
    int win=(int)(Double.parseDouble(a[0])*1048576), chans=Integer.parseInt(a[1]), sess=Integer.parseInt(a[2]), secs=Integer.parseInt(a[3]);
    Session[] s=new Session[sess];
    for(int i=0;i<sess;i++){ JSch j=new JSch(); s[i]=j.getSession("rexbench","10.9.0.1",2222); s[i].setPassword("rexbench");
      s[i].setConfig("StrictHostKeyChecking","no"); s[i].setConfig("PreferredAuthentications","password,keyboard-interactive"); s[i].setConfig("compression.s2c","none"); s[i].setConfig("compression.c2s","none");
      s[i].setConfig("cipher.s2c",a[4]); s[i].setConfig("cipher.c2s",a[4]); s[i].connect(20000); }
    AtomicLong got=new AtomicLong();
    for(int i=0;i<chans;i++){ ChannelDirectTCPIP c=(ChannelDirectTCPIP)s[i%sess].openChannel("direct-tcpip"); InputStream in=FlowInput.attach(c,win); c.setHost("127.0.0.1"); c.setPort(9009); c.getOutputStream(); c.connect(20000);
      Thread t=new Thread(()->{ byte[] b=new byte[65536]; try{ int n; while((n=in.read(b))>=0) got.addAndGet(n);}catch(Exception e){} }); t.setDaemon(true); t.start(); }
    Thread.sleep(4000); long g0=got.get(), t0=System.nanoTime(); Thread.sleep(secs*1000L); double sec=(System.nanoTime()-t0)/1e9;
    System.out.printf("RESULT win=%sMB conns=%d sessions=%d %s %.0f Mbps%n",a[0],chans,sess,a[4].split("@")[0],(got.get()-g0)*8/sec/1e6); System.exit(0);
  }
}
