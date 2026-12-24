package com.intuition.szscooter.core.record

import java.io.Closeable
import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/** Reads a recording block by block; only a list of where the blocks are is kept in memory. */
class BlockFile(file: File) : Closeable {
    class Place(val at: Long, val info: BlockInfo)

    private val input = RandomAccessFile(file, "r")
    private val inflater = Inflater()

    /** Every block with a sound header, in the order written. Whatever lies between them is passed over. */
    val places: List<Place> = find()

    private fun find(): List<Place> {
        val found = ArrayList<Place>()
        val size = input.length()
        val header = ByteArray(BlockInfo.HEADER)
        var at = 0L
        while (at + BlockInfo.HEADER <= size) {
            input.seek(at)
            input.readFully(header)
            val info = BlockInfo.read(header)
            val end = at + BlockInfo.HEADER + (info?.packedLength ?: 0)
            if (info != null && end <= size) {
                found += Place(at, info)
                at = end
            } else {
                at = nextMagic(at + 1, size)
            }
        }
        return found
    }

    private fun nextMagic(from: Long, size: Long): Long {
        val buffer = ByteArray(65_536)
        var at = from
        while (at + 4 <= size) {
            input.seek(at)
            val n = minOf(buffer.size.toLong(), size - at).toInt()
            input.readFully(buffer, 0, n)
            for (i in 0..n - 4) {
                if (buffer[i] == 'S'.code.toByte() && buffer[i + 1] == 'Z'.code.toByte() &&
                    buffer[i + 2] == 'R'.code.toByte() && buffer[i + 3] == 'B'.code.toByte()
                ) return at + i
            }
            at += n - 3
        }
        return size
    }

    /** The unpacked content, or null when it is damaged. */
    fun content(place: Place): ByteArray? {
        val packed = packed(place) ?: return null
        val plain = ByteArray(place.info.plainLength)
        inflater.reset()
        inflater.setInput(packed)
        return try {
            var n = 0
            while (n < plain.size) {
                val more = inflater.inflate(plain, n, plain.size - n)
                if (more == 0) return null
                n += more
            }
            plain
        } catch (_: DataFormatException) {
            null
        }
    }

    /** Writes the block out as it is. False, and nothing written, when it is damaged. */
    fun copy(place: Place, to: OutputStream): Boolean {
        val packed = packed(place) ?: return false
        val header = ByteArray(BlockInfo.HEADER)
        input.seek(place.at)
        input.readFully(header)
        to.write(header)
        to.write(packed)
        return true
    }

    private fun packed(place: Place): ByteArray? {
        val bytes = ByteArray(place.info.packedLength)
        input.seek(place.at + BlockInfo.HEADER)
        input.readFully(bytes)
        return bytes.takeIf { BlockInfo.crc(it, 0, it.size) == place.info.crc }
    }

    override fun close() {
        inflater.end()
        input.close()
    }

    companion object {
        /** Calls [each] with every sample of an unpacked block. The array is used again for the next. */
        fun samples(info: BlockInfo, content: ByteArray, each: (timeNs: Long, values: DoubleArray) -> Unit) {
            var at = 0
            fun next(): Long {
                var z = 0L
                var shift = 0
                while (true) {
                    val b = content[at++].toInt()
                    z = z or ((b and 0x7F).toLong() shl shift)
                    if (b >= 0) break
                    shift += 7
                }
                return (z ushr 1) xor -(z and 1)
            }
            val times = LongArray(info.count)
            var gap = 0L
            for (i in 1 until info.count) {
                gap += next()
                times[i] = times[i - 1] + gap
            }
            val channels = Array(info.channels) {
                var v = 0L
                LongArray(info.count) { v += next(); v }
            }
            val values = DoubleArray(info.channels)
            for (i in 0 until info.count) {
                for (c in values.indices) values[c] = channels[c][i] * info.scale
                each(info.startNs + times[i] * info.stepNs, values)
            }
        }
    }
}
