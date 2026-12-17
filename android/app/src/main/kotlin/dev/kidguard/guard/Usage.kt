package dev.kidguard

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build
import android.os.Process
import java.util.Calendar

/** Foreground time today per app, counted from the system's usage events (resumed -> paused / screen off). */
object Usage {
    data class Today(val ms: Map<String, Long>, val current: String?)

    fun granted(ctx: Context): Boolean {
        val ops = ctx.getSystemService(AppOpsManager::class.java)
        @Suppress("DEPRECATION")
        val mode = if (Build.VERSION.SDK_INT >= 29) ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        else ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun midnight(now: Long = System.currentTimeMillis()): Long = Calendar.getInstance().apply {
        timeInMillis = now; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    fun today(ctx: Context, now: Long = System.currentTimeMillis()): Today {
        val base = range(ctx, midnight(now), now)
        val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(now))
        val pip = runCatching { Store.of(ctx).pipUsage(day) }.getOrNull().orEmpty()
        if (pip.isEmpty()) return base
        val merged = HashMap(base.ms)
        pip.forEach { (k, v) -> merged[k] = (merged[k] ?: 0L) + v }
        return Today(merged, base.current)
    }

    /** Midnight [days] days before the midnight of [now] (calendar arithmetic, so DST days keep the right edge). */
    fun midnightAgo(days: Int, now: Long = System.currentTimeMillis()): Long =
        Calendar.getInstance().apply { timeInMillis = midnight(now); add(Calendar.DAY_OF_YEAR, -days) }.timeInMillis

    fun range(ctx: Context, from: Long, now: Long): Today {
        val um = ctx.getSystemService(UsageStatsManager::class.java) ?: return Today(emptyMap(), null)
        // look back a few hours so an app already open at `from` (midnight) is seen resuming; only time after `from` is counted
        val ev = um.queryEvents(from - CARRY_MS, now) ?: return Today(emptyMap(), null)
        val total = HashMap<String, Long>()
        val open = HashMap<String, Long>()          // package -> resumed at
        var last: String? = null
        val e = UsageEvents.Event()
        fun close(pkg: String, at: Long) {
            // used only before `from` (the look-back window): no entry, or the app would show as "used today" with 0 min
            open.remove(pkg)?.let { val d = at - maxOf(it, from); if (d > 0) total[pkg] = (total[pkg] ?: 0) + d }
        }
        fun closeAll(at: Long) { open.keys.toList().forEach { close(it, at) } }
        while (ev.hasNextEvent()) {
            ev.getNextEvent(e)
            val t = e.timeStamp
            @Suppress("DEPRECATION")
            when (e.eventType) {
                UsageEvents.Event.MOVE_TO_FOREGROUND -> {           // == ACTIVITY_RESUMED
                    // one app in front at a time on a phone: a new one in front ends the others
                    open.keys.filter { it != e.packageName }.forEach { close(it, t) }
                    if (e.packageName !in open) open[e.packageName] = t
                    last = e.packageName
                }
                UsageEvents.Event.MOVE_TO_BACKGROUND, ACTIVITY_STOPPED -> { close(e.packageName, t); if (last == e.packageName) last = null }
                SCREEN_NON_INTERACTIVE, KEYGUARD_SHOWN, DEVICE_SHUTDOWN -> { closeAll(t); last = null }
            }
        }
        closeAll(now)
        // an app still open stays "current" (screen on)
        return Today(total, last)
    }

    /** Times each app came to the front in [from, now] (an app that is already in front when the screen wakes counts once). */
    fun opens(ctx: Context, from: Long, now: Long): Map<String, Int> {
        val um = ctx.getSystemService(UsageStatsManager::class.java) ?: return emptyMap()
        val ev = um.queryEvents(from, now) ?: return emptyMap()
        val seq = ArrayList<String>()
        val e = UsageEvents.Event()
        while (ev.hasNextEvent()) {
            ev.getNextEvent(e)
            @Suppress("DEPRECATION")
            when (e.eventType) {
                UsageEvents.Event.MOVE_TO_FOREGROUND -> seq += e.packageName
                SCREEN_NON_INTERACTIVE, KEYGUARD_SHOWN, DEVICE_SHUTDOWN -> seq += ""
            }
        }
        return UsageStatsLogic.opens(seq).filterKeys { it.isNotEmpty() }
    }

    /** Each app session in [from, to] ([UsageStatsLogic.sessions]); the home screen left out. Android keeps these events ~a week. */
    fun sessions(ctx: Context, from: Long, to: Long): List<UsageStatsLogic.Ses> {
        val um = ctx.getSystemService(UsageStatsManager::class.java) ?: return emptyList()
        val now = System.currentTimeMillis()
        val ev = um.queryEvents(from - CARRY_MS, minOf(to, now)) ?: return emptyList()
        val list = ArrayList<UsageStatsLogic.Ev>(); val e = UsageEvents.Event()
        while (ev.hasNextEvent()) {
            ev.getNextEvent(e)
            @Suppress("DEPRECATION")
            when (e.eventType) {
                UsageEvents.Event.MOVE_TO_FOREGROUND -> list += UsageStatsLogic.Ev(e.timeStamp, e.packageName, true)
                UsageEvents.Event.MOVE_TO_BACKGROUND -> list += UsageStatsLogic.Ev(e.timeStamp, e.packageName, false)
                SCREEN_NON_INTERACTIVE, KEYGUARD_SHOWN, DEVICE_SHUTDOWN -> list += UsageStatsLogic.Ev(e.timeStamp, "", false)
            }
        }
        val home = runCatching { ctx.packageManager.resolveActivity(android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME), 0)?.activityInfo?.packageName }.getOrNull()
        return UsageStatsLogic.sessions(list, from, minOf(to, now)) { it == home || it == "android" || it == "com.android.systemui" }
    }

    /** Unlocks in [from, to) (see [HistLogic.unlockCount]); -1 before API 28 or without events. */
    fun unlocks(ctx: Context, from: Long, to: Long): Int {
        if (Build.VERSION.SDK_INT < 28) return -1
        val um = ctx.getSystemService(UsageStatsManager::class.java) ?: return -1
        val ev = um.queryEvents(from, minOf(to, System.currentTimeMillis())) ?: return -1
        val types = ArrayList<Int>(); val e = UsageEvents.Event()
        while (ev.hasNextEvent()) { ev.getNextEvent(e); if (e.eventType == HistLogic.EV_SCREEN_ON || e.eventType == HistLogic.EV_KEYGUARD_HIDDEN) types += e.eventType }
        return HistLogic.unlockCount(types)
    }

    private const val CARRY_MS = 6 * 3_600_000L
    private const val SCREEN_NON_INTERACTIVE = 16
    private const val KEYGUARD_SHOWN = 17
    private const val ACTIVITY_STOPPED = 23
    private const val DEVICE_SHUTDOWN = 26
}
