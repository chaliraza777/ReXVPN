package com.jcraft.jsch;

import static org.junit.Assert.*;
import java.io.OutputStream;
import org.junit.Test;

/** The SSH window: grows for a fast app, never for a slow one, never past the common limit, and gives all back. */
public class FlowInputTest {
    private static final int MB = 1 << 20;
    private static class Ch extends ChannelDirectTCPIP {
        OutputStream sink; int first;
        @Override public void setOutputStream(OutputStream o) { sink = o; }
        @Override void setLocalWindowSize(int n) { super.setLocalWindowSize(n); if (first == 0) first = n; }
        @Override public Session getSession() throws JSchException { throw new JSchException("test"); }
    }
    private static int window(FlowInput f) throws Exception { java.lang.reflect.Field w = FlowInput.class.getDeclaredField("window"); w.setAccessible(true); return w.getInt(f); }
    private static void pass(Ch c, FlowInput f, int mb) throws Exception {
        byte[] b = new byte[32768], r = new byte[65536];
        for (int i = 0; i < mb * 32; i++) { c.sink.write(b, 0, b.length); assertEquals(b.length, f.read(r)); }
    }

    @Test public void growsForAFastAppAndGivesBack() throws Exception {
        long before = FlowInput.grownNow();
        Ch c = new Ch(); FlowInput f = FlowInput.attach(c, 8 * MB);
        assertEquals(2 * MB, c.first);
        pass(c, f, 2); assertEquals(4 * MB, window(f));
        pass(c, f, 40); assertEquals(8 * MB, window(f));
        assertEquals(before + 6 * MB, FlowInput.grownNow());
        f.close(); f.close(); c.sink.close();
        assertEquals(before, FlowInput.grownNow());
    }

    @Test public void slowAppStaysSmall() throws Exception {
        Ch c = new Ch(); FlowInput f = FlowInput.attach(c, 8 * MB);
        byte[] b = new byte[32768], r = new byte[32768];
        for (int i = 0; i < 64; i++) c.sink.write(b, 0, b.length);      // 2 MB wait
        for (int i = 0; i < 200; i++) { f.read(r); c.sink.write(b, 0, b.length); }
        assertEquals(2 * MB, window(f)); assertEquals(2 * MB, f.available());
        f.close(); assertEquals(0, f.available());
    }

    @Test public void allTogetherStayUnderTheLimit() throws Exception {
        long old = FlowInput.growLimit, before = FlowInput.grownNow(); FlowInput.growLimit = before + 7 * MB;
        try {
            FlowInput[] all = new FlowInput[5];
            for (int i = 0; i < 5; i++) { Ch c = new Ch(); all[i] = FlowInput.attach(c, 8 * MB); pass(c, all[i], 20); }
            assertTrue(FlowInput.grownNow() <= before + 7 * MB);
            for (FlowInput f : all) f.close();
            assertEquals(before, FlowInput.grownNow());
        } finally { FlowInput.growLimit = old; }
    }
}
