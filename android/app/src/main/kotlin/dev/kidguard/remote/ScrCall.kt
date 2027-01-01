package dev.kidguard

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.concurrent.Executors
import java.util.zip.CRC32

/**
 * Direct P2P WebRTC live screen stream (`call.kind == "scr"`).
 * Reuses the `/call` signaling slot (relay or LAN) to open a direct DataChannel ("scr") from the phone's headless
 * WebView (ui/scr.html) to the parent's browser: adaptive HD/SD JPEG frames go phone -> parent from a background
 * capture worker (non-blocking `/frame`), parent inputs return over the same channel, and optional audio streams
 * via [ScrAudio]. H.264 prefers MediaProjection -> [ProjH264] when setup granted PROJECT_MEDIA (Developer
 * options can stay off); otherwise self-adb screenrecord, then JPEG. See [ProjLogic.h264Source].
 */
object ScrCall {
    private const val MAX_MS = 10 * 60_000L
    @Volatile private var cur = ""
    @Volatile private var offer: JSONObject? = null
    @Volatile private var done = ""
    @Volatile private var app: Context? = null
    @Volatile private var audMode = ""
    @Volatile private var audErr = ""
    @Volatile private var smooth = false
    @Volatile private var codec = "jpeg"
    @Volatile private var curQ = "auto"
    @Volatile private var curBuf = 0L
    @Volatile private var capThread: Thread? = null
    private var lastEnsureSmooth = 0L
    private var web: WebView? = null
    private val main = Handler(Looper.getMainLooper())
    private val cap = Runnable { stop("timeout") }
    private val inputRun = Executors.newSingleThreadExecutor { Thread(it, "scr-in").apply { isDaemon = true } }
    private val frameLock = Object()
    private val pktLock = Object()
    private var pendingPkt: ByteArray? = null
    private val h264Queue = ArrayDeque<ByteArray>()
    private var awaitingKey = true
    private var pendingBusy = false
    private var lastSig = -1L
    private var lastAt = 0L
    private var lastErr = ""
    private var lastQ = ""
    private var lastFrameRef: Acc.Frame? = null
    private var lastRawPkt: ByteArray = ByteArray(0)

    val active get() = cur.isNotEmpty()
    fun wantsProj(): Boolean {
        val ctx = app ?: return false
        return active && codec == "h264" && Proj.h264Source(ctx, codec, AdbH264.can(ctx), smooth) == "proj"
    }

    /** From [Call.fromRelay] when `call.kind == "scr"`. */
    fun fromRelay(g: Guard, c: JSONObject, base: String, rid: String, token: String) {
        val id = c.optString("id"); if (id.isEmpty()) return
        when (c.optString("st")) {
            "ring" -> {
                if (Flavor.HOME) return
                if (id == cur || done.split(' ').contains(id)) return
                if (base.isNotEmpty()) Call.relay = Triple(base, rid, token)
                if (cur.isNotEmpty() || Call.cur != null || ListenCall.active || CamCall.active) {
                    Thread({ Call.post(g, "end", id, "", "busy") }, "scr-busy").start()
                    return
                }
                val aud = c.optString("aud").takeIf { it == "mic" } ?: ""
                val boost = c.optBoolean("smooth", false)
                AutoGrant.castSoon(g)   // fast-cast permissions missing: auto-setup them now for the next session
                cur = id; offer = c; app = g.applicationContext; audMode = aud; audErr = ""
                smooth = boost
                codec = "h264"
                AdbH264.reset()
                ProjH264.reset()
                if (boost && !Proj.isOn()) Proj.ensure(g.applicationContext)   // parent explicitly pressed Boost
                curQ = "auto"; curBuf = 0L; lastEnsureSmooth = 0L
                synchronized(frameLock) { lastSig = -1L; lastAt = 0L; lastErr = ""; lastQ = ""; lastFrameRef = null; lastRawPkt = ByteArray(0) }
                synchronized(pktLock) { pendingPkt = null; h264Queue.clear(); awaitingKey = true; pendingBusy = false }
                main.postDelayed(cap, MAX_MS)
                startCapLoop(g.applicationContext, id)
                if (aud.isEmpty()) main.post { startWeb(g.applicationContext) }
                else Thread({
                    if (id == cur) {
                        prepareAudio(g.applicationContext, aud)
                        main.post { startWeb(g.applicationContext) }
                    }
                }, "scr-prep").start()
            }
            "end" -> if (id == cur) stop(c.optString("why"), tell = false)
        }
    }

    private fun prepareAudio(ctx: Context, mode: String) {
        audErr = ""
        if (mode != "mic") { audMode = ""; ScrAudio.stop(); return }
        ScrAudio.start(ctx, "mic")
    }

    private fun mark(id: String) { done = (done.split(' ').takeLast(4) + id).joinToString(" ") }

    /** Ends the P2P screen session and stops viewing notice / audio / projection when idle. Safe to call twice. */
    fun stop(why: String, tell: Boolean = true) {
        val ctx = app ?: return
        val id = synchronized(this) { val i = cur; cur = ""; i }
        if (id.isEmpty()) return
        mark(id)
        audMode = ""; audErr = ""; smooth = false; codec = "jpeg"
        capThread?.interrupt(); capThread = null
        AdbH264.stop("scr:$id")
        ProjH264.stop("scr:$id")
        synchronized(pktLock) { pendingPkt = null; h264Queue.clear(); awaitingKey = true; pendingBusy = false }
        synchronized(frameLock) { lastFrameRef = null; lastRawPkt = ByteArray(0) }
        ScrAudio.stop()
        if (Build.VERSION.SDK_INT >= 30 && Proj.isOn()) Proj.stop(ctx)
        main.removeCallbacks(cap)
        main.post {
            val w = web; web = null
            if (w != null) {
                runCatching { w.evaluateJavascript("kgEnd('')", null) }
                main.postDelayed({ runCatching { w.destroy() } }, 500)
            }
        }
        if (tell) Thread({ Call.post(ctx, "end", id, "", why.ifEmpty { "hangup" }) }, "scr-end").start()
        Acc.stopViewing(ctx)
    }

    /** Captures one adaptive JPEG frame for the P2P DataChannel, skipping unchanged references without re-hashing CRC32. */
    private fun nextPacket(qMode: String, bufBytes: Long): ByteArray {
        val p = LiveLogic.scrProfile(qMode, bufBytes)
        val f = Acc.captureCapped(p.maxSide, p.quality, webp = false, p.maxBytes)
        val now = System.currentTimeMillis()
        synchronized(frameLock) {
            if (f != null) {
                if (f === lastFrameRef && qMode == lastQ) {
                    if (!LiveLogic.send(false, now - lastAt)) return ByteArray(0)
                    lastAt = now
                    return lastRawPkt
                }
                val crc = CRC32().apply { update(f.jpeg) }.value
                val qChanged = qMode != lastQ
                if (!LiveLogic.send(crc != lastSig || qChanged, now - lastAt)) {
                    lastFrameRef = f
                    return ByteArray(0)
                }
                val pkt = LiveLogic.wsFrame(f.w, f.h, "", f.jpeg)
                lastSig = crc; lastAt = now; lastErr = ""; lastQ = qMode
                lastFrameRef = f; lastRawPkt = pkt
                return pkt
            }
            val err = Acc.lastError
            if (err != "busy" && LiveLogic.send(err != lastErr, now - lastAt)) {
                lastErr = err; lastAt = now; lastSig = -1L; lastFrameRef = null; lastRawPkt = ByteArray(0)
                return LiveLogic.wsFrame(0, 0, err.take(60), null)
            }
            return ByteArray(0)
        }
    }

    private fun h264Active(): Boolean = AdbH264.active || ProjH264.active
    private fun h264Stop(tag: String) { AdbH264.stop(tag); ProjH264.stop(tag) }
    private fun h264Key(tag: String) { if (AdbH264.active) AdbH264.requestKeyFrame(tag) else ProjH264.requestKeyFrame(tag) }
    private fun h264Update(tag: String) { AdbH264.update(tag, curQ, curBuf); ProjH264.update(tag, curQ, curBuf, smooth) }

    private fun syncEncoder(ctx: Context, id: String): String {
        val tag = "scr:$id"
        val source = if (cur == id) Proj.h264Source(ctx, codec, AdbH264.can(ctx), smooth) else "jpeg"
        val wantAdb = source == "adb"
        val wantProj = source == "proj"
        if (wantProj && !Proj.isOn()) {
            if (smooth) Proj.ensure(ctx) else Proj.ensureAllowed(ctx)   // consent dialog only when parent explicitly pressed Boost
        }
        val onH264: (ByteArray, Boolean) -> Unit = { pkt, key ->
            if (cur == id && codec == "h264") {
                synchronized(pktLock) {
                    val cap = LiveLogic.h264QueueCap(ProjH264.active, AdbH264.active, smooth)   // ~266-400 ms avoids jitter keyframe storms
                    if (h264Queue.size >= cap) {
                        h264Queue.clear()
                        awaitingKey = true
                        h264Key(tag)
                    }
                    if (!awaitingKey || key) {
                        awaitingKey = false
                        h264Queue.addLast(pkt)
                        pendingPkt = null
                    }
                }
            }
        }
        when {
            wantAdb -> {
                if (ProjH264.active) ProjH264.stop(tag)
                if (!AdbH264.active) {
                    synchronized(pktLock) { pendingPkt = null; h264Queue.clear(); awaitingKey = true }
                    AdbH264.start(ctx, tag, curQ, onH264)
                } else AdbH264.update(tag, curQ, curBuf)
            }
            wantProj -> {
                if (AdbH264.active) AdbH264.stop(tag)
                if (!Proj.isOn()) {
                    if (ProjH264.active) ProjH264.stop(tag)
                } else if (!ProjH264.active) {
                    synchronized(pktLock) { pendingPkt = null; h264Queue.clear(); awaitingKey = true }
                    ProjH264.start(ctx, tag, curQ, smooth, onH264)
                } else ProjH264.update(tag, curQ, curBuf, smooth)
            }
            else -> {
                if (h264Active()) {
                    h264Stop(tag)
                    synchronized(pktLock) { h264Queue.clear(); awaitingKey = true }
                }
            }
        }
        return source
    }

    private fun startCapLoop(ctx: Context, id: String) {
        capThread?.interrupt()
        capThread = Thread({
            while (cur == id) {
                val t0 = System.currentTimeMillis()
                val source = syncEncoder(ctx, id)
                val waitingProj = source == "proj" && Proj.state == "asking"
                val busy: Boolean
                if (h264Active()) {
                    busy = false
                } else if (waitingProj) {
                    busy = false
                } else {
                    val pkt = nextPacket(curQ, curBuf)
                    if (pkt.isNotEmpty()) {
                        synchronized(pktLock) { pendingPkt = pkt; pendingBusy = false }
                        busy = false
                    } else {
                        busy = Acc.lastError == "busy"
                        if (busy) synchronized(pktLock) { if (pendingPkt == null) pendingBusy = true }
                    }
                }
                val gap = if (h264Active()) 80L else if (waitingProj) 30L else if (busy && !Proj.isOn()) 30L else Acc.frameGapMs()
                val wait = (gap - (System.currentTimeMillis() - t0)).coerceAtLeast(4L)
                try { Thread.sleep(wait) } catch (_: InterruptedException) { break }
            }
            h264Stop("scr:$id")
        }, "scr-cap").apply { isDaemon = true; start() }
    }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private fun startWeb(ctx: Context) {
        if (cur.isEmpty() || web != null) return
        runCatching {
            val w = WebView(ctx).apply {
                settings.javaScriptEnabled = true
                settings.mediaPlaybackRequiresUserGesture = false
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                addJavascriptInterface(Bridge(ctx), "KG")
                webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? {
                        val u = r.url
                        if (u.scheme != "https" || u.host != "appassets.androidplatform.net")
                            return WebResourceResponse("text/plain", "utf-8", 404, "no", emptyMap(), null)
                        return when (u.path) {
                            "/scr.html" -> runCatching { WebResourceResponse("text/html", "utf-8", ctx.assets.open("scr.html")) }.getOrNull()
                            "/frame" -> {
                                if (cur.isEmpty()) return WebResourceResponse("text/plain", "utf-8", 410, "gone", emptyMap(), null)
                                curQ = u.getQueryParameter("q") ?: "auto"
                                curBuf = u.getQueryParameter("buf")?.toLongOrNull() ?: 0L
                                h264Update("scr:$cur")
                                val (pkt, busy, more) = synchronized(pktLock) {
                                    val h = h264Queue.removeFirstOrNull()
                                    if (h != null) {
                                        Triple(h, false, h264Queue.isNotEmpty())
                                    } else {
                                        val p = pendingPkt ?: ByteArray(0)
                                        pendingPkt = null
                                        val b = pendingBusy
                                        pendingBusy = false
                                        Triple(p, b, false)
                                    }
                                }
                                val sm = if (!smooth) "off" else if (Proj.isOn()) "on" else Proj.state
                                val headers = HashMap<String, String>(4)
                                headers["Cache-Control"] = "no-store"
                                headers["X-KG-Smooth"] = sm
                                if (more) headers["X-KG-More"] = "1"
                                if (pkt.isEmpty() && busy) headers["X-KG-Busy"] = "1"
                                WebResourceResponse("application/octet-stream", null, 200, "OK", headers, ByteArrayInputStream(pkt))
                            }
                            "/audio" -> {
                                if (cur.isEmpty()) return WebResourceResponse("text/plain", "utf-8", 410, "gone", emptyMap(), null)
                                val pkt = if (audMode == "mic") ScrAudio.pollNow() else ByteArray(0)
                                val aErr = audErr.ifEmpty { ScrAudio.err }
                                val headers = HashMap<String, String>(2)
                                headers["Cache-Control"] = "no-store"
                                if (aErr.isNotEmpty()) headers["X-KG-AErr"] = aErr
                                WebResourceResponse("application/octet-stream", null, 200, "OK", headers, ByteArrayInputStream(pkt))
                            }
                            else -> WebResourceResponse("text/plain", "utf-8", 404, "no", emptyMap(), null)
                        }
                    }
                    override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest) = true
                }
            }
            web = w
            w.onResume(); w.resumeTimers()
            w.loadUrl(Call.ORIGIN + "/scr.html")
        }.onFailure { Log.w("KidGuard", "scr webview", it); stop("failed") }
    }

    private class Bridge(private val ctx: Context) {
        @JavascriptInterface fun offer(): String {
            val c = ScrCall.offer ?: return ""
            return JSONObject().put("id", c.optString("id")).put("sdp", c.optString("sdp"))
                .put("ice", c.optJSONArray("ice") ?: JSONArray())
                .put("aud", audMode).put("audErr", audErr).put("smooth", smooth).toString()
        }
        @JavascriptInterface fun signal(op: String, sdp: String, why: String): String {
            val i = cur; if (i.isEmpty()) return """{"error":"no session"}"""
            if (op != "answer" && op != "end") return """{"error":"bad op"}"""
            return Call.post(ctx, op, i, sdp, why)
        }
        @JavascriptInterface fun setAudio(mode: String): String {
            if (cur.isEmpty()) return """{"ok":false}"""
            return when (mode) {
                "off", "" -> {
                    audMode = ""; audErr = ""; ScrAudio.stop()
                    JSONObject().put("ok", true).put("mode", "off").toString()
                }
                "mic" -> {
                    if (audMode != "mic" || !ScrAudio.active) {
                        audMode = "mic"; prepareAudio(ctx, "mic")
                    }
                    val e = audErr.ifEmpty { ScrAudio.err }
                    JSONObject().put("ok", e.isEmpty()).put("mode", audMode).put("err", e).toString()
                }
                else -> JSONObject().put("ok", false).toString()
            }
        }
        @JavascriptInterface fun setSmooth(on: Boolean): String {
            val id = cur; if (id.isEmpty()) return """{"ok":false,"st":"off"}"""
            val was = smooth
            smooth = on
            if (on) {
                codec = "h264"
                ProjH264.reset()
                AdbH264.stop("scr:$id")
                AutoGrant.castSoon(ctx)
                val p = Proj.ensure(ctx)
                ProjH264.update("scr:$id", curQ, curBuf, true)
                return JSONObject().put("ok", true).put("st", if (p != null) "on" else Proj.state).toString()
            }
            ProjH264.update("scr:$id", curQ, curBuf, false)
            if (was && Build.VERSION.SDK_INT >= 30 && Proj.isOn() && !Proj.projectMediaAllowed(ctx) && !ScrAudio.active && !Relay.wantsProj()) {
                ProjH264.stop("scr:$id")
                Proj.stop(ctx)
            }
            return """{"ok":true,"st":"off"}"""
        }
        @JavascriptInterface fun setCodec(c: String) {
            val id = cur; if (id.isEmpty()) return
            val next = if (c == "h264" && (smooth || Proj.projectMediaAllowed(ctx) || Proj.isOn() || AdbH264.can(ctx) || !ProjH264.failed)) "h264" else "jpeg"
            if (next == codec) return
            codec = next
            synchronized(pktLock) { pendingPkt = null; h264Queue.clear(); awaitingKey = true }
            if (codec == "jpeg") h264Stop("scr:$id")
            else h264Key("scr:$id")
        }
        @JavascriptInterface fun reqKeyFrame() {
            val id = cur; if (id.isEmpty()) return
            synchronized(pktLock) { awaitingKey = true }
            h264Key("scr:$id")
        }
        @JavascriptInterface fun audioStatus(): String =
            JSONObject().put("mode", audMode).put("active", ScrAudio.active).put("err", audErr.ifEmpty { ScrAudio.err }).toString()
        @JavascriptInterface fun input(json: String) {
            if (cur.isEmpty()) return
            inputRun.execute { runCatching { Acc.input(JSONObject(json)) } }
        }
        @JavascriptInterface fun close(why: String) { stop(why, tell = false) }
    }
}
