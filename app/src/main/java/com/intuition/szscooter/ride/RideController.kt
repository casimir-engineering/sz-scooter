package com.intuition.szscooter.ride

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import com.intuition.szscooter.BmsLink
import com.intuition.szscooter.Controller
import com.intuition.szscooter.FoundBattery
import com.intuition.szscooter.GpsState
import com.intuition.szscooter.LastVolts
import com.intuition.szscooter.LinkState
import com.intuition.szscooter.LiveState
import com.intuition.szscooter.Place
import com.intuition.szscooter.Recording
import com.intuition.szscooter.Vehicle
import com.intuition.szscooter.bms.BmsFactory
import com.intuition.szscooter.core.BmsSample
import com.intuition.szscooter.core.BmsSettings
import com.intuition.szscooter.core.GpsFix
import com.intuition.szscooter.core.Models
import com.intuition.szscooter.core.RideEngine
import com.intuition.szscooter.core.RideSummary
import com.intuition.szscooter.core.ant.CurrentSign
import com.intuition.szscooter.Clock
import com.intuition.szscooter.bms.Bluetooth
import com.intuition.szscooter.record.ConnectionLog
import com.intuition.szscooter.record.ExportRide
import com.intuition.szscooter.record.Exporter
import com.intuition.szscooter.record.LearnedBattery
import com.intuition.szscooter.record.Recorder
import com.intuition.szscooter.record.Recordings
import com.intuition.szscooter.record.learnedJson
import java.io.IOException
import java.lang.ref.WeakReference
import java.util.concurrent.Executors

/**
 * Brings the battery, the phone's position and the models together. Lives as long as the app's process.
 * Bluetooth and GPS run only while a screen is visible or [RideService] is in the foreground.
 */
class RideController(context: Context) : Controller {
    private val context = context.applicationContext ?: context
    private val main = Handler(Looper.getMainLooper())
    private val settings = RideSettings(this.context)

    /** What is kept about one vehicle. Nothing of one ever goes into the other's. */
    private inner class Book(vehicle: Vehicle) {
        val store = RideStore(context, vehicle)
        val recordings = Recordings(context, vehicle)
    }
    private val books = Vehicle.entries.associateWith { Book(it) }
    private var vehicle = settings.vehicle
    private val store get() = books.getValue(vehicle).store
    private val recordings get() = books.getValue(vehicle).recordings
    /** The battery to listen to: a bicycle has none. */
    private val battery get() = settings.address.takeIf { vehicle == Vehicle.SCOOTER }

    private val link: BmsLink = BmsFactory.link(this.context)
    private val position = PositionSource(this.context, ::onFix, ::onPressure, { recorder?.location(it) }, ::changed)
    private val wakeLock = this.context.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "szscooter:ride").apply { setReferenceCounted(false) }

    private val exportLock = this.context.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "szscooter:export").apply { setReferenceCounted(false) }

    private val log = ConnectionLog(this.context)
    /** The recording being written. */
    private var recorder: Recorder? = null
    /** That one, and those still closing their files. */
    private val recorders = mutableListOf<Recorder>()
    /** The ride whose recording gave up by itself. */
    private var noRecordingFor: Long? = null
    /** How far along the ride the time of the last trace point was kept. */
    private var lastTraceM = -1f
    private val exportWorker = Executors.newSingleThreadExecutor { Thread(it, "export") }
    private var exports = 0
    internal val exporting get() = exports > 0

    private var engine: RideEngine = loadEngine(battery)
    private var connected = false

    private var visible = false
    private var floating = false
    private var activity = WeakReference<Activity>(null)
    private var service: RideService? = null
    private var sourcesOn = false

    internal var riding = false
        private set
    /** Wall clock: when the scooter last moved during this ride. */
    private var fastSinceMs = 0L
    private var lastFixMs = 0L
    private var lastSample: BmsSample? = null
    private var lastVolts = settings.lastVolts
    /** The last place the scooter itself was seen moving in this ride. The phone may go on without it. */
    private var stopping: Place? = null
    private var lastPlace: Place? = null
    /** After a ride is ended by hand, the next one starts by itself only once the scooter has stopped. */
    private var mustStopFirst = false

    private var dirty = false
    private var lastSaved: String? = null
    private var lastSaveAt = 0L
    private var lastNoticeAt = 0L

    // ---------- Screens ----------

    private val observers = mutableListOf<(LiveState) -> Unit>()
    private var lastNotifyAt = 0L
    private var notifyPending = false

    override val live: LiveState
        get() {
            val gps = position.state
            // The engine drops the reading with the battery; the screens keep the last one, dimmed.
            val now = engine.state.let { if (it.sample == null && lastSample != null) it.copy(sample = lastSample) else it }
            return LiveState(
                link = if (battery == null) LinkState.NONE_CHOSEN else link.state,
                gps = gps,
                // The engine has no clock: when fixes stop coming, the last speed must not stay on the screen.
                engine = if (gps == GpsState.OK || now.speedKmh == null) now else now.copy(speedKmh = null),
                batteryName = settings.name.takeIf { battery != null },
                recording = recorder?.let { Recording(it.startMs, it.bytes) },
                vehicle = vehicle,
                volts = lastVolts.takeIf { battery != null },
            )
        }

    override fun observe(observer: (LiveState) -> Unit) {
        if (observer !in observers) observers += observer
        observer(live)
    }

    override fun unobserve(observer: (LiveState) -> Unit) {
        observers -= observer
    }

    /** Tells the screens, at most four times a second. */
    private fun changed() {
        if (notifyPending || observers.isEmpty()) return
        notifyPending = true
        val wait = (lastNotifyAt + NOTIFY_GAP_MS - SystemClock.uptimeMillis()).coerceIn(0, NOTIFY_GAP_MS)
        main.postDelayed(tellObservers, wait)
    }

    private val tellObservers = Runnable {
        notifyPending = false
        lastNotifyAt = SystemClock.uptimeMillis()
        val now = live
        observers.toList().forEach { it(now) }
    }

    /** A screen, or the floating window, is showing (or no longer). */
    fun setVisible(visible: Boolean) {
        if (this.visible == visible) return
        this.visible = visible
        if (visible) endForgottenRide() else save()
        update()
    }

    override fun refresh() {
        if (sourcesOn) {
            position.start()
            if (link.state == LinkState.NO_PERMISSION || link.state == LinkState.BLUETOOTH_OFF) restartLink()
        }
        service?.goForeground()
        update()
        changed()
    }

    private inner class Screens : Application.ActivityLifecycleCallbacks {
        private var started = 0
        override fun onActivityStarted(activity: Activity) {
            started++
            this@RideController.activity = WeakReference(activity)
            setVisible(true)
        }
        override fun onActivityStopped(activity: Activity) {
            started--
            if (started <= 0) setVisible(false)
        }
        override fun onActivityCreated(activity: Activity, state: Bundle?) {}
        override fun onActivityResumed(activity: Activity) {}
        override fun onActivityPaused(activity: Activity) {}
        override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
        override fun onActivityDestroyed(activity: Activity) {}
    }

    // ---------- What runs, and when ----------

    internal val serviceWanted get() = riding || floating || exporting

    internal fun attach(service: RideService) {
        this.service = service
        update()
    }

    internal fun detach(service: RideService) {
        if (this.service === service) this.service = null
        update(mayStart = false)
    }

    /** Puts the service, Bluetooth, GPS and the wake lock in line with what is showing and whether a ride runs. */
    private fun update(mayStart: Boolean = true) {
        floating = visible && activity.get()?.isInPictureInPictureMode == true

        val running = service
        if (serviceWanted) {
            // Only a visible app may bring a service to the foreground.
            if (mayStart && visible && running?.inForeground != true) startService()
        } else {
            running?.finish()
        }

        val needed = visible || ((riding || floating) && service?.inForeground == true)
        main.removeCallbacks(stopSources)
        if (needed) startSources() else if (sourcesOn) main.postDelayed(stopSources, LINGER_MS)

        if (!riding && wakeLock.isHeld) wakeLock.release()
    }

    private fun startService() {
        if (!RideService.canRun(context)) return
        try {
            context.startService(Intent(context, RideService::class.java))
        } catch (e: IllegalStateException) {
            Log.w(TAG, "The ride service may not start now", e)
        }
    }

    private fun startSources() {
        if (sourcesOn) return
        sourcesOn = true
        if (!riding) Clock.follow()
        position.start()
        battery?.let { link.start(it, settings.password) }
        main.post(tick)
        updateRecording()
    }

    private val stopSources = Runnable {
        if (!sourcesOn) return@Runnable
        sourcesOn = false
        updateRecording()
        main.removeCallbacks(tick)
        position.stop()
        link.stop()
        lostBattery()
        save()
        if (wakeLock.isHeld) wakeLock.release()
        changed()
    }

    private fun restartLink() {
        link.stop()
        lostBattery()
        if (sourcesOn) battery?.let { link.start(it, settings.password) }
        changed()
    }

    private val tick: Runnable = object : Runnable {
        private var gpsBefore = position.state
        override fun run() {
            if (!sourcesOn) return
            main.postDelayed(this, 1000)

            val gps = position.state
            if (gps != gpsBefore) {
                gpsBefore = gps
                changed()
            }
            val nowFloating = visible && activity.get()?.isInPictureInPictureMode == true
            if (nowFloating != floating) update()
            if (riding) wakeLock.acquire(WAKE_LOCK_MS)
            endForgottenRide()
            recorder?.shown(live)

            val now = SystemClock.elapsedRealtime()
            if (now - lastSaveAt >= SAVE_EVERY_MS) save()
            if (now - lastNoticeAt >= NOTICE_EVERY_MS) {
                lastNoticeAt = now
                service?.refreshNotice()
            }
        }
    }

    // ---------- What comes in ----------

    private fun onLink(state: LinkState) {
        if (battery == null && state != LinkState.NONE_CHOSEN) return
        note("link: ${state.name.lowercase()}")
        if (state == LinkState.CONNECTED) connected = true else lostBattery()
        changed()
    }

    private fun lostBattery() {
        if (!connected) return
        connected = false
        engine.onBmsLost(Clock.now())
        dirty = true
    }

    private fun onSample(reading: BmsSample) {
        if (battery == null) return
        val sample = reading.copy(timeMs = Clock.now())
        recorder?.battery(sample)
        engine.onBms(sample)
        lastSample = sample
        if (sample.packV > 0) lastVolts = LastVolts(sample.timeMs, sample.packV, sample.cellsV.takeIf { it.isNotEmpty() }?.average()?.toFloat(), sample.cellsV.minOrNull())
        dirty = true
        changed()
    }

    private fun onPressure(timeMs: Long, hPa: Float) {
        engine.onPressure(timeMs, hPa)
        dirty = true
    }

    private fun onFix(fix: GpsFix) {
        engine.onGps(fix)
        dirty = true
        val now = Clock.now()
        val kmh = engine.state.speedKmh ?: 0f
        if (riding) {
            engine.state.ride?.let { ride ->
                val meters = ride.trace.lastOrNull()?.meters ?: return@let
                if (meters > lastTraceM) recordings.passed(ride.startMs, meters, fix.timeMs)
                lastTraceM = maxOf(lastTraceM, meters)
            }
            if (settings.rideSeaLevel == null && position.seaLevel != null) settings.rideSeaLevel = position.seaLevel
        } else {
            startByItself(kmh, now)
        }
        if (fix.accuracyM <= 50) lastPlace = Place(fix.lat, fix.lon, SystemClock.elapsedRealtime())
        if (riding) followScooter(fix, kmh)
        lastFixMs = now
        changed()
    }

    /**
     * With the battery in reach the phone is at the scooter, which moves when it is faster than a walk or its motor
     * pulls. Without it only the engine can tell, and it says so until the phone has gone on alone.
     */
    private fun followScooter(fix: GpsFix, kmh: Float) {
        if (fix.accuracyM > 30) return
        val moving = if (connected) kmh >= SLOW_KMH || (lastSample?.currentA ?: 0f) > PULL_A
                     else fix.timeMs - engine.lastRidingMs < 2_000
        if (moving) stopping = Place(fix.lat, fix.lon, fix.timeMs)
    }

    override val here: Place? get() = lastPlace?.takeIf { position.state == GpsState.OK && SystemClock.elapsedRealtime() - it.timeMs < 60_000 }

    override val parking: Place?
        get() = settings.parking ?: store.rides().firstOrNull()?.let { last ->
            // Rides made before the app kept the place end somewhere too.
            store.ride(last.startMs)?.trace?.lastOrNull()?.let { Place(it.lat, it.lon, last.endMs) }
        }?.also { settings.parking = it }

    private fun startByItself(kmh: Float, now: Long) {
        if (kmh < CREEP_KMH) mustStopFirst = false
        if (kmh <= RIDING_KMH || !connected || !visible || mustStopFirst) {
            fastSinceMs = 0L
            return
        }
        if (fastSinceMs == 0L || now - lastFixMs > 5_000) fastSinceMs = now
        if (now - fastSinceMs >= AUTO_START_MS) startRide(settings.people)
    }

    // ---------- Rides ----------

    override fun choose(vehicle: Vehicle) {
        if (riding || vehicle == this.vehicle) return
        link.stop()
        lostBattery()
        save(force = true)
        this.vehicle = vehicle
        settings.vehicle = vehicle
        stopping = null
        fastSinceMs = 0L
        mustStopFirst = false
        open(battery)
        if (sourcesOn) battery?.let { link.start(it, settings.password) }
        changed()
    }

    /** How many are aboard changes what a scooter takes; on a bicycle it says nothing. */
    private fun aboard(people: Int) = if (vehicle == Vehicle.BICYCLE) 1 else people.also { settings.people = it }

    override fun startRide(people: Int) {
        if (riding) return setPeople(people)
        Clock.follow()
        val now = Clock.now()
        engine.startRide(now, aboard(people))
        riding = true
        lastTraceM = -1f
        stopping = null
        fastSinceMs = 0L
        settings.rideSeaLevel = position.seaLevel
        position.keepReference = true
        save(force = true)
        updateRecording()
        update()
        // Also when the floating window already runs it: a service told of the ride is started again if it is stopped.
        startService()
        service?.refreshNotice()
        changed()
    }

    override fun setPeople(people: Int) {
        engine.setPeople(aboard(people))
        dirty = true
        changed()
    }

    override fun endRide(): RideSummary? {
        if (!riding) return null
        mustStopFirst = true
        return finishRide(Clock.now())
    }

    private fun finishRide(timeMs: Long): RideSummary? {
        val startMs = engine.state.ride?.startMs
        keepParking()
        val ride = engine.endRide(timeMs)
        riding = false
        updateRecording()
        if (ride == null && startMs != null) deleteRecording(startMs)
        position.keepReference = false
        settings.rideSeaLevel = null
        if (ride != null) store.add(ride)
        save(force = true)
        update()
        service?.refreshNotice()
        changed()
        return ride
    }

    private fun keepParking() {
        if (!riding) return
        val ride = engine.state.ride ?: return
        val known = settings.parking?.takeIf { it.timeMs >= ride.startMs }
        val at = stopping ?: known ?: ride.trace.lastOrNull()?.let { Place(it.lat, it.lon, engine.lastRidingMs) } ?: return
        if (at != known) settings.parking = at
        stopping = null
    }

    /** A ride nobody ended is over when the scooter last moved. */
    private fun endForgottenRide() {
        if (riding && Clock.now() - engine.lastRidingMs >= if (vehicle == Vehicle.BICYCLE) FORGOTTEN_BICYCLE_MS else FORGOTTEN_MS) finishRide(engine.lastRidingMs)
    }

    private fun resumeUnfinishedRide() {
        val ride = engine.state.ride ?: return
        riding = true
        position.seaLevel = settings.rideSeaLevel
        position.keepReference = true
        lastTraceM = ride.trace.lastOrNull()?.meters ?: -1f
        endForgottenRide()
        updateRecording()
    }

    /** Rides from before power and voltages were kept get theirs from their full recording, once. */
    private fun redrawOldRides() {
        if (settings.voltsKept) return
        val (store, recordings) = books.getValue(Vehicle.SCOOTER).run { store to recordings }
        val old = store.rides().filter { recordings.has(it.startMs) }.map { it.startMs }
        exportWorker.execute {
            for (startMs in old) {
                val ride = try { store.ride(startMs)?.let { r -> recordings.redrawn(r).takeIf { it != r } } } catch (e: Exception) { Log.w(TAG, "Could not draw an old ride again", e); null }
                // Deleted meanwhile, it must not come back.
                if (ride != null) main.post { if (store.rides().any { it.startMs == startMs }) { store.add(ride); changed() } }
            }
            main.post { settings.voltsKept = true }
        }
    }

    /** In rides from before the start's altitude was worked out backwards, that is done from their full recording, once. */
    private fun levelOldRides() {
        if (settings.startsLevelled) return
        for (book in books.values) {
            val store = book.store
            val all = store.rides().map { it.startMs }.sorted()
            for ((i, startMs) in all.withIndex()) if (book.recordings.has(startMs)) exportWorker.execute {
                val ride = try { store.ride(startMs)?.let { r -> book.recordings.levelled(r, all.getOrNull(i - 1)?.let(store::ride)?.trace?.lastOrNull()).takeIf { it != r } } } catch (e: Exception) { Log.w(TAG, "Could not level an old ride", e); null }
                if (ride != null) main.post { if (store.rides().any { it.startMs == startMs }) { store.add(ride); changed() } }
            }
        }
        exportWorker.execute { main.post { settings.startsLevelled = true } }
    }

    /** Until the battery is in reach again, its last voltages are those at the end of the last recorded ride. */
    private fun lookUpVolts() {
        if (settings.voltsLookedUp) return
        val recordings = books.getValue(Vehicle.SCOOTER).recordings
        val from = settings.address
        val rides = if (lastVolts == null && from != null) recordings.all.sortedDescending() else emptyList()
        exportWorker.execute {
            val found = try { rides.firstNotNullOfOrNull(recordings::lastVolts) } catch (e: Exception) { Log.w(TAG, "No last voltages", e); null }
            main.post {
                settings.voltsLookedUp = true
                if (found != null && lastVolts == null && settings.address == from) { lastVolts = found; settings.lastVolts = found; changed() }
            }
        }
    }

    /** After an update that learns better, the battery and the consumption are learned again from the recorded rides, once. */
    private fun learnAgain() {
        if (settings.learnedBy >= LEARNING) return
        val address = settings.address
        val book = books.getValue(Vehicle.SCOOTER)
        val all = book.store.rides().sortedBy { it.startMs }
        val recorded = all.filter { book.recordings.has(it.startMs) }
        // What was learned on rides without a recording would be lost.
        val enough = address != null && recorded.isNotEmpty() && recorded.last() === all.last() && recorded.sumOf { it.km.toDouble() } > 0.9 * all.sumOf { it.km.toDouble() }
        if (!enough) { settings.learnedBy = LEARNING; return }
        if (riding) return
        val fresh = (if (vehicle == Vehicle.SCOOTER) engine else Models.engine(book.store.readEngine(address))).afresh()
        exportWorker.execute {
            val done = try {
                // With a second battery nobody can tell which ride was on which.
                val sign = CurrentSign()
                if (book.store.engines().keys.filterNotNull().size == 1) { recorded.forEach { book.recordings.relive(it, fresh, sign) }; fresh.state.battery != null } else false
            } catch (e: Exception) { Log.w(TAG, "Could not learn again", e); false }
            main.post {
                if (riding || settings.address != address) return@post // at the next launch
                settings.learnedBy = LEARNING
                if (!done) return@post
                note("learned again from ${recorded.size} rides")
                fresh.setPeople(settings.people)
                if (vehicle == Vehicle.SCOOTER) { engine = fresh; dirty = true; save(force = true); changed() }
                else book.store.writeEngine(address, fresh.save())
            }
        }
    }

    override fun rides(): List<RideSummary> = store.rides()
    override fun ride(startMs: Long): RideSummary? = store.ride(startMs)
    override fun deleteRide(startMs: Long) {
        // The time for "Undo" may have run out after the rider went on to the other vehicle.
        val book = books.values.firstOrNull { b -> b.store.rides().any { it.startMs == startMs } } ?: return
        deleteRecording(startMs, book.recordings)
        book.store.delete(startMs)
    }

    // ---------- The battery ----------

    override fun chooseBattery(battery: FoundBattery) {
        val before = settings.address
        if (before != battery.address) {
            settings.password = null
            if (before == null && store.readEngine(battery.address) == null) {
                // The first battery: a ride already under way goes on with it.
                if (settings.nominalAh(battery.address) == null) {
                    settings.setNominalAh(battery.address, settings.nominalAh(null))
                }
                settings.setBattery(battery.address, battery.name)
                engine.setNominalAh(nominalAh)
                save(force = true)
                store.deleteEngine(null)
            } else {
                switchTo(battery.address, battery.name)
            }
        } else {
            settings.setBattery(battery.address, battery.name)
        }
        restartLink()
    }

    override fun forgetBattery() {
        settings.password = null
        if (settings.address != null) switchTo(null, null)
        restartLink()
    }

    /** Each battery keeps what was learned about it. */
    private fun switchTo(address: String?, name: String?) {
        link.stop()
        lostBattery()
        if (riding) finishRide(Clock.now()) else save(force = true)
        settings.setBattery(address, name)
        lastVolts = null
        open(address)
    }

    private fun open(address: String?) {
        lastSample = null
        lastSaved = null
        dirty = false
        engine = loadEngine(address)
        resumeUnfinishedRide()
    }

    override fun setPassword(password: String) {
        settings.password = password
        restartLink()
    }

    override var nominalAh: Float?
        get() = settings.nominalAh(settings.address)
        set(value) {
            settings.setNominalAh(settings.address, value)
            engine.setNominalAh(nominalAh)
            save(force = true)
            changed()
        }

    // ---------- Keeping what was learned ----------

    private fun loadEngine(address: String?): RideEngine {
        val saved = store.readEngine(address)
        val electric = vehicle == Vehicle.SCOOTER
        val engine = try {
            Models.engine(saved, electric)
        } catch (e: Exception) {
            Log.e(TAG, "The learned state could not be read", e)
            store.setAsideEngine(address)
            Models.engine(null, electric)
        }
        if (engine.discardedSaved) store.setAsideEngine(address)
        if (!electric) return engine
        engine.setNominalAh(settings.nominalAh(address))
        if (engine.state.ride == null) engine.setPeople(settings.people)
        return engine
    }

    private fun save(force: Boolean = false) {
        lastSaveAt = SystemClock.elapsedRealtime()
        if (stopping != null) keepParking()
        if (!dirty && !force) return
        dirty = false
        if (battery != null) settings.lastVolts = lastVolts
        val json = engine.save()
        if (json == lastSaved) return
        lastSaved = json
        store.writeEngine(battery, json)
    }

    // ---------- Recording everything ----------

    override var recordEverything: Boolean
        get() = settings.recordEverything
        set(value) {
            settings.recordEverything = value
            noRecordingFor = null
            updateRecording()
            changed()
        }

    /** Starts or stops writing, in line with the owner's choice, the ride and what runs. */
    private fun updateRecording() {
        val ride = if (riding && sourcesOn && settings.recordEverything) engine.state.ride?.startMs else null
        if (recorder?.rideMs == ride) return
        recorder?.stop()
        recorder = null
        if (ride == null || ride == noRecordingFor) return
        val into = recordings
        recorder = Recorder(context, into, ride) { recorderClosed(it, into) }.also { recorders += it }
    }

    private fun recorderClosed(closed: Recorder, recordings: Recordings) {
        recorders -= closed
        if (!closed.discard) recordings.grew(closed.rideMs, closed.bytes)
        if (closed === recorder) {
            // It gave up by itself: not tried again and again during this ride.
            noRecordingFor = closed.rideMs
            recorder = null
            note("recording stopped by itself")
        }
        changed()
    }

    private fun deleteRecording(rideMs: Long, recordings: Recordings = this.recordings) {
        recorders.forEach { if (it.rideMs == rideMs) it.discard = true }
        recordings.delete(rideMs)
    }

    override fun recordingsBytes(): Long = recordings.bytes() + recorders.sumOf { it.bytes }

    override fun hasRecording(startMs: Long) = recordings.has(startMs) || recorders.any { it.rideMs == startMs && !it.discard }

    /** For the connection log, and for the recording when there is one. */
    private fun note(text: String) {
        val clean = ConnectionLog.clean(text, settings.password)
        log.add(clean)
        recorder?.note(clean)
    }

    // ---------- Export ----------

    override fun export(vehicle: Vehicle, startMs: Long?, to: Uri, onProgress: (Float) -> Unit, onDone: (Boolean) -> Unit) {
        save(force = true)
        val (store, recordings) = books.getValue(vehicle).run { store to recordings }
        val electric = vehicle == Vehicle.SCOOTER
        val underWay = if (riding && vehicle == this.vehicle) rideSoFar() else null
        val known = store.rides().map { ride -> ExportRide(ride.startMs, true) { store.ride(ride.startMs) } } +
            listOfNotNull(underWay?.let { ExportRide(it.startMs, false) { it } })
        // A recording may outlive its ride, when what the app knew about the ride could not be read any more.
        val stray = (recordings.all - known.map { it.startMs }.toSet()).map { ExportRide(it, true) { null } }
        val rides = (known + stray).filter { startMs == null || it.startMs == startMs }.sortedBy { it.startMs }
        val address = settings.address?.filter(Char::isLetterOrDigit)
        val writing = recorder

        exports++
        exportLock.acquire(EXPORT_LOCK_MS)
        update()
        service?.refreshNotice()
        exportWorker.execute {
            val exporter = Exporter(context, recordings, log, electric) { share -> main.post { onProgress(share) } }
            val good = try {
                writing?.flushNow()
                if (startMs != null && startMs != Controller.REPORT && rides.isEmpty()) throw IOException("No such ride")
                val learned = if (!electric) emptyList() else store.engines().map { (battery, saved) ->
                    LearnedBattery(battery, battery == address, settings.nominalAhOf(battery), saved)
                }
                exporter.write(to, rides, learnedJson(learned), report = startMs == Controller.REPORT)
                true
            } catch (e: Exception) {
                Log.e(TAG, "The export failed", e)
                exporter.giveUp(to)
                false
            }
            main.post {
                if (--exports == 0) exportLock.release()
                update()
                service?.refreshNotice()
                onDone(good)
            }
        }
    }

    private fun rideSoFar(): RideSummary? {
        val state = engine.state
        val ride = state.ride ?: return null
        val percent = state.battery?.percent
        return RideSummary(
            startMs = ride.startMs, endMs = Clock.now(), people = ride.people, km = ride.km,
            movingSeconds = ride.movingSeconds, wh = ride.wh, ah = ride.ah, whPerKm = ride.whPerKm,
            climbM = ride.climbM, descentM = ride.descentM,
            avgKmh = if (ride.movingSeconds > 0) ride.km / ride.movingSeconds * 3600 else 0f, maxKmh = ride.maxKmh,
            startPercent = percent?.plus(ride.percentUsed), endPercent = percent, trace = ride.trace,
            regenWh = ride.regenWh, maxWatts = ride.maxWatts, maxRegenWatts = ride.maxRegenWatts,
            startVolts = ride.startVolts, endVolts = ride.endVolts,
        )
    }

    override fun exportName(startMs: Long?): String {
        if (startMs == Controller.REPORT) return "SZ Scooter report ${Exporter.folderName(Clock.now()).substringBefore('_')}.zip"
        val time = Exporter.folderName(startMs ?: Clock.now())
        return "SZ Scooter ${if (vehicle == Vehicle.BICYCLE) "bicycle " else ""}${if (startMs == null) time.substringBefore('_') else time.replace('_', ' ')}.zip"
    }

    // Last, so that everything above exists when a forgotten ride is ended here.
    init {
        link.listener = object : BmsLink.Listener {
            override fun onState(state: LinkState) = onLink(state)
            override fun onSample(sample: BmsSample) = this@RideController.onSample(sample)
            override fun onRaw(sent: Boolean, bytes: ByteArray) { recorder?.message(sent, bytes) }
            override fun onNote(note: String) = this@RideController.note(note)
            override fun onSettings(settings: BmsSettings) {
                if (battery == null) return
                engine.onSettings(settings)
                changed()
            }
        }
        Bluetooth.log = ::note
        note("started, ${Recorder.phone(this.context)}")
        (this.context as? Application)?.registerActivityLifecycleCallbacks(Screens())
        resumeUnfinishedRide()
        lookUpVolts()
        redrawOldRides()
        levelOldRides()
        learnAgain()
    }

    private companion object {
        const val TAG = "SzScooterRide"
        /** 1: with the board's own Ah counters, 0.8. 2: with the kind of cell, 0.9. */
        const val LEARNING = 2
        const val NOTIFY_GAP_MS = 250L
        const val LINGER_MS = 30_000L
        const val SAVE_EVERY_MS = 15_000L
        const val NOTICE_EVERY_MS = 10_000L
        const val WAKE_LOCK_MS = 60_000L
        const val EXPORT_LOCK_MS = 30 * 60_000L
        const val FORGOTTEN_MS = 20 * 60_000L
        /** A rest on a bicycle ride is longer, and a climb pushed on foot slower than riding. */
        const val FORGOTTEN_BICYCLE_MS = 60 * 60_000L
        const val AUTO_START_MS = 10_000L
        const val RIDING_KMH = 8f
        const val CREEP_KMH = 3f
        /** Faster than anyone pushes a scooter about, slower than it ever rides. */
        const val SLOW_KMH = 6f
        const val PULL_A = 2f
    }
}
