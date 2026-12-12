package com.rex.vpn

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * QA slice D (editor / import-export / locked): JVM-pure parts only.
 * android.util.Base64 / android.net.Uri paths (vmess/ss/wg/socks link codecs,
 * Lock.seal/open) are exercised in the sandbox harness with stubs, not here,
 * because the Gradle unit-test android.jar stubs throw "not mocked".
 */
class EditorLockQaTest {

    // ---- free Host / SNI validation (EditActivity save gate) ----
    @Test fun hostSniFreeForm() {
        for (ok in listOf("", "example.com", "a.b-c_d.example.org", "localhost", "x",
            "*.example.com", "example.com.", "host.example.com:8080", "[2001:db8::1]",
            "[2001:db8::1]:443", "xn--nxasmq6b.example", "123.45.67.89", "a_b"))
            assertTrue("should allow: $ok", validHostName(ok))
        for (bad in listOf("exa mple.com", "https://example.com", "example.com/path",
            "-bad.com", "bad-.com", "exam ple", "host:abc", "host:123456", "[::1",
            "user@example.com", "exam|ple.com", "*example.com", ".example.com"))
            assertFalse("should reject: $bad", validHostName(bad))
    }

    // ---- locked: rules / expiry / device binding (pure) ----
    @Test fun lockRules() {
        val o = JSONObject().put("root", true).put("hw", "AAAA-BBBB").put("exp", 1893456000000L)
            .put("snf", true).put("log", true).put("wifi", true).put("vm", true)
        val r = Lock.rules(o)
        assertTrue(r.contains("Server details hidden"))
        assertTrue(r.contains("Original app only"))
        assertTrue(r.contains("Locked to device"))
        assertTrue(r.contains("No rooted phones"))
        assertTrue(r.contains("No packet sniffers"))
        assertTrue(r.contains("Logs hidden"))
        assertTrue(r.contains("Mobile data only"))
        assertTrue(r.contains("No virtual / cloned apps"))
        assertEquals(listOf("Server details hidden", "Original app only"), Lock.rules(JSONObject()))
    }

    @Test fun lockExpiry() {
        assertFalse(Lock.expired(0, Long.MAX_VALUE))          // 0 = never
        assertFalse(Lock.expired(1000, 1000))                 // expires strictly after
        assertTrue(Lock.expired(1000, 1001))
    }

    @Test fun lockDeviceBinding() {
        assertTrue(Lock.hwMatches("", "AAAA-BBBB-CCCC-DDDD"))  // unbound
        assertTrue(Lock.hwMatches("AAAA-BBBB-CCCC-DDDD", "AAAA-BBBB-CCCC-DDDD"))
        assertTrue(Lock.hwMatches("aaaabbbbccccdddd", "AAAA-BBBB-CCCC-DDDD"))  // pasted without dashes/lowercase
        assertTrue(Lock.hwMatches("1111-2222, AAAA-BBBB-CCCC-DDDD", "AAAA-BBBB-CCCC-DDDD"))
        assertFalse(Lock.hwMatches("1111-2222-3333-4444", "AAAA-BBBB-CCCC-DDDD"))
        assertFalse(Lock.hwMatches("not-an-id", "AAAA-BBBB-CCCC-DDDD"))  // unusable list fails closed
    }

    @Test fun lockedBlobStaysSealedWhenNotVerified() {
        // Lock.verified is null until armed (and false on a re-signed build):
        // parse must keep only the blob + display name, never server details.
        if (Lock.verified == true) return
        val n = Node.parse("rext://AAAAbbbbCCCC#My%20Locked")
        assertNotNull(n)
        assertEquals("locked", n!!.type)
        assertTrue(n.locked)
        assertEquals("My Locked", n.name)
        assertEquals("", n.addr)
        assertEquals("", n.id)
        assertEquals("rext://AAAAbbbbCCCC", n.toLink())
    }

    // ---- SSH editor: payload decides WS, mode/port helpers ----
    @Test fun sshPayloadDecidesWs() {
        assertEquals("ssh", Node.sshModeWithPayload("ws", ""))
        assertEquals("ws", Node.sshModeWithPayload("ssh", "GET / [protocol][crlf][crlf]"))
        assertEquals("wstls", Node.sshModeWithPayload("tls", "GET / x"))
        assertEquals("proxytls", Node.sshModeWithPayload("wsproxytls", "  "))
        assertEquals(22, Node.sshDefaultPort("ssh"))
        assertEquals(80, Node.sshDefaultPort("ws"))
        assertEquals(443, Node.sshDefaultPort("wsproxytls"))
        assertTrue(Node.sshDefaultPayload("/ssh-ws", "cdn.example.com").contains("GET /ssh-ws "))
        assertTrue(Node.sshDefaultPayload("", "").contains("Host: [host]"))
    }

    @Test fun sshLinkRoundTripAllModes() {
        for (mode in Node.SSH_MODES.keys) {
            val n = Node()
            n.type = "ssh"; n.sshMode = mode; n.name = "QA $mode"
            n.addr = "ssh.example.com"; n.port = Node.sshDefaultPort(mode)
            n.id = "user:p:a:ss"                       // password may contain colons
            n.path = "/"; n.insecure = true; n.hostKey = "SHA256:abc"
            val (ws, tls, proxy) = Node.sshParts(mode)
            if (ws) { n.payload = " GET / [protocol][crlf]Host: [host][crlf][crlf] "; n.respStatus = "101 Switching Protocols"; n.respPos = "pre_request"; n.wsRaw = true }
            if (tls) n.sni = "free.sni.example.org"
            if (proxy) { n.proxyHost = "proxy.example.com"; n.proxyPort = 3128 }
            val m = Node.parse(n.toLink())
            assertNotNull(mode, m)
            assertEquals(mode, m!!.sshMode); assertEquals(n.name, m.name)
            assertEquals(n.addr, m.addr); assertEquals(n.port, m.port)
            assertEquals(n.id, m.id); assertEquals(n.payload, m.payload)
            assertEquals(n.sni, m.sni); assertEquals(n.proxyHost, m.proxyHost)
            assertEquals(n.proxyPort, m.proxyPort); assertEquals(n.insecure, m.insecure)
            assertEquals(n.hostKey, m.hostKey); assertEquals(n.respStatus, m.respStatus)
            assertEquals(n.respPos, m.respPos); assertEquals(n.wsRaw, m.wsRaw)
        }
    }

    // ---- UDP Custom editor line ----
    @Test fun udpLineRoundTrip() {
        val n = Node.parse("udpcustom://udp.example.com:36712@user:pass#QA%20UDP")
        assertNotNull(n)
        assertEquals("udp", n!!.type); assertEquals("udp.example.com", n.addr)
        assertEquals(36712, n.port); assertEquals("user:pass", n.id)
        val m = Node.parse(n.toLink())
        assertEquals(n.addr, m!!.addr); assertEquals(n.port, m.port); assertEquals(n.id, m.id)
        // editor line form (host:1-65535@user:pass) parses, range collapses to the panel port
        val r = Node.parseMany("udp.example.com:1-65535@user:pass").firstOrNull()
        assertNotNull(r); assertEquals(36712, r!!.port)
        assertTrue(Node.parseMany("not a config line").isEmpty())
    }
}
