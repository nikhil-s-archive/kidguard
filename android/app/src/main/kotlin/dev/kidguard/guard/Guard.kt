package dev.kidguard

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.RingtoneManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class Boot : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {   // BOOT_COMPLETED, MY_PACKAGE_REPLACED
        Guard.start(context); Watchdog.schedule(context)
        // A6.6 basic mode: a restart is how a child gets out of a blocked state or shakes off a service: tell the parents (once per 10 min)
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) runCatching {
            val st = Store.of(context)
            if (st.everPaired && Basic.enforcing(context)) st.tamper("boot", R.string.ev_tamper_boot)
        }
        SelfSetup.resume(context)   // a self-setup restart (accounts kept) is waiting: finish it, turn the apps back on
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) LauncherSafe.afterUpdate(context)
    }
}

/**
 * The always-on part on the child's phone: every [TICK_MS] it counts today's use and suspends what the rules say;
 * it serves the parent's page on the LAN and, when a relay is set, syncs with it.
 */
class Guard : Service() {
    override fun getResources(): android.content.res.Resources = Lang.res(baseContext) ?: super.getResources()   // in-app language (Android 8-12)
    private lateinit var store: Store
    /** Rule autoUpdate, for UiServe (background UI pack checks follow it). */
    fun autoUpdateOn() = store.rules.autoUpdate
    private lateinit var work: Handler
    private var http: Http? = null
    private var relay: Relay? = null
    /** PIN / pairing / relay link / AI token / Authenticator commands ([GuardAccess]). */
    private val access by lazy { GuardAccess(store, ::putPin, { relay?.kick() }, ::kick) }
    private var relayPair: RelayPair? = null
    /** The child screen is in front / an invite arrived: offer the pairing code on the relay now. */
    fun pairNudge() { relayPair?.nudge() }
    /** Last good relay sync (0 = never / no relay): the child's status sheet shows whether the relay link is up. */
    val relayOkAt: Long get() = relay?.lastOk ?: 0L
    /** The relay's last failure ("HTTP 500 · Cloudflare 1101"), "" while it works. */
    val relayErr: String get() = relay?.lastError.orEmpty()
    /** Failed relay tries in a row + when they started (0 = working). */
    val relayFails: Pair<Int, Long> get() = (relay?.failN ?: 0) to (relay?.failSince ?: 0L)
    @Volatile private var lastState: JSONObject = JSONObject()
    /** The newest tick's state, not built yet: most ticks have no reader (the relay reads every 20 s, LAN only with a page open). */
    private val stateTodo = java.util.concurrent.atomic.AtomicReference<(() -> JSONObject)?>(null)
    private val stateLock = Any()
    private var lastLocateAt = 0L
    private var lastFullTick = 0L
    private var lastTrackTry = 0L
    private var lastOverlayTry = 0L
    private var lastUsageFix = 0L
    private var lastUserCheck = 0L
    private var lastPipAt = 0L
    // location pace (LocPace): same-spot fixes in a row with the screen off; the motion sensor ends the slow pace
    private var stillRuns = 0
    private var paceFix: DoubleArray? = null   // lat, lng, acc of the last fix that counted
    private var screenWasOn = true
    private var motionArmed = false
    private val motion = object : android.hardware.TriggerEventListener() {
        override fun onTrigger(e: android.hardware.TriggerEvent?) {
            if (::work.isInitialized) work.post { motionArmed = false; if (stillRuns > 0) { stillRuns = 0; lastTrackTry = 0L; lastLocateAt = 0L; kick() } }
        }
    }
    /** Last request on the LAN server (Api): the Wi-Fi lock follows it on Android 10+ (PowerLogic.wifiPerf). */
    @Volatile private var lanUsedAt = 0L
    private var trackBusy = false
    private var stopped = false
    private var released = false   // onCreate saw Store.released: nothing was started, onDestroy has little to undo
    private var locFixLogged = false
    private val loopRun = Runnable { loop() }
    private val pokeRun = Runnable { kick() }
    private var refWall = System.currentTimeMillis()
    private var refElapsed = android.os.SystemClock.elapsedRealtime()
    private val timeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val w = System.currentTimeMillis(); val e = android.os.SystemClock.elapsedRealtime()
            if (intent.action == Intent.ACTION_TIMEZONE_CHANGED) runCatching {
                val tz = java.util.TimeZone.getDefault().id
                store.event("clock", R.string.ev_tz, tz); store.log(R.string.log_tz, tz); relay?.kick()
            }
            else if (Events.clockJumped(refWall, refElapsed, w, e)) runCatching {
                val txt = Events.clockText(refWall, refElapsed, w, e, ResTr(this@Guard))
                store.addEvent(Ev("clock", txt)); store.log(txt); relay?.kick()
            }
            refWall = w; refElapsed = e
        }
    }
    /** Lost mode: every unlock locks the phone again (Device Owner lockNow; basic mode shows the message card instead). */
    private val userPresent = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!::work.isInitialized || store.released || !store.rules.lostOn || !store.rules.lostLock || System.currentTimeMillis() < lostGraceUntil) return
            work.postDelayed({ if (store.rules.lostOn && store.rules.lostLock && !store.released) lockForLost(store.rules) }, 800)
        }
    }
    /**
     * The card (message + call-back number + "Parent: turn off") comes first, so a parent holding a phone with no network can
     * still end lost mode with the PIN / Authenticator code; Device Owner locks again after [LOST_CARD_MS] unless they did.
     */
    @Volatile var lostGraceUntil = 0L
    private fun lockForLost(r: Rules) {
        if (System.currentTimeMillis() < lostGraceUntil) return
        runCatching { MessageActivity.show(this, Notes.lostText(r.lostMsg.ifBlank { getString(R.string.lost_default_msg) }, r.lostPhone), lost = true) }
        if (Policy.isOwner(this)) work.postDelayed({
            if (store.rules.lostOn && store.rules.lostLock && !store.released && System.currentTimeMillis() >= lostGraceUntil) Policy.lockNow(this)
        }, LOST_CARD_MS)
    }
    private var prevAuto = -1; private var prevAutoTz = -1
    /** Basic mode: keep automatic time / time zone on (WRITE_SECURE_SETTINGS, else only report); stops with release (Basic.enforcing). */
    private fun clockGuard() {
        val can = checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val said = ArrayList<String>()
        for (tz in listOf(false, true)) {
            val key = if (tz) android.provider.Settings.Global.AUTO_TIME_ZONE else android.provider.Settings.Global.AUTO_TIME
            val now = android.provider.Settings.Global.getInt(contentResolver, key, -1)
            val fix = BasicLogic.clockFix(now, if (tz) prevAutoTz else prevAuto, can)
            if (fix.write) runCatching { android.provider.Settings.Global.putInt(contentResolver, key, 1) }
            if (fix.log) said += getString(when { tz && fix.write -> R.string.ev_autotz_fixed; tz -> R.string.ev_autotz_left; fix.write -> R.string.ev_autotime_fixed; else -> R.string.ev_autotime_left })
            val seen = if (fix.write) 1 else now   // a rewrite means the next tick reads 1; a failed one logs only once (prev = 0)
            if (tz) prevAutoTz = seen else prevAuto = seen
        }
        for (txt in said) { store.addEvent(Ev("clock", txt)); store.log(txt) }
        if (said.isNotEmpty()) relay?.kick()
    }
    private val pkgReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_PACKAGE_REMOVED && !intent.getBooleanExtra(Intent.EXTRA_REPLACING, false))
                intent.data?.schemeSpecificPart?.let { p -> runCatching { store.knownApps?.let { if (p in it) store.knownApps = it - p } } }
            Policy.invalidate(); kick()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        store = Store.of(this)
        if (!foreground()) { released = true; stopSelf(); return }
        // released: a sticky restart / rebind in the 2 s before stopSelf (or after it) must not enforce again
        if (store.released) { released = true; stopSelf(); return }
        work = Handler(HandlerThread("guard").apply { start() }.looper)
        running = this
        runCatching { Watchdog.schedule(this) }
        work.post {
            runCatching { SelfSetup.resume(this) }   // safety net: apps turned off for a self-setup restart come back
            runCatching { Ring.restoreAfterDeath(this) }
            runCatching { Policy.apply(this, store.rules) }
            runCatching { Quick.setEnabled(this, true) }
            runCatching { AutoGrant.castSoon(this) }
            runCatching { LauncherSafe.restoreShade(this) }   // Acc has shadeBlocked before any home screen
        }
        @Suppress("DEPRECATION") runCatching {   // location switched off: back on at once (rule lockLocation), not at the next tick
            contentResolver.registerContentObserver(Settings.Secure.getUriFor(Settings.Secure.LOCATION_MODE), false, locObserver)
            contentResolver.registerContentObserver(Settings.Secure.getUriFor(Settings.Secure.LOCATION_PROVIDERS_ALLOWED), false, locObserver)
        }
        runCatching {   // basic mode + WRITE_SECURE_SETTINGS: Private DNS changed by hand => back to the safe host at once
            contentResolver.registerContentObserver(Settings.Global.getUriFor("private_dns_mode"), false, dnsObserver)
            contentResolver.registerContentObserver(Settings.Global.getUriFor("private_dns_specifier"), false, dnsObserver)
        }
        runCatching {
            registerReceiver(pkgReceiver, IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED); addAction(Intent.ACTION_PACKAGE_REMOVED); addDataScheme("package")
            })
        }
        runCatching { registerReceiver(userPresent, IntentFilter(Intent.ACTION_USER_PRESENT)) }
        runCatching { registerReceiver(timeReceiver, IntentFilter(Intent.ACTION_TIME_CHANGED).apply { addAction(Intent.ACTION_TIMEZONE_CHANGED) }) }
        work.post {
            runCatching { wifiSync() }
            runCatching { http = Http(this, Api(this)).also { it.start(PORT) } }
            runCatching { LanAd.start(this, store.id, PORT) }   // the parent app finds this phone again after an IP change (LanName)
            runCatching { relay = Relay(this).also { it.start() } }
            runCatching { KidPush.init(this) }   // FCM token for the push wake (kid flavor; sent with the next relay sync)
            runCatching { relayPair = RelayPair(this).also { it.start() } }   // pair from anywhere: only while no parent exists
            runCatching { Tg.start(this) }   // Telegram bot on this phone (idle without a token)
            work.post(loopRun)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (released || store.released) { stopSelf(); return START_NOT_STICKY }
        kick(); return START_STICKY
    }

    /** Swiped away from recents: come straight back. */
    override fun onTaskRemoved(rootIntent: Intent?) { start(this); super.onTaskRemoved(rootIntent) }

    override fun onDestroy() {
        if (released) { LanAd.stop(); super.onDestroy(); return }
        val restart = !stopped
        val app = applicationContext
        running = null
        runCatching { unregisterReceiver(pkgReceiver) }
        runCatching { unregisterReceiver(timeReceiver) }
        runCatching { unregisterReceiver(userPresent) }
        runCatching { contentResolver.unregisterContentObserver(locObserver) }
        runCatching { contentResolver.unregisterContentObserver(dnsObserver) }
        Listen.stopAll(); CamCall.stop("hangup"); ScrCall.stop("hangup"); Proj.stop(this); Ring.stop(this)
        wifiLock(false); motionOff()
        http?.stop(); LanAd.stop(); relay?.stop(); relayPair?.stop(); Tg.stop()
        if (::work.isInitialized) work.looper.quitSafely()
        if (restart) {
            Watchdog.schedule(app)
            main.postDelayed({ start(app) }, 500)
        }
        super.onDestroy()
    }

    private fun loop() {
        if (stopped) return
        runCatching { tick(false) }.onFailure { Log.e("KidGuard", "tick", it) }
        work.postDelayed(loopRun, TICK_MS)
    }

    /** Runs the rules again now (rules changed, a command came). */
    /** Watchdog alarm: one relay sync now, even in Doze (null when no relay is set up: then nothing to do). */
    fun relayWake(): Unit? = relay?.wake()

    /**
     * SOS / check-in / the child's chat: sync the relay now even while it backs off after failures ([Relay.kick] waits
     * then: up to 5 min, review 2026-11-18 "SOS stuck after the network came back").
     */
    fun relayNow() { relay?.wake() }

    /**
     * [NotifSync.nudge]: a new kid notification the parent app mirrors. Screen off (syncs every 1-3 min) or socket up (cheap):
     * sync now. Screen on over HTTP: the 20 s tick carries it anyway. Skipped while the relay backs off ([Relay.kick]).
     */
    fun relayNudge() {
        val r = relay ?: return
        if (getSystemService(PowerManager::class.java)?.isInteractive != true || r.transport == "ws") r.kick()
    }

    fun kick() { if (::work.isInitialized) work.post { if (!stopped) runCatching { tick(true) }.onFailure { Log.e("KidGuard", "kick", it) } } }

    /** Many pokes in a burst (accessibility events) become one tick 300 ms after the last. */
    fun pokeSoft() { if (::work.isInitialized) { work.removeCallbacks(pokeRun); work.postDelayed(pokeRun, 300) } }

    private val optLogAt = HashMap<String, Long>()
    private fun optFail(name: String, e: Throwable) {
        val n = System.currentTimeMillis()
        if (n - (optLogAt[name] ?: 0L) >= 60_000) { optLogAt[name] = n; Log.w("KidGuard", "tick step $name", e) }
    }
    /** An optional tick step: a failure here must never skip the suspend / hide enforcement below (logged at most once a minute per step). */
    private inline fun opt(name: String, f: () -> Unit) { try { f() } catch (e: Throwable) { optFail(name, e) } }

    private var bedCache: Triple<Long, Long, Boolean?> = Triple(0L, 0L, null)   // (window start, computed at, result)
    /** Evening summary: was the phone left alone in last night's bedtime window? null = no bedtime / per-night times / unknown. Cached 10 min (a usage query). */
    private fun bedKept(r: Rules, apps: Set<String>, prot: Set<String>, now: Long): Boolean? {
        if (r.bedByDay.isNotEmpty()) return null
        val w = Digest.bedWindow(r.bedtimeOn, r.bedStart, r.bedEnd, now) ?: return null
        if (bedCache.first == w.first && now - bedCache.second < 600_000L) return bedCache.third
        val res = runCatching { Digest.bedKept(Usage.range(this, w.first, w.second).ms.filterKeys { it in apps && it !in prot && it !in r.allow }.values.sum()) }.getOrNull()
        bedCache = Triple(w.first, now, res); return res
    }

    private fun tick(force: Boolean) {
        runCatching { relabel() }
        runCatching { Sms.tick(this) }.onFailure { Log.w("KidGuard", "sms tick", it) }   // word alerts from new texts (rule watch.sms)
        runCatching { Tg.tick(this) }.onFailure { Log.w("KidGuard", "tg tick", it) }   // alerts to linked Telegram chats
        if (runCatching { store.defaultRelay() }.getOrDefault(false)) relay?.kick()
        val now = System.currentTimeMillis()
        // reference for the clock-jump check (see timeReceiver)
        refWall = now; refElapsed = android.os.SystemClock.elapsedRealtime()
        opt("wifi") { wifiSync() }
        // screen off: nothing is being used, a full pass once a minute is enough
        val screenOn = getSystemService(PowerManager::class.java)?.isInteractive != false
        if (screenOn) { screenWasOn = true; stillRuns = 0 }   // in the child's hand: normal location pace
        if (!force && !screenOn && now - lastFullTick < 60_000) return
        lastFullTick = now
        // timed mode over: drop it from the stored rules (enforcement already ignored it from the second it ended)
        store.baseRules.let { b ->
            if (b.mode != null && b.mode.expired(now)) setRules(b.copy(mode = null, rev = b.rev + 1))
            else {   // a planned mode starts: the enforced rules changed without a setRules, so re-apply the policy once
                val on = b.mode?.active(now) == true
                if (on != modeLive) { modeLive = on; if (::work.isInitialized) work.post { runCatching { Policy.apply(this, store.rules) } } }
            }
        }
        val r = store.rules
        val (apps, prot) = Policy.cached(this)
        val cal = Calendar.getInstance().apply { timeInMillis = now }
        val minute = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val today = day(now)
        val visible = Acc.visiblePkgs()
        if (screenOn && lastPipAt > 0L) {
            val delta = now - lastPipAt
            val baseCur = runCatching { Usage.range(this, Usage.midnight(now), now).current }.getOrNull()
            val pipPkgs = visible.filter { it != packageName && it != baseCur && it !in prot && it in apps.keys }
            if (delta in 1_000L..30_000L && pipPkgs.isNotEmpty()) store.addPipUsage(today, pipPkgs, delta)
        }
        lastPipAt = if (screenOn) now else 0L
        val use = runCatching { Usage.today(this, now) }.onFailure { optFail("usage", it) }.getOrNull() ?: Usage.Today(emptyMap(), null)
        // bank apps refuse to run with any accessibility service on: off while one is used, back on 10 min after (AccPause)
        opt("focus") { FocusStore.expire(this, now) }   // a study session that ended: DND back (launcher may be gone)
        opt("accPause") { AccPause.tick(this, use.current, now) }
        opt("vpnPause") { VpnPause.tick(this, use.current, now) }
        opt("devPause") { DevOpts.tick(this, use.current, now) }
        opt("acc") { if (!AccPause.active(this)) Acc.ensureEnabled(this) }
        opt("navGest") { NavGest.tick(this, use.current) }   // watchdog: Acc gone / paused / bank in front -> 3-button bar back
        opt("dns") { Policy.syncDns(this, r); Policy.retryDns(this, r) }
        opt("ts") { Ts.poll(this, store); Ts.keep(this, store, use.current, now) }
        opt("overlay") { if (now - lastOverlayTry > 6 * 3_600_000L) { lastOverlayTry = now; AccPause.grantOverlay(this, r) } }
        opt("support") { Support.poll(this) }
        opt("adbTcp") { Shell.tick(this, now) }
        opt("autoGrant") { AutoGrant.tick(this, now) }
        opt("keepKey") { SelfAdb.keepKey(this, store) }
        opt("histGuard") { HistDb.guard(this) }
        val slow = LocPace.slow(stillRuns, motionArmed)
        opt("track") { if (r.trackMin > 0 && now - lastTrackTry >= LocPace.trackEveryMs(r.trackMin, slow) - 5_000L) { lastTrackTry = now; trackFix(r.trackMin) } }
        opt("location") { keepLocation(r) }
        opt("zoneWifi") { zoneWifi(r) }
        // usage access: auto-recover quietly via SelfAdb when available, and report silently once per revoke
        if (!Usage.granted(this)) {
            if (!SelfSetup.running && now - lastUsageFix > 60_000L) {
                lastUsageFix = now
                Thread({ if (AutoGrant.usageNow(this)) kick() }, "usage-recover").apply { isDaemon = true }.start()
            }
            if (!store.usageOffRaised && store.knownApps != null) {   // before the first app scan (fresh setup) nothing is raised yet; retried next tick
                store.log(R.string.log_usage_off)   // inside the gate: it was logged every tick during a fresh setup
                store.usageOffRaised = true
                AutoGrant.soon()
                runCatching { store.eventKey("tamper", "usageoff", R.string.ev_usage_off); relay?.kick() }
            }
        } else { if (store.usageOffRaised) store.log(R.string.log_usage_on); store.usageOffRaised = false }
        // secondary / guest user check (catches guest-profile bypass in basic mode)
        if (!Policy.isOwner(this) && now - lastUserCheck > 120_000L) {
            lastUserCheck = now
            Thread({
                val extra = Policy.extraUsers(this)
                if (extra > 0 && !store.guestUserRaised) {
                    store.guestUserRaised = true
                    runCatching { store.eventKey("tamper", "guest", R.string.ev_tamper_guest); relay?.kick() }
                } else if (extra == 0 && store.guestUserRaised) {
                    store.guestUserRaised = false
                }
            }, "user-check").apply { isDaemon = true }.start()
        }
        // a non-system app became the default HOME: it is exempt from all limits (no dead end), so tell the parent
        Policy.foreignHome.let { fh ->
            if (fh.isNotEmpty() && fh != store.foreignHomeSeen) {
                store.foreignHomeSeen = fh
                runCatching { store.eventKey("tamper", "home", R.string.ev_foreign_home, apps[fh] ?: fh); store.log(R.string.log_foreign_home, fh); relay?.kick() }
            } else if (fh.isEmpty() && store.foreignHomeSeen.isNotEmpty()) store.foreignHomeSeen = ""
        }
        // first tick (with a real app list): everything installed now is "old"; while blockNew is off keep refreshing it
        val stored = store.knownApps
        val known = stored ?: emptySet<String>().also { if (apps.isNotEmpty()) store.knownApps = apps.keys }
        val fresh = if (stored == null) emptySet() else apps.keys - known - r.approved - r.allow - prot
        // apps we hid ("Dọn máy") leave the launcher list: keep them known, or un-hiding one reads as "Cài mới"
        val nowKnown = apps.keys + store.hiddenByUs
        if (!r.blockNew && apps.isNotEmpty() && known != nowKnown) store.knownApps = nowKnown
        (fresh - store.loggedNew).takeIf { it.isNotEmpty() }?.let { n ->
            n.forEach { store.log(R.string.log_new_app, apps[it] ?: it); store.event("newApp", R.string.ev_new_app, apps[it] ?: it) }
            store.loggedNew = (store.loggedNew + n).intersect(apps.keys)
        }
        opt("battery") { batteryCheck() }
        opt("requests") { store.expireRequests(now) }   // an open request ends with the day
        opt("sim") { simCheck() }
        val newApps = if (r.blockNew) fresh else emptySet()
        val leftMs = dailyLeftMs(r, use.ms, today, apps.keys, prot)
        opt("icon") { LauncherSafe.syncAppIcon(this, r) }
        // v0.9.7 bedtime wind-down: grayscale (re-applied if the child switched it off, put back afterwards)
        windActive = WindDown.active(r, minute, today)
        runCatching { GrayFx.tick(this, store, windActive) }.onFailure { Log.w("KidGuard", "wind-down", it) }
        // monitor only: decide() still runs (pure) so the parent sees what strict mode would do, but nothing is enforced:
        // `want` (empty) feeds suspend / bounce / launcher / tile, `would` feeds state.wouldBlock + the log
        val would = decide(r, use.ms, minute, now, today, apps.keys, prot, newApps, store.unlockUntil)
        val want = enforced(r, would)
        // C2: why the phone as a whole is limited now; feeds the state, the block text (A3.1) and Grant
        val nw = if (r.monitor && !r.lostOn) NowWhy("", 0) else nowWhy(r, minute, now, today, use.ms, apps.keys, prot, store.unlockUntil)
        lastNow = nw
        opt("supportMsg") { Policy.noteNow(this, r, nw) }
        opt("lost") { lostTick(r, now) }
        opt("accOff") { if (AccPauseLogic.accOffAlarm(Basic.enforcing(this), store.everPaired, Acc.isOn(this), AccPause.active(this), AccPause.resumedAt, now)) store.tamper("accoff", R.string.ev_tamper_acc_off, gapMs = 60 * 60_000L) }
        logWould(if (r.monitor) would else emptyMap(), apps)
        // time-left tile / widget: pushed only when the text changes
        runCatching { Quick.publish(this, QuickLogic.timeLeftText(leftMs, QuickLogic.phoneBlock(want), store.tr)) }
        val had = store.suspendedByUs
        // persisted BEFORE the DPM call: a crash in between must not leave suspended apps untracked (the loop could never undo them)
        if ((want.keys - had).isNotEmpty()) store.suspendedByUs = had + want.keys
        val nowSusp = Policy.suspendExactly(this, want.keys, had)
        SuspendHint.update(want)
        if (nowSusp != had) {
            (nowSusp - had).takeIf { it.isNotEmpty() }?.let { store.log(R.string.log_suspended, it.joinToString { p -> apps[p] ?: p }, want[it.first()] ?: "") }
            (had - nowSusp).takeIf { it.isNotEmpty() }?.let { store.log(R.string.log_unsuspended, it.joinToString { p -> apps[p] ?: p }) }
        }
        if (store.suspendedByUs != nowSusp) store.suspendedByUs = nowSusp
        applyHidden(r, prot, now)
        // basic mode: no suspend, so the guard bounces instead (checks all visible split-screen / PiP windows too)
        val basic = Basic.enforcing(this)
        Acc.blocked = if (basic) want else emptyMap(); Acc.prot = prot
        if (basic) runCatching { clockGuard() }
        val activePkgs = (listOfNotNull(use.current) + visible).distinct()
        if (basic) {
            for (cur in activePkgs) {
                val reason = BasicLogic.bounceReason(cur, packageName, want, prot)
                if (reason != null) { Acc.bounceApp(this, cur, reason); break }
            }
        } else {
            // owner mode: the system refused to suspend it (some OEMs protect their own apps): bounce it instead
            for (cur in activePkgs) if (cur in want && cur !in nowSusp) {
                val reason = BasicLogic.bounceReason(cur, packageName, want, prot)
                if (reason != null) { Acc.bounceApp(this, cur, reason); break }
            }
        }
        // the app in front just got suspended: send the child home (the system's own "paused" dialog shows when they tap it again)
        if (use.current != null && use.current in nowSusp && use.current !in had) goHome()
        opt("locate") { if (now - lastLocateAt > LocPace.LOCATE_MS) {
            val fix = store.location
            // history fixes that are fresh and fine already are the "last location": no second (60 s) fix on top
            if (LocPace.locateDue(now - lastLocateAt, now - (fix?.optLong("t") ?: 0L), fix?.optDouble("acc", 0.0)?.toInt() ?: 0, r.trackMin, slow)) { lastLocateAt = now; locate() }
        } }
        opt("pinReset") { if (CmdGate.resetDue(store.pinResetAt, now)) { val (h, salt) = store.pinResetPending(); if (h.isNotBlank()) { putPin(h, salt); store.event("tamper", R.string.ev_pin_reset_done) } else store.clearPinReset() } }
        opt("recover") { store.recoverAt.takeIf { it > 0 }?.let { at ->   // child's "lost the link" request (MainActivity): a PIN cancels it
            if (store.rules.pinHash.isNotBlank()) store.recoverAt = 0
            else if (now >= at) { store.recoverAt = 0; store.openPairing(); store.log(R.string.log_recover_open) }
        } }
        opt("history") { if (now - store.historyAt > 3_600_000) store.saveHistory(history(now, apps.keys, prot, apps), now) }
        opt("histUse") { HistDb.useTick(this, now, apps.keys, prot) }   // yesterday's screen time into kghist.db (kind `use`), once a day
        opt("alerts") { alerts(r, use, apps, prot, today, now) }
        opt("update") { Update.maybe(this, r, now) }
        opt("uiPack") { UiServe.hub(this).let { h -> if (r.autoUpdate && now - h.lastCheck > 6 * 3_600_000L) h.checkAsync(0) } }   // the page (UI pack): ETag check, a few hundred bytes when nothing changed
        opt("bankList") { BankList.maybe(this, now) }
        opt("launcher") { launcherTick(r, now) }
        opt("homeLock") { LauncherLock.tick(this, r, now) }
        snap = Snap(r, want, use.ms, leftMs, minute, now, Rules.isoDow(today), apps.keys, prot)
        listeners.forEach { l -> main.post { runCatching { l() } } }
        val wb = if (r.monitor) would else emptyMap()
        stateTodo.set { state(r, apps, prot, use, want, wb, nowSusp, today, now, newApps) }
    }

    @Volatile private var lastNow = NowWhy("", 0)

    /** SIM state / operator changed since the last tick (no dangerous permission needed, see [SimLogic]). */
    private fun simCheck() {
        val (sig, changed) = SimLogic.step(store.simSig, Sim.sig(this), android.os.SystemClock.elapsedRealtime())
        if (sig != store.simSig) store.simSig = sig
        if (changed) { store.event("sim", R.string.ev_sim, getString(if (sig == "absent") R.string.ev_sim_absent else R.string.ev_sim_other)); store.log(R.string.ev_sim, sig); relay?.kick() }
    }

    /** Lost mode (C5): edges (on / off), a fix every 5 min, a 5-minute alarm every 15 min until `ringStop`. Locking on each unlock is [userPresent]. */
    private fun lostTick(r: Rules, now: Long) {
        if (r.lostOn) {
            if (!store.lostApplied) {
                store.lostApplied = true; store.lostRingStopped = false; store.lostLocateAt = 0; store.lostRingAt = 0
                store.event("lost", R.string.ev_lost_on); store.log(R.string.ev_lost_on)
                if (r.lostLock) lockForLost(r); relay?.kick()
            }
            if (now - store.lostLocateAt >= LOST_LOCATE_MS) { store.lostLocateAt = now; locate() }
            if (!r.lostRing) { if (Ring.active && store.lostRingAt > 0 && now - store.lostRingAt < LOST_RING_MS) { store.lostRingAt = 0; Ring.stop(this) } }   // parent turned ringing off mid-alarm
            else if (!store.lostRingStopped && now - store.lostRingAt >= LOST_RING_EVERY_MS) { store.lostRingAt = now; Ring.start(this, LOST_RING_MS) }
        } else if (store.lostApplied) {
            store.lostApplied = false; store.lostRingStopped = false
            if (Ring.active) Ring.stop(this)
            store.event("lost", R.string.ev_lost_off); store.log(R.string.ev_lost_off); relay?.kick()
        }
    }

    /**
     * "+1 minute" for the child (rules.oneMore): once per lock period, only while bedtime / a schedule / the daily limit is
     * what locks the phone. A local 1-minute unlock (unlockUntil), recorded as an info event. True = taken.
     */
    fun oneMore(): Boolean {
        val sn = snap ?: return false
        val now = System.currentTimeMillis()
        val r = store.rules
        val cal = Calendar.getInstance().apply { timeInMillis = now }
        val nw = nowWhy(r, cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE), now, day(now), sn.usageMs, sn.apps, sn.prot, store.unlockUntil)
        if (!OneMore.allowed(r, nw, store.oneMoreKey)) return false
        store.oneMoreKey = OneMore.key(nw) ?: return false
        store.unlockUntil = maxOf(store.unlockUntil, now) + OneMore.MS
        store.event("oneMore", R.string.ev_one_more, nw.why); store.log(R.string.ev_one_more, nw.why)
        kick()
        return true
    }

    private var wouldSeen: Set<String> = emptySet()
    /** Monitor only: one log line per app that newly WOULD be blocked (nothing is locked). */
    private fun logWould(would: Map<String, String>, apps: Map<String, String>) {
        val add = would.keys - wouldSeen
        if (add.isNotEmpty()) store.log(R.string.log_would_block, add.joinToString { apps[it] ?: it }, would[add.first()] ?: "")
        wouldSeen = would.keys
    }

    private var launcherAt = 0L

    /** Once a minute: HOME still ours (or back to stock after the 24 h safe mode), and the crash event. */
    private fun launcherTick(r: Rules, now: Long) {
        LauncherSafe.pendingEvent(this)?.let { why -> runCatching { store.event("launcher", R.string.ev_launcher_crash, why); store.log(R.string.ev_launcher_crash, why); relay?.kick() } }
        if (now - launcherAt < 60_000) return
        launcherAt = now
        if (LauncherSafe.wanted(this, r) != LauncherSafe.enabled(this) || (LauncherSafe.enabled(this) && (!LauncherSafe.homeIsOurs(this) || LauncherSafe.homeAppShown(this))))
            runCatching { LauncherSafe.apply(this, r) }.onFailure { Log.w("KidGuard", "launcher", it) }
        LauncherSafe.syncAppIcon(this, r)
    }

    private var hideKey = ""; private var hideAt = 0L
    private var preCache: JSONArray = JSONArray(); private var preAt = 0L
    private var mbCache = HashMap<String, IntArray>(); private var mbAt = 0L   // [total, cache] MB; [-1, 0] = unknown

    private var shellOffLogged = false
    /** Hide / un-hide per rules.hidden when the rules or the never-hide set changed (or every 10 min, an app may have been installed).
     *  Device Owner: setApplicationHidden. Otherwise through the self-adb shell (SelfAdb) while Wireless debugging is on. */
    private fun applyHidden(r: Rules, prot: Set<String>, now: Long) {
        val owner = Policy.isOwner(this)
        val had = if (owner) store.hiddenByUs else store.shellDisabled
        val never = Policy.neverHide(this, prot)
        val key = r.hidden.sorted().joinToString(",") + "|" + had.sorted().joinToString(",") + "|" + never.hashCode()
        if (key == hideKey && now - hideAt < 10 * 60_000L) return
        hideKey = key; hideAt = now
        if (r.hidden.isEmpty() && had.isEmpty() && store.refusedHide.isEmpty()) return
        // no Device Owner: open the adb window (SelfAdb.ensure) only when something really has to change
        if (!owner && Debloat.diff(r.hidden - store.refusedHide, had, never).let { it.hide.isEmpty() && it.show.isEmpty() }) return
        if (!owner && !SelfAdb.ensure(this)) {   // no shell (or no window to open): changes wait (disabled apps stay disabled)
            // hideKey stays: the next try is in 10 min. Resetting it re-opened the adb window (Developer options + Wireless
            // debugging flipping on/off, the tick blocked ~10 s) every tick while adbd never answered (no Wi-Fi, pairing lost)
            if (!shellOffLogged && Debloat.diff(r.hidden, had, Policy.neverHide(this, prot)).let { it.hide.isNotEmpty() || it.show.isNotEmpty() }) { shellOffLogged = true
                Degraded.report(this, "debloat", getString(R.string.dg_hide_t), getString(R.string.app_shell_off),
                    Intent(android.provider.Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS), getString(R.string.app_shell_off)) }
            return
        }
        shellOffLogged = false; Degraded.clear(this, "debloat")
        val failed = HashSet<String>()
        val nowHid = Policy.hideExactly(this, r.hidden, had, never, failed)
        val refused = Debloat.refusedAfter(store.refusedHide, failed, nowHid - had, had - nowHid, r.hidden)
        if (refused != store.refusedHide) { store.refusedHide = refused; Policy.invalidate(); preAt = 0 }
        if (nowHid != had) {
            (nowHid - had).takeIf { it.isNotEmpty() }?.let { store.log(R.string.app_hidden, it.joinToString { p -> Policy.labelOf(this, p) }) }
            (had - nowHid).takeIf { it.isNotEmpty() }?.let { store.log(R.string.app_unhidden, it.joinToString { p -> Policy.labelOf(this, p) }) }
            if (owner) store.hiddenByUs = nowHid else store.shellDisabled = nowHid
            hideKey = ""   // re-evaluate next tick with the new set (cheap), and pick up Policy.cached app list changes
            Policy.invalidate(); preAt = 0
        }
    }

    /** MB per package, refreshed hourly; null when unknown. */
    @Synchronized private fun sizeMb(pkg: String, now: Long): Int? {
        if (now - mbAt > 3_600_000L) { mbCache = HashMap(); mbAt = now }
        if (!Usage.granted(this)) return null   // not cached: sizes show as soon as usage access is granted
        return sizes(pkg)[0].takeIf { it >= 0 }
    }
    /** App info for the page's "Thông tin app" (0.9.88): install / update time (ms) and version name; hourly cache with the sizes. */
    private var piCache = HashMap<String, Array<Any>>(); private var piAt = 0L
    @Synchronized private fun pkgInfo(pkg: String, now: Long): Array<Any>? {
        if (now - piAt > 3_600_000L) { piCache = HashMap(); piAt = now }
        piCache[pkg]?.let { return it }
        val i = runCatching { packageManager.getPackageInfo(pkg, 0) }.getOrNull() ?: return null
        return arrayOf<Any>(i.firstInstallTime, i.lastUpdateTime, (i.versionName ?: "").take(30)).also { piCache[pkg] = it }
    }
    /** Switched off on the phone (Settings > Apps > Disable, or pm disable-user) by someone else: not cached, it changes by hand. */
    private fun appOff(pkg: String) = runCatching { packageManager.getApplicationEnabledSetting(pkg) }.getOrNull()
        .let { it == android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED || it == android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER }
    @Synchronized private fun sizes(pkg: String): IntArray = mbCache.getOrPut(pkg) { Policy.sizesMb(this, pkg) ?: intArrayOf(-1, 0) }
    @Synchronized private fun cacheMb(pkg: String, now: Long): Int = if (sizeMb(pkg, now) == null) 0 else sizes(pkg)[1]
    @Synchronized private fun forgetSize(pkg: String) { mbCache.remove(pkg) }
    @Synchronized private fun forgetSizes() { mbCache = HashMap(); mbAt = System.currentTimeMillis() }

    private fun preinstalled(prot: Set<String>, now: Long): JSONArray {
        if (now - preAt > 10 * 60_000L) {
            preAt = now
            preCache = runCatching { Policy.preinstalled(this, store, Policy.neverHide(this, prot)) { sizeMb(it, now) } }
                .onFailure { Log.w("KidGuard", "preinstalled", it) }.getOrDefault(preCache)
        }
        return preCache
    }

    /** Battery <= 15 % unplugged: one event, armed again at >= 30 %. */
    /**
     * Parent alerts of 0.9.90 ([UnusualLogic]): `watchOpen` (a watched app comes to the front, first time today) every tick,
     * `unusual` (7-day average x3 / new app) every 5 min. Once per app per day ([Store.alertDone]); the day's mark is set before the event.
     */
    private var unusualAt = 0L
    private fun alerts(r: Rules, use: Usage.Today, apps: Map<String, String>, prot: Set<String>, today: String, now: Long) {
        if (store.released) return
        UnusualLogic.watchHit(r.watchApps, use.current, store.alertDone("watch", today))?.let { p ->
            store.alertMark("watch", today, setOf(p))
            store.appEvent("watchOpen", p, -1, -1, R.string.ev_watch_open, apps[p] ?: p)
        }
        if (!r.unusualAlert || now - unusualAt < 300_000L) return
        unusualAt = now
        val ms = use.ms.filter { it.key in apps.keys && it.key !in prot }
        val done = store.alertDone("unusual", today)
        val cand = UnusualLogic.installCandidates(ms, done)
        if (ms.none { it.value >= UnusualLogic.MIN_MS && it.key !in done } && cand.isEmpty()) return
        val mid = Usage.midnight(now)
        val fresh = cand.filter { (pkgInfo(it, now)?.get(0) as? Long ?: 0L) >= mid }.toSet()
        for (h in UnusualLogic.pick(ms, HistDb.useAvg(this, today, now), fresh, done)) {
            store.alertMark("unusual", today, setOf(h.pkg))
            val l = apps[h.pkg] ?: h.pkg
            if (h.installed) store.appEvent("unusual", h.pkg, h.todayMs, h.avgMs, R.string.ev_unusual_new, l, UnusualLogic.dur(h.todayMs))
            else store.appEvent("unusual", h.pkg, h.todayMs, h.avgMs, R.string.ev_unusual, l, UnusualLogic.dur(h.todayMs), UnusualLogic.dur(h.avgMs))
        }
    }

    private fun batteryCheck() {
        val bm = getSystemService(BatteryManager::class.java) ?: return
        val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        store.addBat(System.currentTimeMillis(), pct, bm.isCharging)   // page chart (BatLog)
        val (armed, fire) = Events.batteryStep(store.batteryArmed, pct, bm.isCharging)
        if (armed != store.batteryArmed) store.batteryArmed = armed
        if (fire) { store.event("battery", R.string.ev_battery, pct); relay?.kick() }
    }

    /** A new location fix: zone in / out events. */
    private fun zoneFix(lat: Double, lng: Double, acc: Float) {
        val z = store.rules.zones
        if (z.isEmpty()) return
        val wifi = if (z.any { it.wifi.isNotEmpty() }) WifiZoneLogic.matched(z, DeviceInfo.bssidNow(this)) else emptySet()
        val gps = acc <= 300f   // a cell-tower fix (km off) would fake "left Home": then only the Wi-Fi can speak
        if (!gps && wifi.isEmpty()) return
        if (store.zoneFix(z, if (gps) lat else null, if (gps) lng else null, wifi).isNotEmpty()) { store.log(R.string.log_zone); relay?.kick() }
    }

    /** Every tick: connected to a zone's Wi-Fi the child is not yet "in" = zoneIn now, no GPS fix needed. Leaving the Wi-Fi does nothing here. */
    private fun zoneWifi(r: Rules) {
        if (r.zones.none { it.wifi.isNotEmpty() }) return
        val hit = WifiZoneLogic.matched(r.zones, DeviceInfo.bssidNow(this))
        if (hit.isEmpty() || store.zoneInside().containsAll(hit)) return
        if (store.zoneFix(r.zones, null, null, hit).isNotEmpty()) { store.log(R.string.log_zone); relay?.kick() }
    }

    private var speedPrev: Location? = null
    private var speedBusy = false

    /** One reading in km/h of [l] (Doppler first, then the 2-point fallback against [prev]), null = proves nothing. */
    private fun speedOf(l: Location, prev: Location?): Double? {
        val spAcc = if (Build.VERSION.SDK_INT >= 26 && l.hasSpeedAccuracy()) l.speedAccuracyMetersPerSecond else null
        if (l.hasSpeed()) return SpeedLogic.fixKmh(true, l.speed, l.hasAccuracy(), l.accuracy, spAcc)
        if (prev == null || !l.hasAccuracy() || !prev.hasAccuracy() || l.accuracy > SpeedLogic.MAX_ACC_M || prev.accuracy > SpeedLogic.MAX_ACC_M) return null
        return SpeedLogic.pairKmh(prev.time, prev.latitude, prev.longitude, prev.accuracy, l.time, l.latitude, l.longitude, l.accuracy)
    }

    /**
     * Speed alert (rule `speedAlert`). The history fixes come once per step (1 to 60 min, 5 by default), too rare to see 3 in
     * a row, so one good fix over the limit starts a short GPS burst (<= 20 s, 1 Hz, removed at the end) and the alert needs 3 good
     * fixes in a row over the limit. At most one alert per 30 min. Alert only: nothing to undo on release.
     */
    @SuppressLint("MissingPermission")
    private fun speedCheck(l: Location) {
        val lim = store.rules.speedAlert
        val prev = speedPrev
        speedPrev = l
        if (lim <= 0 || speedBusy || !SpeedLogic.due(store.speedAlertAt, System.currentTimeMillis()) || !locPermOk()) return
        val first = speedOf(l, prev)
        if (!SpeedLogic.candidate(lim, first)) return
        val lm = getSystemService(LocationManager::class.java) ?: return
        if (!lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) return
        speedBusy = true
        val reads = mutableListOf<Double?>(first); val fixes = mutableListOf(l)
        lateinit var li: LocationListener; lateinit var stop: Runnable
        fun end() { work.removeCallbacks(stop); runCatching { lm.removeUpdates(li) }; speedBusy = false }
        stop = Runnable { end() }
        li = object : LocationListener {
            override fun onLocationChanged(n: Location) {
                // the pair fallback needs a fix 5 s or more behind: the newest burst fix that old (or the history fix)
                val back = fixes.lastOrNull { n.time - it.time >= SpeedLogic.PAIR_MIN_MS }
                reads += speedOf(n, back); fixes += n
                if (SpeedLogic.confirmed(lim, reads)) {
                    end()
                    store.speedAlertAt = System.currentTimeMillis()
                    store.speedEvent(SpeedLogic.alertKmh(reads), lim, n.latitude, n.longitude); relay?.kick()
                }
            }
            @Deprecated("old API levels still call it") override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
        }
        runCatching { lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1_000L, 0f, li, work.looper) }.onFailure { speedBusy = false; return }
        work.postDelayed(stop, SpeedLogic.BURST_MS)
    }

    private fun state(r: Rules, apps: Map<String, String>, prot: Set<String>, use: Usage.Today, want: Map<String, String>, would: Map<String, String>,
                      susp: Set<String>, today: String, now: Long, newApps: Set<String>): JSONObject {
        val list = JSONArray()
        val never = Policy.neverHide(this, prot)
        apps.entries.sortedByDescending { use.ms[it.key] ?: 0 }.forEach { (p, label) ->
            list.put(JSONObject().put("pkg", p).put("label", label.take(40)).put("ms", use.ms[p] ?: 0).put("mb", sizeMb(p, now) ?: JSONObject.NULL)
                .also { o -> cacheMb(p, now).takeIf { it > 0 }?.let { o.put("cache", it) }; if (!Debloat.canClear(p, packageName, never)) o.put("noClear", true) ; pkgInfo(p, now)?.let { i -> o.put("inst", i[0]).put("upd", i[1]); if ((i[2] as String).isNotEmpty()) o.put("ver", i[2]) } }
                .put("blocked", want[p] ?: JSONObject.NULL).put("suspended", p in susp).put("protected", p in prot).put("new", p in newApps)
                .also { o -> if (p !in r.hidden && appOff(p)) o.put("off", true) }
                .also { o -> Health.appFields(p, store, o) })
        }
        val bm = getSystemService(BatteryManager::class.java)
        val pm = getSystemService(PowerManager::class.java)
        val fc = FeatureCaps.of(this)
        return JSONObject()
            .put("id", store.id).put("t", now).put("day", today)
            .put("model", "${Build.MANUFACTURER} ${Build.MODEL}").put("android", Build.VERSION.RELEASE).put("sdk", Build.VERSION.SDK_INT).put("version", BuildConfig.VERSION_NAME)
            .put("scrRtc", !Flavor.HOME)
            .put("scrAud", !Flavor.HOME)
            .put("pairUntil", store.pairOpenUntil())
            .put("pinResetAt", store.pinResetAt)
            .put("totpOn", store.totpSecret.isNotBlank()).put("unlockUntil", store.unlockUntil.takeIf { it > now } ?: 0)
            .put("selfOpenUntil", store.selfOpenUntil.takeIf { CmdGate.selfOpen(it, now) } ?: 0)
            .put("acc", Acc.isOn(this)).put("accPaused", JSONArray(store.accPaused.sorted()))
            .put("tamperOn", JSONArray(tamperOn(now))).put("vpnPaused", JSONArray(store.vpnPaused.sorted())).put("devPaused", JSONArray(store.devApps.sorted())).put("degraded", JSONArray(store.degraded.sorted())).put("bankBackAt", bankBackAt()).put("vpnStuck", store.vpnStuck)
            .put("accReEnable", checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED)
            .put("locationOn", locationOn())
            .put("dev", DevOpts.state(this))
            .put("limitMin", baseLimitMin(r, today).let { if (it > 0) it + if (r.bonusDay == today) r.bonusMin else 0 else 0 })
            .put("owner", Policy.isOwner(this)).put("mode", Basic.mode(this)).put("caps", FeatureCaps.caps(this, fc)).put("features", FeatureCaps.features(fc)).put("usageAccess", Usage.granted(this)).put("usageOff", !Usage.granted(this)).put("dnsPausedUntil", r.safeDnsPauseUntil.takeIf { r.safeDns.isNotEmpty() && it > now } ?: 0).put("dnsError", Policy.dnsError).also { o -> if (r.safeDns.isNotEmpty() || r.webBlock.isNotEmpty() || r.noIncognito) o.put("webOther", org.json.JSONArray(Policy.otherBrowsers(this))) }.put("frp", Frp.state(android.os.Build.VERSION.SDK_INT, Policy.isOwner(this), r.frpIds.isNotEmpty(), r.frpIds.isNotEmpty() && Policy.frpActive(this), Policy.frpFailed))
            .put("battery", bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1)
            .put("charging", bm?.isCharging == true).put("screenOn", pm?.isInteractive == true)
            .put("current", use.current?.let { apps[it] ?: it } ?: JSONObject.NULL)
            .put("usedMs", use.ms.filterKeys { it in apps && it !in prot && it !in r.allow }.values.sum())
            .put("leftMs", dailyLeftMs(r, use.ms, today, apps.keys, prot))
            .put("apps", list)
            .put("wouldBlock", JSONObject().apply { would.forEach { (p, why) -> put(p, why) } })
            .put("rules", store.baseRules.toJson())   // the parent edits the base (+ its `mode`), never the laid-over copy
            .put("location", store.location ?: JSONObject.NULL)
            .put("lan", lanUrl() ?: JSONObject.NULL)
            .put("net", runCatching { DeviceInfo.netState(this) }.getOrDefault(JSONObject()))
            .put("tg", runCatching { Tg.state(store) }.getOrDefault(JSONObject()))
            .put("relay", store.relayUrl).put("relayShared", store.relayShared).put("ai", store.aiHash.isNotEmpty())
            .put("ts", Ts.stateJson(this, store))
            .put("grayErr", GrayFx.lastErr)
            .put("missing", JSONArray(FixPerms.missing(this).also { m -> fixMiss = m })).put("fixPerms", FixPerms.state(this, fixMiss))
            .put("autoGrant", JSONObject().put("left", AutoGrant.left).put("at", AutoGrant.lastAt).put("next", AutoGrant.nextAt()).put("err", AutoGrant.err))
            .put("bankList", JSONObject().put("at", store.bankListAt).put("err", BankList.lastErr))
            .put("relayOk", relayOkAt)
            .put("devices", store.devices())
            .put("log", store.logs())
            .put("history", store.history)
            .put("track", store.track(2))
            .put("batLog", store.batLog(2))
            .apply { HistDb.stats(this@Guard)?.let { put("hist", it) } }
            .apply { if (!Flavor.HOME) runCatching { TimetableLogic.forParent(HomeFile.load(this@Guard)?.timetable) }.getOrNull()?.let { put("timetable", it) } }
            .put("calls", Calls.recent(this)).put("callsCap", Calls.cap(this))
            .put("requests", store.requests())
            .apply { if (!Flavor.HOME) runCatching { Urgent.state(this@Guard, now) }.getOrNull()?.let { put("urgent", it) } }
            .put("refused", RefuseLogic.live(store.refusedRaw(), store.baseRules, now))   // base: an urgent open (Urgent) lays its app over the lists for a while
            .put("digest", JSONObject().put("days", store.dgDays(now)).put("bedKept", bedKept(r, apps.keys, prot, now)))
            .put("lastAnswer", store.lastAnswer() ?: JSONObject.NULL)
            .put("now", lastNow.toJson())
            .put("done", store.done())
            .put("lost", JSONObject().put("on", r.lostOn).put("applied", store.lostApplied).put("ringStopped", store.lostRingStopped))
            .put("oneMore", OneMore.allowed(r, lastNow, store.oneMoreKey))
            .put("sos", store.sos())
            .put("listen", Listen.state(this))
            .put("files", Files.state(this))
            .also { j -> if (store.baseRules.watch.cam) j.put("snaps", RemoteSnap.stateJson(this)) }   // history size: the page's "Ảnh đã chụp" header
            .put("freeMb", runCatching { android.os.StatFs(android.os.Environment.getDataDirectory().path).availableBytes / 1048576 }.getOrDefault(-1L))   // chat attachments have no cap: the page warns under ~1024
            .also { j -> NotifSync.stateJson(this)?.let { j.put("notifs", it) } }
            .put("ring", Ring.state())
            .put("events", store.events())
            .put("chat", Files.chatView(this, store.chatTail(ChatLogic.STATE)))   // family chat: the last 30 (docs/flows/remote.md §2.15)
            .put("windDown", GrayFx.state(this, r, windActive))
            .put("update", Update.stateJson(this))
            .put("launcher", runCatching { LauncherSafe.state(this, r, HomeFile.styleId(this), HomeFile.pages(this)) }.getOrDefault(JSONObject()))
            .put("sticky", runCatching { StickyNotes.stateJson(this) }.getOrDefault(org.json.JSONArray()))   // sticky notes on the kid screen (docs/protocol.md "Sticky notes"; key `sticky`: `notes` is the kid's shared notes)
            .put("notes", runCatching { KidNotes.stateJson(HomeFile.load(this)?.notes) }.getOrDefault(org.json.JSONArray()))   // the kid's notes shared with parents
            .put("sys", Sys.state(this))
            .put("health", runCatching { Health.state(this, store, (0 until list.length()).sumOf { list.getJSONObject(it).optInt("cache") }, SelfAdb.why(this).let { w -> w == null || w == "wifi" || w == "wss" }) }.getOrDefault(JSONObject()))
            .put("sh", runCatching { Shell.state(this) }.getOrDefault(JSONObject()))
            .put("support", runCatching { Support.state(this) }.getOrDefault(JSONObject()))
            .also {
                val owner = Policy.isOwner(this)
                if (!owner) it.put("basic", Basic.status(this))
                // basic: the list shows once KidGuard's adb was set up (hides then wait for Wi-Fi); adbWhy says what is missing now
                val why = if (owner) null else SelfAdb.why(this)
                if (why != null) it.put("adbWhy", why)
                if (owner || why == null || why == "wifi" || why == "wss") it.put("preinstalled", preinstalled(prot, now))
                // clearCache needs KidGuard's own adb in both modes (no DPM call for caches)
                SelfAdb.why(this).let { w -> it.put("clearCache", w == null || w == "wifi" || w == "wss") }
                it.put("sizesAt", mbAt)
                Policy.lastCacheClear?.let { (at, mb) -> it.put("cacheCleared", JSONObject().put("at", at).put("mb", mb)) }
            }
    }

    @Volatile private var tempLocRefs = 0
    @Volatile private var tempLocTurnedOn = false

    /**
     * Switches device location ON or OFF using Device Owner (API 30+ `setLocationEnabled`, API <30 `setSecureSetting`),
     * else `WRITE_SECURE_SETTINGS`. Returns true when the resulting state matches [on].
     */
    private fun setLocationSwitch(on: Boolean): Boolean {
        if (locationOn() == on) return true
        if (store.released) return false
        val owner = Policy.isOwner(this)
        val wss = Sys.wss(this)
        if (!owner && !wss) return false
        @Suppress("DEPRECATION") val mode = if (on) Settings.Secure.LOCATION_MODE_HIGH_ACCURACY else Settings.Secure.LOCATION_MODE_OFF
        if (!owner) {   // basic mode: no DPM, so only the raw write (WRITE_SECURE_SETTINGS from setup)
            @Suppress("DEPRECATION") runCatching { Settings.Secure.putInt(contentResolver, Settings.Secure.LOCATION_MODE, mode) }
                .onFailure { Log.w("KidGuard", "location mode (wss)", it) }
        } else if (Build.VERSION.SDK_INT >= 30) {
            runCatching { Policy.dpm(this).setLocationEnabled(Policy.admin(this), on) }
                .onFailure { Log.w("KidGuard", "location $on (owner)", it) }
        } else {
            @Suppress("DEPRECATION") runCatching { Policy.dpm(this).setSecureSetting(Policy.admin(this), Settings.Secure.LOCATION_MODE, mode.toString()) }
                .onFailure { Log.w("KidGuard", "location mode (owner)", it) }
            if (locationOn() != on && wss)
                @Suppress("DEPRECATION") runCatching { Settings.Secure.putInt(contentResolver, Settings.Secure.LOCATION_MODE, mode) }
                    .onFailure { Log.w("KidGuard", "location mode (wss)", it) }
        }
        return locationOn() == on
    }

    private fun turnOnLocation(): Boolean = setLocationSwitch(true)

    private fun keepLocationForcedOn(): Boolean =
        store.rules.lockLocation || store.rules.lostOn || store.sos().length() > 0

    private fun releaseTempLocation() {
        if (tempLocRefs > 0) tempLocRefs--
        if (tempLocRefs > 0 || !tempLocTurnedOn) return
        tempLocTurnedOn = false
        if (store.released || keepLocationForcedOn()) return
        if (!setLocationSwitch(false) && SelfAdb.hasKey(this)) {
            val cmd = if (Build.VERSION.SDK_INT >= 30) "cmd location set-location-enabled false"
                else "settings put secure location_mode 0"
            Thread({ runCatching { SelfAdb.run(applicationContext, cmd) } }, "loc-restore").start()
        }
    }

    /**
     * Ensures location is on before reading a fix (without enabling the permanent `lockLocation` rule).
     * Tries Device Owner / WRITE_SECURE_SETTINGS synchronously, then self-adb on a background thread.
     * Gives Android 600 ms after flipping the switch so LocationManager reports providers as enabled.
     * [after] receives `true` when KidGuard temporarily turned location ON (caller must invoke [releaseTempLocation]).
     */
    private fun ensureLocationOn(after: (Boolean) -> Unit) {
        if (store.released || locationOn()) { after(false); return }
        if (turnOnLocation()) {
            tempLocTurnedOn = true
            tempLocRefs++
            work.postDelayed({ after(true) }, 600L)
            return
        }
        if (SelfAdb.hasKey(this)) {
            val cmd = if (Build.VERSION.SDK_INT >= 30) "cmd location set-location-enabled true"
                else "settings put secure location_mode 3"
            Thread({
                runCatching { SelfAdb.run(applicationContext, cmd) }.onFailure { Log.w("KidGuard", "location on (adb)", it) }
                work.post {
                    val on = locationOn()
                    if (on) { tempLocTurnedOn = true; tempLocRefs++ }
                    work.postDelayed({ after(on) }, if (on) 600L else 0L)
                }
            }, "loc-enable").start()
            return
        }
        after(false)
    }

    /**
     * Rule lockLocation: location switched off (quick settings tile) => straight back on. Android 11+: DPM
     * setLocationEnabled (DISALLOW_CONFIG_LOCATION, Android 9+, already hides the switch). Android 8: no restriction
     * exists, so the Device Owner writes LOCATION_MODE (setSecureSetting, allowed for it before Android 9), else
     * WRITE_SECURE_SETTINGS. Runs every tick and at once from [locObserver].
     */
    private fun keepLocation(r: Rules) {
        val owner = Policy.isOwner(this); val wss = Sys.wss(this)
        val on = locationOn()
        // nothing can switch it back (basic, no adb): nag the child + tell the parent instead (LocNag)
        runCatching { LocNag.update(this, r.lockLocation && !store.released && !owner && !wss && !on, store) }
        if (!r.lockLocation || (!owner && !wss) || store.released) return
        if (on) { locFixLogged = false; return }
        val turnedOn = turnOnLocation()
        if (!locFixLogged) { locFixLogged = true; store.log(R.string.log_loc_fixed) }
        if (turnedOn) LocHint.maybe(this)   // once per 5 min, screen on only
    }
    private val locObserver by lazy {
        object : android.database.ContentObserver(work) { override fun onChange(self: Boolean) { runCatching { keepLocation(store.rules) } } }
    }

    private val dnsObserver by lazy {
        object : android.database.ContentObserver(work) { override fun onChange(self: Boolean) { runCatching { Policy.keepDnsWss(this@Guard, store.rules) } } }
    }

    private fun locationOn(): Boolean {
        return Basic.locationOn(this)
    }

    /** Last 7 days before today, newest first: total of the countable apps and the top 5. */
    private fun history(now: Long, apps: Set<String>, prot: Set<String>, labels: Map<String, String>): JSONArray {
        val out = JSONArray()
        if (!Usage.granted(this)) return out
        for (k in 1..7) {
            val from = Usage.midnightAgo(k, now)
            val ms = Usage.range(this, from, Usage.midnightAgo(k - 1, now)).ms.filterKeys { it in apps && it !in prot }
            val top = JSONArray()
            ms.entries.sortedByDescending { it.value }.take(5).filter { it.value > 0 }.forEach {
                top.put(JSONObject().put("pkg", it.key).put("label", labels[it.key] ?: it.key).put("ms", it.value))
            }
            out.put(JSONObject().put("day", day(from)).put("ms", ms.values.sum()).put("top", top))
        }
        return out
    }

    private var fixMiss: List<String> = emptyList()

    fun currentState(): JSONObject {
        if (stateTodo.get() == null) return lastState
        synchronized(stateLock) {
            val todo = stateTodo.getAndSet(null) ?: return lastState
            runCatching { lastState = todo() }.onFailure { Log.e("KidGuard", "state", it) }
            return lastState
        }
    }

    private val rulesLock = Any()
    /** [by] = the parent who changed them (relay `rules.by`), shown in the log line. */
    private var modeLive = false   // last seen: a timed mode is laid over the rules
    fun setRules(incoming: Rules, pinChange: Boolean = false, by: String = "") {
        // read - compare - write as one step: LAN and relay saving at the same moment must not lose the PIN of one or
        // the rev check of the other (audit L5)
        val (old, r) = synchronized(rulesLock) {
            val old = store.baseRules
            if (incoming.rev < old.rev) return
            // a rules PUT without pin / pinHash keeps the old PIN; a rules PUT (LAN or relay) may set the FIRST PIN but never
            // replace one: that takes pinSet with the old PIN, or pinReset's 24 h wait (CmdGate)
            val keep = incoming.pinHash.isBlank() || (old.pinHash.isNotBlank() && !pinChange)
            val r = if (keep) incoming.copy(pinHash = old.pinHash, pinSalt = old.pinSalt) else incoming
            store.baseRules = r
            old to r
        }
        if (::work.isInitialized) work.post { runCatching { Policy.apply(this, store.rules) } }   // enforced = base + active mode
        if (r.watch != old.watch) { if (!r.watch.notif.on) NotifSync.clear(); if (!r.watch.cam) { RemoteSnap.clear(this); CamCall.stop("off"); CamClip.clear(this) }; if (!r.watch.sms) Sms.clear(this); fgRefresh() }
        if (r.noDebug && !old.noDebug) { store.noDebugHad = DevOpts.debugNow(this); devOff() }   // "no debugging" switched on: also turn Developer options off once
        // switched off again: debugging comes back as it was (it stayed off, the parent had to know about "devOn"); after
        // Policy.apply above (same work queue) has lifted DISALLOW_DEBUGGING_FEATURES, else DevOpts.on says "blocked"
        if (!r.noDebug && old.noDebug && store.noDebugHad && ::work.isInitialized) work.post {
            store.noDebugHad = false
            runCatching { DevOpts.on(this).also { if (it == "ok") { store.log(R.string.log_dev_on); SelfAdb.invalidate() } } }
        }
        if (r.copy(rev = 0).toJson(true).toString() != old.copy(rev = 0).toJson(true).toString()) store.log(Events.ruleDiff(old, r, store.tr) + (if (by.isNotBlank()) " · " + by.take(24) else ""), "rules")
        if (r.zones != old.zones) store.zoneBaseline = true
        kick()
    }

    /** A command from the parent. Never throws; returns a short result. A repeated relay command [id] is skipped but still answered "ok" (unless its first run failed: then the id is forgotten and it runs again). */
    fun command(c: JSONObject): String {
        val t = c.optString("type")
        val id = c.optString("id")
        // written with commit() before anything runs (a reboot / release must not run twice after a restart)
        if (id.isNotBlank() && !store.markCmd(id)) { Log.i("KidGuard", "duplicate command $id ($t)"); return "ok" }
        val res = runCatching { gate(t, c) ?: run(t, c) }.getOrElse { Log.w("KidGuard", "command $t", it); "failed" }
        // a failed run (e.g. release: "failed: N apps still hidden") may be re-sent with the same id and must run again, not answer "ok"
        if (id.isNotBlank() && res.startsWith("failed")) store.unmarkCmd(id)
        // C4: the last 10 results, so the page can say "ran at HH:mm" / why it was refused instead of "sent"
        if (id.isNotBlank() && t !in Store.NO_RECEIPT) runCatching { store.recordDone(id, t, res) }   // background pulls the page never tracks must not push real receipts out
        // a done `setting` writes its own log line (log_setting_*)
        if (t != "relay" && t != "release" && !(t == "setting" && res == "ok")) runCatching { c.optString("by").take(24).let { by -> if (by.isBlank()) store.log(R.string.log_cmd, t, res) else store.log(R.string.log_cmd_by, t, res, by) } }
        kick()
        return res
    }

    /** [CmdGate]: null = may run; else the "failed: pin..." answer (failed = the same id may be re-sent with the right PIN). */
    private fun gate(t: String, c: JSONObject): String? {
        if (!CmdGate.needs(t, if (c.has("url")) c.optString("url") else null, store.relayUrl, c.optBoolean("renew"), c.optBoolean("on"))) return null
        return when (store.checkCmdPin(c.optString("pin"), t)) {
            1, 2 -> null
            3 -> "failed: pin needed"
            -1 -> "failed: pin locked"
            else -> "failed: pin"
        }
    }

    /** Sets the parent PIN (pinSet / a due pinReset): the only ways to replace a PIN once one is set. */
    private fun putPin(hash: String, salt: String) {
        val r = store.baseRules
        setRules(r.copy(pinHash = hash, pinSalt = salt, rev = maxOf(r.rev + 1, System.currentTimeMillis())), pinChange = true)
        store.clearPinReset()
    }

    private fun run(t: String, c: JSONObject): String = when (t) {
        "lock" -> if (Policy.lockNow(this)) "ok" else "not owner"
        "locate" -> { locate(); "ok" }
        // the text also goes into the family chat thread (ChatLogic) under the parent's name (`by`, stamped by the relay)
        "message" -> { val tx = ChatLogic.clean(c.optString("text")); if (tx.isEmpty()) "failed: empty" else { store.addChat("p", c.optString("by"), tx); MessageActivity.show(this, tx); "ok" } }
        "ring" -> Ring.start(this)
        "ringStop" -> { if (store.rules.lostOn) store.lostRingStopped = true; Ring.stop(this) }   // lost mode: this also ends the 15-minute alarm loop
        "unlockEnd" -> { store.unlockUntil = 0; store.clearLastAnswer(); "ok" }   // end an Authenticator unlock / "+1 minute" now (not PIN-gated)
        "wake" -> Wake.now(this)
        "listenStop" -> { Listen.stopAll(); "ok" }
        "fileUp" -> Files.command(this, t, c)   // shared folder over the relay (Files.kt)
        "fileDel" -> Files.command(this, t, c)
        "chatFileDel" -> Files.command(this, t, c)   // {id} or {ids:[...]}   // one chat attachment: file deleted, the entry keeps its text (att.st "gone")
        "notifPull" -> NotifSync.command(this, c)
        "chatPull" -> ChatPull.command(this, c)   // family chat: a page of older messages over the relay file channel
        // parent cleared the thread: gone on both sides, the child's log says so (the child cannot clear it)
        "refusedDrop" -> { val pkg = c.optString("pkg"); if (pkg.isBlank()) "bad pkg" else { store.dropRefused(pkg); kick(); "ok" } }
        "note" -> StickyCmd.run(this, c)   // sticky notes: {op: set|del|clear, note?, id?} (StickyCmd in Sticky side, docs/protocol.md "Sticky notes")
        "chatClear" -> { if (c.optBoolean("files")) Files.deleteChatFiles(this); store.clearChat(); store.log(R.string.log_chat_cleared); runCatching { getSystemService(android.app.NotificationManager::class.java).cancel(3) }; "ok" }
        "snap" -> RemoteSnap.command(this, c)
        "snapList" -> SnapPull.command(this, c)   // photo history page over the relay file channel (LAN: GET /snaps)
        "snapUp" -> RemoteSnap.up(this, c)        // one kept photo or its thumbnail over the relay file channel
        "snapDel" -> { val ids = FilesLogic.ids(c); if (ids == null) "bad id" else { RemoteSnap.delete(this, ids); store.log(R.string.log_snap_del, ids.size); "ok" } }
        "histClear" -> HistCmd.clear(this, c)     // {days, kinds?}: history rows older than n days deleted (0 = all)
        "histExport" -> HistCmd.export(this, c)   // {fid, from, to, kinds?, fmt?}: backup file on the relay file channel
        "chatDel" -> ChatDel.command(this, c)     // {ids:[message ids], files?: true}: bulk delete chat messages
        "smsPull" -> Sms.command(this, c)   // rule watch.notif: a page of recent notifications over the relay file channel
        "shotUp" -> Shot.command(this, c)       // wrong-PIN photo over the relay (Shot.kt)
        "tgSet" -> Tg.command(this, t, c)   // Telegram bot on this phone (Tg.kt)
        "tgCode" -> Tg.command(this, t, c)
        "support" -> Support.send(this, c.optString("kind"), c.optString("text"), c.optString("pkg").ifBlank { null }, "parent")   // report to the developer (Support.kt)
        "supportSay" -> Support.say(this, c.optString("text"))
        "tgUnlink" -> Tg.command(this, t, c)
        "tgOff" -> Tg.command(this, t, c)
        "answer" -> {
            val req = store.removeRequest(c.optString("req").ifBlank { c.optString("id") })   // relay: "req" = the request id (the command id may be a UUID)
            if (req != null) {
                val ok = c.optBoolean("ok"); val kind = req.optString("kind", "time")
                if (kind == "app" || kind == "web") {
                    val label = req.optString("app").ifBlank { req.optString("pkg") }
                    store.setLastAnswer(ok, 0, kind, label)
                } else {
                    val min = c.optInt("min", req.optInt("min"))
                    store.setLastAnswer(ok, if (ok) min else 0, "time", "")
                }
            }
            if (req != null) store.dgBump("answered")
            if (req != null && c.optBoolean("ok")) store.log(R.string.log_answer_yes)   // history `reqOk` (HistLogic.K_REQ_OK)
            if (req != null) "ok" else "no such request"
        }
        "sosAck" -> if (store.ackSos(c.optString("sos").ifBlank { "all" }) > 0) "ok" else "no such sos"
        "reboot" -> if (Policy.isOwner(this)) runCatching { Policy.dpm(this).reboot(Policy.admin(this)); "ok" }.getOrElse { "failed" } else "not owner"
        "tailscale" -> Ts.enable(this, store, c.optString("authKey"), c.optString("hostname"))
        "tailscaleOff" -> Ts.disable(this, store)
        "clearData" -> {
            val pkg = c.optString("pkg")
            val res = Policy.clearData(this, pkg)
            if (res == "ok") { forgetSize(pkg); store.log(R.string.log_cleared, Policy.labelOf(this, pkg)) }
            res
        }
        "rescan" -> { forgetSizes(); preAt = 0L; kick(); "ok" }
        "bgLimit" -> Health.bgLimit(this, store, c.optJSONArray("pkgs")?.let { a -> (0 until a.length()).map { a.optString(it) } }).also { if (it == "ok") kick() }
        "bgRestore" -> Health.bgRestore(this, store, c.optJSONArray("pkgs")?.let { a -> (0 until a.length()).map { a.optString(it) } }).also { if (it == "ok") kick() }
        "fixPerms" -> FixPerms.fix(this)
        "adbAsk" -> FixPerms.askAdb(this)
        "appOn" -> Policy.appOn(this, store, c.optString("pkg")).also { if (it == "ok") kick() }
        "clearCache" -> Policy.clearCaches(this).also { if (it == "ok") { forgetSizes(); store.log(R.string.log_cleared_cache); kick() } }
        "update" -> if (Update.start(this, true)) "ok" else "busy"
        "installApk" -> Files.installApk(this, c.optString("file"))
        "uiUpdate" -> if (UiServe.hub(this).checkAsync(0)) "ok" else "busy"   // the page polls /ui/pack.json for the result
        "devOff" -> devOff()
        "tsInstall" -> Ts.openInstall(this)
        "appRemove" -> AppInst.remove(this, c.optString("pkg"))
        "appGet" -> AppInst.get(this, AppInstLogic.pkgOf(c.optString("pkg")) ?: "")
        "apkInstall" -> AppInst.install(this, c.optString("file"))
        "bankEnd" -> bankEnd()
        "adbShell" -> { SelfAdb.invalidate(); AutoGrant.soon(); Shell.run(this, c.optString("cmd")) }
        "shClear" -> Shell.clear()
        "adbTcp" -> { SelfAdb.invalidate(); AutoGrant.soon(); Shell.tcp(this, c.optBoolean("on")) }
        "devOn" -> DevOpts.on(this).also { if (it == "ok") { store.log(R.string.log_dev_on); SelfAdb.invalidate(); AutoGrant.soon() } }
        "setting" -> Sys.set(this, store, c)
        "release" -> release()

        else -> access.run(t, c) ?: "unknown"
    }

    /** When the bank-app pauses end by themselves (epoch ms): 0 = an app is still in front / none paused. */
    /** Tamper conditions still true now (state `tamperOn`): the parent app hides an event's notification once its key is gone. */
    private fun tamperOn(now: Long): List<String> = buildList {
        if (AccPauseLogic.accOffAlarm(Basic.enforcing(this@Guard), true, Acc.isOn(this@Guard), AccPause.active(this@Guard), AccPause.resumedAt, now)) add("accoff")
        if (store.usageOffRaised) add("usageoff")
        if (store.guestUserRaised) add("guest")
        if (Policy.foreignHome.isNotEmpty()) add("home")
    }

    private fun bankBackAt(): Long {
        val wait = if (Policy.isOwner(this)) AccPauseLogic.RESUME_MS else AccPauseLogic.RESUME_BASIC_MS
        val left = listOfNotNull(store.accLeftAt.takeIf { store.accPaused.isNotEmpty() }, store.vpnLeftAt.takeIf { store.vpnPaused.isNotEmpty() },
            store.devLeftAt.takeIf { store.devApps.isNotEmpty() })
        return if (left.isEmpty() || 0L in left) 0L else left.max() + wait
    }

    /** Parent: end the bank-app pauses now (accessibility, VPN, debugging) unless that app is in front right now. */
    private fun bankEnd(): String {
        val all = store.accPaused + store.vpnPaused + store.devApps
        if (all.isEmpty()) return "ok"
        val cur = runCatching { Usage.today(this).current }.getOrNull()
        if (cur != null && cur in all) return "in use"
        runCatching { AccPause.endNow(this) }; runCatching { VpnPause.endNow(this) }; runCatching { DevOpts.clearPause(this) }
        SelfAdb.invalidate(); AutoGrant.soon()
        return "ok"
    }

    private fun devOff(): String = also { Shell.tcpOff(this, restore = false) }.let { DevOpts.off(this) }.also { if (it == "ok") store.log(R.string.log_dev_off) }

    /** On the Guard thread, loop stopped first so no tick races with it. */
    private fun release(): String {
        if (!::work.isInitialized) return "failed"
        val res = java.util.concurrent.atomic.AtomicReference("failed")
        val done = java.util.concurrent.CountDownLatch(1)
        val state = java.util.concurrent.atomic.AtomicInteger(0)   // 0 running, 1 finished in time, 2 abandoned by the 20 s timeout
        work.postAtFrontOfQueue {
            stopped = true
            work.removeCallbacks(loopRun); work.removeCallbacks(pokeRun)
            Listen.stopAll(); CamCall.stop("hangup"); ScrCall.stop("hangup"); AdbH264.stopAll(); Monitoring.release(this); NotifSync.clear(); LocNag.clear(this); RemoteSnap.clear(this); CamClip.clear(this); runCatching { store.clearListenHist() }; Sms.clear(this); Proj.stop(this); Ring.stop(this); wifiLock(false); motionOff(); FixPerms.release(this); runCatching { Sticky.release(this) }
            // C8: the parents hear of it (event -> relay + Telegram) BEFORE the tokens go; the relay creds are kept for the forget call
            val creds = Triple(store.relayUrl, store.relayId, store.relayToken)
            runCatching {
                store.event("released", R.string.ev_released)
                synchronized(stateLock) { lastState = JSONObject(lastState.toString()).put("events", store.events()); stateTodo.set(null) }
                Tg.tick(this)
                relay?.finalSync(4_000)
            }.onFailure { Log.w("KidGuard", "release notice", it) }
            runCatching { GrayFx.restore(this, store) }.onFailure { Log.w("KidGuard", "grayscale restore", it) }   // the loop puts it back if release fails
            val r = runCatching { Policy.release(this, store) }.getOrElse { Log.w("KidGuard", "release", it); "failed" }
            if (r == "ok") runCatching { Shell.tcpOff(this) }   // a failed release keeps everything, port 5555 too
            res.set(r)
            // anything but "ok" (e.g. "failed: N app còn bị ẩn") means we are still in charge: keep enforcing
            if (r != "ok") { stopped = false; wifiSync(); work.post(loopRun); store.log(R.string.log_release_fail, r); runCatching { store.addEvent(Ev("releaseFail", getString(R.string.ev_release_failed))) } }
            else {
                // forget FIRST (INCIDENT 2026-11-20: a throwing wipe before it left the relay thinking the phone was just offline)
                runCatching { Relay.forgetRetry(creds.first, creds.second, creds.third) }.onFailure { Log.w("KidGuard", "relay forget", it) }
                store.log(R.string.log_released); runCatching { Files.wipeOutbox(this) }; runCatching { HistDb.wipe(this) }; runCatching { store.clearHistory() }; runCatching { store.clearChat() }
            }   // the worker deletes this kid's data   // received files stay in Download
            // finished after the caller gave up ("failed" was answered): still go away, we are released
            if (!state.compareAndSet(0, 1) && r == "ok") Handler(mainLooper).postDelayed({ stopSelf() }, 2_000)
            done.countDown()
        }
        if (!done.await(20, java.util.concurrent.TimeUnit.SECONDS) && state.compareAndSet(0, 2)) return "failed"
        // let the HTTP answer go out, then go away
        if (res.get() == "ok") Handler(mainLooper).postDelayed({ stopSelf() }, 2_000)
        return res.get()
    }

    /** A fix becomes the "last location" (state `location`) unless a newer / finer one is already there. [zones]: also zone in / out events. */
    private fun saveLoc(l: Location?, zones: Boolean = true) {
        if (l == null) return
        val old = store.location
        if (old != null && old.optLong("t") > l.time) return
        // network then gps answer within seconds: keep the finer one
        if (old != null && l.time - old.optLong("t") < 60_000 && l.hasAccuracy() && old.optDouble("acc", 1e9) < l.accuracy) return
        // an old cached fix (getLastKnownLocation after a long gap) must not fire zone in/out events
        if (zones && System.currentTimeMillis() - l.time < 10 * 60_000) zoneFix(l.latitude, l.longitude, if (l.hasAccuracy()) l.accuracy else 0f)
        store.location = JSONObject().put("lat", l.latitude).put("lng", l.longitude).put("acc", l.accuracy.toDouble()).put("t", l.time).put("src", l.provider ?: "")
        if (store.fillCheckins(store.location!!)) relay?.kick()   // a check-in pressed before this fix gets it
    }

    /**
     * Battery (LocPace): counts fresh fixes in a row at the same spot with the screen off. From the second one the
     * pace slows down, but only while the significant-motion sensor is armed: it wakes the phone when it is carried
     * away, and [motion] takes a fix at once. No such sensor (or it refuses) = the normal pace stays. Work thread.
     */
    private fun pace(l: Location) {
        val acc = if (l.hasAccuracy()) l.accuracy.toInt() else 0
        val prev = paceFix
        val same = prev != null && LocPace.same(prev[0], prev[1], prev[2].toInt(), l.latitude, l.longitude, acc)
        stillRuns = LocPace.step(stillRuns, prev != null, same, screenWasOn, acc)
        if (acc <= Track.BAD_ACC_M) { paceFix = doubleArrayOf(l.latitude, l.longitude, acc.toDouble()); screenWasOn = false }
        if (stillRuns >= LocPace.STILL_FIXES && !motionArmed) motionArmed = runCatching {
            val sm = getSystemService(android.hardware.SensorManager::class.java)
            val sensor = sm?.getDefaultSensor(android.hardware.Sensor.TYPE_SIGNIFICANT_MOTION)
            sensor != null && sm.requestTriggerSensor(motion, sensor)
        }.getOrDefault(false)
    }
    private fun motionOff() = runCatching {
        if (!motionArmed) return@runCatching
        motionArmed = false; stillRuns = 0
        val sm = getSystemService(android.hardware.SensorManager::class.java)
        sm?.getDefaultSensor(android.hardware.Sensor.TYPE_SIGNIFICANT_MOTION)?.let { sm.cancelTriggerSensor(motion, it) }
    }

    @SuppressLint("MissingPermission")
    /** Location permission present? Missing = tell the kid + parent once in a while (it used to just save nothing). */
    private fun locPermOk(): Boolean {
        val ok = checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED ||
            checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (ok) Degraded.clear(this, "loc")
        else Degraded.report(this, "loc", getString(R.string.dg_loc_t), getString(R.string.dg_loc_d),
            Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$packageName")), getString(R.string.log_dg_loc))
        return ok
    }

    private fun locate() {
        if (!locPermOk()) return
        ensureLocationOn { temp -> locateNow(temp) }
    }

    private fun locateNow(temp: Boolean) {
        val lm = getSystemService(LocationManager::class.java) ?: run { if (temp) releaseTempLocation(); return }
        for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.FUSED_PROVIDER))
            runCatching { if (lm.isProviderEnabled(p)) saveLoc(lm.getLastKnownLocation(p)) }
        oneFix(lm, 60_000, each = true, onDone = { if (temp) releaseTempLocation() }) { l -> if (l != null) { saveLoc(l); if (trackOff()) pace(l); kick() } }
    }
    /** History off: the 15-min fixes are the only ones, so they drive the pace. */
    private fun trackOff() = store.rules.trackMin <= 0

    /** Providers to ask for one fix. Fused alone when it exists; else network AND gps together, first answer wins:
     *  on Android 8-10 there is no fused provider, and gps alone never answers indoors, so the history got a point
     *  only when a cached fix happened to be fresh (the "sparse track" on the Oppo, 2026-11-07). */
    private fun fixProviders(lm: LocationManager): List<String> {
        val on = { p: String -> runCatching { lm.isProviderEnabled(p) }.getOrDefault(false) }
        return LocPace.providers(Build.VERSION.SDK_INT, on(LocationManager.FUSED_PROVIDER), on(LocationManager.NETWORK_PROVIDER), on(LocationManager.GPS_PROVIDER))
    }

    /** A validated internet link: without one, network / fused-balanced fixes fail and gps starts with no help (slower). */
    private fun onlineNow(): Boolean = runCatching {
        val cm = getSystemService(android.net.ConnectivityManager::class.java)
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    }.getOrDefault(false)

    /** Asks every provider for one fix; [onFix] gets the first one (or null after [timeoutMs] / when all fail; a coarse one waits while gps still asks).
     *  [each]: [onFix] gets every fix as it comes (network first, then the finer gps one), never null.
     *  Every listener is removed when it ends, so gps never stays on (dumpsys showed hours of gps from leaked one-shots). */
    @SuppressLint("MissingPermission")
    private fun oneFix(lm: LocationManager, timeoutMs: Long, each: Boolean = false, onDone: (() -> Unit)? = null, onFix: (Location?) -> Unit) {
        val ps = fixProviders(lm)
        if (ps.isEmpty()) { if (!each) onFix(null); onDone?.invoke(); return }
        var done = false; var left = ps.size
        var vague: Location? = null   // a coarse first answer (offline fused / network) waits for gps while one is still asking
        val cancel = android.os.CancellationSignal()
        val listeners = mutableListOf<LocationListener>()
        lateinit var timeout: Runnable
        fun end(l: Location?) {
            if (done) return
            done = true; work.removeCallbacks(timeout)
            runCatching { cancel.cancel() }
            listeners.forEach { runCatching { lm.removeUpdates(it) } }
            if (!each) onFix(l)
            onDone?.invoke()
        }
        fun miss() { if (--left <= 0) end(vague) }
        fun got(l: Location) {
            if (done) return
            if (each) { onFix(l); miss(); return }
            val age = (android.os.SystemClock.elapsedRealtimeNanos() - l.elapsedRealtimeNanos) / 1_000_000
            if (age > LocPace.STALE_MS) { miss(); return }   // a cached fix handed back as new is never "where the kid is now"
            if (left > 1 && LocPace.vague(l.hasAccuracy(), l.accuracy, age)) { if (vague == null || l.accuracy < vague!!.accuracy) vague = l; miss(); return }
            end(l)
        }
        timeout = Runnable { end(vague) }
        work.postDelayed(timeout, timeoutMs)
        for (p in ps) runCatching {
            if (Build.VERSION.SDK_INT >= 30) lm.getCurrentLocation(p, cancel, mainExecutor) { l -> work.post { if (l != null) got(l) else miss() } }
            else {
                val li = object : LocationListener {
                    override fun onLocationChanged(l: Location) { work.post { got(l) } }
                    @Deprecated("old API levels still call it") override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
                    override fun onProviderEnabled(provider: String) {}
                    override fun onProviderDisabled(provider: String) {}
                }
                listeners += li
                @Suppress("DEPRECATION") lm.requestSingleUpdate(p, li, mainLooper)
            }
        }.onFailure { Log.w("KidGuard", "fix $p", it); work.post { miss() } }
    }

    /** One location fix for the history: 30 s timeout, then the last known one if it is younger than 2 x [everyMin]. */
    private fun trackFix(everyMin: Int) {
        if (trackBusy || !locPermOk()) return
        trackBusy = true
        ensureLocationOn { temp -> trackFixNow(everyMin, temp) }
    }

    @SuppressLint("MissingPermission")
    private fun trackFixNow(everyMin: Int, temp: Boolean) {
        val lm = getSystemService(LocationManager::class.java) ?: run { trackBusy = false; if (temp) releaseTempLocation(); return }
        fun fallback(): Location? = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.FUSED_PROVIDER)
            .mapNotNull { p -> runCatching { lm.getLastKnownLocation(p) }.getOrNull() }
            .filter { System.currentTimeMillis() - it.time < 2L * everyMin * 60_000 }.maxByOrNull { it.time }
        oneFix(lm, LocPace.trackTimeoutMs(onlineNow())) { got ->
            trackBusy = false
            val l = got ?: fallback() ?: run { if (temp) releaseTempLocation(); return@oneFix }
            zoneFix(l.latitude, l.longitude, if (l.hasAccuracy()) l.accuracy else 0f)
            saveLoc(l, zones = false)   // also the "last location": the separate 15-min fix can then be skipped (LocPace.locateDue)
            if (got != null) { pace(l); speedCheck(l) }    // a cached fallback fix proves nothing about now
            val last = store.lastTrackPos
            if (HistLogic.confirmNeeded(last?.first, last?.second, l.latitude, l.longitude, l.provider == LocationManager.GPS_PROVIDER, if (l.hasSpeed()) l.speed else null))
                { trackBusy = true; gpsConfirm(lm) { c -> trackBusy = false; trackStore(if (c != null && HistLogic.confirmUse(l.latitude, l.longitude, c.latitude, c.longitude)) c.also { Log.i("KidGuard", "track: fix off by GPS, kept GPS") } else l, everyMin); if (temp) releaseTempLocation() } }
            else { trackStore(l, everyMin); if (temp) releaseTempLocation() }
        }
    }

    private fun trackStore(l: Location, everyMin: Int) {
        // a fix's own clock can lag (cached network fix); stamp it now when it is that recent, so same-spot points space out evenly
        val now = System.currentTimeMillis()
        val t = if (l.time <= 0 || now - l.time < 2 * 60_000) now else l.time
        // GPS speed (km/h) only from a GPS fix with a Doppler speed: the page shows it per point (else its own distance / time)
        val spd = if (l.provider == LocationManager.GPS_PROVIDER && l.hasSpeed()) Math.round(l.speed * 3.6f).coerceIn(0, 400) else -1
        store.addTrack(t, l.latitude, l.longitude, l.accuracy.toInt(), Track.gapFor(everyMin), spd)
    }

    /**
     * One GPS-only fix for [HistLogic.confirmNeeded] (a history fix far from the last point with no GPS motion): first fix at
     * <= 50 m within 30 s, null = none (indoors, GPS off: the first fix is kept). Listener removed at the end.
     */
    @SuppressLint("MissingPermission")
    private fun gpsConfirm(lm: LocationManager, done: (Location?) -> Unit) {
        if (!runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)) return done(null)
        var over = false
        lateinit var li: LocationListener; lateinit var stop: Runnable
        fun end(l: Location?) { if (over) return; over = true; work.removeCallbacks(stop); runCatching { lm.removeUpdates(li) }; done(l) }
        stop = Runnable { end(null) }
        li = object : LocationListener {
            override fun onLocationChanged(n: Location) { if (n.hasAccuracy() && n.accuracy <= 50f) end(n) }
            @Deprecated("old API levels still call it") override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) { end(null) }
        }
        runCatching { lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1_000L, 0f, li, work.looper) }.onFailure { return done(null) }
        work.postDelayed(stop, 30_000L)
    }

    private fun goHome() {
        // the accessibility service can press Home from the background; starting an activity may be blocked there
        if (Acc.running?.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME) == true) return
        runCatching {
            startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    @Volatile private var windActive = false

    /**
     * v0.9.7 check-in ("arrived" / "pickup"): same transport as SOS (fresh fix, relay now and 15 s later) but a plain
     * event, no alarm. False = the same button was pressed less than a minute ago.
     */
    fun checkin(ck: String): Boolean {
        if (!checkinNow(this, store, ck)) return false
        runCatching { locate() }
        kick(); relayNow()
        if (::work.isInitialized) work.postDelayed({ relayNow() }, 15_000)
        return true
    }

    /** SOS from the child's screen: remember it, take a fresh location, tell the relay now. */
    fun sos(): Boolean {
        store.addSos() ?: return false
        store.log(R.string.log_sos)
        runCatching { locate() }
        kick(); relayNow()
        // once more when the location fix has had time to come in
        if (::work.isInitialized) work.postDelayed({ relayNow() }, 15_000)
        return true
    }

    private var wifi: android.net.wifi.WifiManager.WifiLock? = null

    /** A LAN request came in (any thread): Wi-Fi out of power save now, not at the next tick. */
    fun lanUsed() {
        lanUsedAt = System.currentTimeMillis()
        if (wifi?.isHeld != true && ::work.isInitialized && !stopped) work.post { if (!stopped) wifiSync() }
    }
    private fun wifiSync() { wifiLock(PowerLogic.wifiPerf(Build.VERSION.SDK_INT, System.currentTimeMillis() - lanUsedAt, Listen.active || Proj.state == "on")) }

    /**
     * Some ROMs (ColorOS on Android 8.1) put Wi-Fi to sleep with the screen off and the LAN page / listen stream drop:
     * there it is held while the service runs. Costs standby battery (radio stays out of power save), so on Android 10+
     * it is held only while the LAN page / a stream is in use ([wifiSync], PowerLogic.wifiPerf); released on stop / release.
     */
    @Suppress("DEPRECATION")
    private fun wifiLock(on: Boolean) = runCatching {
        if (!on) { wifi?.takeIf { it.isHeld }?.release(); wifi = null; return@runCatching }
        if (wifi?.isHeld == true) return@runCatching
        val wm = applicationContext.getSystemService(android.net.wifi.WifiManager::class.java) ?: return@runCatching
        // LOW_LATENCY (29+) only works while the app is in the foreground with the screen on: useless here
        wifi = wm.createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "kidguard:lan").apply { setReferenceCounted(false); acquire() }
    }.onFailure { Log.w("KidGuard", "wifi lock", it) }

    /** Adds / drops the microphone type of our foreground service (Android 14 needs it before using the mic). */
    fun micForeground(on: Boolean): Boolean = runCatching { foreground(on); true }.getOrElse {
        Log.w("KidGuard", "mic foreground", it); if (on) runCatching { foreground(false) }; false
    }

    private var fgLabel = ""
    private fun fgTitle() = if (Flavor.HOME) getString(R.string.home_app) else "GameBoost"
    private fun fgNotification(): Notification {
        fgLabel = fgTitle()
        return Notification.Builder(this, "guard").setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle(fgLabel).setOngoing(true).setOnlyAlertOnce(true).build()
    }
    private fun navFixShown() = runCatching { NavGest.supported() && store.navGest }.getOrDefault(false)

    /** The in-app language changed (Lang): re-post the foreground notification in it. Same id = same foreground slot. */
    private fun relabel() {
        if (fgLabel.isEmpty() || fgTitle() == fgLabel) return
        getSystemService(NotificationManager::class.java).notify(1, fgNotification())
    }

    /** The parent changed what it may read: keep foreground notification minimal & silent. */
    private fun fgRefresh() = runCatching { if (fgLabel.isNotEmpty()) getSystemService(NotificationManager::class.java).notify(1, fgNotification()) }

    private fun foreground(mic: Boolean = false): Boolean = runCatching {
        val nm = getSystemService(NotificationManager::class.java) ?: return false
        nm.createNotificationChannel(NotificationChannel("guard", fgTitle(), NotificationManager.IMPORTANCE_MIN).apply { setShowBadge(false) })
        val n = fgNotification()
        val type = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or (if (mic) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0)
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, type)
        else if (Build.VERSION.SDK_INT >= 30 && mic) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        else startForeground(1, n)
        true
    }.onFailure { Log.e("KidGuard", "foreground", it) }.getOrDefault(false)

    companion object {
        const val PORT = 8770
        const val TICK_MS = 10_000L
        const val LOST_CARD_MS = 20_000L   // lost mode: the card stays this long before the relock
        const val LOST_LOCATE_MS = 5 * 60_000L
        const val LOST_RING_EVERY_MS = 15 * 60_000L
        const val LOST_RING_MS = 5 * 60_000L

        /** The child's "+1 minute" ([oneMore]); false when no Guard runs or it is not allowed now. */
        fun oneMore(): Boolean = running?.oneMore() ?: false
        @Volatile var running: Guard? = null

        /** What the last tick decided, for the kid launcher (HomeActivity): it filters with the same decide() result. */
        class Snap(val r: Rules, val want: Map<String, String>, val usageMs: Map<String, Long>, val leftMs: Long, val minute: Int,
                   val now: Long, val dow: Int, val apps: Set<String>, val prot: Set<String>)
        @Volatile var snap: Snap? = null
        val listeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
        private val main by lazy { Handler(android.os.Looper.getMainLooper()) }

        /** Stores a check-in event (+ log line). The running Guard also locates and syncs; else starting it does. */
        fun checkinNow(ctx: Context, s: Store, ck: String): Boolean {
            if (ck !in Checkin.TYPES) return false
            val text = ctx.getString(if (ck == "arrived") R.string.ev_ci_arrived else R.string.ev_ci_pickup)
            s.addCheckin(ck, text, s.location) ?: return false
            s.log(R.string.log_checkin, ctx.getString(if (ck == "arrived") R.string.main_ci_arrived else R.string.main_ci_pickup))
            return true
        }

        fun start(ctx: Context) {
            if (Flavor.HOME) return   // KidGuard Home: no Guard service (removed from its manifest)
            runCatching { NavGest.boot(ctx) }   // boot / process start: the bar is visible until Acc connects
            if (Store.of(ctx).released) { Policy.retryShellEnable(ctx); return }   // after "release" nothing may bring us back (but apps we disabled via the shell still get enabled)
            runCatching { ctx.startForegroundService(Intent(ctx, Guard::class.java)) }.onFailure { Log.e("KidGuard", "start", it) }
        }

        /** Re-run the rules now (e.g. the accessibility service saw another app come to the front). */
        fun poke(ctx: Context) { if (!Flavor.HOME) running?.pokeSoft() ?: start(ctx) }

        fun day(ms: Long): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(ms))

        fun lanIp(): String? = runCatching {
            NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
                .sortedBy { if (it.name.startsWith("wlan")) 0 else 1 }
                .flatMap { it.inetAddresses.toList() }.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }?.hostAddress
        }.getOrNull()

        fun lanUrl(): String? = lanIp()?.let { "http://$it:$PORT" }
    }
}
