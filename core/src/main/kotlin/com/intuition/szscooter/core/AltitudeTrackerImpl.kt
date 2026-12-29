package com.intuition.szscooter.core

import com.intuition.szscooter.core.ride.SpeedMeter
import com.intuition.szscooter.core.ride.metersBetween
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * GPS altitude goes through a Kalman filter on altitude, slope and the slow error of GPS itself. Vertical speed is slope times road speed, so
 * a scooter that stands still cannot climb however much the GPS altitude wanders. With a barometer, the air pressure
 * gives the shape of the road and GPS only its height above the sea; the climb is then counted on pressure alone.
 */
class AltitudeTrackerImpl : AltitudeTracker {
    private val meter = SpeedMeter()
    private var lastFix: GpsFix? = null
    private var lastSpeed = 0.0

    // Altitude (m), slope (m per m of road), what GPS is off by at the moment (m), and their covariance.
    private var h = Double.NaN
    private var slope = 0.0
    private var off = 0.0
    private var phh = 0.0
    private var phs = 0.0
    private var pss = 0.0
    private var pho = 0.0
    private var pso = 0.0
    private var poo = 0.0
    private var gpsError = 8.0
    private var firstAltitudeMs = 0L
    private var rejected = 0
    private val gpsClimb = Hysteresis()

    private var lastPressure = Float.NaN
    private var same = 0
    private var baroMs = Long.MIN_VALUE
    private var baro = Double.NaN
    private var bias = Double.NaN
    private var biasVar = 0.0
    private var biasMs = 0L
    private val baroClimb = Hysteresis()

    private var up = 0.0
    private var down = 0.0
    private var newest = Long.MIN_VALUE

    override val climbM get() = up.toFloat()
    override val descentM get() = down.toFloat()
    override val altitudeM: Float?
        get() = when {
            hasBaro() && !bias.isNaN() -> (baro + bias).toFloat()
            !h.isNaN() -> h.toFloat()
            else -> null
        }

    /** The shape of the road comes from the air pressure, not from GPS. */
    val byPressure get() = hasBaro()

    private fun hasBaro() = !baro.isNaN() && newest - baroMs <= 10_000

    override fun onPressure(timeMs: Long, hPa: Float) {
        if (hPa.isNaN() || hPa < 300 || hPa > 1200) return
        // A working sensor always flickers a little. One stuck on a value would hide every climb: GPS takes over.
        same = if (hPa == lastPressure) same + 1 else 0
        lastPressure = hPa
        if (same >= STUCK_READINGS) return
        val z = 44_330.77 * (1 - (hPa / 1013.25).pow(0.190263))
        val dt = if (baro.isNaN()) -1.0 else (timeMs - baroMs) / 1000.0
        if (baro.isNaN() || dt < -5 || dt > 60) {
            // First reading, or a long silence during which the weather may have changed: start the count again.
            baro = z
            baroClimb.restart()
            if (dt > 600) bias = Double.NaN else biasVar += 25.0
        } else if (dt <= 0) return
        else baro += (z - baro) * (1 - exp(-dt / 3.0))
        if (!hasBaroBefore(timeMs)) baroClimb.restart()
        baroMs = timeMs
        newest = if (dt < -5) timeMs else maxOf(newest, timeMs)
        count(baroClimb, baro, 3.0)
    }

    private fun hasBaroBefore(timeMs: Long) = baroMs != Long.MIN_VALUE && timeMs - baroMs <= 10_000

    override fun onGps(fix: GpsFix) {
        val last = lastFix
        val dt = if (last == null) 0.0 else (fix.timeMs - last.timeMs) / 1000.0
        if (last != null && dt <= 0 && dt > -5) return
        val v = meter.onFix(fix)
        val road = when {
            last == null || dt < 0 -> 0.0
            dt <= 5 -> (v + lastSpeed) / 2 * dt
            else -> metersBetween(last, fix)
        }
        lastFix = fix
        lastSpeed = v
        newest = if (dt < 0) fix.timeMs else maxOf(newest, fix.timeMs)
        if (dt < 0 || dt > 600) h = Double.NaN
        val before = h
        if (!h.isNaN()) predict(road, dt)

        val z = fix.altitudeM ?: return
        if (z.isNaN() || abs(z) > 9000) return
        val error = (fix.altitudeAccuracyM?.takeIf { it > 0 } ?: (1.5f * fix.accuracyM)).toDouble().coerceIn(3.0, 100.0)
        val r = error * error * QUICK * QUICK
        if (h.isNaN()) {
            h = z
            slope = 0.0
            off = 0.0
            phh = error * error
            phs = 0.0
            pho = 0.0
            pso = 0.0
            poo = error * error * SLOW * SLOW
            pss = SLOPE * SLOPE
            gpsError = error
            firstAltitudeMs = fix.timeMs
            gpsClimb.restart()
        } else {
            gpsError += (error - gpsError) * 0.05
            correct(z, r)
        }
        correctBias(fix.timeMs, z, 30 * error * error)
        // Standing still, the altitude is only becoming better known: that is no climb.
        if (road == 0.0 && !before.isNaN()) gpsClimb.shift(h - before)

        val settled = sqrt(phh) < 3.0 || fix.timeMs - firstAltitudeMs > 20_000
        if (!settled || hasBaro()) gpsClimb.restart()
        if (!hasBaro()) count(gpsClimb, h, (1.5 * gpsError).coerceIn(6.0, 25.0))
    }

    private fun predict(road: Double, dt: Double) {
        val keep = exp(-road / SLOPE_LENGTH)
        val reach = SLOPE_LENGTH * (1 - keep)
        h += slope * reach
        slope *= keep
        val hold = exp(-dt / SLOW_SECONDS)
        off *= hold
        pho = hold * (pho + reach * pso)
        pso *= keep * hold
        poo = hold * hold * poo + (1 - hold * hold) * gpsError * gpsError * SLOW * SLOW
        phh += 2 * reach * phs + reach * reach * pss + 0.0002 * dt + 
            2 * SLOPE * SLOPE * road * minOf(road * road / (3 * SLOPE_LENGTH), SLOPE_LENGTH)
        phs = keep * (phs + reach * pss)
        pss = keep * keep * pss + SLOPE * SLOPE * (1 - keep * keep)
    }

    private fun correct(z: Double, r0: Double) {
        val innovation = z - h - off
        val ch = phh + pho
        val cs = phs + pso
        val co = pho + poo
        var r = r0
        val limit = 9 * (ch + co + r)
        if (innovation * innovation > limit) {
            // A jump: distrust it, unless it stays.
            if (++rejected < 15) r *= innovation * innovation / limit * 4
        } else rejected = 0
        val s = ch + co + r
        h += ch / s * innovation
        off += co / s * innovation
        slope = (slope + cs / s * innovation).coerceIn(-0.25, 0.25)
        phh -= ch * ch / s
        phs -= ch * cs / s
        pho -= ch * co / s
        pss -= cs * cs / s
        pso -= cs * co / s
        poo -= co * co / s
    }

    private fun correctBias(timeMs: Long, z: Double, r: Double) {
        if (!hasBaro()) return
        if (bias.isNaN()) {
            bias = z - baro
            biasVar = r / 30
        } else {
            // The weather moves the pressure by a few metres an hour.
            biasVar += 0.00003 * ((timeMs - biasMs) / 1000.0).coerceIn(0.0, 3600.0)
            val k = biasVar / (biasVar + r)
            bias += k * (z - baro - bias)
            biasVar *= 1 - k
        }
        biasMs = timeMs
    }

    private fun count(hysteresis: Hysteresis, altitude: Double, threshold: Double) {
        val d = hysteresis.step(altitude, threshold)
        if (d > 0) up += d else down -= d
    }

    /** Counts a change of direction only once it is larger than the threshold, then counts all of it. */
    private class Hysteresis {
        private var mark = Double.NaN
        private var direction = 0

        fun restart() { mark = Double.NaN; direction = 0 }

        fun shift(d: Double) { mark += d }

        fun step(x: Double, threshold: Double): Double {
            if (mark.isNaN()) { mark = x; return 0.0 }
            val d = x - mark
            val goesOn = direction != 0 && d * direction > 0
            if (!goesOn && abs(d) < threshold) return 0.0
            direction = if (d > 0) 1 else -1
            mark = x
            return d
        }
    }

    private companion object {
        /** Usual slope of a road, and the distance over which it changes. */
        const val SLOPE = 0.035
        const val STUCK_READINGS = 15
        const val SLOPE_LENGTH = 300.0
        /**
         * GPS altitude is off by a slow part, which lasts this long, and a quick one; both as shares of the error it
         * claims. The quick one is overstated on purpose: the filter then stays calm whatever the kind of error.
         */
        const val SLOW_SECONDS = 15.0
        const val SLOW = 0.6
        const val QUICK = 2.4
    }
}
