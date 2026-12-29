package com.rex.vpn

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.PushbackInputStream
import java.net.SocketTimeoutException

class PayloadTest {
    private fun x(t: String) = Payload.expand(t, "h.example", 443, "p.example", 8880)

    /** A server that says [t] and then nothing more (or closes). */
    private class Says(t: ByteArray, val close: Boolean) : InputStream() {
        val b = ByteArrayInputStream(t)
        override fun read(): Int { val r = b.read(); if (r < 0 && !close) throw SocketTimeoutException(); return r }
    }
    private val seen = ArrayList<String>()
    private fun until(t: String, close: Boolean = false): Payload.Answer { seen.clear()
        return Payload.untilSsh(PushbackInputStream(Says(t.toByteArray(Charsets.ISO_8859_1), close), 32), { it.contains(" 101") || it.contains(" 200") }, 10, "Payload", { }, { seen.add(it) }) }
    private fun fails(t: String, close: Boolean = false): String = try { until(t, close); "" } catch (e: Exception) { e.javaClass.simpleName + ": " + e.message }

    @Test fun words() {
        assertEquals("CONNECT h.example:443 HTTP/1.1\r\n\r\n", x("CONNECT [host_port] [protocol][crlf][crlf]"))
        assertEquals("p.example 8880 p.example:8880", x("[proxy_host] [PROXY_PORT] [proxy_host_port]"))
        assertEquals("\r\n\r\n\n\r\n\n\r", x("[crlf*2][lf][cr][lf][lfcr]")); assertEquals("a\r\nb", x("a\\r\\nb"))
        assertEquals("CONNECT h.example:443 HTTP/1.0\r\n", x("[netData][crlf]")); assertEquals("[bughost]", x("[bughost]"))
        assertTrue(x("[random=a;b;c]") in listOf("a", "b", "c")); assertNotEquals(x("[rotate=a;b]"), x("[rotate=a;b]"))
        // only a line break after a word that ends a line is there for the eye
        assertEquals("GET / HTTP/1.1\r\nHost: a\r\n\r\n", x("GET / HTTP/1.1[crlf]\nHost: a[crlf]\n[crlf]\n")); assertEquals("GET / HTTP/1.1\nHost: a\n\n", x("GET / HTTP/1.1\nHost: a\n\n"))
        assertEquals("", x("[split][instant_split][delay_split]"))
    }

    @Test fun parts() {
        fun p(t: String) = Payload.parts(t).map { x(it.text) to it.wait }
        assertEquals(listOf("ab" to 0L), p("ab"))
        assertEquals(listOf("a\r\n" to 0L, "b" to 60L, "c" to 0L, "d" to 1000L), p("a[crlf][split]b[instant_split]\nc[delay_split]d"))
        assertEquals(3, Payload.requests("GET / HTTP/1.1[crlf][crlf][split]X / HTTP/1.2[crlf]GET / [protocol][crlf]")); assertEquals(1, Payload.requests("hello"))
    }

    @Test fun readsOnUntilSsh() {
        val ssh = "SSH-2.0-OpenSSH_9.6\r\n"
        fun rest(a: Payload.Answer) = String(a.inp.readNBytes(ssh.length), Charsets.ISO_8859_1)
        // 403 with a page, 400 with a page that does not end its line, then the 101
        val before = "HTTP/1.1 403 Forbidden\r\nContent-Length: 13\r\n\r\n<html>\nno</html>HTTP/1.1 400 Bad Request\r\n\r\nHTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\n\r\n"
        var a = until(before + ssh); assertEquals(false, a.ws); assertEquals(ssh, rest(a)); assertEquals(listOf("HTTP/1.1 403 Forbidden", "HTTP/1.1 400 Bad Request", "HTTP/1.1 101 Switching Protocols"), seen)
        a = until(before + "\u0082\u0015" + ssh); assertEquals(true, a.ws); assertEquals(0x82, a.inp.read())
        a = until("HTTP/1.1 200 OK\r\n\r\n\u0082\u0015" + ssh); assertEquals(true, a.ws); assertEquals(0x82, a.inp.read()); assertEquals(0x15, a.inp.read()); assertEquals(ssh, rest(a))
        a = until(ssh); assertEquals(false, a.ws); assertEquals(ssh, rest(a)); a = until("HTTP/1.0 200 OK\n\nSSH-1.99-x\n"); assertEquals(false, a.ws); assertEquals('S'.code, a.inp.read())
        assertNull(until("HTTP/1.1 101 Switching Protocols\r\n\r\n").ws)   // the server waits for us
        assertEquals("IOException: Payload failed: HTTP/1.1 403 Forbidden", fails("HTTP/1.1 403 Forbidden\r\n\r\n"))
        assertTrue(fails("HTTP/1.1 502 Bad Gateway\r\n\r\n", true).contains("502 Bad Gateway")); assertTrue(fails("").startsWith("SocketTimeout")); assertTrue(fails("", true).contains("closed"))
    }

    @Test fun beforeTlsNothingMoreIsTaken() {
        fun left(t: String, more: Boolean): String { val i = Says(t.toByteArray(), false); Payload.untilGood(i, { it.contains(" 200") || it.contains(" 101") }, more, 10, "Proxy payload", { }, { }); return String(i.b.readBytes()) }
        assertEquals("TLS", left("HTTP/1.1 200 OK\r\n\r\nTLS", false)); assertEquals("TLS", left("HTTP/1.1 403 No\r\n\r\nHTTP/1.1 101 Ok\r\nA: b\r\n\r\nTLS", true))
        assertEquals("", left("HTTP/1.1 200 OK\r\n\r\n", true))
    }

    @Test fun speaksFirstWhenTheServerIsSilent() {
        fun last(t: String): Int { var l = 0; try { Payload.untilSsh(PushbackInputStream(Says(t.toByteArray(), false), 32), { it.contains(" 101") || it.contains(" 200") }, 10, "Payload", { l = it }, { }) } catch (e: Exception) { }; return l }
        assertEquals(Payload.SPEAK, last("HTTP/1.1 404 No\r\n\r\nHTTP/1.1 101 Ok\r\nA: b\r\n\r\n")); assertEquals(5000, last("HTTP/1.1 200 OK\r\n\r\n")); assertEquals(10, last("HTTP/1.1 101 Ok\r\n\r\nHTTP/1.1 400 No\r\n\r\n"))
        assertEquals("SSH", String(Payload.PlainOnly("SSH".byteInputStream()).readBytes()))
        try { Payload.PlainOnly(ByteArrayInputStream(byteArrayOf(0x82.toByte(), 21, 83))).read(ByteArray(9)); fail() } catch (e: java.io.IOException) { }
    }

    @Test fun generator() {
        fun m(to: String, a: Payload.Make.() -> Payload.Make = { this }) = Payload.make(Payload.Make(to).a())
        assertEquals("CONNECT [host_port] HTTP/1.1[crlf]Host: [host_port][crlf][crlf]", m("proxy")); assertEquals(Node.CONNECT_PAYLOAD, m("proxy"))
        assertEquals("GET / HTTP/1.1[crlf]Host: [host][crlf]Upgrade: websocket[crlf]Connection: Upgrade[crlf][crlf]", m("server"))
        val c = Payload.make(Payload.Make("cdn", path = "my ws", host = " a.com ", key = true, agent = true, cut = "split", extra = "X-A: 1\nrubbish\nHost: b.com"))
        assertEquals("GET /my%20ws HTTP/1.1[crlf]Upgrade: websocket[crlf][split]Connection: Upgrade[crlf]Sec-WebSocket-Version: 13[crlf]Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==[crlf]User-Agent: [ua][crlf]X-A: 1[crlf]Host: b.com[crlf][crlf]", c)
        assertEquals(2, Payload.parts(c).size); assertEquals("POST http://a.com/ HTTP/1.0[crlf]Host: a.com[crlf]Content-Length: 0[crlf][crlf]", Payload.make(Payload.Make("server", "POST", host = "a.com", upgrade = false, full = true, old = true)))
    }
    @Test fun generatorForThePanelProxy() { assertEquals(Node.PANEL_CONNECT, Payload.make(Payload.Make("proxy", target = "127.0.0.1:443"))); assertTrue("127.0.0.1" !in Payload.make(Payload.Make("server", target = "127.0.0.1:443"))) }
    @Test fun cdnWithTwoRequests() {
        val p = Payload.make(Payload.Make("cdn", host = "a.com", twice = true)); assertTrue(p, p.startsWith("GET /cdn-cgi/trace HTTP/1.1[crlf]Host: a.com[crlf][crlf]GET / HTTP/1.1[crlf]Host: a.com[crlf]Upgrade")); assertEquals(2, Payload.requests(p))
        assertTrue(Payload.make(Payload.Make("cdn", extra = "Host: b.com", twice = true)).startsWith("GET /cdn-cgi/trace HTTP/1.1[crlf]Host: b.com[crlf]")); assertFalse("trace" in Payload.make(Payload.Make("server", twice = true)))
        val a = until("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n10\r\nfl=1\nh=a.com\nx=1\r\n0\r\n\r\nHTTP/1.1 101 Switching Protocols\r\n\r\n\u0082\u0015SSH-2.0-x\r\n"); assertEquals(true, a.ws)
    }
    @Test fun configTakesAPayload() {
        val s = Node.parse("rexssh://tls/u:p@a.com:443?sni=x#S")!!; assertTrue(s.takePayload("P", null)); assertEquals("wstls" to "P", s.sshMode to s.payload)
        assertTrue(s.takePayload("P", Triple("l:q", "p.com", 3128))); assertEquals(listOf("wsproxytls", "p.com", 3128, "l:q"), listOf(s.sshMode, s.proxyHost, s.proxyPort, s.proxyAuth)); assertEquals("P", Node.parse(s.toLink())!!.payload)
        // for the server itself: a proxy that was in the config goes out, with its login
        assertTrue(s.takePayload("Q", null)); assertEquals("wsproxytls" to "p.com", s.sshMode to s.proxyHost)
        assertTrue(s.takePayload("Q", null, true)); Node.parse(s.toLink())!!.let { assertEquals(listOf("wstls", "", "", "Q"), listOf(it.sshMode, it.proxyHost, it.proxyAuth, it.payload)) }
        val w = Node.parse("vless://11111111-2222-3333-4444-555555555555@a.com:80?type=tcp&proxy=p.com%3A80&pauth=a%3Ab")!!; assertTrue(w.takePayload("Q", null, true)); assertFalse(w.toLink(), "p.com" in w.toLink() || "pauth" in w.toLink())
        val v = Node.parse("trojan://p@a.com:443?type=tcp")!!; assertTrue(v.takePayload("P", null) && v.covered); assertFalse(Node.parse("ss://YWVzLTI1Ni1nY206cA@a.com:1")!!.takePayload("P", null))
        assertFalse(Node.ovpnConf("client\nremote a.com 1194\n<ca>\nA\n</ca>\n", "")!!.takePayload("P", null))
    }
}
