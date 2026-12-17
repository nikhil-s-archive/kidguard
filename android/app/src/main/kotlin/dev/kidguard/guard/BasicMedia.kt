package dev.kidguard

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.session.MediaSessionManager
import android.os.Handler
import android.os.Looper
import java.util.concurrent.ConcurrentHashMap

/**
 * Basic mode: a bounce only sends the child HOME, leaving background audio / PiP running.
 * Stops playback four ways cleanly: MediaSession controls, transient AudioFocus grab,
 * background process kill, and `am force-stop` over SelfAdb when available.
 */
object BasicMedia {
    private val main = Handler(Looper.getMainLooper())
    private val lastStop = ConcurrentHashMap<String, Long>()

    fun pauseOf(ctx: Context, pkg: String) {
        if (NotifDots.granted(ctx)) runCatching {
            val msm = ctx.getSystemService(MediaSessionManager::class.java) ?: return@runCatching
            for (c in msm.getActiveSessions(ComponentName(ctx, NotifDots::class.java))) {
                if (!BasicLogic.shouldPause(c.packageName, c.playbackState?.state ?: 0, pkg)) continue
                runCatching { c.transportControls.pause() }.onFailure { runCatching { c.transportControls.stop() } }
            }
        }
        // Silences browser / HTML5 / game / PiP audio lacking a MediaSession
        runCatching {
            val am = ctx.getSystemService(AudioManager::class.java) ?: return@runCatching
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .build()
            if (am.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
                main.postDelayed({ runCatching { am.abandonAudioFocusRequest(req) } }, 150)
        }
        if (Debloat.validPkg(pkg)) {
            runCatching { ctx.getSystemService(ActivityManager::class.java)?.killBackgroundProcesses(pkg) }
            val now = System.currentTimeMillis()
            val prev = lastStop[pkg] ?: 0L
            if (now - prev > 3_000L && !Policy.isOwner(ctx) && SelfAdb.ready(ctx)) {
                lastStop[pkg] = now
                val app = ctx.applicationContext
                Thread({ runCatching { SelfAdb.run(app, "am force-stop $pkg") } }, "basic-stop").start()
            }
        }
    }
}
