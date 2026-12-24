package com.intuition.szscooter.core.record

/**
 * Blanks the password out of the messages that log in to the battery, before they are written down. A message may come
 * in several pieces; one mask follows one direction. The checksum goes too, as a short password could be found from it.
 */
class PasswordMask {
    private var place = -1
    private var end = 0

    fun hide(piece: ByteArray): ByteArray {
        val starts = piece.size >= 3 && piece[0] == 0x7E.toByte() && piece[1] == 0xA1.toByte()
        if (starts) {
            // 0x23 logs in; the answers to a request differ from it in the upper half only.
            place = if (piece[2].toInt() and 0x0F == 3) 0 else -1
            end = Int.MAX_VALUE
        }
        if (place < 0) return piece
        val hidden = piece.copyOf()
        for (i in hidden.indices) {
            if (place == 5) end = 6 + (hidden[i].toInt() and 0xFF) + 2
            if (place in 6 until end) hidden[i] = 0
            place++
        }
        if (place >= end) place = -1
        return hidden
    }
}
