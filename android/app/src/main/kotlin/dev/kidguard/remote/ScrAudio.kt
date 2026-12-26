package dev.kidguard

import android.Manifest
import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.os.Build
import android.util.Log
import java.io.OutputStream
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Shared ADPCM audio capture for screen cast and live camera (one-way listen is microphone only, not this):
 * - `mode == "app"` (Android 10+ / API 29+): internal playback audio via [AudioPlaybackCaptureConfiguration] + [MediaProjection]
 *   (media, games, alarms, notifications, VoIP usages). While on an active cellular/VoIP call where Android blocks
 *   playback capture or no projection is held, falls back to concurrent mic (`VOICE_RECOGNITION` -> `MIC`) without altering `AudioManager.mode`.
 * - `mode == "mic"`: device microphone via [AudioRecord] (`VOICE_RECOGNITION` while on a call, `MIC` otherwise) without
 *   touching `AudioManager.mode` so ongoing phone/VoIP calls remain uninterrupted.
 * - `mode == "both"`: captures device microphone and mixes in [AudioPlaybackCaptureConfiguration] internal playback audio
 *   concurrently on Android 10+ (mic continues uninterrupted if playback capture is unavailable or on a restricted call).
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

    fun start(ctx: Context, targetMode: String = "app", busyTag: String = "scr") {
        val m = when (targetMode) { "mic", "both" -> targetMode; else -> "app" }
        stop()
        active = true
        mode = m
        err = ""
        val app = ctx.applicationContext
        worker = Thread({ loop(app, m, busyTag) }, "scr-audio").apply { isDaemon = true; start() }
    }

    fun stop() {
        active = false
        err = ""
        worker?.interrupt()
        worker = null
        queue.clear()
        dropMicFg()
    }

    /** Returns the next queued ADPCM packet immediately without blocking, or an empty array. */
    fun pollNow(): ByteArray = if (!active) ByteArray(0) else queue.poll() ?: ByteArray(0)

    /** Blocks briefly for the next ADPCM packet, or returns empty array on silence / waiting. */
    fun poll(waitMs: Long = 150L): ByteArray =
        if (!active) ByteArray(0) else runCatching { queue.poll(waitMs, TimeUnit.MILLISECONDS) }.getOrNull() ?: ByteArray(0)

    /** Streams `[4B BE len][packet]` frames over chunked HTTP until client disconnects or stream stops. */
    fun pumpStream(ctx: Context, targetMode: String, out: OutputStream, busyTag: String = "scr") {
        start(ctx, targetMode, busyTag)
        try {
            while (active) {
                val pkt = poll(150L)
                if (pkt.isNotEmpty()) {
                    out.write(LiveLogic.audioStreamPacket(pkt))
                    out.flush()
                } else if (err in setOf("unsupported", "no mic permission", "mic blocked", "ringing", "busy", "denied", "audio failed", "mic failed")) {
                    break
                }
            }
        } catch (_: Exception) {
        } finally {
            stop()
        }
    }

    private fun onCall(ctx: Context): Boolean {
        val m = runCatching { ctx.getSystemService(AudioManager::class.java)?.mode }.getOrNull() ?: return false
        return m == AudioManager.MODE_IN_CALL || m == AudioManager.MODE_IN_COMMUNICATION || m == AudioManager.MODE_RINGTONE
    }

    private fun ensureMicFg(): Boolean {
        if (micFg) return true
        val g = Guard.running ?: return true
        return if (g.micForeground(true)) { micFg = true; true } else false
    }

    private fun dropMicFg() {
        if (!micFg) return
        micFg = false
        if (!Listen.active && !ListenCall.active) Guard.running?.micForeground(false)
    }

    @TargetApi(29)
    private fun playbackCfg(appProjection: MediaProjection) = AudioPlaybackCaptureConfiguration.Builder(appProjection)
        .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
        .addMatchingUsage(AudioAttributes.USAGE_GAME)
        .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
        .addMatchingUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
        .addMatchingUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING)
        .addMatchingUsage(AudioAttributes.USAGE_ALARM)
        .addMatchingUsage(AudioAttributes.USAGE_NOTIFICATION)
        .addMatchingUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .build()

    @SuppressLint("MissingPermission")
    @TargetApi(29)
    private fun openPlaybackRecord(appProjection: MediaProjection): AudioRecord? {
        val fmt = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()
        val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            .coerceAtLeast(SAMPLES * 4)
        val rec = runCatching {
            AudioRecord.Builder()
                .setAudioFormat(fmt)
                .setBufferSizeInBytes(minBuf * 2)
                .setAudioPlaybackCaptureConfig(playbackCfg(appProjection))
                .build()
        }.getOrNull() ?: return null
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); return null }
        return rec
    }

    private fun loop(ctx: Context, m: String, busyTag: String) {
        if (m == "app" && Build.VERSION.SDK_INT < 29 && !onCall(ctx)) { err = "unsupported"; active = false; return }
        if ((m == "mic" || m == "both") && Ring.active) { err = "ringing"; active = false; return }
        if ((m == "mic" || m == "both") && MediaBusy.busy(busyTag)) { err = "busy"; active = false; return }
        if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED && !AutoGrant.micNow(ctx)) {
            err = "no mic permission"; active = false; return
        }
        if ((m == "mic" || m == "both") && !ensureMicFg()) { err = "mic blocked"; active = false; return }
        try {
            while (active) {
                when (m) {
                    "app" -> {
                        val calling = onCall(ctx)
                        if (!calling && Build.VERSION.SDK_INT < 29) { err = "unsupported"; active = false; return }
                        if (!calling && Build.VERSION.SDK_INT >= 29) {
                            dropMicFg()
                            val mp = Proj.ensure(ctx)
                            if (mp == null) {
                                err = Proj.err.ifEmpty { "need consent" }
                                Thread.sleep(350)
                                continue
                            }
                            err = ""
                            captureLoop(ctx, mp)
                        } else {
                            var capturedPlayback = false
                            if (calling && Build.VERSION.SDK_INT >= 29 && Proj.isOn()) {
                                val mp = Proj.projection()
                                if (mp != null) {
                                    err = ""
                                    capturedPlayback = captureLoop(ctx, mp) == ReadEnd.STOPPED
                                }
                            }
                            if (active && !capturedPlayback) {
                                if (Ring.active) { err = "ringing"; Thread.sleep(350); continue }
                                if (MediaBusy.busy(busyTag)) { err = "busy"; Thread.sleep(350); continue }
                                if (!ensureMicFg()) { err = "mic blocked"; Thread.sleep(350); continue }
                                err = ""
                                captureMic(onCallNow = true) { onCall(ctx) && !Ring.active && !MediaBusy.busy(busyTag) }
                                if (active && !onCall(ctx)) {
                                    dropMicFg()
                                    continue
                                }
                            }
                        }
                    }
                    "both" -> {
                        if (Ring.active) { err = "ringing"; Thread.sleep(350); continue }
                        if (MediaBusy.busy(busyTag)) { err = "busy"; Thread.sleep(350); continue }
                        if (!ensureMicFg()) { err = "mic blocked"; active = false; return }
                        err = ""
                        captureBoth(ctx, busyTag)
                    }
                    else -> {
                        if (Ring.active) { err = "ringing"; Thread.sleep(350); continue }
                        if (MediaBusy.busy(busyTag)) { err = "busy"; Thread.sleep(350); continue }
                        if (!ensureMicFg()) { err = "mic blocked"; active = false; return }
                        err = ""
                        captureMic(onCallNow = onCall(ctx)) { !Ring.active && !MediaBusy.busy(busyTag) }
                    }
                }
                if (!active) break
                if (err.isEmpty()) err = "audio stalled"
                Thread.sleep(300)
            }
        } catch (_: InterruptedException) {
        } catch (e: Throwable) {
            Log.w("KidGuard", "scrAudio", e)
            err = if (m == "mic") "mic failed" else "audio failed"
        } finally {
            active = false
            dropMicFg()
        }
    }

    private enum class ReadEnd { STOPPED, CALL_SILENT, ERROR }

    @TargetApi(29)
    private fun captureLoop(ctx: Context, appProjection: MediaProjection): ReadEnd {
        val rec = openPlaybackRecord(appProjection) ?: run { err = "audio failed"; return ReadEnd.ERROR }
        return pumpFromRecord(rec, callSilenceLimit = { if (onCall(ctx)) 45 else 0 }) { Proj.touch(); Proj.isOn() }
    }

    /** Mixes concurrent internal playback PCM into mic capture when API >= 29 and [MediaProjection] is available. */
    private fun captureBoth(ctx: Context, busyTag: String) {
        val mixQueue = ArrayBlockingQueue<ShortArray>(8)
        val mixOn = AtomicBoolean(false)
        var mixThread: Thread? = null
        var lastEnsure = 0L

        fun ensurePlaybackMix() {
            if (Build.VERSION.SDK_INT < 29 || mixOn.get() || !active) return
            val calling = onCall(ctx)
            val mp = if (Proj.isOn()) Proj.projection() else if (!calling && Proj.state != "denied") {
                val now = System.currentTimeMillis()
                if (now - lastEnsure > 2_000L) { lastEnsure = now; Proj.ensure(ctx) } else null
            } else null
            if (mp == null) return
            val appRec = openPlaybackRecord(mp) ?: return
            mixOn.set(true)
            mixThread = Thread({
                val pcm = ShortArray(SAMPLES)
                var silentCall = 0
                var zeroReads = 0
                try {
                    appRec.startRecording()
                    while (active && mixOn.get() && Proj.isOn() && !Ring.active) {
                        val n = appRec.read(pcm, 0, SAMPLES)
                        if (n < 0) break
                        if (n == 0) { if (++zeroReads >= 25) break; continue }
                        zeroReads = 0
                        Proj.touch()
                        if (LiveLogic.Adpcm.isSilent(pcm, n)) {
                            if (onCall(ctx) && ++silentCall >= 45) break
                            continue
                        }
                        silentCall = 0
                        val copy = pcm.copyOf(n)
                        while (!mixQueue.offer(copy) && active && mixOn.get()) mixQueue.poll()
                    }
                } catch (_: Throwable) {
                } finally {
                    mixOn.set(false)
                    mixQueue.clear()
                    runCatching { appRec.stop() }
                    runCatching { appRec.release() }
                }
            }, "scr-audio-mix").apply { isDaemon = true; start() }
        }

        try {
            ensurePlaybackMix()
            captureMic(onCallNow = onCall(ctx), mixQueue = mixQueue, tick = { ensurePlaybackMix() }) {
                !Ring.active && !MediaBusy.busy(busyTag)
            }
        } finally {
            mixOn.set(false)
            mixThread?.interrupt()
            mixQueue.clear()
        }
    }

    @SuppressLint("MissingPermission")
    private fun captureMic(
        onCallNow: Boolean,
        mixQueue: ArrayBlockingQueue<ShortArray>? = null,
        tick: (() -> Unit)? = null,
        keepGoing: () -> Boolean,
    ) {
        val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            .coerceAtLeast(SAMPLES * 4)
        val sources = if (onCallNow) {
            intArrayOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC, MediaRecorder.AudioSource.CAMCORDER)
        } else {
            intArrayOf(MediaRecorder.AudioSource.MIC, MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.CAMCORDER)
        }
        for (src in sources) {
            if (!active || !keepGoing()) return
            val rec = runCatching {
                AudioRecord(src, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 2)
            }.getOrNull() ?: continue
            if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); continue }
            val end = pumpFromRecord(rec, callSilenceLimit = { 0 }, mixQueue = mixQueue, tick = tick, keepGoing = keepGoing)
            if (end != ReadEnd.ERROR || !active || !keepGoing()) return
        }
        err = "mic failed"
    }

    private fun pumpFromRecord(
        rec: AudioRecord,
        callSilenceLimit: () -> Int,
        mixQueue: ArrayBlockingQueue<ShortArray>? = null,
        tick: (() -> Unit)? = null,
        keepGoing: () -> Boolean,
    ): ReadEnd {
        val pcm = ShortArray(SAMPLES)
        val mixed = ShortArray(SAMPLES)
        val adpcmState = IntArray(2)
        var silentCallFrames = 0
        var zeroReads = 0
        var ticks = 0
        try {
            rec.startRecording()
            while (active && keepGoing()) {
                val n = rec.read(pcm, 0, SAMPLES)
                if (n < 0) return ReadEnd.ERROR
                if (n == 0) {
                    if (++zeroReads >= 25) return ReadEnd.ERROR
                    continue
                }
                zeroReads = 0
                if (tick != null && (++ticks and 31) == 0) tick()
                val appChunk = mixQueue?.poll()
                val srcPcm: ShortArray
                val srcLen: Int
                if (appChunk != null) {
                    srcPcm = mixed
                    srcLen = LiveLogic.Adpcm.mixPcm(pcm, n, appChunk, appChunk.size, mixed)
                } else {
                    srcPcm = pcm
                    srcLen = n
                }
                if (LiveLogic.Adpcm.isSilent(srcPcm, srcLen)) {
                    val lim = callSilenceLimit()
                    if (lim > 0 && ++silentCallFrames >= lim) return ReadEnd.CALL_SILENT
                    continue
                }
                silentCallFrames = 0
                if (err.isNotEmpty()) err = ""
                val pkt = LiveLogic.audioFrame(RATE, LiveLogic.Adpcm.encode(srcPcm, srcLen, adpcmState))
                while (!queue.offer(pkt) && active) queue.poll()
            }
            return ReadEnd.STOPPED
        } catch (_: Throwable) {
            return ReadEnd.ERROR
        } finally {
            runCatching { rec.stop() }
            runCatching { rec.release() }
        }
    }
}
