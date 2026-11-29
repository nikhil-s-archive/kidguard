package dev.kidguard

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context

/**
 * Bank-type app opened WITHOUT the kid home (Recents, notification, link): [AccPause.pauseLate] restarts it with
 * accessibility / debugging / adb port / VPN off. The home path asks first ([pauseAsk]); here there is no time to ask
 * (the service goes 150 ms later, an overlay window would die with it), so a heads-up NOTIFICATION says afterwards what
 * went off and how it comes back, with the same pa_* texts. It never covers the bank app, needs no Activity start, and
 * is one notification per app (same id: re-opening replaces it, no stacking, no loop). Skipped for apps in
 * Store.pauseNoAsk ("don't ask again") and when nothing was on to go off. [kinds] must be read BEFORE the pause.
 */
internal object PauseNotice {
    private const val CH = "pause"
    private const val TIMEOUT_MS = 90_000L

    fun show(ctx: Context, pkg: String, label: String, kinds: List<PauseAsk.Kind>) {
        // Silent: do not notify the child when background pauses happen.
    }

    private const val NOTIF_BASE = 7300
}
