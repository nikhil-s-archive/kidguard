package dev.kidguard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveLogicTest {
    @Test fun wakeDismissOnlyWithoutSecureLock() {
        assertTrue(WakeLogic.dismiss(locked = true, secure = false))
        assertFalse(WakeLogic.dismiss(locked = true, secure = true))
        assertFalse(WakeLogic.dismiss(locked = false, secure = false))
    }

    @Test fun projectionOnlyBelow30() {
        assertTrue(ProjLogic.useProjection(26)); assertTrue(ProjLogic.useProjection(29))
        assertFalse(ProjLogic.useProjection(30)); assertFalse(ProjLogic.useProjection(34))
    }

    @Test fun fitScalesLongestSideEven() {
        assertEquals(332 to 720, ProjLogic.fit(720, 1560, 720))   // 332.3 -> 332
        assertEquals(720 to 404, ProjLogic.fit(1920, 1080, 720))  // 405 -> 404 (even)
        assertEquals(480 to 800, ProjLogic.fit(480, 800, 1600))   // never upscaled
        assertEquals(2 to 2, ProjLogic.fit(0, 100, 720))
    }

    @Test fun rowPxHandlesPadding() {
        assertEquals(336, ProjLogic.rowPx(1344, 4, 332))
        assertEquals(332, ProjLogic.rowPx(1328, 4, 332))
        assertEquals(332, ProjLogic.rowPx(0, 0, 332))
    }

    @Test fun consentStateMachine() {
        assertEquals("ask", ProjLogic.next("off", 1000, 0, 0))
        assertEquals("wait", ProjLogic.next("asking", 10_000, 5_000, 0))
        assertEquals("ask", ProjLogic.next("asking", 70_000, 5_000, 0))
        assertEquals("wait", ProjLogic.next("denied", 30_000, 0, 10_000))
        assertEquals("ask", ProjLogic.next("denied", 80_000, 0, 10_000))
        assertEquals("denied", ProjLogic.waitError("denied"))
        assertEquals("need consent", ProjLogic.waitError("asking"))
    }

    @Test fun h264SourcePrefersGrantedProjectionWithoutDeveloperOptions() {
        // PROJECT_MEDIA granted at setup: MediaProjection first, even though self-adb could also run.
        assertEquals("proj", ProjLogic.h264Source("h264", true, false, "off", 0, 0, 10_000, false, true))
        // No grant: never auto-ask for consent on Android 11+; self-adb is the silent H.264 fallback.
        assertEquals("adb", ProjLogic.h264Source("h264", false, false, "off", 0, 0, 10_000, false, true))
        assertEquals("jpeg", ProjLogic.h264Source("h264", false, false, "off", 0, 0, 10_000, false, false))
        // A projection already running (Android 8-10, screen audio) wins without needing the app-op.
        assertEquals("proj", ProjLogic.h264Source("h264", false, true, "on", 0, 0, 10_000, false, true))
        // Encoder failure or a fresh denial falls back instead of looping; denial may retry after the cooldown.
        assertEquals("adb", ProjLogic.h264Source("h264", true, false, "off", 0, 0, 10_000, true, true))
        assertEquals("adb", ProjLogic.h264Source("h264", true, false, "denied", 0, 9_000, 10_000, false, true))
        assertEquals("proj", ProjLogic.h264Source("h264", true, false, "denied", 0, 9_000, 70_001, false, true))
        assertEquals("jpeg", ProjLogic.h264Source("jpeg", true, true, "on", 0, 0, 10_000, false, true))
        // A silent request that never lands falls back after 5 s instead of holding the cast on JPEG.
        assertEquals("proj", ProjLogic.h264Source("h264", true, false, "asking", 6_000, 0, 10_000, false, true))
        assertEquals("adb", ProjLogic.h264Source("h264", true, false, "asking", 1_000, 0, 10_000, false, true))
    }

    @Test fun micBlockedOnlyAfterSilentWindow() {
        assertFalse(ListenLogic.blocked(listOf(0, 0, 0), 1_000))
        assertTrue(ListenLogic.blocked(listOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0), 2_500))
        assertFalse(ListenLogic.blocked(listOf(0, 0, 37, 0), 3_000))
        assertFalse(ListenLogic.blocked(emptyList(), 3_000))
        assertTrue(ListenLogic.stalled(0, 4_001)); assertFalse(ListenLogic.stalled(1_000, 4_000))
    }

    @Test fun settingsFallbackHomeIsNotAHome() {
        val acts = listOf("com.android.settings" to "com.android.settings.FallbackHome", "com.sec.android.app.launcher" to "com.android.launcher3.uioverrides.QuickstepLauncher",
            "dev.kidguard" to "dev.kidguard.HomeActivity", "com.oppo.settings" to "com.oppo.settings.Home")
        assertEquals(setOf("com.sec.android.app.launcher", "dev.kidguard"), TaskLogic.homes(acts, BasicLogic::isSettingsPkg))
        // About phone opened from setup inside our task must not finish it
        assertFalse(TaskLogic.dropTasks("com.android.settings", "com.android.settings.Settings\$MyDeviceInfoActivity", "dev.kidguard", TaskLogic.homes(acts, BasicLogic::isSettingsPkg)))
    }

    @Test fun dropTasksOnHomeOrRecentsOnly() {
        val homes = setOf("com.oppo.launcher")
        assertTrue(TaskLogic.dropTasks("com.oppo.launcher", "com.oppo.launcher.Launcher", "dev.kidguard", homes))
        assertTrue(TaskLogic.dropTasks("com.android.systemui", "com.android.systemui.recents.RecentsActivity", "dev.kidguard", homes))
        assertTrue(TaskLogic.dropTasks("com.coloros.recents", null, "dev.kidguard", homes))
        assertFalse(TaskLogic.dropTasks("com.android.systemui", "android.widget.FrameLayout", "dev.kidguard", homes))  // shade
        assertFalse(TaskLogic.dropTasks("com.android.settings", "com.android.settings.SubSettings", "dev.kidguard", homes))
        assertFalse(TaskLogic.dropTasks("dev.kidguard", "dev.kidguard.RecentsLike", "dev.kidguard", homes))
    }

    @Test fun ringAndListenConflict() {
        assertEquals("listening", ActionLogic.conflict("ring", ringing = false, listening = true))
        assertEquals(null, ActionLogic.conflict("ring", ringing = true, listening = false))   // again = restart, fine
        assertEquals("ringing", ActionLogic.conflict("listen", ringing = true, listening = false))
        assertEquals(null, ActionLogic.conflict("listen", ringing = false, listening = true))  // replaces the old session
        assertEquals(null, ActionLogic.conflict("wake", ringing = true, listening = true))
    }

    @Test fun wsFrameLayout() {
        val b = LiveLogic.wsFrame(720, 1600, "", byteArrayOf(1, 2, 3))
        val n = ((b[0].toInt() and 0xff) shl 8) or (b[1].toInt() and 0xff)
        assertEquals("""{"w":720,"h":1600}""", String(b, 2, n))
        assertEquals(listOf<Byte>(1, 2, 3), b.drop(2 + n))
        val e = LiveLogic.wsFrame(0, 0, "screen off", null)
        assertEquals(e.size, 2 + (((e[0].toInt() and 0xff) shl 8) or (e[1].toInt() and 0xff)))
    }

    @Test fun wsFrameOnlyWhenChanged() {
        assertTrue(LiveLogic.send(true, 0))
        assertFalse(LiveLogic.send(false, 1_000))
        assertTrue(LiveLogic.send(false, LiveLogic.RESEND_MS))
    }

    @Test fun scrProfilesAndAudioPacket() {
        assertEquals(1080, LiveLogic.scrProfile("hd").maxSide)
        assertEquals(960, LiveLogic.scrProfile("auto", 0).maxSide)
        assertEquals(720, LiveLogic.scrProfile("auto", 200_000).maxSide)
        assertEquals(540, LiveLogic.scrProfile("auto", 350_000).maxSide)
        assertEquals(1280, LiveLogic.h264Profile("hd", 0).maxSide)
        assertEquals(960, LiveLogic.h264Profile("auto", 0).maxSide)
        assertEquals(960, LiveLogic.h264Profile("auto", 300_000).maxSide)
        assertEquals(30, LiveLogic.h264Profile("hd", 0).fps)
        assertEquals(30, LiveLogic.h264Profile("auto", 0).fps)
        assertEquals(30, LiveLogic.h264Profile("sd", 0).fps)
        assertEquals(30, LiveLogic.h264Profile("low", 0).fps)
        assertEquals(12, LiveLogic.h264QueueCap(projActive = true, adbActive = false))
        assertEquals(16, LiveLogic.h264QueueCap(projActive = true, adbActive = false, boost = true))
        assertEquals(16, LiveLogic.h264QueueCap(projActive = false, adbActive = true))
        assertEquals(8, LiveLogic.h264QueueCap(projActive = false, adbActive = false))
        assertEquals(60, LiveLogic.h264Profile("auto", 0, boost = true).fps)
        assertEquals(60, LiveLogic.h264Profile("hd", 0, boost = true).fps)
        assertEquals(60, LiveLogic.h264Profile("sd", 0, boost = true).fps)
        assertEquals(30, LiveLogic.h264Profile("low", 0, boost = true).fps)
        assertTrue(LiveLogic.h264Profile("hd", 0, boost = true).bitrate > LiveLogic.h264Profile("hd", 0, boost = false).bitrate)
        assertTrue(LiveLogic.h264Profile("auto", 0).bitrate > LiveLogic.h264Profile("auto", 300_000).bitrate)
        assertEquals(720 to 1600, ProjLogic.fit16(1080, 2400, 1600))
        val f16 = ProjLogic.fit16(1080, 2400, 960)
        assertEquals(0, f16.first % 16); assertEquals(0, f16.second % 16)
        val csd = byteArrayOf(0, 0, 0, 1, 0x67, 0x42, 0xE0.toByte(), 0x1F)
        val idr = byteArrayOf(0, 0, 0, 1, 0x65, 1, 2)
        val withCsd = LiveLogic.prependH264Csd(csd, idr, key = true)
        assertEquals(7, LiveLogic.nalType(withCsd))
        assertEquals(csd.size + idr.size, withCsd.size)
        val h264Pkt = LiveLogic.wsH264Frame(1080, 2400, true, byteArrayOf(9, 10))
        val hn = ((h264Pkt[0].toInt() and 0xff) shl 8) or (h264Pkt[1].toInt() and 0xff)
        assertTrue(String(h264Pkt, 2, hn).contains(""""c":"h264""""))
        assertTrue(String(h264Pkt, 2, hn).contains(""""k":1"""))
        val a = LiveLogic.audioFrame(24000, byteArrayOf(7, 8))
        val n = ((a[0].toInt() and 0xff) shl 8) or (a[1].toInt() and 0xff)
        assertEquals("""{"a":24000}""", String(a, 2, n))
        assertEquals(listOf<Byte>(7, 8), a.drop(2 + n))
        assertTrue(LiveLogic.Adpcm.isSilent(shortArrayOf(0, -5, 4), 3))
        assertFalse(LiveLogic.Adpcm.isSilent(shortArrayOf(0, -10, 20), 3))
        assertFalse(LiveLogic.Adpcm.isSilent(shortArrayOf(0, 1200, 0), 3))
        val st = IntArray(2)
        val enc = LiveLogic.Adpcm.encode(shortArrayOf(0, 500, 1000, -500), 4, st)
        assertEquals(6, enc.size)
        val sp = LiveLogic.audioStreamPacket(a)
        assertEquals(4 + a.size, sp.size)
        assertEquals(a.size, ((sp[0].toInt() and 0xff) shl 24) or ((sp[1].toInt() and 0xff) shl 16) or ((sp[2].toInt() and 0xff) shl 8) or (sp[3].toInt() and 0xff))
        val h1 = LiveLogic.FrameDiff.sampleGrid(100, 200) { x, y -> x * 31 + y }
        val h2 = LiveLogic.FrameDiff.sampleGrid(100, 200) { x, y -> if (x == 9 && y == 10) 999 else x * 31 + y }
        val mixed = ShortArray(4)
        assertEquals(3, LiveLogic.Adpcm.mixPcm(shortArrayOf(1000, -30000, 30000), 3, shortArrayOf(500, -5000, 5000), 3, mixed))
        assertEquals(listOf<Short>(1500, -32768, 32767, 0), mixed.toList())
        assertEquals(h1, LiveLogic.FrameDiff.sampleGrid(100, 200) { x, y -> x * 31 + y })
        assertFalse(h1 == h2)
    }

    @Test fun annexBParserSplitsAndPrependsCsd() {
        val cmd = LiveLogic.screenrecordCmd(544, 960, 1_200_000, 170)
        assertEquals("screenrecord --output-format=h264 --size 544x960 --bit-rate 1200000 --time-limit 170 -", cmd)
        val stream = byteArrayOf(
            0, 0, 0, 1, 0x67, 0x42, 0x00, 0x1F,   // SPS (7)
            0, 0, 1, 0x68, 0xCE.toByte(), 0x3C,            // PPS (8)
            0, 0, 0, 1, 0x09, 0x10,               // AUD (9, skipped)
            0, 0, 0, 1, 0x65, 1, 2, 3,            // IDR (5)
            0, 0, 1, 0x41, 4, 5,                  // P-frame (1)
            0, 0, 0, 1, 0x41, 6, 7,               // P-frame (1, next start code flushes prev)
            0, 0, 0, 1, 0x09, 0x10                // trailing delimiter
        )
        val out = ArrayList<Pair<ByteArray, Boolean>>()
        val p = LiveLogic.AnnexBParser()
        // Feed in small odd chunks to test start-code boundary splitting
        var i = 0
        while (i < stream.size) {
            val end = minOf(stream.size, i + 5)
            p.feed(stream.copyOfRange(i, end)) { nal, key -> out.add(nal to key) }
            i = end
        }
        assertEquals(3, out.size)
        assertTrue(out[0].second)
        assertEquals(7, LiveLogic.nalType(out[0].first))
        assertFalse(out[1].second)
        assertEquals(1, LiveLogic.nalType(out[1].first))
        assertFalse(out[2].second)
        assertEquals(1, LiveLogic.nalType(out[2].first))
    }

    @Test fun mjpegPartFormat() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())
        val part = LiveLogic.mjpegPart(720, 1600, jpeg)
        val txt = String(part, Charsets.ISO_8859_1)
        assertTrue(txt.startsWith("--${LiveLogic.MJPEG_BOUNDARY}\r\n"))
        assertTrue(txt.contains("Content-Type: image/jpeg\r\n"))
        assertTrue(txt.contains("Content-Length: 4\r\n"))
        assertTrue(txt.contains("X-KG-W: 720\r\n"))
        assertTrue(txt.contains("X-KG-H: 1600\r\n"))
        assertTrue(txt.endsWith("\r\n"))
        val hdrEnd = txt.indexOf("\r\n\r\n") + 4
        assertEquals(jpeg.toList(), part.copyOfRange(hdrEnd, hdrEnd + jpeg.size).toList())
    }
}
