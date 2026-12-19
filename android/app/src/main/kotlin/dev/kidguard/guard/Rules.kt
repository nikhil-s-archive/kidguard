package dev.kidguard

import org.json.JSONArray
import org.json.JSONObject

/** A bedtime-like window on chosen days (ISO 1=Mon..7=Sun). It may cross midnight and then belongs to the day it starts. */
/** [tt]: made by the page from locked timetable periods (`ttLock`); enforced like any other window. */
data class Schedule(val name: String, val on: Boolean, val days: Set<Int>, val start: String, val end: String, val tt: Boolean = false) {
    fun toJson(): JSONObject = JSONObject().put("name", name).put("on", on).put("days", JSONArray(days.sorted()))
        .put("start", start).put("end", end).apply { if (tt) put("tt", true) }

    /** [dow]: ISO weekday of today. */
    fun active(minute: Int, dow: Int): Boolean {
        if (!on) return false
        val s = Rules.parseHm(start) ?: return false; val e = Rules.parseHm(end) ?: return false
        return when {
            s == e -> false
            s < e -> dow in days && minute in s until e
            else -> (dow in days && minute >= s) || ((if (dow == 1) 7 else dow - 1) in days && minute < e)
        }
    }

    companion object {
        fun fromJson(o: JSONObject): Schedule? {
            val st = o.optString("start", ""); val en = o.optString("end", "")
            if (Rules.parseHm(st) == null || Rules.parseHm(en) == null) return null
            val a = o.optJSONArray("days") ?: return null
            val days = (0 until a.length()).map { a.optInt(it, 0) }.filter { it in 1..7 }.toSet()
            if (days.isEmpty()) return null
            return Schedule(o.optString("name", "").take(40), o.optBoolean("on", true), days, st, en, o.optBoolean("tt", false))
        }
    }
}

/** A chore the child can offer in "Xin thêm giờ": +[min] minutes if the parent agrees. */
data class Chore(val id: String, val name: String, val min: Int) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("min", min)

    companion object {
        const val MAX = 20
        private val ID = Regex("[\\w-]{1,16}")
        fun fromJson(o: JSONObject): Chore? {
            val id = o.optString("id", ""); val name = o.optString("name", "").trim()
            val min = o.optInt("min", 0)
            if (!id.matches(ID) || name.isEmpty() || name.length > 40 || min !in 5..120) return null
            return Chore(id, name, min)
        }
    }
}

/** A place the parent is told about when the child arrives / leaves (circle of [r] metres). */
data class Zone(val id: String, val name: String, val lat: Double, val lng: Double, val r: Int, val wifi: List<String> = emptyList()) {   // wifi (0.9.90): BSSIDs that mean "inside" (WifiZoneLogic)
    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("lat", lat).put("lng", lng).put("r", r)
        .also { if (wifi.isNotEmpty()) it.put("wifi", JSONArray(wifi)) }

    companion object {
        const val MAX = 10
        private val ID = Regex("[\\w-]{1,16}")
        fun fromJson(o: JSONObject): Zone? {
            val id = o.optString("id", ""); val name = o.optString("name", "").trim().take(40)
            val lat = o.optDouble("lat", Double.NaN); val lng = o.optDouble("lng", Double.NaN)
            val r = o.optInt("r", 0)
            if (!id.matches(ID) || name.isEmpty() || lat.isNaN() || lng.isNaN() || lat !in -90.0..90.0 || lng !in -180.0..180.0 || r !in 50..2000) return null
            val wifi = o.optJSONArray("wifi")?.let { a -> WifiZoneLogic.cleanList((0 until a.length()).map { a.optString(it, "") }) } ?: emptyList()
            return Zone(id, name, lat, lng, r, wifi)
        }
    }
}

/**
 * Apps that share one daily limit ([min], 0 = none) and/or may only be used inside [hours] (empty = any time).
 * A group of one app is how a single app gets "only 19:00-20:00".
 */
data class AppGroup(val id: String, val name: String, val pkgs: Set<String>, val min: Int, val hours: List<Schedule>) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("pkgs", JSONArray(pkgs.sorted())).put("min", min)
        .put("hours", JSONArray().apply { hours.forEach { put(it.toJson()) } })

    /** Inside an allowed window now (or no windows set). */
    fun open(minute: Int, dow: Int): Boolean = hours.isEmpty() || hours.any { it.active(minute, dow) }

    companion object {
        const val MAX = 10
        const val MAX_PKGS = 100
        private val ID = Regex("[\\w-]{1,16}")
        fun fromJson(o: JSONObject): AppGroup? {
            val id = o.optString("id", ""); val name = o.optString("name", "").trim().take(40)
            if (!id.matches(ID) || name.isEmpty()) return null
            val pkgs = o.optJSONArray("pkgs")?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { Debloat.validPkg(it) } }
                ?.take(MAX_PKGS)?.toSet() ?: emptySet()
            val hours = o.optJSONArray("hours")?.let { a ->
                (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(Schedule::fromJson)?.copy(name = "", on = true) }.take(5)
            } ?: emptyList()
            return AppGroup(id, name, pkgs, o.optInt("min", 0).coerceIn(0, 24 * 60), hours)
        }
    }
}

/** Google Authenticator style codes (RFC 6238: HMAC-SHA1, 30 s, 6 digits). Pure, unit tested. */
object Totp {
    private const val B32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    /** Base32 (no padding, spaces / case ignored) -> bytes, or null when invalid or shorter than 80 bits. */
    fun decode(s: String): ByteArray? {
        val c = s.uppercase().filter { it != ' ' && it != '=' && it != '-' }
        if (c.isEmpty() || c.any { it !in B32 }) return null
        var buf = 0; var bits = 0
        val out = java.io.ByteArrayOutputStream()
        for (ch in c) {
            buf = (buf shl 5) or B32.indexOf(ch); bits += 5
            if (bits >= 8) { out.write((buf shr (bits - 8)) and 0xff); bits -= 8 }
        }
        return out.toByteArray().takeIf { it.size >= 10 }
    }

    fun code(key: ByteArray, counter: Long): String {
        val mac = javax.crypto.Mac.getInstance("HmacSHA1").apply { init(javax.crypto.spec.SecretKeySpec(key, "HmacSHA1")) }
        val h = mac.doFinal(java.nio.ByteBuffer.allocate(8).putLong(counter).array())
        val o = h[h.size - 1].toInt() and 0xf
        val bin = ((h[o].toInt() and 0x7f) shl 24) or ((h[o + 1].toInt() and 0xff) shl 16) or ((h[o + 2].toInt() and 0xff) shl 8) or (h[o + 3].toInt() and 0xff)
        return "%06d".format(bin % 1_000_000)
    }

    /**
     * The time step [code] matches within +-1 step of [nowMs] and after [lastUsed] (a code works once), else -1.
     */
    fun check(secret: String, code: String, nowMs: Long, lastUsed: Long): Long {
        val key = decode(secret) ?: return -1
        if (code.length != 6 || !code.all { it.isDigit() }) return -1
        val t = nowMs / 30_000
        for (step in longArrayOf(t, t - 1, t + 1)) if (step > lastUsed && code(key, step) == code) return step
        return -1
    }
}

/** What the parent set. Plain data + JSON, so the same shape travels over LAN and the relay. */
/**
 * A timed mode (0.9.22, "Sick day until 20:00"): [over] is a partial rules JSON (only [OVER_KEYS]) laid over the base rules
 * while now < [until] (epoch ms: timezone-free, so it ends at the same instant on the phone and on the parent's screen).
 * The phone reverts by itself, offline: [Rules.effective] ignores an expired mode, the tick drops it from the stored rules.
 * 0.9.90 [from] (epoch ms, 0 = already on): a planned mode ("Summer 1/6 - 31/8") changes nothing before it; the tick re-applies the policy at [from].
 */
data class Mode(val name: String, val until: Long, val over: JSONObject, val from: Long = 0) {
    fun active(nowMs: Long) = nowMs in from until until
    fun expired(nowMs: Long) = nowMs >= until
    fun toJson(): JSONObject = JSONObject().put("name", name).put("until", until).put("rules", over).also { if (from > 0) it.put("from", from) }

    companion object {
        const val NAME_MAX = 24
        /** What a mode may change. Everything else (PIN, lost mode, zones, launcher, DNS, ...) stays the base rules' business. */
        val OVER_KEYS = setOf("dailyMin", "dailyByDay", "appMin", "blocked", "allow", "bedtime", "bedByDay", "schedules", "groups",
            "blockNew", "noInstall", "monitor", "windDown", "oneMore", "noIncognito", "webBlock", "webAllow")

        fun fromJson(o: JSONObject?): Mode? {
            o ?: return null
            val until = o.optLong("until", 0)
            val name = Notes.clean(o.optString("name", ""), NAME_MAX)
            if (until <= 0 || name.isBlank()) return null
            val src = o.optJSONObject("rules") ?: JSONObject()
            val over = JSONObject()
            OVER_KEYS.forEach { k -> if (src.has(k)) over.put(k, src.get(k)) }
            val from = o.optLong("from", 0).takeIf { it in 1 until until } ?: 0   // a bad / later-than-until start = start now
            return Mode(name, until, over, from)
        }
    }
}

data class Rules(
    val rev: Long = 0,                       // ms of the last edit; the newer one wins
    val dailyMin: Int = 0,                   // 0 = no daily limit
    val appMin: Map<String, Int> = emptyMap(),
    val blocked: Set<String> = emptySet(),
    val bedtimeOn: Boolean = false,
    val bedStart: String = "21:30",
    val bedEnd: String = "06:30",
    val allow: Set<String> = emptySet(),     // never blocked by daily / bedtime / pause
    val pausedUntil: Long = 0,
    val bonusDay: String = "",
    val bonusMin: Int = 0,
    val noInstall: Boolean = false,
    val noDebug: Boolean = false,
    val pinShot: Boolean = true,             // wrong on-device admin PIN 3x -> one front-camera photo for the parents (Shot.kt)
    val hideApp: Boolean = true,             // parent-controlled: auto-hide KidGuard's launcher icon after setup
    val pinHash: String = "",                // hash of the parent PIN, guards "pair another device" on the child (never sent to the parent)
    val pinSalt: String = "",                // "" = legacy sha256("kg:"+pin); else iterated sha256 with this salt
    val dailyByDay: List<Int> = emptyList(), // Monday..Sunday minutes, or empty; replaces dailyMin when present
    // daily limit switched off for now (page switch, 0.9.54): the limit that was on, kept so one switch brings it back.
    // While set, dailyMin = 0 and dailyByDay = [] (so every reader just sees "no limit"); the phone only keeps it.
    val dailySavedMin: Int = -1,             // -1 = not paused
    val dailySavedBy: List<Int> = emptyList(),
    val schedules: List<Schedule> = emptyList(),
    // 2026-11-23 timetable locks (page only reads / writes them): the cells the parent locked ("1:am:0" = Monday, morning,
    // period 1) and the bells they were turned into schedules with (sig), so the page can tell the kid changed the bells.
    val ttCells: List<String> = emptyList(),
    val ttSig: String = "",
    val blockNew: Boolean = false,           // apps installed after setup stay blocked until approved
    val approved: Set<String> = emptySet(),
    val lockLocation: Boolean = true,
    val noAirplane: Boolean = true,
    val safeDns: String = "",                // Private DNS host, "" = off
    val safeDnsPauseUntil: Long = 0,         // epoch ms: while now < this the phone behaves as if safeDns were "" (0 = no pause)
    val noVpn: Boolean = false,
    val noIncognito: Boolean = false,        // Chrome/Edge managed config: no incognito tabs (Device Owner)
    val webBlock: List<String> = emptyList(),  // Chrome/Edge URLBlocklist hosts; "*" = every site except webAllow (WebLogic)
    val webAllow: List<String> = emptyList(),
    val frpIds: List<String> = emptyList(),  // Google account IDs (digits) that can unlock the phone after a factory reset; empty = Google default (Device Owner, Android 11+)
    val tsKeep: Boolean = false,             // Ts.keep: bring a dropped Tailscale back (off: someone's own Tailscale is left alone)              // Device Owner: DISALLOW_CONFIG_VPN (no VPN apps / settings for the child)
    val vpnPause: Set<String> = VpnPauseLogic.DEFAULT,   // apps that refuse to run with a VPN up: Tailscale off while they are used (VpnPause)
    val accPause: Set<String> = AccPauseLogic.DEFAULT,
    val devPause: Set<String> = DevPauseLogic.DEFAULT,   // apps that refuse USB / wireless debugging: Developer options off while used (DevOpts.pause)   // bank apps: our accessibility service is off while they are used (AccPause)
    val tcpPause: Set<String> = DevPauseLogic.TCP_DEFAULT,   // apps that refuse adb over the network (service.adb.tcp.port set): `adb usb` while used; the port comes back only with Wi-Fi (DevOpts.pause)
    val trackMin: Int = 5,                   // location history every N minutes: 0 (off), 1, 5, 10, 15, 30, 60 (default 5 since 0.9.14, was 10)
    val showWatching: Boolean = false,       // child sees "parent is watching / controlling" while the screen / camera is viewed
    val autoUpdate: Boolean = true,          // daily check of GitHub releases; owner installs silently, basic asks the child
    val chores: List<Chore> = emptyList(),   // max 20
    val zones: List<Zone> = emptyList(),     // max 10
    val hidden: Set<String> = emptySet(),    // preinstalled apps the parent hid (owner only), max Debloat.MAX_HIDDEN
    val groups: List<AppGroup> = emptyList(), // max AppGroup.MAX
    val calls: CallRule = CallRule(),        // incoming-call screening (Calls.kt): block off|unknown|hidden + allow list
    val unlockMin: Int = 30,                 // minutes an Authenticator code unlocks on the child phone: 15, 30, 60, 120
    val windGray: Boolean = false,           // v0.9.7 wind-down: grayscale from windMin before bedtime until it ends
    val windMin: Int = 30,                   // WindDown.STEPS
    val windNudge: Boolean = false,          // "10 minutes to bedtime" notification
    val lockMsg: String = "",                // v0.9.7 lock-screen owner info (owner only), Notes.MSG_MAX
    val lockContact: String = "",
    val blockNote: String = "",              // v0.9.7 parent note on the block message, Notes.NOTE_MAX
    val launcher: LauncherRule = LauncherRule(), // v0.9.9 kid launcher (HomeActivity), owner only
    val kidClean: Boolean = false,           // the child may tap "Dọn dẹp" on the main screen (Policy.clearCaches only, KidClean)
    val monitor: Boolean = false,            // "monitor only": measure + report, never suspend / bounce / grey out; decide() still runs (state.wouldBlock)
    val passUntil: Long = 0,                 // 0.9.16 "more time": until this ms everything but blocked / new is lifted (Grant.apply, like unlockUntil but from the parent)
    val bedByDay: List<String> = emptyList(), // 0.9.16 bedtime per night: 7 x "HH:mm-HH:mm" or "" (Mon..Sun = the night STARTING that day); empty = bedStart/bedEnd every night
    val oneMore: Boolean = true,             // 0.9.16 the child may take +1 minute once per lock period (Guard.oneMore)
    val lostOn: Boolean = false,             // 0.9.16 lost mode (Policy / Guard)
    val lostMsg: String = "",                // lock-screen text in lost mode, LOST_MSG_MAX
    val lostPhone: String = "",              // number to call, LOST_PHONE_MAX
    val lostLock: Boolean = true,            // 0.9.21 lost mode locks the phone (+ message card) on enter and every unlock
    val lostRing: Boolean = true,            // 0.9.21 lost mode rings 5 min every 15 min (locating is always on)
    val watchApps: Set<String> = emptySet(),   // 0.9.90 apps the parent is told about the first time the child opens them each day (event `watchOpen`); alert only, nothing to undo on release
    val speedAlert: Int = 0,                 // 0.9.90 km/h, 0 = off: event `speed` after 3 good GPS fixes in a row over it (SpeedLogic); alert only, nothing to undo on release
    val unusualAlert: Boolean = true,        // 0.9.90 event `unusual`: an app far above its 7-day average / a new app used a lot (UnusualLogic)
    val urgentOpen: Boolean = true,          // 0.9.82 the child may open an app urgently, protection paused while it is open (Urgent, 2/day, parent told)
    val msgs: List<String> = emptyList(),    // 0.9.21 the parent's own quick messages (page + watch), MSGS_MAX x MSG_MAX
    val mode: Mode? = null,                  // 0.9.22 timed mode: overrides for a while, then gone by itself (see Mode)
    val watch: WatchRule = WatchRule(),      // 0.9.29 what the parent may read (Monitoring registry: the child is told of each)
) {
    /**
     * The rules the phone enforces at [nowMs]: the base rules with an active [mode] laid over them. Expired or no mode = the
     * base without the mode. PIN, rev and the mode itself never come from the override.
     */
    fun effective(nowMs: Long): Rules {
        val m = mode ?: return this
        if (m.expired(nowMs) || m.over.length() == 0) return copy(mode = null)
        if (!m.active(nowMs)) return this   // planned, not started: the base rules, the mode stays stored
        val j = toJson(persist = true)
        j.remove("mode")
        m.over.keys().forEach { k -> j.put(k, m.over.get(k)) }
        return fromJson(j).copy(pinHash = pinHash, pinSalt = pinSalt, rev = rev, mode = m)
    }

    /** The Private DNS host that should be active at [nowMs]: "" while paused or off. */
    fun dnsHost(nowMs: Long = System.currentTimeMillis()): String = if (nowMs < safeDnsPauseUntil) "" else safeDns

    /** [persist] = true also writes pinHash/pinSalt (only for this phone's own storage). The default is safe to send to a parent: it has `pinSet` only. */
    fun toJson(persist: Boolean = false): JSONObject = JSONObject()
        .put("rev", rev).put("dailyMin", dailyMin)
        .put("appMin", JSONObject().apply { appMin.forEach { (k, v) -> put(k, v) } })
        .put("blocked", JSONArray(blocked.sorted()))
        .put("bedtime", JSONObject().put("on", bedtimeOn).put("start", bedStart).put("end", bedEnd))
        .put("allow", JSONArray(allow.sorted()))
        .put("pausedUntil", pausedUntil)
        .put("bonus", JSONObject().put("day", bonusDay).put("min", bonusMin))
        .put("noInstall", noInstall).put("noDebug", noDebug).put("pinShot", pinShot).put("hideApp", hideApp)
        .put("pinSet", pinHash.isNotBlank())
        .put("dailyByDay", JSONArray(dailyByDay))
        .apply { if (dailySavedMin >= 0) put("dailySaved", JSONObject().put("min", dailySavedMin).put("byDay", JSONArray(dailySavedBy))) }
        .put("schedules", JSONArray().apply { schedules.forEach { put(it.toJson()) } })
        .put("ttLock", JSONObject().put("cells", JSONArray(ttCells)).put("sig", ttSig))
        .put("blockNew", blockNew).put("approved", JSONArray(approved.sorted()))
        .put("lockLocation", lockLocation).put("noAirplane", noAirplane).put("frpIds", JSONArray(frpIds)).put("safeDns", safeDns).put("safeDnsPauseUntil", safeDnsPauseUntil).put("noVpn", noVpn).put("noIncognito", noIncognito).put("webBlock", JSONArray(webBlock)).put("webAllow", JSONArray(webAllow)).put("tsKeep", tsKeep).put("trackMin", trackMin).put("vpnPause", JSONArray(vpnPause.sorted())).put("accPause", JSONArray(accPause.sorted())).put("devPause", JSONArray(devPause.sorted())).put("tcpPause", JSONArray(tcpPause.sorted()))
        .put("showWatching", showWatching).put("autoUpdate", autoUpdate)
        .put("chores", JSONArray().apply { chores.forEach { put(it.toJson()) } })
        .put("zones", JSONArray().apply { zones.forEach { put(it.toJson()) } })
        .put("hidden", JSONArray(hidden.sorted()))
        .put("groups", JSONArray().apply { groups.forEach { put(it.toJson()) } }).put("unlockMin", unlockMin).put("calls", calls.toJson())
        .put("windDown", JSONObject().put("gray", windGray).put("min", windMin).put("nudge", windNudge))
        .put("lockInfo", JSONObject().put("msg", lockMsg).put("contact", lockContact)).put("blockNote", blockNote)
        .put("launcher", launcher.toJson()).put("monitor", monitor).put("kidClean", kidClean)
        .put("passUntil", passUntil).put("bedByDay", JSONArray(bedByDay)).put("oneMore", oneMore)
        .put("lostOn", lostOn).put("lostMsg", lostMsg).put("lostPhone", lostPhone).put("lostLock", lostLock).put("lostRing", lostRing).put("watchApps", JSONArray(watchApps.sorted())).put("unusualAlert", unusualAlert).put("urgentOpen", urgentOpen).put("speedAlert", speedAlert)
        .put("msgs", JSONArray(msgs)).put("watch", watch.toJson())
        .also { if (mode != null) it.put("mode", mode.toJson()) }
        .also { if (persist) it.put("pinHash", pinHash).put("pinSalt", pinSalt) }

    /** True when [pin] matches the stored hash (legacy or salted). False when no PIN is set. */
    fun checkPin(pin: String): Boolean =
        pinHash.isNotBlank() && java.security.MessageDigest.isEqual(hashPin(pin, pinSalt).toByteArray(), pinHash.toByteArray())

    companion object {
        fun salt8() = ByteArray(8).also { java.security.SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        private val HEX = "0123456789abcdef".toCharArray()
        /** Lower-case hex. A table, not "%02x".format: 10 000 PIN rounds x 32 formats took ~2 s on an old phone. */
        fun hex(b: ByteArray): String {
            val c = CharArray(b.size * 2)
            for (i in b.indices) { val v = b[i].toInt() and 0xff; c[2 * i] = HEX[v ushr 4]; c[2 * i + 1] = HEX[v and 15] }
            return String(c)
        }
        fun sha256(s: String): String = hex(java.security.MessageDigest.getInstance("SHA-256").digest(s.toByteArray()))

        /** Salt "" = the old unsalted form; else sha256 iterated 10 000 times (same output as before, one digest reused). */
        fun hashPin(pin: String, salt: String): String {
            if (salt.isEmpty()) return sha256("kg:$pin")
            val md = java.security.MessageDigest.getInstance("SHA-256")
            val sb = salt.toByteArray()
            var h = md.digest("$salt:$pin".toByteArray())
            val buf = ByteArray(64 + sb.size)
            System.arraycopy(sb, 0, buf, 64, sb.size)
            repeat(9_999) {
                // h + salt, where h is the 64-char hex of the previous round
                for (i in h.indices) { val v = h[i].toInt() and 0xff; buf[2 * i] = HEX[v ushr 4].code.toByte(); buf[2 * i + 1] = HEX[v and 15].code.toByte() }
                h = md.digest(buf)
            }
            return hex(h)
        }

        fun fromJson(o: JSONObject): Rules {
            val bed = o.optJSONObject("bedtime") ?: JSONObject()
            val bonus = o.optJSONObject("bonus") ?: JSONObject()
            val appMin = mutableMapOf<String, Int>()
            o.optJSONObject("appMin")?.let { m -> m.keys().forEach { k -> m.optInt(k, 0).takeIf { it > 0 }?.let { appMin[k] = it } } }
            // the page sends a new PIN in plain ("pin"); only a salted hash is kept
            val newPin = o.optString("pin", "").filter { it.isDigit() }.takeIf { it.length >= 4 }
            val salt = if (newPin != null) salt8() else o.optString("pinSalt", "").filter { it.isLetterOrDigit() }
            return Rules(
                rev = o.optLong("rev", 0),
                dailyMin = o.optInt("dailyMin", 0).coerceIn(0, 24 * 60),
                appMin = appMin,
                blocked = o.optJSONArray("blocked").strings(),
                bedtimeOn = bed.optBoolean("on", false),
                bedStart = bed.optString("start", "21:30").takeIf { parseHm(it) != null } ?: "21:30",
                bedEnd = bed.optString("end", "06:30").takeIf { parseHm(it) != null } ?: "06:30",
                allow = o.optJSONArray("allow").strings(),
                pausedUntil = o.optLong("pausedUntil", 0),
                bonusDay = bonus.optString("day", ""),
                bonusMin = bonus.optInt("min", 0).coerceIn(0, 24 * 60),
                noInstall = o.optBoolean("noInstall", false),
                noDebug = o.optBoolean("noDebug", false),
                pinShot = o.optBoolean("pinShot", true),
                pinHash = if (newPin != null) hashPin(newPin, salt) else o.optString("pinHash", ""),
                pinSalt = if (newPin != null || o.optString("pinHash", "").isNotEmpty()) salt else "",
                dailySavedMin = o.optJSONObject("dailySaved")?.optInt("min", 0)?.coerceIn(0, 24 * 60) ?: -1,
                dailySavedBy = o.optJSONObject("dailySaved")?.optJSONArray("byDay")?.let { a ->
                    (0 until a.length()).map { a.optInt(it, 0).coerceIn(0, 24 * 60) }.takeIf { l -> l.size == 7 }
                } ?: emptyList(),
                dailyByDay = o.optJSONArray("dailyByDay")?.let { a ->
                    (0 until a.length()).map { a.optInt(it, 0).coerceIn(0, 24 * 60) }.takeIf { l -> l.size == 7 }
                } ?: emptyList(),
                schedules = o.optJSONArray("schedules")?.let { a ->
                    (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(Schedule::fromJson) }.take(20)
                } ?: emptyList(),
                ttCells = o.optJSONObject("ttLock")?.optJSONArray("cells").strings().filter { Regex("[1-7]:(am|pm)(:[0-7])?").matches(it) }.distinct().take(120),
                ttSig = (o.optJSONObject("ttLock")?.optString("sig", "") ?: "").take(400),
                chores = o.optJSONArray("chores")?.let { a ->
                    (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(Chore::fromJson) }.distinctBy { it.id }.take(Chore.MAX)
                } ?: emptyList(),
                zones = o.optJSONArray("zones")?.let { a ->
                    (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(Zone::fromJson) }.distinctBy { it.id }.take(Zone.MAX)
                } ?: emptyList(),
                hidden = o.optJSONArray("hidden").strings().filter { Debloat.validPkg(it) }.sorted().take(Debloat.MAX_HIDDEN).toSet(),
                groups = o.optJSONArray("groups")?.let { a ->
                    (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(AppGroup::fromJson) }.distinctBy { it.id }.take(AppGroup.MAX)
                } ?: emptyList(),
                unlockMin = o.optInt("unlockMin", 30).takeIf { it in UNLOCK_STEPS } ?: 30,
                windGray = o.optJSONObject("windDown")?.optBoolean("gray", false) ?: false,
                windMin = o.optJSONObject("windDown")?.optInt("min", 30)?.takeIf { it in WindDown.STEPS } ?: 30,
                windNudge = o.optJSONObject("windDown")?.optBoolean("nudge", false) ?: false,
                lockMsg = Notes.clean(o.optJSONObject("lockInfo")?.optString("msg", "") ?: "", Notes.MSG_MAX),
                lockContact = Notes.clean(o.optJSONObject("lockInfo")?.optString("contact", "") ?: "", Notes.MSG_MAX),
                blockNote = Notes.clean(o.optString("blockNote", ""), Notes.NOTE_MAX),
                launcher = LauncherRule.fromJson(o.optJSONObject("launcher")),
                monitor = o.optBoolean("monitor", false),
                kidClean = o.optBoolean("kidClean", false),
                passUntil = o.optLong("passUntil", 0).coerceAtLeast(0),
                bedByDay = o.optJSONArray("bedByDay")?.let { a ->
                    (0 until a.length()).map { a.optString(it, "").trim() }.takeIf { l -> l.size == 7 && l.all { it.isEmpty() || parseBedDay(it) != null } }
                } ?: emptyList(),
                oneMore = o.optBoolean("oneMore", true),
                lostOn = o.optBoolean("lostOn", false),
                lostMsg = Notes.clean(o.optString("lostMsg", ""), LOST_MSG_MAX),
                lostPhone = Notes.clean(o.optString("lostPhone", ""), LOST_PHONE_MAX),
                mode = Mode.fromJson(o.optJSONObject("mode")),
                watch = WatchRule.fromJson(o.optJSONObject("watch")),
                msgs = o.optJSONArray("msgs").strings().map { Notes.clean(it, MSG_MAX) }.filter { it.isNotBlank() }.distinct().take(MSGS_MAX),
                lostLock = o.optBoolean("lostLock", true),
                lostRing = o.optBoolean("lostRing", true),
                watchApps = o.optJSONArray("watchApps").strings(),
                unusualAlert = o.optBoolean("unusualAlert", true),
                speedAlert = SpeedLogic.clean(o.optInt("speedAlert", 0)),
                urgentOpen = o.optBoolean("urgentOpen", true),
                blockNew = o.optBoolean("blockNew", false),
                approved = o.optJSONArray("approved").strings(),
                lockLocation = o.optBoolean("lockLocation", true),
                noAirplane = o.optBoolean("noAirplane", true),
                showWatching = o.optBoolean("showWatching", false),
                hideApp = o.optBoolean("hideApp", true),
                autoUpdate = o.optBoolean("autoUpdate", true),
                noVpn = o.optBoolean("noVpn", false),
                noIncognito = o.optBoolean("noIncognito", false),
                webBlock = WebLogic.list(o.optJSONArray("webBlock")),
                webAllow = WebLogic.list(o.optJSONArray("webAllow")).filter { it != WebLogic.ALL },
                frpIds = Frp.ids(o.optJSONArray("frpIds")),
                tsKeep = o.optBoolean("tsKeep", false),
                calls = CallRule.fromJson(o.optJSONObject("calls")),
                vpnPause = if (o.has("vpnPause")) o.optJSONArray("vpnPause").strings().take(100).toSet() else VpnPauseLogic.DEFAULT,
                accPause = if (o.has("accPause")) o.optJSONArray("accPause").strings().take(100).toSet() else AccPauseLogic.DEFAULT,
                devPause = if (o.has("devPause")) o.optJSONArray("devPause").strings().take(100).toSet() else DevPauseLogic.DEFAULT,
                tcpPause = if (o.has("tcpPause")) o.optJSONArray("tcpPause").strings().take(100).toSet() else DevPauseLogic.TCP_DEFAULT,
                trackMin = o.optInt("trackMin", 5).takeIf { it in TRACK_STEPS } ?: 5,
                safeDnsPauseUntil = o.optLong("safeDnsPauseUntil", 0).coerceAtLeast(0),
                safeDns = o.optString("safeDns", "").trim().lowercase().takeIf { it.matches(DNS_HOST) } ?: "",
            )
        }

        const val LOST_MSG_MAX = 200
        const val MSGS_MAX = 12
        const val MSG_MAX = 120
        const val LOST_PHONE_MAX = 20

        /** "21:30-06:30" -> (1290, 390), or null. */
        fun parseBedDay(s: String): Pair<Int, Int>? {
            val p = s.split("-")
            if (p.size != 2) return null
            val a = parseHm(p[0].trim()) ?: return null; val b = parseHm(p[1].trim()) ?: return null
            return a to b
        }

        val TRACK_STEPS = setOf(0, 1, 5, 10, 15, 30, 60)
        val UNLOCK_STEPS = setOf(15, 30, 60, 120)
        private val DNS_HOST = Regex("[a-z0-9]([a-z0-9.-]{0,251}[a-z0-9])?")

        /** ISO weekday (1=Mon..7=Sun) of "yyyy-MM-dd", or 1 if unparsable. Pure, no java.time (old API levels). */
        fun isoDow(day: String): Int {
            val p = day.split("-").mapNotNull { it.toIntOrNull() }
            if (p.size != 3) return 1
            val y = if (p[1] <= 2) p[0] - 1 else p[0]
            val t = intArrayOf(0, 3, 2, 5, 0, 3, 5, 1, 4, 6, 2, 4)
            val sun0 = (y + y / 4 - y / 100 + y / 400 + t[(p[1] - 1).coerceIn(0, 11)] + p[2]) % 7   // 0=Sunday
            return if (sun0 == 0) 7 else sun0
        }

        private fun JSONArray?.strings(): Set<String> =
            if (this == null) emptySet() else (0 until length()).mapNotNull { optString(it).takeIf { s -> s.isNotBlank() } }.toSet()

        /** "21:30" -> 1290 minutes, or null. */
        fun parseHm(s: String): Int? {
            val p = s.split(":")
            if (p.size != 2) return null
            val h = p[0].toIntOrNull() ?: return null
            val m = p[1].toIntOrNull() ?: return null
            return if (h in 0..23 && m in 0..59) h * 60 + m else null
        }

        /** Is minute-of-day [now] inside [start, end), the window may cross midnight. */
        fun inWindow(now: Int, start: Int, end: Int): Boolean = when {
            start == end -> false
            start < end -> now in start until end
            else -> now >= start || now < end
        }
    }
}

/** Today's daily limit in minutes without bonus (0 = none): the weekday entry of dailyByDay when present. */
fun baseLimitMin(r: Rules, today: String): Int = if (r.dailyByDay.size == 7) r.dailyByDay[Rules.isoDow(today) - 1] else r.dailyMin

/**
 * Which launcher apps to suspend right now, and why. Pure, so it is unit-tested.
 * [usageMs]: foreground ms today per package. [launchable]: apps with a launcher icon. [protected]: never touched.
 * [newApps]: installed after setup (only looked at when blockNew). Priority: blocked > appLimit > groupHours > groupLimit > new > paused > schedule > bedtime > daily.
 * [unlockUntil]: an Authenticator code was entered on the child phone; until then only "blocked" and "new" stay.
 */
fun decide(
    r: Rules, usageMs: Map<String, Long>, minuteOfDay: Int, nowMs: Long, today: String,
    launchable: Set<String>, protected: Set<String>, newApps: Set<String> = emptySet(), unlockUntil: Long = 0,
): Map<String, String> {
    val out = linkedMapOf<String, String>()
    val free = protected + r.allow
    for (p in r.blocked) if (p !in protected) out[p] = "blocked"
    for ((p, min) in r.appMin) if (p !in protected && p !in out && (usageMs[p] ?: 0) >= min * 60_000L) out[p] = "appLimit"
    val dow = Rules.isoDow(today)
    for (g in r.groups) {
        val why = when {
            !g.open(minuteOfDay, dow) -> "groupHours"
            g.min > 0 && g.pkgs.sumOf { usageMs[it] ?: 0L } >= g.min * 60_000L -> "groupLimit"
            else -> null
        } ?: continue
        for (p in g.pkgs) if (p !in protected && p !in out) out[p] = why
    }
    if (r.blockNew) for (p in newApps) if (p !in free && p !in r.approved && p !in out) out[p] = "new"

    val bed = bedEndNow(r, minuteOfDay, today) != null
    val sched = r.schedules.any { it.active(minuteOfDay, dow) }
    val paused = r.pausedUntil > nowMs
    val base = baseLimitMin(r, today)
    val limit = base + if (r.bonusDay == today) r.bonusMin else 0
    val used = usageMs.filterKeys { it in launchable && it !in free }.values.sum()
    val overDaily = base > 0 && used >= limit * 60_000L
    val all = when { paused -> "paused"; sched -> "schedule"; bed -> "bedtime"; overDaily -> "daily"; else -> null }
    if (all != null) for (p in launchable) if (p !in free && p !in out) out[p] = all
    if (maxOf(unlockUntil, r.passUntil) > nowMs) out.entries.removeAll { it.value != "blocked" && it.value != "new" }
    return out
}

/**
 * Minute of day when the bedtime that is active at [minute] ends, or null when none is. With [Rules.bedByDay] the entry of the
 * night that STARTED the same day applies from its start to midnight; the early-morning part belongs to the previous day's entry.
 */
fun bedEndNow(r: Rules, minute: Int, today: String): Int? {
    if (!r.bedtimeOn) return null
    if (r.bedByDay.size != 7) {
        val s = Rules.parseHm(r.bedStart) ?: return null; val e = Rules.parseHm(r.bedEnd) ?: return null
        return e.takeIf { Rules.inWindow(minute, s, e) }
    }
    val i = Rules.isoDow(today) - 1
    Rules.parseBedDay(r.bedByDay[i])?.let { (s, e) ->
        if (s < e) { if (minute in s until e) return e } else if (s > e && minute >= s) return e
    }
    Rules.parseBedDay(r.bedByDay[(i + 6) % 7])?.let { (s, e) -> if (s > e && minute < e) return e }
    return null
}

/** (start, end) minutes of the night that starts on [today] (bedByDay entry, else bedStart/bedEnd), null when bedtime is off or that night has none. */
fun bedTonight(r: Rules, today: String): Pair<Int, Int>? {
    if (!r.bedtimeOn) return null
    if (r.bedByDay.size == 7) return Rules.parseBedDay(r.bedByDay[Rules.isoDow(today) - 1])
    val s = Rules.parseHm(r.bedStart) ?: return null; val e = Rules.parseHm(r.bedEnd) ?: return null
    return s to e
}

/** Like [bedTonight] for the day after [today] (per-day bedtime only; null otherwise). A start just after midnight belongs to it. */
fun bedTomorrow(r: Rules, today: String): Pair<Int, Int>? {
    if (!r.bedtimeOn || r.bedByDay.size != 7) return null
    return Rules.parseBedDay(r.bedByDay[Rules.isoDow(today) % 7])
}

/** Why the phone as a whole is limited right now ([why] "" = free), until when (ms, 0 = unknown) and the schedule [name]. Contract C2. */
data class NowWhy(val why: String, val until: Long, val name: String = "") {
    fun toJson(): JSONObject = JSONObject().put("why", why).put("until", until).put("name", name)
}

/**
 * The phone-wide reason, same inputs as decide(). lost > paused > schedule > bedtime > daily; a pass ("pass" = passUntil,
 * "code" = Authenticator unlockUntil) lifts all of them except lost, so while one is in force it is the answer.
 */
fun nowWhy(
    r: Rules, minuteOfDay: Int, nowMs: Long, today: String, usageMs: Map<String, Long>,
    launchable: Set<String>, protected: Set<String>, unlockUntil: Long = 0,
): NowWhy {
    if (r.lostOn) return NowWhy("lost", 0)
    val minStart = nowMs - nowMs % 60_000L
    val tz = java.util.TimeZone.getDefault()
    // wall-clock end: a DST change in between moves the instant by the offset change (else "until" is 1 h off that day)
    fun at(endMinute: Int) = (minStart + (((endMinute - minuteOfDay) % 1440 + 1440) % 1440).let { if (it == 0) 1440 else it } * 60_000L)
        .let { u -> u + tz.getOffset(minStart) - tz.getOffset(u) }
    val pass = r.passUntil.takeIf { it > nowMs } ?: 0L
    val code = unlockUntil.takeIf { it > nowMs } ?: 0L
    if (pass > 0 || code > 0) return if (code > pass) NowWhy("code", code) else NowWhy("pass", pass)
    if (r.pausedUntil > nowMs) return NowWhy("paused", r.pausedUntil)
    val dow = Rules.isoDow(today)
    val act = r.schedules.filter { it.active(minuteOfDay, dow) }
    if (act.isNotEmpty()) {
        val s = act.maxByOrNull { (((Rules.parseHm(it.end) ?: 0) - minuteOfDay) % 1440 + 1440) % 1440 }!!
        return NowWhy("schedule", at(Rules.parseHm(s.end) ?: 0), s.name)
    }
    bedEndNow(r, minuteOfDay, today)?.let { return NowWhy("bedtime", at(it)) }
    val base = baseLimitMin(r, today)
    if (base > 0) {
        val free = protected + r.allow
        val used = usageMs.filterKeys { it in launchable && it !in free }.values.sum()
        if (used >= (base + if (r.bonusDay == today) r.bonusMin else 0) * 60_000L) return NowWhy("daily", at(0))
    }
    return NowWhy("", 0)
}

/** What is actually enforced: [would] (decide()'s result), or nothing in monitor-only mode. Pure. */
fun enforced(r: Rules, would: Map<String, String>): Map<String, String> = if (r.monitor) emptyMap() else would

/** ms of use left today against the daily limit, or -1 when there is none. */
fun dailyLeftMs(r: Rules, usageMs: Map<String, Long>, today: String, launchable: Set<String>, protected: Set<String>): Long {
    val base = baseLimitMin(r, today)
    if (base <= 0) return -1
    val free = protected + r.allow
    val used = usageMs.filterKeys { it in launchable && it !in free }.values.sum()
    val limit = (base + if (r.bonusDay == today) r.bonusMin else 0) * 60_000L
    return (limit - used).coerceAtLeast(0)
}

/** Location history filter, pure so it is unit-tested. */
object Track {
    const val MIN_MOVE_M = 30.0
    const val MAX_GAP_MS = 60 * 60_000L
    const val KEEP_MS = 7 * 24 * 3_600_000L
    const val MAX_POINTS = 3000              // 7 days: still = 1 point / 10 min (1008), moving at the 1-min step ~2 h a day (840)
    const val STILL_GAP_MS = 10 * 60_000L    // same spot: one point per 10 min whatever the step (owner 2026-11-11: 1-min step)

    /** Metres between two points (haversine). */
    fun meters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6_371_000.0
        val p1 = Math.toRadians(lat1); val p2 = Math.toRadians(lat2)
        val a = Math.sin((p2 - p1) / 2).let { it * it } + Math.cos(p1) * Math.cos(p2) * Math.sin(Math.toRadians(lon2 - lon1) / 2).let { it * it }
        return 2 * r * Math.asin(Math.sqrt(a))
    }

    /**
     * Same-spot points are kept once per interval (minus slack for a late tick), at least [STILL_GAP_MS] apart, so a
     * child sitting at school on the 1-min step does not add 60 points an hour; leaving is still exact (Store.addTrack
     * keeps the last unstored same-spot fix and stores it just before the first moved point).
     */
    fun gapFor(everyMin: Int): Long = (everyMin * 60_000L - 90_000L).coerceIn(STILL_GAP_MS, MAX_GAP_MS)

    const val BAD_ACC_M = 150                // a cell-tower fix: never counts as moving, only fills a gap

    /**
     * Moved, not GPS jitter (owner 2026-11-11: indoors a still phone wanders 20-60 m): the distance beats both fixes'
     * accuracy radius and [MIN_MOVE_M]. Accuracy 0 = unknown (old points) = no extra margin.
     */
    fun moved(lastLat: Double, lastLon: Double, lastAcc: Int, lat: Double, lon: Double, acc: Int): Boolean =
        acc in 0..BAD_ACC_M && meters(lastLat, lastLon, lat, lon) >= maxOf(MIN_MOVE_M, maxOf(lastAcc, acc).toDouble())

    /** Store a new point? Yes when there is none yet, it [moved] from the last stored one, or >= [gapMs] passed. */
    fun shouldStore(lastT: Long?, lastLat: Double, lastLon: Double, t: Long, lat: Double, lon: Double, gapMs: Long = MAX_GAP_MS,
                    lastAcc: Int = 0, acc: Int = 0): Boolean =
        lastT == null || t - lastT >= gapMs || moved(lastLat, lastLon, lastAcc, lat, lon, acc)
}

/** Pure guards for the LAN server and the PIN / pairing brute-force limits (unit tested). */
object Safety {
    /** 0 while [fails] < [free]; then [baseMs], doubling per extra failure, capped at 64x. */
    fun backoffMs(fails: Int, free: Int, baseMs: Long): Long =
        if (fails < free) 0 else baseMs shl minOf(fails - free, 6)

    /** PIN: 5 free tries, then 5, 10, 20, 30 min, then 30 min per try (owner 2026-11-15: a longer lock only hurts the parent). */
    const val PIN_LOCK_MAX_MS = 30 * 60_000L
    fun pinLockMs(fails: Int): Long = minOf(backoffMs(fails, 5, 5 * 60_000L), PIN_LOCK_MAX_MS)

    /** Wrong PIN tries left before the lockout, given [fails] so far (0 = the next wrong one locks). */
    fun pinTriesLeft(fails: Int): Int = maxOf(0, 5 - fails)

    /** Pairing: every 3rd wrong guess (code or PIN) makes a new code and blocks for 30 s, 60 s, … (cap 5 min) */
    const val PAIR_BLOCK_MAX_MS = 5 * 60_000L
    fun pairBlockMs(fails: Int): Long = if (fails > 0 && fails % 3 == 0) minOf(backoffMs(fails / 3, 1, 30_000L), PAIR_BLOCK_MAX_MS) else 0

    private val UI = Regex("""/(?:assets|ui)/([a-z0-9][a-z0-9-]{0,40})\.(js|css)""")

    /** `/assets/<name>.js|css` (and legacy `/ui/<name>.js|css`) -> (asset path, Content-Type); anything else (traversal, other dirs) -> null. */
    fun uiAsset(path: String): Pair<String, String>? = UI.matchEntire(path)?.let { m ->
        "assets/${m.groupValues[1]}.${m.groupValues[2]}" to (if (m.groupValues[2] == "js") "text/javascript; charset=utf-8" else "text/css; charset=utf-8")
    }

    private fun portOk(p: String) = p.isEmpty() || (p.startsWith(":") && p.length in 2..6 && p.drop(1).all { it.isDigit() })
    private val V4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")
    private val LABEL = Regex("[a-z0-9-]{1,63}")

    /**
     * Host header check against DNS rebinding: a web page can only reach us under a name its attacker controls,
     * i.e. a public dotted domain. Allowed: IP literals, localhost, single-label LAN / MagicDNS names, *.ts.net.
     */
    fun hostOk(raw: String?): Boolean {
        val h0 = raw?.trim()?.lowercase() ?: return true    // HTTP/1.0 clients send none
        if (h0.isEmpty()) return true
        if (h0.startsWith("[")) return h0.substringBefore("]").drop(1).matches(Regex("[0-9a-z:.%]+")) && portOk(h0.substringAfter("]", ""))
        if (!portOk(h0.substring(h0.indexOf(':').let { if (it < 0) h0.length else it }))) return false
        val h = h0.substringBefore(":").trimEnd('.')
        return h == "localhost" || h.matches(V4) || h.matches(LABEL) || (h.endsWith(".ts.net") && h.split('.').all { it.matches(LABEL) })
    }

    /**
     * CORS for /api: only a page served by another KidGuard phone on the LAN / tailnet may read our answers, so a
     * parent's browser can manage several phones from one page. Origin must be plain http with a host that [hostOk]
     * takes and, for IP literals, a private / CGNAT / loopback / link-local address: a public web site never qualifies.
     */
    fun corsOriginOk(raw: String?): Boolean {
        val o = raw?.trim()?.lowercase() ?: return false
        if (!o.startsWith("http://")) return false
        val hp = o.removePrefix("http://")
        if (hp.isEmpty() || hp.contains('/') || !hostOk(hp)) return false
        if (hp.startsWith("[")) {
            val a = hp.substringBefore("]").drop(1)
            return a == "::1" || a.startsWith("fe80:") || a.startsWith("fc") || a.startsWith("fd")
        }
        val h = hp.substringBefore(":").trimEnd('.')
        if (!h.matches(V4)) return true   // localhost, single-label LAN names, *.ts.net (hostOk already refused public names)
        val b = h.split('.').map { it.toInt() }
        if (b.any { it > 255 }) return false
        return b[0] == 10 || b[0] == 127 || (b[0] == 172 && b[1] in 16..31) || (b[0] == 192 && b[1] == 168) ||
            (b[0] == 169 && b[1] == 254) || (b[0] == 100 && b[1] in 64..127)
    }
}
