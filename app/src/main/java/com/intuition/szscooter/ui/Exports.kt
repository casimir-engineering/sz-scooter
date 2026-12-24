package com.intuition.szscooter.ui

import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import com.intuition.szscooter.Controller
import com.intuition.szscooter.R
import com.intuition.szscooter.Vehicle

/** The exports under way and just finished. Lives as long as the app, so no screen change interrupts or forgets one. */
object Exports {
    fun all(vehicle: Vehicle) = "all:${vehicle.name}"
    /** Only what helps to find out why a battery does not connect. */
    const val REPORT = "report"
    fun ride(startMs: Long) = "ride:$startMs"
    fun startMs(key: String): Long? = if (key == REPORT) Controller.REPORT else key.substringAfter("ride:", "").toLongOrNull()

    sealed interface State
    data class Running(val progress: Float) : State
    data class Done(val file: Uri) : State
    data object Failed : State

    private class Job(val key: String, val file: Uri, val controller: Controller) { val vehicle = controller.live.vehicle }
    private val states = HashMap<String, State>()
    private val queue = ArrayDeque<Job>()
    private val watchers = ArrayList<() -> Unit>()

    val busy get() = queue.isNotEmpty()
    fun state(key: String): State? = states[key]
    /** Whether something on screen, or still being written, needs this file. */
    fun uses(file: Uri) = queue.any { it.file == file } || states.values.any { it == Done(file) }

    fun watch(watcher: () -> Unit) { watchers += watcher; watcher() }
    fun unwatch(watcher: () -> Unit) { watchers -= watcher }
    private fun set(key: String, state: State) { states[key] = state; watchers.toList().forEach { it() } }

    fun begin(controller: Controller, key: String, file: Uri) {
        if (queue.any { it.key == key }) return
        queue += Job(key, file, controller)
        set(key, Running(0f))
        if (queue.size == 1) next()
    }

    private fun next() {
        val job = queue.firstOrNull() ?: return
        job.controller.export(job.vehicle, startMs(job.key), job.file,
            { if (queue.firstOrNull() === job) set(job.key, Running(it.coerceIn(0f, 1f))) },
            { ok ->
                if (queue.firstOrNull() === job) {
                    queue.removeFirst()
                    set(job.key, if (ok) Done(job.file) else Failed)
                    next()
                }
            })
    }

    fun fail(key: String) = set(key, Failed)

    /** The rider has seen how these ended and moved on. */
    fun forgetFinished() { states.values.removeAll { it !is Running } }
}

/** Deleted rides that can still be brought back. Nothing is destroyed before [until]. */
object Bin {
    private const val UNDO_MS = 7000L
    private val handler = Handler(Looper.getMainLooper())
    private var controller: Controller? = null
    private val held = LinkedHashSet<Long>()
    private var until = 0L
    val rides: Set<Long> get() = held
    /** How much longer "Undo" is on offer. */
    val left get() = if (held.isEmpty()) 0 else (until - SystemClock.uptimeMillis()).coerceAtLeast(0)
    var onEmptied: (() -> Unit)? = null

    fun put(controller: Controller, startMs: Long) {
        this.controller = controller
        held += startMs
        until = SystemClock.uptimeMillis() + UNDO_MS
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed(::empty, UNDO_MS)
    }

    fun restore() { handler.removeCallbacksAndMessages(null); held.clear() }

    private fun empty() {
        // An export may still be reading the ride.
        if (Exports.busy) { handler.postDelayed(::empty, 1000); return }
        held.forEach { controller?.deleteRide(it) }
        held.clear()
        onEmptied?.invoke()
    }
}

/** A button that becomes the progress of its export, and then the way to share the file. */
@SuppressLint("ViewConstructor")
class ExportButton(private val host: Host, private val key: String, label: Int, quiet: Boolean = false) : LinearLayout(host.look.context) {
    private val look = host.look
    private val label = look.str(label)
    private val fill = ClipDrawable(look.shape(14f, (look.ink and 0xFFFFFF) or if (quiet) 0xB3000000.toInt() else 0x40000000), Gravity.START, ClipDrawable.HORIZONTAL)
    private val button = look.button(label, Look.Kind.PLAIN) { host.export(key) }.apply {
        val outline = if (quiet) null else look.shape(14f, null, look.line)
        val layers = LayerDrawable(listOfNotNull<Drawable>(fill, outline).toTypedArray())
        if (quiet) { // Plain text in line with the text above it, with the progress as a line underneath.
            layers.setLayerGravity(0, Gravity.BOTTOM or Gravity.FILL_HORIZONTAL); layers.setLayerHeight(0, look.dp(3))
            textSize = 18f; minHeight = look.dp(56)
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setPadding(0, paddingTop, 0, paddingBottom)
        }
        background = look.pressable(layers, look.ink)
        // Stays readable while it cannot be tapped.
        setTextColor(ColorStateList.valueOf(look.ink))
    }
    private val done = look.row().apply {
        minimumHeight = look.dp(if (quiet) 56 else 60)
        add(look.text(if (quiet) 18f else 20f, look.semibold).apply {
            setText(R.string.exported); accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }, width = 0, weight = 1f)
        add(look.button(R.string.share, Look.Kind.PLAIN) { (Exports.state(key) as? Exports.Done)?.let { host.share(it.file) } }.apply {
            minWidth = look.dp(120)
            if (quiet) { textSize = 18f; minHeight = look.dp(56); background = look.pressable(null, look.ink) }
        }, width = -2, start = look.dp(12))
    }
    private val failed = look.text(16f, look.medium).apply {
        setText(R.string.export_failed); accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val watcher: () -> Unit = { update() }

    init {
        orientation = VERTICAL
        add(button); add(done); add(failed, top = look.dp(8))
        update()
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); Exports.watch(watcher) }
    override fun onDetachedFromWindow() { Exports.unwatch(watcher); super.onDetachedFromWindow() }

    private fun update() {
        val s = Exports.state(key)
        val running = s as? Exports.Running
        fill.level = ((running?.progress ?: 0f) * 10000).toInt()
        button.isEnabled = running == null
        button.put(if (running == null) label else look.str(R.string.exporting, host.fmt.percent(running.progress * 100)))
        button.show(s !is Exports.Done); done.show(s is Exports.Done); failed.show(s is Exports.Failed)
    }
}
