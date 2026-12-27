package com.intuition.szscooter.core

// The contract between the parts of the app. Do not change a signature without the lead's word.
// All times are wall-clock milliseconds passed in by the caller; nothing in :core reads a clock.

// ---------- What comes in ----------

/** One reading from the battery board. */
data class BmsSample(
    val timeMs: Long,
    /** Volts, one per cell in series. */
    val cellsV: List<Float>,
    val packV: Float,
    /** Amps. Positive = leaving the battery (riding), negative = going in (charging or regen). */
    val currentA: Float,
    /** The percentage the board itself claims. Shown only for comparison, never trusted. */
    val bmsPercent: Int,
    /** Full capacity typed into the board by whoever set it up; 0 when it reports none. */
    val bmsFullAh: Float,
    val bmsRemainingAh: Float,
    /** Lifetime Ah through the battery as counted by the board, or 0. */
    val bmsTotalAh: Float,
    val temperaturesC: List<Float>,
    val mosTemperatureC: Float?,
    val charging: Boolean,
    val dischargeAllowed: Boolean,
    val chargeAllowed: Boolean,
    /** Set when the board has cut the battery off or reports a fault. */
    val problem: BmsProblem? = null,
    /** Lifetime Ah out of and into the battery. The board counts them also while the app is away; null when it does not. */
    val outAh: Double? = null,
    val inAh: Double? = null,
)

enum class BmsProblem { CELL_TOO_LOW, CELL_TOO_HIGH, TOO_MUCH_CURRENT, TOO_HOT, TOO_COLD, SHORT_CIRCUIT, SWITCHED_OFF, CELLS_UNEVEN, OTHER }

enum class Chemistry { NMC, LFP, LTO, SODIUM }

/** Read once from the board's settings when it answers; every field may be missing. */
data class BmsSettings(
    val chemistry: Chemistry? = null,
    val cellFullV: Float? = null,
    val cellEmptyV: Float? = null,
    val nominalAh: Float? = null,
)

data class GpsFix(
    val timeMs: Long,
    val lat: Double,
    val lon: Double,
    val accuracyM: Float,
    /** Doppler speed from the receiver, null if the fix has none. */
    val speedMps: Float?,
    val altitudeM: Double?,
    val altitudeAccuracyM: Float?,
)

// ---------- What the models answer ----------

data class BatteryEstimate(
    /** Real charge left, 0..100. 0 = the weakest cell reaches its cut-off while riding. */
    val percent: Float,
    /** Likely error of [percent], in points (one sigma). */
    val percentError: Float,
    /** Real capacity of this battery as learned. */
    val capacityAh: Float,
    val capacityErrorAh: Float,
    /** What the board (or the owner) says the battery should hold; null when unknown. */
    val nominalAh: Float?,
    /** 0..1: how settled the learned capacity is. 0 = still the label's number. */
    val learned: Float,
    /** Energy that can still be taken out at the scooter's usual load. */
    val energyLeftWh: Float,
    /** Energy a full battery gives at the usual load. */
    val energyFullWh: Float,
    /** Resistance of the whole pack, ohms. */
    val resistanceOhm: Float,
    val chemistry: Chemistry,
    /** Index (0-based) and lag of the weakest cell under the average, volts at rest. */
    val weakestCell: Int,
    val weakestCellLagV: Float,
    /** Equivalent full charge cycles seen by the app. */
    val cycles: Float,
)

/** A stretch of road, about 200 to 500 m, that the consumption model learns from. */
data class Segment(
    val people: Int,
    val meters: Float,
    val seconds: Float,
    /** Integral of v^2 over distance, (m/s)^2 * m. */
    val speedSqMeters: Float,
    val climbM: Float,
    val descentM: Float,
    /** Energy taken from the battery, regen subtracted. */
    val wh: Float,
)

data class RangeEstimate(
    val km: Float,
    val lowKm: Float,
    val highKm: Float,
    /** What the range is based on. */
    val whPerKm: Float,
)

/** One point of the ride's trace, about every 10 m and wherever the scooter stopped; farther apart on long rides. */
data class TracePoint(
    val meters: Float,
    val altitudeM: Float?,
    /** What the stretch that ends here took, regen subtracted: below 0 it gave more than it took. */
    val whPerKm: Float,
    val speedKmh: Float,
    val lat: Double,
    val lon: Double,
    /** What braking put back into the battery on that stretch; null when unknown, as in rides from before it was counted. */
    val regenWh: Float? = null,
    /** The battery's mean power while the scooter moved over that stretch, below 0 when it was charged; null when unknown. */
    val watts: Float? = null,
    /** How long the scooter moved over that stretch with the battery heard. */
    val seconds: Float? = null,
) {
    /** [watts], or for rides kept without it, what the consumption and the speed there make of it. */
    val power: Float get() = watts ?: (whPerKm * speedKmh)
    /** Mean power put back over the stretch. */
    val regenPower: Float get() {
        val back = regenWh ?: return 0f
        return if (seconds != null && seconds > 0) back * 3600 / seconds else 0f
    }
}

/** The voltage of the whole battery and the average of its cells. */
data class Volts(val pack: Float, val cell: Float?) {
    companion object {
        fun of(sample: BmsSample): Volts? = if (sample.packV > 0) Volts(sample.packV, sample.cellsV.takeIf { it.isNotEmpty() }?.average()?.toFloat()) else null
    }
}

data class RideProgress(
    val startMs: Long,
    val people: Int,
    val km: Float,
    val movingSeconds: Int,
    val totalSeconds: Int,
    val wh: Float,
    val ah: Float,
    /** null until the ride is long enough for the number to mean something (300 m). */
    val whPerKm: Float?,
    val climbM: Float,
    val descentM: Float,
    val maxKmh: Float,
    val percentUsed: Float,
    val trace: List<TracePoint>,
    /** What braking put back into the battery; [wh] is after it. null while no battery has been heard. */
    val regenWh: Float? = null,
    /** The highest single reading of the battery's power, and of the power braking put back; null when unknown. */
    val maxWatts: Float? = null,
    val maxRegenWatts: Float? = null,
    /** The first and the newest reading of the ride; null when no battery was heard. */
    val startVolts: Volts? = null,
    val endVolts: Volts? = null,
)

/** A finished ride, as kept in the list. */
data class RideSummary(
    val startMs: Long,
    val endMs: Long,
    val people: Int,
    val km: Float,
    val movingSeconds: Int,
    val wh: Float,
    val ah: Float,
    val whPerKm: Float?,
    val climbM: Float,
    val descentM: Float,
    val avgKmh: Float,
    val maxKmh: Float,
    val startPercent: Float?,
    val endPercent: Float?,
    val trace: List<TracePoint>,
    /** What braking put back into the battery; [wh] is after it. null when unknown. */
    val regenWh: Float? = null,
    /** The highest single reading of the battery's power, and of the power braking put back; null when unknown. */
    val maxWatts: Float? = null,
    val maxRegenWatts: Float? = null,
    /** The first and the newest reading of the ride; null when no battery was heard. */
    val startVolts: Volts? = null,
    val endVolts: Volts? = null,
)

/** What the engine knows right now. */
data class EngineState(
    /** null when there is no recent fix. 0 when standing still. */
    val speedKmh: Float?,
    val altitudeM: Float?,
    val battery: BatteryEstimate?,
    val sample: BmsSample?,
    val powerW: Float?,
    /** Over about the last 500 m. */
    val whPerKmNow: Float?,
    val range: RangeEstimate?,
    /** Range for one and for two people, index 0 and 1. */
    val rangeByPeople: List<RangeEstimate>?,
    val people: Int,
    val ride: RideProgress?,
    /** What a full charge gives with [people] aboard. */
    val fullRangeKm: Float?,
)

// ---------- The models. Saved state is a JSON string each model writes and reads itself. ----------

interface BatteryModel {
    fun onSettings(settings: BmsSettings)
    /** Owner's own number for the battery's label, or null to use the board's. */
    fun setNominalAh(ah: Float?)
    fun onSample(sample: BmsSample)
    val estimate: BatteryEstimate?
    fun save(): String
}

interface ConsumptionModel {
    fun onSegment(segment: Segment)
    /** Range on flat-ish ground the way this scooter is usually ridden; [recent] leans it towards the current ride. */
    fun range(energyLeftWh: Float, energyErrorWh: Float, people: Int, recent: List<Segment>): RangeEstimate
    fun save(): String
}

interface AltitudeTracker {
    fun onGps(fix: GpsFix)
    /** Barometer, when the phone has one. */
    fun onPressure(timeMs: Long, hPa: Float)
    val altitudeM: Float?
    /** Running totals since the tracker was made, free of GPS jitter. */
    val climbM: Float
    val descentM: Float
}

interface RideEngine {
    fun onBms(sample: BmsSample)
    fun onSettings(settings: BmsSettings)
    fun setNominalAh(ah: Float?)
    /** The board stopped answering. */
    fun onBmsLost(timeMs: Long)
    fun onGps(fix: GpsFix)
    fun onPressure(timeMs: Long, hPa: Float)
    fun startRide(timeMs: Long, people: Int)
    /** May be called during a ride; the change applies from here on. */
    fun setPeople(people: Int)
    /** Returns null (and forgets the ride) when it was shorter than 100 m. */
    fun endRide(timeMs: Long): RideSummary?
    val state: EngineState
    /** When the scooter was last certainly being ridden during this ride. A ride nobody ended is over at that moment. */
    val lastRidingMs: Long
    /** True when the saved state it was given could not be used, wholly or in part. */
    val discardedSaved: Boolean
    /** A new engine that was told the same about the battery and the riders, but has learned nothing yet. */
    fun afresh(): RideEngine
    /** Everything learned, plus an unfinished ride, so nothing is lost if the phone stops the app. */
    fun save(): String
}

/** The one place that names the implementations. */
object Models {
    fun battery(saved: String?): BatteryModel = BatteryModelImpl(saved)
    fun consumption(saved: String?): ConsumptionModel = ConsumptionModelImpl(saved)
    fun altitude(): AltitudeTracker = AltitudeTrackerImpl()
    /** [electric] is false for a vehicle without a battery: then nothing is guessed about energy. */
    fun engine(saved: String?, electric: Boolean = true): RideEngine = RideEngineImpl(saved, electric)
}
