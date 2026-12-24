package com.intuition.szscooter.ui

import android.graphics.Insets
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ScrollView
import com.intuition.szscooter.R

/** One permission, why it is needed, and nothing else on the screen. */
class StepScreen(host: Host, step: String, ask: () -> Unit, skip: () -> Unit) : Screen(host) {
    enum class Mode { ASK, PRECISE, SETTINGS }

    private val name = step
    private val title = look.text(34f, look.bold)
    private val reason = look.text(19f, look.medium, look.ink2)
    private val go = look.button(R.string.step_continue) { ask() }
    private val later = look.button(R.string.step_not_now, Look.Kind.PLAIN) { skip() }
    private val figure = ImageView(look.context).apply {
        setImageResource(when (step) { "nearby" -> R.drawable.ic_step_battery; "location" -> R.drawable.ic_step_place; else -> R.drawable.ic_step_notify })
        setColorFilter(look.ink)
        scaleType = ImageView.ScaleType.FIT_START
        translationX = -look.dp(when (step) { "nearby" -> 20f; "location" -> 16f; else -> 14f }) // the drawing has room at its side
    }
    private val sign = SignFrame(look).apply {
        setPadding(look.dp(24), look.dp(24), look.dp(24), look.dp(24))
        addView(ScrollView(look.context).apply {
            isFillViewport = true; isVerticalScrollBarEnabled = false
            addView(look.column().apply {
                gravity = Gravity.CENTER_VERTICAL
                add(figure, height = look.dp(104))
                add(title, top = look.dp(32)); add(reason, top = look.dp(14))
            }, ViewGroup.LayoutParams(-1, -2))
        }, -1, -1)
    }
    private val root = Column(look).apply {
        add(sign, height = 0, weight = 1f); add(go, top = look.dp(16)); add(later, top = look.dp(10))
    }
    override val view: View get() = root

    fun mode(m: Mode) {
        title.setText(when (name) { "nearby" -> R.string.step_nearby_title; "location" -> R.string.step_location_title; else -> R.string.step_notify_title })
        reason.setText(when {
            m == Mode.SETTINGS -> if (name == "nearby") R.string.step_blocked_nearby else R.string.step_blocked_location
            m == Mode.PRECISE -> R.string.step_location_precise
            name == "nearby" -> R.string.step_nearby_body
            name == "location" -> R.string.step_location_body
            else -> R.string.step_notify_body
        })
        go.setText(if (m == Mode.SETTINGS) R.string.open_settings else R.string.step_continue)
    }

    override fun insets(bars: Insets, keyboard: Int) {
        root.setPadding(bars.left + look.dp(20), bars.top + look.dp(8), bars.right + look.dp(20), bars.bottom + look.dp(16))
    }
}
