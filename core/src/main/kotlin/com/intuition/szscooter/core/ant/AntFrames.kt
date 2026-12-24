package com.intuition.szscooter.core.ant

/** A complete, checked reply. Offsets into [bytes] count from the start of the frame. */
class AntFrame(val legacy: Boolean, val bytes: ByteArray) {
    /** New boards: the request's function with 0x10 (reads) or 0x20 (login) added. */
    val function: Int get() = u8(2)
    val address: Int get() = u16(3)

    fun u8(i: Int) = bytes[i].toInt() and 0xFF
    fun u16(i: Int) = u8(i) or (u8(i + 1) shl 8)
    fun s16(i: Int) = u16(i).toShort().toInt()
    fun u32(i: Int) = u16(i).toLong() or (u16(i + 2).toLong() shl 16)

    fun u16be(i: Int) = (u8(i) shl 8) or u8(i + 1)
    fun s16be(i: Int) = u16be(i).toShort().toInt()
    fun u32be(i: Int) = (u16be(i).toLong() shl 16) or u16be(i + 2).toLong()
}

/**
 * Puts replies back together from notifications cut at any place, for both generations of board. A frame counts only
 * when its length, end and checksum are right; after lost bytes it picks up again at the next good frame.
 *
 * New:    7E A1 function address(2) length data crc(2) [FF x 00 n extra(n) crc(2)] AA 55
 * Legacy: AA 55 AA FF ... 140 bytes in all, the last two a sum of the bytes after the head
 */
class AntFrames {
    private var buffer = ByteArray(0)

    fun reset() {
        buffer = ByteArray(0)
    }

    fun feed(chunk: ByteArray): List<AntFrame> {
        buffer += chunk
        val found = ArrayList<AntFrame>(1)
        var at = 0
        var keepFrom = -1
        while (at < buffer.size) {
            val result = tryAt(at)
            when {
                result > 0 -> {
                    found += extract(at, result)
                    at += result
                    keepFrom = -1
                }
                result == NOT_YET -> {
                    if (keepFrom < 0) keepFrom = at
                    at++
                }
                else -> at++
            }
        }
        buffer = if (keepFrom < 0) ByteArray(0) else buffer.copyOfRange(keepFrom, buffer.size)
        if (buffer.size > MAX_BUFFER) buffer = buffer.copyOfRange(buffer.size - MAX_FRAME, buffer.size)
        return found
    }

    /** Total length of the good frame starting at [at], or [NO], or [NOT_YET] when more bytes are needed. */
    private fun tryAt(at: Int): Int {
        val left = buffer.size - at
        if (startsWith(at, NEW_HEAD)) {
            if (left < 10) return NOT_YET
            val dataEnd = at + 6 + b(at + 5)
            if (buffer.size < dataEnd + 4) return NOT_YET
            if (crc(buffer, at + 1, dataEnd) != (b(dataEnd) or (b(dataEnd + 1) shl 8))) return NO
            var tail = dataEnd + 2
            if (b(tail) == 0xFF) {
                if (buffer.size < tail + 4) return NOT_YET
                tail += 4 + b(tail + 3) + 2
                if (buffer.size < tail + 2) return NOT_YET
            }
            return if (b(tail) == 0xAA && b(tail + 1) == 0x55) tail + 2 - at else NO
        }
        if (startsWith(at, LEGACY_HEAD)) {
            if (left < LEGACY_SIZE) return NOT_YET
            var sum = 0
            for (i in at + 4 until at + LEGACY_SIZE - 2) sum += b(i)
            val told = (b(at + LEGACY_SIZE - 2) shl 8) or b(at + LEGACY_SIZE - 1)
            return if (sum and 0xFFFF == told) LEGACY_SIZE else NO
        }
        return NO
    }

    private fun extract(at: Int, size: Int): AntFrame {
        val legacy = b(at) == 0xAA
        // The extra section is only a marker of the board's own; it is left out.
        val end = if (legacy) at + size else at + 6 + b(at + 5)
        return AntFrame(legacy, buffer.copyOfRange(at, end))
    }

    /** True as well when the buffer ends in the middle of [head]. */
    private fun startsWith(at: Int, head: IntArray): Boolean {
        for (i in head.indices) {
            if (at + i >= buffer.size) return true
            if (b(at + i) != head[i]) return false
        }
        return true
    }

    private fun b(i: Int) = buffer[i].toInt() and 0xFF

    companion object {
        private const val NO = 0
        private const val NOT_YET = -1
        private const val LEGACY_SIZE = 140
        private const val MAX_FRAME = 526
        private const val MAX_BUFFER = 4 * MAX_FRAME
        private val NEW_HEAD = intArrayOf(0x7E, 0xA1)
        private val LEGACY_HEAD = intArrayOf(0xAA, 0x55, 0xAA, 0xFF)

        /** CRC-16/MODBUS over [from, to). */
        fun crc(data: ByteArray, from: Int, to: Int): Int {
            var crc = 0xFFFF
            for (i in from until to) {
                crc = crc xor (data[i].toInt() and 0xFF)
                repeat(8) { crc = if (crc and 1 != 0) (crc shr 1) xor 0xA001 else crc shr 1 }
            }
            return crc
        }
    }
}
