package com.intuition.szscooter.bms

import com.intuition.szscooter.core.ant.AntRequest

/**
 * One attempt at a connection, used once: [open], then [Callbacks.onReady] or [Callbacks.onClosed], and nothing after
 * [close]. All calls and callbacks are on the main thread. It can only send an [AntRequest], never raw bytes.
 */
interface Transport {
    interface Callbacks {
        /** [name] is the battery's Bluetooth name when known. */
        fun onReady(name: String?)
        fun onBytes(bytes: ByteArray)
        fun onClosed(why: Why)
        fun onNote(note: String)
    }
    enum class Why { LOST, NO_PERMISSION }

    fun open(callbacks: Callbacks)
    /** False when it could not take the request. */
    fun send(request: AntRequest): Boolean
    fun close()
}
