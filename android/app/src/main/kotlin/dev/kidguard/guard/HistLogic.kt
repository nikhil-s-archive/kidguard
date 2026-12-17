package dev.kidguard

import java.util.Calendar
import java.util.TimeZone

/** Pure part of the log / event history ([HistDb]): day keys in the phone's time zone, retention, per-day counts. Unit-tested. */
object HistLogic {
    // no age / row cap any more (owner 2026-12-07): only the storage guard below deletes old rows
    const val DAY_ROWS = 500             // rows in one day answer (newest kept)
    const val DAY_BYTES = 80_000         // ev + lg are trimmed to this; + app sessions (`use`, <= ~12 KB): relay stores <= 100 KB per day
    const val TRIM_EVERY_MS = 3_600_000L
    private val DAY = Regex("^\\d{4}-\\d\\d-\\d\\d$")

    fun validDay(d: String?): Boolean = d != null && DAY.matches(d)

    /** `yyyy-MM-dd` of [t] in [tz]. */
    fun dayKey(t: Long, tz: TimeZone): String {
        val c = Calendar.getInstance(tz).apply { timeInMillis = t }
        return "%04d-%02d-%02d".format(c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH))
    }

    /** [start, end) in ms of the local day [day] (23 / 25 h on a DST change); null when [day] is not a date. */
    fun dayRange(day: String, tz: TimeZone): Pair<Long, Long>? {
        if (!validDay(day)) return null
        val c = Calendar.getInstance(tz).apply {
            isLenient = false; clear()
            runCatching { set(day.substring(0, 4).toInt(), day.substring(5, 7).toInt() - 1, day.substring(8, 10).toInt()); timeInMillis }.getOrNull() ?: return null
        }
        val s = c.timeInMillis; c.add(Calendar.DAY_OF_MONTH, 1)
        return s to c.timeInMillis
    }

    /** Rows per local day for the times [ts] (nothing in the future); days without rows are absent. */
    fun counts(ts: LongArray, tz: TimeZone, now: Long): Map<String, Int> {
        val out = java.util.TreeMap<String, Int>(); val min = 0L
        var lastS = 0L; var lastE = -1L; var lastK = ""   // consecutive rows are mostly the same day: one Calendar per day, not per row
        for (t in ts) {
            if (t < min || t > now + 86_400_000L) continue
            if (t < lastS || t >= lastE) { lastK = dayKey(t, tz); dayRange(lastK, tz)?.let { lastS = it.first; lastE = it.second } }
            out[lastK] = (out[lastK] ?: 0) + 1
        }
        return out
    }

    // ---- storage guard (pure) ----
    const val DAY_MS = 86_400_000L
    const val GB = 1L shl 30
    const val MARGIN = 100L shl 20
    const val FLOOR_DAYS = 7
    const val GUARD_EVERY_MS = 3_600_000L
    const val WRITES_CHECK = 500
    const val TRIM_NOTE_MS = DAY_MS
    const val TRACK_ANSWER = 20_000
    const val DAY_TRK = 1500
    const val DAY_BAT = 400
    const val MAX_EXPORT = 45L shl 20     // relay file channel: 50 MB per file
    /** Every kind that exists (stats, clear, storage guard). `shot` = the photo FILES (wrong-PIN `shots/`, remote `snaps/`): file-backed, no table. */
    val KINDS = listOf("log", "ev", "trk", "bat", "chat", "file", "use", "shot")
    /** What a backup file can hold: rows only. Photo files are NOT in it (a backup of every JPEG would be hundreds of MB). */
    val EXPORT_KINDS = listOf("log", "ev", "trk", "bat", "chat", "file", "use")
    const val KINDS_ALL = "log,ev,trk,bat,chat,file,use,shot"

    /** Free space under which the oldest rows go: max(1 GB, 5 % of the partition). */
    fun spaceLimit(total: Long) = maxOf(GB, total / 20)
    fun low(free: Long, total: Long) = free < spaceLimit(total)
    fun spaceTarget(total: Long) = spaceLimit(total) + MARGIN

    /**
     * [days] = (UTC day start ms, estimated bytes), oldest first. The time before which rows go so that about [need] bytes are freed,
     * whole days only, never a day newer than [floorDays] days ago. 0 = nothing to delete.
     */
    fun trimCut(days: List<Pair<Long, Long>>, need: Long, now: Long, floorDays: Int = FLOOR_DAYS): Long {
        if (need <= 0) return 0
        val floor = now - floorDays * DAY_MS
        var freed = 0L; var cut = 0L
        for ((d, b) in days) { val end = d + DAY_MS; if (end > floor) break; freed += b; cut = end; if (freed >= need) break }
        return cut
    }

    /** "log,trk" -> [log, trk] in a fixed order; unknown names dropped; null / blank = all of [from] (KINDS, or EXPORT_KINDS for a backup). */
    fun kinds(s: String?, from: List<String> = KINDS): List<String> {
        if (s.isNullOrBlank()) return from
        val w = s.split(',', '+', ' ').map { it.trim() }.toSet()
        return from.filter { it in w }
    }

    /**
     * Rows of the same UTC day merged: [a] and [b] are (day start ms, bytes) oldest first, the result too (what the guard feeds [trimCut]
     * when several tables / the photo folders each report their own days).
     */
    fun mergeDays(vararg lists: List<Pair<Long, Long>>): List<Pair<Long, Long>> {
        val m = java.util.TreeMap<Long, Long>()
        for (l in lists) for ((d, b) in l) m[d] = (m[d] ?: 0L) + b
        return m.map { it.key to it.value }
    }

    /** Files (modified time, bytes) bucketed per UTC day start: (day start, bytes) oldest first. */
    fun fileDays(files: List<Pair<Long, Long>>): List<Pair<Long, Long>> =
        mergeDays(files.map { (t, b) -> (Math.floorDiv(t, DAY_MS) * DAY_MS) to b })

    // ---- row size estimates (bytes in the file, indexes included): measured with sqlite3 dbstat on 20k rows, 2026-12-07; fixed part per row ----
    const val ROW_LOG = 32; const val ROW_TRK = 32; const val ROW_BAT = 24
    const val ROW_CHAT = 76      // + length(text) + length(att json): 20k rows of 33-char text = 108 B/row (table + 2 indexes)
    const val ROW_FILE = 92      // + length(name + mime + loc): 20k rows = 164 B/row with a 73-char name + mime + content URI

    /** Evenly thinned to at most [max] points, the last one always kept. */
    fun <T> thin(a: List<T>, max: Int): List<T> {
        if (a.size <= max || max < 2) return a
        val out = ArrayList<T>(max); val step = (a.size - 1).toDouble() / (max - 1)
        for (i in 0 until max) out += a[Math.round(i * step).toInt().coerceAtMost(a.size - 1)]
        return out
    }

    /** `yyyy-MM-ddTHH:mm:ssZ` (UTC). */
    fun isoUtc(t: Long): String = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(java.util.Date(t))

    // ---- screen-time days (kind `use`, 0.9.85): one compact row per finished local day, computed from UsageStats sessions ----
    const val MAX_STATS_DAYS = 400
    const val STATS_RELAY_BYTES = 150_000   // the worker keeps <= 160 KB per answer
    /** One day of use: [ms] total of the counted apps, [apps] pkg -> ms, [h] minutes per local hour (24), [first] / [last] = minutes since midnight of the first start / last end (-1 = no use). */
    class DayUse(val ms: Long, val apps: Map<String, Long>, val h: IntArray, val first: Int, val last: Int, val unl: Int = -1)   // unl = unlocks (0.9.90), -1 = unknown

    const val EV_SCREEN_ON = 15; const val EV_KEYGUARD_HIDDEN = 18
    /** Unlocks of a day from its usage event types: KEYGUARD_HIDDEN (API 28+); a phone without a lock screen sends none, so SCREEN_INTERACTIVE counts instead. */
    fun unlockCount(types: List<Int>): Int = types.count { it == EV_KEYGUARD_HIDDEN }.let { if (it > 0) it else types.count { t -> t == EV_SCREEN_ON } }

    /** Sessions clipped to [from, to) -> [DayUse]; only packages [keep] says yes to count (the kid's own apps, never the protected ones). Hours run from [from], the 24th takes the rest of a 25 h day. */
    fun dayUse(ses: List<UsageStatsLogic.Ses>, from: Long, to: Long, keep: (String) -> Boolean): DayUse {
        val apps = HashMap<String, Long>(); val hm = LongArray(24); var f = Long.MAX_VALUE; var l = Long.MIN_VALUE
        val hour = 3_600_000L
        for (s in ses) {
            if (!keep(s.pkg)) continue
            val a = maxOf(s.start, from); val b = minOf(s.end, to)
            if (b <= a) continue
            apps[s.pkg] = (apps[s.pkg] ?: 0L) + (b - a)
            f = minOf(f, a); l = maxOf(l, b)
            var t = a
            while (t < b) {
                val i = ((t - from) / hour).toInt().coerceIn(0, 23)
                val e = if (i == 23) b else minOf(b, from + (i + 1) * hour)
                hm[i] += e - t; t = e
            }
        }
        val h = IntArray(24) { ((hm[it] + 30_000) / 60_000).toInt().coerceIn(0, 60) }
        return DayUse(apps.values.sum(), apps, h, if (f == Long.MAX_VALUE) -1 else ((f - from) / 60_000).toInt(), if (l == Long.MIN_VALUE) -1 else ((l - from) / 60_000).toInt())
    }

    /** Counters of one day from the log: `blk` = lock lines (log kind `suspended`), `req` = "asked for more time" (`more`), `reqOk` = parent said yes (`answer_yes`, written since 0.9.85). */
    const val K_BLK = "suspended"; const val K_REQ = "more"; const val K_REQ_OK = "answer_yes"
    class Cnt { var blk = 0; var req = 0; var reqOk = 0 }
    fun countKinds(rows: Sequence<Pair<Long, String>>, tz: TimeZone): Map<String, Cnt> {
        val out = java.util.TreeMap<String, Cnt>()
        for ((t, k) in rows) {
            val c = when (k) { K_BLK -> 1; K_REQ -> 2; K_REQ_OK -> 3; else -> 0 }
            if (c == 0) continue
            val x = out.getOrPut(dayKey(t, tz)) { Cnt() }
            when (c) { 1 -> x.blk++; 2 -> x.req++; else -> x.reqOk++ }
        }
        return out
    }

    /** Battery of one day: [chg] minutes charging (a point with charging on counts until the next one, at most [BatLog.GAP_MS]), [low] times it fell to <= 15 %, [min] lowest percent. */
    class BatDay(var chg: Int = 0, var low: Int = 0, var min: Int = 100)
    fun batDays(rows: Sequence<Triple<Long, Int, Int>>, tz: TimeZone): Map<String, BatDay> {
        val out = java.util.TreeMap<String, BatDay>()
        var pt = 0L; var pp = -1; var pg = 0; var pk = ""
        for ((t, p, g) in rows) {
            val k = dayKey(t, tz); val d = out.getOrPut(k) { BatDay() }
            if (pp >= 0 && pg == 1 && t > pt) out.getOrPut(pk) { BatDay() }.let { it.chg += (minOf(t - pt, BatLog.GAP_MS) / 60_000).toInt() }
            if (p <= 15 && (pp < 0 || pp > 15)) d.low++
            if (p < d.min) d.min = p
            pt = t; pp = p; pg = g; pk = k
        }
        return out
    }

    /** Points per local day and km (hops faster than 5 km/min are GPS jumps and skipped; a hop across midnight counts for neither day). */
    /**
     * GPS spike (owner 2026-12-10: a fix 3 km off for a minute, then back on the road = +6 km): [run] (1..[SPIKE_RUN] points,
     * each {t, lat, lon}) between the kept point [a] and the next [c]: its first point >= [SPIKE_M] from a, its last >= SPIKE_M
     * from c, the detour (out + back) >= 2.5 x a-c (the road may go on meanwhile: owner case out 3.7, back 2.3, a-c 1.5 km),
     * within [SPIKE_MS], going out or back faster than [SPIKE_V] (90 km/h). A real out-and-back
     * (shop and home at 5-min steps) is slower and stays. Same rule as the page's `journey.clean` (tab-where.js).
     */
    const val SPIKE_M = 800.0; const val SPIKE_V = 25.0; const val SPIKE_RUN = 3; const val SPIKE_MS = 60 * 60_000L   // a still phone stores one point per 10-60 min (Track.gapFor)
    fun spike(a: DoubleArray, run: List<DoubleArray>, c: DoubleArray): Boolean {
        if (run.isEmpty() || run.size > SPIKE_RUN || c[0] - a[0] > SPIKE_MS) return false
        val f = run.first(); val l = run.last()
        val out = Track.meters(a[1], a[2], f[1], f[2]); val back = Track.meters(l[1], l[2], c[1], c[2])
        if (out < SPIKE_M || back < SPIKE_M || out + back < 2.5 * Track.meters(a[1], a[2], c[1], c[2])) return false
        fun v(x: DoubleArray, y: DoubleArray) = Track.meters(x[1], x[2], y[1], y[2]) / maxOf(1.0, (y[0] - x[0]) / 1000.0)
        return v(a, f) > SPIKE_V || v(l, c) > SPIKE_V
    }
    /**
     * Spike check at record time (any step, 1..60 min: the read-time [spike] needs 1-2 min steps to see the speed). A history fix
     * [SPIKE_M] or more from the last stored point, with no GPS motion behind it (not GPS, or GPS saying under 2 m/s), is asked
     * again of GPS alone ([confirmUse]). Real trips at long steps pass: their GPS answer lands near the new fix.
     */
    fun confirmNeeded(lastLat: Double?, lastLon: Double?, lat: Double, lon: Double, gps: Boolean, speedMs: Float?): Boolean =
        lastLat != null && lastLon != null && Track.meters(lastLat, lastLon, lat, lon) >= SPIKE_M && !(gps && speedMs != null && speedMs >= 2f)
    /** The GPS answer [c] (lat, lon) is [SPIKE_M] or more from the fix [l]: the fix was off, store the GPS one instead. */
    fun confirmUse(lLat: Double, lLon: Double, cLat: Double, cLon: Double): Boolean = Track.meters(lLat, lLon, cLat, cLon) >= SPIKE_M

    /** Streaming spike filter: [add] points in time order, [out] gets the kept ones (at most [SPIKE_RUN] held back); [flush] at the end. */
    class Spikes(private val out: (Long, Double, Double, Int) -> Unit) {
        private var a: DoubleArray? = null; private val buf = ArrayList<DoubleArray>(SPIKE_RUN + 1)
        fun add(t: Long, lat: Double, lon: Double, acc: Int = 0) { buf += doubleArrayOf(t.toDouble(), lat, lon, acc.toDouble()); step(false) }
        fun flush() = step(true)
        private fun step(end: Boolean) {
            while (buf.isNotEmpty()) {
                val a0 = a
                if (a0 != null && buf.size >= 2) {
                    val k = (1..minOf(SPIKE_RUN, buf.size - 1)).firstOrNull { spike(a0, buf.subList(0, it), buf[it]) }
                    if (k != null) { repeat(k) { buf.removeAt(0) }; continue }
                }
                // buf[0] can still turn out a spike only while it is far from a and fewer than SPIKE_RUN + 1 points are known
                val wait = !end && a0 != null && buf.size <= SPIKE_RUN && Track.meters(a0[1], a0[2], buf[0][1], buf[0][2]) >= SPIKE_M
                if (wait) return
                val p = buf.removeAt(0); a = p; out(p[0].toLong(), p[1], p[2], p[3].toInt())
            }
        }
    }

    /**
     * GPS jitter (owner 2026-12-10: a phone left at home at night wanders tens to hundreds of metres): a point within
     * max(100 m = the stop radius, twice the worse accuracy of the two, at most 300 m) of the spot it stays at counts AT that spot (no km, the stop
     * stays whole); a much sharper fix (accuracy under half) moves the spot to it. Same rule as the page's `journey.snap`.
     */
    class Snap {
        private var has = false; private var la = 0.0; private var lo = 0.0; private var acc = 0
        /** The point to count: the spot when [lat], [lon] is jitter around it, else the point itself (the new spot). */
        fun at(lat: Double, lon: Double, a: Int): Pair<Double, Double> {
            if (has) {
                val j = maxOf(100.0, minOf(300.0, 2.0 * maxOf(acc, a)))
                if (Track.meters(la, lo, lat, lon) <= j && !(a > 0 && a < acc / 2.0)) return la to lo
            }
            has = true; la = lat; lo = lon; acc = a
            return lat to lon
        }
    }

    class DayKm(private val tz: TimeZone) {
        private val sn = Snap()
        private val f = Spikes { t, lat, lon, acc -> sn.at(lat, lon, acc).let { (a, o) -> feed(t, a, o) } }
        private val n0 = java.util.TreeMap<String, Int>(); private val km0 = java.util.TreeMap<String, Double>()
        val n: Map<String, Int> get() { f.flush(); return n0 }
        val km: Map<String, Double> get() { f.flush(); return km0 }
        private var s = 0L; private var e = -1L; private var key = ""
        private var lt = 0L; private var la = 0.0; private var lo = 0.0; private var lk = ""; private var has = false
        fun add(t: Long, lat: Double, lon: Double, acc: Int = 0) = f.add(t, lat, lon, acc)
        private fun feed(t: Long, lat: Double, lon: Double) {
            if (t < s || t >= e) { key = dayKey(t, tz); dayRange(key, tz)?.let { s = it.first; e = it.second } }
            n0[key] = (n0[key] ?: 0) + 1
            if (has && lk == key && t > lt) {
                val m = Track.meters(la, lo, lat, lon)
                if (m / ((t - lt) / 60_000.0) <= 5000.0) km0[key] = (km0[key] ?: 0.0) + m / 1000.0
            }
            has = true; lt = t; la = lat; lo = lon; lk = key
            // moving time, same rule as the page's journey.mv / stopsOf: day span minus stops (>= 2 points within 100 m for >= 5 min)
            if (!t0.containsKey(key)) t0[key] = t
            t1[key] = t
            if (cn > 0 && ck == key && Track.meters(ca, co, lat, lon) < 100.0) { cn++; ce = t; ca += (lat - ca) / cn; co += (lon - co) / cn }
            else { close(); ck = key; cs = t; ce = t; ca = lat; co = lon; cn = 1 }
        }
        private val t0 = HashMap<String, Long>(); private val t1 = HashMap<String, Long>(); private val stop = HashMap<String, Long>()
        private var ck = ""; private var cs = 0L; private var ce = 0L; private var ca = 0.0; private var co = 0.0; private var cn = 0
        private fun close() { if (cn >= 2 && ce - cs >= 300_000L) stop[ck] = (stop[ck] ?: 0L) + (ce - cs); cn = 0 }
        /** Time on the move per day (ms); call after the last add. */
        fun moving(): Map<String, Long> { f.flush(); close(); return t1.mapValues { (k, e) -> (e - (t0[k] ?: e) - (stop[k] ?: 0L)).coerceAtLeast(0L) } }
    }
}

/** Backup file ("one versioned JSON", docs/protocol.md "History storage"): header checks and row validation, pure (unit-tested). */
object HistImport {
    const val V = 1
    const val APP = "kidguard-hist"
    const val NAME = "kidguard-history"
    private val NAME_RE = Regex("^kidguard-history(?:\\.([a-z+]+))?\\.json$")

    /** Relay file name -> the kinds to merge (null = not a history file; empty string = all). */
    fun relayName(name: String): String? = NAME_RE.matchEntire(name)?.groupValues?.get(1)
    fun relayFile(kinds: List<String>) = if (kinds.size == HistLogic.EXPORT_KINDS.size) "$NAME.json" else "$NAME.${kinds.joinToString("+")}.json"

    /** Null = ok, else the error word. */
    fun headerError(app: String?, v: Int): String? = when {
        app != APP -> "bad file"
        v != V -> "bad version"
        else -> null
    }
    private fun okT(t: Long, now: Long) = t in 1..(now + HistLogic.DAY_MS)
    private fun cut(s: String?, n: Int) = (s ?: "").take(n)

    class Log(val t: Long, val k: String, val m: String)
    class Ev(val t: Long, val id: String, val kind: String, val text: String, val zone: String)
    class Trk(val t: Long, val lat: Double, val lon: Double, val acc: Int)
    class Bat(val t: Long, val pct: Int, val chg: Int)
    class Use(val d: String, val j: String)

    /** A chat entry `{id, t, from, who, text, att?}` (the thread row, the same shape as the state's `chat`) re-validated; null = not usable. */
    fun chat(o: org.json.JSONObject, now: Long): org.json.JSONObject? {
        val id = cut(o.optString("id"), 40); val t = o.optLong("t")
        return if (okT(t, now)) ChatLogic.entry(o.optString("from"), o.optString("who"), o.optString("text"), t, id, o.optJSONObject("att")) else null
    }
    /** A files-index row. [restore] (a backup): the file itself is not here, so it is "gone" and has no location; else (migration) as stored. */
    fun file(o: org.json.JSONObject, now: Long, restore: Boolean): FilesLogic.Entry? {
        val e = FilesLogic.Entry.fromJson(o) ?: return null
        if (!okT(e.at, now) || e.size < 0) return null
        val c = e.copy(name = cut(e.name, FilesLogic.MAX_NAME), mime = cut(e.mime, 80), st = cut(e.st, 12), dur = e.dur.coerceIn(0, 86_400))
        return if (restore) c.copy(st = FilesLogic.GONE, loc = "") else c.copy(loc = cut(c.loc, 400))
    }

    fun log(o: org.json.JSONObject, now: Long): Log? = if (okT(o.optLong("t"), now) && o.has("m")) Log(o.optLong("t"), cut(o.optString("k"), 40), cut(o.optString("m"), 2000)) else null
    fun ev(o: org.json.JSONObject, now: Long): Ev? =
        if (okT(o.optLong("t"), now) && o.optString("kind").isNotEmpty()) Ev(o.optLong("t"), cut(o.optString("id"), 40), cut(o.optString("kind"), 40), cut(o.optString("text"), 2000), cut(o.optString("zone"), 80)) else null
    fun trk(a: org.json.JSONArray, now: Long): Trk? {
        if (a.length() < 3) return null
        val t = a.optLong(0); val la = a.optDouble(1, 999.0); val lo = a.optDouble(2, 999.0)
        return if (okT(t, now) && la in -90.0..90.0 && lo in -180.0..180.0) Trk(t, la, lo, a.optInt(3, 0).coerceIn(0, 100_000)) else null
    }
    fun bat(a: org.json.JSONArray, now: Long): Bat? {
        if (a.length() < 2) return null
        val t = a.optLong(0); val p = a.optInt(1, -1)
        return if (okT(t, now) && p in 0..100) Bat(t, p, if (a.optInt(2) != 0) 1 else 0) else null
    }
    /** A screen-time day `{d, ms, apps, h, first, last}` re-validated and re-emitted compact; null = not usable (bad day, future day, wrong shape). */
    fun use(o: org.json.JSONObject, now: Long): Use? {
        val d = o.optString("d")
        val r = HistLogic.dayRange(d, java.util.TimeZone.getDefault()) ?: return null
        if (r.first > now + HistLogic.DAY_MS) return null
        val h = o.optJSONArray("h") ?: return null
        if (h.length() != 24) return null
        val ap = org.json.JSONObject(); val src = o.optJSONObject("apps") ?: org.json.JSONObject()
        var n = 0
        for (k in src.keys()) { val v = src.optLong(k); if (v > 0 && n++ < 300) ap.put(cut(k, 120), v.coerceAtMost(HistLogic.DAY_MS)) }
        val hh = org.json.JSONArray(); for (i in 0 until 24) hh.put(h.optInt(i).coerceIn(0, 60))
        val j = org.json.JSONObject().put("ms", o.optLong("ms").coerceIn(0, HistLogic.DAY_MS)).put("apps", ap).put("h", hh)
            .put("first", if (o.isNull("first")) org.json.JSONObject.NULL else o.optInt("first").coerceIn(0, 1500))
            .put("last", if (o.isNull("last")) org.json.JSONObject.NULL else o.optInt("last").coerceIn(0, 1500))
        return Use(d, j.toString())
    }
}

/** The one-time move of the prefs thread (pure, unit-tested): entries oldest first, bad ones skipped, no cap. */
object HistMigrate {
    fun chat(a: org.json.JSONArray, now: Long): List<org.json.JSONObject> =
        (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { HistImport.chat(it, now) }
}
