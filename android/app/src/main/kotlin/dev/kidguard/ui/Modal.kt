package dev.kidguard

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * App-styled dialogs for the child screen (instead of the system AlertDialog): a rounded card in the [Ui] palette,
 * a tinted icon badge, a title, a message, optional content and one or two big buttons. Follows light / dark.
 */
class Modal(private val act: Activity, private val u: Ui = Ui(act)) {
    enum class Tone { INFO, OK, WARN, DANGER }

    private fun color(t: Tone): Int = when (t) {
        Tone.OK -> u.tone(Ic.OK)
        Tone.WARN -> u.tone(Ic.WARN)
        Tone.DANGER -> u.danger
        Tone.INFO -> u.accent
    }
    private fun fill(t: Tone): Int = when (t) {
        Tone.DANGER -> Color.parseColor("#d70015")
        Tone.OK -> Color.parseColor("#1f7a34")      // white label >= 4.5:1
        Tone.WARN -> Color.parseColor("#b25000")
        Tone.INFO -> u.primary
    }

    /** Error line inside the card (e.g. "Sai PIN"); hidden until [setError]. */
    val error: TextView = u.label("", 14f, color(Tone.DANGER), true).apply { gravity = Gravity.CENTER; visibility = View.GONE }
    fun setError(t: String?) { error.text = t ?: ""; error.visibility = if (t.isNullOrBlank()) View.GONE else View.VISIBLE }

    /**
     * Shows the modal. [onOk] returns true to close it, false to keep it open (e.g. wrong PIN). [cancel] null = one button.
     */
    fun show(icon: Int?, tone: Tone, title: String, message: String? = null, content: View? = null,
             ok: String = "OK", cancel: String? = null, onCancel: () -> Unit = {}, onOk: () -> Boolean = { true }): Dialog {
        // every way out (Cancel, OK, tap outside, back, a caller's dismiss()) hides the keyboard first:
        // the launcher window does not hide an IME the dialog opened (SOFT_INPUT_STATE_VISIBLE below)
        val d = object : Dialog(act) {
            override fun dismiss() {
                runCatching {
                    val v = currentFocus ?: window?.decorView
                    if (v != null) act.getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.hideSoftInputFromWindow(v.windowToken, 0)
                }
                super.dismiss()
            }
        }
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val c = color(tone)
        val box = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            background = u.shape(u.card, 24, u.stroke, 1)
            setPadding(u.dp(24), u.dp(24), u.dp(24), u.dp(20))
        }
        // everything above the buttons scrolls (big system font, keyboard, small screens); the buttons stay pinned below
        val top = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        val scroll = android.widget.ScrollView(act).apply { isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS; addView(top) }
        if (icon != null) {
            top.addView(ImageView(act).apply {
                background = u.shape(Color.argb(if (u.dark) 55 else 30, Color.red(c), Color.green(c), Color.blue(c)), 32)
                setImageDrawable(Ic.get(act, icon, c, u.dp(30))); scaleType = ImageView.ScaleType.CENTER
            }, LinearLayout.LayoutParams(u.dp(64), u.dp(64)).apply { bottomMargin = u.dp(14) })
        }
        top.addView(u.label(title, 20f, u.text, true).apply { gravity = Gravity.CENTER })
        if (!message.isNullOrBlank()) top.addView(u.label(message, 15f, u.sub).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.15f) },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = u.dp(8) })
        if (content != null) {
            // a caller's ScrollView is unwrapped: the one scroll above handles it
            val v = if (content is android.widget.ScrollView && content.childCount == 1) content.getChildAt(0).also { content.removeView(it) } else content
            top.addView(v, LinearLayout.LayoutParams(-1, -2).apply { topMargin = u.dp(16) })
        }
        top.addView(error, LinearLayout.LayoutParams(-1, -2).apply { topMargin = u.dp(10) })
        box.addView(scroll, LinearLayout.LayoutParams(-1, -2, 1f))   // weight + wrap: shrinks only when the card would not fit

        // not baseline-aligned: a 2-line label would otherwise be pushed down and clipped; MATCH_PARENT = equal heights
        val row = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }
        fun place(b: Button, first: Boolean) = row.addView(b, LinearLayout.LayoutParams(0, -1, 1f).apply { if (!first) marginStart = u.dp(10) })
        if (cancel != null) place(u.button(cancel, null, false) { d.dismiss(); onCancel() }, true)
        val okBtn = u.button(ok, null, true) { if (onOk()) d.dismiss() }.apply {
            background = RippleDrawable(ColorStateList.valueOf(Color.argb(60, 255, 255, 255)), u.shape(fill(tone), 12), null)
        }
        place(okBtn, cancel == null)
        box.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = u.dp(20) })

        d.setContentView(android.widget.FrameLayout(act).apply { setPadding(0, u.dp(24), 0, u.dp(24)); addView(box, android.widget.FrameLayout.LayoutParams(-1, -2)) })
        d.setCanceledOnTouchOutside(cancel != null)
        d.setOnCancelListener { onCancel() }
        d.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val w = act.resources.displayMetrics.widthPixels
            setLayout(minOf(w - u.dp(32), u.dp(420)), WindowManager.LayoutParams.WRAP_CONTENT)
            setDimAmount(0.55f); addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            if (content is EditText || (content as? LinearLayout)?.let { l -> (0 until l.childCount).any { l.getChildAt(it) is EditText } } == true)
                setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        if (act.isFinishing || act.isDestroyed) return d
        runCatching { d.show() }.onFailure { return d }
        box.alpha = 0f; box.scaleX = 0.92f; box.scaleY = 0.92f
        Motion.enter(box)
        return d
    }

    /** Rounded text field in the palette. */
    fun field(hint: String, max: Int, pin: Boolean = false): EditText = EditText(act).apply {
        this.hint = if (pin) "• • • •" else hint; filters = arrayOf(InputFilter.LengthFilter(max))
        setTextColor(u.text); setHintTextColor(u.sub); textSize = if (pin) 24f else 16f
        if (pin) { maxLines = 1; setAutoSizeTextTypeUniformWithConfiguration(15, 24, 1, android.util.TypedValue.COMPLEX_UNIT_SP) }
        if (pin) { inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD; gravity = Gravity.CENTER; letterSpacing = 0.3f }
        else inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        imeOptions = EditorInfo.IME_ACTION_DONE
        background = u.shape(u.bg, 14, u.stroke, 1)
        setPadding(u.dp(14), u.dp(12), u.dp(14), u.dp(12))
    }

    /** Segmented choice (e.g. 15 / 30 / 60 phút). [selected] reads the current index. */
    class Choice(val view: LinearLayout, private val get: () -> Int) { val selected get() = get() }

    fun choice(items: List<String>, start: Int = 0, vertical: Boolean = false): Choice {
        var sel = start
        val row = LinearLayout(act).apply { orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL; isBaselineAligned = false }
        val views = ArrayList<TextView>()
        fun paint() = views.forEachIndexed { i, v ->
            val on = i == sel
            v.background = u.shape(if (on) u.tint else u.bg, 14, if (on) u.primary else u.stroke, if (on) 2 else 1)
            v.setTextColor(if (on) u.accent else u.text)
        }
        items.forEachIndexed { i, t ->
            val v = TextView(act).apply {
                text = t; textSize = 16f; gravity = Gravity.CENTER; setTypeface(typeface, Typeface.BOLD)
                minHeight = u.dp(50); isClickable = true; isFocusable = true
                setOnClickListener { sel = i; paint() }
            }
            views += v
            if (vertical) row.addView(v, LinearLayout.LayoutParams(-1, -2).apply { if (i > 0) topMargin = u.dp(8) })
            else row.addView(v, LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > 0) marginStart = u.dp(8) })
        }
        paint()
        return Choice(row) { sel }
    }
}
