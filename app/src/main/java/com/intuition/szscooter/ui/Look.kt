package com.intuition.szscooter.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.graphics.fonts.FontStyle
import android.text.TextPaint
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.intuition.szscooter.R
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min

/** Colours, type and the few shapes every screen shares. See docs/DESIGN.md. */
class Look(val context: Context) {
    val ground = context.getColor(R.color.ground)
    val panel = context.getColor(R.color.panel)
    val ink = context.getColor(R.color.ink)
    val ink2 = context.getColor(R.color.ink2)
    val line = context.getColor(R.color.line)
    val warn = context.getColor(R.color.warn)
    val stop = context.getColor(R.color.stop)
    val onAlert = context.getColor(R.color.on_alert)

    val bold = face(R.font.barlow_bold, 700)
    val semibold = face(R.font.barlow_semibold, 600)
    val medium = face(R.font.barlow_medium, 500)

    val density = context.resources.displayMetrics.density
    /** Large drawn text follows the owner's font size only a little: it is already as large as fits. */
    val textScale = context.resources.configuration.fontScale.coerceIn(0.9f, 1.3f)

    fun dp(v: Float) = v * density
    fun dp(v: Int) = (v * density + 0.5f).toInt()
    fun str(id: Int, vararg args: Any) = if (args.isEmpty()) context.getString(id) else context.getString(id, *args)

    /** Chinese comes from the phone's own font, in the matching weight. */
    private fun face(id: Int, weight: Int): Typeface = faces.getOrPut(id) {
        val font = Font.Builder(context.resources, id).build()
        Typeface.CustomFallbackBuilder(FontFamily.Builder(font).build())
            .setStyle(FontStyle(weight, FontStyle.FONT_SLANT_UPRIGHT))
            .setSystemFallback("sans-serif").build()
    }

    fun paint(face: Typeface, size: Float, color: Int) = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = face; textSize = size; this.color = color; fontFeatureSettings = "tnum"
    }

    fun linePaint() = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = dp(1.5f); color = line
    }

    // ---------- Views ----------

    fun text(size: Float, face: Typeface = medium, color: Int = ink) = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        typeface = face
        setTextColor(color)
        fontFeatureSettings = "tnum"
        includeFontPadding = false
        setLineSpacing(0f, 1.08f)
    }

    fun shape(radius: Float, fill: Int?, stroke: Int? = null, width: Float = 1.5f): Drawable = GradientDrawable().apply {
        cornerRadius = dp(radius)
        if (fill != null) setColor(fill)
        if (stroke != null) setStroke(dp(width).toInt().coerceAtLeast(1), stroke)
    }

    fun pressable(content: Drawable?, press: Int, radius: Float = 14f): Drawable =
        RippleDrawable(ColorStateList.valueOf((press and 0xFFFFFF) or 0x33000000), content, shape(radius, 0xFFFFFFFF.toInt()))

    enum class Kind { MAIN, PLAIN, ALERT }

    fun button(label: Int, kind: Kind = Kind.MAIN, click: () -> Unit) = text(20f, semibold).apply {
        setText(label)
        dress(this, kind)
        gravity = Gravity.CENTER
        minHeight = dp(60)
        setPadding(dp(16), dp(10), dp(16), dp(10))
        isClickable = true; isFocusable = true
        accessibilityDelegate = AsButton
        setOnClickListener { click() }
    }

    fun dress(button: TextView, kind: Kind) {
        button.setTextColor(when (kind) { Kind.MAIN -> ground; Kind.PLAIN -> ink; Kind.ALERT -> onAlert })
        button.background = when (kind) {
            Kind.MAIN -> pressable(shape(14f, ink), ground)
            Kind.PLAIN -> pressable(shape(14f, null, line), ink)
            Kind.ALERT -> pressable(shape(14f, onAlert and 0x00FFFFFF, onAlert), onAlert)
        }
    }

    fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    fun row() = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    fun rule() = View(context).apply { setBackgroundColor(line); alpha = 0.35f }

    // ---------- Drawing ----------

    fun signLine(canvas: Canvas, rect: RectF, radius: Float, paint: Paint) = canvas.drawRoundRect(rect, radius, radius, paint)

    private companion object { val faces = HashMap<Int, Typeface>() }
}

object AsButton : View.AccessibilityDelegate() {
    override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(host, info)
        info.className = android.widget.Button::class.java.name
    }
}

/** Sets text only when it differs, so an unchanged reading costs nothing. */
fun TextView.put(value: CharSequence) { if (text.toString() != value.toString()) text = value }
fun View.show(on: Boolean) { val v = if (on) View.VISIBLE else View.GONE; if (visibility != v) visibility = v }

fun LinearLayout.add(view: View, top: Int = 0, width: Int = ViewGroup.LayoutParams.MATCH_PARENT,
                     height: Int = ViewGroup.LayoutParams.WRAP_CONTENT, weight: Float = 0f, start: Int = 0) =
    addView(view, LinearLayout.LayoutParams(width, height, weight).apply { topMargin = top; marginStart = start })

/** The largest size up to [size] at which [text] is no wider than [width]. */
fun Paint.fit(text: String, width: Float, size: Float): Float {
    textSize = size
    val w = measureText(text)
    if (w > width && w > 0) textSize = size * width / w
    return measureText(text)
}

/** Capitals and figures are 0.7 of the type size tall in Barlow. */
const val CAP = 0.7f

/** Numbers, dates and times the way the rider's phone writes them. */
class Fmt(context: Context) {
    private val app = context.applicationContext
    private val locale: Locale = context.resources.configuration.locales[0]
    private val res = context.resources
    private val time = DateFormat.getTimeFormat(context)
    private val day = java.text.SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, "EEEdMMM"), locale)
    private val dayYear = java.text.SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, "dMMMyyyy"), locale)

    private fun f(v: Float, digits: Int): String {
        val s = String.format(locale, "%.${digits}f", abs(v))
        return if (v < 0 && s.any { it.isDigit() && Character.digit(it, 10) != 0 }) "\u2212$s" else s
    }
    fun whole(v: Float) = f(v, 0)
    fun fixed(v: Float, digits: Int) = f(v, digits)
    /** One decimal below 100, none above. */
    fun one(v: Float) = if (abs(v) < 99.95f) f(v, 1) else f(v, 0)
    /** A range is a forecast: decimals only when they matter. */
    fun range(v: Float) = if (v < 9.95f) f(v.coerceAtLeast(0f), 1) else f(v, 0)
    fun percent(v: Float): String = java.text.NumberFormat.getPercentInstance(locale).format((v / 100f).toDouble().coerceIn(0.0, 1.0))
    fun ah(v: Float) = if (abs(v - Math.round(v)) < 0.05f) f(v, 0) else f(v, 1)

    /** Value and unit: "42" "min", "1:12" "h". */
    fun duration(seconds: Int): Pair<String, String> {
        val min = seconds / 60
        return if (min < 60) String.format(locale, "%d", min) to res.getString(R.string.unit_min)
        else String.format(locale, "%d:%02d", min / 60, min % 60) to res.getString(R.string.unit_h)
    }

    fun clock(ms: Long): String = time.format(Date(ms))

    fun moment(ms: Long): String {
        val then = Calendar.getInstance().apply { timeInMillis = ms }
        val now = Calendar.getInstance()
        fun same(c: Calendar) = c[Calendar.YEAR] == then[Calendar.YEAR] && c[Calendar.DAY_OF_YEAR] == then[Calendar.DAY_OF_YEAR]
        if (same(now)) return res.getString(R.string.today, clock(ms))
        val thisYear = now[Calendar.YEAR] == then[Calendar.YEAR]
        now.add(Calendar.DAY_OF_YEAR, -1)
        if (same(now)) return res.getString(R.string.yesterday, clock(ms))
        return (if (thisYear) day else dayYear).format(Date(ms)) + ", " + clock(ms)
    }
}

/** The battery as an outlined bar: solid up to what is surely there, lighter through what may be. */
class BatteryBar(private val look: Look) {
    private val outline = look.linePaint()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shape = Path()
    private val r = RectF()

    fun color(percent: Float, normal: Int = look.ink) = when {
        percent <= 8.5f -> look.stop
        percent <= 20.5f -> look.warn
        else -> normal
    }

    fun draw(canvas: Canvas, box: RectF, percent: Float?, error: Float, dim: Boolean, stroke: Float = look.dp(1.5f),
             tint: Int? = null) {
        val h = box.height()
        val nub = h * 0.22f
        val radius = min(h * 0.32f, look.dp(8f))
        outline.strokeWidth = stroke
        val half = stroke / 2
        r.set(box.left + half, box.top + half, box.right - nub - half, box.bottom - half)
        canvas.drawRoundRect(r, radius, radius, outline)
        fill.color = look.line
        val nubH = h * 0.36f
        r.set(box.right - nub + stroke * 0.6f, box.centerY() - nubH / 2, box.right, box.centerY() + nubH / 2)
        canvas.drawRoundRect(r, stroke, stroke, fill)
        if (percent == null) return

        val gap = stroke * 2f
        val left = box.left + gap; val right = box.right - nub - gap
        val width = right - left
        r.set(left, box.top + gap, right, box.bottom - gap)
        val inner = (radius - gap / 2).coerceAtLeast(stroke)
        shape.rewind(); shape.addRoundRect(r, inner, inner, Path.Direction.CW)
        val low = ((percent - error) / 100f).coerceIn(0f, 1f)
        val high = ((percent + error) / 100f).coerceIn(0f, 1f)
        val color = tint ?: color(percent)
        val base = if (dim) 0x66 else 0xFF
        canvas.save()
        canvas.clipPath(shape)
        fill.color = color; fill.alpha = base * 2 / 5
        canvas.drawRect(left + width * low, r.top, left + width * high, r.bottom, fill)
        fill.alpha = base
        // Whatever is left shows at least as a sliver.
        canvas.drawRect(left, r.top, left + (width * low).coerceAtLeast(stroke * 1.5f), r.bottom, fill)
        canvas.restore()
    }
}
