package dev.kidguard

/**
 * "At home" by Wi-Fi (0.9.90): a [Zone] may list Wi-Fi access points (BSSID). While the phone is connected to one of them
 * it is inside that zone, GPS or not. Pure, unit-tested.
 *
 * - Connected to a listed BSSID: inside (zoneIn sooner, and indoor GPS drift cannot fake a zoneOut).
 * - Not connected: the old GPS rule decides. Leaving the Wi-Fi alone is never a zoneOut; with no GPS fix the zone stays as it was.
 */
object WifiZoneLogic {
    const val MAX = 5   // BSSIDs per zone (a router + extenders / both bands)

    /** Android hands out this fake address when the app may not see the real one (no location permission / location off). */
    private val FAKE = setOf("02:00:00:00:00:00", "00:00:00:00:00:00")
    private val MAC = Regex("([0-9a-f]{2}:){5}[0-9a-f]{2}")

    /** "AA-BB-CC-DD-EE-FF" / upper case -> "aa:bb:cc:dd:ee:ff"; null when it is not a real BSSID (fake, malformed, blank). */
    fun norm(raw: String?): String? {
        val s = raw?.trim()?.lowercase()?.replace('-', ':') ?: return null
        return s.takeIf { it.matches(MAC) && it !in FAKE }
    }

    /** A zone's list from JSON strings: normalised, no duplicates, at most [MAX]. */
    fun cleanList(raw: List<String>): List<String> = raw.mapNotNull { norm(it) }.distinct().take(MAX)

    /** Ids of the zones whose list holds [bssid]. */
    fun matched(zones: List<Zone>, bssid: String?): Set<String> {
        val b = norm(bssid) ?: return emptySet()
        return zones.filter { b in it.wifi }.mapTo(linkedSetOf()) { it.id }
    }

    /**
     * Is the child inside one zone? [distM] = metres from the zone centre of the newest fix, null = no fix (Wi-Fi tick).
     * [wifiHit] = connected to one of the zone's BSSIDs. [was] = inside before.
     */
    fun inside(was: Boolean, distM: Double?, r: Int, leaveExtraM: Double, wifiHit: Boolean): Boolean = when {
        wifiHit -> true
        distM == null -> was
        was -> distM <= r + leaveExtraM
        else -> distM <= r
    }
}
