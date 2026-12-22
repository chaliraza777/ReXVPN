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
        assertEquals(253, Node.DEFAULT_QLEN)
        assertEquals(400, Node.parse(slipnet("slipstream", "101"))!!.keep)   // SlipNet's 5000 is not the engine's value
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

    @Test fun openVpnLog() {
        assertEquals("OpenVPN: logging in", Ovpn.step("AUTH", "", ""))
        assertEquals("OpenVPN: tunnel ready · 10.8.0.2", Ovpn.step("CONNECTED", "SUCCESS", "10.8.0.2"))
        assertNull(Ovpn.step("ADD_ROUTES", "", ""))
        assertTrue(Ovpn.keepLine("TLS Error: TLS handshake failed"))
        assertFalse(Ovpn.keepLine("PUSH: Received control message: 'PUSH_REPLY,auth-token SESS_ID,ping-restart failed'"))
        assertFalse(Ovpn.keepLine("some detail nobody needs"))
    }
}
