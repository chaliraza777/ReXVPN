package com.rex.vpn

import org.junit.Assert.*
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

class NetTestTest {
    private val lo = InetAddress.getByName("127.0.0.1")
    private val t = NetTest(Way())

    @Test fun whatStandsInTheBox() {
        assertEquals("a.com" to 443, NetTest.split("https://a.com/x?y=1")); assertEquals("a.com" to 8080, NetTest.split(" http://u:p@a.com:8080/ ")); assertEquals("a.com" to null, NetTest.split("a.com"))
        assertEquals("1.2.3.4" to 53, NetTest.split("1.2.3.4:53")); assertEquals("2001:db8::1" to 80, NetTest.split("[2001:db8::1]:80")); assertEquals("2001:db8::1" to null, NetTest.split("2001:db8::1"))
        for (x in listOf("", "a b", "a.com:x", "a.com:99999", "https://")) assertNull(x, NetTest.split(x))
    }

    @Test fun ports() {
        val s = ServerSocket(0, 5, lo); assertEquals(Finding.OK, t.port(lo, s.localPort).state); s.close()
        val c = t.port(lo, s.localPort); assertEquals(Finding.BAD, c.state); assertTrue(c.help.contains("nothing listens"))
        val u = DatagramSocket(0, lo); assertEquals(Finding.WARN, t.udp(lo, u.localPort).state)
        thread(isDaemon = true) { val p = DatagramPacket(ByteArray(2000), 2000); while (true) { u.receive(p); assertEquals(1200, p.length); u.send(DatagramPacket(ByteArray(30), 30, p.socketAddress)) } }
        assertEquals(Finding.OK, t.udp(lo, u.localPort).state)
    }

    @Test fun http() {
        val s = ServerSocket(0, 5, lo); var say = "HTTP/1.1 301 Moved\r\nServer: nginx\r\nLocation: https://a.com/\r\n\r\n"
        thread(isDaemon = true) { while (true) s.accept().use { c -> val i = c.getInputStream(); val b = StringBuilder(); while (!b.endsWith("\r\n\r\n")) { val x = i.read(); if (x < 0) break; b.append(x.toChar()) }; c.getOutputStream().write(say.toByteArray()) } }
        val a = t.http("a.com", lo, s.localPort, false); assertEquals(Finding.OK, a.state); assertEquals("301 Moved · nginx · → https://a.com/", a.detail)
        say = "HTTP/1.1 521 x\r\n\r\n"; assertTrue(t.http("a.com", lo, s.localPort, false).help.contains("Cloudflare"))
        say = "SSH-2.0-x\r\n\r\n"; assertEquals(Finding.WARN, t.http("a.com", lo, s.localPort, false).state)
        say = "HTTP/1.1 200 OK\r\n\r\n"; val x = t.tls(lo, s.localPort, "a.com", { _, _ -> null }); assertEquals(1, x.size); assertEquals(Finding.BAD, x[0].state)
    }

    /** A DNSTT server as it is written: answers TXT questions with a client number and padding, everything else is "no such name". */
    @Test fun dnstt() {
        val u = DatagramSocket(0, lo); var mode = 0
        thread(isDaemon = true) { val b = ByteArray(2000); while (true) { val p = DatagramPacket(b, b.size); u.receive(p)
            val q = b.copyOf(p.length); var i = 12; val name = mutableListOf<String>()
            while (q[i].toInt() != 0) { name.add(String(q, i + 1, q[i].toInt())); i += q[i] + 1 }
            assertTrue(name.all { it.length <= 63 }); assertEquals(listOf("t", "example", "com"), name.takeLast(3)); assertEquals(16, q[i + 2].toInt())
            assertEquals(41, q[i + 7].toInt()); assertEquals(4096, (q[i + 8].toInt() and 255 shl 8) or (q[i + 9].toInt() and 255))
            val d = unbase32(name.dropLast(3).joinToString("")); var k = 8; while (k < d.size) { val n = (d[k].toInt() and 255) - 224; assertTrue(n in 0..31); k += n + 1 }; assertEquals(d.size, k)
            if (mode == 1 && d.size > 60) continue
            val r = q.copyOf(i + 5) + if (mode == 2) byteArrayOf() else byteArrayOf(0xC0.toByte(), 12, 0, 16, 0, 1, 0, 0, 0, 60, 0, 1, 0)
            r[2] = 0x84.toByte(); r[3] = if (mode == 2) 3 else 0; r[7] = if (mode == 2) 0 else 1; r[11] = 0; u.send(DatagramPacket(r, r.size, p.socketAddress)) } }
        val at = "127.0.0.1:" + u.localPort
        assertEquals("Works, long names too", t.dnstt(at, "t.example.com").detail); mode = 1; assertEquals(Finding.WARN, t.dnstt(at, "t.example.com").state)
        mode = 2; assertEquals("The name does not exist", t.dnstt(at, "t.example.com").detail)
    }
    private fun unbase32(s: String): ByteArray { val o = java.io.ByteArrayOutputStream(); var v = 0; var n = 0; for (c in s) { v = (v shl 5) or "abcdefghijklmnopqrstuvwxyz234567".indexOf(c); n += 5; if (n >= 8) { o.write(v shr (n - 8)); n -= 8; v = v and ((1 shl n) - 1) } }; return o.toByteArray() }

    @Test fun pingsAndMtu() {
        val l = NetTest.pings("PING\n64 bytes from 1: icmp_seq=1 ttl=5 time=10.4 ms\n64 bytes from 1: icmp_seq=3 ttl=5 time=20.0 ms\n", 4); assertEquals(listOf(10.4, null, 20.0, null), l)
        val s = NetTest.stats(l); assertEquals(listOf(15, 10, 20, 10, 50, 2), listOf(s.avg, s.min, s.max, s.jitter, s.loss, s.lost)); assertEquals(Finding.BAD, NetTest.verdict(s).state)
        assertEquals(Finding.BAD, NetTest.verdict(NetTest.stats(NetTest.pings("", 3))).state); assertEquals(Finding.OK, NetTest.verdict(NetTest.stats(listOf(9.0, 9.5))).state)
        assertEquals(1420, NetTest.mtu { it <= 1420 }); assertEquals(1500, NetTest.mtu { true }); assertEquals(-1, NetTest.mtu { false })
    }
    @Test fun answersAndReport() {
        val q = NetTest.query("a.com", 1, 7); val r = q + byteArrayOf(0xC0.toByte(), 12, 0, 1, 0, 1, 0, 0, 0, 9, 0, 4, 1, 2, 3, 4); r[7] = 1
        assertEquals("1.2.3.4", NetTest.address(r)); assertEquals("", NetTest.address(q)); assertEquals("", NetTest.address(r.copyOf(20)))
        assertEquals("h\n\n[x] Port: Closed · 5 ms\n     do it", NetTest.report(listOf("h"), listOf(Finding(Finding.BAD, "Port", "Closed", 5, "do it"))))
    }
    @Test fun dnsOfOpenVpnAndTheLeakTest() {
        val own = listOf("1.1.1.1", "1.0.0.1")
        assertEquals(own, Core.ovpnDns(listOf("8.8.8.8"), own, false, true)); assertEquals(own, Core.ovpnDns(listOf("10.8.0.1"), own, true, true)); assertEquals(own, Core.ovpnDns(listOf(), own, false, false))
        assertEquals(listOf("10.8.0.1"), Core.ovpnDns(listOf("10.8.0.1"), own, false, true)); assertEquals(listOf("8.8.8.8"), Core.ovpnDns(listOf("8.8.8.8"), own, true, false))
        assertEquals(own, ToolsNet.behind(listOf(Core.TUN_DNS), own)); assertEquals(listOf("9.9.9.9"), ToolsNet.behind(listOf("9.9.9.9"), own))
        assertTrue(ToolsNet.verdict(true, "8.8.8.8", "8.8.8.8", "", ToolsNet.behind(listOf(Core.TUN_DNS), own), own).second.contains("No leak"))
    }

    /** A small web server that keeps what it was asked. */
    private fun web(answer: (String) -> ByteArray): Pair<ServerSocket, MutableList<String>> { val s = ServerSocket(0, 50, lo); val got = java.util.Collections.synchronizedList(mutableListOf<String>())
        thread(isDaemon = true) { while (true) { val c = s.accept(); thread(isDaemon = true) { try { c.use { val i = c.getInputStream(); val b = StringBuilder(); while (!b.endsWith("\r\n\r\n")) { val x = i.read(); if (x < 0) break; b.append(x.toChar()) }; got.add(b.toString()); c.getOutputStream().write(answer(b.toString())); c.getOutputStream().flush(); if ("POST /__up" in b) while (i.read(ByteArray(65536)) >= 0) { } } } catch (e: Exception) { } } } }
        return s to got }

    @Test fun responseChecker() {
        val (s, got) = web { "HTTP/1.1 301 Moved\r\nServer: gws\r\nLocation: /x\r\n\r\nhello".toByteArray() }; val at = "127.0.0.1:" + s.localPort
        var r = t.respond("http://$at/a?b=1", "GET", "Host: custom.com\nX-Online-Host: b.com\nrubbish", null)
        assertEquals("HTTP/1.1 301 Moved", r[0].title); assertTrue(r[0].detail.contains("another address")); assertTrue(got[0].startsWith("GET /a?b=1 HTTP/1.1\r\nHost: custom.com\r\nX-Online-Host: b.com\r\n")); assertFalse(got[0].contains("rubbish"))
        assertEquals("Server: gws\nLocation: /x", r[2].more); assertEquals("and 5 bytes after them", r[2].detail)
        r = t.respond("a.com", "POST", "", Triple("u:p", "127.0.0.1", s.localPort)); assertTrue(got[1], got[1].startsWith("POST http://a.com/ HTTP/1.1\r\nHost: a.com\r\n")); assertTrue(got[1].contains("Proxy-Authorization: Basic dTpw\r\n") && got[1].contains("Content-Length: 0"))
        assertTrue(r.last().more.contains("•••") && !r.last().more.contains("dTpw"))
        t.respond("a.com:443", "CONNECT", "", Triple("", "127.0.0.1", s.localPort)); assertTrue(got[2], got[2].startsWith("CONNECT a.com:443 HTTP/1.1\r\nHost: a.com:443\r\n"))
        r = t.respond("https://a.com", "GET", "", Triple("", "127.0.0.1", s.localPort)); assertEquals("The proxy says no", r[0].title)
        assertEquals(Finding.BAD, t.respond("a b", "GET", "", null)[0].state); s.close(); val gone = ServerSocket(0, 5, lo).let { val p = it.localPort; it.close(); p }; assertEquals("No answer", t.respond("http://127.0.0.1:$gone", "GET", "", null)[0].title)
    }

    @Test fun manyPorts() {
        assertEquals(listOf(22, 80, 443, 444, 445), NetTest.portList("22, 80 443-445")); assertEquals(listOf<Int>(), NetTest.portList(" ")); for (x in listOf("a", "0", "70000", "9-3", "5-")) assertNull(x, NetTest.portList(x)); assertEquals(40, NetTest.portList("1-60000")!!.size)
        val s = ServerSocket(0, 5, lo); thread(isDaemon = true) { while (true) { val c = s.accept(); try { c.getOutputStream().write("SSH-2.0-Open\r\n".toByteArray()) } catch (e: Exception) { } } }
        val gone = ServerSocket(0, 5, lo).let { val p = it.localPort; it.close(); p }
        val f = t.ports(lo, listOf(s.localPort, gone)); assertEquals("1 of 2 open: " + s.localPort, f.detail); assertTrue(f.more, f.more.contains("OPEN · SSH-2.0-Open") && f.more.contains("$gone  closed"))
        assertEquals("Open · it says: SSH-2.0-Open", t.port(lo, s.localPort, hear = 1000).detail)
    }

    @Test fun recordsAndHops() {
        val q = NetTest.query("a.com", 15, 7); val p = byteArrayOf(0xC0.toByte(), 12); val r = q + p + byteArrayOf(0, 15, 0, 1, 0, 0, 0, 60, 0, 7, 0, 10, 2, 'm'.code.toByte(), 'x'.code.toByte()) + p + p + byteArrayOf(0, 16, 0, 1, 0, 0, 14, 16, 0, 3, 2, 'h'.code.toByte(), 'i'.code.toByte()); r[7] = 2
        assertEquals(listOf("MX  mx.a.com (10)  · 60 s", "TXT  hi  · 60 min"), NetTest.read(r)); assertEquals(1, NetTest.read(r.copyOf(r.size - 1)).size); NetTest.read(byteArrayOf(1))
        assertEquals("10.0.0.1" to false, NetTest.hop("PING x\nFrom 10.0.0.1: icmp_seq=1 Time to live exceeded")); assertEquals("1.1.1.1" to true, NetTest.hop("64 bytes from 1.1.1.1: icmp_seq=1 ttl=57 time=3 ms")); assertNull(NetTest.hop("PING x (1.1.1.1)\n1 packets transmitted"))
    }

    @Test fun lineSpeed() {
        val (s, got) = web { if ("GET" in it) "HTTP/1.1 200 OK\r\n\r\n".toByteArray() + ByteArray(1_000_000) else ByteArray(0) }
        val d = t.speed(true, 4_000_000, "127.0.0.1", s.localPort, false); assertTrue(d.second in 3_900_000..4_100_000 && d.first > 1); val u = t.speed(false, 4_000_000, "127.0.0.1", s.localPort, false); assertTrue("" + u, u.second in 3_900_000..4_100_000 && u.first > 1)
        assertTrue(got.any { it.startsWith("GET /__down?bytes=1000000 ") }); val gone = ServerSocket(0, 5, lo).let { val p = it.localPort; it.close(); p }; assertTrue(t.speed(true, 1000, "127.0.0.1", gone, false).first < 0)
    }

    @Test fun noLoginInTheReport() {
        val m = "Server: x\nSet-Cookie: a=1; b\nAuthorization: Basic abc\nX-Api-Key: k\nAccept: */*"
        val r = NetTest.report(listOf("h"), listOf(Finding(Finding.OK, "Headers", "", more = m)))
        for (x in listOf("a=1", "abc", "k\n")) assertFalse(x, r.contains(x)); assertTrue(r.contains("Set-Cookie: •••") && r.contains("Accept: */*") && r.contains("Server: x"))
    }

    @Test fun stopEndsItAtOnce() {
        val s = ServerSocket(0, 5, lo); val n = NetTest(Way()); thread(isDaemon = true) { Thread.sleep(400); n.cancel() }; val t0 = System.nanoTime()
        assertEquals("No answer", n.respond("http://127.0.0.1:${s.localPort}", "GET", "", null)[0].title); assertTrue((System.nanoTime() - t0) / 1e9 < 3); s.close()
    }
}
