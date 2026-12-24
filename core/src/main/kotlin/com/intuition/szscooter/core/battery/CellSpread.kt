package com.intuition.szscooter.core.battery

import com.intuition.szscooter.core.battery.ChargeFilter.Companion.sq

/**
 * How each cell differs from the average one: a head start in charge when full, how much faster it runs down because it
 * holds less, and how much more it sags. All cells see the same current, so they share one covariance and the whole
 * pack costs one small matrix step.
 */
internal class CellSpread(val cells: Int) {
    val ahead = DoubleArray(cells)
    val faster = DoubleArray(cells)
    val ohm = DoubleArray(cells)
    private val p = doubleArrayOf(sq(0.012), 0.0, 0.0, 0.0, sq(0.05), 0.0, 0.0, 0.0, 1.0)
    private val h = DoubleArray(3)
    private val g = DoubleArray(3)

    /** [slope]: volts per unit of charge now; [unitOhm]: a cell's typical resistance, which scales the sag part. */
    fun learn(volts: DoubleArray, mean: Double, z: Double, slope: Double, amps: Double, unitOhm: Double, noise: Double) {
        if (p[8] == 1.0) p[8] = sq(0.2 * unitOhm)
        h[0] = slope; h[1] = -slope * (1 - z); h[2] = -amps
        var s = noise
        for (r in 0..2) {
            g[r] = p[r * 3] * h[0] + p[r * 3 + 1] * h[1] + p[r * 3 + 2] * h[2]
            s += g[r] * h[r]
        }
        for (i in 0 until cells) {
            val e = (volts[i] - mean - (h[0] * ahead[i] + h[1] * faster[i] + h[2] * ohm[i])) / s
            ahead[i] += g[0] * e; faster[i] += g[1] * e; ohm[i] += g[2] * e
        }
        for (r in 0..2) for (c in 0..2) p[r * 3 + c] -= g[r] * g[c] / s
        p[0] += 2e-10; p[4] += 2e-10; p[8] += sq(0.0002 * unitOhm)
    }

    /** Charge of cell [i] when the average cell is at [z]. */
    fun chargeOf(i: Int, z: Double) = z + ahead[i] - faster[i] * (1 - z)

    /** Charge of the average cell when cell [i] is at [zi]. */
    fun meanWhen(i: Int, zi: Double) = (zi - ahead[i] + faster[i]) / (1 + faster[i])

    fun save(): Map<String, Any?> = mapOf("ahead" to ahead, "faster" to faster, "ohm" to ohm, "p" to p)

    fun load(m: Map<*, *>): Boolean {
        val a = ChargeFilter.numbers(m["ahead"], cells) ?: return false
        val f = ChargeFilter.numbers(m["faster"], cells) ?: return false
        val o = ChargeFilter.numbers(m["ohm"], cells) ?: return false
        val q = ChargeFilter.numbers(m["p"], 9) ?: return false
        a.copyInto(ahead); f.copyInto(faster); o.copyInto(ohm); q.copyInto(p)
        return true
    }
}
