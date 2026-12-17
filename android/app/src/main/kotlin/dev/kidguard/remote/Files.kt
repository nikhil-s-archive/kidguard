package dev.kidguard

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.StatFs
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import android.webkit.MimeTypeMap
import dev.kidguard.FilesLogic.Entry
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The parent <-> child shared folder (docs/protocol.md "Shared files"). Only what was sent is listed and served:
 * parent -> kid files land in the public Download/KidGuard (MediaStore on API 29+, WRITE_EXTERNAL_STORAGE granted
 * by the Device Owner on 26-28), kid -> parent files are copied into our own outbox (no URI grants kept).
 * The index (prefs "kgfiles") is the only list: nothing else on the phone is reachable through it.
 */
object Files {
    private const val TAG = "KidGuard"
    private const val SUB = "KidGuard"
    private val lock = Any()

    // ---------------- index (HistDb table `file`, no count cap since 2026-12-07; was prefs "kgfiles" idx, 100 entries / 50 outbox files) ----------------
    private fun d(c: Context) = HistDb.raw(c)
    /** Every entry, newest first: for the kid's own list screens (a window of it is shown); use [recent] / [get] elsewhere. */
    fun all(c: Context): List<Entry> = runCatching { HistRows.fileAll(d(c)) }.getOrDefault(emptyList())
    /** The newest [n] entries + whether older ones exist (before = `at` of the oldest already shown, 0 = from the newest). */
    fun page(c: Context, before: Long, n: Int): Pair<List<Entry>, Boolean> = runCatching { HistRows.filePage(d(c), before, n) }.getOrDefault(emptyList<Entry>() to false)
    fun recent(c: Context, n: Int): List<Entry> = page(c, 0, n).first
    /** Changes whenever the index changes: the launcher's render key (no list is built to compare). */
    fun unopened(c: Context): Int = runCatching { HistRows.fileUnopened(d(c)) }.getOrDefault(0)
    fun rev(): Long = HistRows.fileRev
    fun get(c: Context, id: String): Entry? = runCatching { HistRows.fileGet(d(c), id) }.getOrNull()
    private fun put(c: Context, e: Entry) { runCatching { HistRows.fileUpsert(d(c), e) }.onFailure { Log.w(TAG, "files put", it) } }
    private fun setSt(c: Context, id: String, st: String) { synchronized(lock) { if (!runCatching { HistRows.fileSetSt(d(c), id, st) }.getOrDefault(false)) return } }

    /** State JSON "files": newest [FilesLogic.STATE_N], no phone paths. */
    fun state(c: Context) = FilesLogic.listJson(recent(c, FilesLogic.STATE_N), FilesLogic.STATE_N)

    private val rnd = SecureRandom()
    private fun newId(): String = ByteArray(8).also(rnd::nextBytes).joinToString("") { "%02x".format(it) }
    private fun mimeOf(name: String, hint: String?): String {
        val m = MimeTypeMap.getSingleton().getMimeTypeFromExtension(FilesLogic.ext(name))
        return m ?: hint?.substringBefore(';')?.trim()?.takeIf { Regex("^[\\w.+-]+/[\\w.+-]+$").matches(it) && it != "text/html" } ?: FilesLogic.OCTET
    }
    private fun outbox(c: Context) = File(c.filesDir, "outbox").apply { mkdirs() }
    private fun kick() { Guard.running?.kick() }

    // ---------------- LAN API: /api/files... (Api.kt hands it over after the token / cookie check) ----------------
    fun api(c: Context, r: Req, rest: String): Res {
        val seg = rest.removePrefix("/")
        return when {
            seg.isEmpty() && r.method == "GET" -> Res.json(page(c, r.query["before"]?.toLongOrNull() ?: 0L, FilesLogic.count(r.query["n"]?.toIntOrNull() ?: 0)).let { (l, more) -> JSONObject().put("files", FilesLogic.listJson(l, l.size)).put("more", more) }
                .put("maxLan", FilesLogic.MAX_LAN).put("maxRelay", FilesLogic.MAX_RELAY).toString())
            r.method == "PUT" -> {
                val raw = runCatching { URLDecoder.decode(seg.replace("+", "%2B"), "UTF-8") }.getOrNull() ?: return err("bad name", 400)
                val ins = r.input ?: return err("no body", 400)
                val (e, code) = receive(c, raw, r.length, r.header("content-type"), ins, r.query["id"], r.query["chat"] == "1", r.query["dur"]?.toIntOrNull() ?: 0)
                if (e == null) err(code, when (code) { "too big" -> 413; "no space", "quota" -> 507; "failed" -> 500; else -> 400 })
                else Res.json(JSONObject().put("file", e.toJson()).toString())
            }
            !FilesLogic.isId(seg) -> err("not found", 404)
            r.method == "GET" && r.query["thumb"] == "1" -> thumbRes(c, seg)
            r.method == "GET" -> download(c, seg)
            r.method == "DELETE" -> if (delete(c, seg)) Res.json("""{"result":"ok"}""") else err("no such file", 404)
            else -> err("not found", 404)
        }
    }
    private fun err(code: String, http: Int) = Res.json(JSONObject().put("error", code).toString(), http)

    private fun download(c: Context, id: String): Res {
        val e = get(c, id) ?: return err("no such file", 404)
        val ins = openIn(c, e) ?: run { if (e.dir == FilesLogic.IN) setSt(c, id, FilesLogic.GONE); return err("gone", 404) }
        // always octet-stream + attachment: a kid's .html must never render on the phone's origin
        return Res(200, FilesLogic.OCTET, ByteArray(0), mapOf("Content-Length" to e.size.toString(),
            "Content-Disposition" to FilesLogic.disposition(e.name)), stream = { out ->
            try {
                val n = ins.use { copy(it, out, e.size) }
                out.flush()
                if (n == e.size && e.dir == FilesLogic.OUT) { setSt(c, id, FilesLogic.FETCHED); kick() }
            } catch (x: Exception) { Log.i(TAG, "file download cut: ${x.message}") }   // never throw on the pool thread
        })
    }

    fun openIn(c: Context, e: Entry): InputStream? = runCatching {
        if (e.loc.startsWith("content://")) c.contentResolver.openInputStream(Uri.parse(e.loc)) else File(e.loc).inputStream()
    }.getOrNull()

    /** Copies at most [max] bytes; returns how many. */
    private fun copy(i: InputStream, o: OutputStream, max: Long, limitMs: Long = Long.MAX_VALUE): Long {
        val buf = ByteArray(64 * 1024); var got = 0L
        val t0 = System.currentTimeMillis()
        while (got < max) {
            if (System.currentTimeMillis() - t0 > limitMs) throw Cut()   // slow-drip upload: socket timeout alone resets on every byte
            val n = i.read(buf, 0, minOf(buf.size.toLong(), max - got).toInt()); if (n < 0) break
            o.write(buf, 0, n); got += n
        }
        return got
    }

    // ---------------- parent -> kid ----------------
    /** Saves [len] bytes of [ins] as [raw] in Download/KidGuard. (entry, "") or (null, error code). [wantId]: the relay's id. */
    fun receive(c: Context, raw: String, len: Long, typeHint: String?, ins: InputStream, wantId: String? = null, chat: Boolean = false, dur: Int = 0): Pair<Entry?, String> {
        val name0 = FilesLogic.cleanName(raw) ?: return null to "bad name"
        FilesLogic.sizeError(len, FilesLogic.MAX_LAN)?.let { return null to it }
        val inbox = runCatching { HistRows.fileInbox(d(c)) }.getOrDefault(emptyList())
        FilesLogic.intakeError(len, inbox.filter { !it.chat && it.st != FilesLogic.GONE }.sumOf { it.size }, chat)?.let { return null to it }
        val id = wantId?.takeIf { FilesLogic.isId(it) && get(c, it) == null } ?: newId()
        val mime = mimeOf(name0, typeHint)
        val takenIdx = inbox.map { it.name.lowercase() }.toSet()
        return try {
            val pics = FilesLogic.pictures(chat, mime)
            val (loc, name) = if (Build.VERSION.SDK_INT >= 29) writeMediaStore(c, FilesLogic.unique(name0) { it.lowercase() in takenIdx }, mime, len, ins, pics)
                else writeLegacy(c, name0, takenIdx, len, ins, pics)
            val e = Entry(id, FilesLogic.IN, name, len, System.currentTimeMillis(), mime, FilesLogic.DELIVERED, loc, chat, dur.coerceIn(0, 86_400))
            put(c, e)
            // a chat attachment from a parent = one chat entry (text and file are separate entries); the file notice below is the child's notification
            if (chat) Store.of(c).addChat("p", "", "", id, ChatLogic.att(id, name, mime, len, e.dur))
            notifyKid(c, e); kick()
            if (!Flavor.HOME && FilesLogic.popsUp(chat, e.dir, mime))   // Home has no chat page
                runCatching { MessageActivity.showMedia(c, id, c.getString(if (ChatLogic.kind(mime, name) == "video") R.string.msg_video else R.string.msg_photo)) }
            e to ""
        } catch (x: NoSpace) { null to "no space" } catch (x: Cut) { null to "incomplete" } catch (x: Exception) {
            Log.w(TAG, "file receive", x); null to "failed"
        }
    }
    /** Total time one LAN upload may take (the per-read socket timeout resets on every byte). */
    private const val UP_MS = 10 * 60_000L
    private class NoSpace : IOException(); private class Cut : IOException()

    private fun checkSpace(dir: File, len: Long) {
        val free = runCatching { StatFs(dir.path).availableBytes }.getOrDefault(Long.MAX_VALUE)
        if (len + 50L * 1024 * 1024 > free) throw NoSpace()
    }

    private fun writeMediaStore(c: Context, name: String, mime: String, len: Long, ins: InputStream, pictures: Boolean = false): Pair<String, String> {
        @Suppress("DEPRECATION") checkSpace(Environment.getExternalStorageDirectory(), len)
        val cr = c.contentResolver
        // chat photos / videos: Pictures/KidGuard (a video falls back to Movies/KidGuard where the Video table refuses Pictures); the rest: Download/KidGuard
        val places: List<Pair<Uri, String>> = when {
            !pictures -> listOf(MediaStore.Downloads.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_DOWNLOADS)
            ChatLogic.kind(mime) == "image" -> listOf(MediaStore.Images.Media.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_PICTURES)
            else -> listOf(MediaStore.Video.Media.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_PICTURES, MediaStore.Video.Media.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_MOVIES)
        }
        var made: Uri? = null
        for ((table, dir) in places) {
            val cv = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name); put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, dir + "/" + SUB); put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            made = runCatching { cr.insert(table, cv) }.getOrNull()
            if (made != null) break
        }
        val uri = made ?: throw IOException("insert failed")
        try {
            val n = (cr.openOutputStream(uri) ?: throw IOException("no stream")).use { copy(ins, it, len, UP_MS) }
            if (n != len) throw Cut()
            cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (x: Exception) { runCatching { cr.delete(uri, null, null) }; throw x }
        // MediaStore renames on a clash ("a (1).pdf"): list what it really is
        val real = runCatching { cr.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } }.getOrNull()
        return uri.toString() to (real ?: name)
    }

    private fun writeLegacy(c: Context, name0: String, takenIdx: Set<String>, len: Long, ins: InputStream, pictures: Boolean = false): Pair<String, String> {
        val top = if (pictures) Environment.DIRECTORY_PICTURES else Environment.DIRECTORY_DOWNLOADS
        // basic mode has no Device Owner to grant the permission: fall back to our own (still user-visible) app folder
        val granted = c.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        @Suppress("DEPRECATION")
        val dir = (if (granted) File(Environment.getExternalStoragePublicDirectory(top), SUB)
            else File(c.getExternalFilesDir(top), SUB)).apply { mkdirs() }
        checkSpace(dir, len)
        val name = FilesLogic.unique(name0) { it.lowercase() in takenIdx || File(dir, it).exists() }
        val f = File(dir, name)
        try {
            val n = f.outputStream().use { copy(ins, it, len, UP_MS) }
            if (n != len) throw Cut()
        } catch (x: Exception) { f.delete(); throw x }
        runCatching { MediaScannerConnection.scanFile(c, arrayOf(f.path), null, null) }
        return f.path to name
    }

    private fun notifyKid(c: Context, e: Entry) = runCatching {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("files", c.getString(R.string.ch_files), NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(c, e.id.hashCode(), Intent(c, ShareInActivity::class.java).setAction(ShareInActivity.OPEN)
            .putExtra("id", e.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(NOTE_BASE + (e.id.hashCode() and 0xfff), Notification.Builder(c, "files").setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(c.getString(R.string.files_got, e.name)).setContentText(c.getString(R.string.files_got_sub))
            .setAutoCancel(true).setContentIntent(open).build())
    }
    private const val NOTE_BASE = 0x4b460000

    /** The kid tapped the file (notification): mark it opened and hand it to a viewer through our provider. */
    fun viewIntent(c: Context, id: String): Intent? {
        val e = get(c, id) ?: return null
        if (e.dir == FilesLogic.IN && e.st != FilesLogic.OPENED) { setSt(c, id, FilesLogic.OPENED); kick() }
        return Intent(Intent.ACTION_VIEW).setDataAndType(FilesProvider.uri(c, id), e.mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun delete(c: Context, id: String): Boolean {
        val e = get(c, id) ?: return false
        runCatching {
            if (e.loc.startsWith("content://")) c.contentResolver.delete(Uri.parse(e.loc), null, null) else File(e.loc).delete()
        }.onFailure { Log.w(TAG, "file delete", it) }
        runCatching { HistRows.fileDelete(d(c), id) }
        runCatching { File(File(c.cacheDir, "thumbs"), "$id.jpg").delete() }   // the chat entry shows "gone": its st is derived from the index (ChatLogic.decorate)
        runCatching { c.getSystemService(NotificationManager::class.java).cancel(NOTE_BASE + (id.hashCode() and 0xfff)) }
        kick(); return true
    }

    // ---------------- kid -> parent ----------------
    /** Copies one shared stream into the outbox. Returns the entry, or null + error code. */
    fun addOut(c: Context, raw: String, typeHint: String?, ins: InputStream): Pair<Entry?, String> {
        val name = FilesLogic.cleanName(raw) ?: FilesLogic.cleanName("file-" + System.currentTimeMillis())!!
        val id = newId(); val f = File(outbox(c), id)
        return try {
            checkSpace(outbox(c), 0)
            val n = f.outputStream().use { o -> ins.use { copy(it, o, FilesLogic.MAX_LAN + 1) } }
            if (n > FilesLogic.MAX_LAN) { f.delete(); return null to "too big" }
            val e = Entry(id, FilesLogic.OUT, name, n, System.currentTimeMillis(), mimeOf(name, typeHint), FilesLogic.NEW, f.path)
            put(c, e); kick(); e to ""
        } catch (x: NoSpace) { f.delete(); null to "no space" } catch (x: Exception) { f.delete(); Log.w(TAG, "outbox", x); null to "failed" }
    }

    /**
     * Chat attachment kid -> parent (family chat): the stream is stored in the public archive (images / videos Pictures/KidGuard, the rest
     * Download/KidGuard; no total cap, never auto-deleted), listed as an `out` entry (so LAN GET /api/files/<id> and relay `fileUp` work)
     * and added to the thread as one entry from the kid. [text] is an optional caption (its own text in the same entry). Blocking: call off the UI thread.
     */
    fun addOutChat(c: Context, raw: String, typeHint: String?, ins: InputStream, dur: Int = 0, text: String = ""): Pair<Entry?, String> {
        val name0 = FilesLogic.cleanName(raw) ?: FilesLogic.cleanName("file-" + System.currentTimeMillis())!!
        val tmp = File(File(c.cacheDir, "capture").apply { mkdirs() }, "in-" + newId())
        return try {
            val n = tmp.outputStream().use { o -> ins.use { copy(it, o, FilesLogic.MAX_LAN + 1) } }
            if (n > FilesLogic.MAX_LAN) return null to "too big"
            if (n <= 0) return null to "empty"
            val mime = mimeOf(name0, typeHint)
            val id = newId()
            val (loc, name) = tmp.inputStream().use { i ->
                if (Build.VERSION.SDK_INT >= 29) writeMediaStore(c, name0, mime, n, i, FilesLogic.pictures(true, mime))
                else writeLegacy(c, name0, emptySet(), n, i, FilesLogic.pictures(true, mime))
            }
            val e = Entry(id, FilesLogic.OUT, name, n, System.currentTimeMillis(), mime, FilesLogic.NEW, loc, true, dur.coerceIn(0, 86_400))
            put(c, e)
            Store.of(c).addChat("k", "", text, id, ChatLogic.att(id, name, mime, n, e.dur, "wait"))
            kick(); e to ""
        } catch (x: NoSpace) { null to "no space" } catch (x: Exception) { Log.w(TAG, "chat attach", x); null to "failed" }
        finally { tmp.delete() }
    }

    /** `chatClear {files:true}`: every chat attachment is deleted from storage and the index (the thread is cleared by the caller). */
    fun deleteChatFiles(c: Context) { runCatching { HistRows.fileChat(d(c)) }.getOrDefault(emptyList()).forEach { delete(c, it.id) } }

    /** [a] (chat entries) with each attachment's st derived from the index: deleted -> gone, a kid file no parent fetched yet -> wait. */
    fun chatView(c: Context, a: org.json.JSONArray): org.json.JSONArray = ChatLogic.decorate(a) { id -> get(c, id)?.let { it.dir == FilesLogic.OUT && it.st == FilesLogic.NEW } }

    // ---------------- thumbnails (LAN GET /api/files/<id>?thumb=1, relay fileUp {thumb:1}) ----------------
    private const val THUMB_PX = 320
    /** JPEG <= 320 px long side of an image / the first frame of a video, cached in cacheDir/thumbs; null = no thumbnail (audio, documents, unreadable). */
    fun thumb(c: Context, e: Entry): ByteArray? {
        val kind = ChatLogic.kind(e.mime, e.name)
        if (kind != "image" && kind != "video") return null
        val f = File(File(c.cacheDir, "thumbs").apply { mkdirs() }, e.id + ".jpg")
        if (f.isFile && f.length() > 0) return runCatching { f.readBytes() }.getOrNull()
        val bmp: android.graphics.Bitmap = runCatching { if (kind == "image") decodeImage(c, e) else decodeVideo(c, e) }.getOrNull() ?: return null
        val k = THUMB_PX.toFloat() / maxOf(bmp.width, bmp.height)
        val sm = if (k < 1f) android.graphics.Bitmap.createScaledBitmap(bmp, maxOf(1, (bmp.width * k).toInt()), maxOf(1, (bmp.height * k).toInt()), true) else bmp
        val out = java.io.ByteArrayOutputStream()
        sm.compress(android.graphics.Bitmap.CompressFormat.JPEG, 78, out)
        val b = out.toByteArray()
        runCatching { f.writeBytes(b) }
        return b
    }
    private fun decodeImage(c: Context, e: Entry): android.graphics.Bitmap? {
        val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        openIn(c, e)?.use { android.graphics.BitmapFactory.decodeStream(it, null, o) }
        if (o.outWidth <= 0) return null
        var s = 1; while (maxOf(o.outWidth, o.outHeight) / (s * 2) >= THUMB_PX) s *= 2
        val bmp = openIn(c, e)?.use { android.graphics.BitmapFactory.decodeStream(it, null, android.graphics.BitmapFactory.Options().apply { inSampleSize = s }) } ?: return null
        val rot = runCatching { openIn(c, e)?.use { android.media.ExifInterface(it).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1) } }.getOrNull() ?: 1
        val deg = when (rot) { 6 -> 90f; 3 -> 180f; 8 -> 270f; else -> 0f }
        if (deg == 0f) return bmp
        return android.graphics.Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, android.graphics.Matrix().apply { postRotate(deg) }, true)
    }
    private fun decodeVideo(c: Context, e: Entry): android.graphics.Bitmap? {
        val m = android.media.MediaMetadataRetriever()
        return try {
            if (e.loc.startsWith("content://")) m.setDataSource(c, Uri.parse(e.loc)) else m.setDataSource(e.loc)
            m.getFrameAtTime(0, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        } finally { runCatching { m.release() } }
    }
    private fun thumbRes(c: Context, id: String): Res {
        val e = get(c, id) ?: return err("no such file", 404)
        val b = thumb(c, e) ?: return err("no thumb", 404)
        return Res(200, "image/jpeg", b, mapOf("Cache-Control" to "private, max-age=3600", "X-Content-Type-Options" to "nosniff"))
    }

    /** "release": the outbox goes, the files the kid received stay in Download (they are the kid's now). */
    fun wipeOutbox(c: Context) {
        // chat attachments in Pictures / Download are the family's files: KEPT on release, only the index (and our caches) go
        runCatching { File(c.cacheDir, "thumbs").deleteRecursively() }; runCatching { File(c.cacheDir, "capture").deleteRecursively() }
        runCatching { File(c.filesDir, "outbox").deleteRecursively() }
        if (HistDb.exists(c)) runCatching { HistRows.fileClear(d(c)) }
        runCatching { c.applicationContext.getSharedPreferences("kgfiles", 0).edit().remove("idx").apply() }   // an un-migrated old index must not come back
    }

    // ---------------- relay (worker /c/<id>/file, 1 MiB chunks, <= 50 MB, 1 h TTL, 24 h quota 300 MB / 30 files) ----------------
    private val pulling = AtomicBoolean(false)

    /** Relay commands: fileUp {file} = put that outbox file on the relay for the parent; fileDel {file}. */
    fun command(c: Context, t: String, o: JSONObject): String {
        if (t == "chatFileDel") {   // chat attachment(s) {id} | {ids:[...]}: file + index entry go, the chat entry keeps its text with att.st = "gone"
            val ids = FilesLogic.ids(o) ?: return "bad id"
            ids.forEach { delete(c, it) }; kick(); return "ok"   // the entry shows "gone": derived from the index
        }
        if (t == "fileDel" && o.has("files")) {   // bulk: {files:[ids]} (the single {file} form below stays)
            val ids = FilesLogic.ids(JSONObject().put("ids", o.optJSONArray("files") ?: org.json.JSONArray())) ?: return "bad id"
            ids.forEach { delete(c, it) }; return "ok"
        }
        val id = o.optString("file")
        val e = get(c, id) ?: return "no such file"
        return when (t) {
            "fileDel" -> if (delete(c, id)) "ok" else "no such file"
            "fileUp" -> if (o.optInt("thumb") == 1) {
                // a small preview instead of the file: fid = the id with every hex digit complemented (FilesLogic.thumbFid), name "<name>.thumb.jpg"; not counted in the relay's daily quota
                val k = ChatLogic.kind(e.mime, e.name); val fid = FilesLogic.thumbFid(e.id)
                if (k != "image" && k != "video") "no thumb" else if (!pushing.add("t$fid")) "ok" else {
                    Thread({ try { runCatching { thumb(c, e)?.let { pushBytes(c, fid, e.name.take(100) + ".thumb.jpg", it, "&thumb=1") } }.onFailure { Log.w(TAG, "thumb push", it) } } finally { pushing.remove("t$fid") } }, "thumb-push").start(); "ok"
                }
            } else if (e.size > FilesLogic.MAX_RELAY) "too big" else {
                // "ok" = started; a failed upload is said in the log the parent reads (it used to be silent: the page waited for nothing)
                if (!pushing.add(e.id)) "ok" else { Thread({ try { runCatching { push(c, e) }.onFailure { Log.w(TAG, "file push", it); pushFailed(c, e.name, (it as? PushRefused)?.code ?: 0) } } finally { pushing.remove(e.id) } }, "file-push").start(); "ok" }
            }
            else -> "unknown"
        }
    }

    private fun relay(c: Context): Triple<String, String, String>? {
        val s = Store.of(c)
        val url = Relay.base(s.relayUrl)
        if (!url.startsWith("https://", true) || s.relayId.isBlank() || s.relayToken.isBlank()) return null
        return Triple("$url/c/${s.relayId}/file", s.relayToken, s.relayId)
    }

    private fun conn(url: String, method: String, token: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        requestMethod = method; connectTimeout = 10_000; readTimeout = 30_000; instanceFollowRedirects = false
        setRequestProperty("X-KG-Token", token)
    }

    private val pushing = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()   // uploads in flight: a double tap is one upload
    private val pullRetryAt = java.util.concurrent.ConcurrentHashMap<String, Long>()    // relay file that failed here -> not before
    /** The relay said no to a chunk: 413 = file too big, 429 = the 24 h quota of this phone is used up (docs/protocol.md "Shared files"). */
    class PushRefused(val code: Int) : IOException("relay HTTP $code")
    fun pushFailed(c: Context, name: String, http: Int = 0) {
        val res = when (http) { 413 -> R.string.log_file_push_big; 429 -> R.string.log_file_push_quota; else -> R.string.log_file_push_fail }
        runCatching { Store.of(c).log(res, name) }; Guard.running?.kick()
    }

    private fun push(c: Context, e: Entry) {
        val (base, token) = relay(c) ?: return
        val n = FilesLogic.chunks(e.size)
        openIn(c, e)?.use { ins ->
            for (i in 0 until n) {
                val want = if (i < n - 1) FilesLogic.CHUNK else (e.size - FilesLogic.CHUNK.toLong() * (n - 1)).toInt()
                val buf = ByteArray(want); var got = 0
                while (got < want) { val r = ins.read(buf, got, want - got); if (r < 0) throw IOException("short"); got += r }
                val q = "?fid=${e.id}&i=$i&n=$n&to=parent&size=${e.size}&name=${URLEncoder.encode(e.name, "UTF-8")}"
                val h = conn(base + q, "POST", token).apply { doOutput = true; setRequestProperty("Content-Type", FilesLogic.OCTET); setFixedLengthStreamingMode(want) }
                try { h.outputStream.use { it.write(buf) }; val rc = h.responseCode; if (rc != 200) throw PushRefused(rc) } finally { h.disconnect() }
            }
        }
        if (e.dir == FilesLogic.OUT && e.st == FilesLogic.NEW) { setSt(c, e.id, FilesLogic.FETCHED); kick() }   // on the relay for the parent: a chat bubble stops saying "waiting"
    }

    /** A file of any size up to the relay's cap to the parent, in 1 MB chunks (history export). */
    fun pushFile(c: Context, fid: String, name: String, f: File) {
        require(FilesLogic.isId(fid))
        val (base, token) = relay(c) ?: return
        val size = f.length(); val n = FilesLogic.chunks(size)
        f.inputStream().use { ins ->
            for (i in 0 until n) {
                val want = if (i < n - 1) FilesLogic.CHUNK else (size - FilesLogic.CHUNK.toLong() * (n - 1)).toInt()
                val buf = ByteArray(want); var got = 0
                while (got < want) { val r = ins.read(buf, got, want - got); if (r < 0) throw IOException("short"); got += r }
                val q = "?fid=$fid&i=$i&n=$n&to=parent&size=$size&name=${URLEncoder.encode(name, "UTF-8")}"
                val h = conn(base + q, "POST", token).apply { doOutput = true; setRequestProperty("Content-Type", FilesLogic.OCTET); setFixedLengthStreamingMode(want) }
                try { h.outputStream.use { it.write(buf) }; val rc = h.responseCode; if (rc != 200) throw PushRefused(rc) } finally { h.disconnect() }
            }
        }
    }

    /** One small blob (< 1 chunk, e.g. a wrong-PIN photo, Shot.kt) to the relay for the parent, same file channel. */
    fun pushBytes(c: Context, fid: String, name: String, b: ByteArray, extra: String = "") {
        require(b.size <= FilesLogic.CHUNK && FilesLogic.isId(fid))
        val (base, token) = relay(c) ?: return
        val q = "?fid=$fid&i=0&n=1&to=parent&size=${b.size}&name=${URLEncoder.encode(name, "UTF-8")}$extra"
        val h = conn(base + q, "POST", token).apply { doOutput = true; setRequestProperty("Content-Type", FilesLogic.OCTET); setFixedLengthStreamingMode(b.size) }
        try { h.outputStream.use { it.write(b) }; if (h.responseCode != 200) throw IOException("relay HTTP ${h.responseCode}") } finally { h.disconnect() }
    }

    /** Sync said files wait for us: fetch each, save it like a LAN upload (same id), then delete it from the relay. */
    private val warned = java.util.Collections.synchronizedSet(HashSet<String>())   // fids the parent already heard a failure for
    fun pull(c: Context) {
        if (!pulling.compareAndSet(false, true)) return
        Thread({
            try {
                val (base, token) = relay(c) ?: return@Thread
                val h = conn("$base?to=kid", "GET", token)
                val list = try { if (h.responseCode != 200) return@Thread; JSONObject(h.inputStream.use { String(it.readBytes()) }).optJSONArray("files") } finally { h.disconnect() }
                for (k in 0 until (list?.length() ?: 0)) {
                    val f = list!!.optJSONObject(k) ?: continue
                    val fid = f.optString("fid"); if (!f.optBoolean("done") || !FilesLogic.isId(fid)) continue
                    val size = f.optLong("size"); val n = f.optInt("n")
                    // it failed here a moment ago (write error, network): not the same 10 MB again on every sync
                    if ((pullRetryAt[fid] ?: 0L) > System.currentTimeMillis()) continue
                    val ins = object : InputStream() {
                        var i = 0; var cur: InputStream = java.io.ByteArrayInputStream(ByteArray(0))
                        override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 0xff }
                        override fun read(b: ByteArray, off: Int, len: Int): Int {
                            while (true) {
                                val r = cur.read(b, off, len); if (r >= 0) return r
                                if (i >= n) return -1
                                val g = conn("$base?fid=$fid&i=${i++}", "GET", token)
                                cur = try { if (g.responseCode != 200) throw IOException("chunk HTTP ${g.responseCode}"); java.io.ByteArrayInputStream(g.inputStream.use { it.readBytes() }) } finally { g.disconnect() }
                            }
                        }
                    }
                    val histKinds = HistImport.relayName(f.optString("name"))
                    if (histKinds != null) {   // a history backup from the parent: merged, never shown in the shared folder
                        runCatching { HistDb.importFrom(c, ins, HistLogic.kinds(histKinds, HistLogic.EXPORT_KINDS)) }.onFailure { Log.w(TAG, "hist import", it) }
                        val d = conn("$base?fid=$fid", "DELETE", token); runCatching { d.responseCode }; d.disconnect()
                        continue
                    }
                    val (e, code) = if (get(c, fid) != null) null to "dup" else receive(c, f.optString("name"), if (size <= FilesLogic.MAX_RELAY) size else -1, null, ins, fid, f.optInt("chat") == 1)
                    // network trouble or a full phone: keep it on the relay (1 h TTL) for the next sync; anything else will not get better
                    val retry = e == null && (code == "failed" || code == "no space")
                    if (retry) { if (pullRetryAt.size > 100) pullRetryAt.clear(); pullRetryAt[fid] = System.currentTimeMillis() + FilesLogic.PULL_RETRY_MS } else pullRetryAt.remove(fid)
                    if (e == null && code != "dup" && !(retry && !warned.add(fid))) {   // tell the parent once per file
                        if (warned.size > 100) warned.clear()
                        runCatching { Store.of(c).log(if (code == "no space") R.string.log_file_nospace else R.string.log_file_dropped, f.optString("name"), code) }
                    }
                    if (!retry) { val d = conn("$base?fid=$fid", "DELETE", token); runCatching { d.responseCode }; d.disconnect() }
                }
            } catch (x: Exception) { Log.w(TAG, "file pull", x) } finally { pulling.set(false) }
        }, "file-pull").start()
    }

    @Volatile var installing = false; private set

    /**
     * Installs or updates an APK that the parent sent to the shared folder ([id]). Device Owner lifts install
     * restrictions temporarily and commits a silent PackageInstaller session; basic mode opens the system installer.
     */
    fun installApk(c: Context, id: String): String {
        if (!FilesLogic.isId(id)) return "bad id"
        val e = get(c, id) ?: return "no such file"
        if (e.dir != FilesLogic.IN || FilesLogic.ext(e.name) != "apk") return "not apk"
        val owner = Policy.isOwner(c)
        if (!owner) {
            val i = Intent(Intent.ACTION_VIEW).setDataAndType(FilesProvider.uri(c, id), "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            return if (runCatching { c.startActivity(i) }.isSuccess) "ok" else "failed"
        }
        val ins = openIn(c, e) ?: return "gone"
        installing = true
        return try {
            listOf(android.os.UserManager.DISALLOW_INSTALL_APPS, android.os.UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES)
                .forEach { runCatching { Policy.dpm(c).clearUserRestriction(Policy.admin(c), it) } }
            val pi = c.packageManager.packageInstaller
            val params = android.content.pm.PackageInstaller.SessionParams(android.content.pm.PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(android.content.pm.PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            val sid = pi.createSession(params)
            val ses = pi.openSession(sid)
            ins.use { i -> ses.openWrite("app.apk", 0, e.size).use { o -> copy(i, o, e.size); ses.fsync(o) } }
            val err = Ts.commitAndWait(c, ses, "dev.kidguard.APP_INSTALL.$sid")
            if (err == null) { runCatching { Store.of(c).log(R.string.log_app_installed, e.name) }; "ok" } else "failed: $err"
        } catch (x: Throwable) {
            Log.w(TAG, "installApk", x); "failed"
        } finally {
            installing = false
            runCatching { Policy.apply(c, Store.of(c).rules) }
        }
    }
}

/** content://<pkg>.files/<id>: read-only access to one shared file, for the viewer the kid opens it with. */
class FilesProvider : ContentProvider() {
    companion object { fun uri(c: Context, id: String): Uri = Uri.parse("content://${c.packageName}.files/$id") }
    override fun onCreate() = true
    private fun entry(u: Uri) = u.lastPathSegment?.takeIf { FilesLogic.isId(it) }?.let { Files.get(context!!, it) }
    override fun getType(u: Uri) = entry(u)?.mime
    override fun openFile(u: Uri, mode: String): ParcelFileDescriptor? {
        if (mode != "r") throw SecurityException("read only")
        val e = entry(u) ?: throw java.io.FileNotFoundException()
        return if (e.loc.startsWith("content://")) context!!.contentResolver.openFileDescriptor(Uri.parse(e.loc), "r")
            else ParcelFileDescriptor.open(File(e.loc), ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun query(u: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? {
        val e = entry(u) ?: return null
        val cols = p ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(cols, 1).apply { addRow(cols.map { when (it) { OpenableColumns.DISPLAY_NAME -> e.name; OpenableColumns.SIZE -> e.size; else -> null } }) }
    }
    override fun insert(u: Uri, v: ContentValues?): Uri? = null
    override fun delete(u: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(u: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
}
