package dev.kidguard

import org.json.JSONArray
import org.json.JSONObject

/**
 * Shared folder between parent and child (docs/protocol.md "Shared files"): pure parts, Android-free and unit-tested.
 * It is a folder of what was SENT (parent -> kid "in", kid -> parent "out"), never a view of the phone's storage.
 */
object FilesLogic {
    const val PULL_RETRY_MS = 10 * 60_000L   // a relay file that could not be saved is tried again this much later (it lives 1 h there)
    const val MAX_LAN = 200L * 1024 * 1024      // one LAN upload / one shared file
    const val MAX_RELAY = 50L * 1024 * 1024     // through the worker (1 MiB chunks in the Durable Object)
    const val CHUNK = 1024 * 1024
    const val MAX_NAME = 120                    // chars, extension kept
    const val LIST_N = 100                      // rows per answer of GET /api/files (a page, `before` asks the next one); the index itself has no cap since 2026-12-07
    const val STATE_N = 30                      // newest entries in the state JSON

    private val ID = Regex("^[0-9a-f]{16}$")
    private val BAD = Regex("[<>:\"|?*]")
    private val SPACE = Regex("\\s+")

    fun isId(s: String?) = s != null && ID.matches(s)

    /** Most ids one bulk command (chatFileDel / fileDel / snapDel / chatDel) may carry; the page sends bigger selections in several commands. */
    const val MAX_IDS = 200

    /**
     * Ids of a delete command: the `ids` array (bulk) or else the single `one` field (old form), duplicates dropped, order kept.
     * null = malformed (an id with the wrong shape, none at all, more than [MAX_IDS]).
     */
    fun ids(o: JSONObject, one: String = "id"): List<String>? {
        val a = o.optJSONArray("ids")
        val l = if (a != null) (0 until a.length()).map { a.optString(it) } else listOf(o.optString(one))
        if (l.isEmpty() || l.size > MAX_IDS || !l.all { isId(it) }) return null
        return l.distinct()
    }

    /**
     * A file name from the parent or another app -> a safe single name, or null (rejected).
     * Rejected: any path separator, control chars, "." / "..", blank. Cleaned: reserved chars -> "_", leading dots
     * (hidden / ".." tricks) dropped, spaces collapsed, cut to [MAX_NAME] chars keeping a short extension.
     */
    fun cleanName(raw: String): String? {
        if (raw.isEmpty() || raw.length > 1024) return null
        if (raw.any { it == '/' || it == '\\' || it.code < 32 || it.code == 127 }) return null
        var n = SPACE.replace(raw, " ").trim()
        if (n == "." || n == "..") return null
        n = n.trimStart('.', ' ').trimEnd('.', ' ')
        n = BAD.replace(n, "_")
        if (n.isEmpty()) return null
        if (n.length > MAX_NAME) {
            val dot = n.lastIndexOf('.')
            val ext = if (dot > 0 && n.length - dot <= 16) n.substring(dot) else ""
            n = n.substring(0, MAX_NAME - ext.length).trimEnd('.', ' ') + ext
        }
        return n
    }

    /** "a.pdf" taken -> "a (1).pdf", "a (2).pdf"... */
    fun unique(name: String, taken: (String) -> Boolean): String {
        if (!taken(name)) return name
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        for (i in 1..999) { val c = "$stem ($i)$ext"; if (!taken(c)) return c }
        return "$stem (${System.nanoTime() % 100000})$ext"
    }

    /** null = ok, else the error code the API answers. */
    fun sizeError(size: Long, max: Long): String? = when {
        size < 0 -> "length required"
        size > max -> "too big"
        else -> null
    }

    /** All files a parent may leave in the phone's Download/KidGuard through the app (sum of the index): one full disk is no use to anyone. */
    const val MAX_IN_TOTAL = 1024L * 1024 * 1024
    /** "empty" for a zero-byte file, "quota" when [used] + [len] goes past [MAX_IN_TOTAL]; null = ok. */
    fun intakeError(len: Long, used: Long, chat: Boolean = false): String? = when {
        len <= 0 -> "empty"
        !chat && used + len > MAX_IN_TOTAL -> "quota"   // chat attachments: no total (the family's archive)
        else -> null
    }

    /** Images / videos of a chat go to Pictures/KidGuard, everything else to Download/KidGuard. */
    fun pictures(chat: Boolean, mime: String): Boolean = chat && ChatLogic.kind(mime).let { it == "image" || it == "video" }

    /** A parent's chat photo / video / GIF opens the full-screen message page; audio and other files stay a notification only. */
    fun popsUp(chat: Boolean, dir: String, mime: String): Boolean = chat && dir == IN && pictures(chat, mime)

    fun isGif(mime: String?, name: String = ""): Boolean =
        (mime ?: "").lowercase().substringBefore(';').trim() == "image/gif" || name.lowercase().endsWith(".gif")

    /** Power-of-two inSampleSize so the decoded width stays >= [maxW] (never smaller than the screen), 1 when already small. */
    fun sampleFor(w: Int, h: Int, maxW: Int): Int {
        var s = 1
        if (maxW <= 0) return s
        while (w / (s * 2) >= maxW && h / (s * 2) >= 1) s *= 2
        return s
    }

    /** Relay fid of a file's thumbnail: each hex digit d of the id -> 15-d ("0" <-> "f"), still 16 hex, never equal to the id. */
    fun thumbFid(id: String): String = id.map { Integer.toHexString(15 - Character.digit(it, 16))[0] }.joinToString("")

    fun chunks(size: Long) = maxOf(1L, (size + CHUNK - 1) / CHUNK).toInt()

    fun ext(name: String) = name.substringAfterLast('.', "").lowercase().takeIf { it.length in 1..10 && it.all(Char::isLetterOrDigit) } ?: ""

    /** Content-Disposition for a download: ASCII fallback + RFC 5987 UTF-8 name. */
    fun disposition(name: String): String {
        val ascii = name.map { if (it.code in 32..126 && it != '"' && it != '\\') it else '_' }.joinToString("")
        val pct = StringBuilder()
        for (b in name.toByteArray(Charsets.UTF_8)) {
            val c = b.toInt() and 0xff
            if (c.toChar().isLetterOrDigit() && c < 128 || c.toChar() in "-._~") pct.append(c.toChar()) else pct.append('%').append("%02X".format(c))
        }
        return "attachment; filename=\"$ascii\"; filename*=UTF-8''$pct"
    }

    /** One shared file. dir "in" = parent -> kid (in Download/KidGuard), "out" = kid -> parent (app outbox). [loc] stays on the phone. */
    data class Entry(val id: String, val dir: String, val name: String, val size: Long, val at: Long, val mime: String,
                     val st: String, val loc: String = "", val chat: Boolean = false, val dur: Int = 0) {
        /** [chat] = a chat attachment (family chat): the family's archive, exempt from every cap and never dropped; [dur] seconds of audio / video, 0 = unknown. */
        fun toJson(full: Boolean = false): JSONObject = JSONObject().put("id", id).put("dir", dir).put("name", name)
            .put("size", size).put("at", at).put("st", st).also {
                if (chat) it.put("chat", true)
                if (full) { it.put("mime", mime).put("loc", loc); if (dur > 0) it.put("dur", dur) }
            }

        companion object {
            fun fromJson(o: JSONObject): Entry? {
                val id = o.optString("id"); val dir = o.optString("dir")
                if (!isId(id) || (dir != IN && dir != OUT)) return null
                return Entry(id, dir, o.optString("name"), o.optLong("size"), o.optLong("at"), o.optString("mime", OCTET),
                    o.optString("st"), o.optString("loc"), o.optBoolean("chat"), o.optInt("dur"))
            }
        }
    }

    const val IN = "in"; const val OUT = "out"; const val OCTET = "application/octet-stream"
    // "in": delivered (saved on the phone) -> opened (the kid tapped it) / gone (deleted on the phone);
    // "out": new -> fetched (a parent downloaded it)
    const val DELIVERED = "delivered"; const val OPENED = "opened"; const val GONE = "gone"; const val NEW = "new"; const val FETCHED = "fetched"

    /** Newest first, at most [limit]: what the page shows (GET /api/files, state "files"). */
    fun listJson(list: List<Entry>, limit: Int = LIST_N): JSONArray =
        JSONArray().also { a -> list.sortedByDescending { it.at }.take(limit).forEach { a.put(it.toJson()) } }

    fun parseIndex(s: String?): List<Entry> = runCatching {
        val a = JSONArray(s ?: "[]"); (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(Entry::fromJson) }
    }.getOrDefault(emptyList())

    fun indexJson(list: List<Entry>): String = JSONArray().also { a -> list.forEach { a.put(it.toJson(true)) } }.toString()

    /** Rows per page of the list (default [LIST_N], max 200). */
    fun count(n: Int): Int = if (n <= 0) LIST_N else minOf(n, 200)

    /** [list] with [e] added (the same id replaced): NO count cap (2026-12-07); only HistDb's storage guard deletes old rows, and with them their private outbox files. */
    fun add(list: List<Entry>, e: Entry): List<Entry> = (list.filter { it.id != e.id } + e).sortedBy { it.at }
}
