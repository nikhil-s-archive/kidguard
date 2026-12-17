package dev.kidguard

/**
 * Speed alert (0.9.90, rule `speedAlert` km/h, 0 = off). Pure, unit-tested.
 *
 * The speed is what the GPS chip itself reports (Doppler, `Location.getSpeed()`), not the distance between two points:
 * a straight line between points can only under-estimate (the road bends, fixes are sparse), and a jumping fix would
 * over-estimate. The 2-point speed is only the fallback when a fix carries no speed AND the two fixes are <= 60 s apart.
 * One reading over the limit is not enough: [NEED] consecutive good fixes in a row, at most one alert per [COOLDOWN_MS].
 */
object SpeedLogic {
    const val NEED = 3
    const val MAX_ACC_M = 30f
    const val MAX_SPEED_ACC_MS = 2.0f      // Doppler accuracy (API 26+, 1 sigma) worse than ~7 km/h is no proof
    const val COOLDOWN_MS = 30 * 60_000L
    const val PAIR_MAX_MS = 60_000L
    const val PAIR_MIN_MS = 5_000L         // closer than this the fix noise (tens of metres) beats the distance
    const val BURST_MS = 20_000L           // how long the confirming GPS burst may run
    val PRESETS = intArrayOf(40, 60, 80)

    /** The rule value the phone accepts: 0 (off) or 20..200 km/h. */
    fun clean(v: Int): Int = if (v in 20..200) v else 0

    fun kmh(ms: Float): Double = ms * 3.6

    /**
     * Speed of one fix in km/h, or null when it proves nothing: accuracy missing / worse than [MAX_ACC_M], speed accuracy
     * (when the phone has it) worse than [MAX_SPEED_ACC_MS], or no speed at all.
     */
    fun fixKmh(hasSpeed: Boolean, speedMs: Float, hasAcc: Boolean, accM: Float, speedAccMs: Float?): Double? {
        if (!hasAcc || accM > MAX_ACC_M) return null
        if (speedAccMs != null && speedAccMs > MAX_SPEED_ACC_MS) return null
        if (!hasSpeed || speedMs < 0f || speedMs.isNaN()) return null
        return kmh(speedMs)
    }

    /**
     * Fallback for a fix with no speed: distance / time to the previous good fix, only when they are 5..60 s apart. Both
     * fixes' accuracy radii are taken off the distance, so it is a lower bound of the real speed (never an over-estimate
     * from GPS jitter); a bend in the road can only make it lower still.
     */
    fun pairKmh(prevT: Long, prevLat: Double, prevLng: Double, prevAcc: Float, t: Long, lat: Double, lng: Double, acc: Float): Double? {
        val dt = t - prevT
        if (dt !in PAIR_MIN_MS..PAIR_MAX_MS) return null
        val d = maxOf(0.0, Track.meters(prevLat, prevLng, lat, lng) - prevAcc - acc)
        return d / (dt / 1000.0) * 3.6
    }

    /** First look at a (history) fix: is it worth a short confirming GPS burst? */
    fun candidate(limit: Int, kmh: Double?): Boolean = limit > 0 && kmh != null && kmh > limit

    /** The last [NEED] readings are all over [limit] (a null / slow reading in the middle resets the run). */
    fun confirmed(limit: Int, readings: List<Double?>): Boolean =
        limit > 0 && readings.size >= NEED && readings.takeLast(NEED).all { it != null && it > limit }

    /** Cooldown over? [lastAt] = 0 when never alerted. */
    fun due(lastAt: Long, now: Long): Boolean = lastAt <= 0L || now < lastAt || now - lastAt >= COOLDOWN_MS

    /** The slowest of the last [NEED] readings (what the alert says: "at least this fast"), rounded. */
    fun alertKmh(readings: List<Double?>): Int = Math.round(readings.takeLast(NEED).filterNotNull().minOrNull() ?: 0.0).toInt()
}
