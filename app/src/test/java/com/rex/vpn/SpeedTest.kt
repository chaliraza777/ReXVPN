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

    @Test fun fastHostsOnly() {
        assertTrue(SpeedHosts.isFastHost("fast.com"))
        assertTrue(SpeedHosts.isFastHost("api.fast.com"))
        assertTrue(SpeedHosts.isFastHost("www.netflix.com"))
        assertFalse(SpeedHosts.isFastHost("fast.com.evil.example"))
        assertFalse(SpeedHosts.isFastHost("evilfast.com"))
        assertFalse(SpeedHosts.isFastHost(null))
    }

    @Test fun proxyRuleIsHttpConnectNotSocks() {
        // LocalConnectProxy speaks HTTP CONNECT; socks:// broke fast.com.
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
