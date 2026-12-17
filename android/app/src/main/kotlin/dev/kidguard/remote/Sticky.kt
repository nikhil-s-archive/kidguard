package dev.kidguard

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.VideoView
import java.io.File
import java.io.InputStream

/**
 * Sticky notes on screen (docs/protocol.md "Sticky notes"): one TYPE_ACCESSIBILITY_OVERLAY window per shown note, owned by [Acc].
 * Poco incident 2026-11-15 rules (docs/decisions/launcher.md): width / height are set as LayoutParams FIELDS (never
 * LayoutParams(w, h) = (type, flags)), FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCH_MODAL, the size is checked after layout and a window
 * bigger than 45 % of the screen is removed. Hidden while the keyguard is up, the screen is off or KidGuard's own block card shows.
 * Top bar = drag + title + one "..." menu (dock / hide / edit / delete), corner = resize, tap on a todo = tick. A docked note (`min`)
 * has no window: all docked notes live behind ONE shared round button ([Btn]: count badge, drag, snaps to the left / right edge, tap = list,
 * drop on the bottom trash = hide all). No button when no note is on. Everything runs on the main thread.
 */
class Sticky(private val svc: AccessibilityService) {
    private val main = Handler(Looper.getMainLooper())
    private val wm = svc.getSystemService(WindowManager::class.java)
    private val wins = LinkedHashMap<String, Win>()
    private var lastRaw = ""; private var lastHidden = false
    private val tick = Runnable { sync() }

    private fun dm() = svc.resources.displayMetrics
    private fun dp(v: Int) = (v * dm().density).toInt()

    /** Make the windows match the stored list. Safe to call often (a repeat with nothing changed returns early). */
    fun sync(force: Boolean = false) {
        main.removeCallbacks(tick)
        val store = Store.of(svc)
        val raw = store.stickyRaw()
        if (store.released) { hideAll(); return }
        val hidden = hiding()
        if (!force && raw == lastRaw && hidden == lastHidden && wins.values.none { it.mediaChanged() }) { reschedule(); return }
        lastRaw = raw; lastHidden = hidden
        val all = if (hidden) emptyList() else StickyNotes.load(svc).filter { it.on }
        val shown = all.filter { !it.min }
        if (hidden || all.isEmpty()) popClose()
        for (id in wins.keys.toList()) if (shown.none { it.id == id }) remove(id)
        for (n in shown) {
            val w = wins[n.id]
            if (w == null) add(n)
            else if (w.needsRebuild(n)) { remove(n.id); add(n) }
            else w.moveTo(n)
        }
        btnSync(all.count { it.min }, all.isNotEmpty())
        reschedule()
    }

    /** Rotation / display change: every window is laid out again from its fractions. */
    fun relayout() { hideAll(); sync(true) }

    /** The 1.5 s check exists only while a note is on the list: it brings notes back after unlock and hides them under the block card. */
    private fun reschedule() { if (lastRaw.length > 2) main.postDelayed(tick, 1500) }

    private fun hiding(): Boolean = runCatching {
        svc.getSystemService(KeyguardManager::class.java).isKeyguardLocked || !svc.getSystemService(PowerManager::class.java).isInteractive ||
            BlockCard.up || BlockNotice.up
    }.getOrDefault(true)

    fun hideAll() { main.removeCallbacks(tick); popClose(); btnSync(0, false); for (id in wins.keys.toList()) remove(id); lastRaw = "" }

    private fun remove(id: String) { wins.remove(id)?.close() }

    private fun add(n: StickyNotes.Note) {
        val w = Win(n)
        if (!w.show()) return
        wins[n.id] = w
        main.postDelayed({ if (wins[n.id] === w) w.check(true) }, 500)
        main.postDelayed({ if (wins[n.id] === w) w.check(false) }, 1800)
    }

    private fun save(id: String, f: (StickyNotes.Note) -> StickyNotes.Note) {
        StickyNotes.mutate(svc) { StickyNotes.patch(it, id, System.currentTimeMillis(), f) }
        Guard.poke(svc)
    }

    private inner class Win(var note: StickyNotes.Note) {
        val sw get() = dm().widthPixels; val sh get() = dm().heightPixels
        var root: FrameLayout? = null
        var lp = WindowManager.LayoutParams()
        private var web: WebView? = null
        private var video: VideoView? = null
        private var ready = mediaReady(note)
        private var bmp: Bitmap? = null
        private var saveAt: Runnable? = null

        fun mediaReady(n: StickyNotes.Note) = !(n.mKind == "img" || n.mKind == "video") || mediaUri(n) != null
        fun mediaChanged() = !ready && mediaReady(note)
        fun needsRebuild(n: StickyNotes.Note) = n.text != note.text || n.color != note.color || n.mKind != note.mKind ||
            n.mFid != note.mFid || n.mUrl != note.mUrl || mediaChanged()

        fun moveTo(n: StickyNotes.Note) {
            if (n.x == note.x && n.y == note.y && n.w == note.w && n.h == note.h) return
            note = n; place(); update()
        }

        private fun place() {
            lp.width = (note.w * sw).toInt()
            lp.height = (note.h * sh).toInt()
            lp.x = (note.x * sw).toInt().coerceIn(0, maxOf(0, sw - lp.width))
            lp.y = (note.y * sh).toInt().coerceIn(0, maxOf(0, sh - lp.height))
        }
        private fun update() { root?.let { runCatching { wm.updateViewLayout(it, lp) } } }

        fun show(): Boolean {
            note = StickyNotes.clamp(note)
            ready = mediaReady(note)
            lp = WindowManager.LayoutParams().apply {
                gravity = Gravity.TOP or Gravity.LEFT
                type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                format = PixelFormat.TRANSLUCENT
                title = "kgSticky"
                if (Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            place()
            val v = runCatching { card() }.getOrNull() ?: return false
            root = v
            return runCatching { wm.addView(v, lp) }.isSuccess.also { if (!it) root = null }
        }

        /** After layout: too big (or never laid out) = off, and the log says so. */
        fun check(early: Boolean) {
            val v = root ?: return
            val area = v.width.toLong() * v.height
            val big = area > 0.45 * sw * sh
            if (big || (!early && area == 0L)) {
                runCatching { Store.of(svc).log(R.string.log_note_bad) }
                android.util.Log.w("kgSticky", "window not sane ${v.width}x${v.height}: removed")
                wins.remove(note.id); close()
            }
        }

        fun close() {
            saveAt?.let { main.removeCallbacks(it) }
            runCatching { video?.stopPlayback() }; video = null
            runCatching { web?.apply { stopLoading(); loadUrl("about:blank"); destroy() } }; web = null
            val v = root; root = null
            if (v != null) runCatching { wm.removeViewImmediate(v) }
            bmp = null
        }

        // ---- look ----
        private val dark = Ui.isDark(svc)
        private fun bg() = when (note.color) {
            "pink" -> if (dark) "#831843" else "#fbcfe8"; "blue" -> if (dark) "#1e3a8a" else "#bfdbfe"
            "green" -> if (dark) "#14532d" else "#bbf7d0"; "purple" -> if (dark) "#581c87" else "#e9d5ff"
            else -> if (dark) "#713f12" else "#fef08a"
        }.let { Color.parseColor(it) }
        private fun fg() = Color.parseColor(if (dark) "#f8fafc" else "#1f2937")
        private fun bar() = Ui(svc).mix(bg(), if (dark) Color.WHITE else Color.BLACK, 0.12f)
        private fun rounded(c: Int, r: Int) = android.graphics.drawable.GradientDrawable().apply { setColor(c); cornerRadius = dp(r).toFloat() }
        private fun icon(res: Int, cd: String, click: () -> Unit) = ImageView(svc).apply {
            setImageDrawable(Ic.get(svc, res, fg(), dp(18))); scaleType = ImageView.ScaleType.CENTER; contentDescription = cd
            isClickable = true; setOnClickListener { click() }
        }

        private fun card(): FrameLayout {
            val box = LinearLayout(svc).apply { orientation = LinearLayout.VERTICAL }
            val bar = LinearLayout(svc).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; background = rounded(bar(), 0)
                setPadding(dp(10), 0, dp(2), 0)
                addView(TextView(svc).apply { text = if (note.by == "p") note.who else svc.getString(R.string.sn_mine); textSize = 12f; setTextColor(fg()); setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.END },
                    LinearLayout.LayoutParams(0, -1, 1f))
                addView(icon(R.drawable.li_ellipsis, svc.getString(R.string.sn_menu)) { noteMenu(note, lp.x, lp.y, lp.width) }, LinearLayout.LayoutParams(dp(40), -1))
            }
            dragTouch(bar) { }
            box.addView(bar, LinearLayout.LayoutParams(-1, dp(34)))
            if (note.mKind == "web") body(box) else {
                val col = LinearLayout(svc).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), dp(6), dp(10), dp(14)) }
                mediaView(col)
                lines(col)
                box.addView(ScrollView(svc).apply { addView(col, FrameLayout.LayoutParams(-1, -2)) }, LinearLayout.LayoutParams(-1, 0, 1f))
            }
            val handle = View(svc).apply {
                background = object : android.graphics.drawable.Drawable() {
                    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fg(); alpha = 120; style = Paint.Style.STROKE; strokeWidth = dp(2).toFloat(); strokeCap = Paint.Cap.ROUND }
                    override fun draw(c: android.graphics.Canvas) {
                        val r = bounds; val g = dp(4)
                        c.drawLine(r.right - g * 2f, r.bottom - g.toFloat(), r.right - g.toFloat(), r.bottom - g * 2f, p)
                        c.drawLine(r.right - g * 4f, r.bottom - g.toFloat(), r.right - g.toFloat(), r.bottom - g * 4f, p)
                    }
                    override fun setAlpha(a: Int) {}; override fun setColorFilter(f: android.graphics.ColorFilter?) {}
                    @Suppress("OVERRIDE_DEPRECATION") override fun getOpacity() = PixelFormat.TRANSLUCENT
                }
                resizeTouch(this)
            }
            return FrameLayout(svc).apply {
                background = rounded(bg(), 14); clipToOutline = true
                addView(box, FrameLayout.LayoutParams(-1, -1))
                addView(handle, FrameLayout.LayoutParams(dp(36), dp(36), Gravity.BOTTOM or Gravity.RIGHT))
            }
        }

        private fun tv(t: String, size: Float = 15f) = TextView(svc).apply { text = t; textSize = size; setTextColor(fg()); setLineSpacing(0f, 1.1f); setPadding(0, dp(3), 0, dp(3)) }

        private fun lines(col: LinearLayout) {
            if (note.text.isEmpty()) return
            note.text.split("\n").forEachIndexed { i, ln ->
                if (StickyNotes.isTodo(ln)) {
                    val t = tv("")
                    fun paint() {
                        val cur = note.text.split("\n").getOrNull(i) ?: ln
                        val done = StickyNotes.todoDone(cur)
                        t.text = (if (done) "☑ " else "☐ ") + StickyNotes.todoText(cur)
                        t.paintFlags = if (done) t.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG else t.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG.inv()
                        t.alpha = if (done) 0.65f else 1f
                    }
                    paint()
                    t.minHeight = dp(40); t.gravity = Gravity.CENTER_VERTICAL
                    t.setOnClickListener {
                        note = note.copy(text = StickyNotes.toggleLine(note.text, i)); paint()   // same text on both sides: sync() does not rebuild
                        val txt = note.text
                        save(note.id) { it.copy(text = txt) }
                    }
                    col.addView(t)
                } else col.addView(tv(ln))
            }
        }

        private fun body(box: LinearLayout) {
            val w = webView()
            box.addView(w, LinearLayout.LayoutParams(-1, 0, 1f))
            if (note.text.isNotEmpty()) box.addView(tv(note.text.take(120), 12f).apply { maxLines = 2; setPadding(dp(10), dp(2), dp(10), dp(8)) })
        }

        // ---- media ----
        private fun mediaView(col: LinearLayout) {
            if (note.mKind != "img" && note.mKind != "video") return
            val uri = mediaUri(note)
            if (uri == null) { col.addView(tv(svc.getString(R.string.sn_loading), 13f)); return }
            val hpx = (sh * note.h * 0.55f).toInt().coerceAtLeast(dp(80))
            if (note.mKind == "img") {
                val iv = ImageView(svc).apply { scaleType = ImageView.ScaleType.FIT_CENTER; adjustViewBounds = true }
                col.addView(iv, LinearLayout.LayoutParams(-1, hpx))
                val me = note
                Thread {
                    val b = decode(me)
                    main.post { if (wins[me.id] === this@Win && b != null) { bmp = b; iv.setImageBitmap(b) } }
                }.start()
            } else {
                val fr = FrameLayout(svc)
                val vv = VideoView(svc).also { video = it }
                val play = TextView(svc).apply { text = "▶"; textSize = 28f; setTextColor(Color.WHITE); gravity = Gravity.CENTER; setShadowLayer(6f, 0f, 0f, Color.BLACK) }
                fr.addView(vv, FrameLayout.LayoutParams(-1, -1)); fr.addView(play, FrameLayout.LayoutParams(-1, -1))
                vv.setOnPreparedListener { mp -> mp.setVolume(0f, 0f); mp.isLooping = true; vv.seekTo(1) }
                vv.setVideoURI(uri)
                fr.setOnClickListener { if (vv.isPlaying) { vv.pause(); play.visibility = View.VISIBLE } else { vv.start(); play.visibility = View.GONE } }
                col.addView(fr, LinearLayout.LayoutParams(-1, hpx))
            }
        }

        private fun webView(): View {
            val url = note.mUrl
            val host = WebLogic.host(url)
            val r = Store.of(svc).rules
            fun blocked(h: String?) = h == null || (WebLogic.covered(h, r.webBlock) && !WebLogic.covered(h, r.webAllow))
            if (blocked(host)) return tv(svc.getString(R.string.sn_blocked), 14f).apply { setPadding(dp(10), dp(10), dp(10), dp(10)) }
            val w = runCatching { WebView(svc) }.getOrNull() ?: return tv(svc.getString(R.string.sn_blocked), 14f)
            w.settings.apply { javaScriptEnabled = true; domStorageEnabled = true; allowFileAccess = false; allowContentAccess = false; setSupportMultipleWindows(false) }
            w.webViewClient = object : WebViewClient() {
                // links never leave the note's site; a blocked host opens nothing
                override fun shouldOverrideUrlLoading(v: WebView, req: WebResourceRequest): Boolean {
                    val h = WebLogic.host(req.url.toString()) ?: return true
                    return !(h == host || h.endsWith(".$host")) || blocked(h)
                }
            }
            w.loadUrl(url)
            web = w
            return w
        }

        // ---- touch ----
        private fun saveSoon() {
            saveAt?.let { main.removeCallbacks(it) }
            val r = Runnable {
                val n = note
                save(n.id) { it.copy(x = n.x, y = n.y, w = n.w, h = n.h) }
            }
            saveAt = r; main.postDelayed(r, 400)
        }

        private fun dragTouch(v: View, onTap: () -> Unit) {
            var dx = 0f; var dy = 0f; var sx = 0; var sy = 0; var moved = false
            val slop = dp(6)
            v.setOnTouchListener { _, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { dx = e.rawX; dy = e.rawY; sx = lp.x; sy = lp.y; moved = false }
                    MotionEvent.ACTION_MOVE -> {
                        if (!moved && (Math.abs(e.rawX - dx) > slop || Math.abs(e.rawY - dy) > slop)) moved = true
                        if (moved) {
                            lp.x = (sx + e.rawX - dx).toInt().coerceIn(0, maxOf(0, sw - lp.width)); lp.y = (sy + e.rawY - dy).toInt().coerceIn(0, maxOf(0, sh - lp.height))
                            update()
                        }
                    }
                    MotionEvent.ACTION_UP -> if (moved) { note = note.copy(x = lp.x / sw.toFloat(), y = lp.y / sh.toFloat()); saveSoon() } else onTap()
                }
                true
            }
        }

        private fun resizeTouch(v: View) {
            var dx = 0f; var dy = 0f; var w0 = 0; var h0 = 0
            v.setOnTouchListener { _, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { dx = e.rawX; dy = e.rawY; w0 = lp.width; h0 = lp.height }
                    MotionEvent.ACTION_MOVE -> {
                        lp.width = (w0 + e.rawX - dx).toInt().coerceIn((StickyNotes.W_MIN * sw).toInt(), (StickyNotes.W_MAX * sw).toInt())
                        lp.height = (h0 + e.rawY - dy).toInt().coerceIn((StickyNotes.H_MIN * sh).toInt(), (StickyNotes.H_MAX * sh).toInt())
                        update()
                    }
                    MotionEvent.ACTION_UP -> {
                        lp.x = lp.x.coerceIn(0, maxOf(0, sw - lp.width)); lp.y = lp.y.coerceIn(0, maxOf(0, sh - lp.height)); update()
                        note = note.copy(x = lp.x / sw.toFloat(), y = lp.y / sh.toFloat(), w = lp.width / sw.toFloat(), h = lp.height / sh.toFloat()); saveSoon()
                    }
                }
                true
            }
        }
    }

    // ---- popup menus (own overlay windows: not focusable, gone on an outside tap / after a pick / after 10 s) ----
    private var pop: View? = null
    private val popTimer = Runnable { popClose() }
    private fun popClose() { main.removeCallbacks(popTimer); pop?.let { runCatching { wm.removeViewImmediate(it) } }; pop = null }

    private fun baseLp(w: Int, h: Int, x: Int, y: Int, extra: Int = 0) = WindowManager.LayoutParams().apply {
        width = w; height = h; this.x = x; this.y = y; gravity = Gravity.TOP or Gravity.LEFT
        type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or extra
        format = PixelFormat.TRANSLUCENT
        if (Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
    }

    private class Item(val text: String, val danger: Boolean = false, val click: () -> Unit)

    private fun popShow(items: List<Item>, ax: Int, ay: Int, wDp: Int = 190) {
        popClose()
        val dark = Ui.isDark(svc); val ui = Ui(svc)
        val sw = dm().widthPixels; val sh = dm().heightPixels
        val rows = LinearLayout(svc).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(4), 0, dp(4)) }
        for (it in items) rows.addView(TextView(svc).apply {
            text = it.text; textSize = 15f; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), 0, dp(16), 0)
            setTextColor(if (it.danger) ui.danger else ui.text); isClickable = true; setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.END
            setOnClickListener { _ -> popClose(); it.click() }
        }, LinearLayout.LayoutParams(-1, dp(44)))
        val root = FrameLayout(svc).apply {
            background = ui.shape(ui.card, 12, ui.stroke, 1)
            addView(rows, FrameLayout.LayoutParams(-1, -1))
            setOnTouchListener { _, e -> if (e.actionMasked == MotionEvent.ACTION_OUTSIDE) popClose(); false }
        }
        val w = dp(wDp); val h = minOf(items.size * dp(44) + dp(8), (sh * 0.8f).toInt())
        val lp = baseLp(w, h, ax.coerceIn(0, maxOf(0, sw - w)), ay.coerceIn(0, maxOf(0, sh - h)), WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH)
        lp.title = "kgStickyMenu"
        if (runCatching { wm.addView(root, lp) }.isSuccess) { pop = root; main.postDelayed(popTimer, 10_000) }
    }

    private fun noteMenu(n: StickyNotes.Note, x: Int, y: Int, w: Int) {
        val items = ArrayList<Item>()
        items += Item(svc.getString(R.string.sn_m_min)) { save(n.id) { it.copy(min = true) } }
        items += Item(svc.getString(R.string.sn_m_hide)) { save(n.id) { it.copy(on = false) } }
        if (n.mine) {
            items += Item(svc.getString(R.string.sn_m_edit)) { runCatching { svc.startActivity(Intent(svc, NoteActivity::class.java).putExtra("id", n.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
            items += Item(svc.getString(R.string.sn_m_del), true) {
                popShow(listOf(Item(svc.getString(R.string.sn_m_del_ask), true) { }, Item(svc.getString(R.string.sn_m_del), true) {
                    StickyNotes.mutate(svc) { StickyNotes.del(it, n.id, "k") }
                    if (n.mKind != "web" && n.mFid.isNotEmpty()) StickyMedia.drop(svc, n.mFid)
                    Guard.poke(svc)
                }, Item(svc.getString(R.string.cancel)) { }), x + w - dp(190), y + dp(34))
            }
        }
        popShow(items, x + w - dp(190), y + dp(34))
    }

    private fun allNotes(f: (StickyNotes.Note) -> StickyNotes.Note) {
        val now = System.currentTimeMillis()
        StickyNotes.mutate(svc) { l -> l.map { StickyNotes.clamp(f(it)).copy(upd = now) } }
        Guard.poke(svc)
    }

    private fun listMenu(b: WindowManager.LayoutParams) {
        val items = ArrayList<Item>()
        for (n in StickyNotes.load(svc).filter { it.on && it.min })
            items += Item("\u25CF " + (n.text.lineSequence().firstOrNull { it.isNotBlank() }?.let { l -> if (StickyNotes.isTodo(l)) StickyNotes.todoText(l) else l } ?: svc.getString(R.string.sn_title)).take(28)) { save(n.id) { it.copy(min = false) } }
        items += Item(svc.getString(R.string.sn_l_all)) { allNotes { it.copy(on = true, min = false) } }
        items += Item(svc.getString(R.string.sn_l_hide_all)) { allNotes { it.copy(on = false) } }
        val left = b.x + b.width / 2 < dm().widthPixels / 2
        popShow(items, if (left) b.x + b.width + dp(8) else b.x - dp(200 - 0) - dp(8), b.y, 200)
    }

    // ---- the one shared button ----
    private var btn: FrameLayout? = null
    private var btnLp = WindowManager.LayoutParams()
    private var badge: TextView? = null
    private var trash: FrameLayout? = null
    private var btnCount = -1

    private fun btnSync(docked: Int, want: Boolean) {
        if (!want) { btnClose(); return }
        if (btn != null) { if (docked != btnCount) { btnCount = docked; paintBadge() }; return }
        val sw = dm().widthPixels; val sh = dm().heightPixels
        val size = dp(48)
        val pos = runCatching { org.json.JSONObject(Store.of(svc).stickyBtnRaw()) }.getOrDefault(org.json.JSONObject())
        val right = pos.optString("side", "r") != "l"
        btnLp = baseLp(size, size, if (right) sw - size else 0, (pos.optDouble("y", 0.45) * sh).toInt().coerceIn(0, maxOf(0, sh - size))).apply { title = "kgStickyBtn" }
        val dark = Ui.isDark(svc)
        val v = FrameLayout(svc).apply {
            background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(Color.parseColor(if (dark) "#a16207" else "#facc15")); setStroke(dp(1), 0x33000000) }
            addView(ImageView(svc).apply { setImageDrawable(Ic.get(svc, R.drawable.li_sticky_note, if (dark) Color.WHITE else Color.parseColor("#422006"), dp(24))); scaleType = ImageView.ScaleType.CENTER },
                FrameLayout.LayoutParams(-1, -1))
            contentDescription = svc.getString(R.string.sn_title)
        }
        val bd = TextView(svc).apply {
            textSize = 11f; setTextColor(Color.WHITE); gravity = Gravity.CENTER; setTypeface(typeface, android.graphics.Typeface.BOLD)
            background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(Color.parseColor("#dc2626")) }
        }
        v.addView(bd, FrameLayout.LayoutParams(dp(20), dp(20), Gravity.TOP or Gravity.RIGHT))
        badge = bd; btnCount = docked; paintBadge()
        btnTouch(v)
        if (runCatching { wm.addView(v, btnLp) }.isSuccess) {
            btn = v
            main.postDelayed({ btn?.let { b -> if (b === v && b.width.toLong() * b.height > 0.45 * sw * sh) { btnClose(); Store.of(svc).log(R.string.log_note_bad) } } }, 500)
        }
    }

    private fun paintBadge() { badge?.apply { text = btnCount.toString(); visibility = if (btnCount > 0) View.VISIBLE else View.GONE } }

    private fun btnClose() { trashClose(); popClose(); btn?.let { runCatching { wm.removeViewImmediate(it) } }; btn = null; badge = null; btnCount = -1 }
    private fun trashClose() { trash?.let { runCatching { wm.removeViewImmediate(it) } }; trash = null }

    private fun trashCenter(): Pair<Int, Int> = (dm().widthPixels / 2) to (dm().heightPixels - dp(96))

    private fun trashShow() {
        if (trash != null) return
        val s = dp(64); val (cx, cy) = trashCenter()
        val v = FrameLayout(svc).apply {
            background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(Color.parseColor("#dc2626")) }
            addView(ImageView(svc).apply { setImageDrawable(Ic.get(svc, R.drawable.li_trash_2, Color.WHITE, dp(28))); scaleType = ImageView.ScaleType.CENTER }, FrameLayout.LayoutParams(-1, -1))
            alpha = 0.7f
        }
        val lp = baseLp(s, s, cx - s / 2, cy - s / 2, WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE).apply { title = "kgStickyTrash" }
        if (runCatching { wm.addView(v, lp) }.isSuccess) trash = v
    }

    private fun overTrash(): Boolean {
        val (cx, cy) = trashCenter(); val bx = btnLp.x + btnLp.width / 2; val by = btnLp.y + btnLp.height / 2
        return Math.hypot((bx - cx).toDouble(), (by - cy).toDouble()) < dp(60)
    }

    private fun btnTouch(v: View) {
        var dx = 0f; var dy = 0f; var sx = 0; var sy = 0; var moved = false
        val slop = dp(6)
        v.setOnTouchListener { _, e ->
            val sw = dm().widthPixels; val sh = dm().heightPixels
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { dx = e.rawX; dy = e.rawY; sx = btnLp.x; sy = btnLp.y; moved = false }
                MotionEvent.ACTION_MOVE -> {
                    if (!moved && (Math.abs(e.rawX - dx) > slop || Math.abs(e.rawY - dy) > slop)) { moved = true; popClose(); trashShow() }
                    if (moved) {
                        btnLp.x = (sx + e.rawX - dx).toInt().coerceIn(0, sw - btnLp.width); btnLp.y = (sy + e.rawY - dy).toInt().coerceIn(0, sh - btnLp.height)
                        runCatching { wm.updateViewLayout(v, btnLp) }
                        trash?.alpha = if (overTrash()) 1f else 0.7f
                    }
                }
                MotionEvent.ACTION_UP -> if (!moved) { if (pop != null) popClose() else listMenu(btnLp) } else {
                    val gone = overTrash(); trashClose()
                    if (gone) allNotes { it.copy(on = false) } else {
                        val right = btnLp.x + btnLp.width / 2 >= sw / 2
                        btnLp.x = if (right) sw - btnLp.width else 0
                        runCatching { wm.updateViewLayout(v, btnLp) }
                        runCatching { Store.of(svc).setStickyBtnRaw(org.json.JSONObject().put("side", if (right) "r" else "l").put("y", Math.round(btnLp.y * 1000f / sh) / 1000.0).toString()) }
                    }
                }
                MotionEvent.ACTION_CANCEL -> trashClose()
            }
            true
        }
    }

    private fun mediaUri(n: StickyNotes.Note): Uri? {
        if (n.mFid.isEmpty()) return null
        if (n.mine) return StickyMedia.file(svc, n.mFid)?.let { Uri.fromFile(it) }
        val e = Files.get(svc, n.mFid) ?: return null
        if (e.dir != FilesLogic.IN || e.st == FilesLogic.GONE || e.loc.isBlank()) return null
        return if (e.loc.startsWith("content://")) Uri.parse(e.loc) else File(e.loc).takeIf { it.exists() }?.let { Uri.fromFile(it) }
    }

    private fun open(n: StickyNotes.Note): InputStream? =
        if (n.mine) StickyMedia.file(svc, n.mFid)?.inputStream() else Files.get(svc, n.mFid)?.let { Files.openIn(svc, it) }

    private fun decode(n: StickyNotes.Note): Bitmap? = runCatching {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open(n)?.use { BitmapFactory.decodeStream(it, null, o) }
        var s = 1; while (maxOf(o.outWidth, o.outHeight) / s > 1024) s *= 2
        open(n)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = s }) }
    }.getOrNull()

    companion object {
        /** Tell the windows the list changed (any thread; no-op without the accessibility service). */
        fun sync(ctx: Context) { Acc.running?.stickySync() }

        /** Release: every window off, the list gone, the kid's media files too. */
        fun release(ctx: Context) {
            StickyNotes.mutate(ctx) { emptyList() }
            StickyMedia.clear(ctx)
            Store.of(ctx).setStickyBtnRaw("")
            Acc.running?.stickyOff()
        }
    }
}

/** The kid's own pictures / videos for their own notes: copies in filesDir/sticky (the picker's uri may not outlive the pick). */
object StickyMedia {
    private fun dir(c: Context) = File(c.filesDir, "sticky").apply { mkdirs() }
    fun file(c: Context, name: String): File? = File(dir(c), File(name).name).takeIf { it.isFile }
    /** Copies the picked [uri] in; returns the stored name or null (too big > 30 MB, unreadable). */
    fun import(c: Context, uri: Uri, ext: String): String? = runCatching {
        val name = java.util.UUID.randomUUID().toString().take(12) + "." + ext
        val f = File(dir(c), name)
        c.contentResolver.openInputStream(uri)?.use { i -> f.outputStream().use { o ->
            val buf = ByteArray(64 * 1024); var tot = 0L
            while (true) { val n = i.read(buf); if (n < 0) break; tot += n; if (tot > 30L * 1024 * 1024) { f.delete(); return null }; o.write(buf, 0, n) }
        } } ?: return null
        name
    }.getOrNull()
    fun drop(c: Context, name: String) { runCatching { file(c, name)?.delete() } }
    fun clear(c: Context) { runCatching { dir(c).listFiles()?.forEach { it.delete() } } }
}
