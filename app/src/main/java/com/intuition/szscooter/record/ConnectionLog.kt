package com.intuition.szscooter.record

import android.content.Context
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Callable
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** What the connection to the battery did, always kept, in two files that take turns; about 1 MB in all. */
internal class ConnectionLog(context: Context) {
    private val newer = File(context.filesDir, "connection.log")
    private val older = File(context.filesDir, "connection-1.log")
    private val disk = ThreadPoolExecutor(
        1, 1, 0, TimeUnit.SECONDS, ArrayBlockingQueue(2_000), { Thread(it, "connection-log") },
        ThreadPoolExecutor.DiscardPolicy(),
    )

    /** The text must have gone through [clean]. */
    fun add(text: String) {
        val now = System.currentTimeMillis()
        disk.execute {
            try {
                if (newer.length() > HALF) {
                    older.delete()
                    newer.renameTo(older)
                }
                FileOutputStream(newer, true).use {
                    it.write("$now\t${LOCAL.format(Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()))}\t$text\n".encodeToByteArray())
                }
            } catch (e: IOException) {
                Log.w(TAG, "Could not write the connection log", e)
            }
        }
    }

    /** Not on the main thread. */
    fun copy(to: OutputStream) {
        val both = disk.submit(Callable {
            listOf(older, newer).map { if (it.exists()) it.readBytes() else ByteArray(0) }
        }).get(10, TimeUnit.SECONDS)
        both.forEach(to::write)
    }

    companion object {
        private const val TAG = "SzScooterLog"
        private const val HALF = 512L shl 10
        private val ADDRESS = Regex("(?:[0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}")
        private val LOCAL = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT)

        /** One line, with [secret] blanked out and a battery's address replaced by its short code. */
        fun clean(text: String, secret: String?): String {
            var clean = text.replace('\n', ' ').replace('\r', ' ')
            if (!secret.isNullOrEmpty()) clean = clean.replace(secret, "***")
            return ADDRESS.replace(clean) { "battery ${code(it.value)}" }
        }

        /** Tells batteries apart without giving their address away. */
        fun code(address: String): String =
            MessageDigest.getInstance("SHA-256").digest(address.filter(Char::isLetterOrDigit).uppercase(Locale.ROOT).encodeToByteArray())
                .take(4).joinToString("") { "%02x".format(Locale.ROOT, it) }
    }
}
