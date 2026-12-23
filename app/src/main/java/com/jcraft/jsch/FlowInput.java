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
 * In JSch's package because it sends JSch's own window message. ReX VPN code, not a part of JSch.
 */
public final class FlowInput extends InputStream {
    private final Channel ch;
    private final int window, step;
    private final ArrayDeque<byte[]> q = new ArrayDeque<>();
    private int pos;            // read position in the first block
    private int taken;          // taken by the app, not yet told to the server
    private boolean eof;

    private FlowInput(Channel ch, int window) {
        this.ch = ch; this.window = window; this.step = Math.max(32 * 1024, window / 8);
    }

    /** Before connect(). [window] = the most that is on its way or waiting for the app. */
    public static FlowInput attach(Channel ch, int window) {
        final FlowInput f = new FlowInput(ch, window);
        ch.setLocalWindowSizeMax(Integer.MIN_VALUE);   // JSch itself never asks for more: only f does
        ch.setLocalWindowSize(window);
        ch.setLocalPacketSize(0x8000);
        ch.setOutputStream(new OutputStream() {
            @Override public void write(int b) { write(new byte[] {(byte) b}, 0, 1); }
            @Override public void write(byte[] b, int off, int len) {
                if (len <= 0) return;
                byte[] c = new byte[len];
                System.arraycopy(b, off, c, 0, len);
                synchronized (f.q) { if (!f.eof) { f.q.add(c); f.q.notifyAll(); } }
            }
            @Override public void close() { synchronized (f.q) { f.eof = true; f.q.notifyAll(); } }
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
            taken += n;
            if (taken >= step && !eof) { tell = taken; taken = 0; }
        }
        if (tell > 0) more(tell);
        return n;
    }

    @Override public int available() {
        synchronized (q) { int s = -pos; for (byte[] c : q) s += c.length; return Math.max(0, s); }
    }

    /** The app is gone: nothing is kept any more. */
    @Override public void close() { synchronized (q) { eof = true; q.clear(); pos = 0; q.notifyAll(); } }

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
