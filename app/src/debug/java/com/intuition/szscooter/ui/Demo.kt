package com.intuition.szscooter.ui

import android.app.Activity
import android.os.Handler
import android.os.Looper
import com.intuition.szscooter.*
import com.intuition.szscooter.core.*
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** `am start ... --es demo riding|recording|parked|first|lost|cutoff|low|learning|
 * searching|lastseen|nothing|exportfail|bicycle|cycling` shows the screens with made-up data. */
object Demo {
    private var fake: FakeController? = null
    fun controller(activity: Activity): Controller? {
        val name = activity.intent.getStringExtra("demo") ?: return fake
        if (fake?.name != name) { fake?.quit(); fake = FakeController(name, activity.applicationContext) }
        return fake
    }
    fun opensAtChoice(activity: Activity) = !activity.intent.hasExtra("demo") && fake == null
    fun scanner(@Suppress("UNUSED_PARAMETER") activity: Activity): BmsScanner? = fake?.let { FakeScanner(it.name == "nothing") }
}

private class FakeScanner(private val empty: Boolean) : BmsScanner {
    private val handler = Handler(Looper.getMainLooper())
    override fun start(onFound: (List<FoundBattery>) -> Unit) {
        if (empty) return
        val all = listOf(
            FoundBattery("AA:BB:CC:11:4F:2C", "ANT-BLE20PHUB", -58, true),
            FoundBattery("AA:BB:CC:22:9D:71", "ANT-BLE16ZMUB", -79, true),
            FoundBattery("51:0A:CC:22:19:E0", "Mi Band 9", -70, false),
            FoundBattery("51:0A:CC:22:33:0B", "", -88, false))
        for (n in 1..4) handler.postDelayed({ onFound(all.take(n)) }, 700L * n)
    }
    override fun stop() = handler.removeCallbacksAndMessages(null)
}

private class FakeController(val name: String, private val app: android.content.Context) : Controller {
    private val handler = Handler(Looper.getMainLooper())
    private val observers = ArrayList<(LiveState) -> Unit>()
    private var link = when (name) {
        "first", "nothing" -> LinkState.NONE_CHOSEN
        "searching", "lastseen" -> LinkState.SEARCHING
        else -> LinkState.CONNECTED
    }
    private var gps = GpsState.OK
    private var vehicle = if (name == "bicycle" || name == "cycling") Vehicle.BICYCLE else Vehicle.SCOOTER
    override fun choose(vehicle: Vehicle) { this.vehicle = vehicle; tell() }
    private var people = if (name == "low") 2 else 1
    private var percent = when (name) { "low" -> 14f; "cutoff" -> 5f; "learning" -> 88f; else -> 71f }
    private var ride: RideProgress? = null
    private var seconds = 0
    private var passwordGiven = false
    private val list = ArrayList<RideSummary>()
    override var nominalAh: Float? = 45f
    override var recordEverything = name == "recording"
        set(on) { field = on; tell() }
    override fun recordingsBytes() = if (list.isEmpty()) 0L else 148_000_000L
    override fun hasRecording(startMs: Long) = list.indexOfFirst { it.startMs == startMs } % 3 == 0
    override fun export(vehicle: Vehicle, startMs: Long?, to: android.net.Uri, onProgress: (Float) -> Unit, onDone: (Boolean) -> Unit) {
        for (i in 1..40) handler.postDelayed({ onProgress(i / 40f) }, i * 150L)
        handler.postDelayed({
            if (name != "exportfail") app.contentResolver.openOutputStream(to)!!.use { out ->
                java.util.zip.ZipOutputStream(out).use { it.putNextEntry(java.util.zip.ZipEntry("demo.txt")); it.write("demo".toByteArray()) }
            }
            onDone(name != "exportfail")
        }, if (name == "exportfail") 2500L else 6100L)
    }
    override fun exportName(startMs: Long?) = "SZ Scooter.zip"

    init {
        val now = System.currentTimeMillis()
        if (name !in listOf("first", "learning", "searching", "nothing")) for (i in 0..11) {
            val km = floatArrayOf(12.4f, 3.1f, 108.2f, 7.7f, 22.9f)[i % 5]
            val start = now - i * 21L * 3600_000 - 3_000_000
            val trace = trace(km * 1000)
            list += RideSummary(start, start + (km * 150_000).toLong(), 1 + i % 2, km, (km * 130).toInt(), km * 31.4f, km * 0.52f,
                if (vehicle == Vehicle.BICYCLE) null else 29.3f + i * 0.7f, km * 9f, km * 8.4f, 27.6f, 47.2f, 82f, (82 - km * 1.9f).coerceAtLeast(6f), trace,
                if (i == 3) null else trace.sumOf { (it.regenWh ?: 0f).toDouble() }.toFloat(),
                if (i == 3) null else 6840f, if (i == 3) null else 1420f, Volts(70.9f, 4.17f), Volts(64.3f, 3.78f))
        }
        if (name == "riding" || name == "recording" || name == "lost" || name == "cutoff" || name == "low" || name == "cycling") begin(8420f)
        if (name == "lost") link = LinkState.SEARCHING
        tick()
    }

    private fun trace(meters: Float) = (1..(meters / 10).toInt().coerceIn(2, 2000)).map { i ->
        val x = i * maxOf(10f, meters / 2000)
        fun alt(m: Float) = 34f + 22f * sin(m / 900f) + 31f * sin(m / 2300f + 1f) + 3f * sin(m / 170f)
        val slope = (alt(x) - alt(x - 10)) / 10
        TracePoint(x, alt(x), (34f + slope * 620f + 26f * sin(x / 61f)), 32f,
            22.5410 + 0.012 * sin(x / 1900.0) + 0.004 * sin(x / 610.0), 114.0550 + 0.014 * sin(x / 2700.0 + 1) + 0.003 * sin(x / 450.0),
            ((-slope * 620f - 12f - 26f * sin(x / 61f)).coerceAtLeast(0f) * .010f), (34f + slope * 620f + 26f * sin(x / 61f)) * 32f, 1.1f)
    }

    private fun begin(meters: Float) {
        val now = System.currentTimeMillis()
        val t = if (meters < 50) emptyList() else trace(meters)
        ride = RideProgress(now - (meters * 120).toLong(), people, meters / 1000, (meters / 9).toInt(), (meters / 8.3f).toInt(),
            meters * .0312f, meters * .00052f, if (meters < 300) null else 31.2f, meters * .0102f, meters * .009f, 46f, 12f, t)
    }

    private fun tick() {
        seconds++
        ride?.let { r ->
            val km = r.km + speed() / 3600
            val t = if (km * 1000 > (r.trace.lastOrNull()?.meters ?: 0f) + 25) trace(km * 1000) else r.trace
            ride = r.copy(km = km, totalSeconds = r.totalSeconds + 1, movingSeconds = r.movingSeconds + 1, trace = t,
                whPerKm = if (km < .3f) null else 31.2f + sin(seconds / 40f), climbM = r.climbM + 0.02f, people = people)
        }
        tell()
        handler.postDelayed(::tick, 1000)
    }
    fun quit() = handler.removeCallbacksAndMessages(null)

    private fun speed() = (36 + 9 * sin(seconds / 6f) + 3 * sin(seconds / 2f)).coerceAtLeast(0f)
    private fun tell() { val s = live; observers.toList().forEach { it(s) } }

    override val live: LiveState get() {
        val now = System.currentTimeMillis()
        val learned = if (name == "learning") 0.35f else 0.9f
        val capacity = if (name == "learning") 38.6f else 31.4f
        val whKm = if (people == 2) 36.5f else 30.1f
        val full = capacity * 60f
        val left = full * percent / 100
        val cells = List(17) { i -> 3.86f - (100 - percent) * 0.003f + 0.004f * sin(i * 2.1f) - (if (i == 6) 0.023f else 0f) }
        val chosen = link != LinkState.NONE_CHOSEN && name != "searching" && !(name == "first" && link != LinkState.CONNECTED)
        val power = ride?.let { (speed() - 20) * 55f }
        val sample = BmsSample(if (link == LinkState.CONNECTED) now else now - 140_000, cells, cells.sum(),
            if (name == "parked" && people == 2) -5.2f else 12f, (percent + 9).toInt().coerceAtMost(100), 45f, 30f, 812f, listOf(31f, 32.4f), 38f,
            name == "parked" && people == 2, name != "cutoff", true, if (name == "cutoff") BmsProblem.CELL_TOO_LOW else null)
        val battery = BatteryEstimate(percent, if (name == "learning") 7f else 2.4f, capacity, if (name == "learning") 4.1f else 0.6f,
            nominalAh, learned, left, full, 0.062f, Chemistry.NMC, 6, 0.023f, 12.3f)
        fun range(w: Float) = RangeEstimate(left / w, left / w * .88f, left / w * 1.12f, w)
        return LiveState(if (vehicle == Vehicle.BICYCLE) LinkState.NONE_CHOSEN else link, gps, EngineState(if (ride != null && gps == GpsState.OK) speed() else null, 41f, battery.takeIf { chosen },
            sample.takeIf { chosen }, power, power?.let { 28f + 14f * sin(seconds / 9f) }, range(whKm).takeIf { chosen },
            listOf(range(30.1f), range(36.5f)).takeIf { chosen }, people, ride, (full / whKm).takeIf { chosen }), "ANT-BLE20PHUB".takeIf { chosen },
            if (ride != null && recordEverything) Recording(now - 60_000, 4_200_000) else null,
            vehicle, if (chosen) LastVolts(sample.timeMs, sample.packV, sample.cellsV.average().toFloat(), sample.cellsV.min()) else null)
    }
    override fun observe(observer: (LiveState) -> Unit) { observers += observer; observer(live) }
    override fun unobserve(observer: (LiveState) -> Unit) { observers -= observer }
    override fun startRide(people: Int) {
        this.people = people; begin(0f)
        gps = GpsState.SEARCHING; handler.postDelayed({ gps = GpsState.OK; tell() }, 6000); tell()
    }
    override fun setPeople(people: Int) { this.people = people; tell() }
    override fun endRide(): RideSummary? {
        val r = ride ?: return null
        ride = null
        val s = if (r.km < .1f) null else RideSummary(r.startMs, System.currentTimeMillis(), people, r.km, r.movingSeconds, r.wh, r.ah, r.whPerKm,
            r.climbM, r.descentM, 29f, r.maxKmh, percent + 12, percent, r.trace, r.trace.sumOf { (it.regenWh ?: 0f).toDouble() }.toFloat())
        if (s != null) list.add(0, s)
        tell(); return s
    }
    override fun rides() = list.map { it.copy(trace = emptyList()) }
    override fun ride(startMs: Long) = list.find { it.startMs == startMs }
    override fun deleteRide(startMs: Long) { list.removeAll { it.startMs == startMs } }
    override val parking get() = list.firstOrNull()?.let { r -> r.trace.last().let { Place(it.lat, it.lon, r.endMs) } }
    override val here get() = parking?.run { Place(lat + 0.0021, lon - 0.0013, System.currentTimeMillis()) }.takeIf { name != "recording" }
    override fun chooseBattery(battery: FoundBattery) {
        link = LinkState.SEARCHING; tell()
        handler.postDelayed({ link = if (passwordGiven) LinkState.CONNECTED else LinkState.NEEDS_PASSWORD; tell() }, 6000)
    }
    override fun forgetBattery() { link = LinkState.NONE_CHOSEN; tell() }
    override fun setPassword(password: String) { passwordGiven = abs(PI) > 0; link = LinkState.CONNECTED; tell() }
    override fun refresh() {}
}
