package com.rex.vpn

import android.content.Context
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * VLESS, VMess and Trojan behind an HTTP proxy, a payload, or both. Xray knows no payloads, so it sends its connections to a
 * port of this class on 127.0.0.1; each one goes on to the server through the proxy and after the payload
 * ([LayeredSocketFactory], the same one SSH and OpenVPN use). TLS, Reality and the transport stay Xray's work, inside of it.
 */
internal class CoverHelper(private val c: Context, private val n: Node, private val quiet: Boolean = false) : Helper {
    private val srv = ServerSocket(0, 128, InetAddress.getByName("127.0.0.1"))
    override val port: Int get() = srv.localPort
    @Volatile private var dead = false
    override val alive: Boolean get() = !dead
    private val live: MutableSet<() -> Unit> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private val pool = java.util.concurrent.Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }
    private val door = java.util.concurrent.Semaphore(64)
    @Volatile private var saidAt = 0L

    /** The first connection is only there to see that the way is open: a proxy or payload that does not work is told with its reason. */
    override fun start() {
        if (!quiet) forget()   // maybe another network now
        val f = layers(quiet)
        val stop = { f.cut() }
        live.add(stop)
        try { f.createSocket(n.addr, n.port).close() } finally { live.remove(stop); f.cut() }
        if (dead) throw IOException("stopped")
        run { while (!dead) {
            val s = try { srv.accept() } catch (e: Exception) { break }
            if (!door.tryAcquire()) { close(s); continue }
            run { carry(s) }
        } }
    }

    private fun run(work: () -> Unit) { try { pool.execute(work) } catch (e: java.util.concurrent.RejectedExecutionException) { } }
    private fun close(s: Socket?) { try { s?.close() } catch (e: Exception) { } }

    override fun stop() {
        dead = true
        close2(srv)
        live.toList().forEach { try { it() } catch (e: Exception) { } }
        pool.shutdown()
    }
    private fun close2(s: ServerSocket) { try { s.close() } catch (e: Exception) { } }

    private fun layers(silent: Boolean) = LayeredSocketFactory(n.coverNode(), silent, plain = true, proxyTakesPayload = true, look = ::address)

    private fun carry(s: Socket) {
        val ours = try { !dead && LocalSocks.mine(s) } finally { door.release() }
        if (live.size >= MOST) { close(s); return }   // each one needs two threads: more would end the app
        if (!ours) { close(s); return }   // some other app: it gets nothing, and nothing goes to the server
        val f = layers(true)
        val stop = { close(s); f.cut() }
        live.add(stop)
        try {
            if (dead) return
            s.tcpNoDelay = true
            val w = f.createSocket(n.addr, n.port)
            f.tcp?.let { SshEngine.shortQueue(it, Core.game(c)) }
            val o = w.getOutputStream(); val i = s.getInputStream()
            run { pump(i, o); stop() }
            pump(w.getInputStream(), s.getOutputStream())
        } catch (e: Exception) {
            forget()
            val now = System.nanoTime() / 1_000_000
            if (!dead && !quiet && now - saidAt > 10_000) { saidAt = now; Core.log(n.coverName + ": " + (e.message ?: "failed").take(160)) }
        } finally { stop(); live.remove(stop) }
    }

    companion object {
        /** Connections at the same time. */
        private const val MOST = 500
        fun pump(i: java.io.InputStream, o: java.io.OutputStream) {
            val b = ByteArray(64 shl 10)
            try { while (true) { val k = i.read(b); if (k < 0) break; o.write(b, 0, k); o.flush() } } catch (e: Exception) { }
        }

        private val seen = java.util.concurrent.ConcurrentHashMap<String, Pair<InetAddress, Long>>()
        /** Every connection of every app goes to the same name: it is not looked up each time. */
        fun address(host: String): InetAddress {
            val now = System.nanoTime() / 1_000_000
            seen[host]?.let { if (now - it.second < 120_000) return it.first }
            return InetAddress.getByName(host).also { if (seen.size > 50) seen.clear(); seen[host] = it to now }
        }
        /** Another network, or the address did not answer: look the name up again. */
        fun forget() = seen.clear()

        /** The SHA-256 of the server's certificate, read the way this config goes. No port is opened for it: another app on the
         *  phone could use such a port. The certificate is only read here; Xray then accepts exactly this one. */
        fun certificate(n: Node): String {
            val f = LayeredSocketFactory(n.coverNode(), true, deadline = System.nanoTime() / 1_000_000 + 20_000, plain = true, proxyTakesPayload = true)
            try {
                val w = f.createSocket(n.addr, n.port); w.soTimeout = 10_000
                val sni = n.sni.ifEmpty { n.host.ifEmpty { n.addr } }
                val ctx = javax.net.ssl.SSLContext.getInstance("TLS")
                ctx.init(null, arrayOf<javax.net.ssl.TrustManager>(object : javax.net.ssl.X509TrustManager {
                    override fun checkClientTrusted(c: Array<out java.security.cert.X509Certificate>?, a: String?) {}
                    override fun checkServerTrusted(c: Array<out java.security.cert.X509Certificate>?, a: String?) {}
                    override fun getAcceptedIssuers(): Array<java.security.cert.X509Certificate> = arrayOf()
                }), null)
                val s = ctx.socketFactory.createSocket(w, sni, n.port, true) as javax.net.ssl.SSLSocket
                if (!Core.isIp(sni)) try { s.sslParameters = s.sslParameters.also { it.serverNames = listOf(javax.net.ssl.SNIHostName(sni)) } } catch (e: IllegalArgumentException) { }
                s.startHandshake()
                return java.security.MessageDigest.getInstance("SHA-256").digest(s.session.peerCertificates[0].encoded).joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }
            } finally { f.cut() }
        }
    }
}

/** The server side of SOCKS5 for our own engines (Xray, OpenVPN) on 127.0.0.1. */
internal object LocalSocks {
    /** Read login and request, and say "go on". False = not this app: any other app on the phone does not know the login. */
    fun mine(s: Socket): Boolean = try {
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
}
