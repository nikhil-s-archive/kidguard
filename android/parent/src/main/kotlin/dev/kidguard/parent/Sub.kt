package dev.kidguard.parent

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.provider.Settings
import android.text.InputType
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/**
 * Subscription + 30-min trial manager for the `sub` flavor (`kidguard-parents-sub.apk`).
 * Free flavor (`BuildConfig.SUB_REQUIRED == false`) short-circuits to unlocked everywhere.
 *
 * - Never shows a popup on launch; call [showDialog] when the user taps a premium feature while locked
 *   (or with `force = true` from Settings -> Subscription).
 * - Links active subscriptions to the signed-in parent account username (`accounts/<USERNAME>` on GitHub
 *   `subscriptions` branch), while keeping the trial clock and redeemed coupons device-wide.
 * - Reusable master key unlocks this phone in memory until the app closes (never saved or linked to an account).
 */
object Sub {
    private const val PREFS = "kg_sub"
    private const val K_FIRST = "firstLaunchAt"
    private const val K_MAX = "maxSeenAt"
    private const val K_DEVICE_ID = "deviceId"
    private const val K_ACCOUNT = "account"
    private const val K_SUB_OWNER = "subOwner"
    private const val K_ACCOUNTS_SUB = "accountsSub"
    private const val K_SUB = "subscribed"
    private const val K_SUB_AT = "subAt"
    private const val K_SUB_UNTIL = "subUntil"   // 0L = lifetime (no expiry)
    private const val K_SUB_SIG = "subSig"       // normalized body of last activated file (guards renewing same `30d`)
    private const val K_USED_COUPONS = "usedCoupons"

    private data class Record(val sub: Boolean, val until: Long, val sig: String)
    private data class AuthCtx(val url: String, val user: String, val token: String)

    @Volatile private var showing: WeakReference<AlertDialog>? = null
    @Volatile private var checking = false
    /** In-memory master-key unlock bound to this phone's device id (never saved to prefs or linked to an account). */
    @Volatile private var sessionDeviceId: String? = null
    /** In-memory relay session credentials for anti-abuse sync (`GET/POST /auth/sub`). Never logged or persisted here. */
    @Volatile private var authCtx: AuthCtx? = null
    @Volatile private var revokedMasters: Set<String> = emptySet()
    @Volatile private var revokedAt = 0L

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun deviceId(c: Context): String {
        val aid = runCatching {
            Settings.Secure.getString(c.contentResolver, Settings.Secure.ANDROID_ID)
        }.getOrNull()?.trim().orEmpty()
        if (aid.isNotEmpty()) return aid
        val p = prefs(c)
        val saved = p.getString(K_DEVICE_ID, null).orEmpty()
        if (saved.isNotEmpty()) return saved
        val id = UUID.randomUUID().toString()
        p.edit().putString(K_DEVICE_ID, id).commit()
        return id
    }

    fun isSessionUnlocked(c: Context): Boolean =
        BuildConfig.SUB_REQUIRED && SubLogic.isSessionUnlocked(sessionDeviceId, deviceId(c))

    /** Clears the in-memory master-key unlock when the app is closed. */
    fun clearSession() { sessionDeviceId = null }

    private fun accountsMap(p: SharedPreferences): JSONObject =
        runCatching { JSONObject(p.getString(K_ACCOUNTS_SUB, null) ?: "{}") }.getOrElse { JSONObject() }

    private fun readRecord(p: SharedPreferences): Record {
        val acc = SubLogic.cleanAccount(p.getString(K_ACCOUNT, null))
        if (acc.isNotEmpty()) {
            val map = accountsMap(p)
            val o = map.optJSONObject(acc)
            if (o != null) return Record(o.optBoolean("sub", false), o.optLong("until", 0L), o.optString("sig", ""))
            // Allow claiming an older unbound subscription saved before login
            val legacyOwner = SubLogic.cleanAccount(p.getString(K_SUB_OWNER, null))
            if (legacyOwner.isEmpty() && p.getBoolean(K_SUB, false)) {
                return Record(true, p.getLong(K_SUB_UNTIL, 0L), p.getString(K_SUB_SIG, "").orEmpty())
            }
            return Record(false, 0L, "")
        }
        val legacyOwner = SubLogic.cleanAccount(p.getString(K_SUB_OWNER, null))
        if (legacyOwner.isNotEmpty()) return Record(false, 0L, "")
        return Record(p.getBoolean(K_SUB, false), p.getLong(K_SUB_UNTIL, 0L), p.getString(K_SUB_SIG, "").orEmpty())
    }

    private fun saveRecord(ed: SharedPreferences.Editor, p: SharedPreferences, now: Long, maxSeen: Long, until: Long, sig: String) {
        val acc = SubLogic.cleanAccount(p.getString(K_ACCOUNT, null))
        ed.putBoolean(K_SUB, true)
            .putLong(K_SUB_AT, now)
            .putLong(K_SUB_UNTIL, until)
            .putString(K_SUB_SIG, sig)
            .putString(K_SUB_OWNER, acc)
            .putLong(K_MAX, maxSeen)
        if (acc.isNotEmpty()) {
            val map = accountsMap(p)
            map.put(acc, JSONObject().put("sub", true).put("at", now).put("until", until).put("sig", sig))
            ed.putString(K_ACCOUNTS_SUB, map.toString())
        }
    }

    /** Call once from `MainActivity.onCreate`: records first launch time (never opens a popup). */
    fun init(c: Context) {
        if (!BuildConfig.SUB_REQUIRED) return
        val p = prefs(c)
        val now = System.currentTimeMillis()
        val ed = p.edit()
        var dirty = false
        if (p.getLong(K_FIRST, 0L) <= 0L) {
            ed.putLong(K_FIRST, now)
            dirty = true
        }
        if (now > p.getLong(K_MAX, 0L)) {
            ed.putLong(K_MAX, now)
            dirty = true
        }
        if (dirty) ed.commit()
    }

    fun account(c: Context): String = SubLogic.cleanAccount(prefs(c).getString(K_ACCOUNT, null))

    /** Links the active parent account username (never resets trial clock or used coupons). */
    fun setAccount(c: Context, raw: String?) {
        if (!BuildConfig.SUB_REQUIRED) return
        val clean = SubLogic.cleanAccount(raw)
        val p = prefs(c)
        val prev = SubLogic.cleanAccount(p.getString(K_ACCOUNT, null))
        val ed = p.edit()
        var dirty = false
        if (clean != prev) {
            if (clean.isEmpty()) ed.remove(K_ACCOUNT) else ed.putString(K_ACCOUNT, clean)
            dirty = true
        }
        // Automatically bind an existing unbound subscription to the first signed-in account
        if (clean.isNotEmpty() && p.getBoolean(K_SUB, false) && SubLogic.cleanAccount(p.getString(K_SUB_OWNER, null)).isEmpty()) {
            val map = accountsMap(p)
            if (!map.has(clean)) {
                map.put(
                    clean,
                    JSONObject()
                        .put("sub", true)
                        .put("at", p.getLong(K_SUB_AT, 0L))
                        .put("until", p.getLong(K_SUB_UNTIL, 0L))
                        .put("sig", p.getString(K_SUB_SIG, "").orEmpty()),
                )
                ed.putString(K_ACCOUNTS_SUB, map.toString()).putString(K_SUB_OWNER, clean)
                dirty = true
            }
        }
        if (dirty) ed.commit()
    }

    fun isSubscribed(c: Context): Boolean {
        if (!BuildConfig.SUB_REQUIRED) return false
        val p = prefs(c)
        val rec = readRecord(p)
        if (!rec.sub) return false
        if (rec.until <= 0L) return true
        val effective = maxOf(System.currentTimeMillis(), p.getLong(K_MAX, 0L))
        return effective < rec.until
    }

    fun subUntil(c: Context): Long = readRecord(prefs(c)).until

    fun isLocked(c: Context): Boolean {
        if (!BuildConfig.SUB_REQUIRED) return false
        if (isSessionUnlocked(c)) return false
        val p = prefs(c)
        val rec = readRecord(p)
        if (rec.sub && rec.until <= 0L) return false   // lifetime: never expires, never checks again
        val now = System.currentTimeMillis()
        val first = p.getLong(K_FIRST, 0L)
        val maxSeen = p.getLong(K_MAX, 0L)
        if (now > maxSeen) p.edit().putLong(K_MAX, now).apply()
        return SubLogic.isLocked(true, rec.sub, first, maxSeen, now, rec.until)
    }

    /** JSON summary for Settings (`KGApp.subInfo()`). */
    fun infoJson(c: Context): String {
        if (!BuildConfig.SUB_REQUIRED) {
            return JSONObject()
                .put("subRequired", false)
                .put("locked", false)
                .put("subscribed", false)
                .toString()
        }
        val p = prefs(c)
        val now = System.currentTimeMillis()
        val maxSeen = maxOf(now, p.getLong(K_MAX, 0L))
        val first = p.getLong(K_FIRST, 0L)
        val rec = readRecord(p)
        val active = rec.sub && (rec.until <= 0L || maxSeen < rec.until)
        val session = isSessionUnlocked(c)
        val locked = !session && SubLogic.isLocked(true, rec.sub, first, maxSeen, now, rec.until)
        val trialLeft = if (active || session) 0 else SubLogic.minutesLeft(first, maxSeen, now)
        return JSONObject()
            .put("subRequired", true)
            .put("locked", locked)
            .put("subscribed", active)
            .put("sessionMaster", session)
            .put("trialMinLeft", trialLeft)
            .put("untilMs", if (rec.sub) rec.until else 0L)
            .put("untilDate", if (rec.sub && rec.until > 0L) SubLogic.formatDateUtc(rec.until) else "")
            .put("account", account(c))
            .toString()
    }

    /** Advances the tamper-resistant clock anchor using a trusted HTTP `Date` header (relay / GitHub). */
    fun observeServerTime(c: Context, serverMs: Long) {
        if (!BuildConfig.SUB_REQUIRED || serverMs < 1_672_531_200_000L) return
        val p = prefs(c)
        if (serverMs > p.getLong(K_MAX, 0L)) p.edit().putLong(K_MAX, serverMs).apply()
    }

    private fun fetchUrl(c: Context, url: String): Pair<Int, String> {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 10_000
            useCaches = false
            setRequestProperty("Cache-Control", "no-cache")
        }
        return try {
            val code = conn.responseCode
            val srvMs = runCatching { SubLogic.parseHttpDate(conn.getHeaderField("Date")) ?: conn.date }.getOrDefault(0L)
            if (srvMs > 0L) observeServerTime(c, srvMs)
            val body = if (code == 200) conn.inputStream.use { String(it.readBytes().take(4096).toByteArray(), Charsets.UTF_8) } else ""
            code to body
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Checks GitHub `subscriptions` branch for `accounts/<USERNAME>`.
     * While an active (lifetime or unexpired) subscription is saved locally, returns `"active"` immediately.
     * Results: `"active"` | `"no_account"` | `"expired"` | `"not_found"` | `"inactive"` | `"already_used"` | `"error"`.
     */
    fun verify(c: Context): String {
        if (!BuildConfig.SUB_REQUIRED) return "active"
        val p = prefs(c)
        val now = System.currentTimeMillis()
        val maxSeen = maxOf(now, p.getLong(K_MAX, 0L))
        val rec = readRecord(p)
        if (rec.sub && (rec.until <= 0L || maxSeen < rec.until)) return "active"
        val prevSig = rec.sig
        val url = SubLogic.accountVerifyUrl(account(c), now / 1000L) ?: return "no_account"
        return try {
            val (http, body) = fetchUrl(c, url)
            when (http) {
                200 -> {
                    val grant = SubLogic.parseGrant(body, maxSeen)
                    if (!grant.active) "inactive"
                    else if (!SubLogic.canActivate(grant, prevSig, maxSeen)) {
                        if (grant.days > 0 && grant.sig == prevSig) "already_used" else "expired"
                    } else {
                        val ed = p.edit()
                        saveRecord(ed, p, now, maxSeen, grant.untilMs, grant.sig)
                        ed.commit()
                        "active"
                    }
                }
                404 -> "not_found"
                else -> {
                    Log.w("KGSub", "verify HTTP $http")
                    "error"
                }
            }
        } catch (e: Throwable) {
            Log.w("KGSub", "verify failed", e)
            "error"
        }
    }

    /**
     * Redeems a coupon code or the reusable session master key.
     * - Master key unlocks this phone in memory until the app closes (never saved or linked to an account).
     * - Regular coupons check the built-in hashed table first, then optional GitHub `subscriptions/coupons/<CODE>`.
     * Each regular coupon can only be redeemed once on a device.
     * Results: `"master"` | `"active"` | `"used"` | `"invalid"` | `"expired"` | `"error"`.
     */
    /** Links the active relay parent session in memory and syncs trial/coupon anti-abuse state in the background. */
    fun setAuth(c: Context, rawUrl: String?, rawUser: String?, rawToken: String?) {
        if (!BuildConfig.SUB_REQUIRED) return
        val user = SubLogic.cleanAccount(rawUser)
        val url = rawUrl?.trim()?.trimEnd('/').orEmpty()
        val token = rawToken?.trim().orEmpty()
        setAccount(c, user)
        if (user.isNotEmpty() && url.startsWith("https://") && token.matches(Regex("^[0-9a-f]{48}$"))) {
            val next = AuthCtx(url, user, token)
            val changed = authCtx != next
            authCtx = next
            if (changed) Thread({ syncAntiAbuse(c.applicationContext) }, "kg-sub-sync").start()
        } else {
            authCtx = null
        }
    }

    private fun mergeAntiAbuse(c: Context, body: String) {
        val j = runCatching { JSONObject(body) }.getOrNull() ?: return
        val srvTime = j.optLong("serverTime", 0L)
        if (srvTime > 0L) observeServerTime(c, srvTime)
        val p = prefs(c)
        val ed = p.edit()
        var dirty = false
        val srvFirst = j.optLong("firstLaunchAt", 0L)
        val localFirst = p.getLong(K_FIRST, 0L)
        if (srvFirst >= 1_672_531_200_000L && (localFirst <= 0L || srvFirst < localFirst)) {
            ed.putLong(K_FIRST, srvFirst)
            dirty = true
        }
        val arr = j.optJSONArray("usedCoupons")
        if (arr != null && arr.length() > 0) {
            val used = p.getStringSet(K_USED_COUPONS, emptySet()).orEmpty().toMutableSet()
            var added = false
            for (i in 0 until arr.length()) {
                val h = arr.optString(i).trim().lowercase()
                if (h.length == 64 && used.add(h)) added = true
            }
            if (added) { ed.putStringSet(K_USED_COUPONS, used); dirty = true }
        }
        if (dirty) ed.commit()
    }

    /** Calls `GET/POST /auth/sub` so reinstalling or clearing app data cannot reset the 30-min trial or replay coupons. */
    private fun syncAntiAbuse(c: Context) {
        val a = authCtx ?: return
        val p = prefs(c)
        val localFirst = p.getLong(K_FIRST, 0L)
        val localUsed = p.getStringSet(K_USED_COUPONS, emptySet()).orEmpty()
        runCatching {
            val payload = JSONObject()
            if (localFirst > 0L) payload.put("firstLaunchAt", localFirst)
            if (localUsed.isNotEmpty()) {
                val arr = org.json.JSONArray()
                localUsed.take(100).forEach { arr.put(it) }
                payload.put("usedCoupons", arr)
            }
            val res = Net.call(
                "POST",
                "${a.url}/auth/sub",
                mapOf("X-KG-User" to a.user, "X-KG-Auth" to a.token, "Content-Type" to "application/json"),
                payload.toString().toByteArray(Charsets.UTF_8),
                8_000,
            )
            if (res.serverTimeMs > 0L) observeServerTime(c, res.serverTimeMs)
            if (res.status == 200) mergeAntiAbuse(c, res.body.toString(Charsets.UTF_8))
        }
    }

    /** Reserves a coupon hash on the relay account before activating. Returns `"ok"` | `"used"` | `"offline"`. */
    private fun claimCouponOnRelay(c: Context, hash: String): String {
        val a = authCtx ?: return "ok"
        return try {
            val body = JSONObject()
                .put("couponHash", hash)
                .put("firstLaunchAt", prefs(c).getLong(K_FIRST, 0L))
            val res = Net.call(
                "POST",
                "${a.url}/auth/sub",
                mapOf("X-KG-User" to a.user, "X-KG-Auth" to a.token, "Content-Type" to "application/json"),
                body.toString().toByteArray(Charsets.UTF_8),
                8_000,
            )
            if (res.serverTimeMs > 0L) observeServerTime(c, res.serverTimeMs)
            when (res.status) {
                200 -> { mergeAntiAbuse(c, res.body.toString(Charsets.UTF_8)); "ok" }
                409 -> { mergeAntiAbuse(c, res.body.toString(Charsets.UTF_8)); "used" }
                else -> "offline"
            }
        } catch (e: Throwable) {
            "offline"
        }
    }

    private fun refreshRevokedMasters(c: Context) {
        val now = System.currentTimeMillis()
        if (now - revokedAt < 60_000L) return
        revokedAt = now
        val (http, body) = runCatching { fetchUrl(c, SubLogic.revokedMasterUrl(now / 1000L)) }.getOrElse { return }
        if (http == 200) revokedMasters = SubLogic.parseRevokedHashes(body)
        else if (http == 404) revokedMasters = emptySet()
    }

    fun redeemCoupon(c: Context, rawCode: String): String {
        if (!BuildConfig.SUB_REQUIRED) return "active"
        val clean = SubLogic.normalizeCoupon(rawCode)
        if (clean.isEmpty()) return "invalid"
        if (SubLogic.isMasterKey(clean)) {
            refreshRevokedMasters(c)
            if (!SubLogic.isMasterKey(clean, revokedMasters)) return "invalid"
            sessionDeviceId = deviceId(c)
            return "master"
        }
        val hash = SubLogic.couponHash(clean)
        val p = prefs(c)
        val used = p.getStringSet(K_USED_COUPONS, emptySet()).orEmpty().toMutableSet()
        if (hash in used) return "used"
        val now = System.currentTimeMillis()
        val maxSeen = maxOf(now, p.getLong(K_MAX, 0L))

        val localDays = SubLogic.couponDays(clean)
        if (localDays != null) {
            if (claimCouponOnRelay(c, hash) == "used") {
                used.add(hash)
                p.edit().putStringSet(K_USED_COUPONS, used).commit()
                return "used"
            }
            val until = if (localDays <= 0) 0L else maxSeen + localDays * SubLogic.DAY_MS
            used.add(hash)
            val ed = p.edit()
            saveRecord(ed, p, now, maxSeen, until, "coupon:$hash")
            ed.putStringSet(K_USED_COUPONS, used).commit()
            return "active"
        }

        val url = SubLogic.couponUrl(clean, now / 1000L) ?: return "invalid"
        return try {
            val (http, body) = fetchUrl(c, url)
            when (http) {
                200 -> {
                    val grant = SubLogic.parseGrant(body, maxSeen)
                    if (!grant.active) "invalid"
                    else if (!grant.isLifetime && grant.untilMs <= maxSeen) "expired"
                    else {
                        if (claimCouponOnRelay(c, hash) == "used") {
                            used.add(hash)
                            p.edit().putStringSet(K_USED_COUPONS, used).commit()
                            return "used"
                        }
                        used.add(hash)
                        val ed = p.edit()
                        saveRecord(ed, p, now, maxSeen, grant.untilMs, "coupon:$hash")
                        ed.putStringSet(K_USED_COUPONS, used).commit()
                        "active"
                    }
                }
                404 -> "invalid"
                else -> "error"
            }
        } catch (e: Throwable) {
            Log.w("KGSub", "coupon failed", e)
            "error"
        }
    }

    private fun hideKeyboard(a: Activity, v: View) {
        runCatching {
            val imm = a.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(v.windowToken, 0)
        }
    }

    /**
     * Shows the styled Go Premium dialog (uses vector icons & colors, zero emojis).
     * - When `force == false` (feature-tap gating), returns immediately if not locked.
     * - When `force == true` (opened from Settings -> Subscription), shows current status/trial/account.
     */
    fun showDialog(a: Activity, force: Boolean = false, onUnlocked: (() -> Unit)? = null) {
        if (!BuildConfig.SUB_REQUIRED || a.isFinishing || a.isDestroyed) return
        val locked = isLocked(a)
        if (!force && !locked) return
        if (showing?.get()?.isShowing == true) return
        val p = prefs(a)
        val rec = readRecord(p)
        val acc = account(a)
        val now = System.currentTimeMillis()
        val maxSeen = maxOf(now, p.getLong(K_MAX, 0L))
        val first = p.getLong(K_FIRST, 0L)
        val active = rec.sub && (rec.until <= 0L || maxSeen < rec.until)
        val session = isSessionUnlocked(a)

        val dark = (a.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val d = a.resources.displayMetrics.density
        fun dp(v: Float) = (v * d).toInt()

        // Palette
        val bgCard = if (dark) 0xFF1C1C22.toInt() else 0xFFFFFFFF.toInt()
        val bgSub = if (dark) 0xFF26262F.toInt() else 0xFFF4F4F8.toInt()
        val fgPrimary = if (dark) 0xFFF5F5F7.toInt() else 0xFF111827.toInt()
        val fgMuted = if (dark) 0xFFA1A1AA.toInt() else 0xFF6B7280.toInt()
        val strokeSub = if (dark) 0xFF343440.toInt() else 0xFFE5E7EB.toInt()
        val goldDark = 0xFFD97706.toInt()
        val goldBright = 0xFFFBBF24.toInt()
        val goldFill = if (dark) 0x2BF59E0B else 0x18F59E0B
        val greenBg = if (dark) 0x2810B981 else 0x1810B981
        val greenFg = if (dark) 0xFF34D399.toInt() else 0xFF047857.toInt()
        val amberBg = if (dark) 0x28F59E0B else 0x18F59E0B
        val amberFg = if (dark) 0xFFFBBF24.toInt() else 0xFFB45309.toInt()
        val redBg = if (dark) 0x28EF4444 else 0x18EF4444
        val redFg = if (dark) 0xFFF87171.toInt() else 0xFFB91C1C.toInt()

        val outer = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = 24 * d
                setColor(bgCard)
                setStroke(dp(1f).coerceAtLeast(1), strokeSub)
            }
            setPadding(dp(18f), dp(18f), dp(18f), dp(16f))
        }

        val dlg = AlertDialog.Builder(a).create()

        // Header: Gold crown badge + title + close button
        val header = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(12f))
        }
        val crownCircle = FrameLayout(a).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(goldBright, goldDark),
            ).apply { shape = GradientDrawable.OVAL }
        }
        val crownIv = ImageView(a).apply {
            setImageResource(R.drawable.ic_crown)
            setColorFilter(Color.WHITE)
            setPadding(dp(9f), dp(9f), dp(9f), dp(9f))
        }
        crownCircle.addView(crownIv, FrameLayout.LayoutParams(dp(42f), dp(42f), Gravity.CENTER))
        header.addView(crownCircle, LinearLayout.LayoutParams(dp(42f), dp(42f)))

        val titleCol = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12f), 0, dp(8f), 0)
        }
        titleCol.addView(TextView(a).apply {
            text = a.getString(R.string.sub_title_crown)
            textSize = 19f
            setTextColor(fgPrimary)
            setTypeface(typeface, Typeface.BOLD)
        })
        titleCol.addView(TextView(a).apply {
            text = if (acc.isNotEmpty()) a.getString(R.string.sub_account_label, acc)
            else a.getString(R.string.sub_account_none)
            textSize = 12f
            setTextColor(fgMuted)
        })
        header.addView(titleCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val closeIcon = ImageView(a).apply {
            setImageResource(R.drawable.ic_close)
            setColorFilter(fgMuted)
            setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(bgSub)
            }
            contentDescription = a.getString(R.string.sub_close)
            setOnClickListener { dlg.dismiss() }
        }
        header.addView(closeIcon, LinearLayout.LayoutParams(dp(34f), dp(34f)))
        outer.addView(header)

        // Scrollable content body
        val scroll = ScrollView(a).apply { isVerticalScrollBarEnabled = false }
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(box)

        // Status banner with vector icon
        val (stBg, stFg, stIcon, stText) = when {
            session -> listOf(greenBg, greenFg, R.drawable.ic_check_circle, a.getString(R.string.sub_body_master))
            active && rec.until > 0L -> listOf(greenBg, greenFg, R.drawable.ic_check_circle, a.getString(R.string.sub_activated_until, SubLogic.formatDateUtc(rec.until)))
            active -> listOf(greenBg, greenFg, R.drawable.ic_check_circle, a.getString(R.string.sub_activated))
            rec.sub && rec.until > 0L -> listOf(redBg, redFg, R.drawable.ic_lock, a.getString(R.string.sub_body_expired, SubLogic.formatDateUtc(rec.until)))
            !locked -> listOf(amberBg, amberFg, R.drawable.ic_clock, a.getString(R.string.sub_body_trial, SubLogic.minutesLeft(first, maxSeen, now)))
            else -> listOf(redBg, redFg, R.drawable.ic_lock, a.getString(R.string.sub_body, SubLogic.TRIAL_MIN))
        }
        val statusCard = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = GradientDrawable().apply {
                cornerRadius = 14 * d
                setColor(stBg as Int)
                setStroke(dp(1f).coerceAtLeast(1), ((stFg as Int) and 0x00FFFFFF) or 0x44000000)
            }
        }
        statusCard.addView(ImageView(a).apply {
            setImageResource(stIcon as Int)
            setColorFilter(stFg as Int)
        }, LinearLayout.LayoutParams(dp(20f), dp(20f)))
        statusCard.addView(TextView(a).apply {
            text = stText as String
            textSize = 12.5f
            setTextColor(stFg as Int)
            setPadding(dp(10f), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        box.addView(statusCard, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(12f)
        })

        // Linked account chip
        val accChip = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12f), dp(9f), dp(12f), dp(9f))
            background = GradientDrawable().apply {
                cornerRadius = 12 * d
                setColor(bgSub)
                setStroke(dp(1f).coerceAtLeast(1), strokeSub)
            }
        }
        accChip.addView(ImageView(a).apply {
            setImageResource(R.drawable.ic_user_sub)
            setColorFilter(if (acc.isNotEmpty()) goldDark else fgMuted)
        }, LinearLayout.LayoutParams(dp(18f), dp(18f)))
        accChip.addView(TextView(a).apply {
            text = if (acc.isNotEmpty()) a.getString(R.string.sub_account_label, acc)
            else a.getString(R.string.sub_account_none)
            textSize = 13f
            setTextColor(if (acc.isNotEmpty()) fgPrimary else fgMuted)
            setTypeface(typeface, if (acc.isNotEmpty()) Typeface.BOLD else Typeface.NORMAL)
            setPadding(dp(9f), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (!session) {
            box.addView(accChip, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(12f)
            })
        }

        // Plans: Yearly ₹2,500 / Monthly ₹300 / Daily ₹50
        var selectedIdx = 0
        val planViews = ArrayList<LinearLayout>()
        val planChecks = ArrayList<ImageView>()
        val payBtn = Button(a).apply {
            isAllCaps = false
            textSize = 14f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(goldBright, goldDark),
            ).apply { cornerRadius = 12 * d }
        }
        fun paintPlans() {
            planViews.forEachIndexed { idx, v ->
                val sel = idx == selectedIdx
                v.background = GradientDrawable().apply {
                    cornerRadius = 14 * d
                    setColor(if (sel) goldFill else bgSub)
                    setStroke(dp(if (sel) 2f else 1f).coerceAtLeast(1), if (sel) goldDark else strokeSub)
                }
                planChecks[idx].apply {
                    if (sel) {
                        setImageResource(R.drawable.ic_check_circle)
                        setColorFilter(goldDark)
                    } else {
                        setImageResource(R.drawable.ic_clock)
                        setColorFilter(Color.TRANSPARENT)
                    }
                    background = if (sel) null else GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setStroke(dp(1.5f).coerceAtLeast(1), fgMuted)
                    }
                }
            }
            val chosen = SubLogic.PLANS[selectedIdx]
            payBtn.text = a.getString(R.string.sub_pay_btn, chosen.price)
        }

        SubLogic.PLANS.forEachIndexed { idx, plan ->
            val (label, sub) = when (plan.id) {
                "yearly" -> a.getString(R.string.sub_plan_yearly) to a.getString(R.string.sub_plan_yearly_sub)
                "monthly" -> a.getString(R.string.sub_plan_monthly) to a.getString(R.string.sub_plan_monthly_sub)
                else -> a.getString(R.string.sub_plan_daily) to a.getString(R.string.sub_plan_daily_sub)
            }
            val row = LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12f), dp(11f), dp(12f), dp(11f))
                isClickable = true
                setOnClickListener { selectedIdx = idx; paintPlans() }
            }
            val checkIv = ImageView(a)
            row.addView(checkIv, LinearLayout.LayoutParams(dp(20f), dp(20f)))

            val left = LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10f), 0, dp(8f), 0)
            }
            val nameRow = LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            nameRow.addView(TextView(a).apply {
                text = label
                textSize = 14.5f
                setTextColor(fgPrimary)
                setTypeface(typeface, Typeface.BOLD)
            })
            if (plan.id == "yearly") {
                nameRow.addView(TextView(a).apply {
                    text = a.getString(R.string.sub_best_value)
                    textSize = 9.5f
                    setTextColor(Color.WHITE)
                    setTypeface(typeface, Typeface.BOLD)
                    setPadding(dp(6f), dp(2f), dp(6f), dp(2f))
                    background = GradientDrawable(
                        GradientDrawable.Orientation.LEFT_RIGHT,
                        intArrayOf(goldBright, goldDark),
                    ).apply { cornerRadius = 999 * d }
                }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    leftMargin = dp(6f)
                })
            }
            left.addView(nameRow)
            left.addView(TextView(a).apply {
                text = sub
                textSize = 11.5f
                setTextColor(fgMuted)
            })
            row.addView(left, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

            row.addView(TextView(a).apply {
                text = plan.price
                textSize = 15.5f
                setTextColor(goldDark)
                setTypeface(typeface, Typeface.BOLD)
            })
            box.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8f)
            })
            planViews.add(row)
            planChecks.add(checkIv)
        }
        paintPlans()

        payBtn.setOnClickListener {
            val chosen = SubLogic.PLANS[selectedIdx]
            val planLabel = when (chosen.id) {
                "yearly" -> a.getString(R.string.sub_plan_yearly)
                "monthly" -> a.getString(R.string.sub_plan_monthly)
                else -> a.getString(R.string.sub_plan_daily)
            }
            val orderText = SubLogic.orderMessage(planLabel, chosen.price, acc)
            runCatching {
                val cm = a.getSystemService(ClipboardManager::class.java)
                cm?.setPrimaryClip(ClipData.newPlainText("order", orderText))
            }
            val upi = SubLogic.upiUri(chosen, acc)
            val openedUpi = upi != null && runCatching {
                a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(upi)))
            }.isSuccess
            if (!openedUpi) {
                val shared = runCatching {
                    val share = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, a.getString(R.string.sub_title_crown))
                        putExtra(Intent.EXTRA_TEXT, orderText)
                    }
                    a.startActivity(Intent.createChooser(share, a.getString(R.string.sub_pay_share)))
                }.isSuccess
                if (!shared) Toast.makeText(a, R.string.sub_pay_copied, Toast.LENGTH_LONG).show()
            }
        }
        box.addView(payBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(42f)).apply {
            topMargin = dp(2f)
            bottomMargin = dp(10f)
        })

        // Coupon / master key section at bottom
        val couponBox = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = GradientDrawable().apply {
                cornerRadius = 14 * d
                setColor(bgSub)
                setStroke(dp(1f).coerceAtLeast(1), strokeSub)
            }
        }
        val couponHead = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(6f))
        }
        couponHead.addView(ImageView(a).apply {
            setImageResource(R.drawable.ic_ticket)
            setColorFilter(goldDark)
        }, LinearLayout.LayoutParams(dp(16f), dp(16f)))
        couponHead.addView(TextView(a).apply {
            text = a.getString(R.string.sub_coupon_label)
            textSize = 12f
            setTextColor(fgMuted)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(6f), 0, 0, 0)
        })
        couponBox.addView(couponHead)

        val couponRow = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val couponInput = EditText(a).apply {
            hint = a.getString(R.string.sub_coupon_hint)
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            typeface = Typeface.MONOSPACE
            textSize = 13.5f
            setTextColor(fgPrimary)
            setHintTextColor(fgMuted)
            setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
            background = GradientDrawable().apply {
                cornerRadius = 10 * d
                setColor(bgCard)
                setStroke(dp(1f).coerceAtLeast(1), strokeSub)
            }
        }
        val couponBtn = Button(a).apply {
            text = a.getString(R.string.sub_coupon_btn)
            isAllCaps = false
            textSize = 13f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(14f), 0, dp(14f), 0)
            minimumHeight = dp(38f)
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(goldBright, goldDark),
            ).apply { cornerRadius = 10 * d }
        }
        couponRow.addView(couponInput, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            rightMargin = dp(8f)
        })
        couponRow.addView(couponBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(38f)))
        couponBox.addView(couponRow)
        box.addView(couponBox, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(4f)
        })

        val statusView = TextView(a).apply {
            textSize = 12.5f
            setTextColor(redFg)
            setPadding(dp(2f), dp(8f), dp(2f), 0)
            visibility = View.GONE
        }
        box.addView(statusView)

        outer.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        // Action row: Verify + Close
        val btnRow = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12f), 0, 0)
        }
        val closeBtn = Button(a).apply {
            text = a.getString(R.string.sub_close)
            isAllCaps = false
            textSize = 14f
            setTextColor(fgPrimary)
            setTypeface(typeface, Typeface.BOLD)
            background = GradientDrawable().apply {
                cornerRadius = 12 * d
                setColor(bgSub)
                setStroke(dp(1f).coerceAtLeast(1), strokeSub)
            }
            setOnClickListener { hideKeyboard(a, couponInput); dlg.dismiss() }
        }
        val verifyBtn = Button(a).apply {
            text = a.getString(R.string.sub_verify)
            isAllCaps = false
            textSize = 14f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(0xFF0EA5E9.toInt(), 0xFF2563EB.toInt()),
            ).apply { cornerRadius = 12 * d }
            val icRef = a.getDrawable(R.drawable.ic_refresh)?.mutate()
            icRef?.setTint(Color.WHITE)
            icRef?.setBounds(0, 0, dp(16f), dp(16f))
            setCompoundDrawables(icRef, null, null, null)
            compoundDrawablePadding = dp(6f)
        }
        btnRow.addView(closeBtn, LinearLayout.LayoutParams(0, dp(44f), 1f).apply { rightMargin = dp(8f) })
        btnRow.addView(verifyBtn, LinearLayout.LayoutParams(0, dp(44f), 1.35f))
        outer.addView(btnRow)

        dlg.setView(outer)
        dlg.setOnShowListener {
            dlg.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }

        fun say(text: String, color: Int = redFg) {
            statusView.text = text
            statusView.setTextColor(color)
            statusView.visibility = View.VISIBLE
        }

        fun finishUnlock(toastMsg: String) {
            hideKeyboard(a, couponInput)
            Toast.makeText(a, toastMsg, Toast.LENGTH_LONG).show()
            runCatching { dlg.dismiss() }
            onUnlocked?.invoke()
        }

        couponBtn.setOnClickListener {
            val entered = couponInput.text?.toString().orEmpty().trim()
            if (entered.isEmpty()) { say(a.getString(R.string.sub_coupon_invalid)); return@setOnClickListener }
            if (checking) return@setOnClickListener
            checking = true
            couponBtn.isEnabled = false
            say(a.getString(R.string.sub_coupon_checking), amberFg)
            val app = a.applicationContext
            Thread({
                val res = redeemCoupon(app, entered)
                a.runOnUiThread {
                    checking = false
                    if (a.isFinishing || a.isDestroyed) return@runOnUiThread
                    couponBtn.isEnabled = true
                    when (res) {
                        "master" -> finishUnlock(a.getString(R.string.sub_master_ok))
                        "active" -> {
                            val u = subUntil(app)
                            finishUnlock(
                                if (u > 0L) a.getString(R.string.sub_activated_until, SubLogic.formatDateUtc(u))
                                else a.getString(R.string.sub_activated),
                            )
                        }
                        "used" -> say(a.getString(R.string.sub_coupon_used))
                        "expired" -> say(a.getString(R.string.sub_expired_remote))
                        "invalid" -> say(a.getString(R.string.sub_coupon_invalid))
                        else -> say(a.getString(R.string.sub_err_net))
                    }
                }
            }, "kg-sub-coupon").start()
        }

        verifyBtn.setOnClickListener {
            if (checking) return@setOnClickListener
            checking = true
            verifyBtn.isEnabled = false
            say(a.getString(R.string.sub_checking), amberFg)
            val app = a.applicationContext
            Thread({
                val res = verify(app)
                a.runOnUiThread {
                    checking = false
                    if (a.isFinishing || a.isDestroyed) return@runOnUiThread
                    verifyBtn.isEnabled = true
                    when (res) {
                        "active" -> {
                            val u = subUntil(app)
                            finishUnlock(
                                if (u > 0L) a.getString(R.string.sub_activated_until, SubLogic.formatDateUtc(u))
                                else a.getString(R.string.sub_activated),
                            )
                        }
                        "no_account" -> say(a.getString(R.string.sub_no_account))
                        "expired", "already_used" -> say(a.getString(R.string.sub_expired_remote))
                        "not_found", "inactive" -> say(a.getString(R.string.sub_not_active))
                        else -> say(a.getString(R.string.sub_err_net))
                    }
                }
            }, "kg-sub-verify").start()
        }

        dlg.setOnDismissListener { showing = null }
        showing = WeakReference(dlg)
        dlg.show()
    }
}
