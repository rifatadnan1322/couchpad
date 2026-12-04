package com.couchpad.app

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView

/** Small helpers so the screens can be built in code with one consistent dark look. */
object C {
    val BG = Color.parseColor("#101217")
    val PANEL = Color.parseColor("#1b1e26")
    val PANEL2 = Color.parseColor("#252935")
    val LINE = Color.parseColor("#343a4a")
    val TEXT = Color.parseColor("#eef0f5")
    val MUTED = Color.parseColor("#9aa2b4")
    val ACCENT = Color.parseColor("#4f8cff")
    val DANGER = Color.parseColor("#ff5d5d")
    val OK = Color.parseColor("#3ccf6e")
    val WARN = Color.parseColor("#f2b632")
}

fun Context.dp(v: Float): Int = (v * resources.displayMetrics.density + 0.5f).toInt()
fun Context.dp(v: Int): Int = dp(v.toFloat())

fun rounded(color: Int, radius: Float, strokeColor: Int? = null, strokeWidth: Int = 0) = GradientDrawable().apply {
    setColor(color); cornerRadius = radius
    if (strokeColor != null) setStroke(strokeWidth, strokeColor)
}

fun Context.panel(): GradientDrawable = rounded(C.PANEL, dp(16).toFloat(), C.LINE, dp(1))

fun Context.label(text: String, sizeSp: Float = 14f, color: Int = C.TEXT, bold: Boolean = false) = TextView(this).apply {
    this.text = text
    setTextColor(color)
    setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
    if (bold) typeface = Typeface.DEFAULT_BOLD
}

fun Context.heading(text: String) = label(text.uppercase(), 12f, C.MUTED, true).apply {
    letterSpacing = 0.08f
    setPadding(0, dp(10), 0, dp(2))
}

/** Flat button. style: "primary" | "ghost" | "danger" | "" */
fun Context.button(text: String, style: String = "", onClick: (View) -> Unit) = Button(this).apply {
    this.text = text
    isAllCaps = false
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
    minHeight = 0; minimumHeight = 0; minWidth = 0; minimumWidth = 0
    stateListAnimator = null
    setPadding(dp(14), dp(9), dp(14), dp(9))
    val r = dp(10).toFloat()
    when (style) {
        "primary" -> { background = rounded(C.ACCENT, r); setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD }
        "ghost" -> { background = rounded(Color.TRANSPARENT, r, C.LINE, dp(1)); setTextColor(C.TEXT) }
        "danger" -> { background = rounded(Color.TRANSPARENT, r, (C.DANGER and 0x00FFFFFF) or 0x80000000.toInt(), dp(1)); setTextColor(C.DANGER) }
        else -> { background = rounded(C.PANEL2, r, C.LINE, dp(1)); setTextColor(C.TEXT) }
    }
    setOnClickListener(onClick)
}

fun Context.input(hint: String, value: String = "", maxLen: Int = 40, type: Int = InputType.TYPE_CLASS_TEXT) = EditText(this).apply {
    this.hint = hint
    setText(value)
    setTextColor(C.TEXT); setHintTextColor(C.MUTED)
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
    inputType = type
    isSingleLine = true
    filters = arrayOf(android.text.InputFilter.LengthFilter(maxLen))
    background = rounded(C.PANEL2, dp(10).toFloat(), C.LINE, dp(1))
    setPadding(dp(12), dp(10), dp(12), dp(10))
}

fun Context.vbox(gapDp: Int = 10, padDp: Int = 0) = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    setPadding(dp(padDp), dp(padDp), dp(padDp), dp(padDp))
    showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
    dividerDrawable = GradientDrawable().apply { setSize(1, dp(gapDp)); setColor(Color.TRANSPARENT) }
}

fun Context.hbox(gapDp: Int = 8) = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
    dividerDrawable = GradientDrawable().apply { setSize(dp(gapDp), 1); setColor(Color.TRANSPARENT) }
}

/** Labelled slider over [min, max] with a live value text. */
fun Context.slider(title: String, min: Float, max: Float, value: Float, format: (Float) -> String, onChange: (Float) -> Unit): View {
    val box = vbox(2)
    val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    val t = label(title, 13f, C.MUTED)
    val v = label(format(value), 13f, C.TEXT)
    head.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    head.addView(v)
    val steps = 100
    val sb = SeekBar(this).apply {
        this.max = steps
        progress = (((value - min) / (max - min)) * steps).toInt().coerceIn(0, steps)
        progressTintList = ColorStateList.valueOf(C.ACCENT); thumbTintList = ColorStateList.valueOf(C.ACCENT)
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                val f = min + (max - min) * p / steps
                v.text = format(f)
                if (fromUser) onChange(f)
            }
            override fun onStartTrackingTouch(s: SeekBar) {}
            override fun onStopTrackingTouch(s: SeekBar) {}
        })
    }
    box.addView(head); box.addView(sb)
    return box
}

fun Context.toggle(title: String, checked: Boolean, onChange: (Boolean) -> Unit) = Switch(this).apply {
    text = title
    isChecked = checked
    setTextColor(C.TEXT)
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
    thumbTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(C.ACCENT, C.MUTED))
    trackTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf((C.ACCENT and 0x00FFFFFF) or 0x80000000.toInt(), C.LINE))
    setOnCheckedChangeListener { _, c -> onChange(c) }
}

fun pct(f: Float) = "${(f * 100).toInt()}%"
