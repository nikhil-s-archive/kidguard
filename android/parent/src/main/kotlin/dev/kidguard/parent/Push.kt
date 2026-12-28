package dev.kidguard.parent

import android.content.Context
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import org.json.JSONObject

/**
 * Instant SOS / "more time" / event notifications through Firebase Cloud Messaging, for every kid that syncs to a relay
 * ([Logic.pushRoute]: relay kids and LAN / Tailscale kids with relay credentials).
 * Optional: on only when parent/google-services.json existed at build time (its values become the resources the
 * Firebase SDK reads, no google-services plugin needed). Without it, or for
 * LAN-only kids (no relay), the ~15 min background check ([CheckJob]) is the only source. Both post the same notification id.
 */
object Push {
    val enabled get() = BuildConfig.FCM_APP_ID.isNotEmpty()

    private fun app(c: Context): FirebaseApp? {
        if (!enabled) return null
        // FirebaseInitProvider normally did it already, from the google_app_id / gcm_defaultSenderId... resources
        return FirebaseApp.getApps(c).firstOrNull() ?: runCatching { FirebaseApp.initializeApp(c) }
            .onFailure { Log.w("KGParent", "firebase", it) }.getOrNull()
    }

    /** Registers this phone's FCM token with every relay kid; [removed] relay kids get it unregistered. */
    fun sync(c: Context, removed: List<Logic.KidCfg> = emptyList(), force: Boolean = false) {
        if (Sub.isLocked(c)) return
        app(c) ?: return
        FirebaseMessaging.getInstance().token.addOnSuccessListener { t -> Thread({ send(c, t, removed, force) }, "kg-push").start() }
            .addOnFailureListener { Log.w("KGParent", "fcm token", it) }
    }

    /** [force]: register again even when nothing changed (the worker forgets tokens after 30 quiet days; a failed run is retried). */
    private fun send(c: Context, token: String, removed: List<Logic.KidCfg>, force: Boolean) {
        fun post(r: Triple<String, String, String>, off: Boolean) = Net.call("POST", "${r.first}/c/${r.second}/push",
            mapOf("X-KG-Token" to r.third, "Content-Type" to "application/json"),
            JSONObject().put("fcm", token).apply { if (off) put("off", true) else put("nf", Store.kidNotif(c)) }.toString().toByteArray(), 15_000).status
        val all = Logic.parseKids(Store.kids(c))
        val relayKids = all.mapNotNull { Logic.pushRoute(it) }
        // saves that touch nothing relevant (rules edits, tab state) must not re-POST to every relay kid
        val sig = (listOf(token, Store.notify(c).toString(), "nf=" + Store.kidNotif(c)) + relayKids.map { "${it.second}|${it.first}|${it.third}" }.sorted()).joinToString("\n")
        val rm = removed.mapNotNull { Logic.pushRoute(it) }
        if (!force && rm.isEmpty() && sig == Store.pushSig(c)) return
        for (k in rm) post(k, true)
        val bad = ArrayList<String>()   // names: one dead kid (removed phone) must not read as "push broken" for all (owner 2026-11-18)
        for (k in relayKids) {
            val st = post(k, !Store.notify(c))
            if (st != 200) { bad += all.firstOrNull { Logic.pushRoute(it) == k }?.name ?: k.second; Log.w("KGParent", "push register ${k.second}: $st") }
        }
        if (bad.isEmpty()) Store.setPushSig(c, sig)
        Store.setPushRes(c, if (bad.isEmpty()) "ok" else if (bad.size < relayKids.size) "part" else "fail", System.currentTimeMillis(), bad.joinToString(", "))
    }

    /** One word for the page's health card: "off" (no FCM in this build), "none" (no relay kid), "ok", "part" (some kids failed, [Store.pushBad]), "fail" / "wait" (never run). */
    fun status(c: Context): String = when {
        !enabled -> "off"
        Logic.parseKids(Store.kids(c)).none { Logic.pushRoute(it) != null } -> "none"
        Store.pushRes(c).isEmpty() -> "wait"
        else -> Store.pushRes(c)
    }

    /** Called for every incoming data message. Marks the event seen so the background check does not repeat it. */
    fun handle(c: Context, data: Map<String, String>) {
        if (Sub.isLocked(c)) return
        if (!Store.notify(c) || !CheckJob.canNotify(c)) return   // not shown = not marked seen: the background check retries
        // "nf": the kid got new notifications (rule watch.notif); no text in the push: read them from its relay
        if (data["kind"] == "nf") { Logic.pushKid(Logic.parseKids(Store.kids(c)), data["kid"])?.let { k -> runCatching { KidNotif.fromRelay(c, k) }.onFailure { Log.w("KGParent", "nf", it) } }; return }
        // "ev" carries no text (privacy): run the check for that kid now, it notifies each new event once
        Logic.pushCheckKid(Logic.parseKids(Store.kids(c)), data)?.let { k -> runCatching { CheckJob.runKid(c, k) }.onFailure { Log.w("KGParent", "ev check", it) }; return }
        val hit = synchronized(Store) {
            val kids = Logic.parseKids(Store.kids(c))
            val ev = Logic.pushEvent(kids, data, { Logic.NotifyState.fromJson(Store.notifyState(c, it.key)) }, tr = ResTr(c)) ?: return
            val st = Logic.NotifyState.fromJson(Store.notifyState(c, ev.first.key))
            Store.setNotifyState(c, ev.first.key, Logic.withSeen(st, Logic.seenIdOf(data["eid"]!!)!!, ev.second).toJson())
            ev
        }
        CheckJob.post(c, hit.first, hit.second)
        // the push carries no location (privacy): fetch the state so "Xem vị trí" opens the map at the last fix, and once
        // more 25 s later when that fix is from before the SOS (the phone takes a fresh one and syncs it within ~15 s)
        if (Act.isSos(hit.second.key)) Thread({
            val e = hit.second
            var loc: Logic.Loc? = null
            for (wait in longArrayOf(0, 25_000)) {
                if (wait > 0) { if (loc != null && loc.t >= e.at - 60_000) break; Thread.sleep(wait) }
                val l = runCatching { CheckJob.fetch(hit.first)?.loc }.getOrNull() ?: continue
                if (loc != null && l.t <= loc.t) continue
                loc = l
                if (Notif.showing(c, hit.first, e.key)) CheckJob.post(c, hit.first, Logic.Event(e.key, e.text, loc = l, at = e.at), quiet = true) else break
            }
        }, "kg-sos-loc").start()
    }
}

class PushService : FirebaseMessagingService() {
    override fun onMessageReceived(m: RemoteMessage) = Push.handle(applicationContext, m.data)
    override fun onNewToken(token: String) = Push.sync(applicationContext)
    // FCM dropped messages it held for us (offline too long / too many): run the background check now instead of waiting 15 min
    override fun onDeletedMessages() { runCatching { CheckJob.schedule(applicationContext) } }
}
