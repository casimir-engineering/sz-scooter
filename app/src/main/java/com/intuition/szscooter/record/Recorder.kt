package com.intuition.szscooter.record

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener2
import android.hardware.SensorManager
import android.location.GnssStatus
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import com.intuition.szscooter.Clock
import com.intuition.szscooter.LiveState
import com.intuition.szscooter.core.BmsSample
import com.intuition.szscooter.core.record.BlockPacker
import com.intuition.szscooter.core.record.Csv
import com.intuition.szscooter.core.record.PasswordMask
import com.intuition.szscooter.core.record.RowBlock
import com.intuition.szscooter.core.record.SampleBlock
import com.intuition.szscooter.core.record.Stream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/**
 * Writes one part of a ride's full recording. Called on the main thread; sensors, packing and the disk have a thread of
 * their own. What was gathered goes to the disk every ten seconds, so that is the most that can be lost.
 */
internal class Recorder(
    private val context: Context,
    private val recordings: Recordings,
    val rideMs: Long,
    /** On the main thread, once, when the file is closed: after [stop], or by itself when the phone has no room left. */
    private val onClosed: (Recorder) -> Unit,
) {
    val startMs = Clock.now()

    /** What is on the disk so far. */
    @Volatile var bytes = 0L
        private set

    /** Set when the ride is thrown away while the file is still being closed. */
    @Volatile var discard = false

    private val main = context.mainExecutor
    private val sensors = context.getSystemService(SensorManager::class.java)
    private val locations = context.getSystemService(LocationManager::class.java)
    private val thread = HandlerThread("recorder").apply { start() }
    private val worker = Handler(thread.looper)
    private val waiting = AtomicInteger()

    // From here on, touched by the worker only.
    private var offsetNs = Clock.now() * 1_000_000 - SystemClock.elapsedRealtimeNanos()
    private lateinit var file: FileOutputStream
    private val packer = BlockPacker()
    private val rows = Stream.entries.associateWith { RowBlock(it) }
    private val inputs = ArrayList<Input>()
    private val csv = Csv()
    private val sentMask = PasswordMask()
    private val receivedMask = PasswordMask()
    private var satellitesUsed: Int? = null
    private var satellitesSeen: Int? = null
    private var signal: Float? = null
    private var stopAtNs = Long.MAX_VALUE
    private var flushesDue = 0
    private var stopping = false
    private var closed = false
    private val dropped = AtomicInteger()

    init {
        worker.post(::open)
    }

    // ---------- What the rest of the app hands over ----------

    /** Keeps the main thread free, and memory bounded should the disk stand still. */
    private fun later(work: () -> Unit) {
        if (waiting.incrementAndGet() > MAX_WAITING) {
            waiting.decrementAndGet()
            dropped.incrementAndGet()
            return
        }
        val taken = worker.post {
            waiting.decrementAndGet()
            if (!closed) work()
        }
        if (!taken) waiting.decrementAndGet()
    }

    fun location(l: Location) = later {
        csv.add(l.latitude, 7).add(l.longitude, 7)
            .add(l.accuracy.takeIf { l.hasAccuracy() }, 2)
            .add(l.speed.takeIf { l.hasSpeed() }, 3)
            .add(l.speedAccuracyMetersPerSecond.takeIf { l.hasSpeedAccuracy() }, 3)
            .add(l.bearing.takeIf { l.hasBearing() }, 2)
            .add(l.bearingAccuracyDegrees.takeIf { l.hasBearingAccuracy() }, 2)
            .add(l.altitude.takeIf { l.hasAltitude() }, 2)
            .add(l.verticalAccuracyMeters.takeIf { l.hasVerticalAccuracy() }, 2)
        val sea = Build.VERSION.SDK_INT >= 34 && l.hasMslAltitude()
        if (Build.VERSION.SDK_INT >= 34 && sea) {
            csv.add(l.mslAltitudeMeters, 2).add(l.mslAltitudeAccuracyMeters.takeIf { l.hasMslAltitudeAccuracy() }, 2)
        } else {
            csv.add(null as String?).add(null as String?)
        }
        csv.add(satellitesUsed).add(satellitesSeen).add(signal, 1).add(l.time)
        row(Stream.GPS, l.elapsedRealtimeNanos, GPS_COLUMNS)
    }

    fun battery(s: BmsSample) {
        val at = SystemClock.elapsedRealtimeNanos()
        later {
            csv.add(s.packV, 3).add(s.currentA, 2).add(s.bmsPercent).add(s.bmsFullAh, 3).add(s.bmsRemainingAh, 3)
                .add(s.bmsTotalAh, 3).add(s.charging).add(s.dischargeAllowed).add(s.chargeAllowed)
                .add(s.problem?.name?.lowercase()).add(s.mosTemperatureC, 1)
            s.temperaturesC.forEach { csv.add(it, 1) }
            s.cellsV.forEach { csv.add(it, 4) }
            row(Stream.BATTERY, at, batteryColumns(s.temperaturesC.size, s.cellsV.size))
        }
    }

    fun message(sent: Boolean, bytes: ByteArray) {
        val at = SystemClock.elapsedRealtimeNanos()
        later {
            val shown = (if (sent) sentMask else receivedMask).hide(bytes)
            csv.add(if (sent) "sent" else "received").add(hex(shown))
            row(Stream.MESSAGES, at, "time_ms,direction,hex")
        }
    }

    fun note(text: String) {
        val at = SystemClock.elapsedRealtimeNanos()
        later { write(text, at) }
    }

    /** What the screens show, once a second. */
    fun shown(live: LiveState) {
        val at = SystemClock.elapsedRealtimeNanos()
        later {
            val e = live.engine
            csv.add(e.speedKmh, 2).add(e.altitudeM, 2).add(e.battery?.percent, 2).add(e.battery?.percentError, 2)
                .add(e.range?.km, 2).add(e.range?.lowKm, 2).add(e.range?.highKm, 2)
                .add(e.battery?.capacityAh, 3).add(e.battery?.capacityErrorAh, 3).add(e.battery?.energyLeftWh, 1)
                .add(e.powerW, 1).add(e.whPerKmNow, 2).add(e.ride?.whPerKm, 2).add(e.people)
                .add(e.ride?.km, 3).add(e.ride?.wh, 2).add(e.ride?.climbM, 1)
                .add(live.link.name.lowercase()).add(live.gps.name.lowercase())
            row(Stream.SHOWN, at, SHOWN_COLUMNS)
        }
    }

    /** Any thread but the worker's: everything gathered so far is on the disk when this returns, or two seconds on. */
    fun flushNow() {
        val done = java.util.concurrent.CountDownLatch(1)
        if (worker.post { if (!closed) flush(); done.countDown() }) done.await(2, TimeUnit.SECONDS)
    }

    fun stop() {
        worker.post(::beginStop)
    }

    // ---------- On the worker ----------

    private class Input(val sensor: Sensor, val block: SampleBlock) {
        /** Added to the sensor's own times on phones that do not count them from the phone's start. */
        var shiftNs: Long? = null
    }

    private fun open() {
        try {
            val folder = recordings.folder(rideMs)
            folder.mkdirs()
            offsetNs = recordings.clockOffset(rideMs, offsetNs)
            file = FileOutputStream(File(folder, "$startMs${Recordings.PART}"), true)
        } catch (e: IOException) {
            Log.e(TAG, "Could not start recording", e)
            return finish(failed = true)
        }
        write("recording started, ${phone(context)}")
        if (noRoom()) {
            write("the phone has too little free space, recording stopped")
            return finish()
        }
        // Limits on both sides: some phones claim a step far finer than the noise, some a coarser one than they give.
        listen(Sensor.TYPE_ACCELEROMETER, Stream.ACCELEROMETER, 3, 10_000, 0.0005..0.01)
        listen(Sensor.TYPE_GYROSCOPE, Stream.GYROSCOPE, 3, 10_000, 0.0001..0.002)
        listen(Sensor.TYPE_MAGNETIC_FIELD, Stream.MAGNETOMETER, 3, 40_000, 0.01..0.2)
        listen(Sensor.TYPE_PRESSURE, Stream.PRESSURE, 1, 100_000, 0.001..0.01)
        listenToSatellites()
        worker.postDelayed(regularFlush, FLUSH_MS)
    }

    private fun listen(type: Int, stream: Stream, channels: Int, periodUs: Int, steps: ClosedFloatingPointRange<Double>) {
        val sensor = sensors.getDefaultSensor(type) ?: return write("no ${stream.name.lowercase()}")
        val scale = sensor.resolution.toDouble().let { if (it.isNaN()) steps.start else it.coerceIn(steps) }
        // Handed over in batches, so that the phone need not wake for each reading.
        if (sensors.registerListener(sensorListener, sensor, periodUs, BATCH_US, worker)) {
            inputs += Input(sensor, SampleBlock(stream, channels, scale))
            write("${stream.name.lowercase()}: ${sensor.name}, ${sensor.vendor}, resolution ${sensor.resolution}, stored in steps of $scale")
        } else {
            write("${stream.name.lowercase()} refused")
        }
    }

    private val sensorListener = object : SensorEventListener2 {
        override fun onSensorChanged(event: SensorEvent) {
            if (closed) return
            val input = inputs.firstOrNull { it.sensor === event.sensor || it.sensor.type == event.sensor.type } ?: return
            val at = event.timestamp + (input.shiftNs ?: shiftFor(event.timestamp).also { input.shiftNs = it })
            if (at > stopAtNs) return
            input.block.add(at + offsetNs, event.values)
            if (input.block.isFull) append(input.block.pack(packer))
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

        override fun onFlushCompleted(sensor: Sensor?) {
            if (stopping && --flushesDue <= 0) finish()
        }
    }

    private fun shiftFor(timestamp: Long): Long {
        val now = SystemClock.elapsedRealtimeNanos()
        val awake = System.nanoTime()
        return when {
            abs(now - timestamp) < 60_000_000_000 -> 0L
            abs(awake - timestamp) < 60_000_000_000 -> now - awake
            else -> now - timestamp
        }
    }

    @SuppressLint("MissingPermission")
    private fun listenToSatellites() {
        try {
            locations.registerGnssStatusCallback({ worker.post(it) }, satellites)
        } catch (e: SecurityException) {
            write("no satellite count: location not allowed")
        }
    }

    private val satellites = object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(status: GnssStatus) {
            var used = 0
            var sum = 0f
            for (i in 0 until status.satelliteCount) if (status.usedInFix(i)) {
                used++
                sum += status.getCn0DbHz(i)
            }
            satellitesUsed = used
            satellitesSeen = status.satelliteCount
            signal = if (used > 0) sum / used else null
        }
    }

    private fun write(text: String, at: Long = SystemClock.elapsedRealtimeNanos()) {
        csv.add(text)
        row(Stream.NOTES, at, "time_ms,note")
    }

    private fun row(stream: Stream, elapsedNs: Long, columns: String) {
        val timeNs = elapsedNs + offsetNs
        val line = "${Math.floorDiv(timeNs, 1_000_000L)},${csv.take()}"
        val block = rows.getValue(stream)
        if (!block.takes(columns) || block.isFull) append(block.pack(packer))
        block.add(timeNs, columns, line)
    }

    private val regularFlush = object : Runnable {
        override fun run() {
            if (closed || stopping) return
            val lost = dropped.getAndSet(0)
            if (lost > 0) write("$lost readings left out, the phone's storage was too slow")
            if (noRoom()) {
                write("the phone has too little free space, recording stopped")
                return finish()
            }
            flush()
            if (!closed) worker.postDelayed(this, FLUSH_MS)
        }
    }

    private fun flush() {
        for (input in inputs) append(input.block.pack(packer))
        for (block in rows.values) append(block.pack(packer))
        if (closed) return
        try {
            file.fd.sync()
        } catch (e: IOException) {
            Log.w(TAG, "The disk did not confirm", e)
        }
    }

    private fun append(block: ByteBuffer?) {
        if (block == null || closed) return
        try {
            file.write(block.array(), 0, block.limit())
            bytes += block.limit()
        } catch (e: IOException) {
            Log.e(TAG, "Could not go on recording", e)
            finish(failed = true)
        }
    }

    private fun noRoom() = context.filesDir.usableSpace < MIN_FREE

    /** The sensors still hold up to two seconds; these are fetched before the end. */
    private fun beginStop() {
        if (closed || stopping) return
        stopping = true
        stopAtNs = SystemClock.elapsedRealtimeNanos()
        flushesDue = inputs.size
        if (inputs.isEmpty() || !sensors.flush(sensorListener)) return finish()
        worker.postDelayed({ finish() }, STOP_WAIT_MS)
    }

    private fun finish(failed: Boolean = false) {
        if (closed) return
        sensors.unregisterListener(sensorListener)
        locations.unregisterGnssStatusCallback(satellites)
        if (!failed) {
            write("recording ended")
            flush()
            // The last write may have failed and ended everything by itself.
            if (closed) return
        }
        closed = true
        packer.close()
        if (::file.isInitialized) try { file.close() } catch (_: IOException) {}
        if (discard) Recordings.remove(recordings.folder(rideMs))
        main.execute { onClosed(this) }
        thread.quitSafely()
    }

    companion object {
        private const val TAG = "SzScooterRecorder"
        private const val FLUSH_MS = 10_000L
        private const val BATCH_US = 2_000_000
        private const val STOP_WAIT_MS = 1_500L
        private const val MAX_WAITING = 5_000
        private const val MIN_FREE = 200L shl 20

        private const val GPS_COLUMNS = "time_ms,latitude_deg,longitude_deg,accuracy_m,speed_m_s,speed_accuracy_m_s," +
            "bearing_deg,bearing_accuracy_deg,altitude_ellipsoid_m,altitude_ellipsoid_accuracy_m,altitude_sea_level_m," +
            "altitude_sea_level_accuracy_m,satellites_used,satellites_seen,signal_db_hz,gps_time_ms"

        private const val SHOWN_COLUMNS = "time_ms,speed_km_h,altitude_m,percent,percent_error,range_km,range_low_km," +
            "range_high_km,capacity_ah,capacity_error_ah,energy_left_wh,power_w,wh_per_km_now,wh_per_km_ride,people," +
            "ride_km,ride_wh,ride_climb_m,battery_link,gps"

        private fun batteryColumns(temperatures: Int, cells: Int) = buildString {
            append("time_ms,pack_v,current_a,board_percent,board_full_ah,board_remaining_ah,board_total_ah,charging,")
            append("discharge_allowed,charge_allowed,problem,mos_temperature_c")
            for (i in 1..temperatures) append(",temperature_").append(i).append("_c")
            for (i in 1..cells) append(",cell_").append(i).append("_v")
        }

        private const val HEX = "0123456789abcdef"

        private fun hex(bytes: ByteArray) = buildString(bytes.size * 2) {
            for (b in bytes) append(HEX[b.toInt() shr 4 and 15]).append(HEX[b.toInt() and 15])
        }

        fun phone(context: Context): String {
            val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName
            return "app $version, ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}"
        }
    }
}
