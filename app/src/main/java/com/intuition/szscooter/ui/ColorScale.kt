package com.intuition.szscooter.ui

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import com.intuition.szscooter.R
import com.intuition.szscooter.Vehicle
import com.intuition.szscooter.core.TracePoint
import com.intuition.szscooter.core.ride.Slope

/**
 * What the colors of a road stand for, the same on every ride, on the profile and on the map. Every step of the scale is
 * as wide as the next, so gentle stretches get as much of it as the extremes.
 * A value that stands twice in [at] makes the edge there a sharp one.
 */
class ColorScale(
    private val at: FloatArray, val colors: IntArray, val unit: Int, val spoken: Int, private val per: Float,
    /** One value for each stretch of a ride. */
    val values: (List<TracePoint>) -> FloatArray,
) {
    /** On which step each value stands. */
    private val step = IntArray(at.size).also { for (i in 1 until at.size) it[i] = it[i - 1] + if (at[i] == at[i - 1]) 0 else 1 }
    private val parts = step.last()
    private val lower = IntArray(parts) { step.lastIndexOf(it) }
    val shades = parts * FINE
    val ticks = at.distinct()
    /** Where each of [colors] stands along the scale, 0 to 1. */
    val stops = FloatArray(at.size) { step[it] / parts.toFloat() }

    private fun part(v: Float) = lower.indexOfLast { at[it] <= v }.coerceAtLeast(0)
    private fun along(v: Float): Float { val p = part(v); val i = lower[p]; return p + ((v - at[i]) / (at[i + 1] - at[i])).coerceIn(0f, 1f) }

    /** 0 to 1 along the scale. */
    fun place(v: Float) = along(v) / parts

    fun shade(v: Float): Int { val p = part(v); return p * FINE + ((along(v) - p) * FINE).toInt().coerceAtMost(FINE - 1) }

    fun color(shade: Int): Int { val i = lower[shade / FINE]; return mix(colors[i], colors[i + 1], (shade % FINE + 0.5f) / FINE) }

    fun label(fmt: Fmt, tick: Float) = (tick / per).let { if (it == it.toInt().toFloat()) fmt.whole(it) else fmt.fixed(it, 1) } + if (tick == at.last()) "+" else ""

    companion object {
        private const val FINE = 8

        /** Watts; below 0 the battery is charged. */
        val POWER = ColorScale(
            floatArrayOf(-1600f, -800f, -400f, -200f, 0f, 0f, 500f, 1000f, 2000f, 4000f),
            intArrayOf(0xFF3DE0FF.toInt(), 0xFF00D6B4.toInt(), 0xFF14D65A.toInt(), 0xFF7BEB62.toInt(), 0xFFC9FA9E.toInt(),
                0xFFFFFFFF.toInt(), 0xFFFFEB8A.toInt(), 0xFFFFC400.toInt(), 0xFFFF7A1A.toInt(), 0xFFFF2D2D.toInt()),
            R.string.unit_kw, R.string.scale_spoken, 1000f) { trace -> FloatArray(trace.size) { trace[it].power } }

        /** Percent; below 0 the road goes down. */
        val SLOPE = ColorScale(
            floatArrayOf(-10f, -6f, -3f, 0f, 3f, 6f, 10f, 15f),
            intArrayOf(0xFF3DE0FF.toInt(), 0xFF00D6A0.toInt(), 0xFF6BE66A.toInt(), 0xFFFFFFFF.toInt(),
                0xFFFFE04A.toInt(), 0xFFFFB000.toInt(), 0xFFFF7A1A.toInt(), 0xFFFF2D2D.toInt()),
            R.string.unit_percent, R.string.slope_spoken, 1f, Slope::along)

        fun of(vehicle: Vehicle) = if (vehicle == Vehicle.BICYCLE) SLOPE else POWER
    }
}

/** The scale with its numbers. */
@SuppressLint("ViewConstructor")
class ScaleView(private val look: Look, private val fmt: Fmt, private val scale: ColorScale) : View(look.context) {
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = look.paint(look.medium, look.dp(14f * look.textScale), look.ink2)
    private val unit = look.str(scale.unit)
    private val r = RectF()
    val wantedHeight get() = (look.dp(8f) + text.textSize * 1.45f).toInt()

    init { contentDescription = look.str(scale.spoken) }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize(0, w), resolveSize(wantedHeight, h))

    private val barWidth get() = width - text.measureText(unit) - look.dp(12f)

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        if (w == 0) return
        bar.shader = LinearGradient(0f, 0f, barWidth, 0f, scale.colors, scale.stops, Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        val thick = look.dp(8f)
        r.set(0f, 0f, barWidth, thick)
        canvas.drawRoundRect(r, thick / 2, thick / 2, bar)
        val base = height - text.textSize * 0.25f
        // With large text not every number fits: the ends and the zero go first.
        val taken = ArrayList<ClosedFloatingPointRange<Float>>()
        for (v in scale.ticks.sortedBy { if (it == 0f || it == scale.ticks.first() || it == scale.ticks.last()) 0 else 1 }) {
            val label = scale.label(fmt, v)
            val w = text.measureText(label)
            val x = (scale.place(v) * barWidth - w / 2).coerceIn(0f, barWidth - w)
            if (taken.any { x < it.endInclusive + look.dp(4f) && x + w > it.start - look.dp(4f) }) continue
            taken += x..x + w
            canvas.drawText(label, x, base, text)
        }
        canvas.drawText(unit, width - text.measureText(unit), base, text)
    }
}
