package com.intuition.szscooter

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.asinh
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.tan

/**
 * The road and the quarter a place is in, read from the same piece of map that is drawn around it, so nobody is told
 * more than the map already asks for. The last answer is kept: a parked scooter does not move.
 */
class PlaceFinder(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("ui", Context.MODE_PRIVATE)

    private fun key(p: Place) = "%.5f,%.5f".format(java.util.Locale.ROOT, p.lat, p.lon)

    fun known(place: Place): List<Name>? {
        val o = prefs.getString("placeName", null)?.let(::JSONObject)?.takeIf { it.optString("at") == key(place) } ?: return null
        val names = o.getJSONArray("names")
        return List(names.length()) { i -> names.getJSONArray(i).let { Name(it.getString(0), it.optString(1).ifEmpty { null }) } }
    }

    /** [found] comes on the main thread, and only if there is something to say. */
    fun find(place: Place, found: (List<Name>) -> Unit) {
        known(place)?.let { return found(it) }
        worker.execute {
            val names = try { look(place) } catch (_: Exception) { return@execute } // Offline: another time.
            if (names.isEmpty()) return@execute
            val list = JSONArray(names.map { JSONArray(listOf(it.local, it.english.orEmpty())) })
            prefs.edit().putString("placeName", JSONObject().put("at", key(place)).put("names", list).toString()).apply()
            main.post { found(names) }
        }
    }

    private fun get(url: String): ByteArray {
        val http = URL(url).openConnection() as HttpURLConnection
        http.connectTimeout = 8_000; http.readTimeout = 15_000
        http.setRequestProperty("User-Agent", "SZScooter")
        try { return http.inputStream.use { it.readBytes() } } finally { http.disconnect() }
    }

    private fun look(place: Place): List<Name> {
        val address = JSONObject(get("https://tiles.openfreemap.org/planet").decodeToString()).getJSONArray("tiles").getString(0)
        val n = 1 shl ZOOM
        val x = (place.lon + 180) / 360 * n
        val y = (1 - asinh(tan(Math.toRadians(place.lat))) / PI) / 2 * n
        val tile = get(address.replace("{z}", "$ZOOM").replace("{x}", "${floor(x).toInt()}").replace("{y}", "${floor(y).toInt()}"))
        val meters = 40_075_016.7 * cos(Math.toRadians(place.lat)) / n
        val things = VectorTile.read(tile, setOf("transportation_name", "place"), x - floor(x), y - floor(y))
        val road = things.filter { it.layer == "transportation_name" && it.tags["class"] !in NO_ROADS && it.distance * meters < 150 }.minByOrNull { it.distance }
        val quarter = things.filter { it.layer == "place" && it.tags["class"] in QUARTERS && it.distance * meters < 2000 }.minByOrNull { it.distance }
        return listOfNotNull(road, quarter).mapNotNull { name(it.tags) }.distinctBy { it.local }
    }

    private fun name(tags: Map<String, String>): Name? {
        val local = tags["name:nonlatin"] ?: tags["name"] ?: return null
        return Name(local, tags["name:en"] ?: tags["name:latin"] ?: Names.spell(local))
    }

    private companion object {
        const val ZOOM = 14
        val NO_ROADS = setOf("path", "track", "rail", "transit", "ferry", "aerialway")
        val QUARTERS = setOf("suburb", "quarter", "neighbourhood", "village", "hamlet", "town")
        val worker = Executors.newSingleThreadExecutor { Thread(it, "places") }
        val main = Handler(Looper.getMainLooper())
    }
}

/** Reads what has a name out of a Mapbox vector tile (protobuf), with the distance to one point in tile widths. */
private object VectorTile {
    class Thing(val layer: String, val tags: Map<String, String>, val distance: Double)

    private class Reader(val bytes: ByteArray, var at: Int, val end: Int) {
        fun varint(): Long {
            var v = 0L; var shift = 0
            while (true) { val b = bytes[at++].toInt(); v = v or ((b and 127).toLong() shl shift); if (b >= 0) return v; shift += 7 }
        }
        /** The field's number and its content: a Reader for anything with a length, otherwise null. */
        inline fun each(take: (Int, Reader?) -> Unit) {
            while (at < end) {
                val key = varint().toInt()
                when (key and 7) {
                    0 -> { varint(); take(key ushr 3, null) }
                    1 -> at += 8
                    5 -> at += 4
                    2 -> { val n = varint().toInt(); val r = Reader(bytes, at, at + n); at += n; take(key ushr 3, r) }
                    else -> error("not a tile")
                }
            }
        }
        fun text() = String(bytes, at, end - at)
        fun numbers() = ArrayList<Int>().also { while (at < end) it += varint().toInt() }
    }

    fun read(tile: ByteArray, wanted: Set<String>, x: Double, y: Double): List<Thing> {
        val out = ArrayList<Thing>()
        Reader(tile, 0, tile.size).each { field, layer ->
            if (field != 3 || layer == null) return@each
            var name = ""
            val keys = ArrayList<String>(); val values = ArrayList<String>(); val features = ArrayList<Reader>()
            layer.each { f, r ->
                if (r != null) when (f) {
                    1 -> name = r.text()
                    2 -> features += r
                    3 -> keys += r.text()
                    // Only words matter here; a number still takes its place in the list.
                    4 -> { var word = ""; r.each { g, s -> if (g == 1 && s != null) word = s.text() }; values += word }
                }
            }
            if (name !in wanted) return@each
            for (feature in features) {
                var tags = emptyList<Int>(); var shape = emptyList<Int>()
                feature.each { f, r -> if (f == 2 && r != null) tags = r.numbers() else if (f == 4 && r != null) shape = r.numbers() }
                val named = tags.chunked(2).associate { (k, v) -> keys[k] to values[v] }.filterValues(String::isNotEmpty)
                if ("name" in named) out += Thing(name, named, distance(shape, x * 4096, y * 4096) / 4096)
            }
        }
        return out
    }

    private fun distance(shape: List<Int>, px: Double, py: Double): Double {
        var best = Double.MAX_VALUE
        var x = 0; var y = 0; var i = 0
        fun step(v: Int) = (v ushr 1) xor -(v and 1)
        while (i < shape.size) {
            val command = shape[i] and 7; val count = shape[i] ushr 3
            i++
            if (command == 7) continue
            repeat(count) {
                val fromX = x; val fromY = y
                x += step(shape[i]); y += step(shape[i + 1]); i += 2
                val dx = (x - fromX).toDouble(); val dy = (y - fromY).toDouble()
                val length = dx * dx + dy * dy
                val t = if (command == 2 && length > 0) (((px - fromX) * dx + (py - fromY) * dy) / length).coerceIn(0.0, 1.0) else 1.0
                best = minOf(best, hypot(px - fromX - t * dx, py - fromY - t * dy))
            }
        }
        return best
    }
}
