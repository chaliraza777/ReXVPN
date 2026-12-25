package com.jcraft.jsch;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayDeque;

/**
 * What the server sends on one SSH channel, with real flow control.
 *
 * JSch keeps 32 KB per channel and asks the server for more as soon as data ARRIVES. When one app on the phone
 * takes its data slowly (a paused video, a background download), those 32 KB are full, JSch's only reading thread
 * waits for that app, and every other connection of the whole session stands still. Here the reading thread never
 * waits, and the server is asked for more only after the app has TAKEN data, so at most one window is kept.
 *
 * The window starts small and grows by itself while the app takes data as fast as it comes, so a far server is
 * used at full speed. All connections together may only grow by a part of the app's memory.
 *
 * In JSch's package because it sends JSch's own window message. ReX VPN code, not a part of JSch.
 */
public final class FlowInput extends InputStream {
    private final Channel ch;
    /** The window every connection starts with. */
    public static final int START = 2 << 20;
    /** What all connections together may have above [START], and what they have now. */
    static volatile long growLimit = Runtime.getRuntime().maxMemory() / 4;
    private static final java.util.concurrent.atomic.AtomicLong grown = new java.util.concurrent.atomic.AtomicLong();

    private final int max;
    private int window;         // now
    private int waiting;        // bytes in q
    private long since = System.nanoTime();   // when the app began to take this window
    private long inWindow;      // taken since then
    private long mine;          // my part of [grown]
    private final ArrayDeque<byte[]> q = new ArrayDeque<>();
    private int pos;            // read position in the first block
    private int taken;          // taken by the app, not yet told to the server
    private boolean eof;

    private FlowInput(Channel ch, int max) { this.ch = ch; this.max = max; this.window = Math.min(START, max); }

    static long grownNow() { return grown.get(); }

    /** Bytes to add to the window: twice as much when a whole window was taken within a second and nothing waits. */
    private int grow(int n) {
        inWindow += n;
        if (inWindow < window) return 0;
        long now = System.nanoTime();
        boolean fast = now - since < 1_000_000_000L && waiting < window / 4;
        since = now; inWindow = 0;
        int add = Math.min(window, max - window);
        if (!fast || add <= 0) return 0;
        if (grown.addAndGet(add) > growLimit) { grown.addAndGet(-add); return 0; }
        mine += add; window += add;
        return add;
    }

    private void release() { if (mine > 0) { grown.addAndGet(-mine); mine = 0; } }

    /** Before connect(). [max] = the most that may be on its way or waiting for the app. */
    public static FlowInput attach(Channel ch, int max) {
        final FlowInput f = new FlowInput(ch, max);
        ch.setLocalWindowSizeMax(Integer.MIN_VALUE);   // JSch itself never asks for more: only f does
        ch.setLocalWindowSize(f.window);
        ch.setLocalPacketSize(0x8000);
        ch.setOutputStream(new OutputStream() {
            @Override public void write(int b) { write(new byte[] {(byte) b}, 0, 1); }
            @Override public void write(byte[] b, int off, int len) {
                if (len <= 0) return;
                byte[] c = new byte[len];
                System.arraycopy(b, off, c, 0, len);
                synchronized (f.q) { if (!f.eof) { f.q.add(c); f.waiting += len; f.q.notifyAll(); } }
            }
            @Override public void close() { synchronized (f.q) { f.eof = true; f.release(); f.q.notifyAll(); } }
        });
        return f;
    }

    @Override public int read() throws IOException {
        byte[] one = new byte[1];
        return read(one, 0, 1) < 0 ? -1 : one[0] & 255;
    }

    @Override public int read(byte[] b, int off, int len) throws IOException {
        if (len == 0) return 0;
        int n = 0, tell = 0;
        synchronized (q) {
            while (q.isEmpty()) {
                if (eof) return -1;
                try { q.wait(); } catch (InterruptedException e) { throw new IOException("interrupted"); }
            }
            while (n < len && !q.isEmpty()) {
                byte[] h = q.peek();
                int k = Math.min(len - n, h.length - pos);
                System.arraycopy(h, pos, b, off + n, k);
                n += k; pos += k;
                if (pos == h.length) { q.poll(); pos = 0; }
            }
            waiting -= n;
            if (!eof) {
                taken += n;
                int add = grow(n);
                if (add > 0 || taken >= Math.max(32 * 1024, window / 8)) { tell = taken + add; taken = 0; }
            }
        }
        if (tell > 0) more(tell);
        return n;
    }

    @Override public int available() {
        synchronized (q) { return waiting; }
    }

    /** The app is gone: nothing is kept any more. */
    @Override public void close() { synchronized (q) { eof = true; q.clear(); pos = 0; waiting = 0; release(); q.notifyAll(); } }

    private void more(int n) {
        try {
            Session s = ch.getSession();
            Buffer buf = new Buffer(100);
            Packet p = new Packet(buf);
            p.reset();
            buf.putByte((byte) Session.SSH_MSG_CHANNEL_WINDOW_ADJUST);
            buf.putInt(ch.getRecipient());
            buf.putInt(n);
            synchronized (ch) { if (!ch.close) s.write(p); }
            ch.setLocalWindowSize(window);   // only a number for JSch's own check, which must never fire
        } catch (Exception e) { }   // the session ended: the reader sees the end by itself
    }
}
