package dev.kidguard

import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Screen-time days (kind `use`) and the stats endpoint's counters: pure parts of [HistLogic] / [HistImport]. */
class HistUseTest {
    private val utc = TimeZone.getTimeZone("UTC")
    private val H = 3_600_000L; private val M = 60_000L
    private val from = HistLogic.dayRange("2026-12-01", utc)!!.first
    private val to = from + 24 * H
    private fun s(p: String, a: Long, b: Long) = UsageStatsLogic.Ses(p, from + a, from + b)

    @Test fun dayUseSumsAppsHoursAndFirstLast() {
        val u = HistLogic.dayUse(listOf(s("a", 8 * H + 50 * M, 9 * H + 10 * M), s("b", 9 * H + 30 * M, 9 * H + 40 * M), s("a", 22 * H, 22 * H + 5 * M)), from, to) { true }
        assertEquals(35 * M, u.ms)   // 20 + 10 + 5 minutes
        assertEquals(mapOf("a" to 25 * M, "b" to 10 * M), u.apps)
        assertEquals(10, u.h[8]); assertEquals(10 + 10, u.h[9]); assertEquals(5, u.h[22]); assertEquals(0, u.h[0])
        assertEquals(8 * 60 + 50, u.first); assertEquals(22 * 60 + 5, u.last)
    }

    @Test fun dayUseClipsToTheDayAndFiltersApps() {
        val u = HistLogic.dayUse(listOf(s("a", -30 * M, 10 * M), s("a", 24 * H - 10 * M, 24 * H + 50 * M), s("sys", 1 * H, 2 * H)), from, to) { it != "sys" }
        assertEquals(20 * M, u.ms); assertEquals(mapOf("a" to 20 * M), u.apps)
        assertEquals(10, u.h[0]); assertEquals(10, u.h[23]); assertEquals(0, u.first); assertEquals(24 * 60, u.last)
    }

    @Test fun dayUseEmptyDay() {
        val u = HistLogic.dayUse(emptyList(), from, to) { true }
        assertEquals(0L, u.ms); assertEquals(-1, u.first); assertEquals(-1, u.last); assertEquals(24, u.h.size)
    }

    @Test fun dayUseSurvivesA25HourDay() {
        val ny = TimeZone.getTimeZone("America/New_York")
        val (f, e) = HistLogic.dayRange("2024-11-03", ny)!!
        val u = HistLogic.dayUse(listOf(UsageStatsLogic.Ses("a", e - 90 * M, e)), f, e) { true }
        assertEquals(90 * M, u.ms); assertEquals(60, u.h[23])
    }

    @Test fun countKindsPerLocalDay() {
        val hcm = TimeZone.getTimeZone("Asia/Ho_Chi_Minh")
        val t = from + 20 * H   // 2026-12-01 20:00 UTC = 03:00 on the 2nd in Ho Chi Minh
        val c = HistLogic.countKinds(sequenceOf(t to "suspended", t to "more", t + 1 to "answer_yes", t + 2 to "suspended", t to "pin_wrong"), hcm)
        assertEquals(setOf("2026-12-02"), c.keys)
        c["2026-12-02"]!!.let { assertEquals(2, it.blk); assertEquals(1, it.req); assertEquals(1, it.reqOk) }
    }

    @Test fun batDayChargingLowAndMin() {
        val rows = sequenceOf(
            Triple(from + 1 * H, 50, 1), Triple(from + 1 * H + 30 * M, 60, 1), Triple(from + 5 * H, 40, 0),   // 30 min + capped 90 min of charging; the last charging point (9h) counts 90 min up to the next day's first point
            Triple(from + 6 * H, 20, 0), Triple(from + 7 * H, 15, 0), Triple(from + 8 * H, 14, 0), Triple(from + 9 * H, 30, 1),   // one fall to <= 15 (not 3)
            Triple(from + 25 * H, 80, 0))
        val b = HistLogic.batDays(rows, utc)
        assertEquals(setOf("2026-12-01", "2026-12-02"), b.keys)
        b["2026-12-01"]!!.let { assertEquals(30 + 90 + 90, it.chg); assertEquals(1, it.low); assertEquals(14, it.min) }
        b["2026-12-02"]!!.let { assertEquals(0, it.chg); assertEquals(80, it.min) }
    }

    @Test fun importValidatesTheDayRow() {
        val h = org.json.JSONArray((0 until 24).map { 1 })
        val ok = org.json.JSONObject().put("d", "2026-12-01").put("ms", 5000).put("apps", org.json.JSONObject().put("a", 5000)).put("h", h).put("first", 10).put("last", 20)
        assertNotNull(HistImport.use(ok, 1_900_000_000_000L))
        assertNull(HistImport.use(org.json.JSONObject(ok.toString()).put("d", "nope"), 1_900_000_000_000L))
        assertNull(HistImport.use(org.json.JSONObject(ok.toString()).put("h", org.json.JSONArray(listOf(1, 2))), 1_900_000_000_000L))
        assertNull(HistImport.use(ok, 1_000_000_000_000L))   // a day in the future
    }
}
