package dev.kidguard

import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import org.json.JSONObject

/**
 * Kid screen "Ghi chú nổi" (docs/protocol.md "Sticky notes"): every sticky note in one list. Own notes: new / edit / delete, text, colour,
 * a photo or video from the system picker; every note: show / hide on the screen. A parent's note: show / hide only.
 * Opened from the launcher menu, the Today notes card and the "..." menu of a floating note (extra `id` = edit that note, `new` = new note).
 * Works in the Home flavor too (no accessibility service: the notes then show in the launcher's Today page).
 */
class NoteActivity : Activity() {
    private lateinit var k: HomeKit
    private lateinit var pal: Palette
    private lateinit var u: Ui
    private lateinit var col: LinearLayout
    private fun dp(v: Int) = k.dp(v)

    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(Lang.wrap(base))
    override fun getResources(): android.content.res.Resources = Lang.res(baseContext) ?: super.getResources()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        val st = HomeFile.load(this)?.style ?: HStyle()
        val sys = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val dark = st.theme == "dark" || (st.theme == "auto" && sys)
        val preset = HomeStyle.preset(st.preset)
        pal = HomeStyle.palette(st.accent.ifEmpty { if (dark) preset.accentDark else preset.accentLight }, dark)
        k = HomeKit(this, pal); u = Ui(this, pal)
        window.statusBarColor = pal.bg; window.navigationBarColor = pal.bg
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = if (dark) 0 else (View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or if (Build.VERSION.SDK_INT >= 26) View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else 0)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(pal.bg) }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(8), dp(12), 0) }
        head.addView(ImageView(this).apply {
            setImageDrawable(Ic.get(this@NoteActivity, R.drawable.li_arrow_left, pal.text, dp(24))); val p = (dp(44) - dp(24)) / 2; setPadding(p, p, p, p)
            contentDescription = getString(R.string.hm_c_back); k.tap(this, -1f) { finish() }
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        head.addView(k.text(getString(R.string.sn_title), 22f, pal.text, true).apply { setPadding(dp(8), 0, 0, 0); maxLines = 1; ellipsize = TextUtils.TruncateAt.END },
            LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(head, LinearLayout.LayoutParams(-1, -2))
        root.addView(k.pill(getString(R.string.sn_new), R.drawable.li_plus, true) { edit(null) },
            LinearLayout.LayoutParams(-1, -2).apply { leftMargin = dp(16); rightMargin = dp(16); topMargin = dp(12) })
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(4), dp(16), dp(28)) }
        scroll.addView(col)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        render()
        // from a floating note's menu / the Today card
        if (b == null) {
            if (intent.getBooleanExtra("new", false)) edit(null)
            else intent.getStringExtra("id")?.let { id -> StickyNotes.load(this).firstOrNull { it.id == id && it.mine }?.let { edit(it) } }
        }
    }

    override fun onResume() { super.onResume(); render() }

    private fun poke() { Guard.poke(this) }
    private fun now() = System.currentTimeMillis()

    private fun accent(c: String): Int = Color.parseColor(when (c) {
        "pink" -> "#f472b6"; "blue" -> "#60a5fa"; "green" -> "#4ade80"; "purple" -> "#c084fc"; else -> "#facc15"
    })

    private fun render() {
        col.removeAllViews()
        if (Acc.running == null) col.addView(k.text(getString(R.string.sn_no_acc), 13f, pal.warnText).apply { setPadding(dp(4), dp(12), dp(4), dp(4)); includeFontPadding = true })
        val l = StickyNotes.load(this)
        if (l.isEmpty()) { col.addView(k.text(getString(R.string.sn_none), 14f, pal.sub).apply { setPadding(dp(4), dp(20), dp(4), 0) }); return }
        for (n in l) col.addView(row(n), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
    }

    private fun row(n: StickyNotes.Note): View {
        val card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = k.sheetCard(); setPadding(dp(14), dp(12), dp(14), dp(10)) }
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(View(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(accent(n.color)) } }, LinearLayout.LayoutParams(dp(14), dp(14)).apply { rightMargin = dp(10) })
        val preview = n.text.ifBlank { getString(if (n.mKind == "video") R.string.sn_vid else if (n.mKind == "img") R.string.sn_img else R.string.sn_title) }
        top.addView(k.text(preview, 15f, pal.text).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END; includeFontPadding = true }, LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(top, LinearLayout.LayoutParams(-1, -2))
        val sub = (if (n.mine) getString(R.string.sn_mine) else getString(R.string.sn_from, n.who.ifBlank { "·" })) +
            (if (n.mKind == "img") " · " + getString(R.string.sn_img) else if (n.mKind == "video") " · " + getString(R.string.sn_vid) else "")
        card.addView(k.text(sub, 12f, pal.sub).apply { setPadding(dp(24), dp(4), 0, 0) })
        val bottom = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(24), dp(6), 0, 0) }
        val sw = Switch(this).apply {
            text = getString(R.string.sn_shown); setTextColor(pal.text); textSize = 14f; isChecked = n.on
            thumbTintList = android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(pal.accentText, pal.sheet))
            trackTintList = android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(pal.accentText, pal.sub))
            setOnCheckedChangeListener { _, on ->
                StickyNotes.mutate(this@NoteActivity) { StickyNotes.patch(it, n.id, now()) { x -> x.copy(on = on, min = if (on) false else x.min) } }; poke()
            }
        }
        bottom.addView(sw, LinearLayout.LayoutParams(0, -2, 1f))
        if (n.mine) {
            bottom.addView(iconBtn(R.drawable.li_pencil, pal.text, getString(R.string.sn_edit)) { edit(n) })
            bottom.addView(iconBtn(R.drawable.li_trash_2, pal.dangerText, getString(R.string.sn_delete)) { confirmDelete(n) })
        }
        card.addView(bottom, LinearLayout.LayoutParams(-1, -2))
        return card
    }

    private fun iconBtn(res: Int, c: Int, cd: String, click: () -> Unit) = ImageView(this).apply {
        setImageDrawable(Ic.get(this@NoteActivity, res, c, dp(22))); scaleType = ImageView.ScaleType.CENTER; contentDescription = cd
        k.tap(this, 12f) { click() }
    }.also { it.layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)) }

    private fun confirmDelete(n: StickyNotes.Note) {
        Modal(this, u).show(R.drawable.li_trash_2, Modal.Tone.DANGER, getString(R.string.sn_delete), ok = getString(R.string.sn_m_del), cancel = getString(R.string.cancel)) {
            StickyNotes.mutate(this) { StickyNotes.del(it, n.id, "k") }
            if (n.mFid.isNotEmpty() && n.mKind != "web") StickyMedia.drop(this, n.mFid)
            poke(); render(); true
        }
    }

    // ---- editor ----
    private var edColor = "yellow"
    private var edMedia: Pair<String, String>? = null   // kind to stored file name of the media the editor will save
    private var edField: EditText? = null
    private var edMediaLabel: TextView? = null
    private var edDots = ArrayList<View>()
    private var edDlg: Dialog? = null
    private var edOrig = ""

    private fun edit(n: StickyNotes.Note?) {
        val md = Modal(this, u)
        edColor = n?.color ?: "yellow"; edOrig = n?.mFid.orEmpty()
        edMedia = n?.takeIf { it.mKind == "img" || it.mKind == "video" }?.let { it.mKind to it.mFid }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val f = EditText(this).apply {
            setText(n?.text ?: ""); hint = getString(R.string.sn_hint); setTextColor(u.text); setHintTextColor(u.sub); textSize = 16f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 4; maxLines = 9; gravity = Gravity.TOP or Gravity.START; filters = arrayOf(InputFilter.LengthFilter(StickyNotes.TEXT_MAX))
            background = u.shape(u.bg, 14, u.stroke, 1); setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        edField = f
        box.addView(f, LinearLayout.LayoutParams(-1, -2))
        box.addView(k.text(getString(R.string.sn_tick_list), 13f, pal.accentText, true).apply {
            setPadding(dp(4), dp(10), dp(4), dp(4)); k.tap(this, 10f) { f.append((if (f.text.isEmpty() || f.text.endsWith("\n")) "" else "\n") + "- [ ] "); f.setSelection(f.text.length) }
        }, LinearLayout.LayoutParams(-2, -2))
        val colors = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(10), 0, dp(6)) }
        edDots.clear()
        for (c in StickyNotes.COLORS) {
            val d = View(this).apply { contentDescription = c; k.tap(this, 20f) { edColor = c; paintDots() } }
            edDots += d; d.tag = c
            colors.addView(d, LinearLayout.LayoutParams(dp(38), dp(38)).apply { rightMargin = dp(8) })
        }
        paintDots()
        box.addView(colors, LinearLayout.LayoutParams(-1, -2))
        val mrow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        mrow.addView(k.text(getString(R.string.sn_img), 14f, pal.accentText, true).apply { Ic.lead(this, R.drawable.li_image_plus, pal.accentText); compoundDrawablePadding = dp(6); setPadding(dp(4), dp(8), dp(14), dp(8)); k.tap(this, 10f) { pick("image/*", 1) } })
        mrow.addView(k.text(getString(R.string.sn_vid), 14f, pal.accentText, true).apply { Ic.lead(this, R.drawable.li_video, pal.accentText); compoundDrawablePadding = dp(6); setPadding(dp(4), dp(8), dp(14), dp(8)); k.tap(this, 10f) { pick("video/*", 2) } })
        val lab = k.text("", 12f, pal.sub).apply { setPadding(dp(4), 0, 0, 0); k.tap(this, 10f) { edMedia?.let { m -> dropEdMedia(m, n) }; edMedia = null; paintMedia() } }
        edMediaLabel = lab
        mrow.addView(lab, LinearLayout.LayoutParams(0, -2, 1f))
        box.addView(mrow, LinearLayout.LayoutParams(-1, -2))
        paintMedia()
        val d = md.show(R.drawable.li_sticky_note, Modal.Tone.INFO, getString(if (n == null) R.string.sn_new else R.string.sn_edit), content = box,
            ok = getString(R.string.hm_t_save), cancel = getString(R.string.cancel), onCancel = { cleanupNewMedia(n) }) {
            val text = f.text.toString()
            if (text.isBlank() && edMedia == null) { md.setError(getString(R.string.sn_none)); return@show false }
            val o = JSONObject().put("text", text).put("color", edColor)
            val m = edMedia
            if (m == null) o.put("media", JSONObject.NULL) else o.put("media", JSONObject().put("kind", m.first).put("fid", m.second))
            if (n != null) o.put("id", n.id)
            // the old own file goes when it was replaced
            if (n != null && n.mFid.isNotEmpty() && n.mFid != m?.second && n.mKind != "web") StickyMedia.drop(this, n.mFid)
            var ok = true
            StickyNotes.mutate(this) { l ->
                val (r, id) = StickyNotes.set(l, o, "k", "", now()) { java.util.UUID.randomUUID().toString().replace("-", "").take(8) }
                if (id == null) ok = false
                r
            }
            if (!ok) { md.setError(getString(R.string.sn_full)); return@show false }
            poke(); render(); true
        }
        edDlg = d
        if (n == null) f.requestFocus()
    }

    private fun paintDots() { for (d in edDots) { val c = d.tag as String; d.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(accent(c)); setStroke(dp(if (c == edColor) 3 else 1), if (c == edColor) pal.text else pal.stroke) } } }

    private fun paintMedia() {
        val m = edMedia
        edMediaLabel?.text = if (m == null) "" else getString(if (m.first == "video") R.string.sn_vid else R.string.sn_img) + " ✕"
    }

    private fun dropEdMedia(m: Pair<String, String>, n: StickyNotes.Note?) { if (m.second != edOrig) StickyMedia.drop(this, m.second) }
    private fun cleanupNewMedia(n: StickyNotes.Note?) { edMedia?.let { dropEdMedia(it, n) }; edMedia = null }

    private fun pick(mime: String, code: Int) {
        runCatching { startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType(mime).addCategory(Intent.CATEGORY_OPENABLE), code) }
            .onFailure { Toasts.show(applicationContext, getString(R.string.files_no_app)) }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        val uri = data?.data ?: return
        if (res != RESULT_OK || (req != 1 && req != 2)) return
        val kind = if (req == 2) "video" else "img"
        val ext = if (kind == "video") "mp4" else "jpg"
        Thread {
            val name = StickyMedia.import(this, uri, ext)
            runOnUiThread {
                if (name == null) Toasts.show(applicationContext, getString(R.string.sn_media_big))
                else { edMedia?.let { old -> if (old.second != name && old.second != edOrig) StickyMedia.drop(this, old.second) }; edMedia = kind to name; paintMedia() }
            }
        }.start()
    }
}
