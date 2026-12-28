package com.rex.vpn

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.cert.X509Certificate
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/** One line of a network test: what was tested, how it went, and what to do about it ([help], only when something is wrong). */
class Finding(val state: Int, val title: String, val detail: String, val ms: Int = -1, val help: String = "") {
    companion object { const val OK = 0; const val WARN = 1; const val BAD = 2; const val SKIP = 3 }
}

/** How a test leaves the phone: over Wi-Fi or mobile data, never through a VPN. */
open class Way {
    open fun look(host: String): List<InetAddress> = InetAddress.getAllByName(host).toList()
    open fun tcp(): Socket = Socket()
    open fun udp(): DatagramSocket = DatagramSocket()
}

/** The tests behind side bar → Network test. No Android in here, so all of it is unit-tested against small local servers. */
class NetTest(private val way: Way) {
    @Volatile var stop = false
    private fun ms(t0: Long) = ((System.nanoTime() - t0) / 1_000_000).toInt().coerceAtLeast(1)

    /** Name → addresses. Null address list = not found. */
    fun dns(host: String): Pair<Finding, InetAddress?> {
        val t0 = System.nanoTime()
        return try {
            val l = way.look(host); val a = l.firstOrNull { it !is Inet6Address } ?: l.first()
            if (isIp(host)) Finding(Finding.OK, "Address", "It is an IP address, no DNS needed") to a
            else if (a.isAnyLocalAddress || a.isLoopbackAddress) Finding(Finding.BAD, "DNS", "$host → ${a.hostAddress}", ms(t0),
                "The DNS server blocks this name: it answers with an empty address. Try another DNS server.") to null
            else Finding(Finding.OK, "DNS", host + " → " + l.take(3).joinToString(", ") { it.hostAddress ?: "" }, ms(t0)) to a
        } catch (e: Exception) {
            Finding(Finding.BAD, "DNS", "$host was not found", -1, "Check the spelling. If it is right, the name has no address, or your network's DNS does not answer. Compare with the DNS test.") to null
        }
    }

    fun port(at: InetAddress, port: Int, timeout: Int = 5000): Finding {
        val t0 = System.nanoTime()
        return try {
            way.tcp().use { it.connect(InetSocketAddress(at, port), timeout) }
            Finding(Finding.OK, "Port $port (TCP)", "Open", ms(t0))
        } catch (e: java.net.SocketTimeoutException) {
            Finding(Finding.BAD, "Port $port (TCP)", "No answer", -1, "A firewall drops it: open port $port on the server and at its hoster. If other networks reach it, your network blocks it. The server may also be off.")
        } catch (e: java.net.ConnectException) {
            if ("refused" in (e.message ?: "").lowercase()) Finding(Finding.BAD, "Port $port (TCP)", "Closed: the server says no", ms(t0), "The server is there, but nothing listens on port $port. Start the service, or check the port number.")
            else Finding(Finding.BAD, "Port $port (TCP)", "Not reachable", -1, "There is no way to this address from your network.")
        } catch (e: Exception) { Finding(Finding.BAD, "Port $port (TCP)", "Not reachable" + (e.message?.let { " (" + it.take(60) + ")" } ?: ""), -1, "There is no way to this address from your network.") }
    }

    /** UDP has no "connected": only an answer proves that it is open. Port 53 is asked for a name, any other port in QUIC (Hysteria2, HTTP/3). */
    fun udp(at: InetAddress, port: Int): Finding {
        val t = "Port $port (UDP)"
        val ask = if (port == 53) query("example.com", 1, 77) else quicHello()
        return try {
            way.udp().use { s ->
                s.connect(InetSocketAddress(at, port)); s.soTimeout = 1500
                val b = ByteArray(2048)
                repeat(3) {
                    val t0 = System.nanoTime(); s.send(DatagramPacket(ask, ask.size))
                    try { s.receive(DatagramPacket(b, b.size)); return Finding(Finding.OK, t, if (port == 53) "Open, it answers as a DNS server" else "Open, it answers", ms(t0)) }
                    catch (e: java.net.SocketTimeoutException) { }
                }
                Finding(Finding.WARN, t, "No answer: closed, blocked, or it stays silent", -1, "UDP services like WireGuard and UDP Custom never answer a stranger, so this is no proof. Test the config itself: ping it in the list.")
            }
        } catch (e: java.net.PortUnreachableException) { Finding(Finding.BAD, t, "Closed: the server says no", -1, "Nothing listens on UDP port $port of this server.") }
        catch (e: Exception) { Finding(Finding.BAD, t, "Not reachable", -1, "There is no way to this address from your network.") }
    }

    /** HTTP or HTTPS: does a web server answer, with what, and where does it send us? */
    fun http(host: String, at: InetAddress, port: Int, tls: Boolean, sni: String = ""): Finding {
        val t = (if (tls) "HTTPS" else "HTTP") + if (port == (if (tls) 443 else 80)) "" else " on port $port"
        val t0 = System.nanoTime()
        try {
            way.tcp().use { raw ->
                raw.connect(InetSocketAddress(at, port), 5000); raw.soTimeout = 6000
                val s = if (tls) handshake(raw, sni.ifEmpty { host }, port).first else raw
                val h = if (host.contains(':')) "[$host]" else host
                s.getOutputStream().let { it.write("GET / HTTP/1.1\r\nHost: $h${if (port == 80 || port == 443) "" else ":$port"}\r\nUser-Agent: Mozilla/5.0 (Android)\r\nAccept: */*\r\nConnection: close\r\n\r\n".toByteArray()); it.flush() }
                val r = s.getInputStream().buffered(); val head = StringBuilder()
                while (head.length < 16384 && !head.endsWith("\r\n\r\n") && !head.endsWith("\n\n")) { val b = r.read(); if (b < 0) break; head.append(b.toChar()) }
                val l = head.lines(); val m = Regex("""HTTP/[\d.]+ (\d{3}) ?(.*)""").find(l.first())
                    ?: return Finding(Finding.WARN, t, if (head.isEmpty()) "Connected, but it sends nothing" else "Something answers, but not a web server", ms(t0), "Normal for a port that only a VPN uses.")
                fun of(n: String) = l.firstOrNull { it.startsWith("$n:", true) }?.substringAfter(':')?.trim() ?: ""
                val code = m.groupValues[1].toInt()
                val info = listOf("$code " + m.groupValues[2].trim().take(40), of("Server").take(40), of("Location").take(80).let { if (it.isEmpty()) "" else "→ $it" }).map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" · ")
                return if (code >= 500) Finding(Finding.WARN, t, info, ms(t0), "The web server is there, but has a problem of its own (" + (if (code in 520..527) "Cloudflare can not reach the server behind it" else "error $code") + ").") else Finding(Finding.OK, t, info, ms(t0))
            }
        } catch (e: Exception) { return Finding(Finding.BAD, t, why(e), -1, if (tls) "No HTTPS here. See the SNI / TLS test for the reason." else "No web server on this port, or your network blocks it.") }
    }

    /** [sni] is sent, any certificate is taken: what is wrong with it is told, not refused. */
    private fun handshake(raw: Socket, sni: String, port: Int): Pair<SSLSocket, Array<X509Certificate>> {
        var chain = arrayOf<X509Certificate>()
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(null, arrayOf(object : X509TrustManager {
            override fun checkClientTrusted(c: Array<out X509Certificate>?, a: String?) {}
            override fun checkServerTrusted(c: Array<out X509Certificate>?, a: String?) { chain = c?.map { it }?.toTypedArray() ?: arrayOf() }
            override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
        }), null)
        val s = ctx.socketFactory.createSocket(raw, sni, port, true) as SSLSocket
        if (!isIp(sni)) try { s.sslParameters = s.sslParameters.also { it.serverNames = listOf(SNIHostName(sni)) } } catch (e: IllegalArgumentException) { }
        s.startHandshake()
        return s to chain
    }

    /** The TLS handshake with this SNI, and the certificate that comes. [trust] = the phone's own check (null = fine, else the reason). */
    fun tls(at: InetAddress, port: Int, sni: String, trust: (Array<X509Certificate>, String) -> String?, now: Long = System.currentTimeMillis()): List<Finding> {
        val t = "TLS · SNI $sni"
        val t0: Long
        val s: SSLSocket; val chain: Array<X509Certificate>
        val raw = way.tcp()
        try {
            raw.connect(InetSocketAddress(at, port), 5000); raw.soTimeout = 7000
            t0 = System.nanoTime()
            val r = handshake(raw, sni, port); s = r.first; chain = r.second
        } catch (e: Exception) {
            try { raw.close() } catch (x: Exception) { }
            val m = (e.message ?: "").lowercase()
            return listOf(when {
                e is java.net.SocketTimeoutException -> Finding(Finding.BAD, t, "The handshake gets no answer", -1, "The port is open, but nobody answers in TLS. It may be a plain port, or something on the way drops this SNI. Try another SNI to compare.")
                "reset" in m || "closed" in m || "eof" in m || "abort" in m -> Finding(Finding.BAD, t, "The connection was cut during the handshake", -1, "Either the server does not know this SNI, or the network cuts it. Try another SNI: if that works on the same server, it is the SNI.")
                "alert" in m || "handshake" in m -> Finding(Finding.BAD, t, "The server refuses the handshake", -1, "The server does not accept this SNI or has no TLS version in common. Check the SNI in the server's settings.")
                "refused" in m || "econn" in m -> Finding(Finding.BAD, t, "Port $port is closed", -1, "Nothing listens on port $port.")
                else -> Finding(Finding.BAD, t, "No TLS on this port", -1, "The port answers, but not in TLS: it may be a plain port (HTTP, SSH, WS without TLS).")
            })
        }
        val took = ms(t0)
        try {
            val out = mutableListOf(Finding(Finding.OK, t, s.session.protocol + " · " + s.session.cipherSuite, took))
            val c = chain.firstOrNull() ?: return out
            val f = java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.ENGLISH)
            fun cn(x: String) = Regex("""(?:^|,)\s*CN=([^,]+)""").find(x)?.groupValues?.get(1)?.trim() ?: x.take(60)
            val who = cn(c.subjectX500Principal.name) + " · from " + cn(c.issuerX500Principal.name) + " · until " + f.format(c.notAfter)
            val bad = if (now > c.notAfter.time) "It ended on " + f.format(c.notAfter) else if (now < c.notBefore.time) "It starts on " + f.format(c.notBefore) + ". Is the phone's date right?" else trust(chain, sni)
            out.add(if (bad == null) Finding(Finding.OK, "Certificate", who) else Finding(Finding.WARN, "Certificate", "$who\n$bad", -1,
                if (now > c.notAfter.time) "Renew the certificate on the server." else "Fine for your own server: turn on Skip TLS verification in the config. For any other site, do not trust it."))
            return out
        } finally { try { s.close() } catch (e: Exception) { } }
    }

    /** One question to one DNS server. Null = no answer. */
    fun ask(server: InetAddress, q: ByteArray, timeout: Int, port: Int = 53): ByteArray? = try {
        way.udp().use { s ->
            s.connect(InetSocketAddress(server, port)); s.soTimeout = timeout
            s.send(DatagramPacket(q, q.size)); val b = ByteArray(4096)
            val end = System.nanoTime() + timeout * 1_000_000L
            while (System.nanoTime() < end) { val p = DatagramPacket(b, b.size); s.receive(p); if (p.length >= 12 && b[0] == q[0] && b[1] == q[1]) return b.copyOf(p.length) }
            null
        }
    } catch (e: Exception) { null }

    /** How fast [server] looks up [name]: the middle one of three, -1 = no answer. And the first address. */
    fun dnsSpeed(server: String, name: String): Pair<Int, String> {
        val at = try { InetAddress.getByName(server) } catch (e: Exception) { return -1 to "" }
        val all = mutableListOf<Int>(); var got = ""
        for (i in 1..3) {
            if (stop) break
            val t0 = System.nanoTime(); val r = ask(at, query(name, 1, 100 + i), 2000)
            if (r == null) { if (i == 2 && all.isEmpty()) break; continue }
            all.add(ms(t0)); if (got.isEmpty()) got = address(r).ifEmpty { if (r[3].toInt() and 15 == 3) "no such name" else "" }
        }
        return (if (all.isEmpty()) -1 else all.sorted()[all.size / 2]) to got
    }

    /**
     * Does a DNSTT tunnel for [domain] get through [resolver]? Asks exactly as the tunnel does: a TXT question with a client
     * number and padding in the name. A DNSTT server answers it with an empty TXT record; anything else on the way does not.
     */
    fun dnstt(resolver: String, domain: String): Finding {
        val host = resolver.removeSuffix(":53").let { if (it.count { c -> c == ':' } == 1) it.substringBefore(':') else it.trim('[', ']') }
        val port = if (resolver.count { it == ':' } == 1) resolver.substringAfter(':').toIntOrNull() ?: 53 else 53
        val at = try { way.look(host).first() } catch (e: Exception) { return Finding(Finding.BAD, resolver, "Not found") }
        val t0 = System.nanoTime()
        val r = ask(at, dnsttQuestion(domain, 8), 4000, port) ?: ask(at, dnsttQuestion(domain, 8), 4000, port)
            ?: return Finding(Finding.BAD, resolver, "No answer", -1, "Your network blocks this resolver, or it does not wait for your server. Try the DNS of your own network.")
        val took = ms(t0)
        val code = r[3].toInt() and 15; val txt = ToolsNet.parseDnsTxt(r).isNotEmpty() || answers(r) > 0
        if (code != 0 || !txt) return when (code) {
            2 -> Finding(Finding.BAD, resolver, "It can not reach your tunnel server", took, "Check the NS record of $domain, that the DNSTT server runs, and that UDP port 53 is open on it.")
            3 -> Finding(Finding.BAD, resolver, "The name does not exist", took, "$domain has no NS record, or something on the way answers instead of your server.")
            1 -> Finding(Finding.BAD, resolver, "It does not pass on large DNS answers", took, "DNSTT needs EDNS. Choose another resolver.")
            5 -> Finding(Finding.BAD, resolver, "It refuses to answer", took, "Choose another resolver.")
            else -> Finding(Finding.BAD, resolver, "An empty answer", took, "The answer does not come from a DNSTT server. Check the domain and its NS record.")
        }
        val long = ask(at, dnsttQuestion(domain, 100), 4000, port)
        return if (long != null && long[3].toInt() and 15 == 0) Finding(Finding.OK, resolver, "Works, long names too", took)
        else Finding(Finding.WARN, resolver, "Works, but not with long names", took, "Set a shorter query length in the config (60 or 101).")
    }

    /** IPv6, and UDP as games and QUIC use it. */
    fun more(): List<Finding> {
        val out = mutableListOf<Finding>()
        val six = port(InetAddress.getByName("2606:4700:4700::1111"), 443, 3000)
        out.add(if (six.state == Finding.OK) Finding(Finding.OK, "IPv6", "Your network has it", six.ms) else Finding(Finding.WARN, "IPv6", "Your network does not have it", -1, "Normal on many networks. Only a server with nothing but IPv6 is out of reach."))
        val u = udp(InetAddress.getByName("1.1.1.1"), 53)
        out.add(if (u.state == Finding.OK) Finding(Finding.OK, "UDP", "Open", u.ms) else Finding(Finding.BAD, "UDP", "Blocked", -1, "WireGuard, Hysteria2 and UDP Custom will not work here. Use SSH, VLESS or Trojan over TCP."))
        val q = udp(InetAddress.getByName("1.1.1.1"), 443)
        out.add(if (q.state == Finding.OK) Finding(Finding.OK, "QUIC (UDP 443)", "Open", q.ms) else Finding(Finding.WARN, "QUIC (UDP 443)", "Blocked", -1, "Hysteria2 on port 443 may not work here: use another port, or a config over TCP."))
        return out
    }

    companion object {
        fun isIp(s: String) = s.trim('[', ']').let { it.contains(':') || Regex("""\d{1,3}(\.\d{1,3}){3}""").matches(it) }

        /** What stands in a box → host and port: links, "host:port", "user@host". Null = no host in it. */
        fun split(t: String): Pair<String, Int?>? {
            var s = t.trim(); val scheme = s.substringBefore("://", "").lowercase()
            s = s.substringAfter("://").substringBefore('/').substringBefore('?').substringAfterLast('@')
            var port = when (scheme) { "https" -> 443; "http" -> 80; else -> null }
            if (s.startsWith("[")) { port = s.substringAfter("]:", "").toIntOrNull() ?: port; s = s.substring(1).substringBefore(']') }
            else if (s.count { it == ':' } == 1) { port = s.substringAfter(':').toIntOrNull() ?: return null; s = s.substringBefore(':') }
            if (s.isEmpty() || s.any { it.isWhitespace() } || port != null && port !in 1..65535) return null
            return s to port
        }

        internal fun why(e: Exception): String { val m = (e.message ?: "").lowercase(); return when {
            e is java.net.SocketTimeoutException -> "No answer"; "refused" in m -> "Closed: the server says no"
            "reset" in m || "closed" in m || "eof" in m -> "The connection was cut"; "ssl" in m || "tls" in m -> "No TLS on this port"
            else -> "Not reachable" } }

        /** Is this certificate for that name (or address)? */
        fun fits(c: X509Certificate, host: String): Boolean {
            val h = host.trim('[', ']').lowercase()
            val l = try { c.subjectAlternativeNames?.mapNotNull { (it[1] as? String)?.lowercase()?.let { v -> (it[0] as Int) to v } } } catch (e: Exception) { null } ?: listOf()
            if (isIp(h)) return l.any { it.first == 7 && it.second == h }
            return l.any { (t, n) -> t == 2 && (n == h || n.startsWith("*.") && h.substringAfter('.', "") == n.substring(2) && h.contains('.')) }
        }

        /** A DNS question ([type] 1 = A, 16 = TXT); [edns] = the answer may have that many bytes (0 = not said). */
        fun query(name: String, type: Int, id: Int, edns: Int = 0): ByteArray {
            val o = ByteArrayOutputStream(); fun u(v: Int) { o.write(v shr 8 and 255); o.write(v and 255) }
            u(id); u(0x0100); u(1); u(0); u(0); u(if (edns > 0) 1 else 0)
            for (l in name.trim('.').split('.')) { val b = l.toByteArray(); if (b.isEmpty() || b.size > 63) throw IOException("bad name"); o.write(b.size); o.write(b) }
            o.write(0); u(type); u(1)
            if (edns > 0) { o.write(0); u(41); u(edns); u(0); u(0); u(0) }
            return o.toByteArray()
        }
        internal fun answers(r: ByteArray) = (r[6].toInt() and 255 shl 8) or (r[7].toInt() and 255)
        /** The first IPv4 address in a DNS answer, "" = none. */
        fun address(r: ByteArray): String = try {
            fun u(i: Int) = (r[i].toInt() and 255 shl 8) or (r[i + 1].toInt() and 255)
            var p = 12; fun skip() { while (true) { val l = r[p].toInt() and 255; if (l == 0) { p++; break }; if (l and 0xC0 != 0) { p += 2; break }; p += l + 1 } }
            repeat(u(4)) { skip(); p += 4 }
            var a = ""
            for (i in 0 until u(6)) { skip(); val ty = u(p); val n = u(p + 8); p += 10; if (ty == 1 && n == 4) { a = (0..3).joinToString(".") { (r[p + it].toInt() and 255).toString() }; break }; p += n }
            a
        } catch (e: IndexOutOfBoundsException) { "" }

        private const val B32 = "abcdefghijklmnopqrstuvwxyz234567"
        internal fun base32(b: ByteArray): String { val s = StringBuilder(); var v = 0; var n = 0
            for (x in b) { v = (v shl 8) or (x.toInt() and 255); n += 8; while (n >= 5) { s.append(B32[v shr (n - 5) and 31]); n -= 5 }; v = v and ((1 shl n) - 1) }
            if (n > 0) s.append(B32[v shl (5 - n) and 31]); return s.toString() }

        /** The question of a DNSTT client that has nothing to send: 8 bytes client number, then [pad] bytes of padding (blocks of a length byte 224 + n and n bytes). */
        internal fun dnsttQuestion(domain: String, pad: Int): ByteArray {
            val r = java.security.SecureRandom(); val o = ByteArrayOutputStream()
            o.write(ByteArray(8).also { r.nextBytes(it) }); var left = pad
            while (left > 0) { val n = minOf(left - 1, 31); o.write(224 + n); o.write(ByteArray(n).also { r.nextBytes(it) }); left -= n + 1 }
            return query(base32(o.toByteArray()).chunked(63).joinToString(".") + "." + domain.trim('.'), 16, r.nextInt(65536), 4096)
        }

        /** A QUIC first packet with a version that nobody has: every QUIC server must answer with the versions it knows. */
        internal fun quicHello(): ByteArray { val b = ByteArray(1200); val r = java.security.SecureRandom(); r.nextBytes(b)
            b[0] = 0xC0.toByte(); byteArrayOf(0x1a, 0x2a, 0x3a, 0x4a).copyInto(b, 1); b[5] = 8; b[14] = 8; return b }

        /** Output of Android's ping → times (null = lost), in order. */
        fun pings(text: String, sent: Int): List<Double?> {
            val got = Regex("""icmp_seq=(\d+).*?time=([\d.]+)""").findAll(text).associate { it.groupValues[1].toInt() to it.groupValues[2].toDouble() }
            val from = if (got.containsKey(0)) 0 else 1
            return (from until from + sent).map { got[it] }
        }

        class Stats(val avg: Int, val min: Int, val max: Int, val jitter: Int, val loss: Int, val sent: Int, val lost: Int)
        fun stats(l: List<Double?>): Stats { val g = l.filterNotNull(); val lost = l.size - g.size
            val j = g.zipWithNext { a, b -> Math.abs(a - b) }.let { if (it.isEmpty()) 0.0 else it.average() }
            fun i(d: Double) = Math.round(d).toInt()
            return Stats(if (g.isEmpty()) -1 else i(g.average()), g.minOrNull()?.let { i(it) } ?: -1, g.maxOrNull()?.let { i(it) } ?: -1, i(j), if (l.isEmpty()) 0 else Math.ceil(100.0 * lost / l.size).toInt(), l.size, lost) }

        /** What the numbers mean, for a person. */
        fun verdict(s: Stats): Finding = when {
            s.avg < 0 -> Finding(Finding.BAD, "Ping", "No answer", -1, "Many servers do not answer a ping and work anyway: look at the port test.")
            s.loss >= 10 -> Finding(Finding.BAD, "Ping", "Bad: ${s.lost} of ${s.sent} got lost", s.avg, "Calls, games and video will stop and jump. Come closer to the Wi-Fi, or try mobile data; if all networks show it, it is the server.")
            s.loss > 0 -> Finding(Finding.WARN, "Ping", "Good, with a small loss (${s.lost} of ${s.sent})", s.avg, "Web and video are fine, a game may stutter now and then.")
            s.avg > 250 -> Finding(Finding.WARN, "Ping", "Far away", s.avg, "Nothing gets lost, but every answer takes long. For games choose a closer server.")
            s.jitter > 40 -> Finding(Finding.WARN, "Ping", "It jumps (jitter ${s.jitter} ms)", s.avg, "Nothing gets lost, but the time goes up and down. Normal on 4G and 5G; games feel it.")
            else -> Finding(Finding.OK, "Ping", "Good, nothing got lost", s.avg)
        }

        /** Largest packet that gets through whole: [fits] tells it for one size. */
        fun mtu(fits: (Int) -> Boolean): Int { if (!fits(1200)) return -1
            var lo = 1200; var hi = 1500; if (fits(hi)) return hi
            while (hi - lo > 1) { val m = (lo + hi) / 2; if (fits(m)) lo = m else hi = m }
            return lo }

        fun report(head: List<String>, l: List<Finding>): String = (head + "" + l.map { listOf("[ok]", "[!]", "[x]", "[-]")[it.state] + " " + it.title + ": " + it.detail.replace("\n", " · ") + (if (it.ms > 0) " · ${it.ms} ms" else "") + (if (it.help.isEmpty()) "" else "\n     " + it.help) }).joinToString("\n")
    }
}
