package com.rex.vpn

import android.content.Context
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import java.io.File
import java.net.InetAddress

/**
 * SSH over a DNS tunnel: the tunnel client (dnstt, VayDNS or Slipstream, run as a small program) gives a local TCP port
 * that reaches the server's SSH; we log in over it and give Xray a local SOCKS5 port (TCP; DNS goes over TCP).
 */
class DnsSsh(private val c: Context, private val n: Node, private val resOne: String? = null, private val quiet: Boolean = false, private val tag: String = "", private val others: () -> Boolean = { false }) : Helper {
    private val nm = Node.TUNNELS[n.type] ?: n.type
    private val ssh = n.type != "v2dns"   // V2Ray + DNS: Xray talks VLESS straight into the tunnel
    private var proc: Process? = null
    private var session: Session? = null
    private var socks: SshSocks? = null
    @Volatile private var running = false
    /** When the engine last said that good DNS answers come in (tools/dns_port.py), 0 = it never did (DoH and DoT do not say it). */
    @Volatile var heardAt = 0L
        private set
    /** A resolver gave an answer for the tunnel's own domain before this start. */
    @Volatile var answered = false
        private set
    @Volatile private var dead = false   // stop() was called: a start still in progress must not leave anything running
    override var port = 0
        private set
    override val alive: Boolean get() = running && proc?.isAlive == true && (!ssh || session?.isConnected == true)

    /** How the queries reach the resolver: -udp host:53, -dot host:853 or -doh https://… */
    private var mode = n.dnsMode
    private fun transport(res: String, raw: String): List<String> = when (mode) {
        // DoT/DoH keep the resolver HOSTNAME (not the resolved IP) so SNI/certificate
        // verification sees the name the certificate was issued for.
        "dot" -> listOf("-dot", hostPort(raw.removePrefix("https://").substringBefore('/'), 853))
        "doh" -> listOf("-doh", if (raw.startsWith("https://")) raw else "https://" + raw.substringBeforeLast(':').trim('[', ']') + "/dns-query")
        else -> listOf("-udp", res)
    }

    /** host[:port] with [def] filled in when missing or the plain-DNS port 53. */
    private fun hostPort(h: String, def: Int): String {
        val p = h.substringAfterLast(':', "").toIntOrNull()
        return if (p == null || p == 53) h.substringBeforeLast(':').ifEmpty { h } + ":" + def else h
    }

    /** host[:port] or https://host/… → ip:port (looked up once, so the engine does not need DNS itself). */
    private fun resolve(r: String): String {
        val r0 = if (r.startsWith("https://")) r.removePrefix("https://").substringBefore('/') else r
        val rh = (if (r0.contains(':') && !r0.startsWith("[") && r0.count { it == ':' } == 1) r0.substringBeforeLast(':') else r0.substringBeforeLast("]:", r0)).trim('[', ']')
        val rp = (if (r0.contains("]:") || (r0.count { it == ':' } == 1)) r0.substringAfterLast(':', "") else "").toIntOrNull() ?: if (n.type == "slip") 53 else if (n.dnsMode == "dot") 853 else if (n.dnsMode == "doh") 443 else 53   // slipstream resolver is plain UDP DNS
        val rip = InetAddress.getByName(rh).hostAddress ?: rh
        return (if (rip.contains(':')) "[$rip]" else rip) + ":" + rp
    }

    /** VayDNS tuning for slow, far resolvers: a big queue (fewer drops = faster), and one port for all queries, see [DnsWay]. */
    private val vayTune = listOf("-queue-size", "1024", "-udp-shared-socket")

    // How many packets may wait in line: see tools/vay_window.sh (128 up, 512 down)
    // VayDNS keeps its own 10 s without signal: with 60 s the line stayed dead for up to a minute after the signal was back, with 10 s it is there again in 1 to 2

    internal fun cmd(bin: String, res: List<String>, raw: String, local: Int): List<String> = when {
        n.type == "slip" -> listOf(bin, "--tcp-listen-port", local.toString(), "--tcp-listen-host", "127.0.0.1") +
            res.flatMap { listOf(if (n.authMode) "--authoritative" else "--resolver", it) } +
            listOf("--domain", n.ns, "--keep-alive-interval", n.keep.coerceIn(100, 65000).toString(), "--congestion-control", n.cc.ifEmpty { "bbr" }) +
            (if (n.gso) listOf("--gso") else listOf())
        vay -> listOf(bin) + (if (mode == "udp") res.flatMap { listOf("-udp", it) } else transport(res[0], raw)) + listOf("-pubkey", n.pbk, "-domain", n.ns, "-listen", "127.0.0.1:$local", "-log-level", "warning") +
            (if (n.type == "vay") listOf("-record-type", n.rtype) else listOf("-dnstt-compat")) +
            listOf("-max-qname-len", autoLen.toString()) +
            (if (n.rps > 0) listOf("-rps", n.rps.toString()) else listOf()) + (if (mode == "udp") vayTune else listOf())
        else -> listOf(bin) + transport(res[0], raw) + (if (mode != "udp") listOf("-utls", "Chrome") else listOf()) + listOf("-pubkey", n.pbk, n.ns, "127.0.0.1:$local")
    }

    /** Engine lines that say nothing useful. The certificate one: SSH runs inside this tunnel with its
     *  own encryption and a pinned host key, so the outer certificate does not have to be checked. */
    private fun noise(s: String) = STREAM.containsMatchIn(s) || s.contains("debug", true) || s.contains("is deprecated", true) || s.contains("certificate pinning is disabled", true) || s.contains("initial_max_streams", true)

    private fun say(t: String) { if (!quiet) Core.log(t) }

    /** After a dead line another resolver goes first (Slipstream decides by itself, parallel tunnels share them out). */
    private val single = n.type != "slip" && resOne == null
    private var used = ""
    private val turnKey = n.type + "|" + n.ns + "|" + n.res

    /** This resolver did not work, or the line over it died: the next start takes the next one of the list. */
    override fun lineDead() {
        val l = n.resList
        if (quiet || !single || l.size < 2 || used.isEmpty()) return
        val next = nextResolver(l, used)
        turn[turnKey] = next; used = ""
        say("$nm: the next try uses the DNS resolver $next")
    }

    private val alone get() = turnKey in solo
    companion object {
        private const val MANY = 4
        private val told = HashMap<String, Long>()
        /** Parallel tunnels find out the same at the same time: said once. */
        internal fun told(s: String) = synchronized(told) { System.currentTimeMillis() - (told[s] ?: 0L) in 0..60_000 }
        private fun once(s: String) = synchronized(told) { val now = System.currentTimeMillis(); (now - (told[s] ?: 0L) !in 0..10_000).also { if (it) { told.clear(); told[s] = now } } }
        /** Configs whose resolvers did not connect together: the next try takes one alone, the one after that all again. */
        private val solo = java.util.Collections.synchronizedSet(HashSet<String>())
        /** Which resolver of a config works: kept until the app ends, the config itself is not changed. */
        private val turn = java.util.concurrent.ConcurrentHashMap<String, String>()
        internal fun nextResolver(l: List<String>, used: String) = l[(l.indexOf(used) + 1) % l.size]
        /** One line for every website connection that opens, ends or is cut by its app: normal, and it fills the log. */
        internal val STREAM = Regex("""\b(begin|end) stream [0-9a-f]+:\d+|\bstream [0-9a-f]+:\d+ (copy|handle)""")
    }




    override fun start() {
        try { begin(); solo.remove(turnKey) } catch (e: Exception) { if (!stopped && !AuthFail.isAuth(e.message)) { lineDead(); if (!quiet && single && n.resList.size > 1 && !solo.remove(turnKey)) solo.add(turnKey) }; throw e }
    }

    /**
     * Which resolvers and which UDP port this start uses. VayDNS, the Fast engine and Slipstream use all resolvers of the config that answer together ([MANY] at most), the others the first one. Never one that is not written there. First the port
     * of the last connection; if nobody answers there, a new one. If nothing answers at all, the log says so and the config is tried
     * as it is. With "automatic" query length the longest one that gets through is taken.
     */
    private fun way(res: List<String>, many: Boolean): Pair<List<String>, Int> {
        val old = n.type != "slip" && !vay   // the dnstt engine: full length only
        val lens = if (n.type == "slip") listOf(60) else if (old) listOf(DnsWay.FULL) + DnsWay.lengths(n.ns, true, 0) else DnsWay.lengths(n.ns, n.type != "vay", n.qlen)
        if (vay && n.qlen in 1 until lens[0]) say("$nm$tag: query length ${n.qlen} is too short for this domain, ${lens[0]} is the shortest that works")
        // a ping has a port of its own, so it takes nothing from a running tunnel
        val kept = if (quiet) DnsWay.lend(c).also { lent = it } else DnsWay.port(c, tag); var port = kept
        /** The ones of [l] to use, empty = nobody answers. */
        var deaf = listOf<String>()   // these answer, but not for the tunnel's own domain
        fun test(l: List<String>): List<String> {
            val said = l.zip(DnsWay.probe(l, port, n.ns, lens, if (n.type == "slip") 1 else 16))
            val len = if (many) DnsWay.length(said.map { it.second.len }) else said.firstOrNull { it.second.len > 0 }?.second?.len ?: 0
            if (len == 0) {
                val some = said.filter { it.second.any }.map { it.first }
                if (some.isNotEmpty()) deaf = some
                return listOf()
            }
            if (old) {
                val f = said.first { it.second.len > 0 }
                if (f.second.hits[0] == 0) { vay = true; autoLen = len; say("$nm$tag: this network drops the long queries of the normal engine, so the Fast engine is used, with up to $len characters") }
                return listOf(f.first)
            }
            autoLen = len
            if (lens.size > 1) { if (len < lens[0]) say("$nm$tag: queries have up to $len characters, " + if (said.any { it.second.len > len }) "so that more than one resolver can carry them" else "longer ones get no answer in this network") }
            val good = said.filter { it.second.len >= len }.map { it.first }
            if (!many) return good.take(1)
            val short = said.filter { it.second.len in 1 until len }; val none = said.filter { it.second.len == 0 }.map { it.first }
            if (short.isNotEmpty()) say("$nm$tag: left out, they take shorter names only: " + short.joinToString(", ") { it.first + " (" + it.second.len + ")" })
            if (none.isNotEmpty()) say("$nm$tag: no answer from " + none.joinToString(", ") + ", goes on with " + good.joinToString(", "))
            return good
        }
        fun take(l: List<String>): Pair<List<String>, Int> { if (port != kept && !quiet) DnsWay.keep(c, tag, port); return l to port }
        test(res).let { if (it.isNotEmpty()) { answered = true; return take(it) } }
        if (dead) return res to port
        if (deaf.isEmpty() && !quiet) {
            port = DnsWay.newPort()
            test(res).let { if (it.isNotEmpty()) { say("$nm$tag: the old port got no answer, a new one is used"); answered = true; return take(it) } }
        }
        val why = DnsWay.silent(deaf.ifEmpty { res }, deaf.isNotEmpty()); mute = why
        if (others()) throw Exception(why)
        if (!dead && once(why)) say("$nm: $why")
        return take(deaf.ifEmpty { res })
    }
    /** None of the resolvers answered the check before this start. */
    private var mute: String? = null
    private var marked = false   // this engine uses the conversation numbers of [PhoneId]
    @Volatile private var lent = 0   // the port of a ping, until it ends
    private var autoLen = DnsWay.lengths(n.ns, n.type != "vay", n.qlen)[0]
    /** This start uses the VayDNS engine (also the "Fast engine" for dnstt servers). */
    private var vay = n.type == "vay" || n.fast

    private fun begin() {
        vay = n.type == "vay" || n.fast
        if (n.type != "slip" && n.pbk.isEmpty()) throw Exception("The public key is missing")
        val first = turn[turnKey]?.takeIf { it in n.resList }
        val raws = if (resOne != null) listOf(resOne) else if (n.type == "slip" || n.dnsMode == "udp") listOfNotNull(first) + (n.resList - setOfNotNull(first)) else listOf(first ?: n.resList[0])
        mode = n.dnsMode   // exactly as set in the config (UDP 53 unless DoT / DoH was chosen)
        val names = HashMap<String, String>()   // address -> as written in the config
        var res = raws.mapNotNull { r -> try { resolve(r).also { names.putIfAbsent(it, r) } } catch (e: Exception) { if (raws.size == 1) throw e; say("$nm$tag: $r: " + (e.message ?: "no address")); null } }.distinct()
        if (res.isEmpty()) throw Exception("No DNS resolver has an address")
        if (alone && first != null) res = res.take(1)   // together they did not connect: this try with one only
        res = res.take(MANY)
        var udpPort = 0
        if (mode == "udp" || n.type == "slip") { val w = way(res, n.type == "slip" || vay); res = w.first; udpPort = w.second }
        if (dead) throw Exception("stopped")
        used = names[res[0]] ?: raws[0]
        val bin = File(c.applicationInfo.nativeLibraryDir, when { n.type == "slip" -> "libslipstream.so"; vay -> "libvaydns.so"; else -> "libdnstt.so" })
        if (!bin.exists()) throw Exception(nm + " engine is missing in this build")
        val local = UdpCustom.freePort()
        say(nm + tag + " · " + n.ns + " via " + res.joinToString(", ") + if (vay && n.type != "vay") " (fast engine)" else "")
        val pb = ProcessBuilder(cmd(bin.absolutePath, res, raws[0], local)).redirectErrorStream(true)
        if (udpPort > 0) pb.environment()["REX_PORT"] = udpPort.toString()
        if (!ssh) synchronized(this) { if (dead) throw Exception("stopped"); marked = true; pb.environment()["REX_CONV"] = PhoneId.convs(c, if (quiet) -1 else (tag.removePrefix(" #").toIntOrNull() ?: 1) - 1) }
        pb.environment()["SSL_CERT_DIR"] = "/system/etc/security/cacerts"   // DoH / DoT: trust the same certificates as the phone
        // the engines are Go programs and have no DNS of their own on Android: a resolver written as a name gets its address from here
        if (n.type != "slip" && mode != "udp") { val h = (if (raws[0].startsWith("https://")) raws[0].removePrefix("https://").substringBefore('/') else raws[0]).let { if (it.count { c -> c == ':' } == 1) it.substringBefore(':') else it }
            if (!Core.isIp(h.trim('[', ']'))) pb.environment()["REX_HOSTS"] = h + "=" + res[0].substringBeforeLast(':').trim('[', ']') }
        val p = Procs.add(pb.start())
        proc = p
        if (dead) { Procs.stop(p); throw Exception("stopped") }
        Thread { try { p.inputStream.bufferedReader().forEachLine { l -> val s = Core.plain(l).trim(); if (s == "REX-HEARD") heardAt = System.currentTimeMillis() else if (s.isNotEmpty() && !noise(s)) say(nm + tag + ": " + s.take(160)) } } catch (e: Exception) { } }.start()
        val t0 = System.currentTimeMillis()
        while (!knock(local)) {
            if (!p.isAlive) { end(); throw Exception(nm + " stopped") }
            if (System.currentTimeMillis() - t0 > 10000) { end(); throw Exception(nm + " did not start") }
            Thread.sleep(200)
        }
        if (!ssh) {   // V2Ray + DNS: Xray connects VLESS to this port itself
            knocked?.close()
            port = local
            running = true
            say("$nm$tag tunnel ready")
            return
        }
        startSsh(local)
    }

    /** The first connection to the engine, when it is ready. SSH uses this same one: a second one only to look would be one more login that the
     *  server waits for, and an SSH server throws some away when ten wait at once (MaxStartups), five tunnels were enough for that. */
    @Volatile private var knocked: java.net.Socket? = null
    private fun knock(local: Int): Boolean {
        val s = java.net.Socket()
        try { s.connect(java.net.InetSocketAddress("127.0.0.1", local), 300)
            if (s.localPort != local) { knocked = s; return true }   // else: nobody listens there yet, and the socket has reached itself
        } catch (e: java.io.IOException) { }
        try { s.close() } catch (e: java.io.IOException) { }
        return false
    }

    private fun startSsh(local: Int) {
        if (dead) throw Exception("stopped")
        val user = n.id.substringBefore(':'); val pw = n.id.substringAfter(':', "")
        if (user.isEmpty() || pw.isEmpty()) { end(); throw Exception("SSH username:password is missing") }
        val jsch = JSch()
        jsch.hostKeyRepository = PinningHostKeyRepository(c, n.ns + ":" + user, n.hostKey, quiet)
        val ses = jsch.getSession(user, "127.0.0.1", local)
        ses.clientVersion = PhoneId.ssh(c)
        ses.setSocketFactory(object : com.jcraft.jsch.SocketFactory {
            override fun createSocket(host: String, port: Int) = knocked ?: throw java.io.IOException("stopped")
            override fun getInputStream(s: java.net.Socket): java.io.InputStream = s.getInputStream()
            override fun getOutputStream(s: java.net.Socket): java.io.OutputStream = s.getOutputStream()
        })
        ses.setPassword(pw)
        ses.userInfo = PasswordUserInfo(pw)
        ses.setConfig("StrictHostKeyChecking", "yes")
        ses.setConfig("PreferredAuthentications", "password,keyboard-interactive")
        ses.setConfig("compression.s2c", "none")
        ses.setConfig("compression.c2s", "none")
        // fast ciphers first (AES-GCM uses the phone's AES hardware)
        val ciph = "aes128-gcm@openssh.com,aes256-gcm@openssh.com,aes128-ctr,chacha20-poly1305@openssh.com,aes256-ctr"
        ses.setConfig("cipher.s2c", ciph); ses.setConfig("cipher.c2s", ciph)
        ses.setServerAliveInterval(30000)   // battery: fewer radio wake-ups, still well inside NAT timeouts
        ses.setServerAliveCountMax(3)
        session = ses   // before connect, so stop() can interrupt a login still in progress
        try { ses.connect(45000) } catch (e: Exception) { session = null; end()
            throw Exception(AuthFail.clearOrNull("SSH over " + nm, e.message) ?: mute ?: ("SSH login over " + nm + ": " + (e.message ?: "failed"))) }
        if (dead) { ses.disconnect(); throw Exception("stopped") }
        say("SSH login OK$tag · $user (" + nm + ")")
        val ss = SshSocks({ session })
        ss.start()
        socks = ss
        port = ss.port
        running = true
    }

    @Volatile private var stopped = false
    override fun stop() { stopped = true; end() }

    private fun end() {
        dead = true
        running = false
        try { socks?.stop() } catch (e: Exception) { }
        val s = session; session = null
        if (s != null) atMost(500) { s.disconnect() }   // never wait for a tunnel that does not answer; the engine ends next
        val p = proc; proc = null
        Procs.stop(p)
        knocked?.let { knocked = null; try { it.close() } catch (e: java.io.IOException) { } }
        if (lent > 0) { DnsWay.giveBack(lent); lent = 0 }
        synchronized(this) { if (marked) { marked = false; PhoneId.done(c) } }
    }

}
