package dev.kidguard

import android.animation.ObjectAnimator
import android.view.animation.DecelerateInterpolator
import android.view.DragEvent
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.ImageView
import kotlin.math.abs
import kotlin.math.roundToInt
import dev.kidguard.HomeLayout.Src
import dev.kidguard.HomeActivity.DragSt
import dev.kidguard.HomeActivity.CellLayout

// Drag and drop: hover preview, swap, folder dwell, remove target, landing (split out of HomeActivity; extension functions on it).

// ---- drag and drop ----


/**
 * Pixel-style press: long-press shows [onLong] (the menu); moving the finger 8 dp after that closes it and starts a drag.
 * In a folder panel / the picker ([immediate]) the long-press starts the drag at once.
 */
internal fun HomeActivity.arm(v: View, onLong: () -> Unit, src: () -> DragSt, immediate: Boolean = false, dragView: View = v, press: View? = null) {
    // Our own long-press timer (Launcher3's CheckLongPressHelper), not the View's: Android 10+ fires the View's long click AT ONCE
    // on a "deep press" (the finger flattening as a swipe starts), before the pager has seen enough movement to take the
    // swipe, so page swipes on the POCO kept opening the app menu. Cancelled once the finger moves past the touch slop.
    val slop = android.view.ViewConfiguration.get(this).scaledTouchSlop
    val fire = Runnable { if (v.isAttachedToWindow) v.performLongClick() }
    // iOS: the hold lifts the item at once (haptic), the menu waits a beat; a finger that starts dragging in that beat never
    // sees the menu (it popped up with the drag and closed again as the item moved). Let go first: it shows right away.
    var menuDue = false
    var fired = false   // the long press happened: the lift must not end in a tap (it launched the app once the menu waited)
    val menu = Runnable { if (menuDue && armed === v && v.isAttachedToWindow) { menuDue = false; if (Perf.on()) android.util.Log.v(Perf.TAG, "lp menu ${android.os.SystemClock.uptimeMillis()}"); Perf.time("lp onLong") { onLong() } } }
    v.setOnTouchListener { _, e ->
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; armed = null; fired = false; pressed(press, true); if (Perf.on()) android.util.Log.v(Perf.TAG, "lp down ${android.os.SystemClock.uptimeMillis()}")
                v.removeCallbacks(fire); v.postDelayed(fire, android.view.ViewConfiguration.getLongPressTimeout().toLong()) }
            MotionEvent.ACTION_MOVE -> {
                if (abs(e.rawX - downX) > slop || abs(e.rawY - downY) > slop) v.removeCallbacks(fire)
                if (armed === v && (abs(e.rawX - downX) > dp(8) || abs(e.rawY - downY) > dp(8))) { armed = null; menuDue = false; v.removeCallbacks(menu); popup?.dismiss(); pressed(press, null); startDrag(dragView, src()) }
            }
            // a scroll / page swipe taking the gesture sends CANCEL: the icon springs back too
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                v.removeCallbacks(fire); v.removeCallbacks(menu)
                if (menuDue && e.actionMasked == MotionEvent.ACTION_UP) menu.run()   // held then let go inside the beat: menu now
                menuDue = false; armed = null; pressed(press, false)
            }
        }
        // A view that isn't clickable (an app widget's host) would not take the DOWN now that it isn't long-clickable either:
        // the rest of the touch went to the pager, never here, and [fire] was never cancelled (every swipe on a widget opened
        // its menu). Take the touch ourselves; clickable views keep their own onTouchEvent (tap, pressed state).
        (e.actionMasked == MotionEvent.ACTION_DOWN && !v.isClickable) || (e.actionMasked == MotionEvent.ACTION_UP && fired.also { if (it) { v.isPressed = false; fired = false } })
    }
    // TalkBack still offers "long press" (the View's own timer is off below)
    v.accessibilityDelegate = object : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.isLongClickable = true; info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_LONG_CLICK)
        }
    }
    v.setOnLongClickListener {
        if (Perf.on()) android.util.Log.v(Perf.TAG, "long click ${v.javaClass.simpleName}", Throwable())
        v.parent?.requestDisallowInterceptTouchEvent(true)
        v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        fired = true
        if (Perf.on()) android.util.Log.v(Perf.TAG, "lp lift ${android.os.SystemClock.uptimeMillis()}")
        if (immediate) { pressed(press, null); startDrag(dragView, src()) } else { armed = v; menuDue = true; v.removeCallbacks(menu); v.postDelayed(menu, HomeActivity.MENU_MS) }
        true
    }
    v.isLongClickable = false   // after setOnLongClickListener (which turns it back on): only [fire] starts the menu
}

/**
 * The pressed look (One UI / Pixel): the icon sinks to 88 % on touch and springs back on release; a widget card
 * (wider than 120 dp) only to 96 %, a big card shrinking by 12 % looks like it is falling away.
 * [down] null = back to full size at once (a drag is starting: its shadow is drawn from the view as it is now).
 */
internal fun pressed(icon: View?, down: Boolean?) {
    icon ?: return
    when (down) {
        true -> Motion.sink(icon, if (icon.width > 120 * icon.resources.displayMetrics.density) 0.96f else 0.88f)
        false -> Motion.release(icon)
        null -> { icon.animate().cancel(); val s = Motion.rest(icon); icon.scaleX = s; icon.scaleY = s }
    }
}

internal fun HomeActivity.startDrag(v: View, d: DragSt) {
    if (drag != null || !v.isAttachedToWindow) return
    val ok = runCatching { v.startDragAndDrop(null, View.DragShadowBuilder(v), d, 0) }.getOrDefault(false)
    if (!ok) return
    // only once the drag runs: an icon held in the App Library sits inside it, taking the library out first detached the
    // icon, the drag never started (no DRAG_ENDED -> no libraryBack) and the library page was gone until the next restart
    libraryOut()
    drag = d
    // inside an open folder: re-arrange there first; the home takes over when the finger leaves the panel
    if (folderDragBegin(v, d)) return
    d.view?.visibility = View.INVISIBLE
    homeDragChrome()
}

/** The home gets ready for a drop: dock gap animations, panels / drawer closed, drop bar shown. */
internal fun HomeActivity.homeDragChrome() {
    val d = drag ?: return
    // from the dock: its slot closes up at once, the others re-centre (One UI); a drop elsewhere re-renders the dock anyway
    (d.src as? Src.Dock)?.let { dockViews.getOrNull(it.slot)?.visibility = View.GONE }
    dock.layoutTransition = android.animation.LayoutTransition().apply { setDuration(Motion.FAST) }
    dockRoom = null
    // leaving a panel / the drawer / the picker: the home takes the drop
    when {
        overlay != null -> { val o = overlay; overlay = null; overlayExit = null; o?.visibility = View.GONE; main.post { root.removeView(o) }; homeBack() }
        drawer != null -> closeDrawer()
    }
    if (pager.page == 0) pager.snapTo(1)
    bannerBox.visibility = View.INVISIBLE   // keeps its height: the drop bar floats over it
    buildTopBar(); styleCells()
    main.post { padPages() }
}


internal fun HomeActivity.pageView(): CellLayout? = pager.getChildAt(pager.page) as? CellLayout

/** Finger -> (page index, anchor cell for the dragged size, the item under the finger). */
internal fun HomeActivity.cellAt(x: Float, y: Float, d: DragSt): Triple<Int, Pair<Int, Int>, HItem?>? {
    val m = model ?: return null
    val cl = pageView() ?: return null
    val loc = IntArray(2); val rl = IntArray(2)
    cl.getLocationInWindow(loc); root.getLocationInWindow(rl)
    val lx = x - (loc[0] - rl[0]); val ly = y - (loc[1] - rl[1]) - cl.gridTop()
    val cw = cl.cellW(); val ch = cl.cellH()
    if (cw <= 0 || ch <= 0 || ly < -ch / 2 || ly > m.rows * ch + ch / 2) return null
    val fx = (lx - cl.side) / cw; val fy = ly / ch
    val w = minOf(d.w, m.cols); val h = minOf(d.h, m.rows)
    val ax = (fx - w / 2f).roundToInt().coerceIn(0, m.cols - w); val ay = (fy - h / 2f).roundToInt().coerceIn(0, m.rows - h)
    val pi = cl.page
    val under = m.pages.getOrNull(pi)?.firstOrNull { it.id != d.id && it.id !in ghosts && it.covers(fx.toInt().coerceIn(0, m.cols - 1), fy.toInt().coerceIn(0, m.rows - 1)) }
    return Triple(pi, ax to ay, under)
}

internal fun HomeActivity.inView(v: View, x: Float, y: Float): Boolean {
    if (!v.isShown) return false
    val loc = IntArray(2); val rl = IntArray(2); v.getLocationInWindow(loc); root.getLocationInWindow(rl)
    val l = loc[0] - rl[0]; val t = loc[1] - rl[1]
    return x >= l && x < l + v.width && y >= t && y < t + v.height
}

internal fun HomeActivity.dockSlot(x: Float, y: Float): Int {
    if (!inView(dock, x, y)) return -1
    for ((i, v) in dockViews.withIndex()) if (inView(v, x, y)) return i
    return -1
}

/**
 * Where a drop on the dock goes: (-1, k) = in after the first k shown icons, when the app fits (the dock opens a gap there,
 * [gapAt]); (slot, -1) = onto that icon, replacing / swapping it, when the dock is full. Null: not over the dock.
 * The icons sit packed and centred (empty slots hidden), so "between icons" is the only way in when there is room.
 */
internal fun HomeActivity.dockTarget(x: Float, y: Float, d: DragSt): Pair<Int, Int>? {
    if (!inView(dock, x, y) || d.kind != "app") return null
    val room = dockRoom ?: run { val m = model; val pkg = m?.let { taken(it, d)?.item?.pkg }
        (m != null && pkg != null && m.dock.drop(1).count { it.isNotEmpty() && it != pkg } < HomeLayout.DOCK - 1) }.also { dockRoom = it }
    if (!room) return dockSlot(x, y).takeIf { it >= 0 }?.let { it to -1 }
    val rl = IntArray(2); root.getLocationInWindow(rl); val l = IntArray(2)
    var k = 0
    for (v in dockViews) {
        if (v.visibility != View.VISIBLE) continue
        v.getLocationInWindow(l)
        if (x > l[0] - rl[0] + v.width / 2f) k++
    }
    return -1 to k.coerceAtLeast(1)   // never before the phone
}

/** Opens (k >= 0) or closes (-1) the gap in the dock after the first [k] shown icons; the layout transition slides them apart. */
internal fun HomeActivity.gapAt(k: Int) {
    if (k == dockGapK && (k < 0 || dockGap != null)) return
    dockGap?.let { dock.removeView(it) }; dockGap = null; dockGapK = k
    if (k < 0) return
    var idx = dock.childCount; var n = 0
    for (c in 0 until dock.childCount) { if (dock.getChildAt(c).visibility != View.VISIBLE) continue; if (n == k) { idx = c; break }; n++ }
    val h = dockViews.firstOrNull { it.visibility == View.VISIBLE && it.height > 0 }?.height ?: dp(64)
    val g = View(this).apply { background = fill(if (pal.dark) 0x26FFFFFF else 0x16000000, 18f) }
    dock.addView(g, idx, android.widget.LinearLayout.LayoutParams(0, h, 1f).apply { setMargins(dp(4), 0, dp(4), 0) })
    dockGap = g
}

internal fun HomeActivity.onDrag(e: DragEvent): Boolean {
    val d = drag ?: (e.localState as? DragSt) ?: return false
    if (folderDrag != null && folderDragEvt(e, d)) return true
    when (e.action) {
        DragEvent.ACTION_DRAG_STARTED -> return true
        DragEvent.ACTION_DRAG_LOCATION -> hover(e.x, e.y, d)
        DragEvent.ACTION_DRAG_EXITED -> clearHover()
        DragEvent.ACTION_DROP -> return drop(e.x, e.y, d)
        DragEvent.ACTION_DRAG_ENDED -> endDrag()
    }
    return true
}

internal fun HomeActivity.clearHover() { clearCell(); magnet(Float.NaN, Float.NaN) }

/** Resets the cell-level hover: folder target, the re-arrange preview, the tip, the cell highlight, dock slots. */
internal fun HomeActivity.clearCell(keepGap: Boolean = false, keepDock: Int = -1) {
    if (!keepGap) gapAt(-1)
    hov.folderArm?.let { main.removeCallbacks(it) }; hov.folderArm = null; hov.folderReady = false
    hov.swapArm?.let { main.removeCallbacks(it) }; hov.swapArm = null; hov.swapWant = null
    pageView()?.plateOff()
    hov.hoverId = null
    unswap()
    tip.visibility = View.GONE
    pageView()?.let { if (it.hl != null) { it.hl = null; it.invalidate() } }
    for ((i, v) in dockViews.withIndex()) if (i != keepDock && v.background != null) v.background = null
}

internal fun HomeActivity.unswap() {
    hov.swapId?.let { itemViews[it]?.animate()?.translationX(0f)?.translationY(0f)?.setDuration(Motion.MED)?.setInterpolator(Motion.STD)?.start() }
    hov.swapId = null
}

/**
 * The remove target follows the finger: within ~170 dp it leans toward it, grows and brightens (the "pull"); inside
 * the 64 dp zone it turns red (one tick). NaN resets it. Returns true inside the zone (= drop removes).
 */
internal fun HomeActivity.magnet(x: Float, y: Float): Boolean {
    val b = removeBtn ?: return false
    if (!b.isShown) return false
    val loc = IntArray(2); val rl = IntArray(2); b.getLocationInWindow(loc); root.getLocationInWindow(rl)
    val cx = loc[0] - rl[0] - b.translationX + b.width / 2f; val cy = loc[1] - rl[1] - b.translationY + b.height / 2f
    val dist = if (x.isNaN()) Float.MAX_VALUE else kotlin.math.hypot(x - cx, y - cy)
    val k = (1f - dist / dpf(170f)).coerceIn(0f, 1f)
    // the circle sits over row 0: it only counts once the finger is above the grid's top edge, else the top row is
    // unreachable (owner, Tâm 2026-12-15: the clock widget would not go back to the top)
    val above = pageView()?.let { cl -> val pl = IntArray(2); cl.getLocationInWindow(pl); y < maxOf(pl[1] - rl[1] + cl.gridTop() + dpf(16f), cy + dpf(8f)) } ?: true   // the circle itself always counts (Oppo: its centre sits just below the grid top)
    val hot = above && dist < dpf(64f)
    hov.removeNear = above && k > 0.35f
    b.translationX = if (k > 0f) (x - cx) * 0.3f * k else 0f
    b.translationY = if (k > 0f) (y - cy) * 0.3f * k else 0f
    val sc = if (hot) 1.3f else 1f + 0.2f * k
    b.scaleX = sc; b.scaleY = sc; b.alpha = if (hot) 1f else 0.5f + 0.4f * k
    if (hot != hov.removeHot) {
        hov.removeHot = hot
        b.background = fill(if (hot) pal.danger else pal.sheet)
        (b as ImageView).setImageDrawable(Ic.get(this, R.drawable.li_x, if (hot) pal.onDanger else pal.text, dp(24)))
        if (hot) b.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    }
    return hot
}

/** The finger is near the middle of [it]'s icon (not just passing over its edge). */
internal fun HomeActivity.nearCentre(it: HItem, x: Float, y: Float): Boolean {
    val v = itemViews[it.id] ?: return false
    val loc = IntArray(2); val rl = IntArray(2); v.getLocationInWindow(loc); root.getLocationInWindow(rl)
    // rest position (it may be sliding out of the way right now); the icon sits above the label
    val cx = loc[0] - rl[0] - v.translationX + v.width / 2f; val cy = loc[1] - rl[1] - v.translationY + v.height / 2f - v.height * 0.12f
    return kotlin.math.hypot(x - cx, y - cy) < v.width * 0.36f
}

internal fun HomeActivity.hover(x: Float, y: Float, d: DragSt) {
    val m = model ?: return
    // the remove target
    if (magnet(x, y) || hov.removeNear) { clearCell(); cancelFlip(); return }
    val dt = dockTarget(x, y, d)
    if (dt != null) {
        val (slot, k) = dt
        clearCell(keepGap = true, keepDock = slot); cancelFlip()
        gapAt(k)
        if (slot > 0 && dockViews[slot].background == null) dockViews[slot].background = fill(pal.card, 18f)   // once, not per drag event
        return
    }
    if (dockSlot(x, y) >= 0) { clearCell(); cancelFlip(); return }   // a widget / folder over the dock: no target
    // the screen edges flip pages (past the last page: a new empty one). 48 dp: with gesture navigation the system sends no
    // drag events in its back-gesture strip (~25 dp on a Poco), so the old 22 dp zone was nearly all dead: pushing to the edge
    // never flipped. Resting there keeps flipping (no events come while the finger is still, so it re-checks itself).
    val edge = dp(48)
    hov.hoverX = x; hov.hoverY = y
    if (x < edge || x > root.width - edge) {
        clearCell()
        if (flip == null) {
            val dir = if (x < edge) -1 else 1
            flip = Runnable {
                flip = null
                val target = pager.page + dir
                if (target < 1) return@Runnable
                if (target >= pager.childCount) {
                    if (tempPage || (m.pages.lastOrNull()?.isEmpty() == true)) return@Runnable
                    tempPage = true
                    // padPages() is frozen while dragging: give the new page the same chrome room as the others now, else its grid
                    // spans the whole screen (taller cells) until the drop re-renders it
                    val ref = pager.getChildAt(pager.page)
                    pager.addView(CellLayout(this, m.cols, m.rows).apply { page = m.pages.size; ref?.let { setPadding(it.paddingLeft, it.paddingTop, it.paddingRight, it.paddingBottom) } })
                    styleCells(); padPages(); buildDots()
                }
                pager.snapTo(target)
                main.postDelayed({ if (drag === d && flip == null) hover(hov.hoverX, hov.hoverY, d) }, 300)
            }.also { main.postDelayed(it, 400) }
        }
        return
    }
    // a little slack: a jitter just inside the edge does not restart the wait
    if (flip != null && (x < edge * 1.6f || x > root.width - edge * 1.6f)) return
    cancelFlip()
    val (pi, a, under) = cellAt(x, y, d) ?: run { clearCell(); return }
    val cl = pageView() ?: return
    // folder: only after the finger rests on the middle of an app / folder icon for HomeActivity.FOLDER_MS; passing over = move
    if (under != null && (d.kind == "app" || d.kind == HomeLayout.SHORTCUT) && (under.kind == "app" || under.kind == "folder" || under.kind == HomeLayout.SHORTCUT) && nearCentre(under, x, y)) {
        if (hov.hoverId == under.id) return
        clearCell()
        hov.hoverId = under.id
        val u = under
        hov.folderArm = Runnable {
            hov.folderArm = null
            if (hov.hoverId != u.id) return@Runnable
            hov.folderReady = true
            itemViews[u.id]?.let { v -> folderPlate(v); v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY) }
            val name = if (u.kind == "folder") folderName(u) else if (u.kind == HomeLayout.SHORTCUT) u.name.ifBlank { launcherApps()[u.pkg]?.label ?: "" } else launcherApps()[u.pkg]?.label ?: ""
            showTip(getString(if (u.kind == "folder") R.string.hm_f_drop_into else R.string.hm_f_drop_make, name))
        }.also { main.postDelayed(it, HomeActivity.FOLDER_MS) }
        return
    }
    if (hov.hoverId != null) clearCell()
    val t = taken(m, d) ?: return
    val w = minOf(d.w, m.cols); val h = minOf(d.h, m.rows)
    val free0 = HomeLayout.free(t.m.pages.getOrNull(pi) ?: emptyList(), m.cols, m.rows, a.first, a.second, w, h)
    val sw0 = if (free0) null else HomeLayout.swapSpot(t, pi, a.first, a.second)
    // taken cells, no swap: show the nearby free spot the drop will use (HomeLayout.dropNear)
    val near = if (free0 || sw0 != null) null else HomeLayout.nearFree(t, pi, a.first, a.second)
    val at = near ?: a
    val free = free0 || near != null
    val sw = if (near != null) null else sw0
    // re-arrange preview: the item in the way slides to where it will go
    if (sw?.first?.id != hov.swapId) {
        if (sw == null) { unswap(); hov.swapArm?.let { main.removeCallbacks(it) }; hov.swapArm = null; hov.swapWant = null }
        else if (hov.swapWant != sw.first.id) {
            // waits a moment: heading for an icon's middle (folder) passes its edge first, and must not shove it away
            hov.swapArm?.let { main.removeCallbacks(it) }
            hov.swapWant = sw.first.id
            hov.swapArm = Runnable {
                hov.swapArm = null
                if (drag !== d || hov.swapWant != sw.first.id) return@Runnable
                unswap()
                itemViews[sw.first.id]?.let { v ->
                    hov.swapId = sw.first.id
                    v.animate().translationX(((sw.second - sw.first.x) * cl.cellW()).toFloat()).translationY(((sw.third - sw.first.y) * cl.cellH()).toFloat())
                        .setDuration(Motion.SLOW).setInterpolator(Motion.STD).start()
                }
            }.also { main.postDelayed(it, HomeActivity.SWAP_MS) }
        }
    }
    val hl = intArrayOf(at.first, at.second, w, h); val ok = free || sw != null
    val wid = d.kind == "widget"
    if (!(cl.hl contentEquals hl) || cl.hlOk != ok || cl.hlWidget != wid) { cl.hl = hl; cl.hlOk = ok; cl.hlWidget = wid; cl.invalidate() }
}

internal fun HomeActivity.showTip(t: String) {
    tip.text = t; tip.setTextColor(pal.bg); tip.background = fill(pal.text); tip.visibility = View.VISIBLE
}

internal fun HomeActivity.cancelFlip() { flip?.let { main.removeCallbacks(it) }; flip = null }

internal fun HomeActivity.taken(m0: HomeModel, d: DragSt): HomeLayout.Taken? {
    val m = HomeLayout.withoutGhosts(m0, ghosts)
    return if (d.src != null) HomeLayout.take(m, d.src) else d.pkg?.let { HomeLayout.detach(m, it) }
}

internal fun HomeActivity.drop(x: Float, y: Float, d: DragSt): Boolean {
    cancelFlip()
    val m = model ?: return false
    val t = taken(m, d) ?: return false
    // another app's widget from the picker: remember the cell, bind it (system prompt the first time), then place it there
    if (d.src is Src.NewAppWidget) {
        val info = awDrag; awDrag = null
        hov.land = null
        val at = if (magnet(x, y) || dockSlot(x, y) >= 0) null else cellAt(x, y, d)?.takeIf { (pi, a, _) -> HomeLayout.dropMove(t, pi, a.first, a.second) != null }
        if (info != null && at != null) { aw.dropAt = Triple(at.first, at.second.first, at.second.second); main.post { awAdd(info) } }
        return true
    }
    val out: HomeModel? = when {
        magnet(x, y) -> if (d.src is Src.NewWidget || (d.pkg != null && d.pkg !in m.onHome())) m
            else HomeLayout.dropRemove(t).let { rm ->
                // a folder or another app's widget costs the kid a layout: ask like the edit-mode minus badge does
                if (t.item.kind == "folder" || (t.item.kind == "widget" && t.item.type == "app")) { askDropRemove(m, HomeLayout.keepGhosts(rm, m, ghosts), t.item); m } else rm
            }
        dockTarget(x, y, d) != null -> dockTarget(x, y, d)!!.let { (slot, k) -> if (slot >= 0) HomeLayout.dropDock(t, slot) else HomeLayout.insertDock(t, k) }
        dockSlot(x, y) >= 0 -> null
        else -> cellAt(x, y, d)?.let { (pi, a, under) ->
            if (hov.folderReady && under != null && under.id == hov.hoverId && (d.kind == "app" || d.kind == HomeLayout.SHORTCUT))
                HomeLayout.dropOnto(t, under.id, if (under.kind == "app" && t.item.kind == "app") autoName(under.pkg, t.item.pkg) else "")
                    // a full folder refuses the icon: say why instead of a silent spring back
                    ?: null.also { if (under.kind == "folder" && under.apps.size >= HomeLayout.FOLDER_MAX) toast(getString(R.string.hm_f_full)) }
            else HomeLayout.dropNear(t, pi, a.first, a.second)
        }
    }
    // the dragged item lands from where the finger let go: on its new cell, or back home (no room / same place)
    hov.land = if (hov.removeHot) null else Triple(d, x, y)
    if (out == null) return true   // no room there: it just springs home (the red cell already said so); true = our animation, not the system's
    if (out !== m) { val o = HomeLayout.keepGhosts(out, m, ghosts); if (o != m) { HomeFile.save(this, o); model = o; dropped = true } }
    return true
}


internal fun HomeActivity.askDropRemove(before: HomeModel, after: HomeModel, item: HItem) {
    val (title, body) = if (item.kind == "folder") getString(R.string.hm_e_rm_q, folderName(item)) to getString(R.string.hm_e_rm_folder, item.apps.size)
        else getString(R.string.hm_e_rm_widget_q) to getString(R.string.hm_e_rm_widget)
    main.post {
        Modal(this, u).show(R.drawable.li_circle_minus, Modal.Tone.WARN, title, body, ok = getString(R.string.hm_e_rm_ok), cancel = getString(R.string.cancel)) {
            if (model === before) update(after)   // the layout moved on meanwhile: nothing to remove any more
            true
        }
    }
}

/**
 * After the post-drop render: the item's real view starts where the finger let go and springs into its cell (the
 * system drag shadow is gone by then, so it reads as the same icon flying home). An app dropped into a folder: the
 * folder pops instead.
 */
internal fun HomeActivity.landNow() {
    val (d, x, y) = hov.land ?: return
    hov.land = null
    val m = model ?: return
    val pkg = d.pkg ?: d.src.let { (it as? Src.InFolder)?.pkg }
    val all = m.pages.flatten()
    var pop = false
    val v: View = d.id?.let { itemViews[it] }
        ?: all.firstOrNull { pkg != null && (it.kind == "app" || it.kind == HomeLayout.SHORTCUT) && HomeLayout.entryOf(it) == pkg }?.let { itemViews[it.id] }
        ?: all.firstOrNull { pkg != null && it.kind == "folder" && pkg in it.apps }?.let { pop = true; itemViews[it.id] }
        ?: m.dock.indexOf(pkg ?: "").takeIf { it > 0 }?.let { dockViews.getOrNull(it) }
        ?: return
    v.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
        override fun onPreDraw(): Boolean {
            if (v.viewTreeObserver.isAlive) v.viewTreeObserver.removeOnPreDrawListener(this)
            if (!v.isAttachedToWindow) return true
            if (pop) {
                v.scaleX = 1.18f; v.scaleY = 1.18f
                v.animate().scaleX(1f).scaleY(1f).setInterpolator(android.view.animation.OvershootInterpolator(3f)).setDuration(300).start()
                return true
            }
            val loc = IntArray(2); val rl = IntArray(2); v.getLocationInWindow(loc); root.getLocationInWindow(rl)
            v.translationX = x - (loc[0] - rl[0] + v.width / 2f); v.translationY = y - (loc[1] - rl[1] + v.height / 2f)
            v.scaleX = 1.06f; v.scaleY = 1.06f
            v.animate().translationX(0f).translationY(0f).scaleX(1f).scaleY(1f)
                .setInterpolator(android.view.animation.OvershootInterpolator(1.3f)).setDuration(340).start()
            return true
        }
    })
}

internal fun HomeActivity.noRoom(v: View?) {
    (v ?: pageView())?.let { ObjectAnimator.ofFloat(it, "translationX", 0f, dpf(10f), -dpf(10f), dpf(6f), -dpf(6f), 0f).setDuration(320).start() }
    toast(getString(R.string.hm_e_no_room))
}

/**
 * After a drop that changed the layout the old views stay as they are (dragged one hidden, the displaced one already
 * slid to its new cell) until the posted render swaps in the new layout: restoring them first flashed the old layout
 * for a frame. (The render is posted: rebuilding the pages inside the drag event dispatch is not safe.)
 */
internal fun HomeActivity.endDrag() {
    main.post { libraryBack() }
    if (drag == null) return
    if (!dropped && hov.land == null) drag?.view?.visibility = View.VISIBLE   // landing: the new render's view flies in
    drag = null
    cancelFlip()
    dock.layoutTransition = null; gapAt(-1); dockRoom = null
    if (dropped) hov.swapId = null
    dropped = false
    clearHover()
    bannerBox.visibility = View.VISIBLE
    // the drop bar goes now, not in the posted render: the posted libraryBack() runs first and its padPages() counted
    // the bar still on screen, so the whole grid dropped by its height for one frame (seen on the Poco)
    buildTopBar()
    key = ""
    main.post { reusePages = true; render(true); landNow() }
}

/** iOS: a dark rounded plate grows behind the icon the dragged app would make a folder with. */
internal fun HomeActivity.folderPlate(v: View) {
    val cl = pageView() ?: return
    val icon = (v as? android.view.ViewGroup)?.getChildAt(0) ?: v
    val a = IntArray(2); icon.getLocationInWindow(a); val b = IntArray(2); cl.getLocationInWindow(b)
    cl.plate(a[0] - b[0] - v.translationX + icon.width / 2f, a[1] - b[1] - v.translationY + icon.height / 2f, icon.width * 1.3f)
}

/** Where the dragged item hovers now: folder target, re-arrange preview, remove circle, landing. Was 11 loose vars on HomeActivity. */
internal class DragHover {
    var hoverX = 0f; var hoverY = 0f   // last drag hover point (edge flip repeats while the finger rests)
    var hoverId: String? = null        // folder target: the finger rested on its icon (see FOLDER_MS)
    var folderArm: Runnable? = null
    var folderReady = false
    var swapArm: Runnable? = null      // re-arrange preview waits SWAP_MS: passing over an icon toward its middle (folder) never shoves it
    var swapWant: String? = null
    var swapId: String? = null         // item sliding out of the way (preview of the re-arrange)
    var removeHot = false
    var removeNear = false             // heading for the remove circle: no cell highlight under it
    var land: Triple<DragSt, Float, Float>? = null
}
