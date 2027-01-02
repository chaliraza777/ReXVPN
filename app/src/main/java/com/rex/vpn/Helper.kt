package com.rex.vpn

/**
 * A local helper that some config types need before Xray can send traffic: it opens a SOCKS port on 127.0.0.1
 * (SSH over a DNS tunnel, UDP Custom). Xray then sends everything to that port. VLESS, VMess, Trojan, Shadowsocks,
 * Hysteria2 and WireGuard need none: Xray talks to the server itself.
 */
interface Helper {
    val port: Int
    val ports: List<Int> get() = listOf(port)
    val alive: Boolean
    fun start()
    fun stop()
    /** The line went dead, or nothing answers through it: the next start may take another way. */
    fun lineDead() { }
    /** Real UDP-support probe (udpgw round-trip) returning the INFO log line, or null
     *  when this helper has no UDP path to probe (caller logs the static line). */
    fun probeUdp(): String? = null

    companion object {
        fun needs(n: Node) = n.type == "udp" || n.type == "ssh" || n.type in Node.TUNNELS || (n.type in setOf("socks", "http") && n.sec != "tls") || n.covered
        fun of(c: android.content.Context, n: Node, quiet: Boolean = false): Helper? = when (n.type) {
            "udp", "slip", "dnstt", "vay", "v2dns" -> if (n.par > 1 && !quiet) Multi(c, n) else if (n.type == "udp") UdpCustom(c, n, quiet) else DnsSsh(c, n, quiet = quiet)
            "socks" -> SocksHelper(c, n, quiet)
            "http" -> HttpHelper(n, quiet)
            "ssh" -> SshHelper(c, n, quiet)
            "vless", "vmess", "trojan" -> if (n.covered) CoverHelper(c, n, quiet) else null
            else -> null
        }
    }
}

/**
 * The door of one parallel tunnel: Xray connects here, and it is passed on to the tunnel, or to another one while this one is down
 * ([target] = the local port, 0 = none). Connections it has passed on stay open when it closes. [MOST] at once, like [SshSocks].
 */
internal class StandIn(private val target: () -> Int) {
    private val busy = java.util.concurrent.atomic.AtomicInteger()
    private val server = java.net.ServerSocket(0, 128, java.net.InetAddress.getByName("127.0.0.1"))
    val port: Int = server.localPort
    /** Bytes that came out of the tunnel so far. */
    val came = java.util.concurrent.atomic.AtomicLong()
    init {
        thread { try { while (true) { val a = server.accept(); if (busy.get() >= MOST) a.close() else { busy.incrementAndGet(); try { thread { try { pass(a) } finally { busy.decrementAndGet() } } } catch (e: OutOfMemoryError) { busy.decrementAndGet(); a.close() } } } } catch (e: Exception) { } }
    }
    private fun pass(a: java.net.Socket) {
        val b = java.net.Socket()
        try {
            val to = target(); if (to == 0) throw java.io.IOException("no tunnel")
            a.tcpNoDelay = true; b.tcpNoDelay = true; b.connect(java.net.InetSocketAddress("127.0.0.1", to), 3000)
            val up = thread { copy(a, b) }
            copy(b, a, came); up.join()
        } catch (e: Exception) { } finally { try { a.close() } catch (e: Exception) { }; try { b.close() } catch (e: Exception) { } }
    }
    /** One direction; its end is passed on alone, the other one may still have data. */
    private fun copy(from: java.net.Socket, to: java.net.Socket, count: java.util.concurrent.atomic.AtomicLong? = null) {
        try {
            val i = from.getInputStream(); val o = to.getOutputStream(); val b = ByteArray(16384)
            while (true) { val k = i.read(b); if (k < 0) break; count?.addAndGet(k.toLong()); o.write(b, 0, k) }
            to.shutdownOutput()
        } catch (e: Exception) { try { from.close() } catch (x: Exception) { }; try { to.close() } catch (x: Exception) { } }
    }
    private fun thread(f: () -> Unit) = Thread(f, "stand-in").apply { isDaemon = true; start() }
    fun close() { try { server.close() } catch (e: Exception) { } }
    companion object { internal const val MOST = 800 }
}

/** Parallel tunnels (DNS tunnels and UDP Custom): N engines, Xray spreads the connections over their ports. */
class Multi(private val c: android.content.Context, private val n: Node) : Helper {
    private val list = java.util.concurrent.CopyOnWriteArrayList<Helper>()
    @Volatile private var ended = false
    private val all = java.util.Collections.synchronizedList(mutableListOf<Helper>())   // every engine started, so stop() can end them even mid-start
    private val stands = java.util.concurrent.CopyOnWriteArrayList<StandIn>()   // their ports are the ones Xray knows: they stay when a tunnel starts again on another one
    override val port: Int get() = stands.firstOrNull()?.port ?: 0
    override val ports: List<Int> get() = stands.map { it.port }
    override val alive: Boolean get() = list.any { it.alive }   // the broken ones come back by themselves, see watch()

    /** Tunnel [i]. The DNS resolvers are taken in turn ([at]); Slipstream uses all of them itself in every tunnel (multipath). */
    private fun make(i: Int, at: Int): Helper = (" #" + (i + 1)).let { tag ->
        if (n.type == "udp") UdpCustom(c, n, tag = tag) else DnsSsh(c, n, if (n.type == "slip") null else n.resList.let { it[at % it.size] }, tag = tag) }

    override fun start() {
        val errors = java.util.Collections.synchronizedList(mutableListOf<String>())
        val ts = (0 until n.par.coerceIn(1, Node.MOST_PAR)).map { i ->
            val h = make(i, i).also { all.add(it) }
            Thread { try { h.start() } catch (e: Exception) {
                val m = e.message ?: "failed"
                // a wrong password is the same for all: said once
                if (synchronized(errors) { (m in errors && AuthFail.isAuth(m)).also { errors.add(m) } }.not()) Core.log("Tunnel #" + (i + 1) + ": " + m)
            } } to h
        }
        ts.forEach { it.first.start() }
        ts.forEach { it.first.join(70000) }
        list.clear(); list.addAll(ts.map { it.second }.filter { it.alive })
        if (list.isEmpty()) { stop()
            throw Exception(errors.firstOrNull { AuthFail.isAuth(it) } ?: "No tunnel started") }
        if (list.size < ts.size) Core.log("Using " + list.size + " of " + ts.size + " tunnels")
        ts.map { it.second }.filter { !it.alive }.forEach { it.stop() }
        for (i in list.indices) stands.add(StandIn { (list.getOrNull(i)?.takeIf { it.alive } ?: list.filter { it.alive }.randomOrNull())?.port ?: 0 })
        if (ended) { stop(); throw Exception("stopped") }
        if (list.size > 1) watch()
    }

    /** One broken tunnel must not cut the others: it is started again alone, and its [StandIn] passes its share on meanwhile. */
    private fun watch() {
        for (i in list.indices) Thread {
            var fails = 0; var at = i; var looked = System.currentTimeMillis(); var since = looked; var cut = 0
            while (!ended) {
                Thread.sleep(1000)
                // V2Ray + DNS has no SSH session that would notice it: an engine can run on while its resolver says nothing any more
                if (!ended && n.type == "v2dns" && list.getOrNull(i)?.alive == true && System.currentTimeMillis() - looked > LOOK_MS) {
                    if (awake() && silent(i)) { Core.log("Tunnel #" + (i + 1) + " gets no answer, the others do"); at++; try { list[i].stop() } catch (e: Exception) { } }
                    looked = System.currentTimeMillis()
                }
                if (ended || list.getOrNull(i)?.alive != false) { continue }
                if (fails == 0 && n.type != "v2dns") {
                    // cut soon after its login while others go on: this server allows fewer logins, or its DNS resolver is no good
                    cut = if (System.currentTimeMillis() - since < SHORT_MS && list.any { it.alive }) cut + 1 else 0
                    if (cut > 0) at++
                    if (cut >= 3) { Core.log("Tunnel #" + (i + 1) + " is cut again and again, so it stays off: the server may allow fewer connections for this user"); try { list[i].stop() } catch (e: Exception) { }; break }
                }
                if (fails == 0) Core.log("Tunnel #" + (i + 1) + " ended, the others go on: it starts again")
                try { list[i].stop() } catch (e: Exception) { }
                val until = System.currentTimeMillis() + again(fails)
                while (!ended && System.currentTimeMillis() < until) Thread.sleep(200)
                if (ended) break
                val h = make(i, at); all.add(h)
                if (ended) { h.stop(); break }
                try { h.start(); all.remove(list[i]); list[i] = h; fails = 0; since = System.currentTimeMillis() }
                catch (e: Exception) { h.stop(); all.remove(h); fails++; at++; if (!ended) Core.log("Tunnel #" + (i + 1) + ": " + (e.message ?: "failed")) }
            }
        }.apply { isDaemon = true; name = "tunnel-" + (i + 1) }.start()
    }

    private fun awake() = (c.getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager).isInteractive
    /** Tunnel [i] says nothing, twice, while another one answers in the same time. Without internet all are silent: then nothing is done.
     *  One whose resolver answers lives: on a slow line full of downloads a new page, and all data, can wait longer than we do. */
    private fun silent(i: Int): Boolean {
        val before = stands[i].came.get(); val t0 = System.currentTimeMillis(); val h = list[i] as? DnsSsh
        repeat(2) { if (ended || answers(list[i].port, n.id) || stands[i].came.get() != before || (h?.heardAt ?: 0L) > t0) return false }
        return !ended && list.withIndex().any { (k, t) -> k != i && t.alive && answers(t.port, n.id) }
    }

    companion object {
        private const val LOOK_MS = 45_000L
        private const val SHORT_MS = 90_000L
        /** Ask for a small page through the local tunnel port [port], as VLESS user [id]. True = something came back. An id that is no UUID cannot be asked: true. */
        internal fun answers(port: Int, id: String, ms: Int = 15_000): Boolean {
            val u = try { java.util.UUID.fromString(id.trim()) } catch (e: Exception) { return true }
            val host = "connectivitycheck.gstatic.com".toByteArray()
            return try { java.net.Socket().use { s ->
                s.connect(java.net.InetSocketAddress("127.0.0.1", port), 3000); s.soTimeout = ms
                val b = java.nio.ByteBuffer.allocate(256).put(0).putLong(u.mostSignificantBits).putLong(u.leastSignificantBits).put(0).put(1).putShort(80).put(2).put(host.size.toByte()).put(host)
                    .put("HEAD /generate_204 HTTP/1.1\r\nHost: connectivitycheck.gstatic.com\r\nConnection: close\r\n\r\n".toByteArray())
                s.getOutputStream().write(b.array(), 0, b.position()); s.getOutputStream().flush()
                s.getInputStream().read() >= 0
            } } catch (e: java.io.IOException) { false }
        }
        /** The pause before the next try: 3, 10, then 30 seconds. */
        internal fun again(fails: Int) = when (fails) { 0 -> 3_000L; 1 -> 10_000L; else -> 30_000L }
    }

    override fun stop() { ended = true; stands.forEach { it.close() }; all.toList().forEach { try { it.stop() } catch (e: Exception) { } }; all.clear(); list.clear() }
}

/**
 * Plain SOCKS5 config via a local helper (instead of Xray dialling the SOCKS server
 * itself) so UDP can go through badvpn-udpgw on the server — NetMod's "UDPGW port,
 * applies to protocol SOCKS and SSH". TCP CONNECTs are forwarded through the remote
 * SOCKS5 server (with its login when set); UDP ASSOCIATE relays via udpgw at
 * 127.0.0.1:<Settings UDPGW port> reached through that same SOCKS5 server.
 * SOCKS-over-TLS configs keep the Xray path (no helper).
 */
class SocksHelper(private val c: android.content.Context, private val n: Node,
                  private val quiet: Boolean = false) : Helper {
    private var socks: SshSocks? = null
    @Volatile private var running = false
    override var port = 0
        private set
    override val alive: Boolean get() = running

    private fun openTcp(host: String, destPort: Int): TcpConn =
        dial(n.addr, n.port, n.id.substringBefore(':'), n.id.substringAfter(':', ""), host, destPort)

    private val relay: UdpRelay by lazy {
        lateinit var r: UdpRelay
        r = UdpRelay {
            val conn = openTcp("127.0.0.1", Core.udpgwPort(c))
            UdpGwClient(conn.inp, conn.out,
                { conid, src, srcPort, payload -> r.onGwPacket(conid, src, srcPort, payload) },
                { conn.close() }).also { it.start() }
        }
        r
    }

    override fun probeUdp(): String? {
        val port = Core.udpgwPort(c)
        val dns = Core.dns(c).firstOrNull() ?: "1.1.1.1"
        return if (relay.probe(dns))
            "INFO: server support UDP (UDPGW port $port), suitable for connections such as game, voice/video call, etc"
        else
            "INFO: UDP not supported: udpgw unreachable on port $port (server needs badvpn-udpgw on 127.0.0.1:$port, or change Settings → UDPGW port); TCP works, games/voice UDP will not pass"
    }

    override fun start() {
        if (!quiet) Core.log("SOCKS5 · " + (if (n.locked) "•••" else n.addr + ":" + n.port))
        // Wrong SOCKS login must show at connect time, not as a silent dead
        // tunnel later: run the login handshake once now (auth only, the
        // CONNECT target reply does not matter here).
        if (n.id.substringBefore(':').isNotEmpty()) {
            try { openTcp(n.addr, n.port).close() }
            catch (e: Exception) { if (AuthFail.isAuth(e.message)) throw e }
        }
        val ss = SshSocks({ null }, openTcp = { h, p -> openTcp(h, p) }, relay = relay)
        ss.start()
        socks = ss
        port = ss.port
        running = true
    }

    override fun stop() {
        running = false
        try { socks?.stop() } catch (e: Exception) {}
        socks = null
    }

    companion object {
        /** One TCP stream to host:port through the SOCKS5 server at [addr]:[port]. Unit-tested. */
        internal fun dial(addr: String, port: Int, user: String, pw: String, host: String, destPort: Int): TcpConn {
            val s = java.net.Socket()
            try {
                s.tcpNoDelay = true
                s.soTimeout = 15000   // for the handshake only, see the end
                s.connect(java.net.InetSocketAddress(addr, port), 15000)
                val i = s.getInputStream(); val o = s.getOutputStream()
                if (user.isNotEmpty()) {
                    o.write(byteArrayOf(5, 2, 0, 2)); o.flush()
                    val v = i.read(); val m = i.read()
                    if (v != 5) throw Exception("SOCKS5 server did not answer")
                    if (m == 2) {
                        val u = user.toByteArray(Charsets.UTF_8); val p = pw.toByteArray(Charsets.UTF_8)
                        o.write(byteArrayOf(1, u.size.toByte()) + u + byteArrayOf(p.size.toByte()) + p); o.flush()
                        if (i.read() != 1 || i.read() != 0) throw Exception(AuthFail.message("SOCKS5"))
                    } else if (m != 0) throw Exception(AuthFail.message("SOCKS5"))
                } else {
                    o.write(byteArrayOf(5, 1, 0)); o.flush()
                    if (i.read() != 5 || i.read() != 0) throw Exception("SOCKS5 server did not answer")
                }
                // A name goes to the server as it is. It is never looked up on the phone: that question
                // would leave the phone outside the VPN.
                val ip = if (Core.isIp(host)) java.net.InetAddress.getByName(host).address else null
                val dst = if (ip != null) byteArrayOf(if (ip.size == 4) 1 else 4) + ip
                    else host.toByteArray(Charsets.UTF_8).let { h -> if (h.size > 255) throw Exception("name too long"); byteArrayOf(3, h.size.toByte()) + h }
                o.write(byteArrayOf(5, 1, 0) + dst + byteArrayOf((destPort shr 8).toByte(), destPort.toByte())); o.flush()
                val ver = i.read(); val rep = i.read(); i.read()
                if (ver != 5 || rep != 0) throw Exception("SOCKS5 connect failed (reply $rep)")
                when (i.read()) {
                    1 -> repeat(4) { i.read() }
                    3 -> { val len = i.read(); repeat(len) { i.read() } }
                    4 -> repeat(16) { i.read() }
                    else -> throw Exception("SOCKS5 bad reply")
                }
                i.read(); i.read()
                // Connected: no time limit any more. With it, every connection that was quiet for 15 s
                // (chats, notifications, a paused video, the UDP relay) was cut.
                s.soTimeout = 0
                return halfClosing(s, i, o)
            } catch (e: Throwable) { try { s.close() } catch (x: Exception) { }; throw e }
        }
    }
}

/** An open connection whose "out" can be finished alone: the server is told that nothing more comes,
 *  its answer still arrives. */
internal fun halfClosing(s: java.net.Socket, i: java.io.InputStream, o: java.io.OutputStream): TcpConn {
    val half = object : java.io.FilterOutputStream(o) {
        override fun write(b: ByteArray, off: Int, len: Int) = o.write(b, off, len)
        override fun close() { try { o.flush(); s.shutdownOutput() } catch (e: Exception) { } }
    }
    return TcpConn(i, half) { try { s.close() } catch (e: Exception) { } }
}

/**
 * HTTP proxy config (without TLS) via a local helper, like SOCKS5 above. Xray's own HTTP proxy client
 * loses the website's first bytes when they arrive together with the proxy's "200" answer (mobile data
 * does that): the page then never loaded. Here the answer is read byte by byte, nothing is lost.
 * An HTTP proxy carries TCP only.
 */
class HttpHelper(private val n: Node, private val quiet: Boolean = false) : Helper {
    private var socks: SshSocks? = null
    @Volatile private var running = false
    override var port = 0
        private set
    override val alive: Boolean get() = running

    override fun start() {
        if (!quiet) Core.log("HTTP proxy · " + (if (n.locked) "•••" else n.addr + ":" + n.port))
        // a wrong login shows now, not as a tunnel that carries nothing
        if (n.id.substringBefore(':').isNotEmpty()) {
            try { dial(n.addr, n.port, n.id, n.addr, n.port).close() }
            catch (e: Exception) { if (AuthFail.isAuth(e.message)) throw e }
        }
        val ss = SshSocks({ null }, openTcp = { h, p -> dial(n.addr, n.port, n.id, h, p) })
        ss.start()
        socks = ss
        port = ss.port
        running = true
    }

    override fun stop() {
        running = false
        try { socks?.stop() } catch (e: Exception) { }
        socks = null
    }

    companion object {
        /** One TCP stream to host:port through the HTTP proxy at [addr]:[port] ([login] = "user:pass" or empty). Unit-tested. */
        internal fun dial(addr: String, port: Int, login: String, host: String, destPort: Int): TcpConn {
            val s = java.net.Socket()
            try {
                s.tcpNoDelay = true
                s.soTimeout = 15000   // for the handshake only
                s.connect(java.net.InetSocketAddress(addr, port), 15000)
                val i = s.getInputStream(); val o = s.getOutputStream()
                val target = SshTransport.hostPort(host, destPort)   // a name goes to the proxy as it is, never looked up here
                val auth = if (login.isEmpty()) "" else "Proxy-Authorization: Basic " +
                    java.util.Base64.getEncoder().encodeToString((if (login.contains(':')) login else "$login:").toByteArray(Charsets.UTF_8)) + "\r\n"
                o.write(("CONNECT $target HTTP/1.1\r\nHost: $target\r\n${auth}Proxy-Connection: Keep-Alive\r\n\r\n").toByteArray(Charsets.UTF_8)); o.flush()
                val status = SshTransport.readHttpHeaders(i)
                val code = Regex("^HTTP/\\S+\\s+(\\d{3})").find(status)?.groupValues?.get(1)?.toIntOrNull() ?: throw Exception("The HTTP proxy did not answer")
                if (code == 407) throw Exception(AuthFail.message("HTTP proxy"))
                if (code !in 200..299) throw Exception("HTTP proxy: $code")
                s.soTimeout = 0
                return halfClosing(s, i, o)
            } catch (e: Throwable) { try { s.close() } catch (x: Exception) { }; throw e }
        }
    }
}
