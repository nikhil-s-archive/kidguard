package dev.kidguard

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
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
 * WebView (ui/scr.html) to the parent's browser: adaptive HD/SD WebP frames go phone -> parent without waiting on
 * HTTP polls or relay hops, parent inputs return over the same channel, and optional audio streams alongside as either
 * a WebRTC Opus mic track (`aud = "mic"`) or Android 10+ internal playback ADPCM packets (`aud = "app"`).
 */
object ScrCall {
    private const val MAX_MS = 10 * 60_000L
    @Volatile private var cur = ""
    @Volatile private var offer: JSONObject? = null
    @Volatile private var done = ""
    @Volatile private var app: Context? = null
    @Volatile private var audMode = ""
    @Volatile private var audErr = ""
    @Volatile private var micFg = false
    private var web: WebView? = null
    private val main = Handler(Looper.getMainLooper())
    private val cap = Runnable { stop("timeout") }
    private val inputRun = Executors.newSingleThreadExecutor { Thread(it, "scr-in").apply { isDaemon = true } }
    private val frameLock = Object()
    private var lastSig = -1L
    private var lastAt = 0L
    private var lastErr = ""
    private var lastQ = ""

    val active get() = cur.isNotEmpty()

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
                val aud = c.optString("aud").takeIf { it == "mic" || it == "app" } ?: ""
                cur = id; offer = c; app = g.applicationContext; audMode = aud; audErr = ""
                synchronized(frameLock) { lastSig = -1L; lastAt = 0L; lastErr = ""; lastQ = "" }
                main.postDelayed(cap, MAX_MS)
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
        if (mode == "mic") {
            ScrAudio.stop()
            if (Ring.active) { audErr = "ringing"; audMode = ""; return }
            if (MediaBusy.busy("scr")) { audErr = "busy"; audMode = ""; return }
            if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED && !AutoGrant.micNow(ctx)) {
                audErr = "no mic permission"; audMode = ""; return
            }
            val g = Guard.running
            if (g != null && g.micForeground(true)) micFg = true
            else if (g != null) { audErr = "mic blocked"; audMode = "" }
        } else if (mode == "app") {
            if (Build.VERSION.SDK_INT < 29) { audErr = "unsupported"; audMode = ""; return }
            ScrAudio.start(ctx)
        }
    }

    private fun mark(id: String) { done = (done.split(' ').takeLast(4) + id).joinToString(" ") }

    /** Ends the P2P screen session and stops viewing notice / audio / projection when idle. Safe to call twice. */
    fun stop(why: String, tell: Boolean = true) {
        val ctx = app ?: return
        val id = synchronized(this) { val i = cur; cur = ""; i }
        if (id.isEmpty()) return
        mark(id)
        audMode = ""; audErr = ""
        ScrAudio.stop()
        if (micFg) {
            micFg = false
            if (!Listen.active && !ListenCall.active) Guard.running?.micForeground(false)
        }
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

    /** Captures one adaptive WebP frame for the P2P DataChannel, skipping unchanged frames until [LiveLogic.RESEND_MS]. */
    private fun nextPacket(qMode: String, bufBytes: Long): ByteArray {
        val p = LiveLogic.scrProfile(qMode, bufBytes)
        val f = Acc.captureCapped(p.maxSide, p.quality, webp = true, p.maxBytes)
        val now = System.currentTimeMillis()
        synchronized(frameLock) {
            if (f != null) {
                val crc = CRC32().apply { update(f.jpeg) }.value
                val qChanged = qMode != lastQ
                if (!LiveLogic.send(crc != lastSig || qChanged, now - lastAt)) return ByteArray(0)
                lastSig = crc; lastAt = now; lastErr = ""; lastQ = qMode
                return LiveLogic.wsFrame(f.w, f.h, "", f.jpeg)
            }
            val err = Acc.lastError
            if (err != "busy" && LiveLogic.send(err != lastErr, now - lastAt)) {
                lastErr = err; lastAt = now; lastSig = -1L
                return LiveLogic.wsFrame(0, 0, err.take(60), null)
            }
            return ByteArray(0)
        }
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
                                val q = u.getQueryParameter("q") ?: "auto"
                                val buf = u.getQueryParameter("buf")?.toLongOrNull() ?: 0L
                                val pkt = nextPacket(q, buf)
                                val headers = HashMap<String, String>(2)
                                headers["Cache-Control"] = "no-store"
                                if (pkt.isEmpty() && Acc.lastError == "busy") headers["X-KG-Busy"] = "1"
                                WebResourceResponse("application/octet-stream", null, 200, "OK", headers, ByteArrayInputStream(pkt))
                            }
                            "/audio" -> {
                                if (cur.isEmpty()) return WebResourceResponse("text/plain", "utf-8", 410, "gone", emptyMap(), null)
                                val pkt = if (audMode == "app") ScrAudio.poll(150L) else ByteArray(0)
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
                webChromeClient = object : WebChromeClient() {
                    override fun onPermissionRequest(r: PermissionRequest) {
                        val ok = r.origin.toString().trimEnd('/') == Call.ORIGIN && cur.isNotEmpty() && audMode == "mic" &&
                            r.resources.all { it == PermissionRequest.RESOURCE_AUDIO_CAPTURE }
                        if (ok) r.grant(r.resources) else r.deny()
                    }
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
                .put("aud", audMode).put("audErr", audErr).toString()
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
                "app" -> {
                    if (audMode != "app" || !ScrAudio.active) {
                        audMode = "app"; prepareAudio(ctx, "app")
                    }
                    JSONObject().put("ok", audErr.isEmpty()).put("mode", audMode).put("err", audErr).toString()
                }
                else -> JSONObject().put("ok", false).toString()
            }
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
