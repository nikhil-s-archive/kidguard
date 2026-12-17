package dev.kidguard

/**
 * Pure rules for the parent alerts of 0.9.90 (Android-free, unit-tested):
 * - `unusual`: an app used >= [RATIO] x its average of the previous 7 days and >= [MIN_MS] today, or an app installed today and used > [NEW_MS].
 * - `watchOpen`: a watched app comes to the front for the first time today.
 * Each fires once per app per local day ([Store] keeps the day's keys).
 */
object UnusualLogic {
    const val RATIO = 3
    const val MIN_MS = 60 * 60_000L
    const val NEW_MS = 30 * 60_000L
    const val DAYS = 7

    class Hit(val pkg: String, val todayMs: Long, val avgMs: Long, val installed: Boolean)

    /** Average per day over the previous [DAYS] days: [sumMs] / [DAYS] (days without data count as 0). */
    fun avgMs(sumMs: Long): Long = sumMs / DAYS

    /**
     * [today] pkg -> ms, [avg] pkg -> average ms of the last 7 days (absent = 0), [installedToday] packages first installed today,
     * [done] packages already alerted today. Returns the new hits, biggest first.
     */
    fun pick(today: Map<String, Long>, avg: Map<String, Long>, installedToday: Set<String>, done: Set<String>): List<Hit> =
        today.mapNotNull { (p, ms) ->
            if (p in done) return@mapNotNull null
            val a = avg[p] ?: 0L
            val inst = p in installedToday
            when {
                inst && ms > NEW_MS -> Hit(p, ms, a, true)
                ms >= MIN_MS && ms >= RATIO * a -> Hit(p, ms, a, false)
                else -> null
            }
        }.sortedByDescending { it.todayMs }

    /** Packages worth looking up an install time for: used enough today for the "new app" rule. */
    fun installCandidates(today: Map<String, Long>, done: Set<String>): Set<String> = today.filter { it.value > NEW_MS && it.key !in done }.keys

    /** Watched apps in front now and not yet reported today: [current] is the foreground package or null. */
    fun watchHit(watch: Set<String>, current: String?, done: Set<String>): String? = current?.takeIf { it in watch && it !in done }

    /** "1h05" / "42m": language-neutral duration for event texts. */
    fun dur(ms: Long): String { val m = (ms / 60_000).toInt(); return if (m >= 60) "${m / 60}h${(m % 60).toString().padStart(2, '0')}" else "${m}m" }

    /** Day-keyed once-set: returns the set for [day], empty when [storedDay] is another day. */
    fun doneFor(storedDay: String, stored: Set<String>, day: String): Set<String> = if (storedDay == day) stored else emptySet()
}
