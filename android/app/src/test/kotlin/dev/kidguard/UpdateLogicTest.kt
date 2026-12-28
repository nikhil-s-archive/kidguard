package dev.kidguard

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class UpdateLogicTest {
    @Test fun tagFromRedirect() {
        assertEquals("https://github.com/nikhil-s-archive/kidguard/releases/latest", UpdateLogic.LATEST)
        assertEquals("0.9.0", UpdateLogic.tagFromLocation("https://github.com/nikhil-s-archive/kidguard/releases/tag/v0.9.0"))
        assertEquals("1.2.3.4", UpdateLogic.tagFromLocation("https://github.com/x/y/releases/tag/1.2.3.4"))
        assertNull(UpdateLogic.tagFromLocation("https://github.com/x/y/releases"))   // no release yet
        assertNull(UpdateLogic.tagFromLocation("https://github.com/x/y/releases/tag/v1.0-beta"))
        assertNull(UpdateLogic.tagFromLocation("https://github.com/x/y/releases/tag/../../evil"))
        assertNull(UpdateLogic.tagFromLocation(null))
    }

    @Test fun versionOrder() {
        assertTrue(UpdateLogic.newer("0.9.0", "0.8.1"))
        assertTrue(UpdateLogic.newer("0.10.0", "0.9.9"))
        assertTrue(UpdateLogic.newer("1.0", "0.99.99"))
        assertTrue(UpdateLogic.newer("0.8.0.1", "0.8.0"))
        assertFalse(UpdateLogic.newer("0.8.0", "0.8.0"))
        assertFalse(UpdateLogic.newer("0.8", "0.8.0"))
        assertFalse(UpdateLogic.newer("0.7.9", "0.8.0"))
        assertFalse(UpdateLogic.newer("", "0.8.0"))
    }

    @Test fun apkUrlUsesTag() {
        assertEquals("https://github.com/nikhil-s-archive/kidguard/releases/download/v0.9.0/version.json",
            UpdateLogic.apkUrl("0.9.0", dev.kidguard.Release.MANIFEST))
        assertEquals("https://github.com/nikhil-s-archive/kidguard/releases/latest/download/version.txt",
            UpdateLogic.VERSION_TXT_URL)
        assertEquals("0.9.105", dev.kidguard.Release.versionFromTxt("0.9.105\n"))
        assertEquals("0.9.105", dev.kidguard.Release.versionFromTxt("v0.9.105"))
        assertEquals("0.9.105", dev.kidguard.Release.versionFromTxt("version=0.9.105\n"))
        assertNull(dev.kidguard.Release.versionFromTxt("<html>404</html>"))
    }

    @Test fun autoUpdateRuleDefaultsOnAndRoundTrips() {
        assertTrue(Rules.fromJson(JSONObject()).autoUpdate)
        val off = Rules.fromJson(Rules(autoUpdate = false).toJson())
        assertFalse(off.autoUpdate)
        assertTrue(Events.ruleDiff(Rules(), off, TestTr.VI).contains("tắt tự cập nhật KidGuard"))
    }

    @Test fun installWaitsForScreenOff() {
        assertTrue(UpdateLogic.installNow(force = true, screenOn = true, waitedMs = 0))          // the parent pressed "update"
        assertTrue(UpdateLogic.installNow(force = false, screenOn = false, waitedMs = 0))
        assertFalse(UpdateLogic.installNow(force = false, screenOn = true, waitedMs = 3 * 3600_000L))
        assertTrue(UpdateLogic.installNow(force = false, screenOn = true, waitedMs = UpdateLogic.DAY_MS))   // a screen that never goes off
    }

    @Test fun tsRetryGrows() {
        assertEquals(listOf(5L, 5L, 30L, 360L, 360L), (0..4).map { TsLogic.retryMs(it) / 60_000L })
    }

    @Test fun quietDeniedOnlyForTheOsRefusal() {
        // HyperOS (Poco 2026-11-20): "INSTALL_FAILED_ABORTED: Permission denied" after Play Protect allowed it
        assertTrue(UpdateLogic.quietDenied("INSTALL_FAILED_ABORTED: Permission denied"))
        assertFalse(UpdateLogic.quietDenied("Hết thời gian chờ"))
        assertFalse(UpdateLogic.quietDenied("INSTALL_FAILED_VERIFICATION_FAILURE"))
    }

    @Test fun tagUrlsHandlePrefixedAndRawTags() {
        assertEquals(
            listOf(
                "https://github.com/nikhil-s-archive/kidguard/releases/download/v2.9/version.json",
                "https://github.com/nikhil-s-archive/kidguard/releases/download/2.9/version.json",
                "https://github.com/nikhil-s-archive/kidguard/releases/latest/download/version.json",
            ),
            UpdateLogic.tagUrls("2.9", Release.MANIFEST),
        )
    }

    @Test fun adbInstallResultParsesPmOutput() {
        assertEquals(true, UpdateLogic.adbInstallResult("Success\n"))
        assertEquals(false, UpdateLogic.adbInstallResult("Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE]"))
        assertEquals(false, UpdateLogic.adbInstallResult("Error: Unable to open file"))
        assertNull(UpdateLogic.adbInstallResult(""))
        assertNull(UpdateLogic.adbInstallResult(null))
    }

    @Test fun shouldCheckRespectsRuleThrottleAndWaiting() {
        val t0 = 100 * UpdateLogic.DAY_MS
        assertFalse(UpdateLogic.shouldCheck(autoUpdate = false, waitingSince = 0L, lastDoneAt = 0L, triedAt = 0L, now = t0, screenOn = false))
        assertTrue(UpdateLogic.shouldCheck(autoUpdate = true, waitingSince = 0L, lastDoneAt = 0L, triedAt = 0L, now = t0, screenOn = true))
        assertFalse(UpdateLogic.shouldCheck(autoUpdate = true, waitingSince = 0L, lastDoneAt = t0 - 1_000L, triedAt = 0L, now = t0, screenOn = false))
        assertFalse(UpdateLogic.shouldCheck(autoUpdate = true, waitingSince = 0L, lastDoneAt = t0 - UpdateLogic.DAY_MS - 1L, triedAt = t0 - 60_000L, now = t0, screenOn = false))
        assertTrue(UpdateLogic.shouldCheck(autoUpdate = true, waitingSince = 0L, lastDoneAt = t0 - UpdateLogic.DAY_MS - 1L, triedAt = t0 - UpdateLogic.RETRY_MS, now = t0, screenOn = false))
        assertFalse(UpdateLogic.shouldCheck(autoUpdate = true, waitingSince = t0 - 60_000L, lastDoneAt = t0, triedAt = t0, now = t0, screenOn = true))
        assertTrue(UpdateLogic.shouldCheck(autoUpdate = true, waitingSince = t0 - 60_000L, lastDoneAt = t0, triedAt = t0, now = t0, screenOn = false))
    }
}
