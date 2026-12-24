package com.intuition.szscooter.ui

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import com.intuition.szscooter.R

/**
 * One color for each power of the battery, the same on every ride, on the profile and on the map. Every step of the
 * scale is as wide as the next, so gentle braking and gentle riding get as much of it as the extremes.
 */
object PowerScale {
    /** Watts; below 0 the battery is charged. The two at zero make the edge between taking and giving a sharp one. */
    private val AT = floatArrayOf(-1600f, -800f, -400f, -200f, 0f, 0f, 500f, 1000f, 2000f, 4000f)
    val COLORS = intArrayOf(
        0xFF3DE0FF.toInt(), 0xFF00D6B4.toInt(), 0xFF14D65A.toInt(), 0xFF7BEB62.toInt(), 0xFFC9FA9E.toInt(),
        0xFFFFFFFF.toInt(), 0xFFFFEB8A.toInt(), 0xFFFFC400.toInt(), 0xFFFF7A1A.toInt(), 0xFFFF2D2D.toInt(),
    )
    private const val ZERO = 4
    private const val PARTS = 8
    private const val FINE = 8
    const val SHADES = PARTS * FINE
    val TICKS = AT.filterIndexed { i, _ -> i != ZERO }

    /** 0 to 1 along the scale. */
    fun at(watts: Float): Float {
        if (watts <= AT.first()) return 0f
        if (watts >= AT.last()) return 1f
        val i = if (watts < 0) AT.indexOfLast { it <= watts } else AT.indexOfLast { it <= watts }.coerceAtLeast(ZERO + 1)
        val part = if (i > ZERO) i - 1 else i
        return (part + (watts - AT[i]) / (AT[i + 1] - AT[i])) / PARTS
    }

    /** Where each of [COLORS] stands along the scale. */
    val STOPS = FloatArray(COLORS.size) { (if (it > ZERO) it - 1 else it) / PARTS.toFloat() }

    fun shade(watts: Float) = (at(watts) * SHADES).toInt().coerceAtMost(SHADES - 1).let { if (watts < 0) minOf(it, ZERO * FINE - 1) else it }

    fun color(shade: Int): Int {
        val part = shade / FINE
        val i = if (part >= ZERO) part + 1 else part
        return mix(COLORS[i], COLORS[i + 1], (shade % FINE + 0.5f) / FINE)
    }
}

/** The scale with its numbers. */
@SuppressLint("ViewConstructor")
class ScaleView(private val look: Look, private val fmt: Fmt) : View(look.context) {
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = look.paint(look.medium, look.dp(14f * look.textScale), look.ink2)
    private val unit = look.str(R.string.unit_kw)
    private val r = RectF()
    val wantedHeight get() = (look.dp(8f) + text.textSize * 1.45f).toInt()

    init { contentDescription = look.str(R.string.scale_spoken) }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize(0, w), resolveSize(wantedHeight, h))

    private val barWidth get() = width - text.measureText(unit) - look.dp(12f)

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        if (w == 0) return
        bar.shader = LinearGradient(0f, 0f, barWidth, 0f, PowerScale.COLORS, PowerScale.STOPS, Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        val thick = look.dp(8f)
        r.set(0f, 0f, barWidth, thick)
        canvas.drawRoundRect(r, thick / 2, thick / 2, bar)
        val base = height - text.textSize * 0.25f
        // With large text not every number fits: the ends and the zero go first.
        val taken = ArrayList<ClosedFloatingPointRange<Float>>()
        for (v in PowerScale.TICKS.sortedBy { if (it == 0f || it == PowerScale.TICKS.first() || it == PowerScale.TICKS.last()) 0 else 1 }) {
            val kw = v / 1000
            val label = (if (kw == kw.toInt().toFloat()) fmt.whole(kw) else fmt.fixed(kw, 1)) + if (v == PowerScale.TICKS.last()) "+" else ""
            val w = text.measureText(label)
            val x = (PowerScale.at(v) * barWidth - w / 2).coerceIn(0f, barWidth - w)
            if (taken.any { x < it.endInclusive + look.dp(4f) && x + w > it.start - look.dp(4f) }) continue
            taken += x..x + w
            canvas.drawText(label, x, base, text)
        }
        canvas.drawText(unit, width - text.measureText(unit), base, text)
    }
}
