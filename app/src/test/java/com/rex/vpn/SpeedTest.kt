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
}
