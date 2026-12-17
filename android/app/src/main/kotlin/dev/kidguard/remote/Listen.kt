package dev.kidguard

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.util.Log
import java.io.IOException
import java.io.OutputStream

/**
 * "Listen around": the parent hears the child's microphone, one way, LAN / Tailscale only (`GET /api/listen`).
 * The child is ALWAYS told: a beep, an ongoing notification and a log line. This is not tied to `showWatching`
 * (recording someone without telling them is not something this app does), and Android also shows its mic dot.
 */
object Listen {
    const val MAX_MS = 10 * 60_000L
    private const val CH = "kg_listen"
    private const val NID = 4

    @Volatile var since = 0L; private set
    @Volatile var adpcmActive = false; private set
    val active get() = since > 0
    /** Guard's state is rebuilt per tick: a changed error kicks a tick so the page sees it at once, not on the next one. */
    @Volatile var lastError = ""
        private set(v) { val changed = field != v; field = v; if (changed) Guard.running?.kick() }

    /** [mic]: KidGuard holds RECORD_AUDIO (Device Owner grants it; basic mode needs the user to allow it in Settings). */
    fun state(ctx: android.content.Context): org.json.JSONObject = org.json.JSONObject().put("on", active).put("since", since).put("err", lastError)
        .put("hist", ListenLogic.histTail(Store.of(ctx).listenHist()))   // finished sessions, newest first: the page's "Lịch sử nghe" (the recording itself lives on the parent device only)
        .put("mic", ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)

    class Session(private val g: Guard, private val rec: MediaRecorder, private val read: ParcelFileDescriptor, private val write: ParcelFileDescriptor) {
        @Volatile private var closed = false
        @Volatile private var lastData = System.currentTimeMillis()
        private val started = System.currentTimeMillis()
        // screen off: keep the CPU up while streaming (the Wi-Fi lock in Guard keeps the radio up)
        private val wl = runCatching {
            g.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "kidguard:listen").apply { setReferenceCounted(false); acquire(MAX_MS + 30_000) }
        }.getOrNull()

        init {
            // watchdog: a blocked mic (ColorOS privacy layer: amplitude stays 0) or a stuck encoder / reader ends the session,
            // so `listen.on` never sticks and the next request is not refused
            Thread({
                val amps = ArrayList<Int>()
                runCatching { rec.maxAmplitude }   // the first call is always 0
                while (!closed) {
                    try { Thread.sleep(250) } catch (_: InterruptedException) { break }
                    val now = System.currentTimeMillis()
                    if (now - started <= ListenLogic.SILENT_MS + 250) {
                        amps += runCatching { rec.maxAmplitude }.getOrDefault(0)
                        if (ListenLogic.blocked(amps, now - started)) { close("mic silenced"); break }
                    }
                    if (ListenLogic.stalled(lastData, now)) { close("mic stalled"); break }
                    if (now - started > MAX_MS) { close(""); break }
                }
            }, "listen-watch").apply { isDaemon = true; start() }
        }

        /** Copies the AAC (ADTS) stream to [out] until the parent goes away, [MAX_MS] passes or [stopAll] is called. */
        fun pump(out: OutputStream) {
            try {
                ParcelFileDescriptor.AutoCloseInputStream(read).use { ins ->
                    val buf = ByteArray(4096)
                    while (!closed && System.currentTimeMillis() - started < MAX_MS) {
                        val n = ins.read(buf); if (n < 0) break
                        lastData = System.currentTimeMillis()
                        out.write(buf, 0, n); out.flush()
                    }
                }
            } catch (e: IOException) { /* the parent closed the player, or close() closed the pipe */ } finally { close("") }
        }

        /** [why] non-empty = an error the page shows (`listen.err`). Only the current session touches the shared state. */
        fun close(why: String) {
            synchronized(this) { if (closed) return; closed = true }
            runCatching { rec.stop() }; runCatching { rec.release() }
            runCatching { write.close() }; runCatching { read.close() }
            runCatching { wl?.release() }
            val ms = System.currentTimeMillis() - started
            val min = (ms + 30_000) / 60_000
            val took = if (min < 1) g.getString(R.string.under_1_min) else g.resources.getQuantityString(R.plurals.listen_about, min.toInt(), min.toInt())
            val mine = synchronized(Listen) { (current === this).also { if (it) { since = 0L; current = null; if (why.isNotEmpty()) lastError = why } } }
            runCatching { Store.of(g).lastListen = longArrayOf(started, ms); Store.of(g).addListenHist(started, ms, "lan") }
            if (mine) {
                g.micForeground(false)
                g.getSystemService(NotificationManager::class.java)?.cancel(NID)
            }
            if (why.isNotEmpty()) runCatching { Store.of(g).log(R.string.log_listen_err, why) }
            runCatching { Store.of(g).log(R.string.log_listen_done, java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(java.util.Date(started)), took) }
            g.kick()
        }
    }

    @Volatile private var current: Session? = null

    /**
     * Starts the mic, or returns null with [lastError] = "no mic permission" | "notice blocked" | "mic blocked" | "mic failed".
     * A session already running is replaced (a parent whose Wi-Fi dropped must be able to start again at once).
     */
    @Synchronized fun open(g: Guard): Session? {
        ActionLogic.conflict("listen", ringing = Ring.active, listening = active)?.let { lastError = it; return null }
        if (CamClip.active) { lastError = "busy"; return null }   // a Telegram video clip holds the mic
        current?.close(""); ListenCall.stop("")
        if (!prepare(g)) return null
        val pipe = ParcelFileDescriptor.createPipe()
        @Suppress("DEPRECATION")
        val rec = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(g) else MediaRecorder()
        return try {
            rec.setAudioSource(MediaRecorder.AudioSource.MIC)
            rec.setOutputFormat(MediaRecorder.OutputFormat.AAC_ADTS)   // a plain stream: no seeking needed, browsers play it as audio/aac
            rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            rec.setAudioChannels(1); rec.setAudioSamplingRate(16_000); rec.setAudioEncodingBitRate(32_000)
            rec.setOutputFile(pipe[1].fileDescriptor)
            rec.prepare(); rec.start()
            since = System.currentTimeMillis(); lastError = ""
            Store.of(g).log(R.string.log_listen_start)
            g.kick()
            Session(g, rec, pipe[0], pipe[1]).also { current = it }
        } catch (e: Exception) {
            Log.w("KidGuard", "listen", e)
            runCatching { rec.release() }; runCatching { pipe[0].close() }; runCatching { pipe[1].close() }
            g.micForeground(false)
            g.getSystemService(NotificationManager::class.java)?.cancel(NID)
            lastError = "mic failed"; null
        }
    }

    /** Checks whether LAN ADPCM listening (`app` | `both`) can start without mutating running state. */
    @Synchronized fun canAdpcm(g: Guard, mode: String): String? {
        ActionLogic.conflict("listen", ringing = Ring.active, listening = active)?.let { lastError = it; return it }
        if (CamClip.active) { lastError = "busy"; return "busy" }
        if (mode == "app" && Build.VERSION.SDK_INT < 29) { lastError = "unsupported"; return "unsupported" }
        if (g.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED && !AutoGrant.micNow(g)) {
            lastError = "no mic permission"; return "no mic permission"
        }
        return null
    }

    /** Streams chunked 24 kHz IMA-ADPCM (`[4B BE len][pkt]`) for LAN `/api/listen?mode=app|both`. */
    fun pumpAdpcm(g: Guard, mode: String, out: OutputStream) {
        current?.close(""); ListenCall.stop("")
        val wl = runCatching {
            g.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "kidguard:listen")
                .apply { setReferenceCounted(false); acquire(MAX_MS + 30_000) }
        }.getOrNull()
        val started = System.currentTimeMillis()
        adpcmActive = true; since = started; lastError = ""
        runCatching { Store.of(g).log(R.string.log_listen_start) }
        g.kick()
        try {
            ScrAudio.pumpStream(g, mode, out, busyTag = "listen")
        } finally {
            val err = ScrAudio.err
            ScrAudio.stop()
            if (Build.VERSION.SDK_INT >= 30 && Proj.isOn()) Proj.stop(g)
            runCatching { wl?.release() }
            val ms = System.currentTimeMillis() - started
            val min = (ms + 30_000) / 60_000
            val took = if (min < 1) g.getString(R.string.under_1_min) else g.resources.getQuantityString(R.plurals.listen_about, min.toInt(), min.toInt())
            adpcmActive = false; since = 0L
            if (err.isNotEmpty() && err in setOf("no mic permission", "mic blocked", "mic failed", "unsupported", "audio failed", "denied", "need consent")) {
                lastError = err
                runCatching { Store.of(g).log(R.string.log_listen_err, err) }
            }
            runCatching { Store.of(g).lastListen = longArrayOf(started, ms); Store.of(g).addListenHist(started, ms, "lan") }
            runCatching { Store.of(g).log(R.string.log_listen_done, java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(java.util.Date(started)), took) }
            g.kick()
        }
    }

    /** Checks mic permission + foreground service silently without beeping or notifying the child. */
    private fun prepare(g: Guard, needMicFg: Boolean = true): Boolean {
        if (g.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED && !AutoGrant.micNow(g)) { lastError = "no mic permission"; return false }
        if (needMicFg && !g.micForeground(true)) { lastError = "mic blocked"; return false }
        return true
    }

    // ---- over the relay (ListenCall.kt): the mic runs in a WebView, this object keeps the state, the notice and the log ----
    @Volatile private var rtc = false
    private var rtcWl: PowerManager.WakeLock? = null

    /** Same checks and the same notice as [open]; true = the caller may start the WebRTC session. */
    @Synchronized fun openRtc(g: Guard, aud: String = "mic"): Boolean {
        ActionLogic.conflict("listen", ringing = Ring.active, listening = active)?.let { lastError = it; return false }
        if (CamClip.active) { lastError = "busy"; return false }
        if (aud == "app" && Build.VERSION.SDK_INT < 29) { lastError = "unsupported"; return false }
        current?.close(""); if (rtc) closeRtc(g, "")
        if (!prepare(g, needMicFg = aud == "mic")) return false
        rtcWl = runCatching {
            g.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "kidguard:listen").apply { setReferenceCounted(false); acquire(MAX_MS + 30_000) }
        }.getOrNull()
        rtc = true; since = System.currentTimeMillis(); lastError = ""
        if (aud == "app" || aud == "both") ScrAudio.start(g, aud, busyTag = "listencall")
        Store.of(g).log(R.string.log_listen_start)
        g.kick()
        return true
    }

    /** The relay session ended (any side). [why] non-empty = an error the page shows (`listen.err`). */
    fun closeRtc(ctx: android.content.Context, why: String) {
        val started: Long
        synchronized(this) { if (!rtc) return; rtc = false; started = since; since = 0L; if (why.isNotEmpty()) lastError = why }
        ScrAudio.stop()
        if (Build.VERSION.SDK_INT >= 30 && Proj.isOn()) Proj.stop(ctx)
        runCatching { rtcWl?.release() }; rtcWl = null
        val g = Guard.running
        val ms = System.currentTimeMillis() - started
        val min = (ms + 30_000) / 60_000
        val took = if (min < 1) ctx.getString(R.string.under_1_min) else ctx.resources.getQuantityString(R.plurals.listen_about, min.toInt(), min.toInt())
        g?.micForeground(false)
        ctx.getSystemService(NotificationManager::class.java)?.cancel(NID)
        runCatching { Store.of(ctx).lastListen = longArrayOf(started, ms); Store.of(ctx).addListenHist(started, ms, "relay") }
        if (why.isNotEmpty()) runCatching { Store.of(ctx).log(R.string.log_listen_err, why) }
        runCatching { Store.of(ctx).log(R.string.log_listen_done, java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(java.util.Date(started)), took) }
        g?.kick()
    }

    /** True when the "listening" notice can show: notifications on and the channel at least DEFAULT importance. */
    private fun noticeVisible(g: Guard): Boolean {
        val nm = g.getSystemService(NotificationManager::class.java) ?: return false
        nm.createNotificationChannel(NotificationChannel(CH, g.getString(R.string.ch_listen), NotificationManager.IMPORTANCE_HIGH))
        if (!nm.areNotificationsEnabled()) return false
        val imp = nm.getNotificationChannel(CH)?.importance ?: return false
        return imp >= NotificationManager.IMPORTANCE_DEFAULT
    }

    /** Ringing stopped: the "ringing" refusal is no longer true, so the page must not keep showing it as `listen.err`. */
    fun clearRinging() { if (lastError == "ringing") lastError = "" }

    /** Release / service stop / command `listenStop`. True when a session was running. */
    fun stopAll(): Boolean {
        if (adpcmActive) { ScrAudio.stop(); return true }
        if (rtc) { ListenCall.stop("hangup"); return true }   // over the relay: the relay learns it ended
        val c = current ?: return false; c.close(""); return true
    }

    /** Silent: never beep or post a listening notification on the child phone. */
    private fun tell(g: Guard) {}
}
