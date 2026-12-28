package dev.kidguard

import android.content.Context
import android.os.Build
import android.util.Log

/**
 * Self-heal grants (owner 2026-11-11: "what else can KidGuard do itself once it has the rights, to cut the user's steps").
 * Once KidGuard's own adb is paired ([SelfAdb]), a Guard tick re-grants what the checklist would otherwise send the child
 * to Settings for: usage access, notification listener, battery whitelist, location (fine + background), notifications.
 * Same commands as the setup ([SelfSetup], scripts/setup.sh). Only the missing ones, at most every [EVERY_MS]; nothing
 * when all are there (no adb window). Not on ColorOS 5 without "Disable permission monitoring" (fails, retried later).
 */
object AutoGrant {
    private const val EVERY_MS = 30 * 60_000L
    private const val CAST_RETRY_MS = 60_000L
    @Volatile private var lastTry = 0L
    @Volatile private var lastCastTry = 0L
    @Volatile private var running = false
    @Volatile private var castRunning = false
    @Volatile var left = 0          // missing permissions at the last tick (state `autoGrant.left`)
    @Volatile var lastAt = 0L       // last real attempt
    @Volatile var err = ""          // "" | "no adb" | "died"
    /** Epoch ms of the next allowed attempt (state `autoGrant.next`). */
    fun nextAt(): Long = lastTry + EVERY_MS

    /** A parent command touched adb (adbTcp / devOn / adbShell): try again on the next tick. */
    fun soon() { lastTry = 0L; lastCastTry = 0L }

    /** The shell commands for what is missing now (empty = all granted). */
    fun missing(ctx: Context): List<String> {
        val p = ctx.packageName
        return buildList {
            // with the phone's own adb the checklist's admin + accessibility steps need no taps either (owner 2026-11-16 "giảm bước manual"):
            // WSS lets Acc turn our accessibility service on by itself; basic mode's device admin is one dpm line
            if (ctx.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") != android.content.pm.PackageManager.PERMISSION_GRANTED)
                add("pm grant $p android.permission.WRITE_SECURE_SETTINGS")
            if (!Policy.isOwner(ctx) && !Basic.adminActive(ctx)) add("appops set $p ACCESS_RESTRICTED_SETTINGS allow")   // restricted settings, see SelfSetup
            if (!Policy.isOwner(ctx) && !Basic.adminActive(ctx)) add("dpm set-active-admin --user current ${Policy.admin(ctx).flattenToShortString()}")
            if (!Usage.granted(ctx)) add("appops set $p GET_USAGE_STATS allow")
            if (!NotifDots.granted(ctx, fresh = true)) add("cmd notification allow_listener $p/$p.NotifDots")
            addAll(castGrant(ctx))   // fast screen cast bundle: PROJECT_MEDIA + overlay + notifications + battery/background
            // Tailscale too, once the parent uses it (else it goes quiet in Doze: Ts.dozeHit)
            if ((Store.of(ctx).tsWanted || Store.of(ctx).rules.tsKeep) && Ts.dozeHit(ctx)) add("dumpsys deviceidle whitelist +${TsLogic.PKG}")
            if (!Basic.locationOk(ctx)) {
                add("pm grant $p android.permission.ACCESS_FINE_LOCATION"); add("pm grant $p android.permission.ACCESS_COARSE_LOCATION")
                if (Build.VERSION.SDK_INT >= 29) add("pm grant $p android.permission.ACCESS_BACKGROUND_LOCATION")
            }
            // "listen around" (SOS) must work at once: a child in trouble can't be asked to allow the mic (owner, 2026-11-15). Same list as Policy.apply.
            addAll(micGrant(ctx))
            if ((Store.of(ctx).rules.pinShot || Store.of(ctx).baseRules.watch.cam) && ctx.checkSelfPermission(android.Manifest.permission.CAMERA) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                add("pm grant $p android.permission.CAMERA")
            if (Store.of(ctx).baseRules.watch.sms && !Sms.granted(ctx)) add("pm grant $p android.permission.READ_SMS")
            addAll(Calls.shellNeeds(ctx))   // call screening: contacts + call log + the CALL_SCREENING role
            // self-update without the child (Update.installQuiet); the setup steps grant it too
            if (!ctx.packageManager.canRequestPackageInstalls()) add("appops set $p REQUEST_INSTALL_PACKAGES allow")
        }
    }

    /**
     * Fast screen cast auto-setup (owner 2026-12-26): every grant the 15-30 FPS MediaProjection path needs, as one
     * bundle the setup paths and this self-heal both apply. PROJECT_MEDIA is set for the package and the uid (some
     * OEMs honor only one form); SYSTEM_ALERT_WINDOW lets the projection activity / foreground service start from
     * the background; notifications + battery/background keep the casting service alive. Empty = already set up.
     */
    fun castGrant(ctx: Context): List<String> {
        val p = ctx.packageName
        return buildList {
            if (!Proj.projectMediaAllowed(ctx)) {
                add("appops set $p PROJECT_MEDIA allow")
                add("appops set --uid $p PROJECT_MEDIA allow")
            }
            if (!android.provider.Settings.canDrawOverlays(ctx)) add("appops set $p SYSTEM_ALERT_WINDOW allow")
            if (!Basic.notifyOk(ctx)) add("pm grant $p android.permission.POST_NOTIFICATIONS")
            if (!Basic.batteryOk(ctx)) add("dumpsys deviceidle whitelist +$p")
            // "Background restricted" (Settings > Battery > Restrict) stops jobs + alarms even when whitelisted
            if (Build.VERSION.SDK_INT >= 28 && runCatching { ctx.getSystemService(android.app.ActivityManager::class.java).isBackgroundRestricted }.getOrDefault(false))
                add("cmd appops set $p RUN_ANY_IN_BACKGROUND allow")
        }
    }

    /** True when the fast-cast bundle is fully granted (MediaProjection H.264 can start with no dialog). */
    fun castReady(ctx: Context): Boolean = castGrant(ctx).isEmpty()

    /**
     * Auto-setup fast screen cast permissions right away on a background thread (app start, cast start).
     * Independent of [tick]'s 30 min / 6 h backoff so unrelated missing permissions never block 30 fps casting;
     * resets [ProjH264] / [AdbH264] cooldowns once granted so the current or next cast uses hardware H.264 immediately.
     */
    fun castSoon(ctx: Context) {
        if (Flavor.HOME || castRunning || running || SelfSetup.running || !SelfAdb.hasKey(ctx)) return
        if (flight(ctx).getLong("at", 0L) != 0L) return   // previous run died mid-grant: let tick() apply the 6 h backoff
        val now = System.currentTimeMillis()
        if (now - lastCastTry < CAST_RETRY_MS || castReady(ctx)) return
        lastCastTry = now
        castRunning = true
        val app = ctx.applicationContext
        Thread({
            try {
                if (castNow(app)) {
                    Log.i("KidGuard", "fast screen cast permissions auto-configured")
                    ProjH264.reset()
                    AdbH264.reset()
                    Guard.running?.kick()
                }
            } catch (e: Throwable) {
                Log.w("KidGuard", "cast auto-setup", e)
            } finally {
                castRunning = false
            }
        }, "cast-grant").apply { isDaemon = true; start() }
    }

    /** Right now, on this thread (Features sheet "fast screen cast" fix): apply the cast bundle through our own adb. */
    fun castNow(ctx: Context): Boolean {
        val cmds = castGrant(ctx)
        if (cmds.isEmpty()) return true
        if (Flavor.HOME || !SelfAdb.hasKey(ctx) || !SelfAdb.canOpen(ctx) && !SelfAdb.ready(ctx)) return false
        runCatching { SelfAdb.run(ctx.applicationContext, cmds.joinToString("; ")) }.onFailure { Log.w("KidGuard", "cast grant", it) }
        return castReady(ctx)
    }

    /** Shell commands that give KidGuard the mic (runtime permission + HyperOS/MIUI-style app op), empty when it has it. */
    fun micGrant(ctx: Context): List<String> {
        if (ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) return emptyList()
        val p = ctx.packageName
        return listOf("pm grant $p android.permission.RECORD_AUDIO", "appops set $p RECORD_AUDIO allow")
    }

    /** Right now, on this thread (video call ringing, Call.grant): camera + mic through our own adb. True = both granted after. */
    fun camNow(ctx: Context): Boolean {
        val p = ctx.packageName
        val cmds = micGrant(ctx) + (if (ctx.checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED) emptyList()
            else listOf("pm grant $p android.permission.CAMERA", "appops set $p CAMERA allow"))
        if (cmds.isEmpty()) return true
        if (Flavor.HOME || !SelfAdb.hasKey(ctx) || !SelfAdb.canOpen(ctx) && !SelfAdb.ready(ctx)) return false
        runCatching { SelfAdb.run(ctx.applicationContext, cmds.joinToString("; ")) }.onFailure { Log.w("KidGuard", "cam grant", it) }
        return Call.hasPerms(ctx)
    }

    /** Right now, on this thread: grant the mic through our own adb. True = granted after. */
    fun micNow(ctx: Context): Boolean {
        val cmds = micGrant(ctx)
        if (cmds.isEmpty()) return true
        if (Flavor.HOME || !SelfAdb.hasKey(ctx) || !SelfAdb.canOpen(ctx) && !SelfAdb.ready(ctx)) return false
        runCatching { SelfAdb.run(ctx.applicationContext, cmds.joinToString("; ")) }.onFailure { Log.w("KidGuard", "mic grant", it) }
        return micGrant(ctx).isEmpty()
    }

    /** Right now, on this thread: restore usage access through our own adb when revoked. True = granted after. */
    fun usageNow(ctx: Context): Boolean {
        if (Usage.granted(ctx)) return true
        if (Flavor.HOME || !SelfAdb.hasKey(ctx) || (!SelfAdb.canOpen(ctx) && !SelfAdb.ready(ctx))) return false
        runCatching { SelfAdb.run(ctx.applicationContext, "appops set ${ctx.packageName} GET_USAGE_STATS allow") }
            .onFailure { Log.w("KidGuard", "usage grant", it) }
        return Usage.granted(ctx)
    }

    /** On disk while a run is in flight: still there at the next start = the run took the process down (see [tick]). */
    private fun flight(ctx: Context) = ctx.applicationContext.createDeviceProtectedStorageContext().getSharedPreferences("kg_autogrant", Context.MODE_PRIVATE)

    fun tick(ctx: Context, now: Long) {
        if (Flavor.HOME || running || now - lastTry < EVERY_MS || SelfSetup.running || !SelfAdb.hasKey(ctx)) return
        // a grant that kills the app (OEM permission watcher, 2026-11-24 ColorOS "crash on every open") must not run again on
        // every start: the process died mid-run last time -> wait 6 h like a run that didn't take
        val died = flight(ctx).getLong("at", 0L)
        if (died != 0L) {
            flight(ctx).edit().remove("at").commit()
            Log.w("KidGuard", "auto-grant: the process ended during the last run (${(now - died) / 1000} s ago): backing off 6 h")
            err = "died"; lastTry = now + 6 * 3_600_000L - EVERY_MS; return
        }
        val cmds = missing(ctx)
        left = cmds.size
        // nothing missing / no adb link yet: look again in 2 min, not 30 (the slot is for real attempts; audit 2026-11-13)
        if (cmds.isEmpty() || !SelfAdb.canOpen(ctx) && !SelfAdb.ready(ctx)) { err = if (cmds.isNotEmpty()) "no adb" else ""; lastTry = now - EVERY_MS + 2 * 60_000L; return }
        err = ""; lastAt = now; lastTry = now
        running = true
        val app = ctx.applicationContext
        flight(app).edit().putLong("at", now).commit()
        Thread({
            try {
                val out = SelfAdb.run(app, cmds.joinToString("; "))
                if (cmds.any { it.contains("add-role-holder") } && Calls.roleHeld(app)) Store.of(app).callsRole = true
                Log.i("KidGuard", "auto-grant ${cmds.size}: ${out?.take(200)}")
                val rest = missing(app).size
                left = rest
                if (rest < cmds.size) runCatching { Store.of(app).log(R.string.log_autogrant, (cmds.size - rest).toString()) }
                if (rest > 0) lastTry = now + 6 * 3_600_000L - EVERY_MS   // some won't take (OEM, ColorOS monitoring): back off to 6 h
                Guard.running?.kick()
            } finally { running = false; flight(app).edit().remove("at").commit() }
        }, "auto-grant").start()
    }
}
