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
        assertTrue(CapsuleGeo.SEG >= CapsuleGeo.ICON + 12)          // HOME/LOGS segment hugs the edge, icon clear
        for (w in listOf(320, 360, 412)) {
            // status + timer/ping chip row spans the centre column
            assertTrue("centre at $w", CapsuleGeo.centerWidth(w) >= 190)
            // speed pill text (down | up) readable, config name can ellipsize
            assertTrue("stack at $w", CapsuleGeo.stackWidth(w) >= 115)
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
