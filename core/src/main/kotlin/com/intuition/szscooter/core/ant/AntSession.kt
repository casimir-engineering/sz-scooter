package com.intuition.szscooter.core.ant

import com.intuition.szscooter.core.BmsSample
import com.intuition.szscooter.core.BmsSettings

enum class AntProtocol {
    CURRENT, LEGACY;

    companion object {
        private val CURRENT_NAME = Regex("^ANT.?BLE(24|3).*", RegexOption.IGNORE_CASE)
        private val LEGACY_NAME = Regex("^ANT.?BLE([01]|22).*", RegexOption.IGNORE_CASE)
        private val ANT_NAME = Regex("^ANT([^a-z].*|BLE.*|BMS.*)?$", RegexOption.IGNORE_CASE)

        /** A first guess only: both are tried when the board stays silent. */
        fun byName(name: String?): AntProtocol? = when {
            name == null -> null
            CURRENT_NAME.matches(name) -> CURRENT
            LEGACY_NAME.matches(name) -> LEGACY
            else -> null
        }

        fun isAntName(name: String) = ANT_NAME.matches(name)
    }
}

/**
 * The conversation with the board over one connection: what to ask next and when, and what the answers mean. It knows
 * nothing of Bluetooth. The owner calls [next] at [nextAtMs] (and after each [onBytes]) and sends what it returns.
 * [now] is a steady clock in milliseconds.
 */
class AntSession(
    private val openedAtMs: Long,
    first: AntProtocol?,
    password: String?,
    private val sign: CurrentSign,
    private val onSample: (BmsSample) -> Unit,
    private val onSettings: (BmsSettings) -> Unit,
    private val onNote: (String) -> Unit = {},
) {
    private val preferred = first ?: AntProtocol.CURRENT
    private val frames = AntFrames()
    private val settings = AntSettings()
    private val logins = ArrayDeque<AntRequest>()
    private val toRead = ArrayDeque(AntRequest.Settings.entries)
    private var sentSettings: BmsSettings? = null
    private var factoryTried = password != null

    private var pending: AntRequest.Kind? = null
    private var pendingUntilMs = 0L
    private var nextStatusAtMs = openedAtMs
    private var settingsTurn = false
    private var settingsTries = 0
    private var unanswered = 0
    private var lastUnknown: String? = null

    /** Set once the board has answered. */
    var protocol: AntProtocol? = null
        private set
    var lastSampleAtMs: Long? = null
        private set
    private var silentSinceMs = openedAtMs

    /** When [next] wants to be called again. */
    var nextAtMs = openedAtMs
        private set

    init {
        password?.let { logins += AntRequest.logins(it) }
    }

    /** A password given while the connection is open. */
    fun logIn(now: Long, password: String) {
        logins.clear()
        logins += AntRequest.logins(password)
        pending = null
        unanswered = 0
        silentSinceMs = now
        nextStatusAtMs = now
        nextAtMs = now
    }

    /** Milliseconds since the board last gave a reading, or since it was first asked. */
    fun silentMs(now: Long): Long = now - (lastSampleAtMs?.coerceAtLeast(silentSinceMs) ?: silentSinceMs)

    fun next(now: Long): AntRequest? {
        val waitingFor = pending
        if (waitingFor != null) {
            if (now < pendingUntilMs) return later(pendingUntilMs)
            pending = null
            if (waitingFor == AntRequest.Kind.SETTINGS) {
                if (++settingsTries >= 2) skipSetting()
            } else if (waitingFor != AntRequest.Kind.LOGIN) unanswered++
        }
        if (!factoryTried && protocol == null && unanswered >= TRIES_EACH) {
            factoryTried = true
            onNote("no answer, trying the factory password as the ANT app does")
            logins += AntRequest.logins(AntRequest.FACTORY_PASSWORD).first()
        }
        logins.removeFirstOrNull()?.let {
            onNote("logging in")
            return send(it, now, LOGIN_GAP_MS)
        }
        if (settingsTurn && toRead.isNotEmpty() && protocol == AntProtocol.CURRENT) {
            settingsTurn = false
            return send(AntRequest.settings(toRead.first()), now, REPLY_MS)
        }
        if (now < nextStatusAtMs) return later(nextStatusAtMs)
        nextStatusAtMs = now + PERIOD_MS
        settingsTurn = true
        val ask = protocol ?: if ((unanswered / TRIES_EACH) % 2 == 0) preferred else other(preferred)
        return send(if (ask == AntProtocol.CURRENT) AntRequest.STATUS else AntRequest.LEGACY_STATUS, now, REPLY_MS)
    }

    fun onBytes(now: Long, wallClockMs: Long, chunk: ByteArray) {
        for (frame in frames.feed(chunk)) onFrame(now, wallClockMs, frame)
    }

    private fun onFrame(now: Long, wallClockMs: Long, frame: AntFrame) {
        if (settings.onFrame(frame)) {
            val wanted = toRead.firstOrNull()
            if (wanted != null && frame.address == wanted.address) skipSetting()
            if (wanted == AntRequest.Settings.IDENTITY) settings.identity?.let { onNote("board $it") }
            if (pending == AntRequest.Kind.SETTINGS) answered(now)
            return
        }
        if (!frame.legacy && frame.function == LOGIN_ANSWER) {
            onNote("login answered, level ${if (frame.bytes.size >= 8) frame.u16(6) else -1}")
            logins.clear()
            if (pending == AntRequest.Kind.LOGIN) {
                pending = null
                nextAtMs = now
            }
            return
        }
        if (!frame.legacy && frame.function == COMPLAINT) {
            onNote("the board says code ${frame.u8(3)}")
            return
        }
        val status = AntDecoder.status(frame, wallClockMs)
        if (status == null) {
            val note = "unknown answer, function %02x, %d bytes".format(frame.function, frame.bytes.size)
            if (note != lastUnknown) onNote(note)
            lastUnknown = note
            return
        }
        if (protocol == null) {
            protocol = if (frame.legacy) AntProtocol.LEGACY else AntProtocol.CURRENT
            onNote("answers as $protocol, ${now - openedAtMs} ms after subscribing")
        }
        lastSampleAtMs = now
        unanswered = 0
        if (pending == AntRequest.Kind.STATUS || pending == AntRequest.Kind.LEGACY_STATUS) answered(now)
        settings.onStatus(status)
        onSample(status.sample(sign.outgoing(status.rawA, status.flow)))
        // A legacy board only tells its size; the others once every block was read or given up.
        if (frame.legacy || toRead.isEmpty()) giveSettings()
    }

    private fun giveSettings() {
        val now = settings.result()
        if (now == sentSettings) return
        sentSettings = now
        onSettings(now)
    }

    private fun skipSetting() {
        settingsTries = 0
        toRead.removeFirstOrNull()
    }

    private fun answered(now: Long) {
        pending = null
        nextAtMs = if (settingsTurn && toRead.isNotEmpty() && protocol == AntProtocol.CURRENT) now else maxOf(now, nextStatusAtMs)
    }

    private fun send(request: AntRequest, now: Long, waitMs: Long): AntRequest {
        pending = request.kind
        pendingUntilMs = now + waitMs
        nextAtMs = pendingUntilMs
        return request
    }

    private fun later(at: Long): AntRequest? {
        nextAtMs = at
        return null
    }

    private fun other(p: AntProtocol) = if (p == AntProtocol.CURRENT) AntProtocol.LEGACY else AntProtocol.CURRENT

    private companion object {
        const val PERIOD_MS = 1000L
        const val REPLY_MS = 1500L
        const val LOGIN_ANSWER = 0x43
        const val COMPLAINT = 0xFF
        const val LOGIN_GAP_MS = 400L
        const val TRIES_EACH = 2
    }
}
