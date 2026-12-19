package dev.kidguard

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.util.Log

/**
 * Zero-popup hardware H.264 screen streamer backed by `SelfAdb` (`screenrecord --output-format=h264 -`).
 * Runs at 15–30 FPS on Android 11+ whenever self-adb is connected, with no MediaProjection consent dialog
 * and no casting notification. Falls back cleanly to [ProjH264] / JPEG if unavailable or after repeated failures.
 */
object AdbH264 {
    private const val FAIL_COOLDOWN_MS = 60_000L

    @Volatile var active = false; private set
    @Volatile private var failedUntil = 0L
    @Volatile private var ownerTag = ""
    @Volatile private var qMode = "auto"
    @Volatile private var bufBytes = 0L
    @Volatile private var restartReq = false
    @Volatile private var curStream: SelfAdb.RawStream? = null

    private var worker: Thread? = null

    val failed: Boolean get() = System.currentTimeMillis() < failedUntil

    fun reset() { failedUntil = 0L }

    fun can(ctx: Context): Boolean =
        !Flavor.HOME && Build.VERSION.SDK_INT >= 30 && !failed && SelfAdb.canStream(ctx)

    fun start(ctx: Context, tag: String, mode: String, onFrame: (pkt: ByteArray, key: Boolean) -> Unit): Boolean {
        if (!can(ctx)) return false
        synchronized(this) {
            if (active && ownerTag == tag) { qMode = mode; return true }
            stopLocked()
            ownerTag = tag
            qMode = mode
            bufBytes = 0L
            restartReq = false
            active = true
            val app = ctx.applicationContext
            worker = Thread({ runLoop(app, tag, onFrame) }, "adb-h264").apply { isDaemon = true; start() }
        }
        return true
    }

    fun update(tag: String, mode: String, buf: Long) {
        if (!active || ownerTag != tag) return
        qMode = mode
        bufBytes = buf
    }

    fun requestKeyFrame(tag: String = ownerTag) {
        if (!active || ownerTag != tag) return
        restartReq = true
        curStream?.close()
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
        val s = curStream; curStream = null
        s?.close()
        val t = worker; worker = null
        t?.interrupt()
    }

    private fun runLoop(ctx: Context, tag: String, onFrame: (pkt: ByteArray, key: Boolean) -> Unit) {
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        val buf = ByteArray(16 * 1024)
        val parser = LiveLogic.AnnexBParser()
        var fastFails = 0
        var lastCheck = 0L

        try {
            while (active && ownerTag == tag) {
                if (!pm.isInteractive) {
                    try { Thread.sleep(250) } catch (_: InterruptedException) { break }
                    continue
                }
                val p = LiveLogic.h264Profile(qMode, bufBytes)
                val (rw, rh) = Proj.displaySize(ctx)
                val (vw, vh) = ProjLogic.fit16(rw, rh, p.maxSide)
                val cmd = LiveLogic.screenrecordCmd(vw, vh, p.bitrate, 170)
                val st = SelfAdb.openStream(ctx, cmd)
                if (st == null) {
                    if (++fastFails >= 2) { failedUntil = System.currentTimeMillis() + FAIL_COOLDOWN_MS; break }
                    try { Thread.sleep(250) } catch (_: InterruptedException) { break }
                    continue
                }
                curStream = st
                restartReq = false
                parser.reset()
                val startSide = p.maxSide
                val startLand = rw >= rh
                val startedAt = System.currentTimeMillis()
                var emitted = 0
                try {
                    val ins = st.input
                    while (active && ownerTag == tag && !restartReq) {
                        val n = ins.read(buf)
                        if (n < 0) break
                        if (n > 0) {
                            parser.feed(buf, n) { nal, key ->
                                if (!active || ownerTag != tag) return@feed
                                emitted++
                                onFrame(LiveLogic.wsH264Frame(rw, rh, key, nal), key)
                            }
                        }
                        val now = System.currentTimeMillis()
                        if (now - lastCheck >= 400L) {
                            lastCheck = now
                            if (!pm.isInteractive) break
                            val np = LiveLogic.h264Profile(qMode, bufBytes)
                            val (nrw, nrh) = Proj.displaySize(ctx)
                            if (np.maxSide != startSide || (nrw >= nrh) != startLand) break
                        }
                    }
                } catch (_: java.io.IOException) {
                    // closed by stop(), restartReq, or screenrecord time-limit EOF
                } finally {
                    if (curStream === st) curStream = null
                    st.close()
                }
                if (!active || ownerTag != tag) break
                val dur = System.currentTimeMillis() - startedAt
                if (emitted > 0 || restartReq) {
                    fastFails = 0
                } else if (dur < 1_500L) {
                    if (++fastFails >= 2) {
                        Log.w("KidGuard", "adb h264 failed twice, cooling down")
                        failedUntil = System.currentTimeMillis() + FAIL_COOLDOWN_MS
                        break
                    }
                    try { Thread.sleep(150) } catch (_: InterruptedException) { break }
                }
            }
        } catch (_: InterruptedException) {
        } catch (e: Throwable) {
            Log.w("KidGuard", "adb h264 loop", e)
            failedUntil = System.currentTimeMillis() + FAIL_COOLDOWN_MS
        } finally {
            val s = curStream; curStream = null
            s?.close()
            synchronized(this) { if (ownerTag == tag) { active = false; ownerTag = "" } }
        }
    }
}
