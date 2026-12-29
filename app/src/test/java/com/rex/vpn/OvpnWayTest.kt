package com.rex.vpn

import org.junit.Assert.*
import org.junit.Test

class OvpnWayTest {
    private val file = "client\ndev tun\nproto udp\nremote old.example 1194\n<connection>\nremote b 1\n</connection>\nexplicit-exit-notify 1\n<ca>\nABC\n</ca>\n"

    @Test fun coverStaysWithTheFile() {
        assertEquals("", Node.ovpnConf(file, "")!!.way)
        val t = Node.ovpnWithWay(file, "wstls", "a.com", 443, "s n.com", "h.com", "/x?y=1&z", true)
        val n = Node.parse(Node.ovpnConf(t, "A")!!.toLink())!!
        assertEquals(listOf("wstls", "a.com", 443, "s n.com", "h.com", "/x?y=1&z", true, "tcp", "A"), listOf(n.way, n.addr, n.port, n.sni, n.host, n.path, n.insecure, n.net, n.name))
        assertEquals("(OpenVPN WS SSL)", n.label); assertEquals("OpenVPN a.com", Node.ovpnConf(t, "")!!.name.replace("old.example", "a.com"))
        val c = Node.ovpnConf(Node.ovpnWithCreds(n.extra, "u", "p"), "")!!; assertEquals("wstls", c.way); assertEquals("u" to "p", Node.ovpnCreds(c.extra))
        val back = Node.ovpnConf(Node.ovpnWithWay(c.extra, "", "", 0, "", "", "", false), "")!!; assertEquals("", back.way); assertEquals("old.example", back.addr); assertEquals("udp", back.net)
    }
    @Test fun proxyIsKept() {
        val n = Node.ovpnConf(Node.ovpnWithWay(file, "wsproxytls", "a.com", 443, "", "", "/", false, "p.com", 8080), "")!!
        assertEquals(listOf("wsproxytls", "p.com", 8080, "tls", "a.com"), listOf(n.way, n.proxyHost, n.proxyPort, n.sec, n.addr)); assertEquals("(OpenVPN WS SSL Proxy)", n.label)
        assertFalse(Node.ovpnWithWay(file, "ws", "a.com", 80, "", "", "", false, "p.com", 8080).contains("p.com"))
    }
    @Test fun payloadBox() {
        assertEquals("GET /ovpn HTTP/1.1[crlf]Host: [host][crlf]Upgrade: websocket[crlf][crlf]", Node.ovpnPayload("", "/ovpn", ""))
        assertEquals("GET / HTTP/1.1[crlf]Host: h[crlf]Upgrade: websocket[crlf][crlf]", Node.ovpnPayload("", "", "h")); assertEquals("X", Node.ovpnPayload("X", "/a", "b"))
        val p = "GET /ovpn?a=1&b HTTP/1.1[crlf]Host: x.com[crlf][crlf]"
        fun w(way: String) = Node.parse(Node.ovpnConf(Node.ovpnWithWay(file, way, "a.com", 80, "", "", "", false, payload = p), "")!!.toLink())!!
        assertEquals(p, w("ws").payload); assertEquals("", w("tls").payload)
        // a file as a panel gives it
        val n = Node.ovpnConf(file + "# cover: wsproxytls?addr=127.0.0.1&port=443&proxy=vpn.example.com&pport=3128&path=%2Fovpn&insecure=1\n", "")!!
        assertEquals(listOf("127.0.0.1", 443, "vpn.example.com", 3128, "/ovpn", "", true), listOf(n.addr, n.port, n.frontAddr, n.frontPort, n.path, n.payload, n.insecure))
        assertEquals("a.com", w("ws").frontAddr)
        assertEquals("vpn.example.com:3128", RowStyle.addrLine(n)); assertEquals("a.com:80", RowStyle.addrLine(w("ws")))
    }
    @Test fun sameFilePastedKeepsSsl() {
        val plain = Node.ovpnConf(file, "a")!!; val ssl = Node.ovpnConf(Node.ovpnWithWay(file, "tls", "cdn.example", 443, "", "", "", true), "a")!!
        assertEquals("tls", ssl.way); assertTrue(Node.ovpnSameServer(ssl, plain)); assertFalse(Node.ovpnSameServer(plain, plain)); assertFalse(Node.ovpnSameServer(ssl, ssl))
        assertFalse(Node.ovpnSameServer(ssl, Node.ovpnConf(file.replace("old.example", "new.example"), "b")!!))
    }
    @Test fun loginStaysWithItsServer() {
        fun f(ca: String, vararg r: String) = "client\n" + r.joinToString("") { "remote $it 1194 tcp\n" } + "<ca>\n$ca\n</ca>\n"
        val a = f("AAA", "one.com")
        assertTrue(Node.ovpnKeepsLogin("", a)); assertTrue(Node.ovpnKeepsLogin(a, a)); val moved = f("AAA", "1.2.3.4"); assertTrue(Node.ovpnKeepsLogin(a, moved + "remote-cert-tls server\n")); assertFalse(Node.ovpnKeepsLogin(a, moved))   // any user of that authority could play the server
        assertTrue(Node.ovpnKeepsLogin(a, f("BBB", "ONE.com")))   // the same server, installed again
        assertFalse(Node.ovpnKeepsLogin(a, f("BBB", "two.com"))); assertFalse(Node.ovpnKeepsLogin(a, f("BBB", "one.com", "two.com")))
        assertTrue(Node.ovpnOwnProxy("client\nhttp-proxy p 1\n")); assertFalse(Node.ovpnOwnProxy(a))
    }
    @Test fun serverOfTheFile() {
        assertEquals("old.example", Node.ovpnRemote(file)); assertNull(Node.ovpnRemote(""))
        assertEquals("srv.com", Node.ovpnRemote("client\nhttp-proxy px.com 3128\nremote SRV.com 1194 tcp\n"))
        val e = Node.ovpnThrough(file, 4321, "/data/x.txt"); assertTrue(e.endsWith("socks-proxy 127.0.0.1 4321 /data/x.txt\n"))
    }
    @Test fun noLineIsTooLongForOpenVpn() {
        for (p in Node.OVPN_PAYLOADS.values + "GET /ovpn HTTP/1.1[crlf]X: ${"a".repeat(900)}[crlf][crlf]") {
            val t = Node.ovpnWithWay(file, "wstls", "a-long-name.example.com", 443, "sni.example.com", "", "", true, payload = p)
            assertEquals(p, Node.ovpnConf(t, "")!!.payload)
            val e = Node.ovpnThrough(Ovpn.clean(Node.ovpnForEngine(t)), 4321); assertTrue(e.lines().all { it.length < 250 }); assertTrue(e.contains("<ca>\nABC\n</ca>"))
        }
    }
    @Test fun loginFromTwoBoxes() {
        assertEquals("ali:p:w ", Node.login(" ali ", "p:w ")); assertEquals("ali:pw", Node.login("ali:pw", "")); assertEquals("ali", Node.login("ali", "")); assertEquals("", Node.login("", ""))
    }
    @Test fun payloadTypes() {
        // V2Ray: the same ones with /v2; SSH stays at /
        assertEquals(Node.OVPN_PAYLOADS.mapValues { it.value.replace("/ovpn", "/v2") }, Node.V2_PAYLOADS); assertEquals(Node.PAYLOADS.keys, Node.V2_PAYLOADS.keys)
        for (v in Node.V2_PAYLOADS.values) assertTrue(v, Regex("GET (ws://\\[host])?/v2 HTTP/1.1").containsMatchIn(v)); assertTrue(Node.PAYLOADS.values.none { "/v2" in it }); assertTrue(Node.CONNECTS.keys.none { "/v2" in it })
        val p = Node.OVPN_PAYLOADS; assertEquals(8, p.size); assertEquals("GET /ovpn HTTP/1.1[crlf]Host: [host][crlf]Upgrade: websocket[crlf][crlf]", p["Simple"])
        for (v in p.values) { assertTrue(v, v.contains("/ovpn") && v.endsWith("[crlf][crlf]")); val t = Payload.expand(v, "a.com", 443, "", 0)
            assertTrue(t, t.endsWith("\r\n\r\n") && t.contains("\r\nHost: a.com\r\n") && !t.contains("[")); assertEquals(if ("cdn-cgi" in v) 2 else 1, Payload.requests(v)) }
        assertEquals("GET ws://[host]/ovpn HTTP/1.1[crlf]Host: [host][crlf]Upgrade: websocket[crlf]Connection: Upgrade[crlf][crlf]", p["Full address"])
    }
    @Test fun engineGoesToOurPort() {
        val e = Node.ovpnThrough(Ovpn.clean(Node.ovpnForEngine(Node.ovpnWithWay(file, "ws", "a.com", 80, "", "", "", false))), 4321)
        assertEquals(1, Regex("(?m)^remote ").findAll(e).count()); assertTrue(e.contains("\nremote 127.0.0.1 4321\n")); assertTrue(e.contains("proto tcp-client")); assertTrue(e.contains("<ca>\nABC\n</ca>"))
        for (x in listOf("old.example", "connection", "proto udp", "exit-notify")) assertFalse(x, e.contains(x))
        assertTrue(OvpnWay.answers(0)); assertFalse(OvpnWay.answers(0x82)); assertFalse(OvpnWay.answers('H'.code))
    }
}
