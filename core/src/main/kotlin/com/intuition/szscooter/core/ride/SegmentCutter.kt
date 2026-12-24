package com.intuition.szscooter.core.ride

import com.intuition.szscooter.core.Segment
import kotlin.math.abs

/**
 * Cuts the road into stretches of about 300 m. A stretch ends at a stop, or where the scooter goes about as fast as
 * where it began, so that the energy put into speeding up is not mistaken for the cost of the road.
 */
internal class SegmentCutter {
    private var people = 0
    private var startMs = 0L
    private var startWh = 0.0
    private var startSpeedSq = 0.0
    private var meters = 0.0
    private var poorMeters = 0.0
    private var speedSqMeters = 0.0
    private var climb = 0.0
    private var descent = 0.0
    private var stoppedSince = 0L
    /** Best known altitude now; NaN when unknown. */
    var height = Double.NaN
    private var startHeight = Double.NaN
    private var bad = false

    /** Something was missing: this stretch teaches nothing. */
    fun spoil() { bad = true }

    fun restart(timeMs: Long, wh: Double, speed: Double, people: Int) {
        this.people = people
        startMs = timeMs
        startWh = wh
        startSpeedSq = speed * speed
        meters = 0.0
        poorMeters = 0.0
        speedSqMeters = 0.0
        climb = 0.0
        descent = 0.0
        stoppedSince = 0
        startHeight = height
        bad = false
    }

    fun climbed(up: Double, down: Double) { climb += up; descent += down }

    /** One step of road from speed [v0] to [v1]; [wh] is the energy counter at [timeMs]. Returns a finished stretch. */
    fun step(timeMs: Long, ds: Double, v0: Double, v1: Double, wh: Double, poorGps: Boolean): Segment? {
        meters += ds
        if (poorGps) poorMeters += ds
        speedSqMeters += ds * (v0 * v0 + v1 * v1) / 2

        if (v1 == 0.0) {
            if (stoppedSince == 0L) stoppedSince = timeMs
            // Parked: what it spends now says nothing about the road.
            if (timeMs - stoppedSince > 180_000 || meters < 20) { restart(timeMs, wh, v1, people); stoppedSince = timeMs; return null }
        } else stoppedSince = 0

        val sameSpeed = abs(v1 * v1 - startSpeedSq) < 15
        val done = meters >= 450 || meters >= 250 && sameSpeed || meters >= 150 && v1 == 0.0
        return if (done) cut(timeMs, wh, v1, people) else null
    }

    /** Ends the stretch here and starts the next one with [next] aboard. */
    fun cut(timeMs: Long, wh: Double, speed: Double, next: Int): Segment? {
        val good = !bad && meters in 150.0..600.0 && poorMeters < 0.2 * meters && people in 1..2 && timeMs > startMs
        // The counted climb comes late, once a hill is certain. What this stretch cost depends on the height it gained,
        // so that is what it is judged by: counted climb minus descent is made to agree with it.
        val gained = height - startHeight
        if (!gained.isNaN()) {
            climb = maxOf(climb, gained)
            descent = climb - gained
        }
        val segment = if (!good) null else Segment(
            people, meters.toFloat(), (timeMs - startMs) / 1000f, speedSqMeters.toFloat(),
            climb.toFloat(), descent.toFloat(), (wh - startWh).toFloat(),
        )
        restart(timeMs, wh, speed, next)
        return segment
    }
}
