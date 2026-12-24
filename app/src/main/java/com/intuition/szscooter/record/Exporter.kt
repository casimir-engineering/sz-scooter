package com.intuition.szscooter.record

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract
import android.util.Log
import com.intuition.szscooter.core.RideSummary
import com.intuition.szscooter.core.record.BlockFile
import com.intuition.szscooter.core.record.BlockInfo
import com.intuition.szscooter.core.record.Csv
import com.intuition.szscooter.core.record.Stream
import com.intuition.szscooter.core.ride.Slope
import java.io.FileNotFoundException
import java.io.IOException
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.abs

/** A ride to export. [summary] is null for a recording whose ride is not known any more. */
internal class ExportRide(val startMs: Long, val finished: Boolean, val summary: () -> RideSummary?)

/** Writes the zip straight to where the owner wants it. Everything here runs on the export's own thread. */
internal class Exporter(
    private val context: Context,
    private val recordings: Recordings,
    private val log: ConnectionLog,
    /** Without a battery there is nothing to say about one. */
    private val electric: Boolean,
    private val onProgress: (Float) -> Unit,
) {
    private var total = 1L
    private var done = 0L
    private var toldAt = 0L

    /** Throws when the file could not be written whole. */
    fun write(to: Uri, rides: List<ExportRide>, learned: String, report: Boolean) {
        total = rides.sumOf { RIDE_COST + recordings.parts(it.startMs).sumOf { part -> part.length() } }.coerceAtLeast(1)
        val stream = try {
            context.contentResolver.openOutputStream(to, "wt")
        } catch (e: FileNotFoundException) {
            throw e
        } catch (_: Exception) {
            // Not every place that keeps files knows how to start one over.
            context.contentResolver.openOutputStream(to, "w")
        } ?: throw IOException("No file to write to")
        stream.use { raw ->
            val zip = ZipOutputStream(raw.buffered(1 shl 16))
            if (electric) {
                zip.file("connection_log.txt") { log.copy(it) }
                zip.file("learned.json") { it.write(learned.encodeToByteArray()) }
            }
            if (report) {
                zip.finish()
                zip.flush()
                onProgress(1f)
                return
            }
            zip.file("README.txt") { asset("README.txt", it) }
            zip.file("read_motion.py") { asset("read_motion.py", it) }
            val table = StringBuilder(if (electric) RIDES_COLUMNS else BICYCLE_COLUMNS).append('\n')
            val taken = HashSet<String>()
            for (ride in rides) {
                val name = folderName(ride.startMs).let { n ->
                    generateSequence(1) { it + 1 }.map { if (it == 1) n else "${n}_$it" }.first(taken::add)
                }
                ride(zip, ride, name, table)
            }
            zip.file("rides.csv") { it.write(table.toString().encodeToByteArray()) }
            zip.finish()
            zip.flush()
        }
        onProgress(1f)
    }

    /** A file that was only half written is worse than none. */
    fun giveUp(to: Uri) {
        try {
            if (DocumentsContract.isDocumentUri(context, to) && DocumentsContract.deleteDocument(context.contentResolver, to)) return
        } catch (e: Exception) {
            Log.w(TAG, "Could not delete the unfinished file: $e")
        }
        try {
            if (to.scheme == "file") java.io.File(to.path!!).delete()
            else context.contentResolver.openOutputStream(to, "wt")?.close()
        } catch (e: Exception) {
            Log.w(TAG, "Could not empty the unfinished file: $e")
        }
    }

    private fun ride(zip: ZipOutputStream, ride: ExportRide, name: String, table: StringBuilder) {
        val before = done
        val files = recordings.parts(ride.startMs)
        val cost = RIDE_COST + files.sumOf { it.length() }
        val summary = ride.summary()
        // Opened all at once: should the ride be deleted meanwhile, they can still be read to the end.
        val parts = ArrayList<BlockFile>()
        var damaged = 0
        try {
            files.mapTo(parts) { BlockFile(it) }
            if (summary != null) zip.file("$name/track.csv") { track(summary, it) }
            if (parts.isNotEmpty()) {
                for ((stream, file) in TABLES) damaged += rows(zip, "$name/$file", parts, stream)
                damaged += pressure(zip, "$name/pressure.csv", parts)
                damaged += motion(zip, "$name/motion.bin", parts)
            }
        } finally {
            parts.forEach { it.close() }
        }
        table.append(line(ride, summary, name, parts.isNotEmpty(), damaged)).append('\n')
        done = before + cost
        tell()
    }

    private fun line(ride: ExportRide, s: RideSummary?, name: String, recorded: Boolean, damaged: Int): String = if (!electric) Csv()
        .add(name).add(ride.startMs).add(s?.endMs.takeIf { ride.finished }).add(ride.finished).add(s?.km, 3).add(s?.movingSeconds)
        .add(s?.climbM, 1).add(s?.descentM, 1).add(s?.avgKmh, 2).add(s?.maxKmh, 2).add(recorded).add(damaged).take()
        else Csv()
        .add(name).add(ride.startMs).add(s?.endMs.takeIf { ride.finished }).add(ride.finished).add(s?.people).add(s?.km, 3)
        .add(s?.movingSeconds).add(s?.wh, 2).add(s?.ah, 3).add(s?.whPerKm, 2).add(s?.climbM, 1).add(s?.descentM, 1)
        .add(s?.avgKmh, 2).add(s?.maxKmh, 2).add(s?.startPercent, 2).add(s?.endPercent, 2).add(recorded).add(damaged).add(s?.regenWh, 2)
        .add(s?.maxWatts, 0).add(s?.maxRegenWatts, 0)
        .add(s?.startVolts?.pack, 2).add(s?.startVolts?.cell, 3).add(s?.endVolts?.pack, 2).add(s?.endVolts?.cell, 3).take()

    private fun track(ride: RideSummary, out: OutputStream) {
        val times = recordings.trackTimes(ride.startMs)
        val csv = Csv()
        out.line("time_ms,distance_m,latitude_deg,longitude_deg,altitude_m,speed_km_h," + if (electric) "wh_per_km,regen_wh,power_w,moving_s" else "slope_percent")
        val slopes = if (electric) null else Slope.along(ride.trace)
        var at = 0
        for ((i, p) in ride.trace.withIndex()) {
            while (at + 1 < times.size && times[at + 1].first <= p.meters) at++
            val a = times.getOrNull(at); val b = times.getOrNull(at + 1)
            val time = when {
                a == null -> null
                abs(a.first - p.meters) <= 1f -> a.second
                b != null && p.meters in a.first..b.first && b.first - a.first < 200 ->
                    a.second + ((b.second - a.second) * ((p.meters - a.first) / (b.first - a.first))).toLong()
                else -> null
            }
            csv.add(time).add(p.meters, 0).add(p.lat, 6).add(p.lon, 6).add(p.altitudeM, 1).add(p.speedKmh, 1)
            if (slopes != null) csv.add(slopes[i], 1) else csv.add(p.whPerKm, 1).add(p.regenWh, 3).add(p.watts, 0).add(p.seconds, 1)
            out.line(csv.take())
        }
    }

    private inline fun each(parts: List<BlockFile>, wanted: (BlockInfo) -> Boolean, work: (BlockFile, BlockFile.Place) -> Boolean): Int {
        var damaged = 0
        for (part in parts) for (place in part.places) {
            if (!wanted(place.info)) continue
            if (!work(part, place)) damaged++
            done += place.info.packedLength
            tell()
        }
        return damaged
    }

    private fun rows(zip: ZipOutputStream, name: String, parts: List<BlockFile>, stream: Stream): Int {
        fun wanted(info: BlockInfo) = info.stream == stream && info.kind == BlockInfo.ROWS
        // The columns may change on the way, as when another battery with more cells is connected.
        val columns = LinkedHashSet<String>()
        for (part in parts) for (place in part.places) if (wanted(place.info)) {
            val content = part.content(place) ?: continue
            columns += Csv.split(content.decodeToString(0, firstLine(content)))
        }
        if (columns.isEmpty()) return 0
        val all = columns.toList()
        var damaged = 0
        zip.file(name) { out ->
            out.line(all.joinToString(","))
            damaged = each(parts, ::wanted) { part, place ->
                val content = part.content(place) ?: return@each false
                val end = firstLine(content)
                val own = Csv.split(content.decodeToString(0, end))
                if (own == all) {
                    out.write(content, end + 1, content.size - end - 1)
                } else {
                    val from = all.map(own::indexOf)
                    content.decodeToString(end + 1).lineSequence().filter { it.isNotEmpty() }.forEach { row ->
                        val fields = Csv.split(row)
                        out.line(from.joinToString(",") { fields.getOrNull(it).orEmpty() })
                    }
                }
                true
            }
        }
        return damaged
    }

    private fun firstLine(content: ByteArray) = content.indexOf('\n'.code.toByte()).coerceAtLeast(0)

    private fun pressure(zip: ZipOutputStream, name: String, parts: List<BlockFile>): Int {
        fun wanted(info: BlockInfo) = info.stream == Stream.PRESSURE && info.kind == BlockInfo.SAMPLES
        if (parts.none { part -> part.places.any { wanted(it.info) } }) return 0
        var damaged = 0
        zip.file(name) { out ->
            out.line("time_ms,pressure_hpa")
            val csv = Csv()
            damaged = each(parts, ::wanted) { part, place ->
                val content = part.content(place) ?: return@each false
                BlockFile.samples(place.info, content) { timeNs, values ->
                    out.line(csv.add(Math.floorDiv(timeNs, 1_000_000L)).add(values[0], 3).take())
                }
                true
            }
        }
        return damaged
    }

    private fun motion(zip: ZipOutputStream, name: String, parts: List<BlockFile>): Int {
        fun wanted(info: BlockInfo) = info.stream in MOTION
        if (parts.none { part -> part.places.any { wanted(it.info) } }) return 0
        var damaged = 0
        // Packed already.
        zip.setLevel(Deflater.NO_COMPRESSION)
        zip.file(name) { out -> damaged = each(parts, ::wanted) { part, place -> part.copy(place, out) } }
        zip.setLevel(Deflater.DEFAULT_COMPRESSION)
        return damaged
    }

    private fun asset(name: String, to: OutputStream) = context.assets.open("export/$name").use { it.copyTo(to) }

    private inline fun ZipOutputStream.file(name: String, write: (OutputStream) -> Unit) {
        putNextEntry(ZipEntry(name))
        write(this)
        closeEntry()
    }

    private fun OutputStream.line(text: String) = write((text + "\n").encodeToByteArray())

    private fun tell() {
        val now = SystemClock.uptimeMillis()
        if (now - toldAt < 100) return
        toldAt = now
        onProgress((done.toFloat() / total).coerceIn(0f, 1f))
    }

    companion object {
        private const val TAG = "SzScooterExport"
        private const val RIDE_COST = 20_000L
        private val MOTION = setOf(Stream.ACCELEROMETER, Stream.GYROSCOPE, Stream.MAGNETOMETER)
        private val TABLES = listOf(
            Stream.GPS to "gps.csv", Stream.BATTERY to "battery.csv", Stream.SHOWN to "shown.csv",
            Stream.MESSAGES to "battery_messages.csv", Stream.NOTES to "notes.csv",
        )
        private const val RIDES_COLUMNS = "folder,time_ms,end_time_ms,finished,people,distance_km,moving_s,energy_wh," +
            "charge_ah,wh_per_km,climb_m,descent_m,average_km_h,top_km_h,start_percent,end_percent,full_recording,damaged_blocks,regen_wh,max_power_w,max_regen_w," +
            "start_v,start_cell_v,end_v,end_cell_v"
        private const val BICYCLE_COLUMNS = "folder,time_ms,end_time_ms,finished,distance_km,moving_s,climb_m,descent_m," +
            "average_km_h,top_km_h,full_recording,damaged_blocks"
        private val FOLDER = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm", Locale.ROOT)

        fun folderName(startMs: Long): String = FOLDER.format(Instant.ofEpochMilli(startMs).atZone(ZoneId.systemDefault()))
    }
}
