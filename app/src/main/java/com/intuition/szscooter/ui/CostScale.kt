package com.intuition.szscooter.ui

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import com.intuition.szscooter.R
import kotlin.math.floor

/** One color for each Wh/km, the same on every ride, on the profile and on the map. Below zero is always green. */
object CostScale {
    const val LOW = -50f
    const val HIGH = 120f
    /** Wh/km per shade. */
    private const val STEP = 5f
    const val SHADES = ((HIGH - LOW) / STEP).toInt()
    /** The two stops at zero make the edge between taking and giving a sharp one. */
    val AT = floatArrayOf(LOW, 0f, 0f, 40f, 80f, HIGH)
    val COLORS = intArrayOf(0xFF00C853.toInt(), 0xFF7CF29C.toInt(), 0xFFFFFFFF.toInt(), 0xFFFFD21F.toInt(), 0xFFFF8A1F.toInt(), 0xFFFF3B30.toInt())
    val REGEN = COLORS[0]
    val TICKS = floatArrayOf(LOW, 0f, 40f, 80f, HIGH)

    fun shade(whPerKm: Float) = floor((whPerKm - LOW) / STEP).toInt().coerceIn(0, SHADES - 1)

    fun color(shade: Int): Int {
        val v = LOW + (shade + 0.5f) * STEP
        val i = if (v < 0) 0 else AT.indexOfLast { it <= v }.coerceIn(2, AT.size - 2)
        return mix(COLORS[i], COLORS[i + 1], (v - AT[i]) / (AT[i + 1] - AT[i]))
    }
}

/** The scale with its numbers. */
@SuppressLint("ViewConstructor")
class ScaleView(private val look: Look, private val fmt: Fmt) : View(look.context) {
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = look.paint(look.medium, look.dp(14f * look.textScale), look.ink2)
    private val unit = look.str(R.string.unit_wh_km)
    private val r = RectF()
    val wantedHeight get() = (look.dp(8f) + text.textSize * 1.45f).toInt()

    init { contentDescription = look.str(R.string.scale_spoken) }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize(0, w), resolveSize(wantedHeight, h))

    private val barWidth get() = width - text.measureText(unit) - look.dp(12f)
    private fun x(v: Float) = (v - CostScale.LOW) / (CostScale.HIGH - CostScale.LOW) * barWidth

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        if (w == 0) return
        val at = FloatArray(CostScale.AT.size) { (CostScale.AT[it] - CostScale.LOW) / (CostScale.HIGH - CostScale.LOW) }
        bar.shader = LinearGradient(0f, 0f, barWidth, 0f, CostScale.COLORS, at, Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        val thick = look.dp(8f)
        r.set(0f, 0f, barWidth, thick)
        canvas.drawRoundRect(r, thick / 2, thick / 2, bar)
        val base = height - text.textSize * 0.25f
        for (v in CostScale.TICKS) {
            val label = fmt.whole(v) + if (v == CostScale.HIGH) "+" else ""
            val w = text.measureText(label)
            canvas.drawText(label, (x(v) - w / 2).coerceIn(0f, barWidth - w), base, text)
        }
        canvas.drawText(unit, width - text.measureText(unit), base, text)
    }
}
