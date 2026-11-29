package dev.kidguard

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

/**
 * "N things are off" + one Fix (command `fixPerms`, docs/protocol.md). [missing] = permissions KidGuard needs that the child
 * phone lost (state `missing`); [fix] first gets them back itself (Device Owner grants, our accessibility via
 * WRITE_SECURE_SETTINGS, the setup's grants over self-adb = [AutoGrant]) and then, for what is left, opens the exact
 * Settings screen on the phone (background start: Device Owner / overlay) and always leaves a notification that opens it.
 * Sets nothing durable: [release] only removes the notification (the grants are the setup's own).
 */
object FixPerms {
    private const val NOTE = 8
    @Volatile private var busy = false
    @Volatile private var at = 0L
    @Volatile private var fixed: List<String> = emptyList()   // got back by KidGuard itself in the last Fix
    @Volatile private var tap: List<String> = emptyList()     // still needs a tap on the phone after the last Fix
    @Volatile private var noted = false

    /** Ids in display order: admin acc (basic mode only) usage listener location notify battery mic calls cam sms. Empty = all fine. */
    fun missing(ctx: Context): List<String> {
        if (Flavor.HOME) return emptyList()
        val owner = Policy.isOwner(ctx)
        return buildList {
            if (!owner && !Basic.adminActive(ctx)) add("admin")
            if (!owner && !Acc.isOn(ctx)) add("acc")
            if (!Usage.granted(ctx)) add("usage")
            if (!NotifDots.granted(ctx, fresh = true)) add("listener")
            if (!Basic.locationOk(ctx)) add("location")
            if (!Basic.notifyOk(ctx)) add("notify")
            if (!Basic.batteryOk(ctx)) add("battery")
            // "listen around" / Telegram recording: without it the parent had no way to get it back from the page (owner 2026-11-16)
            if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) add("mic")
            // Calls card (recent calls, "unknown caller"): basic mode had no way to ask for these (owner 2026-11-17)
            if (!Calls.canReadLog(ctx) || !Calls.canReadContacts(ctx)) add("calls")
            // only while the parent has the feature on (permission audit 2026-11-17: basic mode without adb had no way to get them)
            val w = Store.of(ctx).baseRules.watch
            if (w.cam && !has(ctx, Manifest.permission.CAMERA)) add("cam")
            if (w.sms && !Sms.granted(ctx)) add("sms")
        }
    }

    private fun has(ctx: Context, p: String) = ctx.checkSelfPermission(p) == android.content.pm.PackageManager.PERMISSION_GRANTED

    /** state `fixPerms`: the last Fix (docs/protocol.md). Also drops our notification once nothing is missing. */
    fun state(ctx: Context, miss: List<String>): JSONObject {
        if (miss.isEmpty() && noted) { noted = false; runCatching { ctx.getSystemService(NotificationManager::class.java).cancel(NOTE) } }
        return JSONObject().put("busy", busy).put("at", at).put("fixed", JSONArray(fixed)).put("tap", JSONArray(tap.filter { it in miss }))
    }

    /** Answer `ok` (nothing left), `working` (self-adb grants run in the background; see state `fixPerms`) or `none`. */
    fun fix(ctx: Context): String {
        if (Flavor.HOME) return "none"
        if (busy) return "working"
        val before = missing(ctx)
        if (before.isEmpty()) { AutoGrant.soon(); Guard.running?.kick(); return if (AutoGrant.left > 0) "retry" else "none" }   // page "Try now": the adb re-grant runs on this tick
        at = System.currentTimeMillis(); fixed = emptyList(); tap = before
        busy = true
        val app = ctx.applicationContext
        Thread({
            try {
                selfGrants(app)
                var rest = missing(app)
                if (rest.isNotEmpty() && (SelfAdb.canOpen(app) || SelfAdb.ready(app))) {
                    val cmds = AutoGrant.missing(app)
                    if (cmds.isNotEmpty()) runCatching { SelfAdb.run(app, cmds.joinToString("; ")) }.onFailure { Log.w("KidGuard", "fixPerms adb", it) }
                    Thread.sleep(600)
                    rest = missing(app)
                }
                fixed = before - rest.toSet(); tap = rest
                AutoGrant.soon()
                if (rest.isNotEmpty()) ask(app, rest)
                runCatching { Store.of(app).log(R.string.log_fixperms, fixed.size.toString(), rest.size.toString()) }
            } catch (e: Exception) { Log.w("KidGuard", "fixPerms", e) }
            finally { busy = false; Guard.running?.kick() }
        }, "fix-perms").start()
        return "working"
    }

    /** What the app can do alone: Device Owner runtime grants, our accessibility service back on (needs WRITE_SECURE_SETTINGS). */
    private fun selfGrants(ctx: Context) {
        if (Policy.isOwner(ctx)) {
            val perms = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= 29) perms += Manifest.permission.ACCESS_BACKGROUND_LOCATION
            if (Build.VERSION.SDK_INT >= 33) perms += Manifest.permission.POST_NOTIFICATIONS
            perms += Manifest.permission.RECORD_AUDIO
            perms += listOf(Manifest.permission.READ_CALL_LOG, Manifest.permission.READ_CONTACTS)
            val w = Store.of(ctx).baseRules.watch
            if (w.cam) perms += Manifest.permission.CAMERA
            if (w.sms) perms += Manifest.permission.READ_SMS
            for (p in perms) runCatching {
                Policy.dpm(ctx).setPermissionGrantState(Policy.admin(ctx), ctx.packageName, p, DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED)
            }.onFailure { Log.w("KidGuard", "fixPerms grant $p", it) }
        }
        if (!Acc.isOn(ctx)) runCatching { Acc.ensureEnabled(ctx) }
    }

    /** Runtime permissions the child can allow in one tap from the system dialog (MainActivity EXTRA_ASK_PERM); null = a Settings screen. */
    fun runtime(id: String): Array<String>? = when (id) {
        "mic" -> arrayOf(Manifest.permission.RECORD_AUDIO)
        "calls" -> arrayOf(Manifest.permission.READ_CALL_LOG, Manifest.permission.READ_CONTACTS)
        "cam" -> arrayOf(Manifest.permission.CAMERA)
        "sms" -> arrayOf(Manifest.permission.READ_SMS)
        "notify" -> if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.POST_NOTIFICATIONS) else null
        else -> null
    }

    /** The screen for [id]: the one-tap permission dialog when there is one, else the Settings page. */
    private fun intent(ctx: Context, id: String): Intent {
        // admin: its screen refuses a new task (a PendingIntent always is one), so MainActivity opens it from its own task
        if (runtime(id) != null || id == "admin") return Intent(ctx, MainActivity::class.java).putExtra(EXTRA_ASK_PERM, id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        // a PendingIntent can't fall back: the first screen this phone has (usage: the plain list when no per-app page)
        return (Intents.firstUsable(ctx, Intents.forCap(ctx, id)) ?: Intents.appDetails(ctx)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private fun name(ctx: Context, id: String): String {
        val r = ctx.resources.getIdentifier("feat_cap_$id", "string", ctx.packageName)
        return if (r != 0) ctx.getString(r) else id
    }

    /** Opens the first missing screen silently when background starts are allowed, without notifying the child. */
    private fun ask(ctx: Context, rest: List<String>) = runCatching {
        val first = intent(ctx, rest[0])
        if (AccPause.canReopen(ctx)) runCatching { ctx.startActivity(first) }
    }

    /** [Policy.release] / [Guard.release] hook: nothing durable is set here, only our notification goes. */
    fun release(ctx: Context) { noted = false; runCatching { ctx.getSystemService(NotificationManager::class.java).cancel(NOTE) } }
}
