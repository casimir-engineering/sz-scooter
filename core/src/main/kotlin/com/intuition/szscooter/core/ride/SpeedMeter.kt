package com.intuition.szscooter.core.ride

import com.intuition.szscooter.core.GpsFix
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot

internal fun metersBetween(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val rad = PI / 180
    return 6_371_000.0 * hypot((lat2 - lat1) * rad, (lon2 - lon1) * rad * cos((lat1 + lat2) / 2 * rad))
}

internal fun metersBetween(a: GpsFix, b: GpsFix) = metersBetween(a.lat, a.lon, b.lat, b.lon)

/** Speed in m/s from the receiver's own Doppler speed, or from the positions when a fix has none. */
internal class SpeedMeter {
    private var anchor: GpsFix? = null
    private var speed = 0.0

    fun onFix(fix: GpsFix): Double {
        val doppler = fix.speedMps?.toDouble()
        if (doppler != null && doppler >= 0 && doppler <= MAX_MPS) {
            anchor = fix
            speed = doppler
        } else {
            val from = anchor
            val dt = if (from == null) 0.0 else (fix.timeMs - from.timeMs) / 1000.0
            if (from == null || dt <= 0 || dt > 15) {
                anchor = fix
                speed = 0.0
            } else if (dt >= 2.5) {
                // A position wanders by itself: only a move clearly larger than that is a move.
                val d = metersBetween(from, fix)
                val wander = maxOf(from.accuracyM, fix.accuracyM) * if (speed == 0.0) 1.2 else 0.4
                val moved = d > maxOf(5.0, wander)
                val v = d / dt
                if (moved && v <= MAX_MPS) speed = if (speed == 0.0) v else 0.4 * speed + 0.6 * v
                else speed = if (dt >= 5) 0.0 else minOf(speed, v)
                if (moved || dt >= 10) anchor = fix
            }
        }
        return if (speed < STILL_MPS) 0.0 else speed
    }

    companion object {
        /** Under 1.5 km/h it is GPS drift, not riding. */
        const val STILL_MPS = 1.5 / 3.6
        const val MAX_MPS = 35.0
    }
}
