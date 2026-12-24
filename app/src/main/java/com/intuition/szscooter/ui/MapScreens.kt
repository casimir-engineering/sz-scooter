package com.intuition.szscooter.ui

import android.graphics.Insets
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import com.intuition.szscooter.Directions
import com.intuition.szscooter.LiveState
import com.intuition.szscooter.Place
import com.intuition.szscooter.R
import com.intuition.szscooter.Vehicle
import com.intuition.szscooter.core.RideSummary

/** The whole screen a map: where the scooter is parked with the road that led there, or one ride ([startMs]). */
class MapScreen(host: Host, startMs: Long?) : PageScreen(host) {
    private val vehicle = host.controller.live.vehicle
    private val scale = ColorScale.of(vehicle)
    private val map = RoadMap(look, scale, still = false)
    private val parking = if (startMs == null) host.controller.parking else null
    private val ride: RideSummary? = if (startMs != null) host.controller.ride(startMs) else lastRide(host)
    private val distance = look.text(18f, look.medium, look.ink2)
    private val here = ImageView(look.context).apply {
        setImageResource(R.drawable.ic_here); setColorFilter(look.ground)
        scaleType = ImageView.ScaleType.CENTER
        background = look.pressable(look.shape(14f, look.ink), look.ground)
        contentDescription = look.str(R.string.map_show_me)
        isFocusable = true
        accessibilityDelegate = AsButton
        setOnClickListener { host.controller.here?.let { me ->
            if (parking != null) map.lookAt(listOf(me.lat to me.lon, parking.lat to parking.lon), glide = true) else map.lookAt(me, glide = true)
        } }
    }
    private val frame = FrameLayout(look.context).apply {
        addView(map, -1, -1)
        addView(here, FrameLayout.LayoutParams(look.dp(56), look.dp(56), Gravity.BOTTOM or Gravity.END).apply {
            setMargins(0, 0, look.dp(14), look.dp(26))
        })
    }

    init {
        map.onName = host::offerCopy
        val page = view as Column
        page.removeView(scroll)
        // Edge to edge, also on wide screens.
        page.add(frame, height = 0, weight = 1f)
        page.wide = frame
        page.add(scroll)
        body.setPadding(look.dp(20), look.dp(16), look.dp(20), 0)
        if (startMs == null) {
            title.setText(R.string.parked_title)
            if (parking != null) {
                body.add(PlaceLine(host, 20f).apply { set(parking) })
                body.add(look.text(18f, look.medium).apply { text = fmt.moment(parking.timeMs) }, top = look.dp(2))
                body.add(distance, top = look.dp(4))
                body.add(look.button(R.string.directions) { host.directions(parking) }, top = look.dp(14))
            }
            if (ride != null) {
                body.add(View(look.context), height = look.dp(12))
                fact(R.string.last_ride) { host.open("map:${ride.startMs}") }.value.text = brief(ride)
            }
            map.set((if (parking != null) roadTo(parking, host) else ride)?.trace.orEmpty(), parking)
            if (parking != null) map.lookAt(parking) else ride?.let { r -> map.lookAt(r.trace.map { it.lat to it.lon }) }
        } else if (ride != null) {
            title.text = fmt.moment(ride.startMs)
            body.add(look.text(22f, look.semibold).apply {
                text = listOfNotNull(brief(ride), ride.whPerKm?.let { look.str(R.string.wh_km_value, fmt.one(it)) }).joinToString("  ·  ")
            })
            body.add(ScaleView(look, fmt, scale), top = look.dp(12))
            body.add(look.text(16f, look.medium, look.ink2).apply { setText(if (vehicle == Vehicle.BICYCLE) R.string.slope_colors else R.string.profile_green) }, top = look.dp(6))
            map.set(ride.trace, null)
            map.lookAt(ride.trace.map { it.lat to it.lon })
        }
    }

    private fun brief(r: RideSummary): String {
        val time = fmt.duration(r.movingSeconds)
        return look.str(R.string.km_value, fmt.one(r.km)) + ", " + time.first + " " + time.second
    }

    override fun insets(bars: Insets, keyboard: Int) {
        super.insets(bars, keyboard)
        scroll.setPadding(0, 0, 0, bars.bottom + look.dp(14))
    }

    override fun show(s: LiveState) {
        val me = host.controller.here
        map.here(me)
        here.show(me != null)
        distance.show(me != null && parking != null)
        if (me != null && parking != null) distance.put(fmt.away(look, me, parking))
    }

    override fun start() = map.start()
    override fun stop() = map.stop()
    override fun close() = map.close()
}

private fun lastRide(host: Host) = host.controller.rides().firstOrNull { it.startMs !in host.hiddenRides }?.let { host.controller.ride(it.startMs) }

/** The last ride, if it is the one that ended at this parking spot. */
fun roadTo(at: Place, host: Host) = lastRide(host)?.takeIf { it.endMs >= at.timeMs - 60_000 && it.startMs <= at.timeMs }

fun Fmt.away(look: Look, from: Place, to: Place): String {
    val m = Directions.meters(from, to).toFloat()
    return when {
        m < 25 -> look.str(R.string.away_here)
        m < 1000 -> look.str(R.string.away_m, whole(Math.round(m / 10) * 10f))
        else -> look.str(R.string.away_km, one(m / 1000))
    }
}

/** Which app shall show the way. */
class DirectionsScreen(host: Host, to: Place, onFoot: Boolean) : PageScreen(host) {
    init {
        title.setText(R.string.directions)
        val directions = Directions(look.context)
        val apps = directions.apps(to, onFoot, host.controller.live.vehicle)
        if (apps.isEmpty()) body.add(look.text(18f, look.medium, look.ink2).apply { setText(R.string.no_map_app) })
        var more = false
        for (app in apps) {
            // Without a single map app the others stand alone and need no word.
            if (!more && !app.maps && apps[0].maps) { more = true; body.add(heading(R.string.other_apps), top = look.dp(30)); body.add(View(look.context), height = look.dp(12)) }
            body.add(look.rule(), height = look.dp(1))
            body.add(look.row().apply {
                minimumHeight = look.dp(76)
                background = look.pressable(null, look.ink, 0f)
                isFocusable = true
                accessibilityDelegate = AsButton
                setOnClickListener { directions.open(app) }
                add(ImageView(look.context).apply { setImageDrawable(app.icon) }, width = look.dp(44), height = look.dp(44))
                add(look.text(20f, look.semibold).apply { text = app.name }, width = 0, weight = 1f, start = look.dp(16))
                add(chevron(look), width = look.dp(24), height = look.dp(24))
            })
        }
    }
}
