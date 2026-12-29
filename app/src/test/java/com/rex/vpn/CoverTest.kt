package com.rex.vpn

import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** VLESS / VMess / Trojan behind an HTTP proxy and / or after a payload. */
class CoverTest {
    private val u = "11111111-2222-3333-4444-555555555555"
    private val connect = Node.CONNECT_PAYLOAD

    @Test fun linksKeepProxyAndPayload() {
        val links = listOf("vless://$u@a.com:443?security=tls&type=ws&path=%2Fv#A", "trojan://p%3Aw@a.com:443?security=tls&type=tcp#B",
            "vmess://" + java.util.Base64.getEncoder().encodeToString("""{"v":"2","ps":"C","add":"a.com","port":"80","id":"$u","net":"ws","path":"/m","tls":""}""".toByteArray()))
        for (l in links) {
            val plain = Node.parse(l)!!; val before = plain.toLink()
            assertFalse(plain.covered); assertFalse(before.contains("payload") || before.contains("proxy")); assertFalse(Helper.needs(plain))
            val n = Node.parse(before)!!.also { it.payload = "GET /a?b=c&d HTTP/1.1[crlf]Host: [host][crlf][crlf]"; it.proxyHost = "2001:db8::1"; it.proxyPort = 3128; it.proxyAuth = "us:p@s:s" }
            val m = Node.parse(n.toLink())!!
            assertEquals(listOf(n.payload, "2001:db8::1", 3128, "us:p@s:s", n.id, n.addr, n.port, n.path), listOf(m.payload, m.proxyHost, m.proxyPort, m.proxyAuth, m.id, m.addr, m.port, m.path))
            assertTrue(m.covered && Helper.needs(m)); assertTrue(m.label.endsWith(" + Payload + HTTP proxy)")); assertEquals("2001:db8::1", m.frontAddr)
            val v = m.viaLocal(80); assertEquals("127.0.0.1", v.addr); assertEquals(m.id, v.id)
            m.payload = ""; m.proxyHost = ""; assertEquals(before, m.toLink())   // both off = the old link again
        }
        val k = Node.parse("vless://$u@a.com:443?type=kcp")!!; k.payload = "X"; assertFalse(k.covered); assertTrue(k.coverWhy.isNotEmpty())
        val s = Node.parse("rexssh://wsproxy/u:p@a.com:80?proxy=p.com:8080&payload=GET#S")!!; assertEquals("", s.proxyAuth); assertFalse(s.toLink().contains("pauth"))
        s.proxyAuth = "x:y"; assertEquals("x:y", Node.parse(s.toLink())!!.proxyAuth); assertFalse(s.covered)
        val o = Node.ovpnConf(Node.ovpnWithWay("client\nremote a.com 1194\n<ca>\nA\n</ca>\n", "proxy", "a.com", 1194, "", "", "", true, "p.com", 8080, "", "x:y"), "")!!; assertEquals("x:y", o.proxyAuth)
    }

    @Test fun proxyInOneLine() {
        assertEquals(Triple("", "a.com", 80), Node.proxyParts("a.com:80")); assertEquals(Triple("u:p@1", "1.2.3.4", 8080), Node.proxyParts("http://u:p@1@1.2.3.4:8080/"))
        assertEquals(Triple("u:p", "2001:db8::1", 80), Node.proxyParts("u:p@[2001:db8::1]:80")); assertEquals(Triple("", "a.com", null), Node.proxyParts("a.com"))
        for (x in listOf("2001:db8::1", "a.com:99999", "a b:80", "")) assertNull(x, Node.proxyParts(x))
    }

    @Test fun loginGoesIntoTheRequest() {
        assertEquals("GET / HTTP/1.1\r\nA: b\r\nHost: x\r\n\r\n", Payload.withLine("GET / HTTP/1.1\r\nHost: x\r\n\r\n", "A: b\r\n"))
        assertEquals("\r\nGET /\r\nA\r\n\r\n", Payload.withLine("\r\nGET /\r\n\r\n", "A\r\n"))
    }

    private val asked = CopyOnWriteArrayList<String>()
    /** Answers each request with [say] (its number, its text); null = close. After the last one everything is sent back as it comes. */
    private fun server(requests: Int, say: (Int, String) -> String?): ServerSocket {
        val l = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) { while (true) { val s = try { l.accept() } catch (e: Exception) { break }
            thread(isDaemon = true) { try { s.use {
                val i = s.getInputStream(); val o = s.getOutputStream()
                for (k in 1..requests) {
                    val b = StringBuilder(); while (!b.endsWith("\r\n\r\n")) { val x = i.read(); if (x < 0) return@use; b.append(x.toChar()) }
                    asked.add(b.toString()); o.write((say(k, b.toString()) ?: return@use).toByteArray()); o.flush()
                }
                val b = ByteArray(9999); while (true) { val k = i.read(b); if (k < 0) break; o.write(b, 0, k); o.flush() }
            } } catch (e: Exception) { } } } }
        return l
    }
    private fun talk(n: Node): Long {
        val t = System.nanoTime()
        val f = LayeredSocketFactory(n.coverNode(), true, plain = true, proxyTakesPayload = true)
        val s: Socket = f.createSocket(n.addr, n.port); s.soTimeout = 3000
        val ms = (System.nanoTime() - t) / 1_000_000
        val x = byteArrayOf(0x16, 3, 1, -127, 0, 5); s.getOutputStream().write(x); s.getOutputStream().flush()
        val b = ByteArray(6); assertTrue(Payload.let { UdpGw.readFull(s.getInputStream(), b) }); assertArrayEquals(x, b); s.close()
        return ms
    }
    private fun node(addr: String, port: Int, proxy: ServerSocket?, pay: String, auth: String = "") = Node.parse("vless://$u@$addr:$port?type=tcp")!!.also {
        if (proxy != null) { it.proxyHost = "127.0.0.1"; it.proxyPort = proxy.localPort; it.proxyAuth = auth }; it.payload = pay }
    private val ok = "HTTP/1.1 200 Connection established\r\n\r\n"

    @Test fun onlyProxy() {
        val p = server(1) { _, r -> if (r.contains("\r\nProxy-Authorization: Basic dTpw\r\n")) ok else "HTTP/1.1 407 Proxy Authentication Required\r\n\r\n" }
        talk(node("my.server", 443, p, "", "u:p"))
        assertTrue(asked[0].startsWith("CONNECT my.server:443 HTTP/1.1\r\nHost: my.server:443\r\n"))
        val e = assertThrows(java.io.IOException::class.java) { talk(node("my.server", 443, p, "")) }; assertEquals(AuthFail.message("HTTP proxy"), e.message); assertTrue(AuthFail.isAuth(e.message)); assertEquals(2, asked.size)
    }
    @Test fun payloadThenServer() {
        val s = server(1) { _, _ -> "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\n\r\n" }
        for (p in Node.V2_PAYLOADS.values.filter { Payload.requests(it) == 1 }) { asked.clear(); talk(node("127.0.0.1", s.localPort, null, p)); assertEquals(1, asked.size); assertTrue(asked[0], asked[0].contains("Host: 127.0.0.1\r\n") && asked[0].contains("Upgrade: websocket\r\n")) }
    }
    @Test fun cloudflareAnswersTheFirstItself() {
        val s = server(2) { k, _ -> if (k == 1) "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nTransfer-Encoding: chunked\r\n\r\n10\r\nfl=1\nh=a.com\nx=1\r\n0\r\n\r\n" else "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\n\r\n" }
        talk(node("127.0.0.1", s.localPort, null, Node.V2_PAYLOADS["CDN, 2 requests"]!!)); assertEquals(2, asked.size)
        assertTrue(asked[0].startsWith("GET /cdn-cgi/trace HTTP/1.1\r\nHost: 127.0.0.1\r\n")); assertTrue(asked[1], asked[1].startsWith("GET /v2 HTTP/1.1\r\nHost: 127.0.0.1\r\n") && asked[1].contains("Upgrade: websocket"))
    }
    @Test fun payloadForTheProxy() {
        val p = server(1) { _, r -> if (r.startsWith("CONNECT my.server:80 ") && r.contains("Basic dTpw")) ok else "HTTP/1.1 403 Forbidden\r\n\r\n" }
        talk(node("my.server", 80, p, connect, "u:p")); talk(node("my.server", 80, p, "[raw][crlf]Host: x[crlf][crlf]", "u:p")); assertEquals(2, asked.size)
        for (c in Node.CONNECTS.keys) talk(node("my.server", 80, p, c, "u:p")); assertEquals(3, Node.CONNECTS.size); assertEquals(5, asked.size)
        // the panel's own proxy: only 127.0.0.1:443, by this name; the three others are refused there
        val q = server(1) { _, r -> if (r.startsWith("CONNECT 127.0.0.1:443 HTTP/1.1\r\n") && r.contains("Host: 127.0.0.1:443\r\n")) ok else "HTTP/1.1 403 Forbidden\r\n\r\n" }
        talk(node("my.server", 443, q, Node.PANEL_CONNECT)); for (c in Node.CONNECTS.keys) assertThrows(java.io.IOException::class.java) { talk(node("my.server", 443, q, c)) }
        assertFalse(Node.PANEL_CONNECT in Node.CONNECTS); assertTrue(Node.sameHost(" A.com", "a.com.") && Node.sameHost("[2001:DB8::1]", "2001:db8::1")); assertFalse(Node.sameHost("a.com", "b.com") || Node.sameHost("", ""))
        // a CONNECT that is refused is not sent a second time to the server behind
        asked.clear(); assertThrows(java.io.IOException::class.java) { talk(node("no.server", 80, p, connect, "u:p")) }; assertEquals(1, asked.size)
    }
    @Test fun payloadBehindTheProxy() {   // a strict proxy refuses a GET: CONNECT first, then the payload for the server
        val p = server(2) { k, r -> if (k == 1) (if (r.startsWith("CONNECT")) ok else null) else "HTTP/1.1 101 Switching Protocols\r\n\r\n" }
        val n = node("my.server", 80, p, Node.V2_PAYLOADS.values.first())
        talk(n); assertEquals(listOf("GET", "CONNECT", "GET"), asked.map { it.substringBefore(' ') })
        asked.clear(); talk(n); assertEquals(listOf("CONNECT", "GET"), asked.map { it.substringBefore(' ') })   // remembered
    }
    @Test fun manyRequestsAreSlowOnlyOnce() {
        val s = server(2) { k, _ -> if (k == 1) "HTTP/1.1 404 Not Found\r\n\r\n" else ok }
        val n = node("127.0.0.1", s.localPort, null, "GET / HTTP/1.1[crlf]Host: bug[crlf][crlf]GET /x HTTP/1.1[crlf]Host: [host][crlf][crlf]")
        assertTrue(talk(n) >= 1400); val t = talk(n); assertTrue("$t ms", t < 500)
    }

    @Test fun aWrongProxyNeverMeansNoProxy() {
        val l = "vless://11111111-2222-3333-4444-555555555555@a.com:443?security=tls&type=ws&path=%2Fv"
        for (bad in listOf("p.com:99999", "a b", "p.com/x")) { val n = Node.parse(l + "&payload=GET&proxy=" + Node.enc(bad))!!; assertTrue(bad, n.covered && n.coverWhy.contains("proxy address")); assertTrue(Node.parse(n.toLink())!!.coverWhy.isNotEmpty()) }
        assertEquals("", Node.parse("$l&proxy=p.com%3A80")!!.coverWhy); assertEquals("", Node.parse(l)!!.coverWhy)
        val k = Node.parse(l.replace("type=ws", "type=kcp") + "&proxy=p.com%3A80&payload=X")!!; assertTrue(k.coverWhy.contains("mKCP")); assertEquals("p.com", Node.parse(k.toLink())!!.proxyHost)
    }
}
