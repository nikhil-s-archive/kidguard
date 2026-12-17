package dev.kidguard

import java.util.TimeZone
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Storage guard selection, kinds, day km summary, backup header + row validation (merge / dedupe keys are SQLite unique keys, see HistDb). */
class HistStoreTest {
    private val d = HistLogic.DAY_MS
    private val now = 100 * d + 5 * 3_600_000L

    @Test fun lowSpaceIsMaxOfOneGbAndFivePercent() {
        val gb = HistLogic.GB
        assertTrue(HistLogic.low(gb - 1, 16 * gb)); assertFalse(HistLogic.low(gb, 16 * gb))
        assertTrue(HistLogic.low(3 * gb, 128 * gb)); assertFalse(HistLogic.low(7 * gb, 128 * gb))   // 5 % of 128 GB = 6.4 GB
        assertEquals(HistLogic.spaceLimit(16 * gb) + HistLogic.MARGIN, HistLogic.spaceTarget(16 * gb))
    }

    @Test fun trimCutTakesOldestDaysUntilEnoughButKeepsTheFloor() {
        val days = (0 until 100).map { it * d to 1000L }
        val cut = HistLogic.trimCut(days, 2500, now)
        assertEquals(3 * d, cut)                                  // 3 days = 3000 >= 2500
        assertEquals(0L, HistLogic.trimCut(days, 0, now))
        // wants far more than exists: stops at the 7 day floor (now is inside day 100)
        val all = HistLogic.trimCut(days, Long.MAX_VALUE, now)
        assertTrue(all <= now - 7 * d); assertTrue(all > now - 9 * d)
        assertEquals(0L, HistLogic.trimCut(listOf((now / d) * d to 5000L), 100, now))   // only today: nothing
    }

    @Test fun kindsParseInFixedOrder() {
        assertEquals(listOf("log", "trk"), HistLogic.kinds("trk,log,zzz"))
        assertEquals(listOf("ev", "bat"), HistLogic.kinds("ev+bat"))
        assertEquals(HistLogic.KINDS, HistLogic.kinds(null)); assertEquals(HistLogic.KINDS, HistLogic.kinds(""))
        assertEquals(emptyList<String>(), HistLogic.kinds("zzz"))
    }

    @Test fun thinKeepsEndsAndSize() {
        val a = (0 until 1000).toList(); val t = HistLogic.thin(a, 100)
        assertEquals(100, t.size); assertEquals(0, t.first()); assertEquals(999, t.last())
        assertEquals(a, HistLogic.thin(a, 1000))
    }

    @Test fun dayKmSplitsDaysAndSkipsJumps() {
        val utc = TimeZone.getTimeZone("UTC"); val k = HistLogic.DayKm(utc)
        val t0 = 50 * d + 3_600_000L
        k.add(t0, 10.0, 106.0); k.add(t0 + 600_000, 10.01, 106.0)          // ~1.11 km in 10 min
        k.add(t0 + 660_000, 20.0, 106.0)                                   // 1100 km in a minute: jump, no km
        k.add(t0 + d, 20.0, 106.0)                                         // next day: a hop across midnight counts for neither
        assertEquals(mapOf("1970-02-20" to 3, "1970-02-21" to 1), k.n)
        assertEquals(1.1, k.km["1970-02-20"]!!, 0.05); assertNull(k.km["1970-02-21"])
    }

    @Test fun dayKmMovingTimeSkipsStops() {
        val utc = TimeZone.getTimeZone("UTC"); val k = HistLogic.DayKm(utc); val m = 60_000L
        val t0 = 50 * d + 3_600_000L
        k.add(t0, 10.0, 106.0); k.add(t0 + 10 * m, 10.0001, 106.0)        // 10 min at home: a stop
        k.add(t0 + 30 * m, 10.05, 106.0)                                   // 20 min on the move
        k.add(t0 + 32 * m, 10.0501, 106.0)                                 // 2 min still: too short for a stop
        assertEquals(mapOf("1970-02-20" to 22 * m), k.moving())
    }

    @Test fun dayKmDropsGpsSpikes() {
        val utc = TimeZone.getTimeZone("UTC"); val m = 60_000L; val t0 = 50 * d + 3_600_000L
        fun road(i: Int) = doubleArrayOf((t0 + i * m).toDouble(), 10.8 + i * 0.004, 106.63)   // ~27 km/h north
        // owner 2026-12-10: one fix 3 km off for a minute, then back on the road
        val one = HistLogic.DayKm(utc)
        listOf(road(0), road(1), road(2), doubleArrayOf((t0 + 3 * m).toDouble(), 10.812, 106.66), road(4), road(5)).forEach { one.add(it[0].toLong(), it[1], it[2]) }
        assertEquals(2.22, one.km["1970-02-20"]!!, 0.05); assertEquals(5, one.n["1970-02-20"])
        // two fixes off while the road goes on
        val two = HistLogic.DayKm(utc)
        listOf(road(0), road(1), doubleArrayOf((t0 + 2 * m).toDouble(), 10.8, 106.66), doubleArrayOf((t0 + 3 * m).toDouble(), 10.802, 106.661), road(4), road(5)).forEach { two.add(it[0].toLong(), it[1], it[2]) }
        assertEquals(2.22, two.km["1970-02-20"]!!, 0.05)
        // a real trip 3 km out and back at 5-min steps (36 km/h) stays
        val shop = HistLogic.DayKm(utc)
        shop.add(t0, 10.8, 106.63); shop.add(t0 + 5 * m, 10.827, 106.63); shop.add(t0 + 10 * m, 10.8, 106.63)
        assertEquals(6.0, shop.km["1970-02-20"]!!, 0.05)
        // the last point far off with nothing after it yet: kept (decided when the next one comes)
        val end = HistLogic.DayKm(utc)
        listOf(road(0), road(1), doubleArrayOf((t0 + 2 * m).toDouble(), 10.8, 106.66)).forEach { end.add(it[0].toLong(), it[1], it[2]) }
        assertEquals(3, end.n["1970-02-20"])
    }

    @Test fun dayKmDropsSpikeWhileTheRoadGoesOn() {
        // owner 2026-12-10 screenshot: spike 3.7 km out, 2.3 km back, the road went on 1.5 km in those 2 min
        val utc = TimeZone.getTimeZone("UTC"); val m = 60_000L; val t0 = 50 * d + 3_600_000L
        val k = HistLogic.DayKm(utc)
        listOf(doubleArrayOf(10.80, 106.60), doubleArrayOf(10.805, 106.60), doubleArrayOf(10.83, 106.625), doubleArrayOf(10.8185, 106.60), doubleArrayOf(10.823, 106.60))
            .forEachIndexed { i, p -> k.add(t0 + i * m, p[0], p[1], 20) }
        assertEquals(2.56, k.km["1970-02-20"]!!, 0.05); assertEquals(4, k.n["1970-02-20"])
    }

    @Test fun dayKmIgnoresJitterAtHome() {
        // owner 2026-12-10: phone left at home all evening, a fix every 10 min wandering 40-120 m (accuracy 30-80 m)
        val utc = TimeZone.getTimeZone("UTC"); val m = 60_000L; val t0 = 50 * d + 3_600_000L
        val k = HistLogic.DayKm(utc)
        val off = listOf(0.0 to 0, 0.0005 to 40, -0.0008 to 60, 0.0011 to 80, -0.0004 to 30, 0.0009 to 70, -0.001 to 50)   // up to ~120 m
        off.forEachIndexed { i, (dl, acc) -> k.add(t0 + i * 10 * m, 10.8 + dl, 106.63, if (i == 0) 30 else acc) }
        // raw 0.93 km; only the last fix (111 m off at accuracy 50 m: past twice its accuracy) still moves the spot once
        assertEquals(0.11, k.km["1970-02-20"] ?: 0.0, 0.01)
        assertTrue(k.moving().getValue("1970-02-20") <= 10 * m)
        // then a real walk: 300 m away with a sharp fix counts
        val w = HistLogic.DayKm(utc)
        w.add(t0, 10.8, 106.63, 20); w.add(t0 + 5 * m, 10.8027, 106.63, 15)
        assertEquals(0.3, w.km["1970-02-20"]!!, 0.02)
    }

    @Test fun recordTimeSpikeAsksGps() {
        // 3 km from the last point, network fix: ask GPS; GPS fix moving at 10 m/s: a real trip, no ask
        assertEquals(true, HistLogic.confirmNeeded(10.8, 106.63, 10.827, 106.63, gps = false, speedMs = null))
        assertEquals(true, HistLogic.confirmNeeded(10.8, 106.63, 10.827, 106.63, gps = true, speedMs = 0f))
        assertEquals(false, HistLogic.confirmNeeded(10.8, 106.63, 10.827, 106.63, gps = true, speedMs = 10f))
        assertEquals(false, HistLogic.confirmNeeded(10.8, 106.63, 10.803, 106.63, gps = false, speedMs = null))   // 330 m: no ask
        assertEquals(false, HistLogic.confirmNeeded(null, null, 10.827, 106.63, gps = false, speedMs = null))      // first point ever
        // GPS lands 3 km from the fix (back near the road): use GPS; GPS lands 200 m from it (a real trip at a 20-min step): keep the fix
        assertEquals(true, HistLogic.confirmUse(10.827, 106.63, 10.8, 106.63))
        assertEquals(false, HistLogic.confirmUse(10.827, 106.63, 10.8288, 106.63))
    }

    @Test fun relayNameCarriesTheKinds() {
        assertEquals("", HistImport.relayName("kidguard-history.json"))
        assertEquals("trk+ev", HistImport.relayName("kidguard-history.trk+ev.json"))
        assertNull(HistImport.relayName("photo.json")); assertNull(HistImport.relayName("kidguard-history.gpx"))
        assertEquals("kidguard-history.json", HistImport.relayFile(HistLogic.EXPORT_KINDS))
        assertEquals("kidguard-history.log+trk.json", HistImport.relayFile(listOf("log", "trk")))
    }

    @Test fun headerChecksAppAndVersion() {
        assertNull(HistImport.headerError(HistImport.APP, 1))
        assertEquals("bad version", HistImport.headerError(HistImport.APP, 2))
        assertEquals("bad file", HistImport.headerError("other", 1)); assertEquals("bad file", HistImport.headerError(null, 1))
    }

    @Test fun rowsAreValidated() {
        assertNotNull(HistImport.trk(JSONArray("[1700000000000, 10.5, 106.7, 20]"), now = 1_700_000_100_000L))
        assertNull(HistImport.trk(JSONArray("[1700000000000, 91, 106.7, 20]"), 1_700_000_100_000L))      // latitude
        assertNull(HistImport.trk(JSONArray("[1700000000000, 10, 181]"), 1_700_000_100_000L))              // longitude
        assertNull(HistImport.trk(JSONArray("[9999999999999, 10, 100, 5]"), 1_700_000_100_000L))           // far future
        assertNull(HistImport.trk(JSONArray("[0, 10, 100, 5]"), 1_700_000_100_000L))
        assertNull(HistImport.bat(JSONArray("[1700000000000, 101, 0]"), 1_700_000_100_000L))
        assertEquals(1, HistImport.bat(JSONArray("[1700000000000, 50, 7]"), 1_700_000_100_000L)!!.chg)
        assertNull(HistImport.log(JSONObject("""{"t":1700000000000}"""), 1_700_000_100_000L))               // no text
        assertEquals(2000, HistImport.log(JSONObject("""{"t":1700000000000,"m":"${"x".repeat(5000)}"}"""), 1_700_000_100_000L)!!.m.length)
        assertNull(HistImport.ev(JSONObject("""{"t":1700000000000,"text":"hi"}"""), 1_700_000_100_000L))   // no kind
        val e = HistImport.ev(JSONObject("""{"t":1700000000000,"id":"a1","kind":"zoneIn","text":"Home","zone":"z"}"""), 1_700_000_100_000L)!!
        assertEquals("a1", e.id); assertEquals("z", e.zone)
    }

    @Test fun newKindsAreStatsAndClearKindsButShotsAreNotInABackup() {
        assertEquals(listOf("log", "ev", "trk", "bat", "chat", "file", "use", "shot"), HistLogic.KINDS)
        assertEquals(HistLogic.KINDS - "shot", HistLogic.EXPORT_KINDS)
        assertEquals(listOf("chat", "shot"), HistLogic.kinds("shot,chat"))
        assertEquals(listOf("chat"), HistLogic.kinds("shot,chat", HistLogic.EXPORT_KINDS))   // a backup never asks for photo files
        assertEquals(emptyList<String>(), HistLogic.kinds("shot", HistLogic.EXPORT_KINDS))
        assertEquals("kidguard-history.chat+file.json", HistImport.relayFile(listOf("chat", "file")))
        assertEquals("chat+file", HistImport.relayName("kidguard-history.chat+file.json"))
    }

    @Test fun trimCutCountsFilesAndPhotosOfTheSameDay() {
        // rows: 1 KB a day; photos: 5 KB on day 1 only; the guard needs 4 KB -> day 0 (1 KB) + day 1 (1 KB + 5 KB) = whole days up to the end of day 1
        val rows = (0 until 100).map { it * d to 1000L }
        val photos = HistLogic.fileDays(listOf(1 * d + 10 to 2000L, 1 * d + 99 to 3000L))
        assertEquals(listOf(1 * d to 5000L), photos)
        val merged = HistLogic.mergeDays(rows, photos)
        assertEquals(6000L, merged[1].second); assertEquals(100, merged.size)
        assertEquals(2 * d, HistLogic.trimCut(merged, 4000, now))
        // a photo-only day (no rows that day) still appears, in order
        assertEquals(listOf(0L to 10L, 5 * d to 7L, 9 * d to 1L), HistLogic.mergeDays(listOf(9 * d to 1L), listOf(0L to 10L), listOf(5 * d to 7L)))
        assertEquals(-d to 3L, HistLogic.fileDays(listOf(-5L to 3L)).single())   // before 1970: floorDiv, not truncation
    }

    @Test fun chatRowsAreRevalidatedForImportAndMigration() {
        val now = 1_700_000_100_000L; val id = "00000000000000aa"
        val ok = HistImport.chat(JSONObject("""{"id":"m1","t":1700000000000,"from":"p","who":"Mẹ","text":"hi"}"""), now)!!
        assertEquals("p", ok.getString("from")); assertEquals("Mẹ", ok.getString("who"))
        assertNull(HistImport.chat(JSONObject("""{"id":"m2","t":1700000000000,"from":"x","text":"hi"}"""), now))     // bad side
        assertNull(HistImport.chat(JSONObject("""{"id":"m3","t":1700000000000,"from":"k","text":"  "}"""), now))      // nothing to show
        assertNull(HistImport.chat(JSONObject("""{"id":"m4","t":0,"from":"k","text":"hi"}"""), now))                   // no time
        assertNotNull(HistImport.chat(JSONObject("""{"id":"m5","t":1700000000000,"from":"k","text":"","att":{"id":"$id","name":"a.jpg","mime":"image/jpeg","size":5}}"""), now))
        assertNull(HistImport.chat(JSONObject("""{"id":"m6","t":1700000000000,"from":"k","text":"","att":{"id":"bad"}}"""), now))
        // migration of the old prefs thread: no cap, order kept, bad rows skipped
        val a = JSONArray(); for (i in 1..250) a.put(JSONObject().put("id", "i$i").put("t", 1_700_000_000_000L + i).put("from", "k").put("text", "m$i"))
        a.put(JSONObject().put("id", "bad").put("from", "z"))
        val m = HistMigrate.chat(a, now)
        assertEquals(250, m.size); assertEquals("m1", m.first().getString("text")); assertEquals("m250", m.last().getString("text"))
    }

    @Test fun fileRowsAreRestoredAsGoneWithoutAPhonePath() {
        val now = 1_700_000_100_000L
        val j = JSONObject("""{"id":"00000000000000bb","dir":"out","name":"a.pdf","size":10,"at":1700000000000,"st":"new","mime":"application/pdf","loc":"/data/x","chat":true,"dur":9}""")
        val r = HistImport.file(j, now, true)!!
        assertEquals(FilesLogic.GONE, r.st); assertEquals("", r.loc); assertTrue(r.chat); assertEquals(9, r.dur)
        val m = HistImport.file(j, now, false)!!   // migration keeps what the old index held
        assertEquals("new", m.st); assertEquals("/data/x", m.loc)
        assertNull(HistImport.file(JSONObject("""{"id":"../x","dir":"out","at":1700000000000}"""), now, true))
        assertNull(HistImport.file(JSONObject("""{"id":"00000000000000bb","dir":"out","at":0}"""), now, true))
    }
}
