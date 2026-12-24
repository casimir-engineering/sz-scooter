package com.intuition.szscooter.ui

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import com.intuition.szscooter.R

/** "Record everything" on the main screen. The whole row is the switch. */
@SuppressLint("ViewConstructor")
class RecordRow(private val look: Look, change: (Boolean) -> Unit) : LinearLayout(look.context) {
    private var on = false
    private val knob = object : View(look.context) {
        private val line = look.linePaint().apply { strokeWidth = look.dp(2f) }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val r = RectF()
        override fun onDraw(canvas: Canvas) {
            val i = line.strokeWidth / 2
            r.set(i, i, width - i, height - i)
            val radius = r.height() / 2
            fill.color = look.ink
            if (on) canvas.drawRoundRect(r, radius, radius, fill) else canvas.drawRoundRect(r, radius, radius, line)
            fill.color = if (on) look.ground else look.ink
            canvas.drawCircle(if (on) r.right - radius else r.left + radius, r.centerY(), radius - look.dp(if (on) 4f else 6f), fill)
        }
    }

    init {
        gravity = android.view.Gravity.CENTER_VERTICAL
        minimumHeight = look.dp(64)
        setPadding(0, look.dp(8), 0, look.dp(8))
        background = look.pressable(null, look.ink)
        add(look.column().apply {
            add(look.text(18f, look.semibold).apply { setText(R.string.record_everything) })
            add(look.text(16f, look.medium, look.ink2).apply { setText(R.string.record_everything_hint) }, top = look.dp(3))
        }, width = 0, weight = 1f)
        add(knob, width = look.dp(54), height = look.dp(32), start = look.dp(16))
        isClickable = true; isFocusable = true
        setOnClickListener { change(!on) }
    }

    fun set(on: Boolean) { if (on != this.on) { this.on = on; knob.invalidate() } }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = android.widget.Switch::class.java.name
        info.isCheckable = true; info.isChecked = on
    }
}

/** The mark on the riding sign: filled while recording, faint when not. The touch area is larger than what is drawn. */
@SuppressLint("ViewConstructor")
class RecordMark(private val look: Look, tap: () -> Unit) : View(look.context) {
    private var on = false
    private val word = look.str(R.string.rec)
    private val text = look.paint(look.semibold, look.dp(17f * look.textScale), look.ink2)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = look.linePaint().apply { color = look.ink2; strokeWidth = look.dp(2f) }
    private val r = RectF()
    private val dot = look.dp(5f)
    private val pad = look.dp(11f)
    private val pill = look.dp(30f)

    /** The drawn part; the rest up to 56 dp each way is only for the finger. */
    private val drawn = pad * 2 + dot * 2 + look.dp(6f) + text.measureText(word)
    val wantedWidth = maxOf(look.dp(56), (drawn + look.dp(16f)).toInt())
    val wantedHeight = look.dp(56)

    init {
        contentDescription = look.str(R.string.record_everything)
        isClickable = true; isFocusable = true
        setOnClickListener { tap() }
    }

    fun set(on: Boolean) { if (on != this.on) { this.on = on; invalidate() } }
    override fun drawableStateChanged() { super.drawableStateChanged(); alpha = if (isPressed) 0.6f else 1f }

    override fun onDraw(canvas: Canvas) {
        val left = (width - drawn) / 2; val y = height / 2f
        r.set(left, y - pill / 2, left + drawn, y + pill / 2)
        if (on) { fill.color = look.ink; canvas.drawRoundRect(r, pill / 2, pill / 2, fill) }
        val x = left + pad + dot
        if (on) { fill.color = look.ground; canvas.drawCircle(x, y, dot, fill) } else canvas.drawCircle(x, y, dot - look.dp(1f), ring)
        text.color = if (on) look.ground else look.ink2
        canvas.drawText(word, x + dot + look.dp(6f), y + text.textSize * CAP / 2, text)
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = android.widget.Switch::class.java.name
        info.isCheckable = true; info.isChecked = on
    }
}
