package com.intuition.szscooter.core.battery

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Extended Kalman filter for the average cell of the pack: how full it is, how much it holds, how it sags, and how its
 * rest voltage differs from the typical curve, all learned together so that each doubt is weighed against the others.
 *
 * Current is positive when leaving the battery.
 */
internal class ChargeFilter(val curve: CellCurve, labelAh: Double, labelSigma: Double) {
    /** State and covariance; see the companion for the order. */
    val x = DoubleArray(N)
    val p = DoubleArray(N * N)

    /** Resistance of one cell at 25 degrees that the learned factors R and K multiply, ohms. */
    var ohmUnit = curve.dropPerC / labelAh
        private set
    /** Average current over the last minute or so, and its average size. */
    var flow = 0.0
        private set
    var load = 0.0
        private set
    private var lastI = 0.0
    private var lastV = 0.0
    private var oddSeconds = 0.0
    /** Lowest steady current lately, or not a number before the first. */
    private var floor = Double.NaN

    private val g = DoubleArray(N)
    private val h = DoubleArray(N)

    init {
        x[Z] = 0.6; p[Z * N + Z] = 0.16
        p[V1 * N + V1] = 1e-4; p[V2 * N + V2] = 1e-4
        x[U] = 1 / labelAh; p[U * N + U] = sq(labelSigma / labelAh)
        p[B * N + B] = sq(0.2)
        x[R] = 1.0; p[R * N + R] = sq(0.45)
        x[K] = 1.0; p[K * N + K] = sq(0.45)
        for (a in 0 until SH) for (b in 0 until SH) p[(S0 + a) * N + S0 + b] = curve.shapeCov(a, b)
    }

    val z get() = x[Z]
    val zSigma get() = sqrt(p[Z * N + Z])
    val capacityAh get() = 1 / x[U]
    /** Relative doubt about the capacity. */
    val capacitySigma get() = sqrt(p[U * N + U]) / x[U]

    /** A new label: moves the capacity's starting point, as long as little has been learned. */
    fun relabel(labelAh: Double, labelSigma: Double) {
        x[U] = 1 / labelAh
        for (i in 0 until N) { p[U * N + i] = 0.0; p[i * N + U] = 0.0 }
        p[U * N + U] = sq(labelSigma / labelAh)
    }

    /** Rest voltage of this pack's cells at charge [z], with what was learned about its shape. */
    fun rest(z: Double): Double {
        var v = curve.volts(z)
        CellCurve.shapeAt(z) { k, w -> v += w * x[S0 + k] }
        return v
    }

    fun slope(z: Double): Double {
        val a = min(z, 1.0 - D)
        return max((rest(a + D) - rest(a - D)) / (2 * D), 0.02)
    }

    /** Resistance factor for cold and for a nearly empty cell. */
    private fun shape(z: Double, tempC: Double) = cold(tempC) * low(z)
    private fun low(z: Double) = 1 + 0.9 * exp(-max(z, 0.0) / 0.06)

    /** Whole sag per amp of one cell under a load that has lasted, ohms. */
    fun sagOhm(z: Double, tempC: Double) = ohmUnit * shape(z, tempC) * (x[R] + x[K] * (F1 + F2))
    fun quickOhm(z: Double, tempC: Double) = ohmUnit * shape(z, tempC) * x[R]

    /** One second or so of normal running. */
    fun step(i: Double, v: Double, dt: Double, tempC: Double) {
        val jump = i - lastI
        val fastBefore = x[V1]
        val unsure = if (dt > 5) max(0.3 * abs(jump), 0.5 + 0.4 * load) else 0.3 * abs(jump)
        predict((i + lastI) / 2, dt, tempC, unsure * dt / 3600)
        val e = 1 - exp(-dt / 40)
        flow += e * (i - flow)
        load += e * (abs(i) - load)
        val om = ohmUnit * shape(x[Z], tempC)
        // A sudden change of current shows the quick resistance directly, whatever the charge is.
        if (dt < 3.5 && abs(jump) > 3) {
            h.fill(0.0)
            h[R] = -om * jump
            val dv = v - lastV + (x[V1] - fastBefore)
            correct(dv - h[R] * x[R], sq(0.003) + sq(0.12 * jump * om * x[R]))
        }
        observe(i, v, jump, om, dt)
        lastI = i
        lastV = v
    }

    private fun predict(i: Double, dt: Double, tempC: Double, ahNoise: Double) {
        val hours = dt / 3600
        val om = ohmUnit * shape(x[Z], tempC)
        val real = i - x[B]
        val a1 = exp(-dt / T1)
        val a2 = exp(-dt / T2)
        val moved = real * hours * x[U]
        // Row by row, because only three rows of the transition differ from "stays as it was".
        val zu = -real * hours
        val zb = x[U] * hours
        val k1 = (1 - a1) * F1 * om * real
        val k2 = (1 - a2) * F2 * om * real
        for (c in 0 until N) {
            p[Z * N + c] += zu * p[U * N + c] + zb * p[B * N + c]
            p[V1 * N + c] = a1 * p[V1 * N + c] + k1 * p[K * N + c]
            p[V2 * N + c] = a2 * p[V2 * N + c] + k2 * p[K * N + c]
        }
        for (r in 0 until N) {
            val o = r * N
            p[o + Z] += zu * p[o + U] + zb * p[o + B]
            p[o + V1] = a1 * p[o + V1] + k1 * p[o + K]
            p[o + V2] = a2 * p[o + V2] + k2 * p[o + K]
        }
        x[Z] -= moved
        x[V1] = a1 * x[V1] + k1 * x[K]
        x[V2] = a2 * x[V2] + k2 * x[K]
        // The two sag states also carry the slow errors of the model itself, so they never become certain.
        val sag = load * om
        add(V1, sq(0.002 + 0.15 * sag * F1) * (1 - a1 * a1))
        add(V2, sq(curve.wander + 0.2 * sag * F2) * (1 - a2 * a2))
        // The last few amp-hours of a charge partly go into heat and balancing, not into the cells.
        val lost = if (moved < 0 && x[Z] > 0.96) 0.1 else 0.012
        add(Z, sq(ahNoise * x[U]) + sq(lost) * abs(moved))
        add(U, sq(0.004 * x[U]) * hours / 24)
        add(B, sq(0.01) * hours)
        add(R, sq(0.01) * hours)
        add(K, sq(0.02) * hours)
        for (k in 0 until SH) add(S0 + k, sq(0.0002) * hours)
    }

    private fun observe(i: Double, v: Double, jump: Double, om: Double, dt: Double) {
        // Where the curve is steep, a hair's breadth of charge is many millivolts: do not take the voltage at its word.
        val steep = max(0.0, slope(x[Z]) - 1.3)
        val noise = sq(0.002) + sq(0.05 * i * om * x[R]) + sq(0.3 * jump * om * x[R]) + 30 * sq(0.01 * steep) +
            // How a loaded battery sags is known only roughly, and wrong the same way for minutes on end.
            150 * sq(0.1 * load * om * (x[R] + x[K]))
        // When the charge is wide open the curve is far from straight: find the best point first, then linearise there.
        val at = if (p[Z * N + Z] > sq(0.03)) likeliest(i, v, om, noise) else x[Z]
        val err = linearise(at, i, v, om)
        val spread = sqrt(variance() + noise)
        oddSeconds = if (abs(err) > 5 * spread) oddSeconds + dt else max(0.0, oddSeconds - dt)
        if (oddSeconds > 60) {
            // The model and the battery have parted (another battery, a charge that went unseen): look again.
            forgetCharge(x[Z], 0.35)
            oddSeconds = 0.0
            correct(linearise(likeliest(i, v, om, noise), i, v, om), noise)
            return
        }
        tally(err, spread * spread)
        val far = max(1.0, abs(err) / (4 * spread))
        correct(err, noise + (far * far - 1) * (variance() + noise))
    }

    /** Fills [h] for a voltage reading, linearised at charge [at]; returns the surprise in volts. */
    private fun linearise(at: Double, i: Double, v: Double, om: Double): Double {
        h.fill(0.0)
        val s = slope(at)
        h[Z] = s; h[V1] = -1.0; h[V2] = -1.0; h[R] = -i * om
        CellCurve.shapeAt(at) { k, w -> h[S0 + k] = w }
        return v - (rest(at) + s * (x[Z] - at) - x[V1] - x[V2] - i * om * x[R])
    }

    private fun variance(): Double {
        var t = 0.0
        for (r in 0 until N) if (h[r] != 0.0) for (c in 0 until N) t += h[r] * p[r * N + c] * h[c]
        return t
    }

    private fun likeliest(i: Double, v: Double, om: Double, noise: Double): Double {
        val seen = v + x[V1] + x[V2] + i * om * x[R]
        val others = noise + p[V1 * N + V1] + p[V2 * N + V2] + sq(i * om) * p[R * N + R]
        val pz = p[Z * N + Z]
        var best = x[Z]
        var cost = Double.MAX_VALUE
        for (k in -4..208) {
            val c = k / 200.0
            var shape = 0.0
            CellCurve.shapeAt(c) { j, w -> shape += w * w * p[(S0 + j) * N + S0 + j] }
            val e = sq(c - x[Z]) / pz + sq(seen - rest(c)) / (others + shape)
            if (e < cost) { cost = e; best = c }
        }
        return best
    }

    /** One scalar measurement whose sensitivity is in [h]. */
    private fun correct(err: Double, noise: Double) {
        var s = noise
        for (r in 0 until N) {
            var t = 0.0
            for (c in 0 until N) t += p[r * N + c] * h[c]
            g[r] = t
            s += h[r] * t
        }
        for (r in 0 until N) x[r] += g[r] / s * err
        for (r in 0 until N) for (c in r until N) {
            val n = p[r * N + c] - g[r] * g[c] / s
            p[r * N + c] = n
            p[c * N + r] = n
        }
        for (r in 0 until N) if (p[r * N + r] < 1e-14) p[r * N + r] = 1e-14
        if (x[Z] !in -0.05..1.03) forgetCharge(x[Z].coerceIn(-0.05, 1.03), 0.02) // off the scale: teach nothing by it
        x[U] = x[U].coerceIn(1 / 400.0, 1 / 2.0)
        x[B] = x[B].coerceIn(-0.6, 0.6)
        x[R] = x[R].coerceIn(0.1, 8.0)
        x[K] = x[K].coerceIn(0.0, 6.0)
        for (k in 0 until SH) {
            val most = 3 * sqrt(curve.shapeCov(k, k))
            x[S0 + k] = x[S0 + k].coerceIn(-most, most)
        }
    }

    /**
     * Standing with a steady small current [level]: what is left is the meter's own zero error plus whatever little the
     * scooter draws. The draw can only add, so the lowest level seen lately is the one that counts.
     */
    fun standing(level: Double) {
        floor = if (floor.isNaN()) level else min(level, floor + 0.01)
        if (level > floor + 0.1) return
        h.fill(0.0)
        h[B] = 1.0
        p[B * N + B] = max(p[B * N + B], sq(0.05))
        correct(floor - 0.04 - x[B], sq(if (floor > 0.35) 0.3 else 0.12))
    }

    /** Hours that went by unseen, for the slow states only; the charge is handled by the caller. */
    private fun settle(seconds: Double, tempC: Double) {
        val chargeSigma = p[Z * N + Z]
        val wasZ = x[Z]
        val keep = x[B]
        predict(keep, seconds, tempC, 0.0) // no net current
        x[Z] = wasZ
        p[Z * N + Z] = max(p[Z * N + Z], chargeSigma)
        flow = 0.0; load = 0.0; lastI = 0.0
    }

    /** How well this filter has foretold the voltage since the last gap, as a log likelihood. */
    var score = 0.0
        private set

    /** Everything this filter knows, in a second one that can go its own way. */
    private fun twin(): ChargeFilter {
        val t = ChargeFilter(curve, 1.0, 1.0)
        x.copyInto(t.x)
        p.copyInto(t.p)
        t.ohmUnit = ohmUnit; t.flow = flow; t.load = load
        t.lastI = lastI; t.lastV = lastV; t.oddSeconds = oddSeconds; t.floor = floor; t.score = score
        return t
    }

    /**
     * First reading after a gap. [parked]: nothing was moving when we last saw it. [chargingNow]: it is on the charger,
     * perhaps only just.
     *
     * This filter goes on as if nothing had happened: then the long rest makes this the most valuable reading there is,
     * because the charge counted before the gap still holds. The returned one has looked for the charge afresh, as after
     * a charge nobody saw. Both should run side by side until their [score]s tell which is right. Null: the gap was short.
     */
    fun resume(seconds: Double, i: Double, v: Double, tempC: Double, parked: Boolean, chargingNow: Boolean): ChargeFilter? {
        val before = flow
        settle(seconds, tempC)
        val hours = seconds / 3600
        val om = ohmUnit * shape(x[Z], tempC)
        val noise = sq(0.002) + sq(0.25 * i * om * (x[R] + x[K]))
        lastI = i; lastV = v
        oddSeconds = 0.0
        score = 0.0
        if (!parked && seconds < 900) {
            x[Z] -= before * hours * x[U] * 0.7
            add(Z, sq(max(abs(before), 6.0) * 0.7 * hours * x[U]))
            correct(linearise(likeliest(i, v, om, noise), i, v, om), noise)
            return null
        }
        add(Z, sq(0.003 + 0.0008 * hours / 24 + (if (parked) 0.0 else 0.03) + if (chargingNow) 0.02 else 0.0))
        val err = linearise(x[Z], i, v, om)
        val spread = variance() + noise
        val fresh = twin()
        fresh.reopen(err, i, v, om, noise)
        fresh.score += if (seconds < 600) -4.0 else -1.2
        linearise(x[Z], i, v, om)
        tally(err, spread)
        correct(err, noise)
        return fresh
    }

    /**
     * First reading after a gap during which the board went on counting: [out] Ah left and [into] Ah came in. How far
     * the rest voltage moved for that many Ah is what tells the capacity best, above all after a charge.
     */
    fun bridge(out: Double, into: Double, seconds: Double, i: Double, v: Double, tempC: Double, parked: Boolean) {
        val sag = load * ohmUnit * shape(x[Z], tempC) * x[K]
        settle(seconds, tempC)
        if (!parked && seconds < 3600) { add(V1, sq(0.3 * sag * F1)); add(V2, sq(0.3 * sag * F2)) }
        val hours = seconds / 3600
        val gone = out - into + DRAIN * hours
        for (c in 0 until N) p[Z * N + c] -= gone * p[U * N + c]
        for (r in 0 until N) p[r * N + Z] -= gone * p[r * N + U]
        x[Z] -= gone * x[U]
        add(Z, sq(0.003) + sq(x[U]) * (sq(METER * (out + into)) + sq(DRAIN_SIGMA * hours)))
        val om = ohmUnit * shape(x[Z], tempC)
        // For hours after a charge the voltage stays a little high.
        val high = 0.005 * min(1.0, into * x[U] / 0.1)
        val noise = sq(0.002) + sq(high) + sq(0.25 * i * om * (x[R] + x[K]))
        lastI = i; lastV = v
        oddSeconds = 0.0
        score = 0.0
        correct(linearise(if (zSigma > 0.03) likeliest(i, v, om, noise) else x[Z], i, v, om), noise)
    }

    /** The same battery seen as another kind of cell, or as the same one better known: charge and capacity start from [fit]. */
    fun refit(kind: CellCurve, fit: RestLog.Fit): ChargeFilter {
        val t = ChargeFilter(kind, 1.0, 1.0)
        for (a in V1..K) if (a != U) {
            t.x[a] = x[a]
            for (b in V1..K) if (b != U) t.p[a * N + b] = p[a * N + b]
        }
        t.x[Z] = fit.charge; t.x[U] = fit.perAh
        t.p[Z * N + Z] = fit.varCharge; t.p[U * N + U] = fit.varPerAh
        t.p[Z * N + U] = fit.cov; t.p[U * N + Z] = fit.cov
        t.ohmUnit = ohmUnit; t.flow = flow; t.load = load
        t.lastI = lastI; t.lastV = lastV; t.floor = floor
        return t
    }

    private fun reopen(err: Double, i: Double, v: Double, om: Double, noise: Double) {
        if (err > 0) forgetCharge(max(0.93, x[Z]), 0.22) else forgetCharge(max(x[Z] - 0.2, 0.1), 0.25)
        val e = linearise(likeliest(i, v, om, noise), i, v, om)
        tally(e, variance() + noise)
        correct(e, noise)
    }

    private fun tally(err: Double, variance: Double) { score -= 0.5 * (min(err * err / variance, 25.0) + ln(variance)) }

    /** First reading ever. The sag a moving scooter has already built up is unknown, so allow for it. */
    fun begin(i: Double, v: Double, tempC: Double) {
        val om = ohmUnit * shape(0.5, tempC)
        x[V1] = 0.6 * F1 * om * i
        x[V2] = 0.4 * F2 * om * i
        p[V1 * N + V1] = sq(0.003 + 0.5 * F1 * om * abs(i))
        p[V2 * N + V2] = sq(curve.wander + 0.003 + 0.5 * F2 * om * abs(i))
        lastI = i; lastV = v
        val noise = sq(0.002)
        correct(linearise(likeliest(i, v, om, noise), i, v, om), noise)
    }

    private fun forgetCharge(mean: Double, sigma: Double) {
        for (k in 0 until N) { p[Z * N + k] = 0.0; p[k * N + Z] = 0.0 }
        x[Z] = mean
        p[Z * N + Z] = sigma * sigma
    }

    /** Variance of any quantity that depends on the state through [grad]. */
    fun varianceOf(grad: DoubleArray): Double {
        var t = 0.0
        for (r in 0 until N) if (grad[r] != 0.0) for (c in 0 until N) t += grad[r] * p[r * N + c] * grad[c]
        return max(t, 0.0)
    }

    private fun add(i: Int, v: Double) { p[i * N + i] += v }

    fun save(): Map<String, Any?> {
        val half = DoubleArray(N * (N + 1) / 2)
        var n = 0
        for (r in 0 until N) for (c in r until N) half[n++] = p[r * N + c]
        return mapOf("x" to x, "p" to half, "more" to doubleArrayOf(ohmUnit, flow, load, lastI, lastV, oddSeconds, if (floor.isNaN()) 99.0 else floor))
    }

    /** False when the saved numbers cannot be this filter's. */
    fun load(m: Map<*, *>): Boolean {
        val sx = numbers(m["x"], N) ?: return false
        val sp = numbers(m["p"], N * (N + 1) / 2) ?: return false
        val more = numbers(m["more"], 7) ?: return false
        if (sx[U] <= 0 || more[0] <= 0) return false
        sx.copyInto(x)
        var n = 0
        for (r in 0 until N) for (c in r until N) { p[r * N + c] = sp[n]; p[c * N + r] = sp[n]; n++ }
        for (r in 0 until N) if (p[r * N + r] <= 0) return false
        ohmUnit = more[0]; flow = more[1]; load = more[2]; lastI = more[3]; lastV = more[4]; oddSeconds = more[5]
        floor = if (more[6] < 50) more[6] else Double.NaN
        return true
    }

    companion object {
        /** Charge 0..1; quick and slow sag, volts; 1/capacity, 1/Ah; the meter's zero error, A; resistance factors. */
        const val Z = 0
        const val V1 = 1
        const val V2 = 2
        const val U = 3
        const val B = 4
        const val R = 5
        const val K = 6
        /** From here on: volts to add to the typical curve at each learned knot. */
        const val S0 = 7
        val SH = CellCurve.SHAPES
        val N = S0 + SH

        private const val T1 = 20.0
        private const val T2 = 700.0
        private const val F1 = 0.4
        private const val F2 = 0.5
        private const val D = 0.015
        /** Doubt about the scale of the board's Ah counters. */
        private const val METER = 0.03
        /** What a parked scooter and its board draw, too little for the counters to see, A. */
        const val DRAIN = 0.018
        const val DRAIN_SIGMA = 0.012

        fun cold(tempC: Double) = exp(2000 * (1 / (tempC.coerceIn(-20.0, 60.0) + 273.15) - 1 / 298.15))
        fun sq(v: Double) = v * v

        fun numbers(v: Any?, size: Int): DoubleArray? {
            val l = v as? List<*> ?: return null
            if (l.size != size) return null
            return DoubleArray(size) { (l[it] as? Double)?.takeIf(Double::isFinite) ?: return null }
        }
    }
}
