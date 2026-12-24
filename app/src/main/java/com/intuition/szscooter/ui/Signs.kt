package com.intuition.szscooter.ui

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextUtils
import android.view.View
import android.widget.FrameLayout
import com.intuition.szscooter.GpsState
import com.intuition.szscooter.LinkState
import com.intuition.szscooter.LiveState
import com.intuition.szscooter.R
import com.intuition.szscooter.Vehicle
import kotlin.math.min

/** What the three signs (parked, riding, floating) read from the live state, already as text. */
class Reading(look: Look, fmt: Fmt, s: LiveState) {
    val electric = s.vehicle == Vehicle.SCOOTER
    val riding = s.engine.ride != null
    val connected = s.link == LinkState.CONNECTED
    val cutOff = connected && Words.hasCutOff(s.engine.sample)
    val percent: Float? = s.engine.battery?.percent
    val error: Float = s.engine.battery?.percentError ?: 0f
    val percentText = percent?.let { fmt.whole(it.coerceIn(0f, 100f)) } ?: DASH
    val rangeText = s.engine.range?.let { fmt.range(it.km) } ?: DASH
    val rangeBefore = look.str(if ((s.engine.battery?.learned ?: 0f) < 0.8f) R.string.range_before_about else R.string.range_before)
    val rangeAfter = look.str(R.string.range_after)
    val km = look.str(R.string.unit_km)
    val speedText = s.engine.speedKmh?.takeIf { s.gps == GpsState.OK }?.let { fmt.whole(it) } ?: DASH
    /** Small beside the speed: the whole battery, and the cell that ends the ride first. */
    private val volts = s.volts?.takeIf { connected }
    val packText = volts?.let { look.str(R.string.volts_value, fmt.fixed(it.pack, 1)) }.orEmpty()
    val lowestText = volts?.lowest?.let { look.str(R.string.ride_lowest, fmt.fixed(it, 2)) }.orEmpty()
    // What the floating window shows of a bicycle ride instead of a battery.
    val distanceText = if (electric) "" else fmt.one(s.engine.ride?.km ?: 0f)
    val duration = if (electric) "" to "" else fmt.duration(s.engine.ride?.totalSeconds ?: 0)

    /** Everything that is drawn; equal keys mean there is nothing to repaint. */
    val key = "$riding|$connected|$cutOff|$percentText|${percent?.times(2)?.toInt()}|${error.toInt()}|$rangeText|$rangeBefore|$speedText|$packText|$lowestText|$distanceText|$duration"

    companion object { const val DASH = "–" }
}

private const val DIM = 0x73

/** Battery and range, large, as on a distance sign. */
@SuppressLint("ViewConstructor")
class ParkedReadout(private val look: Look) : View(look.context) {
    private var reading: Reading? = null
    private val big = look.paint(look.bold, 1f, look.ink).apply { fontFeatureSettings = null }
    private val sign = look.paint(look.semibold, 1f, look.ink2)
    private val number = look.paint(look.bold, 1f, look.ink)
    private val words = look.paint(look.medium, 1f, look.ink2)
    private val bar = BatteryBar(look)
    private val box = RectF()

    fun set(r: Reading) {
        val old = reading
        reading = r
        if (old?.key == r.key) return
        contentDescription = "${r.percentText} %, ${r.rangeBefore} ${r.rangeText} ${r.rangeAfter}"
        invalidate()
    }

    /** Vertical centre of the percentage, for the floating window to grow out of. */
    val focusY get() = height * 0.32f

    override fun onDraw(canvas: Canvas) {
        val r = reading ?: return
        val w = width.toFloat(); val h = height.toFloat()
        val dim = if (r.connected) 255 else DIM
        val barH = min(look.dp(30f), h * 0.13f)
        val rangeSize = min(look.dp(58f), h * 0.25f)
        var gap = h * 0.095f
        // "100 %" has to fit; anything shorter keeps the same size.
        big.textSize = min((h - barH - rangeSize * CAP - gap * 2) / CAP, look.dp(200f))
        sign.textSize = big.textSize * 0.42f
        val widest = big.measureText("100") + sign.measureText("%") + look.dp(6f)
        if (widest > w) { big.textSize *= w / widest; sign.textSize *= w / widest }
        // Room to spare goes between the three lines, not around them.
        val spare = h - big.textSize * CAP - barH - rangeSize * CAP - gap * 2
        gap += spare * 0.22f
        val content = big.textSize * CAP + gap + barH + gap + rangeSize * CAP
        val base = (h - content) * 0.4f + big.textSize * CAP

        big.color = r.percent?.let { bar.color(it) } ?: look.ink; big.alpha = dim
        sign.alpha = dim
        canvas.drawText(r.percentText, 0f, base, big)
        canvas.drawText("%", big.measureText(r.percentText) + look.dp(6f), base, sign)

        box.set(0f, base + gap, w, base + gap + barH)
        bar.draw(canvas, box, r.percent, r.error, !r.connected, look.dp(2f))

        number.textSize = rangeSize; words.textSize = look.dp(24f * min(look.textScale, 1.15f))
        val space = look.dp(9f)
        val before = if (r.rangeBefore.isEmpty()) 0f else words.measureText(r.rangeBefore) + space
        val all = before + number.measureText(r.rangeText) + space + words.measureText(r.rangeAfter)
        if (all > w) { number.textSize *= w / all; words.textSize *= w / all }
        number.alpha = dim; words.alpha = dim
        val y = box.bottom + gap + rangeSize * CAP
        var x = 0f
        if (r.rangeBefore.isNotEmpty()) { canvas.drawText(r.rangeBefore, x, y, words); x += words.measureText(r.rangeBefore) + space }
        canvas.drawText(r.rangeText, x, y, number); x += number.measureText(r.rangeText) + space
        canvas.drawText(r.rangeAfter, x, y, words)
    }
}

/** The sign's white line around whatever stands on it. */
@SuppressLint("ViewConstructor")
open class SignFrame(private val look: Look) : FrameLayout(look.context) {
    private val paint = look.linePaint().apply { strokeWidth = look.dp(2f) }
    private val r = RectF()
    init { setWillNotDraw(false) }
    override fun onDraw(canvas: Canvas) {
        val i = paint.strokeWidth / 2
        r.set(i, i, width - i, height - i)
        look.signLine(canvas, r, look.dp(22f), paint)
    }
}

/** The riding sign: speed above everything, then battery and range. One slot on top for what is wrong. */
@SuppressLint("ViewConstructor")
class RideSign(private val look: Look, private val electric: Boolean) : View(look.context) {
    enum class Tone { NONE, QUIET, WARN, STOP }

    private var reading: Reading? = null
    private var notice = ""; private var detail = ""; private var tone = Tone.NONE
    private var noticeLayout: StaticLayout? = null
    private var detailLayout: StaticLayout? = null

    private val linePaint = look.linePaint().apply { strokeWidth = look.dp(2f) }
    private val speed = look.paint(look.bold, 1f, look.ink)
    private val unit = look.paint(look.medium, 1f, look.ink2)
    private val number = look.paint(look.bold, 1f, look.ink)
    private val numberUnit = look.paint(look.medium, 1f, look.ink2)
    private val packPaint = look.paint(look.semibold, 1f, look.ink)
    private val lowestPaint = look.paint(look.medium, 1f, look.ink2)
    private val noticePaint = look.paint(look.semibold, look.dp(17f * look.textScale), look.ink2)
    private val detailPaint = look.paint(look.medium, look.dp(15f * look.textScale), look.onAlert)
    private val band = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bar = BatteryBar(look)
    private val r = RectF()

    fun set(reading: Reading) {
        val old = this.reading
        this.reading = reading
        if (old?.key == reading.key) return
        val say = "${reading.speedText} ${look.str(R.string.unit_kmh)}" +
            if (electric) ", ${reading.percentText} %, ${reading.rangeText} ${reading.km}, ${reading.packText}, ${reading.lowestText}" else ""
        contentDescription = if (notice.isEmpty()) say else "$notice $detail. $say"
        invalidate()
    }

    fun notice(text: String, detail: String, tone: Tone) {
        if (text == notice && detail == this.detail && tone == this.tone) return
        notice = text; this.detail = detail; this.tone = tone
        layoutNotice(); invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) = layoutNotice()

    private val slot get() = min(look.dp(70f) * (0.5f + look.textScale / 2), height * 0.2f)
    private val margin get() = look.dp(10f)

    private fun layoutNotice() {
        noticeLayout = null; detailLayout = null
        if (tone == Tone.NONE || width == 0) return
        noticePaint.color = if (tone == Tone.QUIET) look.ink2 else look.onAlert
        val w = (width - margin * 2 - look.dp(24f)).toInt().coerceAtLeast(1)
        fun lay(t: String, p: android.text.TextPaint, lines: Int) = StaticLayout.Builder.obtain(t, 0, t.length, p, w)
            .setAlignment(Layout.Alignment.ALIGN_CENTER).setIncludePad(false).setMaxLines(lines)
            .setEllipsize(TextUtils.TruncateAt.END).build()
        noticePaint.textSize = look.dp((if (detail.isEmpty()) 19f else 20f) * look.textScale)
        noticeLayout = lay(notice, noticePaint, if (detail.isEmpty()) 2 else 1)
        if (detail.isEmpty()) return
        detailPaint.textSize = look.dp(15f * look.textScale)
        // The reason has to be readable whole: shrink it a little before cutting it.
        while (lay(detail, detailPaint, 9).lineCount > 2 && detailPaint.textSize > look.dp(12f)) detailPaint.textSize *= 0.94f
        detailLayout = lay(detail, detailPaint, 2)
    }

    /** Middle of the "km/h" line, for what stands beside it. */
    val unitY: Float get() {
        val room = Room()
        speed.textSize = room.size
        val widest = speed.measureText("88")
        val capH = room.size * CAP * min(1f, (width - look.dp(40f)) / widest)
        return room.top + (room.tall - capH) / 2 + capH + room.unitGap + room.unitSize * CAP / 2
    }

    /** What is left for the speed and its unit between the notice and the battery row. */
    private inner class Room {
        private val h = height.toFloat()
        val rowSize = if (electric) min(look.dp(58f), h * 0.19f) else 0f
        val rowBase = if (!electric) h - look.dp(20f) else h - look.dp(20f) - min(look.dp(26f), h * 0.075f) - look.dp(16f).coerceAtMost(h * 0.045f)
        // Upright the slot stays free, so a notice moves nothing. Sideways height is scarce: the speed takes it until needed.
        val top = if (width > height && tone == Tone.NONE) look.dp(24f) else margin + slot + look.dp(8f)
        val unitSize = min(look.dp(26f), h * 0.075f)
        val unitGap = unitSize * 0.55f
        val tall = rowBase - rowSize * CAP - h * 0.055f - top - unitSize * CAP - unitGap
        val size = min(tall / CAP, look.dp(270f))
    }

    /** Where the floating window grows out of: a 16:9 piece around the speed. */
    var focusY = 0f; private set

    override fun onDraw(canvas: Canvas) {
        val s = reading ?: return
        val w = width.toFloat(); val h = height.toFloat()
        val i = linePaint.strokeWidth / 2
        r.set(i, i, w - i, h - i)
        look.signLine(canvas, r, look.dp(22f), linePaint)

        val pad = look.dp(20f)
        val slot = slot
        if (tone != Tone.NONE) {
            r.set(margin, margin, w - margin, margin + slot)
            if (tone != Tone.QUIET) {
                band.color = if (tone == Tone.STOP) look.stop else look.warn
                canvas.drawRoundRect(r, look.dp(14f), look.dp(14f), band)
            }
            val a = noticeLayout; val b = detailLayout
            if (a != null) {
                val gap = if (b != null) look.dp(2f) else 0f
                val total = a.height + gap + (b?.height ?: 0)
                canvas.save()
                canvas.translate(margin + look.dp(12f), r.centerY() - total / 2)
                a.draw(canvas)
                if (b != null) { canvas.translate(0f, a.height + gap); b.draw(canvas) }
                canvas.restore()
            }
        }

        if (electric) drawBattery(canvas, s, w, h, pad)
        val room = Room()

        // The speed takes all that is left.
        speed.textSize = room.size
        val widest = speed.measureText("88")
        if (widest > w - pad * 2) speed.textSize *= (w - pad * 2) / widest
        val actual = speed.measureText(s.speedText)
        if (actual > w - pad * 2) speed.textSize *= (w - pad * 2) / actual
        val capH = speed.textSize * CAP
        val top = room.top + (room.tall - capH) / 2
        focusY = top + capH / 2
        speed.alpha = if (s.speedText == Reading.DASH) DIM else 255
        canvas.drawText(s.speedText, (w - speed.measureText(s.speedText)) / 2, top + capH, speed)
        unit.textSize = room.unitSize
        val kmh = look.str(R.string.unit_kmh)
        canvas.drawText(kmh, (w - unit.measureText(kmh)) / 2, top + capH + room.unitGap + room.unitSize * CAP, unit)
        if (s.packText.isNotEmpty()) drawVolts(canvas, s, w - pad, top + capH + room.unitGap + room.unitSize * CAP / 2, w / 2 - pad - unit.measureText(kmh) / 2 - look.dp(14f))
    }

    /** Two small lines beside "km/h", ending at [right] around [middle]. */
    private fun drawVolts(canvas: Canvas, s: Reading, right: Float, middle: Float, wide: Float) {
        val size = look.dp(15f * min(look.textScale, 1.15f))
        val w1 = packPaint.fit(s.packText, wide, size * 1.15f)
        val w2 = lowestPaint.fit(s.lowestText, wide, size)
        if (s.lowestText.isEmpty()) return canvas.drawText(s.packText, right - w1, middle + packPaint.textSize * CAP / 2, packPaint)
        canvas.drawText(s.packText, right - w1, middle - look.dp(4f), packPaint)
        canvas.drawText(s.lowestText, right - w2, middle + look.dp(4f) + lowestPaint.textSize * CAP, lowestPaint)
    }

    private fun drawBattery(canvas: Canvas, s: Reading, w: Float, h: Float, pad: Float) {
        val room = Room()
        val barH = min(look.dp(26f), h * 0.075f)
        r.set(pad, h - pad - barH, w - pad, h - pad)
        bar.draw(canvas, r, s.percent, s.error, !s.connected, look.dp(2f))
        val rowSize = room.rowSize; val rowBase = room.rowBase
        val dim = if (s.connected) 255 else DIM
        numberUnit.textSize = rowSize * 0.46f; number.textSize = rowSize
        number.color = s.percent?.let { bar.color(it) } ?: look.ink
        number.alpha = dim; numberUnit.alpha = dim
        val gap = look.dp(5f)
        val total = number.measureText(s.percentText + s.rangeText) + numberUnit.measureText("%" + s.km) + gap * 2 + pad
        if (total > w - pad * 2) { val f = (w - pad * 2) / total; number.textSize *= f; numberUnit.textSize *= f }
        canvas.drawText(s.percentText, pad, rowBase, number)
        canvas.drawText("%", pad + number.measureText(s.percentText) + gap, rowBase, numberUnit)
        number.color = look.ink; number.alpha = dim
        val kmX = w - pad - numberUnit.measureText(s.km)
        canvas.drawText(s.km, kmX, rowBase, numberUnit)
        canvas.drawText(s.rangeText, kmX - gap - number.measureText(s.rangeText), rowBase, number)
    }
}

/** The floating window. Everything is sized from the window itself. */
@SuppressLint("ViewConstructor")
class FloatView(private val look: Look) : View(look.context) {
    private var reading: Reading? = null
    private val linePaint = look.linePaint()
    private val main = look.paint(look.bold, 1f, look.ink)
    private val side = look.paint(look.bold, 1f, look.ink)
    private val unit = look.paint(look.medium, 1f, look.ink2)
    private val alert = look.paint(look.semibold, 1f, look.onAlert)
    private val band = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bar = BatteryBar(look)
    private val r = RectF()

    init { setBackgroundColor(look.ground) }

    fun set(reading: Reading) {
        val old = this.reading
        this.reading = reading
        if (old?.key != reading.key) invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val s = reading ?: return
        val w = width.toFloat(); val h = height.toFloat()
        val inset = h * 0.035f
        linePaint.strokeWidth = (h * 0.012f).coerceAtLeast(look.dp(1f))
        r.set(inset, inset, w - inset, h - inset)
        look.signLine(canvas, r, h * 0.11f, linePaint)

        val pad = h * 0.13f
        val barH = h * 0.125f
        r.set(pad, h - pad - barH, w - pad, h - pad)
        val dim = if (s.connected || !s.electric) 255 else DIM
        if (s.cutOff) {
            r.top -= barH * 0.75f
            band.color = look.stop
            canvas.drawRoundRect(r, h * 0.05f, h * 0.05f, band)
            val t = look.str(R.string.cut_off_short)
            val tw = alert.fit(t, r.width() - h * 0.08f, h * 0.15f)
            canvas.drawText(t, r.centerX() - tw / 2, r.centerY() + alert.textSize * CAP / 2, alert)
        } else if (!s.electric) r.top = r.bottom + h * 0.02f
        else bar.draw(canvas, r, s.percent, s.error, !s.connected, (h * 0.012f).coerceAtLeast(look.dp(1f)))

        val top = pad; val bottom = r.top - h * 0.09f
        val room = bottom - top
        val split = w * 0.55f
        val percentColor = s.percent?.let { bar.color(it) } ?: look.ink

        // Left: the speed, or parked, the battery.
        val left = if (s.riding) s.speedText else s.percentText
        val leftUnit = if (s.riding) "" else "%"
        main.color = if (s.riding) look.ink else percentColor
        if (!s.riding) main.alpha = dim
        val widest = if (s.riding) "88" else "100"
        main.textSize = room / CAP
        val f = min(1f, (split - pad) / (main.measureText(if (left.length > widest.length) left else widest) * (if (s.riding) 1f else 1.3f)))
        main.textSize *= f
        val capH = main.textSize * CAP
        val base = top + (room + capH) / 2
        canvas.drawText(left, pad, base, main)
        if (leftUnit.isNotEmpty()) {
            unit.textSize = main.textSize * 0.42f; unit.alpha = dim
            canvas.drawText(leftUnit, pad + main.measureText(left) + h * 0.015f, base, unit)
        }

        // Right: what is left.
        val gap = h * 0.02f
        fun right(value: String, u: String, color: Int, size: Float, y: Float) {
            side.color = color; side.alpha = dim; side.textSize = size
            unit.textSize = size * 0.5f; unit.alpha = dim
            val all = side.measureText(value) + gap + unit.measureText(u)
            val limit = w - pad - split - h * 0.03f
            if (all > limit) { side.textSize *= limit / all; unit.textSize *= limit / all }
            val ux = w - pad - unit.measureText(u)
            canvas.drawText(u, ux, y, unit)
            canvas.drawText(value, ux - gap - side.measureText(value), y, side)
        }
        if (s.riding && !s.electric) {
            val size = min(room * 0.42f / CAP, h * 0.30f)
            right(s.distanceText, s.km, look.ink, size, top + size * CAP + (room - capH) / 2)
            right(s.duration.first, s.duration.second, look.ink, size, base)
        } else if (s.riding) {
            val size = min(room * 0.42f / CAP, h * 0.30f)
            right(s.percentText, "%", percentColor, size, top + size * CAP + (room - capH) / 2)
            right(s.rangeText, s.km, look.ink, size, base)
        } else right(s.rangeText, s.km, look.ink, h * 0.36f, base)
    }
}

/** A 16:9 piece of [view] centred on [focusY], in window coordinates; null when it is not all on screen. */
fun floatSource(view: View, focusY: Float, out: Rect): Rect? {
    if (view.width == 0 || !view.isAttachedToWindow) return null
    val xy = IntArray(2); view.getLocationInWindow(xy)
    val h = min(view.width * 9 / 16, view.height)
    val w = h * 16 / 9
    val left = xy[0] + (view.width - w) / 2
    val top = xy[1] + (focusY - h / 2).toInt().coerceIn(0, (view.height - h).coerceAtLeast(0))
    out.set(left, top, left + w, top + h)
    return if (out.top >= 0 && out.bottom <= view.rootView.height) out else null
}
