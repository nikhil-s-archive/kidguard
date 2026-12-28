package dev.kidguard

/** Pure parts of wake / MediaProjection screen view / listen checks. Android-free, unit-tested (LiveLogicTest). */
object WakeLogic {
    /** Ask the system to drop the keyguard only when it is up and has no PIN / pattern / password (else the bouncer would show). */
    fun dismiss(locked: Boolean, secure: Boolean): Boolean = locked && !secure
}

object ProjLogic {
    /** Below this API level frames come from MediaProjection (Acc.takeScreenshot is API 30+). */
    const val ACC_SHOT_API = 30
    /** Target frame rate for live screen casting across H.264 and fallback paths. */
    const val CAST_FPS = 30
    /** Target frame rate when Boost mode (direct Android MediaProjection H.264) is active. */
    const val BOOST_FPS = 60
    /** Min ms between two real frames from the projection (~60 fps). */
    const val GAP_MS = 16L
    /** Projection stops this long after the last capture (the parent stopped viewing). */
    const val IDLE_MS = 20_000L
    /** After "Cancel" (or a dialog that never answered) wait this long before asking again. */
    const val RETRY_MS = 60_000L

    fun useProjection(sdk: Int) = sdk < ACC_SHOT_API

    /** Size of the virtual display: the screen scaled so its longest side is <= [maxSide], even numbers, never upscaled. */
    fun fit(w: Int, h: Int, maxSide: Int): Pair<Int, Int> {
        if (w <= 0 || h <= 0) return 2 to 2
        val k = minOf(1.0, maxSide.toDouble() / maxOf(w, h))
        fun even(x: Double) = (x.toInt() and 1.inv()).coerceAtLeast(2)
        return even(w * k) to even(h * k)
    }

    /** Aligns virtual display dimensions to multiples of 16 for hardware H.264 encoders. */
    fun fit16(w: Int, h: Int, maxSide: Int): Pair<Int, Int> {
        if (w <= 0 || h <= 0) return 16 to 16
        val k = minOf(1.0, maxSide.toDouble() / maxOf(w, h))
        fun align16(x: Double) = ((x.toInt() + 8) and 15.inv()).coerceAtLeast(16)
        return align16(w * k) to align16(h * k)
    }

    /** Width in px of a row as the ImageReader lays it out (rows can be padded past the image width). */
    fun rowPx(rowStride: Int, pixelStride: Int, width: Int): Int = if (pixelStride <= 0) width else maxOf(width, rowStride / pixelStride)

    /** What to do when a frame is wanted and there is no projection: "ask" = show the consent dialog, "wait" = keep waiting. */
    fun next(state: String, now: Long, askedAt: Long, deniedAt: Long): String = when (state) {
        "asking" -> if (now - askedAt > RETRY_MS) "ask" else "wait"
        "denied" -> if (now - deniedAt > RETRY_MS) "ask" else "wait"
        else -> "ask"
    }

    /** The lastError the page sees while there is no projection. */
    fun waitError(state: String): String = if (state == "denied") "denied" else "need consent"

    /**
     * H.264 capture source for live screen: "proj" (MediaProjection -> VirtualDisplay -> MediaCodec),
     * "adb" (self-adb screenrecord) or "jpeg" (Accessibility / projection stills).
     * A setup-granted PROJECT_MEDIA app-op makes MediaProjection the preferred path: Developer options can stay
     * off while casting. Without that grant we never auto-open the consent dialog on Android 11+; an already
     * active projection is still used, then self-adb, then JPEG. A denied projection falls back at once and is
     * only retried after [RETRY_MS], so an OEM that ignores the app-op cannot loop the dialog.
     */
    fun h264Source(codec: String, projectMediaAllowed: Boolean, projOn: Boolean, projState: String,
                   askedAt: Long, deniedAt: Long, now: Long, projFailed: Boolean, adbCan: Boolean): String = when {
        codec != "h264" -> "jpeg"
        !projFailed && projOn -> "proj"
        // Granted: start/wait briefly for the silent request. If it is stuck (background launch refused, OEM
        // dialog left open) or was denied, use the fallback now and only retry after the cooldown.
        !projFailed && projectMediaAllowed && when (projState) {
            "asking" -> now - askedAt <= 5_000L || now - askedAt > RETRY_MS
            "denied" -> now - deniedAt > RETRY_MS
            else -> true
        } -> "proj"
        adbCan -> "adb"
        else -> "jpeg"
    }
}

object ListenLogic {
    const val HIST_KEEP = 100   // sessions kept on the phone
    const val HIST_STATE = 20   // sessions the state carries

    /** [a] (newest last) + one finished session {at, dur s, via}; sessions under 1 s are not worth a row; only the last [HIST_KEEP] stay. */
    fun addHist(a: org.json.JSONArray, at: Long, ms: Long, via: String): org.json.JSONArray {
        val out = org.json.JSONArray()
        if (ms < 1000) return a
        val l = (0 until a.length()).mapNotNull { a.optJSONObject(it) } + org.json.JSONObject().put("at", at).put("dur", ms / 1000).put("via", if (via == "relay") "relay" else "lan")
        l.takeLast(HIST_KEEP).forEach { out.put(it) }
        return out
    }

    /** The newest [n] sessions, newest first (what state carries). */
    fun histTail(a: org.json.JSONArray, n: Int = HIST_STATE): org.json.JSONArray {
        val out = org.json.JSONArray(); for (i in a.length() - 1 downTo maxOf(0, a.length() - n)) out.put(a.get(i)); return out
    }

    /** How long the mic may give nothing but silence (amplitude 0) before we call it blocked. */
    const val SILENT_MS = 2_500L
    /** No bytes from the encoder for this long = the mic is stuck: end the session. */
    const val STALL_MS = 4_000L

    /** [amps]: MediaRecorder.getMaxAmplitude() samples from the start. A real mic is never exactly 0 for 2.5 s; a blocked one is. */
    fun blocked(amps: List<Int>, elapsedMs: Long): Boolean = elapsedMs >= SILENT_MS && amps.isNotEmpty() && amps.all { it <= 0 }

    fun stalled(lastDataAt: Long, now: Long): Boolean = now - lastDataAt > STALL_MS
}

object TaskLogic {
    /**
     * Finish our tasks when the front window is the launcher or a Recents screen (AOSP: systemui RecentsActivity;
     * ColorOS / Android 10+: inside the launcher or com.coloros.recents). Settings pages opened from setup keep the task.
     */
    fun dropTasks(pkg: String, cls: String?, self: String, homes: Set<String>): Boolean =
        pkg != self && (pkg in homes || pkg.contains("recents", true) || (cls?.contains("recents", true) == true))

    /**
     * Real home apps among the CATEGORY_HOME activities ([pkg] to [cls]). Settings' FallbackHome (direct-boot placeholder,
     * priority -1000) also answers HOME: counting Settings as a launcher finished our task the moment a setup step opened
     * "About phone" inside it, and the child landed on the home screen (dead end in "full setup" from basic mode).
     */
    fun homes(acts: List<Pair<String, String>>, isSettings: (String) -> Boolean): Set<String> =
        acts.filter { (p, c) -> !c.endsWith("FallbackHome") && !isSettings(p) }.map { it.first }.toSet()
}

/** Which phone actions refuse each other (same table in docs/protocol.md "Action states" and on the page). */
object ActionLogic {
    /** Null = go ahead, else the result code the phone answers. Ringing drowns out listening; listening would only hear the alarm. */
    fun conflict(action: String, ringing: Boolean, listening: Boolean): String? = when (action) {
        "ring" -> if (listening) "listening" else null
        "listen" -> if (ringing) "ringing" else null
        else -> null
    }
}

/** Screen frames over the relay socket (Relay.wsLiveLoop, worker Kid.phoneFrame). Pure, unit-tested. */
object LiveLogic {
    /** Unchanged picture: sent again after this long anyway (a viewer who just came gets one, the age stays fresh). */
    const val RESEND_MS = 5_000L
    /** No live:true from the worker for this long = nobody is watching (the page says it every 15 s). */
    const val LIVE_OK_MS = 45_000L

    fun send(changed: Boolean, sinceLast: Long): Boolean = changed || sinceLast >= RESEND_MS

    /** Screen capture profile: longest side px, WebP/JPEG quality (20..90), and max packet byte cap. */
    data class ScrProfile(val maxSide: Int, val quality: Int, val maxBytes: Int)

    /** Hardware H.264 encoder profile: longest side px (keep steady per mode), target fps, and bitrate bps. */
    data class H264Profile(val maxSide: Int, val fps: Int, val bitrate: Int)

    /** Resolves parent quality mode ("auto"|"hd"|"sd"|"low") + current send queue depth into capture settings. */
    fun scrProfile(mode: String, bufferedBytes: Long = 0L): ScrProfile = when (mode) {
        "hd" -> ScrProfile(1080, 82, 260_000)
        "sd" -> ScrProfile(720, 66, 160_000)
        "low" -> ScrProfile(540, 52, 120_000)
        else -> when {
            bufferedBytes <= 160_000L -> ScrProfile(960, 78, 210_000)
            bufferedBytes <= 300_000L -> ScrProfile(720, 70, 160_000)
            bufferedBytes <= 480_000L -> ScrProfile(540, 58, 120_000)
            else -> ScrProfile(480, 48, 90_000)
        }
    }

    /** Max queued H.264 packets before dropping to the next keyframe (~266-400 ms avoids jitter storms). */
    fun h264QueueCap(projActive: Boolean, adbActive: Boolean, boost: Boolean = false): Int = when {
        projActive && boost -> 16
        projActive -> 12
        adbActive -> 16
        else -> 8
    }

    /** Resolves H.264 encode size (fixed per quality mode) and dynamic target bitrate from queue backlog. */
    fun h264Profile(mode: String, bufferedBytes: Long = 0L, boost: Boolean = false): H264Profile = if (boost) {
        when (mode) {
            "hd" -> H264Profile(1280, ProjLogic.BOOST_FPS, when {
                bufferedBytes <= 220_000L -> 4_000_000
                bufferedBytes <= 460_000L -> 2_400_000
                else -> 1_200_000
            })
            "sd" -> H264Profile(720, ProjLogic.BOOST_FPS, if (bufferedBytes <= 300_000L) 1_500_000 else 850_000)
            "low" -> H264Profile(540, ProjLogic.CAST_FPS, 600_000)
            else -> H264Profile(1080, ProjLogic.BOOST_FPS, when {
                bufferedBytes <= 180_000L -> 3_000_000
                bufferedBytes <= 360_000L -> 1_800_000
                bufferedBytes <= 560_000L -> 1_000_000
                else -> 550_000
            })
        }
    } else when (mode) {
        "hd" -> H264Profile(1280, ProjLogic.CAST_FPS, when {
            bufferedBytes <= 160_000L -> 2_400_000
            bufferedBytes <= 340_000L -> 1_400_000
            else -> 750_000
        })
        "sd" -> H264Profile(720, ProjLogic.CAST_FPS, if (bufferedBytes <= 220_000L) 900_000 else 480_000)
        "low" -> H264Profile(540, ProjLogic.CAST_FPS, 480_000)
        else -> H264Profile(960, ProjLogic.CAST_FPS, when {
            bufferedBytes <= 120_000L -> 1_600_000
            bufferedBytes <= 260_000L -> 950_000
            bufferedBytes <= 420_000L -> 550_000
            else -> 320_000
        })
    }

    /** Builds the shell command for zero-popup hardware H.264 capture via `adbd` (`screenrecord`). */
    fun screenrecordCmd(w: Int, h: Int, bitrate: Int, timeLimitSec: Int = 170): String =
        "screenrecord --output-format=h264 --size ${w.coerceAtLeast(16)}x${h.coerceAtLeast(16)} --bit-rate ${bitrate.coerceAtLeast(100_000)} --time-limit ${timeLimitSec.coerceIn(10, 180)} -"

    /** Boundary token for LAN push MJPEG (`GET /api/mjpeg`, `multipart/x-mixed-replace`). */
    const val MJPEG_BOUNDARY = "kgframe"

    /** One multipart MJPEG frame part with Content-Length so clients slice payloads without boundary scanning. */
    fun mjpegPart(w: Int, h: Int, jpeg: ByteArray): ByteArray {
        val hd = "--$MJPEG_BOUNDARY\r\nContent-Type: image/jpeg\r\nContent-Length: ${jpeg.size}\r\nX-KG-W: $w\r\nX-KG-H: $h\r\n\r\n".toByteArray(Charsets.US_ASCII)
        val out = ByteArray(hd.size + jpeg.size + 2)
        System.arraycopy(hd, 0, out, 0, hd.size)
        System.arraycopy(jpeg, 0, out, hd.size, jpeg.size)
        out[out.size - 2] = '\r'.code.toByte()
        out[out.size - 1] = '\n'.code.toByte()
        return out
    }

    /**
     * Streaming Annex-B H.264 parser (pure Kotlin, unit-tested).
     * Splits arbitrary stdout chunks from `screenrecord --output-format=h264 -` into access units:
     * caches SPS (7) + PPS (8), prepends them to each IDR keyframe (5), emits non-IDR slices (1) alone, skips AUD/SEI.
     * Uses an amortized growable buffer to avoid O(n²) copying on large IDR keyframes.
     */
    class AnnexBParser(private val maxBuf: Int = 4 * 1024 * 1024) {
        private var buf = ByteArray(64 * 1024)
        private var bufLen = 0
        private var sps: ByteArray? = null
        private var pps: ByteArray? = null

        fun reset() { bufLen = 0; sps = null; pps = null }

        fun feed(chunk: ByteArray, len: Int = chunk.size, onUnit: (nal: ByteArray, key: Boolean) -> Unit) {
            if (len <= 0) return
            val need = bufLen + len
            if (need > maxBuf) { bufLen = 0; return }
            if (need > buf.size) {
                var cap = buf.size.coerceAtLeast(16 * 1024)
                while (cap < need) cap *= 2
                buf = buf.copyOf(cap.coerceAtMost(maxBuf))
            }
            System.arraycopy(chunk, 0, buf, bufLen, len)
            bufLen = need
            var pos = findStart(buf, 0, bufLen)
            if (pos < 0) {
                val keep = minOf(3, bufLen)
                if (keep > 0 && bufLen > keep) System.arraycopy(buf, bufLen - keep, buf, 0, keep)
                bufLen = keep
                return
            }
            while (true) {
                val scLen = startCodeLen(buf, pos, bufLen)
                val next = findStart(buf, pos + scLen, bufLen)
                if (next < 0) {
                    val rem = bufLen - pos
                    if (pos > 0 && rem > 0) System.arraycopy(buf, pos, buf, 0, rem)
                    bufLen = rem
                    return
                }
                emitNal(buf, pos + scLen, next, onUnit)
                pos = next
            }
        }

        private fun emitNal(src: ByteArray, start: Int, end: Int, onUnit: (nal: ByteArray, key: Boolean) -> Unit) {
            if (end <= start) return
            val type = src[start].toInt() and 0x1F
            when (type) {
                7 -> sps = wrapAnnexB(src, start, end)
                8 -> pps = wrapAnnexB(src, start, end)
                5 -> {
                    val idr = wrapAnnexB(src, start, end)
                    val s = sps; val p = pps
                    if (s != null && p != null) {
                        val out = ByteArray(s.size + p.size + idr.size)
                        System.arraycopy(s, 0, out, 0, s.size)
                        System.arraycopy(p, 0, out, s.size, p.size)
                        System.arraycopy(idr, 0, out, s.size + p.size, idr.size)
                        onUnit(out, true)
                    } else {
                        onUnit(idr, true)
                    }
                }
                1 -> onUnit(wrapAnnexB(src, start, end), false)
                else -> {}
            }
        }

        private fun wrapAnnexB(src: ByteArray, start: Int, end: Int): ByteArray {
            val out = ByteArray(4 + (end - start))
            out[0] = 0; out[1] = 0; out[2] = 0; out[3] = 1
            System.arraycopy(src, start, out, 4, end - start)
            return out
        }

        private fun startCodeLen(a: ByteArray, i: Int, end: Int): Int =
            if (i + 3 < end && a[i].toInt() == 0 && a[i + 1].toInt() == 0 && a[i + 2].toInt() == 0 && a[i + 3].toInt() == 1) 4 else 3

        private fun findStart(a: ByteArray, from: Int, end: Int): Int {
            var i = from
            while (i + 2 < end) {
                if (a[i].toInt() == 0 && a[i + 1].toInt() == 0) {
                    if (a[i + 2].toInt() == 1) return i
                    if (i + 3 < end && a[i + 2].toInt() == 0 && a[i + 3].toInt() == 1) return i
                }
                i++
            }
            return -1
        }
    }

    /** [2 bytes header length][header JSON {w,h[,err]}][image or nothing]. */
    fun wsFrame(w: Int, h: Int, err: String, jpeg: ByteArray?): ByteArray {
        val hd = org.json.JSONObject().put("w", w).put("h", h).apply { if (err.isNotEmpty()) put("err", err) }.toString().toByteArray()
        val out = ByteArray(2 + hd.size + (jpeg?.size ?: 0))
        out[0] = (hd.size ushr 8).toByte(); out[1] = hd.size.toByte()
        System.arraycopy(hd, 0, out, 2, hd.size)
        jpeg?.let { System.arraycopy(it, 0, out, 2 + hd.size, it.size) }
        return out
    }

    /** [2 bytes header length][{"w":w,"h":h,"c":"h264","k":1?}][Annex-B H.264 access unit]. */
    fun wsH264Frame(w: Int, h: Int, key: Boolean, nal: ByteArray): ByteArray {
        val hd = org.json.JSONObject().put("w", w).put("h", h).put("c", "h264").apply { if (key) put("k", 1) }.toString().toByteArray()
        val out = ByteArray(2 + hd.size + nal.size)
        out[0] = (hd.size ushr 8).toByte(); out[1] = hd.size.toByte()
        System.arraycopy(hd, 0, out, 2, hd.size)
        System.arraycopy(nal, 0, out, 2 + hd.size, nal.size)
        return out
    }

    /** Ensures Annex-B IDR keyframes carry SPS/PPS ([csd]) in front if the encoder omitted inline parameter sets. */
    fun prependH264Csd(csd: ByteArray?, nal: ByteArray, key: Boolean): ByteArray {
        if (!key || csd == null || csd.isEmpty() || nal.size < 5) return nal
        val n0 = nalType(nal)
        if (n0 == 7) return nal
        val out = ByteArray(csd.size + nal.size)
        System.arraycopy(csd, 0, out, 0, csd.size)
        System.arraycopy(nal, 0, out, csd.size, nal.size)
        return out
    }

    /** Returns the first Annex-B NAL unit type (5=IDR, 7=SPS), or -1 if malformed. */
    fun nalType(nal: ByteArray): Int {
        if (nal.size >= 5 && nal[0].toInt() == 0 && nal[1].toInt() == 0 && nal[2].toInt() == 0 && nal[3].toInt() == 1)
            return nal[4].toInt() and 0x1f
        if (nal.size >= 4 && nal[0].toInt() == 0 && nal[1].toInt() == 0 && nal[2].toInt() == 1)
            return nal[3].toInt() and 0x1f
        return -1
    }

    /** [2 bytes header length][header JSON {"a":sampleRate}][IMA-ADPCM payload] for screen-share audio. */
    fun audioFrame(sampleRate: Int, adpcm: ByteArray): ByteArray {
        val hd = org.json.JSONObject().put("a", sampleRate).toString().toByteArray()
        val out = ByteArray(2 + hd.size + adpcm.size)
        out[0] = (hd.size ushr 8).toByte(); out[1] = hd.size.toByte()
        System.arraycopy(hd, 0, out, 2, hd.size)
        System.arraycopy(adpcm, 0, out, 2 + hd.size, adpcm.size)
        return out
    }

    /** Prefixes [pkt] with a 4-byte big-endian length for chunked HTTP `/api/screen-audio` streaming. */
    fun audioStreamPacket(pkt: ByteArray): ByteArray {
        val n = pkt.size
        val out = ByteArray(4 + n)
        out[0] = (n ushr 24).toByte(); out[1] = (n ushr 16).toByte(); out[2] = (n ushr 8).toByte(); out[3] = n.toByte()
        System.arraycopy(pkt, 0, out, 4, n)
        return out
    }

    /** Fast pre-encode pixel sampling hash (skip Bitmap allocation / WebP encode on unchanged frames). */
    object FrameDiff {
        private const val FNV_OFFSET = -3750763034362895579L
        private const val FNV_PRIME = 1099511628211L

        fun mix(h0: Long, v: Int): Long {
            var h = h0
            h = (h xor (v and 0xff).toLong()) * FNV_PRIME
            h = (h xor ((v ushr 8) and 0xff).toLong()) * FNV_PRIME
            h = (h xor ((v ushr 16) and 0xff).toLong()) * FNV_PRIME
            return (h xor ((v ushr 24) and 0xff).toLong()) * FNV_PRIME
        }

        fun sampleGrid(w: Int, h: Int, pixelAt: (x: Int, y: Int) -> Int): Long {
            if (w <= 0 || h <= 0) return 0L
            val cols = minOf(12, w); val rows = minOf(20, h)
            var hash = mix(FNV_OFFSET, w); hash = mix(hash, h)
            for (r in 0 until rows) {
                val y = (r * (h - 1)) / maxOf(1, rows - 1)
                for (c in 0 until cols) {
                    val x = (c * (w - 1)) / maxOf(1, cols - 1)
                    hash = mix(hash, pixelAt(x, y))
                }
            }
            return hash
        }

        fun bufferHash(buf: java.nio.ByteBuffer, rowStride: Int, pixelStride: Int, w: Int, h: Int): Long {
            if (w <= 0 || h <= 0 || pixelStride <= 0 || rowStride <= 0) return 0L
            val lim = buf.limit()
            return sampleGrid(w, h) { x, y ->
                val off = y * rowStride + x * pixelStride
                if (off + 4 <= lim) buf.getInt(off) else 0
            }
        }
    }

    /** Pure IMA-ADPCM mono 16-bit PCM encoder with running predictor state & packet header for loss-tolerant streaming. */
    object Adpcm {
        private val INDEX_TABLE = intArrayOf(-1, -1, -1, -1, 2, 4, 6, 8, -1, -1, -1, -1, 2, 4, 6, 8)
        private val STEP_TABLE = intArrayOf(
            7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45, 50, 55, 60, 66, 73,
            80, 88, 97, 107, 118, 130, 143, 157, 173, 190, 209, 230, 253, 279, 307, 337, 371, 408, 449, 494,
            544, 598, 658, 724, 796, 876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066, 2272, 2499,
            2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487,
            12635, 13899, 15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767
        )

        fun isSilent(pcm: ShortArray, len: Int, threshold: Int = 8): Boolean {
            for (i in 0 until minOf(len, pcm.size)) if (kotlin.math.abs(pcm[i].toInt()) >= threshold) return false
            return true
        }

        /** Sums two mono PCM16 frames with 16-bit saturation into [out] and returns mixed sample count. */
        fun mixPcm(a: ShortArray, aLen: Int, b: ShortArray, bLen: Int, out: ShortArray): Int {
            val na = minOf(aLen, a.size, out.size)
            val nb = minOf(bLen, b.size, out.size)
            val n = maxOf(na, nb)
            for (i in 0 until n) {
                val sa = if (i < na) a[i].toInt() else 0
                val sb = if (i < nb) b[i].toInt() else 0
                out[i] = (sa + sb).coerceIn(-32768, 32767).toShort()
            }
            return n
        }

        /** Encodes [len] PCM16 samples -> [4-byte state header: pred LE16, stepIdx, 0][packed 4-bit nibbles]. [state] holds [pred, idx]. */
        fun encode(pcm: ShortArray, len: Int, state: IntArray): ByteArray {
            val n = minOf(len, pcm.size)
            var pred = state[0].coerceIn(-32768, 32767)
            var idx = state[1].coerceIn(0, 88)
            val out = ByteArray(4 + (n + 1) / 2)
            out[0] = (pred and 0xff).toByte(); out[1] = ((pred shr 8) and 0xff).toByte()
            out[2] = idx.toByte(); out[3] = 0
            for (i in 0 until n) {
                var step = STEP_TABLE[idx]
                var diff = pcm[i].toInt() - pred
                var code = if (diff < 0) { diff = -diff; 8 } else 0
                var vpdiff = step shr 3
                if (diff >= step) { code = code or 4; diff -= step; vpdiff += step }
                step = step shr 1
                if (diff >= step) { code = code or 2; diff -= step; vpdiff += step }
                step = step shr 1
                if (diff >= step) { code = code or 1; vpdiff += step }
                pred = (if ((code and 8) != 0) pred - vpdiff else pred + vpdiff).coerceIn(-32768, 32767)
                idx = (idx + INDEX_TABLE[code]).coerceIn(0, 88)
                val bIdx = 4 + (i ushr 1)
                if ((i and 1) == 0) out[bIdx] = (code and 0x0f).toByte()
                else out[bIdx] = (out[bIdx].toInt() or ((code and 0x0f) shl 4)).toByte()
            }
            state[0] = pred; state[1] = idx
            return out
        }
    }
}
