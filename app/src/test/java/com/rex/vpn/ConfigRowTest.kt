package com.rex.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Step 4: NekoBox-style config row — protocol label and ↑/↓ usage persistence. */
class ConfigRowTest {
    private fun node(type: String, net: String = "tcp", sec: String = "none"): Node =
        Node().apply { this.type = type; this.net = net; this.sec = sec }

    @Test fun protoLabels() {
        assertEquals("VLESS TCP TLS", RowStyle.protoLabel(node("vless", "tcp", "tls")))
        assertEquals("VLESS WS TLS", RowStyle.protoLabel(node("vless", "ws", "tls")))
        assertEquals("VLESS TCP REALITY", RowStyle.protoLabel(node("vless", "tcp", "reality")))
        assertEquals("VMESS GRPC TLS", RowStyle.protoLabel(node("vmess", "grpc", "tls")))
        assertEquals("TROJAN TCP TLS", RowStyle.protoLabel(node("trojan", "tcp", "tls")))
        assertEquals("SHADOWSOCKS TCP", RowStyle.protoLabel(node("ss")))
        assertEquals("HYSTERIA2", RowStyle.protoLabel(node("hy2")))
        assertEquals("WIREGUARD", RowStyle.protoLabel(node("wg")))
        assertEquals("SSH WS TLS", RowStyle.protoLabel(node("ssh").apply { sshMode = "wstls" }))
        assertEquals("SSH WS PROXY TLS", RowStyle.protoLabel(node("ssh").apply { sshMode = "wsproxytls" }))
        assertEquals("", RowStyle.protoLabel(null))
    }

    @Test fun usageSplitRoundTrip() {
        val p = Profile("1", "default", "vless://x", 42, used = 3000, usedUp = 1000, usedDown = 2000)
        val back = Store.decodeProfiles(Store.encodeProfiles(listOf(p)))[0]
        assertEquals(3000L, back.used)
        assertEquals(1000L, back.usedUp)
        assertEquals(2000L, back.usedDown)
    }

    @Test fun legacyProfileHasTotalOnly() {
        // saves from before the split: total present, up/down absent -> 0, never invented
        val back = Store.decodeProfiles("""[{"id":"1","g":"default","link":"vless://x","ping":9,"used":777}]""")[0]
        assertEquals(777L, back.used)
        assertEquals(0L, back.usedUp)
        assertEquals(0L, back.usedDown)
    }

    @Test fun addrAndCredLines() {
        val ssh = Node().apply { type = "ssh"; addr = "vpn.example.com"; port = 443; id = "user1:pass1" }
        assertEquals("vpn.example.com:443", RowStyle.addrLine(ssh))
        assertEquals("user1:pass1", RowStyle.credLine(ssh))
        val vless = Node().apply { type = "vless"; addr = "1.2.3.4"; port = 8443; id = "uuid-here" }
        assertEquals("1.2.3.4:8443", RowStyle.addrLine(vless))
        assertEquals("", RowStyle.credLine(vless))          // UUID is not user:pass
        val trojan = Node().apply { type = "trojan"; addr = "h.example.com"; port = 443; id = "onlypass" }
        assertEquals("", RowStyle.credLine(trojan))
        val locked = Node().apply { type = "ssh"; addr = "h"; port = 443; id = "u:p"; lockBlob = "rexv://x" }
        assertEquals("", RowStyle.addrLine(locked))          // sealed: nothing revealed
        assertEquals("", RowStyle.credLine(locked))
        assertEquals("", RowStyle.addrLine(null)); assertEquals("", RowStyle.credLine(null))
        val dns = Node().apply { type = "dnstt"; ns = "t.example.com"; port = 53; id = "u:p" }
        assertEquals("t.example.com:53", RowStyle.addrLine(dns))
        assertEquals("u:p", RowStyle.credLine(dns))
    }

    @Test fun compactMetrics() {
        assertEquals(30, RowStyle.FLAG_DP); assertEquals(30, RowStyle.ICON_DP)
        assertTrue(RowStyle.PING_SP < 12.5f && RowStyle.USAGE_SP < 10.5f)
    }
}
