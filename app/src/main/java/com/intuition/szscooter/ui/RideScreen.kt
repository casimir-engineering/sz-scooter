package com.intuition.szscooter.ui

import android.graphics.Insets
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import com.intuition.szscooter.GpsState
import com.intuition.szscooter.LinkState
import com.intuition.szscooter.LiveState
import com.intuition.szscooter.R
import com.intuition.szscooter.Vehicle
import com.intuition.szscooter.core.ride.Slope

/** While riding. Every view has a fixed place, so new readings never move anything. */
class RideScreen(host: Host) : Screen(host) {
    private val bicycle = host.controller.live.vehicle == Vehicle.BICYCLE
    private val colors = ColorScale.of(host.controller.live.vehicle)
    private val sign = RideSign(look, electric = !bicycle)
    private val profile = ProfileView(look, fmt, colors, detailed = false)
    private val scale = ScaleView(look, fmt, colors)
    private val now = Stat(look, if (bicycle) R.string.stat_slope else R.string.stat_now)
    private val average = Stat(look, if (bicycle) R.string.avg_speed else R.string.stat_average)
    private val power = Stat(look, if (bicycle) R.string.stat_altitude else R.string.stat_power)
    private val distance = Stat(look, R.string.stat_distance)
    private val time = Stat(look, R.string.stat_time)
    private val climbed = Stat(look, R.string.stat_climbed)
    private val stats = listOf(now, average, power, distance, time, climbed)
    private val people = IconSwitch(look, listOf(R.drawable.ic_one_person, R.drawable.ic_two_people), listOf(R.string.one_person, R.string.two_people)) { host.controller.setPeople(it + 1); show(host.controller.live) }
    private val float = look.button(R.string.float_button, Look.Kind.PLAIN) { host.float() }
    private val end = look.button(R.string.end_ride, Look.Kind.PLAIN) { endTapped() }
    private var recording = false
    private val mark = RecordMark(look) { host.controller.recordEverything = !recording; show(host.controller.live) }
    private var sure = false
    private val calm = Runnable { sure = false; dressEnd() }
    private var noticeAction: (() -> Unit)? = null
    private var bars: Insets = Insets.NONE

    private val layout = object : ViewGroup(look.context) {
        override fun onMeasure(w: Int, h: Int) {
            setMeasuredDimension(View.MeasureSpec.getSize(w), View.MeasureSpec.getSize(h))
        }
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = place(r - l, b - t)
    }.apply {
        addView(sign); addView(profile); addView(scale); stats.forEach { addView(it) }
        if (!bicycle) addView(people)
        addView(float); addView(end); addView(mark)
    }
    override val view: View get() = layout

    init {
        listOf(float, end).forEach {
            it.setSingleLine()
            it.setPadding(look.dp(6), 0, look.dp(6), 0)
            it.setAutoSizeTextTypeUniformWithConfiguration(12, 20, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        }
        sign.setOnClickListener { noticeAction?.invoke() }
        sign.isClickable = false
    }

    private fun put(v: View, l: Int, t: Int, w: Int, h: Int) {
        v.measure(View.MeasureSpec.makeMeasureSpec(w.coerceAtLeast(0), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h.coerceAtLeast(0), View.MeasureSpec.EXACTLY))
        v.layout(l, t, l + w, t + h)
    }

    private fun place(fullW: Int, fullH: Int) {
        val edge = look.dp(12); val gap = look.dp(12)
        val left = bars.left + edge; val top = bars.top + look.dp(4)
        val right = fullW - bars.right - edge; val bottom = fullH - bars.bottom - look.dp(8)
        val wide = right - left > (bottom - top) * 1.15f
        val h = bottom - top
        val statH = now.wantedHeight
        val buttons = look.dp(if (h < look.dp(560) && !wide) 56 else 64)

        val x: Int; val w: Int
        if (wide) {
            val signW = ((right - left) * 0.5f).toInt()
            put(sign, left, top, signW, h)
            x = left + signW + look.dp(20); w = right - x
        } else { x = left; w = right - left }

        var y = bottom - buttons
        val third = (w - gap * 2) / 3
        if (bicycle) {
            val half = (w - gap) / 2
            put(float, x, y, half, buttons); put(end, x + half + gap, y, w - half - gap, buttons)
        } else {
            put(people, x, y, third, buttons)
            put(float, x + third + gap, y, third, buttons)
            put(end, x + (third + gap) * 2, y, w - (third + gap) * 2, buttons)
        }

        // Text starts a little inside the sign's line, so it lines up with what is on the sign.
        val inset = if (wide) 0 else look.dp(8)
        val statGap = look.dp(14)
        val column = (w - inset * 2 - gap * 2) / 3
        y -= gap + look.dp(6) + statH * 2 + statGap
        stats.forEachIndexed { i, v -> put(v, x + inset + (column + gap) * (i % 3), y + (statH + statGap) * (i / 3), column, statH) }
        y -= look.dp(16)
        // On a small screen the speed needs the room more.
        val legend = if (h >= look.dp(if (wide) 300 else 640)) scale.wantedHeight else 0
        put(scale, x + inset, y - legend, w - inset * 2, legend)
        if (legend > 0) y -= legend + look.dp(8)
        if (wide) put(profile, x, top + look.dp(4), w, y - top - look.dp(4))
        else {
            val strip = (h * 0.12f).toInt().coerceIn(look.dp(44), look.dp(110))
            put(profile, x + inset, y - strip, w - inset * 2, strip)
            put(sign, left, top, w, y - strip - gap - top)
        }
        placeMark()
    }

    /** Beside "km/h", at the far side from "End ride". */
    private fun placeMark() {
        if (sign.width == 0) return
        val x = sign.left + look.dp(12)
        val y = sign.top + (sign.unitY - mark.wantedHeight / 2).toInt()
        if (mark.width == 0 || mark.left != x || mark.top != y) put(mark, x, y, mark.wantedWidth, mark.wantedHeight)
    }

    override fun insets(bars: Insets, keyboard: Int) {
        if (bars == this.bars) return
        this.bars = bars
        layout.requestLayout()
    }

    override fun floatFrom(out: Rect) = floatSource(sign, sign.focusY, out)

    private fun endTapped() {
        end.removeCallbacks(calm)
        if (sure) { sure = false; dressEnd(); host.endRide(); return }
        sure = true; dressEnd()
        end.postDelayed(calm, 3000)
    }

    private fun dressEnd() {
        end.setText(if (sure) R.string.end_ride_sure else R.string.end_ride)
        look.dress(end, if (sure) Look.Kind.MAIN else Look.Kind.PLAIN)
    }

    override fun stop() { end.removeCallbacks(calm); if (sure) { sure = false; dressEnd() } }

    override fun show(s: LiveState) {
        val ride = s.engine.ride ?: return
        val live = s.link == LinkState.CONNECTED
        notice(s)
        recording = s.recording != null; mark.set(recording); placeMark()
        sign.set(Reading(look, fmt, s))
        profile.set(ride.trace)
        distance.set(fmt.one(ride.km), look.str(R.string.unit_km))
        fmt.duration(ride.totalSeconds).let { (v, u) -> time.set(v, u) }
        climbed.set(fmt.whole(ride.climbM), look.str(R.string.unit_m))
        if (bicycle) {
            now.set(Slope.now(ride.trace)?.let { fmt.whole(it) } ?: Reading.DASH, look.str(R.string.unit_percent))
            average.set(if (ride.movingSeconds >= 10) fmt.one(ride.km * 3600 / ride.movingSeconds) else Reading.DASH, look.str(R.string.unit_kmh))
            power.set(s.engine.altitudeM?.let { fmt.whole(it) } ?: Reading.DASH, look.str(R.string.unit_m))
            return
        }
        val whKm = look.str(R.string.unit_wh_km)
        now.set(s.engine.whPerKmNow?.takeIf { live }?.let { fmt.one(it) } ?: Reading.DASH, whKm)
        average.set(ride.whPerKm?.let { fmt.one(it) } ?: Reading.DASH, whKm)
        power.set(s.engine.powerW?.takeIf { live }?.let { fmt.fixed(it / 1000f, 1) } ?: Reading.DASH, look.str(R.string.unit_kw))
        people.set(s.engine.people - 1)
    }

    /** One line on top of the sign: the worst thing first. */
    private fun notice(s: LiveState) {
        val sample = s.engine.sample
        fun say(id: Int, tone: RideSign.Tone, action: (() -> Unit)? = null, vararg args: Any) {
            sign.notice(look.str(id, *args), "", tone); act(action)
        }
        when {
            s.link == LinkState.CONNECTED && Words.hasCutOff(sample) -> {
                sign.notice(look.str(R.string.cut_off), look.str(Words.cutReason(sample!!.problem)), RideSign.Tone.STOP); act(null)
            }
            bicycle && s.gps == GpsState.OK -> { sign.notice("", "", RideSign.Tone.NONE); act(null) }
            !bicycle && s.link == LinkState.BLUETOOTH_OFF -> say(R.string.ride_bt_off, RideSign.Tone.WARN, { host.turnOnBluetooth() })
            !bicycle && s.link == LinkState.NO_PERMISSION -> say(R.string.no_nearby_body, RideSign.Tone.WARN, { host.allow("nearby") })
            !bicycle && s.link == LinkState.NEEDS_PASSWORD -> say(R.string.ride_password, RideSign.Tone.WARN, { host.open("password") })
            s.gps == GpsState.OFF -> say(R.string.gps_off, RideSign.Tone.WARN, { host.turnOnLocation() })
            s.gps == GpsState.NO_PERMISSION -> say(R.string.gps_denied, RideSign.Tone.WARN, { host.allow("location") })
            !bicycle && s.link != LinkState.CONNECTED ->
                if (sample != null) say(R.string.lost_since, RideSign.Tone.WARN, null, fmt.clock(sample.timeMs))
                else say(R.string.lost, RideSign.Tone.WARN)
            sample?.problem != null -> say(Words.warning(sample.problem!!), RideSign.Tone.WARN)
            s.gps == GpsState.SEARCHING -> say(R.string.gps_searching, RideSign.Tone.QUIET)
            else -> { sign.notice("", "", RideSign.Tone.NONE); act(null) }
        }
    }

    private fun act(action: (() -> Unit)?) {
        noticeAction = action
        if (sign.isClickable != (action != null)) sign.isClickable = action != null
    }
}
