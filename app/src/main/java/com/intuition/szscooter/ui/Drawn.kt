package com.intuition.szscooter.ui

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import com.intuition.szscooter.R
import com.intuition.szscooter.core.TracePoint
import kotlin.math.max
import kotlin.math.min

// Views that draw their values into fixed boxes: a new reading repaints the view, it never lays out the screen again.

/** A number with its unit, and what it is underneath. */
@SuppressLint("ViewConstructor")
class Stat(private val look: Look, label: Int, private val size: Float = 30f) : View(look.context) {
    private val label = look.str(label)
    private val number = look.paint(look.semibold, 1f, look.ink)
    private val unitPaint = look.paint(look.medium, 1f, look.ink2)
    private val labelPaint = look.paint(look.medium, 1f, look.ink2)
    private var value = ""
    private var unit = ""

    /** Three of these stand side by side: beyond this they would shrink unevenly to fit. */
    private val scaled = min(look.textScale, 1.1f)
    private val unitSize get() = look.dp(size * 0.53f * scaled)
    private val labelSize get() = look.dp(15f * look.textScale)
    val wantedHeight get() = (look.dp(size) * CAP * scaled + look.dp(8f) + labelSize * 1.2f).toInt()

    fun set(value: String, unit: String) {
        if (value == this.value && unit == this.unit) return
        this.value = value; this.unit = unit
        contentDescription = "$label $value $unit"
        invalidate()
    }

    override fun onMeasure(w: Int, h: Int) =
        setMeasuredDimension(getDefaultSize(look.dp(100), w), resolveSize(wantedHeight, h))

    override fun onDraw(canvas: Canvas) {
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        val gap = look.dp(4f)
        number.textSize = look.dp(size) * scaled
        unitPaint.textSize = unitSize
        var nw = number.measureText(value)
        var uw = if (unit.isEmpty()) 0f else unitPaint.measureText(unit) + gap
        val scale = min(1f, width / (nw + uw))
        if (scale < 1f) {
            number.textSize *= scale; unitPaint.textSize *= scale
            nw *= scale; uw *= scale
        }
        val top = (height - wantedHeight) / 2f
        val base = top + look.dp(size) * CAP * scaled
        val x = if (rtl) width - nw - uw else 0f
        canvas.drawText(value, x, base, number)
        if (unit.isNotEmpty()) canvas.drawText(unit, x + nw + gap * scale, base, unitPaint)
        val lw = labelPaint.fit(label, width.toFloat(), labelSize)
        canvas.drawText(label, if (rtl) width - lw else 0f, base + look.dp(8f) + labelSize * 0.88f, labelPaint)
    }
}

/** The road so far as a silhouette, in the colors of [CostScale]. In detail, bars under the road show what braking put back. */
@SuppressLint("ViewConstructor")
class ProfileView(private val look: Look, private val fmt: Fmt, private val detailed: Boolean) : View(look.context) {
    private val steps = CostScale.SHADES
    private val paths = Array(steps) { Path() }
    private val paints = Array(steps) { i -> Paint().apply { color = CostScale.color(i) } }
    private val back = Path()
    private val backPaint = Paint().apply { color = CostScale.REGEN }
    private val basePaint = Paint().apply { color = look.line }
    private val text = look.paint(look.medium, look.dp(14f * look.textScale), look.ink2)
    private var trace: List<TracePoint> = emptyList()
    private var drawnCount = -1
    private var drawnEnd = -1f
    private var highText = ""; private var highX = 0f; private var highY = 0f

    fun set(trace: List<TracePoint>) {
        val end = trace.lastOrNull()?.meters ?: 0f
        if (trace.size == drawnCount && end == drawnEnd) return
        this.trace = trace; drawnCount = trace.size; drawnEnd = end
        build(); invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) = build()

    private val textRoom get() = if (detailed) text.textSize * 1.5f else 0f
    private val backRoom get() = if (detailed && trace.any { (it.regenWh ?: 0f) > 0 }) look.dp(28f) else 0f
    private val ground get() = height - textRoom - backRoom

    private fun build() {
        paths.forEach { it.rewind() }; back.rewind()
        highText = ""
        if (trace.isEmpty() || width == 0) return
        val top = textRoom
        val bottom = ground - look.dp(1.5f)
        val total = max(trace.last().meters, if (detailed) 1f else 1000f)
        // Points without an altitude keep the last one known.
        val alt = FloatArray(trace.size)
        var last = trace.firstNotNullOfOrNull { it.altitudeM } ?: 0f
        for (i in trace.indices) {
            trace[i].altitudeM?.let { last = it }
            alt[i] = last
        }
        val low = alt.min(); val high = alt.max()
        // A flat road stays flat: small bumps are not blown up to the full height.
        val span = max(high - low, 25f)
        fun y(a: Float) = bottom - (0.24f + 0.76f * (a - low) / span) * (bottom - top)
        var x0 = 0f; var y0 = y(alt[0])
        for (i in trace.indices) {
            val x1 = trace[i].meters / total * width
            val y1 = y(alt[i])
            paths[CostScale.shade(trace[i].whPerKm)].run {
                // Half a pixel of overlap hides the seam between two slices.
                moveTo(x0, bottom); lineTo(x0, y0); lineTo(x1 + 0.6f, y1); lineTo(x1 + 0.6f, bottom); close()
            }
            val meters = trace[i].meters - if (i > 0) trace[i - 1].meters else 0f
            val gave = (trace[i].regenWh ?: 0f) / meters.coerceAtLeast(1f) * 1000
            if (detailed && gave > 0.5f) {
                val deep = (gave / -CostScale.LOW).coerceAtMost(1f) * (backRoom - look.dp(4f))
                back.addRect(x0, ground + look.dp(2f), x1 + 0.6f, ground + look.dp(2f) + deep, Path.Direction.CW)
            }
            x0 = x1; y0 = y1
        }
        if (detailed && trace.any { it.altitudeM != null }) {
            val hi = alt.indexOfFirst { it == high }
            highText = fmt.whole(high) + "\u2009" + look.str(R.string.unit_m)
            val hw = text.measureText(highText)
            highX = (trace[hi].meters / total * width - hw / 2).coerceIn(0f, width - hw)
            highY = y(high) - text.textSize * 0.45f
        }
    }

    override fun onDraw(canvas: Canvas) {
        for (i in 0 until steps) if (!paths[i].isEmpty) canvas.drawPath(paths[i], paints[i])
        canvas.drawPath(back, backPaint)
        val bottom = ground
        canvas.drawRect(0f, bottom - look.dp(1.5f), width.toFloat(), bottom, basePaint)
        if (!detailed || trace.isEmpty()) return
        canvas.drawText(highText, highX, highY, text)
        val base = height - text.textSize * 0.2f
        canvas.drawText(fmt.whole(0f), 0f, base, text)
        val end = fmt.one(trace.last().meters / 1000f) + "\u2009" + look.str(R.string.unit_km)
        canvas.drawText(end, width - text.measureText(end), base, text)
    }
}

fun mix(a: Int, b: Int, t: Float): Int {
    fun c(shift: Int) = ((a shr shift and 255) * (1 - t) + (b shr shift and 255) * t).toInt() shl shift
    return 0xFF000000.toInt() or c(16) or c(8) or c(0)
}

/** Every cell as a small bar, the weakest in yellow with its number. */
@SuppressLint("ViewConstructor")
class CellsView(private val look: Look, private val fmt: Fmt) : View(look.context) {
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
    private val axis = Paint().apply { color = look.line; alpha = 90 }
    private val small = look.paint(look.medium, look.dp(13f * look.textScale), look.ink2)
    private val marked = look.paint(look.semibold, look.dp(15f * look.textScale), look.warn)
    private var cells: List<Float> = emptyList()
    private var weakest = -1
    private var shown = ""
    private val r = RectF()

    fun set(cells: List<Float>, weakest: Int) {
        val key = cells.joinToString { fmt.fixed(it, 3) } + weakest
        if (key == shown) return
        shown = key; this.cells = cells; this.weakest = weakest
        contentDescription = cells.withIndex().joinToString { "${it.index + 1}: ${fmt.fixed(it.value, 3)} V" }
        invalidate()
    }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize(0, w), look.dp(150f * look.textScale).toInt())

    override fun onDraw(canvas: Canvas) {
        if (cells.isEmpty()) return
        val low = cells.min(); val high = cells.max()
        // The bars start well under the lowest cell; the scale beside them says so.
        val floor = kotlin.math.floor((min(low, high - 0.06f) - 0.02f) * 20f) / 20f
        val ceil = kotlin.math.ceil(high * 20f) / 20f
        val top = marked.textSize * 1.6f
        val bottom = height - small.textSize * 1.6f
        val topText = fmt.fixed(ceil, 2) + " V"; val lowText = fmt.fixed(floor, 2)
        val scaleW = small.measureText(topText) + look.dp(8f)
        val right = width - scaleW
        canvas.drawRect(0f, top, right, top + look.dp(1f), axis)
        canvas.drawRect(0f, bottom, right, bottom + look.dp(1f), axis)
        canvas.drawText(topText, right + look.dp(8f), top + small.textSize * 0.35f, small)
        canvas.drawText(lowText, right + look.dp(8f), bottom + small.textSize * 0.35f, small)
        val pitch = right / cells.size
        val w = min(pitch * 0.68f, look.dp(18f))
        for ((i, v) in cells.withIndex()) {
            val x = pitch * i + pitch / 2
            val y = bottom - (v - floor) / (ceil - floor) * (bottom - top)
            bar.color = if (i == weakest) look.warn else look.ink
            val rad = min(w / 3, look.dp(3f))
            r.set(x - w / 2, y, x + w / 2, bottom)
            canvas.drawRoundRect(r, rad, rad, bar)
            val base = height - small.textSize * 0.25f
            if (i == weakest) {
                val t = fmt.fixed(v, 3) + " V"; val tw = marked.measureText(t)
                canvas.drawText(t, (x - tw / 2).coerceIn(0f, right - tw), top - marked.textSize * 0.45f, marked)
                val n = "${i + 1}"
                canvas.drawText(n, x - marked.measureText(n) / 2, base, marked)
            } else if ((i == 0 || i == cells.lastIndex) && kotlin.math.abs(i - weakest) > 1) {
                val n = "${i + 1}"
                canvas.drawText(n, x - small.measureText(n) / 2, base, small)
            }
        }
    }
}

/** What the label promises as the outline, what the battery really holds as the fill. */
@SuppressLint("ViewConstructor")
class CapacityBar(private val look: Look) : View(look.context) {
    private val bar = BatteryBar(look)
    private val r = RectF()
    private var share = -1f
    private var error = 0f

    fun set(share: Float, error: Float) {
        if (kotlin.math.abs(share - this.share) < 0.002f && kotlin.math.abs(error - this.error) < 0.002f) return
        this.share = share; this.error = error; invalidate()
    }
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize(0, w), look.dp(26))
    override fun onDraw(canvas: Canvas) {
        r.set(0f, 0f, width.toFloat(), height.toFloat())
        // Capacity is no alarm: never coloured, whatever the share.
        bar.draw(canvas, r, share * 100f, error * 100f, dim = false, tint = look.ink)
    }
}
