package com.intuition.szscooter.bms

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import com.intuition.szscooter.BmsScanner
import com.intuition.szscooter.FoundBattery
import com.intuition.szscooter.core.ant.AntProtocol

/** Lists the Bluetooth devices around, ANT boards first, then by signal. */
@SuppressLint("MissingPermission") // Checked in begin(), and every call survives its loss.
class AntScanner(private val context: Context) : BmsScanner {
    private val handler = Handler(Looper.getMainLooper())
    private val found = LinkedHashMap<String, FoundBattery>()
    private var onFound: ((List<FoundBattery>) -> Unit)? = null
    private var scanner: BluetoothLeScanner? = null
    private var telling = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                BluetoothAdapter.STATE_ON -> begin()
                BluetoothAdapter.STATE_OFF -> scanner = null
            }
        }
    }

    override fun start(onFound: (List<FoundBattery>) -> Unit) {
        stop()
        this.onFound = onFound
        context.registerReceiver(receiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))
        for (extra in BmsDebug.extraBatteries()) found[extra.address] = extra
        if (found.isNotEmpty()) tellSoon()
        Bluetooth.log?.invoke("search started")
        shared.run()
        handler.postDelayed(report, REPORT_MS)
        begin()
    }

    /** A battery that another app on this phone is connected to, such as the ANT app, is in no scan. */
    private val shared: Runnable = object : Runnable {
        override fun run() {
            for (device in Bluetooth.connected(context)) {
                val name = nameOf(device)?.trim() ?: continue
                if (!AntProtocol.isAntName(name) || found[device.address]?.looksLikeAnt == true) continue
                Bluetooth.log?.invoke("found $name ..${device.address.takeLast(5)}, connected to another app on this phone")
                found[device.address] = FoundBattery(device.address, name, NEAR, true)
                tellSoon()
            }
            handler.postDelayed(this, SHARED_MS)
        }
    }

    private val heard = HashSet<String>()
    private val report = Runnable { summary() }

    private fun summary() {
        Bluetooth.log?.invoke(
            "search: ${heard.size} devices heard, ${found.size} with a name, ${found.values.count { it.looksLikeAnt }} batteries"
        )
    }

    override fun stop() {
        if (onFound == null) return
        onFound = null
        summary()
        heard.clear()
        context.unregisterReceiver(receiver)
        handler.removeCallbacksAndMessages(null)
        telling = false
        end()
        found.clear()
    }

    private val beginAgain = Runnable { begin() }

    private fun begin() {
        handler.removeCallbacks(beginAgain)
        if (onFound == null || scanner != null) return
        val wait = ScanBudget.waitMs()
        if (wait > 0) {
            handler.postDelayed(beginAgain, wait)
            return
        }
        try {
            if (Bluetooth.mayScan(context) && Bluetooth.isOn(context)) {
                val s = Bluetooth.adapter(context)?.bluetoothLeScanner
                s?.startScan(
                    null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback,
                )
                if (s != null) ScanBudget.spend()
                scanner = s
            }
        } catch (e: RuntimeException) {
            Bluetooth.log?.invoke("search refused: ${e.javaClass.simpleName}")
        }
        // Without permission or Bluetooth yet, or refused.
        if (scanner == null) handler.postDelayed(beginAgain, RETRY_MS)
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
        override fun onScanResult(callbackType: Int, result: ScanResult) = add(result)

        override fun onBatchScanResults(results: List<ScanResult>) = results.forEach(::add)

        override fun onScanFailed(errorCode: Int) {
            scanner = null
            Bluetooth.log?.invoke("search failed, code $errorCode")
            if (onFound != null) {
                handler.removeCallbacks(beginAgain)
                handler.postDelayed(beginAgain, RETRY_MS)
            }
        }
    }

    private fun add(result: ScanResult) {
        if (onFound == null) return
        val address = result.device.address
        heard += address
        val before = found[address]
        val name = (result.scanRecord?.deviceName ?: nameOf(result.device) ?: before?.name)?.trim().orEmpty()
        // The service the batteries talk through counts too: a battery can have been given any name.
        val offersService = result.scanRecord?.serviceUuids?.contains(SERVICE) == true
        // It says so only where the name cannot: motor controllers and other things offer the same service.
        val ant = AntProtocol.isAntName(name) || (offersService && name.isEmpty()) || (before?.looksLikeAnt == true && name.isEmpty())
        if (name.isEmpty() && !ant) return
        if (ant && before?.looksLikeAnt != true) {
            val sent = result.scanRecord?.bytes?.dropLastWhile { it == 0.toByte() }?.joinToString("") { "%02x".format(it) }
                ?.let { sent -> hidden(sent, address) }
            Bluetooth.log?.invoke("found ${name.ifEmpty { "one without a name" }} ..${address.takeLast(5)} at ${result.rssi} dBm, sends $sent")
        }
        // Smoothed, so that the list does not keep swapping rows.
        val rssi = if (before == null) result.rssi else (before.rssi * 3 + result.rssi) / 4
        val now = FoundBattery(address, name, rssi, ant)
        if (now == before) return
        found[address] = now
        tellSoon()
    }

    /** Some batteries say their whole address in what they send. */
    private fun hidden(sent: String, address: String): String {
        val bytes = address.lowercase().split(':')
        return sent.replace(bytes.joinToString(""), "-address-").replace(bytes.reversed().joinToString(""), "-address-")
    }

    private fun nameOf(device: BluetoothDevice): String? = try {
        device.name
    } catch (_: SecurityException) {
        null
    }

    private fun tellSoon() {
        if (telling) return
        telling = true
        handler.postDelayed({
            telling = false
            onFound?.invoke(found.values.sortedWith(compareByDescending<FoundBattery> { it.looksLikeAnt }.thenByDescending { it.rssi }))
        }, TELL_MS)
    }

    private companion object {
        val SERVICE: ParcelUuid = ParcelUuid.fromString("0000ffe0-0000-1000-8000-00805f9b34fb")
        const val RETRY_MS = 2_000L
        const val TELL_MS = 500L
        const val SHARED_MS = 2_000L
        const val REPORT_MS = 9_000L
        const val NEAR = -50
    }
}
