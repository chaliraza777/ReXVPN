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

/** One line of a network test: what was tested, how it went, and what to do about it ([help], only when something is wrong). [more] = the details, line by line. */
class Finding(val state: Int, val title: String, val detail: String, val ms: Int = -1, val help: String = "", val more: String = "") {
    companion object { const val OK = 0; const val WARN = 1; const val BAD = 2; const val SKIP = 3 }
}

/** How a test leaves the phone: over Wi-Fi or mobile data ([TunnelWay] = through the VPN). */
open class Way {
    /** Through the running VPN: a connection "opens" at once there, only an answer proves anything. */
    open val tunnel get() = false
    open fun look(host: String): List<InetAddress> = InetAddress.getAllByName(host).toList()
    open fun tcp(): Socket = Socket()
    open fun udp(): DatagramSocket = DatagramSocket()
}

/** The tests behind side bar → Network test. No Android in here, so all of it is unit-tested against small local servers. */
class NetTest(private val way: Way) {
    @Volatile var stop = false
    val tunnel get() = way.tunnel
    private val open: MutableSet<Socket> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private fun sock() = way.tcp().also { open.add(it); if (stop) try { it.close() } catch (e: Exception) { } }
    /** End at once: what still waits for an answer is cut. */
    fun cancel() { stop = true; Thread { open.forEach { try { it.close() } catch (e: Exception) { } } }.apply { isDaemon = true }.start() }
    private fun ms(t0: Long) = ((System.nanoTime() - t0) / 1_000_000).toInt().coerceAtLeast(1)

    /** Name → addresses. Null address list = not found. */
    fun dns(host: String): Pair<Finding, InetAddress?> {
        val t0 = System.nanoTime()
        return try {
            val l = way.look(host); val a = l.firstOrNull { it !is Inet6Address } ?: l.first()
            if (isIp(host)) Finding(Finding.OK, "Address", "It is an IP address, no DNS needed") to a
            else if (a.isAnyLocalAddress || a.isLoopbackAddress) Finding(Finding.BAD, "DNS", "$host → ${a.hostAddress}", ms(t0),
                "The DNS server blocks this name: it answers with an empty address. Try another DNS server.") to null
            else Finding(Finding.OK, "DNS", host + " → " + l.take(3).joinToString(", ") { it.hostAddress ?: "" }, ms(t0),
                more = if (l.size > 1) l.joinToString("\n") { (if (it is Inet6Address) "IPv6  " else "IPv4  ") + it.hostAddress } else "") to a
        } catch (e: Exception) {
            Finding(Finding.BAD, "DNS", "$host was not found", -1, "Check the spelling. If it is right, the name has no address, or your network's DNS does not answer. Compare with the DNS test.") to null
        }
    }

    /** [hear] = wait this many ms for what the server says by itself (SSH does). */
    fun port(at: InetAddress, port: Int, timeout: Int = 5000, hear: Int = 0): Finding {
        if (way.tunnel) return portThrough(at, port, timeout)
        val t0 = System.nanoTime()
        return try {
            var took = 0
            val said = sock().use { c -> c.connect(InetSocketAddress(at, port), timeout); took = ms(t0); if (hear > 0) hear(c, hear) else "" }
            Finding(Finding.OK, "Port $port (TCP)", "Open" + (if (said.isEmpty()) "" else " · it says: $said"), took)
        } catch (e: java.net.SocketTimeoutException) {
            Finding(Finding.BAD, "Port $port (TCP)", "No answer", -1, "A firewall drops it: open port $port on the server and at its hoster. If other networks reach it, your network blocks it. The server may also be off.")
        } catch (e: java.net.ConnectException) {
            if ("refused" in (e.message ?: "").lowercase()) Finding(Finding.BAD, "Port $port (TCP)", "Closed: the server says no", ms(t0), "The server is there, but nothing listens on port $port. Start the service, or check the port number.")
            else Finding(Finding.BAD, "Port $port (TCP)", "Not reachable", -1, "There is no way to this address from your network.")
        } catch (e: Exception) { Finding(Finding.BAD, "Port $port (TCP)", "Not reachable" + (e.message?.let { " (" + it.take(60) + ")" } ?: ""), -1, "There is no way to this address from your network.") }
    }

    /** A port as the VPN server sees it. The way into the tunnel is always open, so somebody has to say something there. */
    private fun portThrough(at: InetAddress, port: Int, timeout: Int): Finding {
        val t = "Port $port (TCP)"; val t0 = System.nanoTime()
        val shut = Finding(Finding.BAD, t, "Closed, or not reachable from the VPN server", -1, "Nothing listens on port $port, or a firewall there says no. Compare with the same test on your own network.")
        try { sock().use { c ->
            c.connect(InetSocketAddress(at, port), timeout.coerceAtLeast(3000)); val b = ByteArray(120)
            c.soTimeout = 900
            val n = try { c.getInputStream().read(b) } catch (e: java.net.SocketTimeoutException) { 0 }
            if (n < 0) return shut
            if (n > 0) return Finding(Finding.OK, t, "Open" + (said(b, n).let { if (it.isEmpty()) "" else " · it says: $it" }), ms(t0))
            c.close()
            var end = 0; var took = 0
            for (k in knocks(port)) {   // a web server that only speaks TLS hangs up on a plain request, and the other way round
                if (stop) break
                sock().use { x -> x.connect(InetSocketAddress(at, port), timeout.coerceAtLeast(3000)); x.soTimeout = timeout.coerceAtLeast(3000)
                    val t1 = System.nanoTime(); x.getOutputStream().let { it.write(k); it.flush() }
                    end = try { x.getInputStream().read(b) } catch (e: java.net.SocketTimeoutException) { 0 } catch (e: java.io.IOException) { -1 }; took = ms(t1) }
                if (end > 0) break
            }
            return when (end) {
                // the VPN server tries a dead address for some seconds and then only closes: that is no proof of an open port
                -1 -> Finding(Finding.WARN, t, "Closed, or it ends the connection without a word", -1, "Through the VPN only an answer proves that a port is open. Test it on your own network too.")
                0 -> Finding(Finding.WARN, t, "No answer: a firewall, or a service that stays silent", -1, "Through the VPN only an answer proves that a port is open. Test it on your own network too.")
                else -> Finding(Finding.OK, t, "Open", took) }
        } } catch (e: Exception) { return if (stop) Finding(Finding.BAD, t, "Stopped") else shut }
    }

    /** The time to an answer from [port] in ms, null = none. Through the VPN the way back and forth is timed with a small request. */
    fun beat(at: InetAddress, port: Int, timeout: Int = 3000): Int? {
        if (!way.tunnel) return port(at, port, timeout).ms.takeIf { it > 0 }
        for (k in knocks(port)) {
            if (stop) return null
            try { sock().use { c -> c.connect(InetSocketAddress(at, port), timeout); c.soTimeout = timeout
                val t0 = System.nanoTime(); c.getOutputStream().let { it.write(k); it.flush() }; if (c.getInputStream().read() >= 0) return ms(t0) } }
            catch (e: java.net.SocketTimeoutException) { return null } catch (e: Exception) { }
        }
        return null
    }
    private fun said(b: ByteArray, n: Int) = String(b, 0, n, Charsets.ISO_8859_1).lines().first().filter { it in ' '..'~' }.trim().take(60).takeIf { it.length > 3 } ?: ""

    private fun hear(c: Socket, wait: Int): String = try {
        c.soTimeout = wait; val b = ByteArray(120); val n = c.getInputStream().read(b)
        if (n <= 0) "" else said(b, n)
    } catch (e: Exception) { "" }

    /** Several ports of one server, eight at a time. */
    fun ports(at: InetAddress, l: List<Int>): Finding {
        val got = java.util.concurrent.ConcurrentHashMap<Int, Finding>(); val next = java.util.concurrent.atomic.AtomicInteger()
        (1..8).map { Thread { while (!stop) { val p = l.getOrNull(next.getAndIncrement()) ?: break; got[p] = port(at, p, 3000, 1500) } }.apply { isDaemon = true; start() } }.forEach { it.join(60_000) }
        val open = l.filter { got[it]?.state == Finding.OK }
        val more = l.filter { got.containsKey(it) }.joinToString("\n") { p -> val x = got[p]!!; "$p  " + (NAMES[p]?.let { "($it)  " } ?: "") + (if (x.state == Finding.OK) "OPEN" + x.detail.removePrefix("Open").replaceFirst("it says: ", "") + " · ${x.ms} ms" else if (x.detail.startsWith("Closed")) "closed" else "no answer") }
        return if (open.isEmpty()) Finding(Finding.BAD, "Ports", "None of ${l.size} is open", -1, "\"closed\" = the server is there, but nothing listens. \"no answer\" = a firewall drops it, or the server is off.", more)
        else Finding(Finding.OK, "Ports", "${open.size} of ${l.size} open: " + open.joinToString(", "), -1, "", more)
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
                if (way.tunnel) return Finding(Finding.WARN, t, "No answer through the VPN", -1, "The port stays silent, or this config carries no UDP. For UDP over SSH the server needs badvpn-udpgw.")
                Finding(Finding.WARN, t, "No answer: closed, blocked, or it stays silent", -1, "UDP services like WireGuard and UDP Custom never answer a stranger, so this is no proof. Test the config itself: ping it in the list.")
            }
        } catch (e: java.net.PortUnreachableException) { Finding(Finding.BAD, t, "Closed: the server says no", -1, "Nothing listens on UDP port $port of this server.") }
        catch (e: Exception) { if (way.tunnel) Finding(Finding.BAD, t, "No UDP through this config", -1, "For UDP over SSH the server needs badvpn-udpgw.") else Finding(Finding.BAD, t, "Not reachable", -1, "There is no way to this address from your network.") }
    }

    /** HTTP or HTTPS: does a web server answer, with what, and where does it send us? */
    fun http(host: String, at: InetAddress, port: Int, tls: Boolean, sni: String = ""): Finding {
        val t = (if (tls) "HTTPS" else "HTTP") + if (port == (if (tls) 443 else 80)) "" else " on port $port"
        val t0 = System.nanoTime()
        try {
            sock().use { raw ->
                raw.connect(InetSocketAddress(at, port), 5000); raw.soTimeout = 6000
                val s = if (tls) handshake(raw, sni.ifEmpty { host }, port).first else raw
                val h = if (host.contains(':')) "[$host]" else host
                s.getOutputStream().let { it.write("GET / HTTP/1.1\r\nHost: $h${if (port == 80 || port == 443) "" else ":$port"}\r\nUser-Agent: $UA\r\nAccept: */*\r\nConnection: close\r\n\r\n".toByteArray()); it.flush() }
                val head = head(s.getInputStream().buffered())
                val l = head.lines(); val m = Regex("""HTTP/[\d.]+ (\d{3}) ?(.*)""").find(l.first())
                    ?: return Finding(Finding.WARN, t, if (head.isEmpty()) "Connected, but it sends nothing" else "Something answers, but not a web server", ms(t0), "Normal for a port that only a VPN uses.")
                fun of(n: String) = l.firstOrNull { it.startsWith("$n:", true) }?.substringAfter(':')?.trim() ?: ""
                val code = m.groupValues[1].toInt()
                val info = listOf("$code " + m.groupValues[2].trim().take(40), of("Server").take(40), of("Location").take(80).let { if (it.isEmpty()) "" else "→ $it" }).map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" · ")
                return if (code >= 500) Finding(Finding.WARN, t, info, ms(t0), "The web server is there, but has a problem of its own (" + (if (code in 520..527) "Cloudflare can not reach the server behind it" else "error $code") + ").") else Finding(Finding.OK, t, info, ms(t0), more = l.drop(1).filter { it.isNotBlank() }.joinToString("\n"))
            }
        } catch (e: Exception) { return Finding(Finding.BAD, t, why(e), -1, if (tls) "No HTTPS here. See the SNI / TLS test for the reason." else "No web server on this port, or your network blocks it.") }
    }

    private fun head(r: java.io.InputStream): String { val h = StringBuilder()
        while (h.length < 32768 && !h.endsWith("\r\n\r\n") && !h.endsWith("\n\n")) { val b = r.read(); if (b < 0) break; h.append(b.toChar()) }
        return h.toString() }

    /** One request exactly as written: [method], own [headers] (they replace ours), through [proxy] (login, host, port) or not. Everything that comes back is shown. */
    fun respond(url: String, method: String, headers: String, proxy: Triple<String, String, Int>?, trust: (Array<X509Certificate>, String) -> String? = { _, _ -> null }): List<Finding> {
        val (host, p0) = split(url) ?: return listOf(Finding(Finding.BAD, "Address", "This is not an address"))
        val tls = url.trim().startsWith("https://", true) || !url.contains("://") && p0 == 443
        val port = p0 ?: 80
        val path = url.trim().substringAfter("://").let { x -> val i = x.indexOfFirst { it == '/' || it == '?' }; if (i < 0) "/" else x.substring(i).substringBefore('#').let { if (it.startsWith("/")) it else "/$it" } }
        val named = if (host.contains(':')) "[$host]" else host; val plain = port == (if (tls) 443 else 80)
        val own = headers.lines().map { it.trim() }.filter { it.indexOf(':') > 0 }
        fun has(n: String) = own.any { it.substringBefore(':').trim().equals(n, true) }
        val login = proxy?.first.orEmpty().let { if (it.isEmpty()) "" else "Proxy-Authorization: Basic " + java.util.Base64.getEncoder().encodeToString((if (':' in it) it else "$it:").toByteArray()) }
        val req = (listOf("$method " + (if (method == "CONNECT") "$named:$port" else if (proxy != null && !tls) "http://$named${if (plain) "" else ":$port"}$path" else path) + " HTTP/1.1") +
            (if (has("Host")) listOf() else listOf("Host: $named" + if (plain) "" else ":$port")) + own +
            listOf("User-Agent: $UA", "Accept: */*", "Connection: close").filter { !has(it.substringBefore(':')) } +
            (if (method in setOf("POST", "PUT", "PATCH") && !has("Content-Length")) listOf("Content-Length: 0") else listOf()) + (if (login.isNotEmpty() && !tls) listOf(login) else listOf()))
        val sent = Finding(Finding.SKIP, "What was sent", "", more = req.joinToString("\n") { if (it == login) "Proxy-Authorization: •••" else it })
        val times = mutableListOf<String>(); var t = System.nanoTime(); val t0 = t
        fun lap(n: String) { times.add("$n ${ms(t)} ms"); t = System.nanoTime() }
        val to = proxy?.second ?: host; val toPort = proxy?.third ?: port
        val at = try { way.look(to).let { l -> l.firstOrNull { it !is Inet6Address } ?: l.first() } } catch (e: Exception) { return listOf(Finding(Finding.BAD, "DNS", "$to was not found", -1, "Check the spelling."), sent) }
        if (!isIp(to)) lap("DNS") else t = System.nanoTime()
        try {
            sock().use { raw ->
                raw.connect(InetSocketAddress(at, toPort), 6000); raw.soTimeout = 8000; Thread { try { Thread.sleep(25_000) } catch (e: InterruptedException) { }; try { raw.close() } catch (e: Exception) { } }.apply { isDaemon = true }.start(); lap(if (proxy != null) "proxy" else "connect")
                if (proxy != null && tls) {
                    raw.getOutputStream().let { it.write(("CONNECT $named:$port HTTP/1.1\r\nHost: $named:$port\r\n" + (if (login.isEmpty()) "" else login + "\r\n") + "\r\n").toByteArray()); it.flush() }
                    val h = head(raw.getInputStream())
                    if (Regex("""HTTP/\S+ 2\d\d""").find(h.lines().first()) == null) return listOf(Finding(Finding.BAD, "The proxy says no", h.lines().first().trim().ifEmpty { "nothing came back" }, ms(t0), if (" 407" in h.lines().first()) "It wants a username and password: write user:pass@host:port." else "It does not open the way to $named:$port.", h.trim()), sent)
                    lap("way through the proxy")
                }
                var fake: String? = null
                val s = if (tls) handshake(raw, host, port).let { (x, chain) -> lap("TLS"); if (chain.isNotEmpty()) fake = trust(chain, host); x } else raw
                val cert = fake?.let { Finding(Finding.WARN, "Certificate", it, -1, "Fine for your own server with its own certificate. For any other site somebody may stand in between: do not trust this answer.") }
                if (cert != null && own.any { SECRET.containsMatchIn(it) }) return listOf(Finding(Finding.BAD, "Nothing was sent", "The certificate is not trusted, and your headers hold a login", ms(t0), "$fake. Somebody could stand in between and read it. Take the login out of the headers to test anyway."), sent)
                s.getOutputStream().let { it.write((req.joinToString("\r\n") + "\r\n\r\n").toByteArray()); it.flush() }
                val r = s.getInputStream().buffered(); val h = head(r); lap("answer"); val total = ms(t0)
                val l = h.trim().lines()
                val from = Finding(Finding.SKIP, "Where and how long", (at.hostAddress ?: "") + ":$toPort" + (if (proxy != null) " (the proxy)" else "") + (if (s is SSLSocket) " · " + s.session.protocol else ""), total, more = times.joinToString("\n"))
                val m = Regex("""HTTP/[\d.]+ (\d{3}).*""").find(l.first())
                    ?: return listOf(Finding(Finding.WARN, if (h.isBlank()) "Connected, but nothing comes back" else "Something answers, but not a web server", l.first().filter { it in ' '..'~' }.take(80), total, "Normal for a port that only a VPN uses, or for a request that the server does not like."), from, sent)
                val code = m.groupValues[1].toInt()
                var size = 0; if (method != "HEAD" && code >= 200 && !(method == "CONNECT" && code < 300)) try { raw.soTimeout = 2500; val b = ByteArray(8192); while (size < 512 * 1024) { val n = r.read(b); if (n < 0) break; size += n } } catch (e: Exception) { }
                val all = l.drop(1).filter { it.isNotBlank() }
                return listOfNotNull(Finding(if (code == 407 || code >= 500) Finding.WARN else Finding.OK, l.first().trim(), says(code), total, if (code == 407) "Write the login of the proxy: user:pass@host:port." else if (code >= 500) "The server is there, but has a problem of its own." else ""),
                    cert, from, Finding(Finding.SKIP, "Headers (${all.size})", if (size > 0) "and $size bytes after them" else "", more = all.joinToString("\n")), sent)
            }
        } catch (e: Exception) { return listOf(Finding(Finding.BAD, "No answer", why(e) + if (times.isEmpty()) "" else " (after: " + times.joinToString(", ") + ")", -1, if (proxy != null) "The proxy or the way behind it does not work." else "Nothing answers on port $port, or your network cuts it."), sent) }
    }

    /** [sni] is sent, any certificate is taken: what is wrong with it is told, not refused. */
    private fun handshake(raw: Socket, sni: String, port: Int, only: String = "", alpn: Boolean = false): Pair<SSLSocket, Array<X509Certificate>> {
        var chain = arrayOf<X509Certificate>()
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(null, arrayOf(object : X509TrustManager {
            override fun checkClientTrusted(c: Array<out X509Certificate>?, a: String?) {}
            override fun checkServerTrusted(c: Array<out X509Certificate>?, a: String?) { chain = c?.map { it }?.toTypedArray() ?: arrayOf() }
            override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
        }), null)
        val s = ctx.socketFactory.createSocket(raw, sni, port, true) as SSLSocket
        if (!isIp(sni)) try { s.sslParameters = s.sslParameters.also { it.serverNames = listOf(SNIHostName(sni)) } } catch (e: IllegalArgumentException) { }
        if (only.isNotEmpty()) s.enabledProtocols = arrayOf(only)
        if (alpn) try { s.sslParameters = s.sslParameters.also { it.applicationProtocols = arrayOf("h2", "http/1.1") } } catch (e: Throwable) { }   // Android 8 and 9 do not have it
        s.startHandshake()
        return s to chain
    }

    /** The TLS handshake with this SNI, and the certificate that comes. [trust] = the phone's own check (null = fine, else the reason). */
    fun tls(at: InetAddress, port: Int, sni: String, trust: (Array<X509Certificate>, String) -> String?, now: Long = System.currentTimeMillis()): List<Finding> {
        val t = "TLS · SNI $sni"
        if (way.tunnel) port(at, port).let { if (it.state == Finding.BAD) return listOf(Finding(Finding.BAD, t, it.detail, -1, it.help)) }
        val t0: Long
        val s: SSLSocket; val chain: Array<X509Certificate>
        val raw = sock()
        try {
            // first only the port: "closed" and "nobody answers in TLS" are different faults
            try { raw.connect(InetSocketAddress(at, port), 5000) } catch (e: Exception) {
                try { raw.close() } catch (x: Exception) { }
                val no = "refused" in (e.message ?: "").lowercase()
                return listOf(Finding(Finding.BAD, t, if (no) "Port $port is closed" else if (e is java.net.SocketTimeoutException) "Port $port does not answer" else "Not reachable", -1,
                    if (no) "Nothing listens on port $port." else if (e is java.net.SocketTimeoutException) "A firewall drops it: open port $port on the server and at its hoster. If other networks reach it, your network blocks it. The server may also be off." else "There is no way to this address from your network."))
            }
            raw.soTimeout = 7000
            t0 = System.nanoTime()
            val r = handshake(raw, sni, port, alpn = true); s = r.first; chain = r.second
        } catch (e: Exception) {
            try { raw.close() } catch (x: Exception) { }
            val m = (e.message ?: "").lowercase()
            return listOf(when {
                e is java.net.SocketTimeoutException -> Finding(Finding.BAD, t, "The handshake gets no answer", -1, "The port is open, but nobody answers in TLS. It may be a plain port, or something on the way drops this SNI. Try another SNI to compare.")
                "reset" in m || "closed" in m || "eof" in m || "abort" in m -> Finding(Finding.BAD, t, "The connection was cut during the handshake", -1, "Either the server does not know this SNI, or the network cuts it. Try another SNI: if that works on the same server, it is the SNI.")
                "alert" in m || "handshake" in m -> Finding(Finding.BAD, t, "The server refuses the handshake", -1, "The server does not accept this SNI or has no TLS version in common. Check the SNI in the server's settings.")
                else -> Finding(Finding.BAD, t, "No TLS on this port", -1, "The port answers, but not in TLS: it may be a plain port (HTTP, SSH, WS without TLS).")
            })
        }
        val took = ms(t0)
        try {
            val alpn = try { s.applicationProtocol ?: "" } catch (e: Throwable) { "" }
            val vers = listOf("TLSv1.3", "TLSv1.2").map { v -> v + "  " + (if (v == s.session.protocol) "yes" else if (stop) "?" else try { sock().use { x -> x.connect(InetSocketAddress(at, port), 4000); x.soTimeout = 4000; handshake(x, sni, port, v) }; "yes" } catch (e: IllegalArgumentException) { "this Android does not have it" } catch (e: Exception) { "no" }) }
            val out = mutableListOf(Finding(Finding.OK, t, s.session.protocol + " · " + s.session.cipherSuite, took, more = (vers + if (alpn.isEmpty()) listOf() else listOf("ALPN  $alpn")).joinToString("\n")))
            val c = chain.firstOrNull() ?: return out
            val f = java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.ENGLISH)
            val who = cn(c.subjectX500Principal.name) + " · from " + cn(c.issuerX500Principal.name) + " · until " + f.format(c.notAfter)
            val bad = if (now > c.notAfter.time) "It ended on " + f.format(c.notAfter) else if (now < c.notBefore.time) "It starts on " + f.format(c.notBefore) + ". Is the phone's date right?" else trust(chain, sni)
            out.add(if (bad == null) Finding(Finding.OK, "Certificate", who, more = about(chain, f)) else Finding(Finding.WARN, "Certificate", "$who\n$bad", -1,
                if (now > c.notAfter.time) "Renew the certificate on the server." else "Fine for your own server: turn on Skip TLS verification in the config. For any other site, do not trust it.", about(chain, f)))
            return out
        } finally { try { s.close() } catch (e: Exception) { } }
    }

    private fun about(chain: Array<X509Certificate>, f: java.text.SimpleDateFormat): String { val c = chain[0]
        val names = try { c.subjectAlternativeNames?.mapNotNull { it[1] as? String } } catch (e: Exception) { null } ?: listOf()
        val bits = when (val k = c.publicKey) { is java.security.interfaces.RSAPublicKey -> " " + k.modulus.bitLength(); is java.security.interfaces.ECPublicKey -> " " + k.params.curve.field.fieldSize; else -> "" }
        return listOfNotNull(if (names.isEmpty()) null else "for  " + names.take(12).joinToString(", ") + (if (names.size > 12) " and ${names.size - 12} more" else ""), "from  " + f.format(c.notBefore) + " to " + f.format(c.notAfter),
            "key  " + c.publicKey.algorithm + bits + " · " + c.sigAlgName, "chain  " + chain.joinToString(" ← ") { x -> cn(x.subjectX500Principal.name) },
            "SHA-256  " + java.security.MessageDigest.getInstance("SHA-256").digest(c.encoded).joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }).joinToString("\n") }

    /** One question to one DNS server. Null = no answer. */
    fun ask(server: InetAddress, q: ByteArray, timeout: Int, port: Int = 53): ByteArray? = if (way.tunnel) askTcp(way, server, q, timeout + 1500, port) else try {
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

    /** What DNS knows about [name]. */
    fun records(server: String, name: String): Finding {
        val at = InetAddress.getByName(server); var answered = false
        val l = TYPES.flatMap { (ty, _) -> if (stop) listOf() else (ask(at, query(name, ty, 200 + ty, 4096), 2000) ?: ask(at, query(name, ty, 200 + ty, 4096), 2000))?.let { answered = true; read(it) } ?: listOf() }.distinct()
        return if (!answered) Finding(Finding.WARN, "Records", "$server does not answer") else if (l.isEmpty()) Finding(Finding.WARN, "Records of $name", "There are none", -1, "The name does not exist, or it has no records.")
        else Finding(Finding.OK, "Records of $name", "from $server", more = l.joinToString("\n"))
    }

    /** What the speed server said instead of sending data. */
    @Volatile var refusal = ""
    /** Speed of the line itself, against a public server: ([down], Mbps, and the ping while it is full). At most [most] bytes and 8 s. */
    fun speed(down: Boolean, most: Long, host: String = "speed.cloudflare.com", port: Int = 443, tls: Boolean = true, path: String = "/__down?bytes=%d"): Triple<Double, Long, Int> {
        val at = way.look(host).let { l -> l.firstOrNull { it !is Inet6Address } ?: l.first() }
        val sum = java.util.concurrent.atomic.AtomicLong(); val t0 = System.nanoTime(); val end = t0 + 8_000_000_000L
        val mark = java.util.concurrent.atomic.AtomicReference<Pair<Long, Long>>(null); val last = java.util.concurrent.atomic.AtomicLong(t0)
        fun count(n: Int) { val v = sum.addAndGet(n.toLong()); val now = System.nanoTime(); last.set(now); if (now - t0 > 1_500_000_000L) mark.compareAndSet(null, now to v) }   // the first 1.5 s the line only gets going
        fun more() = !stop && System.nanoTime() < end && sum.get() < most
        val socks = java.util.Collections.synchronizedList(mutableListOf<Socket>()); val each = most / 4
        val l = (1..4).map { Thread { try {
            val raw = sock(); socks.add(raw); raw.connect(InetSocketAddress(at, port), 5000); raw.soTimeout = 5000
            val s = if (tls) handshake(raw, host, port).first else raw; val b = ByteArray(32768); val o = s.getOutputStream()
            if (down) { o.write("GET ${path.replace("%d", each.toString())} HTTP/1.1\r\nHost: $host\r\nUser-Agent: Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36\r\nReferer: https://$host/\r\nAccept: */*\r\nConnection: close\r\n\r\n".toByteArray()); o.flush(); val i = s.getInputStream(); val h = head(i).lines().first().trim(); if (" 200" !in h) { refusal = h; return@Thread }; while (more()) { val n = i.read(b); if (n < 0) break; count(n) } }
            else { o.write("POST /__up HTTP/1.1\r\nHost: $host\r\nUser-Agent: Mozilla/5.0\r\nContent-Type: application/octet-stream\r\nContent-Length: $each\r\nConnection: close\r\n\r\n".toByteArray()); var left = each; while (more() && left > 0) { val n = minOf(left, b.size.toLong()).toInt(); o.write(b, 0, n); left -= n; count(n) }; o.flush() }
        } catch (e: Exception) { } }.apply { isDaemon = true; start() } }
        val pings = mutableListOf<Int>()
        while (l.any { it.isAlive } && System.nanoTime() < end + 500_000_000L && !stop) { Thread.sleep(400); if (l.any { it.isAlive }) beat(at, port, 2000)?.let { pings.add(it) } }
        synchronized(socks) { socks.forEach { try { it.close() } catch (e: Exception) { } } }
        val (from, had) = mark.get() ?: (t0 to 0L); val sec = (last.get() - from) / 1e9
        val mbps = if (sum.get() == 0L) -1.0 else if (sec < 0.3) sum.get() * 8 / 1e6 / ((last.get() - t0) / 1e9).coerceAtLeast(0.01) else (sum.get() - had) * 8 / 1e6 / sec
        return Triple(mbps, sum.get(), pings.sorted().let { if (it.isEmpty()) -1 else it[it.size / 2] })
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
        if (way.tunnel) {
            val s = port(InetAddress.getByName("2606:4700:4700::1111"), 443, 4000); val u = udp(InetAddress.getByName("1.1.1.1"), 53); val q = udp(InetAddress.getByName("1.1.1.1"), 443)
            return listOf(if (s.state == Finding.OK) Finding(Finding.OK, "IPv6", "The VPN server has it", s.ms) else Finding(Finding.WARN, "IPv6", "The VPN server does not have it", -1, "Normal on many servers. Websites use IPv4 then."),
                if (u.state == Finding.OK) Finding(Finding.OK, "UDP", "Open through the VPN", u.ms) else Finding(Finding.BAD, "UDP", "Does not come through this config", -1, "Games and calls need UDP. For UDP over SSH the server needs badvpn-udpgw."),
                if (q.state == Finding.OK) Finding(Finding.OK, "QUIC (UDP 443)", "Open through the VPN", q.ms) else Finding(Finding.WARN, "QUIC (UDP 443)", "Does not come through this config", -1, "Browsers use TCP then, that is fine."))
        }
        val out = mutableListOf<Finding>()
        val six = port(InetAddress.getByName("2606:4700:4700::1111"), 443, 3000)
        out.add(if (six.state == Finding.OK) Finding(Finding.OK, "IPv6", "Your network has it", six.ms) else Finding(Finding.WARN, "IPv6", "Your network does not have it", -1, "Normal on many networks. Only a server with nothing but IPv6 is out of reach."))
        val u = udp(InetAddress.getByName("1.1.1.1"), 53)
        out.add(if (u.state == Finding.OK) Finding(Finding.OK, "UDP", "Open", u.ms) else Finding(Finding.BAD, "UDP", "Blocked", -1, "WireGuard, Hysteria2 and UDP Custom will not work here. Use SSH, VLESS or Trojan over TCP."))
        val q = udp(InetAddress.getByName("1.1.1.1"), 443)
        out.add(if (q.state == Finding.OK) Finding(Finding.OK, "QUIC (UDP 443)", "Open", q.ms) else Finding(Finding.WARN, "QUIC (UDP 443)", "Blocked", -1, "Hysteria2 on port 443 may not work here: use another port, or a config over TCP."))
        return out
    }

    /** The whole way of an address: every place it sends us to, with its status, until something else than "go there" comes (6 at most). */
    fun chain(url: String, first: List<Finding>, method: String, headers: String, trust: (Array<X509Certificate>, String) -> String? = { _, _ -> null }): List<Finding> {
        val out = mutableListOf<Finding>(); val seen = hashSetOf<String>(); var now = full(url); var r = first; seen.add(now)
        // a login in the own headers belongs only to the address it was written for; Host too
        var own = headers
        for (i in 2..7) {
            val code = Regex("""^HTTP/[\d.]+ (3\d\d)""").find(r.firstOrNull()?.title ?: "")?.groupValues?.get(1)?.toInt() ?: break
            if (code == 304) break
            val to = place(r) ?: break; val next = target(now, to) ?: break
            if (!seen.add(next)) { out.add(Finding(Finding.WARN, "It goes in a circle", next, -1, "The website sends back to an address that was already asked. A browser may get on with a cookie.")); break }
            if (stop) break
            if (!sameDoor(now, next)) own = own.lines().filter { !SECRET.containsMatchIn(it) && !it.trim().startsWith("Host", true) }.joinToString("\n")
            now = next; r = respond(now, if (method == "HEAD") "HEAD" else "GET", own, null, trust)
            val a = r[0]
            out.add(Finding(a.state, a.title, now + (if (a.detail.isEmpty()) "" else "\n" + a.detail), a.ms, a.help, r.firstOrNull { it.title.startsWith("Headers (") }?.more ?: ""))
            if (i == 7) out.add(Finding(Finding.WARN, "It goes on and on", "Stopped after 6 addresses"))
        }
        return out
    }

    companion object {
        /** As a browser on a phone says it: many websites answer an unknown one differently (301 in place of 302, or 403). */
        const val UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        private val KNOCK = "HEAD / HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n".toByteArray()
        /** The first message of TLS, as small as it can be: every TLS server answers it, with its hello or with "no". */
        internal val HELLO: ByteArray = run {
            fun hex(s: String) = s.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            fun size(n: Int, bytes: Int) = ByteArray(bytes) { (n shr (8 * (bytes - 1 - it))).toByte() }
            val ext = hex("000a 0008 0006 001d 0017 0018  000b 0002 0100  000d 0012 0010 0403 0804 0401 0503 0805 0501 0806 0601")
            val body = hex("0303") + ByteArray(32) { (it * 7 + 3).toByte() } + hex("00  0010 c02b c02f c02c c030 cca9 cca8 009c 002f  0100") + size(ext.size, 2) + ext
            val hand = hex("01") + size(body.size, 3) + body
            hex("160301") + size(hand.size, 2) + hand
        }
        private val TLS_PORTS = setOf(443, 853, 2053, 2083, 2087, 2096, 8443, 9443)
        private fun knocks(port: Int) = if (port in TLS_PORTS) listOf(HELLO, KNOCK) else listOf(KNOCK, HELLO)

        /** One DNS question over TCP. Null = no answer. */
        fun askTcp(way: Way, server: InetAddress, q: ByteArray, timeout: Int, port: Int = 53): ByteArray? = try {
            way.tcp().use { s ->
                s.connect(InetSocketAddress(server, port), timeout); s.soTimeout = timeout
                s.getOutputStream().let { it.write(byteArrayOf((q.size shr 8).toByte(), q.size.toByte()) + q); it.flush() }
                val i = java.io.DataInputStream(s.getInputStream()); val b = ByteArray(i.readUnsignedShort()); i.readFully(b)
                if (b.size >= 12 && b[0] == q[0] && b[1] == q[1]) b else null
            }
        } catch (e: Exception) { null }
        /** Every address in a DNS answer. */
        internal fun addresses(r: ByteArray): List<InetAddress> = read(r).mapNotNull { l -> Regex("""^(?:A|AAAA)\s+(\S+)""").find(l)?.groupValues?.get(1)?.takeIf { isIp(it) }?.let { InetAddress.getByName(it) } }

        /** With its scheme, as [respond] takes it. */
        internal fun full(url: String): String { val u = url.trim(); return if ("://" in u) u else (if (split(u)?.second == 443) "https://" else "http://") + u }
        internal fun place(r: List<Finding>): String? = r.firstOrNull { it.title.startsWith("Headers (") }?.more?.lines()?.firstOrNull { it.startsWith("location:", true) }?.substringAfter(':')?.trim()?.takeIf { it.isNotEmpty() }
        /** Where a "Location" leads, seen from [from]; null = nowhere that can be asked. */
        internal fun target(from: String, to: String): String? = try {
            val u = java.net.URI(from.replace(" ", "%20")).resolve(to.replace(" ", "%20")).toString().substringBefore('#'); if (u.startsWith("http://", true) || u.startsWith("https://", true)) u else null } catch (e: Exception) { null }

        /** May a login go on from [a] to [b]? The same server at the same port, or from http up to https; never from https down to http, where everyone on the way can read it. */
        internal fun sameDoor(a: String, b: String): Boolean {
            fun tls(u: String) = u.startsWith("https://", true)
            fun port(u: String) = split(u)?.second ?: if (tls(u)) 443 else 80
            if (!split(a)?.first.equals(split(b)?.first, true)) return false
            return if (tls(a) == tls(b)) port(a) == port(b) else !tls(a) && port(a) == 80 && port(b) == 443
        }
        fun secret(headers: String) = SECRET.containsMatchIn(headers)
        /** Headers with a login or a session in them: "Cookie: …". */
        private val SECRET = Regex("""(?im)^(\s*(?:proxy-authorization|authorization|set-cookie|cookie|[\w-]*(?:token|api-?key|secret|auth)[\w-]*)\s*:).*$""")
        private val NAMES = mapOf(21 to "FTP", 22 to "SSH", 25 to "mail", 53 to "DNS", 80 to "HTTP", 443 to "HTTPS", 853 to "DNS over TLS", 1080 to "SOCKS", 1194 to "OpenVPN", 3128 to "proxy", 3306 to "MySQL", 3389 to "remote desktop", 8080 to "HTTP", 8443 to "HTTPS")
        /** What a VPN server usually has open; the 20xx ones and 8880 are Cloudflare's. */
        val COMMON = listOf(22, 53, 80, 443, 853, 1080, 1194, 2052, 2053, 2082, 2083, 2086, 2087, 2095, 2096, 3128, 8080, 8443, 8880)
        /** "22, 80 8000-8003" → ports, 40 at most. Null = something else stands there. */
        fun portList(t: String): List<Int>? { val out = linkedSetOf<Int>()
            for (w in t.split(',', ' ', ';', '\n').filter { it.isNotBlank() }) { val a = w.substringBefore('-').toIntOrNull() ?: return null; val b = if ('-' in w) w.substringAfter('-').toIntOrNull() ?: return null else a
                if (a !in 1..65535 || b !in a..65535) return null; for (p in a..minOf(b, a + 40)) out.add(p) }
            return out.take(40) }

        private fun cn(x: String) = Regex("""(?:^|,)\s*CN=([^,]+)""").find(x)?.groupValues?.get(1)?.trim() ?: x.take(60)
        internal fun says(code: Int) = when (code) { 101 -> "The server opens the way (WebSocket)"; 200 -> "Fine"; 204 -> "Fine, nothing to send"; 301, 302, 303, 307, 308 -> "It sends you to another address (see Location)"; 304 -> "Not changed"
            400 -> "The server does not understand this request"; 401 -> "It wants a login"; 403 -> "Not allowed"; 404 -> "There is nothing at this path"; 405 -> "This method is not allowed"; 407 -> "The proxy wants a login"; 426 -> "It wants a WebSocket request"; 429 -> "Too many requests"
            in 520..527 -> "Cloudflare can not reach the server behind it"; in 500..599 -> "The server has a problem of its own"; in 400..499 -> "The server refuses this request"; else -> "" }

        private val TYPES = linkedMapOf(1 to "A", 28 to "AAAA", 5 to "CNAME", 2 to "NS", 15 to "MX", 16 to "TXT", 65 to "HTTPS")
        /** The records in a DNS answer, one line each. */
        internal fun read(r: ByteArray): List<String> { val out = mutableListOf<String>()
            try {
                fun u8(i: Int) = r[i].toInt() and 255
                fun u(i: Int) = (u8(i) shl 8) or u8(i + 1)
                fun name(at: Int): Pair<String, Int> { var p = at; var end = -1; val l = mutableListOf<String>(); var jumps = 0
                    while (true) { val n = u8(p); if (n == 0) { if (end < 0) end = p + 1; break }
                        if (n and 0xC0 != 0) { if (end < 0) end = p + 2; if (++jumps > 20) break; p = (n and 63 shl 8) or u8(p + 1); continue }
                        l.add(String(r, p + 1, n)); p += n + 1 }
                    return Pair(l.joinToString("."), end) }
                var p = 12; repeat(u(4)) { p = name(p).second + 4 }
                repeat(u(6)) { p = name(p).second; val ty = u(p); val ttl = (u(p + 4).toLong() shl 16) or u(p + 6).toLong(); val n = u(p + 8); p += 10
                    val v = when (ty) { 1 -> if (n == 4) (0..3).joinToString(".") { u8(p + it).toString() } else null; 28 -> if (n == 16) InetAddress.getByAddress(r.copyOfRange(p, p + 16)).hostAddress else null
                        2, 5 -> name(p).first; 15 -> name(p + 2).first + " (" + u(p) + ")"; 16 -> { val s = StringBuilder(); var q = p; while (q < p + n) { s.append(String(r, q + 1, minOf(u8(q), p + n - q - 1))); q += u8(q) + 1 }; s.toString().take(120) }; 65 -> "yes, " + n + " bytes"; else -> null }
                    if (v != null) out.add((TYPES[ty] ?: "") + "  " + v + "  · " + (if (ttl < 120) "$ttl s" else if (ttl < 7200) "${ttl / 60} min" else "${ttl / 3600} h")); p += n }
            } catch (e: IndexOutOfBoundsException) { }
            return out }

        /** One hop out of ping's output: its address, and true = this is the target itself. Null = it stays silent. */
        fun hop(text: String): Pair<String, Boolean>? = Regex("""bytes from ([0-9a-fA-F.:]*[0-9a-fA-F])""").find(text)?.let { it.groupValues[1] to true } ?: Regex("""From ([0-9a-fA-F.:]*[0-9a-fA-F])""").find(text)?.let { it.groupValues[1] to false }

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

        fun report(head: List<String>, l: List<Finding>): String = (head + "" + l.map { listOf("[ok]", "[!]", "[x]", "[-]")[it.state] + " " + it.title + ": " + it.detail.replace("\n", " · ") + (if (it.ms > 0) " · ${it.ms} ms" else "") + (if (it.more.isEmpty()) "" else "\n" + SECRET.replace(it.more, "$1 •••").prependIndent("     ")) + (if (it.help.isEmpty()) "" else "\n     " + it.help) }).joinToString("\n")
    }
}
