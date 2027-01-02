package dev.simlink.gateway.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.View
import android.widget.*
import dev.simlink.gateway.R
import dev.simlink.gateway.sync.QueueCounts

/** Shared native components. Colors are generated from design/tokens/tokens.json. */
class GatewayStyle(private val context: Context) {
    val blue = context.getColor(R.color.design_primary)
    val ink = context.getColor(R.color.design_textPrimary)
    val muted = context.getColor(R.color.design_textSecondary)
    val danger = context.getColor(R.color.design_dangerText)
    val border = context.getColor(R.color.design_borderSubtle)
    val selected = context.getColor(R.color.design_surfaceSelected)
    val subtle = context.getColor(R.color.design_surfaceSubtle)
    val warningText = context.getColor(R.color.design_warningText)
    val success = context.getColor(R.color.design_successText)
    val warning = context.getColor(R.color.design_warningSurface)
    fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()
    fun shape(color: Int, radius: Int = 12, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        stroke?.let { setStroke(dp(1), it) }
    }
    fun label(value: String, size: Float = 16f, color: Int = ink, bold: Boolean = false) = TextView(context).apply {
        text = value
        textSize = size
        setTextColor(color)
        setPadding(0, dp(4), 0, dp(4))
        setLineSpacing(dp(4).toFloat(), 1f)
        if (bold) typeface = Typeface.create(Typeface.SANS_SERIF, 600, false)
    }
    fun heading(title: String) = label(title, 30f, bold = true).apply {
        isAccessibilityHeading = true
        setTypeface(typeface, Typeface.BOLD)
    }
    fun brand() = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(
            icon(R.drawable.ic_sim_card, Color.WHITE).apply {
                background = shape(blue, 8)
                setPadding(dp(4), dp(4), dp(4), dp(4))
            },
            LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginEnd = dp(10) }
        )
        addView(label("SIMLink Gateway", 16f, ink, true))
    }
    internal fun queueSummary(counts: QueueCounts) = LinearLayout(context).apply {
        setPadding(0, dp(12), 0, dp(8))
        fun metric(name: String, count: Int, tone: Int = ink) {
            addView(
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    contentDescription = "$name $count"
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                    val number = label(count.toString(), 22f, tone, true)
                    number.gravity = Gravity.CENTER
                    number.setPadding(0, 0, 0, 0)
                    addView(number)
                    val caption = label(name, 14f, muted)
                    caption.gravity = Gravity.CENTER
                    caption.setPadding(0, dp(2), 0, 0)
                    addView(caption)
                },
                LinearLayout.LayoutParams(0, -2, 1f)
            )
        }
        metric("待同步", counts.pending)
        metric("需处理", counts.blocked, if (counts.blocked > 0) warningText else ink)
        metric("已同步", counts.done)
    }
    fun statusHeading(resource: Int, title: String, attention: Boolean = false) = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(
            icon(resource, if (attention) warningText else blue),
            LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(10) }
        )
        addView(
            label(title, 20f, if (attention) warningText else ink, true).apply {
                isAccessibilityHeading = true
            },
            LinearLayout.LayoutParams(0, -2, 1f)
        )
    }
    fun action(value: String, primary: Boolean = false, destructive: Boolean = false, block: () -> Unit) = Button(context).apply {
        text = value
        textSize = 16f
        isAllCaps = false
        minHeight = dp(48)
        setPadding(dp(16), dp(12), dp(16), dp(12))
        stateListAnimator = null
        setTextColor(
            ColorStateList(
                arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
                intArrayOf(
                    muted,
                    if (primary) {
                        Color.WHITE
                    } else if (destructive) {
                        danger
                    } else {
                        blue
                    }
                )
            )
        )
        background = StateListDrawable().apply {
            addState(intArrayOf(-android.R.attr.state_enabled), shape(context.getColor(R.color.design_disabledSurface)))
            val fill = if (primary) blue else Color.WHITE
            val stroke = if (primary) null else context.getColor(R.color.design_borderControl)
            addState(intArrayOf(), RippleDrawable(ColorStateList.valueOf(0x220866E6), shape(fill, 12, stroke), null))
        }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(12)
            bottomMargin = dp(4)
        }
        setOnClickListener { block() }
    }
    fun panel(color: Int = subtle) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(16), dp(20), dp(16))
        background = shape(color, 16)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(16)
            bottomMargin = dp(8)
        }
    }
    fun divider() = View(context).apply {
        setBackgroundColor(border)
        layoutParams = LinearLayout.LayoutParams(-1, dp(1))
    }
    fun icon(resource: Int, color: Int = muted) = ImageView(context).apply {
        setImageResource(resource)
        imageTintList = ColorStateList.valueOf(color)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    fun section(title: String) = label(title, 18f, bold = true).apply {
        isAccessibilityHeading = true
        setPadding(0, dp(20), 0, dp(4))
    }
    fun row(resource: Int, title: String, detail: String, block: (() -> Unit)? = null) = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(64)
        setPadding(0, dp(10), 0, dp(10))
        addView(
            icon(resource, if (block == null) muted else blue).apply {
                background = shape(if (block == null) subtle else selected, 12)
                setPadding(dp(8), dp(8), dp(8), dp(8))
            },
            LinearLayout.LayoutParams(dp(38), dp(38)).apply { marginEnd = dp(12) }
        )
        addView(
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(label(title, 16f, bold = true).apply { setPadding(0, 0, 0, 0) })
                if (detail.isNotEmpty()) addView(label(detail, 14f, muted).apply { setPadding(0, dp(4), 0, 0) })
            },
            LinearLayout.LayoutParams(0, -2, 1f)
        )
        if (block != null) {
            addView(icon(R.drawable.ic_chevron_right), LinearLayout.LayoutParams(dp(24), dp(24)))
            background = RippleDrawable(ColorStateList.valueOf(selected), null, shape(Color.WHITE, 0))
            isFocusable = true
            setOnClickListener { block() }
        }
    }
    fun toggle(title: String, checked: Boolean, enabled: Boolean, block: () -> Unit) = Switch(context).apply {
        text = title
        textSize = 16f
        minHeight = dp(48)
        setTextColor(if (enabled) ink else muted)
        isChecked = checked
        isEnabled = enabled
        switchPadding = dp(12)
        setOnCheckedChangeListener { button, next ->
            // Both dragging the thumb and tapping the row must pass the same consent check.
            if (next != checked) {
                button.isChecked = checked
                block()
            }
        }
    }
    fun decorateField(field: EditText) = field.apply {
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), shape(Color.WHITE, 12, blue).apply { setStroke(dp(2), blue) })
            addState(intArrayOf(), shape(Color.WHITE, 12, context.getColor(R.color.design_borderControl)))
        }
        setPadding(dp(14), dp(12), dp(14), dp(12))
        minHeight = dp(52)
        setTextColor(ink)
        setHintTextColor(muted)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) }
    }
    fun filter(options: List<String>, current: String, select: (String) -> Unit) = RadioGroup(context).apply {
        orientation = LinearLayout.HORIZONTAL
        background = shape(subtle, 14)
        setPadding(dp(4), dp(4), dp(4), dp(4))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(12)
            bottomMargin = dp(8)
        }
        options.forEach { option ->
            val item = RadioButton(context).apply {
                id = View.generateViewId()
                text = option
                textSize = 14f
                buttonDrawable = null
                gravity = Gravity.CENTER
                minHeight = dp(48)
                isChecked = current == option
                setTextColor(if (isChecked) blue else muted)
                background = if (isChecked) shape(Color.WHITE, 10) else shape(Color.TRANSPARENT, 10)
                setOnClickListener { if (option != current) select(option) }
            }
            addView(item, RadioGroup.LayoutParams(0, -2, 1f))
        }
    }
    fun navigation(name: String, resource: Int, active: Boolean, block: () -> Unit) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        minimumHeight = dp(64)
        setPadding(dp(4), dp(8), dp(4), dp(8))
        isFocusable = true
        isSelected = active
        contentDescription = name
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        addView(
            icon(resource, if (active) blue else muted).apply {
                if (active) background = shape(selected, 16)
                setPadding(dp(16), dp(4), dp(16), dp(4))
            },
            LinearLayout.LayoutParams(dp(56), dp(32))
        )
        addView(
            label(name, 13f, if (active) blue else muted, active).apply {
                gravity = Gravity.CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
        )
        background = RippleDrawable(ColorStateList.valueOf(selected), null, shape(Color.WHITE, 0))
        setOnClickListener { block() }
    }
}
