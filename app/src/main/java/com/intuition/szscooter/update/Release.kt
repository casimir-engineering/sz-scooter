package com.intuition.szscooter.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import com.intuition.szscooter.BuildConfig
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/** What came is not what was published. */
internal class Untrusted : Exception()
internal class Stopped : Exception()

/** One published version, as its signed description tells it. The same format as SZ Chat's. */
internal data class Release(val build: Int, val version: String, val size: Long, val sha256: String, val notes: String) {

    /** The description vouches for the file, and the file must carry the signature of the app that is installed. */
    fun verify(context: Context, file: File) {
        if (file.length() != size) throw Untrusted()
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(BUFFER)
            while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
        }
        if (digest.digest().joinToString("") { "%02x".format(it) } != sha256) throw Untrusted()
        val manager = context.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        fun signers(info: PackageInfo) = info.signingInfo?.apkContentsSigners?.toSet().orEmpty()
        val ours = manager.getPackageInfo(context.packageName, flags)
        val next = manager.getPackageArchiveInfo(file.absolutePath, flags) ?: throw Untrusted()
        if (next.packageName != context.packageName || next.longVersionCode != build.toLong() ||
            next.longVersionCode <= ours.longVersionCode || signers(ours).isEmpty() || signers(next) != signers(ours) ||
            (next.applicationInfo?.minSdkVersion ?: Int.MAX_VALUE) > Build.VERSION.SDK_INT) throw Untrusted()
    }

    /** Goes on where an earlier try stopped, whichever source that was: the whole file is checked at the end. */
    fun download(source: Source, part: File, active: () -> Boolean, progress: (Long) -> Unit) {
        if (part.length() > size) part.delete()
        while (part.length() < size) {
            if (!active()) throw Stopped()
            val offset = part.length()
            val http = source.open(APK, offset, build)
            try {
                val status = http.responseCode
                val wrongRange = status == 206 && http.getHeaderField("Content-Range") != "bytes $offset-${size - 1}/$size"
                if (status == 416 || wrongRange) {
                    if (offset == 0L || !part.delete()) throw Untrusted()
                    continue
                }
                if (status != 200 && status != 206) throw IOException("status $status")
                receive(http, part, if (status == 200) 0 else offset, active, progress)
            } finally { http.disconnect() }
        }
    }

    private fun receive(http: HttpURLConnection, part: File, offset: Long, active: () -> Boolean, progress: (Long) -> Unit) {
        if (http.contentLengthLong > size - offset) throw Untrusted()
        if (part.parentFile!!.usableSpace < size - offset + 8_000_000) throw IOException("no room")
        http.inputStream.use { input ->
            FileOutputStream(part, offset > 0).use { out ->
                val buffer = ByteArray(BUFFER)
                var total = offset
                while (true) {
                    if (!active()) throw Stopped()
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                    if (total > size) throw Untrusted()
                    out.write(buffer, 0, n)
                    progress(total)
                }
                out.fd.sync()
                if (total != size) throw IOException("cut short")
            }
        }
    }

    companion object {
        const val FEED = "SZScooter-android.json"
        const val APK = "SZScooter.apk"
        const val MAX_FEED = 16 * 1024
        private const val MAX_APK = 256L * 1024 * 1024
        private const val BUFFER = 64 * 1024

        fun parse(envelope: String): Release = try {
            val outer = JSONObject(envelope)
            val base64 = Base64.getDecoder()
            val payload = base64.decode(outer.getString("payload"))
            val signature = Signature.getInstance("SHA256withECDSA")
            signature.initVerify(KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(base64.decode(BuildConfig.UPDATE_KEY))))
            signature.update(payload)
            require(signature.verify(base64.decode(outer.getString("signature"))))
            val o = JSONObject(payload.decodeToString(throwOnInvalidSequence = true))
            require(o.getInt("schema") == 1 && o.getString("platform") == "android")
            Release(o.getInt("build"), o.getString("version"), o.getLong("size"), o.getString("sha256"), o.getString("notes")).also {
                require(it.build > 0 && it.size in 1..MAX_APK && it.sha256.matches(Regex("[0-9a-f]{64}")) &&
                    it.version.length in 1..64 && it.version.none(Char::isISOControl) && it.notes.length <= 1000)
            }
        } catch (_: Exception) { throw Untrusted() }
    }
}

/** GitHub, or one of the two mirrors for where GitHub does not open. No answer can name another address. */
internal class Source(private val mirror: String?) {
    private val origin = URL(BuildConfig.UPDATE_BASE)
    /** The release behind "latest", so that description and file are of the same one. */
    private var tagged: URL? = null

    fun open(name: String, offset: Long = 0, build: Int? = null): HttpURLConnection {
        var url = if (mirror != null) URL(mirror + (if (build == null) "latest/" else "builds/$build/") + name) else URL(tagged ?: origin, name)
        repeat(5) {
            val http = url.openConnection() as HttpURLConnection
            http.connectTimeout = 6_000
            http.readTimeout = if (build == null) 8_000 else 30_000
            http.instanceFollowRedirects = false
            http.useCaches = false
            http.setRequestProperty("User-Agent", "SZScooter")
            http.setRequestProperty("Accept-Encoding", "identity")
            http.setRequestProperty("Cache-Control", "no-cache")
            if (offset > 0) http.setRequestProperty("Range", "bytes=$offset-")
            val status = try { http.responseCode } catch (e: IOException) { http.disconnect(); throw e }
            if (status !in REDIRECTS) return http
            val to = http.getHeaderField("Location")
            http.disconnect()
            if (mirror != null || to == null) throw Untrusted()
            url = URL(url, to)
            if (!allowed(url)) throw Untrusted()
            if (url.host == origin.host && url.path.startsWith(TAGGED)) tagged = URL(url, ".")
        }
        throw Untrusted()
    }

    fun feed(): String {
        val http = open(Release.FEED)
        try {
            if (http.responseCode != 200) throw IOException("no description")
            val bytes = http.inputStream.use { it.readNBytes(Release.MAX_FEED + 1) }
            if (bytes.size > Release.MAX_FEED) throw Untrusted()
            return bytes.decodeToString()
        } finally { http.disconnect() }
    }

    private fun allowed(url: URL): Boolean {
        if (BuildConfig.UPDATE_TEST) return url.authority == origin.authority
        if (url.protocol != "https" || url.userInfo != null || url.port !in listOf(-1, 443)) return false
        return url.host in FILES || url.host == "github.com" && url.path.startsWith(TAGGED)
    }

    companion object {
        private val REDIRECTS = listOf(301, 302, 303, 307, 308)
        private val FILES = listOf("release-assets.githubusercontent.com", "objects.githubusercontent.com")
        private const val TAGGED = "/casimir-engineering/sz-scooter/releases/download/"
        private val MIRRORS = listOf("https://friends.meerkat.orgabots.com/sz-scooter/", "https://friends-iroh.numberslabs.com/sz-scooter/")

        fun all() = listOf(Source(null)) + if (BuildConfig.UPDATE_TEST) emptyList() else MIRRORS.map(::Source)
    }
}

/** A login page of a Wi-Fi also answers: the first source that proves itself counts, or else the most telling failure. */
internal fun <T> List<Source>.firstGood(attempt: (Source) -> T): T {
    var failure: Exception? = null
    for (source in this) try { return attempt(source) }
        catch (e: Untrusted) { failure = e }
        catch (e: IOException) { if (failure == null) failure = e }
    throw failure ?: IOException("no source")
}
