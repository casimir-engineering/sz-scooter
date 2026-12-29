package com.intuition.szscooter.core

import com.intuition.szscooter.core.battery.BatteryJson
import com.intuition.szscooter.core.battery.CellCurve
import com.intuition.szscooter.core.battery.CellSpread
import com.intuition.szscooter.core.battery.ChargeFilter
import com.intuition.szscooter.core.battery.RestLog
import com.intuition.szscooter.core.battery.ChargeFilter.Companion.sq
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Real charge and real capacity from what the cells do, not from what the board claims. [ChargeFilter] follows the
 * average cell, [CellSpread] how the others differ; this class cleans what comes in, decides where "empty" and "full"
 * are for this scooter, and turns the filter's jumpy best guess into a number a rider can believe.
 */
class BatteryModelImpl(saved: String?) : BatteryModel {
    private var settings = BmsSettings()
    private var ownerAh: Float? = null
    private var boardAh = 0.0

    private var filter: ChargeFilter? = null
    private var spread = CellSpread(0)
    private var labelUsed = 0.0

    private var lastMs = 0L
    /** The board's lifetime counters at [lastMs], Ah; negative when it has none. */
    private var lastOut = -1.0
    private var lastIn = -1.0
    private val rests = RestLog()
    /** Which of the [CellCurve.kinds] the battery's cells are like. */
    private var kind = 0
    private var tempC = 25.0
    private var quietSeconds = 0.0
    private var cycles = 0.0
    /** Sums of I^2 dt and I dt over riding, slowly forgotten: their ratio is the current charge is usually drawn at. */
    private var usualSq = 14.0 * 14 * 3
    private var usualAh = 14.0 * 3
    /** Charge of the average cell when the charger is done. */
    private var fullZ = 0.985
    /** The percentage shown, and seconds since it was last free to jump. */
    private var shown = -1.0
    private var showMs = 0L
    private var openSeconds = 0.0

    // Watching the end of a charge.
    private var chargePeakA = 0.0
    private var chargeLastA = 0.0
    private var topWait = -1.0
    /** Charges seen to end near the top. */
    private var tops = 0.0

    // Not saved: only shape the next minute.
    private var standLow = 0.0
    private var standHigh = 0.0
    private var standSum = 0.0
    private var standCount = 0
    private var standSeconds = 0.0
    private var rival: ChargeFilter? = null
    private var rivalIsFresh = true
    private var rivalAh = 0.0
    private var onCharger = false
    private var otherCount = 0
    private var otherSeen = 0
    private var spreadSeconds = 0.0
    private var limitsSeconds = Double.MAX_VALUE
    private var emptyZ = 0.02
    private var weakest = 0
    private val energy = DoubleArray(STEPS + 1)
    private val grad = DoubleArray(ChargeFilter.N)

    override var estimate: BatteryEstimate? = null
        private set
    /** The saved state could not be used. */
    internal var discarded = false
        private set

    init {
        if (saved != null && !load(saved)) { forget(); discarded = true }
    }

    // ---------- What the owner and the board say ----------

    override fun onSettings(settings: BmsSettings) {
        this.settings = BmsSettings(
            settings.chemistry ?: this.settings.chemistry,
            settings.cellFullV.sane(1f, 5f) ?: this.settings.cellFullV,
            settings.cellEmptyV.sane(0.5f, 5f) ?: this.settings.cellEmptyV,
            settings.nominalAh.sane(2f, 400f) ?: this.settings.nominalAh,
        )
        // Its settings come after the first reading.
        filter?.let { if (tops == 0.0) fullZ = min(fullZ, fullByLimit(it)) }
        limitsSeconds = Double.MAX_VALUE
        relabel()
    }

    override fun setNominalAh(ah: Float?) {
        ownerAh = ah.sane(2f, 400f)
        relabel()
        if (filter != null && estimate != null) publish()
    }

    /** Passes on what the board and the owner said, nothing of what was learned. */
    internal fun tell(other: BatteryModel) {
        other.onSettings(settings)
        other.setNominalAh(ownerAh)
    }

    private fun Float?.sane(low: Float, high: Float) = this?.takeIf { it.isFinite() && it in low..high }

    private fun nominal(): Double? = (ownerAh ?: settings.nominalAh)?.toDouble() ?: boardAh.takeIf { it > 0 }
    private fun labelSigma() = when { ownerAh != null -> 0.4; nominal() != null -> 0.5; else -> 0.7 }

    /** The label only matters until the battery itself has said more. */
    private fun relabel() {
        val f = filter ?: return
        val label = nominal() ?: return
        if (abs(label - labelUsed) < 0.05) return
        if (f.capacitySigma > 0.6 * labelSigma()) f.relabel(label, labelSigma())
        labelUsed = label
    }

    // ---------- Samples ----------

    override fun onSample(sample: BmsSample) {
        val amps = sample.currentA.toDouble()
        if (!amps.isFinite() || abs(amps) > 600) return
        val count = sample.cellsV.size
        val cells = DoubleArray(count) { sample.cellsV[it].toDouble() }
        var sum = 0.0
        var good = 0
        for (v in cells) if (v.isFinite() && v in 0.8..4.6) { sum += v; good++ }
        if (good == 0 || good * 4 < count * 3) return
        val mean = sum / good

        if (filter != null && count != spread.cells) {
            // One garbled reading is not another battery; several in a row are.
            otherSeen = if (count == otherCount) otherSeen + 1 else 1
            otherCount = count
            if (otherSeen < 5) return
            forget()
        }
        otherSeen = 0

        sample.bmsFullAh.sane(2f, 400f)?.let {
            if (abs(it - boardAh) > 0.05) { boardAh = it.toDouble(); relabel() }
        }
        var warm = 0.0
        var probes = 0
        for (t in sample.temperaturesC) if (t.isFinite() && t in -30f..90f) { warm += t; probes++ }
        // Without probes the switches tell how cold it is, as long as they have not warmed up from riding.
        val board = sample.mosTemperatureC?.toDouble()?.takeIf { it in -30.0..60.0 }
        val opening = filter == null || (sample.timeMs - lastMs) / 1000.0 > GAP
        val temp = if (probes > 0) warm / probes else if (board != null && (opening || board < tempC)) board else tempC
        val out = sample.outAh ?: -1.0
        val into = sample.inAh ?: -1.0

        val awayMs = sample.timeMs - lastMs
        val now = filter
        val chemistry = CellCurve.guess(mean, settings.chemistry, settings.cellFullV?.toDouble())
        val wrong = now != null && now.curve.chemistry != chemistry &&
            (settings.chemistry == chemistry || !CellCurve.possible(now.curve.chemistry, mean) ||
                settings.chemistry == null && now.curve.chemistry == Chemistry.LFP && mean > 3.5 && amps > -0.5)
        if (now == null || wrong) {
            start(chemistry, count, sample.timeMs, amps, mean, temp)
        } else {
            val seconds = ((sample.timeMs.toDouble() - lastMs) / 1000).coerceAtMost(4e7)
            when {
                seconds < -5 -> resume(now, 3600.0, amps, mean, temp, sample.charging) // the clock was changed
                seconds < 0.2 -> return
                seconds > GAP -> {
                    val went = out - lastOut
                    val came = into - lastIn
                    if (lastOut >= 0 && lastIn >= 0 && went >= 0 && came >= 0 && went + came < 5 + seconds / 36) {
                        bridge(now, went, came, seconds, amps, mean, temp, sample.charging)
                    } else resume(now, seconds, amps, mean, temp, sample.charging)
                }
                else -> run(now, seconds, amps, mean, temp, sample.charging)
            }
            lastMs = sample.timeMs
        }
        if (out < lastOut || into < lastIn) rests.clear() // counting anew
        if (out >= 0 && into >= 0 && openSeconds == 0.0 && abs(amps) < 1) rest(sample.timeMs, out, into, mean, awayMs, into - lastIn)
        lastOut = out
        lastIn = into

        val f = filter ?: return // may be another one by now
        if (good == count && (spreadSeconds >= 5 || openSeconds == 0.0)) {
            spreadSeconds = 0.0
            val noise = 12 * (sq(0.003 + f.curve.wander / 3) + sq(0.05 * amps * f.ohmUnit))
            spread.learn(cells, mean, f.z, f.slope(f.z), amps, f.ohmUnit, noise)
        }
        if (limitsSeconds > 10) findLimits(f)
        show(f, amps)
        publish()
    }

    private fun start(chemistry: Chemistry, count: Int, timeMs: Long, amps: Double, mean: Double, temp: Double) {
        forget()
        val label = nominal()
        labelUsed = label ?: 0.0
        val curve = CellCurve.of(chemistry)
        filter = ChargeFilter(curve, label ?: 30.0, labelSigma()).also { it.begin(amps, mean, temp) }
        spread = CellSpread(count)
        tempC = temp
        lastMs = timeMs
        fullZ = min(0.985, fullByLimit(filter!!))
    }

    /** A pack the board keeps below the usual voltage is full there. */
    private fun fullByLimit(f: ChargeFilter): Double {
        val full = settings.cellFullV?.toDouble() ?: return 1.0
        var z = 1.0
        if (full < f.curve.chargeV - 0.02 && full > f.curve.volts(0.85)) while (z > 0.85 && f.curve.volts(z) > full) z -= 0.005
        return z
    }

    private fun run(f: ChargeFilter, dt: Double, amps: Double, mean: Double, temp: Double, charging: Boolean) {
        tempC += (temp - tempC) * min(1.0, dt / 300)
        f.step(amps, mean, dt, tempC)
        rival?.let { it.step(amps, mean, dt, tempC); compare(f, it, dt * amps / 3600) }
        openSeconds += dt
        spreadSeconds += dt
        limitsSeconds += dt
        quietSeconds = if (abs(amps) < 1.5) quietSeconds + dt else 0.0
        if (amps > 0) cycles += amps * dt / 3600 / f.capacityAh
        if (amps > 2) {
            val ah = amps * dt / 3600
            val keep = exp(-ah / 25)
            usualAh = usualAh * keep + ah
            usualSq = usualSq * keep + ah * amps
        }
        val best = filter ?: f
        stand(best, dt, amps, charging)
        watchCharge(best, dt, amps, charging)
    }

    /** The board kept counting while the app was away, so there is no guessing what happened. */
    private fun bridge(f: ChargeFilter, out: Double, into: Double, seconds: Double, amps: Double, mean: Double, temp: Double, charging: Boolean) {
        tempC = temp
        onCharger = charging || amps < -0.8
        f.bridge(out, into, seconds, amps, mean, temp, quietSeconds > 15)
        rival = null
        cycles += out / f.capacityAh
        openSeconds = 0.0
        quietSeconds = 0.0
        standSeconds = 0.0; standCount = 0
        limitsSeconds = Double.MAX_VALUE
        if (!onCharger && into > 0.1 * f.capacityAh && out < 0.03 * f.capacityAh) learnFull(f.z, false, unseen = true)
    }

    /** The first reading after a while off the road is a rest voltage. */
    private fun rest(timeMs: Long, out: Double, into: Double, mean: Double, awayMs: Long, came: Double) {
        val f = filter ?: return
        val hours = awayMs / 3_600_000.0
        val first = lastOut < 0
        if (!first && hours < 0.5) return
        // It settles for an hour or so after a ride, and longer after a charge.
        val doubt = if (first) 0.008 else
            0.002 + 0.004 * exp(-hours) + 0.005 * min(1.0, came / f.capacityAh / 0.1) * exp(-hours / 6)
        rests.add(out - into, timeMs / 3_600_000.0, mean, doubt)
        val kinds = CellCurve.kinds(f.curve.chemistry)
        val fit = rests.fit(kinds, nominal() ?: 30.0, labelSigma()) ?: return
        // "Full" is a voltage, so it is another charge on another curve.
        if (fit.kind != kind) fullZ = kinds[fit.kind].chargeAt(f.rest(fullZ)).coerceIn(0.8, 1.05)
        kind = fit.kind
        filter = f.refit(kinds[kind], fit)
        rival = null
        limitsSeconds = Double.MAX_VALUE
    }

    private fun resume(f: ChargeFilter, seconds: Double, amps: Double, mean: Double, temp: Double, charging: Boolean) {
        tempC = temp
        onCharger = charging || amps < -0.8
        rival = f.resume(seconds, amps, mean, temp, quietSeconds > 15, onCharger)
        rivalIsFresh = true
        rivalAh = 0.0
        openSeconds = 0.0
        quietSeconds = 0.0
        standSeconds = 0.0; standCount = 0
        limitsSeconds = Double.MAX_VALUE
        rival?.let { compare(f, it, 0.0) }
    }

    /** After a gap two stories run side by side, "nothing happened" and "something did", until one is clearly better. */
    private fun compare(now: ChargeFilter, other: ChargeFilter, ah: Double) {
        rivalAh += ah
        val lead = now.score - other.score
        if (lead < -1) { filter = other; rival = now; rivalIsFresh = !rivalIsFresh; shown = -1.0; limitsSeconds = Double.MAX_VALUE }
        if (abs(lead) < 7 && openSeconds < SETTLE - 5) return
        rival = null
        val f = filter ?: return
        // It was charged while nobody looked, and is unlikely to have been unplugged early.
        if (!rivalIsFresh && !onCharger && chargePeakA == 0.0) learnFull(f.z + rivalAh / f.capacityAh, false, unseen = true)
    }

    /** Forty seconds of steady, tiny current say where the meter's zero is. */
    private fun stand(f: ChargeFilter, dt: Double, amps: Double, charging: Boolean) {
        if (charging || abs(amps) > 0.8) { standCount = 0; standSeconds = 0.0; return }
        if (standCount == 0) { standLow = amps; standHigh = amps; standSum = 0.0; standSeconds = 0.0 }
        standLow = min(standLow, amps); standHigh = max(standHigh, amps)
        standSum += amps; standCount++; standSeconds += dt
        if (standHigh - standLow > 0.15) { standCount = 0; return }
        if (standSeconds >= 40) { f.standing(standSum / standCount); standCount = 0 }
    }

    /** Where the charge stands when the charger is done, over the last few charges, is what "full" means here. */
    private fun watchCharge(f: ChargeFilter, dt: Double, amps: Double, charging: Boolean) {
        if (amps < -0.8 && (charging || f.flow < -0.8)) {
            chargePeakA = max(chargePeakA, -f.flow)
            chargeLastA = -amps
            topWait = 60.0
            return
        }
        if (topWait < 0) return
        topWait -= dt
        if (topWait > 0 && amps < 2) return
        topWait = -1.0
        val done = chargePeakA > 0 && chargeLastA < 0.5 * chargePeakA
        chargePeakA = 0.0
        learnFull(f.z, done)
    }

    private fun learnFull(at: Double, done: Boolean, unseen: Boolean = false) {
        val z = at.coerceAtMost(1.03)
        if (z < 0.85) return // unplugged early
        // Whoever stops charging well below what the board allows does so on purpose: that is not "full".
        val f = filter ?: return
        settings.cellFullV?.let { if (z < fullZ && f.rest(z) < min(it.toDouble(), f.curve.chargeV) - 0.05) return }
        if (!done && z < fullZ) {
            // Perhaps unplugged early, perhaps this charger always stops here: only many of these in a row count.
            fullZ += (if (unseen) 0.25 else 0.08) * (z - fullZ)
        } else {
            fullZ += max(0.5, 1.0 / (1 + tops)) * (z - fullZ)
            tops++
        }
        limitsSeconds = Double.MAX_VALUE
    }

    // ---------- What the rider sees ----------

    /** Finds the charge at which the first cell gives up under the usual load, and the energy above it. */
    private fun findLimits(f: ChargeFilter) {
        limitsSeconds = 0.0
        val curve = f.curve
        val cut = settings.cellEmptyV?.toDouble()?.takeIf { it in curve.emptyV - 0.5..curve.emptyV + 0.5 } ?: curve.emptyV
        val load = usualA()
        var low = -0.05
        var high = 0.7
        repeat(16) {
            val m = (low + high) / 2
            if (f.rest(m) - load * f.sagOhm(m, tempC) < cut) low = m else high = m
        }
        val average = high
        val slope = f.slope(average)
        emptyZ = -1.0
        for (i in 0 until spread.cells) {
            val z = spread.meanWhen(i, average + load * spread.ohm[i] / slope)
            if (z > emptyZ) { emptyZ = z; weakest = i }
        }
        emptyZ = emptyZ.coerceIn(-0.05, 0.6)
        val width = (fullZ - emptyZ) / STEPS
        var before = 0.0
        for (k in 0..STEPS) {
            val z = emptyZ + k * width
            val v = max(f.rest(z) - load * f.sagOhm(z, tempC), 0.0)
            energy[k] = if (k == 0) 0.0 else energy[k - 1] + (v + before) / 2 * width
            before = v
        }
    }

    private fun usualA() = (usualSq / usualAh).coerceIn(2.0, 80.0)

    /**
     * Moves the shown percentage. It follows the counted charge exactly and lets corrections flow in slowly, without
     * ever turning back: riding never adds charge and charging never takes it away. Just after connecting it may jump.
     */
    private fun show(f: ChargeFilter, amps: Double) {
        val width = fullZ - emptyZ
        val target = (100 * (f.z - emptyZ) / width).coerceIn(0.0, 100.0)
        if (shown < 0 || openSeconds == 0.0) { shown = target; showMs = lastMs; return }
        val dt = ((lastMs - showMs) / 1000.0).coerceIn(0.0, GAP)
        showMs = lastMs
        val real = amps - f.x[ChargeFilter.B]
        val counted = 100 * real * dt / 3600 / f.capacityAh / width
        val next = shown - counted
        val nearEmpty = target < 10
        val tau = (openSeconds / 2).coerceIn(2.0, if (nearEmpty) 60.0 else 240.0)
        var pull = (target - next) * (1 - exp(-dt / tau))
        if (openSeconds > SETTLE) {
            val flowPercent = 100 * abs(f.flow) * dt / 3600 / f.capacityAh / width
            val down = if (nearEmpty) 0.1 else 0.03
            pull = when {
                f.flow > 1 -> pull.coerceIn(-down * dt, 0.7 * flowPercent)
                f.flow < -1 -> pull.coerceIn(-0.7 * flowPercent, 0.03 * dt)
                else -> pull.coerceIn(-0.01 * dt, 0.01 * dt)
            }
        }
        shown = (next + pull).coerceIn(0.0, 100.0)
    }

    private fun publish() {
        val f = filter ?: return
        if (shown < 0) return
        val width = fullZ - emptyZ
        val part = shown / 100

        grad.fill(0.0)
        grad[ChargeFilter.Z] = 1 / width
        val slope = f.slope(emptyZ)
        CellCurve.shapeAt(emptyZ) { k, w -> grad[ChargeFilter.S0 + k] = (1 - part) / width * w / slope }
        val target = (100 * (f.z - emptyZ) / width).coerceIn(0.0, 100.0)
        val error = sqrt(sq(100 * sqrt(f.varianceOf(grad))) + sq(target - shown) + sq(CELL))

        val at = part * STEPS
        val k = at.toInt().coerceIn(0, STEPS - 1)
        val left = energy[k] + (energy[k + 1] - energy[k]) * (at - k)
        val wh = f.capacityAh * spread.cells

        val doubt = f.capacitySigma
        // What comes out between 100 and 0 %.
        val capacity = f.capacityAh * width
        val start = labelSigma()
        estimate = BatteryEstimate(
            percent = shown.toFloat(),
            percentError = error.coerceAtMost(50.0).toFloat(),
            capacityAh = capacity.toFloat(),
            // The meter's scale is only good to a few percent, and the kind of cell may be one nobody measured.
            capacityErrorAh = (capacity * sqrt(sq(doubt) + sq(0.06))).toFloat(),
            nominalAh = nominal()?.toFloat(),
            learned = (ln(start / doubt) / ln(start / 0.025)).coerceIn(0.0, 1.0).toFloat(),
            energyLeftWh = (left * wh).toFloat(),
            energyFullWh = (energy[STEPS] * wh).toFloat(),
            resistanceOhm = (f.sagOhm(f.z, tempC) * spread.cells).toFloat(),
            chemistry = f.curve.chemistry,
            weakestCell = weakest,
            weakestCellLagV = max(0.0, f.rest(f.z) - f.rest(spread.chargeOf(weakest, f.z))).toFloat(),
            cycles = cycles.toFloat(),
        )
    }

    // ---------- Keeping ----------

    override fun save(): String {
        val f = filter
        val s = settings
        return BatteryJson.write(
            mapOf(
                "v" to 1.0,
                "owner" to ownerAh, "board" to boardAh,
                "chemistry" to s.chemistry?.name, "full" to s.cellFullV, "empty" to s.cellEmptyV, "nominal" to s.nominalAh,
                "kind" to f?.curve?.chemistry?.name,
                "cells" to spread.cells.toDouble(),
                "time" to lastMs.toDouble(),
                "counted" to doubleArrayOf(lastOut, lastIn),
                "like" to kind.toDouble(), "rests" to rests.save(),
                "own" to doubleArrayOf(
                    labelUsed, tempC, quietSeconds, cycles, usualSq, usualAh, fullZ, shown, openSeconds,
                    chargePeakA, chargeLastA, topWait, tops,
                ),
                "filter" to f?.save(),
                "spread" to spread.save(),
            ),
        )
    }

    private fun load(text: String): Boolean {
        val m = BatteryJson.readObject(text) ?: return false
        if (m.isEmpty()) return true
        if (m["v"] != 1.0) return false
        fun num(k: String) = (m[k] as? Double)?.takeIf(Double::isFinite)
        fun chem(k: String) = Chemistry.entries.firstOrNull { it.name == m[k] }
        ownerAh = num("owner")?.toFloat().sane(2f, 400f)
        boardAh = num("board") ?: 0.0
        settings = BmsSettings(chem("chemistry"), num("full")?.toFloat(), num("empty")?.toFloat(), num("nominal")?.toFloat())
        val chemistry = chem("kind") ?: return true // saved before the battery was ever seen
        val count = num("cells")?.toInt()?.takeIf { it in 1..200 } ?: return false
        val own = ChargeFilter.numbers(m["own"], 13) ?: return false
        val kinds = CellCurve.kinds(chemistry)
        this.kind = num("like")?.toInt()?.takeIf { it in kinds.indices } ?: 0
        rests.load(m["rests"])
        val f = ChargeFilter(kinds[this.kind], nominal() ?: 30.0, labelSigma())
        val s = CellSpread(count)
        if (!f.load(m["filter"] as? Map<*, *> ?: return false)) return false
        if (!s.load(m["spread"] as? Map<*, *> ?: return false)) return false
        if (own[5] <= 0 || own[6] !in 0.8..1.1 || own[7] !in 0.0..100.0) return false
        lastMs = num("time")?.toLong() ?: return false
        showMs = lastMs
        ChargeFilter.numbers(m["counted"], 2)?.let { lastOut = it[0]; lastIn = it[1] }
        labelUsed = own[0]; tempC = own[1]; quietSeconds = own[2]; cycles = own[3]
        usualSq = own[4]; usualAh = own[5]; fullZ = own[6]; shown = own[7]; openSeconds = own[8]
        chargePeakA = own[9]; chargeLastA = own[10]; topWait = own[11]; tops = own[12]
        filter = f
        spread = s
        findLimits(f)
        publish()
        return true
    }

    /** Drops everything learned about the battery, but not what the owner and the board say about it. */
    private fun forget() {
        filter = null
        rival = null
        kind = 0
        rests.clear()
        spread = CellSpread(0)
        estimate = null
        labelUsed = 0.0; lastMs = 0L; lastOut = -1.0; lastIn = -1.0; tempC = 25.0; quietSeconds = 0.0; cycles = 0.0
        usualSq = 14.0 * 14 * 3; usualAh = 14.0 * 3
        fullZ = 0.985; shown = -1.0; openSeconds = 0.0
        chargePeakA = 0.0; chargeLastA = 0.0; topWait = -1.0; tops = 0.0
        standCount = 0; standSeconds = 0.0; otherSeen = 0; spreadSeconds = 0.0
        limitsSeconds = Double.MAX_VALUE
        weakest = 0
    }

    private companion object {
        /** What the kind of cell leaves open about the percentage, points. */
        const val CELL = 2.2
        /** Longer than this without a reading and anything may have happened meanwhile. */
        const val GAP = 90.0
        /** Seconds after connecting during which the shown number may still move freely. */
        const val SETTLE = 150.0
        const val STEPS = 32
    }
}
