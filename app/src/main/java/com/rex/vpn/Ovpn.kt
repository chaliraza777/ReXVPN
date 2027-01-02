package com.rex.vpn

import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileDescriptor

/**
 * OpenVPN: the real OpenVPN 2.6 client (libovpn.so, built for Android) runs the imported .ovpn file as it is.
 * Built the Android way: it does not open the VPN itself. Over its management socket it tells us the address,
 * routes and DNS, then asks for the VPN interface (OPENTUN) and we hand it the file descriptor.
 */
class Ovpn(
    private val c: Context,
    private val n: Node,
    private val openTun: (Spec) -> ParcelFileDescriptor?,
    private val protect: (Int) -> Boolean,
    private val onState: (String) -> Unit,
) {
    /** What OpenVPN wants on the VPN interface. */
    class Spec {
        var ip = ""; var prefix = 32; var mtu = 1500; var ip6 = ""; var prefix6 = 128; var domain = ""
        val routes = mutableListOf<Pair<String, Int>>()
        val routes6 = mutableListOf<Pair<String, Int>>()
        /** IPv4 addresses that the file itself keeps out of the VPN ("route … net_gateway"). */
        val beside = mutableListOf<Pair<String, Int>>()
        val dns = mutableListOf<String>()
        fun sig() = listOf(ip, prefix, mtu, ip6, prefix6, domain, routes, routes6, dns, beside).toString()
    }

    @Volatile var rx = 0L; private set
    @Volatile var tx = 0L; private set
    @Volatile var connected = false; private set
    @Volatile var failed: String? = null; private set
    @Volatile private var dead = false
    private var proc: Process? = null
    /** SSL / WebSocket around the connection, when the config has it. */
    @Volatile private var way: OvpnWay? = null
    private var sock: LocalSocket? = null
    private var cur = Spec()
    private var lastSig = ""
    private var haveTun = false
    private val out = Any()
    private var creds: Pair<String, String>? = null
    private var beside = setOf<Pair<String, Int>>()
    /** Wrong login seen: never send the same password again or release the hold (that looped forever). */
    @Volatile private var authBad = false

    private fun authFailed() {
        if (authBad) return
        authBad = true
        failed = AuthFail.message("OpenVPN")
        connected = false
        if (everConnected) onState("AUTHFAIL")   // while starting, start() itself throws with this reason
    }
    @Volatile private var everConnected = false

    /** Management protocol quoting: backslash and double quote escaped. */
    private fun q(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    val alive: Boolean get() = !dead && proc?.isAlive == true

    /** Start and wait until connected (or a clear failure). Throws with a short reason. */
    fun start(waitMs: Long = 45000) {
        val bin = File(c.applicationInfo.nativeLibraryDir, "libovpn.so")
        if (!bin.exists()) throw Exception("OpenVPN engine is missing in this build")
        val cfg = File(c.filesDir, "ovpn.conf")
        creds = Node.ovpnCreds(n.extra)
        // The login is answered over management (never a file directive): every auth-user-pass
        // line is replaced by one bare "auth-user-pass" when the file wants a login.
        val conf = clean(Node.ovpnForEngine(n.extra))
        beside = besideOf(conf)
        if (n.way.isNotEmpty()) {
            Core.log("OpenVPN " + Node.OVPN_WAYS[n.way] + " · " + (if (n.locked) "•••" else n.addr + ":" + n.port))
            if (Node.ovpnOwnProxy(n.extra)) Core.log("OpenVPN: the proxy in this file is not used, SSL / WebSocket goes to the server directly")
            val w = OvpnWay(c, n); way = w; w.start()
            if (dead) { w.stop(); throw Exception("stopped") }
            val lf = File(c.filesDir, "ovpn-local.txt"); lf.writeText(LocalLogin.user + "\n" + LocalLogin.pass + "\n")
            cfg.writeText(Node.ovpnThrough(conf, w.port, lf.absolutePath))
        } else cfg.writeText(conf)
        // small packets go out at once (games, calls, chats): without this TCP holds them back until the last one is confirmed
        val now = if (overTcp(conf)) listOf("--socket-flags", "TCP_NODELAY") else listOf()
        val ms = File(c.filesDir, "ovpn.sock"); ms.delete()
        val p = Procs.add(ProcessBuilder(bin.absolutePath, "--config", cfg.absolutePath, "--management", ms.absolutePath, "unix",
            "--management-hold", "--management-query-passwords", "--ifconfig-nowarn", "--verb", "3", *now.toTypedArray())
            .directory(c.filesDir).redirectErrorStream(true).start())
        proc = p
        if (dead) { Procs.stop(p); throw Exception("stopped") }
        Thread { try { p.inputStream.bufferedReader().forEachLine { logLine(it) } } catch (e: Exception) { } }.start()
        val t0 = System.currentTimeMillis()
        while (!ms.exists()) {
            if (!p.isAlive || dead) { stop(); throw Exception(failed ?: "OpenVPN stopped (see the log)") }
            if (System.currentTimeMillis() - t0 > 8000) { stop(); throw Exception("OpenVPN did not start") }
            Thread.sleep(100)
        }
        val s = LocalSocket()
        s.connect(LocalSocketAddress(ms.absolutePath, LocalSocketAddress.Namespace.FILESYSTEM))
        sock = s
        Thread { reader(s) }.start()
        send("bytecount 1\nstate on\nhold release\n")
        while (!connected) {
            failed?.let { stop(); throw Exception(it) }
            if (!p.isAlive || dead) { stop(); throw Exception(failed ?: "OpenVPN stopped (see the log)") }
            way?.let { if (it.fails >= 4) { stop(); throw Exception("OpenVPN " + Node.OVPN_WAYS[n.way] + ": " + it.why.take(160)) } }
            if (System.currentTimeMillis() - t0 > waitMs) { stop(); throw Exception("OpenVPN did not connect (server not reachable?)") }
            Thread.sleep(150)
        }
    }

    /** Wi-Fi ↔ mobile data. TCP: the old connection died with the old network, so restart it now (about 1 s; the VPN
     *  interface is kept). UDP: OpenVPN moves the same session to the new network. */
    fun networkChange() { try { send(if (n.net == "tcp") "signal SIGUSR1\n" else "network-change\n") } catch (e: Exception) { } }

    fun stop() {
        dead = true
        connected = false
        try { send("signal SIGTERM\n") } catch (e: Exception) { }
        way?.stop()
        val p = proc; proc = null
        Procs.stop(p, 2000)
        try { sock?.close() } catch (e: Exception) { }
        sock = null
        // The config file can hold a private key: never leave it on disk after disconnect.
        try { File(c.filesDir, "ovpn.conf").delete() } catch (e: Exception) { }
        try { File(c.filesDir, "ovpn.sock").delete() } catch (e: Exception) { }
        try { File(c.filesDir, "ovpn-local.txt").delete() } catch (e: Exception) { }
    }

    private fun send(t: String, fd: FileDescriptor? = null) = synchronized(out) {
        val s = sock ?: return@synchronized
        if (fd != null) s.setFileDescriptorsForSend(arrayOf(fd))
        s.outputStream.write(t.toByteArray()); s.outputStream.flush()
        if (fd != null) s.setFileDescriptorsForSend(null)
    }

    private fun reader(s: LocalSocket) {
        val sb = StringBuilder()
        val buf = ByteArray(4096)
        var fds: Array<FileDescriptor>? = null
        try {
            val i = s.inputStream
            while (!dead) {
                val k = i.read(buf)
                if (k <= 0) break
                s.ancillaryFileDescriptors?.let { fds = it }
                sb.append(String(buf, 0, k, Charsets.UTF_8))
                while (true) {
                    val nl = sb.indexOf("\n"); if (nl < 0) break
                    val l = sb.substring(0, nl).trim(); sb.delete(0, nl + 1)
                    if (l.startsWith(">NEED-OK:")) { needOk(l, fds); if (l.contains("'PROTECTFD'")) fds = null }
                    else if (l.startsWith("PROTECTFD:")) { protectAll(fds); fds = null }   // answer to network-change
                    else line(l)
                }
            }
        } catch (e: Exception) { }
        if (!dead) { connected = false; onState("LOST") }
    }

    private fun needOk(l: String, fds: Array<FileDescriptor>?) {
        val m = Regex(">NEED-OK:Need '(\\w+)' confirmation MSG:(.*)").find(l) ?: return
        val k = m.groupValues[1]; val v = m.groupValues[2].trim()
        val f = v.split(' ').filter { it.isNotEmpty() }
        try {
            when (k) {
                "PROTECTFD" -> protectAll(fds)
                "IFCONFIG" -> {   // ip netmask-or-peer mtu topology
                    cur.ip = f[0]
                    cur.mtu = f.getOrNull(2)?.toIntOrNull() ?: 1500
                    cur.prefix = if (f.getOrNull(3) == "subnet") prefix(f[1]) else 32
                }
                "IFCONFIG6" -> { cur.ip6 = v.substringBefore('/'); cur.prefix6 = v.substringAfter('/', "128").substringBefore(' ').toIntOrNull() ?: 128 }
                "ROUTE" -> if (!f[0].startsWith("127.")) { val p = prefix(f[1]); val r = network(f[0], p) to p
                    // OpenVPN on Android writes the phone's own gateway as 127.100.103.119
                    if (r in beside && f.getOrNull(2)?.startsWith("127.") == true) cur.beside.add(r) else cur.routes.add(r) }
                "ROUTE6" -> { val a = f[0]; cur.routes6.add(a.substringBefore('/') to (a.substringAfter('/', "128").toIntOrNull() ?: 128)) }
                "DNSSERVER", "DNS6SERVER" -> cur.dns.add(f[0])
                "DNSDOMAIN" -> cur.domain = f[0]
                "PERSIST_TUN_ACTION" -> {
                    val keep = haveTun && cur.sig() == lastSig
                    send("needok 'PERSIST_TUN_ACTION' " + (if (keep) "NOACTION" else "OPEN_BEFORE_CLOSE") + "\n")
                    if (keep) cur = Spec()
                    return
                }
                "OPENTUN" -> {
                    val pfd = openTun(cur)
                    if (pfd == null) { send("needok 'OPENTUN' cancel\n"); failed = "Android did not give a VPN interface"; return }
                    send("needok 'OPENTUN' ok\n", pfd.fileDescriptor)
                    lastSig = cur.sig(); haveTun = true; cur = Spec()
                    return
                }
            }
        } catch (e: Exception) { Core.log("OpenVPN: " + k + ": " + (e.message ?: "error")) }
        send("needok '$k' ok\n")
    }

    /** Keep OpenVPN's own socket out of the VPN, then close our copy of it. */
    private fun protectAll(fds: Array<FileDescriptor>?) {
        fds?.forEach { fd ->
            try { ParcelFileDescriptor.dup(fd).use { protect(it.fd) } } catch (e: Exception) { }
            try { android.system.Os.close(fd) } catch (e: Exception) { }
        }
    }

    private fun line(l: String) {
        when {
            l.startsWith(">HOLD:") -> if (!authBad) send("hold release\n")   // also after every restart (not after a wrong login)
            l.startsWith(">BYTECOUNT:") -> { val p = l.substringAfter(':').split(','); rx = p.getOrNull(0)?.toLongOrNull() ?: rx; tx = p.getOrNull(1)?.toLongOrNull() ?: tx }
            l.startsWith(">STATE:") -> {
                val sf = l.substringAfter(':').split(',')
                val st = sf.getOrNull(1) ?: return
                step(st, sf.getOrNull(2) ?: "", sf.getOrNull(3) ?: "")?.let { if (it != lastStep) { lastStep = it; Core.log(it) } }
                when (st) {
                    "CONNECTED" -> { connected = true; everConnected = true; onState("CONNECTED") }
                    "RECONNECTING" -> { connected = false; onState("RECONNECTING") }
                }
            }
            l.startsWith(">PASSWORD:Verification Failed") -> authFailed()
            l.startsWith(">PASSWORD:Need 'Auth'") -> {
                val cr = creds
                if (authBad) { }
                else if (cr == null) failed = "This .ovpn file needs a username and password: hold the config → Edit, write them and save"
                else { send("username \"Auth\" " + q(cr.first) + "\n"); send("password \"Auth\" " + q(cr.second) + "\n") }
            }
            l.startsWith(">PASSWORD:Need") -> failed = "This .ovpn file needs a key passphrase (not supported)"
            l.startsWith(">FATAL:") -> failed = "OpenVPN: " + l.substringAfter(':').take(150)
        }
    }

    private var lastStep = ""

    /** OpenVPN's own output: keep what helps (errors, connected), hide the noise. */
    private fun logLine(l0: String) {
        val l = l0.replace(Regex("^\\S+ \\S+ "), "").trim()   // drop the date
        if (l.isEmpty()) return
        if (l.contains("AUTH_FAILED")) { Core.log(AuthFail.message("OpenVPN")); authFailed() }
        else if (keepLine(l)) Core.log("OpenVPN: " + l.take(170))
        if (l.contains("Options error")) failed = "OpenVPN: " + l.substringAfter("Options error:").trim().take(150)
    }

    companion object {
        /** Does this server take all IPv4 traffic (no split tunnel)? Pure, tested. */
        internal fun allTraffic(s: Spec): Boolean = s.routes.isEmpty() || s.routes.any { it.second == 0 } ||
            (s.routes.contains("0.0.0.0" to 1) && s.routes.contains("128.0.0.0" to 1))

        /** "route 192.168.5.0 255.255.255.0 net_gateway" lines of a file: these addresses go beside the VPN. Only the file may say so; a server
         *  that sends such a route can not pull anything out of the VPN. "Everything" is not taken. Pure, tested. */
        internal fun besideOf(conf: String): Set<Pair<String, Int>> = conf.lines().map { it.trim().split(Regex("\\s+")) }
            .filter { it.size >= 4 && it[0] == "route" && it[3] == "net_gateway" && IP4.matches(it[1]) && (it[2] == "default" || IP4.matches(it[2])) }
            .map { val p = if (it[2] == "default") 32 else prefix(it[2]); network(it[1], p) to p }.filter { it.second > 0 }.toSet()
        private val IP4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")

        /** [routes] without [out]: Android takes only what goes into the VPN, so a route around a hole becomes several smaller ones. Pure, tested. */
        internal fun without(routes: List<Pair<String, Int>>, out: List<Pair<String, Int>>): List<Pair<String, Int>> {
            fun num(a: String) = a.split('.').fold(0L) { x, y -> x * 256 + y.toLong() }
            fun text(x: Long) = listOf(24, 16, 8, 0).joinToString(".") { (x shr it and 255).toString() }
            fun inside(x: Long, a: Long, p: Int) = p == 0 || x shr (32 - p) == a shr (32 - p)
            var l = routes.map { num(it.first) to it.second }
            for ((a0, p) in out) { val a = num(a0)
                l = l.flatMap { (b, q) -> if (q >= p && inside(b, a, p)) listOf() else if (q < p && inside(a, b, q))
                    ((q + 1)..p).map { bit -> val m = 1L shl (32 - bit); ((a xor m) shr (32 - bit) shl (32 - bit)) to bit } else listOf(b to q) } }
            return l.map { text(it.first) to it.second }
        }

        /** The same for a file's own list. Some files name thousands of networks (a whole country): Android can not take that many routes. null = too much, all stays in the VPN. */
        internal fun around(routes: List<Pair<String, Int>>, out: List<Pair<String, Int>>): List<Pair<String, Int>>? =
            if (out.isEmpty()) routes else if (out.size > 300) null else without(routes, out).takeIf { it.size in 1..2000 }
        /** Does a file keep a real part of the internet out of the VPN (one /8 or more, not counting private networks)? */
        internal fun muchBeside(s: Spec) = s.beside.any { it.second < 8 } || s.beside.filter { !Core.inside(it.first) }.sumOf { 1L shl (32 - it.second) } >= 1L shl 24

        /** A connection step from OpenVPN's state news as one clear log line, null = nothing to say. Pure, tested. */
        internal fun step(state: String, detail: String, ip: String): String? = when (state) {
            "RESOLVE" -> "OpenVPN: looking up the server address"
            "TCP_CONNECT" -> "OpenVPN: connecting to the server (TCP)"
            "WAIT" -> "OpenVPN: waiting for the server's answer"
            "AUTH" -> "OpenVPN: logging in"
            "GET_CONFIG" -> "OpenVPN: login OK, getting the settings from the server"
            "ASSIGN_IP" -> "OpenVPN: address in the VPN " + ip.ifEmpty { "received" }
            "CONNECTED" -> "OpenVPN: tunnel ready" + if (ip.isNotEmpty()) " · $ip" else ""
            "RECONNECTING" -> "OpenVPN: reconnecting" + if (detail.isNotEmpty()) " ($detail)" else ""
            else -> null
        }

        private val KEEP = listOf("ERROR", "error", "failed", "Failed", "refused", "timeout", "Timeout", "TLS Error", "AUTH_FAILED",
            "Peer Connection Initiated", "Restart", "Connection reset", "Data Channel:", "Control Channel: TLS", "TCP connection established",
            "Exiting", "Options error", "Cannot", "WARNING: 'cipher'", "HTTP proxy returned", "Server poll timeout", "Inactivity timeout")
        /** Never logged: pushed settings can carry a session token, and the rest is noise. */
        private val DROP = listOf("PUSH:", "auth-token", "MANAGEMENT:", "peer-id")
        internal fun keepLine(l: String): Boolean = DROP.none { l.contains(it) } && KEEP.any { l.contains(it) }

        /**
         * Allowlist, not denylist: only directives a client profile legitimately needs survive.
         * Anything that runs programs, reads/writes files, changes identity, or points at external
         * credential files (ca/cert/key/auth-user-pass <file>/...) is dropped; inline <ca>/<cert>/<key>
         * and <auth-user-pass> blocks are kept (the config file is deleted on disconnect, like the key in it).
         * A bare auth-user-pass still prompts over management, which we refuse with a clear error.
         * <connection> blocks are kept with their inner directives filtered by the same allowlist.
         */
        private val ALLOW = setOf(
            "client", "tls-client", "pull", "dev", "dev-type", "proto", "remote", "remote-random", "resolv-retry",
            "nobind", "bind", "local", "lport", "rport", "float", "multihome", "persist-key", "persist-tun",
            "keepalive", "ping", "ping-restart", "ping-timer-rem", "explicit-exit-notify", "cipher", "data-ciphers",
            "data-ciphers-fallback", "auth", "compress", "comp-lzo", "allow-compression", "tun-mtu", "link-mtu",
            "mssfix", "fragment", "mtu-disc", "rcvbuf", "sndbuf", "txqueuelen", "route", "route-gateway",
            "route-metric", "redirect-gateway", "redirect-private", "dhcp-option", "block-outside-dns", "topology",
            "ifconfig", "ifconfig-ipv6", "route-ipv6", "tun-ipv6", "http-proxy", "http-proxy-option", "socks-proxy",
            "remote-cert-tls", "verify-x509-name", "tls-version-min", "tls-version-max", "tls-cipher",
            "tls-ciphersuites", "reneg-sec", "hand-window", "tran-window", "connect-retry", "connect-retry-max",
            "connect-timeout", "server-poll-timeout", "auth-nocache", "auth-retry", "key-direction", "verb", "mute",
            "fast-io", "mark", "allow-pull-fqdn", "ecdh-curve", "groups", "peer-fingerprint", "tls-cert-profile",
            "compat-mode", "data-channel-offload", "inactive", "ping-exit", "single-session",
            "push-peer-info", "socket-flags", "stale-routes-check", "route-delay",
            "remote-cert-ku", "remote-cert-eku", "tls-groups", "route-nopull", "pull-filter", "block-ipv6",
            "replay-window", "mute-replay-warnings", "tls-timeout", "ignore-unknown-option", "disable-dco",
            "allow-recursive-routing", "register-dns", "http-proxy-retry", "http-proxy-timeout",
        )
        private val INLINE_OK = setOf("ca", "cert", "key", "tls-auth", "tls-crypt", "tls-crypt-v2", "extra-certs", "dh", "auth-user-pass")

        /** Does this file connect over TCP (and does not set the socket itself)? Pure, unit-tested. */
        internal fun overTcp(conf: String): Boolean {
            val l = conf.lines().map { it.trim().lowercase() }
            return l.none { it.startsWith("socket-flags") } && l.any { Regex("^(proto\\s+tcp|remote\\s+\\S+\\s+\\d+\\s+tcp)").containsMatchIn(it) }
        }

        fun clean(t: String): String {
            val out = StringBuilder()
            var block: String? = null   // inline block tag being copied, "" = block being dropped, "connection" = filtered inside
            var connDrop = false        // a nested block inside <connection> being dropped
            fun directive(raw: String, l: String) {
                // OpenVPN stops at a line of more than 255 characters, a comment too (the payload is kept in one)
                if ((l.startsWith("#") || l.startsWith(";")) && raw.length > 200) return
                if (l.isEmpty() || l.startsWith("#") || l.startsWith(";")) { out.append(raw).append('\n'); return }
                val parts = l.split(Regex("\\s+"))
                val k = parts.firstOrNull()?.trimStart('-')?.lowercase() ?: ""
                when {
                    // auth-user-pass with no file just prompts (management refuses: unsupported, clear error);
                    // with a file argument it would read credentials from disk, so that form is dropped.
                    k == "auth-user-pass" -> if (parts.size == 1) out.append(raw).append('\n')
                    // http-proxy host port [authfile|auto|auto-nct] [method] / socks-proxy host port [authfile]:
                    // the auth file must never be read; keep the proxy, drop the file (and anything after it).
                    k == "http-proxy" -> out.append(
                        if (parts.size > 3 && parts[3].lowercase() !in setOf("auto", "auto-nct")) parts.take(3).joinToString(" ") else raw.trim()).append('\n')
                    k == "socks-proxy" -> out.append(if (parts.size > 3) parts.take(3).joinToString(" ") else raw.trim()).append('\n')
                    // dev takes a device name, never a path.
                    k == "dev" -> if (parts.getOrNull(1)?.lowercase()?.matches(Regex("(tun|tap)\\d*|null")) == true) out.append(raw).append('\n')
                    k in ALLOW -> out.append(raw).append('\n')
                    // everything else (up/down/plugin/management/ca <file>/providers/...) is dropped
                }
            }
            for (raw in t.trimStart('\uFEFF').replace("\r", "").lines()) {
                val l = raw.trim()
                if (block == "connection") {
                    when {
                        l.startsWith("</connection", true) -> { out.append(raw).append('\n'); block = null }
                        connDrop -> if (l.startsWith("</")) connDrop = false
                        l.startsWith("<") && !l.startsWith("</") -> connDrop = true   // no nested inline blocks inside a connection
                        else -> directive(raw, l)
                    }
                    continue
                }
                if (block != null) {
                    if (block!!.isNotEmpty()) out.append(raw).append('\n')
                    // a kept block ends only at its own closing tag; a dropped one at any closing tag
                    if (l.startsWith("</") && (block!!.isEmpty() || l.substring(2).substringBefore('>').trim().lowercase() == block)) block = null
                    continue
                }
                if (l.startsWith("<") && !l.startsWith("</") && l.contains('>')) {
                    val tag = l.substring(1).substringBefore('>').trim().lowercase()
                    if (tag.matches(Regex("[a-z0-9-]+"))) {
                        block = when { tag == "connection" -> "connection"; tag in INLINE_OK -> tag; else -> "" }
                        if (block!!.isNotEmpty()) out.append(raw).append('\n')
                        continue
                    }
                }
                directive(raw, l)
            }
            return out.toString()
        }

        fun prefix(mask: String): Int = try {
            java.net.InetAddress.getByName(mask).address.sumOf { Integer.bitCount(it.toInt() and 255) }
        } catch (e: Exception) { 32 }

        fun network(ip: String, p: Int): String = try {
            val b = java.net.InetAddress.getByName(ip).address
            for (i in b.indices) { val bits = (p - i * 8).coerceIn(0, 8); b[i] = (b[i].toInt() and (0xFF shl (8 - bits))).toByte() }
            java.net.InetAddress.getByAddress(b).hostAddress ?: ip
        } catch (e: Exception) { ip }
    }
}
