package dev.kidguard

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File

/** Relay commands `histClear {days, kinds?}` and `histExport {fid, from, to, kinds?, fmt?}` (docs/protocol.md "History storage"). */
object HistCmd {
    fun clear(g: Context, c: JSONObject): String {
        val days = c.optInt("days", -1)
        if (days !in 0..36_500) return "bad days"
        val kinds = kindsOf(c) ?: return "bad kinds"
        val n = HistDb.clear(g, days, kinds)
        if (n < 0) return "failed"
        val st = Store.of(g)
        if (days == 0) st.log(R.string.log_hist_clear_all) else st.log(R.string.log_hist_clear, days)
        Guard.running?.kick()
        return "ok"
    }

    /** [all] = what is allowed (and the default): every kind for a clear, rows-only kinds for a backup (`shot` = photo files is not in one). */
    private fun kindsOf(c: JSONObject, all: List<String> = HistLogic.KINDS): List<String>? {
        val a = c.optJSONArray("kinds") ?: return all
        val w = (0 until a.length()).map { a.optString(it) }
        if (w.isEmpty() || w.any { it !in all }) return null
        return all.filter { it in w }
    }

    fun export(g: Context, c: JSONObject): String {
        val fid = c.optString("fid")
        if (!FilesLogic.isId(fid)) return "bad fid"
        val kinds = kindsOf(c, HistLogic.EXPORT_KINDS) ?: return "bad kinds"
        val gpx = c.optString("fmt") == "gpx"
        val from = c.optLong("from", 0).coerceAtLeast(0); val to = c.optLong("to", 0).let { if (it <= 0) Long.MAX_VALUE else it }
        val use = if (gpx) listOf("trk") else kinds
        val (rows, bytes) = HistDb.exportSize(g, from, to, use)
        if (rows == 0L) return "empty"
        if (bytes > HistLogic.MAX_EXPORT) return "too big"
        val name = if (gpx) "kidguard-history.gpx" else HistImport.relayFile(kinds)
        Thread({
            val f = File(g.cacheDir, "hist-$fid.tmp")
            try {
                f.outputStream().use { HistDb.export(g, it, from, to, use, if (gpx) "gpx" else "json", Store.of(g).id) }
                if (f.length() > 50L shl 20) throw java.io.IOException("too big")
                Files.pushFile(g, fid, name, f)
            } catch (x: Exception) { Log.w("KidGuard", "hist export push", x); Files.pushFailed(g, name) }
            finally { f.delete() }
        }, "hist-export").start()
        return "ok"
    }
}
