package com.intuition.szscooter.core.battery

import com.intuition.szscooter.core.Chemistry
import kotlin.math.exp

/**
 * Rest voltage of a typical cell against its charge z, where z = 1 is [fullV] at rest and z = 0 is [emptyV] at rest.
 * Real cells of one chemistry differ by tens of millivolts in between; the filter learns that difference at [KNOTS],
 * starting from a spread of [shapeSigma].
 */
internal class CellCurve private constructor(
    val chemistry: Chemistry,
    val emptyV: Double,
    /** Highest voltage the charger brings a cell to. */
    val chargeV: Double,
    /** How far, in volts, a cell can sit off the curve for minutes to hours (hysteresis, slow settling). */
    val wander: Double,
    /** Prior charge transfer + ohmic resistance times capacity, in volts: a big cell has a small resistance. */
    val dropPerC: Double,
    /** Likely distance from the curve at [SIGMA_AT], volts. */
    private val shapeSigma: DoubleArray,
    zs: DoubleArray,
    vs: DoubleArray,
) {
    private val table = DoubleArray(N + 1)

    init {
        // Monotone cubic (Fritsch-Carlson) through the points.
        val n = zs.size
        val d = DoubleArray(n - 1) { (vs[it + 1] - vs[it]) / (zs[it + 1] - zs[it]) }
        val m = DoubleArray(n) {
            when (it) { 0 -> d[0]; n - 1 -> d[n - 2]; else -> 2 * d[it - 1] * d[it] / (d[it - 1] + d[it]) }
        }
        var k = 0
        for (i in 0..N) {
            val z = i.toDouble() / N
            while (k < n - 2 && z > zs[k + 1]) k++
            val h = zs[k + 1] - zs[k]
            val t = (z - zs[k]) / h
            val t2 = t * t
            val t3 = t2 * t
            table[i] = (2 * t3 - 3 * t2 + 1) * vs[k] + (t3 - 2 * t2 + t) * h * m[k] +
                (-2 * t3 + 3 * t2) * vs[k + 1] + (t3 - t2) * h * m[k + 1]
        }
    }

    /** The charge at which this curve rests at [v]. */
    fun chargeAt(v: Double): Double {
        var low = -0.05
        var high = 1.05
        repeat(20) { val m = (low + high) / 2; if (volts(m) < v) low = m else high = m }
        return high
    }

    /** Continues in a straight line past both ends. */
    fun volts(z: Double): Double {
        val x = z * N
        val i = x.toInt().coerceIn(0, N - 1)
        return table[i] + (table[i + 1] - table[i]) * (x - i)
    }

    /** Prior covariance of the learned correction between knots a and b. */
    fun shapeCov(a: Int, b: Int): Double {
        val far = KNOTS[a + 1] - KNOTS[b + 1]
        // Broad differences between makes of cell, plus small ripples that say nothing about their neighbours.
        return sigma(KNOTS[a + 1]) * sigma(KNOTS[b + 1]) *
            (exp(-0.5 * far * far / (BROAD * BROAD)) + RIPPLE * exp(-0.5 * far * far / (NARROW * NARROW)))
    }

    private fun sigma(z: Double): Double {
        var i = 0
        while (i < SIGMA_AT.size - 2 && z > SIGMA_AT[i + 1]) i++
        val t = ((z - SIGMA_AT[i]) / (SIGMA_AT[i + 1] - SIGMA_AT[i])).coerceIn(0.0, 1.0)
        return shapeSigma[i] * (1 - t) + shapeSigma[i + 1] * t
    }

    companion object {
        private const val N = 200
        /** The first and last are fixed at zero correction; the ones between are learned. */
        val KNOTS = doubleArrayOf(
            0.0, 0.02, 0.05, 0.09, 0.14, 0.20, 0.27, 0.35, 0.43, 0.51, 0.59, 0.67, 0.75, 0.83, 0.91, 0.96, 1.0,
        )
        private val SIGMA_AT = doubleArrayOf(0.0, 0.04, 0.10, 0.20, 0.32, 0.45, 0.58, 0.71, 0.85, 0.95, 1.0)
        /** Width in charge of the broad differences and of the ripples, and the ripples' share of the variance. */
        private const val BROAD = 0.2
        private const val NARROW = 0.05
        private const val RIPPLE = 0.06
        val SHAPES = KNOTS.size - 2

        private val NMC = CellCurve(
            Chemistry.NMC, 3.0, 4.2, 0.003, 0.075,
            doubleArrayOf(0.07, 0.11, 0.08, 0.05, 0.032, 0.025, 0.028, 0.028, 0.018, 0.013, 0.005),
            doubleArrayOf(0.0, .02, .05, .10, .15, .20, .30, .40, .50, .60, .70, .80, .90, .95, 1.0),
            doubleArrayOf(3.0, 3.17, 3.31, 3.43, 3.51, 3.56, 3.615, 3.665, 3.73, 3.83, 3.925, 4.015, 4.09, 4.135, 4.2),
        )
        /** Measured on real cells, as published and collected in PyBaMM's parameter sets; 0 is 3.0 V and 1 is 4.2 V. */
        private val MEASURED_AT = doubleArrayOf(0.0, 0.02, 0.05, 0.1, 0.15, 0.2, 0.25, 0.3, 0.35, 0.4, 0.45, 0.5, 0.55, 0.6, 0.65, 0.7, 0.75, 0.8, 0.85, 0.9, 0.95, 1.0)
        private val MEASURED = arrayOf(
            // NMC 532, Mohtat 2020
            doubleArrayOf(3.000, 3.344, 3.473, 3.513, 3.545, 3.588, 3.622, 3.640, 3.655, 3.672, 3.693, 3.717, 3.747, 3.799, 3.842, 3.881, 3.925, 3.972, 4.023, 4.077, 4.136, 4.200),
            // NMC 811, Chen 2020
            doubleArrayOf(3.000, 3.123, 3.234, 3.393, 3.467, 3.507, 3.555, 3.605, 3.646, 3.682, 3.721, 3.767, 3.812, 3.852, 3.904, 3.958, 4.002, 4.048, 4.083, 4.097, 4.125, 4.200),
            // NMC 811, O'Regan 2022
            doubleArrayOf(3.000, 3.096, 3.206, 3.353, 3.409, 3.457, 3.513, 3.561, 3.597, 3.627, 3.658, 3.695, 3.747, 3.821, 3.882, 3.923, 3.966, 4.017, 4.068, 4.094, 4.118, 4.200),
            // NCA, Kim 2011
            doubleArrayOf(3.000, 3.158, 3.203, 3.258, 3.320, 3.382, 3.442, 3.499, 3.554, 3.603, 3.648, 3.688, 3.729, 3.771, 3.820, 3.878, 3.932, 3.982, 4.031, 4.081, 4.136, 4.200),
            // NMC 442, Ecker 2015
            doubleArrayOf(3.000, 3.208, 3.370, 3.485, 3.545, 3.606, 3.673, 3.719, 3.750, 3.773, 3.782, 3.789, 3.800, 3.819, 3.846, 3.888, 3.945, 3.990, 4.033, 4.081, 4.136, 4.200),
        ).map { CellCurve(Chemistry.NMC, 3.0, 4.2, 0.003, 0.075, NMC.shapeSigma, MEASURED_AT, it) }
        private val LFP = CellCurve(
            Chemistry.LFP, 2.7, 3.6, 0.007, 0.075,
            doubleArrayOf(0.036, 0.06, 0.025, 0.010, 0.006, 0.005, 0.006, 0.006, 0.005, 0.003, 0.002),
            doubleArrayOf(0.0, .02, .05, .10, .15, .20, .30, .40, .50, .60, .65, .70, .80, .90, .95, .98, 1.0),
            doubleArrayOf(2.7, 2.93, 3.09, 3.195, 3.22, 3.245, 3.28, 3.29, 3.294, 3.30, 3.312, 3.325, 3.331, 3.334, 3.337, 3.352, 3.45),
        )
        private val LTO = CellCurve(
            Chemistry.LTO, 1.8, 2.7, 0.004, 0.05,
            doubleArrayOf(0.030, 0.05, 0.03, 0.02, 0.015, 0.015, 0.015, 0.015, 0.02, 0.014, 0.006),
            doubleArrayOf(0.0, .05, .10, .20, .30, .40, .50, .60, .70, .80, .90, .95, 1.0),
            doubleArrayOf(1.8, 2.05, 2.12, 2.175, 2.205, 2.23, 2.26, 2.30, 2.35, 2.415, 2.495, 2.56, 2.68),
        )
        private val SODIUM = CellCurve(
            Chemistry.SODIUM, 2.0, 3.95, 0.005, 0.09,
            doubleArrayOf(0.072, 0.12, 0.10, 0.08, 0.06, 0.05, 0.05, 0.05, 0.04, 0.028, 0.012),
            doubleArrayOf(0.0, .05, .10, .20, .30, .40, .50, .60, .70, .80, .90, 1.0),
            doubleArrayOf(2.0, 2.33, 2.52, 2.73, 2.87, 2.98, 3.08, 3.19, 3.31, 3.44, 3.61, 3.9),
        )

        fun of(c: Chemistry): CellCurve = when (c) {
            Chemistry.NMC -> NMC; Chemistry.LFP -> LFP; Chemistry.LTO -> LTO; Chemistry.SODIUM -> SODIUM
        }

        /** The typical curve and those of particular cells: a battery's rest voltages tell which one it is. */
        fun kinds(c: Chemistry): List<CellCurve> = if (c == Chemistry.NMC) listOf(NMC) + MEASURED else listOf(of(c))

        /** Which chemistry fits a cell voltage [v]; [declared] and [fullV] are what the board says, possibly wrong. */
        fun guess(v: Double, declared: Chemistry?, fullV: Double?): Chemistry {
            val said = declared ?: when {
                fullV == null -> null
                fullV in 4.05..4.45 -> Chemistry.NMC
                fullV in 3.8..4.05 -> Chemistry.SODIUM
                fullV in 3.4..3.8 -> Chemistry.LFP
                fullV in 2.4..3.0 -> Chemistry.LTO
                else -> null
            }
            if (said != null && possible(said, v)) return said
            return when {
                v > 3.62 -> Chemistry.NMC
                v > 3.45 -> if (said == Chemistry.LFP) Chemistry.LFP else Chemistry.NMC
                v > 2.85 -> Chemistry.LFP
                else -> Chemistry.LTO
            }
        }

        /** Whether a healthy pack of this chemistry can read [v] at all. */
        fun possible(c: Chemistry, v: Double): Boolean = when (c) {
            Chemistry.NMC -> v in 2.0..4.45
            Chemistry.LFP -> v in 1.8..3.72
            Chemistry.LTO -> v in 1.2..2.95
            Chemistry.SODIUM -> v in 1.2..4.12
        }

        /** Weight of learned knot [k] (0-based among the learned ones) at charge [z]. */
        inline fun shapeAt(z: Double, use: (knot: Int, weight: Double) -> Unit) {
            if (z <= 0.0 || z >= 1.0) return
            var i = 0
            while (z > KNOTS[i + 1]) i++
            val t = (z - KNOTS[i]) / (KNOTS[i + 1] - KNOTS[i])
            if (i > 0) use(i - 1, 1 - t)
            if (i < SHAPES) use(i, t)
        }

    }
}
