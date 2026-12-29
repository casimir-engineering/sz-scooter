package com.intuition.szscooter.core.ride

import com.intuition.szscooter.core.AltitudeTrackerImpl
import com.intuition.szscooter.core.GpsFix
import com.intuition.szscooter.core.TracePoint
import kotlin.math.abs

/**
 * At the start of a ride GPS altitude is often tens of metres off, or still the one from indoors, and creeps to the
 * right one over the first streets: a hill that is not there. A little later it is well known, so the start is worked
 * out from there, backwards along the road. And a ride starts where the last one ended, at a height that was well known.
 */
object StartHeight {
    /** How far into the ride the altitude is corrected, and how far one must be to know better, metres. */
    private const val REACH = 300f
    const val KNOWN = 450.0
    /** Smaller changes of height are not counted as climb. */
    private const val STEP = 6f
    private const val SAME_PLACE = 50.0
    /** How much the height of the parking place counts against what the road after it says. */
    private const val PARKED_SHARE = 0.6f

    /** [trace] as it should have been, and what that changes in the climb and the descent counted. */
    class Settled(val trace: List<TracePoint>, val climb: Double, val descent: Double)

    /** [parked] is where the last ride ended. [fixes] are those from the start of the ride on, in order. null when they do not tell. */
    fun settle(trace: List<TracePoint>, fixes: List<GpsFix>, parked: TracePoint?): Settled? {
        val lead = trace.takeWhile { it.meters <= KNOWN }
        val count = lead.count { it.meters <= REACH }
        if (count < 3) return null
        // The fix each point of the trace was drawn at.
        val at = IntArray(lead.size)
        var from = 0
        for ((i, p) in lead.withIndex()) {
            val k = (from until fixes.size).firstOrNull { abs(fixes[it].lat - p.lat) < 2e-6 && abs(fixes[it].lon - p.lon) < 2e-6 } ?: return null
            at[i] = k
            from = k
        }
        // Before pulling away the altitude only gets better: the last moment of standing knows most.
        at[0] = (at[0] until at[1]).lastOrNull { fixes[it].speedMps == 0f } ?: at[0]

        val back = AltitudeTrackerImpl()
        val heights = arrayOfNulls<Float>(lead.size)
        val end = fixes[at.last()].timeMs
        var next = lead.size - 1
        for (k in at.last() downTo at[0]) {
            back.onGps(fixes[k].copy(timeMs = end - fixes[k].timeMs))
            while (next >= 0 && at[next] == k) heights[next--] = back.altitudeM
        }
        val reach = lead[count - 1].meters
        val there = parked?.altitudeM?.takeIf { metersBetween(parked.lat, parked.lon, lead[0].lat, lead[0].lon) < SAME_PLACE }
        // GPS can be wrong for minutes, and then the road just after the start is wrong as well.
        val lift = PARKED_SHARE * ((there ?: heights[0] ?: return null) - (heights[0] ?: return null))
        val settled = List(count) { i ->
            val p = lead[i]
            val known = p.altitudeM ?: return null
            val behind = heights[i] ?: return null
            val share = p.meters / reach
            p.copy(altitudeM = share * known + (1 - share) * (behind + lift))
        }
        val before = climbs(lead.take(count))
        val after = climbs(settled)
        return Settled(settled + trace.drop(count), after.first - before.first, after.second - before.second)
    }

    private fun climbs(points: List<TracePoint>): Pair<Double, Double> {
        var up = 0.0
        var down = 0.0
        var direction = 0
        var mark = points[0].altitudeM ?: return 0.0 to 0.0
        for (p in points) {
            val d = (p.altitudeM ?: continue) - mark
            if (d * direction <= 0 && abs(d) < STEP) continue
            direction = if (d > 0) 1 else -1
            mark += d
            if (d > 0) up += d else down -= d
        }
        return up to down
    }
}
