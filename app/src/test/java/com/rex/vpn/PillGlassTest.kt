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

    @Test fun notificationGateSavesBattery() {
        assertTrue(!NotifGate.shouldPost(screenInteractive = false, contentChanged = true))   // screen off: no repost
        assertTrue(!NotifGate.shouldPost(screenInteractive = false, contentChanged = false))
        assertTrue(!NotifGate.shouldPost(screenInteractive = true, contentChanged = false))   // unchanged: no repost
        assertTrue(NotifGate.shouldPost(screenInteractive = true, contentChanged = true))
        // disconnect removes the notification: OFF never shows/posts one,
        // connecting / connected / kill-switch blocked keep theirs
        assertTrue(!NotifGate.shouldShow(Core.OFF))
        assertTrue(NotifGate.shouldShow(Core.CONNECTING))
        assertTrue(NotifGate.shouldShow(Core.ON))
        assertTrue(NotifGate.shouldShow(Core.BLOCKED))
    }

    @Test fun logsClearOnlyWhenDisconnected() {
        assertTrue(Core.shouldClearLogsOnTaskRemoved(Core.OFF))
        assertTrue(!Core.shouldClearLogsOnTaskRemoved(Core.CONNECTING))
        assertTrue(!Core.shouldClearLogsOnTaskRemoved(Core.ON))
        assertTrue(!Core.shouldClearLogsOnTaskRemoved(Core.BLOCKED))   // kill-switch holding: keep log
    }

    @Test fun capsuleGeometryFitsButtonAndText() {
        // Screenshot capsule: HOME | glowing button + status/speed/config | LOGS
        assertTrue(CapsuleGeo.HEIGHT <= 102)                        // compact capsule, not tall
        assertTrue(CapsuleGeo.BUTTON >= 54)                         // big power button, easy press
        assertTrue(CapsuleGeo.RING > CapsuleGeo.BUTTON)             // glowing ring around it
        assertTrue(CapsuleGeo.RING + 32 <= CapsuleGeo.HEIGHT)       // ring + status row fit the height
        assertTrue(CapsuleGeo.ICON + 16 + 8 <= CapsuleGeo.HEIGHT)   // icon + label + padding
        assertTrue(CapsuleGeo.SEG >= CapsuleGeo.ICON + 12)          // HOME/LOGS touch segment, icon clear
        // HOME/LOGS a small "---" gap from the capsule border: not flush,
        // not far inside (icon centre ~34dp from the screen edge)
        assertTrue(CapsuleGeo.homeIconCenterFromEdge() in 32.0..36.0)
        assertTrue(CapsuleGeo.SEG_INSET in 8..12)
        assertTrue(CapsuleGeo.EDGE <= 4)
        for (w in listOf(320, 360, 412)) {
            // pill column centred exactly on the capsule centre (offset ~0):
            // status/speed/config text in the middle, never shifted to a side
            assertTrue("stack centred at $w",
                kotlin.math.abs(CapsuleGeo.stackCenterFrac(w) - 0.5) < 0.01)
            // speed pill readable width
            assertTrue("stack at $w", CapsuleGeo.stackWidth(w) >= 112)
            // ring sits left of the pills with a small gap, inside capsule
            assertTrue("ring at $w", CapsuleGeo.ringLeft(w) >= 20)
            assertTrue("button placement at $w", CapsuleGeo.buttonCenterFrac(w) in 0.18..0.34)
            // pills end before the LOGS segment: no overlap/clipping
            assertTrue("logs clear at $w",
                CapsuleGeo.stackLeft(w) + CapsuleGeo.stackWidth(w) <=
                    CapsuleGeo.capsuleWidth(w) - CapsuleGeo.segWidth(w) + 24)
            assertTrue(CapsuleGeo.GAP in 2..6)  // button right beside the centre text
        }
    }

    @Test fun killSwitchBlocksOnlyUnplannedDrops() {
        // toggle on + unplanned drop => block traffic inside the TUN
        assertTrue(Core.shouldBlock(killOn = true, manualStop = false, revoked = false))
        // manual disconnect always restores internet at once
        assertTrue(!Core.shouldBlock(killOn = true, manualStop = true, revoked = false))
        // permission taken by another app: Android owns the TUN, cannot hold it
        assertTrue(!Core.shouldBlock(killOn = true, manualStop = false, revoked = true))
        // toggle off: old behaviour, disconnect normally
        assertTrue(!Core.shouldBlock(killOn = false, manualStop = false, revoked = false))
    }
}
