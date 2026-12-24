package com.rex.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/** WireGuard server name, HTTP proxy DNS, SlipNet links, subscription saves, update download, OpenVPN log. */
class Dec22FixesTest {
    private fun wg() = Node.parse("wireguard://cHJpdg%3D%3D@vpn.example.com:51820?publickey=cHVi&address=10.66.0.2%2F32&mtu=1420#WG")!!
    private fun endpoint(n: Node) = n.outbound(false, false).getJSONObject("settings").getJSONArray("peers").getJSONObject(0).getString("endpoint")

    @Test fun wireGuardDialsTheIpFoundBeforeTheTunnel() {
        val n = wg()
        assertEquals("vpn.example.com:51820", endpoint(n))
        n.dialIp = "203.0.113.7"; assertEquals("203.0.113.7:51820", endpoint(n))
        n.dialIp = "2001:db8::7"; assertEquals("[2001:db8::7]:51820", endpoint(n))
        assertFalse(n.toLink().contains("2001")); assertEquals("vpn.example.com", Node.parse(n.toLink())!!.addr)   // never shared
    }

    @Test fun httpProxyCarriesTcpOnly() {
        assertTrue(Core.tcpOnly("http", 0))
        assertTrue(Core.tcpOnly("ssh", 4000)); assertTrue(Core.tcpOnly("socks", 4000))
        assertFalse(Core.tcpOnly("socks", 0)); assertFalse(Core.tcpOnly("wg", 0)); assertFalse(Core.tcpOnly("vless", 0)); assertFalse(Core.tcpOnly("udp", 4000))
    }

    /** The exact field layout the panel writes (SlipNet format 22). */
    private fun slipnet(t: String, ql: String) = "slipnet://" + Base64.getEncoder().encodeToString(
        "22|${t}_ssh|$t|vay.example.com|8.8.8.8:53:0|0|5000|bbr|1080|127.0.0.1|0|pub|user|pass|1|user|pass|22|0|192.0.2.1|0||udp|password||||0|443|||0||0|0||0||0|0|1080|0|txt|$ql|0|0|0|0|0|2|0|||8080||0|/|1||"
            .toByteArray())

    @Test fun slipnetQueryLengthAndKeepAlive() {
        val v = Node.parse(slipnet("vaydns", "253"))!!
        assertEquals(253, v.qlen); assertEquals("txt", v.rtype)
        assertEquals(253, Node.parse(v.toLink())!!.qlen)
        assertEquals(150, Node.parse(slipnet("vaydns", "150"))!!.qlen)
        assertEquals(0, Node.parse(slipnet("vaydns", "9999"))!!.qlen)   // not a length: the app's default
        assertEquals(200, Node.DEFAULT_QLEN)
        val l = v.toLink(); assertEquals(253, Node.parse(l.replace("ql=253", "ql=900"))!!.qlen); assertEquals(0, Node.parse(l.replace("ql=253", "ql=5"))!!.qlen)
        assertEquals(400, Node.parse(slipnet("slipstream", "101"))!!.keep)   // SlipNet's 5000 is not the engine's value
    }

    @Test fun configsAddedWhileStorageIsLockedJoinTheOldOnes() {
        val old = """[{"id":"a","link":"x"},{"id":"b","link":"y"}]"""
        val j = org.json.JSONArray(Store.joinSaved(old, """[{"id":"b","link":"new"},{"id":"c","link":"z"}]"""))
        assertEquals(listOf("a:x", "b:y", "c:z"), (0 until j.length()).map { j.getJSONObject(it).let { o -> o.getString("id") + ":" + o.getString("link") } })
        assertEquals(2, org.json.JSONArray(Store.joinSaved(old, "[]")).length())   // an empty list never replaces the saved one
        assertEquals(old, Store.joinSaved(old, null))
        assertEquals("""{"d":1}""", Store.joinSaved("""{"d":1}""", "{}"))
    }

    @Test fun workingConnectionIsNeverGivenUp() {
        assertFalse(deadLine(2, 0)); assertTrue(deadLine(3, 0))
        assertFalse(deadLine(9, 50_000))   // data still comes in
        assertEquals(0, frozenSecs(2000, 2100)); assertEquals(0, frozenSecs(2000, 8000)); assertEquals(58, frozenSecs(2000, 60_000))
        assertEquals(3_000L, againWait(3_000, 1)); assertEquals(10_000L, againWait(3_000, 11)); assertEquals(30_000L, againWait(3_000, 500))
    }

    @Test fun quicPinReaderAnswer() {
        val h = "ab".repeat(32)
        assertEquals(h to "", QuicPin.parse("PIN $h\n"))
        assertEquals("" to "no answer from the server", QuicPin.parse("ERR no answer from the server"))
        assertEquals("", QuicPin.parse("PIN zz").first); assertEquals("", QuicPin.parse("").first)
    }

    @Test fun refreshKeepsThePinTheAppRead() {
        val pin = "cd".repeat(32)
        for (l0 in listOf("hysteria2://u:p@a.example.com:443/?insecure=1#A", "vless://11111111-1111-1111-1111-111111111111@a.example.com:443?security=tls&allowInsecure=1&type=tcp#A")) {
            val panel = Node.parse(l0)!!.toLink()
            val saved = Node.parse(l0)!!.also { it.pcs = pin }.toLink()
            assertTrue(saved != panel)
            assertEquals(listOf(saved), Store.keepPins(listOf(saved), listOf(panel)))   // same config: nothing changed
            val moved = Node.parse(l0)!!.also { it.port = 8443 }.toLink()
            assertEquals(listOf(moved), Store.keepPins(listOf(saved), listOf(moved)))   // really changed: the new one
        }
    }

    /** A server that went silent: cutting the SSH connection frees whatever waits on it, at once. */
    @Test fun sshConnectionCanBeCutAtOnce() {
        val srv = java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
        val held = java.util.concurrent.CopyOnWriteArrayList<java.net.Socket>()
        Thread { try { val s = srv.accept(); held.add(s); s.getOutputStream().write("SSH-2.0-x\r\n".toByteArray()) } catch (e: Exception) { } }.apply { isDaemon = true; start() }
        val n = Node(); n.type = "ssh"; n.sshMode = "ssh"; n.addr = "127.0.0.1"; n.port = srv.localPort; n.id = "u:p"
        val f = LayeredSocketFactory(n, quiet = true)
        val s = f.createSocket("127.0.0.1", srv.localPort)
        val stuck = Thread { try { val o = s.getOutputStream(); val b = ByteArray(1 shl 20); while (true) o.write(b) } catch (e: Exception) { } }.apply { isDaemon = true; start() }
        Thread.sleep(400); assertTrue(stuck.isAlive)   // nobody reads: the write waits
        f.cut(); stuck.join(3000)
        assertFalse(stuck.isAlive)
        srv.close(); held.forEach { it.close() }
    }

    /** The proxy's "200" and the website's first bytes come in one packet: nothing may be lost. */
    @Test fun httpProxyKeepsTheFirstBytes() {
        val srv = java.net.ServerSocket(0, 5, java.net.InetAddress.getByName("127.0.0.1"))
        val asked = java.util.concurrent.LinkedBlockingQueue<String>()
        Thread { try { while (true) srv.accept().use { s ->
            val sb = StringBuilder(); val i = s.getInputStream()
            while (!sb.endsWith("\r\n\r\n")) sb.append(i.read().toChar())
            asked.add(sb.toString())
            s.getOutputStream().write((if (sb.contains("Basic " + Base64.getEncoder().encodeToString("u:p:x".toByteArray()))) "HTTP/1.1 200 OK\r\nX: y\r\n\r\nfirst bytes" else "HTTP/1.1 407 Proxy Authentication Required\r\n\r\n").toByteArray())
        } } catch (e: Exception) { } }.apply { isDaemon = true; start() }
        val c = HttpHelper.dial("127.0.0.1", srv.localPort, "u:p:x", "example.com", 443)
        assertEquals("first bytes", String(c.inp.readBytes()))
        assertTrue(asked.poll()!!.startsWith("CONNECT example.com:443 HTTP/1.1\r\n"))
        c.close()
        val why = try { HttpHelper.dial("127.0.0.1", srv.localPort, "u:bad", "2001:db8::1", 443); "" } catch (e: Exception) { e.message ?: "" }
        assertTrue(AuthFail.isAuth(why))
        assertTrue(asked.poll()!!.contains("Host: [2001:db8::1]:443\r\n"))
        srv.close()
        assertTrue(Helper.needs(Node.parse("http://u:p@a.example.com:80#H")!!)); assertFalse(Helper.needs(Node.parse("https://u:p@a.example.com:443#H")!!))
    }

    @Test fun oldSubscriptionDownloadIsNotSaved() {
        assertNull(SubSync.saveProblem("https://a/1", "https://a/1"))
        assertTrue(SubSync.saveProblem("https://a/1", "https://a/2")!!.contains("link was changed"))
        assertTrue(SubSync.saveProblem("https://a/1", null)!!.contains("removed"))
    }

    @Test fun updateFileNameAndResume() {
        assertEquals("ReXVPN-1.0.31.apk", Installer.fileName("https://github.com/x/y/releases/download/v1/ReXVPN-1.0.31.apk?a=1"))
        assertEquals("ReXVPN-update.apk", Installer.fileName("https://github.com/x/y/"))
        assertEquals(200L, Installer.rangeTotal("bytes 100-199/200", 100))
        assertEquals(-1L, Installer.rangeTotal("bytes 0-199/200", 100))   // the piece does not fit: start again
        assertEquals(-1L, Installer.rangeTotal(null, 100))
    }

    @Test fun updateDigestFromGitHub() {
        val h = "ab".repeat(32)
        fun rel(d: String) = org.json.JSONObject("""{"assets":[{"name":"a.apk","browser_download_url":"https://github.com/chaliraza777/ReXVPN/releases/download/v1/a.apk","digest":"$d"}]}""")
        assertEquals(h, Update.shaOf(rel("sha256:$h")))
        assertEquals("", Update.shaOf(rel("sha256:zz"))); assertEquals("", Update.shaOf(rel("")))
    }

    @Test fun tapOnTheRunningConfigDoesNothing() {
        assertTrue(Core.alreadyRunning(Core.ON, "a", "l", "a", "a", "l"))
        assertTrue(Core.alreadyRunning(Core.CONNECTING, "a", "l", "a", "a", "l"))
        assertTrue(Core.alreadyRunning(Core.CONNECTING, "", "", "b", "b", "l"))    // switching to b, tapped again
        assertFalse(Core.alreadyRunning(Core.ON, "a", "l", "a", "b", "l"))
        assertFalse(Core.alreadyRunning(Core.ON, "a", "l", "a", "a", "edited"))    // edited: a tap applies it
        assertFalse(Core.alreadyRunning(Core.ON, "a", "l", "b", "b", "l"))         // chosen but not running
        assertFalse(Core.alreadyRunning(Core.OFF, "", "", "a", "a", "l"))
    }

    @Test fun engineColourCodesAreRemoved() {
        assertEquals(" WARN hello", Core.plain("\u001B[33m WARN\u001B[0m hello"))
        assertEquals("[33m stays when it is not a colour code", Core.plain("[33m stays when it is not a colour code"))
    }

    @Test fun capsuleChipFitsBesideTheGameButton() {
        for (w in 320..480) {
            val right = CapsuleGeo.stackLeft(w) + CapsuleGeo.stackWidth(w) + CapsuleGeo.chipExtra(w)
            assertTrue("$w", right <= CapsuleGeo.capsuleWidth(w) - CapsuleGeo.segWidth(w) - CapsuleGeo.gameSize(w) || CapsuleGeo.chipExtra(w) == 0.0)
        }
        assertTrue(CapsuleGeo.badgeMax(412) >= 67)   // SSH-SLIPSTREAM in full on a normal phone
    }

    @Test fun openVpnIsNotRestartedAfterUnlock() {
        assertEquals(1, ovpnAfterWake(2_000, rx = 50, tx = 0))          // it answers: leave it alone
        assertEquals(0, ovpnAfterWake(9_000, rx = 0, tx = 80))          // still waiting
        assertEquals(2, ovpnAfterWake(16_000, rx = 0, tx = 80))         // sent, no answer: dead
        assertEquals(0, ovpnAfterWake(16_000, rx = 0, tx = 0))
        assertEquals(1, ovpnAfterWake(41_000, rx = 0, tx = 0))          // idle
        assertEquals(1, ovpnAfterWake(1_000, rx = -500, tx = -9))       // reconnected by itself
    }

    @Test fun onlyRealNetworkChangesReconnect() {
        val a = setOf("192.168.1.5")
        assertFalse(NetRule.changed("", setOf(), "1 wlan0", a))
        assertFalse(NetRule.changed("1 wlan0", a, "1 wlan0", a + "2001:db8::1"))                       // IPv6 arrived later
        assertFalse(NetRule.changed("1 wlan0", a + "2001:db8::1", "1 wlan0", a + "2001:db8::1" + "2001:db8::2"))
        assertTrue(NetRule.changed("1 wlan0", a, "1 wlan0", setOf("192.168.1.9")))                     // new IPv4
        assertTrue(NetRule.changed("1 wlan0", a, "2 rmnet0", a))
        assertTrue(NetRule.changed("1 rmnet0", setOf("2001:db8::1"), "1 rmnet0", setOf("2001:db8:1::1")))
    }

    /** A small SOCKS5 server: keeps the request, answers after the client has finished sending. */
    @Test fun socks5SendsNamesAndSurvivesHalfClose() {
        val srv = java.net.ServerSocket(0, 5, java.net.InetAddress.getByName("127.0.0.1"))
        val seen = java.util.concurrent.LinkedBlockingQueue<List<Int>>()
        Thread {
            repeat(2) {
                srv.accept().use { s ->
                    val i = s.getInputStream(); val o = s.getOutputStream()
                    repeat(4) { i.read() }; o.write(byteArrayOf(5, 2))
                    i.read(); repeat(i.read()) { i.read() }; repeat(i.read()) { i.read() }; o.write(byteArrayOf(1, 0))
                    repeat(3) { i.read() }
                    val t = i.read(); val len = if (t == 1) 4 else i.read()
                    val d = List(len) { i.read() }; i.read(); i.read()
                    seen.add(listOf(t) + d)
                    o.write(byteArrayOf(5, 0, 0, 1, 0, 0, 0, 0, 0, 0)); o.flush()
                    while (i.read() >= 0) { }          // until the client says "finished sending"
                    o.write("late answer".toByteArray()); o.flush()
                }
            }
        }.apply { isDaemon = true }.start()
        for ((host, type) in listOf("no-such-name.invalid" to 3, "10.1.2.3" to 1)) {
            val c = SocksHelper.dial("127.0.0.1", srv.localPort, "u", "p", host, 443)
            assertEquals(type, seen.poll(5, java.util.concurrent.TimeUnit.SECONDS)!!.first())   // names go to the server, never looked up here
            c.out.write("hi".toByteArray()); c.out.close()
            assertEquals("late answer", String(c.inp.readBytes()))
            c.close()
        }
        srv.close()
    }

    @Test fun udpRelayForgetsFinishedFlows() {
        val relay = UdpRelay { UdpGwClient(java.io.PipedInputStream(java.io.PipedOutputStream()), java.io.ByteArrayOutputStream(), { _, _, _, _ -> }) }
        val (sock, port) = relay.associate()!!
        java.net.DatagramSocket().use { u ->
            for (p in 1..5) { val d = byteArrayOf(0, 0, 0, 1, 9, 9, 9, 9, 0, p.toByte(), 1)
                u.send(java.net.DatagramPacket(d, d.size, java.net.InetAddress.getByName("127.0.0.1"), port)) }
            val t0 = System.currentTimeMillis(); while (relay.flows() < 5 && System.currentTimeMillis() - t0 < 3000) Thread.sleep(20)
            assertEquals(5, relay.flows())
        }
        sock.close()
        val t0 = System.currentTimeMillis(); while (relay.flows() > 0 && System.currentTimeMillis() - t0 < 3000) Thread.sleep(20)
        assertEquals(0, relay.flows())
        relay.stop()
    }

    @Test fun openVpnLog() {
        assertEquals("OpenVPN: logging in", Ovpn.step("AUTH", "", ""))
        assertEquals("OpenVPN: tunnel ready · 10.8.0.2", Ovpn.step("CONNECTED", "SUCCESS", "10.8.0.2"))
        assertNull(Ovpn.step("ADD_ROUTES", "", ""))
        assertTrue(Ovpn.keepLine("TLS Error: TLS handshake failed"))
        assertFalse(Ovpn.keepLine("PUSH: Received control message: 'PUSH_REPLY,auth-token SESS_ID,ping-restart failed'"))
        assertFalse(Ovpn.keepLine("some detail nobody needs"))
    }
}
