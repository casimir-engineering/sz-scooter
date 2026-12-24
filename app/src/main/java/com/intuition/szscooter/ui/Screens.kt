package com.intuition.szscooter.ui

import android.graphics.Insets
import android.graphics.Rect
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import com.intuition.szscooter.BmsScanner
import com.intuition.szscooter.Controller
import com.intuition.szscooter.LiveState
import com.intuition.szscooter.R

/** What a screen may ask of the activity. */
interface Host {
    val controller: Controller
    val look: Look
    val fmt: Fmt
    /** Typed but not yet saved text, kept through rotation, night mode and process death. */
    val drafts: Bundle
    /** Scooter or bicycle, everywhere in the app. */
    fun choose(vehicle: com.intuition.szscooter.Vehicle)
    fun open(route: String)
    fun back()
    /** Back to the first screen. */
    fun home()
    fun findBattery()
    fun beginRide()
    fun endRide()
    fun float()
    fun turnOnBluetooth()
    fun turnOnLocation()
    fun allow(step: String)
    fun deleteRide(startMs: Long)
    /** Deleted, but still to be had back: not to be listed. */
    val hiddenRides: Set<Long>
    /** Asks where to save, then exports there. [key] is one of [Exports]. */
    fun export(key: String)
    fun share(file: android.net.Uri)
    fun copy(text: String)
    /** Shows [text] for a moment, with a button to copy it. */
    fun offerCopy(text: String)
    /** Shows the way there in a map app, letting the rider pick one if there are several. */
    fun directions(to: com.intuition.szscooter.Place)
    fun scanner(): BmsScanner
}

abstract class Screen(protected val host: Host) {
    protected val look = host.look
    protected val fmt = host.fmt
    abstract val view: View
    /** A new reading, or the screen has just come up. */
    open fun show(s: LiveState) {}
    open fun start() {}
    open fun stop() {}
    /** It will not be shown again. */
    open fun close() {}
    open fun insets(bars: Insets, keyboard: Int) {}
    /** The part of the screen the floating window shrinks from. */
    open fun floatFrom(out: Rect): Rect? = null
}

/** A page with a title, a way back and one scrolling column. */
abstract class PageScreen(host: Host) : Screen(host) {
    protected val title = look.text(24f, look.semibold)
    protected val body: LinearLayout = look.column()
    private val header = look.row()
    protected val scroll = ScrollView(look.context).apply {
        id = R.id.page // keeps its place when the screen is rebuilt
        isVerticalScrollBarEnabled = false
        clipToPadding = false
        overScrollMode = View.OVER_SCROLL_NEVER
        addView(body, ViewGroup.LayoutParams(-1, -2))
    }
    private val root = Column(look).apply { add(header); add(scroll, height = 0, weight = 1f) }
    override val view: View get() = root

    init {
        val back = ImageView(look.context).apply {
            setImageResource(R.drawable.ic_back)
            setColorFilter(look.ink)
            scaleType = ImageView.ScaleType.CENTER
            background = look.pressable(null, look.ink, 28f)
            contentDescription = look.str(R.string.back)
            isFocusable = true
            accessibilityDelegate = AsButton
            setOnClickListener { host.back() }
        }
        header.add(back, width = look.dp(56), height = look.dp(56))
        header.add(title, width = 0, weight = 1f, start = look.dp(2))
        title.isAccessibilityHeading = true
        header.setPadding(look.dp(6), look.dp(4), look.dp(20), look.dp(4))
        body.setPadding(look.dp(20), look.dp(8), look.dp(20), 0)
    }

    override fun insets(bars: Insets, keyboard: Int) {
        root.setPadding(bars.left, bars.top, bars.right, 0)
        scroll.setPadding(0, 0, 0, maxOf(bars.bottom, keyboard) + look.dp(24))
    }

    protected fun heading(id: Int) = look.text(20f, look.semibold).apply { setText(id); isAccessibilityHeading = true }

    /** Label on the left, value on the right, a thin rule above. */
    protected fun fact(id: Int, onClick: (() -> Unit)? = null): FactRow = FactRow(look, look.str(id), onClick).also { body.add(it) }
}

/** Keeps a column readable on wide screens by adding room at the sides. */
class Column(private val look: Look) : LinearLayout(look.context) {
    init { orientation = VERTICAL }
    /** The one child that may use all the width. */
    var wide: View? = null
    override fun onMeasure(w: Int, h: Int) {
        val width = View.MeasureSpec.getSize(w) - paddingLeft - paddingRight
        val side = ((width - look.dp(600)) / 2).coerceAtLeast(0)
        for (i in 0 until childCount) getChildAt(i).let { c ->
            (c.layoutParams as LayoutParams).run { leftMargin = if (c === wide) 0 else side; rightMargin = leftMargin }
        }
        super.onMeasure(w, h)
    }
}

class FactRow(private val look: Look, label: String, onClick: (() -> Unit)?) : LinearLayout(look.context) {
    val label = look.text(17f, look.medium, look.ink2).apply { text = label }
    val value = look.text(18f, look.semibold).apply { gravity = Gravity.END; textAlignment = View.TEXT_ALIGNMENT_VIEW_END }

    init {
        orientation = VERTICAL
        add(look.rule(), height = look.dp(1))
        val row = look.row()
        row.minimumHeight = look.dp(if (onClick == null) 50 else 58)
        row.add(this.label, width = 0, weight = 1f)
        row.add(value, width = LayoutParams.WRAP_CONTENT, start = look.dp(12))
        if (onClick != null) {
            row.add(chevron(look), width = look.dp(24), height = look.dp(24), start = look.dp(4))
            row.background = look.pressable(null, look.ink, 0f)
            row.isFocusable = true
            row.accessibilityDelegate = AsButton
            row.setOnClickListener { onClick() }
        }
        add(row)
    }
}

/** Where something is, in words. A tap copies them. */
class PlaceLine(private val host: Host, size: Float) : LinearLayout(host.look.context) {
    private val look = host.look
    private val text = look.text(size, look.semibold)
    private val mark = ImageView(look.context).apply {
        setImageResource(R.drawable.ic_copy); setColorFilter(look.ink2); contentDescription = look.str(R.string.copy)
    }
    private val again = Runnable { mark.setImageResource(R.drawable.ic_copy) }
    private var asked: com.intuition.szscooter.Place? = null

    init {
        orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        minimumHeight = look.dp(56)
        background = look.pressable(null, look.ink, 14f)
        isFocusable = true
        accessibilityDelegate = AsButton
        add(text, width = 0, weight = 1f)
        add(mark, width = look.dp(24), height = look.dp(24), start = look.dp(12))
        setOnClickListener {
            host.copy(text.text.toString())
            mark.setImageResource(R.drawable.ic_done)
            mark.removeCallbacks(again); mark.postDelayed(again, 2000)
        }
        show(false)
    }

    fun set(place: com.intuition.szscooter.Place) {
        if (place == asked && visibility == View.VISIBLE) return
        if (place != asked) show(false)
        asked = place
        com.intuition.szscooter.PlaceFinder(look.context).find(place) { found ->
            if (asked != place) return@find
            val names = com.intuition.szscooter.Names(look.context)
            text.put(found.joinToString(if (names.chinese) "，" else ", ", transform = names::both))
            show(true)
        }
    }
}

fun chevron(look: Look) = ImageView(look.context).apply {
    setImageResource(R.drawable.ic_forward); setColorFilter(look.ink2)
}

/** Shows either the screens or the floating window, decided by the size the window has right now,
 *  so no frame ever has the wrong one in it. */
class Stage(private val look: Look, private val inWindow: () -> Boolean) : FrameLayout(look.context) {
    val pages = FrameLayout(look.context)
    val float = FloatView(look)
    var floating = false; private set

    init {
        addView(pages, LayoutParams(-1, -1))
        addView(float, LayoutParams(-1, -1))
    }

    private fun decide(w: Int, h: Int): Boolean {
        if (w == 0 || h == 0) return floating
        if (w < look.dp(420) && h < look.dp(260)) return true
        val full = context.getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics.bounds
        return inWindow() && w.toLong() * h < full.width().toLong() * full.height() * 6 / 10
    }

    override fun onMeasure(w: Int, h: Int) {
        val width = MeasureSpec.getSize(w); val height = MeasureSpec.getSize(h)
        floating = decide(width, height)
        (if (floating) float else pages).measure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        setMeasuredDimension(width, height)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        (if (floating) float else pages).layout(0, 0, r - l, b - t)
    }

    override fun drawChild(canvas: android.graphics.Canvas, child: View, time: Long): Boolean =
        if (child === (if (floating) float else pages)) super.drawChild(canvas, child, time) else false
}
