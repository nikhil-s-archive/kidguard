package dev.kidguard

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The rest of the history in `kghist.db` (docs/protocol.md "History storage"): family chat (`chat`), the shared-files index (`file`) and the
 * photo FILES (`shot`, file-backed: no table). No count / age cap on any of them; only [HistDb]'s storage guard and the parent's `histClear` delete.
 * Fixed-shape rows are real columns (no JSON blob per row, only the attachment object of a chat entry, which most rows do not have).
 * Writes run on the caller's thread (SQLite serialises them, WAL): a chat message must be readable right after it is sent.
 */
object HistRows {
    const val T_CHAT = "CREATE TABLE IF NOT EXISTS chat (t INTEGER NOT NULL, id TEXT NOT NULL, f TEXT NOT NULL, w TEXT NOT NULL, x TEXT NOT NULL, ai TEXT NOT NULL, a TEXT NOT NULL)"
    const val T_FILE = "CREATE TABLE IF NOT EXISTS file (id TEXT PRIMARY KEY, i INTEGER NOT NULL, n TEXT NOT NULL, z INTEGER NOT NULL, t INTEGER NOT NULL, m TEXT NOT NULL, s TEXT NOT NULL, l TEXT NOT NULL, c INTEGER NOT NULL, u INTEGER NOT NULL)"
    val INDEXES = listOf(
        "CREATE UNIQUE INDEX IF NOT EXISTS chat_id ON chat(id)", "CREATE INDEX IF NOT EXISTS chat_t ON chat(t)", "CREATE INDEX IF NOT EXISTS file_t ON file(t)")

    // ------------------------------------------------------------ chat

    private fun chatCv(e: JSONObject) = ContentValues().apply {
        val att = e.optJSONObject("att")
        put("t", e.optLong("t")); put("id", e.optString("id")); put("f", e.optString("from")); put("w", e.optString("who")); put("x", e.optString("text"))
        put("ai", att?.optString("id") ?: ""); put("a", att?.toString() ?: "")
    }
    fun chatJson(c: Cursor) = JSONObject().put("id", c.getString(1)).put("t", c.getLong(0)).put("from", c.getString(2)).put("who", c.getString(3)).put("text", c.getString(4))
        .apply { c.getString(5).takeIf { it.isNotEmpty() }?.let { runCatching { put("att", JSONObject(it)) } } }
    const val CHAT_COLS = "t, id, f, w, x, a"

    /** [e] = [ChatLogic.entry]; false = the id is already there. */
    fun chatAdd(d: SQLiteDatabase, e: JSONObject): Boolean = d.insertWithOnConflict("chat", null, chatCv(e), SQLiteDatabase.CONFLICT_IGNORE) != -1L

    /** The newest [n] messages, oldest first (the state's `chat` = 30, the kid screen's window). */
    fun chatTail(d: SQLiteDatabase, n: Int): JSONArray = chatPage(d, 0, n).getJSONArray("chat")

    /** `{chat: [oldest first], more}`: messages with `t < before` (0 = from the newest), the newest [n] of them (what "older messages" asks). */
    fun chatPage(d: SQLiteDatabase, before: Long, n: Int): JSONObject {
        val l = ArrayList<JSONObject>(n); var more = false
        d.rawQuery("SELECT $CHAT_COLS FROM chat WHERE ? <= 0 OR t < ? ORDER BY t DESC, rowid DESC LIMIT ?", arrayOf(before.toString(), before.toString(), (n + 1).toString())).use { c ->
            while (c.moveToNext()) { if (l.size >= n) { more = true; break }; l += chatJson(c) }
        }
        l.reverse()
        return JSONObject().put("chat", JSONArray(l)).put("more", more)
    }

    fun chatLastFrom(d: SQLiteDatabase, from: String): JSONObject? =
        d.rawQuery("SELECT $CHAT_COLS FROM chat WHERE f = ? ORDER BY t DESC, rowid DESC LIMIT 1", arrayOf(from)).use { c -> if (c.moveToFirst()) chatJson(c) else null }

    private fun ids(ids: Collection<String>) = ids.distinct().chunked(200)
    /** Messages [ids] gone; returns how many. */
    fun chatRemove(d: SQLiteDatabase, ids: Collection<String>): Int { var n = 0; for (ch in ids(ids)) n += d.delete("chat", "id IN (${ch.joinToString(",") { "?" }})", ch.toTypedArray()); return n }
    /** File ids of the attachments of messages [ids] (what "also delete the files" removes). */
    fun chatAttIds(d: SQLiteDatabase, ids: Collection<String>): List<String> {
        val out = ArrayList<String>()
        for (ch in ids(ids)) d.rawQuery("SELECT ai FROM chat WHERE ai != '' AND id IN (${ch.joinToString(",") { "?" }})", ch.toTypedArray()).use { c -> while (c.moveToNext()) out += c.getString(0) }
        return out
    }
    fun chatClear(d: SQLiteDatabase) { d.delete("chat", null, null) }

    // ------------------------------------------------------------ files index

    private fun fileCv(e: FilesLogic.Entry) = ContentValues().apply {
        put("id", e.id); put("i", if (e.dir == FilesLogic.OUT) 1 else 0); put("n", e.name); put("z", e.size); put("t", e.at); put("m", e.mime)
        put("s", e.st); put("l", e.loc); put("c", if (e.chat) 1 else 0); put("u", e.dur)
    }
    fun fileEntry(c: Cursor) = FilesLogic.Entry(c.getString(0), if (c.getInt(1) == 1) FilesLogic.OUT else FilesLogic.IN, c.getString(2), c.getLong(3), c.getLong(4),
        c.getString(5), c.getString(6), c.getString(7), c.getInt(8) == 1, c.getInt(9))
    const val FILE_COLS = "id, i, n, z, t, m, s, l, c, u"

    /** Bumped by every change of the files index: a cheap render key for the launcher (no list is built to compare). */
    @Volatile var fileRev = 0L
    fun fileUpsert(d: SQLiteDatabase, e: FilesLogic.Entry) { fileRev++; d.insertWithOnConflict("file", null, fileCv(e), SQLiteDatabase.CONFLICT_REPLACE) }
    fun fileInsertNew(d: SQLiteDatabase, e: FilesLogic.Entry): Boolean = d.also { fileRev++ }.insertWithOnConflict("file", null, fileCv(e), SQLiteDatabase.CONFLICT_IGNORE) != -1L
    fun fileGet(d: SQLiteDatabase, id: String): FilesLogic.Entry? = d.rawQuery("SELECT $FILE_COLS FROM file WHERE id = ?", arrayOf(id)).use { c -> if (c.moveToFirst()) fileEntry(c) else null }
    /** True when the status really changed. */
    fun fileSetSt(d: SQLiteDatabase, id: String, st: String): Boolean = d.also { fileRev++ }.update("file", ContentValues().apply { put("s", st) }, "id = ? AND s != ?", arrayOf(id, st)) > 0
    fun fileDelete(d: SQLiteDatabase, id: String) { fileRev++; d.delete("file", "id = ?", arrayOf(id)) }
    /** Files from a parent not opened yet (the Today page's count). */
    fun fileUnopened(d: SQLiteDatabase): Int = d.rawQuery("SELECT COUNT(*) FROM file WHERE i = 0 AND s NOT IN ('gone', 'opened')", null).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
    fun fileClear(d: SQLiteDatabase) { fileRev++; d.delete("file", null, null) }
    /** Newest first; [before] = `at` of the oldest one already shown (0 = from the newest); at most [n] (+ `more`). */
    fun filePage(d: SQLiteDatabase, before: Long, n: Int): Pair<List<FilesLogic.Entry>, Boolean> {
        val l = ArrayList<FilesLogic.Entry>(n); var more = false
        d.rawQuery("SELECT $FILE_COLS FROM file WHERE ? <= 0 OR t < ? ORDER BY t DESC LIMIT ?", arrayOf(before.toString(), before.toString(), (n + 1).toString())).use { c ->
            while (c.moveToNext()) { if (l.size >= n) { more = true; break }; l += fileEntry(c) }
        }
        return l to more
    }
    fun fileAll(d: SQLiteDatabase): List<FilesLogic.Entry> = d.rawQuery("SELECT $FILE_COLS FROM file ORDER BY t DESC", null).use { c -> val l = ArrayList<FilesLogic.Entry>(c.count); while (c.moveToNext()) l += fileEntry(c); l }
    fun fileChat(d: SQLiteDatabase): List<FilesLogic.Entry> = d.rawQuery("SELECT $FILE_COLS FROM file WHERE c = 1", null).use { c -> val l = ArrayList<FilesLogic.Entry>(); while (c.moveToNext()) l += fileEntry(c); l }
    fun fileInbox(d: SQLiteDatabase): List<FilesLogic.Entry> = d.rawQuery("SELECT $FILE_COLS FROM file WHERE i = 0", null).use { c -> val l = ArrayList<FilesLogic.Entry>(); while (c.moveToNext()) l += fileEntry(c); l }

    /** Our own copy on the phone: a kid -> parent file in the app outbox. Public copies (Download / Pictures KidGuard: chat attachments, received files) are the family's, never deleted here. */
    fun isPrivate(i: Int, chat: Int, loc: String) = i == 1 && chat == 0 && loc.isNotEmpty() && !loc.startsWith("content://")

    /** Rows older than [cut] go, and the private outbox files of the `out` ones with them. Returns the rows deleted. */
    fun fileTrim(d: SQLiteDatabase, cut: Long): Int {
        val files = ArrayList<String>()
        d.rawQuery("SELECT l FROM file WHERE t < ? AND i = 1 AND c = 0 AND l != '' AND l NOT LIKE 'content://%'", arrayOf(cut.toString())).use { c -> while (c.moveToNext()) files += c.getString(0) }
        files.forEach { runCatching { File(it).delete() } }
        fileRev++
        return d.delete("file", "t < ?", arrayOf(cut.toString()))
    }

    // ------------------------------------------------------------ photo files (kind "shot")

    /** `filesDir/shots` (wrong-PIN photos, `<id>.jpg`) and `filesDir/snaps` (remote photos: `<fid>.jpg` + `.json` / `.err` + `th/<fid>.jpg`). */
    private fun shotFiles(c: Context): List<File> = listOf("shots", "snaps").flatMap { sub ->
        val dir = File(c.filesDir, sub)
        (dir.listFiles()?.filter { it.isFile } ?: emptyList()) + (File(dir, "th").listFiles()?.filter { it.isFile } ?: emptyList())
    }
    /** (rows = photos, bytes of every file, oldest mtime ms, 0 = none). */
    fun shotStats(c: Context): Triple<Long, Long, Long> {
        var n = 0L; var b = 0L; var old = 0L
        for (f in shotFiles(c)) { b += f.length(); if (f.name.endsWith(".jpg") && f.parentFile?.name != "th") n++; val t = f.lastModified(); if (t > 0 && (old == 0L || t < old)) old = t }
        return Triple(n, b, old)
    }
    /** (day start, bytes) per UTC day of the photo files. */
    fun shotDays(c: Context): List<Pair<Long, Long>> = HistLogic.fileDays(shotFiles(c).map { it.lastModified() to it.length() })
    /** Photos last modified before [cut] go; returns how many photos (not files). */
    fun shotTrim(c: Context, cut: Long): Int {
        var n = 0
        for (f in shotFiles(c)) if (f.lastModified() < cut) { if (f.name.endsWith(".jpg") && f.parentFile?.name != "th") n++; f.delete() }
        return n
    }
}
