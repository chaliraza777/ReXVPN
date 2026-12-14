package com.rex.vpn

import org.junit.Assert.assertEquals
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
}
