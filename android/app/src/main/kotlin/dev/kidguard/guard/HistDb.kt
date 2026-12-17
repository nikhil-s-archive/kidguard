package dev.kidguard

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.StatFs
import android.util.JsonReader
import android.util.JsonToken
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.TimeZone
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The phone's history, in one SQLite file `kghist.db`, NO age or row cap (owner 2026-12-07, "cứ limit làm gì"): table `h` (log lines + events),
 * `trk` (location points), `bat` (battery points). Only the storage guard ([guardNow]) deletes old rows, when the phone runs low on space.
 * The state JSON still carries only small tails (Store prefs / the last 2 days). The page asks for one day ([day]) over LAN
 * (`GET /api/logday?day=`) or the relay (sync reply `logday`, then PUT). Writes go through one background thread so the
 * Guard tick never waits on disk. Prefs rows (log / events 50 each, track, batLog) are imported once. Wiped on a successful release ([wipe]).
 * Backup file: [export] / [importFrom] (docs/protocol.md "History storage").
 */
object HistDb {
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "KG-hist").apply { isDaemon = true } }
    @Volatile private var db: SQLiteDatabase? = null
    @Volatile private var writes = 0
    @Volatile private var guardAt = 0L
    @Volatile private var kmCache: Pair<Long, JSONObject>? = null   // (trk rows, newest t) key -> summary
    @Volatile private var statCache: JSONObject? = null
    @Volatile private var statAt = 0L
    private const val STAT_MS = 600_000L
    private const val CH = "histtrim"
    private const val NOTE = 0x4b480001

    private class Helper(val ctx: Context) : SQLiteOpenHelper(ctx, "kghist.db", null, 5) {
        init { setWriteAheadLoggingEnabled(true) }   // readers never wait for the writer; the log is checkpointed by SQLite
        override fun onCreate(d: SQLiteDatabase) {
            // s: 0 = log line (k kind, x message), 1 = event (k kind, x text, z zone id, e event id)
            d.execSQL("CREATE TABLE h (id INTEGER PRIMARY KEY AUTOINCREMENT, s INTEGER NOT NULL, t INTEGER NOT NULL, k TEXT NOT NULL, x TEXT NOT NULL, z TEXT NOT NULL, e TEXT NOT NULL)")
            d.execSQL("CREATE INDEX h_t ON h(t)")
            runCatching {   // the rows prefs still hold (50 + 50), once
                val st = Store.of(ctx); val lg = st.logs(); val ev = st.events()
                for (i in 0 until lg.length()) lg.optJSONObject(i)?.let { d.insert("h", null, row(0, it.optLong("t"), it.optString("k"), it.optString("m"), "", "")) }
                for (i in 0 until ev.length()) ev.optJSONObject(i)?.let { d.insert("h", null, row(1, it.optLong("t"), it.optString("kind"), it.optString("text"), it.optString("zone"), it.optString("id"))) }
            }.onFailure { Log.w("KidGuard", "hist import", it) }
            tables(d)
        }
        override fun onUpgrade(d: SQLiteDatabase, o: Int, n: Int) { tables(d) }
        /** v2: trk + bat (time is the key: a repeated point merges away) and a unique key on h so a backup can be merged twice. */
        private fun tables(d: SQLiteDatabase) {
            d.execSQL("CREATE TABLE IF NOT EXISTS trk (t INTEGER PRIMARY KEY, a REAL NOT NULL, o REAL NOT NULL, c INTEGER NOT NULL)")
            d.execSQL("CREATE TABLE IF NOT EXISTS bat (t INTEGER PRIMARY KEY, p INTEGER NOT NULL, g INTEGER NOT NULL)")
            d.execSQL("DELETE FROM h WHERE id NOT IN (SELECT MIN(id) FROM h GROUP BY s, t, k, e)")
            d.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS h_u ON h(s, t, k, e)")
            // v3 (2026-12-07): family chat + shared-files index, no cap (were prefs JSON: 100 / 100 + 50 entries)
            d.execSQL(HistRows.T_CHAT); d.execSQL(HistRows.T_FILE); HistRows.INDEXES.forEach { d.execSQL(it) }
            // v4 (2026-12-08, 0.9.85): one compact JSON row per finished local day of screen time, kept for good (UsageStats keeps ~7-10 days)
            d.execSQL("CREATE TABLE IF NOT EXISTS use (d TEXT PRIMARY KEY, j TEXT NOT NULL)")
            // v5 (2026-12-10, 0.9.95): GPS speed of a track point, km/h, -1 = none (not GPS or no Doppler speed)
            val hasS = d.rawQuery("PRAGMA table_info(trk)", null).use { c -> var f = false; while (c.moveToNext()) if (c.getString(1) == "s") f = true; f }
            if (!hasS) d.execSQL("ALTER TABLE trk ADD COLUMN s INTEGER NOT NULL DEFAULT -1")
        }
    }

    private fun row(s: Int, t: Long, k: String, x: String, z: String, e: String) = ContentValues().apply {
        put("s", s); put("t", t); put("k", k); put("x", x); put("z", z); put("e", e)
    }

    /** The file exists (release deletes it: code that only CLEARS must not create a new one). */
    fun exists(ctx: Context): Boolean = ctx.applicationContext.getDatabasePath("kghist.db").exists()
    /** The open database (opened + migrated on first use: not on the main thread the first time). */
    fun raw(ctx: Context): SQLiteDatabase = db(ctx)
    @Synchronized private fun db(ctx: Context): SQLiteDatabase = db ?: openDb(ctx.applicationContext).also { db = it }

    private fun openDb(app: Context): SQLiteDatabase {
        val d = Helper(app).writableDatabase
        // deleted rows must give their space back (the storage guard needs it): incremental auto-vacuum, switched on once for an older file
        runCatching { if (d.rawQuery("PRAGMA auto_vacuum", null).use { it.moveToFirst() && it.getInt(0) == 2 }.not()) { d.execSQL("PRAGMA auto_vacuum = 2"); d.execSQL("VACUUM") } }
            .onFailure { Log.w("KidGuard", "hist vacuum", it) }
        runCatching { migrate(d, Store.of(app), app) }.onFailure { Log.w("KidGuard", "hist migrate", it) }
        return d
    }

    /** The prefs arrays `track` / `batLog` (before 2026-12-07) into the tables, once; the pref goes only after the rows are in. */
    private fun migrate(d: SQLiteDatabase, st: Store, app: Context) {
        st.legacyArray("track")?.let { a ->
            d.beginTransaction()
            try {
                for (i in 0 until a.length()) a.optJSONArray(i)?.let { q -> d.insertWithOnConflict("trk", null, trkRow(q.optLong(0), q.optDouble(1), q.optDouble(2), q.optInt(3)), SQLiteDatabase.CONFLICT_IGNORE) }
                d.setTransactionSuccessful()
            } finally { d.endTransaction() }
            st.seedTrackLast(if (a.length() > 0) a.optJSONArray(a.length() - 1) else null)
            st.dropLegacyHist("track")
        }
        st.legacyArray("batLog")?.let { a ->
            d.beginTransaction()
            try {
                for (i in 0 until a.length()) a.optJSONArray(i)?.let { q -> d.insertWithOnConflict("bat", null, batRow(q.optLong(0), q.optInt(1), q.optInt(2)), SQLiteDatabase.CONFLICT_IGNORE) }
                d.setTransactionSuccessful()
            } finally { d.endTransaction() }
            st.dropLegacyHist("batLog")
        }
        // chat thread (prefs "chat", last 100) and the files index (prefs "kgfiles" idx, <= 100 + 50): one transaction each, the pref goes after the rows are in
        st.legacyArray("chat")?.let { a ->
            val now = System.currentTimeMillis()
            d.beginTransaction()
            try { HistMigrate.chat(a, now).forEach { HistRows.chatAdd(d, it) }; d.setTransactionSuccessful() } finally { d.endTransaction() }
            st.dropLegacyHist("chat")
        }
        val fp = app.getSharedPreferences("kgfiles", Context.MODE_PRIVATE)
        fp.getString("idx", null)?.let { idx ->
            d.beginTransaction()
            try { FilesLogic.parseIndex(idx).forEach { HistRows.fileUpsert(d, it) }; d.setTransactionSuccessful() } finally { d.endTransaction() }
            fp.edit().remove("idx").apply()
        }
    }
    private fun trkRow(t: Long, la: Double, lo: Double, acc: Int, spd: Int = -1) = ContentValues().apply { put("t", t); put("a", la); put("o", lo); put("c", acc); put("s", spd) }
    private fun batRow(t: Long, p: Int, g: Int) = ContentValues().apply { put("t", t); put("p", p); put("g", g) }

    /** A log line ([Store.log]); queued, returns at once. */
    fun addLog(ctx: Context, t: Long, kind: String, msg: String) = enqueue(ctx) { it.insertWithOnConflict("h", null, row(0, t, kind, msg, "", ""), SQLiteDatabase.CONFLICT_IGNORE) }
    /** An event ([Store.addEvent]); queued, returns at once. */
    fun addEvent(ctx: Context, t: Long, id: String, kind: String, text: String, zone: String?) = enqueue(ctx) { it.insertWithOnConflict("h", null, row(1, t, kind, text, zone ?: "", id), SQLiteDatabase.CONFLICT_IGNORE) }
    /** A location point that passed [Track.shouldStore]. */
    fun addTrack(ctx: Context, t: Long, lat: Double, lon: Double, acc: Int, spd: Int = -1) = enqueue(ctx) { kmCache = null; it.insertWithOnConflict("trk", null, trkRow(t, lat, lon, acc, spd), SQLiteDatabase.CONFLICT_IGNORE) }
    /** A battery point ([BatLog] decides when). */
    fun addBat(ctx: Context, t: Long, pct: Int, chg: Int) = enqueue(ctx) { it.insertWithOnConflict("bat", null, batRow(t, pct, chg), SQLiteDatabase.CONFLICT_IGNORE) }

    private fun enqueue(ctx: Context, work: (SQLiteDatabase) -> Unit) {
        val app = ctx.applicationContext
        io.execute {
            runCatching { work(db(app)); if (++writes >= HistLogic.WRITES_CHECK) { writes = 0; guardNow(app) } }.onFailure { Log.w("KidGuard", "hist write", it) }
        }
    }

    // ---------------------------------------------------------------- reads

    /** The newest event row id (0 = none, -1 = the read failed: skip, not a wipe): Telegram's event cursor starts there. Disk read: not on the main thread. */
    fun lastEventId(ctx: Context): Long = runCatching {
        db(ctx).rawQuery("SELECT MAX(id) FROM h WHERE s = 1", null).use { c -> if (c.moveToFirst()) c.getLong(0) else 0L }
    }.getOrElse { Log.w("KidGuard", "hist last", it); -1L }

    /** Event rows after row [after], oldest first, shaped like the state's `events` (`{id, t, kind, text, zone?}`), with their row id. */
    fun eventsAfter(ctx: Context, after: Long, n: Int): List<Pair<Long, JSONObject>> = runCatching {
        db(ctx).rawQuery("SELECT id, t, k, x, z, e FROM h WHERE s = 1 AND id > ? ORDER BY id LIMIT ?", arrayOf(after.toString(), n.toString())).use { c ->
            val out = ArrayList<Pair<Long, JSONObject>>(c.count)
            while (c.moveToNext()) out += c.getLong(0) to JSONObject().put("id", c.getString(5)).put("t", c.getLong(1)).put("kind", c.getString(2))
                .put("text", c.getString(3)).apply { if (c.getString(4).isNotEmpty()) put("zone", c.getString(4)) }
            out
        }
    }.getOrElse { Log.w("KidGuard", "hist after", it); emptyList() }

    /** Location points with [from] <= t < [to], oldest first, at most [limit] (the newest kept); second = true when older ones were left out. */
    fun track(ctx: Context, from: Long, to: Long, limit: Int): Pair<JSONArray, Boolean> = runCatching {
        db(ctx).rawQuery("SELECT t, a, o, c, s FROM trk WHERE t >= ? AND t < ? ORDER BY t DESC LIMIT ?", arrayOf(from.toString(), to.toString(), (limit + 1).toString())).use { c ->
            val l = ArrayList<JSONArray>(minOf(c.count, limit))
            var cut = false
            while (c.moveToNext()) { if (l.size >= limit) { cut = true; break }; l += JSONArray().put(c.getLong(0)).put(c.getDouble(1)).put(c.getDouble(2)).put(c.getInt(3)).apply { if (c.getInt(4) >= 0) put(c.getInt(4)) } }
            l.reverse(); JSONArray(l) to cut
        }
    }.getOrElse { Log.w("KidGuard", "hist track", it); JSONArray() to false }

    /** Battery points with [from] <= t < [to], oldest first, at most [limit] (the newest kept). */
    fun bat(ctx: Context, from: Long, to: Long, limit: Int): JSONArray = runCatching {
        db(ctx).rawQuery("SELECT t, p, g FROM bat WHERE t >= ? AND t < ? ORDER BY t DESC LIMIT ?", arrayOf(from.toString(), to.toString(), limit.toString())).use { c ->
            val l = ArrayList<JSONArray>(minOf(c.count, limit))
            while (c.moveToNext()) l += JSONArray().put(c.getLong(0)).put(c.getInt(1)).put(c.getInt(2))
            l.reverse(); JSONArray(l)
        }
    }.getOrElse { Log.w("KidGuard", "hist bat", it); JSONArray() }

    fun lastBat(ctx: Context): JSONArray? = runCatching {
        db(ctx).rawQuery("SELECT t, p, g FROM bat ORDER BY t DESC LIMIT 1", null).use { c -> if (c.moveToFirst()) JSONArray().put(c.getLong(0)).put(c.getInt(1)).put(c.getInt(2)) else null }
    }.getOrNull()

    /** `{"yyyy-MM-dd": {"n": points, "km": x.x, "mv": ms on the move (0.9.88)}}` for every day with location points; cached until the next point. */
    fun trackDays(ctx: Context, tz: TimeZone = TimeZone.getDefault()): JSONObject = runCatching {
        val d = db(ctx)
        val key = d.rawQuery("SELECT COUNT(*), IFNULL(MAX(t), 0) FROM trk", null).use { c -> c.moveToFirst(); c.getLong(0) * 31 + c.getLong(1) }
        kmCache?.takeIf { it.first == key }?.let { return it.second }
        val k = HistLogic.DayKm(tz)
        d.rawQuery("SELECT t, a, o, c FROM trk ORDER BY t", null).use { c -> while (c.moveToNext()) k.add(c.getLong(0), c.getDouble(1), c.getDouble(2), c.getInt(3)) }
        val o = JSONObject()
        val mv = k.moving()
        k.n.forEach { (day, n) -> o.put(day, JSONObject().put("n", n).put("km", Math.round((k.km[day] ?: 0.0) * 10) / 10.0).put("mv", mv[day] ?: 0L)) }
        kmCache = key to o; o
    }.getOrElse { Log.w("KidGuard", "hist days", it); JSONObject() }

    /** Everything gone (release): the file, not just the rows. Queued behind pending writes. */
    fun wipe(ctx: Context) {
        val app = ctx.applicationContext
        io.execute { runCatching { synchronized(this) { db?.close(); db = null }; app.deleteDatabase("kghist.db"); statCache = null; kmCache = null } }
    }

    /**
     * One day for the parent page: `{"day", "days": {"yyyy-MM-dd": rows, every stored day}, "ev": [...], "lg": [...], "cut": bool,
     * "trk": [...], "tdays": {...}, "bat": [...]}`, ev / lg shaped like the state's `events` / `log`, oldest first. At most [HistLogic.DAY_ROWS]
     * rows and [HistLogic.DAY_BYTES] bytes (the newest kept, `cut` = true). Null when [day] is not a date.
     */
    fun day(ctx: Context, day: String, now: Long = System.currentTimeMillis(), tz: TimeZone = TimeZone.getDefault()): JSONObject? {
        val (from, to) = HistLogic.dayRange(day, tz) ?: return null
        val d = db(ctx)
        val ts = d.rawQuery("SELECT t FROM h", null).use { c ->
            val a = LongArray(c.count); var i = 0; while (c.moveToNext()) a[i++] = c.getLong(0); a
        }
        val ev = ArrayList<JSONObject>(); val lg = ArrayList<JSONObject>(); var cut = false; var bytes = 0
        d.rawQuery("SELECT s, t, k, x, z, e FROM h WHERE t >= ? AND t < ? ORDER BY t DESC, id DESC LIMIT ${HistLogic.DAY_ROWS + 1}", arrayOf(from.toString(), to.toString())).use { c ->
            var n = 0
            while (c.moveToNext()) {
                if (++n > HistLogic.DAY_ROWS) { cut = true; break }
                val o = if (c.getInt(0) == 1) JSONObject().put("id", c.getString(5)).put("t", c.getLong(1)).put("kind", c.getString(2)).put("text", c.getString(3)).apply { if (c.getString(4).isNotEmpty()) put("zone", c.getString(4)) }
                else JSONObject().put("t", c.getLong(1)).put("m", c.getString(3)).apply { if (c.getString(2).isNotEmpty()) put("k", c.getString(2)) }
                bytes += o.toString().length + 1
                if (bytes > HistLogic.DAY_BYTES) { cut = true; break }
                (if (c.getInt(0) == 1) ev else lg) += o
            }
        }
        val days = JSONObject(); HistLogic.counts(ts, tz, now).forEach { (k, v) -> days.put(k, v) }
        // app sessions: {"p": [packages], "s": [[index, start s, end s] since the day's start]} (compact: <= 600 rows ~ 10 KB)
        val use = runCatching {
            val ss = Usage.sessions(ctx, from, to); val pk = ArrayList<String>(); val ix = HashMap<String, Int>()
            JSONObject().put("s", JSONArray(ss.map { s -> JSONArray().put(ix.getOrPut(s.pkg) { pk += s.pkg; pk.size - 1 }).put((s.start - from) / 1000).put((s.end - from) / 1000) }))
                .put("p", JSONArray(pk))
        }.getOrNull()
        val trk = track(ctx, from, to, HistLogic.DAY_TRK * 4).first.let { a -> HistLogic.thin((0 until a.length()).map { a.getJSONArray(it) }, HistLogic.DAY_TRK) to (a.length() > HistLogic.DAY_TRK) }
        return JSONObject().put("day", day).put("days", days).put("cut", cut)
            .put("ev", JSONArray(ev.reversed())).put("lg", JSONArray(lg.reversed())).apply { if (use != null) put("use", use) }
            .put("trk", JSONArray(trk.first)).put("trkCut", trk.second).put("tdays", trackDays(ctx, tz)).put("bat", bat(ctx, from, to, HistLogic.DAY_BAT))
    }

    /** Relay: the parent asked for [day] (sync reply `"logday"`); PUT it. Throws on HTTP errors. */
    fun upload(ctx: Context, base: String, rid: String, token: String, day: String) {
        val body = (day(ctx, day) ?: return).toString().toByteArray()
        val c = (URL("$base/c/$rid/logday").openConnection() as HttpURLConnection).apply {
            requestMethod = "PUT"; connectTimeout = 10_000; readTimeout = 15_000; doOutput = true; instanceFollowRedirects = false
            setRequestProperty("X-KG-Token", token); setRequestProperty("Content-Type", "application/json")
        }
        try {
            c.outputStream.use { it.write(body) }
            if (c.responseCode != 200) throw RuntimeException("logday HTTP ${c.responseCode}")
        } finally { c.disconnect() }
    }


    // ---------------------------------------------------------------- screen-time days: kind `use`, GET /api/stats

    /** Day keys [lo, hi] (inclusive) of a backup's ms range [from, to). */
    private fun useRange(from: Long, to: Long): Array<String> {
        val tz = TimeZone.getDefault()
        return arrayOf(if (from <= 0) "0000-00-00" else HistLogic.dayKey(from, tz), if (to >= 4_000_000_000_000L) "9999-99-99" else HistLogic.dayKey(to - 1, tz))
    }

    /** The apps the kid's day counts (Guard feeds them with every tick); null until the first tick = every package. */
    @Volatile private var useKeep: ((String) -> Boolean)? = null
    @Volatile private var useAt = 0L
    private const val USE_BACKFILL_DAYS = 30   // Android keeps ~7-10: older days just come back empty

    private fun useJson(u: HistLogic.DayUse): JSONObject {
        val ap = JSONObject(); u.apps.entries.filter { it.value > 0 }.sortedByDescending { it.value }.forEach { ap.put(it.key, it.value) }
        return JSONObject().put("ms", u.ms).put("apps", ap).put("h", JSONArray(u.h.toList()))
            .put("first", if (u.first < 0) JSONObject.NULL else u.first).put("last", if (u.last < 0) JSONObject.NULL else u.last)
            .apply { if (u.unl >= 0) put("unl", u.unl) }
    }
    private fun computeUse(app: Context, from: Long, to: Long): HistLogic.DayUse {
        val keep = useKeep ?: { p -> p != app.packageName }
        val u = HistLogic.dayUse(Usage.sessions(app, from, to), from, to, keep)
        return HistLogic.DayUse(u.ms, u.apps, u.h, u.first, u.last, Usage.unlocks(app, from, to))
    }

    /** Sum of every app's ms over the 7 local days before [today], from the stored `use` rows: pkg -> average ms per day ([UnusualLogic.avgMs]). */
    fun useAvg(ctx: Context, today: String, now: Long, tz: TimeZone = TimeZone.getDefault()): Map<String, Long> {
        val lo = HistLogic.dayKey(Usage.midnightAgo(UnusualLogic.DAYS, now), tz)
        val sum = HashMap<String, Long>()
        db(ctx).rawQuery("SELECT j FROM use WHERE d >= ? AND d < ?", arrayOf(lo, today)).use { c ->
            while (c.moveToNext()) runCatching { val ap = JSONObject(c.getString(0)).optJSONObject("apps") ?: return@runCatching; for (k in ap.keys()) sum[k] = (sum[k] ?: 0L) + ap.optLong(k) }
        }
        return sum.mapValues { UnusualLogic.avgMs(it.value) }
    }

    /**
     * Called from the Guard tick (cheap: a time check). [apps] / [prot] = the countable and the protected packages, the same filter as the state's `history`.
     * Once per finished day, on the writer thread: every day since the last run (first run: [USE_BACKFILL_DAYS] back, whatever Android still has) is
     * computed from UsageStats sessions and stored, one row per day (replace). Needs usage access; without it nothing is marked done.
     */
    fun useTick(ctx: Context, now: Long, apps: Set<String>, prot: Set<String>) {
        useKeep = { p -> p in apps && p !in prot }
        if (now - useAt < 15 * 60_000L) return
        useAt = now
        val app = ctx.applicationContext; val st = Store.of(app)
        val tz = TimeZone.getDefault(); val yk = HistLogic.dayKey(Usage.midnightAgo(1, now), tz)
        if (st.useDone >= yk || !Usage.granted(app)) return
        io.execute { runCatching {
            val d = db(app); val done = st.useDone
            var n = 1; while (n < USE_BACKFILL_DAYS && (done.isEmpty() || HistLogic.dayKey(Usage.midnightAgo(n, now), tz) > done)) n++
            for (k in n downTo 1) {
                val from = Usage.midnightAgo(k, now); val to = Usage.midnightAgo(k - 1, now)
                val u = computeUse(app, from, to)
                if (u.ms > 0) d.insertWithOnConflict("use", null, ContentValues().apply { put("d", HistLogic.dayKey(from, tz)); put("j", useJson(u).toString()) }, SQLiteDatabase.CONFLICT_REPLACE)
            }
            st.useDone = yk; statAt = 0
        }.onFailure { Log.w("KidGuard", "hist use", it) } }
    }

    /**
     * `GET /api/stats?from=&to=` (also the relay `logday` answer): `{"days": [{d, ms, apps, h, first, last, unl?, blk, req, reqOk, bat?: {chg, low, min}}]}` oldest first,
     * local days [fromDay, toDay] (<= [HistLogic.MAX_STATS_DAYS]), only days with any data; today live from UsageStats. Null = bad range.
     * SQL by day range: `use` rows, the log kinds counted, the battery points streamed.
     */
    fun statsRange(ctx: Context, fromDay: String, toDay: String, now: Long = System.currentTimeMillis(), tz: TimeZone = TimeZone.getDefault(), live: Boolean = true): JSONObject? {
        val a = HistLogic.dayRange(fromDay, tz) ?: return null; val b = HistLogic.dayRange(toDay, tz) ?: return null
        if (b.first < a.first || b.second - a.first > HistLogic.MAX_STATS_DAYS * HistLogic.DAY_MS + 2 * 3_600_000L) return null
        val d = db(ctx); val args = arrayOf(a.first.toString(), b.second.toString())
        val days = java.util.TreeMap<String, JSONObject>()
        d.rawQuery("SELECT d, j FROM use WHERE d >= ? AND d <= ? ORDER BY d", arrayOf(fromDay, toDay)).use { c -> while (c.moveToNext()) runCatching { days[c.getString(0)] = JSONObject(c.getString(1)) } }
        val today = HistLogic.dayKey(now, tz)
        if (live && today in fromDay..toDay && Usage.granted(ctx)) runCatching {
            val from = Usage.midnightAgo(0, now); val u = computeUse(ctx, from, now)
            if (u.ms > 0) days[today] = useJson(u)
        }
        val cnt = d.rawQuery("SELECT t, k FROM h WHERE s = 0 AND k IN ('${HistLogic.K_BLK}', '${HistLogic.K_REQ}', '${HistLogic.K_REQ_OK}') AND t >= ? AND t < ?", args).use { c ->
            HistLogic.countKinds(generateSequence { if (c.moveToNext()) c.getLong(0) to c.getString(1) else null }, tz)
        }
        val bat = d.rawQuery("SELECT t, p, g FROM bat WHERE t >= ? AND t < ? ORDER BY t", args).use { c ->
            HistLogic.batDays(generateSequence { if (c.moveToNext()) Triple(c.getLong(0), c.getInt(1), c.getInt(2)) else null }, tz)
        }
        val keys = java.util.TreeSet<String>().apply { addAll(days.keys); addAll(cnt.keys); addAll(bat.keys) }
        val out = JSONArray()
        for (k in keys) {
            if (k < fromDay || k > toDay) continue   // a battery hop at the edge
            val u = days[k]; val n = cnt[k]; val bd = bat[k]
            out.put(JSONObject().put("d", k).put("ms", u?.optLong("ms") ?: 0L).put("apps", u?.optJSONObject("apps") ?: JSONObject())
                .put("h", u?.optJSONArray("h") ?: JSONArray(List(24) { 0 })).put("first", u?.opt("first") ?: JSONObject.NULL).put("last", u?.opt("last") ?: JSONObject.NULL).put("unl", u?.opt("unl") ?: JSONObject.NULL)
                .put("blk", n?.blk ?: 0).put("req", n?.req ?: 0).put("reqOk", n?.reqOk ?: 0)
                .apply { if (bd != null) put("bat", JSONObject().put("chg", bd.chg).put("low", bd.low).put("min", bd.min)) })
        }
        return JSONObject().put("days", out)
    }

    /** Relay: the parent asked `stats:<from>:<to>` (sync reply `"logday"`); PUT `{"day": key, "days": [...]}`. Over [HistLogic.STATS_RELAY_BYTES] the per-day app lists are cut to the top 5. */
    fun uploadStats(ctx: Context, base: String, rid: String, token: String, key: String) {
        val p = key.split(":"); if (p.size != 3) return
        val o = statsRange(ctx, p[1], p[2]) ?: return
        var body = o.put("day", key).toString()
        if (body.length > HistLogic.STATS_RELAY_BYTES) {
            val a = o.getJSONArray("days")
            for (i in 0 until a.length()) a.getJSONObject(i).let { x ->
                val ap = x.getJSONObject("apps"); val top = JSONObject()
                ap.keys().asSequence().sortedByDescending { ap.getLong(it) }.take(5).forEach { top.put(it, ap.getLong(it)) }
                x.put("apps", top)
            }
            body = o.toString()
        }
        val c = (URL("$base/c/$rid/logday").openConnection() as HttpURLConnection).apply {
            requestMethod = "PUT"; connectTimeout = 10_000; readTimeout = 15_000; doOutput = true; instanceFollowRedirects = false
            setRequestProperty("X-KG-Token", token); setRequestProperty("Content-Type", "application/json")
        }
        try {
            c.outputStream.use { it.write(body.toByteArray()) }
            if (c.responseCode != 200) throw RuntimeException("logday stats HTTP ${c.responseCode}")
        } finally { c.disconnect() }
    }

    // ---------------------------------------------------------------- stats, clear, storage guard

    private const val H_BYTES = "length(k) + length(x) + length(z) + length(e) + 32"
    // estimated bytes per row, indexes included (HistLogic.ROW_*); a file row also counts its PRIVATE outbox file (the public copies are not ours to delete)
    private const val BYTES_CHAT = "(length(x) + length(a) + ${HistLogic.ROW_CHAT})"
    private const val BYTES_FILE = "(length(n) + length(m) + length(l) + ${HistLogic.ROW_FILE} + CASE WHEN i = 1 AND c = 0 AND l != '' AND l NOT LIKE 'content://%' THEN z ELSE 0 END)"

    /** The state's `hist` object (cached 10 min, refreshed on the writer thread, so null for a moment after start); free space is always fresh. */
    fun stats(ctx: Context): JSONObject? {
        val app = ctx.applicationContext
        val now = System.currentTimeMillis()
        if (now - statAt > STAT_MS) { statAt = now; io.execute { runCatching { statCache = computeStats(app) }.onFailure { Log.w("KidGuard", "hist stats", it) } } }
        val c = statCache ?: return null
        val (free, total) = space(app)
        val st = Store.of(app)
        return JSONObject(c.toString()).put("free", free shr 20).put("total", total shr 20).put("warn", HistLogic.low(free, total)).apply {
            runCatching { JSONObject(st.histTrim) }.getOrNull()?.let { put("trim", it) }
            runCatching { JSONObject(st.histImp) }.getOrNull()?.let { put("imp", it) }
        }
    }

    private fun computeStats(app: Context): JSONObject {
        val d = db(app); val b = JSONObject(); val n = JSONObject(); var oldest = Long.MAX_VALUE
        b.put("log", 0).put("ev", 0); n.put("log", 0).put("ev", 0)
        d.rawQuery("SELECT s, COUNT(*), IFNULL(SUM($H_BYTES), 0), MIN(t) FROM h GROUP BY s", null).use { c ->
            while (c.moveToNext()) { val k = if (c.getInt(0) == 1) "ev" else "log"; n.put(k, c.getLong(1)); b.put(k, c.getLong(2)); oldest = minOf(oldest, c.getLong(3)) }
        }
        for ((k, tb, per) in listOf(Triple("trk", "trk", 32), Triple("bat", "bat", 24))) {
            d.rawQuery("SELECT COUNT(*), IFNULL(MIN(t), 0) FROM $tb", null).use { c ->
                c.moveToFirst(); n.put(k, c.getLong(0)); b.put(k, c.getLong(0) * per); if (c.getLong(0) > 0) oldest = minOf(oldest, c.getLong(1))
            }
        }
        d.rawQuery("SELECT COUNT(*), IFNULL(SUM($BYTES_CHAT), 0), IFNULL(MIN(t), 0) FROM chat", null).use { c ->
            c.moveToFirst(); n.put("chat", c.getLong(0)); b.put("chat", c.getLong(1)); if (c.getLong(0) > 0) oldest = minOf(oldest, c.getLong(2))
        }
        d.rawQuery("SELECT COUNT(*), IFNULL(SUM($BYTES_FILE), 0), IFNULL(MIN(t), 0) FROM file", null).use { c ->
            c.moveToFirst(); n.put("file", c.getLong(0)); b.put("file", c.getLong(1)); if (c.getLong(0) > 0) oldest = minOf(oldest, c.getLong(2))
        }
        d.rawQuery("SELECT COUNT(*), IFNULL(SUM(length(j) + 24), 0) FROM use", null).use { c -> c.moveToFirst(); n.put("use", c.getLong(0)); b.put("use", c.getLong(1)) }
        HistRows.shotStats(app).let { (sn, sb, so) -> n.put("shot", sn); b.put("shot", sb); if (sn > 0 && so > 0) oldest = minOf(oldest, so) }
        val file = listOf("", "-wal").sumOf { app.getDatabasePath("kghist.db").path.let { p -> File(p + it).length() } }
        return JSONObject().put("b", b).put("n", n).put("oldest", if (oldest == Long.MAX_VALUE) 0 else oldest).put("db", file)
    }

    private fun space(app: Context): Pair<Long, Long> = runCatching { StatFs(app.filesDir.path).let { it.availableBytes to it.totalBytes } }.getOrDefault(Long.MAX_VALUE to Long.MAX_VALUE)

    /** Rows / files of kind [k] older than [cut] gone; returns how many rows (photos for `shot`). Unknown kind = 0. */
    private fun trimKind(app: Context, d: SQLiteDatabase, k: String, cut: Long): Int = when (k) {
        "log" -> d.delete("h", "s = 0 AND t < ?", arrayOf(cut.toString()))
        "ev" -> d.delete("h", "s = 1 AND t < ?", arrayOf(cut.toString()))
        "trk" -> d.delete("trk", "t < ?", arrayOf(cut.toString()))
        "bat" -> d.delete("bat", "t < ?", arrayOf(cut.toString()))
        "chat" -> d.delete("chat", "t < ?", arrayOf(cut.toString()))
        "file" -> HistRows.fileTrim(d, cut)
        "use" -> if (cut == Long.MAX_VALUE) d.delete("use", null, null) else d.delete("use", "d < ?", arrayOf(HistLogic.dayKey(cut, TimeZone.getDefault())))
        "shot" -> HistRows.shotTrim(app, cut)
        else -> 0
    }
    private fun reclaim(d: SQLiteDatabase) { runCatching { d.rawQuery("PRAGMA incremental_vacuum", null).use { while (it.moveToNext()) { } } } }

    /** Parent's `histClear`: rows of [kinds] older than [days] days (0 = all) gone. Waits for the writer thread; returns the rows deleted (-1 = failed). */
    fun clear(ctx: Context, days: Int, kinds: List<String>): Int {
        val app = ctx.applicationContext
        val cut = if (days <= 0) Long.MAX_VALUE else System.currentTimeMillis() - days * HistLogic.DAY_MS
        return runCatching {
            io.submit<Int> {
                val d = db(app); var n = 0
                for (k in kinds) n += trimKind(app, d, k, cut)
                reclaim(d); kmCache = null; statAt = 0; n
            }.get(60, TimeUnit.SECONDS)
        }.getOrElse { Log.w("KidGuard", "hist clear", it); -1 }
    }

    /** Called from the Guard tick: at most hourly, cheap (one StatFs); the real work runs on the writer thread. */
    fun guard(ctx: Context) {
        val now = System.currentTimeMillis()
        if (now - guardAt < HistLogic.GUARD_EVERY_MS) return
        guardAt = now
        val app = ctx.applicationContext
        io.execute { runCatching { guardNow(app) }.onFailure { Log.w("KidGuard", "hist guard", it) } }
    }

    /** Free space under max(1 GB, 5 %): oldest whole days out (all tables) until above the limit + 100 MB or only 7 days remain; then tell the kid and the parent (once a day). */
    private fun guardNow(app: Context) {
        var (free, total) = space(app)
        if (!HistLogic.low(free, total)) return
        val d = db(app); val free0 = free; val target = HistLogic.spaceTarget(total); var cutAll = 0L
        for (i in 0 until 400) {
            val days = ArrayList<Pair<Long, Long>>()
            d.rawQuery("SELECT d, SUM(b) FROM (SELECT t / 86400000 AS d, $H_BYTES AS b FROM h UNION ALL SELECT t / 86400000, ${HistLogic.ROW_TRK} FROM trk UNION ALL SELECT t / 86400000, ${HistLogic.ROW_BAT} FROM bat" +
                " UNION ALL SELECT t / 86400000, $BYTES_CHAT FROM chat UNION ALL SELECT t / 86400000, $BYTES_FILE FROM file) GROUP BY d ORDER BY d", null)
                .use { c -> while (c.moveToNext()) days += c.getLong(0) * HistLogic.DAY_MS to c.getLong(1) }
            val cut = HistLogic.trimCut(HistLogic.mergeDays(days, HistRows.shotDays(app)), target - free, System.currentTimeMillis())
            if (cut <= 0) break
            for (k in HistLogic.KINDS) if (k != "use") trimKind(app, d, k, cut)   // `use` = ~300 B a day, kept (only histClear removes it)
            runCatching { NotifLog.trimBefore(app, cut) }   // the kid's own notification list (own file, local only) goes with the same days
            reclaim(d); cutAll = cut; kmCache = null; statAt = 0
            free = space(app).first
            if (free >= target) break
        }
        if (cutAll == 0L) return
        val mb = ((free - free0).coerceAtLeast(0) shr 20).toInt()
        var oldest = cutAll
        d.rawQuery("SELECT MIN(t) FROM (SELECT MIN(t) AS t FROM h UNION ALL SELECT MIN(t) FROM trk UNION ALL SELECT MIN(t) FROM bat UNION ALL SELECT MIN(t) FROM chat UNION ALL SELECT MIN(t) FROM file)", null).use { if (it.moveToFirst() && !it.isNull(0)) oldest = it.getLong(0) }
        val from = HistLogic.dayKey(oldest, TimeZone.getDefault())
        val st = Store.of(app); val now = System.currentTimeMillis()
        st.histTrim = JSONObject().put("t", now).put("mb", mb).put("from", from).toString()
        if (now - st.histTrimNoteAt < HistLogic.TRIM_NOTE_MS) return
        st.histTrimNoteAt = now
        st.log(R.string.log_store_trim, from, mb)
        st.event("storeTrim", R.string.ev_store_trim, from, mb)
        Guard.running?.kick()
    }

    // ---------------------------------------------------------------- backup: export / import

    /** Rows and an estimate of the bytes of a backup of [kinds] in [from, to) (so a too big one is refused before it is written). */
    fun exportSize(ctx: Context, from: Long, to: Long, kinds0: List<String>): Pair<Long, Long> {
        val kinds = kinds0.filter { it in HistLogic.EXPORT_KINDS }
        val d = db(ctx); var rows = 0L; var bytes = 0L
        val a = arrayOf(from.toString(), to.toString())
        for (k in kinds) {
            val (sql, per) = when (k) {
                "log" -> "SELECT COUNT(*), IFNULL(SUM($H_BYTES), 0) FROM h WHERE s = 0 AND t >= ? AND t < ?" to 30
                "ev" -> "SELECT COUNT(*), IFNULL(SUM($H_BYTES), 0) FROM h WHERE s = 1 AND t >= ? AND t < ?" to 50
                "trk" -> "SELECT COUNT(*), 0 FROM trk WHERE t >= ? AND t < ?" to 45
                "bat" -> "SELECT COUNT(*), 0 FROM bat WHERE t >= ? AND t < ?" to 25
                "chat" -> "SELECT COUNT(*), IFNULL(SUM(length(x) + length(a)), 0) FROM chat WHERE t >= ? AND t < ?" to 70
                "use" -> "SELECT COUNT(*), IFNULL(SUM(length(j)), 0) FROM use WHERE d >= ? AND d <= ?" to 12
                else -> "SELECT COUNT(*), IFNULL(SUM(length(n) + length(m)), 0) FROM file WHERE t >= ? AND t < ?" to 110
            }
            d.rawQuery(sql, if (k == "use") useRange(from, to) else a).use { c -> c.moveToFirst(); rows += c.getLong(0); bytes += c.getLong(1) + c.getLong(0) * per }
        }
        return rows to bytes
    }

    /**
     * Streams a backup to [out]. fmt "json": `{"v":1,"app":"kidguard-hist","kid","from","to","at","kinds":[...],"n":{kind: rows},"tables":{"log":[{t,k,m}],
     * "ev":[{t,id,kind,text,zone?}],"trk":[[t,lat,lon,acc]],"bat":[[t,pct,chg]]}}` (header first: the page reads `kinds` / `n` from the first bytes).
     * fmt "gpx": the trk rows, one `<trk>` per local day. Returns the rows written.
     */
    fun export(ctx: Context, out: OutputStream, from: Long, to: Long, kinds0: List<String>, fmt: String, kid: String): Long {
        val kinds = kinds0.filter { it in HistLogic.EXPORT_KINDS }   // photo files (`shot`) are never in a backup file
        val d = db(ctx); val w = out.bufferedWriter(Charsets.UTF_8); var rows = 0L
        val a = arrayOf(from.toString(), to.toString())
        if (fmt == "gpx") {
            w.write("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<gpx version=\"1.1\" creator=\"KidGuard\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
            var day = ""; val tz = TimeZone.getDefault()
            d.rawQuery("SELECT t, a, o FROM trk WHERE t >= ? AND t < ? ORDER BY t", a).use { c ->
                while (c.moveToNext()) {
                    val k = HistLogic.dayKey(c.getLong(0), tz)
                    if (k != day) { if (day.isNotEmpty()) w.write("</trkseg></trk>\n"); day = k; w.write("<trk><name>$k</name><trkseg>\n") }
                    w.write("<trkpt lat=\"${c.getDouble(1)}\" lon=\"${c.getDouble(2)}\"><time>${HistLogic.isoUtc(c.getLong(0))}</time></trkpt>\n"); rows++
                }
            }
            if (day.isNotEmpty()) w.write("</trkseg></trk>\n")
            w.write("</gpx>\n"); w.flush(); return rows
        }
        val n = JSONObject()
        for (k in kinds) n.put(k, exportSize(ctx, from, to, listOf(k)).first)
        w.write("{\"v\":${HistImport.V},\"app\":\"${HistImport.APP}\",\"kid\":${JSONObject.quote(kid)},\"from\":$from,\"to\":$to,\"at\":${System.currentTimeMillis()},\"kinds\":${JSONArray(kinds)},\"n\":$n,\"tables\":{")
        var first = true
        for (k in kinds) {
            if (!first) w.write(","); first = false
            w.write("\"$k\":[")
            val sql = when (k) {
                "log" -> "SELECT t, k, x, '', '' FROM h WHERE s = 0 AND t >= ? AND t < ? ORDER BY t, id"
                "ev" -> "SELECT t, k, x, z, e FROM h WHERE s = 1 AND t >= ? AND t < ? ORDER BY t, id"
                "trk" -> "SELECT t, a, o, c, 0 FROM trk WHERE t >= ? AND t < ? ORDER BY t"
                else -> "SELECT t, p, g, 0, 0 FROM bat WHERE t >= ? AND t < ? ORDER BY t"
            }
            var i = 0
            if (k == "use") {
                d.rawQuery("SELECT d, j FROM use WHERE d >= ? AND d <= ? ORDER BY d", useRange(from, to)).use { c ->
                    while (c.moveToNext()) { if (i++ > 0) w.write(","); w.write(JSONObject(c.getString(1)).put("d", c.getString(0)).toString()); rows++ }
                }
                w.write("]"); continue
            }
            if (k == "chat" || k == "file") {
                val q = if (k == "chat") "SELECT ${HistRows.CHAT_COLS} FROM chat WHERE t >= ? AND t < ? ORDER BY t, rowid" else "SELECT ${HistRows.FILE_COLS} FROM file WHERE t >= ? AND t < ? ORDER BY t"
                d.rawQuery(q, a).use { c ->
                    while (c.moveToNext()) {
                        if (i++ > 0) w.write(",")
                        w.write((if (k == "chat") HistRows.chatJson(c) else HistRows.fileEntry(c).toJson(true).apply { remove("loc") }).toString())   // a file row never carries its phone path
                        rows++
                    }
                }
                w.write("]"); continue
            }
            d.rawQuery(sql, a).use { c ->
                while (c.moveToNext()) {
                    if (i++ > 0) w.write(",")
                    when (k) {
                        "log" -> w.write(JSONObject().put("t", c.getLong(0)).put("k", c.getString(1)).put("m", c.getString(2)).toString())
                        "ev" -> w.write(JSONObject().put("t", c.getLong(0)).put("id", c.getString(4)).put("kind", c.getString(1)).put("text", c.getString(2)).apply { if (c.getString(3).isNotEmpty()) put("zone", c.getString(3)) }.toString())
                        "trk" -> w.write("[${c.getLong(0)},${c.getDouble(1)},${c.getDouble(2)},${c.getInt(3)}]")
                        else -> w.write("[${c.getLong(0)},${c.getInt(1)},${c.getInt(2)}]")
                    }
                    rows++
                }
            }
            w.write("]")
        }
        w.write("}}\n"); w.flush(); return rows
    }

    private fun readValue(r: JsonReader): Any? = when (r.peek()) {
        JsonToken.BEGIN_OBJECT -> JSONObject().also { o -> r.beginObject(); while (r.hasNext()) o.put(r.nextName(), readValue(r) ?: JSONObject.NULL); r.endObject() }
        JsonToken.BEGIN_ARRAY -> JSONArray().also { a -> r.beginArray(); while (r.hasNext()) a.put(readValue(r) ?: JSONObject.NULL); r.endArray() }
        JsonToken.STRING -> r.nextString()
        JsonToken.NUMBER -> r.nextDouble().let { if (it == Math.rint(it) && Math.abs(it) < 9e15) it.toLong() else it }
        JsonToken.BOOLEAN -> r.nextBoolean()
        else -> { r.skipValue(); null }
    }

    /**
     * Merges a backup (streamed; never held in memory) into the tables, only [kinds] (others in the file are skipped), no duplicates
     * (h: unique (kind of row, t, kind, id); trk / bat: t). Returns `{"added": {kind: rows}, "bad": n}` or `{"error": "bad file" | "bad version"}` ("failed" = cut off half way: `added` still there).
     * Logs one child log line + a parent event `histImport` when something was added.
     */
    fun importFrom(ctx: Context, ins: InputStream, kinds: List<String>): JSONObject {
        val app = ctx.applicationContext; val now = System.currentTimeMillis()
        val added = JSONObject(); for (k in kinds) added.put(k, 0)
        var bad = 0; var seen = false; var failed = false
        try {
            val d = db(app)
            JsonReader(InputStreamReader(ins, Charsets.UTF_8)).use { r ->
                var v = 0; var appName: String? = null
                r.beginObject()
                while (r.hasNext()) {
                    when (r.nextName()) {
                        "v" -> v = if (r.peek() == JsonToken.NUMBER) r.nextInt() else { r.skipValue(); 0 }
                        "app" -> appName = if (r.peek() == JsonToken.STRING) r.nextString() else { r.skipValue(); null }
                        "tables" -> {
                            HistImport.headerError(appName, v)?.let { return JSONObject().put("error", it) }
                            seen = true
                            r.beginObject()
                            while (r.hasNext()) {
                                val k = r.nextName()
                                if (k !in kinds || r.peek() != JsonToken.BEGIN_ARRAY) { r.skipValue(); continue }
                                r.beginArray()
                                d.beginTransaction()
                                try {
                                    var n = 0; var add = 0
                                    while (r.hasNext()) {
                                        val x = readValue(r)
                                        val ok = when (k) {
                                            "log" -> (x as? JSONObject)?.let { HistImport.log(it, now) }?.let { d.insertWithOnConflict("h", null, row(0, it.t, it.k, it.m, "", ""), SQLiteDatabase.CONFLICT_IGNORE) != -1L }
                                            "ev" -> (x as? JSONObject)?.let { HistImport.ev(it, now) }?.let { d.insertWithOnConflict("h", null, row(1, it.t, it.kind, it.text, it.zone, it.id), SQLiteDatabase.CONFLICT_IGNORE) != -1L }
                                            "trk" -> (x as? JSONArray)?.let { HistImport.trk(it, now) }?.let { d.insertWithOnConflict("trk", null, trkRow(it.t, it.lat, it.lon, it.acc), SQLiteDatabase.CONFLICT_IGNORE) != -1L }
                                            "use" -> (x as? JSONObject)?.let { HistImport.use(it, now) }?.let { d.insertWithOnConflict("use", null, ContentValues().apply { put("d", it.d); put("j", it.j) }, SQLiteDatabase.CONFLICT_IGNORE) != -1L }
                                            "chat" -> (x as? JSONObject)?.let { HistImport.chat(it, now) }?.let { HistRows.chatAdd(d, it) }
                                            "file" -> (x as? JSONObject)?.let { HistImport.file(it, now, true) }?.let { HistRows.fileInsertNew(d, it) }
                                            else -> (x as? JSONArray)?.let { HistImport.bat(it, now) }?.let { d.insertWithOnConflict("bat", null, batRow(it.t, it.pct, it.chg), SQLiteDatabase.CONFLICT_IGNORE) != -1L }
                                        }
                                        if (ok == null) bad++ else if (ok) add++
                                        if (++n % 2000 == 0) { d.setTransactionSuccessful(); d.endTransaction(); d.beginTransaction() }
                                    }
                                    d.setTransactionSuccessful(); added.put(k, added.optInt(k) + add)
                                } finally { d.endTransaction() }
                                r.endArray()
                            }
                            r.endObject()
                        }
                        else -> r.skipValue()
                    }
                }
                r.endObject()
            }
        } catch (x: Exception) {
            Log.w("KidGuard", "hist import", x)
            if (!seen) return JSONObject().put("error", "bad file")
            failed = true   // rows before the error stay (each batch is its own transaction)
        }
        kmCache = null; statAt = 0
        val total = HistLogic.EXPORT_KINDS.sumOf { added.optInt(it) }
        val st = Store.of(app)
        st.histImp = JSONObject().put("t", now).put("add", added).put("bad", bad).toString()
        if (total > 0) {
            st.log(R.string.log_hist_import, total)
            st.event("histImport", R.string.ev_hist_import, total, added.optInt("log"), added.optInt("ev"), added.optInt("trk"), added.optInt("bat"), added.optInt("chat"), added.optInt("file"))
        }
        guard(app)
        return JSONObject().put("added", added).put("bad", bad).apply { if (failed) put("error", "failed") }
    }
}
