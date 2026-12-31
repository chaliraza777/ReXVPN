package com.rex.vpn

import java.io.IOException
import java.io.InputStream
import java.io.PushbackInputStream
import java.net.SocketTimeoutException

/** The payload of an SSH config: its words, its parts, and what the server says to it. Pure code, unit-tested. */
object Payload {
    private val SPLIT = Regex("""\[(instant_split|split_instant|delay_split|split_delay|split)(?:=[^\]]*)?\]""", RegexOption.IGNORE_CASE)
    private val WORD = Regex("""\[(proxy_host_port|proxy_host|proxy_port|host_port|ip_port|ssh|host|port|protocol|method|crlf|lfcr|cr|lf|real_raw|raw|netdata|ua|auth)(?:\*(\d{1,2}))?\]""", RegexOption.IGNORE_CASE)
    private val CHOICE = Regex("""\[(rotate|random)=([^\]]*)\]""", RegexOption.IGNORE_CASE)
    /** A line break in the text box right after a word that already ends a line or a part: only there to read it better. */
    private val PRETTY = Regex("""(\[(?:crlf|lfcr|cr|lf|instant_split|split_instant|delay_split|split_delay|split)[^\]]*\])[ \t]*\r?\n""", RegexOption.IGNORE_CASE)
    private const val UA = "Mozilla/5.0 (Linux; Android 14; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    private val turn = java.util.concurrent.atomic.AtomicInteger()

    /** One part of a payload: sent by itself, [wait] ms after the one before. */
    class Part(val text: String, val wait: Long)

    private fun tidy(template: String): String {
        var t = template
        while (true) { val u = PRETTY.replace(t) { it.groupValues[1] }; if (u == t) return t; t = u }
    }

    /** Replace the words ([host], [crlf], …). The marks between parts stay out. */
    fun expand(template: String, host: String, port: Int, proxyHost: String, proxyPort: Int): String {
        fun b(h: String) = if (h.contains(':') && !h.startsWith("[")) "[$h]" else h   // IPv6
        val at = b(host); val raw = "CONNECT $at:$port HTTP/1.0"
        var t = tidy(template).replace("\\r\\n", "\r\n").replace("\\n", "\n").replace("\\r", "\r")
        t = CHOICE.replace(t) { m ->
            val l = m.groupValues[2].split(';')
            if (m.groupValues[1].equals("random", true)) l.random() else l[Math.floorMod(turn.getAndIncrement(), l.size)]
        }
        t = SPLIT.replace(t, "")
        return WORD.replace(t) { m ->
            val v = when (m.groupValues[1].lowercase()) {
                "proxy_host_port" -> b(proxyHost) + ":$proxyPort"; "proxy_host" -> b(proxyHost); "proxy_port" -> proxyPort.toString()
                "host_port", "ip_port", "ssh" -> "$at:$port"; "host" -> at; "port" -> port.toString()
                "protocol" -> "HTTP/1.1"; "method" -> "GET"
                "crlf" -> "\r\n"; "lfcr" -> "\n\r"; "cr" -> "\r"; "lf" -> "\n"
                "real_raw" -> raw + "\r\n\r\n"; "raw", "netdata" -> raw; "ua" -> UA; else -> ""
            }
            v.repeat((m.groupValues[2].toIntOrNull() ?: 1).coerceIn(1, 20))
        }
    }

    /** The parts of a payload, not yet expanded: [split] and [instant_split] = sent on their own at once, [delay_split] = a second later. */
    fun parts(payload: String): List<Part> {
        val template = tidy(payload)
        val out = ArrayList<Part>(); var from = 0; var wait = 0L
        for (m in SPLIT.findAll(template)) {
            out.add(Part(template.substring(from, m.range.first), wait))
            from = m.range.last + 1
            wait = when { "delay" in m.value.lowercase() -> 1000L; "instant" in m.value.lowercase() -> 0L; else -> 60L }
        }
        out.add(Part(template.substring(from), wait))
        return out.filter { it.text.isNotEmpty() }
    }

    /** What the payload generator's switches say. [to]: "proxy" (a CONNECT for an HTTP proxy), "server" (your own server) or "cdn" (Cloudflare and others). */
    class Make(val to: String, val method: String = "GET", val path: String = "/", val host: String = "", val upgrade: Boolean = true, val key: Boolean = false, val alive: Boolean = false,
               val agent: Boolean = false, val full: Boolean = false, val old: Boolean = false, val cut: String = "", val extra: String = "", val twice: Boolean = false, val target: String = "[host_port]")

    /** Payload text out of the switches. Pure, unit-tested. */
    fun make(m: Make): String {
        val proxy = m.to == "proxy"; val host = m.host.trim().ifEmpty { "[host]" }
        val path = m.path.trim().let { if (it.startsWith("/")) it else "/$it" }.replace(" ", "%20")
        val first = if (proxy) "CONNECT ${m.target}" else m.method + " " + (if (m.full) (if (m.upgrade) "ws://" else "http://") + host else "") + path
        val h = mutableListOf("Host: " + if (proxy) m.target else host)
        if (!proxy && m.upgrade) { h.add("Upgrade: websocket"); h.add("Connection: Upgrade") } else if (m.alive && !proxy) h.add("Connection: Keep-Alive")
        if (proxy && m.alive) h.add("Proxy-Connection: Keep-Alive")
        if (!proxy && m.upgrade && m.key) { h.add("Sec-WebSocket-Version: 13"); h.add("Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==") }
        if (m.agent) h.add("User-Agent: [ua]")
        // own headers win over ours
        val own = m.extra.lines().map { it.trim() }.filter { it.indexOf(':') > 0 }; val names = own.map { it.substringBefore(':').trim().lowercase() }
        if (!proxy && m.method in setOf("POST", "PUT", "PATCH") && !m.upgrade && "content-length" !in names) h.add("Content-Length: 0")
        val all = h.filter { it.substringBefore(':').lowercase() !in names } + own
        // [twice]: first a page that the CDN answers itself on the same domain, then the real request on the same connection
        val before = if (m.twice && m.to == "cdn") "GET /cdn-cgi/trace HTTP/1.1[crlf]Host: " + (own.firstOrNull { it.substringBefore(':').trim().equals("host", true) }?.substringAfter(':')?.trim() ?: host) + "[crlf][crlf]" else ""
        val b = StringBuilder(before + first + " HTTP/" + (if (m.old) "1.0" else "1.1") + "[crlf]")
        all.forEachIndexed { i, l -> b.append(l).append("[crlf]"); if (i == 0 && m.cut.isNotEmpty()) b.append("[${m.cut}]") }
        return b.append("[crlf]").toString()
    }

    /** [line] put in after the first line of a request. */
    fun withLine(request: String, line: String): String { val i = request.indexOf('\n', request.indexOfFirst { it != '\r' && it != '\n' }.coerceAtLeast(0)); return if (i < 0) request else request.substring(0, i + 1) + line + request.substring(i + 1) }

    /** How many answers a payload can get (its requests). */
    fun requests(payload: String): Int = Regex("""HTTP/\d|\[(protocol|raw|real_raw|netdata)\]""", RegexOption.IGNORE_CASE).findAll(payload).count().coerceAtLeast(1)

    /** How SSH goes on after a payload. [ws] null = the server is silent and waits for us. */
    class Answer(val inp: InputStream, val ws: Boolean?)

    private val STATUS = Regex("""HTTP/\d(?:\.\d)? \d{3}[^\r\n]*""")
    /** After a "101" an SSH server speaks at once. One that is silent this long (ms) waits for the client to speak first. */
    const val SPEAK = 800

    /** We spoke first, in plain SSH: when the server's first byte is a WebSocket frame, that was wrong. Say so at once. */
    class PlainOnly(private val i: InputStream) : InputStream() {
        private var first = true
        private fun look(b: Int) { first = false; if (b == 0x81 || b == 0x82) throw IOException("the server sends WebSocket frames") }
        override fun read(): Int { val b = i.read(); if (first) look(b); return b }
        override fun read(b: ByteArray, off: Int, len: Int): Int { val n = i.read(b, off, len); if (first && n > 0) look(b[off].toInt() and 0xFF); return n }
        override fun available() = i.available()
        override fun close() = i.close()
    }

    private const val MAX = 4 shl 20

    /**
     * Read what comes back on a payload, up to the SSH server's first line, like the other tunnel apps do: a payload
     * with several requests gets several answers, and only the last one opens the way. So a "403" or a page before it
     * is skipped, not taken for the end. Nothing of SSH is consumed.
     *
     * [good] = this status can open the way; [limit] sets the read timeout in ms; [refused] = how long to wait for
     * more after a status that is not good.
     */
    fun untilSsh(inp: PushbackInputStream, good: (String) -> Boolean, refused: Int, what: String,
                 limit: (Int) -> Unit, onStatus: (String) -> Unit): Answer {
        val last = ByteArray(12); var n = 0          // the last bytes, newest at the end
        val line = StringBuilder(); var status = ""; var ok = false; var head = false; var upgraded = false
        var open = false   // a "101" and nothing after it yet
        while (true) {
            limit(if (status.isEmpty()) 15000 else if (ok && open) SPEAK else if (ok) 5000 else refused)
            val b = try { inp.read() } catch (e: SocketTimeoutException) {
                if (status.isEmpty()) throw e
                if (ok) return Answer(inp, null)
                throw IOException("$what failed: " + status.take(80))
            }
            if (b < 0) throw IOException(if (status.isEmpty()) "Connection closed during handshake" else "$what failed: " + status.take(80) + " (then the connection was closed)")
            open = false
            if (upgraded) {   // the first byte after a "101": frames, or anything else
                upgraded = false
                if ((b and 0x80 != 0 || b == 1 || b == 2) && SshTransport.framingOf(b) == SshTransport.Framing.WS) { inp.unread(b); return Answer(inp, true) }
            }
            System.arraycopy(last, 1, last, 0, last.size - 1); last[last.size - 1] = b.toByte()
            if (++n > MAX) throw IOException("$what: the server sends something else, not SSH")
            if (b == '0'.code || b == '9'.code) {
                val s = String(last, Charsets.ISO_8859_1)
                val k = if (s.endsWith("SSH-2.0")) 7 else if (s.endsWith("SSH-1.99")) 8 else 0
                if (k > 0) {
                    val f = if (n < k + 2) 0 else frame(last, last.size - k, n - k)
                    inp.unread(last, last.size - k - f, k + f)
                    return Answer(inp, f > 0)
                }
            }
            if (b != '\n'.code) { if (line.length < 8192) line.append(b.toChar()); continue }
            val l = line.toString().trimEnd('\r'); line.setLength(0)
            val st = STATUS.find(l)?.value
            if (st != null) { status = st; ok = good(st); head = true; onStatus(st) }
            else if (head && l.isEmpty()) { head = false; upgraded = status.contains(" 101"); open = upgraded }
        }
    }

    /** Length of the WebSocket frame header that ends just before [at] ([have] bytes came before it), 0 = none. */
    private fun frame(b: ByteArray, at: Int, have: Int): Int {
        fun u(i: Int) = b[i].toInt() and 0xFF
        fun op(i: Int) = u(i) == 0x82 || u(i) == 0x81 || u(i) == 0x02 || u(i) == 0x01
        if (have >= 4 && at >= 4 && op(at - 4) && u(at - 3) == 126 && (u(at - 2) shl 8 or u(at - 1)) >= 126) return 4
        if (have >= 2 && at >= 2 && op(at - 2) && u(at - 1) in 7..125 && u(at - 1) != 10 && u(at - 1) != 13) return 2
        return 0
    }

    /**
     * The same before TLS (a proxy that takes the payload, then TLS to the server): read answers until one is good,
     * and leave everything after it. [more] = the payload has more requests, so a good answer may not be the last; [enough] = the
     * number of answers that opened the way before (0 = not known). Returns that number.
     */
    fun untilGood(inp: InputStream, good: (String) -> Boolean, more: Boolean, refused: Int, what: String,
                  limit: (Int) -> Unit, onStatus: (String) -> Unit, enough: Int = 0): Int {
        var count = 0
        val line = StringBuilder(); var status = ""; var ok = false; var head = false; var n = 0
        while (true) {
            limit(if (status.isEmpty()) 15000 else if (ok && !head) 1500 else refused)
            val b = try { inp.read() } catch (e: SocketTimeoutException) {
                if (status.isEmpty()) throw e
                if (ok) return count
                throw IOException("$what failed: " + status.take(80))
            }
            if (b < 0) throw IOException(if (status.isEmpty()) "Connection closed during handshake" else "$what failed: " + status.take(80))
            if (++n > MAX) throw IOException("$what: the answer is too long")
            if (b != '\n'.code) { if (line.length < 8192) line.append(b.toChar()); continue }
            val l = line.toString().trimEnd('\r'); line.setLength(0)
            val st = STATUS.find(l)?.value
            if (st != null) { status = st; ok = good(st); head = true; onStatus(st) }
            else if (head && l.isEmpty()) { head = false; count++; if (ok && (!more || status.contains(" 101") || count == enough)) return count }
        }
    }
}
