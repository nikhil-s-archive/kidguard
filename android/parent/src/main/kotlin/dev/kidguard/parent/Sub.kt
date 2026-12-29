package dev.kidguard.parent

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.text.InputType
import android.util.Log
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom

/**
 * Subscription + 30-min trial manager for the `sub` flavor (`kidguard-parents-sub.apk`).
 * Free flavor (`BuildConfig.SUB_REQUIRED == false`) short-circuits to unlocked everywhere.
 *
 * - Never shows a popup on launch; call [showDialog] when the user taps a feature while locked
 *   (or with `force = true` from Settings -> Subscription).
 * - Links active subscriptions to the signed-in parent account username when present, while keeping
 *   the trial clock and redeemed coupons device-wide so signing out cannot reset them.
 * - Verifies a unique per-install code against `subs/<CODE>` (or `accounts/<USERNAME>`) on the GitHub `subscriptions` branch.
 */
object Sub {
    private const val PREFS = "kg_sub"
    private const val K_FIRST = "firstLaunchAt"
    private const val K_MAX = "maxSeenAt"
    private const val K_CODE = "code"
    private const val K_ACCOUNT = "account"
    private const val K_SUB_OWNER = "subOwner"
    private const val K_ACCOUNTS_SUB = "accountsSub"
    private const val K_SUB = "subscribed"
    private const val K_SUB_AT = "subAt"
    private const val K_SUB_UNTIL = "subUntil"   // 0L = lifetime (no expiry)
    private const val K_SUB_SIG = "subSig"       // normalized body of last activated file (guards renewing same `30d`)
    private const val K_USED_COUPONS = "usedCoupons"

    private data class Record(val sub: Boolean, val until: Long, val sig: String)

    @Volatile private var showing: WeakReference<AlertDialog>? = null
    @Volatile private var checking = false
    /** In-memory master-key unlock bound to this phone's device id (never saved to prefs or linked to an account). */
    @Volatile private var sessionDeviceId: String? = null

    private fun deviceId(c: Context): String {
        val aid = runCatching {
            Settings.Secure.getString(c.contentResolver, Settings.Secure.ANDROID_ID)
        }.getOrNull()?.trim().orEmpty()
        return aid.ifEmpty { code(c) }
    }

    fun isSessionUnlocked(c: Context): Boolean =
        BuildConfig.SUB_REQUIRED && SubLogic.isSessionUnlocked(sessionDeviceId, deviceId(c))

    /** Clears the in-memory master-key unlock when the app is closed. */
    fun clearSession() { sessionDeviceId = null }

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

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

    /** Call once from `MainActivity.onCreate`: records first launch time and ensures a unique user code exists. */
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
        if (SubLogic.cleanCode(p.getString(K_CODE, null)).isEmpty()) {
            val bytes = ByteArray(12).also { SecureRandom().nextBytes(it) }
            ed.putString(K_CODE, SubLogic.makeCode(bytes))
            dirty = true
        }
        if (dirty) ed.commit()
    }

    fun code(c: Context): String {
        val p = prefs(c)
        val existing = SubLogic.cleanCode(p.getString(K_CODE, null))
        if (existing.isNotEmpty()) return existing
        val bytes = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val generated = SubLogic.makeCode(bytes)
        p.edit().putString(K_CODE, generated).commit()
        return generated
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
            .put("code", code(c))
            .put("account", account(c))
            .toString()
    }

    private fun fetchUrl(url: String): Pair<Int, String> {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 10_000
            useCaches = false
            setRequestProperty("Cache-Control", "no-cache")
        }
        return try {
            val code = conn.responseCode
            val body = if (code == 200) conn.inputStream.use { String(it.readBytes().take(4096).toByteArray(), Charsets.UTF_8) } else ""
            code to body
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Checks GitHub `subscriptions` branch for `subs/<CODE>`, and if 404 and an account is linked,
     * also checks `accounts/<USERNAME>`.
     * While an active (lifetime or unexpired) subscription is saved locally, returns `"active"` immediately
     * without any network request.
     * Results: `"active"` | `"expired"` | `"not_found"` | `"inactive"` | `"already_used"` | `"error"`.
     */
    fun verify(c: Context): String {
        if (!BuildConfig.SUB_REQUIRED) return "active"
        val p = prefs(c)
        val now = System.currentTimeMillis()
        val maxSeen = maxOf(now, p.getLong(K_MAX, 0L))
        val rec = readRecord(p)
        if (rec.sub && (rec.until <= 0L || maxSeen < rec.until)) return "active"
        val prevSig = rec.sig
        val userCode = code(c)
        val acc = account(c)
        val bust = now / 1000L
        val urls = buildList {
            add(SubLogic.verifyUrl(userCode, bust))
            SubLogic.accountVerifyUrl(acc, bust)?.let { add(it) }
        }
        return try {
            var lastStatus = "not_found"
            for (url in urls) {
                val (http, body) = fetchUrl(url)
                when (http) {
                    200 -> {
                        val grant = SubLogic.parseGrant(body, maxSeen)
                        return if (!grant.active) "inactive"
                        else if (!SubLogic.canActivate(grant, prevSig, maxSeen)) {
                            if (grant.days > 0 && grant.sig == prevSig) "already_used" else "expired"
                        } else {
                            val ed = p.edit()
                            saveRecord(ed, p, now, maxSeen, grant.untilMs, grant.sig)
                            ed.commit()
                            "active"
                        }
                    }
                    404 -> lastStatus = "not_found"
                    else -> {
                        Log.w("KGSub", "verify HTTP $http")
                        return "error"
                    }
                }
            }
            lastStatus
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
    fun redeemCoupon(c: Context, rawCode: String): String {
        if (!BuildConfig.SUB_REQUIRED) return "active"
        val clean = SubLogic.normalizeCoupon(rawCode)
        if (clean.isEmpty()) return "invalid"
        if (SubLogic.isMasterKey(clean)) {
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
            val until = if (localDays <= 0) 0L else maxSeen + localDays * SubLogic.DAY_MS
            used.add(hash)
            val ed = p.edit()
            saveRecord(ed, p, now, maxSeen, until, "coupon:$hash")
            ed.putStringSet(K_USED_COUPONS, used).commit()
            return "active"
        }

        val url = SubLogic.couponUrl(clean, now / 1000L) ?: return "invalid"
        return try {
            val (http, body) = fetchUrl(url)
            when (http) {
                200 -> {
                    val grant = SubLogic.parseGrant(body, maxSeen)
                    if (!grant.active) "invalid"
                    else if (!grant.isLifetime && grant.untilMs <= maxSeen) "expired"
                    else {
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

    /**
     * Shows the Go Premium dialog.
     * - When `force == false` (feature-tap gating), returns immediately if not locked.
     * - When `force == true` (opened from Settings -> Subscription), shows current status/trial/account/code.
     */
    fun showDialog(a: Activity, force: Boolean = false, onUnlocked: (() -> Unit)? = null) {
        if (!BuildConfig.SUB_REQUIRED || a.isFinishing || a.isDestroyed) return
        val locked = isLocked(a)
        if (!force && !locked) return
        if (showing?.get()?.isShowing == true) return
        val p = prefs(a)
        val rec = readRecord(p)
        val userCode = code(a)
        val acc = account(a)
        val now = System.currentTimeMillis()
        val maxSeen = maxOf(now, p.getLong(K_MAX, 0L))
        val first = p.getLong(K_FIRST, 0L)
        val active = rec.sub && (rec.until <= 0L || maxSeen < rec.until)
        val session = isSessionUnlocked(a)
        val d = a.resources.displayMetrics.density
        val pad = (18 * d).toInt()
        val scroll = ScrollView(a)
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (10 * d).toInt(), pad, (8 * d).toInt())
        }
        scroll.addView(box)

        val msg = TextView(a).apply {
            text = when {
                session -> a.getString(R.string.sub_body_master)
                active && rec.until > 0L -> a.getString(R.string.sub_activated_until, SubLogic.formatDateUtc(rec.until))
                active -> a.getString(R.string.sub_activated)
                rec.sub && rec.until > 0L -> a.getString(R.string.sub_body_expired, SubLogic.formatDateUtc(rec.until))
                !locked -> a.getString(R.string.sub_body_trial, SubLogic.minutesLeft(first, maxSeen, now))
                else -> a.getString(R.string.sub_body, SubLogic.TRIAL_MIN)
            }
            textSize = 13.5f
        }
        box.addView(msg)

        if (acc.isNotEmpty()) {
            val accTv = TextView(a).apply {
                text = a.getString(R.string.sub_account_label, acc)
                textSize = 12.5f
                setPadding(0, (6 * d).toInt(), 0, 0)
                setTextColor(0xFFD97706.toInt())
                setTypeface(typeface, Typeface.BOLD)
            }
            box.addView(accTv)
        }

        // Plans: Yearly ₹2,500 / Monthly ₹300 / Daily ₹50
        var selectedIdx = 0
        val planViews = ArrayList<LinearLayout>()
        fun paintPlans() {
            planViews.forEachIndexed { idx, v ->
                val sel = idx == selectedIdx
                v.background = GradientDrawable().apply {
                    cornerRadius = 12 * d
                    setColor(if (sel) 0x22D97706 else 0x10808080)
                    setStroke((if (sel) 2 else 1) * d.toInt().coerceAtLeast(1), if (sel) 0xFFD97706.toInt() else 0x33808080)
                }
            }
        }
        val plansWrap = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (12 * d).toInt(), 0, (4 * d).toInt())
        }
        SubLogic.PLANS.forEachIndexed { idx, plan ->
            val label = when (plan.id) {
                "yearly" -> a.getString(R.string.sub_plan_yearly)
                "monthly" -> a.getString(R.string.sub_plan_monthly)
                else -> a.getString(R.string.sub_plan_daily)
            }
            val row = LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((14 * d).toInt(), (11 * d).toInt(), (14 * d).toInt(), (11 * d).toInt())
                isClickable = true
                setOnClickListener { selectedIdx = idx; paintPlans() }
            }
            val nameTv = TextView(a).apply {
                text = label
                textSize = 15f
                setTypeface(typeface, Typeface.BOLD)
            }
            val priceTv = TextView(a).apply {
                text = plan.price
                textSize = 16f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(0xFFD97706.toInt())
            }
            row.addView(nameTv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(priceTv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = (8 * d).toInt()
            }
            plansWrap.addView(row, lp)
            planViews.add(row)
        }
        paintPlans()
        box.addView(plansWrap)

        // Unique user code for manual GitHub activation
        val codeLabel = TextView(a).apply {
            text = a.getString(R.string.sub_code_label)
            textSize = 12f
            setPadding(0, (6 * d).toInt(), 0, (4 * d).toInt())
            alpha = 0.7f
        }
        val codeView = TextView(a).apply {
            text = userCode
            textSize = 15f
            typeface = Typeface.MONOSPACE
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextIsSelectable(true)
            setPadding((10 * d).toInt(), (9 * d).toInt(), (10 * d).toInt(), (9 * d).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 10 * d
                setColor(0x14808080)
                setStroke((1 * d).toInt().coerceAtLeast(1), 0x33808080)
            }
        }
        box.addView(codeLabel)
        box.addView(codeView)

        // Bottom coupon code input + Activate button
        val couponLabel = TextView(a).apply {
            text = a.getString(R.string.sub_coupon_label)
            textSize = 12f
            setPadding(0, (14 * d).toInt(), 0, (4 * d).toInt())
            alpha = 0.75f
        }
        val couponRow = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val couponInput = EditText(a).apply {
            hint = a.getString(R.string.sub_coupon_hint)
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            typeface = Typeface.MONOSPACE
            textSize = 14f
        }
        val couponBtn = Button(a).apply {
            text = a.getString(R.string.sub_coupon_btn)
            isAllCaps = false
        }
        couponRow.addView(couponInput, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        couponRow.addView(couponBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        box.addView(couponLabel)
        box.addView(couponRow)

        val statusView = TextView(a).apply {
            textSize = 13f
            setPadding(0, (8 * d).toInt(), 0, 0)
            text = ""
        }
        box.addView(statusView)

        val dlg = AlertDialog.Builder(a)
            .setTitle(a.getString(R.string.sub_title_crown))
            .setView(scroll)
            .setPositiveButton(R.string.sub_verify, null)
            .setNeutralButton(R.string.sub_copy, null)
            .setNegativeButton(R.string.sub_close, null)
            .create()

        fun finishUnlock(app: Context) {
            val u = subUntil(app)
            val okMsg = if (u > 0L) a.getString(R.string.sub_activated_until, SubLogic.formatDateUtc(u))
            else a.getString(R.string.sub_activated)
            Toast.makeText(a, okMsg, Toast.LENGTH_LONG).show()
            dlg.dismiss()
            onUnlocked?.invoke()
        }

        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                val cm = a.getSystemService(ClipboardManager::class.java)
                cm?.setPrimaryClip(ClipData.newPlainText("code", userCode))
                Toast.makeText(a, R.string.sub_copied, Toast.LENGTH_SHORT).show()
            }
            couponBtn.setOnClickListener {
                val entered = couponInput.text?.toString().orEmpty().trim()
                if (entered.isEmpty()) { statusView.text = a.getString(R.string.sub_coupon_invalid); return@setOnClickListener }
                if (checking) return@setOnClickListener
                checking = true
                couponBtn.isEnabled = false
                statusView.text = a.getString(R.string.sub_coupon_checking)
                val app = a.applicationContext
                Thread({
                    val res = redeemCoupon(app, entered)
                    a.runOnUiThread {
                        checking = false
                        if (a.isFinishing || a.isDestroyed) return@runOnUiThread
                        couponBtn.isEnabled = true
                        when (res) {
                            "master" -> {
                                Toast.makeText(a, R.string.sub_master_ok, Toast.LENGTH_LONG).show()
                                dlg.dismiss()
                                onUnlocked?.invoke()
                            }
                            "active" -> finishUnlock(app)
                            "used" -> statusView.text = a.getString(R.string.sub_coupon_used)
                            "expired" -> statusView.text = a.getString(R.string.sub_expired_remote)
                            "invalid" -> statusView.text = a.getString(R.string.sub_coupon_invalid)
                            else -> statusView.text = a.getString(R.string.sub_err_net)
                        }
                    }
                }, "kg-sub-coupon").start()
            }
            val verifyBtn = dlg.getButton(AlertDialog.BUTTON_POSITIVE)
            verifyBtn.setOnClickListener {
                if (checking) return@setOnClickListener
                checking = true
                verifyBtn.isEnabled = false
                statusView.text = a.getString(R.string.sub_checking)
                val app = a.applicationContext
                Thread({
                    val res = verify(app)
                    a.runOnUiThread {
                        checking = false
                        if (a.isFinishing || a.isDestroyed) return@runOnUiThread
                        verifyBtn.isEnabled = true
                        when (res) {
                            "active" -> finishUnlock(app)
                            "expired", "already_used" -> statusView.text = a.getString(R.string.sub_expired_remote)
                            "not_found", "inactive" -> statusView.text = a.getString(R.string.sub_not_active)
                            else -> statusView.text = a.getString(R.string.sub_err_net)
                        }
                    }
                }, "kg-sub-verify").start()
            }
        }
        dlg.setOnDismissListener { showing = null }
        showing = WeakReference(dlg)
        dlg.show()
    }
}
