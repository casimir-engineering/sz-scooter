package com.intuition.szscooter.core.battery

import com.intuition.szscooter.core.battery.ChargeFilter.Companion.sq
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Rest voltages of the battery against the charge its board counted in between, over the last weeks. How they lie on
 * a cell's rest curve tells the kind of cell, how much it holds and how full it is, all at once and without the sag
 * that blurs every reading on the road.
 */
internal class RestLog {
    /** Charge that has left so far by the board's counters, Ah; time, h; volts of the average cell at rest; their doubt. */
    private class Rest(val gone: Double, val hours: Double, val volts: Double, val sigma: Double)

    private val rests = ArrayList<Rest>()

    /** [charge] at the newest rest and [perAh] = 1/capacity, with their covariance. */
    class Fit(val kind: Int, val charge: Double, val perAh: Double, val varCharge: Double, val varPerAh: Double, val cov: Double)

    fun clear() = rests.clear()

    fun add(gone: Double, hours: Double, volts: Double, sigma: Double) {
        rests.removeAll { it.hours >= hours || it.hours < hours - DAYS * 24 }
        // Two rests at about the same charge say the same: the better one stays.
        rests.removeAll { abs(it.gone - gone) < 0.05 && it.sigma >= sigma }
        rests += Rest(gone, hours, volts, sigma)
        while (rests.size > MOST) rests.removeAt(0)
    }

    /** null while the rests are too few or too close together to tell. */
    fun fit(kinds: List<CellCurve>, labelAh: Double, labelSigma: Double): Fit? {
        if (kinds.size < 2 || rests.size < 4) return null
        if (rests.maxOf { it.volts } - rests.minOf { it.volts } < 0.15) return null
        val all = kinds.map { best(it, 1 / labelAh, labelSigma / labelAh) }
        val least = all.minOf { it[5] }
        val weights = all.map { exp(-0.5 * (it[5] - least)) }
        val total = weights.sum()
        val kind = weights.indices.maxBy { weights[it] }
        val top = all[kind]
        var zz = 0.0; var uu = 0.0; var zu = 0.0
        for ((k, a) in all.withIndex()) {
            val w = weights[k] / total
            zz += w * (a[2] + sq(a[0] - top[0]))
            uu += w * (a[3] + sq(a[1] - top[1]))
            zu += w * (a[4] + (a[0] - top[0]) * (a[1] - top[1]))
        }
        if (sqrt(uu) > 0.2 * top[1]) return null
        // No cell is exactly one of these.
        zz += sq(0.015); uu += sq(0.04 * top[1])
        return Fit(kind, top[0], top[1], zz, uu, zu)
    }

    /** Least squares on one curve: charge, 1/capacity, their variances and covariance, and how badly it fits. */
    private fun best(curve: CellCurve, label: Double, labelSigma: Double): DoubleArray {
        var found: DoubleArray? = null
        for (start in STARTS) {
            val a = descend(curve, label, labelSigma, label / start)
            if (found == null || a[5] < found[5]) found = a
        }
        return found!!
    }

    private fun descend(curve: CellCurve, label: Double, labelSigma: Double, from: Double): DoubleArray {
        val last = rests.last()
        // Charge at the last rest, 1/capacity, and what the parked scooter draws unseen, A.
        val t = doubleArrayOf(curve.chargeAt(last.volts), from, ChargeFilter.DRAIN)
        val a = Array(3) { DoubleArray(4) }
        var cost = 0.0
        var inverse = Array(3) { DoubleArray(3) }
        for (round in 0..25) {
            for (r in a) r.fill(0.0)
            cost = sq((t[1] - label) / labelSigma) + sq((t[2] - ChargeFilter.DRAIN) / ChargeFilter.DRAIN_SIGMA)
            a[1][1] += 1 / sq(labelSigma); a[1][3] += (label - t[1]) / sq(labelSigma)
            a[2][2] += 1 / sq(ChargeFilter.DRAIN_SIGMA); a[2][3] += (ChargeFilter.DRAIN - t[2]) / sq(ChargeFilter.DRAIN_SIGMA)
            for (r in rests) {
                val since = last.hours - r.hours
                val ah = last.gone - r.gone + t[2] * since
                val z = t[0] + t[1] * ah
                val s = ((curve.volts(z + 0.005) - curve.volts(z - 0.005)) / 0.01).coerceAtLeast(0.05)
                val e = r.volts - curve.volts(z)
                val w = 1 / (sq(r.sigma) + sq(MODEL))
                cost += w * e * e
                val g = doubleArrayOf(s, s * ah, s * t[1] * since)
                for (i in 0..2) { for (j in 0..2) a[i][j] += w * g[i] * g[j]; a[i][3] += w * g[i] * e }
            }
            inverse = invert(a)
            if (round == 25) break
            for (i in 0..2) {
                var d = 0.0
                for (j in 0..2) d += inverse[i][j] * a[j][3]
                t[i] += if (i == 1) d.coerceIn(-0.4 * t[1], 0.4 * t[1]) else d
            }
            t[0] = t[0].coerceIn(-0.05, 1.05); t[1] = t[1].coerceIn(1 / 400.0, 1 / 2.0); t[2] = t[2].coerceIn(0.0, 0.2)
        }
        // Of two that fit alike, the one that needed less luck.
        val room = ln(inverse[0][0] * inverse[1][1] - sq(inverse[0][1]))
        return doubleArrayOf(t[0], t[1], inverse[0][0], inverse[1][1], inverse[0][1], cost - room)
    }

    private fun invert(m: Array<DoubleArray>): Array<DoubleArray> {
        fun minor(r: Int, c: Int): Double {
            val r1 = (r + 1) % 3; val r2 = (r + 2) % 3; val c1 = (c + 1) % 3; val c2 = (c + 2) % 3
            return m[r1][c1] * m[r2][c2] - m[r1][c2] * m[r2][c1]
        }
        val det = m[0][0] * minor(0, 0) + m[0][1] * minor(0, 1) + m[0][2] * minor(0, 2)
        return Array(3) { i -> DoubleArray(3) { j -> minor(j, i) / det } }
    }

    fun save(): DoubleArray = rests.flatMap { listOf(it.gone, it.hours, it.volts, it.sigma) }.toDoubleArray()

    fun load(saved: Any?) {
        rests.clear()
        val n = (saved as? List<*>)?.mapNotNull { (it as? Double)?.takeIf(Double::isFinite) } ?: return
        for (r in n.chunked(4)) if (r.size == 4 && r[3] > 0) rests += Rest(r[0], r[1], r[2], r[3])
    }

    private companion object {
        const val DAYS = 60
        const val MOST = 40
        /** How far a real cell lies off the nearest known curve, V. */
        const val MODEL = 0.004
        val STARTS = doubleArrayOf(0.4, 0.55, 0.75, 1.0, 1.3)
    }
}
