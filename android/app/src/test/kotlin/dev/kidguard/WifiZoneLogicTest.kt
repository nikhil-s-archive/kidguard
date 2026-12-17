package dev.kidguard

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiZoneLogicTest {
    private val ap = "aa:bb:cc:dd:ee:01"
    private val home = Zone("z1", "Nhà", 21.0, 105.0, 100, listOf(ap))
    private fun lat(m: Double) = 21.0 + m / 111_195.0

    @Test fun normCleansAndRejectsFake() {
        assertEquals("aa:bb:cc:dd:ee:01", WifiZoneLogic.norm(" AA-BB-CC-DD-EE-01 "))
        assertNull(WifiZoneLogic.norm("02:00:00:00:00:00"))   // what Android returns without the location permission
        assertNull(WifiZoneLogic.norm("00:00:00:00:00:00")); assertNull(WifiZoneLogic.norm("hello")); assertNull(WifiZoneLogic.norm(null)); assertNull(WifiZoneLogic.norm(""))
    }

    @Test fun listIsDedupedAndCapped() {
        val l = WifiZoneLogic.cleanList(listOf("AA:BB:CC:DD:EE:01", "aa-bb-cc-dd-ee-01", "x") + (10..20).map { "aa:bb:cc:dd:ee:$it" })
        assertEquals(WifiZoneLogic.MAX, l.size); assertEquals(1, l.count { it == ap })
    }

    @Test fun matchedFindsOnlyListedZones() {
        val other = Zone("z2", "Trường", 21.1, 105.1, 100, listOf("aa:bb:cc:dd:ee:09"))
        assertEquals(setOf("z1"), WifiZoneLogic.matched(listOf(home, other), "AA:BB:CC:DD:EE:01"))
        assertTrue(WifiZoneLogic.matched(listOf(home), "02:00:00:00:00:00").isEmpty())
        assertTrue(WifiZoneLogic.matched(listOf(home), null).isEmpty())
    }

    @Test fun wifiMeansInsideWithoutAnyFix() {
        val (ins, ev) = Events.zoneStep(listOf(home), emptySet(), null, null, false, TestTr.VI, wifi = setOf("z1"))
        assertEquals(setOf("z1"), ins); assertEquals(listOf("zoneIn"), ev.map { it.kind })
    }

    @Test fun indoorGpsDriftOnTheWifiIsNotZoneOut() {
        val (ins, ev) = Events.zoneStep(listOf(home), setOf("z1"), lat(400.0), 105.0, false, TestTr.VI, wifi = setOf("z1"))
        assertEquals(setOf("z1"), ins); assertTrue(ev.isEmpty())
    }

    @Test fun leavingTheWifiAloneIsNotZoneOut() {
        // no fix, no Wi-Fi: unchanged
        val (ins, ev) = Events.zoneStep(listOf(home), setOf("z1"), null, null, false, TestTr.VI)
        assertEquals(setOf("z1"), ins); assertTrue(ev.isEmpty())
        // a GPS fix still inside (r + 50) with the Wi-Fi gone: still in
        assertTrue(Events.zoneStep(listOf(home), setOf("z1"), lat(130.0), 105.0, false, TestTr.VI).second.isEmpty())
    }

    @Test fun wifiLostPlusGpsOutsideIsZoneOut() {
        val (ins, ev) = Events.zoneStep(listOf(home), setOf("z1"), lat(300.0), 105.0, false, TestTr.VI)
        assertTrue(ins.isEmpty()); assertEquals(listOf("zoneOut"), ev.map { it.kind })
    }

    @Test fun firstRecordOnlyNoEventWithWifi() {
        val (ins, ev) = Events.zoneStep(listOf(home), emptySet(), null, null, true, TestTr.VI, wifi = setOf("z1"))
        assertEquals(setOf("z1"), ins); assertTrue(ev.isEmpty())
    }

    @Test fun zoneJsonRoundTripAndOldShape() {
        val z = Zone.fromJson(home.toJson())!!
        assertEquals(home, z)
        assertFalse(Zone("z", "A", 1.0, 2.0, 100).toJson().has("wifi"))   // a zone without Wi-Fi keeps the old JSON
        val o = JSONObject().put("id", "z").put("name", "A").put("lat", 1.0).put("lng", 2.0).put("r", 100).put("wifi", JSONArray(listOf("AA-BB-CC-DD-EE-02", "bad")))
        assertEquals(listOf("aa:bb:cc:dd:ee:02"), Zone.fromJson(o)!!.wifi)
        assertEquals(emptyList<String>(), Zone.fromJson(o.apply { remove("wifi") })!!.wifi)
    }
}
