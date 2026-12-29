package com.intuition.szscooter.core

import com.intuition.szscooter.core.ride.OpenRide
import com.intuition.szscooter.core.ride.Regen
import com.intuition.szscooter.core.ride.RideJson
import com.intuition.szscooter.core.ride.RideJson.num
import com.intuition.szscooter.core.ride.RideJson.nums
import com.intuition.szscooter.core.ride.SegmentCutter
import com.intuition.szscooter.core.ride.SpeedMeter
import com.intuition.szscooter.core.ride.StartHeight
import com.intuition.szscooter.core.ride.metersBetween
import kotlin.math.exp

class RideEngineImpl(saved: String?, private val electric: Boolean) : RideEngine {
    override val discardedSaved: Boolean
    private val battery: BatteryModel
    private val consumption: ConsumptionModelImpl
    private val altitude = AltitudeTrackerImpl()
    /** The fixes since the ride began, until the altitude there is known for good; then null. */
    private var opening: ArrayList<GpsFix>? = null
    /** Where the last ride ended. */
    private var parked: TracePoint? = null
    /** What the first stretches of the ride taught, and the metre each ended at, held back until then. */
    private val held = ArrayList<Pair<Double, Segment>>()
    private val meter = SpeedMeter()
    private val cutter = SegmentCutter()

    /** The newest time any input carried. */
    private var now = Long.MIN_VALUE
    private var people = 1
    /** Someone has said how many are aboard, at least once. */
    private var peopleTold = false
    private var ride: OpenRide? = null

    private var lastFix: GpsFix? = null
    private var speed = 0.0
    private var lastMoveMs = 0L
    private var climbSeen = 0.0
    private var descentSeen = 0.0

    private var sample: BmsSample? = null
    private var lastBmsMs = NEVER
    private var lastW = 0.0
    private var lastA = 0.0

    /** Counters since the app started: road, energy, and the road whose energy is known. */
    private var road = 0.0
    private var spentWh = 0.0
    private var paidRoad = 0.0
    private var roadAtBms = 0.0
    /** The battery was silent while GPS was too: what to do with the road once GPS tells how long it was. */
    private var owed = Owed.NOTHING
    private enum class Owed { NOTHING, ESTIMATE, LEAVE_OUT }

    /** (paidRoad, spentWh) every 20 m or so over the last 500 m. */
    private val window = ArrayDeque<DoubleArray>()
    /** The stretches of the ride under way, newest last. */
    private val recent = ArrayDeque<Segment>()

    private var cached: EngineState? = null
    private var ranges: List<RangeEstimate>? = null
    private var fullRangeKm: Float? = null
    private var rangesStale = true
    private val glided = DoubleArray(2) { Double.NaN }
    private val glidedAt = DoubleArray(2)

    init {
        val o = RideJson.parseObject(saved)
        battery = try { Models.battery(o?.get("battery") as? String) } catch (_: Exception) { Models.battery(null) }
        consumption = ConsumptionModelImpl(o?.get("consumption") as? String)
        discardedSaved = saved != null && (o == null || consumption.discarded || (battery as? BatteryModelImpl)?.discarded == true)
        if (o != null) restore(o)
    }

    // ---------- Is the scooter being ridden? ----------

    override var lastRidingMs = 0L
        private set
    /** Where the scooter was when it last certainly moved. */
    private var anchor: GpsFix? = null
    private var heardInRide = false
    /** Without the battery and slow since then; 0 when it is not so. */
    private var slowSinceMs = 0L
    /** The battery stayed behind: the phone moves on without the scooter. */
    private var leftBehind = false

    private fun riding(timeMs: Long, at: GpsFix?) {
        lastRidingMs = maxOf(lastRidingMs, timeMs)
        if (at != null) anchor = at
    }

    private fun followRide(r: OpenRide, fix: GpsFix) {
        val silent = lastBmsMs == NEVER || fix.timeMs - lastBmsMs > GAP_MS
        val fast = speed > if (electric) RIDING_MPS else CYCLING_MPS
        if (!silent) {
            slowSinceMs = 0
            leftBehind = false
            // GPS wanders indoors: only getting somewhere counts.
            val from = anchor
            if (from == null) anchor = fix
            else if (fix.accuracyM <= 30 && metersBetween(from, fix) > 50) riding(fix.timeMs, fix)
            return
        }
        if (fast) slowSinceMs = 0 else if (slowSinceMs == 0L) slowSinceMs = fix.timeMs
        if (heardInRide && slowSinceMs != 0L && fix.timeMs - slowSinceMs > PARKED_MS) leftBehind = true
        if (fast && !leftBehind) {
            riding(fix.timeMs, fix)
            r.mark()
        }
    }

    // ---------- Battery ----------

    override fun onSettings(settings: BmsSettings) { battery.onSettings(settings); changed() }

    override fun setNominalAh(ah: Float?) { battery.setNominalAh(ah); changed() }

    override fun onBms(sample: BmsSample) {
        tick(sample.timeMs)
        battery.onSample(sample)
        this.sample = sample
        val r = ride
        if (r != null && r.startPercent == null) r.startPercent = battery.estimate?.percent

        val w = sample.packV.toDouble() * sample.currentA
        if (!w.isNaN() && !w.isInfinite() && sample.packV > 0) {
            val gapMs = sample.timeMs - lastBmsMs
            val moving = speed > 0 || road > roadAtBms
            if (lastBmsMs == NEVER) cutter.spoil()
            if (lastBmsMs == NEVER || gapMs > 0) {
                if (lastBmsMs != NEVER) spend(gapMs, w, sample)
                lastBmsMs = sample.timeMs
                lastW = w
                lastA = sample.currentA.toDouble()
                roadAtBms = road
            }
            if (r != null) {
                r.reading(w, moving)
                if (w >= 0 || moving) r.volts(sample)
                heardInRide = true
                leftBehind = false
                slowSinceMs = 0
                r.mark()
                // Where the satellites do not reach, such as a tunnel, the power tells.
                if (w > RIDING_W) riding(sample.timeMs, null)
            }
        }
        changed()
    }

    private fun spend(gapMs: Long, w: Double, sample: BmsSample) {
        val hours = gapMs / 3_600_000.0
        val meters = road - roadAtBms
        val wh: Double
        val ah: Double
        var back = 0.0
        val blind = lastFix.let { it == null || sample.timeMs - it.timeMs > GAP_MS }
        if (gapMs > GAP_MS && blind) owed = if (gapMs <= BRIDGE_MS) Owed.ESTIMATE else Owed.LEAVE_OUT
        when {
            gapMs <= GAP_MS -> {
                wh = (lastW + w) / 2 * hours
                ah = (lastA + sample.currentA) / 2 * hours
                // Standing still, only a charger puts anything back.
                if (blind || speed > 0 || meters > 0) back = Regen.between(lastW, w) * hours
            }
            gapMs <= BRIDGE_MS -> {
                cutter.spoil()
                window.clear()
                // Standing still, the power before and after says it all. Riding, the metres do.
                wh = if (meters < 5) minOf(lastW, w, 100.0) * hours else meters / 1000 * usualWhPerKm()
                ah = wh / sample.packV
            }
            else -> {
                cutter.spoil()
                window.clear()
                return
            }
        }
        spentWh += wh
        paidRoad += meters
        ride?.let { it.wh += wh; it.ah += ah; it.paidMeters += meters; it.regen += back; if (meters > 0 || speed > 0) it.drew(wh, gapMs) }
        val last = window.lastOrNull()
        if (last == null || paidRoad - last[0] >= 20) {
            window.addLast(doubleArrayOf(paidRoad, spentWh))
            while (window.size > 2 && paidRoad - window[1][0] >= 500) window.removeFirst()
        }
    }

    private fun usualWhPerKm(): Double {
        val r = ride
        val mean = if (r != null && r.paidMeters > 1000) r.whPerKm else null
        return (mean ?: consumption.range(100f, 0f, people, recent).whPerKm).toDouble()
    }

    override fun onBmsLost(timeMs: Long) {
        tick(timeMs)
        sample = null
        cutter.spoil()
        window.clear()
        changed()
    }

    // ---------- Road ----------

    override fun onPressure(timeMs: Long, hPa: Float) {
        tick(timeMs)
        altitude.onPressure(timeMs, hPa)
        takeClimb()
        cached = null
    }

    override fun onGps(fix: GpsFix) {
        val last = lastFix
        val usable = fix.speedMps != null || fix.accuracyM <= 100
        if (!usable || fix.lat.isNaN() || fix.lon.isNaN()) return
        tick(fix.timeMs)
        if (last != null && lastFix != null && fix.timeMs <= last.timeMs) return
        altitude.onGps(fix)
        takeClimb()
        cutter.height = altitude.altitudeM?.toDouble() ?: Double.NaN

        val before = speed
        speed = meter.onFix(fix)
        if (lastFix == null) {
            cutter.restart(fix.timeMs, whAt(fix.timeMs), speed, people)
        } else if (last != null) {
            val dt = fix.timeMs - last.timeMs
            val ds: Double
            val movedMs: Long
            if (dt <= GAP_MS) {
                ds = (before + speed) / 2 * dt / 1000
                movedMs = if (speed > 0 || before > 0) dt else 0
            } else {
                cutter.spoil()
                ds = bridge(last, fix, before)
                when (owed) {
                    Owed.NOTHING -> {}
                    Owed.ESTIMATE -> {
                        val wh = ds / 1000 * usualWhPerKm()
                        spentWh += wh
                        ride?.let { it.wh += wh; it.ah += wh / (sample?.packV ?: 72f) }
                    }
                    Owed.LEAVE_OUT -> roadAtBms += ds
                }
                movedMs = if (ds > dt / 1000.0 * SpeedMeter.STILL_MPS) dt else 0
            }
            if (ds > 0 && fix.timeMs - lastMoveMs > 30 * 60_000 && ride == null) recent.clear()
            if (ds > 0) lastMoveMs = fix.timeMs
            road += ds
            if (fix.timeMs - lastBmsMs > GAP_MS || lastBmsMs == NEVER) cutter.spoil()
            ride?.let {
                it.move(ds, movedMs, people)
                // One wild fix must not become the ride's top speed.
                if (dt <= GAP_MS && fix.accuracyM <= 30) it.maxMps = maxOf(it.maxMps, minOf(before, speed))
            }
            cutter.step(fix.timeMs, ds, before, speed, whAt(fix.timeMs), fix.accuracyM > 30)?.let(::learn)
        }
        owed = Owed.NOTHING
        lastFix = fix
        if (ride != null) opening?.add(fix)
        ride?.let {
            it.trace(altitude.altitudeM, if (electric && it.meters < 200) usualWhPerKm().toFloat() else null, kmh(), fix.lat, fix.lon)
            if (opening != null && (it.meters > StartHeight.KNOWN || opening!!.size > MOST_FIXES)) settleStart()
            followRide(it, fix)
        }
        cached = null
    }

    /** Road covered while there was no fix: a tunnel, a street between towers. */
    private fun bridge(from: GpsFix, to: GpsFix, before: Double): Double {
        val seconds = (to.timeMs - from.timeMs) / 1000.0
        val straight = metersBetween(from, to)
        if (seconds > 3600 || straight / seconds > 25) return 0.0
        if (straight < 1.5 * maxOf(from.accuracyM, to.accuracyM)) return 0.0
        // Streets bend: when the speeds on both sides say it was a little longer than the straight line, believe them.
        val bySpeed = if (before > 0 && speed > 0 && seconds <= 120) (before + speed) / 2 * seconds else 0.0
        return bySpeed.coerceIn(straight, 1.25 * straight)
    }

    private fun takeClimb() {
        val up = altitude.climbM.toDouble()
        val down = altitude.descentM.toDouble()
        val du = up - climbSeen
        val dd = down - descentSeen
        if (du == 0.0 && dd == 0.0) return
        climbSeen = up
        descentSeen = down
        ride?.let { it.climb += du; it.descent += dd }
        cutter.climbed(du, dd)
    }

    /** The energy counter at [timeMs], a moment before or after the last battery reading. */
    private fun whAt(timeMs: Long) =
        if (lastBmsMs == NEVER) spentWh else spentWh + lastW * (timeMs - lastBmsMs).coerceIn(-GAP_MS, GAP_MS) / 3_600_000.0

    private fun settleStart() {
        val fixes = opening ?: return
        opening = null
        val moved = ride?.takeUnless { altitude.byPressure }?.settleStart(fixes, parked)
        for ((end, s) in held) {
            val both = minOf(s.climbM, s.descentM)
            val gained = s.climbM - s.descentM + if (moved == null) 0f else moved(end) - moved(end - s.meters)
            learn(s.copy(climbM = both + maxOf(gained, 0f), descentM = both + maxOf(-gained, 0f)))
        }
        held.clear()
    }

    private fun learn(segment: Segment) {
        val meters = ride?.meters
        if (opening != null && meters != null) { held += meters to segment; return }
        // Outside a ride, who is aboard is only what was said last time.
        if (ride == null && !peopleTold) return
        consumption.learn(segment, if (ride != null) 1.0 else 0.3)
        recent.addLast(segment)
        while (recent.size > 60) recent.removeFirst()
        rangesStale = true
    }

    // ---------- Ride ----------

    override fun startRide(timeMs: Long, people: Int) {
        tick(timeMs)
        setPeople(people)
        if (ride != null) return
        cutter.restart(timeMs, whAt(timeMs), speed, this.people)
        if (lastBmsMs == NEVER) cutter.spoil()
        recent.clear()
        window.clear()
        glided.fill(Double.NaN)
        opening = ArrayList()
        held.clear()
        ride = OpenRide(timeMs, electric).also { r -> r.startPercent = battery.estimate?.percent; sample?.let(r::volts) }
        lastRidingMs = timeMs
        anchor = lastFix
        heardInRide = false
        slowSinceMs = 0
        leftBehind = false
        changed()
    }

    override fun setPeople(people: Int) {
        val count = people.coerceIn(1, 2)
        if (count != this.people || !peopleTold) {
            val at = lastFix?.timeMs ?: now
            cutter.cut(at, whAt(at), speed, count)?.let(::learn)
        }
        this.people = count
        peopleTold = true
        changed()
    }

    override fun endRide(timeMs: Long): RideSummary? {
        tick(timeMs)
        val r = ride ?: return null
        val at = lastFix?.timeMs ?: now
        cutter.cut(at, whAt(at), speed, people)?.let(::learn)
        settleStart()
        ride = null
        lastMoveMs = timeMs
        // Without the battery the last stretch may have been on foot, or in a lift, or on a bus.
        val silent = lastBmsMs == NEVER || now - lastBmsMs > BRIDGE_MS
        if (silent && (heardInRide || timeMs < now - BRIDGE_MS)) r.backToMark()
        else lastFix?.let { r.arrive(altitude.altitudeM, it.lat, it.lon) }
        if (r.meters >= 100) parked = r.end
        changed()
        battery.estimate?.let { e ->
            // The first reading of a battery can still be settling when a ride starts. If the ride then seems to have
            // used far less than went out, the end is the better known one: count back from there.
            val used = (100 * r.wh / e.energyFullWh).toFloat()
            val start = r.startPercent
            if (start != null && used > 0 && start - e.percent < used / 2) r.startPercent = (e.percent + used).coerceAtMost(100f)
        }
        return if (r.meters < 100) null else r.summary(timeMs, people, battery.estimate?.percent)
    }

    // ---------- What it all says ----------

    override val state: EngineState get() = cached ?: compute().also { cached = it }

    /** Lets the consumption behind the range follow the road over a kilometre or two instead of jumping at each hill. */
    private fun glide(count: Int, fresh: RangeEstimate): RangeEstimate {
        val before = glided[count]
        val share = 1 - exp(-(road - glidedAt[count]).coerceAtLeast(0.0) / GLIDE_M)
        val wh = if (before.isNaN()) fresh.whPerKm.toDouble() else before + share * (fresh.whPerKm - before)
        glided[count] = wh
        glidedAt[count] = road
        val scale = (fresh.whPerKm / wh).toFloat()
        return RangeEstimate(fresh.km * scale, fresh.lowKm * scale, fresh.highKm * scale, wh.toFloat())
    }

    private fun compute(): EngineState {
        val estimate = battery.estimate
        if (rangesStale) {
            rangesStale = false
            ranges = estimate?.let { e ->
                val error = e.percentError / 100 * e.energyFullWh
                List(2) { glide(it, consumption.range(e.energyLeftWh, error, it + 1, recent)) }
            }
            fullRangeKm = estimate?.let { consumption.range(it.energyFullWh, 0f, people, emptyList()).km }
        }
        val s = sample
        val fix = lastFix
        return EngineState(
            speedKmh = if (fix == null || now - fix.timeMs > GAP_MS) null else kmh(),
            altitudeM = altitude.altitudeM,
            battery = estimate,
            sample = s,
            powerW = s?.let { it.packV * it.currentA },
            whPerKmNow = if (s == null) null else whPerKmOver(500.0, 200.0),
            range = ranges?.get(people - 1),
            rangeByPeople = ranges,
            people = people,
            ride = ride?.progress(now, people, estimate?.percent),
            fullRangeKm = fullRangeKm,
        )
    }

    private fun kmh() = (speed * 3.6).toFloat()

    private fun whPerKmOver(maxMeters: Double, minMeters: Double): Float? {
        val end = window.lastOrNull() ?: return null
        val start = window.lastOrNull { end[0] - it[0] >= maxMeters } ?: window.first()
        val meters = end[0] - start[0]
        return if (meters < minMeters) null else ((end[1] - start[1]) / meters * 1000).toFloat()
    }

    private fun changed() {
        cached = null
        rangesStale = true
    }

    private fun tick(timeMs: Long) {
        if (now != Long.MIN_VALUE && timeMs < now - 60_000) {
            // The phone's clock was set back: carry on from the new time.
            now = timeMs
            lastFix = null
            lastBmsMs = NEVER
            lastMoveMs = timeMs
            cutter.spoil()
        } else now = maxOf(now, timeMs)
    }

    // ---------- Keeping it ----------

    override fun afresh(): RideEngine = RideEngineImpl(null, electric).also {
        (battery as? BatteryModelImpl)?.tell(it.battery)
        it.people = people
        it.peopleTold = peopleTold
    }

    override fun save(): String = buildString {
        append("{\"v\":1,\"battery\":").append(RideJson.string(battery.save()))
        append(",\"consumption\":").append(RideJson.string(consumption.save()))
        append(",\"people\":").append(people)
        append(",\"told\":").append(peopleTold)
        parked?.let { p ->
            append(",\"parked\":[").append(RideJson.number(p.lat, 6)).append(',').append(RideJson.number(p.lon, 6)).append(',')
                .append(RideJson.number(p.altitudeM?.toDouble(), 1)).append(']')
        }
        ride?.let { r ->
            append(",\"ride\":").append(r.save())
            append(",\"riding\":[").append(lastRidingMs).append(',').append(if (heardInRide) 1 else 0).append(',')
                .append(if (leftBehind) 1 else 0).append(']')
            append(",\"recent\":[").append(recent.joinToString(",") { s ->
                listOf(s.people.toFloat(), s.meters, s.seconds, s.speedSqMeters, s.climbM, s.descentM, s.wh)
                    .joinToString(",", "[", "]") { RideJson.number(it.toDouble(), 2) }
            }).append(']')
            lastFix?.let {
                append(",\"fix\":[").append(it.timeMs).append(',').append(RideJson.number(it.lat, 7)).append(',')
                    .append(RideJson.number(it.lon, 7)).append(',').append(RideJson.number(it.accuracyM.toDouble(), 1)).append(']')
            }
        }
        append('}')
    }

    private fun restore(o: Map<*, *>) {
        people = (o["people"].num()?.toInt() ?: 1).coerceIn(1, 2)
        peopleTold = o["told"] == true
        o["parked"].nums(3)?.let { parked = TracePoint(0f, it[2].toFloat(), 0f, 0f, it[0], it[1]) }
        val r = OpenRide.restore(o["ride"], electric) ?: return
        ride = r
        val riding = o["riding"].nums(3)
        lastRidingMs = riding?.get(0)?.toLong() ?: r.startMs
        heardInRide = riding?.get(1) == 1.0
        leftBehind = riding?.get(2) == 1.0
        (o["recent"] as? List<*>)?.forEach { row ->
            val x = row.nums(7) ?: return@forEach
            recent.addLast(Segment(x[0].toInt(), x[1].toFloat(), x[2].toFloat(), x[3].toFloat(), x[4].toFloat(), x[5].toFloat(), x[6].toFloat()))
        }
        now = r.startMs
        cutter.restart(now, 0.0, 0.0, people)
        cutter.spoil()
        // The road since then is bridged like a tunnel when the next fix comes.
        o["fix"].nums(4)?.let {
            val fix = GpsFix(it[0].toLong(), it[1], it[2], it[3].toFloat(), null, null, null)
            lastFix = fix
            now = maxOf(now, fix.timeMs)
            lastMoveMs = fix.timeMs
            // What that stretch cost is unknown, whichever of battery and GPS answers first.
            owed = Owed.LEAVE_OUT
        }
    }

    private companion object {
        const val NEVER = Long.MIN_VALUE
        /** Longer than this without a reading is a gap. */
        const val GAP_MS = 5_000L
        /** An hour at the start without getting anywhere: enough. */
        const val MOST_FIXES = 3600
        const val GLIDE_M = 1500.0
        /** A battery gap up to this long is filled in from the road covered. */
        const val BRIDGE_MS = 60_000L
        /** Faster than anyone walks. */
        const val RIDING_MPS = 8 / 3.6
        /** A bicycle goes uphill slower than that. */
        const val CYCLING_MPS = 6 / 3.6
        const val RIDING_W = 150.0
        /** This long without battery and without speed, and the scooter is parked. */
        const val PARKED_MS = 120_000L
    }
}
