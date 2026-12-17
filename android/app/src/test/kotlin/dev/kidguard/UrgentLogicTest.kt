package dev.kidguard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class UrgentLogicTest {
    @Test fun twoPerDay() {
        assertEquals(2, UrgentLogic.left("", "2026-11-25"))
        val one = UrgentLogic.used("", "2026-11-25"); assertEquals("2026-11-25:1", one)
        assertEquals(1, UrgentLogic.left(one, "2026-11-25"))
        val two = UrgentLogic.used(one, "2026-11-25")
        assertEquals(0, UrgentLogic.left(two, "2026-11-25"))
        assertEquals(2, UrgentLogic.left(two, "2026-11-26"))          // a new day
        assertEquals(2, UrgentLogic.left("garbage", "2026-11-25"))
    }

    @Test fun refusals() {
        val never = setOf("com.android.chrome")
        assertEquals("off", UrgentLogic.refuse(false, "a.b", "dev.kidguard", false, never, 2))
        assertEquals("self", UrgentLogic.refuse(true, "dev.kidguard", "dev.kidguard", false, never, 2))
        assertEquals("blocked", UrgentLogic.refuse(true, "a.b", "dev.kidguard", true, never, 2))   // never a way around a block
        assertEquals("never", UrgentLogic.refuse(true, "com.android.chrome", "dev.kidguard", false, never, 2))
        assertEquals("never", UrgentLogic.refuse(true, "com.android.settings", "dev.kidguard", false, never, 2))
        assertEquals("used", UrgentLogic.refuse(true, "a.b", "dev.kidguard", false, never, 0))
        assertNull(UrgentLogic.refuse(true, "com.gsm.customer", "dev.kidguard", false, never, 1))
    }

    @Test fun windowAndOverlay() {
        val now = 1_000_000_000L
        assertEquals("a.b", UrgentLogic.active("a.b", now + 1000, now))
        assertNull(UrgentLogic.active("a.b", now, now))                                  // over
        assertNull(UrgentLogic.active(null, now + 1000, now))
        assertNull(UrgentLogic.active("a.b", now + 2 * UrgentLogic.WINDOW_MS, now))    // clock went back: not a longer window
        val r = Rules()
        val o = UrgentLogic.overlay(r, "a.b")
        assertTrue("a.b" in o.accPause && "a.b" in o.devPause && "a.b" in o.tcpPause && "a.b" in o.vpnPause)
        assertEquals(r.accPause + "a.b", o.accPause)                                    // the rest kept
        assertSame(o, UrgentLogic.overlay(o, "a.b"))
    }
}
