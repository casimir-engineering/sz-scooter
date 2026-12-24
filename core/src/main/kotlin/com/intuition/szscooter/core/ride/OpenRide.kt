package com.intuition.szscooter.core.ride

import com.intuition.szscooter.core.RideProgress
import com.intuition.szscooter.core.RideSummary
import com.intuition.szscooter.core.TracePoint
import com.intuition.szscooter.core.ride.RideJson.num
import com.intuition.szscooter.core.ride.RideJson.nums

/** The ride under way: its totals and its trace. */
internal class OpenRide(val startMs: Long) {
    var meters = 0.0
    /** Metres for which the energy is known; Wh/km is taken over these only. */
    var paidMeters = 0.0
    var wh = 0.0
    var ah = 0.0
    var movingMs = 0L
    var climb = 0.0
    var descent = 0.0
    var maxMps = 0.0
    var startPercent: Float? = null
    private val metersWith = DoubleArray(2)

    private val trace = ArrayList<TracePoint>()
    private var spacing = 25.0
    private var nextPoint = 0.0
    // The trace as given out and as saved; both are only rebuilt when a point is added or the trace is thinned.
    private var shared: List<TracePoint>? = null
    private val traceJson = StringBuilder()

    /** The totals when the scooter was last certainly being ridden. What comes after may be the rider on foot. */
    private var mark: DoubleArray? = null

    /** Put back by braking. */
    var regen = 0.0
    private var regenAtMark = 0.0
    // The totals at the last point of the trace.
    private var whThere = 0.0
    private var paidThere = 0.0
    private var regenThere = 0.0

    fun mark() { mark = totals(); regenAtMark = regen }

    /** Forgets everything since [mark]. */
    fun backToMark() {
        val m = mark ?: return
        setTotals(m)
        regen = regenAtMark
        whThere = wh; paidThere = paidMeters; regenThere = regen
        if (trace.none { it.meters > meters + 1 }) return
        val kept = trace.filter { it.meters <= meters + 1 }
        trace.clear()
        traceJson.setLength(0)
        shared = null
        kept.forEach(::add)
    }

    private fun totals() = doubleArrayOf(
        meters, paidMeters, wh, ah, movingMs.toDouble(), climb, descent, maxMps, metersWith[0], metersWith[1],
    )

    private fun setTotals(t: DoubleArray) {
        meters = t[0]; paidMeters = t[1]; wh = t[2]; ah = t[3]
        movingMs = t[4].toLong(); climb = t[5]; descent = t[6]; maxMps = t[7]
        metersWith[0] = t[8]; metersWith[1] = t[9]
    }

    /** Where the battery was out of reach its energy is unknown: those metres count as costing what the others did. */
    private val whole: Double get() = if (paidMeters >= 300 && paidMeters < meters) meters / paidMeters else 1.0

    fun move(ds: Double, ms: Long, people: Int) {
        meters += ds
        movingMs += ms
        metersWith[if (people == 2) 1 else 0] += ds
    }

    val whPerKm: Float? get() = if (paidMeters >= 300) (wh / paidMeters * 1000).toFloat() else null

    private val knownRegen: Float? get() = if (paidMeters > 0) regen.toFloat() else null

    /** [usual] stands in for stretches where the battery was not heard. */
    fun trace(altitude: Float?, usual: Float?, kmh: Float, lat: Double, lon: Double) {
        if (meters < nextPoint) return
        nextPoint = meters + spacing
        put(altitude, usual, kmh, lat, lon)
        if (trace.size >= MAX_POINTS) thin()
    }

    private fun put(altitude: Float?, usual: Float?, kmh: Float, lat: Double, lon: Double) {
        val paid = paidMeters - paidThere
        val stretch = meters - (trace.lastOrNull()?.meters ?: 0f)
        val heard = paid > 3 && paid > stretch / 2
        val cost = if (heard) ((wh - whThere) / paid * 1000).toFloat() else trace.lastOrNull()?.whPerKm ?: usual ?: 0f
        add(TracePoint(meters.toFloat(), altitude, cost, kmh, lat, lon, if (heard) (regen - regenThere).toFloat() else null))
        whThere = wh; paidThere = paidMeters; regenThere = regen
    }

    /** The road goes on to where the ride ended, not to the last full stretch. */
    fun arrive(altitude: Float?, lat: Double, lon: Double) {
        val before = trace.lastOrNull() ?: return
        if (meters - before.meters > 3) put(altitude, null, 0f, lat, lon)
    }

    private fun add(p: TracePoint) {
        trace.add(p)
        shared = null
        if (traceJson.isNotEmpty()) traceJson.append(',')
        traceJson.append('[').append(RideJson.number(p.meters.toDouble(), 0))
            .append(',').append(RideJson.number(p.altitudeM?.toDouble(), 1))
            .append(',').append(RideJson.number(p.whPerKm.toDouble(), 1))
            .append(',').append(RideJson.number(p.speedKmh.toDouble(), 1))
            .append(',').append(RideJson.number(p.lat, 6))
            .append(',').append(RideJson.number(p.lon, 6))
            .append(',').append(RideJson.number(p.regenWh?.toDouble(), 3)).append(']')
    }

    private fun thin() {
        val old = ArrayList(trace)
        trace.clear()
        traceJson.setLength(0)
        spacing *= 2
        add(old[0])
        for (i in 2 until old.size step 2) {
            val a = old[i - 1]
            val b = old[i]
            add(b.copy(whPerKm = (a.whPerKm + b.whPerKm) / 2, speedKmh = (a.speedKmh + b.speedKmh) / 2,
                regenWh = if (a.regenWh == null && b.regenWh == null) null else (a.regenWh ?: 0f) + (b.regenWh ?: 0f)))
        }
        nextPoint = trace.last().meters + spacing
    }

    private fun points() = shared ?: trace.toList().also { shared = it }

    fun progress(nowMs: Long, people: Int, percent: Float?) = RideProgress(
        startMs = startMs, people = people, km = (meters / 1000).toFloat(), movingSeconds = (movingMs / 1000).toInt(),
        totalSeconds = ((nowMs - startMs).coerceAtLeast(0) / 1000).toInt(), wh = (wh * whole).toFloat(), ah = (ah * whole).toFloat(),
        whPerKm = whPerKm, climbM = climb.toFloat(), descentM = descent.toFloat(), maxKmh = (maxMps * 3.6).toFloat(),
        percentUsed = startPercent?.let { s -> percent?.let { (s - it).coerceAtLeast(0f) } } ?: 0f, trace = points(),
        regenWh = knownRegen,
    )

    fun summary(endMs: Long, people: Int, percent: Float?) = RideSummary(
        startMs = startMs, endMs = maxOf(endMs, startMs + movingMs),
        people = if (metersWith[0] == metersWith[1]) people else if (metersWith[1] > metersWith[0]) 2 else 1,
        km = (meters / 1000).toFloat(), movingSeconds = (movingMs / 1000).toInt(), wh = (wh * whole).toFloat(), ah = (ah * whole).toFloat(),
        whPerKm = whPerKm, climbM = climb.toFloat(), descentM = descent.toFloat(),
        avgKmh = if (movingMs > 0) (meters / movingMs * 3600).toFloat() else 0f, maxKmh = (maxMps * 3.6).toFloat(),
        startPercent = startPercent, endPercent = percent, trace = points(),
        regenWh = knownRegen,
    )

    fun save(): String {
        val totals = totals() + doubleArrayOf(spacing, nextPoint)
        return buildString(traceJson.length + 300) {
            append("{\"start\":").append(startMs)
            append(",\"percent\":").append(RideJson.number(startPercent?.toDouble(), 2))
            append(",\"totals\":[").append(totals.joinToString(",") { RideJson.number(it, 4) })
            mark?.let { m -> append("],\"mark\":[").append(m.joinToString(",") { RideJson.number(it, 4) }) }
            append("],\"regen\":[").append(listOf(regen, regenAtMark, whThere, paidThere, regenThere).joinToString(",") { RideJson.number(it, 4) })
            append("],\"trace\":[").append(traceJson).append("]}")
        }
    }

    companion object {
        const val MAX_POINTS = 1000

        fun restore(saved: Any?): OpenRide? {
            val o = saved as? Map<*, *> ?: return null
            val start = o["start"].num() ?: return null
            val t = o["totals"].nums(12) ?: return null
            if (t.indices.any { it != 2 && it != 3 && t[it] < 0 } || t[10] < 1) return null
            val ride = OpenRide(start.toLong())
            ride.setTotals(t)
            ride.mark = o["mark"].nums(10)
            ride.spacing = t[10]; ride.nextPoint = t[11]
            o["regen"].nums(5)?.let { r ->
                ride.regen = r[0]; ride.regenAtMark = r[1]; ride.whThere = r[2]; ride.paidThere = r[3]; ride.regenThere = r[4]
            } ?: run { ride.whThere = ride.wh; ride.paidThere = ride.paidMeters }
            ride.startPercent = o["percent"].num()?.toFloat()
            (o["trace"] as? List<*>)?.forEach { row ->
                val p = row as? List<*> ?: return@forEach
                if (p.size !in 6..7) return@forEach
                ride.add(TracePoint(
                    p[0].num()?.toFloat() ?: return@forEach, p[1].num()?.toFloat(), p[2].num()?.toFloat() ?: 0f,
                    p[3].num()?.toFloat() ?: 0f, p[4].num() ?: return@forEach, p[5].num() ?: return@forEach,
                    p.getOrNull(6).num()?.toFloat(),
                ))
            }
            return ride
        }
    }
}
