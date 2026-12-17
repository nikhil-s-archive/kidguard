package dev.kidguard


/**
 * Basic mode (no Device Owner), pure part: no Android classes, unit-tested in BasicLogicTest.
 * [bounceReason]: should a window of [pkg] be sent HOME because the rules block it?
 * [selfProtect]: is this Settings-like window an attempt to uninstall / deactivate / stop KidGuard?
 */
object BasicLogic {
    /** Never bounced, whatever the rules say (our own screen, the phone's plumbing, calls). The caller adds Policy.protectedApps. */
    val NEVER = setOf("android", "com.android.systemui", "com.android.phone", "com.android.emergency", "com.android.server.telecom",
        "com.android.settings", "com.google.android.dialer", "com.android.dialer", "com.samsung.android.dialer", "com.samsung.android.incallui")

    /** The block reason for [pkg] when it must be bounced, else null. [blocked] is decide()'s result: package -> reason code. */
    fun bounceReason(pkg: String?, self: String, blocked: Map<String, String>, prot: Set<String>): String? {
        if (pkg == null || pkg == self || pkg in NEVER || pkg in prot) return null
        return blocked[pkg]
    }

    /** Child-facing text for decide()'s reason codes (unknown codes as they are). */
    fun reasonText(code: String, tr: Tr): String = when (code) {
        "blocked" -> tr.s(T.reason_blocked)
        "appLimit" -> tr.s(T.reason_app_limit)
        "groupHours" -> tr.s(T.reason_group_hours)
        "groupLimit" -> tr.s(T.reason_group_limit)
        "new" -> tr.s(T.reason_new)
        "paused" -> tr.s(T.reason_paused)
        "schedule" -> tr.s(T.reason_schedule)
        "bedtime" -> tr.s(T.reason_bedtime)
        "daily" -> tr.s(T.reason_daily)
        "settings" -> tr.s(T.reason_settings)
        else -> code
    }

    /** Windows we watch for uninstall / deactivate attempts: AOSP Settings, package installers, OEM security centers. */
    private val SETTINGS_EXACT = setOf(
        "com.android.settings", "com.google.android.packageinstaller", "com.android.packageinstaller",
        "com.google.android.permissioncontroller", "com.android.permissioncontroller",
        "com.miui.securitycenter", "com.miui.packageinstaller", "com.huawei.systemmanager", "com.hihonor.systemmanager",
        "com.vivo.permissionmanager", "com.iqoo.secure", "com.vivo.abe", "com.android.vending.packageinstaller",
        "com.sec.android.app.safetymanager", "com.sec.android.app.sysscope",
    )
    private val SETTINGS_PREFIX = listOf("com.coloros.", "com.oppo.", "com.realme.", "com.heytap.", "com.oneplus.", "com.android.settings.",
        "com.samsung.android.settings", "com.samsung.android.app.settings", "com.samsung.android.sm", "com.samsung.android.lool")

    fun isSettingsPkg(pkg: String): Boolean =
        pkg in SETTINGS_EXACT || SETTINGS_PREFIX.any { pkg.startsWith(it) } ||
            (pkg.startsWith("com.samsung.android.") && pkg.contains("settings"))

    /** One text node of the window; [clickable] = the node or a close ancestor is a button / switch.
     * [checkable] = the node itself is a switch / checkbox: its "TẮT"/"OFF" text (Android 8 switches) is a state, not a button. */
    class Node(val text: String, val clickable: Boolean = false, val checkable: Boolean = false)

    /** Buttons whose text starts like this: uninstall, deactivate admin, force stop, turn off the accessibility service. */
    private val STRONG_PREFIX = listOf(
        "gỡ cài đặt", "gỡ ứng dụng", "huỷ kích hoạt", "hủy kích hoạt", "tắt kích hoạt", "buộc dừng", "dừng ngay", "xoá ứng dụng", "xóa ứng dụng",
        "tắt quản trị", "gỡ quản trị", "huỷ quản trị", "hủy quản trị", "xoá quản trị", "xóa quản trị", "tắt quyền quản trị",
        "uninstall", "deactivate", "force stop", "force-stop", "turn off kidguard", "disable kidguard", "stop kidguard", "dừng kidguard", "tắt kidguard",
        "turn off gameboost", "disable gameboost", "stop gameboost", "dừng gameboost", "tắt gameboost",
        "remove active admin", "remove device admin", "remove and uninstall", "uninstall device admin",
        "dùng kidguard", "use kidguard", "sử dụng kidguard", "dùng dịch vụ", "use service", "sử dụng dịch vụ",
        "dùng gameboost", "use gameboost", "sử dụng gameboost",
        "kidguard shortcut", "lối tắt kidguard", "gameboost shortcut", "lối tắt gameboost",
    )
    /** Whole-text matches that are common words: counted as controls only when the node is clickable. */
    private val WEAK_CLICK = setOf("gỡ", "tắt", "dừng", "stop", "turn off", "off", "disable", "xoá", "xóa", "remove", "delete")
    /** Device admin screens & deactivation confirmation dialog phrases (any match alongside our app label protects it). */
    private val ADMIN_PAGE = listOf(
        "device admin", "device administrator", "quản trị thiết bị", "quản trị viên thiết bị",
        "admin app", "ứng dụng quản trị", "stops protecting this phone", "thôi bảo vệ máy này",
    )
    /** Our accessibility service description (res acc_desc, each language), shown on its detail page where the child can switch it off. */
    private val ACC_DESC = listOf("cho bố mẹ xem màn hình", "lets parents see the screen")

    /** Permission / special-access categories that [selfProtect] can lock once granted. */
    val ALL_LOCKED = setOf("perms", "locPerm", "usage", "notif", "overlay", "writeSettings", "dnd", "install", "battery", "notify")

    private val SYSTEMUI_PKGS = setOf("com.android.systemui", "miui.systemui.plugin")
    private val FGS_HEADER = listOf(
        "active apps", "apps are active", "app is active", "running in background", "background apps",
        "ứng dụng đang hoạt động", "ứng dụng đang chạy", "đang chạy nền",
    )
    private val FGS_STOP = setOf("stop", "dừng", "force stop", "buộc dừng", "end", "kết thúc", "kill", "close", "đóng")
    private val SYSUI_NOTIF_GUTS = listOf(
        "turn off notifications", "tắt thông báo", "notification settings", "cài đặt thông báo",
        "more settings", "cài đặt khác", "app info", "thông tin ứng dụng",
    )
    private val NOTIFY_PAGE = listOf(
        "all kidguard notifications", "tất cả thông báo của kidguard",
        "all gameboost notifications", "tất cả thông báo của gameboost",
        "allow notifications", "cho phép thông báo",
        "show notifications", "hiển thị thông báo", "app notifications", "thông báo ứng dụng",
    )

    private val PERM_SUMMARY = listOf("app permissions", "quyền của ứng dụng", "all permissions", "tất cả quyền", "quản lý quyền")
    private val PERM_TITLE = listOf("permissions", "quyền")
    private val PERM_STATE = listOf("allowed", "đã cho phép", "not allowed", "không được phép", "denied", "đã từ chối", "no permissions", "không có quyền")
    private val PERM_DETAIL = listOf(
        "allow all the time", "luôn cho phép", "allow only while using the app", "chỉ cho phép khi dùng ứng dụng",
        "ask every time", "luôn hỏi",
        "pause app activity if unused", "tạm dừng hoạt động của ứng dụng nếu không sử dụng",
        "remove permissions if app isn't used", "xóa quyền nếu không sử dụng ứng dụng",
        "location access for this app", "quyền truy cập vị trí cho ứng dụng này",
        "microphone access for this app", "quyền truy cập micrô cho ứng dụng này",
        "camera access for this app", "quyền truy cập máy ảnh cho ứng dụng này",
    )
    private val LOC_WORDS = listOf("location", "vị trí")
    private val SPECIAL_LOCKS: List<Pair<String, List<String>>> = listOf(
        "usage" to listOf("permit usage access", "allow usage tracking", "cho phép theo dõi sử dụng", "cho phép truy cập dữ liệu sử dụng"),
        "notif" to listOf("allow notification access", "cho phép truy cập thông báo"),
        "overlay" to listOf("allow display over other apps", "cho phép hiển thị trên các ứng dụng khác", "allow appear on top", "cho phép xuất hiện trên cùng"),
        "writeSettings" to listOf("allow modifying system settings", "cho phép sửa đổi cài đặt hệ thống", "cho phép thay đổi cài đặt hệ thống"),
        "dnd" to listOf("allow do not disturb", "cho phép không làm phiền"),
        "install" to listOf("allow from this source", "cho phép từ nguồn này"),
        "battery" to listOf("app battery usage", "mức sử dụng pin của ứng dụng", "battery optimization", "tối ưu hóa pin", "tối ưu hoá pin", "background restriction", "hạn chế chạy nền"),
    )

    private fun norm(s: String) = Text.norm(s)

    // PlaybackState.STATE_PLAYING / STATE_BUFFERING (plain ints: this file stays Android-free)
    private const val ST_PLAYING = 3
    private const val ST_BUFFERING = 6

    /** A media session must be paused after a bounce: it belongs to the bounced package and plays (or is about to). */
    fun shouldPause(sessionPkg: String?, state: Int, bounced: String): Boolean =
        sessionPkg != null && sessionPkg == bounced && (state == ST_PLAYING || state == ST_BUFFERING)

    /** [write]: put the setting back to 1 (only when we may); [log]: the child just switched it off (1 -> 0), tell the parent once. */
    class ClockFix(val write: Boolean, val log: Boolean)

    /** Automatic date & time / time zone in basic mode. [now] = the setting (-1 unreadable), [prev] = last seen (-1 unknown). */
    fun clockFix(now: Int, prev: Int, canWrite: Boolean): ClockFix =
        if (now != 0) ClockFix(false, false) else ClockFix(canWrite, prev == 1)

    private val DT_AUTO = listOf("tự động đặt thời gian", "đặt thời gian tự động", "ngày giờ tự động", "ngày và giờ tự động", "múi giờ tự động",
        "set time automatically", "automatic date & time", "automatic date and time", "automatic time zone", "set automatically")
    private val DT_MANUAL = listOf("đặt ngày", "đặt giờ", "đặt thời gian", "set date", "set time")

    /** The Settings page that sets the clock: the "automatic date & time" switch next to "set date" / "set time" rows
     * (the main Settings list has a lone "Date & time" row, which does not match). */
    fun isDateTimePage(pkg: String, nodes: List<Node>): Boolean {
        if (!isSettingsPkg(pkg)) return false
        val ts = nodes.map { norm(it.text) }
        return ts.any { t -> DT_AUTO.any { t.contains(it) } } && ts.any { t -> DT_MANUAL.any { t == it || t.startsWith(it) } }
    }

    /**
     * True when a window of [pkg] names KidGuard (one of [labels]) AND offers a destructive control.
     * An app list that merely shows "KidGuard" has no such control and passes. KidGuard's own windows are never passed in.
     * The name is matched whole ([names]): "KidGuard Home" / "KidGuard Pro" are other apps (a substring match closed the
     * Home flavor's app info, so the owner could not uninstall it). [controls]: the Settings app's own button texts in the
     * phone's language (Acc reads uninstall_text, force_stop... from its resources), on top of the vi/en lists.
     */
    fun selfProtect(
        pkg: String,
        nodes: List<Node>,
        labels: Collection<String> = listOf("KidGuard"),
        controls: Collection<String> = emptyList(),
        weak: Boolean = true,
        locked: Set<String> = ALL_LOCKED,
    ): Boolean {
        if (!isSettingsPkg(pkg)) return false
        val ls = labels.map { norm(it) }.filter { it.isNotEmpty() }
        val cs = controls.map { norm(it) }.filter { it.length >= 3 }
        var mentions = false; var control = false
        var permSummary = false; var permTitle = false; var permState = false; var permDetail = false; var locPage = false
        var batteryUnrestricted = false; var batteryRestricted = false
        for (n in nodes) {
            val t = norm(n.text)
            if (t.isEmpty()) continue
            if (ls.any { names(t, it) }) mentions = true
            if (STRONG_PREFIX.any { t.startsWith(it) } || ACC_DESC.any { t.contains(it) } || ADMIN_PAGE.any { t.contains(it) } ||
                (n.clickable && !n.checkable && ((weak && t in WEAK_CLICK) || cs.any { c -> t == c || t.startsWith(c) }))) control = true
            if ("notify" in locked && NOTIFY_PAGE.any { t.contains(it) }) control = true
            if ("perms" in locked) {
                if (PERM_SUMMARY.any { t == it || t.startsWith(it) }) permSummary = true
                if (PERM_TITLE.any { t == it }) permTitle = true
                if (PERM_STATE.any { t == it || t.startsWith(it) }) permState = true
                if (PERM_DETAIL.any { t.contains(it) }) permDetail = true
                if (LOC_WORDS.any { t.contains(it) }) locPage = true
            }
            for ((key, phrases) in SPECIAL_LOCKS) {
                if (key in locked && phrases.any { t.contains(it) }) control = true
            }
            if ("battery" in locked) {
                if (t == "unrestricted" || t == "không hạn chế") batteryUnrestricted = true
                if (t == "restricted" || t == "hạn chế") batteryRestricted = true
            }
            if (mentions && (control || permSummary || (permTitle && permState) || (permDetail && (!locPage || "locPerm" in locked)) || (batteryUnrestricted && batteryRestricted))) return true
        }
        return false
    }

    /**
     * True when a SystemUI / notification-center panel is trying to stop KidGuard (Android 13+ Active Apps / FGS
     * manager) or open notification-disable / app-info controls for KidGuard, without matching normal notifications.
     */
    fun systemUiProtect(
        pkg: String,
        nodes: List<Node>,
        labels: Collection<String> = listOf("KidGuard"),
        fgsUi: Boolean = false,
        controls: Collection<String> = emptyList(),
    ): Boolean {
        if (pkg !in SYSTEMUI_PKGS) return false
        val ls = labels.map { norm(it) }.filter { it.isNotEmpty() }
        val cs = controls.map { norm(it) }.filter { it.length >= 2 }
        var mentions = false; var fgsHeader = false; var stopBtn = false; var guts = false
        for (n in nodes) {
            val t = norm(n.text)
            if (t.isEmpty()) continue
            if (ls.any { names(t, it) }) mentions = true
            if (FGS_HEADER.any { t.contains(it) }) fgsHeader = true
            if (SYSUI_NOTIF_GUTS.any { t.contains(it) }) guts = true
            if (n.clickable && !n.checkable && (t in FGS_STOP || cs.any { c -> t == c || t.startsWith(c) })) stopBtn = true
            if (mentions && (fgsUi || guts || (fgsHeader && stopBtn))) return true
        }
        return false
    }

    /** [t] names the app [label] as a whole: not glued to a letter before it, and nothing but punctuation / the end after it
     *  ("gỡ “kidguard”?", "stop kidguard?" yes; "kidguard home", "mykidguard" no). */
    fun names(t: String, label: String): Boolean {
        var i = t.indexOf(label)
        while (i >= 0) {
            val before = if (i == 0) ' ' else t[i - 1]
            val after = t.substring(i + label.length).trimStart()
            if (!before.isLetterOrDigit() && (after.isEmpty() || !after[0].isLetterOrDigit())) return true
            i = t.indexOf(label, i + 1)
        }
        return false
    }
}
