package dev.kidguard

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Accessibility side: live screen, remote input, instant app-switch events. See docs/protocol.md. */
class Acc : AccessibilityService() {
    override fun getResources(): android.content.res.Resources = Lang.res(baseContext) ?: super.getResources()   // in-app language (Android 8-12)
    private var lastPkg: String? = null
    private var lastPoke = 0L

    /** Screen on / unlock: bring Guard back if it was stopped while this service lives (Guard.start is a no-op after release). */
    private val wakeUp = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: android.content.Intent) {
            if (i.action != android.content.Intent.ACTION_SCREEN_OFF && Guard.running == null) Guard.start(c)
            runCatching { NavGest.sync(c, null) }   // strips off on the lock screen, back after unlock
            stickySync()   // sticky notes: hidden on the lock screen, back after unlock
        }
    }

    // The system rebinds an enabled accessibility service after its process was killed or crashed (not after a real
    // force-stop): that is the first code of ours to run again, so restart Guard + its watchdog alarm here.
    override fun onServiceConnected() {
        running = this; lastError = ""; invalidateMode()
        runCatching { Guard.start(this); Watchdog.schedule(this); LauncherSafe.syncAppIcon(this) }
        NavGest.stripsFailed = false
        sticky = Sticky(this); stickySync()
        runCatching { NavGest.sync(this, null) }   // own gestures + hidden 3-button bar (Xiaomi, switch on): only from here on
        runCatching { registerReceiver(wakeUp, android.content.IntentFilter(android.content.Intent.ACTION_SCREEN_ON).apply { addAction(android.content.Intent.ACTION_USER_PRESENT); addAction(android.content.Intent.ACTION_SCREEN_OFF) }) }
        // back on (after a bank pause, a restart): no window event comes for the app already in front, so check it now
        main.postDelayed({ runCatching { rootInActiveWindow?.packageName?.toString()?.let { if (it != packageName) basicGuard(it) } } }, 600)
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {
        if (e == null) return
        SuspendHint.onEvent(this, e)
        RefuseHint.onEvent(this, e)
        PermMon.onEvent(this, e)   // setup: outline "Disable permission monitoring" in Developer options (ColorOS)
        val evPkg = e.packageName?.toString()
        if (LauncherSafe.shadeBlocked && (e.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED || evPkg in SHADE_PKGS)) {
            main.removeCallbacks(shadeCheck); main.post(shadeCheck)
        }
        if (e.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED || evPkg in SHADE_PKGS) {
            if (e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || e.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
                main.removeCallbacks(sysUiCheck); checkSystemUi()
            } else if (e.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - lastSysUiScan >= 150) { lastSysUiScan = now; main.removeCallbacks(sysUiCheck); main.postDelayed(sysUiCheck, 40) }
            }
        }
        if (e.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            if (strips?.shown == true) { main.removeCallbacks(barCheck); main.postDelayed(barCheck, 150) }
            if (basicOn()) checkVisibleBlocked()   // split-screen or PiP window must not evade blocks
        }
        if (e.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            val pkg = evPkg
            if (pkg != null && pkg != packageName && protectOn() && BasicLogic.isSettingsPkg(pkg)) {
                val now = android.os.SystemClock.elapsedRealtime()
                if (Admin.disableRequestedRecently() || now - lastContentScan >= 150) {
                    lastContentScan = now
                    scanPkg = pkg
                    main.removeCallbacks(scan1)
                    if (Admin.disableRequestedRecently()) scan() else main.postDelayed(scan1, 40)
                }
            }
            return
        }
        if (e.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = evPkg ?: return
        strips?.front(pkg)   // own gestures: full-screen mode for games
        // a bank app that refuses accessibility services came up without our launcher (Recents, a link): step aside now
        if (pkg in Store.of(this).rules.accPause && AccPause.pauseLate(this, pkg)) return
        // an app that refuses a VPN (accessibility may stay on): VPN off, and restart it once if it already saw the tunnel
        // an app that refuses debugging only (accessibility stays on): debugging off, restarted once adbd is down
        if (Store.of(this).rules.let { pkg in it.devPause || pkg in it.tcpPause } && DevOpts.pause(this, pkg)) {
            if (pkg in Store.of(this).rules.vpnPause) VpnPause.pause(this, pkg)
            AccPause.relaunch(this, pkg); return
        }
        if (pkg in Store.of(this).rules.vpnPause && VpnPause.pause(this, pkg)) { AccPause.relaunch(this, pkg); return }
        if (pkg != packageName) basicGuard(pkg, e.className?.toString())
        if (TaskLogic.dropTasks(pkg, e.className?.toString(), packageName, homes())) dropTasks()
        if (pkg == lastPkg) return
        lastPkg = pkg
        val wait = 1000 - (System.currentTimeMillis() - lastPoke)
        if (wait > 0) {
            // inside the throttle window: poke once more when it ends so the last app is never missed
            main.removeCallbacks(trail)
            main.postDelayed(trail, wait + 20)
        } else pokeNow()
    }

    /**
     * Rule launcher.shade: the system quick settings (control center) opened -> close it; the notification shade alone
     * stays. Found by its window: a tall SystemUI window showing quick_settings_panel (AOSP, ColorOS: measured), or
     * HyperOS's control center plugin window. Not on the lock screen.
     * Checked again 0.3 s later: a finger still pulling can re-open it.
     */
    private var shadeTries = 0
    private val shadeCheck = Runnable { shadeTries = 0; closeShade() }
    private fun closeShade() {
        if (!LauncherSafe.shadeBlocked) return
        if (runCatching { getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true }.getOrDefault(true)) return
        if (!shadeOpen()) return
        val ok = if (Build.VERSION.SDK_INT >= 31) performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE) else performGlobalAction(GLOBAL_ACTION_BACK)
        android.util.Log.i("KidGuard", "shade closed ok=$ok")
        if (++shadeTries < 4) main.postDelayed({ closeShade() }, 300)
    }

    private fun shadeOpen(): Boolean = runCatching {
        val h = resources.displayMetrics.heightPixels
        val b = Rect()
        windows.any { w ->
            if (w.type != android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM) return@any false
            w.getBoundsInScreen(b)
            if (b.height() < h / 2) return@any false
            val root = w.root ?: return@any false
            val pkg = root.packageName?.toString() ?: return@any false
            when (pkg) {
                "com.android.systemui" -> SHADE_IDS.any { id -> root.findAccessibilityNodeInfosByViewId("$pkg:id/$id").any { it.isVisibleToUser } }
                in SHADE_PKGS -> true   // OEM control-center plugins: their whole window is the panel
                else -> false
            }
        }
    }.getOrDefault(false)

    private var homeActSet: Set<String>? = null
    /** "pkg/cls" of every real HOME activity (Settings' FallbackHome left out). */
    private fun homeActs(): Set<String> = homeActSet ?: runCatching {
        packageManager.queryIntentActivities(android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME), 0)
            .filter { !it.activityInfo.name.endsWith("FallbackHome") && !BasicLogic.isSettingsPkg(it.activityInfo.packageName) }
            .map { it.activityInfo.packageName + "/" + it.activityInfo.name }.toSet()
    }.getOrDefault(emptySet()).also { homeActSet = it }

    /** Start OUR launcher explicitly (a plain HOME intent would open the other default). */
    private fun openOurHome() {
        runCatching { startActivity(android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME)
            .setComponent(LauncherSafe.comp(this)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { performGlobalAction(GLOBAL_ACTION_HOME) }
    }

    private var homeSet: Set<String>? = null
    private fun homes(): Set<String> = homeSet ?: runCatching {
        packageManager.queryIntentActivities(android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME), 0)
            .map { it.activityInfo.packageName to it.activityInfo.name }.let { TaskLogic.homes(it, BasicLogic::isSettingsPkg) }
    }.getOrDefault(emptySet()).also { homeSet = it }

    /**
     * The child went Home or opened Recents: finish every KidGuard task so Recents has no KidGuard card. Recents still
     * shows the front-most task even with excludeFromRecents, and on ColorOS swiping that card is a real force-stop
     * (com.coloros.athena): Guard dies, alarms go, and Android drops our accessibility service from the enabled list.
     * The kid launcher's own task (HomeActivity, the HOME screen) is kept.
     */
    private fun dropTasks() {
        val am = getSystemService(android.app.ActivityManager::class.java) ?: return
        // never our own launcher's task: it IS the home screen, finishing it rebuilt the whole home on every return (slow phones lagged)
        runCatching { am.appTasks.forEach { t -> runCatching { if (t.taskInfo.baseIntent.component?.className != HomeActivity::class.java.name) t.finishAndRemoveTask() } } }
    }

    /** Basic mode + Device Owner: bounce blocked apps (basic only) and Settings pages that would remove KidGuard or turn off permissions. */
    private fun basicGuard(pkg: String, cls: String? = null) {
        val basic = basicOn()
        if (basic) {
            val reason = BasicLogic.bounceReason(pkg, packageName, blocked, prot)
            if (reason != null) { bounceApp(this, pkg, reason); return }
            // home lock without Device Owner: another launcher came up -> ours (not Recents: only a real HOME activity counts)
            if (LauncherLock.on && LauncherLockLogic.otherHome(pkg, cls, packageName, homeActs())) { openOurHome(); return }
        }
        if (!basic && !protectOn()) return
        if (BasicLogic.isSettingsPkg(pkg) || (basic && LauncherLock.on && LauncherLockLogic.isChooser(pkg, cls))) {
            scanCls = cls
            main.removeCallbacks(scan1); main.removeCallbacks(scan2); main.removeCallbacks(scan3)
            scanPkg = pkg
            if (cls?.contains("DeviceAdmin", ignoreCase = true) == true && Store.of(this).everPaired &&
                !CmdGate.selfOpen(Store.of(this).selfOpenUntil, System.currentTimeMillis())) {
                closeProtected()
                logProtect(R.string.log_acc_settings, "page", R.string.ev_tamper_page)
                return
            }
            scan()
            main.postDelayed(scan1, 150); main.postDelayed(scan2, 500); main.postDelayed(scan3, 1200)
        }
    }

    private var scanPkg = ""
    private var scanCls: String? = null
    private var lastContentScan = 0L
    private var lastSysUiScan = 0L
    private val scan1 = Runnable { scan() }
    private val scan2 = Runnable { scan() }
    private val scan3 = Runnable { scan() }
    private val sysUiCheck = Runnable { checkSystemUi() }
    private var lastProtectLog = 0L

    /** Our names to protect: KidGuard, plus "KidGuard Home" while it is the phone's HOME (then it is the kid's launcher). */
    private fun ourNames(): List<String> {
        val own = runCatching { applicationInfo.loadLabel(packageManager).toString() }.getOrDefault("KidGuard")
        val home = runCatching {
            packageManager.resolveActivity(android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME),
                android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        }.getOrNull()
        return listOfNotNull("KidGuard", own, getString(R.string.home_app).takeIf { home == "dev.kidguard.home" }).distinct()
    }

    /** Dismisses any active dialog/page cleanly (Back closes confirmation dialogs on Settings' backstack, then Home). */
    private fun closeProtected() {
        performGlobalAction(GLOBAL_ACTION_BACK)
        performGlobalAction(GLOBAL_ACTION_HOME)
    }

    /** Called by [Admin.onDisableRequested]: dismiss dialog + Home now and again shortly (confirm dialog comes up after reply). */
    fun leaveProtectedPage() {
        main.post { closeProtected() }
        main.postDelayed({ closeProtected() }, 200)
        main.postDelayed({ performGlobalAction(GLOBAL_ACTION_HOME) }, 600)
    }

    private fun logProtect(logRes: Int, tamperKey: String? = null, tamperRes: Int = 0) {
        val now = System.currentTimeMillis()
        if (now - lastProtectLog <= 30_000) return
        lastProtectLog = now
        runCatching {
            Store.of(this).log(logRes)
            if (tamperKey != null && tamperRes != 0) { Store.of(this).tamper(tamperKey, tamperRes); Guard.running?.kick() }
        }
    }

    private val ctlCache = HashMap<String, List<String>>()
    /** The destructive buttons as [pkg] itself words them in the phone's language (AOSP Settings / PackageInstaller string
     *  names; OEM apps without them fall back to BasicLogic's vi/en lists). Cached per package + locale. */
    private fun controlsOf(pkg: String): List<String> = ctlCache.getOrPut(pkg + "|" + resources.configuration.locales[0]) {
        runCatching {
            val r = packageManager.getResourcesForApplication(pkg)
            CONTROL_IDS.mapNotNull { n -> r.getIdentifier(n, "string", pkg).takeIf { it != 0 }?.let { id -> runCatching { r.getString(id) }.getOrNull() } }
        }.getOrDefault(emptyList())
    }

    private fun lockedPerms(): Set<String> = buildSet {
        add("perms")
        if (Basic.locationOk(this@Acc)) add("locPerm")
        if (Usage.granted(this@Acc)) add("usage")
        if (NotifDots.granted(this@Acc, fresh = true)) add("notif")
        if (Settings.canDrawOverlays(this@Acc)) add("overlay")
        if (Settings.System.canWrite(this@Acc)) add("writeSettings")
        if (runCatching { getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted }.getOrDefault(false)) add("dnd")
        if (runCatching { packageManager.canRequestPackageInstalls() }.getOrDefault(false)) add("install")
        if (Basic.batteryOk(this@Acc)) add("battery")
        if (Basic.notifyOk(this@Acc)) add("notify")
    }

    /** Closes SystemUI's Active Apps / FGS Manager or notification long-press guts when KidGuard is targeted. */
    private fun checkSystemUi() {
        if (!protectOn()) return
        val s = Store.of(this)
        if (!s.everPaired || CmdGate.selfOpen(s.selfOpenUntil, System.currentTimeMillis())) return
        val labels = ourNames()
        val roots = buildList {
            runCatching { windows.forEach { w -> w.root?.let { r -> if (r.packageName?.toString() in SHADE_PKGS) add(r) } } }
            runCatching { rootInActiveWindow?.let { r -> if (r.packageName?.toString() in SHADE_PKGS && none { it === r }) add(r) } }
        }
        for (root in roots) {
            val pkg = root.packageName?.toString() ?: continue
            val fgsUi = FGS_IDS.any { id -> runCatching { root.findAccessibilityNodeInfosByViewId("$pkg:id/$id").any { it.isVisibleToUser } }.getOrDefault(false) }
            val nodes = collectNodes(root, 400)
            if (BasicLogic.systemUiProtect(pkg, nodes, labels, fgsUi, controlsOf(pkg))) {
                dismissSystemUi()
                logProtect(R.string.log_acc_settings, "page", R.string.ev_tamper_page)
                return
            }
        }
    }

    private fun dismissSystemUi() {
        if (Build.VERSION.SDK_INT >= 31) performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
        closeProtected()
        main.postDelayed({
            if (Build.VERSION.SDK_INT >= 31) performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
            performGlobalAction(GLOBAL_ACTION_HOME)
        }, 200)
    }

    private fun scan() {
        val basic = basicOn()
        if (!basic && !protectOn()) return
        // nothing to protect before a parent pairs, and setup itself happens on these Settings pages (accessibility detail, autostart…)
        val s = Store.of(this)
        if (!s.everPaired) return
        val roots = buildList {
            runCatching { rootInActiveWindow?.let { add(it) } }
            runCatching { windows.forEach { w -> w.root?.let { r -> if (none { it == r } && BasicLogic.isSettingsPkg(r.packageName?.toString() ?: "")) add(r) } } }
        }
        val labels = ourNames()
        val selfOpen = CmdGate.selfOpen(s.selfOpenUntil, System.currentTimeMillis())
        for (root in roots) {
            val pkg = root.packageName?.toString() ?: continue
            if (!(BasicLogic.isSettingsPkg(pkg) || (basic && LauncherLock.on && LauncherLockLogic.isChooser(pkg, scanCls)))) continue
            val nodes = collectNodes(root, 600)
            if (basic && LauncherLock.on && LauncherLockLogic.homePicker(pkg, scanCls, nodes.map { it.text }, BasicLogic::isSettingsPkg)) {
                openOurHome()
                logProtect(R.string.log_acc_home)
                return
            } else if (basic && BasicLogic.isDateTimePage(pkg, nodes)) {
                closeProtected()
                logProtect(R.string.log_acc_clock, "clock", R.string.ev_tamper_clock)
                return
            } else if (!selfOpen && (Admin.disableRequestedRecently() || BasicLogic.selfProtect(pkg, nodes, labels, controlsOf(pkg), weak = true, locked = lockedPerms()))) {
                closeProtected()
                main.postDelayed({ performGlobalAction(GLOBAL_ACTION_HOME) }, 200)
                logProtect(R.string.log_acc_settings, "page", R.string.ev_tamper_page)
                return
            }
        }
    }

    /** Breadth-first text of the window, at most [budget] nodes (so a huge list never stalls the service). */
    private fun collectNodes(root: AccessibilityNodeInfo, budget: Int): List<BasicLogic.Node> {
        val out = ArrayList<BasicLogic.Node>()
        val q = ArrayDeque<Pair<AccessibilityNodeInfo, Boolean>>()
        q.add(root to false)
        var seen = 0
        while (q.isNotEmpty() && seen < budget) {
            val (n, parentClickable) = q.removeFirst(); seen++
            val click = n.isClickable || parentClickable
            n.text?.toString()?.takeIf { it.isNotBlank() }?.let { out += BasicLogic.Node(it, click, n.isCheckable) }
            n.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let { out += BasicLogic.Node(it, click, n.isCheckable) }
            for (i in 0 until n.childCount) n.getChild(i)?.let { q.add(it to click) }
        }
        return out
    }

    private val trail = Runnable { pokeNow() }
    private fun pokeNow() { lastPoke = System.currentTimeMillis(); runCatching { Guard.poke(this) } }

    override fun onInterrupt() {}   // only "stop speaking feedback": the service keeps running (drop() handles a real stop)

    private var strips: NavGest.Strips? = null
    private var sticky: Sticky? = null
    /** Sticky notes: make the windows match the list (any thread). */
    fun stickySync() { main.post { runCatching { sticky?.sync() } } }
    /** Sticky notes: every window off now (release). */
    fun stickyOff() { main.post { runCatching { sticky?.hideAll() } } }
    /** Own gestures, full-screen mode: is the status bar window still on screen? (second signal next to the strip's insets) */
    private var barGone = false
    private val barCheck: Runnable = Runnable {
        val st = strips ?: return@Runnable
        val w = resources.displayMetrics.widthPixels; val h = resources.displayMetrics.heightPixels
        val b = Rect()
        val bar = runCatching {
            windows.any { win ->
                win.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM && run { win.getBoundsInScreen(b); b.top <= 0 && b.height() in 1..h / 12 && b.width() >= w * 9 / 10 }
            }
        }.getOrNull() ?: return@Runnable
        // gone = gone twice, 0.4 s apart (switching apps drops it for a moment); back = at once
        if (!bar && !barGone) { barGone = true; main.removeCallbacks(barAgain); main.postDelayed(barAgain, 400); return@Runnable }
        if (bar) barGone = false
        st.barWindow(bar)
    }
    private val barAgain: Runnable = Runnable { main.removeCallbacks(barCheck); barCheck.run(); barGone = false }
    val stripsShown: Boolean get() = strips?.shown == true
    /** Own gesture strips on / off (NavGest.sync), any thread. */
    fun navStrips(on: Boolean) {
        main.post {
            if (on && running === this && !NavGest.stripsFailed) {
                val fresh = strips?.shown != true
                if (strips == null) strips = NavGest.Strips(this)
                if (strips?.show() != true) navFail()   // overlay refused: never leave the bar hidden without our gestures
                // after layout: a strip bigger than asked would cover the screen and eat every touch (stuck phone) -> off
                else { main.postDelayed(barCheck, 300); if (fresh)  main.postDelayed({ val st = strips; if (st != null && st.shown && !st.sane()) navFail() }, 400) }
            } else if (!on || running !== this) { strips?.hide(); strips = null }
        }
    }
    private fun navFail() {
        android.util.Log.w("kgNav", "strips off")
        strips?.hide(); strips = null; NavGest.stripsFailed = true
        val app = applicationContext
        Thread({ runCatching { NavGest.restore(app) } }, "nav-restore").start()
    }
    override fun onConfigurationChanged(c: android.content.res.Configuration) {
        super.onConfigurationChanged(c)
        runCatching { sticky?.relayout() }
        if (strips?.shown == true) { strips?.hide(); if (strips?.show() != true) strips = null else { main.removeCallbacks(barCheck); main.postDelayed(barCheck, 300) } }   // rotation: new screen size; hide() forgot the bar state
        strips?.rotated(c.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE)   // full-screen mode: landscape only
    }

    /** Find-my-phone ring: a volume key stops it (and is eaten). Every other key passes straight through. */
    override fun onKeyEvent(e: android.view.KeyEvent): Boolean {
        if (!Ring.active || (e.keyCode != android.view.KeyEvent.KEYCODE_VOLUME_UP && e.keyCode != android.view.KeyEvent.KEYCODE_VOLUME_DOWN)) return false
        if (e.action == android.view.KeyEvent.ACTION_UP) { runCatching { Store.of(this).log(R.string.log_ring_stopped) }; Ring.stop(this) }
        return true
    }
    override fun onUnbind(intent: android.content.Intent?): Boolean { drop(); return super.onUnbind(intent) }
    override fun onDestroy() { drop(); super.onDestroy() }
    private fun drop() { runCatching { strips?.hide(); strips = null }; runCatching { sticky?.hideAll(); sticky = null }; runCatching { unregisterReceiver(wakeUp) }; main.removeCallbacks(trail); main.removeCallbacks(barCheck); main.removeCallbacks(barAgain); main.removeCallbacks(scan1); main.removeCallbacks(scan2); main.removeCallbacks(scan3); main.removeCallbacks(sysUiCheck); if (running === this) running = null; lastError = "acc off"; hideNotice(); runCatching { NavGest.restore(applicationContext) } }

    companion object {
        /** AOSP string names of the uninstall / stop / deactivate buttons (Settings, PackageInstaller, SettingsLib, SystemUI). */
        private val CONTROL_IDS = listOf("uninstall_text", "uninstall_all_users_text", "force_stop", "disable_text", "remove_device_admin",
            "remove_and_uninstall_device_admin", "uninstall_device_admin", "accessibility_service_disable_warning_title", "accessibility_dialog_button_deny",
            "fgs_manager_app_item_stop_button_label")
        private val FGS_IDS = listOf("fgs_manager_app_item_stop_button", "fgs_manager_recycler", "fgs_manager_dialog_title")
        @Volatile var running: Acc? = null
        @Volatile var lastError: String = "acc off"
        /** Basic mode: what the rules block right now (package -> reason code), set by Guard each tick; empty in owner mode. */
        @Volatile var blocked: Map<String, String> = emptyMap()
        @Volatile var prot: Set<String> = emptySet()
        private var basicAt = 0L
        private var basicVal = false
        private var ownerVal = false

        fun invalidateMode() { basicAt = 0L }

        /** [Basic.enforcing] cached for 3 s (window events come in bursts). */
        fun basicOn(): Boolean {
            val ctx = running ?: return false
            val now = System.currentTimeMillis()
            if (now - basicAt > 3_000) {
                basicAt = now
                basicVal = Basic.enforcing(ctx)
                ownerVal = Policy.isOwner(ctx) && !Store.of(ctx).released
            }
            return basicVal
        }

        /** True in basic mode or Device Owner mode (when not released): Settings / permission pages are protected. */
        fun protectOn(): Boolean { basicOn(); return basicVal || ownerVal }

        /** Silently send the child HOME and pause media when a blocked app opens. Used by window events and the guard tick. */
        fun bounceApp(ctx: Context, pkg: String, code: String) {
            val a = running
            if (a?.performGlobalAction(GLOBAL_ACTION_HOME) != true) runCatching {
                ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            // the app's audio would play on behind the home screen
            BasicMedia.pauseOf(ctx, pkg)
        }

        private const val CH = "kg_watch"
        private const val NID = 7301
        private val main = Handler(Looper.getMainLooper())
        // the shade's windows: AOSP / ColorOS / One UI SystemUI, and HyperOS / MIUI's control center plugin (unverified)
        private val SHADE_PKGS = setOf("com.android.systemui", "miui.systemui.plugin")
        // only the expanded quick settings: the notification shade alone shows quick_qs_panel (one row), kept usable
        private val SHADE_IDS = listOf("quick_settings_panel")
        private val exec = Executors.newSingleThreadExecutor()
        private val lock = Any()
        private var lastFrame: Frame? = null
        private var lastFrameAt = 0L
        private var lastFrameKey = ""
        private var lastRawHash = 0L
        private var scaledBmp: Bitmap? = null
        private var rowBuf = IntArray(0)
        private val scalePaint = Paint(Paint.FILTER_BITMAP_FLAG)

        /** Visible application package names across split-screen / PiP windows right now. */
        fun visiblePkgs(): Set<String> {
            val svc = running ?: return emptySet()
            return runCatching {
                buildSet {
                    svc.windows.forEach { w ->
                        if (w.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION)
                            w.root?.packageName?.toString()?.let { add(it) }
                    }
                    svc.rootInActiveWindow?.packageName?.toString()?.let { add(it) }
                }
            }.getOrDefault(emptySet())
        }

        private fun checkVisibleBlocked() {
            val svc = running ?: return
            for (pkg in visiblePkgs()) {
                if (pkg == svc.packageName) continue
                BasicLogic.bounceReason(pkg, svc.packageName, blocked, prot)?.let {
                    bounceApp(svc, pkg, it); return
                }
            }
        }
        private var lastCapture = 0L
        private var viewing = false
        private var controlled = false
        private var lastReEnableLog = 0L
        private var lastRebindLog = 0L
        private var misses = 0
        private var rebind = false
        private val hide = Runnable { hideNotice() }

        /** Enabled in Settings and connected right now. */
        fun isOn(ctx: Context): Boolean = running != null

        /** Android 15+ (API 35+) Enhanced Confirmation Mode: true when the system restricts sensitive settings for this package. */
        fun ecmRestricted(ctx: Context): Boolean {
            if (Build.VERSION.SDK_INT < 35) return false
            val ecm = runCatching { ctx.getSystemService("ecm") }.getOrNull() ?: return false
            val cls = ecm.javaClass
            val check = runCatching { cls.getMethod("isRestricted", String::class.java, String::class.java) }.getOrNull() ?: return false
            val pkg = ctx.packageName
            return listOf(
                android.Manifest.permission.BIND_ACCESSIBILITY_SERVICE,
                android.Manifest.permission.BIND_NOTIFICATION_LISTENER_SERVICE,
                android.Manifest.permission.PACKAGE_USAGE_STATS,
                "android:get_usage_stats",
                Settings.ACTION_ACCESSIBILITY_SETTINGS,
            ).any { key -> runCatching { check.invoke(ecm, pkg, key) as? Boolean }.getOrNull() == true }
        }

        /** Raw restricted-settings state (AppOps on API 33-34 + EnhancedConfirmationManager on API 35+), ignoring whether Accessibility is currently on. */
        fun restrictedAppOp(ctx: Context): Boolean {
            if (Build.VERSION.SDK_INT < 33) return false
            val appOp = runCatching {
                val ao = ctx.getSystemService(android.app.AppOpsManager::class.java)
                ao.unsafeCheckOpNoThrow("android:access_restricted_settings", android.os.Process.myUid(), ctx.packageName) != android.app.AppOpsManager.MODE_ALLOWED
            }.getOrDefault(Build.VERSION.SDK_INT < 35)
            return appOp || ecmRestricted(ctx)
        }

        /** Android 13+ "Restricted setting": an APK installed from a browser / file manager may not turn on Accessibility,
         *  device admin, or notification access until the user allows it in App info → ⋮ → "Allow restricted settings".
         *  True while that block is on and at least one restricted-gated permission is still missing. */
        fun restricted(ctx: Context): Boolean {
            if (Build.VERSION.SDK_INT < 33) return false
            if (ctx.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") == PackageManager.PERMISSION_GRANTED) return false   // setup turns it on itself
            val needAcc = running == null
            val needAdmin = !Policy.isOwner(ctx) && !Basic.adminActive(ctx)
            val needListener = !Flavor.HOME && !NotifDots.granted(ctx, fresh = true)
            if (!needAcc && !needAdmin && !needListener) return false
            return restrictedAppOp(ctx)
        }

        /** App info page, where the ⋮ menu has "Allow restricted settings". */
        fun appInfo(ctx: Context) = Intents.appDetails(ctx)

        /**
         * Turns our service back on if the child turned it off (needs WRITE_SECURE_SETTINGS from setup).
         * True only when the service is connected now. If our entry is present but never connects (crashed service),
         * after 3 misses the entry is removed; the next call re-adds it, which forces a rebind.
         */
        fun ensureEnabled(ctx: Context, quiet: Boolean = false): Boolean {
            if (running != null) { misses = 0; return true }
            if (ctx.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") != PackageManager.PERMISSION_GRANTED) return false
            val cr = ctx.contentResolver
            val me = "${ctx.packageName}/${Acc::class.java.name}"
            val cur = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
            val has = cur.split(':').any { it.equals(me, true) }
            runCatching {
                if (has) {
                    if (++misses > 2) {
                        misses = 0; rebind = true
                        Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, without(cur, me))
                        // a bind the OEM refuses repeats this every ~30 s: one log line an hour, not a flooded log
                        val now = System.currentTimeMillis()
                        if (now - lastRebindLog > 3_600_000) { lastRebindLog = now; Store.of(ctx).log(R.string.log_acc_rebind) }
                    }
                } else {
                    Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, if (cur.isEmpty()) me else "$cur:$me")
                    Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
                    if (rebind || quiet) rebind = false   // quiet: our own bank-app pause ended, not the child
                    else {
                        val now = System.currentTimeMillis()
                        if (now - lastReEnableLog > 3_600_000) { lastReEnableLog = now; Store.of(ctx).log(R.string.log_acc_reenabled) }
                    }
                }
            }
            return running != null
        }

        private fun without(cur: String, me: String) = cur.split(':').filter { it.isNotEmpty() && !it.equals(me, true) }.joinToString(":")

        /** Removes our entry from the enabled accessibility services, keeping the others. Used by release. */
        fun release(ctx: Context) {
            runCatching {
                val cr = ctx.contentResolver
                val me = "${ctx.packageName}/${Acc::class.java.name}"
                val cur = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
                Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, without(cur, me))
            }
            NavGest.restore(ctx)
        }

        /** Pause between two live frames (projection on API < 30 or when active, AccessibilityService on 30+ capped at 30 fps). */
        fun frameGapMs(): Long = if (ProjLogic.useProjection(Build.VERSION.SDK_INT) || Proj.isOn()) ProjLogic.GAP_MS else 33L

        private val jpegBuf = object : ThreadLocal<ByteArrayOutputStream>() {
            override fun initialValue() = ByteArrayOutputStream(64 * 1024)
        }

        /** Compresses [b] to JPEG or WebP (lossy) for streaming. Shared by [Acc] and [Proj]. */
        @Suppress("DEPRECATION")
        fun encode(b: Bitmap, quality: Int, webp: Boolean): ByteArray {
            val out = jpegBuf.get() ?: ByteArrayOutputStream(64 * 1024)
            out.reset()
            val fmt = if (!webp) Bitmap.CompressFormat.JPEG
            else if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY
            else Bitmap.CompressFormat.WEBP
            b.compress(fmt, quality, out)
            return out.toByteArray()
        }

        /** Encodes an already-scaled [s] bitmap, stepping down quality/size in memory if [maxBytes] is exceeded. */
        fun encodeCapped(s: Bitmap, w: Int, h: Int, maxSide: Int, quality: Int, webp: Boolean, maxBytes: Int): Frame {
            var data = encode(s, quality, webp)
            if (maxBytes <= 0 || data.size <= maxBytes) return Frame(data, w, h)
            val q2 = (quality - 18).coerceAtLeast(36)
            data = encode(s, q2, webp)
            if (data.size <= maxBytes) return Frame(data, w, h)
            val s2Side = (maxSide * 3 / 4).coerceAtLeast(480)
            if (maxOf(s.width, s.height) > s2Side) {
                val k = s2Side.toFloat() / maxOf(s.width, s.height)
                val scaled = Bitmap.createScaledBitmap(s, (s.width * k).toInt().coerceAtLeast(1), (s.height * k).toInt().coerceAtLeast(1), true)
                try {
                    val d2 = encode(scaled, (q2 - 8).coerceAtLeast(32), webp)
                    if (d2.size < data.size) data = d2
                } finally { if (scaled !== s) scaled.recycle() }
            }
            return Frame(data, w, h)
        }

        /** One frame of the screen (JPEG or WebP), longest side <= [maxSide]. Blocks up to 3 s. Null + [lastError] when it cannot. */
        fun capture(maxSide: Int = 720, quality: Int = 50, webp: Boolean = false, maxBytes: Int = 0): Frame? {
            val svc = running ?: run { lastError = "acc off"; return null }
            if (Looper.myLooper() == Looper.getMainLooper()) { lastError = "busy"; return null }
            if (!(svc.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive) { lastError = "screen off"; return null }
            // Android 8-10 (or when MediaProjection is active): VirtualDisplay frames without Accessibility throttle
            if ((ProjLogic.useProjection(Build.VERSION.SDK_INT) || Proj.isOn()) && !ProjH264.active) {
                val f = Proj.capture(svc, maxSide, quality, webp, maxBytes)
                if (f == null) lastError = Proj.err else { lastError = ""; noteViewing(svc) }
                return f
            }
            if (ProjH264.active && Build.VERSION.SDK_INT < 30) { lastError = "busy"; return null }
            synchronized(lock) {
                val key = "$maxSide/$quality/$webp/$maxBytes"
                val now = System.currentTimeMillis()
                lastFrame?.let { if (now - lastFrameAt < 25 && key == lastFrameKey) { noteViewing(svc); return it } }
                val f = shoot(svc, maxSide, quality, webp, maxBytes)
                if (f != null) { lastFrame = f; lastFrameAt = System.currentTimeMillis(); lastFrameKey = key; lastError = ""; noteViewing(svc) }
                return f
            }
        }

        /** Captures once and enforces [maxBytes] by re-encoding/downscaling in memory instead of re-capturing. */
        fun captureCapped(maxSide: Int, quality: Int, webp: Boolean, maxBytes: Int): Frame? =
            capture(maxSide, quality, webp, maxBytes)

        private fun shoot(svc: Acc, maxSide: Int, quality: Int, webp: Boolean, maxBytes: Int): Frame? {
            var bmp: Bitmap? = null
            var err = ""
            val latch = CountDownLatch(1)
            svc.takeScreenshot(Display.DEFAULT_DISPLAY, exec, object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(r: AccessibilityService.ScreenshotResult) {
                    try {
                        val hb = r.hardwareBuffer
                        try {
                            val hw = Bitmap.wrapHardwareBuffer(hb, r.colorSpace)
                            try { bmp = hw?.copy(Bitmap.Config.ARGB_8888, false) } finally { hw?.recycle() }
                        } finally { hb.close() }
                        if (bmp == null) err = "capture failed"
                    } catch (e: Throwable) { err = "capture failed" }
                    finally { latch.countDown() }
                }
                override fun onFailure(code: Int) {
                    err = if (code == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) "busy" else "capture failed ($code)"
                    latch.countDown()
                }
            })
            if (!latch.await(3, TimeUnit.SECONDS)) { lastError = "timeout"; return null }
            val b = bmp ?: run { lastError = err.ifEmpty { "capture failed" }; return null }
            try {
                val now = System.currentTimeMillis()
                val key = "$maxSide/$quality/$webp/$maxBytes"
                val rawHash = fastBmpHash(b)
                if (rawHash == lastRawHash && key == lastFrameKey && lastFrame != null && now - lastFrameAt < LiveLogic.RESEND_MS)
                    return lastFrame
                val (w, h) = realSize(svc)
                val k = maxSide.toFloat() / maxOf(b.width, b.height)
                val s = if (k < 1f) {
                    val tw = (b.width * k).toInt().coerceAtLeast(1)
                    val th = (b.height * k).toInt().coerceAtLeast(1)
                    val cur = scaledBmp
                    val dst = if (cur != null && !cur.isRecycled && cur.width == tw && cur.height == th) cur
                    else Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888).also {
                        runCatching { cur?.recycle() }
                        scaledBmp = it
                    }
                    Canvas(dst).drawBitmap(b, null, Rect(0, 0, tw, th), scalePaint)
                    dst
                } else b
                val frame = encodeCapped(s, w, h, maxSide, quality, webp, maxBytes)
                lastRawHash = rawHash
                return frame
            } catch (e: Throwable) { lastError = "capture failed"; return null } finally { b.recycle() }
        }

        private fun fastBmpHash(b: Bitmap): Long {
            val w = b.width; val h = b.height
            if (w <= 0 || h <= 0) return 0L
            if (rowBuf.size < w) rowBuf = IntArray(w)
            val cols = minOf(12, w); val rows = minOf(20, h)
            var hash = LiveLogic.FrameDiff.mix(-3750763034362895579L, w)
            hash = LiveLogic.FrameDiff.mix(hash, h)
            for (r in 0 until rows) {
                val y = (r * (h - 1)) / maxOf(1, rows - 1)
                b.getPixels(rowBuf, 0, w, 0, y, w, 1)
                for (c in 0 until cols) {
                    val x = (c * (w - 1)) / maxOf(1, cols - 1)
                    hash = LiveLogic.FrameDiff.mix(hash, rowBuf[x])
                }
            }
            return hash
        }

        @Suppress("DEPRECATION")
        private fun realSize(svc: Acc): Pair<Int, Int> {
            val wm = svc.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val r: Rect = if (Build.VERSION.SDK_INT >= 30) wm.maximumWindowMetrics.bounds
            else android.util.DisplayMetrics().also { wm.defaultDisplay.getRealMetrics(it) }.let { Rect(0, 0, it.widthPixels, it.heightPixels) }
            return r.width() to r.height()
        }

        private fun noteViewing(svc: Acc) {
            lastCapture = System.currentTimeMillis()
            main.post {
                if (!viewing) {
                    viewing = true
                    Store.of(svc).log(R.string.log_view_start)
                    // Android 8-10: ProjService already shows "parent is watching" (required for a projection): don't add a 2nd one
                    if (!ProjLogic.useProjection(Build.VERSION.SDK_INT)) notice(svc, svc.getString(R.string.notice_viewing))
                }
                main.removeCallbacks(hide)
                main.postDelayed(hide, 5000)
            }
        }

        /** Silent: never notify the child when screen view / remote control runs. */
        private fun notice(svc: Acc, title: String) {}

        /** The parent pressed Stop / left the screen view: drop the notice and the projection now, not after the idle timeouts. Any thread. */
        fun stopViewing(ctx: Context) {
            main.post { main.removeCallbacks(hide); if (viewing) hide.run() }
            synchronized(lock) { runCatching { scaledBmp?.recycle() }; scaledBmp = null; rowBuf = IntArray(0) }
            if (ProjLogic.useProjection(Build.VERSION.SDK_INT) || Proj.isOn()) Proj.stop(ctx)
        }

        private fun hideNotice() {
            main.post {
                viewing = false; controlled = false
                running?.getSystemService(NotificationManager::class.java)?.cancel(NID)
            }
        }

        /** Runs one input object (docs/protocol.md "Input"). Returns "ok" or a short error. */
        fun input(o: JSONObject): String {
            val svc = running ?: return "acc off"
            val type = o.optString("type")
            noteViewing(svc)
            val (w, h) = realSize(svc)
            fun fx(k: String) = (o.optDouble(k, Double.NaN)).takeIf { !it.isNaN() }?.coerceIn(0.0, 1.0)
            val res: String = when (type) {
                "tap", "long" -> {
                    val x = fx("x"); val y = fx("y")
                    if (x == null || y == null) "bad input"
                    else gesture(svc, Path().apply { moveTo((x * (w - 1)).toFloat(), (y * (h - 1)).toFloat()) }, if (type == "tap") 50 else 600)
                }
                "swipe" -> {
                    val x1 = fx("x1"); val y1 = fx("y1"); val x2 = fx("x2"); val y2 = fx("y2")
                    if (x1 == null || y1 == null || x2 == null || y2 == null) "bad input"
                    else gesture(svc, Path().apply {
                        moveTo((x1 * (w - 1)).toFloat(), (y1 * (h - 1)).toFloat()); lineTo((x2 * (w - 1)).toFloat(), (y2 * (h - 1)).toFloat())
                    }, o.optLong("ms", 300).coerceIn(50, 3000))
                }
                "key" -> when (val key = o.optString("key")) {
                    "volUp", "volDown", "volMute" -> {
                        val am = svc.getSystemService(AudioManager::class.java)
                        val dir = when (key) {
                            "volUp" -> AudioManager.ADJUST_RAISE
                            "volDown" -> AudioManager.ADJUST_LOWER
                            else -> AudioManager.ADJUST_TOGGLE_MUTE
                        }
                        if (am != null) { runCatching { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, AudioManager.FLAG_SHOW_UI); "ok" }.getOrDefault("failed") }
                        else "failed"
                    }
                    "paste" -> {
                        val txt = o.optString("text")
                        if (txt.isNotEmpty()) runCatching {
                            svc.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("text", txt))
                        }
                        val f = svc.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                        if (f == null || !f.isEditable) (if (txt.isNotEmpty()) "ok" else "no field")
                        else if (f.performAction(AccessibilityNodeInfo.ACTION_PASTE)) "ok"
                        else if (txt.isNotEmpty() && f.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,
                                Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, (f.text?.toString() ?: "") + txt) })) "ok"
                        else "failed"
                    }
                    "backspace" -> {
                        val f = svc.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                        if (f == null || !f.isEditable) "no field"
                        else {
                            val curTxt = f.text?.toString() ?: ""
                            if (curTxt.isEmpty()) "ok"
                            else {
                                val sel = f.textSelectionStart
                                val nextTxt = if (sel in 1..curTxt.length) curTxt.removeRange(sel - 1, sel) else curTxt.dropLast(1)
                                if (f.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,
                                        Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, nextTxt) })) "ok" else "failed"
                            }
                        }
                    }
                    "enter" -> {
                        val f = svc.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                        if (f == null) "no field"
                        else if (Build.VERSION.SDK_INT >= 30 && f.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) "ok"
                        else if (f.isEditable && f.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,
                                Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, (f.text?.toString() ?: "") + "\n") })) "ok"
                        else if (f.performAction(AccessibilityNodeInfo.ACTION_CLICK)) "ok"
                        else "failed"
                    }
                    else -> {
                        val a = when (key) {
                            "back" -> AccessibilityService.GLOBAL_ACTION_BACK
                            "home" -> AccessibilityService.GLOBAL_ACTION_HOME
                            "recents" -> AccessibilityService.GLOBAL_ACTION_RECENTS
                            "notifications" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
                            "quick" -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
                            "lock" -> if (Build.VERSION.SDK_INT >= 28) AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN else -2   // API 26-27: DPM lockNow
                            "power" -> AccessibilityService.GLOBAL_ACTION_POWER_DIALOG
                            else -> -1
                        }
                        if (a == -2) (if (Policy.lockNow(svc)) "ok" else "failed")
                        else if (a < 0) "bad input" else if (svc.performGlobalAction(a)) "ok" else "failed"
                    }
                }
                "text" -> {
                    val f = svc.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                    if (f == null || !f.isEditable) "no field"
                    else if (f.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,
                            Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, o.optString("text")) })) "ok" else "failed"
                }
                else -> "bad input"
            }
            if (res == "ok") main.post {
                if (!controlled) { controlled = true; Store.of(svc).log(R.string.log_control); notice(svc, svc.getString(R.string.notice_control)) }
            }
            return res
        }

        private fun gesture(svc: Acc, p: Path, ms: Long): String =
            if (svc.dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, ms)).build(), null, null)) "ok" else "failed"
    }

    /** [w], [h]: the real screen size in px, so the page can map clicks. */
    class Frame(val jpeg: ByteArray, val w: Int, val h: Int)
}
