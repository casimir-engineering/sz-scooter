package com.intuition.szscooter.ui

import android.graphics.Insets
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import com.intuition.szscooter.R
import com.intuition.szscooter.Vehicle

val Vehicle.icon get() = if (this == Vehicle.BICYCLE) R.drawable.ic_bicycle else R.drawable.ic_scooter
val Vehicle.title get() = if (this == Vehicle.BICYCLE) R.string.bicycle else R.string.scooter

/** The first thing after opening the app: two signs, one for each vehicle. */
class VehicleScreen(host: Host) : Screen(host) {
    private val signs = Vehicle.entries.map { vehicle ->
        SignFrame(look).apply {
            background = look.pressable(null, look.ink, 22f)
            isClickable = true; isFocusable = true
            accessibilityDelegate = AsButton
            contentDescription = look.str(vehicle.title)
            setOnClickListener { host.choose(vehicle) }
            setPadding(look.dp(24), look.dp(24), look.dp(24), look.dp(22))
            addView(look.column().apply {
                gravity = Gravity.CENTER_HORIZONTAL
                add(ImageView(look.context).apply {
                    setImageResource(vehicle.icon); setColorFilter(look.ink)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setPadding(look.dp(12), look.dp(12), look.dp(12), look.dp(12))
                }, height = 0, weight = 1f)
                add(look.text(36f, look.bold).apply { setText(vehicle.title); gravity = Gravity.CENTER }, top = look.dp(12))
            }, -1, -1)
        }
    }
    private val pair = object : LinearLayout(look.context) {
        override fun onMeasure(w: Int, h: Int) {
            val wide = View.MeasureSpec.getSize(w) > View.MeasureSpec.getSize(h)
            orientation = if (wide) HORIZONTAL else VERTICAL
            signs.forEachIndexed { i, v ->
                (v.layoutParams as LayoutParams).run {
                    width = if (wide) 0 else -1; height = if (wide) -1 else 0; weight = 1f
                    leftMargin = if (wide && i > 0) look.dp(14) else 0; topMargin = if (!wide && i > 0) look.dp(14) else 0
                }
            }
            super.onMeasure(w, h)
        }
    }.apply { signs.forEach { addView(it, LinearLayout.LayoutParams(-1, 0, 1f)) } }
    private val root = look.column().apply {
        add(look.text(28f, look.bold).apply { setText(R.string.which_vehicle); isAccessibilityHeading = true })
        add(pair, top = look.dp(18), height = 0, weight = 1f)
    }
    override val view: View get() = root

    override fun insets(bars: Insets, keyboard: Int) {
        root.setPadding(bars.left + look.dp(20), bars.top + look.dp(20), bars.right + look.dp(20), bars.bottom + look.dp(20))
    }
}
