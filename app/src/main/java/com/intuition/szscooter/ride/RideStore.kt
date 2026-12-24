package com.intuition.szscooter.ride

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.AtomicFile
import android.util.Log
import com.intuition.szscooter.Vehicle
import com.intuition.szscooter.core.RideSummary
import com.intuition.szscooter.core.TracePoint
import com.intuition.szscooter.core.Volts
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import kotlin.math.roundToInt

/** Rides and the learned state on disk. Called on the main thread; the disk work runs in order on one thread. */
internal class RideStore(private val context: Context, private val vehicle: Vehicle) {
    private val disk = Executors.newSingleThreadExecutor { Thread(it, "storage") }
    private val database = Database(context, if (vehicle == Vehicle.SCOOTER) "rides.db" else "rides-bicycle.db")

    private val firstRead = disk.submit(Callable {
        guarded("read the rides", emptyList()) {
            database.readableDatabase.query("rides", SUMMARY, null, null, null, null, "start_ms DESC")
                .use { c -> buildList { while (c.moveToNext()) add(summary(c, emptyList())) } }
        }
    })
    private var cached: List<RideSummary>? = null

    fun rides(): List<RideSummary> = cached ?: firstRead.get().also { cached = it }

    fun ride(startMs: Long): RideSummary? = disk.submit(Callable {
        guarded("read a ride", null) {
            database.readableDatabase
                .query("rides", SUMMARY + "trace", "start_ms = ?", arrayOf("$startMs"), null, null, null)
                .use { c -> if (c.moveToFirst()) summary(c, unpack(c.getBlob(SUMMARY.size))) else null }
        }
    }).get()

    fun add(ride: RideSummary) {
        cached = (rides().filter { it.startMs != ride.startMs } + ride.copy(trace = emptyList()))
            .sortedByDescending { it.startMs }
        disk.execute {
            guarded("keep the ride", Unit) {
                val values = ContentValues().apply {
                    put("start_ms", ride.startMs)
                    put("end_ms", ride.endMs)
                    put("people", ride.people)
                    put("km", ride.km)
                    put("moving_s", ride.movingSeconds)
                    put("wh", ride.wh)
                    put("ah", ride.ah)
                    put("wh_per_km", ride.whPerKm)
                    put("climb_m", ride.climbM)
                    put("descent_m", ride.descentM)
                    put("avg_kmh", ride.avgKmh)
                    put("max_kmh", ride.maxKmh)
                    put("start_percent", ride.startPercent)
                    put("end_percent", ride.endPercent)
                    put("trace", pack(ride.trace))
                    put("regen_wh", ride.regenWh)
                    put("max_w", ride.maxWatts)
                    put("max_regen_w", ride.maxRegenWatts)
                    put("start_v", ride.startVolts?.pack)
                    put("start_cell_v", ride.startVolts?.cell)
                    put("end_v", ride.endVolts?.pack)
                    put("end_cell_v", ride.endVolts?.cell)
                }
                database.writableDatabase
                    .insertWithOnConflict("rides", null, values, SQLiteDatabase.CONFLICT_REPLACE)
            }
        }
    }

    fun delete(startMs: Long) {
        cached = rides().filter { it.startMs != startMs }
        disk.execute {
            guarded("delete a ride", Unit) {
                database.writableDatabase.delete("rides", "start_ms = ?", arrayOf("$startMs"))
            }
        }
    }

    // ---------- What the engine has learned: one file per battery ----------

    private fun engineFile(address: String?) =
        AtomicFile(File(context.filesDir, if (vehicle == Vehicle.BICYCLE) "bicycle.json" else "engine-${address?.filter(Char::isLetterOrDigit) ?: "none"}.json"))

    fun readEngine(address: String?): String? = disk.submit(Callable {
        try {
            engineFile(address).readFully().decodeToString()
        } catch (e: FileNotFoundException) {
            null
        } catch (e: Exception) {
            Log.e(TAG, "Could not read the learned state", e)
            null
        }
    }).get()

    /** Written whole beside the old file, then swapped in. */
    fun writeEngine(address: String?, json: String) = disk.execute {
        val file = engineFile(address)
        guarded("keep the learned state", Unit) {
            val out = file.startWrite()
            try {
                out.write(json.encodeToByteArray())
                file.finishWrite(out)
            } catch (e: Exception) {
                file.failWrite(out)
                throw e
            }
        }
    }

    /** Every battery's state, by the letters and digits of its address; null stands for no battery chosen. Not on the main thread. */
    fun engines(): Map<String?, String> = disk.submit(Callable {
        context.filesDir.listFiles().orEmpty()
            .filter { it.name.startsWith("engine-") && it.name.endsWith(".json") }
            .associate { f ->
                f.name.removePrefix("engine-").removeSuffix(".json").takeIf { it != "none" } to
                    guarded("read what was learned", "") { AtomicFile(f).readFully().decodeToString() }
            }
    }).get()

    fun deleteEngine(address: String?) = disk.execute { engineFile(address).delete() }

    /** Puts an unreadable state aside instead of writing over it. */
    fun setAsideEngine(address: String?) = disk.execute {
        val file = engineFile(address).baseFile
        file.renameTo(File(file.path + ".unreadable"))
    }

    private fun <T> guarded(what: String, otherwise: T, work: () -> T): T = try {
        work()
    } catch (e: Exception) {
        Log.e(TAG, "Could not $what", e)
        otherwise
    }

    private fun summary(c: Cursor, trace: List<TracePoint>) = RideSummary(
        startMs = c.getLong(0),
        endMs = c.getLong(1),
        people = c.getInt(2),
        km = c.getFloat(3),
        movingSeconds = c.getInt(4),
        wh = c.getFloat(5),
        ah = c.getFloat(6),
        whPerKm = c.floatOrNull(7),
        climbM = c.getFloat(8),
        descentM = c.getFloat(9),
        avgKmh = c.getFloat(10),
        maxKmh = c.getFloat(11),
        startPercent = c.floatOrNull(12),
        endPercent = c.floatOrNull(13),
        trace = trace,
        regenWh = c.floatOrNull(14),
        maxWatts = c.floatOrNull(15),
        maxRegenWatts = c.floatOrNull(16),
        startVolts = c.floatOrNull(17)?.let { Volts(it, c.floatOrNull(18)) },
        endVolts = c.floatOrNull(19)?.let { Volts(it, c.floatOrNull(20)) },
    )

    private fun Cursor.floatOrNull(column: Int) = if (isNull(column)) null else getFloat(column)

    private fun pack(trace: List<TracePoint>): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(DeflaterOutputStream(bytes)).use { out ->
            out.writeByte(3)
            out.writeInt(trace.size)
            for (p in trace) {
                out.writeFloat(p.meters)
                out.writeFloat(p.altitudeM ?: Float.NaN)
                out.writeFloat(p.whPerKm)
                out.writeFloat(p.speedKmh)
                out.writeInt((p.lat * 1e7).roundToInt())
                out.writeInt((p.lon * 1e7).roundToInt())
                out.writeFloat(p.regenWh ?: Float.NaN)
                out.writeFloat(p.watts ?: Float.NaN)
                out.writeFloat(p.seconds ?: Float.NaN)
            }
        }
        return bytes.toByteArray()
    }

    private fun unpack(blob: ByteArray?): List<TracePoint> {
        if (blob == null) return emptyList()
        return DataInputStream(InflaterInputStream(ByteArrayInputStream(blob)).buffered()).use { input ->
            val version = input.readByte().toInt()
            if (version !in 1..3) return emptyList()
            List(input.readInt()) {
                TracePoint(
                    meters = input.readFloat(),
                    altitudeM = input.readFloat().takeUnless { it.isNaN() },
                    whPerKm = input.readFloat(),
                    speedKmh = input.readFloat(),
                    lat = input.readInt() / 1e7,
                    lon = input.readInt() / 1e7,
                    regenWh = if (version < 2) null else input.readFloat().takeUnless { it.isNaN() },
                    watts = if (version < 3) null else input.readFloat().takeUnless { it.isNaN() },
                    seconds = if (version < 3) null else input.readFloat().takeUnless { it.isNaN() },
                )
            }
        }
    }

    private class Database(context: Context, name: String) : SQLiteOpenHelper(context, name, null, 4) {
        override fun onCreate(db: SQLiteDatabase) = db.execSQL(
            "CREATE TABLE rides (start_ms INTEGER PRIMARY KEY, end_ms INTEGER NOT NULL, people INTEGER NOT NULL, " +
                "km REAL NOT NULL, moving_s INTEGER NOT NULL, wh REAL NOT NULL, ah REAL NOT NULL, wh_per_km REAL, " +
                "climb_m REAL NOT NULL, descent_m REAL NOT NULL, avg_kmh REAL NOT NULL, max_kmh REAL NOT NULL, " +
                "start_percent REAL, end_percent REAL, trace BLOB, regen_wh REAL, max_w REAL, max_regen_w REAL, " +
                "start_v REAL, start_cell_v REAL, end_v REAL, end_cell_v REAL)"
        )

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion < 2) db.execSQL("ALTER TABLE rides ADD COLUMN regen_wh REAL")
            if (oldVersion < 3) for (c in listOf("max_w", "max_regen_w")) db.execSQL("ALTER TABLE rides ADD COLUMN $c REAL")
            if (oldVersion < 4) for (c in listOf("start_v", "start_cell_v", "end_v", "end_cell_v")) db.execSQL("ALTER TABLE rides ADD COLUMN $c REAL")
        }
    }

    private companion object {
        const val TAG = "SzScooterStore"
        val SUMMARY = arrayOf(
            "start_ms", "end_ms", "people", "km", "moving_s", "wh", "ah", "wh_per_km",
            "climb_m", "descent_m", "avg_kmh", "max_kmh", "start_percent", "end_percent", "regen_wh", "max_w", "max_regen_w",
            "start_v", "start_cell_v", "end_v", "end_cell_v",
        )
    }
}
