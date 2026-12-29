package com.intuition.szscooter.record

import android.content.Context
import android.provider.Settings
import android.util.Log
import com.intuition.szscooter.LastVolts
import com.intuition.szscooter.Vehicle
import com.intuition.szscooter.core.BmsSample
import com.intuition.szscooter.core.GpsFix
import com.intuition.szscooter.core.RideEngine
import com.intuition.szscooter.core.RideSummary
import com.intuition.szscooter.core.TracePoint
import com.intuition.szscooter.core.Volts
import com.intuition.szscooter.core.ant.AntDecoder
import com.intuition.szscooter.core.ant.AntFrames
import com.intuition.szscooter.core.ant.CurrentSign
import com.intuition.szscooter.core.ride.StartHeight
import com.intuition.szscooter.core.record.BlockFile
import com.intuition.szscooter.core.record.BlockInfo
import com.intuition.szscooter.core.record.Csv
import com.intuition.szscooter.core.record.Stream
import com.intuition.szscooter.core.ride.Regen
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/**
 * Where the full recordings are: one folder per ride, named by the ride's start, with one file for each time the
 * recording was started. Called on the main thread unless said otherwise.
 */
internal class Recordings(private val context: Context, vehicle: Vehicle) {
    private val root = File(context.filesDir, if (vehicle == Vehicle.SCOOTER) "recordings" else "recordings-bicycle")
    private val trackTimes = File(context.filesDir, if (vehicle == Vehicle.SCOOTER) "track-times" else "track-times-bicycle")
    private val disk = Executors.newSingleThreadExecutor { Thread(it, "recordings") }
    private val firstLook = disk.submit(Callable {
        root.listFiles().orEmpty().mapNotNull { f -> f.name.toLongOrNull()?.let { it to size(f) } }.toMap()
    })
    private val sizes: MutableMap<Long, Long> by lazy { firstLook.get().toMutableMap() }

    fun folder(rideMs: Long) = File(root, "$rideMs")

    /** Any thread. Oldest first. */
    fun parts(rideMs: Long): List<File> = parts(folder(rideMs))

    private fun parts(folder: File) =
        folder.listFiles().orEmpty().filter { it.name.endsWith(PART) }.sortedBy { it.name.removeSuffix(PART).toLongOrNull() }

    private fun size(folder: File) = parts(folder).sumOf { it.length() }

    val all: Set<Long> get() = sizes.keys.toSet()
    fun has(rideMs: Long) = rideMs in sizes
    fun bytes(): Long = sizes.values.sum()

    /** A part of this many bytes was added to the ride. */
    fun grew(rideMs: Long, by: Long) {
        sizes[rideMs] = (sizes[rideMs] ?: 0L) + by
    }

    fun delete(rideMs: Long) {
        sizes.remove(rideMs)
        disk.execute {
            remove(folder(rideMs))
            File(trackTimes, "$rideMs").delete()
        }
    }

    // ---------- When each point of the kept trace was passed; the trace itself has no times ----------

    fun passed(rideMs: Long, meters: Float, timeMs: Long) = disk.execute {
        try {
            trackTimes.mkdirs()
            DataOutputStream(FileOutputStream(File(trackTimes, "$rideMs"), true).buffered()).use {
                it.writeFloat(meters)
                it.writeLong(timeMs)
            }
        } catch (e: IOException) {
            Log.w(TAG, "Could not keep the time of a trace point", e)
        }
    }

    /** Any thread. (metres, time) in the order of the road. */
    fun trackTimes(rideMs: Long): List<Pair<Float, Long>> = disk.submit(Callable {
        val points = ArrayList<Pair<Float, Long>>()
        try {
            DataInputStream(File(trackTimes, "$rideMs").inputStream().buffered()).use {
                while (true) {
                    val point = it.readFloat() to it.readLong()
                    // After the app was stopped a ride goes on from a little earlier: what came after that is void.
                    while (points.isNotEmpty() && points.last().first >= point.first) points.removeAt(points.size - 1)
                    points += point
                }
            }
        } catch (_: EOFException) {
        } catch (_: IOException) {
        }
        points
    }).get()

    // ---------- A ride drawn again ----------

    /** Not on the main thread. The ride with what its recording tells and the ride itself does not say yet. */
    fun redrawn(ride: RideSummary): RideSummary {
        val fixes = ArrayList<Regen.Fix>(); val power = ArrayList<Regen.Power>()
        rows(ride.startMs, Stream.GPS, "time_ms", "latitude_deg", "longitude_deg", "speed_m_s") { v ->
            fixes += Regen.Fix(v[0]?.toLongOrNull() ?: return@rows, v[1]?.toDoubleOrNull() ?: return@rows, v[2]?.toDoubleOrNull() ?: return@rows,
                v[3]?.toDoubleOrNull() ?: return@rows)
        }
        rows(ride.startMs, Stream.BATTERY, "time_ms", "pack_v", "current_a") { v ->
            power += Regen.Power(v[0]?.toLongOrNull() ?: return@rows, (v[1]?.toDoubleOrNull() ?: return@rows) * (v[2]?.toDoubleOrNull() ?: return@rows))
        }
        power.sortBy { it.timeMs }
        val drawn = if (ride.trace.any { it.watts != null }) ride else Regen.retrace(ride, fixes.sortedBy { it.timeMs }, power) ?: ride
        val peaked = if (drawn.maxWatts == null && power.isNotEmpty()) Regen.peaks(drawn, power) else drawn
        return if (peaked.startVolts == null) withVolts(peaked) else peaked
    }

    /** Not on the main thread. The ride with the altitude at its start put right; [parked] is where the one before it ended. */
    fun levelled(ride: RideSummary, parked: TracePoint?): RideSummary {
        // With a barometer it was right from the beginning.
        if (parts(ride.startMs).any { part -> BlockFile(part).use { f -> f.places.any { it.info.stream == Stream.PRESSURE } } }) return ride
        val right = StartHeight.settle(ride.trace, fixes(ride.startMs), parked) ?: return ride
        return ride.copy(trace = right.trace, climbM = (ride.climbM + right.climb).coerceAtLeast(0.0).toFloat(),
            descentM = (ride.descentM + right.descent).coerceAtLeast(0.0).toFloat())
    }

    private fun fixes(rideMs: Long): List<GpsFix> {
        val fixes = ArrayList<GpsFix>()
        rows(rideMs, Stream.GPS, "time_ms", "latitude_deg", "longitude_deg", "accuracy_m", "speed_m_s",
            "altitude_sea_level_m", "altitude_sea_level_accuracy_m", "altitude_ellipsoid_m", "altitude_ellipsoid_accuracy_m") { v ->
            val sea = v[5]?.toDoubleOrNull()
            fixes += GpsFix(v[0]?.toLongOrNull() ?: return@rows, v[1]?.toDoubleOrNull() ?: return@rows, v[2]?.toDoubleOrNull() ?: return@rows,
                v[3]?.toFloatOrNull() ?: 100f, v[4]?.toFloatOrNull(), sea ?: v[7]?.toDoubleOrNull(), (if (sea != null) v[6] else v[8])?.toFloatOrNull())
        }
        return fixes.sortedBy { it.timeMs }
    }

    /** Not on the main thread. Lets [engine] live through a recorded ride once more, as it was heard on the road. */
    fun relive(ride: RideSummary, engine: RideEngine, sign: CurrentSign) {
        val heard = ArrayList<Pair<Long, () -> Unit>>()
        val frames = AntFrames()
        rows(ride.startMs, Stream.MESSAGES, "time_ms", "direction", "hex") { v ->
            val time = v[0]?.toLongOrNull() ?: return@rows
            val hex = v[2]?.takeIf { v[1] == "received" && it.length % 2 == 0 } ?: return@rows
            val bytes = try { ByteArray(hex.length / 2) { hex.substring(2 * it, 2 * it + 2).toInt(16).toByte() } } catch (_: NumberFormatException) { return@rows }
            for (frame in frames.feed(bytes)) {
                val status = AntDecoder.status(frame, time) ?: continue
                heard += time to { val sample: BmsSample = status.sample(sign.outgoing(status.rawA, status.flow)); engine.onBms(sample) }
            }
        }
        for (fix in fixes(ride.startMs)) heard += fix.timeMs to { engine.onGps(fix) }
        if (heard.isEmpty()) return
        engine.startRide(ride.startMs, ride.people)
        heard.filter { it.first <= ride.endMs }.sortedBy { it.first }.forEach { it.second() }
        engine.endRide(ride.endMs)
        engine.onBmsLost(ride.endMs)
    }

    /** Not on the main thread. The last voltages in the recording of a ride. */
    fun lastVolts(rideMs: Long): LastVolts? {
        var last: LastVolts? = null
        rows(rideMs, Stream.BATTERY, "time_ms", "pack_v", *CELLS) { v ->
            val time = v[0]?.toLongOrNull() ?: return@rows
            val pack = v[1]?.toFloatOrNull()?.takeIf { it > 0 } ?: return@rows
            if (last.let { it != null && time < it.timeMs }) return@rows
            val cells = v.drop(2).mapNotNull { it?.toFloatOrNull() }
            last = LastVolts(time, pack, cells.takeIf { it.isNotEmpty() }?.average()?.toFloat(), cells.minOrNull())
        }
        return last
    }

    /** The first and the last voltage of the ride, when its recording was already running then. */
    private fun withVolts(ride: RideSummary): RideSummary {
        var first: Pair<Long, Volts>? = null; var last = first
        rows(ride.startMs, Stream.BATTERY, "time_ms", "pack_v", "current_a", *CELLS) { v ->
            val time = v[0]?.toLongOrNull() ?: return@rows
            val pack = v[1]?.toFloatOrNull()?.takeIf { it > 0 } ?: return@rows
            // A charger would lift the last one.
            if ((v[2]?.toFloatOrNull() ?: 0f) < 0) return@rows
            val volts = Volts(pack, v.drop(3).mapNotNull { it?.toFloatOrNull() }.takeIf { it.isNotEmpty() }?.average()?.toFloat())
            if (first.let { it == null || time < it.first }) first = time to volts
            if (last.let { it == null || time > it.first }) last = time to volts
        }
        val a = first ?: return ride; val b = last ?: return ride
        return if (a.first > ride.startMs + NEAR_MS || b.first < ride.endMs - NEAR_MS) ride else ride.copy(startVolts = a.second, endVolts = b.second)
    }

    private inline fun rows(rideMs: Long, stream: Stream, vararg columns: String, each: (List<String?>) -> Unit) {
        for (part in parts(rideMs)) BlockFile(part).use { file ->
            for (place in file.places) {
                if (place.info.stream != stream || place.info.kind != BlockInfo.ROWS) continue
                val lines = (file.content(place) ?: continue).decodeToString().lineSequence().filter { it.isNotEmpty() }.iterator()
                if (!lines.hasNext()) continue
                val at = Csv.split(lines.next()).let { own -> columns.map(own::indexOf) }
                for (line in lines) { val fields = Csv.split(line); each(at.map { fields.getOrNull(it) }) }
            }
        }
    }

    // ---------- One clock for the whole ride ----------

    /**
     * What to add to the time since the phone started to get nanoseconds since 1970. The same for every part of a ride,
     * whatever happens to the phone's clock meanwhile, unless the phone was restarted in between. Any thread.
     */
    fun clockOffset(rideMs: Long, now: Long): Long {
        val boot = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0)
        val file = File(folder(rideMs), "clock")
        try {
            val (savedBoot, offset) = file.readText().trim().split(' ')
            if (savedBoot.toInt() == boot) return offset.toLong()
        } catch (_: IOException) {
        } catch (_: RuntimeException) {
        }
        file.writeText("$boot $now")
        return now
    }

    companion object {
        private const val TAG = "SzScooterRecordings"
        const val PART = ".rec"
        private val CELLS = Array(32) { "cell_${it + 1}_v" }
        private const val NEAR_MS = 60_000L

        fun remove(folder: File) {
            folder.listFiles().orEmpty().forEach { it.delete() }
            folder.delete()
        }
    }
}
