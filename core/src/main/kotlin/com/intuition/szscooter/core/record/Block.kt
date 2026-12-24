package com.intuition.szscooter.core.record

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.Deflater

/** What a block of a recording holds. The numbers are in the files: never reuse one. */
enum class Stream(val id: Int) {
    ACCELEROMETER(1), GYROSCOPE(2), MAGNETOMETER(3), PRESSURE(4),
    GPS(5), BATTERY(6), MESSAGES(7), SHOWN(8), NOTES(9);

    companion object {
        fun of(id: Int) = entries.firstOrNull { it.id == id }
    }
}

/**
 * A recording is a row of blocks, each complete in itself, so that a broken or cut one costs nothing but itself.
 * All numbers little endian:
 *
 *      0  "SZRB"
 *      4  u8  version, 1
 *      5  u8  stream, see [Stream]
 *      6  u8  kind: 1 samples, 2 rows
 *      7  u8  channels (samples only)
 *      8  u32 count of samples or rows
 *     12  i64 time of the first one, nanoseconds since 1970 UTC
 *     20  i64 time of the last one
 *     28  u32 nanoseconds in one time step (samples only)
 *     32  f64 scale: stored number * scale = value (samples only)
 *     40  u32 length of the content unpacked
 *     44  u32 length of the content as it follows, zlib
 *     48  u32 CRC-32 of the content as it follows
 *     52  u32 CRC-32 of bytes 0 to 51
 *     56  the content
 *
 * Samples: varints (7 bits a byte, lowest first, high bit = more follows) of zigzag numbers. First count - 1 times, each
 * the change of the gap to the sample before, in time steps, with 0 as the gap before the first. Then for each channel
 * count values, each the difference to the one before, starting from 0.
 *
 * Rows: UTF-8 CSV, the column names in the first line.
 */
class BlockInfo(
    val stream: Stream, val kind: Int, val channels: Int, val count: Int, val startNs: Long, val endNs: Long,
    val stepNs: Long, val scale: Double, val plainLength: Int, val packedLength: Int, val crc: Int,
) {
    companion object {
        const val HEADER = 56
        const val SAMPLES = 1
        const val ROWS = 2
        internal const val MAGIC = 0x42525A53 // "SZRB"
        /** Far above anything written; a header that says more is not one. */
        private const val MAX_LENGTH = 8 shl 20

        /** null when these [HEADER] bytes are not a sound header. */
        fun read(header: ByteArray): BlockInfo? {
            val b = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            if (b.getInt(0) != MAGIC || header[4].toInt() != 1 || b.getInt(52) != crc(header, 0, 52)) return null
            val plain = b.getInt(40)
            val packed = b.getInt(44)
            if (plain !in 0..MAX_LENGTH || packed !in 0..MAX_LENGTH || b.getInt(8) !in 0..MAX_LENGTH) return null
            return BlockInfo(
                Stream.of(header[5].toInt()) ?: return null, header[6].toInt(), header[7].toInt(), b.getInt(8),
                b.getLong(12), b.getLong(20), b.getInt(28).toLong(), b.getDouble(32), plain, packed, b.getInt(48),
            )
        }

        internal fun crc(bytes: ByteArray, from: Int, length: Int) =
            CRC32().apply { update(bytes, from, length) }.value.toInt()
    }
}

/** Turns content into blocks. Not for several threads at once. */
class BlockPacker {
    private val deflater = Deflater(6)
    private var out = ByteArray(BlockInfo.HEADER + 16_384)

    /** The block is in the returned buffer from 0 to limit, until the next call. */
    internal fun pack(
        stream: Stream, kind: Int, channels: Int, count: Int, startNs: Long, endNs: Long, stepNs: Long, scale: Double,
        plain: ByteArray, length: Int,
    ): ByteBuffer {
        deflater.reset()
        deflater.setInput(plain, 0, length)
        deflater.finish()
        var end = BlockInfo.HEADER
        while (!deflater.finished()) {
            if (end == out.size) out = out.copyOf(out.size * 2)
            end += deflater.deflate(out, end, out.size - end)
        }
        val packed = end - BlockInfo.HEADER
        val b = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(0, BlockInfo.MAGIC)
        b.put(4, 1).put(5, stream.id.toByte()).put(6, kind.toByte()).put(7, channels.toByte())
        b.putInt(8, count).putLong(12, startNs).putLong(20, endNs).putInt(28, stepNs.toInt()).putDouble(32, scale)
        b.putInt(40, length).putInt(44, packed)
        b.putInt(48, BlockInfo.crc(out, BlockInfo.HEADER, packed))
        b.putInt(52, BlockInfo.crc(out, 0, 52))
        b.limit(end)
        return b
    }

    fun close() = deflater.end()
}

/** Numbers from a sensor, gathered until [pack]. Memory stays at [capacity] samples. */
class SampleBlock(
    private val stream: Stream, private val channels: Int, private val scale: Double,
    private val stepNs: Long = 10_000, private val capacity: Int = 4096,
) {
    private val times = LongArray(capacity)
    private val values = Array(channels) { IntArray(capacity) }
    private var last = Long.MIN_VALUE
    private var plain = ByteArray(16_384)
    private var length = 0

    var count = 0
        private set
    val isFull get() = count == capacity

    /** Time never stands still or goes back: a sample that claims so is put one step after the last. */
    fun add(timeNs: Long, sample: FloatArray) {
        check(!isFull)
        val t = if (last == Long.MIN_VALUE) timeNs else maxOf(timeNs, last + stepNs)
        last = t
        times[count] = t
        for (c in 0 until channels) {
            val v = sample[c] / scale
            // roundToInt refuses what is not a number; such a reading keeps the value before it.
            values[c][count] = if (v.isNaN()) (if (count > 0) values[c][count - 1] else 0)
            else Math.round(v).coerceIn(-0x3FFFFFFF, 0x3FFFFFFF).toInt()
        }
        count++
    }

    /** null when there is nothing to write. Starts the next block. */
    fun pack(packer: BlockPacker): ByteBuffer? {
        if (count == 0) return null
        length = 0
        val start = times[0]
        var gap = 0L
        var before = 0L
        for (i in 1 until count) {
            val t = (times[i] - start + stepNs / 2) / stepNs
            put(t - before - gap)
            gap = t - before
            before = t
        }
        for (channel in values) {
            var previous = 0
            for (i in 0 until count) {
                put((channel[i] - previous).toLong())
                previous = channel[i]
            }
        }
        val n = count
        count = 0
        return packer.pack(stream, BlockInfo.SAMPLES, channels, n, start, times[n - 1], stepNs, scale, plain, length)
    }

    private fun put(x: Long) {
        if (length + 10 > plain.size) plain = plain.copyOf(plain.size * 2)
        var z = (x shl 1) xor (x shr 63)
        while (z and 0x7F.inv() != 0L) {
            plain[length++] = (z.toInt() and 0x7F or 0x80).toByte()
            z = z ushr 7
        }
        plain[length++] = z.toByte()
    }
}

/** Lines of a table, gathered until [pack]. */
class RowBlock(private val stream: Stream) {
    private val text = StringBuilder()
    private var columns = ""
    private var firstNs = 0L
    private var lastNs = 0L

    var count = 0
        private set
    val isFull get() = text.length > 200_000

    /** Whether a row with these columns can go into the block being gathered. */
    fun takes(columns: String) = count == 0 || columns == this.columns

    fun add(timeNs: Long, columns: String, row: CharSequence) {
        check(takes(columns))
        if (count == 0) {
            this.columns = columns
            text.append(columns).append('\n')
            firstNs = timeNs
        }
        lastNs = timeNs
        text.append(row).append('\n')
        count++
    }

    fun pack(packer: BlockPacker): ByteBuffer? {
        if (count == 0) return null
        val plain = text.toString().encodeToByteArray()
        text.setLength(0)
        val n = count
        count = 0
        return packer.pack(stream, BlockInfo.ROWS, 0, n, firstNs, lastNs, 0, 0.0, plain, plain.size)
    }
}
