package dev.kidguard.parent

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.util.Log
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.lang.ref.WeakReference
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom

/**
 * Subscription + 2-hour trial manager for the `sub` flavor (`kidguard-parents-sub.apk`).
 * Free flavor (`BuildConfig.SUB_REQUIRED == false`) short-circuits to unlocked everywhere.
 *
 * - Never shows a popup on launch; call [showDialog] only when the user taps a button while locked.
 * - Verifies a unique per-install code against `subs/<CODE>` on the GitHub `subscriptions` branch.
 * - Once verified, persists `subscribed = true` with `commit()` and never checks GitHub again.
 */
object Sub {
    private const val PREFS = "kg_sub"
    private const val K_FIRST = "firstLaunchAt"
    private const val K_MAX = "maxSeenAt"
    private const val K_CODE = "code"
    private const val K_SUB = "subscribed"
    private const val K_SUB_AT = "subAt"
    private const val K_SUB_UNTIL = "subUntil"   // 0L = lifetime (no expiry)
    private const val K_SUB_SIG = "subSig"       // normalized body of last activated file (guards renewing same `30d`)
    private const val K_USED_COUPONS = "usedCoupons"

    @Volatile private var showing: WeakReference<AlertDialog>? = null
    @Volatile private var checking = false

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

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

    fun isSubscribed(c: Context): Boolean {
        if (!BuildConfig.SUB_REQUIRED) return false
        val p = prefs(c)
        if (!p.getBoolean(K_SUB, false)) return false
        val until = p.getLong(K_SUB_UNTIL, 0L)
        if (until <= 0L) return true
        val effective = maxOf(System.currentTimeMillis(), p.getLong(K_MAX, 0L))
        return effective < until
    }

    fun subUntil(c: Context): Long = prefs(c).getLong(K_SUB_UNTIL, 0L)

    fun isLocked(c: Context): Boolean {
        if (!BuildConfig.SUB_REQUIRED) return false
        val p = prefs(c)
        val sub = p.getBoolean(K_SUB, false)
        val until = p.getLong(K_SUB_UNTIL, 0L)
        if (sub && until <= 0L) return false   // lifetime: never expires, never checks again
        val now = System.currentTimeMillis()
        val first = p.getLong(K_FIRST, 0L)
        val maxSeen = p.getLong(K_MAX, 0L)
        if (now > maxSeen) p.edit().putLong(K_MAX, now).apply()
        return SubLogic.isLocked(true, sub, first, maxSeen, now, until)
    }

    /**
     * Checks GitHub `subscriptions` branch for `subs/<CODE>`.
     * While an active (lifetime or unexpired) subscription is saved locally, returns `"active"` immediately
     * without any network request.
     * Results: `"active"` | `"expired"` | `"not_found"` | `"inactive"` | `"already_used"` | `"error"`.
     */
    fun verify(c: Context): String {
        if (!BuildConfig.SUB_REQUIRED) return "active"
        val p = prefs(c)
        val now = System.currentTimeMillis()
        val maxSeen = maxOf(now, p.getLong(K_MAX, 0L))
        val prevSub = p.getBoolean(K_SUB, false)
        val prevUntil = p.getLong(K_SUB_UNTIL, 0L)
        if (prevSub && (prevUntil <= 0L || maxSeen < prevUntil)) return "active"
        val prevSig = p.getString(K_SUB_SIG, "").orEmpty()
        val userCode = code(c)
        val url = SubLogic.verifyUrl(userCode, now / 1000L)
        return try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 10_000
                useCaches = false
                setRequestProperty("Cache-Control", "no-cache")
            }
            try {
                when (conn.responseCode) {
                    200 -> {
                        val body = conn.inputStream.use { String(it.readBytes().take(4096).toByteArray(), Charsets.UTF_8) }
                        val grant = SubLogic.parseGrant(body, maxSeen)
                        if (!grant.active) "inactive"
                        else if (!SubLogic.canActivate(grant, prevSig, maxSeen)) {
                            if (grant.days > 0 && grant.sig == prevSig) "already_used" else "expired"
                        } else {
                            p.edit()
                                .putBoolean(K_SUB, true)
                                .putLong(K_SUB_AT, now)
                                .putLong(K_SUB_UNTIL, grant.untilMs)
                                .putString(K_SUB_SIG, grant.sig)
                                .putLong(K_MAX, maxSeen)
                                .commit()
                            "active"
                        }
                    }
                    404 -> "not_found"
                    else -> {
                        Log.w("KGSub", "verify HTTP ${conn.responseCode}")
                        "error"
                    }
                }
            } finally {
                conn.disconnect()
            }
        } catch (e: Throwable) {
            Log.w("KGSub", "verify failed", e)
            "error"
        }
    }

    /**
     * Redeems a coupon code (checks built-in hashed table first, then optional GitHub `subscriptions/coupons/<CODE>`).
     * Each coupon can only be redeemed once on a device.
     * Results: `"active"` | `"used"` | `"invalid"` | `"expired"` | `"error"`.
     */
    fun redeemCoupon(c: Context, rawCode: String): String {
        if (!BuildConfig.SUB_REQUIRED) return "active"
        val clean = SubLogic.normalizeCoupon(rawCode)
        if (clean.isEmpty()) return "invalid"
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
            p.edit()
                .putBoolean(K_SUB, true)
                .putLong(K_SUB_AT, now)
                .putLong(K_SUB_UNTIL, until)
                .putString(K_SUB_SIG, "coupon:$hash")
                .putLong(K_MAX, maxSeen)
                .putStringSet(K_USED_COUPONS, used)
                .commit()
            return "active"
        }

        val url = SubLogic.couponUrl(clean, now / 1000L) ?: return "invalid"
        return try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 10_000
                useCaches = false
                setRequestProperty("Cache-Control", "no-cache")
            }
            try {
                when (conn.responseCode) {
                    200 -> {
                        val body = conn.inputStream.use { String(it.readBytes().take(4096).toByteArray(), Charsets.UTF_8) }
                        val grant = SubLogic.parseGrant(body, maxSeen)
                        if (!grant.active) "invalid"
                        else if (!grant.isLifetime && grant.untilMs <= maxSeen) "expired"
                        else {
                            used.add(hash)
                            p.edit()
                                .putBoolean(K_SUB, true)
                                .putLong(K_SUB_AT, now)
                                .putLong(K_SUB_UNTIL, grant.untilMs)
                                .putString(K_SUB_SIG, "coupon:$hash")
                                .putLong(K_MAX, maxSeen)
                                .putStringSet(K_USED_COUPONS, used)
                                .commit()
                            "active"
                        }
                    }
                    404 -> "invalid"
                    else -> "error"
                }
            } finally {
                conn.disconnect()
            }
        } catch (e: Throwable) {
            Log.w("KGSub", "coupon failed", e)
            "error"
        }
    }

    /** Shows the Go Premium dialog (only call when the user taps a crowned feature / button while locked). */
    fun showDialog(a: Activity, onUnlocked: (() -> Unit)? = null) {
        if (!BuildConfig.SUB_REQUIRED || a.isFinishing || a.isDestroyed) return
        if (!isLocked(a)) return
        if (showing?.get()?.isShowing == true) return
        val userCode = code(a)
        val d = a.resources.displayMetrics.density
        val pad = (18 * d).toInt()
        val scroll = ScrollView(a)
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (10 * d).toInt(), pad, (8 * d).toInt())
        }
        scroll.addView(box)

        val wasSubExpired = prefs(a).getBoolean(K_SUB, false) && prefs(a).getLong(K_SUB_UNTIL, 0L) > 0L
        val msg = TextView(a).apply {
            text = if (wasSubExpired) a.getString(R.string.sub_body_expired, SubLogic.formatDateUtc(prefs(a).getLong(K_SUB_UNTIL, 0L)))
            else a.getString(R.string.sub_body, SubLogic.TRIAL_HOURS)
            textSize = 13.5f
        }
        box.addView(msg)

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
