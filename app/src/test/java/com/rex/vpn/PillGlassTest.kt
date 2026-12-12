package com.rex.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Connect pill formatting + flag titles (notification card / Switch popup). */
class PillGlassTest {

    @Test fun elapsed() {
        assertEquals("00:00:00", fmtElapsed(0))
        assertEquals("00:01:05", fmtElapsed(65))
        assertEquals("01:02:03", fmtElapsed(3723))
        assertEquals("25:00:00", fmtElapsed(90_000))
        assertEquals("00:00:00", fmtElapsed(-5))
    }

    @Test fun speedLineDownThenUp() {
        val s = speedLine(1_500_000, 250_000)
        assertTrue(s.startsWith("↓ "))
        assertTrue(s.contains("   ↑ "))
        assertTrue(s.endsWith("/s"))
        assertEquals("↓ 0 B/s   ↑ 0 B/s", speedLine(0, 0))
    }

    @Test fun usageLineBelowSpeed() {
        val u = usageLine(10_000_000, 2_000_000)
        assertTrue(u.startsWith("Usage  ↓ "))
        assertTrue(u.contains("  ↑ "))
    }

    @Test fun flagTitleForNotificationAndSwitch() {
        assertEquals("🇩🇪  Germany", flagTitle("DE", "Germany"))
        assertEquals("🇩🇪  [Sub] Germany", flagTitle("de", "[Sub] Germany"))
        assertEquals("🌐  Config", flagTitle(null, "Config"))
        assertEquals("🌐  Config", flagTitle("XX", "Config"))
    }

    @Test fun flagFromNameFeedsTitles() {
        // The same detection the notification card and Switch popup use.
        assertEquals("🇳🇱  Holland 1", flagTitle(Geo.codeFromName("Holland 1"), "Holland 1"))
        assertEquals("🌐  My Server", flagTitle(Geo.codeFromName("My Server"), "My Server"))
    }

    @Test fun waveAmplitudeFollowsUsage() {
        assertTrue(WaveMath.targetAmplitude(0) < 0.25f)                    // idle: gentle ripple
        assertTrue(WaveMath.targetAmplitude(100_000) > WaveMath.targetAmplitude(0))
        assertTrue(WaveMath.targetAmplitude(5_000_000) > WaveMath.targetAmplitude(100_000))
        assertTrue(WaveMath.targetAmplitude(50_000_000) <= 1f)
        assertTrue(WaveMath.phaseStep(5_000_000) > WaveMath.phaseStep(0))  // faster flow when downloading
    }

    @Test fun waveSmoothingGlides() {
        val one = WaveMath.smooth(0.16f, 1f)
        assertTrue(one > 0.16f && one < 1f)                                // no jump in one sample
        var v = 0.16f; repeat(12) { v = WaveMath.smooth(v, 1f) }
        assertTrue(v > 0.95f)                                              // settles at target
    }

    @Test fun logsClearOnlyWhenDisconnected() {
        assertTrue(Core.shouldClearLogsOnTaskRemoved(Core.OFF))
        assertTrue(!Core.shouldClearLogsOnTaskRemoved(Core.CONNECTING))
        assertTrue(!Core.shouldClearLogsOnTaskRemoved(Core.ON))
    }
}
