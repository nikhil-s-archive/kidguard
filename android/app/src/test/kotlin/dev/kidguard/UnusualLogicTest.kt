package dev.kidguard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UnusualLogicTest {
    private val h = 60 * 60_000L
    private val m = 60_000L

    @Test fun threeTimesAverageAndAnHourFires() {
        val r = UnusualLogic.pick(mapOf("a" to 90 * m), mapOf("a" to 30 * m), emptySet(), emptySet())
        assertEquals(listOf("a"), r.map { it.pkg }); assertEquals(30 * m, r[0].avgMs); assertTrue(!r[0].installed)
    }
    @Test fun belowRatioOrBelowAnHourStaysQuiet() {
        assertTrue(UnusualLogic.pick(mapOf("a" to 80 * m), mapOf("a" to 30 * m), emptySet(), emptySet()).isEmpty())   // 2.7x
        assertTrue(UnusualLogic.pick(mapOf("a" to 59 * m), mapOf("a" to 5 * m), emptySet(), emptySet()).isEmpty())   // 11x but < 60 min
    }
    @Test fun exactlyThreeTimesCounts() {
        assertEquals(1, UnusualLogic.pick(mapOf("a" to 1 * h), mapOf("a" to 20 * m), emptySet(), emptySet()).size)
    }
    @Test fun newAppOverHalfAnHour() {
        val r = UnusualLogic.pick(mapOf("n" to 31 * m, "o" to 31 * m), emptyMap(), setOf("n"), emptySet())
        assertEquals(listOf("n"), r.map { it.pkg }); assertTrue(r[0].installed)
        assertTrue(UnusualLogic.pick(mapOf("n" to 30 * m), emptyMap(), setOf("n"), emptySet()).isEmpty())
    }
    @Test fun onceADay() {
        assertTrue(UnusualLogic.pick(mapOf("a" to 2 * h), emptyMap(), emptySet(), setOf("a")).isEmpty())
    }
    @Test fun biggestFirstAndCandidates() {
        val t = mapOf("a" to 2 * h, "b" to 3 * h, "c" to 10 * m)
        assertEquals(listOf("b", "a"), UnusualLogic.pick(t, emptyMap(), emptySet(), emptySet()).map { it.pkg })
        assertEquals(setOf("b"), UnusualLogic.installCandidates(t, setOf("a")))
    }
    @Test fun avgIsPerSevenDays() { assertEquals(10 * m, UnusualLogic.avgMs(70 * m)) }
    @Test fun watchOpensOnlyOnceAWatchedAppIsInFront() {
        assertEquals("x", UnusualLogic.watchHit(setOf("x"), "x", emptySet()))
        assertNull(UnusualLogic.watchHit(setOf("x"), "y", emptySet()))
        assertNull(UnusualLogic.watchHit(setOf("x"), "x", setOf("x")))
        assertNull(UnusualLogic.watchHit(setOf("x"), null, emptySet()))
    }
    @Test fun durAndDayKeyedSet() {
        assertEquals("1h05", UnusualLogic.dur(65 * m)); assertEquals("42m", UnusualLogic.dur(42 * m))
        assertEquals(setOf("a"), UnusualLogic.doneFor("2026-12-08", setOf("a"), "2026-12-08"))
        assertTrue(UnusualLogic.doneFor("2026-12-07", setOf("a"), "2026-12-08").isEmpty())
    }
}
