package com.intuition.szscooter.core.ant

/**
 * Something that may be sent to the battery board. The constructor is private and every request below only asks a
 * question (or logs in), so no caller can put together a frame that changes anything on the board.
 */
class AntRequest private constructor(private val frame: ByteArray, val kind: Kind) {
    enum class Kind { STATUS, SETTINGS, LOGIN, LEGACY_STATUS }

    /** Blocks of settings that are useful to us: address and length in bytes. */
    enum class Settings(internal val address: Int, internal val length: Int) {
        /** Cell and pack voltage limits; the ANT app reads the same block in one go. */
        LIMITS(0x0000, 0x38),
        CELL_TYPE(0x0098, 0x02),
        NOMINAL_AH(0x00A2, 0x04),
        /** Model and firmware of the board, in letters; the ANT app reads it first of all. For the log only. */
        IDENTITY(0x026C, 0x20),
    }

    val bytes: ByteArray get() = frame.copyOf()

    /** As [bytes], for a log: a login without the password, its length or its checksum. */
    val shown: ByteArray
        get() = if (kind != Kind.LOGIN) bytes
        else frame.copyOf(5) + byteArrayOf(0, 0, 0, 0xAA.toByte(), 0x55)

    companion object {
        private const val READ_STATUS = 0x01
        private const val READ_SETTINGS = 0x02
        private const val LOG_IN = 0x23
        private const val MAX_PASSWORD = 32

        val STATUS = AntRequest(frame(READ_STATUS, 0x0000, 0xBE), Kind.STATUS)

        val LEGACY_STATUS = AntRequest(
            byteArrayOf(0xDB.toByte(), 0xDB.toByte(), 0, 0, 0, 0), Kind.LEGACY_STATUS,
        )

        fun settings(which: Settings) =
            AntRequest(frame(READ_SETTINGS, which.address, which.length), Kind.SETTINGS)

        /** What the boards leave the factory with. The ANT app presents it by itself on every connection. */
        const val FACTORY_PASSWORD = "12345678"

        /**
         * First as the ANT app does it: eight characters, filled up with zeros. Then the longer login that a reference
         * project has a board's answer to on record (function 0x43, then a permission level). A login presents the
         * password and is answered with a level: it stores nothing. Boards give their readings without it.
         */
        fun logins(password: String): List<AntRequest> {
            val ascii = password.filter { it.code in 0x20..0x7E }.take(MAX_PASSWORD).toByteArray(Charsets.US_ASCII)
            if (ascii.isEmpty()) return emptyList()
            return listOf(
                AntRequest(frame(LOG_IN, 0x014A, 8, ascii.copyOf(8)), Kind.LOGIN),
                AntRequest(frame(LOG_IN, 0x016A, ascii.size, ascii), Kind.LOGIN),
            )
        }

        private fun frame(function: Int, address: Int, length: Int, data: ByteArray = ByteArray(0)): ByteArray {
            val f = ByteArray(10 + data.size)
            f[0] = 0x7E
            f[1] = 0xA1.toByte()
            f[2] = function.toByte()
            f[3] = address.toByte()
            f[4] = (address shr 8).toByte()
            f[5] = length.toByte()
            data.copyInto(f, 6)
            val end = 6 + data.size
            val crc = AntFrames.crc(f, 1, end)
            f[end] = crc.toByte()
            f[end + 1] = (crc shr 8).toByte()
            f[end + 2] = 0xAA.toByte()
            f[end + 3] = 0x55
            return f
        }
    }
}
