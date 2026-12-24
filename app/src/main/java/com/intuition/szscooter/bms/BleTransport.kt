package com.intuition.szscooter.bms

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.SystemClock
import com.intuition.szscooter.core.ant.AntRequest
import java.util.UUID

/**
 * One Bluetooth LE connection. A direct one gives up after a few seconds; a [patient] one waits for the battery to
 * come into reach. Either goes over to the battery as found by a scan ([seen]) when it gets nowhere by itself.
 *
 * It does what the ANT app does in captures: subscribe, then write without response, in pieces of at most 20 bytes,
 * and never ask for a larger MTU.
 */
@SuppressLint("MissingPermission") // Checked before opening; a permission taken away later ends in guard().
class BleTransport(
    private val context: Context,
    private val handler: Handler,
    private val device: BluetoothDevice,
    private val patient: Boolean,
) : Transport {
    private var callbacks: Transport.Callbacks? = null
    private var gatt: BluetoothGatt? = null
    private var characteristic: BluetoothGattCharacteristic? = null
    private var seen: BluetoothDevice? = null
    private var connected = false
    private var discovering = false
    private var searchedAgain = false
    private var ready = false
    /** Where requests go: the same characteristic as a rule, its neighbour on boards that only speak through it. */
    private var writer: BluetoothGattCharacteristic? = null
    /** Asks the board to confirm each piece, for one that ignores the ones sent without. */
    var confirmed = false

    /** Pieces of the request being sent; one write at a time. */
    private val pieces = ArrayDeque<ByteArray>()
    private var writing = false
    private var writingSinceMs = 0L
    private var busyTries = 0

    private val giveUp = Runnable {
        note(if (connected) "setting up took too long" else "no connection")
        end()
    }
    private val discoverAnyway = Runnable { discover() }
    private val writeAgain = Runnable { writeNext() }

    override fun open(callbacks: Transport.Callbacks) {
        this.callbacks = callbacks
        guard {
            connect(device, patient)
            timeout(if (patient) PATIENT_MS else DIRECT_MS)
        }
    }

    private fun connect(device: BluetoothDevice, whenever: Boolean) {
        note(if (whenever) "waiting for it to come into reach" else "connecting")
        gatt = device.connectGatt(
            context, whenever, gattCallback, BluetoothDevice.TRANSPORT_LE, BluetoothDevice.PHY_LE_1M_MASK, handler,
        )
        if (gatt == null) {
            note("connectGatt gave nothing")
            end()
        }
    }

    /** The battery is near, as this device. The connection under way gets a moment to make it by itself. */
    fun seen(device: BluetoothDevice) {
        if (connected || seen != null || callbacks == null) return
        seen = device
        handler.postDelayed(goOver, if (patient) 0 else GRACE_MS)
    }

    private val goOver = Runnable {
        if (connected || callbacks == null) return@Runnable
        note("starting over with the battery as seen")
        val old = gatt
        gatt = null
        quietly { old?.disconnect() }
        quietly { old?.close() }
        // Some phones fail with status 133 when a connection follows a closed one at once.
        handler.postDelayed(connectSeen, PAUSE_MS)
        timeout(DIRECT_MS)
    }

    private val connectSeen = Runnable {
        val device = seen
        if (device != null && callbacks != null) guard { connect(device, false) }
    }

    override fun send(request: AntRequest): Boolean {
        if (!ready) return false
        // A reply can overtake the word that its request was sent, so a write still open is normal, but not for long.
        if (writing && SystemClock.elapsedRealtime() - writingSinceMs > STUCK_MS) {
            note("a write got stuck")
            end()
            return false
        }
        val bytes = request.bytes
        for (from in bytes.indices step PIECE) pieces += bytes.copyOfRange(from, minOf(from + PIECE, bytes.size))
        if (!writing) {
            busyTries = 0
            handler.removeCallbacks(writeAgain)
            writeNext()
        }
        return callbacks != null
    }

    private fun writeNext(): Unit = guard {
        val gatt = gatt ?: return@guard
        val target = writer ?: return@guard
        val piece = pieces.firstOrNull() ?: return@guard
        val quick = target.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0
        val sure = target.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0
        val type = if (quick && !(confirmed && sure)) {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        }
        val accepted = if (Build.VERSION.SDK_INT >= 33) {
            gatt.writeCharacteristic(target, piece, type) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            run {
                target.writeType = type
                target.value = piece
                gatt.writeCharacteristic(target)
            }
        }
        if (accepted) {
            writing = true
            writingSinceMs = SystemClock.elapsedRealtime()
            busyTries = 0
            pieces.removeFirst()
        } else if (++busyTries <= 10) {
            handler.postDelayed(writeAgain, 60)
        } else {
            note("writes refused")
            end()
        }
    }

    override fun close() {
        callbacks = null
        release()
    }

    /** Closes from this side and reports it. */
    private fun end(why: Transport.Why = Transport.Why.LOST) {
        val told = callbacks ?: return
        callbacks = null
        release()
        // Never from inside open() or send(): the owner is still busy there.
        handler.post { told.onClosed(why) }
    }

    private fun release() {
        ready = false
        handler.removeCallbacks(giveUp)
        handler.removeCallbacks(discoverAnyway)
        handler.removeCallbacks(writeAgain)
        handler.removeCallbacks(goOver)
        handler.removeCallbacks(connectSeen)
        val old = gatt
        gatt = null
        characteristic = null
        writer = null
        if (old != null) {
            quietly { old.disconnect() }
            quietly { old.close() }
        }
    }

    private fun timeout(ms: Long) {
        handler.removeCallbacks(giveUp)
        handler.postDelayed(giveUp, ms)
    }

    // ---------- Setting the connection up, one step after the other ----------

    private fun discover(): Unit = guard {
        handler.removeCallbacks(discoverAnyway)
        val gatt = gatt ?: return@guard
        if (discovering) return@guard
        discovering = true
        timeout(SETUP_MS)
        if (!gatt.discoverServices()) end()
    }

    private fun subscribe(gatt: BluetoothGatt): Unit = guard {
        for (service in gatt.services) {
            note("service " + short(service.uuid) + service.characteristics.joinToString("") {
                " %s/%02x".format(short(it.uuid), it.properties)
            })
        }
        val found = gatt.getService(SERVICE)?.getCharacteristic(CHARACTERISTIC)
            ?: gatt.services.flatMap { it.characteristics }.firstOrNull { it.uuid == CHARACTERISTIC }
        if (found == null) {
            note("no FFE1 among them")
            if (searchedAgain) return@guard end()
            searchedAgain = true
            handler.postDelayed(discoverAnyway, 600)
            return@guard
        }
        characteristic = found
        writer = found.takeIf(::writable) ?: found.service.characteristics.firstOrNull(::writable) ?: found
        if (writer !== found) note("writing to ${short(writer!!.uuid)}")
        if (!gatt.setCharacteristicNotification(found, true)) return@guard end()
        val switch = found.getDescriptor(NOTIFY_SWITCH)
        if (switch == null) {
            note("no 2902, listening all the same")
            return@guard finish(gatt)
        }
        val on = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        val accepted = if (Build.VERSION.SDK_INT >= 33) {
            gatt.writeDescriptor(switch, on) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            run {
                switch.value = on
                gatt.writeDescriptor(switch)
            }
        }
        if (!accepted) {
            note("subscribing refused")
            end()
        }
    }

    private fun writable(c: BluetoothGattCharacteristic) = c.properties and
        (BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0

    private fun finish(gatt: BluetoothGatt) {
        if (ready) return
        ready = true
        handler.removeCallbacks(giveUp)
        var name: String? = null
        quietly { name = gatt.device.name }
        callbacks?.onReady(name)
    }

    private val gattCallback = object : BluetoothGattCallback() {
        private fun mine(g: BluetoothGatt) = callbacks != null && g === gatt

        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (!mine(g)) return
            note("${if (newState == BluetoothProfile.STATE_CONNECTED) "connected" else "disconnected"}, status $status")
            // Includes the notorious status 133: always start over with a fresh connection.
            if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) return end()
            if (newState != BluetoothProfile.STATE_CONNECTED || connected) return
            connected = true
            handler.removeCallbacks(goOver)
            handler.removeCallbacks(connectSeen)
            discover()
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            if (!mine(g)) return
            // Not asked for here; another app on the phone may have.
            note("mtu $mtu, status $status")
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (!mine(g)) return
            discovering = false
            if (status != BluetoothGatt.GATT_SUCCESS) {
                note("services, status $status")
                end()
            } else {
                subscribe(g)
            }
        }

        /** The board changed its services, so the characteristic in hand is no longer valid. */
        override fun onServiceChanged(g: BluetoothGatt) {
            if (!mine(g)) return
            note("services changed")
            if (ready) end() else if (!discovering) discover()
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            if (!mine(g) || d.uuid != NOTIFY_SWITCH) return
            note("subscribed, status $status")
            if (status == BluetoothGatt.GATT_SUCCESS) finish(g) else end()
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (!mine(g)) return
            writing = false
            if (status != BluetoothGatt.GATT_SUCCESS) {
                note("write, status $status")
                end()
            } else {
                writeNext()
            }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            if (mine(g) && c.uuid == CHARACTERISTIC) callbacks?.onBytes(value)
        }

        @Deprecated("Called by Android 12")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT >= 33 || !mine(g) || c.uuid != CHARACTERISTIC) return
            @Suppress("DEPRECATION")
            c.value?.let { callbacks?.onBytes(it.copyOf()) }
        }
    }

    private fun note(note: String) {
        callbacks?.onNote(note)
    }

    /** "ffe1" for a Bluetooth SIG style UUID, or the whole of it. */
    private fun short(uuid: UUID) = uuid.toString().let {
        if (it.startsWith("0000") && it.endsWith("-0000-1000-8000-00805f9b34fb")) it.substring(4, 8) else it
    }

    /** The permission can be taken away and Bluetooth switched off between any two calls. */
    private inline fun guard(block: () -> Unit) {
        try {
            block()
        } catch (_: SecurityException) {
            end(Transport.Why.NO_PERMISSION)
        } catch (e: RuntimeException) {
            note("failed: ${e.javaClass.simpleName}")
            end()
        }
    }

    private inline fun quietly(block: () -> Unit) {
        try {
            block()
        } catch (_: RuntimeException) {
        }
    }

    private companion object {
        val SERVICE: UUID = UUID.fromString("0000ffe0-0000-1000-8000-00805f9b34fb")
        val CHARACTERISTIC: UUID = UUID.fromString("0000ffe1-0000-1000-8000-00805f9b34fb")
        val NOTIFY_SWITCH: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        const val DIRECT_MS = 12_000L
        const val SETUP_MS = 10_000L
        const val STUCK_MS = 1_300L
        const val PATIENT_MS = 120_000L
        const val GRACE_MS = 800L
        const val PAUSE_MS = 250L
        const val PIECE = 20
    }
}
