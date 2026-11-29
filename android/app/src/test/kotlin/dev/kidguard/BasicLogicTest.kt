package dev.kidguard

import dev.kidguard.BasicLogic.Node
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BasicLogicTest {
    private val blocked = mapOf("com.chrome" to "blocked", "dev.kidguard" to "blocked", "com.home" to "daily", "com.android.settings" to "daily", "com.sys" to "bedtime")
    private val prot = setOf("com.home")

    @Test fun bouncesBlockedOnly() {
        assertEquals("blocked", BasicLogic.bounceReason("com.chrome", "dev.kidguard", blocked, prot))
        assertNull(BasicLogic.bounceReason("com.other", "dev.kidguard", blocked, prot))
        assertNull(BasicLogic.bounceReason(null, "dev.kidguard", blocked, prot))
    }

    @Test fun neverBouncesOwnLauncherSystemDialer() {
        assertNull(BasicLogic.bounceReason("dev.kidguard", "dev.kidguard", blocked, prot))      // own package
        assertNull(BasicLogic.bounceReason("com.home", "dev.kidguard", blocked, prot))          // protected (launcher)
        assertNull(BasicLogic.bounceReason("com.android.settings", "dev.kidguard", blocked, prot))
        val b = blocked + mapOf("com.android.systemui" to "daily", "com.android.phone" to "daily", "com.android.emergency" to "daily", "com.google.android.dialer" to "daily")
        for (p in listOf("com.android.systemui", "com.android.phone", "com.android.emergency", "com.google.android.dialer"))
            assertNull(p, BasicLogic.bounceReason(p, "dev.kidguard", b, emptySet()))
    }

    @Test fun reasonTextKnownAndUnknown() {
        assertEquals("đã hết giờ dùng máy hôm nay", BasicLogic.reasonText("daily", TestTr.VI))
        assertEquals("x", BasicLogic.reasonText("x", TestTr.VI))
    }

    private fun n(vararg t: String) = t.map { Node(it) }

    @Test fun pauseOnlyBouncedPackageWhilePlaying() {
        assertTrue(BasicLogic.shouldPause("com.game", 3, "com.game"))
        assertTrue(BasicLogic.shouldPause("com.game", 6, "com.game"))
        assertFalse(BasicLogic.shouldPause("com.game", 2, "com.game"))   // paused already
        assertFalse(BasicLogic.shouldPause("com.game", 0, "com.game"))
        assertFalse(BasicLogic.shouldPause("com.music", 3, "com.game"))  // another app's session stays
        assertFalse(BasicLogic.shouldPause(null, 3, "com.game"))
    }

    @Test fun clockFixRewritesAndReportsOnce() {
        assertTrue(BasicLogic.clockFix(0, 1, true).write)
        assertTrue(BasicLogic.clockFix(0, 1, true).log)
        assertFalse(BasicLogic.clockFix(0, 0, false).log)     // already reported
        assertFalse(BasicLogic.clockFix(0, 0, false).write)   // no WRITE_SECURE_SETTINGS
        assertFalse(BasicLogic.clockFix(1, 1, true).write)
        assertFalse(BasicLogic.clockFix(-1, 1, true).write)
        assertFalse(BasicLogic.clockFix(0, -1, true).log)     // first look: no report
    }

    @Test fun dateTimePage() {
        assertTrue(BasicLogic.isDateTimePage("com.android.settings", n("Date & time", "Set time automatically", "Set date", "Set time")))
        assertTrue(BasicLogic.isDateTimePage("com.android.settings", n("Ngày và giờ", "Tự động đặt thời gian", "Đặt ngày", "Đặt giờ")))
        assertFalse(BasicLogic.isDateTimePage("com.android.settings", n("Settings", "Date & time", "Display")))
        assertFalse(BasicLogic.isDateTimePage("com.android.chrome", n("Set time automatically", "Set date")))
    }

    @Test fun appInfoPageIsBouncedVi() {
        assertTrue(BasicLogic.selfProtect("com.android.settings", n("Thông tin ứng dụng", "KidGuard", "Mở", "Gỡ cài đặt", "Buộc dừng")))
        assertTrue(BasicLogic.selfProtect("com.coloros.safecenter", n("KidGuard", "Buộc dừng")))
    }

    @Test fun appInfoPageIsBouncedEn() {
        assertTrue(BasicLogic.selfProtect("com.android.settings", n("App info", "KidGuard", "Open", "Uninstall", "Force stop")))
        assertTrue(BasicLogic.selfProtect("com.samsung.android.settings", n("KidGuard", "Uninstall")))
        assertTrue(BasicLogic.selfProtect("com.miui.securitycenter", n("kidguard", "FORCE STOP")))
        // the name is matched whole: other apps that contain it pass, KidGuard in quotes / with "?" still counts
        assertFalse(BasicLogic.selfProtect("com.android.settings", n("Thông tin ứng dụng", "KidGuard Home", "Gỡ cài đặt", "Buộc dừng")))
        assertFalse(BasicLogic.selfProtect("com.android.settings", n("App info", "KidGuard Pro", "Uninstall")))
        assertTrue(BasicLogic.selfProtect("com.android.settings", n("KidGuard Home", "Gỡ cài đặt"), labels = listOf("KidGuard", "KidGuard Home")))
        assertTrue(BasicLogic.selfProtect("com.miui.securitycenter", n("Gỡ cài đặt “KidGuard”?", "Gỡ cài đặt")))
        assertTrue(BasicLogic.names("stop kidguard?", "kidguard")); assertFalse(BasicLogic.names("mykidguard", "kidguard"))
        // another language: the Settings app's own button text (controls), clickable
        assertFalse(BasicLogic.selfProtect("com.android.settings", n("Infos sur l'appli", "KidGuard", "Désinstaller", "Forcer l'arrêt")))
        assertTrue(BasicLogic.selfProtect("com.android.settings", listOf(BasicLogic.Node("KidGuard"), BasicLogic.Node("Désinstaller", clickable = true)),
            controls = listOf("Désinstaller", "Forcer l'arrêt")))
    }

    @Test fun deviceAdminDeactivate() {
        assertTrue(BasicLogic.selfProtect("com.android.settings", n("KidGuard", "Huỷ kích hoạt ứng dụng quản trị thiết bị này")))
        assertTrue(BasicLogic.selfProtect("com.android.settings", n("KidGuard", "Hủy kích hoạt")))
        assertTrue(BasicLogic.selfProtect("com.android.settings", n("KidGuard", "Deactivate this device admin app")))
    }

    @Test fun installerUninstallDialog() {
        assertTrue(BasicLogic.selfProtect("com.google.android.packageinstaller", n("Gỡ cài đặt ứng dụng này?", "KidGuard")))
        assertTrue(BasicLogic.selfProtect("com.android.packageinstaller", n("Do you want to uninstall this app?", "KidGuard", "Uninstall")))
    }

    @Test fun accessibilityDetailPage() {
        assertTrue(BasicLogic.selfProtect("com.android.settings", n("KidGuard", "Dùng KidGuard")))
        assertTrue(BasicLogic.selfProtect("com.android.settings", n("KidGuard", "KidGuard: cho bố mẹ xem màn hình và giúp con thao tác từ xa")))
        assertTrue(BasicLogic.selfProtect("com.android.settings", listOf(Node("KidGuard"), Node("Tắt", clickable = true))))
    }

    @Test fun oemAutostartSwitchListPasses() {
        // ColorOS "Startup manager" on Android 8: each row is a label + a switch whose text is "TẮT"/"BẬT"
        val rows = listOf(Node("Quản lý tự khởi động"), Node("KidGuard"), Node("TẮT", clickable = true, checkable = true), Node("Zalo"), Node("BẬT", clickable = true, checkable = true))
        assertFalse(BasicLogic.selfProtect("com.coloros.safecenter", rows))
        // a real "Tắt" button next to KidGuard still bounces
        assertTrue(BasicLogic.selfProtect("com.coloros.safecenter", listOf(Node("KidGuard"), Node("Tắt", clickable = true))))
    }

    @Test fun settingsAppListWithoutControlPasses() {
        assertFalse(BasicLogic.selfProtect("com.android.settings", n("Ứng dụng", "Chrome", "KidGuard", "Maps", "Zalo")))
        assertFalse(BasicLogic.selfProtect("com.android.settings", n("Trợ năng", "KidGuard", "Tắt")))                 // status text, not a button
        assertFalse(BasicLogic.selfProtect("com.android.settings", n("Truy cập dữ liệu sử dụng", "KidGuard", "Không được phép")))
    }

    @Test fun otherAppsPageWithControlsPasses() {
        assertFalse(BasicLogic.selfProtect("com.android.settings", n("Thông tin ứng dụng", "Chrome", "Gỡ cài đặt", "Buộc dừng")))
        assertFalse(BasicLogic.selfProtect("com.android.settings", n("KidGuard", "Cho phép", "Không cho phép")))        // permission dialog
    }

    @Test fun nonSettingsPackagesIgnored() {
        assertFalse(BasicLogic.selfProtect("com.chrome", n("KidGuard", "Gỡ cài đặt")))
        assertFalse(BasicLogic.selfProtect("dev.kidguard", n("KidGuard", "Gỡ cài đặt")))
    }

    @Test fun settingsPackageList() {
        for (p in listOf("com.android.settings", "com.coloros.safecenter", "com.oppo.safe", "com.miui.securitycenter", "com.samsung.android.settings.x",
            "com.android.packageinstaller", "com.google.android.packageinstaller", "com.android.permissioncontroller"))
            assertTrue(p, BasicLogic.isSettingsPkg(p))
        for (p in listOf("com.android.chrome", "dev.kidguard", "com.android.systemui", "com.zing.zalo"))
            assertFalse(p, BasicLogic.isSettingsPkg(p))
    }

    @Test fun appPermissionsPagesLocked() {
        assertTrue(BasicLogic.selfProtect("com.google.android.permissioncontroller", n("App permissions", "KidGuard", "Allowed", "Location", "Microphone")))
        assertTrue(BasicLogic.selfProtect("com.android.permissioncontroller", n("Quyền của ứng dụng", "KidGuard", "Đã cho phép", "Vị trí", "Micrô")))
        assertTrue(BasicLogic.selfProtect("com.android.settings", n("Permissions", "KidGuard", "Allowed", "Camera")))
        assertTrue(BasicLogic.selfProtect("com.android.settings", n("Quyền", "KidGuard", "Đã từ chối", "Vị trí")))
        assertTrue(BasicLogic.selfProtect("com.google.android.permissioncontroller", n("Location permission", "KidGuard", "Allow all the time", "Don't allow")))
        assertTrue(BasicLogic.selfProtect("com.google.android.permissioncontroller", n("Microphone permission", "KidGuard", "Allow only while using the app", "Don't allow")))
        assertTrue(BasicLogic.selfProtect("com.google.android.permissioncontroller", n("Quyền truy cập micrô", "KidGuard", "Luôn hỏi", "Không cho phép")))
        // Location permission page is allowed when locPerm is not yet granted (child tapping "Allow all the time")
        assertFalse(BasicLogic.selfProtect("com.google.android.permissioncontroller", n("Location permission", "KidGuard", "Allow all the time", "Don't allow"),
            locked = BasicLogic.ALL_LOCKED - "locPerm"))
        // One-tap runtime grant dialog passes
        assertFalse(BasicLogic.selfProtect("com.google.android.permissioncontroller", n("Allow KidGuard to access this device's location?", "While using the app", "Only this time", "Don't allow")))
    }

    @Test fun specialAccessAndBatteryLockedOnlyWhenGranted() {
        assertTrue(BasicLogic.selfProtect("com.android.settings", n("Usage access", "KidGuard", "Permit usage access")))
        assertTrue(BasicLogic.selfProtect("com.android.settings", n("Truy cập dữ liệu sử dụng", "KidGuard", "Cho phép theo dõi sử dụng")))
        assertFalse(BasicLogic.selfProtect("com.android.settings", n("Usage access", "KidGuard", "Permit usage access"), locked = BasicLogic.ALL_LOCKED - "usage"))

        assertTrue(BasicLogic.selfProtect("com.android.settings", n("Notification access", "KidGuard", "Allow notification access")))
        assertFalse(BasicLogic.selfProtect("com.android.settings", n("Notification access", "KidGuard", "Allow notification access"), locked = BasicLogic.ALL_LOCKED - "notif"))

        assertTrue(BasicLogic.selfProtect("com.android.settings", n("Display over other apps", "KidGuard", "Allow display over other apps")))
        assertTrue(BasicLogic.selfProtect("com.android.settings", n("Modify system settings", "KidGuard", "Allow modifying system settings")))
        assertTrue(BasicLogic.selfProtect("com.android.settings", n("Do Not Disturb access", "KidGuard", "Allow Do Not Disturb")))
        assertTrue(BasicLogic.selfProtect("com.android.settings", n("Install unknown apps", "KidGuard", "Allow from this source")))

        assertTrue(BasicLogic.selfProtect("com.android.settings", n("App battery usage", "KidGuard", "Unrestricted", "Optimized", "Restricted")))
        assertTrue(BasicLogic.selfProtect("com.android.settings", n("KidGuard", "Không hạn chế", "Tối ưu hoá", "Hạn chế")))
        assertFalse(BasicLogic.selfProtect("com.android.settings", n("App battery usage", "KidGuard", "Unrestricted", "Restricted"), locked = BasicLogic.ALL_LOCKED - "battery"))
    }

    @Test fun deviceAdminConfirmationAndListLocked() {
        assertTrue(BasicLogic.selfProtect("com.android.settings", n("KidGuard", "Your parent gets an alert. KidGuard stops protecting this phone.", "Cancel", "OK")))
        assertTrue(BasicLogic.selfProtect("com.android.settings", n("KidGuard", "Bố mẹ sẽ nhận được cảnh báo. KidGuard sẽ thôi bảo vệ máy này.", "Huỷ", "OK")))
        assertTrue(BasicLogic.selfProtect("com.android.settings", n("Device admin apps", "KidGuard", "Find My Device")))
        // Settings resource control strings stay active even when weak=false (LocNag active)
        assertTrue(BasicLogic.selfProtect("com.android.settings", listOf(Node("KidGuard"), Node("Deactivate this device admin app", clickable = true)),
            controls = listOf("Deactivate this device admin app"), weak = false))
    }

    @Test fun notificationSettingsLockedWhenGranted() {
        assertTrue(BasicLogic.selfProtect("com.android.settings", n("App notifications", "KidGuard", "All KidGuard notifications")))
        assertFalse(BasicLogic.selfProtect("com.android.settings", n("App notifications", "KidGuard", "All KidGuard notifications"),
            locked = BasicLogic.ALL_LOCKED - "notify"))
    }

    @Test fun systemUiKillAndNotifGutsBlocked() {
        assertTrue(BasicLogic.systemUiProtect("com.android.systemui", listOf(Node("Active apps"), Node("KidGuard"), Node("Stop", clickable = true))))
        assertTrue(BasicLogic.systemUiProtect("com.android.systemui", listOf(Node("Ứng dụng đang hoạt động"), Node("KidGuard"), Node("Dừng", clickable = true))))
        assertTrue(BasicLogic.systemUiProtect("com.android.systemui", listOf(Node("KidGuard")), fgsUi = true))
        assertTrue(BasicLogic.systemUiProtect("com.android.systemui", listOf(Node("KidGuard"), Node("Turn off notifications", clickable = true))))
        // Normal notification shade (even Ring notification with Stop button) must NOT be closed
        assertFalse(BasicLogic.systemUiProtect("com.android.systemui", listOf(Node("KidGuard"), Node("Find phone"), Node("Stop", clickable = true))))
        assertFalse(BasicLogic.systemUiProtect("com.android.chrome", listOf(Node("Active apps"), Node("KidGuard"), Node("Stop", clickable = true))))
    }
}
