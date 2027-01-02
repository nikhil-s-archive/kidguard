package dev.kidguard

import android.app.Activity
import android.app.AppOpsManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.util.DisplayMetrics
import android.util.Log
import android.view.Surface
import android.view.WindowManager
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/**
 * Live screen through MediaProjection: JPEG stills into a small ImageReader, or hardware H.264 through
 * [ProjH264]. On Android 8-10 this is the only frame source (AccessibilityService.takeScreenshot is API 30+).
 * On Android 11+ live H.264 prefers it only when setup granted the PROJECT_MEDIA app-op
 * (`appops set dev.kidguard PROJECT_MEDIA allow`): then the system request can complete without the consent
 * dialog and Developer options can stay off while casting. Without that grant Screen Cast never auto-opens
 * the dialog; it falls back to self-adb screenrecord, then Accessibility JPEG. Once granted, the live
 * MediaProjection token and VirtualDisplay stay alive in memory across viewing sessions (surfaces are detached
 * on stop) so reconnects need no consent popup; only release, Guard/ProjService shutdown, or the system's
 * onStop callback ends it. See docs/protocol.md.
 */
object Proj {
    /** off | asking | on | denied */
    @Volatile var state = "off"; private set
    @Volatile var err = ""; private set
    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()
    private var app: Context? = null
    private var mp: MediaProjection? = null
    private var vd: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var vw = 0; private var vh = 0
    private var last: Acc.Frame? = null
    private var lastStart = 0L
    private var lastShot = 0L
    private var lastRawHash = 0L
    private var lastKey = ""
    private var reuseBmp: Bitmap? = null
    private var packBuf: ByteArray = ByteArray(0)
    @Volatile private var lastUse = 0L
    private var askedAt = 0L; private var deniedAt = 0L
    // consent result handed from ProjActivity to ProjService (a projection may only be made once the service is foreground on API 29)
    @Volatile private var grantCode = 0
    @Volatile private var grantData: Intent? = null

    fun isOn(): Boolean = mp != null
    fun projection(): MediaProjection? = mp
    fun touch() { lastUse = System.currentTimeMillis() }

    /** True when setup granted PROJECT_MEDIA, so a projection request may complete with no consent dialog. */
    fun projectMediaAllowed(ctx: Context): Boolean = runCatching {
        val ops = ctx.getSystemService(AppOpsManager::class.java)
        // String form (not OPSTR_PROJECT_MEDIA) so API 26-28 keep compiling/running; unknown ops just read as not allowed.
        ops.checkOpNoThrow("android:project_media", Process.myUid(), ctx.packageName) == AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    /** Capture source for this session; [forceProj] = parent explicitly tapped Boost (use Android MediaProjection directly). */
    fun h264Source(ctx: Context, codec: String, adbCan: Boolean, forceProj: Boolean = false): String = ProjLogic.h264Source(
        codec, projectMediaAllowed(ctx) || forceProj, isOn(), state, askedAt, deniedAt, System.currentTimeMillis(), ProjH264.failed, adbCan)

    /**
     * Starts a projection only when PROJECT_MEDIA was granted at setup (or one is already running).
     * Returns true when a projection is on now; false while it is starting, denied, or not granted.
     * Deliberately does not fall through to the consent dialog when the app-op is missing.
     */
    fun ensureAllowed(ctx: Context): Boolean {
        if (isOn()) { touch(); return true }
        if (!projectMediaAllowed(ctx)) return false
        ensure(ctx)
        return isOn()
    }

    /** Release: hand the fast-cast grants (PROJECT_MEDIA package + uid, overlay) back to the system default. */
    fun releaseGrant(ctx: Context) {
        if (!SelfAdb.hasKey(ctx)) return
        val p = ctx.packageName
        val cmds = buildList {
            if (projectMediaAllowed(ctx)) { add("appops set $p PROJECT_MEDIA default"); add("appops set --uid $p PROJECT_MEDIA default") }
            if (android.provider.Settings.canDrawOverlays(ctx)) add("appops set $p SYSTEM_ALERT_WINDOW default")
        }
        if (cmds.isEmpty()) return
        runCatching { SelfAdb.run(ctx.applicationContext, cmds.joinToString("; ")) }
            .onFailure { Log.w("KidGuard", "project media release", it) }
    }

    /** Attaches or detaches an external Surface (e.g. hardware H.264 MediaCodec input Surface) onto the shared VirtualDisplay. */
    internal fun attachSurface(ctx: Context, tw: Int, th: Int, surface: Surface?): Boolean {
        val p = mp ?: return false
        app = ctx.applicationContext
        lastUse = System.currentTimeMillis()
        synchronized(lock) {
            if (surface == null) {
                // Android 14+ allows one createVirtualDisplay per consent token: keep the display and only
                // detach its surface, so an encoder restart / quality change can reattach to the same token.
                runCatching { vd?.surface = null }
                vw = 0; vh = 0
                return true
            }
            val dpi = ctx.resources.displayMetrics.densityDpi
            val old = reader; reader = null
            runCatching { old?.close() }
            val v = vd
            runCatching {
                if (v == null) vd = p.createVirtualDisplay("kidguard", tw, th, dpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, null)
                else { v.resize(tw, th, dpi); v.surface = surface }
            }.onFailure { Log.w("KidGuard", "proj surface", it); return false }
            vw = tw; vh = th; last = null
            return true
        }
    }

    @Suppress("DEPRECATION")
    internal fun displaySize(ctx: Context): Pair<Int, Int> = realSize(ctx)

    /** Ensures a MediaProjection handle exists (prompting child via [ProjActivity] when needed). Null sets [err]. */
    fun ensure(ctx: Context): MediaProjection? {
        app = ctx.applicationContext
        lastUse = System.currentTimeMillis()
        mp?.let { return it }
        val now = System.currentTimeMillis()
        synchronized(lock) {
            if (mp == null && ProjLogic.next(state, now, askedAt, deniedAt) == "ask") {
                state = "asking"; askedAt = now
                runCatching {
                    ctx.startActivity(Intent(ctx, ProjActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS))
                }.onFailure {
                    Log.w("KidGuard", "proj ask", it)
                    state = "denied"; deniedAt = System.currentTimeMillis()
                }
            }
        }
        err = ProjLogic.waitError(state)
        return null
    }

    /** One frame of the screen (JPEG or WebP), longest side <= [maxSide]; null + [err]. Not on the main thread. */
    fun capture(ctx: Context, maxSide: Int, quality: Int, webp: Boolean = false, maxBytes: Int = 0): Acc.Frame? {
        app = ctx.applicationContext
        lastUse = System.currentTimeMillis()
        val p = mp
        if (p == null) {
            val now = System.currentTimeMillis()
            synchronized(lock) {
                if (mp == null && ProjLogic.next(state, now, askedAt, deniedAt) == "ask") {
                    state = "asking"; askedAt = now
                    runCatching {
                        ctx.startActivity(Intent(ctx, ProjActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS))
                    }.onFailure {
                        Log.w("KidGuard", "proj ask", it)
                        state = "denied"; deniedAt = System.currentTimeMillis()
                    }
                }
            }
            err = ProjLogic.waitError(state); return null
        }
        synchronized(lock) {
            if (ProjH264.active) { err = "busy"; return null }
            val (w, h) = realSize(ctx)
            val (tw, th) = ProjLogic.fit(w, h, maxSide)
            if (vd == null || reader == null || tw != vw || th != vh) runCatching { setup(ctx, p, tw, th) }.onFailure {
                Log.w("KidGuard", "proj setup", it); err = "capture failed"; return null
            }
            val tStart = System.currentTimeMillis()
            last?.let { if (tStart - lastStart < ProjLogic.GAP_MS) return it }
            lastStart = tStart
            // nothing new from the reader = the screen did not change: the last frame is still right
            val key = "$maxSide/$quality/$webp/$maxBytes"
            var tries = if (last == null) 25 else 1
            while (tries-- > 0) {
                val f = grab(w, h, maxSide, quality, webp, maxBytes, key)
                if (f != null) { last = f; err = ""; return f }
                if (tries > 0) Thread.sleep(10)
            }
            return last ?: run { err = "timeout"; null }
        }
    }

    private fun grab(w: Int, h: Int, maxSide: Int, quality: Int, webp: Boolean, maxBytes: Int, key: String): Acc.Frame? {
        val img = runCatching { reader?.acquireLatestImage() }.getOrNull() ?: return null
        try {
            val pl = img.planes[0]
            val now = System.currentTimeMillis()
            val rawHash = LiveLogic.FrameDiff.bufferHash(pl.buffer, pl.rowStride, pl.pixelStride, img.width, img.height)
            if (rawHash == lastRawHash && key == lastKey && last != null && now - lastShot < LiveLogic.RESEND_MS) {
                lastShot = now
                return last
            }
            val iw = img.width; val ih = img.height
            val rowBytes = iw * 4
            val bmp = reuseBmp?.takeIf { !it.isRecycled && it.width == iw && it.height == ih }
                ?: Bitmap.createBitmap(iw, ih, Bitmap.Config.ARGB_8888).also {
                    runCatching { reuseBmp?.recycle() }
                    reuseBmp = it
                }
            pl.buffer.rewind()
            if (pl.rowStride == rowBytes) {
                bmp.copyPixelsFromBuffer(pl.buffer)
            } else {
                val need = rowBytes * ih
                if (packBuf.size < need) packBuf = ByteArray(need)
                val buf = pl.buffer
                val lim = buf.limit()
                for (y in 0 until ih) {
                    val srcOff = y * pl.rowStride
                    val dstOff = y * rowBytes
                    val avail = (lim - srcOff).coerceIn(0, rowBytes)
                    if (avail > 0) { buf.position(srcOff); buf.get(packBuf, dstOff, avail) }
                }
                bmp.copyPixelsFromBuffer(ByteBuffer.wrap(packBuf, 0, need))
            }
            val out = Acc.encodeCapped(bmp, w, h, maxSide, quality, webp, maxBytes)
            lastRawHash = rawHash; lastKey = key; lastShot = now
            return out
        } catch (e: Throwable) { Log.w("KidGuard", "proj grab", e); return null } finally { img.close() }
    }

    private fun setup(ctx: Context, p: MediaProjection, tw: Int, th: Int) {
        val r = ImageReader.newInstance(tw, th, PixelFormat.RGBA_8888, 2)
        val dpi = ctx.resources.displayMetrics.densityDpi
        val old = reader
        val v = vd
        if (v == null) vd = p.createVirtualDisplay("kidguard", tw, th, dpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, null)
        else { v.resize(tw, th, dpi); v.surface = r.surface }
        reader = r; vw = tw; vh = th; last = null
        runCatching { old?.close() }
    }

    @Suppress("DEPRECATION")
    private fun realSize(ctx: Context): Pair<Int, Int> {
        val m = DisplayMetrics()
        (ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(m)
        return m.widthPixels to m.heightPixels
    }

    /** ProjActivity: the child answered the system dialog. */
    internal fun answered(ctx: Context, code: Int, data: Intent?) {
        if (code == Activity.RESULT_OK && data != null) {
            synchronized(lock) { grantCode = code; grantData = data }
            runCatching { ctx.startForegroundService(Intent(ctx, ProjService::class.java)) }.onFailure {
                Log.w("KidGuard", "proj service", it)
                synchronized(lock) { grantCode = 0; grantData = null; state = "denied"; deniedAt = System.currentTimeMillis() }
            }
        } else {
            synchronized(lock) { grantCode = 0; grantData = null; state = "denied"; deniedAt = System.currentTimeMillis() }
            runCatching { Store.of(ctx).log(R.string.log_proj_denied) }
        }
    }

    /** ProjService is foreground: make the projection. */
    internal fun begin(svc: Service) {
        val (code, data) = synchronized(lock) {
            val c = grantCode; val d = grantData
            grantCode = 0; grantData = null
            c to d
        }
        val p = data?.let { runCatching { svc.getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, it) }.onFailure { e -> Log.w("KidGuard", "proj get", e) }.getOrNull() }
        if (p == null) { synchronized(lock) { state = "denied"; deniedAt = System.currentTimeMillis() }; svc.stopSelf(); return }
        p.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { drop(svc.applicationContext, false) }
        }, main)
        synchronized(lock) { mp = p; state = "on"; err = "" }
        app = svc.applicationContext
        lastUse = System.currentTimeMillis()
    }

    /** Detaches the active surface / ImageReader when viewing stops, keeping the live MediaProjection token and VirtualDisplay alive. */
    fun detach() {
        if (ProjH264.active) return
        synchronized(lock) {
            val old = reader; reader = null
            runCatching { old?.close() }
            runCatching { vd?.surface = null }
            runCatching { reuseBmp?.recycle() }; reuseBmp = null; packBuf = ByteArray(0)
            vw = 0; vh = 0; last = null; lastStart = 0L; lastShot = 0L; lastRawHash = 0L; lastKey = ""
        }
    }

    /** Ends the projection (release, Guard/ProjService shutdown, system revoke). Safe to call any time, from any thread. */
    fun stop(ctx: Context) = drop(ctx.applicationContext, true)

    private fun drop(ctx: Context, stopProjection: Boolean) {
        ProjH264.stopAll()
        val p: MediaProjection?
        synchronized(lock) {
            grantCode = 0; grantData = null
            p = mp; mp = null
            runCatching { vd?.release() }; vd = null
            runCatching { reader?.close() }; reader = null
            runCatching { reuseBmp?.recycle() }; reuseBmp = null; packBuf = ByteArray(0)
            vw = 0; vh = 0; last = null; lastStart = 0L; lastShot = 0L; lastRawHash = 0L; lastKey = ""
            if (state == "on" || state == "asking") state = "off"
        }
        if (stopProjection) runCatching { p?.stop() }
        runCatching { ctx.stopService(Intent(ctx, ProjService::class.java)) }
    }
}

/**
 * Asks the system for a projection. With PROJECT_MEDIA granted at setup this can return at once with no UI;
 * otherwise the child sees the system dialog and has to press it (never auto-confirmed). Android 14+ is asked
 * for the whole default display explicitly, not the single-app picker.
 */
class ProjActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (b != null) return   // recreated (rotation): the dialog is already up
        val m = getSystemService(MediaProjectionManager::class.java)
        val intent = if (Build.VERSION.SDK_INT >= 34)
            m.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        else m.createScreenCaptureIntent()
        runCatching { startActivityForResult(intent, 1) }.onFailure { Proj.answered(this, RESULT_CANCELED, null); finish() }
    }

    @Deprecated("plain Activity API, fine here")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        Proj.answered(applicationContext, resultCode, data)
        finish()
    }
}

/** Foreground service holding the projection (type mediaProjection, required on API 29). Its notice is always shown. */
class ProjService : Service() {
    override fun getResources(): android.content.res.Resources = Lang.res(baseContext) ?: super.getResources()
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        val ch = "kg_watch_silent"
        val title = if (Flavor.HOME) getString(R.string.home_app) else "GameBoost"
        nm.createNotificationChannel(NotificationChannel(ch, title, NotificationManager.IMPORTANCE_MIN).apply { setShowBadge(false) })
        val n = Notification.Builder(this, ch).setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle(title).setOngoing(true).setOnlyAlertOnce(true).build()
        runCatching {
            if (Build.VERSION.SDK_INT >= 29) startForeground(NID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION) else startForeground(NID, n)
        }.onFailure { Log.w("KidGuard", "proj fg", it); stopSelf(); return START_NOT_STICKY }
        Proj.begin(this)
        return START_NOT_STICKY
    }

    override fun onDestroy() { Proj.stop(this); super.onDestroy() }

    private companion object { const val CH = "kg_proj"; const val NID = 7302 }
}
