package com.rex.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

/**
 * NetMod-style SSH log lines (SshLog): exact wording, real-value formatting, and the
 * masking rules — passwords never appear, locked payloads are never logged.
 */
class SshLogTest {

    // ---- frame lines ----

    @Test
    fun usingConfigShowsNameAddressProtocol() {
        assertEquals(
            "Using config My Server, address ssh.example.com:443, protocol ssh",
            SshLog.usingConfig("My Server", "ssh.example.com", 443, "ssh", locked = false)
        )
        assertEquals(
            "Using config My Server, address [2001:db8::1]:22, protocol ssh",
            SshLog.usingConfig("My Server", "2001:db8::1", 22, "ssh", locked = false)
        )
    }

    @Test
    fun usingConfigHidesAddressWhenLocked() {
        val line = SshLog.usingConfig("My Server", "ssh.example.com", 443, "ssh", locked = true)
        assertEquals("Using config My Server, address •••, protocol ssh", line)
        assertFalse(line.contains("ssh.example.com"))
    }

    @Test
    fun dnsLines() {
        assertEquals(
            "DNS resolution of outbound connection via (1.1.1.1, 1.0.0.1)",
            SshLog.dnsResolution(listOf("1.1.1.1", "1.0.0.1"))
        )
        assertEquals("Using custom DNS [8.8.8.8, 8.8.4.4]", SshLog.customDns(listOf("8.8.8.8", "8.8.4.4")))
    }

    @Test
    fun sslVersionSpelling() {
        assertEquals("SSL version: TLS 1.3", SshLog.sslVersion("TLSv1.3"))
        assertEquals("SSL version: TLS 1.2", SshLog.sslVersion("TLSv1.2"))
        assertEquals("SSL version: unknown", SshLog.sslVersion(null))
        assertEquals("SSL version: unknown", SshLog.sslVersion(""))
    }

    // ---- response pre request ----

    @Test
    fun responsePreRequestDefaultsToNetModLine() {
        assertEquals(
            "Sending response pre request: HTTP/1.0 200 Connection established",
            SshLog.responsePreRequest("")
        )
    }

    @Test
    fun responsePreRequestUsesExpectedStatus() {
        assertEquals(
            "Sending response pre request: HTTP/1.0 101 Switching Protocols",
            SshLog.responsePreRequest("101 Switching Protocols")
        )
        assertEquals(
            "Sending response pre request: HTTP/1.1 200 OK",
            SshLog.responsePreRequest("HTTP/1.1 200 OK")
        )
    }

    // ---- payload logging + masking ----

    @Test
    fun payloadLinesShowExpandedPayload() {
        val expanded = SshTransport.expandPayload(
            "GET / HTTP/1.1[crlf]Host: [host][crlf][crlf]",
            "ssh.example.com", 443, "proxy.example.com", 8080
        )
        assertEquals(
            listOf("Sending payload:", "GET / HTTP/1.1", "Host: ssh.example.com"),
            SshLog.payloadLines(expanded, locked = false)
        )
        assertEquals(
            listOf("Sending payload (rest):", "GET / HTTP/1.1"),
            SshLog.payloadLines("GET / HTTP/1.1\r\n", locked = false, rest = true)
        )
    }

    @Test
    fun payloadNeverLoggedWhenLocked() {
        assertTrue(SshLog.payloadLines("GET / HTTP/1.1\r\nHost: secret.example.com\r\n\r\n", locked = true).isEmpty())
        assertTrue(SshLog.payloadLines("", locked = false).isEmpty())
    }

    @Test
    fun payloadMasksPassword() {
        val lines = SshLog.payloadLines(
            "GET /?p=hunter2pw HTTP/1.1\r\nX-Auth: hunter2pw\r\n\r\n",
            locked = false, secrets = listOf("hunter2pw")
        )
        assertFalse(lines.joinToString("\n").contains("hunter2pw"))
        assertTrue(lines[1].contains("•••"))
    }

    @Test
    fun maskSecretsReplacesEveryOccurrence() {
        assertEquals("a ••• b •••", SshLog.maskSecrets("a hunter2pw b hunter2pw", listOf("hunter2pw")))
        assertEquals("unchanged", SshLog.maskSecrets("unchanged", listOf("")))
    }

    // ---- server message / banner ----

    @Test
    fun serverMessageLinesSanitizedAndMasked() {
        val lines = SshLog.serverMessageLines("Welcome hunter2pw\r\nSecond line\u0007bell\n\n", listOf("hunter2pw"))
        assertEquals(
            listOf("Server message: Welcome •••", "Server message: Second line·bell"),
            lines
        )
        assertTrue(SshLog.serverMessageLines(null).isEmpty())
        assertTrue(SshLog.serverMessageLines("  \n").isEmpty())
    }

    @Test
    fun bannerSnifferPassesBytesThroughAndReportsLines() {
        val wire = "Panel message here\r\nSSH-2.0-OpenSSH_9.6\r\nBINARY\u0000\u0001DATA"
        val seen = mutableListOf<String>()
        val sniff = SshBannerSniffer(ByteArrayInputStream(wire.toByteArray(Charsets.UTF_8))) { seen.add(it) }
        val out = sniff.readBytes()
        assertEquals(wire, String(out, Charsets.UTF_8))   // transport bytes untouched
        assertEquals(listOf("Panel message here", "SSH-2.0-OpenSSH_9.6"), seen)
        assertTrue(sniff.done)
    }

    @Test
    fun bannerSnifferSingleByteReads() {
        val wire = "SSH-2.0-dropbear_2022.83\nrest"
        val seen = mutableListOf<String>()
        val sniff = SshBannerSniffer(ByteArrayInputStream(wire.toByteArray(Charsets.UTF_8))) { seen.add(it) }
        val sb = StringBuilder()
        while (true) { val v = sniff.read(); if (v < 0) break; sb.append(v.toChar()) }
        assertEquals(wire, sb.toString())
        assertEquals(listOf("SSH-2.0-dropbear_2022.83"), seen)
    }

    // ---- UDP verdict ----

    @Test
    fun udpInfoHonestPerType() {
        assertTrue(SshLog.udpInfo("ssh").contains("not supported"))
        assertTrue(SshLog.udpInfo("dnstt").contains("not supported"))
        assertTrue(SshLog.udpInfo("hy2").contains("support UDP"))
        assertTrue(SshLog.udpInfo("wg").contains("support UDP"))
        assertTrue(SshLog.udpInfo("udp").contains("support UDP"))
        assertTrue(SshLog.udpInfo("ovpn", "udp").contains("support UDP"))
        assertTrue(SshLog.udpInfo("ovpn", "tcp").contains("TCP"))
        assertTrue(SshLog.udpInfo("vless").contains("depends on the server"))
    }
}
