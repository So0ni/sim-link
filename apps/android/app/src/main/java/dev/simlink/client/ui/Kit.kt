package dev.simlink.client.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.*
import androidx.core.graphics.PathParser
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.math.roundToInt

internal val paper = 0xffffffff.toInt()
internal val ink = 0xff172033.toInt()
internal val blue = 0xff0866e6.toInt()
internal val light = 0xffebf3ff.toInt()
internal val mist = 0xfff5f7fa.toInt()
internal val gray = 0xff586579.toInt()
internal val line = 0xffdfe5ed.toInt()
internal val attention = 0xfffff5e4.toInt()
internal val green = 0xff187344.toInt()
internal val red = 0xffbc2436.toInt()
internal val amber = 0xff885300.toInt()
internal val fill get() = ViewGroup.LayoutParams.MATCH_PARENT
internal val wrap get() = ViewGroup.LayoutParams.WRAP_CONTENT
internal val Context.scale get() = resources.displayMetrics.density
internal fun Context.dp(n: Int) = (n * scale).roundToInt()
internal fun Context.shape(color: Int, radius: Int = 18, border: Int? = null) = GradientDrawable().apply {
    cornerRadius = dp(radius).toFloat()
    setColor(color)
    if (border != null) setStroke(dp(1), border)
}
internal fun <T : View> T.pad(x: Int, y: Int = x): T = apply { setPadding(context.dp(x), context.dp(y), context.dp(x), context.dp(y)) }
internal fun <T : View> T.tap(color: Int = paper, radius: Int = 16, action: () -> Unit): T = apply {
    background = RippleDrawable(ColorStateList.valueOf(0x190866e6), context.shape(color, radius), null)
    minimumHeight = context.dp(48)
    setOnClickListener { action() }
}
private fun View.asButton() {
    accessibilityDelegate = object : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.className = "android.widget.Button"
        }
    }
}

internal fun View.asChoice(selected: Boolean, single: Boolean = true) {
    isSelected = selected
    accessibilityDelegate = object : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.className = if (single) "android.widget.RadioButton" else "android.widget.ToggleButton"
            info.isCheckable = true
            AccessibilityNodeInfoCompat.wrap(info).isChecked = selected
        }
    }
}

internal fun Context.inputSurface() = StateListDrawable().apply {
    addState(intArrayOf(android.R.attr.state_focused), shape(light, 15, blue))
    addState(intArrayOf(), shape(mist, 15))
}

internal fun Context.col() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
internal fun Context.row() = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
internal fun <T : View> LinearLayout.put(v: T, w: Int = if (orientation == LinearLayout.VERTICAL) fill else wrap, h: Int = wrap, weight: Float = 0f): T {
    addView(v, LinearLayout.LayoutParams(w, h, weight))
    return v
}
internal fun <T : View> LinearLayout.flex(v: T) = if (orientation == LinearLayout.VERTICAL) put(v, fill, 0, 1f) else put(v, 0, wrap, 1f)
internal fun LinearLayout.gap(n: Int) {
    val px = context.dp(n)
    put(Space(context), px, px)
}
internal fun LinearLayout.rule() = put(View(context).apply { setBackgroundColor(line) }, fill, 1)
internal fun Context.label(value: String, size: Int = 16, color: Int = ink, strong: Boolean = false, lines: Int = 0) = TextView(this).apply {
    text = value
    textSize = size.toFloat()
    setTextColor(color)
    if (strong) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    includeFontPadding = false
    if (lines > 0) {
        maxLines = lines
        ellipsize = TextUtils.TruncateAt.END
    }
    setLineSpacing(dp(2).toFloat(), 1f)
}
internal fun LinearLayout.valueRow(title: String, value: String, color: Int = ink) {
    val pair = put(context.row().pad(0, 12))
    pair.put(context.label(title, 14, gray))
    pair.gap(14)
    pair.flex(context.label(value, 15, color, true).apply { gravity = Gravity.END })
}

internal fun Context.action(title: String, primary: Boolean = false, color: Int = blue, onClick: () -> Unit) = label(title, 15, if (primary) paper else color, true).pad(16, 10).apply {
    gravity = Gravity.CENTER
    minimumWidth = dp(48)
    tap(
        if (primary) {
            color
        } else if (color == red) {
            0xfffff0f2.toInt()
        } else {
            light
        },
        16,
        onClick
    )
    asButton()
}
internal fun Context.field(name: String, hintText: String, value: String = "", type: Int = InputType.TYPE_CLASS_TEXT, change: (String) -> Unit = {}) = EditText(this).apply {
    tag = name
    contentDescription = name
    hint = hintText
    setHintTextColor(gray)
    setTextColor(ink)
    textSize = 16f
    isSingleLine = true
    inputType = type
    background = inputSurface()
    pad(14, 10)
    minimumHeight = dp(50)
    isSaveEnabled = false
    setText(value)
    setSelection(length())
    addTextChangedListener(object : TextWatcher {
        override fun afterTextChanged(s: Editable?) {
            if (error != null) error = null
            change(s.toString())
        }
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
    })
}

internal enum class Glyph(val path: String) {
    CHAT("M20 15C20 17 18 18 16 18H10L5 21V18C3 18 2 16 2 14V7C2 4 4 3 7 3H16C19 3 21 5 21 8V13Q21 14 20 15Z M7 9H16M7 13H13"),
    CALL("M7 3L10 8L8 11Q10 14 13 16L16 14L21 17Q21 22 16 21Q6 18 3 8Q2 3 7 3Z"),
    PHONE("M8 2H16Q19 2 19 5V19Q19 22 16 22H8Q5 22 5 19V5Q5 2 8 2Z M10 18H14"),
    OPTIONS("M3 6H10M14 6H21 M10 6A2 2 0 1 0 14 6A2 2 0 1 0 10 6 M3 13H5M9 13H21 M5 13A2 2 0 1 0 9 13A2 2 0 1 0 5 13 M3 20H14M18 20H21 M14 20A2 2 0 1 0 18 20A2 2 0 1 0 14 20"),
    SEARCH("M18 10A8 8 0 1 0 2 10A8 8 0 1 0 18 10M16 16L22 22"),
    PLUS("M12 5V19M5 12H19"),
    BACK("M20 12H4M11 5L4 12L11 19"),
    SEND("M12 20V4M5 11L12 4L19 11"),
    REFRESH("M3 12A9 9 0 1 0 6 5L3 8M3 3V8H8"),
    SIM("M5 8L11 2H17Q20 2 20 5V19Q20 22 17 22H7Q4 22 4 19V9Z M9 10H15V17H9Z"),
    CLOSE("M6 6L18 18M18 6L6 18"),
    COPY("M10 8H20V21H10Z M6 17H4V3H15V5"),
    NEXT("M9 6L15 12L9 18"),
    COMPOSE("M14 4H6Q3 4 3 7V18Q3 21 6 21H17Q20 21 20 18V11 M10 11L19 2L22 5L13 14L9 15Z"),
    OUTBOX("M3 11L21 3L13 21L11 13L3 11Z M11 13L21 3"),
    EYE("M2 12Q12 -2 22 12Q12 26 2 12Z M15 12A3 3 0 1 1 9 12A3 3 0 1 1 15 12"),
    HIDE("M3 3L21 21M2 12Q4 9 6 8 M10 5Q17 4 22 12L19 16 M2 12Q8 21 16 18M10 10A3 3 0 0 0 14 14"),
    BELL("M9 19Q12 24 15 19M4 17H20L18 13V10A6 6 0 0 0 6 10V13Z M12 2V4"),
    LOCK("M5 10H19V21H5Z M8 10V6A4 4 0 1 1 16 6V10M12 14V17")
}
internal fun Context.icon(glyph: Glyph, color: Int = blue, size: Int = 24) = GlyphView(this, glyph, color, size)

// Glyphs are created with a path in code, never inflated from XML.
@SuppressLint("ViewConstructor")
internal class GlyphView(context: Context, glyph: Glyph, color: Int, private val size: Int) : View(context) {
    private var path = PathParser.createPathFromPathData(glyph.path)
    fun setGlyph(glyph: Glyph) {
        path = PathParser.createPathFromPathData(glyph.path)
        invalidate()
    }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeWidth = 1.9f
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(resolveSize(context.dp(size), w), resolveSize(context.dp(size), h))
    override fun onDraw(canvas: Canvas) {
        val pixels = context.dp(size)
        val unit = pixels / 24f
        canvas.translate((width - pixels) / 2f, (height - pixels) / 2f)
        canvas.scale(unit, unit)
        canvas.drawPath(path, stroke)
    }
}
internal fun Context.iconButton(title: String, glyph: Glyph, primary: Boolean = false, fn: () -> Unit) = icon(glyph, if (primary) paper else blue).apply {
    contentDescription = title
    tooltipText = title
    tap(if (primary) blue else paper, 24, fn)
    asButton()
}
internal fun LinearLayout.button(title: String, glyph: Glyph, primary: Boolean = false, fn: () -> Unit) = put(context.iconButton(title, glyph, primary, fn), context.dp(48), context.dp(48))
internal fun Context.round(glyph: Glyph, color: Int = blue) = icon(glyph, color).apply { background = shape(if (color == red) 0xfffff0f2.toInt() else light, 24) }

internal fun time(at: Long, long: Boolean = false): String {
    if (at <= 0) return "暂无记录"
    val now = Calendar.getInstance()
    val day = Calendar.getInstance().apply { timeInMillis = at }
    val pattern = when {
        long -> "yyyy年M月d日 HH:mm"
        day.get(Calendar.YEAR) != now.get(Calendar.YEAR) -> "yyyy/M/d"
        day.get(Calendar.DAY_OF_YEAR) == now.get(Calendar.DAY_OF_YEAR) -> "HH:mm"
        else -> "M月d日"
    }
    return SimpleDateFormat(pattern, Locale.CHINA).format(day.time)
}
