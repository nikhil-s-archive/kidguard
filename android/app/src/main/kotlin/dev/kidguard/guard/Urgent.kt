package dev.kidguard

import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * "Mở gấp app": the child picks an app on the KidGuard screen, it opens with protection paused (accessibility /
 * debugging / adb port / VPN, only while it is in front), for [UrgentLogic.WINDOW_MS], [UrgentLogic.PER_DAY] a day.
 * The parent is told at once (event `urgent`, important). Off with rule `urgentOpen`. Pure part: [UrgentLogic].
 */
object Urgent {
    data class App(val pkg: String, val label: String, val refused: Boolean)

    fun day(now: Long = System.currentTimeMillis()) = Guard.day(now)
    fun left(ctx: Context): Int = UrgentLogic.left(Store.of(ctx).urgentUses, day())
    fun on(ctx: Context): Boolean = !Flavor.HOME && Store.of(ctx).baseRules.urgentOpen

    /** Browsers, launchers, app stores: opening one urgently would be a door to everything else. */
    fun never(ctx: Context): Set<String> {
        val pm = ctx.packageManager
        fun q(i: Intent) = runCatching { pm.queryIntentActivities(i, 0).map { it.activityInfo.packageName } }.getOrDefault(emptyList())
        return (q(Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")).addCategory(Intent.CATEGORY_BROWSABLE)) +
            q(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)) +
            q(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=x")))).toSet()
    }

    private fun blocked(ctx: Context, pkg: String): Boolean {
        val s = Store.of(ctx)
        return pkg in s.rules.blocked || pkg in Acc.blocked ||
            runCatching { ctx.packageManager.isPackageSuspended(pkg) }.getOrDefault(false)
    }

    /** Apps the child may pick: the ones that just said "won't open" first, then A-Z. Off the main thread. */
    fun apps(ctx: Context): List<App> {
        val s = Store.of(ctx); val never = never(ctx); val left = left(ctx)
        val refused = RefuseLogic.live(s.refusedRaw(), s.baseRules, System.currentTimeMillis()).let { a -> (0 until a.length()).map { a.optJSONObject(it).optString("pkg") }.toSet() }
        return Policy.launchable(ctx).filter { (p, _) ->
            p !in Acc.prot && UrgentLogic.refuse(true, p, ctx.packageName, blocked(ctx, p), never, left.coerceAtLeast(1)) == null
        }.map { (p, l) -> App(p, l, p in refused) }.sortedWith(compareBy<App>({ !it.refused }, { it.label.lowercase() }))
    }

    /** Why it can't, or null after it started: rules laid over, parent told, the app launched. */
    fun open(ctx: Context, pkg: String, label: String): String? {
        val s = Store.of(ctx); val now = System.currentTimeMillis(); val d = day(now)
        UrgentLogic.refuse(on(ctx), pkg, ctx.packageName, blocked(ctx, pkg), never(ctx), UrgentLogic.left(s.urgentUses, d))?.let { return it }
        if (!AccPause.able(ctx)) return "able"   // no WRITE_SECURE_SETTINGS: nothing could be paused, the app would still refuse
        val launch = ctx.packageManager.getLaunchIntentForPackage(pkg) ?: return "never"
        s.setUrgent(pkg, now + UrgentLogic.WINDOW_MS, UrgentLogic.used(s.urgentUses, d))
        runCatching { s.log(R.string.log_urgent, label) }
        runCatching { s.eventKey("urgent", "urgent.$pkg.$now", R.string.ev_urgent, label, UrgentLogic.WINDOW_MS / 60_000) }
        Guard.running?.kick()
        // the pause paths run on the app's window: AccPause / DevOpts / VpnPause see it as a listed app from here on
        runCatching { ctx.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        return null
    }

    /** For the parent's state: the current or last urgent open (24 h), null when none. */
    fun state(ctx: Context, now: Long): org.json.JSONObject? {
        val s = Store.of(ctx); val pkg = s.urgentPkg ?: return null; val until = s.urgentUntil
        if (now - (until - UrgentLogic.WINDOW_MS) > 86_400_000L) return null
        val pm = ctx.packageManager
        val label = runCatching { pm.getApplicationInfo(pkg, 0).loadLabel(pm).toString() }.getOrDefault(pkg)
        return org.json.JSONObject().put("pkg", pkg).put("label", label).put("at", until - UrgentLogic.WINDOW_MS).put("until", until)
            .put("on", now < until).put("left", UrgentLogic.left(s.urgentUses, day(now)))
    }
}
