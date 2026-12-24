package com.intuition.szscooter.record

import android.content.Context
import android.provider.Settings
import android.util.Log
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
internal class Recordings(private val context: Context) {
    private val root = File(context.filesDir, "recordings")
    private val trackTimes = File(context.filesDir, "track-times")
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

        fun remove(folder: File) {
            folder.listFiles().orEmpty().forEach { it.delete() }
            folder.delete()
        }
    }
}
