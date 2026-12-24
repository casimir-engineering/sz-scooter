package com.intuition.szscooter

import com.intuition.szscooter.core.BmsSample
import com.intuition.szscooter.core.BmsSettings
import com.intuition.szscooter.core.EngineState
import com.intuition.szscooter.core.RideSummary

// The contract between the Android parts: bms (link), ride (service, GPS, storage) and ui.
// Everything here is called and answered on the main thread.

enum class LinkState {
    /** No battery chosen yet. */
    NONE_CHOSEN,
    BLUETOOTH_OFF,
    NO_PERMISSION,
    /** Looking for the chosen battery. */
    SEARCHING,
    CONNECTING,
    CONNECTED,
    /** Connected but the battery does not answer until its password is given. */
    NEEDS_PASSWORD,
}

data class FoundBattery(val address: String, val name: String, val rssi: Int, val looksLikeAnt: Boolean)

/** Keeps the connection to one battery alive, reconnecting by itself for as long as it is started. */
interface BmsLink {
    interface Listener {
        fun onState(state: LinkState)
        fun onSample(sample: BmsSample)
        fun onSettings(settings: BmsSettings)
        /** Every piece that went out to or came in from the battery, exactly as it was. */
        fun onRaw(sent: Boolean, bytes: ByteArray) {}
        /** What the connection is doing, in short technical English, for the log that goes with an export. */
        fun onNote(note: String) {}
    }
    var listener: Listener?
    val state: LinkState
    fun start(address: String, password: String?)
    fun stop()
}

interface BmsScanner {
    /** [onFound] is called with the whole list, best candidates first, each time it changes. */
    fun start(onFound: (List<FoundBattery>) -> Unit)
    fun stop()
}

/** What is being ridden. Each has rides, a parking spot and recordings of its own; only the scooter has a battery. */
enum class Vehicle { SCOOTER, BICYCLE }

/** The battery's voltages at its last reading: the whole pack, the average of its cells, and its lowest cell. */
data class LastVolts(val timeMs: Long, val pack: Float, val cell: Float?, val lowest: Float?)

enum class GpsState { NO_PERMISSION, OFF, SEARCHING, OK }

/** Everything the screens show. */
data class LiveState(
    val link: LinkState,
    val gps: GpsState,
    val engine: EngineState,
    val batteryName: String?,
    /** Set while everything is being written down. */
    val recording: Recording? = null,
    val vehicle: Vehicle = Vehicle.SCOOTER,
    /** Also known while the battery is out of reach. */
    val volts: LastVolts? = null,
)

/** Somewhere on the map (WGS 84, as the satellites give it), and when. */
data class Place(val lat: Double, val lon: Double, val timeMs: Long)

data class Recording(val startMs: Long, val bytes: Long)

/** The screens talk to the app only through this. Single instance: App.controller. */
interface Controller {
    val live: LiveState
    fun observe(observer: (LiveState) -> Unit)
    fun unobserve(observer: (LiveState) -> Unit)

    /** Rides, parking and exports are from then on those of this vehicle. Does nothing during a ride. */
    fun choose(vehicle: Vehicle)

    fun startRide(people: Int)
    fun setPeople(people: Int)
    /** null when the ride was too short to keep. */
    fun endRide(): RideSummary?

    /** Newest first, traces left empty. */
    fun rides(): List<RideSummary>
    fun ride(startMs: Long): RideSummary?
    fun deleteRide(startMs: Long)

    /** Where the vehicle was left, as far as the app knows. */
    val parking: Place?
    /** Where the phone is, while that is known. */
    val here: Place?

    fun chooseBattery(battery: FoundBattery)
    fun forgetBattery()
    fun setPassword(password: String)
    var nominalAh: Float?

    /**
     * Recording mode: while on, every ride also keeps the full data (motion sensors, GPS, air pressure, every battery
     * reading and the raw messages). Kept between launches. Switched during a ride, it starts or stops right there.
     */
    var recordEverything: Boolean
    /** Room the full recordings take, all rides together. */
    fun recordingsBytes(): Long
    /** Whether this ride has a full recording. */
    fun hasRecording(startMs: Long): Boolean
    /**
     * Writes a zip to [to]: one ride, everything the app holds when [startMs] is null, or with [REPORT] only what helps
     * to find out why a battery does not connect, without any ride or place. Works in the background and
     * goes on without the screen; both callbacks come on the main thread, [onProgress] with 0..1.
     */
    fun export(vehicle: Vehicle, startMs: Long?, to: android.net.Uri, onProgress: (Float) -> Unit, onDone: (Boolean) -> Unit)
    /** A name to propose for that file, such as "SZ Scooter 2026-12-24.zip". */
    fun exportName(startMs: Long?): String
    /** Call after a permission was granted or the app came to the front. */
    fun refresh()

    companion object {
        const val REPORT = 0L
    }
}
