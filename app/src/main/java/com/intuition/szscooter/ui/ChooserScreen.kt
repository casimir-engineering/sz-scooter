package com.intuition.szscooter.ui

import android.widget.LinearLayout
import com.intuition.szscooter.BmsScanner
import com.intuition.szscooter.FoundBattery
import com.intuition.szscooter.LinkState
import com.intuition.szscooter.LiveState
import com.intuition.szscooter.R

/** Pick your battery out of what is nearby: batteries first, everything else under its own heading. */
class ChooserScreen(host: Host) : PageScreen(host) {
    private val hint = look.text(17f, look.medium, look.ink2).apply { setText(R.string.choose_hint) }
    private val empty = look.text(20f, look.semibold).apply { setText(R.string.choose_empty) }
    private val batteries = look.column()
    private val othersHeading = heading(R.string.choose_others)
    private val others = look.column()
    private val btOff = look.button(R.string.bt_off_button) { host.turnOnBluetooth() }
    private val report = look.column().apply {
        add(look.text(17f, look.medium, look.ink2).apply { setText(R.string.report_hint) })
        add(ExportButton(host, Exports.REPORT, R.string.export_report, quiet = true), top = look.dp(4))
    }
    /** Batteries show up within seconds; only after that is something wrong. */
    private var late = false
    private val lateNow = Runnable { late = true; arrange() }
    private val rows = LinkedHashMap<String, Row>()
    private var scanner: BmsScanner? = null
    private var up = false
    private var blueOff = false

    init {
        title.setText(R.string.choose_title)
        body.add(hint)
        body.add(btOff, top = look.dp(20))
        body.add(empty, top = look.dp(28))
        body.add(batteries, top = look.dp(18))
        body.add(othersHeading, top = look.dp(26))
        body.add(others, top = look.dp(10))
        body.add(report, top = look.dp(32))
        arrange()
    }

    override fun start() { up = true; scan(); if (!late) view.postDelayed(lateNow, 10_000) }
    override fun stop() { up = false; view.removeCallbacks(lateNow); scanner?.stop(); scanner = null }

    private fun scan() {
        val wanted = up && !blueOff
        if (wanted == (scanner != null)) return
        if (wanted) scanner = host.scanner().also { it.start(::found) }
        else { scanner?.stop(); scanner = null }
    }

    override fun show(s: LiveState) {
        blueOff = s.link == LinkState.BLUETOOTH_OFF
        arrange(); scan()
    }

    private fun arrange() {
        btOff.show(blueOff)
        empty.show(!blueOff && rows.isEmpty())
        report.show(Exports.state(Exports.REPORT) != null || late && !blueOff && batteries.childCount == 0)
        othersHeading.show(others.childCount > 0)
    }

    /** New ones are added at the end and nothing changes place, so a row never slips from under the finger. */
    private fun found(list: List<FoundBattery>) {
        for (b in list) {
            val row = rows[b.address]
            if (row != null && row.battery.looksLikeAnt == b.looksLikeAnt) { row.set(b); continue }
            row?.let { (it.parent as LinearLayout).removeView(it) }
            val fresh = Row(b)
            rows[b.address] = fresh
            (if (b.looksLikeAnt) batteries else others).add(fresh)
        }
        arrange()
    }

    private inner class Row(var battery: FoundBattery) : LinearLayout(look.context) {
        private val name = look.text(if (battery.looksLikeAnt) 24f else 18f, look.semibold)
        private val address = look.text(15f, look.medium, look.ink2)
        private val signal = SignalView(look)

        init {
            orientation = HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            minimumHeight = look.dp(if (battery.looksLikeAnt) 84 else 64)
            if (battery.looksLikeAnt) {
                background = look.pressable(look.shape(14f, null, look.line), look.ink)
                setPadding(look.dp(18), look.dp(12), look.dp(18), look.dp(12))
            } else {
                background = look.pressable(null, look.ink)
                setPadding(look.dp(18), look.dp(6), look.dp(18), look.dp(6))
            }
            add(look.column().apply { add(name); add(address, top = look.dp(3)) }, width = 0, weight = 1f)
            add(signal, width = -2, start = look.dp(12))
            isFocusable = true
            accessibilityDelegate = AsButton
            setOnClickListener { host.controller.chooseBattery(battery); host.home() }
            set(battery)
        }

        fun set(b: FoundBattery) {
            battery = b
            name.put(b.name.ifBlank { look.str(R.string.unnamed) })
            // Two batteries can carry the same name; the end of the address tells them apart.
            address.put(b.address.takeLast(5))
            signal.set(if (b.rssi > -65) 3 else if (b.rssi > -82) 2 else 1)
        }
    }

    private fun LinearLayout.add(row: Row) = add(row as android.view.View, top = if (childCount > 0 && row.battery.looksLikeAnt) look.dp(10) else 0)
}
