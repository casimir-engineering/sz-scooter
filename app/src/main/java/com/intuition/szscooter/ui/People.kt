package com.intuition.szscooter.ui

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ImageView
import android.widget.LinearLayout
import com.intuition.szscooter.R

/** One of the two large choices under "Who is riding?". */
@SuppressLint("ViewConstructor")
class PeopleButton(private val look: Look, people: Int) : LinearLayout(look.context) {
    private val figure = ImageView(look.context).apply {
        setImageResource(if (people == 1) R.drawable.ic_one_person else R.drawable.ic_two_people)
    }
    private val name = look.text(18f, look.semibold).apply { setText(if (people == 1) R.string.one_person else R.string.two_people) }
    private val range = look.text(24f, look.bold)
    private var chosen: Boolean? = null

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        minimumHeight = look.dp(112)
        setPadding(look.dp(8), look.dp(8), look.dp(8), look.dp(8))
        add(figure, width = LayoutParams.WRAP_CONTENT, height = look.dp(32))
        add(name, top = look.dp(6), width = LayoutParams.WRAP_CONTENT)
        add(range, top = look.dp(3), width = LayoutParams.WRAP_CONTENT)
        isClickable = true; isFocusable = true
    }

    fun set(chosen: Boolean, km: String?) {
        range.show(km != null)
        if (km != null) range.put(km)
        if (this.chosen == chosen) return
        this.chosen = chosen
        isSelected = chosen
        val fg = if (chosen) look.ground else look.ink
        figure.setColorFilter(fg)
        name.setTextColor(fg); range.setTextColor(fg)
        background = if (chosen) look.pressable(look.shape(14f, look.ink), look.ground)
                     else look.pressable(look.shape(14f, null, look.line), look.ink)
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = android.widget.RadioButton::class.java.name
        info.isCheckable = true; info.isChecked = chosen == true
    }
}

/** A small switch of two drawings, such as one figure or two while riding. */
@SuppressLint("ViewConstructor")
class IconSwitch(private val look: Look, icons: List<Int>, names: List<Int>, room: Int = 14, private val pick: (Int) -> Unit) : LinearLayout(look.context) {
    private var chosen = -1
    private val halves = icons.mapIndexed { i, icon ->
        ImageView(look.context).apply {
            setImageResource(icon)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(look.dp(6), look.dp(room), look.dp(6), look.dp(room))
            contentDescription = look.str(names[i])
            isClickable = true; isFocusable = true
            accessibilityDelegate = AsButton
            setOnClickListener { pick(i) }
        }
    }

    init {
        background = look.shape(14f, null, look.line)
        halves.forEach { addView(it, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)) }
    }

    fun set(chosen: Int) {
        if (chosen == this.chosen) return
        this.chosen = chosen
        halves.forEachIndexed { i, v ->
            val on = i == chosen
            v.isSelected = on
            v.setColorFilter(if (on) look.ground else look.ink)
            v.background = look.pressable(if (on) look.shape(14f, look.ink) else null, if (on) look.ground else look.ink)
        }
    }
}

/** Three bars for how near a found device is. */
@SuppressLint("ViewConstructor")
class SignalView(private val look: Look) : View(look.context) {
    private val on = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = look.ink }
    private val off = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = look.ink2; alpha = 90 }
    private val r = RectF()
    private var level = -1

    fun set(level: Int) {
        if (level == this.level) return
        this.level = level
        contentDescription = look.str(when (level) { 3 -> R.string.signal_near; 2 -> R.string.signal_mid; else -> R.string.signal_far })
        invalidate()
    }
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(look.dp(28), look.dp(24))
    override fun onDraw(canvas: Canvas) {
        val w = width / 3f
        for (i in 0..2) {
            r.set(i * w + look.dp(1.5f), height * (0.6f - 0.3f * i), (i + 1) * w - look.dp(1.5f), height.toFloat())
            canvas.drawRoundRect(r, look.dp(2f), look.dp(2f), if (i < level) on else off)
        }
    }
}
