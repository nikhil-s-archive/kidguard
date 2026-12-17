package dev.kidguard

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Sticky notes (docs/protocol.md "Sticky notes"): the list the kid's overlay windows ([Sticky]) draw and the `note` command edits.
 * The logic is pure (lists in, lists out, unit-tested in NotesTest); [load] / [mutate] only add the prefs key `notes`.
 * (Named StickyNotes: `Notes` is Comfort.kt's text cleaner.)
 */
object StickyNotes {
    const val MAX = 6
    const val TEXT_MAX = 500
    val COLORS = listOf("yellow", "pink", "blue", "green", "purple")
    const val W_MIN = 0.3f; const val W_MAX = 0.9f; const val H_MIN = 0.1f; const val H_MAX = 0.45f

    data class Note(
        val id: String, val by: String, val who: String, val text: String, val color: String,
        val x: Float, val y: Float, val w: Float, val h: Float,
        val min: Boolean, val on: Boolean, val at: Long, val upd: Long,
        val mKind: String = "", val mFid: String = "", val mUrl: String = "",
    ) {
        val mine get() = by == "k"
        fun toJson(): JSONObject = JSONObject().put("id", id).put("by", by).put("text", text).put("color", color)
            .put("x", r(x)).put("y", r(y)).put("w", r(w)).put("h", r(h)).put("min", min).put("on", on).put("at", at).put("upd", upd).also {
                if (who.isNotEmpty()) it.put("who", who)
                if (mKind.isNotEmpty()) it.put("media", JSONObject().put("kind", mKind).also { m -> if (mFid.isNotEmpty()) m.put("fid", mFid); if (mUrl.isNotEmpty()) m.put("url", mUrl) })
            }
    }

    private fun r(f: Float) = Math.round(f * 1000f) / 1000.0
    private val ID = Regex("^[0-9a-f]{8}$")
    private val TODO = Regex("^- \\[( |x)\\] ?(.*)$")

    fun clamp(n: Note): Note {
        val w = n.w.coerceIn(W_MIN, W_MAX); val h = n.h.coerceIn(H_MIN, H_MAX)
        return n.copy(w = w, h = h, x = n.x.coerceIn(0f, 1f), y = n.y.coerceIn(0f, 1f), color = if (n.color in COLORS) n.color else "yellow")
    }

    fun parse(a: JSONArray?): List<Note> = (0 until (a?.length() ?: 0)).mapNotNull { i -> a!!.optJSONObject(i)?.let(::fromJson) }.distinctBy { it.id }.take(MAX)

    private fun fromJson(o: JSONObject): Note? {
        val id = o.optString("id"); if (!ID.matches(id)) return null
        val m = o.optJSONObject("media")
        return clamp(Note(id, if (o.optString("by") == "p") "p" else "k", o.optString("who").take(24), KidNotes.clean(o.optString("text"), TEXT_MAX), o.optString("color"),
            o.optDouble("x", 0.05).toFloat(), o.optDouble("y", 0.15).toFloat(), o.optDouble("w", 0.6).toFloat(), o.optDouble("h", 0.25).toFloat(),
            o.optBoolean("min", false), o.optBoolean("on", true), o.optLong("at"), o.optLong("upd"),
            m?.optString("kind")?.takeIf { it in setOf("img", "video", "web") } ?: "", m?.optString("fid").orEmpty().take(64), m?.optString("url").orEmpty().take(300)))
    }

    fun toJson(l: List<Note>) = JSONArray().apply { l.forEach { put(it.toJson()) } }

    fun load(ctx: Context): List<Note> = runCatching { parse(JSONArray(Store.of(ctx).stickyRaw())) }.getOrDefault(emptyList())

    private val lock = Any()
    /** Read-change-write under one lock; the overlay is told afterwards (main thread work is posted by [Sticky.sync]). */
    fun mutate(ctx: Context, f: (List<Note>) -> List<Note>): List<Note> {
        val out = synchronized(lock) { f(load(ctx)).also { Store.of(ctx).setStickyRaw(toJson(it).toString()) } }
        Sticky.sync(ctx)
        return out
    }

    fun stateJson(ctx: Context): JSONArray = toJson(load(ctx))

    /** Where a new note goes: a little lower / righter than the last one, so six never stack exactly. */
    private fun slot(l: List<Note>): Pair<Float, Float> = (0.06f + 0.04f * (l.size % 5)) to (0.14f + 0.07f * (l.size % 5))

    /**
     * The `note set` (and the kid's own edits): [o] holds only the fields to change. No id = new. A position / size field
     * left out keeps the phone's copy (the kid moved it). By "p" may change any note; by "k" only its own notes' look (text, colour, media).
     * Returns the new list and the id, or the list unchanged and null (full / empty / not allowed).
     */
    fun set(l: List<Note>, o: JSONObject, by: String, who: String, now: Long, newId: () -> String): Pair<List<Note>, String?> {
        val id = o.optString("id")
        val old = l.firstOrNull { it.id == id }
        if (id.isNotEmpty() && old == null && !ID.matches(id)) return l to null
        if (old != null && by == "k" && !old.mine) return l to null
        val text = if (o.has("text")) KidNotes.clean(o.optString("text"), TEXT_MAX) else old?.text.orEmpty()
        var mk = old?.mKind.orEmpty(); var mf = old?.mFid.orEmpty(); var mu = old?.mUrl.orEmpty()
        if (o.has("media")) {
            val m = o.optJSONObject("media")
            val k = m?.optString("kind").orEmpty()
            if (m == null || k.isEmpty()) { mk = ""; mf = ""; mu = "" }
            else if (k == "web" && by == "p") {
                val u = m.optString("url").trim()
                if (WebLogic.host(u) == null || !(u.startsWith("https://") || u.startsWith("http://"))) return l to null
                mk = "web"; mf = ""; mu = u.take(300)
            } else if ((k == "img" || k == "video") && m.optString("fid").isNotEmpty()) { mk = k; mf = m.optString("fid").take(64); mu = "" }
            else return l to null
        }
        if (text.isEmpty() && mk.isEmpty()) return l to null
        fun f(k: String, d: Float) = if (o.has(k)) o.optDouble(k, d.toDouble()).toFloat() else d
        if (old != null) {
            val n = clamp(old.copy(
                text = text, color = if (o.has("color")) o.optString("color") else old.color,
                x = f("x", old.x), y = f("y", old.y), w = f("w", old.w), h = f("h", old.h),
                min = if (o.has("min")) o.optBoolean("min") else old.min, on = if (o.has("on")) o.optBoolean("on") else old.on,
                who = if (by == "p" && old.by == "p" && who.isNotEmpty()) who else old.who, upd = now, mKind = mk, mFid = mf, mUrl = mu))
            return l.map { if (it.id == old.id) n else it } to n.id
        }
        var base = l
        if (base.size >= MAX) {
            val drop = base.filter { it.mine }.minByOrNull { it.at } ?: return l to null
            base = base.filter { it.id != drop.id }
        }
        val (sx, sy) = slot(base)
        val nid = id.ifEmpty { newId() }
        val n = clamp(Note(nid, by, if (by == "p") who else "", text, o.optString("color"), f("x", sx), f("y", sy), f("w", 0.6f), f("h", 0.25f),
            o.optBoolean("min", false), if (o.has("on")) o.optBoolean("on") else true, now, now, mk, mf, mu))
        return base + n to n.id
    }

    fun del(l: List<Note>, id: String, by: String): List<Note> = l.filter { it.id != id || (by == "k" && !it.mine) }
    /** `note clear`: the parent's notes only; the kid's own stay. */
    fun clear(l: List<Note>): List<Note> = l.filter { it.mine }

    /** Look / position changes the kid makes on the phone (any note): size, place, collapsed, shown. [f] gets the note and returns it changed. */
    fun patch(l: List<Note>, id: String, now: Long, f: (Note) -> Note): List<Note> = l.map { if (it.id == id) clamp(f(it)).copy(upd = now) else it }

    /** The text of [text] as lines; a todo line is "- [ ] x" / "- [x] x". */
    fun isTodo(line: String) = TODO.matches(line)
    fun todoDone(line: String) = TODO.find(line)?.groupValues?.get(1) == "x"
    fun todoText(line: String) = TODO.find(line)?.groupValues?.get(2).orEmpty()
    /** Ticks / unticks line [idx] (0-based, split on \n); anything else comes back unchanged. */
    fun toggleLine(text: String, idx: Int): String {
        val ls = text.split("\n").toMutableList()
        val m = ls.getOrNull(idx)?.let { TODO.find(it) } ?: return text
        ls[idx] = if (m.groupValues[1] == "x") "- [ ] " + m.groupValues[2] else "- [x] " + m.groupValues[2]
        return ls.joinToString("\n")
    }

    /** True when a parent file note still waits for its file (the overlay says "đang tải…"). */
    fun waits(n: Note, have: (String) -> Boolean) = (n.mKind == "img" || n.mKind == "video") && !n.mine && !have(n.mFid)
}

/** The relay / LAN command `note` (protocol "Sticky notes"): {op: set|del|clear, note?, nid?}. Idempotent by note id. */
object StickyCmd {
    fun run(ctx: Context, c: JSONObject): String {
        val by = c.optString("by").take(24)
        val now = System.currentTimeMillis()
        var res = "ok"
        when (c.optString("op")) {
            "set" -> {
                val o = c.optJSONObject("note") ?: return "bad note"
                val who = o.optString("who").ifBlank { by }.take(24)
                StickyNotes.mutate(ctx) { l ->
                    val (n, id) = StickyNotes.set(l, o, "p", who, now) { java.util.UUID.randomUUID().toString().replace("-", "").take(8) }
                    if (id == null) res = "failed: full or empty"
                    n
                }
            }
            "del" -> { val nid = c.optString("nid"); if (nid.isEmpty()) return "bad nid"; StickyNotes.mutate(ctx) { StickyNotes.del(it, nid, "p") } }
            "clear" -> StickyNotes.mutate(ctx) { StickyNotes.clear(it) }
            else -> return "bad op"
        }
        if (!res.startsWith("failed")) runCatching { Store.of(ctx).log(R.string.log_note, c.optString("op")) }
        Guard.poke(ctx)
        return res
    }
}
