package com.intuition.szscooter.ui

import android.graphics.Insets
import android.graphics.Rect
import android.os.Parcelable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import com.intuition.szscooter.BuildConfig
import com.intuition.szscooter.LinkState
import com.intuition.szscooter.LiveState
import com.intuition.szscooter.Place
import com.intuition.szscooter.R
import com.intuition.szscooter.Vehicle
import com.intuition.szscooter.core.RideSummary
import com.intuition.szscooter.update.Updates

/** The main screen when no ride is running, for the vehicle chosen when it is made. */
class ParkedScreen(host: Host) : Screen(host) {
    val vehicle = host.controller.live.vehicle
    private val bicycle = vehicle == Vehicle.BICYCLE
    private val vehicles = IconSwitch(look, Vehicle.entries.map { it.icon }, Vehicle.entries.map { it.title }, room = 9) { host.choose(Vehicle.entries[it]) }
        .apply { set(vehicle.ordinal) }

    // ---------- The sign: numbers, or words when there are none ----------
    private val readout = ParkedReadout(look)
    private val quiet = look.text(17f, look.medium, look.ink2)
    private val alertTitle = look.text(20f, look.semibold, look.onAlert)
    private val alertText = look.text(16f, look.medium, look.onAlert)
    private val alert = look.column().apply {
        setPadding(look.dp(14), look.dp(10), look.dp(14), look.dp(11))
        add(alertTitle); add(alertText, top = look.dp(2))
    }
    // One for each face of the sign; only one of them is ever on screen.
    private val reportUnderNumbers = ExportButton(host, Exports.REPORT, R.string.export_report, quiet = true)
    private val reportUnderWords = look.column().apply {
        add(look.text(17f, look.medium, look.ink2).apply { setText(R.string.report_hint) })
        add(ExportButton(host, Exports.REPORT, R.string.export_report, quiet = true), top = look.dp(4))
    }
    /** The battery usually answers within seconds; only after that is something wrong. */
    private var late = false
    private var waiting = false
    private val lateNow = Runnable { late = true; show(host.controller.live) }
    private val numbers = look.column().apply {
        add(readout, height = 0, weight = 1f)
        add(quiet, top = look.dp(10)); add(alert, top = look.dp(6))
        add(reportUnderNumbers)
    }

    private val wordsTitle = look.text(32f, look.bold)
    private val wordsBody = look.text(18f, look.medium, look.ink2)
    private var wordsAction: () -> Unit = {}
    private val wordsButton = look.button(R.string.first_button) { wordsAction() }
    private val figure = ImageView(look.context).apply {
        setImageResource(R.drawable.ic_step_battery); setColorFilter(look.ink)
        scaleType = ImageView.ScaleType.FIT_START
        translationX = -look.dp(20f) // the drawing has room at its side
    }
    private val words = look.column().apply {
        gravity = Gravity.CENTER_VERTICAL
        add(figure, height = look.dp(104))
        add(wordsTitle, top = look.dp(28)); add(wordsBody, top = look.dp(12)); add(wordsButton, top = look.dp(24))
        add(reportUnderWords, top = look.dp(20))
    }
    // A bicycle has no battery to show: its sign says how far it has come.
    private val total = look.text(80f, look.bold)
    private val totalRow = LinearLayout(look.context).apply {
        add(total, width = -2); add(look.text(28f, look.medium, look.ink2).apply { setText(R.string.unit_km) }, width = -2, start = look.dp(8))
    }
    private val totalLine = look.text(18f, look.medium, look.ink2)
    private val firstRide = look.column().apply {
        add(look.text(32f, look.bold).apply { setText(R.string.cycle_title) })
        add(look.text(18f, look.medium, look.ink2).apply { setText(R.string.cycle_body) }, top = look.dp(12))
    }
    private val cycled = look.column().apply {
        gravity = Gravity.CENTER_VERTICAL
        add(ImageView(look.context).apply {
            setImageResource(R.drawable.ic_bicycle); setColorFilter(look.ink)
            scaleType = ImageView.ScaleType.FIT_START
        }, height = look.dp(76))
        add(firstRide, top = look.dp(22)); add(totalRow, top = look.dp(18)); add(totalLine, top = look.dp(6))
    }
    private val sign = SignFrame(look).apply {
        setPadding(look.dp(22), look.dp(22), look.dp(22), look.dp(20))
        if (bicycle) addView(cycled, -1, -1) else { addView(numbers, -1, -1); addView(words, -1, -1) }
    }

    // ---------- Below the sign ----------
    private val one = PeopleButton(look, 1).apply { setOnClickListener { host.controller.setPeople(1); show(host.controller.live) } }
    private val two = PeopleButton(look, 2).apply { setOnClickListener { host.controller.setPeople(2); show(host.controller.live) } }
    private val start = look.button(R.string.start_ride) { host.beginRide() }.apply { textSize = 22f; minHeight = look.dp(68) }
    private val record = RecordRow(look, R.string.record_everything, if (bicycle) R.string.record_bicycle_hint else R.string.record_everything_hint) { host.controller.recordEverything = it; show(host.controller.live) }
    private val rideBlock = look.column().apply {
        if (!bicycle) add(heading(R.string.who), top = look.dp(18))
        if (!bicycle) add(look.row().apply {
            add(one, width = 0, weight = 1f, height = -1); add(two, width = 0, weight = 1f, height = -1, start = look.dp(12))
        }, top = look.dp(10))
        add(start, top = look.dp(if (bicycle) 18 else 12))
        add(record, top = look.dp(4))
    }

    /** Where the scooter was left, with the last ride leading there. Made when there is something to show. */
    private var map: RoadMap? = null
    private var parking: Place? = null
    private var running = false
    private val parkedPlace = PlaceLine(host, 18f)
    private val parkedAt = look.text(17f, look.medium, look.ink2)
    private val parkingBlock = look.column().apply {
        add(heading(R.string.parked_title))
        add(parkedPlace, top = look.dp(2)); add(parkedAt, top = look.dp(2))
        add(look.button(R.string.directions, Look.Kind.PLAIN) { parking?.let(host::directions) }, top = look.dp(14))
        show(false)
    }

    /** Only while there is a version to install. */
    private val update = FactRow(look, look.str(R.string.updates), { host.open("updates") }).apply { show(false) }
    private val version = FactRow(look, look.str(R.string.updates), { host.open("updates") })
    private val updated = { showUpdates() }

    private val capacity = look.text(44f, look.bold)
    private val capacityUnit = look.text(20f, look.medium, look.ink2).apply { setText(R.string.unit_ah) }
    private val label = look.text(17f, look.medium, look.ink2).apply { gravity = Gravity.END }
    private val learning = look.text(16f, look.medium, look.ink2).apply { setText(R.string.learning) }
    private val fullRange = FactRow(look, look.str(R.string.full_charge), null)
    private val weakest = FactRow(look, look.str(R.string.weakest_cell), null)
    private val voltage = FactRow(look, look.str(R.string.ride_volts), null)
    private val cellVoltage = FactRow(look, look.str(R.string.ride_cell_volts), null)
    private val temperature = FactRow(look, look.str(R.string.temperature), null)
    private val batteryBlock = look.column().apply {
        background = look.pressable(null, look.ink, 14f)
        isFocusable = true
        accessibilityDelegate = AsButton
        setOnClickListener { host.open("battery") }
        add(look.row().apply {
            add(heading(R.string.your_battery), width = 0, weight = 1f)
            add(chevron(look), width = look.dp(24), height = look.dp(24))
        }, top = look.dp(12))
        add(look.row().apply {
            isBaselineAligned = true; gravity = Gravity.BOTTOM
            add(capacity, width = -2); add(capacityUnit, width = -2, start = look.dp(5))
            add(label, width = 0, weight = 1f, start = look.dp(12))
        }, top = look.dp(8))
        add(learning, top = look.dp(6))
        add(fullRange, top = look.dp(14)); add(voltage); add(cellVoltage); add(weakest); add(temperature)
    }
    private val ridesHeading = heading(R.string.rides)

    private fun heading(id: Int) = look.text(20f, look.semibold).apply { setText(id); isAccessibilityHeading = true }

    private val header = look.column().apply {
        add(look.row().apply {
            add(look.text(24f, look.bold).apply { setText(vehicle.title); isAccessibilityHeading = true }, width = 0, weight = 1f)
            add(vehicles, width = look.dp(116), height = look.dp(42))
        }, top = look.dp(6))
        add(sign, top = look.dp(10), height = look.dp(380))
        add(update, top = look.dp(14))
        add(rideBlock)
        add(parkingBlock, top = look.dp(26))
        add(batteryBlock, top = look.dp(20))
        add(ridesHeading, top = look.dp(26))
        setPadding(0, 0, 0, look.dp(8))
    }

    private val space = look.text(16f, look.medium, look.ink2)
    private val exportAll = look.column().apply {
        add(look.rule(), height = look.dp(1))
        add(ExportButton(host, Exports.all(vehicle), R.string.export_all), top = look.dp(20))
        add(space, top = look.dp(10))
    }

    private var rides: List<RideSummary> = emptyList()
    private val adapter = object : BaseAdapter() {
        override fun getCount() = rides.size
        override fun getItem(i: Int) = rides[i]
        override fun getItemId(i: Int) = rides[i].startMs
        override fun hasStableIds() = true
        override fun getView(i: Int, old: View?, parent: ViewGroup): View =
            ((old as? RideRow) ?: RideRow(look, fmt, bicycle)).apply { set(rides[i]) }
    }

    private val list = ListView(look.context).apply {
        id = R.id.rides
        divider = null
        selector = look.pressable(null, look.ink, 14f)
        isVerticalScrollBarEnabled = false
        clipToPadding = false
        overScrollMode = View.OVER_SCROLL_NEVER
        addHeaderView(header, null, false)
        addFooterView(look.column().apply { add(exportAll); add(version, top = look.dp(20)) }, null, false)
        adapter = this@ParkedScreen.adapter
        setOnItemClickListener { _, _, _, id -> if (id > 0) host.open("ride:$id") }
    }
    private val frame = object : android.widget.FrameLayout(look.context) {
        override fun onMeasure(w: Int, h: Int) {
            val width = View.MeasureSpec.getSize(w) - paddingLeft - paddingRight
            val side = maxOf(look.dp(20), (width - look.dp(600)) / 2)
            if (list.paddingLeft != side) list.setPadding(side, 0, side, list.paddingBottom)
            // Everything down to "Record everything" belongs on the first page: the sign gets the room the rest leaves.
            val first = View.MeasureSpec.getSize(h) - paddingTop - list.paddingBottom + look.dp(8)
            val rest = (0..header.indexOfChild(rideBlock)).map(header::getChildAt).filter { it.visibility != View.GONE }.sumOf { v ->
                if (v !== sign) v.measure(View.MeasureSpec.makeMeasureSpec((width - side * 2).coerceAtLeast(0), View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
                (v.layoutParams as LinearLayout.LayoutParams).topMargin + if (v === sign) 0 else v.measuredHeight
            }
            val tall = (first - rest).coerceIn(look.dp(240f * look.textScale).toInt(), look.dp(440))
            // Before there is a battery the sign is the whole screen.
            val alone = rideBlock.visibility == View.GONE && rides.isEmpty()
            sign.minimumHeight = if (alone) View.MeasureSpec.getSize(h) - paddingTop - list.paddingBottom - look.dp(16)
                                 else tall
            words.minimumHeight = sign.minimumHeight - sign.paddingTop - sign.paddingBottom
            sign.layoutParams.height = if (words.visibility == View.VISIBLE) -2 else sign.minimumHeight
            if (bicycle) { sign.minimumHeight = look.dp(250); cycled.minimumHeight = sign.minimumHeight - sign.paddingTop - sign.paddingBottom; sign.layoutParams.height = -2 }
            super.onMeasure(w, h)
        }
    }.apply { addView(list, -1, -1) }
    override val view: View get() = frame

    override fun insets(bars: Insets, keyboard: Int) {
        frame.setPadding(bars.left, bars.top, bars.right, 0)
        list.setPadding(list.paddingLeft, 0, list.paddingRight, bars.bottom + look.dp(20))
    }

    var scroll: Parcelable?
        get() = list.onSaveInstanceState()
        set(value) { if (value != null) list.onRestoreInstanceState(value) }

    fun loadRides() {
        rides = host.controller.rides().filter { it.startMs !in host.hiddenRides }
        if (bicycle) {
            firstRide.show(rides.isEmpty()); totalRow.show(rides.isNotEmpty()); totalLine.show(rides.isNotEmpty())
            total.put(rides.sumOf { it.km.toDouble() }.toFloat().let { if (it < 99.95f) fmt.one(it) else fmt.whole(it) })
            totalLine.put(look.context.resources.getQuantityString(R.plurals.ride_count, rides.size, rides.size) + "  ·  " +
                look.str(R.string.cycled_climbed, fmt.whole(rides.sumOf { it.climbM.toDouble() }.toFloat())))
        }
        ridesHeading.show(rides.isNotEmpty()); exportAll.show(rides.isNotEmpty())
        val bytes = host.controller.recordingsBytes()
        space.show(bytes > 0)
        if (bytes > 0) space.put(look.str(R.string.recordings_take, android.text.format.Formatter.formatShortFileSize(look.context, bytes)))
        adapter.notifyDataSetChanged()
        loadParking()
    }

    private fun loadParking() {
        parking = host.controller.parking
        parkingBlock.show(parking != null)
        val at = parking ?: return
        val map = map ?: RoadMap(look, ColorScale.of(vehicle), still = true).also {
            map = it
            it.contentDescription = look.str(R.string.map_open)
            it.isFocusable = true
            it.accessibilityDelegate = AsButton
            it.setOnClickListener { host.open("map") }
            parkingBlock.addView(it, 3, LinearLayout.LayoutParams(-1, look.dp(220)).apply { topMargin = look.dp(12) })
            if (running) it.start()
        }
        val road = roadTo(at, host)?.trace.orEmpty()
        parkedPlace.set(at)
        map.set(road, at)
        map.lookAt(road.map { it.lat to it.lon } + (at.lat to at.lon))
        showParking()
    }

    private fun showParking() {
        val at = parking ?: return
        val here = host.controller.here
        map?.here(here)
        parkedAt.put(listOfNotNull(fmt.moment(at.timeMs), here?.let { fmt.away(look, it, at) }).joinToString("  ·  "))
    }

    private fun showUpdates() {
        val s = Updates.state
        val ready = s.phase == Updates.Phase.READY || s.phase == Updates.Phase.AVAILABLE || s.phase == Updates.Phase.PAUSED
        update.show(ready)
        if (ready) update.value.put(look.str(R.string.update_available, s.version))
        version.value.put(look.str(R.string.version_value, BuildConfig.VERSION_NAME))
    }

    override fun start() { running = true; loadRides(); map?.start(); Updates.observe(updated); showUpdates() }
    override fun stop() {
        running = false
        map?.stop(); Updates.unobserve(updated)
        list.removeCallbacks(lateNow); waiting = false
    }
    override fun close() { map?.close() }

    /** Offers the report once the battery has kept the rider waiting. */
    private fun watchWait(noAnswer: Boolean) {
        if (noAnswer != waiting) {
            waiting = noAnswer
            list.removeCallbacks(lateNow)
            if (noAnswer) list.postDelayed(lateNow, 15_000) else late = false
        }
        val offer = noAnswer && (late || Exports.state(Exports.REPORT) != null)
        reportUnderNumbers.show(offer); reportUnderWords.show(offer)
    }

    override fun floatFrom(out: Rect) = if (!bicycle && numbers.visibility == View.VISIBLE) floatSource(readout, readout.focusY, out) else null

    override fun show(s: LiveState) {
        showParking()
        record.set(host.controller.recordEverything)
        if (bicycle) { batteryBlock.show(false); return }
        val battery = s.engine.battery
        val sample = s.engine.sample
        val looking = s.link == LinkState.SEARCHING || s.link == LinkState.CONNECTING
        val withNumbers = battery != null && (s.link == LinkState.CONNECTED || looking)
        numbers.show(withNumbers); words.show(!withNumbers)
        if (withNumbers) {
            readout.set(Reading(look, fmt, s))
            showLine(s, looking)
        } else when (s.link) {
            LinkState.NONE_CHOSEN -> say(R.string.first_title, R.string.first_body, R.string.first_button) { host.findBattery() }
            LinkState.BLUETOOTH_OFF -> say(R.string.bt_off_title, R.string.bt_off_body, R.string.bt_off_button) { host.turnOnBluetooth() }
            LinkState.NO_PERMISSION -> say(R.string.no_nearby_title, R.string.no_nearby_body, R.string.allow) { host.allow("nearby") }
            LinkState.SEARCHING, LinkState.CONNECTING ->
                say(R.string.looking_title, R.string.looking_body, R.string.choose_another, Look.Kind.PLAIN) { host.findBattery() }
            LinkState.NEEDS_PASSWORD -> say(R.string.password_title, R.string.password_body, R.string.password_button) { host.open("password") }
            LinkState.CONNECTED -> say(R.string.reading_title, 0, 0) {}
        }

        watchWait(looking || s.link == LinkState.NEEDS_PASSWORD || s.link == LinkState.CONNECTED && battery == null)
        figure.show(s.link == LinkState.NONE_CHOSEN)
        rideBlock.show(s.link != LinkState.NONE_CHOSEN)
        val by = s.engine.rangeByPeople
        one.set(s.engine.people != 2, by?.getOrNull(0)?.let { look.str(R.string.km_value, fmt.range(it.km)) })
        two.set(s.engine.people == 2, by?.getOrNull(1)?.let { look.str(R.string.km_value, fmt.range(it.km)) })

        batteryBlock.show(battery != null)
        if (battery == null) return
        capacity.put(fmt.one(battery.capacityAh))
        label.show(battery.nominalAh != null)
        battery.nominalAh?.let { label.put(look.str(R.string.label_says, fmt.ah(it))) }
        learning.show(battery.learned < 0.8f)
        fullRange.show(s.engine.fullRangeKm != null)
        s.engine.fullRangeKm?.let { fullRange.value.put(look.str(R.string.km_value, fmt.range(it))) }
        weakest.value.put(look.str(R.string.weakest_value, battery.weakestCell + 1, fmt.fixed(kotlin.math.abs(battery.weakestCellLagV), 3)))
        voltage.show(s.volts != null)
        s.volts?.let { voltage.value.put(look.str(R.string.volts_value, fmt.fixed(it.pack, 1))) }
        cellVoltage.show(s.volts?.cell != null)
        s.volts?.cell?.let { cellVoltage.value.put(look.str(R.string.volts_value, fmt.fixed(it, 2))) }
        val hottest = sample?.temperaturesC?.maxOrNull()
        temperature.show(hottest != null)
        hottest?.let { temperature.value.put(look.str(R.string.celsius, fmt.whole(it))) }
    }

    private fun showLine(s: LiveState, looking: Boolean) {
        val sample = s.engine.sample
        val cut = !looking && Words.hasCutOff(sample)
        val problem = sample?.problem.takeIf { !looking }
        alert.show(cut || problem != null)
        quiet.show(!cut && problem == null)
        if (cut || problem != null) {
            alert.background = look.shape(14f, if (cut) look.stop else look.warn)
            alertTitle.show(cut)
            alertTitle.setText(R.string.cut_off)
            alertText.setText(if (cut) Words.cutReason(problem) else Words.warning(problem!!))
            return
        }
        val ant = sample?.let { fmt.percent(it.bmsPercent.toFloat()) }
        quiet.put(when {
            looking && sample != null -> look.str(R.string.last_seen_looking, fmt.clock(sample.timeMs))
            looking -> look.str(R.string.looking_body)
            sample == null -> ""
            sample.charging && sample.currentA < 0 -> {
                val watts = fmt.whole(-sample.currentA * sample.packV)
                look.str(R.string.charging_and_ant, watts, ant!!)
            }
            else -> look.str(R.string.ant_shows, ant!!)
        })
    }

    private var said = 0
    private fun say(title: Int, body: Int, button: Int, kind: Look.Kind = Look.Kind.MAIN, action: () -> Unit) {
        wordsAction = action
        if (said == title) return
        said = title
        wordsTitle.setText(title)
        wordsBody.show(body != 0); if (body != 0) wordsBody.setText(body)
        wordsButton.show(button != 0)
        if (button != 0) { wordsButton.setText(button); look.dress(wordsButton, kind) }
    }
}

/** One finished ride in the list. */
class RideRow(private val look: Look, private val fmt: Fmt, private val bicycle: Boolean) : LinearLayout(look.context) {
    private val whenText = look.text(18f, look.semibold)
    private val details = look.text(16f, look.medium, look.ink2)
    private val km = look.text(26f, look.bold)
    private val unit = look.text(15f, look.medium, look.ink2).apply { setText(R.string.unit_km) }

    init {
        orientation = VERTICAL
        add(look.rule(), height = look.dp(1))
        add(look.row().apply {
            setPadding(0, look.dp(12), 0, look.dp(12))
            minimumHeight = look.dp(68)
            add(look.column().apply { add(whenText); add(details, top = look.dp(4)) }, width = 0, weight = 1f)
            add(LinearLayout(look.context).apply {
                add(km, width = -2); add(unit, width = -2, start = look.dp(4))
            }, width = -2, start = look.dp(12))
        })
    }

    fun set(r: RideSummary) {
        whenText.put(fmt.moment(r.startMs))
        details.put(listOfNotNull(
            if (bicycle) fmt.duration(r.movingSeconds).run { "$first $second" } else look.str(if (r.people == 2) R.string.two_people else R.string.one_person),
            r.whPerKm?.let { look.str(R.string.wh_km_value, fmt.one(it)) },
            look.str(R.string.climb_value, fmt.whole(r.climbM)),
        ).joinToString("  ·  "))
        km.put(fmt.one(r.km))
    }
}
