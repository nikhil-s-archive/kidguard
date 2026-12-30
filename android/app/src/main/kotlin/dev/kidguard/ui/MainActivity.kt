package dev.kidguard

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.location.LocationManager
import android.net.Uri
import android.os.Bundle
import android.graphics.Bitmap
import android.widget.ImageView
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** The child's screen: is the guard on, and (only while pairing is open) the 6-digit code for the parent. */
/** "Mở ghép lại" from the child's screen waits this long (see Store.recoverAt). */
private const val RECOVER_MS = 24 * 3_600_000L

class MainActivity : Activity() {
    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(Lang.wrap(base))   // in-app language (Android 8-12)
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var ui2: Ui
    private lateinit var status: LinearLayout
    private lateinit var code: TextView
    private lateinit var codeLabel: TextView
    private lateinit var hint: TextView
    private lateinit var pairBtn: Button
    private lateinit var pairStop: Button
    private lateinit var steps: SetupSteps
    private lateinit var homeCard: LinearLayout
    private var palKey = ""
    private lateinit var selfBtn: Button
    private lateinit var hideIconBtn: Button
    private lateinit var hideMainBtn: Button
    private lateinit var revealBtn: Button
    private lateinit var recoverBtn: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val tc = android.os.SystemClock.elapsedRealtime()
        window.decorView.post { android.util.Log.i("KG.perf", "main create ${android.os.SystemClock.elapsedRealtime() - tc}ms") }
        Guard.start(this)
        // the kid launcher's palette (accent + light / dark from its "Tuỳ chỉnh"), so this screen looks like Kid Home
        val pal = launcherPal(); palKey = pal.toString()
        val u = Ui(this, pal); ui2 = u
        val pad = dp(20)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, dp(36), pad, pad) }
        // header: shield badge + name + health line (opens the status details), "Thêm" sheet button on the right
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(android.widget.ImageView(this).apply {
            background = u.shape(u.tint, 14); scaleType = android.widget.ImageView.ScaleType.CENTER; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setImageDrawable(Ic.get(this@MainActivity, if (Flavor.HOME) R.drawable.li_house else R.drawable.li_gamepad_2, u.accent, dp(24)))
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        val names = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(48); isClickable = true; isFocusable = true
            setPadding(dp(4), 0, dp(4), 0)
            background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(Color.argb(40, 128, 128, 128)), null, u.shape(Color.WHITE, 12))
            setOnClickListener { showStatus() }
        }
        names.addView(u.label(if (Flavor.HOME) getString(R.string.home_app) else "GameBoost", 20f, u.text, true).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO })
        health = u.label("", 13f, u.sub).apply { compoundDrawablePadding = dp(6); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        names.addView(health)
        healthBox = names
        head.addView(names, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8) })
        head.addView(android.widget.ImageView(this).apply {
            background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(Color.argb(40, 128, 128, 128)), u.shape(u.card, 24, u.stroke, 1), null)
            scaleType = android.widget.ImageView.ScaleType.CENTER; isClickable = true; isFocusable = true
            setImageDrawable(Ic.get(this@MainActivity, R.drawable.li_ellipsis, u.text, dp(22)))
            contentDescription = getString(R.string.home_more_desc)
            setOnClickListener { sheet.show() }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        col.addView(head)
        colRoot = col; headView = head
        // after a release (parent removed KidGuard's management): one honest card instead of rows that read as broken
        releasedCard = u.cardBox(18).apply {
            visibility = View.GONE
            addView(u.label(getString(R.string.rel_title), 18f, u.text, true))
            addView(u.label(getString(R.string.rel_body), 15f, u.sub).apply { setLineSpacing(0f, 1.15f); setPadding(0, dp(8), 0, 0) })
        }
        col.addView(releasedCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
        // pairing card (with "Show QR" button) right at the top under the header (above setup steps and status)
        pairCard = u.cardBox(18)
        revealBtn = u.button(getString(R.string.main_reveal), R.drawable.li_link, true) {
            Store.of(this).codeRevealUntil = System.currentTimeMillis() + 10 * 60_000; refresh()
        }
        pairCard.addView(revealBtn, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        codeLabel = u.label(getString(R.string.main_code_label), 12f, u.sub, true).apply { letterSpacing = 0.1f; gravity = Gravity.CENTER }
        pairCard.addView(codeLabel, LinearLayout.LayoutParams(-1, -2))
        code = TextView(this).apply { textSize = 46f; gravity = Gravity.CENTER; letterSpacing = 0.12f; setPadding(0, dp(6), 0, dp(10)); setTypeface(Typeface.MONOSPACE, Typeface.BOLD); setTextColor(u.accent) }
        pairCard.addView(code)
        qr = ImageView(this).apply { visibility = View.GONE; contentDescription = getString(R.string.main_qr_desc) }
        pairCard.addView(qr, LinearLayout.LayoutParams(dp(208), dp(208)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(10) })
        hint = TextView(this).apply { textSize = 15f; setTextColor(u.sub); setLineSpacing(0f, 1.15f) }
        pairCard.addView(hint)
        // a code opened by a parent ("pair another device") can be closed now instead of waiting 10 min; closing only refuses pairing, it opens nothing
        pairStop = u.button(getString(R.string.main_code_stop), R.drawable.li_x, false) { Store.of(this@MainActivity).closePairing(); refresh() }.apply { visibility = View.GONE }
        pairCard.addView(pairStop, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        col.addView(pairCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        // "Việc cần làm · 3/7": every setup step (both modes), right under the pairing card until all are done
        steps = SetupSteps(this, u)
        col.addView(steps.box)
        hideMainBtn = u.button(getString(R.string.main_hide_icon), R.drawable.li_eye_off, false) { hideAppManually() }
        if (!Flavor.HOME) col.addView(hideMainBtn, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        // status details (tech rows + Device Owner checklist): a modal from the health line / the sheet, not the home screen
        statusBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        status = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        statusBox.addView(status)
        // status card: time left today, or why the phone is locked and until when, with the one primary button
        buildHero(u)
        col.addView(hero)
        // "Thêm" sheet: everything secondary, in three groups (rows are added below where each one is built)
        buildSheet(u)
        // quick tiles: SOS first (keeps its confirm modal, see askSos), then the tiles the child picked (KidTilesLogic), then Edit
        quickBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        sosBtn = u.tile(getString(R.string.home_sos), R.drawable.li_siren, u.danger) { if (paired(R.string.home_sos)) askSos() }.apply { contentDescription = getString(R.string.main_sos) }
        // v0.9.7 check-ins: secondary, no alarm (see askCheckin)
        ciArrived = u.tile(getString(R.string.main_ci_arrived), R.drawable.li_map_pin, u.accent) { if (paired(R.string.main_ci_arrived)) askCheckin("arrived") }
        ciPickup = u.tile(getString(R.string.main_ci_pickup), R.drawable.li_car, u.accent) { if (paired(R.string.main_ci_pickup)) askCheckin("pickup") }
        tiles = linkedMapOf(
            "sos" to sosBtn, "arrived" to ciArrived, "pickup" to ciPickup,
            "lock" to u.tile(getString(R.string.q_lock_short), R.drawable.li_lock, u.accent) { Quick.lockOrSay(this) }.apply { contentDescription = getString(R.string.q_lock) },
            "more" to u.tile(getString(R.string.main_more), R.drawable.li_timer, u.accent) { if (paired(R.string.main_more)) askMore() },
            "usage" to u.tile(getString(R.string.ust_title), R.drawable.li_chart_column, u.accent) { runCatching { startActivity(Intent(this, UsageStatsActivity::class.java)) } },
            "nlog" to u.tile(getString(R.string.nlog_title), R.drawable.li_bell, u.accent) { runCatching { startActivity(Intent(this, NotifLogActivity::class.java)) } },
            "chat" to u.tile(getString(R.string.chat_tile), R.drawable.li_mail, u.accent) { runCatching { startActivity(Intent(this, ChatActivity::class.java)) } },
            "files" to u.tile(getString(R.string.files_menu), R.drawable.li_send, u.accent) { if (paired(R.string.files_menu)) ChatActivity.open(this, true) },
            "log" to u.tile(getString(R.string.main_log), R.drawable.li_scroll_text, u.accent) { showLog() },
            "clean" to u.tile(getString(R.string.kc_tile), R.drawable.li_eraser, u.accent) { runClean() },
            "edit" to u.tile(getString(R.string.tiles_edit), R.drawable.li_pencil, u.accent) { editTiles() },
        )
        // long-press on any tile = edit too (Android Quick Settings / iOS Control Center habit)
        tiles.forEach { (id, b) -> if (id != "sos") b.setOnLongClickListener { editTiles(); true } }
        layoutTiles()
        col.addView(quickBox, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(22) })
        // Kid Home: offered on the main screen while it isn't the home screen (it used to hide in "Tính năng và quyền")
        homeCard = u.cardBox(16).apply { (layoutParams as LinearLayout.LayoutParams).topMargin = dp(22) }
        homeCard.addView(u.label(getString(R.string.kh_title), 18f, u.text, true).apply {
            setCompoundDrawablesRelative(u.badge(R.drawable.li_house, u.onPrimary, u.primary, 40, 22, 12), null, null, null)
            compoundDrawablePadding = dp(12); gravity = Gravity.CENTER_VERTICAL
        })
        homeCard.addView(u.label(getString(R.string.kh_body), 14f).apply { setPadding(0, dp(8), 0, 0); setLineSpacing(0f, 1.1f) })
        homeCard.addView(u.button(getString(R.string.feat_launcher_use), R.drawable.li_house, true) { FeaturesSheet.fix(this, ui2, "home") { askPin() } })
        col.addView(homeCard)
        // basic mode can't update silently: a downloaded, verified update waits for this tap (owner installs by itself)
        updBtn = u.button(getString(R.string.main_update), R.drawable.li_shield, false) {
            if (!Update.installInteractive(this)) Toasts.show(this, getString(R.string.main_update_allow), true)
        }
        col.addView(updBtn, 1)   // right under the header
        moreBtn = u.button(getString(R.string.main_more), R.drawable.li_timer, true) { askMore() }
        hero.addView(moreBtn, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
        hero.addView(heroUnlock); hero.addView(kidNotes)
        moreRow = u.listRow(getString(R.string.main_more), R.drawable.li_timer) { sheet.dismiss(); askMore() }
        kidG.addView(moreRow)
        // "Mở gấp app" (Urgent): an app that won't open while protection is on, without waiting for the parent
        urgentRow = u.listRow(getString(R.string.urg_menu), R.drawable.li_zap) { sheet.dismiss(); askUrgent(null) }.apply { visibility = View.GONE }   // refresh shows it once paired
        kidG.addView(urgentRow)
        unlockBtn = u.listRow(getString(R.string.main_unlock), R.drawable.li_key) { sheet.dismiss(); askUnlock() }
        parentG.addView(unlockBtn)
        pairBtn = u.listRow(getString(R.string.main_pair_more), R.drawable.li_link) { sheet.dismiss(); askPin() }
        parentG.addView(pairBtn)
        // "Bố mẹ quản lý trên máy này": first in the sheet's parent group (self-contained: askAdmin + refresh visibility)
        adminBtn = u.listRow(getString(R.string.main_admin), R.drawable.li_users) { sheet.dismiss(); askAdmin() }
        parentG.addView(adminBtn, 1)
        // report a problem to the developer (Support.kt): the same PIN, then the page's "Gửi lỗi" tab
        // no PIN on purpose (owner 2026-11-11: a parent who forgot the PIN must still reach the developer); replies stay on the parent page
        supportBtn = u.listRow(getString(R.string.main_support), R.drawable.li_message_circle) { sheet.dismiss(); askSupport() }
        parentG.addView(supportBtn)
        col.addView(u.cardBox(4).apply {
            addView(u.listRow(getString(R.string.main_my_rules), R.drawable.li_shield) { showMyRules() })
            addView(u.listRow(getString(R.string.main_watch), R.drawable.li_eye) { startActivity(Intent(this@MainActivity, WatchActivity::class.java)) })
        },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(22) })
        kidG.addView(u.listRow(getString(R.string.main_log), R.drawable.li_scroll_text) { sheet.dismiss(); showLog() })
        // shared folder (Files.kt): FilesActivity = what was sent / received + the picker button
        kidG.addView(u.listRow(getString(R.string.files_menu), R.drawable.li_send) { sheet.dismiss(); ChatActivity.open(this@MainActivity, true) })
        recoverBtn = u.listRow(getString(R.string.main_recover), R.drawable.li_link, chevron = false) {}
        holdToRun(recoverBtn, 10_000) {
            // only reachable while no PIN is set (see refresh). Not at once: a child could pair their own browser and
            // release. Pairing opens in 24 h, the parents are told now and can cancel by setting a PIN.
            val s = Store.of(this)
            if (s.rules.pinHash.isBlank() && s.recoverAt == 0L) {
                s.recoverAt = System.currentTimeMillis() + RECOVER_MS
                s.log(R.string.log_recover_req)
                s.event("pairing", R.string.ev_recover_req)
                Guard.poke(this)
                Modal(this, ui2).show(R.drawable.li_link, Modal.Tone.INFO, getString(R.string.main_recover_title),
                    getString(R.string.main_recover_body))
            }
            refresh()
        }
        parentG.addView(recoverBtn)
        // one screen for "what runs / what's missing" (status rows + features + battery), also from the health line
        devG.addView(u.listRow(getString(R.string.prot_title), R.drawable.li_circle_check) { sheet.dismiss(); showStatus() })
        // kid conveniences: a lock icon on the home screen, and where the phone keeps "double tap to wake"
        kidG.addView(u.listRow(u.twoLine(getString(R.string.main_pin_lock), getString(R.string.ms_pin_lock_sub)), R.drawable.li_lock) {
            sheet.dismiss()
            // our own home has no pinned shortcuts (none of any app): put its built-in 1x1 lock widget there instead
            if (Quick.addLockToOwnHome(this)) return@listRow
            if (!Quick.requestPin(this)) Modal(this, ui2).show(R.drawable.li_lock, Modal.Tone.INFO, getString(R.string.q_lock), getString(R.string.main_pin_lock_no))
        })
        kidG.addView(u.listRow(getString(R.string.main_gestures), R.drawable.li_smartphone) { sheet.dismiss(); askGestures() })
        // language: harmless, so no PIN (the parent's rules don't depend on it)
        val langName = Langs.ALL.firstOrNull { it.first == Lang.get(this) }?.second ?: getString(R.string.lang_system)
        kidG.addView(u.listRow(u.twoLine(getString(R.string.lang_title), langName), R.drawable.li_globe) { sheet.dismiss(); askLang() })
        // check GitHub now: no PIN, it only installs the official newer release (owner: silent; basic: system prompt)
        updRow = u.listRow(getString(R.string.main_check_update, BuildConfig.VERSION_NAME), R.drawable.li_refresh_cw, chevron = false) { checkUpdate() }
        devG.addView(updRow)
        selfBtn = u.listRow(getString(R.string.main_self), R.drawable.li_wifi) { sheet.dismiss(); openSelfSetup() }
        devG.addView(selfBtn)
        hideIconBtn = u.listRow(getString(R.string.main_hide_icon), R.drawable.li_eye_off, chevron = false) {
            sheet.dismiss()
            hideAppManually()
        }
        if (!Flavor.HOME) devG.addView(hideIconBtn)
        setContentView(ScrollView(this).apply { setBackgroundColor(u.bg); isFillViewport = true; addView(col) })
        window.statusBarColor = u.bg; window.navigationBarColor = u.bg
        if (!u.dark) window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or (if (android.os.Build.VERSION.SDK_INT >= 27) View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else 0)
    }

    /** Hides the GameBoost launcher icon immediately when tapped by the user. */
    private fun hideAppManually() {
        LauncherSafe.forceHideIcon(this)
        Toasts.show(this, getString(R.string.main_hide_icon_done))
        refresh()
    }

    private lateinit var updRow: Button
    private var updPolling = false

    /**
     * Update hand-off on every resume (owner 2026-11-18: downloaded, then nothing until he left, came back and tapped
     * again): say "updated to vX" once after an install; while on screen, the confirm screen from [UpdateReceiver] is
     * started from here (a background start can be blocked); one that came while away is started now; a download the
     * child asked for that became "ready" while away goes on to the confirm screen.
     */
    private fun resumeUpdate() {
        Update.justUpdated(this)
        Update.showConfirm = { i -> ui.post { launched = true; runCatching { startActivity(i) } } }
        if (intent?.action == Update.ACTION_INSTALL) { intent.action = null; Update.wanted = true }   // the update notification's tap
        val c = Update.confirm
        if (c != null) {
            Update.confirm = null
            if (System.currentTimeMillis() - Update.confirmAt < 10 * 60_000L) { launched = true; runCatching { startActivity(c) } }
        } else if (Update.wanted && !updPolling) ui.postDelayed({
            // after a Back on the confirm screen the ABORTED broadcast (clears [Update.wanted]) may come after this onResume
            if (Update.wanted && !updPolling && Update.stateJson(this).optString("status") == "ready") Update.installInteractive(this)
        }, 1500)
    }

    /** "Kiểm tra cập nhật": forced [Update.start] on its own thread; the row's text shows progress, polled from [Update.stateJson]. */
    private fun checkUpdate() {
        if (updPolling) return
        updPolling = true
        val runs0 = Update.runs
        Update.wanted = true   // short quiet-install wait; "ready" opens the confirm screen, also after leaving and coming back
        val started = Update.start(this, true)   // false = a run is already going: just follow it
        val t0 = System.currentTimeMillis()
        val idle = getString(R.string.main_check_update, BuildConfig.VERSION_NAME)
        // the "…" sheet closes on tap, so every phase is also said in a toast (the row text alone was never seen)
        var said = ""
        // one toast per phase ([key]); the row text follows the download percent
        fun say(msg: String, long: Boolean = false, key: String = msg) { updRow.text = msg; if (key != said) { said = key; Toasts.show(this, msg, long) } }
        fun end(msg: String?) { updPolling = false; if (msg != null) say(msg, true) else updRow.text = idle; if (msg != null) ui.postDelayed({ if (!updPolling) updRow.text = idle }, 6_000) }
        say(getString(R.string.upd_checking))
        val tick = object : Runnable {
            override fun run() {
                val st = Update.stateJson(this@MainActivity)
                val status = st.optString("status")
                val fresh = !started || Update.runs > runs0
                when {
                    System.currentTimeMillis() - t0 > 300_000 -> end(getString(R.string.upd_failed, getString(R.string.err_generic)))
                    !fresh -> ui.postDelayed(this, 400)
                    status == "checking" -> { say(getString(R.string.upd_checking)); ui.postDelayed(this, 400) }
                    status == "downloading" -> {
                        val pct = st.optInt("pct", -1)
                        say(if (pct >= 0) getString(R.string.upd_downloading_pct, st.optString("latest"), pct) else getString(R.string.upd_downloading, st.optString("latest")), key = "downloading")
                        ui.postDelayed(this, 400)
                    }
                    // the install replaces this app: it closes, and the new version says "updated" when it opens
                    status == "installing" -> { say(getString(R.string.upd_installing_note, st.optString("latest")), true, key = "installing"); ui.postDelayed(this, 600) }
                    status == "failed" -> end(getString(R.string.upd_failed, st.optString("err").ifBlank { getString(R.string.err_generic) }))
                    status == "ready" -> {
                        if (Update.installInteractive(this@MainActivity)) end(getString(R.string.upd_installing, st.optString("latest")))
                        else { end(null); Toasts.show(this@MainActivity, getString(R.string.main_update_allow), true) }
                    }
                    UpdateLogic.newer(st.optString("latest"), Update.current()) -> ui.postDelayed(this, 400)   // between phases
                    else -> end(getString(R.string.upd_current, Update.current()))
                }
            }
        }
        ui.postDelayed(tick, 400)
    }

    /** Language picker: phone setting + every [Langs.ALL] entry in its own language. */
    private fun askLang() {
        val codes = listOf("") + Langs.ALL.map { it.first }
        val m = Modal(this, ui2)
        val pick = m.choice(listOf(getString(R.string.lang_system)) + Langs.ALL.map { it.second }, codes.indexOf(Lang.get(this)).coerceAtLeast(0), vertical = true)
        m.show(R.drawable.li_globe, Modal.Tone.INFO, getString(R.string.lang_title), null, pick.view, cancel = getString(R.string.cancel)) {
            // Android 13+ recreates the activity by itself when the language really changes
            if (Lang.set(this, codes[pick.selected]) && android.os.Build.VERSION.SDK_INT < 33) recreate()
            Guard.poke(this)
            true
        }
    }

    /** "Gửi lỗi cho nhà phát triển" without the PIN: a short note + the scrubbed report (Support.kt), then the code. */
    private lateinit var urgentRow: View
    /** "Mở gấp app": pick an app ([pkg] = from the "won't open" notification), confirm, open it with protection paused. */
    private fun askUrgent(pkg: String?) {
        if (!Urgent.on(this)) { Toasts.show(this, getString(R.string.urg_off), true); return }
        val app = applicationContext
        // owner 2026-12-08 "load chậm, lag máy": the sheet opens at once with "loading"; rows go in 24 per frame and icons
        // come from IconCache on its worker (was: wait for the list, then every getApplicationIcon on the main thread)
        val sh = if (pkg == null) Sheet(this, ui2, getString(R.string.urg_menu)) else null
        val wait = sh?.let { ui2.label(getString(R.string.urg_loading), 14f).apply { setPadding(dp(12), dp(8), dp(12), dp(8)) } }
        if (sh != null) { sh.body.addView(ui2.label(getString(R.string.urg_pick, Urgent.left(this), UrgentLogic.WINDOW_MS / 60_000), 14f).apply { setPadding(dp(12), 0, dp(12), dp(8)) }); sh.body.addView(wait); sh.show() }
        Thread {
            val apps = runCatching { Urgent.apps(app) }.getOrDefault(emptyList())
            ui.post {
                if (isFinishing || isDestroyed) return@post
                if (sh == null) {
                    val hit = apps.firstOrNull { it.pkg == pkg }
                    if (hit != null) confirmUrgent(hit) else askUrgent(null)
                    return@post
                }
                sh.body.removeView(wait)
                val box = ui2.cardBox(4); sh.body.addView(box)
                val px = dp(28)
                fun add(from: Int) {
                    if (isFinishing || isDestroyed || !box.isAttachedToWindow && from > 0) return
                    for (a in apps.subList(from, minOf(from + 24, apps.size))) {
                        box.addView(ui2.listRow(if (a.refused) getString(R.string.urg_refused, a.label) else a.label, R.drawable.li_zap) { sh.dismiss(); confirmUrgent(a) }.apply {
                            val row = this
                            fun set(b: android.graphics.Bitmap) { val d = android.graphics.drawable.BitmapDrawable(resources, b).apply { setBounds(0, 0, px, px) }; val c = row.compoundDrawablesRelative; row.setCompoundDrawablesRelative(d, c[1], c[2], c[3]) }
                            IconCache.peek(a.pkg, "", px, "round")?.let(::set) ?: IconCache.async(app, a.pkg, "", px, "round") { b -> if (b != null) set(b) }
                        })
                    }
                    if (from + 24 < apps.size) box.post { add(from + 24) }
                }
                add(0)
            }
        }.start()
    }

    private fun confirmUrgent(a: Urgent.App) {
        val left = Urgent.left(this)
        if (left <= 0) { Modal(this, ui2).show(R.drawable.li_zap, Modal.Tone.WARN, getString(R.string.urg_menu), getString(R.string.urg_used, UrgentLogic.PER_DAY)); return }
        Modal(this, ui2).show(R.drawable.li_zap, Modal.Tone.WARN, getString(R.string.urg_confirm_title, a.label),
            getString(R.string.urg_confirm, UrgentLogic.WINDOW_MS / 60_000, left - 1), ok = getString(R.string.urg_open), cancel = getString(R.string.cancel)) {
            val why = Urgent.open(this, a.pkg, a.label)
            if (why != null) Toasts.show(this, getString(when (why) { "off" -> R.string.urg_off; "used" -> R.string.urg_used_short; else -> R.string.urg_cant }), true)
            true
        }
    }

    private fun askSupport() {
        val m = Modal(this, ui2)
        val input = m.field(getString(R.string.sup_hint), 300)
        m.show(R.drawable.li_message_circle, Modal.Tone.INFO, getString(R.string.main_support), getString(R.string.sup_body), input,
            ok = getString(R.string.sup_next), cancel = getString(R.string.cancel)) { confirmSupport(input.text.toString()); true }
    }

    /** Against a child pressing it for fun (owner 2026-11-11): type a random 6-letter string shown here, then it sends. */
    private fun confirmSupport(note: String) {
        val abc = "ABCDEFGHJKLMNPQRSTUVWXYZ"
        val want = (1..6).map { abc[java.security.SecureRandom().nextInt(abc.length)] }.joinToString("")
        val m = Modal(this, ui2)
        val input = m.field(want, 6).apply { inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS; gravity = android.view.Gravity.CENTER; letterSpacing = 0.2f }
        m.show(R.drawable.li_message_circle, Modal.Tone.INFO, getString(R.string.sup_confirm_title), getString(R.string.sup_confirm, want), input,
            ok = getString(R.string.sup_send), cancel = getString(R.string.cancel)) {
            if (input.text.toString().trim().uppercase() != want) { m.setError(getString(R.string.sup_confirm_wrong)); return@show false }
            val before = Support.made(this)
            if (Support.send(this, "other", note, null, "phone") != "ok") { m.setError(getString(R.string.sup_busy)); return@show false }
            Toasts.show(this, getString(R.string.sup_sending))
            val t0 = System.currentTimeMillis()
            val wait = object : Runnable { override fun run() {
                if (isFinishing) return
                val made = Support.made(this@MainActivity)
                when {
                    made > before -> Modal(this@MainActivity, ui2).show(R.drawable.li_circle_check, Modal.Tone.INFO, getString(R.string.sup_done_title),
                        getString(R.string.sup_done, Support.code(this@MainActivity)))
                    !Support.sending() && Support.lastErr().isNotEmpty() -> Modal(this@MainActivity, ui2).show(R.drawable.li_triangle_alert, Modal.Tone.WARN,
                        getString(R.string.sup_fail_title), getString(if (Support.lastErr() == "limit") R.string.sup_fail_limit else R.string.sup_fail_net))
                    System.currentTimeMillis() - t0 < 40_000 -> ui.postDelayed(this, 1_000)
                }
            } }
            ui.postDelayed(wait, 1_000); true
        }
    }

    /** "Bố mẹ quản lý trên máy này": the parent PIN (an Authenticator code only while no PIN is set) opens the full page here (AdminActivity). */
    private fun askAdmin() {
        val s = Store.of(this)
        val pinSet = s.rules.pinHash.isNotBlank(); val totpOn = s.totpSecret.isNotBlank()
        if (!PairPin.adminAvailable(pinSet, totpOn, s.everPaired)) return
        // before setup (never paired, no PIN, no Authenticator): no parent to ask, open the page to preview / configure
        if (PairPin.adminOpen(pinSet, totpOn, s.everPaired)) {
            if (Guard.running == null) { Guard.start(this); Toasts.show(this, getString(R.string.admin_not_ready)); return }
            AdminActivity.start(this); return
        }
        // a PIN lock says "PIN", a lock of the Authenticator code (no PIN set) says "code"
        fun lockText(left: Long) = if (pinSet) PinAsk.lockText(this, left) else getString(R.string.code_locked, ((left + 59_999) / 60_000).toInt())
        s.adminLockLeft().takeIf { it > 0 }?.let { Modal(this, ui2).show(R.drawable.li_triangle_alert, Modal.Tone.WARN, getString(R.string.locked_title), lockText(it)); return }
        val m = Modal(this, ui2)
        val input = m.field(getString(when { pinSet && totpOn -> R.string.admin_field_both; pinSet -> R.string.admin_field; else -> R.string.unl_hint }), 8, pin = true)
        val shotOn = s.rules.pinShot && Shot.can(this)
        val body = getString(when { pinSet && totpOn -> R.string.admin_body_both; pinSet -> R.string.admin_body_pin; else -> R.string.admin_body_totp }) +
            (if (shotOn) "\n\n" + getString(R.string.admin_shot_note) else "")   // told before, never a hidden camera
        m.show(R.drawable.li_users, Modal.Tone.INFO, getString(R.string.admin_title), body, KidNow.withForgot(this, ui2, input), ok = getString(R.string.admin_ok), cancel = getString(R.string.cancel)) {
            if (Guard.running == null) { m.setError(getString(R.string.admin_not_ready)); Guard.start(this); return@show false }
            val tc = android.os.SystemClock.elapsedRealtime()
            val res = s.checkAdmin(input.text.toString())
            android.util.Log.i("KG.perf", "admin check ${android.os.SystemClock.elapsedRealtime() - tc}ms")
            val shot = res != 1 && s.takeShotDue() && shotOn
            if (shot) Shot.take(this) { id -> s.attachShot(id); Guard.running?.kick() }
            when (res) {
                1 -> {
                    // basic mode: the parent is here, ask once for the camera (Device Owner grants it in Policy.apply)
                    if (s.rules.pinShot && checkSelfPermission(android.Manifest.permission.CAMERA) != android.content.pm.PackageManager.PERMISSION_GRANTED && !s.camAsked) {
                        s.camAsked = true
                        if (runCatching { requestPermissions(arrayOf(android.Manifest.permission.CAMERA), CAM_REQ_ADMIN) }.isSuccess) return@show true   // page opens on the answer
                    }
                    Guard.running?.lostGraceUntil = System.currentTimeMillis() + 10 * 60_000L   // lost mode: no relock while the parent is here
                    AdminActivity.start(this); true
                }
                -1 -> { input.setText(""); m.setError(lockText(s.adminLockLeft())); false }
                else -> {
                    input.setText("")
                    val left = s.localPinTriesLeft()
                    m.setError(when {
                        shot -> getString(R.string.admin_shot_taken)
                        pinSet && left in 1..4 -> resources.getQuantityString(R.plurals.pin_wrong_left, left, left)
                        else -> getString(R.string.admin_wrong)
                    })
                    false
                }
            }
        }
        input.requestFocus()
        // WebView start-up while the PIN is being typed, after the modal has drawn
        ui.postDelayed({ AdminActivity.warm() }, 300)
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        if (code == CAM_REQ_ADMIN) AdminActivity.start(this)   // asked right after a correct admin PIN
        // parent's Fix: Android shows no dialog once the child chose "don't ask again" (denied at once): fall back to App info
        // a plain Deny keeps rationale = true: leave it; only "don't ask again" (no dialog shown at all) needs Settings
        if (code == REQ_ASK_PERM && perms.indices.any { res.getOrNull(it) != android.content.pm.PackageManager.PERMISSION_GRANTED && !shouldShowRequestPermissionRationale(perms[it]) }) {
            val st = Store.of(this)
            if (st.everPaired) st.selfOpenUntil = System.currentTimeMillis() + CmdGate.SELF_OPEN_MS
            runCatching { startActivity(Intents.appDetails(this)) }
        }
    }

    /** Hold-to-confirm state: the label each button shows when idle (refresh() may change it while a hold runs). */
    private val holdBase = HashMap<Button, CharSequence>()
    private var holding: Button? = null
    private fun holdLabel(b: Button, t: CharSequence) { holdBase[b] = t; if (holding != b) b.text = t }

    /** The progress fill drawn over a hold button (its foreground), left to right. */
    private class HoldFill(color: Int, private val r: Float) : android.graphics.drawable.Drawable() {
        var f = 0f; set(v) { field = v; invalidateSelf() }
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        override fun draw(c: android.graphics.Canvas) {
            if (f <= 0f) return
            val b = bounds
            c.save(); c.clipRect(b.left.toFloat(), b.top.toFloat(), b.left + b.width() * f, b.bottom.toFloat())
            c.drawRoundRect(android.graphics.RectF(b), r, r, paint); c.restore()
        }
        override fun setAlpha(a: Int) {}
        override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
        @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
    }

    /**
     * Fires [action] after the button is held for [ms]; releasing early cancels (no pocket / child accidents). While held:
     * a fill grows over the button and the label counts down ("Giữ tiếp… 3 giây"); an early release animates back and
     * says "Giữ đủ 5 giây"; a haptic tick at the end. TalkBack: activating the button (or its labelled action) runs the
     * same countdown without a hold, activating again cancels.
     */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun holdToRun(b: Button, ms: Long, action: () -> Unit) {
        val secs = (ms / 1000).toInt()
        val fill = HoldFill(android.graphics.Color.argb(if (ui2.dark) 90 else 60, android.graphics.Color.red(ui2.primary), android.graphics.Color.green(ui2.primary), android.graphics.Color.blue(ui2.primary)), ui2.dpf(16))
        b.foreground = fill
        holdBase[b] = b.text
        var anim: android.animation.ValueAnimator? = null
        var fired = false
        var lastSec = -1
        val restore = Runnable { if (holding != b) b.text = holdBase[b] }
        fun holdBegin() {
            fired = false; holding = b; lastSec = -1; anim?.cancel(); ui.removeCallbacks(restore)
            val from = fill.f
            anim = android.animation.ValueAnimator.ofFloat(from, 1f).apply {
                duration = ((1f - from) * ms).toLong().coerceAtLeast(1); interpolator = android.view.animation.LinearInterpolator()
                addUpdateListener {
                    val v = it.animatedValue as Float; fill.f = v
                    val left = Hold.secondsLeft((v * ms).toLong(), ms).coerceAtLeast(1)
                    if (left != lastSec) { lastSec = left; b.text = resources.getQuantityString(R.plurals.hold_left, left, left); if (left == secs || left <= 3) b.announceForAccessibility(b.text) }
                }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    private var cancelled = false
                    override fun onAnimationCancel(a: android.animation.Animator) { cancelled = true }
                    override fun onAnimationEnd(a: android.animation.Animator) {
                        if (cancelled || holding != b) return
                        fired = true; holding = null; fill.f = 0f; b.text = holdBase[b]
                        b.performHapticFeedback(if (android.os.Build.VERSION.SDK_INT >= 30) android.view.HapticFeedbackConstants.CONFIRM else android.view.HapticFeedbackConstants.LONG_PRESS)
                        action()
                    }
                })
                start()
            }
        }
        fun holdRelease() {
            if (fired || holding != b) return
            holding = null; anim?.cancel()
            // back to empty, and say why nothing happened (else the parent thinks the button is broken)
            anim = android.animation.ValueAnimator.ofFloat(fill.f, 0f).apply {
                duration = 250; addUpdateListener { fill.f = it.animatedValue as Float }; start()
            }
            b.text = resources.getQuantityString(R.plurals.hold_need, secs, secs)
            b.announceForAccessibility(b.text)
            ui.postDelayed(restore, 1800)
        }
        b.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> holdBegin()
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> holdRelease()
            }
            false
        }
        // TalkBack (no hold possible with a double tap): a click starts / cancels the countdown
        val am = getSystemService(android.view.accessibility.AccessibilityManager::class.java)
        b.setOnClickListener { if (am?.isTouchExplorationEnabled == true) { if (holding == b) holdRelease() else holdBegin() } }
        b.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(
                    android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK, resources.getQuantityString(R.plurals.hold_a11y, secs, secs)))
            }
            override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
                if (action == android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) { if (holding == b) holdRelease() else holdBegin(); return true }
                return super.performAccessibilityAction(host, action, args)
            }
        }
    }

    private lateinit var qr: ImageView
    private lateinit var sosBtn: Button
    private lateinit var quickBox: LinearLayout
    private lateinit var tiles: Map<String, Button>
    private val TILE_ICONS = mapOf("arrived" to R.drawable.li_map_pin, "pickup" to R.drawable.li_car, "lock" to R.drawable.li_lock,
        "more" to R.drawable.li_timer, "usage" to R.drawable.li_chart_column, "nlog" to R.drawable.li_bell,
        "files" to R.drawable.li_send, "chat" to R.drawable.li_mail, "log" to R.drawable.li_scroll_text, "clean" to R.drawable.li_eraser)
    private fun tilePrefs() = applicationContext.getSharedPreferences("quick", MODE_PRIVATE)
    private fun cleanOk() = Store.of(this).rules.kidClean
    private fun picked() = KidTilesLogic.parse(tilePrefs().getString("tiles", null), cleanOk())
    private var cleaning = false

    /** "Dọn dẹp" tile (rule kidClean): the run itself is [KidClean] (shared with the launcher widget). */
    private fun runClean() {
        val b = tiles["clean"] ?: return
        if (!cleanOk() || cleaning) return
        cleaning = true; b.isEnabled = false; b.text = getString(R.string.kc_busy)
        KidClean.run(this) { r ->
            cleaning = false; b.isEnabled = true; b.text = getString(R.string.kc_tile)
            if (!isFinishing && r.status != "busy" && r.status != "off") Toasts.show(this, KidClean.text(this, r), true)
        }
    }

    /** Rows of 4: SOS, the picked tiles, Edit (KidTilesLogic.rows). */
    private fun layoutTiles() {
        quickBox.removeAllViews()
        tiles.values.forEach { (it.parent as? android.view.ViewGroup)?.removeView(it) }
        KidTilesLogic.rows(picked()).forEachIndexed { i, ids ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; weightSum = KidTilesLogic.PER_ROW.toFloat(); isBaselineAligned = false }
            ids.forEach { id -> tiles[id]?.let { row.addView(it, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(2); marginEnd = dp(2) }) } }
            quickBox.addView(row, LinearLayout.LayoutParams(-1, -2).apply { if (i > 0) topMargin = dp(14) })
        }
    }

    /** "Ô trên màn chính": shown tiles (tap = remove), then the rest (tap = add), no cap. */
    private fun editTiles() {
        val sh = Sheet(this, ui2, getString(R.string.tiles_title))
        fun fill() {
            sh.body.removeAllViews()
            val cur = picked()
            fun row(id: String, on: Boolean): View {
                val b = tiles[id] ?: return View(this)
                return ui2.listRow(b.text, TILE_ICONS[id] ?: R.drawable.li_settings, chevron = false) {
                    val next = if (on) KidTilesLogic.remove(cur, id) else KidTilesLogic.add(cur, id, cleanOk())
                    if (next == cur) return@listRow
                    tilePrefs().edit().putString("tiles", KidTilesLogic.join(next)).apply()
                    layoutTiles(); fill()
                }.apply {
                    setCompoundDrawablesRelative(compoundDrawablesRelative[0], null,
                        Ic.get(this@MainActivity, if (on) R.drawable.li_circle_minus else R.drawable.li_plus, if (on) ui2.danger else ui2.accent, dp(22)), null)
                    contentDescription = getString(if (on) R.string.tiles_remove_x else R.string.tiles_add_x, b.text)
                }
            }
            sh.body.addView(ui2.section(getString(R.string.tiles_on)))
            sh.body.addView(ui2.cardBox(4).apply { cur.forEach { addView(row(it, true)) } })
            if (cur.isEmpty()) sh.body.addView(ui2.label(getString(R.string.tiles_none), 14f).apply { setPadding(dp(12), dp(4), dp(12), 0) })
            val add = KidTilesLogic.addable(cur, cleanOk())
            if (add.isNotEmpty()) {
                sh.body.addView(ui2.section(getString(R.string.tiles_add)))
                sh.body.addView(ui2.cardBox(4).apply { add.forEach { addView(row(it, false)) } })
            }
        }
        fill(); sh.show()
    }
    private lateinit var ciArrived: Button
    private lateinit var ciPickup: Button
    private lateinit var updBtn: View
    private lateinit var moreBtn: View
    private lateinit var unlockBtn: Button
    private lateinit var adminBtn: Button
    private lateinit var supportBtn: Button
    @Volatile private var cachedLan: String? = null
    @Volatile private var cachedWifi: String? = null
    @Volatile private var cachedTs: String = ""
    @Volatile private var netBusy = false
    @Volatile private var netAt = 0L

    private fun refreshNetAsync() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (netBusy || now - netAt < 3000L) return
        netBusy = true
        netAt = now
        Thread({
            try {
                val prevLan = cachedLan; val prevWifi = cachedWifi; val prevTs = cachedTs
                cachedLan = runCatching { Guard.lanUrl() }.getOrNull()
                cachedWifi = runCatching {
                    java.net.NetworkInterface.getNetworkInterfaces().toList()
                        .filter { it.isUp && it.name.startsWith("wlan") }
                        .flatMap { it.inetAddresses.toList() }
                        .firstOrNull { it is java.net.Inet4Address }?.hostAddress
                }.getOrNull()
                cachedTs = runCatching { Ts.findIp() }.getOrDefault("")
                if (cachedLan != prevLan || cachedWifi != prevWifi || cachedTs != prevTs) {
                    ui.post { if (!isFinishing && !isDestroyed) refresh() }
                }
            } finally { netBusy = false }
        }, "main-net").apply { isDaemon = true; start() }
    }

    private var qrFor: String? = null

    // ---- home layout: status card ("hero"), the "Thêm" sheet, the status details modal ----
    private lateinit var pairCard: LinearLayout
    private lateinit var health: TextView
    private lateinit var healthBox: View
    private lateinit var statusBox: LinearLayout
    private lateinit var hero: LinearLayout
    private lateinit var heroInfo: LinearLayout
    private lateinit var heroIcon: ImageView
    private lateinit var heroLabel: TextView
    private lateinit var heroBig: TextView
    private lateinit var heroSub: TextView
    private lateinit var heroBar: LinearLayout
    private lateinit var heroFill: View
    private lateinit var heroMeta: LinearLayout
    private lateinit var heroUsed: TextView
    private lateinit var heroLimit: TextView
    private lateinit var heroUnlock: Button
    private lateinit var kidNotes: LinearLayout
    private lateinit var sheet: Sheet
    private lateinit var kidG: LinearLayout
    private lateinit var parentG: LinearLayout
    private lateinit var devG: LinearLayout
    private lateinit var moreRow: Button
    private var warnN = 0     // WARN rows in the status details (refresh), shown as "Cần kiểm tra N mục"

    private fun buildHero(u: Ui) {
        hero = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(20), dp(20), dp(20)) }
        hero.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(20) }
        // the text part reads as one TalkBack item (contentDescription set in heroRefresh)
        heroInfo = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; isFocusable = true }
        heroIcon = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        heroInfo.addView(heroIcon, LinearLayout.LayoutParams(dp(48), dp(48)).apply { bottomMargin = dp(12) })
        heroLabel = u.label("", 12f, u.sub, true).apply { letterSpacing = 0.1f }
        heroInfo.addView(heroLabel)
        heroBig = u.label("", 36f, u.accent).apply {
            typeface = if (android.os.Build.VERSION.SDK_INT >= 28) Typeface.create(Typeface.DEFAULT, 800, false) else Typeface.DEFAULT_BOLD
            letterSpacing = -0.01f
        }
        heroInfo.addView(heroBig, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })
        heroSub = u.label("", 15f, u.sub).apply { setLineSpacing(0f, 1.1f) }
        heroInfo.addView(heroSub, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        heroBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; weightSum = 1f }
        heroFill = View(this)
        heroBar.addView(heroFill, LinearLayout.LayoutParams(0, -1, 0f))
        heroInfo.addView(heroBar, LinearLayout.LayoutParams(-1, dp(6)).apply { topMargin = dp(14) })
        heroMeta = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        heroUsed = u.label("", 13f, u.sub); heroLimit = u.label("", 13f, u.sub)
        heroMeta.addView(heroUsed, LinearLayout.LayoutParams(0, -2, 1f)); heroMeta.addView(heroLimit, LinearLayout.LayoutParams(-2, -2))
        heroInfo.addView(heroMeta, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        hero.addView(heroInfo)
        heroUnlock = u.button(getString(R.string.main_unlock), R.drawable.li_key, false) { askUnlock() }
        kidNotes = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(8), 0, 0) }
    }

    private fun buildSheet(u: Ui) {
        sheet = Sheet(this, u, getString(R.string.home_more))
        fun group(t: Int) = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(u.section(getString(t)).apply { if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true })
        }.also { sheet.body.addView(it) }
        kidG = group(R.string.home_sec_kid); parentG = group(R.string.home_sec_parent); devG = group(R.string.home_sec_device)
        sheet.body.addView(u.label(getString(R.string.home_version, BuildConfig.VERSION_NAME), 12f, u.sub).apply { gravity = Gravity.CENTER; setPadding(0, dp(16), 0, dp(4)) })
    }

    /** "Bảo vệ và quyền": the live status rows (kept up to date by refresh) + every feature + battery, in one sheet. */
    private fun showStatus() {
        (statusBox.parent as? android.view.ViewGroup)?.removeView(statusBox)
        FeaturesSheet.show(this, ui2, { askPin() }, statusBox) { openBatterySettings() }
            .onDismiss { (statusBox.parent as? android.view.ViewGroup)?.removeView(statusBox); FeaturesSheet.closed() }
    }

    /** Kid Home's palette, as HomeActivity computes it (preset accent unless the kid picked one; light / dark like [Ui.isDark]). */
    private fun launcherPal(): Palette {
        val st = runCatching { HomeFile.load(this)?.style }.getOrNull() ?: HStyle()
        val dark = Ui.isDark(this)
        val preset = HomeStyle.preset(st.preset)
        return HomeStyle.palette(st.accent.ifEmpty { if (dark) preset.accentDark else preset.accentLight }, dark)
    }

    private fun dot(color: Int) = android.graphics.drawable.GradientDrawable().apply {
        shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(color); setBounds(0, 0, dp(8), dp(8))
    }

    /** Status card, health line, pairing card swap and sheet group headers; end of refresh(). */
    private fun heroRefresh(s: Store) {
        val u = ui2
        val pairing = s.visiblePairCode() != null || s.pairCode() != null   // code shown, or first pairing waiting for "hiện mã"
        pairCard.visibility = if (pairing) View.VISIBLE else View.GONE
        hero.visibility = if (pairing) View.GONE else View.VISIBLE
        val ht = if (warnN == 0) getString(R.string.home_ok) else resources.getQuantityString(R.plurals.home_warn, warnN, warnN)
        health.text = ht
        health.setCompoundDrawablesRelative(dot(u.tone(if (warnN == 0) Ic.OK else Ic.WARN)), null, null, null)
        healthBox.contentDescription = getString(R.string.home_status_desc, ht)
        kidNotes.visibility = if (kidNotes.childCount > 0) View.VISIBLE else View.GONE
        if (pairing) moreRow.visibility = if (s.everPaired) View.VISIBLE else View.GONE
        else {
            val r = s.rules; val now = System.currentTimeMillis(); val today = Guard.day(now)
            val cal = java.util.Calendar.getInstance()
            val minute = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE)
            val (apps, prot) = Policy.cached(this)
            val use = runCatching { Usage.today(this, now).ms }.getOrDefault(emptyMap())
            val left = dailyLeftMs(r, use, today, apps.keys, prot)
            val block = QuickLogic.phoneBlock(decide(r, use, minute, now, today, apps.keys, prot, unlockUntil = s.unlockUntil))
            val warnC = u.tone(Ic.WARN)
            fun dur(ms: Long) = HomeLogic.hm(ms).let { (h, m) -> if (h == 0) getString(R.string.home_m, m) else if (m == 0) getString(R.string.home_h, h) else getString(R.string.home_hm, h, m) }
            fun hhmm(t: Long) = java.text.SimpleDateFormat("HH:mm", java.util.Locale.ROOT).format(java.util.Date(t))
            heroBar.visibility = View.GONE; heroMeta.visibility = View.GONE
            heroIcon.visibility = if (block != null) View.VISIBLE else View.GONE
            heroLabel.visibility = if (block != null) View.GONE else View.VISIBLE
            var sub: String?
            if (block != null) {
                // locked: warm amber card (16% on dark + a stroke, else it looks muddy), reason + when it opens again
                hero.background = u.shape(u.mix(u.card, warnC, if (u.dark) 0.16f else 0.10f), 24, u.mix(u.card, warnC, 0.35f), 1)
                val icon = when (block) { "bedtime" -> R.drawable.li_moon; "schedule" -> R.drawable.li_calendar; "paused" -> R.drawable.li_circle_pause; else -> R.drawable.li_timer }
                heroIcon.background = u.shape(u.mix(u.card, warnC, if (u.dark) 0.28f else 0.20f), 16)
                heroIcon.setImageDrawable(Ic.get(this, icon, warnC, dp(26)))
                heroBig.text = BasicLogic.reasonText(block, s.tr).replaceFirstChar { it.titlecase() }
                heroBig.textSize = 26f; heroBig.setTextColor(u.text)
                val at = HomeLogic.reopenMinute(r, block, minute, Rules.isoDow(today))
                sub = when {
                    block == "paused" -> r.pausedUntil.takeIf { it - now in 1 until 86_400_000L }?.let { getString(R.string.home_reopen_at, hhmm(it)) }
                    at == HomeLogic.TOMORROW -> getString(R.string.home_reopen_tomorrow)
                    at != null -> getString(R.string.home_reopen_at, HomeLogic.clock(at))
                    else -> null
                }
                heroSub.textSize = 17f; heroSub.setTextColor(u.text)
            } else {
                hero.background = u.shape(if (u.dark) u.mix(u.bg, Color.parseColor("#1e3a8a"), 0.55f) else u.tint, 24)
                heroSub.textSize = 15f; heroSub.setTextColor(u.sub)
                if (left < 0) {
                    heroLabel.text = getString(R.string.home_today).uppercase()
                    heroBig.text = getString(R.string.tl_none); heroBig.textSize = 30f; heroBig.setTextColor(u.text)
                    sub = if (r.bedtimeOn) getString(R.string.home_bed, r.bedStart, r.bedEnd) else null
                } else {
                    heroLabel.text = getString(R.string.home_left).uppercase()
                    val c = if (left < 10 * 60_000L) warnC else u.accent
                    heroBig.text = dur(left); heroBig.textSize = 36f; heroBig.setTextColor(c)
                    val limitMs = (baseLimitMin(r, today) + if (r.bonusDay == today) r.bonusMin else 0) * 60_000L
                    val used = use.filterKeys { it in apps.keys && it !in prot && it !in r.allow }.values.sum()
                    heroBar.background = u.shape(if (u.dark) u.mix(u.bg, u.stroke, 0.9f) else Color.WHITE, 3)
                    heroFill.background = u.shape(c, 3)
                    (heroFill.layoutParams as LinearLayout.LayoutParams).weight = if (limitMs > 0) (used.toFloat() / limitMs).coerceIn(0.02f, 1f) else 0f
                    heroFill.requestLayout()
                    heroUsed.text = getString(R.string.home_used, dur(used)); heroLimit.text = getString(R.string.home_limit, dur(limitMs))
                    heroBar.visibility = View.VISIBLE; heroMeta.visibility = View.VISIBLE
                    sub = null
                }
            }
            s.unlockUntil.takeIf { it > now }?.let { sub = getString(R.string.home_unlocked, hhmm(it)) }
            heroSub.text = sub ?: ""; heroSub.visibility = if (sub == null) View.GONE else View.VISIBLE
            moreBtn.visibility = if (HomeLogic.canAsk(s.everPaired, left, block)) View.VISIBLE else View.GONE
            heroUnlock.visibility = if (block != null && s.totpSecret.isNotBlank()) View.VISIBLE else View.GONE
            moreRow.visibility = if (s.everPaired && moreBtn.visibility != View.VISIBLE) View.VISIBLE else View.GONE
            urgentRow.visibility = if (s.everPaired && Urgent.on(this) && AccPause.able(this)) View.VISIBLE else View.GONE
            heroInfo.contentDescription = listOfNotNull(heroLabel.text.takeIf { block == null }, heroBig.text, sub,
                heroUsed.text.takeIf { heroMeta.visibility == View.VISIBLE }, heroLimit.text.takeIf { heroMeta.visibility == View.VISIBLE }).joinToString(". ")
        }
        // a sheet group title only while one of its rows is shown
        for (g in listOf(kidG, parentG, devG)) g.getChildAt(0).visibility =
            if ((1 until g.childCount).any { g.getChildAt(it).visibility == View.VISIBLE }) View.VISIBLE else View.GONE
    }

    /** Black-on-white QR (white even in dark mode, so phone cameras read it), with the standard quiet zone.
     *  Null when it can't be drawn (bad link / encoder error): the code still shows, the screen must not crash. */
    private fun qrBitmap(text: String, px: Int): Bitmap? = runCatching {
        val m = com.google.zxing.qrcode.QRCodeWriter().encode(text, com.google.zxing.BarcodeFormat.QR_CODE, px, px,
            mapOf(com.google.zxing.EncodeHintType.MARGIN to 2))
        val pixels = IntArray(m.width * m.height) { if (m.get(it % m.width, it / m.width)) Color.BLACK else Color.WHITE }
        Bitmap.createBitmap(pixels, m.width, m.height, Bitmap.Config.ARGB_8888)
    }.onFailure { android.util.Log.w("KidGuard", "pairing QR", it) }.getOrNull()

    override fun onResume() {
        super.onResume()
        // debug builds: `am start -n dev.kidguard/.MainActivity --ez crashTest true` replays a screen crash (CrashGuard test)
        if (BuildConfig.DEBUG && intent?.getBooleanExtra("crashTest", false) == true) { intent.removeExtra("crashTest"); throw IllegalStateException("crashTest") }
        if (launcherPal().toString() != palKey) { recreate(); return }   // light / dark or accent changed in the launcher's Tuỳ chỉnh
        launched = false   // back from a screen we opened (see onStop)
        resumeUpdate()
        if (::quickBox.isInitialized) layoutTiles()   // the parents may have switched "Dọn dẹp" on / off
        holding = null; holdBase.forEach { (b, t) -> b.text = t }   // a hint left over from before the pause
        if (::updRow.isInitialized && !updPolling) updRow.text = getString(R.string.main_check_update, BuildConfig.VERSION_NAME)
        val t0 = android.os.SystemClock.elapsedRealtime()
        refresh()
        FeaturesSheet.refresh()   // "Bảo vệ và quyền" stays open while a fix screen is used: show the new state
        (android.os.SystemClock.elapsedRealtime() - t0).let { if (it > 16) android.util.Log.i("KG.perf", "main refresh ${it}ms") }
        // the time-left tile / widget: "ask for more time" (only once a parent is paired, like the button)
        val urgentPkg = intent?.getStringExtra(EXTRA_URGENT)?.also { intent.removeExtra(EXTRA_URGENT); ui.post { askUrgent(it) } }   // "won't open" notification
        val wantAdmin = if (intent?.getBooleanExtra(EXTRA_ADMIN, false) == true) { intent.removeExtra(EXTRA_ADMIN); ui.post { askAdmin() }; true } else false   // lost card: "Parent: turn off"
        // FixPerms (parent's Fix): one tap from notification or next foreground resume
        val askId = intent?.getStringExtra(EXTRA_ASK_PERM)?.also { intent.removeExtra(EXTRA_ASK_PERM) }
            ?: FixPerms.pendingFix?.also { FixPerms.pendingFix = null }
        if (askId != null) ui.post { handleAskPerm(askId) }
        else if (urgentPkg == null && !wantAdmin) steps.onResumeCheck()
        if (intent?.getBooleanExtra(Quick.EXTRA_MORE, false) == true) {
            intent.removeExtra(Quick.EXTRA_MORE)
            if (Store.of(this).everPaired) {
                val ap = intent.getStringExtra(BlockCard.EXTRA_ASK_PKG); val al = intent.getStringExtra(BlockCard.EXTRA_ASK_LABEL)
                val aw = intent.getStringExtra(ShareWebActivity.EXTRA_ASK_WEB)
                intent.removeExtra(BlockCard.EXTRA_ASK_PKG); intent.removeExtra(BlockCard.EXTRA_ASK_LABEL); intent.removeExtra(ShareWebActivity.EXTRA_ASK_WEB)
                ui.post { if (aw != null) acts.askWeb(aw) else if (ap != null) acts.askApp(ap, al ?: ap) else askMore() }   // block card / shared link
            }
        }
    }

    override fun onNewIntent(intent: Intent?) { super.onNewIntent(intent); setIntent(intent) }

    /** Runs a queued [EXTRA_ASK_PERM] / [FixPerms.pendingFix] action from MainActivity's foreground task. */
    private fun handleAskPerm(id: String) {
        if (isFinishing || isDestroyed) return
        val st = Store.of(this)
        when (id) {
            FixPerms.ADB_ASK, "cast" -> FixPerms.openAdb(this)   // cast: guided setup pairing auto-grants the fast-cast bundle
            "admin" -> SelfGate.run(this, ui2) { Intents.startFirst(this, *Intents.forCap(this, id).toTypedArray()) }
            "restricted" -> SelfGate.run(this, ui2) { runCatching { startActivity(Acc.appInfo(this)) } }
            "location_bg" -> if (android.os.Build.VERSION.SDK_INT >= 30) {
                SelfGate.run(this, ui2) {
                    if (st.everPaired) st.selfOpenUntil = System.currentTimeMillis() + CmdGate.SELF_OPEN_MS
                    runCatching { startActivity(Intents.appDetails(this)) }
                }
            } else if (android.os.Build.VERSION.SDK_INT >= 29) {
                launched = true
                runCatching { requestPermissions(arrayOf(android.Manifest.permission.ACCESS_BACKGROUND_LOCATION), REQ_ASK_PERM) }
            }
            else -> FixPerms.runtime(this, id)?.let { launched = true; runCatching { requestPermissions(it, REQ_ASK_PERM) } }
                ?: SelfGate.run(this, ui2) { Intents.startFirst(this, *Intents.forCap(this, id).toTypedArray()) }
        }
    }

    /** Double tap to wake & co. are phone settings no app can switch on: say so, then open the closest page we find. */
    private fun askGestures() {
        Modal(this, ui2).show(R.drawable.li_smartphone, Modal.Tone.INFO, getString(R.string.main_gestures), getString(R.string.main_gestures_body),
            ok = getString(R.string.main_gestures_open), cancel = getString(R.string.cancel)) { openGestures(); true }
    }

    private fun openGestures() {
        val pm = packageManager
        val acts = runCatching {
            @Suppress("DEPRECATION") pm.getPackageInfo(QuickLogic.SETTINGS_PKG, android.content.pm.PackageManager.GET_ACTIVITIES).activities
                ?.filter { it.exported }?.map { it.name }
        }.getOrNull().orEmpty()
        for (t in QuickLogic.gestureTargets(android.os.Build.MANUFACTURER, acts)) {
            val i = (if (t.action != null) Intent(t.action) else Intent().setClassName(t.pkg ?: continue, t.cls ?: continue)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val ai = pm.resolveActivity(i, 0)?.activityInfo ?: continue
            if (!ai.exported && ai.packageName != packageName) continue
            if (runCatching { startActivity(i); true }.getOrDefault(false)) return
        }
    }
    override fun onPause() { super.onPause(); ui.removeCallbacksAndMessages(null); updPolling = false; Update.showConfirm = null }   // the poll callback is gone: let the row be tapped again
    override fun onDestroy() { sheet.dismiss(); FeaturesSheet.close(); super.onDestroy() }

    /**
     * ColorOS force-stops an app whose Recents card is swiped away, so leave no card: on leaving (home, Recents, screen
     * off) remove the task. Not while a screen we opened is on top (settings pages, self-setup, the parent's admin page:
     * the child comes back here with Back), and not for a config change / language recreate.
     */
    private var launched = false
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) { launched = true; super.startActivityForResult(intent, requestCode, options) }
    override fun onStop() {
        super.onStop()
        val paired = runCatching { Store.of(this).everPaired }.getOrDefault(false)
        // Never kill the task mid-setup: opening Settings / permission dialogs triggers onStop before pairing completes
        if (!paired) return
        if (!isChangingConfigurations && !launched && !isFinishing) {
            val app = applicationContext
            Thread({ runCatching { LauncherSafe.syncAppIcon(app) } }, "icon-sync").apply { isDaemon = true; start() }
            finishAndRemoveTask()
        }
    }

    private lateinit var colRoot: LinearLayout
    private lateinit var headView: View
    private lateinit var releasedCard: LinearLayout
    private var releasedShown = false

    /** True = released: only the header and the "KidGuard đã gỡ quyền quản lý" card show. A new setup brings the normal screen back. */
    private fun showReleased(s: Store): Boolean {
        if (!s.released) { if (releasedShown) { releasedShown = false; recreate() }; return false }
        releasedShown = true
        for (i in 0 until colRoot.childCount) colRoot.getChildAt(i).let { it.visibility = if (it === headView || it === releasedCard) View.VISIBLE else View.GONE }
        health.text = ""; ui.removeCallbacks(refreshLoop)
        return true
    }

    private fun refresh() {
        val s = Store.of(this)
        if (showReleased(s)) return
        val owner = Policy.isOwner(this)
        val usage = Usage.granted(this)
        // SOS / more time only reach someone once a parent has paired
        moreBtn.visibility = if (s.everPaired) View.VISIBLE else View.GONE
        // SOS / check-ins always show (the kid learns they exist); before pairing they're dimmed and a tap says why
        (if (s.everPaired) 1f else 0.45f).let { a -> listOf(sosBtn, ciArrived, ciPickup).forEach { it.alpha = a } }
        unlockBtn.visibility = if (s.totpSecret.isNotBlank()) View.VISIBLE else View.GONE
        adminBtn.visibility = if (PairPin.adminAvailable(s.rules.pinHash.isNotBlank(), s.totpSecret.isNotBlank(), s.everPaired)) View.VISIBLE else View.GONE
        unlockBtn.text = s.unlockUntil.takeIf { it > System.currentTimeMillis() }?.let { getString(R.string.main_unlocked_until, java.text.SimpleDateFormat("HH:mm", java.util.Locale.ROOT).format(java.util.Date(it))) }
            ?: getString(R.string.main_unlock)
        updBtn.visibility = if (!owner && Update.apk(this).exists() && UpdateLogic.newer(Update.stateJson(this).optString("latest"), Update.current())) View.VISIBLE else View.GONE
        selfBtn.visibility = if (owner || android.os.Build.VERSION.SDK_INT < 30) View.GONE else View.VISIBLE
        val stepsLeft = steps.update()
        if (!Flavor.HOME) {
            val iconHidden = s.iconManuallyHidden || (s.everPaired && !stepsLeft && s.rules.hideApp)
            val vis = if (s.released || iconHidden) View.GONE else View.VISIBLE
            hideIconBtn.visibility = vis
            hideMainBtn.visibility = vis
        }
        homeCard.visibility = if (!Flavor.HOME || LauncherSafe.homeIsOurs(this)) View.GONE else View.VISIBLE
        refreshNetAsync()
        val lan = cachedLan
        val u = ui2
        status.removeAllViews(); kidNotes.removeAllViews(); warnN = 0
        // line: tech status (the details modal, WARNs counted for the health line); kidLine: what the child must see, in the status card
        fun line(icon: Int, tone: String, t: String) { if (tone == Ic.WARN) warnN++; status.addView(u.row(icon, tone, t)) }
        fun kidLine(icon: Int, tone: String, t: String) = kidNotes.addView((u.row(icon, tone, t) as LinearLayout).apply {
            setPadding(0, dp(5), 0, dp(5))   // compact inside the status card
            getChildAt(0).layoutParams = LinearLayout.LayoutParams(dp(32), dp(32)); (getChildAt(1) as TextView).textSize = 14f
        })
        val ok = R.drawable.li_circle_check; val warn = R.drawable.li_triangle_alert
        if (owner) line(ok, Ic.OK, getString(R.string.st_owner)) else if (Basic.mode(this) == "basic") line(ok, Ic.OK, getString(R.string.st_basic))
            else line(warn, Ic.WARN, getString(R.string.st_unfinished))
        if (!usage) line(warn, Ic.WARN, getString(R.string.st_no_usage))
        if (Guard.running != null) line(ok, Ic.OK, getString(R.string.st_running)) else line(R.drawable.li_loader, Ic.INFO, getString(R.string.st_starting))
        if (AccPause.active(this@MainActivity)) line(R.drawable.li_accessibility, Ic.INFO, getString(R.string.st_acc_paused))
        else if (Acc.isOn(this@MainActivity)) line(R.drawable.li_accessibility, Ic.OK, getString(R.string.st_acc_on)) else line(R.drawable.li_accessibility, Ic.WARN, getString(R.string.st_acc_off))
        val locOn = Basic.locationOn(this)
        line(R.drawable.li_map_pin, if (locOn) Ic.OK else Ic.WARN, getString(if (locOn) R.string.st_loc_on else R.string.st_loc_off))
        val pending = s.requests().length()
        if (pending > 0) kidLine(R.drawable.li_message_circle, Ic.INFO, resources.getQuantityString(R.plurals.st_pending, pending, pending))
        Calls.roleIntent(this)?.let { it2 ->   // call blocking is on but the role is not ours yet (no own adb): one tap
            kidLine(R.drawable.li_phone, Ic.WARN, getString(R.string.st_calls_role))
            kidNotes.getChildAt(kidNotes.childCount - 1).setOnClickListener { runCatching { startActivityForResult(it2, 71) } }
        }
        if (Listen.active) kidLine(R.drawable.li_mic, Ic.WARN, getString(R.string.notif_listen_title))
        if (s.sos().length() > 0) kidLine(R.drawable.li_siren, Ic.WARN, getString(R.string.st_sos))
        comfortRefresh(s) { icon, tone, text -> kidLine(icon, tone, text) }
        // was in the owner checklist card: can KidGuard turn Accessibility back on by itself
        if (owner) line(R.drawable.li_accessibility, Ic.INFO, getString(if (checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") == android.content.pm.PackageManager.PERMISSION_GRANTED) R.string.prov_secure_yes else R.string.prov_secure_no))
        // paired before PINs were mandatory: only a parent's page can set it (never this phone: the child holds it)
        if (PairPin.legacyNoPin(s.everPaired, s.rules.pinHash.isNotBlank())) line(warn, Ic.WARN, getString(R.string.st_no_pin))
        s.lastListen?.let { (t, ms) ->
            val fmt = if (Guard.day(t) == Guard.day(System.currentTimeMillis())) "HH:mm" else "dd/MM HH:mm"
            val at = java.text.SimpleDateFormat(fmt, java.util.Locale.US).format(java.util.Date(t))
            val min = (ms + 30_000) / 60_000
            line(R.drawable.li_mic, Ic.INFO, getString(R.string.st_last_listen, at, if (min < 1) getString(R.string.under_1_min) else resources.getQuantityString(R.plurals.min_n, min.toInt(), min.toInt())))
        }
        val c = s.visiblePairCode()
        val hidden = c == null && s.pairCode() != null     // first pairing, code not revealed yet
        // the pairing card is hidden once paired: its "managed at <url>" line lives in the status details
        // once paired: one line per way the parent reaches this phone (Wi-Fi page, Tailscale, relay, Telegram)
        if (c == null && !hidden) remoteLines(s) { icon, tone, t -> line(icon, tone, t) }
        revealBtn.visibility = if (hidden) View.VISIBLE else View.GONE
        recoverBtn.visibility = if (s.everPaired && c == null && s.rules.pinHash.isBlank()) View.VISIBLE else View.GONE
        holdLabel(recoverBtn, s.recoverAt.takeIf { it > 0 }?.let { getString(R.string.main_recover_at, java.text.SimpleDateFormat("HH:mm dd/MM", java.util.Locale.ROOT).format(java.util.Date(it))) }
            ?: getString(R.string.main_recover))
        if (c != null) {
            code.visibility = View.VISIBLE; codeLabel.visibility = View.VISIBLE; code.text = c
            val left = s.pairOpenUntil() - System.currentTimeMillis()
            codeLabel.text = if (left > 0) getString(R.string.main_code_left, if (left < 60_000) getString(R.string.main_code_under1) else getString(R.string.main_code_min, ((left + 59_999) / 60_000).toInt())) else getString(R.string.main_code_label)
            hint.gravity = Gravity.CENTER
            // a paired phone takes "Pair from anywhere" too while it is on the default relay (RelayPair); else LAN / invite only
            val far = RelayPairLogic.offers(s.everPaired, Flavor.HOME, s.relayUrl, s.relayId, s.relayToken, Relay.DEFAULT_URL)
            val link = RelayPairLogic.qrLink(c, lan, far)
            if (far && c != nudgedFor) { nudgedFor = c; Guard.running?.pairNudge() }   // offer this code on the relay now (pair from anywhere)
            if (link != qrFor) {
                qrFor = link
                if (link == null) { qr.setImageBitmap(null); qr.visibility = View.GONE }
                else {
                    val sz = dp(208)
                    val wantLink = link
                    Thread({
                        val bmp = qrBitmap(wantLink, sz)
                        ui.post {
                            if (qrFor == wantLink && !isFinishing && !isDestroyed) {
                                qr.setImageBitmap(bmp)
                                qr.visibility = if (bmp != null) View.VISIBLE else View.GONE
                            }
                        }
                    }, "qr-gen").apply { isDaemon = true; start() }
                }
            } else {
                qr.visibility = if (link != null && qr.drawable != null) View.VISIBLE else View.GONE
            }
            hint.text = when {
                far -> getString(R.string.main_hint_any)   // one QR: same Wi-Fi or not
                link != null -> getString(R.string.main_hint_qr_paired, lan)
                else -> getString(R.string.main_hint_nowifi_paired)
            }
            hint.setCompoundDrawablesRelative(null, null, null, null)
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            pairBtn.visibility = View.GONE
            pairStop.visibility = if (s.everPaired) View.VISIBLE else View.GONE
        } else {
            code.visibility = View.GONE; codeLabel.visibility = View.GONE; qr.visibility = View.GONE; qrFor = null
            hint.gravity = Gravity.START
            hint.text = if (hidden) getString(R.string.main_hint_hidden)
                else getString(R.string.main_hint_managed, lan ?: getString(R.string.main_no_wifi)); Ic.lead(hint, R.drawable.li_users, ui2.sub)
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            pairBtn.visibility = if (hidden) View.GONE else View.VISIBLE
            pairStop.visibility = View.GONE
        }
        heroRefresh(s)
        ui.removeCallbacks(refreshLoop); ui.postDelayed(refreshLoop, 3000)   // one loop, however often refresh() is called
    }
    private val refreshLoop = Runnable { refresh() }
    private var nudgedFor = ""

    /** The parent's ways in, each with its live state. Nothing set up at all -> the old "managed at <url>" line. */
    private fun remoteLines(s: Store, line: (Int, String, String) -> Unit) {
        var n = 0
        val wifi = cachedWifi
        if (wifi != null) { n++; line(R.drawable.li_wifi, Ic.INFO, getString(R.string.st_rc_wifi, "http://$wifi:${Guard.PORT}")) }
        val ts = cachedTs
        if (ts.isNotEmpty()) { n++; line(R.drawable.li_link, Ic.OK, getString(R.string.st_rc_ts, "http://$ts:${Guard.PORT}")) }
        else if (s.tsWanted || s.rules.tsKeep) { n++; line(R.drawable.li_link, Ic.WARN, getString(R.string.st_rc_ts_down)) }
        if ((ts.isNotEmpty() || s.tsWanted || s.rules.tsKeep) && Ts.dozeHit(this)) line(R.drawable.li_moon, Ic.WARN, getString(R.string.st_rc_ts_doze))
        if (s.relayUrl.isNotBlank()) {
            n++
            val up = System.currentTimeMillis() - (Guard.running?.relayOkAt ?: 0L) < 180_000
            // the server itself failed (5xx / Cloudflare error page): say so, not "waiting" (INCIDENT 2026-11-17)
            val err = Guard.running?.relayErr.orEmpty()
            if (!up && err.startsWith("HTTP 5")) line(R.drawable.li_cloud, Ic.WARN, getString(R.string.st_rc_relay_down, err))
            else if (up) line(R.drawable.li_cloud, Ic.OK, getString(R.string.st_rc_relay))
            else {
                // since when + why (company Wi-Fi blocking, no Internet, unpaired): the parent sees "offline" with no hint
                val okAt = (Guard.running?.relayOkAt ?: 0L).takeIf { it > 0 } ?: s.relayOkAt   // kept across restarts
                val why = when (RelayWhy.kind(err)) {
                    "dns" -> getString(R.string.st_rc_why_dns); "net" -> getString(R.string.st_rc_why_net)
                    "tls" -> getString(R.string.st_rc_why_tls); "auth" -> getString(R.string.st_rc_why_auth)
                    else -> err.take(80)
                }
                val hm = { t: Long -> java.text.SimpleDateFormat(if (System.currentTimeMillis() - t > 20 * 3600_000L) "HH:mm dd/MM" else "HH:mm", java.util.Locale.ROOT).format(java.util.Date(t)) }
                val head = if (okAt > 0) getString(R.string.st_rc_relay_lost, hm(okAt)) else getString(R.string.st_rc_relay_wait)
                val (n, since) = Guard.running?.relayFails ?: (0 to 0L)
                val tries = if (n > 0 && since > 0) " " + resources.getQuantityString(R.plurals.st_rc_tries, n, n, hm(since)) else ""
                line(R.drawable.li_cloud, Ic.WARN, head + tries + if (why.isBlank()) "" else " $why")
            }
        }
        if (s.tg.token.isNotBlank()) {
            n++; val k = s.tg.chats().length()
            line(R.drawable.li_send, if (k > 0) Ic.OK else Ic.INFO, if (k > 0) resources.getQuantityString(R.plurals.st_rc_tg, k, k) else getString(R.string.st_rc_tg_none))
        }
        if (n == 0) line(R.drawable.li_users, Ic.INFO, getString(R.string.main_hint_managed, Guard.lanUrl() ?: getString(R.string.main_no_wifi)))
    }

    /** Opening pairing on the child needs the parent's PIN, once one is set; else a child could pair their own browser. */
    private fun askPin() = askPin(null)

    /**
     * Full setup on a paired basic phone: its Wireless debugging / app pages mention KidGuard next to "forget" / "remove",
     * so the anti-tamper scan closed them mid-setup (owner 2026-11-17, Nam). The parent PIN opens the same 5-min window
     * as the page's "Open KidGuard settings" (selfOpen), then the setup starts. No PIN set / not paired: straight in.
     */
    private fun openSelfSetup() {
        val go = { startActivity(Intent(this, SelfSetupActivity::class.java)) }
        SelfGate.run(this, ui2, go)
    }

    /** [then] null = open pairing (the original use). */
    private fun askPin(then: (() -> Unit)?) {
        val s = Store.of(this)
        val rules = s.rules
        if (rules.pinHash.isBlank()) {
            // already paired and no PIN: opening pairing would let the child pair their own browser
            if (s.everPaired) { Modal(this, ui2).show(R.drawable.li_shield, Modal.Tone.WARN, getString(R.string.pin_need_title), getString(R.string.pin_need_body)); return }
            s.openPairing(); refresh(); return
        }
        PinAsk.local(this, ui2, R.string.pin_title, R.string.pin_body) { if (then != null) then() else { s.openPairing(); refresh() } }
    }

    /** Read-only view of what the parent set, so the child knows the rules (and what is watched). */
    private fun showMyRules() {
        val r = Store.of(this).rules
        val now = System.currentTimeMillis()
        val today = Guard.day(now)
        val (apps, prot) = Policy.cached(this)
        fun name(p: String) = apps[p] ?: p
        val days = resources.getStringArray(R.array.day_short)
        val L = mutableListOf<String>()
        if (r.monitor) L += getString(R.string.r_monitor)
        val base = baseLimitMin(r, today)
        if (base <= 0) L += getString(R.string.r_no_limit)
        else {
            val left = dailyLeftMs(r, Usage.today(this, now).ms, today, apps.keys, prot)
            val limit = base + if (r.bonusDay == today) r.bonusMin else 0
            L += getString(R.string.r_today, ((left + 59_999) / 60_000).toInt(), limit)
        }
        L += if (r.bedtimeOn) getString(R.string.r_bed, r.bedStart, r.bedEnd) else getString(R.string.r_bed_none)
        val sch = r.schedules.filter { it.on }
        if (sch.isEmpty()) L += getString(R.string.r_sched_none)
        else sch.forEach { val ds = it.days.sorted().joinToString(", ") { d -> days[d - 1] }
            L += if (it.name.isBlank()) getString(R.string.r_sched, it.start, it.end, ds) else getString(R.string.r_sched_named, it.name, it.start, it.end, ds) }
        L += if (r.allow.isEmpty()) getString(R.string.r_allow_sys)
            else getString(R.string.r_allow, r.allow.joinToString { name(it) })
        L += getString(R.string.r_blocked, r.blocked.size)
        L += if (r.trackMin > 0) getString(R.string.r_track, r.trackMin) else getString(R.string.r_track_off)
        L += getString(if (!Acc.isOn(this)) R.string.r_view_off else if (r.showWatching) R.string.r_view_told else R.string.r_view)
        L += getString(R.string.r_listen)
        r.groups.forEach { g ->
            val h = g.hours.joinToString { w -> w.start + "–" + w.end + if (w.days.size < 7) " (" + w.days.sorted().joinToString(",") { d -> days[d - 1] } + ")" else "" }
            L += getString(R.string.r_group, g.name, listOfNotNull(g.min.takeIf { it > 0 }?.let { getString(R.string.r_group_min, it) }, h.takeIf { it.isNotEmpty() }?.let { getString(R.string.r_group_hours, it) }).ifEmpty { listOf(getString(R.string.no_limit)) }.joinToString(", ")) +
                " · " + g.pkgs.take(6).joinToString { Policy.labelOf(this, it) } + if (g.pkgs.size > 6) " …" else ""
        }
        if (r.zones.isNotEmpty()) L += getString(R.string.r_zones, r.zones.joinToString { it.name })
        if (r.chores.isNotEmpty()) L += getString(R.string.r_chores, r.chores.joinToString { getString(R.string.chore_item, it.name, it.min) })
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        L.forEach { box.addView(ui2.label("• $it", 15f, ui2.text).apply { setPadding(0, dp(4), 0, dp(4)) }) }
        Modal(this, ui2).show(R.drawable.li_shield, Modal.Tone.INFO, getString(R.string.main_my_rules), getString(R.string.r_sub), ScrollView(this).apply { addView(box) }, ok = getString(R.string.close))
    }

    /** The last 20 log lines, newest first, one heading per day, an icon per kind (`k`, same map as the web's LOG_IC). */
    private fun showLog() {
        val a = Store.of(this).logs()
        val u = ui2
        val bad = u.danger
        val hm = java.text.SimpleDateFormat("HH:mm", java.util.Locale.US)
        val dayFmt = java.text.SimpleDateFormat("d/M", java.util.Locale.US)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (a.length() == 0) box.addView(u.label(getString(R.string.log_empty), 15f, u.sub))
        val today = Usage.midnightAgo(0); val yest = Usage.midnightAgo(1)
        var lastDay = -1L
        for (i in a.length() - 1 downTo maxOf(0, a.length() - 20)) {
            val o = a.optJSONObject(i) ?: continue
            val t = o.optLong("t")
            val day = if (t >= today) today else if (t >= yest) yest else java.util.Calendar.getInstance().apply { timeInMillis = t; set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0) }.timeInMillis
            if (day != lastDay) {
                lastDay = day
                box.addView(u.label(when (day) { today -> getString(R.string.home_today); yest -> getString(R.string.log_yesterday); else -> dayFmt.format(java.util.Date(t)) },
                    13f, u.sub, true).apply { setPadding(0, dp(if (box.childCount == 0) 0 else 12), 0, dp(4)) })
            }
            val (icon, isBad) = LOG_IC[o.optString("k")] ?: (R.drawable.li_circle to false)
            val c = if (isBad) bad else u.accent
            box.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(5), 0, dp(5))
                addView(android.widget.ImageView(context).apply {
                    background = u.shape(Color.argb(if (u.dark) 55 else 30, Color.red(c), Color.green(c), Color.blue(c)), 10)
                    scaleType = android.widget.ImageView.ScaleType.CENTER; setImageDrawable(Ic.get(context, icon, c, dp(16)))
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(dp(30), dp(30)))
                val big = resources.configuration.fontScale > 1.15f   // large system font: time goes under the text, not beside it
                val msg = u.label(noEmoji(o.optString("m")), 14f, u.text).apply { minWidth = 0 }
                val time = u.label(hm.format(java.util.Date(t)), 12f, u.sub)
                if (big) addView(LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; addView(msg); addView(time) }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(10) })
                else { addView(msg, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(10); marginEnd = dp(8) }); addView(time) }
            })
        }
        Modal(this, u).show(R.drawable.li_scroll_text, Modal.Tone.INFO, getString(R.string.log_title), getString(R.string.log_sub), ScrollView(this).apply { addView(box) }, ok = getString(R.string.close))
    }

    private val LOG_IC: Map<String, Pair<Int, Boolean>> = mapOf(
        "pin_wrong" to (R.drawable.li_key_round to true), "unlock" to (R.drawable.li_lock_open to false), "paired" to (R.drawable.li_link to false),
        "tz" to (R.drawable.li_globe to false), "loc_fixed" to (R.drawable.li_map_pin to false), "usage_off" to (R.drawable.li_triangle_alert to true),
        "new_app" to (R.drawable.li_package to false), "suspended" to (R.drawable.li_pause to false), "unsuspended" to (R.drawable.li_play to false),
        "recover_open" to (R.drawable.li_refresh_cw to false), "recover_req" to (R.drawable.li_refresh_cw to false), "zone" to (R.drawable.li_map_pin to false),
        "cmd" to (R.drawable.li_send to false), "cleared" to (R.drawable.li_eraser to false), "totp_off" to (R.drawable.li_shield to true),
        "totp_on" to (R.drawable.li_shield to false), "release_fail" to (R.drawable.li_octagon_x to true), "released" to (R.drawable.li_unlink to true),
        "sos" to (R.drawable.li_siren to true), "acc_settings" to (R.drawable.li_triangle_alert to true), "acc_rebind" to (R.drawable.li_refresh_cw to false),
        "acc_reenabled" to (R.drawable.li_refresh_cw to false), "acc_paused" to (R.drawable.li_accessibility to false), "acc_resumed" to (R.drawable.li_refresh_cw to false), "view_start" to (R.drawable.li_eye to false), "control" to (R.drawable.li_pointer to false),
        "proj_denied" to (R.drawable.li_eye_off to true), "listen_start" to (R.drawable.li_ear to false), "listen_done" to (R.drawable.li_ear to false),
        "listen_err" to (R.drawable.li_ear to true), "ring_stopped" to (R.drawable.li_bell to false), "dns_fallback" to (R.drawable.li_wifi_off to true),
        "admin_open" to (R.drawable.li_settings to false), "checkin" to (R.drawable.li_hand to false), "rules" to (R.drawable.li_list to false),
        "dev_off" to (R.drawable.li_settings to false), "dev_on" to (R.drawable.li_settings to false)) + listOf("setting_vol", "setting_bright", "setting_auto_on", "setting_auto_off", "setting_timeout", "setting_dnd_on", "setting_dnd_off").associateWith { R.drawable.li_sliders_horizontal to false }

    private fun noEmoji(s: String) = s.replace(Regex("[\\p{So}\\p{Cs}\\uFE0F\\u200D]"), "").trimStart()

    /**
     * v0.9.7 status + check-in labels. Lines: grayscale on (wind-down), the parent's note while something is locked.
     * Buttons: idle "Con tới nơi rồi", after a send "Con tới nơi rồi · đã gửi 14:05" (today only).
     */
    private fun comfortRefresh(s: Store, line: (Int, String, String) -> Unit) {
        val now = System.currentTimeMillis()
        fun label(ck: String, base: Int): String {
            val t = s.lastCheckin(ck)
            return if (t > 0 && Guard.day(t) == Guard.day(now)) getString(R.string.main_ci_sent, getString(base), java.text.SimpleDateFormat("HH:mm", java.util.Locale.ROOT).format(java.util.Date(t)))
                else getString(base)
        }
        ciArrived.text = label("arrived", R.string.main_ci_arrived); ciPickup.text = label("pickup", R.string.main_ci_pickup)
        if (GrayFx.applied) line(R.drawable.li_timer, Ic.INFO, getString(R.string.st_gray))
        val note = Notes.clean(s.rules.blockNote, Notes.NOTE_MAX)
        val locked = Guard.running?.currentState()?.optJSONArray("apps")?.let { a -> (0 until a.length()).any { a.optJSONObject(it)?.optBoolean("suspended") == true || a.optJSONObject(it)?.isNull("blocked") == false } } == true
        if (note.isNotEmpty() && locked) line(R.drawable.li_message_circle, Ic.INFO, getString(R.string.policy_note, note))
    }

    private val acts by lazy { KidActions(this, ui2) { refresh() } }
    /** True once a parent has paired; else explains that [what] needs a parent's phone to reach and how to pair. */
    private fun paired(what: Int): Boolean {
        if (Store.of(this).everPaired) return true
        Modal(this, ui2).show(R.drawable.li_link, Modal.Tone.INFO, getString(R.string.main_need_pair_title, getString(what)), getString(R.string.main_need_pair_body))
        return false
    }

    private fun askCheckin(ck: String) = acts.askCheckin(ck)
    private fun askSos() = acts.askSos()
    private fun askMore() = acts.askMore()

    /** A parent reads 6 digits from Google Authenticator (works with no network on either phone). */
    private fun askUnlock() {
        val s = Store.of(this)
        fun lockText(left: Long) = PinAsk.lockText(this, left, R.plurals.unl_locked)
        s.unlockLockLeft().takeIf { it > 0 }?.let { Modal(this, ui2).show(R.drawable.li_triangle_alert, Modal.Tone.WARN, getString(R.string.locked_title), lockText(it)); return }
        val m = Modal(this, ui2)
        val input = m.field(getString(R.string.unl_hint), 6, pin = true).apply { inputType = android.text.InputType.TYPE_CLASS_NUMBER; hint = getString(R.string.unl_hint) }
        m.show(R.drawable.li_shield, Modal.Tone.INFO, getString(R.string.unl_title), getString(R.string.unl_body, s.rules.unlockMin), input, ok = getString(R.string.unl_ok), cancel = getString(R.string.cancel)) {
            val min = s.tryUnlock(input.text.toString())
            if (min > 0) { Guard.poke(this); refresh(); ui.post { Modal(this, ui2).show(R.drawable.li_shield, Modal.Tone.OK, getString(R.string.unl_done), resources.getQuantityString(R.plurals.unl_done_body, min, min)) }; true }
            else { input.setText(""); m.setError(s.unlockLockLeft().takeIf { it > 0 }?.let { lockText(it) } ?: getString(R.string.unl_wrong)); false }
        }
        input.requestFocus()
    }

    /** Phone makers hide "autostart / no battery limits" in their own screens; try the known ones, else the app's page. */
    private fun openBatterySettings() = SetupSteps.openBattery(this)

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}

/** A message from the parent, over everything. */
class MessageActivity : Activity() {
    private val h = Handler(Looper.getMainLooper())
    private var textView: TextView? = null
    private var timeView: TextView? = null
    private var scroll: android.widget.ScrollView? = null
    private var mediaBox: android.widget.FrameLayout? = null
    private var mediaImg: android.widget.ImageView? = null
    private var playMark: View? = null
    private var fileId = ""
    private var gen = 0   // bumps per shown media: a slow decode of an older one is dropped
    private val wakeOff = Runnable { screenOnFlag(false) }

    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(Lang.wrap(base))   // in-app language (Android 8-12)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Kid Home look: soft page, one rounded card (icon chip, "Bố mẹ nhắn · time", the text), a solid pill button
        val ui = Ui(this)
        val root = android.widget.FrameLayout(this).apply { setBackgroundColor(ui.bg); fitsSystemWindows = true }
        val card = ui.cardBox(24).apply { gravity = Gravity.CENTER_HORIZONTAL; background = ui.shape(ui.card, 28, ui.stroke, 1); elevation = ui.dpf(6)
            layoutParams = android.widget.FrameLayout.LayoutParams(-1, -2, Gravity.CENTER).apply { val m = ui.dp(20); setMargins(m, m, m, m) } }
        card.addView(android.widget.ImageView(this).apply {
            setImageResource(R.drawable.li_mail); imageTintList = android.content.res.ColorStateList.valueOf(ui.accent)
            background = ui.shape(ui.tint, 22); val p = ui.dp(16); setPadding(p, p, p, p)
            layoutParams = LinearLayout.LayoutParams(ui.dp(64), ui.dp(64)) })
        card.addView(ui.label(getString(R.string.msg_title), 15f, ui.accent, bold = true).apply { gravity = Gravity.CENTER; setPadding(0, ui.dp(12), 0, 0) })
        timeView = ui.label("", 13f).apply { gravity = Gravity.CENTER }
        card.addView(timeView)
        textView = TextView(this).apply { textSize = 26f; setTextColor(ui.text); gravity = Gravity.CENTER; setLineSpacing(0f, 1.15f)
            setTypeface(typeface, android.graphics.Typeface.BOLD); setTextIsSelectable(false); setPadding(0, ui.dp(16), 0, ui.dp(20)) }
        // a photo / video / GIF from the parent (file id in the intent): the media replaces the text
        mediaImg = android.widget.ImageView(this).apply { adjustViewBounds = true; scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            maxHeight = (resources.displayMetrics.heightPixels * 0.6).toInt(); setOnClickListener { openFile() } }
        playMark = android.widget.ImageView(this).apply { setImageResource(R.drawable.li_play); imageTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
            background = ui.shape(Color.argb(150, 0, 0, 0), 32); val p = ui.dp(16); setPadding(p, p, p, p); visibility = View.GONE
            layoutParams = android.widget.FrameLayout.LayoutParams(ui.dp(64), ui.dp(64), Gravity.CENTER) }
        mediaBox = android.widget.FrameLayout(this).apply { visibility = View.GONE; setPadding(0, ui.dp(12), 0, ui.dp(16))
            addView(mediaImg, android.widget.FrameLayout.LayoutParams(-1, -2, Gravity.CENTER)); addView(playMark)
            layoutParams = LinearLayout.LayoutParams(-1, -2) }
        card.addView(mediaBox)
        scroll = android.widget.ScrollView(this).apply { isVerticalFadingEdgeEnabled = true; addView(textView)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { weight = 1f } }
        card.addView(scroll)
        card.addView(ui.button(getString(R.string.msg_read), R.drawable.li_thumbs_up, true) {
            runCatching { getSystemService(NotificationManager::class.java).cancel(NID) }; finish() }.apply {
            background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(Color.argb(60, 255, 255, 255)), ui.shape(ui.primary, 27), null) })
        if (!intent.getBooleanExtra("lost", false)) card.addView(ui.button(getString(R.string.chat_reply), R.drawable.li_mail, false) {
            runCatching { getSystemService(NotificationManager::class.java).cancel(NID) }
            runCatching { startActivity(Intent(this, ChatActivity::class.java)) }; finish() }.apply { (layoutParams as? LinearLayout.LayoutParams ?: LinearLayout.LayoutParams(-1, -2)).let { it.topMargin = ui.dp(10); layoutParams = it } })
        if (intent.getBooleanExtra("lost", false)) card.addView(ui.button(getString(R.string.lost_parent_off), R.drawable.li_users, false) {
            runCatching { startActivity(Intent(this, MainActivity::class.java).putExtra(EXTRA_ADMIN, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)) }; finish() })
        root.addView(card)
        setContentView(root)
        window.statusBarColor = ui.bg; window.navigationBarColor = ui.bg
        @Suppress("DEPRECATION") if (!ui.dark) window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or (if (android.os.Build.VERSION.SDK_INT >= 26) View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else 0)
        setText(intent)
        card.alpha = 0f; card.scaleX = 0.94f; card.scaleY = 0.94f; card.translationY = ui.dpf(12)
        Motion.enter(card, Motion.SLOW, Motion.STD)
        wakeScreen()
    }

    /** singleTop: a second message while this one is open replaces the text (it used to keep showing the first). */
    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        setIntent(i)
        setText(i)
        wakeScreen()
    }

    private fun setText(i: Intent) {
        textView?.text = i.getStringExtra("text") ?: ""
        timeView?.text = android.text.format.DateFormat.getTimeFormat(this).format(java.util.Date())
        fileId = i.getStringExtra("file") ?: ""
        val media = fileId.isNotEmpty() && Files.get(this, fileId) != null
        mediaBox?.visibility = if (media) View.VISIBLE else View.GONE
        scroll?.visibility = if (media) View.GONE else View.VISIBLE
        playMark?.visibility = View.GONE; mediaImg?.setImageDrawable(null)
        if (media) showMedia(fileId)
    }

    /** Decode off the UI thread (downsampled to the screen width); a GIF animates from API 28, a video shows its thumbnail + play mark. */
    private fun showMedia(id: String) {
        val my = ++gen
        val e = Files.get(this, id) ?: return
        val w = resources.displayMetrics.widthPixels
        Thread {
            val d: android.graphics.drawable.Drawable? = runCatching { MessageMedia.load(this, e, w) }.getOrNull()
            runOnUiThread {
                if (my != gen || isFinishing) return@runOnUiThread
                mediaImg?.setImageDrawable(d)
                playMark?.visibility = if (ChatLogic.kind(e.mime, e.name) == "video") View.VISIBLE else View.GONE
                (d as? android.graphics.drawable.AnimatedImageDrawable)?.start()
            }
        }.start()
    }

    /** Tap the media: the normal viewer (marks the file opened). */
    private fun openFile() {
        val vi = Files.viewIntent(this, fileId) ?: return
        runCatching { startActivity(vi) }
    }

    /**
     * Turn the screen on for a new message only. A permanent turnScreenOn (the old manifest attribute) re-lit the screen
     * every time the activity came back over the lock screen, so the parent's `lock` while a message was open did nothing.
     */
    private fun wakeScreen() { h.removeCallbacks(wakeOff); screenOnFlag(true); h.postDelayed(wakeOff, 3_000) }

    private fun screenOnFlag(on: Boolean) {
        if (android.os.Build.VERSION.SDK_INT >= 27) setTurnScreenOn(on)
        else @Suppress("DEPRECATION") if (on) window.addFlags(WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
    }

    /** On screen now: keep the message in the shade (Home without "Got it"), but drop the full-screen intent. */
    // delayed: on a second message show() posts its full-screen notice right after startActivity, often after this resume
    override fun onResume() { super.onResume(); h.removeCallbacks(quiet); h.postDelayed(quiet, 1_500) }
    private val quiet = Runnable { if (!isFinishing) notice(this, textView?.text?.toString() ?: "", fullScreen = false, file = fileId) }

    override fun onDestroy() { h.removeCallbacksAndMessages(null); super.onDestroy() }

    companion object {
        private const val NID = 3
        /** A parent's photo / video / GIF from the chat: the same page with the media ([file] = Files id); [text] is the shade line. */
        fun showMedia(ctx: Context, file: String, text: String) = show(ctx, text, file = file)

        fun show(ctx: Context, text: String, lost: Boolean = false, file: String = "") {
            val i = Intent(ctx, MessageActivity::class.java).putExtra("text", text).putExtra("lost", lost).putExtra("file", file)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            runCatching { ctx.startActivity(i) }
            // background activity starts can be blocked: a heads-up notification with a full-screen intent shows it anyway
            notice(ctx, text, fullScreen = true, file = file)
        }

        /**
         * [fullScreen] only until the message is on screen: SystemUI fires a pending full-screen intent again whenever the
         * keyguard comes up, so a parent's `lock` re-woke the phone at once while the message was open.
         */
        private fun notice(ctx: Context, text: String, fullScreen: Boolean, file: String = "") = runCatching {
            val i = Intent(ctx, MessageActivity::class.java).putExtra("text", text).putExtra("file", file)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel("msg", ctx.getString(R.string.ch_msg), NotificationManager.IMPORTANCE_HIGH))
            val pi = PendingIntent.getActivity(ctx, 3, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            nm.notify(NID, Notification.Builder(ctx, "msg").setSmallIcon(android.R.drawable.ic_lock_lock).setContentTitle(ctx.getString(R.string.msg_title))
                .setContentText(text).setStyle(Notification.BigTextStyle().bigText(text)).setCategory(Notification.CATEGORY_MESSAGE)
                .setOnlyAlertOnce(!fullScreen).setAutoCancel(true).setContentIntent(pi)
                .apply { if (fullScreen) setFullScreenIntent(pi, true) }.build())
        }
    }
}

const val EXTRA_ADMIN = "kg.admin"
const val EXTRA_URGENT = "kg.urgent"
const val EXTRA_ASK_PERM = "kg.askPerm"
const val REQ_ASK_PERM = 46
private const val CAM_REQ_ADMIN = 41   // camera ask after a right admin PIN (basic mode, wrong-PIN photo)
