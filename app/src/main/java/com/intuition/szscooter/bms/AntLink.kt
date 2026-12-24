package com.intuition.szscooter.bms

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.intuition.szscooter.BmsLink
import com.intuition.szscooter.BuildConfig
import com.intuition.szscooter.LinkState
import com.intuition.szscooter.core.ant.AntProtocol
import com.intuition.szscooter.core.ant.AntSession
import com.intuition.szscooter.core.ant.CurrentSign
import com.intuition.szscooter.core.record.PasswordMask

/** Keeps the talk with one battery going: connects, asks once a second, and starts over whenever it goes quiet. */
class AntLink(private val context: Context) : BmsLink {
    override var listener: BmsLink.Listener? = null
    override var state = LinkState.NONE_CHOSEN
        private set

    private val handler = Handler(Looper.getMainLooper())
    private val memory = context.getSharedPreferences("bms", Context.MODE_PRIVATE)

    private var address: String? = null
    private var password: String? = null
    private var simulated = false
    private var transport: Transport? = null
    private var session: AntSession? = null
    private var sign = CurrentSign()
    private var savedSign = ""

    /** Attempts in a row that never got as far as a connection. */
    private var failures = 0
    /** Time spent connected without a word from the battery, over all connections since its last reading. */
    private var silentBeforeMs = 0L
    private var receiving = false
    /** Connections made since [start], and how many more pieces of this one go into the log. */
    private var connections = 0
    private var piecesToLog = 0
    private val mask = PasswordMask()
    /** The way of writing that is being tried on a silent board, or that the board last answered to. */
    private var confirmed = false
    private var firstWay = false
    /** When the last connection was closed: some phones fail with status 133 when the next one follows at once. */
    private var closedAtMs = -PAUSE_MS

    private val watch = BoardWatch(context, handler, ::note) { (transport as? BleTransport)?.seen(it) }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            if (address == null || simulated) return
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                BluetoothAdapter.STATE_ON -> {
                    note("Bluetooth on")
                    if (transport == null) {
                        failures = 0
                        attempt()
                    }
                }
                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> {
                    if (state != LinkState.BLUETOOTH_OFF) note("Bluetooth off")
                    drop()
                    watch.stop()
                    enter(LinkState.BLUETOOTH_OFF)
                }
            }
        }
    }

    override fun start(address: String, password: String?) {
        val word = password?.takeIf { it.isNotEmpty() }
        if (address == this.address) {
            if (word != this.password) {
                this.password = word
                silentBeforeMs = 0
                if (word != null && state == LinkState.NEEDS_PASSWORD) enter(LinkState.CONNECTING)
                val open = session
                if (open != null && word != null) {
                    open.logIn(SystemClock.elapsedRealtime(), word)
                    pump()
                    return
                }
            }
            // Called again after a permission was granted, for instance.
            if (transport == null) attempt()
            return
        }
        stop()
        this.address = address
        this.password = word
        note("start, battery ..${address.takeLast(5)}, password ${if (word == null) "none" else "set"}")
        simulated = BmsDebug.owns(address)
        savedSign = memory.getString("sign:$address", null).orEmpty()
        sign = CurrentSign(savedSign)
        failures = 0
        connections = 0
        confirmed = memory.getBoolean("confirmed:$address", false)
        silentBeforeMs = 0
        if (!simulated) {
            context.registerReceiver(receiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))
            receiving = true
        }
        attempt()
    }

    override fun stop() {
        if (address != null) note("stop")
        address = null
        watch.stop()
        if (receiving) {
            receiving = false
            context.unregisterReceiver(receiver)
        }
        drop()
        enter(LinkState.NONE_CHOSEN)
    }

    private val attemptLater = Runnable { attempt() }
    private val pumpLater = Runnable { pump() }

    private fun attempt() {
        val address = address ?: return
        drop()
        if (!simulated) {
            if (!Bluetooth.mayConnect(context)) {
                enter(LinkState.NO_PERMISSION)
                // Nothing announces a granted permission.
                handler.postDelayed(attemptLater, 2_000)
                return
            }
            if (!Bluetooth.isOn(context)) {
                enter(LinkState.BLUETOOTH_OFF)
                return
            }
        }
        val rest = closedAtMs + PAUSE_MS - SystemClock.elapsedRealtime()
        if (rest > 0) {
            trying()
            if (this.address == address && transport == null) handler.postDelayed(attemptLater, rest)
            return
        }
        trying()
        // Listeners may call stop() or start() from the state change.
        if (this.address != address || transport != null) return
        val made = BmsDebug.transport(address) ?: overBluetooth(address) ?: return
        transport = made
        made.open(object : Transport.Callbacks {
            override fun onReady(name: String?) {
                if (transport === made) ready(address, name)
            }

            override fun onBytes(bytes: ByteArray) {
                if (transport !== made) return
                raw(false, bytes)
                if (transport !== made) return
                session?.onBytes(SystemClock.elapsedRealtime(), System.currentTimeMillis(), bytes)
                if (transport === made) pump()
            }

            override fun onNote(note: String) = this@AntLink.note(note)

            override fun onClosed(why: Transport.Why) {
                if (transport !== made) return
                if (session == null) failures++
                drop()
                if (why == Transport.Why.NO_PERMISSION && !Bluetooth.mayConnect(context)) attempt() else retry()
            }
        })
    }

    /** Scans for the battery and tries to connect to it at the same time; whichever gets there first. */
    private fun overBluetooth(address: String): Transport? {
        watch.start(address, memory.getString("name:$address", null))
        val seen = watch.recent
        val device = seen ?: remembered(address) ?: return null
        // One direct try, then wait for the battery to come into reach.
        return BleTransport(context, handler, device, patient = seen == null && failures >= 1)
    }

    private fun remembered(address: String): BluetoothDevice? = try {
        val adapter = Bluetooth.adapter(context)
        val type = memory.getInt("type:$address", -1)
        if (Build.VERSION.SDK_INT >= 33 && type >= 0) adapter?.getRemoteLeDevice(address, type)
        else adapter?.getRemoteDevice(address)
    } catch (e: IllegalArgumentException) {
        note("no such address")
        null
    }

    private fun trying() {
        // The question for the password stays up through a short reconnection.
        if (state == LinkState.NEEDS_PASSWORD && failures == 0) return
        enter(if (failures >= 1) LinkState.SEARCHING else LinkState.CONNECTING)
    }

    private fun retry() {
        val wait = when (failures) {
            0, 1, 2 -> 500L
            3 -> 1_000L
            4 -> 2_000L
            else -> 5_000L
        }
        note("retry in $wait ms, $failures failed")
        trying()
        if (address == null || transport != null) return
        handler.removeCallbacks(attemptLater)
        handler.postDelayed(attemptLater, wait)
    }

    private fun ready(address: String, name: String?) {
        failures = 0
        rememberDevice(address, name)
        watch.stop()
        trying()
        if (this.address != address) return
        // Every word of the first connections, so that one try is enough to see why a battery does not answer.
        piecesToLog = if (++connections <= 5) 150 else 30
        firstWay = confirmed
        val remembered = memory.getString("protocol:$address", null)?.let { saved ->
            AntProtocol.entries.firstOrNull { it.name == saved }
        }
        session = AntSession(
            openedAtMs = SystemClock.elapsedRealtime(),
            first = remembered ?: AntProtocol.byName(name),
            password = password,
            sign = sign,
            onSample = { sample ->
                if (this.address == address) {
                    silentBeforeMs = 0
                    remember(address)
                    enter(LinkState.CONNECTED)
                    if (this.address == address) listener?.onSample(sample)
                }
            },
            onSettings = { if (this.address == address) listener?.onSettings(it) },
            onNote = ::note,
        )
        pump()
    }

    /** Sends what is due and comes back when the next thing is. */
    private fun pump() {
        handler.removeCallbacks(pumpLater)
        val session = session ?: return
        val link = transport ?: return
        val now = SystemClock.elapsedRealtime()
        val silent = session.silentMs(now)
        if (session.lastSampleAtMs != null) {
            if (silent > QUIET_MS) {
                note("silent for $silent ms, starting over")
                drop()
                retry()
                return
            }
        } else if (isPastPatience(silent) && state != LinkState.NEEDS_PASSWORD) {
            // A battery that has answered before more likely has a stuck connection than a new password.
            if (silentBeforeMs < NO_ANSWER_MS && memory.contains("protocol:${address}")) {
                note("connected but silent for $silent ms, starting over")
                drop()
                retry()
                return
            }
            note("connected but silent for $silent ms, asking for the password")
            enter(LinkState.NEEDS_PASSWORD)
            if (this.session !== session) return
        }
        if (session.lastSampleAtMs == null && (silent / WRITE_WAY_MS % 2 == 1L) != (confirmed != firstWay)) {
            confirmed = !confirmed
            note(if (confirmed) "asking for a confirmation of what is sent" else "sending without confirmation")
        }
        (link as? BleTransport)?.confirmed = confirmed
        session.next(now)?.let { if (link.send(it)) raw(true, it.shown) }
        // Sending can end the connection.
        if (this.session === session) {
            handler.postDelayed(pumpLater, (session.nextAtMs - SystemClock.elapsedRealtime()).coerceIn(10, 1_500))
        }
    }

    private fun isPastPatience(silentMs: Long): Boolean {
        // Some boards hang up on anyone without the password, so shorter silences add up.
        val known = memory.contains("protocol:$address")
        return if (known) silentMs > NO_ANSWER_MS else silentMs + silentBeforeMs > NO_ANSWER_MS
    }

    private fun rememberDevice(address: String, name: String?) {
        if (simulated) return
        val edit = memory.edit()
        if (!name.isNullOrEmpty()) edit.putString("name:$address", name)
        // Older phones do not tell; there the scan makes up for it each time.
        val type = if (Build.VERSION.SDK_INT >= 35) watch.last?.addressType else null
        if (type == BluetoothDevice.ADDRESS_TYPE_PUBLIC || type == BluetoothDevice.ADDRESS_TYPE_RANDOM) {
            note(if (type == BluetoothDevice.ADDRESS_TYPE_RANDOM) "random address" else "public address")
            edit.putInt("type:$address", type)
        }
        edit.apply()
    }

    private fun remember(address: String) {
        val protocol = session?.protocol?.name ?: return
        if (memory.getString("protocol:$address", null) != protocol) {
            memory.edit().putString("protocol:$address", protocol).apply()
        }
        if (confirmed != memory.getBoolean("confirmed:$address", false)) {
            memory.edit().putBoolean("confirmed:$address", confirmed).apply()
        }
        val votes = sign.save()
        if (votes != savedSign) {
            savedSign = votes
            memory.edit().putString("sign:$address", votes).apply()
        }
    }

    /** Ends the connection and everything that is waiting, without saying anything. */
    private fun drop() {
        handler.removeCallbacks(attemptLater)
        handler.removeCallbacks(pumpLater)
        session?.let { if (it.lastSampleAtMs == null) silentBeforeMs += it.silentMs(SystemClock.elapsedRealtime()) }
        session = null
        val old = transport
        transport = null
        if (old != null && !simulated) closedAtMs = SystemClock.elapsedRealtime()
        old?.close()
    }

    private fun raw(sent: Boolean, bytes: ByteArray) {
        if (BuildConfig.DEBUG) {
            Log.v("SzScooterLink", (if (sent) "> " else "< ") + bytes.joinToString("") { "%02x".format(it) })
        }
        if (piecesToLog > 0) {
            piecesToLog--
            val shown = if (sent) bytes else mask.hide(bytes)
            note((if (sent) "> " else "< ") + shown.joinToString("") { "%02x".format(it) })
        }
        listener?.onRaw(sent, bytes)
    }

    private fun note(note: String) {
        if (BuildConfig.DEBUG) Log.d("SzScooterLink", note)
        listener?.onNote(note)
    }

    private fun enter(next: LinkState) {
        if (state == next) return
        state = next
        note("now $next")
        listener?.onState(next)
    }

    private companion object {
        const val QUIET_MS = 8_000L
        const val NO_ANSWER_MS = 14_000L
        /** Long enough to try both protocols twice. */
        const val WRITE_WAY_MS = 6_500L
        const val PAUSE_MS = 400L
    }
}
