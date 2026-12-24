package com.intuition.szscooter.bms

import android.os.Build
import android.os.Handler
import android.os.Looper
import com.intuition.szscooter.FoundBattery
import com.intuition.szscooter.core.ant.AntRequest
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread

/** Debug builds can also talk to tools/sim/ant_sim.py, at an address such as sim:10.0.2.2:5599. */
internal object BmsDebug {
    private const val PREFIX = "sim:"

    fun owns(address: String) = address.startsWith(PREFIX)

    fun transport(address: String): Transport? {
        if (!owns(address)) return null
        val at = address.removePrefix(PREFIX)
        return TcpTransport(at.substringBeforeLast(':'), at.substringAfterLast(':').toIntOrNull() ?: 5599)
    }

    fun extraBatteries(): List<FoundBattery> {
        val emulator = Build.HARDWARE in setOf("ranchu", "goldfish")
        return if (!emulator) emptyList()
        else listOf(FoundBattery("sim:10.0.2.2:5599", "ANT-BLE24 simulated", -50, true))
    }
}

/** The same bytes as over Bluetooth, over a socket to the simulator. */
private class TcpTransport(private val host: String, private val port: Int) : Transport {
    private val handler = Handler(Looper.getMainLooper())
    private val outgoing = LinkedBlockingQueue<ByteArray>()
    private val socket = Socket()

    @Volatile private var callbacks: Transport.Callbacks? = null

    override fun open(callbacks: Transport.Callbacks) {
        this.callbacks = callbacks
        thread(name = "sim-read", isDaemon = true) {
            try {
                socket.connect(InetSocketAddress(host, port), 5_000)
                socket.tcpNoDelay = true
                val input = socket.getInputStream()
                thread(name = "sim-write", isDaemon = true) { write() }
                handler.post { this.callbacks?.onReady("ANT-BLE24 simulated") }
                val buffer = ByteArray(20)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    val chunk = buffer.copyOf(n)
                    handler.post { this.callbacks?.onBytes(chunk) }
                }
            } catch (_: Exception) {
            }
            handler.post {
                val told = this.callbacks
                close()
                told?.onClosed(Transport.Why.LOST)
            }
        }
    }

    private fun write() {
        try {
            while (true) {
                val bytes = outgoing.take()
                if (bytes.isEmpty()) return
                socket.getOutputStream().write(bytes)
            }
        } catch (_: Exception) {
        }
    }

    override fun send(request: AntRequest) = outgoing.add(request.bytes)

    override fun close() {
        callbacks = null
        outgoing += ByteArray(0)
        // Closing a socket touches the network, which Android forbids on the main thread.
        thread(name = "sim-close", isDaemon = true) { runCatching { socket.close() } }
    }
}
