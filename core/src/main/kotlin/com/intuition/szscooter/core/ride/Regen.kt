package com.intuition.szscooter.core.ride

import com.intuition.szscooter.core.RideSummary
import com.intuition.szscooter.core.TracePoint
import kotlin.math.abs

/** What braking puts back into the battery. */
object Regen {
    /** The mean power put back between two readings joined by a straight line, zero or more. */
    fun between(a: Double, b: Double): Double = when {
        a >= 0 && b >= 0 -> 0.0
        a <= 0 && b <= 0 -> -(a + b) / 2
        else -> minOf(a, b).let { it * it / (2 * abs(a - b)) }
    }

    class Fix(val timeMs: Long, val lat: Double, val lon: Double, val mps: Double)
    class Power(val timeMs: Long, val watts: Double)

    /** The ride with the peaks of its recorded readings; without them when the recording leaves out much of the ride. */
    fun peaks(ride: RideSummary, power: List<Power>): RideSummary {
        val covered = power.zipWithNext { a, b -> (b.timeMs - a.timeMs).takeIf { it in 1..5_000 } ?: 0L }.sum()
        if (covered < 0.9 * (ride.endMs - ride.startMs)) return ride
        return ride.copy(maxWatts = power.maxOf { it.watts }.coerceAtLeast(0.0).toFloat(), maxRegenWatts = (-power.minOf { it.watts }).coerceAtLeast(0.0).toFloat())
    }

    /**
     * Draws a ride again from its full recording, for rides kept before regen was counted. Its totals stay as they are.
     * null when the recording does not cover the whole ride.
     */
    fun retrace(ride: RideSummary, fixes: List<Fix>, power: List<Power>): RideSummary? {
        if (fixes.size < 10 || power.size < 10 || ride.trace.isEmpty()) return null
        val used = DoubleArray(power.size); val back = DoubleArray(power.size)
        for (i in 1 until power.size) {
            val ms = power[i].timeMs - power[i - 1].timeMs
            val hours = if (ms in 1..5_000) ms / 3_600_000.0 else 0.0
            used[i] = used[i - 1] + (power[i - 1].watts + power[i].watts) / 2 * hours
            back[i] = back[i - 1] + between(power[i - 1].watts, power[i].watts) * hours
        }
        var at = 0
        /** Both counters at a moment; the moments only go forward. */
        fun counters(timeMs: Long): Pair<Double, Double> {
            while (at + 1 < power.size && power[at + 1].timeMs <= timeMs) at++
            val next = minOf(at + 1, power.size - 1)
            val span = power[next].timeMs - power[at].timeMs
            val t = if (span > 0) ((timeMs - power[at].timeMs).toDouble() / span).coerceIn(0.0, 1.0) else 0.0
            return used[at] + t * (used[next] - used[at]) to back[at] + t * (back[next] - back[at])
        }
        val road = DoubleArray(fixes.size)
        for (i in 1 until fixes.size) {
            val ms = fixes[i].timeMs - fixes[i - 1].timeMs
            road[i] = road[i - 1] + if (ms in 1..5_000) (fixes[i - 1].mps + fixes[i].mps) / 2 * ms / 1000 else 0.0
        }
        val whole = ride.km * 1000.0
        val fit = if (road.last() > 0) whole / road.last() else return null
        if (fit !in 0.93..1.07) return null
        val spacing = maxOf(10.0, whole / OpenRide.MAX_POINTS * 1.01)
        val points = ArrayList<TracePoint>()
        var seen = counters(fixes[0].timeMs)
        var there = 0.0
        var movingWh = 0.0; var heardMs = 0L
        var before = seen
        for (i in fixes.indices) {
            val meters = road[i] * fit
            val last = i == fixes.size - 1
            val now = counters(fixes[i].timeMs)
            val ms = if (i > 0) fixes[i].timeMs - fixes[i - 1].timeMs else 0
            if (ms in 1..5_000 && (fixes[i].mps + fixes[i - 1].mps) / 2 > SpeedMeter.STILL_MPS) { movingWh += now.first - before.first; heardMs += ms }
            before = now
            val still = fixes[i].mps < SpeedMeter.STILL_MPS
            if (i > 0 && meters < there + spacing && !((last || still) && meters > there + 3)) continue
            val cost = if (meters > there) (now.first - seen.first) / (meters - there) * 1000 else ride.trace[0].whPerKm.toDouble()
            points += TracePoint(meters.toFloat(), height(ride.trace, meters), cost.toFloat(), (fixes[i].mps * 3.6).toFloat(),
                fixes[i].lat, fixes[i].lon, (now.second - seen.second).toFloat(),
                if (heardMs > 0) (movingWh * 3_600_000 / heardMs).toFloat() else null, if (heardMs > 0) heardMs / 1000f else null)
            seen = now
            movingWh = 0.0; heardMs = 0
            there = meters
        }
        return ride.copy(trace = points, regenWh = ride.regenWh ?: back.last().toFloat())
    }

    private fun height(trace: List<TracePoint>, meters: Double): Float? {
        val i = trace.indexOfFirst { it.meters >= meters }
        if (i < 0) return trace.last().altitudeM
        val b = trace[i]
        val a = trace.getOrNull(i - 1) ?: return b.altitudeM
        val from = a.altitudeM ?: return b.altitudeM
        val to = b.altitudeM ?: return from
        return from + (to - from) * ((meters - a.meters) / (b.meters - a.meters).coerceAtLeast(0.1f)).toFloat()
    }
}
