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
    /** What runs now. A new connection never ends another one: any app on the phone can knock on a local port. OpenVPN closes its old one itself. */
    private val live: MutableSet<() -> Unit> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    /** The way that has worked (WebSocket frames or not): one answer lost on a weak network does not change it. */
    @Volatile private var worked: Boolean? = null
    /** Connections in a row that brought no answer, and why the last one did not. */
    @Volatile var fails = 0; private set
    @Volatile var why = ""; private set

    private val door = java.util.concurrent.Semaphore(24)

    fun start() = Thread {
        while (!dead) {
            val s = try { srv.accept() } catch (e: Exception) { break }
            // not more than this many that have not said who they are: a bad app on the phone can not fill us with threads
            if (!door.tryAcquire()) { try { s.close() } catch (e: Exception) { }; continue }
            Thread { carry(s) }.apply { isDaemon = true }.start()
        }
    }.apply { isDaemon = true }.start()

    fun stop() {
        dead = true
        try { srv.close() } catch (e: Exception) { }
        live.toList().forEach { try { it() } catch (e: Exception) { } }
    }

    private fun carry(s: Socket) {
        val ours = try { !dead && mine(s) } finally { door.release() }
        val f = LayeredSocketFactory(n, false, Store.str(c, "tlstype", "Auto"), null, System.nanoTime() / 1_000_000 + 20_000, plain = true)
        val got = java.util.concurrent.atomic.AtomicBoolean()
        fun end() { try { s.close() } catch (e: Exception) { }; f.cut() }
        val stop = { end() }
        live.add(stop)
        if (dead) { end(); live.remove(stop); return }
        try {
            s.tcpNoDelay = true
            if (!ours) { end(); live.remove(stop); return }   // some other app: it gets nothing, and nothing goes to the server
            val w = f.createSocket(n.addr, n.port)
            f.tcp?.let { SshEngine.shortQueue(it, Core.game(c)) }
            val ws = f.usedWs
            Thread { pump(s.getInputStream(), w.getOutputStream()); end() }.apply { isDaemon = true }.start()
            Thread { try { Thread.sleep(WAIT_MS) } catch (e: InterruptedException) { }; if (!got.get()) end() }.apply { isDaemon = true }.start()
            val i = w.getInputStream(); val o = s.getOutputStream(); val b = ByteArray(64 shl 10)
            val k = try { i.read(b) } catch (e: Exception) { -1 }
            if (k <= 0 || !answers(b[0].toInt() and 0xFF)) {
                // Most servers carry OpenVPN as it is after the WebSocket answer, others in WebSocket frames: the next try uses the other way.
                if (ws != null && (worked != ws || fails >= 2)) LayeredSocketFactory.FRAMING[f.framingKey()] = !ws
                throw java.io.IOException("the server does not answer as OpenVPN")
            }
            got.set(true); fails = 0; worked = ws
            if (ws != null) LayeredSocketFactory.FRAMING[f.framingKey()] = ws
            o.write(b, 0, k); o.flush()
            pump(i, o)
        } catch (e: Exception) {
            if (!dead) { fails++; why = e.message ?: "failed"; Core.log("OpenVPN " + Node.OVPN_WAYS[n.way] + ": " + why.take(160)) }
        }
        end(); live.remove(stop)
    }

    /** OpenVPN comes as a SOCKS5 client with this app's login ([Node.ovpnThrough]); any other app on the phone does not know it. */
    private fun mine(s: Socket): Boolean = try {
        s.soTimeout = 2000
        val i = s.getInputStream(); val o = s.getOutputStream()
        fun rd(n: Int): ByteArray { val b = ByteArray(n); var k = 0; while (k < n) { val r = i.read(b, k, n - k); if (r < 0) throw java.io.EOFException(); k += r }; return b }
        fun one() = rd(1)[0].toInt() and 0xFF
        val ok = one() == 5 && rd(one()).any { it.toInt() == 2 } && run {
            o.write(byteArrayOf(5, 2)); o.flush()
            one() == 1 && String(rd(one())) == LocalLogin.user && java.security.MessageDigest.isEqual(rd(one()), LocalLogin.pass.toByteArray())
        } && run {
            o.write(byteArrayOf(1, 0)); o.flush()
            val h = rd(4)
            rd((when (h[3].toInt()) { 1 -> 4; 4 -> 16; else -> one() }) + 2)
            h[0].toInt() == 5 && h[1].toInt() == 1
        }
        if (ok) { o.write(byteArrayOf(5, 0, 0, 1, 0, 0, 0, 0, 0, 0)); o.flush() }
        s.soTimeout = 0
        ok
    } catch (e: Exception) { false }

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
