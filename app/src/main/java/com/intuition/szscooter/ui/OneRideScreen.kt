package com.intuition.szscooter.ui

import android.widget.LinearLayout
import com.intuition.szscooter.R

/** One finished ride. */
class OneRideScreen(host: Host, private val startMs: Long) : PageScreen(host) {
    private var map: RoadMap? = null

    init {
        val ride = host.controller.ride(startMs)
        title.text = fmt.moment(startMs)
        if (ride != null) {
            if (ride.trace.size > 1) {
                val profile = ProfileView(look, fmt, detailed = true)
                profile.set(ride.trace)
                body.add(profile, height = look.dp(230f * (0.8f + 0.2f * look.textScale)).toInt())
                body.add(ScaleView(look, fmt), top = look.dp(16))
                val gave = ride.trace.any { it.regenPower > 0 }
                body.add(look.text(16f, look.medium, look.ink2).apply { setText(if (gave) R.string.profile_regen else R.string.profile_green) }, top = look.dp(8))
                map = RoadMap(look, still = true).apply {
                    contentDescription = look.str(R.string.map_open)
                    isFocusable = true
                    accessibilityDelegate = AsButton
                    setOnClickListener { host.open("map:$startMs") }
                    set(ride.trace, null)
                    lookAt(ride.trace.map { it.lat to it.lon })
                }
                body.add(map!!, top = look.dp(20), height = look.dp(230))
            }
            val km = look.str(R.string.unit_km); val whKm = look.str(R.string.unit_wh_km); val kmh = look.str(R.string.unit_kmh)
            val moving = fmt.duration(ride.movingSeconds)
            val stats = buildList {
                add(Triple(R.string.stat_distance, fmt.one(ride.km), km))
                add(Triple(R.string.consumption, ride.whPerKm?.let { fmt.one(it) } ?: Reading.DASH, whKm))
                ride.regenWh?.let { back ->
                    val out = ride.wh + back
                    add(Triple(R.string.regained, fmt.one(back), look.str(R.string.unit_wh)))
                    add(Triple(R.string.regained_share, if (out > 0) fmt.one(100 * back / out) else Reading.DASH, "%"))
                }
                val most = ride.maxWatts; val back = ride.maxRegenWatts
                if (most != null && back != null) {
                    fun power(label: Int, w: Float) = if (w < 999.5f) Triple(label, fmt.whole(w), look.str(R.string.unit_w))
                        else Triple(label, fmt.fixed(w / 1000, 1), look.str(R.string.unit_kw))
                    add(power(R.string.max_power, most))
                    add(power(R.string.max_regen, back))
                }
                add(Triple(R.string.moving, moving.first, moving.second))
                add(Triple(R.string.stat_climbed, fmt.whole(ride.climbM), look.str(R.string.unit_m)))
                add(Triple(R.string.avg_speed, fmt.whole(ride.avgKmh), kmh))
                add(Triple(R.string.top_speed, fmt.whole(ride.maxKmh), kmh))
            }
            stats.chunked(2).forEachIndexed { i, pair ->
                body.add(LinearLayout(look.context).apply {
                    pair.forEachIndexed { j, (label, value, unit) ->
                        add(Stat(look, label, 40f).apply { set(value, unit) }, width = 0, weight = 1f, start = if (j == 0) 0 else look.dp(16))
                    }
                }, top = look.dp(if (i == 0) 28 else 22))
            }
            body.add(android.view.View(look.context), height = look.dp(26))
            fact(R.string.who_rode).value.setText(if (ride.people == 2) R.string.two_people else R.string.one_person)
            val a = ride.startPercent; val b = ride.endPercent
            if (a != null && b != null) fact(R.string.battery_used).value.text = look.str(R.string.from_to, fmt.percent(a), fmt.percent(b))
            fact(R.string.energy).value.text = fmt.whole(ride.wh) + " " + look.str(R.string.unit_wh) + "  ·  " + fmt.one(ride.ah) + " " + look.str(R.string.unit_ah)
            fact(R.string.record_full).value.setText(if (host.controller.hasRecording(startMs)) R.string.record_yes else R.string.record_no)
            body.add(ExportButton(host, Exports.ride(startMs), R.string.export_ride), top = look.dp(22))
            body.add(look.button(R.string.delete_ride, Look.Kind.PLAIN) { host.deleteRide(startMs) }, top = look.dp(12))
        }
    }

    override fun start() { map?.start() }
    override fun stop() { map?.stop() }
    override fun close() { map?.close() }
}
