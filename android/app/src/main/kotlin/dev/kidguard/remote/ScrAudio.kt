package dev.kidguard

import android.Manifest
import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.os.Build
import android.util.Log
import java.io.OutputStream
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Audio capture for screen sharing across P2P WebRTC (`ScrCall`), Relay WebSocket (`Relay`), and LAN HTTP (`/screen-audio`):
 * - `mode == "app"` (Android 10+ / API 29+): internal playback audio via [AudioPlaybackCaptureConfiguration] + [MediaProjection].
 * - `mode == "mic"`: device microphone via [AudioRecord] (`MediaRecorder.AudioSource.MIC`).
 * Encodes 20 ms 24 kHz mono PCM16 chunks as compact 4:1 IMA-ADPCM (`~12.2 KB/s`, skipping silence).
 */
object ScrAudio {
    const val RATE = 24_000
    private const val SAMPLES = 480   // 20 ms at 24 kHz -> 244 bytes ADPCM
    private const val QUEUE_CAP = 16

    @Volatile var active = false; private set
    @Volatile var mode = "app"; private set
    @Volatile var err = ""; private set
    @Volatile private var micFg = false

    private val queue = ArrayBlockingQueue<ByteArray>(QUEUE_CAP)
    @Volatile private var worker: Thread? = null

    fun start(ctx: Context, targetMode: String = "app") {
        val m = if (targetMode == "mic") "mic" else "app"
        stop()
        active = true
        mode = m
        err = ""
        val app = ctx.applicationContext
        worker = Thread({ loop(app, m) }, "scr-audio").apply { isDaemon = true; start() }
    }

    fun stop() {
        active = false
        err = ""
        worker?.interrupt()
        worker = null
        queue.clear()
        if (micFg) {
            micFg = false
            if (!Listen.active && !ListenCall.active) Guard.running?.micForeground(false)
        }
    }

    /** Blocks briefly for the next ADPCM packet, or returns empty array on silence / waiting. */
    fun poll(waitMs: Long = 150L): ByteArray =
        if (!active) ByteArray(0) else runCatching { queue.poll(waitMs, TimeUnit.MILLISECONDS) }.getOrNull() ?: ByteArray(0)

    /** Streams `[4B BE len][packet]` frames over LAN `/api/screen-audio` until client disconnects or stream stops. */
    fun pumpStream(ctx: Context, targetMode: String, out: OutputStream) {
        start(ctx, targetMode)
        try {
            while (active) {
                val pkt = poll(150L)
                if (pkt.isNotEmpty()) {
                    out.write(LiveLogic.audioStreamPacket(pkt))
                    out.flush()
                } else if (err in setOf("unsupported", "no mic permission", "mic blocked", "ringing", "busy", "denied", "audio failed")) {
                    break
                }
            }
        } catch (_: Exception) {
        } finally {
            stop()
        }
    }

    private fun loop(ctx: Context, m: String) {
        if (m == "app" && Build.VERSION.SDK_INT < 29) { err = "unsupported"; active = false; return }
        if (m == "mic" && Ring.active) { err = "ringing"; active = false; return }
        if (m == "mic" && MediaBusy.busy("scr")) { err = "busy"; active = false; return }
        if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED && !AutoGrant.micNow(ctx)) {
            err = "no mic permission"; active = false; return
        }
        if (m == "mic") {
            val g = Guard.running
            if (g != null && g.micForeground(true)) micFg = true
            else if (g != null) { err = "mic blocked"; active = false; return }
        }
        try {
            while (active) {
                if (m == "app") {
                    val mp = Proj.ensure(ctx)
                    if (mp == null) {
                        err = Proj.err.ifEmpty { "need consent" }
                        Thread.sleep(350)
                        continue
                    }
                    err = ""
                    captureLoop(appProjection = mp)
                } else {
                    err = ""
                    captureMic()
                }
                if (!active) break
                err = "audio stalled"
                Thread.sleep(400)
            }
        } catch (_: InterruptedException) {
        } catch (e: Throwable) {
            Log.w("KidGuard", "scrAudio", e)
            err = if (m == "mic") "mic failed" else "audio failed"
        } finally {
            active = false
            if (micFg) {
                micFg = false
                if (!Listen.active && !ListenCall.active) Guard.running?.micForeground(false)
            }
        }
    }

    @SuppressLint("MissingPermission")
    @TargetApi(29)
    private fun captureLoop(appProjection: MediaProjection) {
        val cfg = AudioPlaybackCaptureConfiguration.Builder(appProjection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val fmt = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()
        val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            .coerceAtLeast(SAMPLES * 4)
        val rec = AudioRecord.Builder()
            .setAudioFormat(fmt)
            .setBufferSizeInBytes(minBuf * 2)
            .setAudioPlaybackCaptureConfig(cfg)
            .build()
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); err = "audio failed"; return }
        pumpFromRecord(rec) { Proj.touch(); Proj.isOn() }
    }

    @SuppressLint("MissingPermission")
    private fun captureMic() {
        val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            .coerceAtLeast(SAMPLES * 4)
        val rec = AudioRecord(MediaRecorder.AudioSource.MIC, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 2)
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); err = "mic failed"; return }
        pumpFromRecord(rec) { !Ring.active }
    }

    private fun pumpFromRecord(rec: AudioRecord, keepGoing: () -> Boolean) {
        val pcm = ShortArray(SAMPLES)
        val adpcmState = IntArray(2)
        try {
            rec.startRecording()
            while (active && keepGoing()) {
                val n = rec.read(pcm, 0, SAMPLES)
                if (n <= 0) { if (n < 0) break; continue }
                if (LiveLogic.Adpcm.isSilent(pcm, n)) continue
                val pkt = LiveLogic.audioFrame(RATE, LiveLogic.Adpcm.encode(pcm, n, adpcmState))
                while (!queue.offer(pkt) && active) queue.poll()
            }
        } finally {
            runCatching { rec.stop() }
            runCatching { rec.release() }
        }
    }
}
