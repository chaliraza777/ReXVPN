package com.rex.vpn

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.Socket

/** The phone-internal ports have a login, the data counters a file of their own, and the Switch list slides. */
class Dec24Test {
    private fun hello(user: String, pass: String) =
        byteArrayOf(5, 1, 2, 1, user.length.toByte()) + user.toByteArray() + byteArrayOf(pass.length.toByte()) + pass.toByteArray()

    @Test fun onlyThisAppMayUseTheLocalPort() {
        val o = ByteArrayOutputStream()
        assertTrue(LocalLogin.accept(ByteArrayInputStream(hello(LocalLogin.user, LocalLogin.pass)), o))
        assertArrayEquals(byteArrayOf(5, 2, 1, 0), o.toByteArray())
        val bad = ByteArrayOutputStream()
        assertFalse(LocalLogin.accept(ByteArrayInputStream(hello(LocalLogin.user, "guess")), bad))
        assertArrayEquals(byteArrayOf(5, 2, 1, 1), bad.toByteArray())
        val none = ByteArrayOutputStream()   // a program that offers no login
        assertFalse(LocalLogin.accept(ByteArrayInputStream(byteArrayOf(5, 1, 0)), none))
        assertArrayEquals(byteArrayOf(5, 0xFF.toByte()), none.toByteArray())
        assertFalse(LocalLogin.accept(ByteArrayInputStream(byteArrayOf(5, 1, 2, 1, 3, 'r'.code.toByte())), ByteArrayOutputStream()))   // cut off
        assertFalse(LocalLogin.accept(ByteArrayInputStream("GET / HTTP/1.1".toByteArray()), ByteArrayOutputStream()))
        assertEquals(36, LocalLogin.pass.length)
    }

    @Test fun aRealConnectionThroughTheLocalPort() {
        val far = java.net.ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        Thread { while (true) { val c = try { far.accept() } catch (e: Exception) { break }; Thread { c.use { it.getInputStream().copyTo(it.getOutputStream()) } }.start() } }.apply { isDaemon = true }.start()
        val socks = SshSocks({ null }, openTcp = { _, p -> val c = Socket("127.0.0.1", p); TcpConn(c.getInputStream(), c.getOutputStream()) { c.close() } })
        socks.start()
        val c = SocksHelper.dial("127.0.0.1", socks.port, LocalLogin.user, LocalLogin.pass, "127.0.0.1", far.localPort)
        c.out.write("hello".toByteArray()); c.out.flush()
        val b = ByteArray(5); var n = 0; while (n < 5) { val k = c.inp.read(b, n, 5 - n); if (k < 0) break; n += k }
        assertEquals("hello", String(b)); c.close()
        for (pw in listOf("", "wrong")) {
            val ok = try { SocksHelper.dial("127.0.0.1", socks.port, if (pw.isEmpty()) "" else LocalLogin.user, pw, "127.0.0.1", far.localPort).close(); true } catch (e: Exception) { false }
            assertFalse("login '$pw' must not pass", ok)
        }
        socks.stop(); far.close()
    }

    @Test fun theEnginesKnowTheLogin() {
        val n = Node(); n.type = "ssh"; n.addr = "vpn.example.com"; n.port = 443; n.id = "u:p"
        val s = n.outbound(false, false, 4000).getJSONObject("settings")
        assertEquals(LocalLogin.user, s.getString("user")); assertEquals(LocalLogin.pass, s.getString("pass"))
        n.type = "udp"
        val h = UdpCustom.configJson(n, "1.2.3.4", 4001, 50, 10, false).getJSONObject("socks5")
        assertEquals(LocalLogin.user, h.getString("user")); assertEquals(LocalLogin.pass, h.getString("password"))
    }

    @Test fun hotspotPortsAreOnlyForTheHotspot() {
        fun num(a: String) = a.split('.').fold(0L) { x, y -> x * 256 + y.toLong() }
        fun outside(a: String) = Core.OUTSIDE.any { val (net, bits) = it.split('/'); val m = (0xFFFFFFFFL shl (32 - bits.toInt())) and 0xFFFFFFFFL; num(a) and m == num(net) and m }
        for (a in listOf("192.168.43.17", "192.168.0.1", "10.42.0.9", "172.16.0.1", "172.31.255.254", "127.0.0.1", "169.254.3.3")) assertFalse(a, outside(a))
        for (a in listOf("8.8.8.8", "100.64.3.4", "172.32.0.1", "172.15.9.9", "192.167.1.1", "192.169.1.1", "11.0.0.1", "9.255.1.1", "223.5.5.5", "126.1.1.1", "128.0.0.1")) assertTrue(a, outside(a))
    }

    @Test fun dataCountersKeepTheirNumbers() {
        val a = Store.decodeAdded(Store.encodeAdded(mapOf("x" to (5L to 7L), "gone" to (1L to 1L))))
        assertEquals(5L to 7L, a["x"])
        val l = Store.withAdded(mutableListOf(Profile("x", "default", "l", used = 100, usedUp = 40, usedDown = 60), Profile("y", "default", "l")), a)
        assertEquals(112L, l[0].used); assertEquals(47L, l[0].usedUp); assertEquals(65L, l[0].usedDown); assertEquals(0L, l[1].used)
        assertTrue(Store.decodeAdded("").isEmpty()); assertTrue(Store.decodeAdded("broken").isEmpty())
        assertEquals(0L to 0L, Store.decodeAdded("{\"x\":[-4,\"a\"]}")["x"])
    }

    @Test fun theConnectionTimeIsNeverCut() {
        assertEquals(1f, CapsuleGeo.wordScale(150, 72f, 46f, 25), 0f)
        val s = CapsuleGeo.wordScale(130, 72f, 46f, 25)
        assertTrue(s < 1f && 72f * s + 46f + 25 <= 130.01f)
        assertEquals(0.7f, CapsuleGeo.wordScale(100, 72f, 46f, 25), 0f); assertEquals(0.8f, CapsuleGeo.timeScale(0.7f), 0f); assertEquals(1f, CapsuleGeo.timeScale(0.9f), 0f)
    }

    @Test fun switchSheetHeightWhileSliding() {
        assertEquals(224, switchPageHeight(2, 100, 110, 24, 900))
        assertEquals(900, switchPageHeight(500, 100, 110, 24, 900))
        assertEquals(110, switchPageHeight(0, 100, 110, 24, 900))
        assertEquals(900, switchPageHeight(Int.MAX_VALUE, 1000, 110, 24, 900))
        assertEquals(200, switchBetween(200, 800, 0f)); assertEquals(500, switchBetween(200, 800, 0.5f)); assertEquals(800, switchBetween(200, 800, 1f))
        assertEquals(500, switchBetween(800, 200, 0.5f))
    }

    @Test fun everyIconCanBeRead() {
        for ((k, v) in Ico.SHAPES) for (d in listOf(v.first, v.second)) {
            if (d.isEmpty()) continue
            val n = androidx.core.graphics.PathParser.createNodesFromPathData(d)
            assertNotNull(k, n)
            assertEquals("$k: $d", d.count { it.isLetter() }, n!!.size)
        }
    }

    /** Text on its soft ground must be easy to read, in both themes. */
    @Test fun coloursAreReadable() {
        fun lum(c: Int): Double { fun ch(v: Int): Double { val x = v / 255.0; return if (x <= 0.03928) x / 12.92 else Math.pow((x + 0.055) / 1.055, 2.4) }
            return 0.2126 * ch(c shr 16 and 255) + 0.7152 * ch(c shr 8 and 255) + 0.0722 * ch(c and 255) }
        fun contrast(a: Int, b: Int): Double { val x = lum(a); val y = lum(b); return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05) }
        val was = C.light
        for (l in listOf(true, false)) {
            C.set(l)
            for ((n, c) in mapOf("accent" to C.accent, "green" to C.green, "gold" to C.gold, "red" to C.red, "blue" to C.blue, "amber" to C.amber, "coral" to C.coral, "muted" to C.muted)) {
                assertTrue("$n on its box, light=$l: " + contrast(c, C.soft(c)), contrast(c, C.soft(c)) >= 4.5)
                for (g in listOf(C.bg, C.card, C.row, C.sel, C.sheet)) assertTrue("$n on a page, light=$l: " + contrast(c, g), contrast(c, g) >= 4.5)
            }
            assertTrue(contrast(C.onAccent, C.fill) >= 4.5)
        }
        C.set(was)
    }

    @Test fun textIsCompactButReadable() {
        assertEquals(9.5f, compact(9.5f), 0f); assertEquals(11f, compact(11f), 0f)
        assertEquals(14f, compact(15f), 0.01f); assertEquals(17f, compact(19f), 0.01f)
        var last = 0f; for (i in 8..24) { val v = compact(i.toFloat()); assertTrue(v > last && v <= i); last = v }
    }

    @Test fun oneLogoForEachState() {
        assertEquals(StatusLook.ON, StatusLook.of(true, true, false, "Connected"))
        assertEquals(StatusLook.GAME, StatusLook.of(true, true, true, "Connected"))
        assertEquals(StatusLook.LOST, StatusLook.of(true, false, true, "Connected"))
        assertEquals(StatusLook.LOST, StatusLook.of(false, false, false, "Waiting for internet…"))
        assertEquals(StatusLook.AGAIN, StatusLook.of(false, true, false, "Reconnecting… (try 2)"))
        assertEquals(StatusLook.WAIT, StatusLook.of(false, true, true, "Connecting…"))
        assertEquals(5, StatusLook.values().map { it.icon }.toSet().size)
    }

    @Test fun sshWindowFitsThePhone() {
        assertEquals(4 shl 20, sshWindow(128L shl 20)); assertEquals(8 shl 20, sshWindow(256L shl 20)); assertEquals(8 shl 20, sshWindow(512L shl 20))
    }

    /** A reinstalled server: its new key joins the old one; a key in the config itself is the only one that counts there. */
    @Test fun newKeyOfAServer() {
        val a = "SHA256:aaa"; val b = "SHA256:bbb"
        assertTrue(PinningHostKeyRepository.known("", a, a)); assertFalse(PinningHostKeyRepository.known("", a, b)); assertFalse(PinningHostKeyRepository.known(a, "", b))
        val s = PinningHostKeyRepository.with(a, b); assertEquals("$a $b", s)
        assertTrue(PinningHostKeyRepository.known("", s, a)); assertTrue(PinningHostKeyRepository.known("", s, b)); assertTrue(PinningHostKeyRepository.known("aaa=", b, a)); assertFalse(PinningHostKeyRepository.known(a, s, b))
        assertEquals(s, PinningHostKeyRepository.with(s, b)); assertEquals(b, PinningHostKeyRepository.with("", b)); assertFalse(PinningHostKeyRepository.known("", "", b))
    }

    /** Nobody uses UDP: the udpgw connection ends (it kept the radio awake), and the next packet opens a new one. */
    @Test fun udpgwEndsWhenNobodyUsesIt() {
        val opened = java.util.concurrent.atomic.AtomicInteger(); val ended = java.util.concurrent.atomic.AtomicInteger()
        val r = UdpRelay(300) { opened.incrementAndGet()
            UdpGwClient(java.io.PipedInputStream(java.io.PipedOutputStream()), java.io.ByteArrayOutputStream(), { _, _, _, _ -> }, { ended.incrementAndGet() }, 100) .also { c -> c.start() } }
        val a = r.associate()!!; Thread.sleep(900)
        assertEquals("in use: it stays", 0, ended.get())
        a.first.close(); Thread.sleep(1500)
        assertEquals("not used: it ends", 1, ended.get())
        assertNotNull(r.associate()); assertEquals(2, opened.get()); r.stop()
    }

    /** A server that is gone: writing to it waits for minutes. Stop (and the reconnect after it) must not. */
    @Test fun stopNeverWaitsForADeadServer() {
        val stuck = java.util.concurrent.CountDownLatch(1); val asked = java.util.concurrent.CountDownLatch(1)
        val out = object : java.io.OutputStream() {
            override fun write(b: Int) {}
            override fun close() { asked.countDown(); stuck.await() }
        }
        val silent = object : java.io.InputStream() { override fun read(): Int { stuck.await(); return -1 } }
        val r = UdpRelay { UdpGwClient(silent, out, { _, _, _, _ -> }).also { it.start() } }
        assertNotNull(r.associate())
        val t0 = System.nanoTime(); r.stop(); val ms = (System.nanoTime() - t0) / 1_000_000
        assertTrue("it was closed", asked.await(1, java.util.concurrent.TimeUnit.SECONDS)); assertTrue("stop took $ms ms", ms < 3000)
        val t1 = System.nanoTime(); atMost(200) { stuck.await() }; assertTrue((System.nanoTime() - t1) / 1_000_000 < 3000)
        var done = false; atMost(5000) { done = true }; assertTrue(done)
        stuck.countDown()
    }

    /** SSH and the DNS tunnels: the phone's DNS server is inside the VPN, all others keep the servers from Settings. */
    @Test fun dnsServerInsideTheVpn() {
        val g = listOf("8.8.8.8", "8.8.4.4")
        for (t in listOf("ssh", "dnstt", "vay", "slip", "socks", "http", "v2dns")) assertEquals(listOf(Core.TUN_DNS), Core.tunDns(t, g))
        for (t in listOf("vless", "vmess", "trojan", "ss", "hy2", "wg", "udp", "ovpn")) assertEquals(g, Core.tunDns(t, g))
        val r = Core.tunDnsRules()
        assertEquals("dns-out", r[0].getString("outboundTag")); assertEquals("tcp", r[0].getString("network")); assertEquals("53", r[0].getString("port"))
        assertEquals("block", r[1].getString("outboundTag")); assertFalse(r[1].has("port"))
        for (x in r) assertEquals(Core.TUN_DNS, x.getJSONArray("ip").getString(0))
    }

    @Test fun linesOfTheSshEngine() {
        val (w, b) = SshEngine.split("READY NDMyMQ=="); assertEquals("READY", w); assertEquals("4321", String(b))
        assertEquals("END", SshEngine.split("END").first); assertEquals(0, SshEngine.split("SAYS ???").second.size)
        assertEquals("the server closed the connection", SshEngine.clean("ssh: handshake failed: EOF"))
        assertEquals("connection reset by peer", SshEngine.clean("ssh: handshake failed: read tcp 10.0.0.2:4000->1.2.3.4:22: connection reset by peer"))
        assertEquals("SSH speed: 170 Mbps · line 101 ms · window 4.0 MB", SshEngine.topLine("170 4096 101")); assertNull(SshEngine.topLine("x"))
        assertTrue(AuthFail.isAuth("Auth fail"))   // what the engine says for a wrong login
    }

    @Test fun streamLinesAreNotForTheLog() {
        for (l in listOf("2026/12/25 19:04:30 begin stream be559648:115", "2026/12/25 19:04:47 end stream be559648:91",
            "2026/12/25 19:04:47 stream be559648:125 copy stream\u2190local: writeto tcp 127.0.0.1:34585->127.0.0.1:55640: read: connection reset"))
            assertTrue(l, DnsSsh.STREAM.containsMatchIn(l))
        for (l in listOf("begin session 1922f2da", "effective MTU 129", "handling stream error")) assertFalse(l, DnsSsh.STREAM.containsMatchIn(l))
    }
}
