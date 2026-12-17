package dev.kidguard

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom

/**
 * Everything the child keeps, in device-protected storage. No component is directBootAware, so the guard starts on
 * BOOT_COMPLETED (after the first unlock), not before.
 */
class Store private constructor(private val app: Context) {
    private val p: SharedPreferences =
        app.createDeviceProtectedStorageContext().getSharedPreferences("kg", Context.MODE_PRIVATE)

    @get:Synchronized val id: String
        get() = p.getString("id", null) ?: randomHex(8).also { p.edit().putString("id", it).apply() }

    private var rulesRaw: String? = null; private var rulesObj: Rules? = null
    /** A stored JSON string as is: a cheap "did it change" key (no parse). */
    @Synchronized fun raw(k: String): String = p.getString(k, "") ?: ""
    /** Sticky notes (StickyNotes.kt): the JSON array as stored. */
    @Synchronized fun stickyRaw(): String = p.getString("sticky", "[]") ?: "[]"
    /** The shared sticky-notes button: {"side":"l"|"r","y":0..1}. */
    @Synchronized fun stickyBtnRaw(): String = p.getString("stickyBtn", "{}") ?: "{}"
    @Synchronized fun setStickyBtnRaw(v: String) { if (v.isEmpty()) p.edit().remove("stickyBtn").apply() else p.edit().putString("stickyBtn", v).apply() }
    @Synchronized fun setStickyRaw(v: String) { if (v == "[]") p.edit().remove("sticky").apply() else p.edit().putString("sticky", v).apply() }

    /**
     * What is ENFORCED now: the stored rules with an active timed mode laid over them (Rules.effective). Read-only on purpose:
     * every writer (setRules, release, PIN, Telegram edits) works on [baseRules] or a mode would be baked into the base.
     */
    val rules: Rules
        @Synchronized get() {
            val e = modeRules()
            // "Mở gấp" (Urgent): while the child's urgent app is allowed, it is on every pause list (all pause paths read these)
            val u = UrgentLogic.active(p.getString("urgentPkg", null), p.getLong("urgentUntil", 0L), System.currentTimeMillis())?.takeIf { e.urgentOpen } ?: return e
            if (e === urgBase && u == urgPkg) urgObj?.let { return it }
            return UrgentLogic.overlay(e, u).also { urgBase = e; urgPkg = u; urgObj = it }
        }
    private var urgBase: Rules? = null; private var urgPkg: String? = null; private var urgObj: Rules? = null
    private fun modeRules(): Rules {
            val b = baseRules; val m = b.mode ?: return b
            val now = System.currentTimeMillis()
            if (b === effBase && now < effUntil) effObj?.let { return it }
            return b.effective(now).also { effBase = b; effObj = it; effUntil = if (now < m.from) m.from else m.until }
        }
    private var effBase: Rules? = null; private var effObj: Rules? = null; private var effUntil = 0L

    /** "Mở gấp": the app allowed now (pkg) until [urgentUntil]; uses today as "yyyy-MM-dd:n" ([UrgentLogic.left]). */
    @get:Synchronized val urgentPkg: String? get() = p.getString("urgentPkg", null)
    @get:Synchronized val urgentUntil: Long get() = p.getLong("urgentUntil", 0L)
    @get:Synchronized val urgentUses: String get() = p.getString("urgentUses", "") ?: ""
    @Synchronized fun setUrgent(pkg: String?, until: Long, uses: String? = null) {
        p.edit().apply { if (pkg == null) remove("urgentPkg") else putString("urgentPkg", pkg) }.putLong("urgentUntil", until)
            .apply { if (uses != null) putString("urgentUses", uses) }.apply()
    }

    /** The stored rules as the parent sees and edits them (incl. `mode`). */
    @get:Synchronized @set:Synchronized var baseRules: Rules
        get() {
            // parsed once per stored string: Rules is immutable, and the launcher + Guard read it many times a minute
            // (1-5 ms of JSON per read on an Oppo A5s)
            val raw = p.getString("rules", null)
            if (raw == rulesRaw) rulesObj?.let { return it }
            val parsed = raw?.let { runCatching { Rules.fromJson(JSONObject(it)) }.getOrNull() }
            if (parsed == null && raw != null) {
                // unreadable (a torn write): the last readable copy, not "no limits" (audit L3); the parents hear of it
                val good = p.getString("rulesGood", null)?.let { g -> runCatching { Rules.fromJson(JSONObject(g)) }.getOrNull() }
                if (raw != rulesBad) { rulesBad = raw; runCatching { event("tamper", if (good != null) R.string.ev_rules_bad_restored else R.string.ev_rules_bad) } }
                if (good != null) { p.edit().putString("rules", p.getString("rulesGood", null)).apply(); rulesRaw = null; rulesObj = null; return good }
            }
            return (parsed ?: Rules()).also { rulesRaw = raw; rulesObj = it }
        }
        set(v) { val j = v.toJson(persist = true).toString(); p.edit().putString("rules", j).putString("rulesGood", j).apply() }
    private var rulesBad: String? = null

    /** Tokens of paired parent browsers. Kept as sha256, the token itself only lives in the parent's browser. */
    @Synchronized fun tokenOk(t: String?): Boolean = !t.isNullOrBlank() && sha256(t) in tokenHashes()
    @Synchronized fun tokenHashes(): Set<String> = p.getStringSet("tokens", emptySet())!!.toSet()
    @Synchronized fun addToken(): String {
        val t = randomHex(24)
        p.edit().putStringSet("tokens", tokenHashes() + sha256(t)).apply()
        return t
    }
    /** The AI token ([AiScope]): only its sha256, made by the parent page. "" = none. Dropped with every paired token. */
    @get:Synchronized val aiHash: String get() = p.getString("aiHash", "")!!
    @Synchronized fun aiOk(t: String?): Boolean = !t.isNullOrBlank() && aiHash.isNotEmpty() && sha256(t) == aiHash
    @Synchronized fun setAiHash(h: String): Boolean { if (h.isNotEmpty() && !Regex("^[0-9a-f]{64}$").matches(h)) return false; p.edit().putString("aiHash", h).apply(); return true }
    @Synchronized fun clearTokens() { pending.clear(); p.edit().remove("aiHash").remove("tokens").remove("relayToken").remove("relayId").remove("relayShared").remove("relayPar").remove("relayDrop").remove("relayNext").remove("devs").apply() }

    /** Name / first seen / last seen of each paired token (keyed by its sha256), see [Paired]. */
    @Synchronized private fun devMeta(): Map<String, Paired.Dev> {
        val o = runCatching { JSONObject(p.getString("devs", "{}")!!) }.getOrDefault(JSONObject())
        return o.keys().asSequence().associateWith { k -> o.getJSONObject(k).let { Paired.Dev(it.optString("n"), it.optLong("a"), it.optLong("l")) } }
    }
    @Synchronized private fun putDevMeta(m: Map<String, Paired.Dev>) {
        val o = JSONObject(); m.forEach { (k, d) -> o.put(k, JSONObject().put("n", d.name).put("a", d.at).put("l", d.last)) }
        p.edit().putString("devs", o.toString()).apply()
    }
    /** A request with a valid paired token: remember the device (name from the page's X-KG-Name header, first time only) and when it was last seen. */
    @Synchronized fun touchDevice(t: String?, name: String?) {
        if (t.isNullOrBlank()) return
        val h = sha256(t); if (h !in tokenHashes()) return
        val m = devMeta(); val n = Paired.touch(m, h, System.currentTimeMillis(), name)
        if (n !== m) putDevMeta(n)
    }
    /** state.devices; [selfToken] marks the caller's own row. */
    @Synchronized fun devices(selfToken: String? = null): JSONArray {
        val a = JSONArray()
        Paired.rows(tokenHashes(), devMeta(), selfToken?.takeIf { it.isNotBlank() }?.let { sha256(it) }).forEach {
            a.put(JSONObject().put("id", it.id).put("name", it.name).put("at", it.at).put("last", it.last).also { o -> if (it.self) o.put("self", true) })
        }
        return a
    }
    /** Revokes one paired device by [id]. If it held the relay link, the relay link dies with it. False = no such device. */
    @Synchronized fun unpair(id: String): Boolean {
        val hs = tokenHashes(); val h = Paired.find(hs, id) ?: return false
        val e = p.edit().putStringSet("tokens", hs - h)
        if (relayToken.isNotBlank() && sha256(relayToken) == h) e.remove("relayToken").remove("relayId").remove("relayShared")
        else if (relayToken.isNotBlank()) e.putBoolean("relayShared", true)   // the removed device may still hold the shared relay link (H3): Relay rekeys it
        // its own relay parent token (minted for it, `relay {mint}`) goes with it on the next rekey
        relayPar().optString(h).takeIf { it.isNotEmpty() }?.let { id ->
            e.putString("relayPar", relayPar().apply { remove(h) }.toString())
            e.putString("relayDrop", (relayDrop() + id).takeLast(12).joinToString(","))
        }
        e.commit()
        putDevMeta(Paired.prune(devMeta(), hs - h))
        return true
    }

    /** The token the child uses with the relay: one of the paired ones, shown to the parent as a link. */
    @get:Synchronized @set:Synchronized var relayToken: String
        get() = p.getString("relayToken", "")!!
        set(v) { p.edit().putString("relayToken", v).apply() }
    /** True after a device was removed while a relay link exists: that device may still hold the shared link, so the parent should rotate it ([rotateRelay]). */
    @get:Synchronized val relayShared: Boolean get() = relayToken.isNotBlank() && p.getBoolean("relayShared", false)
    /** New relay id + token; the old token is revoked. The link the page shows changes, every old link stops working. */
    @Synchronized fun rotateRelay() {
        val old = relayToken
        val keep = tokenHashes() - (if (old.isNotBlank()) sha256(old) else "")
        p.edit().putStringSet("tokens", keep).remove("relayShared").remove("relayPar").remove("relayDrop").remove("relayNext").commit()   // a new id = a new worker object: its parent rows start empty
        putDevMeta(Paired.prune(devMeta(), keep))
        val t = addToken()
        p.edit().putString("relayToken", t).putString("relayId", randomHex(8)).commit()
        touchDevice(t, "relay")
    }
    /** LAN device (sha256 of its token) -> the relay parent id (12 hex) the phone minted for it (`relay {mint:true}`). */
    @Synchronized fun relayPar(): JSONObject = runCatching { JSONObject(p.getString("relayPar", "{}")!!) }.getOrDefault(JSONObject())
    @Synchronized fun setRelayPar(lanToken: String, id: String) { p.edit().putString("relayPar", relayPar().put(sha256(lanToken), id).toString()).apply() }
    /** Relay parent ids of removed LAN devices, dropped on the worker with the next rekey. */
    @Synchronized fun relayDrop(): List<String> = p.getString("relayDrop", "")!!.split(',').filter { it.length == 12 }
    /**
     * The worker took [t] as the new kid token on the same relay id (`POST rekey`): the old token stops (relay and LAN),
     * parents keep their own relay tokens, [relayShared] and the drop list clear.
     */
    @Synchronized fun rekeyRelay(t: String) {
        val old = relayToken
        val keep = tokenHashes() - (if (old.isNotBlank()) sha256(old) else "") + sha256(t)
        p.edit().putStringSet("tokens", keep).putString("relayToken", t).remove("relayShared").remove("relayDrop").remove("relayNext").commit()
        putDevMeta(Paired.prune(devMeta(), keep))
        touchDevice(t, "relay")
    }
    /** The kid token asked for in a rekey not confirmed yet (see Relay.rekey). */
    @get:Synchronized @set:Synchronized var relayNext: String
        get() = p.getString("relayNext", "")!!
        set(v) { p.edit().putString("relayNext", v).commit() }
    /** "<relay id> <pinHash>" the worker last answered `pv: "ok"` to: the proof (`pvo`) for the next PIN change. */
    @get:Synchronized @set:Synchronized var relayPvOk: String
        get() = p.getString("relayPvOk", "")!!
        set(v) { p.edit().putString("relayPvOk", v).apply() }
    /** The relay's name for this phone; new with each relay token, so a revoked link can't come back. */
    @get:Synchronized @set:Synchronized var relayId: String
        get() = p.getString("relayId", "")!!
        set(v) { p.edit().putString("relayId", v).apply() }
    /**
     * Relay on by default: once a parent has paired, a phone that never had a relay setting gets the shared relay
     * ([Relay.DEFAULT_URL]) with its own id/token. A parent turning the relay off stores "" (key present) = never again.
     * True = just turned on.
     */
    @Synchronized fun defaultRelay(): Boolean {
        // Legacy / killed relay URL moves to the configured default relay (same id + token).
        val curUrl = p.getString("relayUrl", "")?.trim()?.trimEnd('/') ?: ""
        if (curUrl == Relay.OLD_URL) {
            p.edit().putString("relayUrl", Relay.DEFAULT_URL).apply(); return true
        }
        if (Flavor.HOME || !p.getBoolean("everPaired", false) || p.contains("relayUrl") || relayToken.isNotBlank()) return false
        val t = addToken()
        p.edit().putString("relayUrl", Relay.DEFAULT_URL).putString("relayToken", t).putString("relayId", randomHex(8)).apply()
        touchDevice(t, "relay")
        return true
    }
    @get:Synchronized @set:Synchronized var relayUrl: String
        get() = p.getString("relayUrl", "")!!
        set(v) { p.edit().putString("relayUrl", v.trim().trimEnd('/')).apply() }

    // Pairing: a 6-digit code, open for 10 minutes; open by itself while nobody is paired.
    @Synchronized fun pairCode(): String? {
        val open = !p.getBoolean("everPaired", false) || p.getLong("pairUntil", 0) > System.currentTimeMillis()
        if (!open) return null
        return p.getString("pairCode", null) ?: newPairCode()
    }
    @Synchronized fun openPairing() { newPairCode(); p.edit().putLong("pairUntil", System.currentTimeMillis() + 10 * 60_000).putInt("wrong", 0).remove("pairBlock").apply() }
    /** When an opened pairing window (after the first pairing) closes; 0 = closed or never paired. */
    @Synchronized fun pairOpenUntil(): Long =
        if (!p.getBoolean("everPaired", false)) 0 else p.getLong("pairUntil", 0).takeIf { it > System.currentTimeMillis() } ?: 0
    @Synchronized fun closePairing() { p.edit().remove("pairUntil").remove("pairCode").putInt("wrong", 0).remove("pairBlock").apply() }
    @Synchronized fun newPairCode(): String {
        val c = (SecureRandom().nextInt(900_000) + 100_000).toString()
        p.edit().putString("pairCode", c).apply()
        return c
    }

    /** ms until the parent PIN may be tried again (0 = now). Shared by the child screen and `/api/pair`. */
    @Synchronized fun pinLockLeft(): Long = lockLeft("pinLock")

    // Lockouts count on the monotonic clock (basic mode can change the wall clock); after a reboot the wall clock is the
    // only thing left, capped at the original length (audit L6, [Lockout]).
    private fun bootCount(): Int = runCatching { android.provider.Settings.Global.getInt(app.contentResolver, "boot_count", -1) }.getOrDefault(-1)
    private fun lockLeft(key: String): Long {
        val wall = p.getLong(key, 0); if (wall == 0L) return 0
        return Lockout.left(wall, p.getLong(key + "E", 0), p.getInt(key + "B", -2), bootCount(), System.currentTimeMillis(),
            android.os.SystemClock.elapsedRealtime(), p.getLong(key + "D", Long.MAX_VALUE))
    }
    private fun SharedPreferences.Editor.putLock(key: String, lockMs: Long, now: Long): SharedPreferences.Editor =
        if (lockMs > 0) putLong(key, now + lockMs).putLong(key + "E", android.os.SystemClock.elapsedRealtime() + lockMs).putInt(key + "B", bootCount()).putLong(key + "D", lockMs)
        else clearLock(key)
    private fun SharedPreferences.Editor.clearLock(key: String): SharedPreferences.Editor = remove(key).remove(key + "E").remove(key + "B").remove(key + "D")

    /**
     * PIN checks (this, [checkAdmin], [checkCmdPin], [tryPair]) queue on [pinGate], not on the Store monitor: the
     * 10k-round hash must not stall tick / state readers while someone spams PINs (audit L4). Lock order: pinGate, then Store.
     */
    private val pinGate = Any()

    /** ms until the PIN may be typed again ON this phone (the child-side admin has its own counter, audit A6.2: a child cannot lock the parents' remote access). */
    @Synchronized fun localPinLockLeft(): Long = lockLeft("aPinLock")
    /** Wrong PIN tries left on this phone's own counter ([checkAdmin]) / the parent counter ([checkParentPin]); shown in the PIN dialogs. */
    @Synchronized fun localPinTriesLeft(): Int = Safety.pinTriesLeft(p.getInt("aPinFails", 0))
    @Synchronized fun pinTriesLeft(): Int = Safety.pinTriesLeft(p.getInt("pinFails", 0))
    /** Same for an Authenticator code typed on this phone. */
    @Synchronized fun localUnlockLockLeft(): Long = lockLeft("aUnlockLock")

    /** Checks the parent PIN with the lockout: true = right; false = wrong or locked (see [pinLockLeft]). Remote use (page, relay, pairing). */
    fun checkParentPin(pin: String): Boolean = checkPinCounter(pin, "pinFails", "pinLock", true)

    /**
     * The parent PIN typed in a dialog ON this phone (pairing, full setup, focus): the phone's own counter, so a child
     * guessing on the phone never locks the parents' remote access (stuck audit 2026-11-17: these dialogs used the remote
     * counter, 5 wrong tries locked the page out 5-30 min). Check [localPinLockLeft] / [localPinTriesLeft].
     */
    fun checkPinOnPhone(pin: String): Boolean = checkLocalPin(pin)

    /** The PIN typed on the child phone ([checkAdmin]): own counter and lockout. */
    private fun checkLocalPin(pin: String): Boolean = checkPinCounter(pin, "aPinFails", "aPinLock", false)

    /** One more wrong code on counter [failsKey]: the count and the backoff lock ([Safety.pinLockMs]) written in one commit. */
    private fun bumpFail(failsKey: String, lockKey: String, now: Long = System.currentTimeMillis()): Pair<Int, Long> {
        val f = p.getInt(failsKey, 0) + 1
        val lock = Safety.pinLockMs(f)
        p.edit().putInt(failsKey, f).putLock(lockKey, lock, now).commit()
        return f to lock
    }

    private fun checkPinCounter(pin: String, failsKey: String, lockKey: String, remote: Boolean): Boolean = synchronized(pinGate) {
        if (lockLeft(lockKey) > 0) return false
        val ok = rules.checkPin(pin)   // the slow hash, outside the Store monitor
        synchronized(this) {
            if (ok) {
                p.edit().putInt(failsKey, 0).clearLock(lockKey).commit()
                if (pinResetAt > 0) { clearPinReset(); log(R.string.log_pin_reset_cancel) }   // whoever knows the PIN is still here: no reset
                return true
            }
            val (f, lock) = bumpFail(failsKey, lockKey)
            if (lock > 0) log(if (remote) R.string.log_pin_wrong else R.string.log_pin_wrong_local, f, (lock / 60_000).toInt())
        }
        false
    }

    /**
     * Pairing a parent browser. Needs the code shown on the child's screen, and the parent PIN once one is set
     * (the child can see the code, never the PIN). Every 3rd wrong guess makes a new code and blocks for a while.
     * Returns the token, or null with [lastPairError] = closed | wait | pin locked | wrong pin | wrong code.
     */
    fun tryPair(code: String, pin: String, newPin: String = "", viaInvite: Boolean = false): String? = synchronized(pinGate) { tryPairLocked(code, pin, newPin, viaInvite) }
    @Synchronized private fun tryPairLocked(code: String, pin: String, newPin: String, viaInvite: Boolean): String? {
        val now = System.currentTimeMillis()
        if (p.getLong("pairBlock", 0) > now) { lastPairError = "wait"; return null }
        if (viaInvite && everPaired) { lastPairError = "closed"; return null }   // an invite only pairs a phone with no parent
        if (!viaInvite) {   // a provisioning invite is the parent's own secret (QR): it replaces the code
            val want = pairCode() ?: run { lastPairError = "closed"; return null }
            if (code.trim() != want) { pairFail(now); lastPairError = "wrong code"; return null }
        }
        // after the code: anyone could otherwise send wrong PINs and keep the PIN (and new pairings) locked
        var set = PendingPin("", "")
        when (val c = PairPin.decide(rules.pinHash.isNotBlank(), newPin)) {
            is PairPin.Check.Bad -> { lastPairError = c.error; return null }   // no PIN yet: this pairing must set one
            is PairPin.Check.SetPin -> { val salt = Rules.salt8(); set = PendingPin(Rules.hashPin(c.pin, salt), salt) }
            PairPin.Check.UsePin -> {
                if (pinLockLeft() > 0) { lastPairError = "pin locked"; return null }
                if (pin.isBlank()) { lastPairError = "no pin"; return null }   // forgot the field: not a guess, no lockout count
                if (!checkParentPin(pin)) { pairFail(now); lastPairError = if (pinLockLeft() > 0) "pin locked" else "wrong pin"; return null }
            }
        }
        // nothing is stored yet: the token (and the new PIN) only count once the page uses it (commitPair)
        val t = randomHex(24)
        pending.add(sha256(t), set, now)
        return t
    }
    /**
     * Pair over the relay ([RelayPair]): the parent's page took the link the phone offered, so now it counts: the token (via
     * [commitPair]) and the relay link (default relay, this id + token) in one go. False = the pending token was unknown / expired.
     */
    @Synchronized fun commitRelayPair(t: String, id: String, url: String): Boolean {
        if (!commitPair(t)) return false
        p.edit().putString("relayUrl", url.trim().trimEnd('/')).putString("relayToken", t).putString("relayId", id).remove("inviteId").remove("inviteUntil").commit()
        touchDevice(t, "relay")
        runCatching { LauncherSafe.syncAppIcon(app) }
        return true
    }
    /** A provisioning invite (QR extras `kg_invite`) waiting to be claimed on the relay; null = none / expired / already paired. */
    @Synchronized fun inviteId(): String? {
        val id = p.getString("inviteId", null) ?: return null
        if (everPaired || p.getLong("inviteUntil", 0) < System.currentTimeMillis()) { clearInvite(); return null }
        return id
    }
    @Synchronized fun setInvite(id: String) { p.edit().putString("inviteId", id).putLong("inviteUntil", System.currentTimeMillis() + RelayPairLogic.INVITE_TTL_MS).commit() }
    @Synchronized fun clearInvite() { p.edit().remove("inviteId").remove("inviteUntil").apply() }
    class PendingPin(val hash: String, val salt: String)
    private val pending = PendingPairs<PendingPin>()
    /** A pairing token [tryPair] made that will not be used (a paired phone joined over the relay link instead). */
    @Synchronized fun dropPending() = pending.clear()

    /**
     * The first authenticated request with a pending pairing token: store the token, the new PIN (if this pairing set
     * one), "paired" and close pairing, all in one commit. False = not a pending token (unknown or expired).
     */
    @Synchronized fun commitPair(t: String?): Boolean {
        if (t.isNullOrBlank()) return false
        val now = System.currentTimeMillis()
        val pp = pending.take(sha256(t), now) ?: return false
        val e = p.edit().putStringSet("tokens", tokenHashes() + sha256(t)).putBoolean("everPaired", true)
            .remove("pairUntil").remove("pairCode").putInt("wrong", 0).remove("pairBlock").remove("recoverAt")
        val r = baseRules
        if (pp.hash.isNotEmpty() && r.pinHash.isBlank())
            r.copy(pinHash = pp.hash, pinSalt = pp.salt, rev = maxOf(r.rev + 1, now)).toJson(persist = true).toString().let { j -> e.putString("rules", j).putString("rulesGood", j) }
        e.commit()
        pending.clear()
        runCatching { LauncherSafe.syncAppIcon(app) }
        return true
    }

    /**
     * "Bố mẹ quản lý trên máy này": the parent PIN, or an Authenticator code as its backup ([AdminAuth]; a code raises a
     * `tamper` event because it may be one read out to the child for an unlock).
     * Returns 1 = right (a parent event says how it was opened), 0 = wrong (a `tamper` event for the parents), -1 = locked
     * (see [adminLockLeft]).
     */
    fun checkAdmin(code: String, now: Long = System.currentTimeMillis()): Int = synchronized(pinGate) {
        val c = code.filter { it.isDigit() }
        val secret = totpSecret
        val pinSet = rules.pinHash.isNotBlank()
        val w = AdminAuth.ways(pinSet, localPinLockLeft() > 0, secret.isNotBlank(), localUnlockLockLeft() > 0)
        if (w.none) return -1
        if (w.code && c.length == 6) {
            val step = Totp.check(secret, c, now, p.getLong("totpLast", 0))
            if (step >= 0) {
                p.edit().putLong("totpLast", step).putInt("aUnlockFails", 0).putInt("adminRun", 0).clearLock("aUnlockLock").commit()
                log(R.string.log_admin_open_code); event("tamper", R.string.ev_admin_open_code); return 1
            }
        }
        if (w.pin) {
            if (checkLocalPin(c)) { p.edit().putInt("adminRun", 0).apply(); log(R.string.log_admin_open); event("adminOpen", R.string.ev_admin_open_pin); return 1 }
        } else {
            // no PIN (or it is locked): the wrong code counts against the Authenticator's own limit
            bumpFail("aUnlockFails", "aUnlockLock", now)
        }
        event("tamper", R.string.ev_admin_wrong)
        val run = p.getInt("adminRun", 0) + 1
        val due = ShotLogic.due(rules.pinShot, run, p.getLong("shotLast", 0), now)
        p.edit().putInt("adminRun", run).apply { if (due) putLong("shotLast", now) }.commit()
        shotDue = due
        return if (adminLockLeft() > 0) -1 else 0
    }
    /** Set by a wrong [checkAdmin] when a photo is due (ShotLogic.due); the PIN dialog takes it once ([takeShotDue]). */
    @Volatile private var shotDue = false
    fun takeShotDue(): Boolean = shotDue.also { shotDue = false }
    /** Links photo [id] to the newest wrong-PIN event (last 2 min). */
    @Synchronized fun attachShot(id: String, now: Long = System.currentTimeMillis()) {
        val a = events()
        for (i in a.length() - 1 downTo 0) {
            val o = a.optJSONObject(i) ?: continue
            if (o.optString("kind") == "tamper" && now - o.optLong("t") < 120_000 && !o.has("shot")) { o.put("shot", id); break }
        }
        p.edit().putString("events", a.toString()).apply()
    }
    /** ms until the on-device admin can be tried again (the PIN lockout when a PIN is set, else the Authenticator's). */
    @Synchronized fun adminLockLeft(): Long =
        AdminAuth.lockLeft(rules.pinHash.isNotBlank(), localPinLockLeft(), totpSecret.isNotBlank(), localUnlockLockLeft())
    /** Telegram bot on this phone ([TgStore]). */
    val tg: TgStore by lazy { TgStore(p) }
    /** Evening summary counters per day (asked / answered / blocked / tamper, 8 days): [Digest.bump] / [Digest.days]. Wiped with the prefs on release. */
    @Synchronized fun dgBump(key: String, now: Long = System.currentTimeMillis()) { p.edit().putString("dg", Digest.bump(p.getString("dg", "{}"), Guard.day(now), key)).apply() }
    @Synchronized fun dgDays(now: Long = System.currentTimeMillis()): JSONArray = Digest.days(p.getString("dg", "{}"), Guard.day(now))
    /** Basic mode asked the parent once for the camera (wrong-PIN photo); a "deny" is not asked again. */
    var camAsked: Boolean
        get() = p.getBoolean("camAsked", false)
        set(v) { p.edit().putBoolean("camAsked", v).apply() }
    @Volatile var lastPairError = ""; private set
    private fun pairFail(now: Long) {
        val f = p.getInt("wrong", 0) + 1
        val block = Safety.pairBlockMs(f)
        p.edit().putInt("wrong", f).apply()
        if (block > 0) { newPairCode(); p.edit().putLong("pairBlock", now + block).apply() }
    }

    @get:Synchronized val everPaired: Boolean get() = p.getBoolean("everPaired", false)

    /** Until this time the child screen shows the first-pairing code (revealed by a parent's 5 s long-press). Memory only. */
    @Volatile var codeRevealUntil = 0L
    /** "Lost the link" recovery from the child's screen (no PIN set): pairing opens only at this time, a day after the
     *  request, and the parents get an event at once; setting a PIN meanwhile cancels it. 0 = none. */
    @get:Synchronized @set:Synchronized var recoverAt: Long
        get() = p.getLong("recoverAt", 0)
        set(v) { p.edit().putLong("recoverAt", v).apply() }

    /**
     * The PIN carried by a gated command ([CmdGate]), or an Authenticator code as its backup ([AdminAuth]).
     * Remote counters (not the on-device admin's, see [checkAdmin]). 1 = right, 2 = nothing to check (no PIN and no Authenticator yet), 3 = none given (not counted),
     * 0 = wrong (a `tamper` event naming the command), -1 = locked.
     */
    fun checkCmdPin(code: String, what: String, now: Long = System.currentTimeMillis()): Int = synchronized(pinGate) {
        val secret = totpSecret
        val pinSet = rules.pinHash.isNotBlank()
        if (!pinSet && secret.isBlank()) return 2
        val c = code.filter { it.isDigit() }
        if (c.isEmpty()) return 3
        val w = AdminAuth.ways(pinSet, pinLockLeft() > 0, secret.isNotBlank(), unlockLockLeft() > 0)
        if (w.none) return -1
        if (w.code && c.length == 6) {
            val step = Totp.check(secret, c, now, p.getLong("totpLast", 0))
            if (step >= 0) { p.edit().putLong("totpLast", step).putInt("unlockFails", 0).clearLock("unlockLock").commit(); return 1 }
        }
        if (w.pin) { if (checkParentPin(c)) return 1 }
        else bumpFail("unlockFails", "unlockLock", now)
        event("tamper", R.string.ev_cmd_pin, what)
        return if (adminLockLeft() > 0) -1 else 0
    }

    /** "Forgot the PIN" (`pinReset`): the new PIN's salted hash waits here until [pinResetAt]; 0 = none pending. */
    @get:Synchronized val pinResetAt: Long get() = p.getLong("pinResetAt", 0)
    @Synchronized fun pinResetPending(): Pair<String, String> = (p.getString("pinResetHash", "") ?: "") to (p.getString("pinResetSalt", "") ?: "")
    @Synchronized fun setPinReset(hash: String, salt: String, at: Long) { p.edit().putString("pinResetHash", hash).putString("pinResetSalt", salt).putLong("pinResetAt", at).commit() }
    @Synchronized fun clearPinReset() { p.edit().remove("pinResetHash").remove("pinResetSalt").remove("pinResetAt").commit() }

    /** Base32 Authenticator secret set by a parent (`totpSet` command), "" = off. Never sent back to any parent. */
    @get:Synchronized @set:Synchronized var totpSecret: String
        get() = p.getString("totpSecret", "") ?: ""
        set(v) { p.edit().putString("totpSecret", v).putLong("totpLast", 0).apply() }

    /** Everything but "blocked" / "new" is lifted until this time (an Authenticator code was entered). */
    /** Command selfOpen: until when basic mode leaves KidGuard's own app-info page open (see [CmdGate.selfOpen]). */
    @get:Synchronized @set:Synchronized var selfOpenUntil: Long
        get() = p.getLong("selfOpenUntil", 0)
        set(v) { p.edit().putLong("selfOpenUntil", v).apply() }

    @get:Synchronized @set:Synchronized var unlockUntil: Long
        get() = p.getLong("unlockUntil", 0)
        set(v) { p.edit().putLong("unlockUntil", v).apply() }

    @Synchronized fun unlockLockLeft(): Long = lockLeft("unlockLock")

    /** Child typed a parent's Authenticator code: minutes unlocked, or 0 (wrong / reused / locked, see [unlockLockLeft]). */
    @Synchronized fun tryUnlock(code: String, now: Long = System.currentTimeMillis()): Int {
        val secret = totpSecret
        if (secret.isBlank() || unlockLockLeft() > 0) return 0
        val step = Totp.check(secret, code.filter { it.isDigit() }, now, p.getLong("totpLast", 0))
        if (step < 0) {
            val (f, _) = bumpFail("unlockFails", "unlockLock", now)
            if (f == 5) event("tamper", R.string.ev_unlock_wrong)
            return 0
        }
        val min = rules.unlockMin
        p.edit().putLong("totpLast", step).putInt("unlockFails", 0).clearLock("unlockLock")
            .putLong("unlockUntil", maxOf(now, p.getLong("unlockUntil", 0)) + min * 60_000L).commit()
        p.edit().putString("lastAns", "").apply()   // the parent's last answer is old news once a code unlocked
        log(R.string.log_unlock, min)
        event("unlock", R.string.ev_unlock, min)
        return min
    }

    /** `pinAt` of the last PIN hash taken from the relay (see Relay.sync). */
    @get:Synchronized @set:Synchronized var relayPinAt: Long
        get() = p.getLong("relayPinAt", 0)
        set(v) { p.edit().putLong("relayPinAt", v).apply() }

    /** The code the child screen may show: before the first pairing only after the long-press reveal; later whenever pairing is open. */
    @Synchronized fun visiblePairCode(): String? {
        val c = pairCode() ?: return null
        return if (everPaired || codeRevealUntil > System.currentTimeMillis()) c else null
    }

    /** Last "listen around" session: [start, ms], or null. */
    @get:Synchronized @set:Synchronized var lastListen: LongArray?
        get() = p.getString("lastListen", null)?.split(',')?.mapNotNull { it.toLongOrNull() }?.takeIf { it.size == 2 }?.toLongArray()
        set(v) { p.edit().putString("lastListen", v?.joinToString(",")).commit() }

    /** Warning keys already shown today (see [Warn]); keys of other days are dropped. */
    @Synchronized fun warned(today: String): Set<String> = p.getStringSet("warned", emptySet())!!.filter { it.startsWith("$today:") }.toSet()
    @Synchronized fun markWarned(today: String, keys: Set<String>) { p.edit().putStringSet("warned", warned(today) + keys).apply() }

    // Remote access (Ts.kt). The auth key lives only here (private prefs); it is never sent back in state or log.
    /** We added the CALL_SCREENING role through adb (Calls.release takes it back). */
    @get:Synchronized @set:Synchronized var callsRole: Boolean
        get() = p.getBoolean("callsRole", false)
        set(v) { p.edit().putBoolean("callsRole", v).apply() }
    @get:Synchronized @set:Synchronized var tsWanted: Boolean
        get() = p.getBoolean("tsWanted", false)
        set(v) { p.edit().putBoolean("tsWanted", v).commit() }
    /** Tailscale was seen connected at least once on this phone: only then a drop goes to the events log (Ts.keep). */
    @get:Synchronized @set:Synchronized var tsSeenUp: Boolean
        get() = p.getBoolean("tsSeenUp", false)
        set(v) { p.edit().putBoolean("tsSeenUp", v).apply() }
    @get:Synchronized @set:Synchronized var tsKey: String
        get() = p.getString("tsKey", "")!!
        set(v) { p.edit().putString("tsKey", v).commit() }
    /** KidGuard installed Tailscale itself (default true: phones set up before this flag). False = it was already on
     *  the phone, so turning remote access off / release leaves the app installed. */
    @get:Synchronized @set:Synchronized var tsOurs: Boolean
        get() = p.getBoolean("tsOurs", true)
        set(v) { p.edit().putBoolean("tsOurs", v).commit() }
    @get:Synchronized @set:Synchronized var tsHost: String
        get() = p.getString("tsHost", "")!!
        set(v) { p.edit().putString("tsHost", v).apply() }
    /** Suspend the app once the tunnel is up (turned off for good if suspension breaks the tunnel). */
    /** The phone's own Tailscale node key never expires (we turned that off through the API with the parent's token). */
    @get:Synchronized @set:Synchronized var tsNoExpiry: Boolean
        get() = p.getBoolean("tsNoExpiry", false)
        set(v) { p.edit().putBoolean("tsNoExpiry", v).apply() }
    @get:Synchronized @set:Synchronized var tsHide: Boolean
        get() = p.getBoolean("tsHide", true)
        set(v) { p.edit().putBoolean("tsHide", v).apply() }

    /** Alarm volume before a parent "ring" turned it up (-1 = none). Kept on disk so a process death mid-ring can still restore it (Ring.restoreAfterDeath). */
    @get:Synchronized @set:Synchronized var ringVol: Int
        get() = p.getInt("ringVol", -1)
        set(v) { p.edit().putInt("ringVol", v).commit() }
    /** Set by release: the guard must not start again (Boot / watchdog / accessibility poke) until Device Owner is given again. */
    @get:Synchronized @set:Synchronized var released: Boolean
        get() = p.getBoolean("released", false)
        set(v) { p.edit().putBoolean("released", v).commit() }

    /** Child tapped "Hide app" manually: keep icon hidden through Guard ticks until released or parent turns hideApp off. Cleared on release. */
    @get:Synchronized @set:Synchronized var iconManuallyHidden: Boolean
        get() = p.getBoolean("iconManuallyHidden", false)
        set(v) { p.edit().putBoolean("iconManuallyHidden", v).apply() }

    /** Local opt-in for the kid launcher before any parent rule exists (Features sheet). Once paired, the parent's `launcher` rule wins. */
    /** The child confirmed the phone's auto-start page (can't be read back): the "Việc cần làm" step is done. */
    @get:Synchronized @set:Synchronized var autostartOk: Boolean
        get() = p.getBoolean("autostartOk", false)
        set(v) { p.edit().putBoolean("autostartOk", v).apply() }
    /** Setup steps the child / parent confirm by hand (SetupSteps): OEM "background activity" + KidGuard locked in Recents. */
    @get:Synchronized @set:Synchronized var oemBgOk: Boolean
        get() = p.getBoolean("oemBgOk", false)
        set(v) { p.edit().putBoolean("oemBgOk", v).apply() }
    /** When the watchdog last found KidGuard's process gone (killed by the phone maker's battery manager or Recents). */
    /** Last good relay sync, kept across restarts (written at most once a minute): the kid's status says "lost since". */
    @get:Synchronized @set:Synchronized var relayOkAt: Long
        get() = p.getLong("relayOkAt", 0L)
        set(v) { p.edit().putLong("relayOkAt", v).apply() }
    @get:Synchronized @set:Synchronized var killSeen: Long
        get() = p.getLong("killSeen", 0L)
        set(v) { p.edit().putLong("killSeen", v).apply() }
    /**
     * The steps nobody can read back (auto-start, OEM background, Recents lock) show again: from the "…" menu, and after
     * the system killed us (Watchdog). killSeen > 0 is what shows the last two on a paired phone (1 = asked by hand).
     */
    @Synchronized fun bgRecheck() {
        p.edit().putBoolean("autostartOk", false).putBoolean("oemBgOk", false).putBoolean("recentsOk", false)
            .putLong("killSeen", maxOf(p.getLong("killSeen", 0L), 1L)).apply()
    }
    @get:Synchronized @set:Synchronized var recentsOk: Boolean
        get() = p.getBoolean("recentsOk", false)
        set(v) { p.edit().putBoolean("recentsOk", v).apply() }
    /** The on-device parent page offered the starting levels once (its WebView storage is wiped each session). */
    var lvOffered: Boolean
        get() = p.getBoolean("lvOffered", false)
        set(v) { p.edit().putBoolean("lvOffered", v).apply() }
    @get:Synchronized @set:Synchronized var launcherLocal: Boolean
        get() = p.getBoolean("launcherLocal", false)
        set(v) { p.edit().putBoolean("launcherLocal", v).commit() }

    /** Remembers command [id] (last 100). False if it was already executed. Written with commit(): it must survive a reboot / release. */
    @Synchronized fun markCmd(rawId: String): Boolean {
        val id = rawId.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.ifEmpty { return true }
        val l = (p.getString("cmds", "") ?: "").split(',').filter { it.isNotEmpty() }
        if (id in l) return false
        p.edit().putString("cmds", (l + id).takeLast(100).joinToString(",")).commit()
        return true
    }

    /** Forgets command [rawId] again (its run failed, so a re-send with the same id must run). */
    @Synchronized fun unmarkCmd(rawId: String) {
        val id = rawId.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.ifEmpty { return }
        val l = (p.getString("cmds", "") ?: "").split(',').filter { it.isNotEmpty() && it != id }
        p.edit().putString("cmds", l.joinToString(",")).commit()
    }

    /** Location history lives in [HistDb] (table trk, no cap). Here: the newest stored point (for [Track.shouldStore]) and the pre-2026-12-07 prefs copy until it is moved. */
    @Volatile private var trackLastC: JSONArray? = null
    @Synchronized private fun trackLast(): JSONArray? {
        trackLastC?.let { return it }
        val l = runCatching { JSONArray(p.getString("trackLast", null)) }.getOrNull()
            ?: runCatching { JSONArray(p.getString("track", "[]")).let { if (it.length() > 0) it.optJSONArray(it.length() - 1) else null } }.getOrNull()
        trackLastC = l; return l
    }
    /** Pre-2026-12-07 prefs arrays ("track", "batLog"): [HistDb] moves them into its tables once, then calls [dropLegacyHist]. */
    @Synchronized fun legacyArray(key: String): JSONArray? = p.getString(key, null)?.let { runCatching { JSONArray(it) }.getOrNull() }
    @Synchronized fun dropLegacyHist(key: String) { p.edit().remove(key).apply() }
    @Synchronized fun seedTrackLast(q: JSONArray?) { if (q != null && p.getString("trackLast", null) == null) { trackLastC = q; p.edit().putString("trackLast", q.toString()).apply() } }
    /** Last storage-guard trim `{t, mb, from}` and the last import `{t, add:{...}, bad}` (state `hist.trim` / `hist.imp`). */
    @get:Synchronized @set:Synchronized var histTrim: String
        get() = p.getString("histTrim", "") ?: ""
        set(v) { p.edit().putString("histTrim", v).apply() }
    @get:Synchronized @set:Synchronized var histImp: String
        get() = p.getString("histImp", "") ?: ""
        set(v) { p.edit().putString("histImp", v).apply() }
    /** Last finished local day [HistDb.useTick] stored in kind `use` ("" = never: the first run backfills what UsageStats still has). */
    @get:Synchronized @set:Synchronized var useDone: String
        get() = p.getString("useDone", "") ?: ""
        set(v) { p.edit().putString("useDone", v).apply() }
    @get:Synchronized @set:Synchronized var histTrimNoteAt: Long
        get() = p.getLong("histTrimNoteAt", 0L)
        set(v) { p.edit().putLong("histTrimNoteAt", v).apply() }

    @Volatile private var stillFix: JSONArray? = null   // newest same-spot fix not stored (memory only)
    /** Adds a point if [Track.shouldStore] (to [HistDb], no age or count cap). Returns true if stored. */
    @Synchronized fun addTrack(t: Long, lat: Double, lon: Double, acc: Int, gapMs: Long = Track.MAX_GAP_MS, spd: Int = -1): Boolean {
        val last = trackLast()
        if (!Track.shouldStore(last?.optLong(0), last?.optDouble(1) ?: 0.0, last?.optDouble(2) ?: 0.0, t, lat, lon, gapMs, last?.optInt(3) ?: 0, acc)) {
            if (acc > Track.BAD_ACC_M) return false   // a vague fix is no "still here" either
            stillFix = JSONArray().put(t).put(Math.round(lat * 1e5) / 1e5).put(Math.round(lon * 1e5) / 1e5).put(acc); return false
        }
        // moved away: first the last fix still at the old spot, so the page's "left at" is that time, not up to 10 min early
        val still = stillFix?.takeIf { last != null && it.optLong(0) > last.optLong(0) && Track.moved(last.optDouble(1), last.optDouble(2), last.optInt(3), lat, lon, acc) }
        stillFix = null
        if (still != null) HistDb.addTrack(app, still.optLong(0), still.optDouble(1), still.optDouble(2), still.optInt(3))
        val q = JSONArray().put(t).put(Math.round(lat * 1e5) / 1e5).put(Math.round(lon * 1e5) / 1e5).put(acc)
        HistDb.addTrack(app, t, q.optDouble(1), q.optDouble(2), acc, spd)
        trackLastC = q; p.edit().putString("trackLast", q.toString()).apply()
        return true
    }
    @get:Synchronized val lastTrackAt: Long get() = trackLast()?.optLong(0) ?: 0
    /** The newest stored point: lat, lon (null = none yet). */
    val lastTrackPos: Pair<Double, Double>? get() = trackLast()?.let { it.optDouble(1) to it.optDouble(2) }

    /** Points since local midnight [days]-1 days ago: track(1) = today, track(2) = since yesterday's midnight (state tail), track(7) = a week. */
    fun track(days: Int): JSONArray = HistDb.track(app, Usage.midnightAgo((days.coerceIn(1, 7)) - 1), Long.MAX_VALUE, 5000).first

    /** Battery history for the page chart ([BatLog], rows in [HistDb] table bat); the newest point is kept in memory so a tick with no change reads nothing. */
    @Volatile private var batLast: IntArray? = null   // [pct, charging] of the newest stored point
    @Volatile private var batLastT = 0L
    @Synchronized fun addBat(now: Long, pct: Int, charging: Boolean) {
        if (pct !in 0..100) return
        if (batLast == null) HistDb.lastBat(app)?.let { batLast = intArrayOf(it.optInt(1), it.optInt(2)); batLastT = it.optLong(0) }
        val l = batLast
        if (l != null && l[0] == pct && l[1] == (if (charging) 1 else 0) && now - batLastT in 0 until BatLog.HEART_MS) return
        HistDb.addBat(app, now, pct, if (charging) 1 else 0)
        batLast = intArrayOf(pct, if (charging) 1 else 0); batLastT = now
    }
    /** Points since local midnight [days]-1 days ago (state: 2 = today + yesterday). */
    fun batLog(days: Int): JSONArray = HistDb.bat(app, Usage.midnightAgo(days.coerceIn(1, 7) - 1), Long.MAX_VALUE, 5000)

    @get:Synchronized @set:Synchronized var suspendedByUs: Set<String>
        get() = p.getStringSet("susp", emptySet())!!.toSet()
        set(v) { p.edit().putStringSet("susp", v).commit() }   // must survive a crash: it is what release / the loop undo

    /** Preinstalled apps the parent wants hidden but the OS refused (state.preinstalled[].refused). */
    @get:Synchronized @set:Synchronized var refusedHide: Set<String>
        get() = p.getStringSet("hideRefused", emptySet())!!.toSet()
        set(v) { p.edit().putStringSet("hideRefused", v).apply() }

    /** Apps we hid with setApplicationHidden (what release / the loop undo). */
    @get:Synchronized @set:Synchronized var hiddenByUs: Set<String>
        get() = p.getStringSet("hid", emptySet())!!.toSet()
        set(v) { p.edit().putStringSet("hid", v).commit() }

    /** Apps we disabled through the self-adb shell (`pm disable-user`) without Device Owner: the only ones we ever re-enable. */
    @get:Synchronized @set:Synchronized var shellDisabled: Set<String>
        get() = p.getStringSet("shellOff", emptySet())!!.toSet()
        set(v) { p.edit().putStringSet("shellOff", v).commit() }

    /** Apps whose background running Health.bgLimit switched off (RUN_ANY_IN_BACKGROUND ignore): the only ones Health.bgRestore / release set back to allow. */
    @get:Synchronized @set:Synchronized var bgLimited: Set<String>
        get() = p.getStringSet("bgLim", emptySet())!!.toSet()
        set(v) { p.edit().putStringSet("bgLim", v).commit() }

    /** adb_allowed_connection_time before SelfAdb.keepKey set it to 0 ("" = was unset); null = untouched. Release puts it back. */
    @get:Synchronized @set:Synchronized var adbConnPrev: String?
        get() = p.getString("adbConnPrev", null)
        set(v) { p.edit().putString("adbConnPrev", v).commit() }

    @get:Synchronized @set:Synchronized var location: JSONObject?
        get() = p.getString("loc", null)?.let { runCatching { JSONObject(it) }.getOrNull() }
        set(v) { p.edit().putString("loc", v?.toString()).apply() }

    /** Launchable apps seen on the first tick; anything not in here (and not approved) is a "new" app. Null until first tick. */
    /** Settings we found before our first apply, put back by Policy.release (see Policy.savePrior). */
    @get:Synchronized @set:Synchronized var priorSaved: Boolean
        get() = p.getBoolean("priorSaved", false)
        set(v) { p.edit().putBoolean("priorSaved", v).commit() }
    @get:Synchronized @set:Synchronized var priorAutoTime: Int
        get() = p.getInt("priorAutoTime", -1)
        set(v) { p.edit().putInt("priorAutoTime", v).apply() }
    @get:Synchronized @set:Synchronized var priorDnsMode: String
        get() = p.getString("priorDnsMode", "") ?: ""
        set(v) { p.edit().putString("priorDnsMode", v).apply() }
    /** Private DNS was written by us without Device Owner (WRITE_SECURE_SETTINGS), so release / pause must put the prior value back. */
    @get:Synchronized @set:Synchronized var dnsByWss: Boolean
        get() = p.getBoolean("dnsByWss", false)
        set(v) { p.edit().putBoolean("dnsByWss", v).apply() }
    @get:Synchronized @set:Synchronized var priorDnsHost: String
        get() = p.getString("priorDnsHost", "") ?: ""
        set(v) { p.edit().putString("priorDnsHost", v).apply() }
    /** True once the "usage access off" tamper event was raised for the current revoke (cleared when the access is back). */
    @get:Synchronized @set:Synchronized var usageOffRaised: Boolean
        get() = p.getBoolean("usageOffRaised", false)
        set(v) { p.edit().putBoolean("usageOffRaised", v).commit() }
    /** Non-system default HOME package we already reported ("" = none). */
    @get:Synchronized @set:Synchronized var foreignHomeSeen: String
        get() = p.getString("foreignHomeSeen", "") ?: ""
        set(v) { p.edit().putString("foreignHomeSeen", v).apply() }

    /** Monotonic worker-issued rules sequence (`rSeq`) so phone clock skew never drops relay edits. */
    @get:Synchronized @set:Synchronized var relayRSeq: Long
        get() = p.getLong("relayRSeq", 0L)
        set(v) { p.edit().putLong("relayRSeq", v).commit() }

    /** Known secondary/guest user count (-1 = unseen) + whether a tamper event is active. */
    @get:Synchronized @set:Synchronized var guestUserRaised: Boolean
        get() = p.getBoolean("guestUserRaised", false)
        set(v) { p.edit().putBoolean("guestUserRaised", v).commit() }

    /** Multi-window / PiP visible usage accumulated per day when apps play behind another window. */
    @Synchronized fun addPipUsage(day: String, pkgs: Collection<String>, ms: Long) {
        if (pkgs.isEmpty() || ms <= 0L) return
        val o = if (p.getString("pipDay", "") == day) runCatching { JSONObject(p.getString("pipMs", "{}") ?: "{}") }.getOrDefault(JSONObject()) else JSONObject()
        for (pkg in pkgs) o.put(pkg, o.optLong(pkg, 0L) + ms)
        p.edit().putString("pipDay", day).putString("pipMs", o.toString()).apply()
    }

    @Synchronized fun pipUsage(day: String): Map<String, Long> {
        if (p.getString("pipDay", "") != day) return emptyMap()
        val o = runCatching { JSONObject(p.getString("pipMs", "{}") ?: "{}") }.getOrNull() ?: return emptyMap()
        return buildMap { o.keys().forEach { k -> val v = o.optLong(k, 0L); if (v > 0) put(k, v) } }
    }

    @get:Synchronized @set:Synchronized var knownApps: Set<String>?
        get() = p.getStringSet("known", null)?.toSet()
        set(v) { p.edit().putStringSet("known", v).apply() }
    /** Bank apps our accessibility service is turned off for right now (see AccPause); empty = not paused. */
    @get:Synchronized @set:Synchronized var accPaused: Set<String>
        get() = p.getStringSet("accPaused", emptySet())!!.toSet()
        set(v) { p.edit().putStringSet("accPaused", v).commit() }
    /** [accPaused] was set by the service turning itself off (no WRITE_SECURE_SETTINGS): only the kid can turn it back on. */
    @get:Synchronized @set:Synchronized var accSelf: Boolean
        get() = p.getBoolean("accSelf", false)
        set(v) { p.edit().putBoolean("accSelf", v).commit() }
    /** When the last paused app left the front (0 = one is in front). */
    @get:Synchronized @set:Synchronized var accLeftAt: Long
        get() = p.getLong("accLeftAt", 0L)
        set(v) { p.edit().putLong("accLeftAt", v).apply() }
    /** Debugging switched off for a bank app ([DevOpts.bankPause], DevLogic.mask), 0 = nothing to put back. */
    /** USB debugging was on when the parent switched rule noDebug on: switching it off turns it back on (emulator 2026-11-17). */
    var noDebugHad: Boolean
        get() = p.getBoolean("noDebugHad", false)
        set(v) { p.edit().putBoolean("noDebugHad", v).apply() }
    @get:Synchronized @set:Synchronized var devPaused: Int
        get() = p.getInt("devPaused", 0)
        set(v) { p.edit().putInt("devPaused", v).commit() }
    /** Bank-app packages any website/bundled list ever offered ([BankList]), per pause kind; null = never set. */
    @get:Synchronized @set:Synchronized var bankSeen: Set<String>?
        get() = if (p.contains("bankSeen")) p.getStringSet("bankSeen", emptySet())!!.toSet() else null
        set(v) { p.edit().putStringSet("bankSeen", v ?: emptySet()).apply() }
    /** Apps the debugging pause is on for right now ([DevOpts.pause]); [devPaused] holds what to put back. */
    @get:Synchronized @set:Synchronized var devApps: Set<String>
        get() = p.getStringSet("devApps", emptySet())!!.toSet()
        set(v) { p.edit().putStringSet("devApps", v).commit() }
    /** Rule-less switch `adbTcp` (Shell): keep `adb connect <ip>:5555` open; [adbTcpPrev] = Developer options / USB debugging before (bit 1 / 2, -1 none). */
    var adbTcp: Boolean
        get() = p.getBoolean("adbTcp", false)
        set(v) { p.edit().putBoolean("adbTcp", v).commit() }
    /** When `adbTcp` was turned off and port 5555 may still need an adbd `usb:` (0 = nothing pending). */
    var adbTcpReset: Long
        get() = p.getLong("adbTcpReset", 0L)
        set(v) { p.edit().putLong("adbTcpReset", v).apply() }
    /** Own gesture navigation (NavGest, Xiaomi / Poco): the switch in Tuỳ chỉnh, default off. [fsgPrev] = `force_fsg_nav_bar` before we set it (-1 = not ours). */
    var navGest: Boolean
        get() = p.getBoolean("navGest2", false)   // v2: the first build covered the whole screen; everyone starts off again
        set(v) { p.edit().putBoolean("navGest2", v).commit() }
    var fsgPrev: Int
        get() = p.getInt("fsgPrev", -1)
        set(v) { p.edit().putInt("fsgPrev", v).commit() }
    var adbTcpPrev: Int
        get() = p.getInt("adbTcpPrev", -1)
        set(v) { p.edit().putInt("adbTcpPrev", v).commit() }
    @get:Synchronized @set:Synchronized var devLeftAt: Long
        get() = p.getLong("devLeftAt", 0L)
        set(v) { p.edit().putLong("devLeftAt", v).apply() }
    @get:Synchronized @set:Synchronized var tcpSeen: Set<String>?
        get() = if (p.contains("tcpSeen")) p.getStringSet("tcpSeen", emptySet())!!.toSet() else null
        set(v) { p.edit().putStringSet("tcpSeen", v ?: emptySet()).apply() }
    @get:Synchronized @set:Synchronized var devSeen: Set<String>?
        get() = if (p.contains("devSeen")) p.getStringSet("devSeen", emptySet())!!.toSet() else null
        set(v) { p.edit().putStringSet("devSeen", v ?: emptySet()).apply() }
    @get:Synchronized @set:Synchronized var vpnSeen: Set<String>?
        get() = if (p.contains("vpnSeen")) p.getStringSet("vpnSeen", emptySet())!!.toSet() else null
        set(v) { p.edit().putStringSet("vpnSeen", v ?: emptySet()).apply() }
    @get:Synchronized @set:Synchronized var bankListAt: Long
        get() = p.getLong("bankListAt", 0)
        set(v) { p.edit().putLong("bankListAt", v).apply() }
    /** Apps whose "what goes off" popup was turned off on the kid home ([pauseAsk]). */
    @get:Synchronized @set:Synchronized var pauseNoAsk: Set<String>
        get() = p.getStringSet("pauseNoAsk", emptySet())!!.toSet()
        set(v) { p.edit().putStringSet("pauseNoAsk", v).apply() }
    /** Apps the VPN is paused for right now ([VpnPause]); empty = not paused. */
    @get:Synchronized @set:Synchronized var vpnPaused: Set<String>
        get() = p.getStringSet("vpnPaused", emptySet())!!.toSet()
        set(v) { p.edit().putStringSet("vpnPaused", v).commit() }
    @get:Synchronized @set:Synchronized var vpnLeftAt: Long
        get() = p.getLong("vpnLeftAt", 0L)
        set(v) { p.edit().putLong("vpnLeftAt", v).apply() }
    /** Owner mode: the always-on VPN we took off ("1|pkg" = with lockdown), "" = none. */
    @get:Synchronized @set:Synchronized var vpnSnap: String
        get() = p.getString("vpnSnap", "") ?: ""
        set(v) { p.edit().putString("vpnSnap", v).commit() }
    /** Tailscale was up and we sent it DISCONNECT_VPN: send CONNECT_VPN on resume. */
    @get:Synchronized @set:Synchronized var vpnTs: Boolean
        get() = p.getBoolean("vpnTs", false)
        set(v) { p.edit().putBoolean("vpnTs", v).commit() }
    /** A VPN stayed up after the pause (another VPN app, or always-on set in Settings on a basic-mode phone). */
    /** Protections skipped for lack of a privilege right now (Degraded.kt); in the state JSON as "degraded". */
    @get:Synchronized @set:Synchronized var degraded: Set<String>
        get() = p.getStringSet("degraded", emptySet())!!.toSet()
        set(v) { p.edit().putStringSet("degraded", v).apply() }
    /** Degraded keys the kid / parent were told about (once per state change); `degraded` itself always shows every key. */
    @get:Synchronized @set:Synchronized var degradedTold: Set<String>
        get() = p.getStringSet("degradedTold", emptySet())!!.toSet()
        set(v) { p.edit().putStringSet("degradedTold", v).apply() }
    @get:Synchronized @set:Synchronized var vpnStuck: Boolean
        get() = p.getBoolean("vpnStuck", false)
        set(v) { p.edit().putBoolean("vpnStuck", v).apply() }
    /** Apps already alerted today (`unusual`, `watchOpen`): pkg set per local day, see [UnusualLogic.doneFor]. Plain alert state, nothing to undo on release. */
    @Synchronized fun alertDone(kind: String, day: String): Set<String> = UnusualLogic.doneFor(p.getString("al_${kind}_d", "") ?: "", p.getStringSet("al_${kind}_s", emptySet())!!.toSet(), day)
    @Synchronized fun alertMark(kind: String, day: String, pkgs: Set<String>) { p.edit().putString("al_${kind}_d", day).putStringSet("al_${kind}_s", alertDone(kind, day) + pkgs).apply() }

    @get:Synchronized @set:Synchronized var loggedNew: Set<String>
        get() = p.getStringSet("loggedNew", emptySet())!!.toSet()
        set(v) { p.edit().putStringSet("loggedNew", v).apply() }

    /** Last 7 days of use, computed at most hourly (queryEvents over a week is not free). */
    @get:Synchronized val historyAt: Long get() = p.getLong("histAt", 0)
    @get:Synchronized val history: JSONArray get() = runCatching { JSONArray(p.getString("hist", "[]")) }.getOrDefault(JSONArray())
    @Synchronized fun saveHistory(a: JSONArray, at: Long) { p.edit().putString("hist", a.toString()).putLong("histAt", at).apply() }

    // ---- Requests (0.9.16, C3): at most ONE open request; asking again = "remind" (same id, `at` kept, `remindAt` = now,
    // the parent alert is raised again, at most once per 5 min). Dropped at the first tick of a new local day. ----
    /** The open request(s) for the state: a list of 0 or 1. Each {id, at, t (= at, older readers), remindAt, kind: "time"|"app", min, note, chore?, tpl?, pkg?, app?}. */
    // ---- Apps seen refusing to run (RefuseHint): [{pkg, label, kinds: ["acc"|"dev"|"vpn"], at}], newest first ----
    @Synchronized fun refusedRaw(): JSONArray = runCatching { JSONArray(p.getString("refused", "[]")) }.getOrDefault(JSONArray())
    @Synchronized fun addRefused(pkg: String, label: String, kinds: Set<String>, now: Long) {
        p.edit().putString("refused", RefuseLogic.add(refusedRaw(), pkg, label, kinds, now).toString()).apply()
    }
    /** Parent tapped "Bỏ qua" (a false hit, INCIDENT 2026-11-17 Claude): drop it and never warn for this app again. */
    @Synchronized fun dropRefused(pkg: String) {
        val l = refusedRaw(); val out = JSONArray()
        for (i in 0 until l.length()) l.optJSONObject(i)?.takeIf { it.optString("pkg") != pkg }?.let { out.put(it) }
        p.edit().putString("refused", out.toString()).putStringSet("refusedIgnore", refusedIgnore + pkg).apply()
    }
    @get:Synchronized val refusedIgnore: Set<String> get() = p.getStringSet("refusedIgnore", emptySet())!!.toSet()
    @Synchronized fun requests(): JSONArray = runCatching { JSONArray(p.getString("reqs", "[]")) }.getOrDefault(JSONArray())
    /** The one open request, or null. */
    @Synchronized fun openRequest(): JSONObject? = requests().optJSONObject(0)

    /**
     * The kid asks. "new" = stored (the parent hears of it), "remind" = one was open: same id, parent alerted again,
     * "wait" = one is open and was raised less than [REMIND_MS] ago (nothing changes). [chore]: id of a parent's chore ([min] is its minutes).
     */
    @Synchronized fun addRequest(kind: String, min: Int, note: String, pkg: String? = null, app: String? = null, chore: String? = null, tpl: String? = null,
                                 now: Long = System.currentTimeMillis()): String {
        val k = if (kind == "app" || kind == "web") kind else "time"   // "web": [app] = the website host
        fun fill(o: JSONObject) {
            o.put("kind", k).put("min", min).put("note", note.trim().take(100))
            for ((key, v) in listOf("chore" to chore, "tpl" to tpl, "pkg" to pkg, "app" to app)) if (!v.isNullOrBlank()) o.put(key, v.take(80)) else o.remove(key)
        }
        val cur = openRequest()
        if (cur == null) {
            val o = JSONObject().put("id", randomHex(3)).put("at", now).put("t", now).put("remindAt", 0L)
            fill(o)
            p.edit().putString("reqs", JSONArray().put(o).toString()).putString("lastAns", "").apply()
            dgBump("asked", now)
            return "new"
        }
        if (now - maxOf(cur.optLong("at"), cur.optLong("remindAt")) < REMIND_MS) return "wait"
        fill(cur); cur.put("remindAt", now)
        p.edit().putString("reqs", JSONArray().put(cur).toString()).apply()
        // a plain event so Telegram / the parent app raise it again (the request id did not change); kind "request" is important
        addEvent(Ev("request", if (k != "time") str(R.string.ev_req_remind_app, app?.takeIf { it.isNotBlank() } ?: pkg ?: "") else str(R.string.ev_req_remind, min)))
        return "remind"
    }

    /** Old signature (before 0.9.16): a time request. True = stored or reminded. Kept so callers keep compiling; new code uses the kind form. */
    @Synchronized fun addRequest(min: Int, note: String, chore: String? = null, tpl: String? = null): Boolean =
        addRequest("time", min, note, chore = chore, tpl = tpl) != "wait"

    /** Removes request [id]; returns it (for the notification) or null. */
    @Synchronized fun removeRequest(id: String): JSONObject? {
        val a = requests(); val keep = JSONArray(); var hit: JSONObject? = null
        for (i in 0 until a.length()) { val o = a.getJSONObject(i); if (o.optString("id") == id) hit = o else keep.put(o) }
        if (hit != null) p.edit().putString("reqs", keep.toString()).apply()
        return hit
    }

    /** First tick of a new local day: the open request goes (a stale "please" tomorrow is noise). True = one was dropped. */
    @Synchronized fun expireRequests(now: Long): Boolean {
        val o = openRequest() ?: return false
        if (Guard.day(o.optLong("at")) == Guard.day(now)) return false
        p.edit().putString("reqs", "[]").apply()
        return true
    }

    /** The parent's last answer {ok, min, kind, app, at}, kept until the next unlock or the day ends; null = none. */
    @Synchronized fun lastAnswer(now: Long = System.currentTimeMillis()): JSONObject? {
        val o = runCatching { JSONObject(p.getString("lastAns", "") ?: "") }.getOrNull() ?: return null
        return o.takeIf { Guard.day(it.optLong("at")) == Guard.day(now) }
    }
    @Synchronized fun setLastAnswer(ok: Boolean, min: Int, kind: String, app: String, now: Long = System.currentTimeMillis()) {
        p.edit().putString("lastAns", JSONObject().put("ok", ok).put("min", min).put("kind", kind).put("app", app).put("at", now).toString()).apply()
    }
    @Synchronized fun clearLastAnswer() { p.edit().putString("lastAns", "").apply() }

    // ---- Command receipts (C4): the last 30 results, state `done: [{id, type, res, at}]` ----
    @Synchronized fun done(): JSONArray = runCatching { JSONArray(p.getString("done", "[]")) }.getOrDefault(JSONArray())
    @Synchronized fun recordDone(id: String, type: String, res: String, now: Long = System.currentTimeMillis()) {
        if (id.isBlank()) return
        val keep = ArrayList<JSONObject>(); val a = done()
        for (i in 0 until a.length()) a.optJSONObject(i)?.let { if (it.optString("id") != id) keep += it }
        keep += JSONObject().put("id", id).put("type", type).put("res", res.take(80)).put("at", now)
        p.edit().putString("done", JSONArray().also { j -> keep.takeLast(DONE_MAX).forEach { j.put(it) } }.toString()).apply()
    }

    // ---- Lost mode runtime flags (rules lostOn / lostMsg / lostPhone are the parent's switch) ----
    /** We applied lost mode (locked, events sent): the tick compares it with rules.lostOn to see on / off edges. */
    @get:Synchronized @set:Synchronized var lostApplied: Boolean
        get() = p.getBoolean("lostApplied", false)
        set(v) { p.edit().putBoolean("lostApplied", v).commit() }
    @get:Synchronized @set:Synchronized var lostLocateAt: Long
        get() = p.getLong("lostLocateAt", 0)
        set(v) { p.edit().putLong("lostLocateAt", v).apply() }
    /** Start of the last lost-mode ring; 0 = none yet. */
    @get:Synchronized @set:Synchronized var lostRingAt: Long
        get() = p.getLong("lostRingAt", 0)
        set(v) { p.edit().putLong("lostRingAt", v).apply() }
    /** The parent sent `ringStop` during lost mode: no more rings until lost mode is turned off and on again. */
    @get:Synchronized @set:Synchronized var lostRingStopped: Boolean
        get() = p.getBoolean("lostRingStopped", false)
        set(v) { p.edit().putBoolean("lostRingStopped", v).apply() }

    /** [SimLogic] signature of the last SIM seen ("" = none yet). */
    @get:Synchronized @set:Synchronized var simSig: String
        get() = p.getString("simSig", "") ?: ""
        set(v) { p.edit().putString("simSig", v).apply() }

    /** [OneMore.key] of the lock period in which the child already took the extra minute. */
    @get:Synchronized @set:Synchronized var oneMoreKey: String
        get() = p.getString("oneMoreKey", "") ?: ""
        set(v) { p.edit().putString("oneMoreKey", v).apply() }

    /** A `tamper` event at most once per [gapMs] for [key] (basic-mode attempts repeat every second while a page is open). True = raised. */
    @Synchronized fun tamper(key: String, id: Int, vararg a: Any, gapMs: Long = 10 * 60_000L, now: Long = System.currentTimeMillis()): Boolean {
        val k = "tamperAt_$key"
        if (now - p.getLong(k, 0) in 0 until gapMs) return false
        p.edit().putLong(k, now).apply()
        eventKey("tamper", key, id, *a)
        return true
    }

    /** SOS presses from the child, newest last, max 10; the parent clears them with `sosAck`. */
    @Synchronized fun sos(): JSONArray = runCatching { JSONArray(p.getString("sos", "[]")) }.getOrDefault(JSONArray())
    @Synchronized fun addSos(): JSONObject? {
        val a = sos()
        val now = System.currentTimeMillis()
        // a double tap is one alarm
        if (a.length() > 0 && now - a.getJSONObject(a.length() - 1).optLong("t") < 30_000) return null
        val o = JSONObject().put("id", randomHex(3)).put("t", now)
        a.put(o)
        val keep = JSONArray(); for (i in maxOf(0, a.length() - 10) until a.length()) keep.put(a.get(i))
        p.edit().putString("sos", keep.toString()).commit()
        return o
    }
    /** Clears SOS [id], or all of them for "all". Returns how many were removed. */
    @Synchronized fun ackSos(id: String): Int {
        val a = sos(); val keep = JSONArray(); val ids = id.split(",").map { it.trim() }.toSet()   // "id1,id2": the ones the parent saw
        for (i in 0 until a.length()) { val o = a.getJSONObject(i); if (id != "all" && o.optString("id") !in ids) keep.put(o) }
        p.edit().putString("sos", keep.toString()).apply()
        return a.length() - keep.length()
    }

    /** Text in the app's language. Log lines and events go to the parent as they are (protocol: free text). */
    val tr: Tr = ResTr(app)
    fun str(id: Int, vararg a: Any): String = app.getString(id, *a)
    /** Kind = the string's resource name without "log_" (log_pin_wrong -> "pin_wrong"), so the page can pick an icon. */
    fun log(id: Int, vararg a: Any) = log(app.getString(id, *a), runCatching { app.resources.getResourceEntryName(id).removePrefix("log_") }.getOrDefault(""))
    fun event(kind: String, id: Int, vararg a: Any) = addEvent(Ev(kind, app.getString(id, *a)))
    fun appEvent(kind: String, pkg: String, ms: Long, avg: Long, id: Int, vararg a: Any) = addEvent(Ev(kind, app.getString(id, *a), pkg = pkg, ms = ms, avg = avg))
    /** Speed alert (SpeedLogic): where and how fast (at least [kmh]). */
    fun speedEvent(kmh: Int, limit: Int, lat: Double, lng: Double) = addEvent(Ev("speed", app.getString(R.string.ev_speed, kmh, limit), kmh = kmh, lat = lat, lng = lng))
    fun eventKey(kind: String, key: String, id: Int, vararg a: Any) = addEvent(Ev(kind, app.getString(id, *a), key = key))

    /** Recent events for the parent: commands done, apps paused. Last 50 here (state); all of them, no cap, in [HistDb]. */
    @Synchronized fun log(msg: String, kind: String = "") {
        val a = runCatching { JSONArray(p.getString("log", "[]")) }.getOrDefault(JSONArray())
        a.put(JSONObject().put("t", System.currentTimeMillis()).put("m", msg).apply { if (kind.isNotEmpty()) put("k", kind) })
        val keep = JSONArray(); for (i in maxOf(0, a.length() - 50) until a.length()) keep.put(a.get(i))
        p.edit().putString("log", keep.toString()).apply()
        if (kind == "suspended") dgBump("blocked")
        HistDb.addLog(app, System.currentTimeMillis(), kind, msg)   // the long history (no cap), written off this thread
    }
    /** Release: the prefs copy of the log + events goes too (else a new kghist.db imports them again, see [HistDb]). */
    @Synchronized fun clearHistory() { p.edit().remove("log").remove("events").remove("track").remove("batLog").remove("trackLast").remove("histTrim").remove("histImp").remove("useDone").apply(); trackLastC = null; batLast = null }
    @Synchronized fun logs(): JSONArray = runCatching { JSONArray(p.getString("log", "[]")) }.getOrDefault(JSONArray())

    // Events for the parent (Events.kt): newest last, 50, 7 days.
    @Synchronized fun events(): JSONArray = Events.prune(runCatching { JSONArray(p.getString("events", "[]")) }.getOrDefault(JSONArray()), System.currentTimeMillis())
    @Synchronized fun addEvent(e: Ev) {
        val now = System.currentTimeMillis()
        val o = JSONObject().put("id", randomHex(3)).put("t", now).put("kind", e.kind).put("text", e.text)
        if (e.zone != null) o.put("zone", e.zone)
        if (e.key != null) o.put("key", e.key)
        if (e.pkg != null) o.put("pkg", e.pkg)
        if (e.ms >= 0) o.put("ms", e.ms)
        if (e.avg >= 0) o.put("avg", e.avg)
        if (e.kmh >= 0) o.put("kmh", e.kmh)
        if (!e.lat.isNaN() && !e.lng.isNaN()) o.put("lat", Math.round(e.lat * 1e5) / 1e5).put("lng", Math.round(e.lng * 1e5) / 1e5)
        if (e.kind == "tamper") dgBump("tamper", now)
        p.edit().putString("events", Events.prune(events().put(o), now).toString()).apply()
        HistDb.addEvent(app, now, o.optString("id"), e.kind, e.text, e.zone)
    }

    // Family chat (ChatLogic): the thread parents <-> child lives in HistDb table `chat` (no cap, 2026-12-07); prefs only keep the unread cursors.
    /** release: the thread goes with the other history. */
    @Synchronized fun clearChat() { if (HistDb.exists(app)) runCatching { HistRows.chatClear(HistDb.raw(app)) }; p.edit().remove("chat").remove("chatLastP").remove("chatReadAt").apply() }
    /** Unread dot of the kid launcher: time of the newest parent message vs the last time ChatActivity was open (two cached prefs, no thread parse). */
    @get:Synchronized val chatUnread: Boolean get() = ChatLogic.unread(p.getLong("chatLastP", 0L), p.getLong("chatReadAt", 0L))
    @Synchronized fun chatMarkRead() { if (chatUnread) p.edit().putLong("chatReadAt", System.currentTimeMillis()).apply() }
    /** Cheap change key for the launcher's render key. */
    @get:Synchronized val chatKey: String get() = "${p.getLong("chatLastP", 0L)}/${p.getLong("chatReadAt", 0L)}"
    /** The newest [n] messages, oldest first (state `chat` = 30, the kid screen's window). */
    fun chatTail(n: Int): JSONArray = runCatching { HistRows.chatTail(HistDb.raw(app), n) }.getOrDefault(JSONArray())
    /** `{chat, more}`: the "older messages" page (see [ChatLogic.page]). */
    fun chatPage(before: Long, n: Int): JSONObject = runCatching { HistRows.chatPage(HistDb.raw(app), before, n) }.getOrDefault(JSONObject().put("chat", JSONArray()).put("more", false))
    /** The newest message from [from] ("p" / "k"), null = none. */
    fun chatLastFrom(from: String): JSONObject? = runCatching { HistRows.chatLastFrom(HistDb.raw(app), from) }.getOrNull()
    /** [from] "p" = a parent (by [who]), "k" = the child. A child message also becomes the event "chat" (parent app push). Returns false for empty text. */
    @Synchronized fun addChat(from: String, who: String, text: String, id: String = randomHex(4), att: JSONObject? = null): Boolean {
        val now = System.currentTimeMillis()
        val e = ChatLogic.entry(from, who, text, now, id, att) ?: return false
        if (!runCatching { HistRows.chatAdd(HistDb.raw(app), e) }.getOrDefault(false)) return false
        if (from == "p") p.edit().putLong("chatLastP", now).apply()
        if (from == "k") addEvent(Ev("chat", ChatLogic.preview(e.optString("text"), att).replace('\n', ' ').take(ChatLogic.EVENT_TEXT)))
        return true
    }
    /** Bulk "delete messages" (`chatDel`): these entries go. Returns how many. */
    fun chatRemove(ids: Set<String>): Int = runCatching { HistRows.chatRemove(HistDb.raw(app), ids) }.getOrDefault(0)
    /** File ids of the attachments of messages [ids] (what "also delete the files" removes). */
    fun chatAttIds(ids: Set<String>): List<String> = runCatching { HistRows.chatAttIds(HistDb.raw(app), ids) }.getOrDefault(emptyList())

    // Listen history (the parent's "Lịch sử nghe"): one row per finished session {at, dur (s), via "lan" | "relay"}, last [LISTEN_HIST]; state carries the newest 20.
    @Synchronized fun listenHist(): JSONArray = runCatching { JSONArray(p.getString("listenHist", "[]")) }.getOrDefault(JSONArray())
    @Synchronized fun addListenHist(at: Long, ms: Long, via: String) {
        p.edit().putString("listenHist", ListenLogic.addHist(listenHist(), at, ms, via).toString()).apply()
    }
    @Synchronized fun clearListenHist() { p.edit().remove("listenHist").remove("lastListen").apply() }

    /** Zones: the next location fix only records where the child is (set after the zone list changed). */
    @get:Synchronized @set:Synchronized var zoneBaseline: Boolean
        get() = p.getBoolean("zoneBase", false)
        set(v) { p.edit().putBoolean("zoneBase", v).apply() }

    /** Zone ids the child is inside now (as of the last fix / Wi-Fi check). */
    @Synchronized fun zoneInside(): Set<String> = p.getStringSet("zin", emptySet())!!.toSet()

    /** Time of the last speed alert (SpeedLogic cooldown); survives a restart. */
    @get:Synchronized @set:Synchronized var speedAlertAt: Long
        get() = p.getLong("speedAt", 0L)
        set(v) { p.edit().putLong("speedAt", v).apply() }

    /** One new location fix against the zones: stores the events, returns them. */
    @Synchronized fun zoneFix(zones: List<Zone>, lat: Double?, lng: Double?, wifi: Set<String> = emptySet()): List<Ev> {
        val inside = p.getStringSet("zin", emptySet())!!.toSet()
        val (now, evs) = Events.zoneStep(zones, inside, lat, lng, record = zoneBaseline || p.getStringSet("zin", null) == null, tr = tr, wifi = wifi)
        p.edit().putStringSet("zin", now).putBoolean("zoneBase", false).apply()
        evs.forEach { addEvent(it) }
        return evs
    }

    /** Battery event armed (false after it fired, until the level is back at >= 30 %). */
    @get:Synchronized @set:Synchronized var batteryArmed: Boolean
        get() = p.getBoolean("batArmed", true)
        set(v) { p.edit().putBoolean("batArmed", v).apply() }

    // v0.9.7 wind-down grayscale: we switched it on (owned) and what the phone had before (Gray.Saved)
    @get:Synchronized val grayOwned: Boolean get() = p.getBoolean("grayOwned", false)
    @get:Synchronized val graySaved: Gray.Saved? get() =
        if (!p.contains("grayOn")) null else Gray.Saved(Gray.dec(p.getString("grayOn", null)), Gray.dec(p.getString("grayMode", null)))
    @Synchronized fun setGray(owned: Boolean, saved: Gray.Saved?) {
        val e = p.edit().putBoolean("grayOwned", owned)
        if (saved == null) e.remove("grayOn").remove("grayMode") else e.putString("grayOn", Gray.enc(saved.on)).putString("grayMode", Gray.enc(saved.mode))
        e.commit()
    }

    /** v0.9.7 check-in ("arrived" / "pickup"): an event with the last fix if it is fresh. Null = same button < 1 min ago. */
    @Synchronized fun addCheckin(ck: String, text: String, loc: JSONObject?): JSONObject? {
        val now = System.currentTimeMillis()
        val a = events()
        if (Checkin.tooSoon(a, ck, now)) return null
        val o = Checkin.event(randomHex(3), now, ck, text, Checkin.fresh(loc, now))
        p.edit().putString("events", Events.prune(a.put(o), now).toString()).commit()
        HistDb.addEvent(app, now, o.optString("id"), o.optString("kind"), o.optString("text"), null)   // history + Telegram cursor (was prefs only)
        return o
    }
    /** A new location fix: attached to check-ins of the last 2 minutes. */
    @Synchronized fun fillCheckins(loc: JSONObject): Boolean {
        val now = System.currentTimeMillis(); val a = events()
        if (!Checkin.fill(a, loc, now)) return false
        p.edit().putString("events", a.toString()).apply()
        return true
    }
    /** Time of the last check-in of [ck] (button label), 0 = none in the event list. */
    @Synchronized fun lastCheckin(ck: String): Long {
        val a = events(); var t = 0L
        for (i in 0 until a.length()) a.optJSONObject(i)?.takeIf { it.optString("kind") == Checkin.KIND && it.optString("ck") == ck }?.let { t = maxOf(t, it.optLong("t")) }
        return t
    }

    @Synchronized fun wipe() { p.edit().clear().apply() }

    /** Self-setup restart in progress, see `SelfSetupLogic.Pending` ("" = none): the apps turned off to keep their accounts. commit(): a reboot follows. */
    @get:Synchronized @set:Synchronized var ownerPending: String
        get() = p.getString("ownerPending", "") ?: ""
        set(v) { p.edit().putString("ownerPending", v).commit() }

    companion object {
        const val REMIND_MS = 5 * 60_000L
        const val DONE_MAX = 30
        /** Background relay pulls (file / photo / notification / chat pages): no receipt, the page does not track them. */
        val NO_RECEIPT = setOf("fileUp", "shotUp", "notifPull", "smsPull", "chatPull", "snapList", "snapUp")
        @Volatile private var inst: Store? = null
        fun of(ctx: Context): Store = inst ?: synchronized(this) { inst ?: Store(ctx.applicationContext).also { inst = it } }

        fun randomHex(bytes: Int): String = ByteArray(bytes).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        fun sha256(s: String): String = Rules.sha256(s)
    }
}
