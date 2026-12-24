package com.intuition.szscooter.ride

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.location.altitude.AltitudeConverter
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.intuition.szscooter.Clock
import com.intuition.szscooter.GpsState
import com.intuition.szscooter.core.GpsFix
import java.util.concurrent.Executors

/** Speed, place and altitude from the phone itself: GPS once a second, and the barometer when there is one. */
internal class PositionSource(
    private val context: Context,
    private val onFix: (GpsFix) -> Unit,
    private val onPressure: (Long, Float) -> Unit,
    /** The same fix as the phone gave it, just before [onFix]. */
    private val onLocation: (Location) -> Unit,
    private val onStateChanged: () -> Unit,
) {
    private val locations = context.getSystemService(LocationManager::class.java)
    private val sensors = context.getSystemService(SensorManager::class.java)
    private val barometer = sensors.getDefaultSensor(Sensor.TYPE_PRESSURE)
    private val main = context.mainExecutor
    private val altitudeWorker = Executors.newSingleThreadExecutor { Thread(it, "altitude") }
    private val converter = if (Build.VERSION.SDK_INT >= 34) AltitudeConverter() else null

    private var gpsRunning = false
    private var sensorRunning = false
    /** Grows at each start and stop, so a fix still being worked on after a stop is dropped. */
    private var session = 0
    private var lastGoodFix = 0L

    /** true = above sea level, false = the receiver's plain altitude, null = not decided yet. */
    var seaLevel: Boolean? = null
    /** While set, [seaLevel] stays what it is once decided. */
    var keepReference = false

    val state: GpsState
        get() = when {
            !allowed() -> GpsState.NO_PERMISSION
            !enabled() -> GpsState.OFF
            lastGoodFix != 0L && SystemClock.elapsedRealtime() - lastGoodFix <= FRESH_MS -> GpsState.OK
            else -> GpsState.SEARCHING
        }

    /** Safe to call again, for example after the permission was granted. */
    fun start() {
        if (!sensorRunning && barometer != null) {
            sensorRunning = sensors.registerListener(pressureListener, barometer, 1_000_000)
        }
        if (gpsRunning || !allowed()) return
        val request = LocationRequest.Builder(1000L)
            .setMinUpdateIntervalMillis(500L)
            .setQuality(LocationRequest.QUALITY_HIGH_ACCURACY)
            .build()
        try {
            locations.requestLocationUpdates(LocationManager.GPS_PROVIDER, request, main, locationListener)
            gpsRunning = true
            session++
        } catch (e: SecurityException) {
            Log.w(TAG, "GPS refused", e)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "This phone has no GPS", e)
        }
    }

    fun stop() {
        if (sensorRunning) sensors.unregisterListener(pressureListener)
        sensorRunning = false
        if (gpsRunning) locations.removeUpdates(locationListener)
        gpsRunning = false
        session++
        lastGoodFix = 0L
    }

    private fun allowed() =
        context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun enabled() = try {
        locations.isProviderEnabled(LocationManager.GPS_PROVIDER)
    } catch (e: IllegalArgumentException) {
        false
    }

    private val pressureListener = object : SensorEventListener {
        private var lastNs = 0L
        override fun onSensorChanged(event: SensorEvent) {
            // Comes faster than asked for while a recording reads the same sensor at full speed.
            if (event.timestamp - lastNs in 0 until 800_000_000L) return
            lastNs = event.timestamp
            onPressure(Clock.now(), event.values[0])
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    private val locationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) = received(location)
        override fun onProviderEnabled(provider: String) = onStateChanged()
        override fun onProviderDisabled(provider: String) {
            lastGoodFix = 0L
            onStateChanged()
        }
    }

    private fun received(location: Location) {
        val converter = converter
        if (Build.VERSION.SDK_INT < 34 || converter == null || !location.hasAltitude() || location.hasMslAltitude()) {
            deliver(location)
            return
        }
        // The first conversion at a place reads the disk, so it is done elsewhere; one worker keeps the order.
        val from = session
        altitudeWorker.execute {
            try {
                converter.addMslAltitudeToLocation(context, location)
            } catch (e: Exception) {
                Log.w(TAG, "No sea level altitude here: $e")
            }
            main.execute { if (from == session) deliver(location) }
        }
    }

    private fun deliver(location: Location) {
        onLocation(location)
        val hasSeaLevel = Build.VERSION.SDK_INT >= 34 && location.hasMslAltitude()
        if (location.hasAltitude() && (seaLevel == null || !keepReference)) seaLevel = hasSeaLevel

        var altitude: Double? = null
        var altitudeAccuracy: Float? = null
        if (seaLevel == true) {
            if (Build.VERSION.SDK_INT >= 34 && hasSeaLevel) {
                altitude = location.mslAltitudeMeters
                if (location.hasMslAltitudeAccuracy()) altitudeAccuracy = location.mslAltitudeAccuracyMeters
            }
        } else if (location.hasAltitude()) {
            altitude = location.altitude
            if (location.hasVerticalAccuracy()) altitudeAccuracy = location.verticalAccuracyMeters
        }

        val fixElapsed = location.elapsedRealtimeNanos / 1_000_000
        val age = (SystemClock.elapsedRealtime() - fixElapsed).coerceAtLeast(0)
        val accuracy = if (location.hasAccuracy()) location.accuracy else 100f
        if (accuracy <= GOOD_ACCURACY_M) lastGoodFix = fixElapsed
        onFix(
            GpsFix(
                // The phone's clock, not the satellites', so that it lines up with the battery's readings.
                timeMs = Clock.now() - age,
                lat = location.latitude,
                lon = location.longitude,
                accuracyM = accuracy,
                speedMps = if (location.hasSpeed()) location.speed else null,
                altitudeM = altitude,
                altitudeAccuracyM = altitudeAccuracy,
            )
        )
    }

    private companion object {
        const val TAG = "SzScooterGps"
        const val FRESH_MS = 5_000L
        const val GOOD_ACCURACY_M = 40f
    }
}
