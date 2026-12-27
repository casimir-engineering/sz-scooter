package com.intuition.szscooter.core.ant

import com.intuition.szscooter.core.BmsProblem
import com.intuition.szscooter.core.BmsSample
import com.intuition.szscooter.core.BmsSettings
import com.intuition.szscooter.core.Chemistry

/** Turns checked frames into the app's own types. */
object AntDecoder {
    /** What the board says it is doing, as told by its status byte. */
    enum class Flow { UNKNOWN, IDLE, CHARGING, STANDBY, DISCHARGING }

    class Status(
        /** Current as sent by the board, its sign not yet judged. */
        val rawA: Float,
        val flow: Flow,
        val chemistry: Chemistry?,
        val fullAh: Float,
        private val build: (Float) -> BmsSample,
    ) {
        /** [outA] is positive when leaving the battery. */
        fun sample(outA: Float): BmsSample = build(outA)
    }

    fun status(frame: AntFrame, timeMs: Long): Status? =
        if (frame.legacy) legacy(frame, timeMs) else current(frame, timeMs)

    private fun current(f: AntFrame, timeMs: Long): Status? {
        if (f.function != 0x11 || f.bytes.size < 40) return null
        val probes = f.u8(8)
        val cells = f.u8(9)
        if (probes > 8 || cells !in 1..32) return null
        val o = 2 * (cells + probes)
        if (f.bytes.size < 66 + o) return null

        val cellsV = List(cells) { f.u16(34 + 2 * it) / 1000f }
        if (cellsV.all { it == 0f }) return null
        val temperatures = List(probes) { f.s16(34 + 2 * cells + 2 * it).toFloat() }.filter(::plausibleC)
        val mosC = f.s16(34 + o).toFloat().takeIf(::plausibleC)
        val packV = f.u16(38 + o) / 100f
        val percent = f.u16(42 + o)
        val out = f.u8(46 + o)
        val into = f.u8(47 + o)
        val fullAh = f.u32(50 + o) / 1e6f
        val leftAh = f.u32(54 + o) / 1e6f
        val totalAh = f.u32(58 + o) / 1e3f
        val counts = f.bytes.size >= 108 + o
        val outAh = if (counts) f.u32(96 + o) / 1e3 else 0.0
        val inAh = if (counts) f.u32(100 + o) / 1e3 else 0.0
        val counted = outAh > 0 || inAh > 0
        val flow = when (f.u8(7)) {
            1 -> Flow.IDLE
            2 -> Flow.CHARGING
            3 -> Flow.STANDBY
            4 -> Flow.DISCHARGING
            else -> Flow.UNKNOWN
        }
        return Status(
            rawA = f.s16(40 + o) / 10f,
            flow = flow,
            chemistry = if (f.bytes.size >= 96 + o) chemistryOf(f.u16(94 + o)) else null,
            fullAh = fullAh,
        ) { amps ->
            BmsSample(
                timeMs = timeMs,
                cellsV = cellsV,
                packV = if (packV > 0f) packV else cellsV.sum(),
                currentA = amps,
                bmsPercent = percent.coerceIn(0, 100),
                bmsFullAh = fullAh,
                bmsRemainingAh = leftAh,
                bmsTotalAh = totalAh,
                temperaturesC = temperatures,
                mosTemperatureC = mosC,
                charging = flow == Flow.CHARGING,
                dischargeAllowed = out == 0x01 || out == CHARGER_CONNECTED,
                chargeAllowed = into == 0x01 || into == WAITING,
                problem = problem(out, into, flow == Flow.CHARGING),
                outAh = outAh.takeIf { counted },
                inAh = inAh.takeIf { counted },
            )
        }
    }

    private fun legacy(f: AntFrame, timeMs: Long): Status? {
        val cells = f.u8(123)
        if (cells !in 1..32) return null
        val cellsV = List(cells) { f.u16be(6 + 2 * it) / 1000f }
        if (cellsV.all { it == 0f }) return null
        val packV = f.u16be(4) / 10f
        // The board's own two come first: its switches and its balancer.
        val temperatures = List(4) { f.s16be(95 + 2 * it).toFloat() }.filter(::plausibleC)
        val mosC = f.s16be(91).toFloat().takeIf(::plausibleC)
        val percent = f.u8(74)
        val into = f.u8(103)
        val out = f.u8(104)
        val fullAh = f.u32be(75) / 1e6f
        val leftAh = f.u32be(79) / 1e6f
        val totalAh = f.u32be(83) / 1e3f
        return Status(
            rawA = f.u32be(70).toInt() / 10f,
            flow = Flow.UNKNOWN,
            chemistry = null,
            fullAh = fullAh,
        ) { amps ->
            val charging = amps < -0.3f
            BmsSample(
                timeMs = timeMs,
                cellsV = cellsV,
                packV = if (packV > 0f) packV else cellsV.sum(),
                currentA = amps,
                bmsPercent = percent.coerceIn(0, 100),
                bmsFullAh = fullAh,
                bmsRemainingAh = leftAh,
                bmsTotalAh = totalAh,
                temperaturesC = temperatures,
                mosTemperatureC = mosC,
                charging = charging,
                dischargeAllowed = out == 0x01 || out == CHARGER_CONNECTED,
                chargeAllowed = into == 0x01 || into == WAITING,
                problem = problem(out, into, charging),
            )
        }
    }

    private const val CHARGER_CONNECTED = 0x0B
    private const val WAITING = 0x0E

    /**
     * From the states of the two switches. The outgoing side comes first: it is the one that stops the scooter.
     * The codes follow esphome-ant-bms; its capture of a board switched off by hand shows 0x0F on both sides.
     */
    private fun problem(out: Int, into: Int, charging: Boolean): BmsProblem? = when (out) {
        0x01, CHARGER_CONNECTED -> null
        0x00 -> if (charging) null else BmsProblem.SWITCHED_OFF
        0x02, 0x05, 0x10 -> BmsProblem.CELL_TOO_LOW
        0x03, 0x04 -> BmsProblem.TOO_MUCH_CURRENT
        0x06, 0x07, 0x0A -> BmsProblem.TOO_HOT
        0x0C -> BmsProblem.SHORT_CIRCUIT
        0x0F -> BmsProblem.SWITCHED_OFF
        0x11 -> BmsProblem.TOO_COLD
        0x12 -> BmsProblem.CELLS_UNEVEN
        else -> BmsProblem.OTHER
    } ?: when (into) {
        // Off, on, full, reserved, waiting, turned off by hand: nothing is wrong, chargeAllowed tells the rest.
        0x00, 0x01, 0x04, 0x0B, WAITING, 0x0F, 0x13 -> null
        0x02, 0x05, 0x10 -> BmsProblem.CELL_TOO_HIGH
        0x03 -> BmsProblem.TOO_MUCH_CURRENT
        0x06, 0x07, 0x0A -> BmsProblem.TOO_HOT
        0x11 -> BmsProblem.TOO_COLD
        0x12 -> BmsProblem.CELLS_UNEVEN
        else -> BmsProblem.OTHER
    }

    /** Boards send -40 or worse for a probe that is not there. */
    private fun plausibleC(c: Float) = c > -40f && c < 150f

    /** null for "custom", "none" and anything unknown. */
    fun chemistryOf(code: Int): Chemistry? = when (code) {
        0xFAF1 -> Chemistry.NMC
        0xFAF2 -> Chemistry.LFP
        0xFAF3 -> Chemistry.LTO
        0xFAF6 -> Chemistry.SODIUM
        else -> null
    }
}

/** Collects the settings replies and gives out only what makes sense. */
class AntSettings {
    private var chemistry: Chemistry? = null
    private var overV: Float? = null
    private var underV: Float? = null
    private var nominalAh: Float? = null

    /** Model and firmware as the board spells them. */
    var identity: String? = null
        private set

    fun onStatus(status: AntDecoder.Status) {
        if (chemistry == null) chemistry = status.chemistry
        if (nominalAh == null) nominalAh = status.fullAh.takeIf(::plausibleAh)
    }

    /** Returns true when [f] was a settings reply. */
    fun onFrame(f: AntFrame): Boolean {
        if (f.legacy || f.function != 0x12) return false
        val start = f.address
        val end = start + f.bytes.size - 6
        fun has(address: Int, size: Int) = address >= start && address + size <= end
        fun at(address: Int) = 6 + address - start
        if (has(0x0000, 2)) overV = f.u16(at(0x0000)) / 1000f
        if (has(0x000C, 2)) underV = f.u16(at(0x000C)) / 1000f
        if (has(0x0098, 2)) AntDecoder.chemistryOf(f.u16(at(0x0098)))?.let { chemistry = it }
        if (has(0x00A2, 4)) {
            // Whole Ah in one reference, millionths in the status frame: tell them apart by size.
            val raw = f.u32(at(0x00A2))
            (if (raw >= 100_000) raw / 1e6f else raw.toFloat()).takeIf(::plausibleAh)?.let { nominalAh = it }
        }
        if (has(0x026C, 0x20)) {
            fun text(address: Int) = String(f.bytes, at(address), 16, Charsets.ISO_8859_1).filter { it in ' '..'~' }.trim()
            identity = "${text(0x026C)} ${text(0x027C)}"
        }
        return true
    }

    fun result(): BmsSettings {
        val over = overV
        val byLimit = when {
            over == null -> null
            over in 4.0f..4.5f -> Chemistry.NMC
            over in 3.5f..3.85f -> Chemistry.LFP
            over in 2.4f..3.0f -> Chemistry.LTO
            else -> null
        }
        // The charging limit is what protects the cells, so it wins over a forgotten cell type.
        val told = chemistry
        val chem = when {
            told == null -> byLimit
            told == Chemistry.SODIUM -> told
            byLimit != null -> byLimit
            else -> told
        }
        // Protection sits a little above a full cell.
        val full = if (over == null) null else when (chem) {
            Chemistry.NMC -> if (over > 4.36f) 4.35f else (over - 0.03f).coerceAtMost(4.20f).takeIf { over in 4.0f..4.5f }
            Chemistry.LFP -> (over - 0.05f).coerceAtMost(3.60f).takeIf { over in 3.5f..3.85f }
            Chemistry.LTO -> (over - 0.05f).coerceAtMost(2.70f).takeIf { over in 2.4f..3.0f }
            Chemistry.SODIUM -> (over - 0.05f).coerceAtMost(4.00f).takeIf { over in 3.7f..4.3f }
            null -> null
        }
        val empty = underV?.takeIf {
            when (chem) {
                Chemistry.NMC -> it in 2.4f..3.5f
                Chemistry.LFP -> it in 2.0f..3.1f
                Chemistry.LTO -> it in 1.4f..2.2f
                Chemistry.SODIUM -> it in 1.4f..2.8f
                null -> false
            }
        }
        return BmsSettings(chem, full, empty, nominalAh)
    }

    private fun plausibleAh(ah: Float) = ah in 1f..1000f
}

/**
 * Whether a board counts current out of the battery as positive. Boards in captures do. Only a board that keeps saying
 * it is charging while the current reads as leaving is taken to count the other way round; a word that lags behind the
 * throttle or the brake for a moment does not do that. Kept per battery through [save].
 */
class CurrentSign(saved: String? = null) {
    private var votes = 0
    private var sign = 1

    init {
        val parts = saved?.split(',')?.mapNotNull { it.toIntOrNull() }
        if (parts?.size == 2) {
            votes = parts[0].coerceIn(-SURE, SURE)
            sign = if (parts[1] < 0) -1 else 1
        }
    }

    fun outgoing(rawA: Float, flow: AntDecoder.Flow): Float {
        if (flow == AntDecoder.Flow.CHARGING && kotlin.math.abs(rawA) > 1f) {
            votes = (votes + if (rawA > 0) -1 else 1).coerceIn(-SURE, SURE)
            if (votes == SURE) sign = 1 else if (votes == -SURE) sign = -1
        }
        return if (rawA == 0f) 0f else rawA * sign
    }

    fun save() = "$votes,$sign"

    private companion object {
        /** Readings, one a second. */
        const val SURE = 30
    }
}
