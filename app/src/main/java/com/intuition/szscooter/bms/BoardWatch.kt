package com.intuition.szscooter.bms

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Handler
import android.os.ParcelUuid
import android.os.SystemClock

/** Android silently stops answering an app that starts more than five scans in thirty seconds. */
internal object ScanBudget {
    private const val WINDOW_MS = 31_000L
    private const val STARTS = 4
    private val starts = ArrayDeque<Long>()

    /** How long to wait before the next scan may start. */
    fun waitMs(): Long {
        val now = SystemClock.elapsedRealtime()
        while (starts.isNotEmpty() && now - starts.first() >= WINDOW_MS) starts.removeFirst()
        return if (starts.size < STARTS) 0 else starts.first() + WINDOW_MS - now
    }

    fun spend() {
        starts += SystemClock.elapsedRealtime()
    }
}

/**
 * Looks out for one battery by scanning, over any number of connection attempts. A connection by address alone can
 * fail on phones that forgot whether the address is a public or a random one; a battery seen in a scan brings that
 * along. Filtered, so that it goes on with the screen off. Filters by address only find public ones, so the name and
 * the service are looked for as well, and the address is compared here.
 */
@SuppressLint("MissingPermission") // Every call survives its loss.
internal class BoardWatch(
    private val context: Context,
    private val handler: Handler,
    private val onNote: (String) -> Unit,
    private val onSeen: (BluetoothDevice) -> Unit,
) {
    private var address: String? = null
    private var name: String? = null
    private var scanner: BluetoothLeScanner? = null
    private var eager = true
    private var seenAtMs = 0L

    /** The battery as last seen since [start]. */
    var last: BluetoothDevice? = null
        private set

    /** The same, if that was a moment ago. */
    val recent: BluetoothDevice?
        get() = last?.takeIf { SystemClock.elapsedRealtime() - seenAtMs < RECENT_MS }

    fun start(address: String, name: String?) {
        if (this.address == address) return
        stop()
        this.address = address
        this.name = name
        eager = true
        begin()
    }

    fun stop() {
        handler.removeCallbacks(beginAgain)
        handler.removeCallbacks(renew)
        end()
        address = null
        last = null
    }

    private val beginAgain = Runnable { begin() }

    /** After the first half minute a calmer scan; from then on renewed before Android sets a long one aside. */
    private val renew = Runnable {
        end()
        eager = false
        begin()
    }

    private fun begin() {
        handler.removeCallbacks(beginAgain)
        val address = address ?: return
        if (scanner != null) return
        val wait = ScanBudget.waitMs()
        if (wait > 0) {
            onNote("scan waits ${wait / 1000 + 1} s")
            handler.postDelayed(beginAgain, wait)
            return
        }
        try {
            if (Bluetooth.mayScan(context) && Bluetooth.isOn(context)) {
                val filters = mutableListOf(
                    ScanFilter.Builder().setDeviceAddress(address).build(),
                    ScanFilter.Builder().setServiceUuid(SERVICE).build(),
                )
                name?.let { filters += ScanFilter.Builder().setDeviceName(it).build() }
                val mode = if (eager) ScanSettings.SCAN_MODE_LOW_LATENCY else ScanSettings.SCAN_MODE_BALANCED
                val s = Bluetooth.adapter(context)?.bluetoothLeScanner
                s?.startScan(filters, ScanSettings.Builder().setScanMode(mode).build(), callback)
                if (s != null) {
                    ScanBudget.spend()
                    onNote(if (eager) "scan started" else "scan started, calm")
                }
                scanner = s
            }
        } catch (e: RuntimeException) {
            onNote("scan refused: ${e.javaClass.simpleName}")
        }
        if (scanner == null) {
            handler.postDelayed(beginAgain, RETRY_MS)
        } else {
            handler.removeCallbacks(renew)
            handler.postDelayed(renew, if (eager) EAGER_MS else RENEW_MS)
        }
    }

    private fun end() {
        val s = scanner ?: return
        scanner = null
        try {
            s.stopScan(callback)
        } catch (_: RuntimeException) {
        }
    }

    private val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            if (scanner == null || !result.device.address.equals(address, ignoreCase = true)) return
            if (recent == null) onNote("seen at ${result.rssi} dBm")
            last = result.device
            seenAtMs = SystemClock.elapsedRealtime()
            onSeen(result.device)
        }

        override fun onScanFailed(errorCode: Int) {
            if (scanner == null) return
            onNote("scan failed, code $errorCode")
            end()
            handler.removeCallbacks(renew)
            handler.removeCallbacks(beginAgain)
            handler.postDelayed(beginAgain, RETRY_MS)
        }
    }

    private companion object {
        val SERVICE: ParcelUuid = ParcelUuid.fromString("0000ffe0-0000-1000-8000-00805f9b34fb")
        const val RETRY_MS = 3_000L
        const val RECENT_MS = 3_000L
        const val EAGER_MS = 30_000L
        const val RENEW_MS = 5 * 60_000L
    }
}
