package dev.kidguard

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedLogicTest {
    @Test fun dopplerSpeedIsUsedAsIs() {
        assertEquals(72.0, SpeedLogic.fixKmh(true, 20f, true, 8f, 0.5f)!!, 0.01)   // 20 m/s
        assertEquals(36.0, SpeedLogic.fixKmh(true, 10f, true, 8f, null)!!, 0.01)    // no speed accuracy on this phone: still counts
    }

    @Test fun badFixesProveNothing() {
        assertNull(SpeedLogic.fixKmh(true, 20f, true, 31f, 0.5f))    // accuracy worse than 30 m
        assertNull(SpeedLogic.fixKmh(true, 20f, false, 0f, 0.5f))    // no accuracy
        assertNull(SpeedLogic.fixKmh(true, 20f, true, 8f, 3.5f))     // Doppler accuracy too poor
        assertNull(SpeedLogic.fixKmh(false, 0f, true, 8f, null))     // no speed on the fix
        assertNull(SpeedLogic.fixKmh(true, Float.NaN, true, 8f, null))
    }

    @Test fun pairSpeedOnlyWithin5To60Seconds() {
        val lat2 = 21.0 + 500.0 / 111_195.0   // 500 m north
        assertNull(SpeedLogic.pairKmh(0, 21.0, 105.0, 5f, 61_000, lat2, 105.0, 5f))   // 61 s apart
        assertNull(SpeedLogic.pairKmh(0, 21.0, 105.0, 5f, 3_000, lat2, 105.0, 5f))    // 3 s: the noise beats the distance
        val k = SpeedLogic.pairKmh(0, 21.0, 105.0, 5f, 30_000, lat2, 105.0, 5f)!!
        assertEquals(500.0 - 10.0, k / 3.6 * 30.0, 1.0)   // distance minus both accuracy radii, over 30 s
    }

    @Test fun pairSpeedNeverExceedsTheStraightLineOverTime() {
        val lat2 = 21.0 + 300.0 / 111_195.0
        val k = SpeedLogic.pairKmh(0, 21.0, 105.0, 20f, 20_000, lat2, 105.0, 20f)!!
        assertTrue(k <= 300.0 / 20.0 * 3.6)   // jitter can only lower it
        assertEquals(0.0, SpeedLogic.pairKmh(0, 21.0, 105.0, 30f, 20_000, 21.0 + 20.0 / 111_195.0, 105.0, 30f)!!, 0.001)   // inside the noise = 0, never negative
    }

    @Test fun candidateAndConfirm() {
        assertTrue(SpeedLogic.candidate(60, 61.0)); assertFalse(SpeedLogic.candidate(60, 60.0)); assertFalse(SpeedLogic.candidate(0, 90.0)); assertFalse(SpeedLogic.candidate(60, null))
        assertFalse(SpeedLogic.confirmed(60, listOf(70.0, 71.0)))                       // only 2
        assertTrue(SpeedLogic.confirmed(60, listOf(70.0, 71.0, 72.0)))
        assertFalse(SpeedLogic.confirmed(60, listOf(70.0, null, 72.0, 73.0)))            // a reading with no proof in the last 3 resets the run
        assertFalse(SpeedLogic.confirmed(60, listOf(70.0, 71.0, 55.0)))
        assertTrue(SpeedLogic.confirmed(60, listOf(10.0, 70.0, 71.0, 72.0)))             // an earlier slow one does not matter
        assertFalse(SpeedLogic.confirmed(0, listOf(70.0, 71.0, 72.0)))
    }

    @Test fun cooldown() {
        assertTrue(SpeedLogic.due(0, 1_000))
        assertFalse(SpeedLogic.due(1_000, 1_000 + 29 * 60_000L))
        assertTrue(SpeedLogic.due(1_000, 1_000 + 30 * 60_000L))
        assertTrue(SpeedLogic.due(5_000_000, 1_000))   // the clock went back: do not stay silent for ever
    }

    @Test fun alertSaysTheSlowestOfTheThree() = assertEquals(71, SpeedLogic.alertKmh(listOf(90.0, 71.2, 80.0, 99.0).let { listOf(it[0], it[1], it[2]) }))

    @Test fun ruleValueIsCleanedAndRoundTrips() {
        assertEquals(0, SpeedLogic.clean(5)); assertEquals(0, SpeedLogic.clean(500)); assertEquals(60, SpeedLogic.clean(60))
        assertEquals(0, Rules().speedAlert)
        assertEquals(80, Rules.fromJson(Rules(speedAlert = 80).toJson(true)).speedAlert)
        assertEquals(0, Rules.fromJson(JSONObject().put("speedAlert", 7)).speedAlert)
        assertNotNull(SpeedLogic.PRESETS)
    }
}
