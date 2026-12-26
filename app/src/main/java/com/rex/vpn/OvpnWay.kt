package com.rex.vpn

import android.content.Context
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * OpenVPN inside SSL, WebSocket or both. OpenVPN itself only knows plain TCP, so it connects to a port of this class on
 * 127.0.0.1, and every connection goes on to the server inside the chosen cover ([LayeredSocketFactory], the same one SSH uses).
 * When a cover ends, OpenVPN's connection ends too, and OpenVPN connects again by itself.
 */
internal class OvpnWay(private val c: Context, private val n: Node) {
    private val srv = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
    val port: Int get() = srv.localPort
    @Volatile private var dead = false
    @Volatile private var cut: (() -> Unit)? = null
    /** Connections in a row that brought no answer, and why the last one did not. */
    @Volatile var fails = 0; private set
    @Volatile var why = ""; private set

    fun start() = Thread {
        while (!dead) {
            val s = try { srv.accept() } catch (e: Exception) { break }
            cut?.let { try { it() } catch (e: Exception) { } }   // OpenVPN has one connection; an older one is over
            Thread { carry(s) }.apply { isDaemon = true }.start()
        }
    }.apply { isDaemon = true }.start()

    fun stop() {
        dead = true
        try { srv.close() } catch (e: Exception) { }
        cut?.let { try { it() } catch (e: Exception) { } }
    }

    private fun carry(s: Socket) {
        val f = LayeredSocketFactory(n, false, Store.str(c, "tlstype", "Auto"), null, System.nanoTime() / 1_000_000 + 20_000, plain = true)
        val got = java.util.concurrent.atomic.AtomicBoolean()
        fun end() { try { s.close() } catch (e: Exception) { }; f.cut() }
        val mine = { end() }
        cut = mine
        if (dead) { end(); return }
        try {
            s.tcpNoDelay = true
            val w = f.createSocket(n.addr, n.port)
            f.tcp?.let { SshEngine.shortQueue(it) }
            val ws = f.usedWs
            Thread { pump(s.getInputStream(), w.getOutputStream()); end() }.apply { isDaemon = true }.start()
            Thread { try { Thread.sleep(WAIT_MS) } catch (e: InterruptedException) { }; if (!got.get()) end() }.apply { isDaemon = true }.start()
            val i = w.getInputStream(); val o = s.getOutputStream(); val b = ByteArray(64 shl 10)
            val k = try { i.read(b) } catch (e: Exception) { -1 }
            if (k <= 0 || !answers(b[0].toInt() and 0xFF)) {
                // Most servers carry OpenVPN as it is after the WebSocket answer, others in WebSocket frames: the next try uses the other way.
                if (ws != null) LayeredSocketFactory.FRAMING[f.framingKey()] = !ws
                throw java.io.IOException("the server does not answer as OpenVPN")
            }
            got.set(true); fails = 0
            if (ws != null) LayeredSocketFactory.FRAMING[f.framingKey()] = ws
            o.write(b, 0, k); o.flush()
            pump(i, o)
        } catch (e: Exception) {
            if (!dead && cut === mine) { fails++; why = e.message ?: "failed"; Core.log("OpenVPN " + Node.OVPN_WAYS[n.way] + ": " + why.take(160)) }
        }
        end()
    }

    private fun pump(i: java.io.InputStream, o: java.io.OutputStream) {
        val b = ByteArray(64 shl 10)
        try { while (true) { val k = i.read(b); if (k < 0) break; o.write(b, 0, k); o.flush() } } catch (e: Exception) { }
    }

    companion object {
        private const val WAIT_MS = 7000L
        /** OpenVPN's first packet over TCP is short: its length (2 bytes) starts with 0. A WebSocket frame or text does not. Pure, tested. */
        internal fun answers(first: Int) = first == 0
    }
}
