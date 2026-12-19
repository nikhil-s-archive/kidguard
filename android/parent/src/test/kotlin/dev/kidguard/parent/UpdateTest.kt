package dev.kidguard.parent

import org.junit.Assert.*
import org.junit.Test

class UpdateTest {
    @Test fun tagAndOrder() {
        assertEquals("https://github.com/nikhil-s-archive/kidguard/releases/latest", Logic.RELEASES)
        assertEquals("https://github.com/nikhil-s-archive/kidguard/releases/latest/download/version.txt", Logic.VERSION_TXT)
        assertEquals("0.9.105", dev.kidguard.Release.versionFromTxt("0.9.105\n"))
        assertEquals("0.9.105", dev.kidguard.Release.versionFromTxt("v0.9.105"))
        assertNull(dev.kidguard.Release.versionFromTxt("not a version"))
        assertEquals("0.9.0", Logic.tagFromLocation("https://github.com/nikhil-s-archive/kidguard/releases/tag/v0.9.0"))
        assertNull(Logic.tagFromLocation("https://github.com/nikhil-s-archive/kidguard/releases"))
        assertNull(Logic.tagFromLocation("https://github.com/x/y/releases/tag/v1.0-rc1"))
        assertTrue(Logic.newer("0.10.0", "0.9.0"))
        assertFalse(Logic.newer("0.9.0", "0.9.0"))
        assertFalse(Logic.newer("0.8.9", "0.9.0"))
        val h = "a".repeat(64)
        assertEquals(h, Logic.sha256Of("${h.uppercase()}  kidguard-parent.apk\n"))
        assertNull(Logic.sha256Of("<html>not found</html>"))
    }
}
