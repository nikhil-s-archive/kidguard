package dev.kidguard

import org.junit.Assert.*
import org.junit.Test

class AppInstLogicTest {
    private val self = "dev.kidguard"
    @Test fun removeRefusals() {
        assertNull(AppInstLogic.removeRefusal("com.example.game", self, emptySet(), false, false))
        assertEquals("bad pkg", AppInstLogic.removeRefusal("x; reboot", self, emptySet(), false, false))
        assertEquals("protected", AppInstLogic.removeRefusal("dev.kidguard", self, emptySet(), false, false))
        assertEquals("protected", AppInstLogic.removeRefusal("dev.kidguard.parent", self, emptySet(), false, false))
        assertEquals("protected", AppInstLogic.removeRefusal("dev.kidguard.home", self, emptySet(), false, false))
        assertEquals("protected", AppInstLogic.removeRefusal("com.example.bank", self, setOf("com.example.bank"), false, false))
        assertEquals("protected", AppInstLogic.removeRefusal(TsLogic.PKG, self, emptySet(), false, true))
        assertEquals("system app", AppInstLogic.removeRefusal("com.android.chrome", self, emptySet(), true, false))
    }
    @Test fun installRefusals() {
        assertNull(AppInstLogic.installRefusal("com.example.game", self, emptySet()))
        assertEquals("protected", AppInstLogic.installRefusal("dev.kidguard", self, emptySet()))
        assertEquals("protected", AppInstLogic.installRefusal("com.android.vending", self, emptySet()))
        assertEquals("not an apk", AppInstLogic.installRefusal(null, self, emptySet()))
    }
    @Test fun zipAndSize() {
        assertTrue(AppInstLogic.isZip(byteArrayOf(0x50, 0x4b, 3, 4, 0)))
        assertFalse(AppInstLogic.isZip(byteArrayOf(1, 2, 3, 4)))
        assertFalse(AppInstLogic.isZip(byteArrayOf(0x50, 0x4b)))
        assertTrue(AppInstLogic.sizeOk(1)); assertFalse(AppInstLogic.sizeOk(0)); assertFalse(AppInstLogic.sizeOk(AppInstLogic.MAX_APK + 1))
    }
    @Test fun shellLines() {
        assertEquals("pm uninstall --user 0 com.a.b", AppInstLogic.uninstallCmd("com.a.b"))
        assertNull(AppInstLogic.uninstallCmd("com.a.b; id"))
        assertEquals("pm install -r /sdcard/Android/data/dev.kidguard/files/apkin/x.apk", AppInstLogic.installCmd("/sdcard/Android/data/dev.kidguard/files/apkin/x.apk"))
        assertNull(AppInstLogic.installCmd("/sdcard/a b.apk")); assertNull(AppInstLogic.installCmd("/sdcard/../x.apk")); assertNull(AppInstLogic.installCmd("/x;id"))
        assertTrue(AppInstLogic.shellOk("Success")); assertTrue(AppInstLogic.shellOk("Performing Streamed Install\nSuccess"))
        assertFalse(AppInstLogic.shellOk("Failure [DELETE_FAILED_DEVICE_POLICY_MANAGER]")); assertFalse(AppInstLogic.shellOk(null))
    }
    @Test fun pkgOf() {
        assertEquals("com.roblox.client", AppInstLogic.pkgOf("https://play.google.com/store/apps/details?id=com.roblox.client&hl=vi"))
        assertEquals("com.roblox.client", AppInstLogic.pkgOf("  com.roblox.client "))
        assertNull(AppInstLogic.pkgOf("roblox")); assertNull(AppInstLogic.pkgOf("https://example.com/x"))
    }
}
