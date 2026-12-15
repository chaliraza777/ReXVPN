package com.rex.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedTest {
    @Test fun connectTarget() {
        assertEquals("fast.com" to 443, LocalConnectProxy.parseTarget("CONNECT", "fast.com:443"))
        assertEquals("api.fast.com" to 443, LocalConnectProxy.parseTarget("connect", "api.fast.com:443"))
        assertEquals("::1" to 8443, LocalConnectProxy.parseTarget("CONNECT", "[::1]:8443"))
        assertNull(LocalConnectProxy.parseTarget("CONNECT", "fast.com"))
        assertNull(LocalConnectProxy.parseTarget("CONNECT", "fast.com:0"))
        assertNull(LocalConnectProxy.parseTarget("CONNECT", ":443"))
    }

    @Test fun absoluteTarget() {
        assertEquals("fast.com" to 80, LocalConnectProxy.parseTarget("GET", "http://fast.com/x?y=1"))
        assertEquals("fast.com" to 8443, LocalConnectProxy.parseTarget("GET", "https://fast.com:8443/"))
        assertNull(LocalConnectProxy.parseTarget("GET", "/relative"))
    }

    @Test fun speedHostsOnly() {
        assertTrue(SpeedHosts.isSpeedHost("interprefy.speedtestcustom.com"))
        assertTrue(SpeedHosts.isSpeedHost("speedtestcustom.com"))
        assertFalse(SpeedHosts.isSpeedHost("speedtestcustom.com.evil.example"))
        assertFalse(SpeedHosts.isSpeedHost("evilspeedtestcustom.com"))
        assertFalse(SpeedHosts.isSpeedHost(null))
        assertEquals("https://interprefy.speedtestcustom.com/", SpeedHosts.URL)
    }

    @Test fun tlsTypeProtocols() {
        assertEquals(listOf("TLSv1.3"), TlsType.protocols("TLSv1.3")?.toList())
        assertEquals(listOf("TLSv1.2"), TlsType.protocols("TLSv1.2")?.toList())
        assertNull(TlsType.protocols("Auto"))
        assertNull(TlsType.protocols(null))
        assertNull(TlsType.protocols("junk"))
    }

    @Test fun proxyRuleIsHttpConnectNotSocks() {
        // LocalConnectProxy speaks HTTP CONNECT; socks:// broke the speed page.
        assertEquals("http://127.0.0.1:18080", SpeedLoad.proxyRule(18080))
    }

    @Test fun loadingPercentMonotonic() {
        assertEquals(0, SpeedLoad.next(0, 0))
        assertEquals(40, SpeedLoad.next(0, 40))
        assertEquals(40, SpeedLoad.next(40, 10))   // never jumps back
        assertEquals(100, SpeedLoad.next(99, 100))
        assertEquals(100, SpeedLoad.next(100, 140))
        assertEquals(5, SpeedLoad.next(5, -3))
    }
}
