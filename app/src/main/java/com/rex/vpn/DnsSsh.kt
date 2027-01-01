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
class DnsSsh(private val c: Context, private val n: Node, private val resOne: String? = null, private val quiet: Boolean = false, private val tag: String = "", private val wantPort: Int = 0) : Helper {
    private val nm = Node.TUNNELS[n.type] ?: n.type
    private val ssh = n.type != "v2dns"   // V2Ray + DNS: Xray talks VLESS straight into the tunnel
    private var proc: Process? = null
    private var session: Session? = null
    private var socks: SshSocks? = null
    @Volatile private var running = false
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

    /** VayDNS tuning for slow, far resolvers: longer per-query wait, more workers, bigger queues (fewer drops = faster). */
    private val vayTune = listOf("-udp-timeout", "1500ms", "-udp-workers", "200", "-queue-size", "1024")

    /** At most this many packets wait in line: with the engine's 512 an upload pushed the ping to seconds. */
    private val window = listOf("-kcp-window-size", "128")
    /** VayDNS gives up after 10 s without signal. Longer only when the link says that the server waits too: with a server that
     *  closes after 10 s the phone would hold a dead line for a minute (measured: 54 s without internet, in place of 2 to 9). */
    private val patient = if (n.idle > 0) listOf("-idle-timeout", n.idle.toString() + "s", "-keepalive", "5s") else listOf()

    internal fun cmd(bin: String, res: List<String>, raw: String, local: Int): List<String> = when {
        n.type == "slip" -> listOf(bin, "--tcp-listen-port", local.toString(), "--tcp-listen-host", "127.0.0.1") +
            res.flatMap { listOf(if (n.authMode) "--authoritative" else "--resolver", it) } +
            listOf("--domain", n.ns, "--keep-alive-interval", n.keep.coerceIn(100, 65000).toString(), "--congestion-control", n.cc.ifEmpty { "bbr" }) +
            (if (n.gso) listOf("--gso") else listOf())
        n.type == "vay" || n.fast -> listOf(bin) + transport(res[0], raw) + listOf("-pubkey", n.pbk, "-domain", n.ns, "-listen", "127.0.0.1:$local", "-log-level", "warning") +
            (if (n.type == "vay") listOf("-record-type", n.rtype) + patient else listOf("-dnstt-compat")) +
            listOf("-max-qname-len", (if (n.qlen > 0) n.qlen else Node.DEFAULT_QLEN).toString()) + window +
            (if (n.rps > 0) listOf("-rps", n.rps.toString()) else listOf()) + (if (mode == "udp") vayTune else listOf())
        else -> listOf(bin) + transport(res[0], raw) + (if (mode != "udp") listOf("-utls", "Chrome") else listOf()) + listOf("-pubkey", n.pbk, n.ns, "127.0.0.1:$local")
    }

    /** Engine lines that say nothing useful. The certificate one: SSH runs inside this tunnel with its
     *  own encryption and a pinned host key, so the outer certificate does not have to be checked. */
    private fun noise(s: String) = STREAM.containsMatchIn(s) || s.contains("debug", true) || s.contains("certificate pinning is disabled", true) || s.contains("initial_max_streams", true)

    private fun say(t: String) { if (!quiet) Core.log(t) }

    /** Only one resolver is used at a time here (Slipstream takes all, parallel tunnels share them out). */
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

    companion object {
        /** Which resolver of a config works: kept until the app ends, the config itself is not changed. */
        private val turn = java.util.concurrent.ConcurrentHashMap<String, String>()
        internal fun nextResolver(l: List<String>, used: String) = l[(l.indexOf(used) + 1) % l.size]
        /** One line for every website connection that opens, ends or is cut by its app: normal, and it fills the log. */
        internal val STREAM = Regex("""\b(begin|end) stream [0-9a-f]+:\d+|\bstream [0-9a-f]+:\d+ (copy|handle)""")
    }




    override fun start() {
        try { begin() } catch (e: Exception) { if (!stopped && !AuthFail.isAuth(e.message)) lineDead(); throw e }
    }

    private fun begin() {
        val lib = when { n.type == "slip" -> "libslipstream.so"; n.type == "vay" || n.fast -> "libvaydns.so"; else -> "libdnstt.so" }
        val bin = File(c.applicationInfo.nativeLibraryDir, lib)
        if (!bin.exists()) throw Exception(nm + " engine is missing in this build")
        if (n.type != "slip" && n.pbk.isEmpty()) throw Exception("The public key is missing")
        val raws = if (n.type == "slip") n.resList else listOf(resOne ?: turn[turnKey]?.takeIf { it in n.resList } ?: n.resList[0])
        used = raws[0]
        val res = raws.map { resolve(it) }
        mode = n.dnsMode   // exactly as set in the config (UDP 53 unless DoT / DoH was chosen)
        val local = if (wantPort > 0 && !ssh) wantPort else UdpCustom.freePort()
        say(nm + tag + " · " + n.ns + " via " + res.joinToString(", ") + if (n.fast && n.type != "vay") " (fast engine)" else "")
        val pb = ProcessBuilder(cmd(bin.absolutePath, res, raws[0], local)).redirectErrorStream(true)
        pb.environment()["SSL_CERT_DIR"] = "/system/etc/security/cacerts"   // DoH / DoT: trust the same certificates as the phone
        // the engines are Go programs and have no DNS of their own on Android: a resolver written as a name gets its address from here
        if (n.type != "slip" && mode != "udp") { val h = (if (raws[0].startsWith("https://")) raws[0].removePrefix("https://").substringBefore('/') else raws[0]).let { if (it.count { c -> c == ':' } == 1) it.substringBefore(':') else it }
            if (!Core.isIp(h.trim('[', ']'))) pb.environment()["REX_HOSTS"] = h + "=" + res[0].substringBeforeLast(':').trim('[', ']') }
        val p = Procs.add(pb.start())
        proc = p
        if (dead) { Procs.stop(p); throw Exception("stopped") }
        Thread { try { p.inputStream.bufferedReader().forEachLine { l -> val s = Core.plain(l).trim(); if (s.isNotEmpty() && !noise(s)) say(nm + tag + ": " + s.take(160)) } } catch (e: Exception) { } }.start()
        val t0 = System.currentTimeMillis()
        while (!UdpCustom.open(local)) {
            if (!p.isAlive) { end(); throw Exception(nm + " stopped") }
            if (System.currentTimeMillis() - t0 > 10000) { end(); throw Exception(nm + " did not start") }
            Thread.sleep(200)
        }
        if (!ssh) {   // V2Ray + DNS: Xray connects VLESS to this port itself
            port = local
            running = true
            say("$nm$tag tunnel ready")
            return
        }
        startSsh(local)
    }

    private fun startSsh(local: Int) {
        if (dead) throw Exception("stopped")
        val user = n.id.substringBefore(':'); val pw = n.id.substringAfter(':', "")
        if (user.isEmpty() || pw.isEmpty()) { end(); throw Exception("SSH username:password is missing") }
        val jsch = JSch()
        jsch.hostKeyRepository = PinningHostKeyRepository(c, n.ns + ":" + user, n.hostKey, quiet)
        val ses = jsch.getSession(user, "127.0.0.1", local)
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
            throw Exception(AuthFail.clearOrNull("SSH over " + nm, e.message) ?: ("SSH login over " + nm + ": " + (e.message ?: "failed"))) }
        if (dead) { ses.disconnect(); throw Exception("stopped") }
        say("SSH login OK$tag · $user (" + nm + ")")
        val ss = SshSocks({ session }, wantPort = wantPort)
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
    }

}
