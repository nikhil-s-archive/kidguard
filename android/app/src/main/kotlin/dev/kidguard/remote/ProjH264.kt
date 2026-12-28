package dev.kidguard

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Surface

/**
 * Hardware H.264 (AVC Baseline) Surface encoder attached to [Proj]'s VirtualDisplay.
 * Eliminates ImageReader readback, Bitmap allocations, and software compression when MediaProjection is active.
 * Falls back cleanly to JPEG (`failed = true`) if the device's AVC encoder refuses Surface configuration.
 */
object ProjH264 {
    private const val MIME = MediaFormat.MIMETYPE_VIDEO_AVC
    private const val I_FRAME_SEC = 2
    private const val FAIL_COOLDOWN_MS = 60_000L

    @Volatile var active = false; private set
    @Volatile private var failedUntil = 0L
    val failed: Boolean get() = System.currentTimeMillis() < failedUntil
    fun reset() { failedUntil = 0L }
    @Volatile private var ownerTag = ""
    @Volatile private var qMode = "auto"
    @Volatile private var boostMode = false
    @Volatile private var bufBytes = 0L
    @Volatile private var keyReq = false

    private var worker: Thread? = null
    private var codecRef: MediaCodec? = null

    fun start(ctx: Context, tag: String, mode: String, boost: Boolean = false, onFrame: (pkt: ByteArray, key: Boolean) -> Unit): Boolean {
        if (!Proj.isOn() || failed) return false
        synchronized(this) {
            if (active && ownerTag == tag) { qMode = mode; boostMode = boost; return true }
            stopLocked()
            ownerTag = tag
            qMode = mode
            boostMode = boost
            bufBytes = 0L
            keyReq = true
            active = true
            val app = ctx.applicationContext
            worker = Thread({ runLoop(app, tag, onFrame) }, "proj-h264").apply { isDaemon = true; start() }
        }
        return true
    }

    fun update(tag: String, mode: String, buf: Long, boost: Boolean = boostMode) {
        if (!active || ownerTag != tag) return
        qMode = mode
        bufBytes = buf
        boostMode = boost
    }

    fun requestKeyFrame(tag: String = ownerTag) {
        if (active && ownerTag == tag) {
            keyReq = true
            runCatching {
                codecRef?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
            }
        }
    }

    fun stop(tag: String) {
        synchronized(this) { if (ownerTag == tag) stopLocked() }
    }

    fun stopAll() {
        synchronized(this) { stopLocked() }
    }

    private fun stopLocked() {
        active = false
        ownerTag = ""
        val t = worker; worker = null
        t?.interrupt()
        val c = codecRef; codecRef = null
        if (c != null) runCatching { c.signalEndOfInputStream() }
    }

    private fun runLoop(ctx: Context, tag: String, onFrame: (pkt: ByteArray, key: Boolean) -> Unit) {
        var codec: MediaCodec? = null
        var surf: Surface? = null
        var curSide = 0; var curRw = 0; var curRh = 0; var curBps = 0; var curFps = 0
        var csd: ByteArray? = null
        val info = MediaCodec.BufferInfo()
        var lastCheck = 0L

        fun releaseCodec() {
            if (codecRef === codec) codecRef = null
            runCatching { Proj.attachSurface(ctx, 0, 0, null) }
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { surf?.release() }
            codec = null; surf = null; csd = null
        }

        fun openCodec(rw: Int, rh: Int, p: LiveLogic.H264Profile): Boolean {
            releaseCodec()
            val (rawW, rawH) = ProjLogic.fit16(rw, rh, p.maxSide)
            val c = runCatching { MediaCodec.createEncoderByType(MIME) }.onFailure {
                Log.w("KidGuard", "h264 create", it)
            }.getOrNull() ?: return false
            val caps = runCatching { c.codecInfo.getCapabilitiesForType(MIME).videoCapabilities }.getOrNull()
            val vw = if (caps != null) clampAlign(rawW, caps.supportedWidths.lower, caps.supportedWidths.upper, caps.widthAlignment) else rawW
            val vh = if (caps != null) clampAlign(rawH, caps.supportedHeights.lower, caps.supportedHeights.upper, caps.heightAlignment) else rawH
            val tryFormats = listOf(true, false)
            var configured = false
            for (strictProfile in tryFormats) {
                val fmt = MediaFormat.createVideoFormat(MIME, vw, vh).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                    setInteger(MediaFormat.KEY_BIT_RATE, p.bitrate)
                    setInteger(MediaFormat.KEY_FRAME_RATE, p.fps)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, I_FRAME_SEC)
                    setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 500_000L)
                    if (strictProfile) {
                        setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
                        setInteger(MediaFormat.KEY_LEVEL, MediaCodecInfo.CodecProfileLevel.AVCLevel4)
                        setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
                        setInteger(MediaFormat.KEY_OPERATING_RATE, p.fps)
                        if (Build.VERSION.SDK_INT >= 29) setFloat("max-fps-to-encoder", p.fps.toFloat())
                    }
                }
                val ok = runCatching { c.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE) }.isSuccess
                if (ok) { configured = true; break }
            }
            if (!configured) { runCatching { c.release() }; return false }
            val s = runCatching { c.createInputSurface() }.getOrNull()
            if (s == null) { runCatching { c.release() }; return false }
            if (runCatching { c.start() }.isFailure) { runCatching { s.release(); c.release() }; return false }
            if (!Proj.attachSurface(ctx, vw, vh, s)) {
                runCatching { c.stop(); c.release(); s.release() }
                return false
            }
            codec = c; codecRef = c; surf = s
            curSide = p.maxSide; curRw = rw; curRh = rh; curBps = p.bitrate; curFps = p.fps
            keyReq = true
            return true
        }

        try {
            while (active && ownerTag == tag && Proj.isOn()) {
                val now = System.currentTimeMillis()
                val p = LiveLogic.h264Profile(qMode, bufBytes, boostMode)
                if (codec == null || now - lastCheck >= 400L) {
                    lastCheck = now
                    val (rw, rh) = Proj.displaySize(ctx)
                    val sameOrient = (rw >= rh) == (curRw >= curRh)
                    if (codec == null || p.maxSide != curSide || p.fps != curFps || !sameOrient) {
                        if (!openCodec(rw, rh, p)) {
                            failedUntil = System.currentTimeMillis() + FAIL_COOLDOWN_MS
                            Log.w("KidGuard", "h264 unavailable, falling back to jpeg")
                            break
                        }
                    } else if (kotlin.math.abs(p.bitrate - curBps) * 100 >= curBps * 18) {
                        curBps = p.bitrate
                        runCatching {
                            codec?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, curBps) })
                        }
                    }
                }
                val c = codec ?: break
                if (keyReq) {
                    keyReq = false
                    runCatching { c.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }
                }
                val idx = try { c.dequeueOutputBuffer(info, 8_000L) } catch (_: Throwable) { break }
                if (idx >= 0) {
                    try {
                        val ob = c.getOutputBuffer(idx)
                        if (ob != null && info.size > 0) {
                            ob.position(info.offset)
                            ob.limit(info.offset + info.size)
                            val raw = ByteArray(info.size)
                            ob.get(raw)
                            if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                                csd = raw
                            } else {
                                val key = (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                                val nal = LiveLogic.prependH264Csd(csd, raw, key)
                                val pkt = LiveLogic.wsH264Frame(curRw, curRh, key, nal)
                                Proj.touch()
                                onFrame(pkt, key)
                            }
                        }
                    } finally {
                        runCatching { c.releaseOutputBuffer(idx, false) }
                    }
                }
            }
        } catch (_: InterruptedException) {
        } catch (e: Throwable) {
            Log.w("KidGuard", "h264 loop", e)
            failedUntil = System.currentTimeMillis() + FAIL_COOLDOWN_MS
        } finally {
            releaseCodec()
            synchronized(this) { if (ownerTag == tag) { active = false; ownerTag = "" } }
        }
    }

    private fun clampAlign(v: Int, lo: Int, hi: Int, align: Int): Int {
        val a = align.coerceAtLeast(16)
        val clamped = v.coerceIn(lo.coerceAtLeast(16), hi.coerceAtLeast(lo.coerceAtLeast(16)))
        val rounded = (clamped / a) * a
        return rounded.coerceAtLeast(lo.coerceAtLeast(16))
    }
}
