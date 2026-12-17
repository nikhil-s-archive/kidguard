package dev.kidguard

import android.app.Activity
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.os.Build
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Process
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.ceil
import dev.kidguard.HomeLayout.Src
import dev.kidguard.HomeActivity.DragSt

// Other apps' home-screen widgets (AppWidgetHost) on the kid launcher. Item: kind "widget", type "app", pkg/cls = provider, awid = host id.
// Everything lives here; hooks: HomeActivity (aw, onStart/onStop, onActivityResult, render sync), armWidget, openPicker.

internal const val AW_HOST_ID = 0x4b47
private const val REQ_BIND = 4701
private const val REQ_CONF = 4702

/** Host view that steals the gesture after a long press (RemoteViews children would otherwise swallow it). */
internal class KgHostView(ctx: Context) : AppWidgetHostView(ctx) {
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private var dx = 0f; private var dy = 0f; private var rx = 0f; private var ry = 0f
    private var stolen = false
    // the activity's drag check measures from its own down point, which never saw this DOWN (a RemoteViews child took it)
    private val fire = Runnable { stolen = true; (context as? HomeActivity)?.let { it.downX = rx; it.downY = ry }; performLongClick() }

    // The timer is cancelled here, not in onInterceptTouchEvent: once the pager took a fast page swipe the CANCEL never reached
    // our intercept (seen on the POCO: a quick swipe starting on Chrome's search bar opened the widget menu on the next page).
    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            // the same pressed look as our own widgets (sink to 96 %, spring back): RemoteViews children take the touch,
            // so it is driven from here, where every event passes
            MotionEvent.ACTION_DOWN -> { dx = e.x; dy = e.y; rx = e.rawX; ry = e.rawY; stolen = false; removeCallbacks(fire); postDelayed(fire, ViewConfiguration.getLongPressTimeout().toLong()); dev.kidguard.pressed(this, true) }
            MotionEvent.ACTION_MOVE -> if (!stolen && (abs(e.x - dx) > slop || abs(e.y - dy) > slop)) { removeCallbacks(fire); dev.kidguard.pressed(this, false) }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { removeCallbacks(fire); dev.kidguard.pressed(this, false) }
        }
        return super.dispatchTouchEvent(e)
    }

    override fun onInterceptTouchEvent(e: MotionEvent) = stolen

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!stolen) return super.onTouchEvent(e)
        if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) stolen = false
        return true
    }

    override fun onDetachedFromWindow() { removeCallbacks(fire); super.onDetachedFromWindow() }

    // AppWidgetHostView adds the system's default widget padding (~8 dp a side) in setAppWidget. The grid already insets
    // widgets to the icon edges (CellLayout.box), so that padding pushed other apps' widgets ~8 dp inside the icon columns.
    // Since Android 12 widgets pad themselves (Google Photos: 13 dp inside its own layout), so the host gives them the
    // cells INCLUDING half the gap around ([edge], set by the grid) like Launcher3 / POCO; in our icon-edge box Photos
    // 2x2 drew 400 px next to our own 484 px widgets (Poco 2026-11-15). Older widgets don't pad: [edge] here keeps them
    // on the icon edges as before.
    var edge = 0
        set(v) { if (field != v) { field = v; setPadding(0, 0, 0, 0) } }
    // a getter, not a lazy / field: setPadding can run from the super constructor and before setAppWidget (info unknown)
    private val selfPads: Boolean get() {
        val pkg = appWidgetInfo?.provider?.packageName ?: return false
        return runCatching { context.packageManager.getApplicationInfo(pkg, 0).targetSdkVersion >= 31 }.getOrDefault(false)
    }
    override fun setPadding(left: Int, top: Int, right: Int, bottom: Int) {
        val e = if (selfPads) 0 else edge
        super.setPadding(e, e, e, e)
    }

    // Some widgets draw a short bar at the TOP of a tall box (Google search 4x1: pill hugging the row above, empty strip
    // below; owner's Poco 2026-12-15). Launcher3 rows are about the pill's height, ours are icon+label tall. After each
    // layout we measure what the widget actually draws (backgrounds, images, text) and shift it down to sit centred.
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        val c = (if (childCount == 1) getChildAt(0) else null) ?: return
        val u = IntArray(2).also { it[0] = Int.MAX_VALUE; it[1] = Int.MIN_VALUE }
        drawnSpan(c, 0, u)
        val boxTop = paddingTop; val boxBot = height - paddingBottom
        if (u[0] == Int.MAX_VALUE || u[1] <= u[0]) { c.translationY = 0f; return }
        val top = u[0] - boxTop; val bot = boxBot - u[1]
        val dy = (bot - top) / 2f
        c.translationY = if (top >= 0 && dy > 4 * resources.displayMetrics.density) dy else 0f
    }
    /** Vertical span (relative to [v]'s parent-space origin [oy]) of every view that draws: background, image or text. */
    private fun drawnSpan(v: View, oy: Int, u: IntArray) {
        if (v.visibility != View.VISIBLE || v.width == 0 || v.height == 0) return
        val y = oy + v.top
        val draws = v.background != null || (v is ImageView && v.drawable != null) || (v is TextView && !v.text.isNullOrEmpty())
        if (draws) { u[0] = minOf(u[0], y); u[1] = maxOf(u[1], y + v.height) }
        if (v is ViewGroup) for (i in 0 until v.childCount) drawnSpan(v.getChildAt(i), y, u)
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        val d = resources.displayMetrics.density
        val iw = w - paddingLeft - paddingRight; val ih = h - paddingTop - paddingBottom
        if (iw > 0 && ih > 0) runCatching { updateAppWidgetSize(null, (iw / d).toInt(), (ih / d).toInt(), (iw / d).toInt(), (ih / d).toInt()) }
    }
}

private class KgHost(ctx: Context) : AppWidgetHost(ctx, AW_HOST_ID) {
    override fun onCreateView(context: Context, appWidgetId: Int, appWidget: AppWidgetProviderInfo?): AppWidgetHostView = KgHostView(context)
}

/** State of the feature, one instance in the activity. */
internal class AwState {
    var host: AppWidgetHost? = null
    val views = HashMap<Int, AppWidgetHostView>()
    var seen: Set<Int>? = null            // ids present in the last synced model
    var pendingId = 0
    var dropAt: Triple<Int, Int, Int>? = null   // page, x, y where a picker drag let go; used once the bind / configure finishes
    var listening = false
}

/** The id of a bind in progress, also kept in prefs so [awSync] can drop it after a process death. */
private const val AW_PENDING_MAX_MS = 10 * 60_000L

internal fun HomeActivity.awPend(id: Int) {
    aw.pendingId = id
    getSharedPreferences("launcher", Context.MODE_PRIVATE).edit().putInt("awPending", id).putLong("awPendingAt", System.currentTimeMillis()).apply()
}

internal fun HomeActivity.awHost(): AppWidgetHost = aw.host ?: KgHost(applicationContext).also { aw.host = it }

internal fun HomeActivity.awStart() { if (aw.host == null && aw.seen.isNullOrEmpty()) return; runCatching { awHost().startListening(); aw.listening = true } }
internal fun HomeActivity.awStop() { if (aw.listening) runCatching { aw.host?.stopListening() }; aw.listening = false }

/** Called by render(): ids that were in the model before but not now (unpinned, dropped on remove, reset) are deleted from the host. */
internal fun HomeActivity.awSync(m: HomeModel) {
    val now = HomeLayout.appWidgetIds(m)
    val before = aw.seen
    aw.seen = now
    if (before == null) {
        // an id allocated for a bind that never finished (process died mid-flow) would stay in the host for ever
        // only a stale one: a recreated activity (rotation, low RAM) still gets the bind/config result for a fresh id
        val sp = getSharedPreferences("launcher", Context.MODE_PRIVATE)
        val p = sp.getInt("awPending", 0)
        if (p != 0) {
            if (System.currentTimeMillis() - sp.getLong("awPendingAt", 0) < AW_PENDING_MAX_MS) aw.pendingId = p
            else { if (p !in now) runCatching { awHost().deleteAppWidgetId(p) }; awPend(0) }
        }
        if (now.isNotEmpty() && !aw.listening && lifecycleStarted) awStart(); return }
    val gone = before - now
    for (id in gone) aw.views.remove(id)
    // saved layouts / the undo step may still show these ids: delete only those nothing references (files read off the main thread)
    if (gone.isNotEmpty()) {
        val app = applicationContext
        Thread {
            val keep = runCatching { HomeSaved.referencedWidgetIds(app) }.getOrNull()
            if (keep != null) runOnUiThread { for (id in gone) if (id !in keep && id !in (aw.seen ?: emptySet())) runCatching { aw.host?.deleteAppWidgetId(id) } }
        }.start()
    }
    if (before.isEmpty() && now.isNotEmpty() && !aw.listening && lifecycleStarted) awStart()
}

private fun HomeActivity.awMgr() = AppWidgetManager.getInstance(this)

/** Cell size in px of the current grid (any laid-out page), or an estimate. */
private fun HomeActivity.awCell(): Pair<Int, Int> {
    for (i in 0 until pager.childCount) (pager.getChildAt(i) as? HomeActivity.CellLayout)?.takeIf { it.width > 0 }?.let { return it.cellW() to it.cellH() }
    val m = model; val dm = resources.displayMetrics
    return (dm.widthPixels - dp(20)) / (m?.cols ?: 4) to (dm.heightPixels * 0.62f).toInt() / (m?.rows ?: 5)
}

private fun cellsFor(px: Int, cell: Int, max: Int) = ceil(px.toDouble() / cell.coerceAtLeast(1)).toInt().coerceIn(1, max)

/** Smallest size in cells the provider accepts. */
// AppWidgetProviderInfo sizes are already px (the system resolves the provider's dp on this screen). Taking them for dp
// (× density) made every widget ~2.75× too big on a 440 dpi phone: Binance "Hot Coins" (220 dp) asked for 4×all rows.
internal fun HomeActivity.awMinCells(info: AppWidgetProviderInfo): Pair<Int, Int> {
    val m = model; val (cw, ch) = awCell()
    val minW = if (info.minResizeWidth in 1 until info.minWidth) info.minResizeWidth else info.minWidth
    val minH = if (info.minResizeHeight in 1 until info.minHeight) info.minResizeHeight else info.minHeight
    return cellsFor(minW, cw, m?.cols ?: 4) to cellsFor(minH, ch, m?.rows ?: 5)
}

/** Default size when added: the provider's target cells (Android 12+, what POCO / Pixel use), else what minWidth / minHeight ask for. */
private fun HomeActivity.awDefaultCells(info: AppWidgetProviderInfo): Pair<Int, Int> {
    val m = model; val (cw, ch) = awCell(); val cols = m?.cols ?: 4; val rows = m?.rows ?: 5
    if (Build.VERSION.SDK_INT >= 31 && info.targetCellWidth > 0 && info.targetCellHeight > 0)
        return info.targetCellWidth.coerceIn(1, cols) to info.targetCellHeight.coerceIn(1, rows)
    return cellsFor(info.minWidth, cw, cols) to cellsFor(info.minHeight, ch, rows)
}

/**
 * Sizes offered in the long-press menu: the usual launcher presets (2×2, 4×2, 4×4 ... like POCO / Pixel) that the provider
 * accepts (resize mode, min resize, max resize), plus its default. Was: min / full width / default + 1 row, so a resizable
 * square widget (Google Photos) got 1×2, 4×2, 1×3, 4×3 and never 2×2 (owner, Poco 2026-11-15).
 */
internal fun HomeActivity.awSizes(it: HItem): List<Pair<Int, Int>> {
    val info = runCatching { awMgr().getAppWidgetInfo(it.awid) }.getOrNull() ?: return emptyList()
    val cols = model?.cols ?: 4; val rows = model?.rows ?: 5
    val (mw, mh) = awMinCells(info)
    val base = awDefaultCells(info)
    val hz = info.resizeMode and AppWidgetProviderInfo.RESIZE_HORIZONTAL != 0
    val vt = info.resizeMode and AppWidgetProviderInfo.RESIZE_VERTICAL != 0
    val (cw, ch) = awCell()
    // max resize (Android 12+, 0 = no limit): whole cells that still fit inside it
    val maxW = if (Build.VERSION.SDK_INT >= 31 && info.maxResizeWidth > 0) (info.maxResizeWidth / cw.coerceAtLeast(1)).coerceIn(1, cols) else cols
    val maxH = if (Build.VERSION.SDK_INT >= 31 && info.maxResizeHeight > 0) (info.maxResizeHeight / ch.coerceAtLeast(1)).coerceIn(1, rows) else rows
    val ws = if (hz) mw.coerceAtMost(base.first)..maxOf(maxW, base.first) else base.first..base.first
    val hs = if (vt) mh.coerceAtMost(base.second)..maxOf(maxH, base.second) else base.second..base.second
    val presets = listOf(1 to 1, 2 to 1, 2 to 2, cols to 1, cols to 2, 2 to 3, cols to 3, cols to 4)
    val out = LinkedHashSet<Pair<Int, Int>>()
    for (p in presets) if (p.first in ws && p.second in hs && p.first <= cols && p.second <= rows) out += p
    out += base
    if (out.size == 1) {   // a provider no preset fits (odd min sizes): its smallest and the widest it takes
        if (ws.first <= cols && hs.first <= rows) out += ws.first to hs.first
        out += minOf(ws.last, cols) to base.second
    }
    return out.sortedWith(compareBy({ it.first * it.second }, { it.first })).take(6)
}

/** The widget for [it]; a locked card when its app is hidden / blocked, a small one when the app is gone. */
internal fun HomeActivity.appWidget(it: HItem, show: Map<String, LauncherLogic.Show>): View? {
    val label = launcherApps()[it.pkg]?.label ?: it.pkg
    // the real provider decides, not the pkg written in the layout file (a hand-edited backup could name an allowed app)
    val info = runCatching { awMgr().getAppWidgetInfo(it.awid) }.getOrNull()
    val st = show[info?.provider?.packageName ?: it.pkg]
    if (st == null || st == LauncherLogic.Show.HIDE || st == LauncherLogic.Show.PAUSED) {
        val card = wCard().apply { gravity = Gravity.CENTER_VERTICAL }
        card.addView(wHead(R.drawable.li_lock, label))
        card.addView(wSub(getString(if (st == LauncherLogic.Show.PAUSED) R.string.hm_aw_paused else R.string.hm_aw_hidden), 2))
        return centred(card)
    }
    if (info == null) {
        val card = wCard()
        card.addView(wEmpty(getString(R.string.hm_aw_gone)))
        return centred(card)
    }
    val v = aw.views.getOrPut(it.awid) { awHost().createView(this, it.awid, info) }
    (v.parent as? ViewGroup)?.removeView(v)
    v.visibility = View.VISIBLE
    return v
}

// ---- picker section ----

/** [all] / [show]: snapshots taken on the main thread (this runs on the picker's loader thread). */
private fun HomeActivity.awProviders(all: Map<String, HomeActivity.AppE>, show: Map<String, LauncherLogic.Show>): List<Pair<HomeActivity.AppE, List<AppWidgetProviderInfo>>> {
    val infos = runCatching { awMgr().getInstalledProvidersForProfile(Process.myUserHandle()) }.getOrNull() ?: awMgr().installedProviders
    return infos.filter { p -> p.provider.packageName != packageName && show[p.provider.packageName].let { s -> s != null && s != LauncherLogic.Show.HIDE } }
        .groupBy { it.provider.packageName }
        .mapNotNull { (pkg, l) -> all[pkg]?.let { it to l } }
        .sortedBy { it.first.sortKey }
}

/**
 * After our own rows: a header and, per app, its icon + label and one row per provider. Reading the previews is slow
 * (~25 ms an app on a Poco F-class phone: decode + label, 75 apps there), so a background thread reads them, shrunk to
 * the thumbnail size, and the rows are added a few apps per frame. On the main thread this jammed every frame for ~2 s
 * while the sheet slid up.
 */
internal fun HomeActivity.awPickerSection(list: LinearLayout, query: String = "", alive: () -> Boolean) {
    val fq = LauncherLogic.fold(query).trim()
    val shp = model?.style?.shape ?: "soft"
    val (cw, ch) = awCell(); val d = resources.displayMetrics.density; val m = model
    class R0(val info: AppWidgetProviderInfo, val pv: android.graphics.Bitmap?, val name: String)
    class G0(val app: HomeActivity.AppE, val icon: android.graphics.Bitmap?, val rows: List<R0>)
    // thumbnails at most 2x density: 150 providers at full 3x size would hold ~70 MB while the sheet is open
    val ds = minOf(d, 2f); val tw = (130 * ds).toInt(); val th = (84 * ds).toInt()
    fun thumb(dr: android.graphics.drawable.Drawable?): android.graphics.Bitmap? {
        dr ?: return null
        val iw = dr.intrinsicWidth.takeIf { it > 0 } ?: tw; val ih = dr.intrinsicHeight.takeIf { it > 0 } ?: th
        val sc = minOf(tw.toFloat() / iw, th.toFloat() / ih, 1f)
        val w = (iw * sc).toInt().coerceAtLeast(1); val h = (ih * sc).toInt().coerceAtLeast(1)
        return runCatching { android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888).also { dr.setBounds(0, 0, w, h); dr.draw(android.graphics.Canvas(it)) } }.getOrNull()
    }
    // POCO's look: one card per app (icon + name), its widgets two to a row as bare previews (no plate behind them),
    // name + size under each; cards spaced apart so one app's widgets never run into the next one's.
    fun group(g: G0) {
        val card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = fill(pickSurf(), 22f); setPadding(dp(14), dp(12), dp(14), dp(10)) }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, 0, 0, dp(8)) }
        head.addView(ImageView(this).apply { setImageBitmap(g.icon) }, LinearLayout.LayoutParams(dp(26), dp(26)))
        head.addView(text(g.app.label, 15f, pal.text, true).apply { setPadding(dp(10), 0, 0, 0); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
        card.addView(head)
        var line: LinearLayout? = null
        for ((k, r) in g.rows.withIndex()) {
            val info = r.info; val name = r.name
            val (w, h) = awDefaultCells(info)
            val cell = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(4), dp(6), dp(4), dp(6)) }
            cell.addView(ImageView(this).apply { setImageBitmap(r.pv); scaleType = ImageView.ScaleType.FIT_CENTER; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }, LinearLayout.LayoutParams(-1, dp(84)))
            cell.addView(text(name, 13f, pal.text, true).apply { gravity = Gravity.CENTER; maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(0, dp(6), 0, 0) }, LinearLayout.LayoutParams(-1, -2))
            cell.addView(wSub("$w×$h").apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-1, -2))
            kit.tap(cell, 16f) { aw.dropAt = null; awAdd(info) }
            // drag it onto a page like our own widgets (POCO / Pixel): the bind prompt comes after the drop
            arm(cell, {}, { awDrag = info; DragSt(Src.NewAppWidget(info.provider.packageName, info.provider.className, w, h), null, "widget", w, h, null, cell.getChildAt(0)) },
                immediate = true, dragView = cell.getChildAt(0))
            cell.contentDescription = "$name, ${g.app.label}, $w×$h"
            if (k % 2 == 0) line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; weightSum = 2f }.also { card.addView(it, LinearLayout.LayoutParams(-1, -2)) }
            line!!.addView(cell, LinearLayout.LayoutParams(0, -2, 1f))
        }
        list.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
    }
    val q = java.util.concurrent.ConcurrentLinkedQueue<G0>()
    val done = java.util.concurrent.atomic.AtomicBoolean(false)
    val ctx = applicationContext; val all = launcherApps(); val show = lastShow
    Thread({
        // the provider list too (~30 ms): only the views are made on the main thread
        for ((app, infos) in runCatching { awProviders(all, show) }.getOrDefault(emptyList())) {
            if (!alive()) break
            // a search: the app's name matches (all its widgets) or a widget's own name does (only those)
            val named = infos.map { it to (runCatching { it.loadLabel(ctx.packageManager) }.getOrNull()?.takeIf { n -> n.isNotBlank() } ?: app.label) }
            val keep = if (fq.isEmpty() || LauncherLogic.fold(app.label).contains(fq)) named else named.filter { LauncherLogic.fold(it.second).contains(fq) }
            if (keep.isEmpty()) continue
            val icon = IconCache.get(ctx, app.pkg, app.cls, dp(28), shp)
            q += G0(app, icon, keep.map { (info, name) -> R0(info, thumb(runCatching { info.loadPreviewImage(ctx, 0) ?: info.loadIcon(ctx, 0) }.getOrNull()), name) })
        }
        done.set(true)
    }, "kg-aw-picker").apply { priority = Thread.NORM_PRIORITY - 1 }.start()
    var titled = false
    fun drain() {
        if (!alive()) return
        if (!titled && q.isNotEmpty()) { titled = true; list.addView(text(getString(R.string.hm_w_apps_title), 18f, pal.text, true).apply { setPadding(0, dp(20), 0, dp(4)) }) }
        repeat(3) { q.poll()?.let { group(it) } }
        if (!done.get() || q.isNotEmpty()) list.postOnAnimation { drain() }
    }
    list.postOnAnimation { drain() }
}

// ---- add flow: allocate id -> bind (ask when needed) -> configure -> place ----

internal fun HomeActivity.awAdd(info: AppWidgetProviderInfo) {
    // the picker's list was read earlier: the app may have been hidden / blocked since
    lastShow[info.provider.packageName].let { if (it == null || it == LauncherLogic.Show.HIDE || it == LauncherLogic.Show.PAUSED) { closeOverlay(); return toast(getString(if (it == LauncherLogic.Show.PAUSED) R.string.hm_aw_paused else R.string.hm_aw_hidden)) } }
    closeOverlay()
    // a still-unplaced id from an earlier try (bind prompt dismissed, configure left open) would leak in the host
    aw.pendingId.takeIf { it != 0 && it !in (aw.seen ?: emptySet()) }?.let { old -> runCatching { awHost().deleteAppWidgetId(old) } }
    aw.pendingId = 0
    val id = runCatching { awHost().allocateAppWidgetId() }.getOrNull() ?: return toast(getString(R.string.hm_aw_fail))
    awPend(id)
    val ok = runCatching { awMgr().bindAppWidgetIdIfAllowed(id, info.provider) }.getOrDefault(false)
    if (ok) return awConfigure(id)
    val i = Intent(AppWidgetManager.ACTION_APPWIDGET_BIND).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id).putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider)
    if (runCatching { startActivityForResult(i, REQ_BIND) }.isFailure) awFail(id)
}

private fun HomeActivity.awConfigure(id: Int) {
    val info = awMgr().getAppWidgetInfo(id) ?: return awFail(id)
    // the app may have been paused / hidden since the bind prompt: its configure screen is a way into the app
    lastShow[info.provider.packageName].let { if (it == null || it == LauncherLogic.Show.HIDE || it == LauncherLogic.Show.PAUSED) { awFail(id); return toast(getString(R.string.hm_aw_paused)) } }
    if (info.configure == null) return awPlace(id)
    if (runCatching { awHost().startAppWidgetConfigureActivityForResult(this, id, 0, REQ_CONF, null) }.isFailure) awFail(id)
}

private fun HomeActivity.awFail(id: Int) {
    runCatching { aw.host?.deleteAppWidgetId(id) }
    if (aw.pendingId == id) awPend(0)
    toast(getString(R.string.hm_aw_fail))
}

private fun HomeActivity.awPlace(id: Int) {
    awPend(0)
    val info = awMgr().getAppWidgetInfo(id) ?: return awFail(id)
    // the widget's setup screen can push us out of memory: the result then arrives before the first render
    val m = model ?: HomeFile.load(this) ?: return awFail(id)
    val (w, h) = awDefaultCells(info)
    val at = aw.dropAt; aw.dropAt = null
    val n = if (at != null) HomeLayout.placeAppWidgetAt(m, info.provider.packageName, info.provider.className, id, w, h, at.first, at.second, at.third)
        else HomeLayout.placeAppWidget(m, info.provider.packageName, info.provider.className, id, w, h, (pager.page - 1).coerceIn(0, (m.pages.size - 1).coerceAtLeast(0)))
    if (n == null) { runCatching { aw.host?.deleteAppWidgetId(id) }; noRoom(null); return }
    update(n)
    HomeLayout.find(n, n.pages.flatten().first { it.type == HomeLayout.APP && it.awid == id }.id)?.first?.let { pi -> pager.post { pager.snapTo(pi + 1) } }
    toast(getString(R.string.hm_w_added, runCatching { info.loadLabel(packageManager) }.getOrNull()?.toString() ?: info.provider.packageName))
}

/** Result of the bind prompt / the widget's own configure screen. */
internal fun HomeActivity.awResult(req: Int, res: Int, data: Intent?) {
    if (req != REQ_BIND && req != REQ_CONF) return
    val id = data?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0)?.takeIf { it != 0 } ?: aw.pendingId.takeIf { it != 0 }
        ?: getSharedPreferences("launcher", Context.MODE_PRIVATE).getInt("awPending", 0)   // recreated: awSync has not read it back yet
    if (id == 0) return
    if (res != Activity.RESULT_OK) { runCatching { aw.host?.deleteAppWidgetId(id) }; awPend(0); aw.dropAt = null; return }
    if (req == REQ_BIND) awConfigure(id) else awPlace(id)
}
