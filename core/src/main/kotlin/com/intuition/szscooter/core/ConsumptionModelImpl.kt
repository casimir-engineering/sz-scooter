package com.intuition.szscooter.core

import com.intuition.szscooter.core.ride.RideJson
import com.intuition.szscooter.core.ride.RideJson.nums
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * Energy of a stretch of road = rolling * metres + air * (v^2 over distance) + height * (climb - descent)
 * + hills * climb + electronics * seconds. A metre climbed thus always costs more than a metre descended gives back.
 * The five numbers for one person and the five for two are learned together as one Gaussian
 * of ten: before any data, those for two are those for one times the ratio of the masses, give or take. So whatever is
 * learned with one count moves the other too, until that other has data of its own.
 */
class ConsumptionModelImpl(saved: String?) : ConsumptionModel {
    private var theta = priorMean()
    private var cov = priorCovariance()
    /** How far off single stretches usually are, against what [noise] expects. */
    private var noiseScale = 1.0
    /** What usual riding looks like, per count of people. */
    private val habits = Array(2) { Habit() }

    /** The saved state could not be used. */
    internal var discarded = false
        private set

    init {
        discarded = saved != null && !restore(saved)
    }

    override fun onSegment(segment: Segment) = learn(segment, 1.0)

    /** [trust] under 1 counts the segment for less, when it is not certain how many were aboard. */
    internal fun learn(segment: Segment, trust: Double) {
        if (!usable(segment)) return
        val p = segment.people - 1
        habits[p].add(segment, trust)

        val x = features(segment)
        // Forget slowly: the uncertainty drifts back towards what it was on the first day, the numbers stay.
        for (i in 0 until N2) for (j in 0 until N2) cov[i][j] += FORGET * (PRIOR_COV[i][j] - cov[i][j])
        val at = p * N
        val px = DoubleArray(N2) { i -> var s = 0.0; for (k in 0 until N) s += cov[i][at + k] * x[k]; s }
        var explained = 0.0
        for (k in 0 until N) explained += x[k] * px[at + k]
        val predicted = predict(x, p)
        val expected = noise(predicted)
        var r = expected * expected * noiseScale / trust.coerceIn(0.05, 1.0)
        val innovation = segment.wh - predicted
        val z = abs(innovation) / sqrt(explained + r)
        // A stretch that does not fit (a push, a bad reading) pulls no harder than one that is 2 sigma off.
        if (z > 2) r = (explained + r) * z * z / 4 - explained
        noiseScale += 0.02 * ((z * z).coerceAtMost(6.0) - 1) * noiseScale
        noiseScale = noiseScale.coerceIn(0.4, 4.0)
        val s = explained + r
        for (i in 0 until N2) theta[i] += px[i] / s * innovation
        for (i in 0 until N2) for (j in 0 until N2) cov[i][j] -= px[i] * px[j] / s
        for (i in 0 until N2) theta[i] = theta[i].coerceIn(0.1 * PRIOR_MEAN[i], 4 * PRIOR_MEAN[i])
    }

    override fun range(energyLeftWh: Float, energyErrorWh: Float, people: Int, recent: List<Segment>): RangeEstimate {
        val p = people.coerceIn(1, 2) - 1
        val usual = usual(p)
        val road = usual.copyOf()
        var ratio = 1.0
        var recentM = 0.0
        val ridden = recent.filter(::usable)
        if (ridden.isNotEmpty()) {
            val now = Habit()
            var spent = 0.0
            var forecast = 0.0
            for (s in ridden) {
                now.add(s, 1.0, fade = false)
                spent += s.wh
                forecast += predict(features(s), s.people - 1)
            }
            recentM = now.meters
            val weight = recentM / (recentM + 15_000)
            val current = now.blend(usual, 1000.0)
            for (i in road.indices) road[i] += weight * (current[i] - road[i])
            // Wind, load, tyres: what the ride costs beyond what its speed and hills explain.
            val calm = predict(perKm(usual), p) * 12
            ratio = ((spent + calm) / (forecast.coerceAtLeast(0.0) + calm)).coerceIn(0.7, 1.5)
        }
        val x = perKm(road)
        val whPerKm = (predict(x, p) * ratio).coerceIn(8.0, 150.0)

        var model = 0.0
        val at = p * N
        for (i in 0 until N) for (j in 0 until N) model += x[i] * x[j] * cov[at + i][at + j]
        model = model.coerceAtLeast(0.0) / (whPerKm * whPerKm)
        val known = habits[p].meters + 0.5 * habits[1 - p].meters + recentM
        val habit = 0.15 * 0.15 * HABIT_PRIOR_M / (HABIT_PRIOR_M + known)
        val energy = energyLeftWh.toDouble().finite().coerceAtLeast(0.0)
        val energyError = energyErrorWh.toDouble().finite().coerceAtLeast(0.0) / energy.coerceAtLeast(1.0)
        // No two rides cost the same, however well the scooter is known.
        val sigma = sqrt(model + habit + DAY * DAY + energyError * energyError).coerceAtMost(1.0)
        val km = energy / whPerKm
        return RangeEstimate(
            km = km.toFloat(),
            lowKm = (km * exp(-1.28 * sigma)).toFloat(),
            highKm = (km * exp(1.28 * sigma)).toFloat(),
            whPerKm = whPerKm.toFloat(),
        )
    }

    private fun usable(s: Segment) = s.people in 1..2 && s.meters in 50f..5000f && s.seconds > 0 && s.seconds < 7200 &&
        s.speedSqMeters >= 0 && s.speedSqMeters < s.meters * 1300 && s.climbM in 0f..500f && s.descentM in 0f..500f &&
        abs(s.wh) < s.meters * 0.3f

    private fun features(s: Segment) = doubleArrayOf(
        s.meters.toDouble(), s.speedSqMeters.toDouble(), (s.climbM - s.descentM).toDouble(), s.climbM.toDouble(), s.seconds.toDouble(),
    )

    private fun predict(x: DoubleArray, p: Int): Double {
        var sum = 0.0
        for (k in 0 until N) sum += theta[p * N + k] * x[k]
        return sum
    }

    /** Speeding up and braking inside a stretch, and altitude counted a little late, set how far off it can be. */
    private fun noise(predicted: Double) = 1.5 + 0.12 * abs(predicted)

    /** Usual riding with this count, leaning on the other count's habits, then on a plain guess, while little is known. */
    private fun usual(p: Int): DoubleArray =
        habits[p].blend(habits[1 - p].blend(HABIT_PRIOR, HABIT_PRIOR_M), 3 * HABIT_PRIOR_M)

    /** What goes up comes down again, so the usual hilliness counts the same metres both ways. */
    private fun perKm(road: DoubleArray): DoubleArray {
        val hills = (road[1] + road[2]) / 2 * 1000
        return doubleArrayOf(1000.0, road[0] * 1000, 0.0, hills, road[3] * 1000)
    }

    /** Sums of v^2, climb, descent and seconds over the metres ridden, older ones fading. */
    private class Habit {
        var meters = 0.0
        val sums = DoubleArray(4)

        fun add(s: Segment, weight: Double, fade: Boolean = true) {
            if (fade) {
                val keep = exp(-s.meters * weight / 150_000.0)
                meters *= keep
                for (i in sums.indices) sums[i] *= keep
            }
            meters += s.meters * weight
            sums[0] += s.speedSqMeters * weight
            sums[1] += s.climbM * weight
            sums[2] += s.descentM * weight
            // Waiting somewhere for minutes is not part of what a kilometre takes.
            sums[3] += minOf(s.seconds, s.meters * 0.5f) * weight
        }

        fun blend(base: DoubleArray, baseMeters: Double) =
            DoubleArray(4) { (sums[it] + base[it] * baseMeters) / (meters + baseMeters) }
    }

    override fun save(): String {
        val triangle = DoubleArray(N2 * (N2 + 1) / 2)
        var k = 0
        for (i in 0 until N2) for (j in 0..i) triangle[k++] = cov[i][j]
        return buildString {
            append("{\"v\":1,\"theta\":").append(RideJson.numbers(theta))
            append(",\"cov\":").append(RideJson.numbers(triangle))
            append(",\"noise\":").append(noiseScale)
            habits.forEachIndexed { i, h ->
                append(",\"habit").append(i + 1).append("\":").append(RideJson.numbers(doubleArrayOf(h.meters) + h.sums))
            }
            append('}')
        }
    }

    private fun restore(saved: String?): Boolean {
        val o = RideJson.parseObject(saved) ?: return false
        if (o["v"] != 1.0) return false
        val t = o["theta"].nums(N2) ?: return false
        val c = o["cov"].nums(N2 * (N2 + 1) / 2) ?: return false
        if (t.indices.any { t[it] < 0.09 * PRIOR_MEAN[it] || t[it] > 4.1 * PRIOR_MEAN[it] }) return false
        val full = Array(N2) { DoubleArray(N2) }
        var k = 0
        for (i in 0 until N2) for (j in 0..i) { full[i][j] = c[k]; full[j][i] = c[k]; k++ }
        if ((0 until N2).any { full[it][it] <= 0 || full[it][it] > 4 * PRIOR_COV[it][it] }) return false
        theta = t
        cov = full
        (o["noise"] as? Double)?.let { noiseScale = it.coerceIn(0.4, 4.0) }
        habits.forEachIndexed { i, h ->
            val x = o["habit${i + 1}"].nums(5) ?: return@forEachIndexed
            if (x.any { it < 0 }) return@forEachIndexed
            h.meters = x[0]
            for (n in 0 until 4) h.sums[n] = x[n + 1]
        }
        return true
    }

    private fun Double.finite() = if (isNaN() || isInfinite()) 0.0 else this

    private companion object {
        const val N = 5
        const val N2 = 2 * N
        const val FORGET = 1.0 / 2500
        const val DAY = 0.07
        const val HABIT_PRIOR_M = 2_000.0

        /** v^2 (m2/s2), climb, descent and seconds per metre in a hilly city. */
        val HABIT_PRIOR = doubleArrayOf(90.0, 0.010, 0.010, 0.13)

        // One person: 100 kg of scooter plus 70 kg, CdA 0.7 m2, motor and controller 80 %. The first is rolling and all the
        // stopping and starting of a city; scooters differ most in that one, from 10 to 40 Wh/km.
        val ONE = doubleArrayOf(0.022, 1.5e-4, 0.45, 0.15, 0.006)
        val ONE_ERROR = doubleArrayOf(0.60, 0.35, 0.25, 0.50, 0.50)
        /** Two against one: about 235 kg against 170, a little more air, the same electronics. */
        val RATIO = doubleArrayOf(1.36, 1.06, 1.36, 1.36, 1.0)
        /** The passenger's own weight is not known: this part of the error is shared by all that goes with mass. */
        val MASS_ERROR = doubleArrayOf(0.09, 0.0, 0.09, 0.09, 0.0)
        val OWN_ERROR = doubleArrayOf(0.05, 0.07, 0.05, 0.08, 0.05)

        val PRIOR_MEAN = priorMean()
        val PRIOR_COV = priorCovariance()

        fun priorMean() = DoubleArray(N2) { if (it < N) ONE[it] else ONE[it - N] * RATIO[it - N] }

        fun priorCovariance(): Array<DoubleArray> {
            val c = Array(N2) { DoubleArray(N2) }
            for (i in 0 until N) {
                val v = ONE[i] * ONE[i] * ONE_ERROR[i] * ONE_ERROR[i]
                c[i][i] = v
                c[N + i][i] = RATIO[i] * v
                c[i][N + i] = RATIO[i] * v
                for (j in 0 until N) c[N + i][N + j] = ONE[i] * MASS_ERROR[i] * ONE[j] * MASS_ERROR[j]
                c[N + i][N + i] += RATIO[i] * RATIO[i] * v + ONE[i] * ONE[i] * OWN_ERROR[i] * OWN_ERROR[i]
            }
            return c
        }
    }
}
