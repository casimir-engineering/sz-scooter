package com.intuition.szscooter.ui

import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.intuition.szscooter.LinkState
import com.intuition.szscooter.LiveState
import com.intuition.szscooter.R
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** A text box whose content is kept as a draft from the first keystroke until it is saved. */
fun Host.field(key: String, inputType: Int, changed: (String) -> Unit) = EditText(look.context).apply {
    id = R.id.field
    typeface = look.semibold; fontFeatureSettings = "tnum"
    textSize = 22f
    setTextColor(look.ink); setHintTextColor(look.ink2)
    background = look.shape(14f, look.panel, look.line)
    setPadding(look.dp(14), look.dp(12), look.dp(14), look.dp(12))
    minHeight = look.dp(56)
    this.inputType = inputType
    typeface = look.semibold
    setSingleLine()
    isSaveEnabled = false
    imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_FULLSCREEN
    drafts.getString(key)?.let { setText(it); setSelection(it.length) }
    addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun afterTextChanged(s: Editable) { drafts.putString(key, s.toString()); changed(s.toString()) }
    })
}

fun View.hideKeyboard() {
    context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(windowToken, 0)
    clearFocus()
}

/** Everything about the battery: what it really holds, its cells, its health, and which one it is. */
class BatteryScreen(host: Host) : PageScreen(host) {
    private val capacity = look.text(76f, look.bold)
    private val capacityBar = CapacityBar(look)
    private val label = look.text(18f, look.medium, look.ink2)
    private val meaning = look.text(18f, look.semibold)
    private val learning = look.text(16f, look.medium, look.ink2).apply { setText(R.string.learning) }
    private val cells = CellsView(look, fmt)
    private val cellsText = look.text(16f, look.medium, look.ink2)
    private val cellsBlock = look.column()
    private val pack = Stat(look, R.string.volts_pack, 32f)
    private val cell = Stat(look, R.string.volts_cell, 32f)
    private val lowest = Stat(look, R.string.volts_lowest, 32f)
    private val readAt = look.text(16f, look.medium, look.ink2)
    private val voltage = look.column().apply {
        add(LinearLayout(look.context).apply {
            listOf(pack, cell, lowest).forEachIndexed { i, v -> add(v, width = 0, weight = 1f, start = if (i == 0) 0 else look.dp(14)) }
        })
        add(readAt, top = look.dp(10))
        add(View(look.context), height = look.dp(26))
    }
    private val health = look.text(16f, look.medium, look.ink2)
    private val fullRange: FactRow
    private val used: FactRow
    private val temperature: FactRow
    private val electronics: FactRow
    private val resistance: FactRow
    private val name: FactRow
    private val save: TextView
    private val field: EditText
    private var nominal: Float? = null
    private var setting = false
    private val forget: TextView
    /** Everything that needs a reading of the battery. */
    private val measured: List<View>
    private var known: Boolean? = null
    private var sure = false
    private val calm = Runnable { sure = false; dressForget() }

    init {
        title.setText(R.string.your_battery)
        // Known from the last reading, also while the battery is out of reach.
        body.add(voltage, top = look.dp(8))
        body.add(LinearLayout(look.context).apply {
            add(capacity, width = -2)
            add(look.text(28f, look.medium, look.ink2).apply { setText(R.string.unit_ah) }, width = -2, start = look.dp(8))
            add(label, width = 0, weight = 1f, start = look.dp(12))
            label.gravity = Gravity.END
        })
        body.add(capacityBar, top = look.dp(14))
        body.add(meaning, top = look.dp(16))
        body.add(learning, top = look.dp(6))
        body.add(View(look.context), height = look.dp(18))
        fullRange = fact(R.string.full_charge)
        used = fact(R.string.full_charges)

        cellsBlock.add(heading(R.string.cells))
        cellsBlock.add(cells, top = look.dp(10))
        cellsBlock.add(cellsText, top = look.dp(12))
        body.add(cellsBlock, top = look.dp(30))

        body.add(heading(R.string.health), top = look.dp(32))
        body.add(health, top = look.dp(8))
        body.add(View(look.context), height = look.dp(14))
        resistance = fact(R.string.resistance)

        body.add(heading(R.string.temperature), top = look.dp(24))
        body.add(View(look.context), height = look.dp(10))
        temperature = fact(R.string.temp_battery)
        electronics = fact(R.string.temp_electronics)

        measured = (0 until body.childCount).map(body::getChildAt) - voltage
        body.add(heading(R.string.this_battery), top = look.dp(24))
        body.add(View(look.context), height = look.dp(10))
        name = fact(R.string.this_battery)
        save = look.button(R.string.save) { saveLabel() }.apply { minHeight = look.dp(56); show(false) }
        field = host.field("label", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL) { if (!setting) showSave() }
        field.contentDescription = look.str(R.string.on_label)
        field.gravity = Gravity.END or Gravity.CENTER_VERTICAL
        field.setOnEditorActionListener { _, _, _ -> saveLabel(); true }
        body.add(look.column().apply {
            add(look.rule(), height = look.dp(1))
            add(look.row().apply {
                add(look.text(17f, look.medium, look.ink2).apply { setText(R.string.on_label) }, width = 0, weight = 1f)
                add(field, width = look.dp(104))
                add(look.text(18f, look.medium, look.ink2).apply { setText(R.string.unit_ah) }, width = -2, start = look.dp(8))
                add(save, width = -2, start = look.dp(12))
            }, top = look.dp(8))
            add(View(look.context), height = look.dp(8))
        })
        fact(R.string.password) { host.open("password") }
        fact(R.string.choose_another) { host.findBattery() }
        forget = look.button(R.string.forget, Look.Kind.PLAIN) { forgetTapped() }
        body.add(forget, top = look.dp(18))
    }

    private fun typed() = field.text.toString().replace(',', '.').toFloatOrNull()?.takeIf { it in 1f..500f }
    private fun showSave() { val t = typed(); save.show(t != null && t != nominal) }

    private fun saveLabel() {
        val t = typed() ?: return
        host.controller.nominalAh = t
        nominal = t
        host.drafts.remove("label")
        field.hideKeyboard()
        save.show(false)
        show(host.controller.live)
    }

    private fun forgetTapped() {
        forget.removeCallbacks(calm)
        if (sure) { host.drafts.remove("label"); host.controller.forgetBattery(); host.back(); return }
        sure = true; dressForget()
        forget.postDelayed(calm, 3000)
    }
    private fun dressForget() {
        forget.setText(if (sure) R.string.forget_sure else R.string.forget)
        look.dress(forget, if (sure) Look.Kind.MAIN else Look.Kind.PLAIN)
    }
    override fun stop() { forget.removeCallbacks(calm); if (sure) { sure = false; dressForget() } }

    override fun show(s: LiveState) {
        which(s)
        voltage.show(s.volts != null)
        s.volts?.let { v ->
            val unit = look.str(R.string.unit_v)
            pack.set(fmt.fixed(v.pack, 1), unit)
            cell.set(v.cell?.let { fmt.fixed(it, 2) } ?: Reading.DASH, unit)
            lowest.set(v.lowest?.let { fmt.fixed(it, 2) } ?: Reading.DASH, unit)
            readAt.show(s.link != LinkState.CONNECTED)
            readAt.put(look.str(R.string.volts_read, fmt.moment(v.timeMs)))
        }
        val b = s.engine.battery
        if (known != (b != null)) { known = b != null; measured.forEach { it.show(b != null) } }
        if (b == null) return
        val sample = s.engine.sample
        capacity.put(fmt.one(b.capacityAh))
        val label = b.nominalAh?.takeIf { it > 0 }
        this.label.show(label != null)
        capacityBar.show(label != null)
        meaning.show(true)
        if (label != null) {
            this.label.put(look.str(R.string.label_says, fmt.ah(label)))
            capacityBar.set((b.capacityAh / label).coerceAtMost(1f), b.capacityErrorAh / label)
        }
        val share = label?.let { b.capacityAh / it }
        meaning.put(when {
            share == null -> look.str(R.string.capacity_no_label)
            b.learned < 0.15f -> look.str(R.string.capacity_first)
            b.learned < 0.8f -> look.str(R.string.capacity_between,
                fmt.whole(max(b.capacityAh - 2 * b.capacityErrorAh, 0f)), fmt.whole(b.capacityAh + 2 * b.capacityErrorAh))
            share >= 0.95f -> look.str(R.string.capacity_full)
            else -> look.str(R.string.capacity_low, fmt.percent(share * 100))
        })
        learning.show(b.learned < 0.8f)
        fullRange.show(s.engine.fullRangeKm != null)
        s.engine.fullRangeKm?.let { fullRange.value.put(look.str(R.string.km_value, fmt.range(it))) }
        used.show(b.cycles >= 0.1f)
        val turns = fmt.fixed(b.cycles, if (b.cycles < 9.95f) 1 else 0)
        used.value.put(look.context.resources.getQuantityString(R.plurals.charges, if (turns.toFloatOrNull() == 1f) 1 else b.cycles.roundToInt().coerceAtLeast(2), turns))

        cellsBlock.show(!sample?.cellsV.isNullOrEmpty())
        sample?.cellsV?.takeIf { it.isNotEmpty() }?.let { cells.set(it, b.weakestCell) }
        val lag = abs(b.weakestCellLagV)
        cellsText.put(when {
            lag < 0.008f -> look.str(R.string.cells_even)
            lag < 0.06f -> look.str(R.string.cells_weak, b.weakestCell + 1, fmt.fixed(lag, 3))
            else -> look.str(R.string.cells_bad, b.weakestCell + 1, fmt.fixed(lag, 3))
        })

        // What full throttle takes off the voltage, at about 25 A, against the whole pack.
        val sag = b.resistanceOhm * 25f
        val part = sag / (sample?.packV?.takeIf { it > 10 } ?: 60f)
        health.put(look.str(if (part < 0.035f) R.string.health_good else if (part < 0.07f) R.string.health_fair else R.string.health_poor, fmt.fixed(sag, 1)))
        resistance.value.put(look.str(R.string.milliohm, fmt.whole(b.resistanceOhm * 1000)))

        val temps = sample?.temperaturesC.orEmpty()
        temperature.value.put(if (temps.isEmpty()) Reading.DASH else temps.joinToString("  ·  ") { look.str(R.string.celsius, fmt.whole(it)) })
        electronics.show(sample?.mosTemperatureC != null)
        sample?.mosTemperatureC?.let { electronics.value.put(look.str(R.string.celsius, fmt.whole(it))) }
    }

    private fun which(s: LiveState) {
        val label = s.engine.battery?.nominalAh?.takeIf { it > 0 }
        name.show(s.batteryName != null)
        name.value.put(s.batteryName.orEmpty())
        name.label.put(look.str(R.string.battery_name))
        val was = nominal
        nominal = host.controller.nominalAh ?: label
        if (was != nominal && !host.drafts.containsKey("label") && !field.isFocused) {
            setting = true
            field.setText(nominal?.let { fmt.ah(it) }.orEmpty())
            host.drafts.remove("label")
            setting = false
        }
        showSave()
    }
}

/** The battery's own password. */
class PasswordScreen(host: Host) : PageScreen(host) {
    private val save = look.button(R.string.save) { submit() }
    private val field = host.field("password", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD) { save.isEnabled = it.isNotEmpty(); dim() }

    init {
        title.setText(R.string.password)
        body.add(look.text(18f, look.medium, look.ink2).apply { setText(R.string.password_body) })
        field.contentDescription = look.str(R.string.password)
        body.add(field, top = look.dp(18))
        body.add(save, top = look.dp(14))
        field.setOnEditorActionListener { _, _, _ -> submit(); true }
        save.isEnabled = field.text.isNotEmpty(); dim()
    }
    private fun dim() { save.alpha = if (save.isEnabled) 1f else 0.45f }
    private fun submit() {
        val typed = field.text.toString()
        if (typed.isEmpty()) return
        field.hideKeyboard()
        host.controller.setPassword(typed)
        host.drafts.remove("password")
        host.back()
    }
    override fun start() {
        if (field.text.isEmpty()) field.post {
            if (!field.isAttachedToWindow) return@post
            field.requestFocus()
            field.context.getSystemService(InputMethodManager::class.java).showSoftInput(field, 0)
        }
    }
    override fun stop() = field.hideKeyboard()
}
