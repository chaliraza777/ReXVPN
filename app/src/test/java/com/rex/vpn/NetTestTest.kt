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
        assertTrue(ToolsNet.verdict(true, "DE", "DE", ToolsNet.behind(listOf(Core.TUN_DNS), own), own).second.contains("No leak"))
    }
}
