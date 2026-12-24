package com.intuition.szscooter.core.ride

import com.intuition.szscooter.core.TracePoint

/** How steep the road is, in percent, above 0 uphill in the direction ridden. */
object Slope {
    /** Taken over this many metres: over less, a wavering altitude would look like a road of bumps. */
    private const val OVER_M = 80f

    /** One for the stretch that ends at each point. */
    fun along(trace: List<TracePoint>): FloatArray {
        val known = trace.filter { it.altitudeM != null }
        val out = FloatArray(trace.size)
        if (known.size < 2) return out
        var a = 0; var b = 0
        fun height(meters: Float, from: Int): Pair<Float, Int> {
            var i = from
            while (i + 1 < known.size - 1 && known[i + 1].meters < meters) i++
            val p = known[i]; val q = known[i + 1]
            val t = if (q.meters > p.meters) ((meters - p.meters) / (q.meters - p.meters)).coerceIn(0f, 1f) else 0f
            return p.altitudeM!! + t * (q.altitudeM!! - p.altitudeM!!) to i
        }
        val first = known.first().meters; val last = known.last().meters
        for (i in trace.indices) {
            val middle = (trace[i].meters + if (i > 0) trace[i - 1].meters else 0f) / 2
            val half = maxOf(OVER_M / 2, trace[i].meters - middle)
            val from = (middle - half).coerceIn(first, last); val to = (middle + half).coerceIn(first, last)
            // At the very start the road is too short to tell.
            if (to - from < OVER_M / 4) continue
            val low = height(from, a); a = low.second
            val high = height(to, b); b = high.second
            out[i] = (high.first - low.first) / (to - from) * 100
        }
        return out
    }

    /** At the end of [trace], where the rider is; null until the ride is long enough to tell. */
    fun now(trace: List<TracePoint>): Float? {
        val end = trace.lastOrNull() ?: return null
        if (end.meters < OVER_M / 2 || trace.none { it.altitudeM != null }) return null
        return along(trace.takeLastWhile { end.meters - it.meters <= 4 * OVER_M }).last()
    }
}
