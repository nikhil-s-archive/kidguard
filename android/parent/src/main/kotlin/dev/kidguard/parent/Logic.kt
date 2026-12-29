package dev.kidguard.parent

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.util.Base64

// Pure logic of the parent app. No Android classes (org.json is available on the JVM via the test dependency).

object Logic {
    const val LOST_MS = 30 * 60_000L
    const val SOS_FRESH_MS = 6 * 3600_000L        // first look at a kid only: older SOS may predate the setup
    const val SOS_MAX_MS = 48 * 3600_000L          // later looks: an SOS not yet notified always fires (a phone that was dead overnight)
    const val BEDTIME_QUIET_MS = 12 * 3600_000L    // an offline phone at bedtime is silent only this long
    const val EV_FRESH_MS = 6 * 3600_000L

    fun hhmm(ms: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochMilli(ms).atZone(zone).toLocalTime().let { "%02d:%02d".format(it.hour, it.minute) }
    /**
     * The line under an alert with a location: "Vị trí lúc 14:32" (+ day when not today), + "(trước lúc bấm SOS)" when
     * the fix is more than a minute older than the SOS [at] (owner 2026-11-18: the map could show where the child was
     * before, with nothing saying so). "" without a fix time.
     */
    fun locNote(l: Loc, at: Long, tr: Tr, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): String {
        if (l.t <= 0) return ""
        val d = Instant.ofEpochMilli(l.t).atZone(zone)
        val w = if (d.toLocalDate() == Instant.ofEpochMilli(now).atZone(zone).toLocalDate()) hhmm(l.t, zone) else "${d.dayOfMonth}/${d.monthValue} ${hhmm(l.t, zone)}"
        return tr.s(T.loc_at, w) + if (at > 0 && l.t < at - 60_000) " " + tr.s(T.loc_before) else ""
    }
    const val MIN_FREE = 200L * 1024 * 1024
    const val MIN_KEEP_DAYS = 7

    /** base64url (no padding) of a target such as http://192.168.1.5:8770 or https://relay.example.workers.dev */
    fun encodeTarget(target: String): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(target.toByteArray(Charsets.UTF_8))

    private val HOST = Regex("^[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?$")

    /** Decodes + validates a target: only http/https, a plain host (no userinfo/path/query), optional port. Null if invalid. */
    fun decodeTarget(t: String): String? {
        if (t.isEmpty() || t.length > 300) return null
        val s = try { String(Base64.getUrlDecoder().decode(t), Charsets.UTF_8) } catch (e: IllegalArgumentException) { return null }
        val scheme = when {
            s.startsWith("http://") -> "http"
            s.startsWith("https://") -> "https"
            else -> return null
        }
        val rest = s.substring(scheme.length + 3)
        if (rest.isEmpty() || rest.any { it == '/' || it == '?' || it == '#' || it == '@' || it == '\\' || it.isWhitespace() }) return null
        val host = rest.substringBefore(":")
        val port = if (rest.contains(":")) rest.substringAfter(":") else null
        if (!HOST.matches(host) || host.length > 253) return null
        if (port != null) {
            if (port.isEmpty() || port.length > 5 || !port.all { it.isDigit() }) return null
            if (port.toInt() !in 1..65535) return null
        }
        return s
    }

    /** Only a target saved in the kid list (LAN address or relay host) may be forwarded to. */
    /** A saved kid's address, or the relay a LAN kid also syncs to (the page falls back to it, core.js relocate). */
    fun allowedTarget(kidsJson: String, target: String) = parseKids(kidsJson).any { it.target == target || it.relay == target }

    /** Pairing needs a not-yet-saved LAN target: only its hello probe and the pair call, nothing else. */
    fun allowedRequest(kidsJson: String, target: String, method: String, rest: String) =
        allowedTarget(kidsJson, target) || (target.startsWith("http://") && ((method == "GET" && rest == "/api/hello") || (method == "POST" && rest == "/api/pair")))
            || (target.startsWith("https://") && (isPairPath(method, rest) || isAuthPath(rest)))   // own relay too (2026-11-20): only the /p/ pairing & /auth/ calls

    /** "Pair from anywhere" (before the kid is saved): only the default relay's `/p/...` calls (docs/protocol.md "Pair over relay"). */
    const val DEFAULT_RELAY = "https://kg-relay.nikhil-s-archive.workers.dev"
    /** The relay killed 2026-11-17 (docs/decisions/remote.md): a kid saved with it can't be reached (its parent tokens died with it). */
    const val OLD_RELAY = "https://kidguard.99-hoangtran.workers.dev"
    /** Alternate relay hostname swap disabled cleanly for the configured default relay. */
    fun otherRelay(target: String): String? = null
    private val PAIR_PATH = Regex("^/p/(inv|\\d{6}/join|(\\d{6}|[0-9a-f]{16})/result)$")
    fun isPairPath(method: String, rest: String): Boolean = PAIR_PATH.matches(rest.substringBefore("?")) && (method == "POST") == !rest.endsWith("/result")
    private val AUTH_PATH = Regex("^/auth/(register|login|logout|kids|password)$")
    fun isAuthPath(rest: String): Boolean = AUTH_PATH.matches(rest.substringBefore("?"))

    /** Body cap of the shared-files routes (LAN 200 MB + slack); every other route keeps 512 KB. */
    const val MAX_FILE_BODY = 210L * 1024 * 1024
    private val RELAY_FILE = Regex("^/c/[^/]+/file$")
    /** LAN `/api/files…` and relay `/c/<id>/file` (rest = path after the target, query stripped). */
    fun isFilesPath(rest: String): Boolean { val p = rest.substringBefore("?"); return p == "/api/files" || p.startsWith("/api/files/") || RELAY_FILE.matches(p) }

    /** "/k/<t>/<rest>" -> (target, rest-with-leading-slash-and-query-stripped-by-caller). Null when malformed/invalid target. */
    private val UI = Regex("""/(?:assets|ui)/([a-z0-9][a-z0-9-]{0,40})\.(js|css)""")

    /** `/assets/<name>.js|css` (and legacy `/ui/<name>.js|css`) -> (asset path, Content-Type); anything else -> null. Same rule as the child's Safety.uiAsset. */
    fun uiAsset(path: String): Pair<String, String>? = UI.matchEntire(path)?.let { m ->
        "assets/${m.groupValues[1]}.${m.groupValues[2]}" to (if (m.groupValues[2] == "js") "text/javascript; charset=utf-8" else "text/css; charset=utf-8")
    }

    fun parseKidPath(path: String): Pair<String, String>? {
        if (!path.startsWith("/k/")) return null
        val body = path.substring(3)
        val slash = body.indexOf('/')
        if (slash <= 0) return null
        val target = decodeTarget(body.substring(0, slash)) ?: return null
        return target to body.substring(slash)   // rest starts with "/"
    }

    private val STATE_PATHS = Regex("^/(api/state|c/[0-9a-f]{16}/state)$")
    /** Only the state snapshot of a kid is cached (LAN /api/state, relay /c/<id>/state). */
    fun isStatePath(method: String, rest: String) = method == "GET" && STATE_PATHS.matches(rest)

    private val SAFE_TYPES = setOf("application/json", "text/plain", "image/jpeg", "image/png", "image/webp", "image/gif", "multipart/x-mixed-replace", "audio/aac", "audio/mp4", "audio/mpeg", "application/octet-stream")
    /**
     * The Content-Type the proxy hands to the WebView for something the phone answered (audit L31). The proxy origin has
     * the KGApp bridge, so a phone (or a shared file) answering `text/html` / SVG must not render there: anything outside
     * the few types the page really loads is served as a download (octet-stream). Parameters (charset) are kept.
     */
    fun safeType(t: String?): String {
        val base = t?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        return if (base in SAFE_TYPES) t!!.trim() else "application/octet-stream"
    }

    /**
     * Why the live request failed, for the page (header X-KG-Why): "net" = no answer (phone / network / relay unreachable),
     * "cf:1101" = Cloudflare's own error page (the relay worker itself is down: threw, killed, over limits),
     * "http:500" = the relay or phone answered with a server error. INCIDENT 2026-11-17: the relay was killed by
     * Cloudflare for 3 h and the page only said "lost connection", so the phone was blamed.
     */
    fun why(status: Int?, body: ByteArray?): String {
        if (status == null) return "net"
        val head = body?.let { String(it, 0, minOf(it.size, 200), Charsets.UTF_8) }.orEmpty()
        Regex("error code: (\\d{3,4})", RegexOption.IGNORE_CASE).find(head)?.let { return "cf:" + it.groupValues[1] }
        return "http:$status"
    }

    /** Serve the stored snapshot when the live request failed: network error / timeout / 5xx. */
    fun useCache(status: Int?, networkError: Boolean) = networkError || status == null || status >= 500

    /** Local calendar day of an epoch ms, "2026-11-06". */
    fun dayKey(ms: Long, zone: ZoneId = ZoneId.systemDefault()): String = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate().toString()

    /** Retention setting (0 = unlimited): days older than [keepDays] before [today] (inclusive window of keepDays days). */
    fun retentionDrop(days: Collection<String>, keepDays: Int, today: String): List<String> {
        if (keepDays <= 0) return emptyList()
        val oldest = java.time.LocalDate.parse(today).minusDays(keepDays.toLong() - 1).toString()
        return days.filter { it < oldest }
    }

    /**
     * Storage guard. [days] = (day, bytes that day uses across all kids). While free space < [minFree], drop the oldest
     * day, until enough is freed or only [minKeep] days remain. Returns the days to delete (oldest first).
     */
    fun storageDrop(days: List<Pair<String, Long>>, freeBytes: Long, minFree: Long = MIN_FREE, minKeep: Int = MIN_KEEP_DAYS): List<String> {
        val asc = days.sortedBy { it.first }
        val out = ArrayList<String>()
        var free = freeBytes
        var left = asc.size
        for ((d, bytes) in asc) {
            if (free >= minFree || left <= minKeep) break
            out.add(d); free += bytes; left--
        }
        return out
    }

    /** The page sends the state path with or without the leading slash. */
    fun normRest(p: String) = if (p.startsWith("/")) p else "/$p"

    // ---- background notifications ----

    class KidCfg(val name: String, val target: String, val via: String, val id: String, val token: String, val relay: String? = null, val relayId: String = "", val relayToken: String = "") {
        /** A LAN kid that also has relay credentials: reachable from other networks. */
        val hasRelay get() = relay != null && relayId.isNotEmpty() && relayToken.isNotEmpty()
        val key get() = "$target|$id"
    }

    fun parseKids(json: String): List<KidCfg> = try {
        val a = JSONArray(json)
        (0 until a.length()).mapNotNull {
            val o = a.optJSONObject(it) ?: return@mapNotNull null
            val target = decodeTarget(encodeTarget(o.optString("target"))) ?: return@mapNotNull null
            val via = o.optString("via")
            if (via != "lan" && via != "relay") return@mapNotNull null
            val ro = o.optJSONObject("relay")
            val relay = ro?.optString("url")?.takeIf { it.startsWith("https://") }?.let { decodeTarget(encodeTarget(it)) }
            KidCfg(o.optString("name", "").ifEmpty { "con" }, target, via, o.optString("id"), o.optString("token"), relay, ro?.optString("id") ?: "", ro?.optString("token") ?: "")
        }
    } catch (e: Exception) { emptyList() }

    /** Per kid, persisted between runs. */
    /** [open]: notifications still shown that stop being true later: notification key -> condition ([condOf]), cleared by [evaluate]. */
    class NotifyState(val seenIds: Set<String> = emptySet(), val lost: Boolean = false, val failSince: Long = 0L, val init: Boolean = false, val evInit: Boolean = false, val accOff: Boolean = false,
                      val open: Map<String, String> = emptyMap()) {
        fun toJson() = JSONObject().put("ids", JSONArray(seenIds.toList())).put("lost", lost).put("fail", failSince).put("init", init).put("ei", evInit).put("acc", accOff)
            .put("open", JSONObject(open)).toString()
        companion object {
            fun fromJson(s: String?): NotifyState = try {
                val o = JSONObject(s ?: "")
                val a = o.optJSONArray("ids") ?: JSONArray()
                val op = o.optJSONObject("open")
                NotifyState((0 until a.length()).map { a.getString(it) }.toSet(), o.optBoolean("lost"), o.optLong("fail"), o.optBoolean("init"), o.optBoolean("ei"), o.optBoolean("acc"),
                    op?.keys()?.asSequence()?.associateWith { op.optString(it) } ?: emptyMap())
            } catch (e: Exception) { NotifyState() }
        }
    }

    /** What one check saw for a kid. activityT = state.t (LAN) or relay `seen` (ms of the child's last sync), 0 = unknown. */
    /**
     * INCIDENT 2026-11-20: a released phone could not always tell the relay to forget it. Its last sync carries a "released" event
     * (kind, t); no later "releaseFail", the phone synced no later than 2 min after it and is quiet for 3 min since = released.
     */
    fun releasedQuietly(events: List<Pair<String, Long>>, seen: Long, now: Long): Boolean {
        val rel = events.filter { it.first == "released" }.maxOfOrNull { it.second } ?: return false
        if (events.any { it.first == "releaseFail" && it.second >= rel }) return false
        return seen <= rel + 120_000L && now - rel > 180_000L && now - seen > 180_000L
    }

    class Ev(val id: String, val text: String, val t: Long, val kind: String = "", val loc: Loc? = null,   // one state.events entry (v0.6); loc: v0.9.7 check-in
             val key: String = "")   // 0.9.25: a tamper condition (accoff / usageoff / home), gone from Seen.tamperOn = notification hidden
    class Loc(val lat: Double, val lng: Double, val t: Long)   // state.location (last fix)
    class Seen(val fetchOk: Boolean, val requests: List<Pair<String, Int>>, val activityT: Long, val sos: List<Pair<String, Long>> = emptyList(), val events: List<Ev> = emptyList(),
               val accOff: Boolean = false,   // v0.7 basic mode: the child turned KidGuard's accessibility off (no blocking)
               val loc: Loc? = null,
               val appReqs: Map<String, String> = emptyMap(),   // 0.9.16: request id -> app label of the open "may I open this app" requests (kind "app")
               val bedtime: Boolean = false,   // state.now.why == "bedtime": a phone that goes quiet now is just asleep
               val snap: WidgetLogic.Snap? = null,   // 0.9.22: what the home-screen widget shows ([KidWidget])
               val digest: dev.kidguard.Digest.Input? = null,   // evening summary data, null when the state could not be read
               val tamperOn: Set<String>? = null,   // 0.9.25 state.tamperOn: tamper conditions still true; null = older phone (nothing cleared)
               val nf: NfIn? = null)   // state.notifs (rule watch.notif): the kid's notifications mirrored here ([KidNotif])
    /** state.notifs read by the background check: rows, the kid's clock in that state, its `more` flag. */
    class NfIn(val rows: List<NfRow>, val t: Long, val more: Boolean)

    /** key: unique per event, used as notification id. [min]: a request's minutes; [loc]: the kid's last fix (SOS "show location"). */
    class Event(val key: String, val text: String, val min: Int = 0, val loc: Loc? = null,
                val app: Boolean = false,         // an "open this app" request: buttons Approve / Decline instead of minutes
                val important: Boolean = false,   // tamper / lost / released: the "requests" channel instead of the quiet "info" one
                val cond: String? = null,         // a tamper condition key (Ev.key): see [condOf]
                val at: Long = 0)                 // SOS: when it was pressed (the location note says if the fix is older)
    /** [clear]: notification keys to dismiss (the phone is back: "offline since" is no longer true). */
    class Outcome(val events: List<Event>, val state: NotifyState, val clear: List<String> = emptyList())
    /** Event kinds that matter as much as a request (C7). */
    fun importantKind(kind: String) = kind == "tamper" || kind == "lost" || kind == "released" || kind == "word"

    /** A failed fetch of a LAN kid says nothing while this phone is off Wi-Fi (mobile data cannot reach 192.168.x.x). */
    fun failCounts(via: String, onWifi: Boolean, hasRelay: Boolean = false, sameNet: Boolean = true) = via != "lan" || hasRelay || (onWifi && sameNet)

    /** True unless [target] is a private IPv4 literal outside every own (address, prefix); hostnames, Tailscale 100.x and no own address -> true. */
    fun onKidSubnet(target: String, own: List<Pair<String, Int>>): Boolean {
        fun ip(s: String): Long? {
            val p = s.split("."); if (p.size != 4) return null
            var v = 0L
            for (x in p) { val n = x.toIntOrNull() ?: return null; if (n !in 0..255) return null; v = v * 256 + n }
            return v
        }
        val host = Regex("^https?://(\\d{1,3}(?:\\.\\d{1,3}){3})").find(target)?.groupValues?.get(1) ?: return true
        val t = ip(host) ?: return true
        if (t shr 24 == 100L || own.isEmpty()) return true
        return own.any { (a, pre) ->
            val o = ip(a) ?: return@any false
            val mask = if (pre <= 0) 0L else (0xFFFFFFFFL shl (32 - pre.coerceAtMost(32))) and 0xFFFFFFFFL
            (o and mask) == (t and mask)
        }
    }

    /** Tamper keys that are a lasting condition (the phone lists them in state.tamperOn while true); others (boot, clock) are one-off. */
    val CONDS = setOf("accoff", "usageoff", "home")
    /** What makes notification [e] stale later: "r:<id>" request answered, "s:<id>" SOS acknowledged, "acc" back on, "t:<key>" condition gone. */
    fun condOf(e: Event): String? = when {
        e.key.startsWith("req:") -> "r:" + e.key.substring(4)
        e.key.startsWith("sos:") -> "s:" + e.key.substring(4)
        e.key == "acc" -> "acc"
        e.cond != null && e.cond in CONDS -> "t:" + e.cond
        else -> null
    }
    /** Is condition [c] over, judging by a good fetch [seen]? Unknown (older phone) = not over. */
    fun condOver(c: String, seen: Seen): Boolean = when {
        c == "acc" -> !seen.accOff
        c.startsWith("r:") -> seen.requests.none { it.first == c.substring(2) }
        c.startsWith("s:") -> seen.sos.none { it.first == c.substring(2) }
        c.startsWith("t:") -> seen.tamperOn != null && c.substring(2) !in seen.tamperOn
        else -> false
    }
    /** [open] plus the new [events] that can go stale, minus [cleared]; capped. */
    fun openAfter(open: Map<String, String>, events: List<Event>, cleared: Collection<String>): Map<String, String> =
        (open - cleared.toSet() + events.mapNotNull { e -> condOf(e)?.let { e.key to it } }).entries.toList().takeLast(100).associate { it.key to it.value }

    /** Notify once per event: a new child request id, and the transition to "lost > 30 min". */
    fun evaluate(name: String, seen: Seen, st: NotifyState, now: Long, failCounts: Boolean = true, tr: Tr): Outcome {
        if (!seen.fetchOk && !failCounts) return Outcome(emptyList(), st)   // unreachable for a reason that says nothing about the kid
        val events = ArrayList<Event>()
        val clear = ArrayList<String>()
        var ids = st.seenIds
        var lost = st.lost
        var failSince = st.failSince
        if (seen.fetchOk) {
            failSince = 0L
            // the first look at a kid only records what is already there (no burst of old requests)
            if (st.init) for ((id, min) in seen.requests) if (id !in ids)
                events.add(seen.appReqs[id]?.let { Event("req:$id", tr.s(T.ev_request_app, name, it), app = true) } ?: Event("req:$id", tr.q(T.ev_request, min, name, min), min))
            // SOS: also on the first look, unless it is old (the child may have pressed it before the app was set up)
            for ((id, t) in seen.sos) if ("s:$id" !in ids && now - t < (if (st.init) SOS_MAX_MS else SOS_FRESH_MS)) events.add(Event("sos:$id", tr.s(T.ev_sos, name, hhmm(t)), loc = seen.loc, at = t))
            // events (zones, battery, new app, clock): same rule as requests, plus a one-time silent look per kid so an app
            // update does not replay the 50 events a phone already holds; stale ones are recorded but not shown
            if (st.evInit) for (e in seen.events) if ("e:${e.id}" !in ids && now - e.t < EV_FRESH_MS) events.add(if (e.kind == "checkin") Event("ci:${e.id}", "$name: ${e.text}", loc = e.loc ?: seen.loc) else Event("ev:${e.id}", "$name: ${e.text}", cond = e.key.ifEmpty { null }, important = importantKind(e.kind)))
            val current = seen.sos.map { "s:" + it.first } + seen.requests.map { it.first } + seen.events.map { "e:" + it.id }
            ids = (ids + current).let { all -> if (all.size > 300) current.toSet() else all }
            val isLost = seen.activityT > 0 && now - seen.activityT > LOST_MS
            // asleep at bedtime is not news (the phone is switched off every night); coming back dismisses the notice
            // (only while the last contact is < 12 h old; `lost` stays false while silent so the notice still fires later)
            val quiet = seen.bedtime && now - seen.activityT < BEDTIME_QUIET_MS
            if (isLost && !lost && !quiet) events.add(Event("lost", tr.s(T.ev_offline, name, hhmm(seen.activityT))))
            if (!isLost && lost) clear.add("lost")
            lost = isLost && (lost || !quiet)   // already notified stays notified (no second notice, the clear still runs)
            // a 0.9.25 phone (tamperOn) sends its own "accessibility off" event: one notice, not two
            if (seen.accOff && !st.accOff && seen.tamperOn == null) events.add(Event("acc", tr.s(T.ev_acc_off, name), important = true))
            // stale notices go away (owner 2026-11-16: "đã bật lại trợ năng nhưng thông báo không tự ẩn"); a notice made in
            // this very check is never cleared by it
            for ((k, c) in st.open) if (condOver(c, seen) && events.none { it.key == k }) clear.add(k)
        } else {
            if (failSince == 0L) failSince = now
            val isLost = now - failSince > LOST_MS
            if (isLost && !lost) events.add(Event("lost", tr.s(T.ev_offline, name, hhmm(failSince))))
            if (isLost) lost = true
        }
        return Outcome(events, NotifyState(ids, lost, failSince, true, st.evInit || seen.fetchOk, if (seen.fetchOk) seen.accOff else st.accOff, openAfter(st.open, events, clear)), clear)
    }

    /**
     * FCM data message from the relay ({kind: sos|req, kid, eid: "s:<id>"|"r:<id>", t, min}) -> the same event the
     * background check would post (same key, so the same notification id), or null if unknown / already notified.
     */
    fun pushEvent(kids: List<KidCfg>, data: Map<String, String>, st: (KidCfg) -> NotifyState, now: Long = System.currentTimeMillis(), tr: Tr): Pair<KidCfg, Event>? {
        val k = pushKid(kids, data["kid"]) ?: return null
        val eid = data["eid"] ?: return null
        val seenId = seenIdOf(eid) ?: return null
        if (seenId in st(k).seenIds) return null
        val t = data["t"]?.toLongOrNull()?.takeIf { it > 0 } ?: now
        return when (data["kind"]) {
            "sos" -> k to Event("sos:" + eid.removePrefix("s:"), tr.s(T.ev_sos, k.name, hhmm(t)), at = t)
            "req" -> k to (data["min"]?.toIntOrNull() ?: 0).let { m -> Event("req:" + eid.removePrefix("r:"), tr.q(T.ev_request, m, k.name, m), m) }
            else -> null
        }
    }

    /** The id the background check stores in [NotifyState.seenIds] for a push eid ("s:x" stays, "r:x" -> "x"). */
    fun seenIdOf(eid: String): String? = when {
        eid.startsWith("s:") && eid.length > 2 -> eid
        eid.startsWith("r:") && eid.length > 2 -> eid.substring(2)
        else -> null
    }

    fun withSeen(st: NotifyState, id: String, posted: Event? = null) =
        NotifyState(st.seenIds + id, st.lost, st.failSince, st.init, st.evInit, st.accOff, openAfter(st.open, listOfNotNull(posted), emptyList()))

    /** FCM {kind: "ev", kid, ...} means "check this kid now" (the check itself notifies "<name>: <text>" once per event id). */
    fun pushCheckKid(kids: List<KidCfg>, data: Map<String, String>): KidCfg? =
        if (data["kind"] == "ev") pushKid(kids, data["kid"]) else null

    /**
     * Where this phone registers for push (target, id, token): a relay kid itself, or the relay a LAN / Tailscale kid also
     * syncs to (owner 2026-11-16: a LAN kid with a relay never registered, so its alerts waited for the 15-30 min check).
     */
    fun pushRoute(k: KidCfg): Triple<String, String, String>? = when {
        k.via == "relay" -> if (k.target == OLD_RELAY) null else Triple(k.target, k.id, k.token)
        k.hasRelay -> if (k.relay == OLD_RELAY) null else Triple(k.relay!!, k.relayId, k.relayToken)
        else -> null
    }
    // ---- kid notifications mirrored to this phone (rule watch.notif; FCM "nf" + state?nf=, and the 15-min check) ----

    /** One row of the kid's state.notifs: feed id (kid time ms x 1000 + n), kid time, app label, title, text, keyword hit. */
    data class NfRow(val id: Long, val t: Long, val app: String, val title: String, val text: String, val hit: Boolean)
    /** [show] oldest first; [more] = new rows older than these were left out (the state keeps 20); [cursor] = save this. */
    data class NfPlan(val show: List<NfRow>, val more: Boolean, val cursor: Long)
    /** What the kid's notification on this phone shows now: [lines] newest last, [extra] = lines pushed out, [more] = see [NfPlan.more]. */
    data class NfShown(val lines: List<String>, val extra: Int, val more: Boolean) {
        fun toJson(): String = JSONObject().put("l", JSONArray(lines)).put("x", extra).put("m", more).toString()
        companion object {
            fun fromJson(s: String?): NfShown? = runCatching { JSONObject(s!!) }.getOrNull()?.let { o ->
                val a = o.optJSONArray("l") ?: JSONArray()
                NfShown((0 until a.length()).map { a.optString(it) }, o.optInt("x"), o.optBoolean("m"))
            }
        }
    }
    const val NF_LINES = 6

    fun nfRows(a: JSONArray?): List<NfRow> = (0 until (a?.length() ?: 0)).mapNotNull { i ->
        val o = a!!.optJSONObject(i) ?: return@mapNotNull null
        val id = o.optLong("id").takeIf { it > 0 } ?: return@mapNotNull null
        NfRow(id, o.optLong("t"), o.optString("app").ifEmpty { o.optString("pkg") }.take(40), o.optString("title").take(80),
            o.optString("text").take(140), o.optString("hit").isNotEmpty())
    }

    /**
     * Which kid notifications to show. [cursor] = the feed id seen last; [firstLook] = none saved yet for this kid; [stateT] = the
     * kid's clock when it built the state (0 = unknown); [more] = the reply's / state's flag. First look, and a kid clock that
     * moved back (cursor > stateT + 60 s), only record where we are (no flood of old ones). Keyword rows (hit) are left out:
     * their `word` event notifies already. [more] counts only when every row is new (older new ones may be cut).
     */
    fun nfPlan(rows: List<NfRow>, cursor: Long, stateT: Long, firstLook: Boolean, more: Boolean = false): NfPlan {
        val top = rows.maxOfOrNull { it.id } ?: 0L
        if (firstLook || (stateT > 0 && cursor / 1000 > stateT + 60_000)) return NfPlan(emptyList(), false, maxOf(top, stateT * 1000))
        val fresh = rows.filter { it.id > cursor && !it.hit }.sortedBy { it.id }
        return NfPlan(fresh, more && fresh.isNotEmpty() && rows.all { it.id > cursor }, maxOf(cursor, top))
    }

    /** "Zalo · Mẹ: con về chưa" (title or text may be empty). */
    fun nfLine(r: NfRow): String = r.app + " · " + listOf(r.title, r.text).filter { it.isNotBlank() }.joinToString(": ")

    /** Adds [add] to what is still showing ([prev] null = dismissed / never shown): the newest [max] lines stay, the rest are counted. */
    fun nfMerge(prev: NfShown?, add: List<String>, more: Boolean, max: Int = NF_LINES): NfShown {
        val all = (prev?.lines ?: emptyList()) + add
        val drop = maxOf(0, all.size - max)
        return NfShown(all.drop(drop), (prev?.extra ?: 0) + drop, (prev?.more ?: false) || more)
    }

    /** The kid an FCM message is about: its `kid` is the relay id ([pushRoute]). */
    fun pushKid(kids: List<KidCfg>, relayId: String?): KidCfg? =
        if (relayId.isNullOrEmpty()) null else kids.firstOrNull { pushRoute(it)?.second == relayId }

    // ---- answering a request (0.9.16, contract C1 / C3) ----

    /**
     * The grant rule, same as the page's grant(min) and the phone's Grant.apply: while nothing special holds (state `now.why` is ""
     * or "daily") raise today's bonus; otherwise (bedtime, schedule, paused, ...) `passUntil = max(now, passUntil) + min`.
     * PIN fields are dropped (the page / phone keep their own). [nowWhy] null (an older phone, no `now`) = "".
     */
    fun grantRules(rules: JSONObject, nowWhy: String?, day: String, nowMs: Long, add: Int): JSONObject {
        if (nowWhy.isNullOrEmpty() || nowWhy == "daily") return Act.bonusRules(rules, day, add)
        val o = JSONObject(rules.toString())
        o.put("passUntil", maxOf(nowMs, o.optLong("passUntil")) + add * 60_000L)
        o.remove("pinHash"); o.remove("pinSet"); o.remove("pin")
        return o
    }

    /** Approving an app request: [pkg] joins `approved` and leaves `blocked` (full rules back, PIN fields dropped). */
    /** A website request (kind "web", host): the host goes on webAllow and off webBlock (same as the page's reqApprove). */
    fun approveWebRules(rules: JSONObject, host: String): JSONObject {
        val o = JSONObject(rules.toString())
        fun list(k: String) = o.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList()
        o.put("webAllow", JSONArray((list("webAllow") + host).distinct()))
        o.put("webBlock", JSONArray(list("webBlock").filter { it != host }))
        o.remove("pinHash"); o.remove("pinSet"); o.remove("pin")
        return o
    }
    fun approveAppRules(rules: JSONObject, pkg: String): JSONObject {
        val o = JSONObject(rules.toString())
        fun list(k: String) = o.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList()
        o.put("approved", JSONArray((list("approved") + pkg).distinct().sorted()))
        o.put("blocked", JSONArray(list("blocked").filter { it != pkg }))
        o.remove("pinHash"); o.remove("pinSet"); o.remove("pin")
        return o
    }

    // --- app update (same rules as the child's UpdateLogic) ---
    const val RELEASES = "https://github.com/nikhil-s-archive/kidguard/releases/latest"
    const val VERSION_TXT = "$RELEASES/download/${dev.kidguard.Release.VERSION_TXT}"
    const val LATEST_MANIFEST = "$RELEASES/download/${dev.kidguard.Release.MANIFEST}"
    const val LATEST_PARENT_APK = "$RELEASES/download/kidguard-parent.apk"
    /** Fixed-name release asset for this parent flavor (`free` vs `sub`). */
    fun parentAsset(sub: Boolean = false) = if (sub) "kidguard-parents-sub.apk" else "kidguard-parent.apk"
    fun latestParentApk(sub: Boolean = false) = "$RELEASES/download/${parentAsset(sub)}"
    /** The fixed-name asset of that tag (the app saves it as <asset>-<tag>.apk itself). */
    fun parentApk(tag: String, sub: Boolean = false) = "https://github.com/nikhil-s-archive/kidguard/releases/download/v$tag/${parentAsset(sub)}"
    fun parentApkRaw(tag: String, sub: Boolean = false) = "https://github.com/nikhil-s-archive/kidguard/releases/download/$tag/${parentAsset(sub)}"
    fun parentApkUrls(tag: String, sub: Boolean = false): List<String> =
        listOf(parentApk(tag, sub), parentApkRaw(tag, sub), latestParentApk(sub)).distinct()
    /** The release's checksum list (build.sh writes it: SHA-256 of every APK). */
    fun manifest(tag: String) = "https://github.com/nikhil-s-archive/kidguard/releases/download/v$tag/${dev.kidguard.Release.MANIFEST}"
    fun manifestRaw(tag: String) = "https://github.com/nikhil-s-archive/kidguard/releases/download/$tag/${dev.kidguard.Release.MANIFEST}"
    fun manifestUrls(tag: String): List<String> = listOf(manifest(tag), manifestRaw(tag), LATEST_MANIFEST).distinct()
    /** First token of a `shasum` line, lower-case hex, or null. */
    fun sha256Of(text: String): String? = dev.kidguard.Release.sha256Of(text)

    /** "0.9.0" from a `Location: …/releases/tag/v0.9.0` redirect, or null. */
    fun tagFromLocation(loc: String?): String? = dev.kidguard.Release.tagFromLocation(loc)

    /** True when [a] is a higher dotted version than [b]. */
    fun newer(a: String, b: String): Boolean {
        val x = a.split('.').map { it.toIntOrNull() ?: 0 }; val y = b.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) { val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }; if (d != 0) return d > 0 }
        return false
    }
}
