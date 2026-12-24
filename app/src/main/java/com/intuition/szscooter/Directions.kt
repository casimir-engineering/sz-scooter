package com.intuition.szscooter

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable
import android.net.Uri
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** An app on this phone that takes a place. Those that are no [maps], such as taxis, take it for something else. */
class MapApp(val id: String, val name: CharSequence, val icon: Drawable, val intent: Intent, val maps: Boolean)

/**
 * Hands a place over to the map apps on the phone. Maps of mainland China are drawn some hundred metres off (GCJ-02):
 * an app gets the place the way it expects it, or is told which way it is given.
 */
class Directions(private val context: Context) {
    private val manager = context.packageManager
    private val prefs = context.getSharedPreferences("ui", Context.MODE_PRIVATE)

    /** The one used last comes first, then the map apps, then the others. */
    fun apps(to: Place, onFoot: Boolean, vehicle: Vehicle): List<MapApp> {
        val label = context.getString(if (vehicle == Vehicle.BICYCLE) R.string.my_bicycle else R.string.map_pin)
        val name = Uri.encode(label)
        val shifted = China.shift(to.lat, to.lon)
        fun n(v: Double) = String.format(Locale.ROOT, "%.6f", v)
        val lat = n(to.lat); val lon = n(to.lon)
        val lat2 = n(shifted.first); val lon2 = n(shifted.second)
        val found = LinkedHashMap<String, MapApp>()
        val names = Names(context)
        fun offer(id: String, link: String) {
            if (id in found || id == context.packageName) return
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(link)).setPackage(id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val target = manager.resolveActivity(intent, 0)?.activityInfo ?: return
            val own = target.applicationInfo.loadLabel(manager).toString()
            found[id] = MapApp(id, ENGLISH[id]?.takeIf { it != own && !own.contains(it) }?.let { names.both(Name(own, it)) } ?: names.both(own), target.applicationInfo.loadIcon(manager), intent, id in MAPS)
        }
        offer(AMAP, "amapuri://route/plan/?sourceApplication=szscooter&dlat=$lat&dlon=$lon&dname=$name&dev=1&t=${if (onFoot) 2 else 0}")
        offer(BAIDU, "baidumap://map/direction?destination=name:$name%7Clatlng:$lat,$lon&coord_type=wgs84" +
            "&mode=${if (onFoot) "walking" else "driving"}&src=andr.intuition.szscooter")
        offer(TENCENT, "qqmap://map/routeplan?type=${if (onFoot) "walk" else "drive"}&to=$name&tocoord=$lat2,$lon2&referer=szscooter")
        offer(GOOGLE, "https://www.google.com/maps/dir/?api=1&destination=$lat2,$lon2&travelmode=${if (onFoot) "walking" else "driving"}")
        offer(WAZE, "https://waze.com/ul?ll=$lat,$lon&navigate=yes")
        for (link in listOf("google.navigation:q=$lat,$lon&mode=${if (onFoot) "w" else "d"}", "geo:$lat,$lon?q=$lat,$lon($name)"))
            for (one in manager.queryIntentActivities(Intent(Intent.ACTION_VIEW, Uri.parse(link)), 0)) offer(one.activityInfo.packageName, link)
        if (found.isEmpty()) {
            val page = if (China.has(to.lat, to.lon)) "https://uri.amap.com/navigation?to=$lon,$lat,$name&mode=${if (onFoot) "walk" else "car"}&coordinate=wgs84&src=szscooter"
                       else "https://www.google.com/maps/dir/?api=1&destination=$lat,$lon"
            manager.resolveActivity(Intent(Intent.ACTION_VIEW, Uri.parse(page)), 0)?.activityInfo?.packageName?.let { offer(it, page) }
        }
        val last = prefs.getString("mapApp", null)
        return found.values.sortedByDescending { if (it.id == last) 2 else if (it.maps) 1 else 0 }
    }

    fun open(app: MapApp): Boolean = try {
        context.startActivity(app.intent)
        prefs.edit().putString("mapApp", app.id).apply()
        true
    } catch (_: ActivityNotFoundException) { false } catch (_: SecurityException) { false }

    companion object {
        const val AMAP = "com.autonavi.minimap"
        const val BAIDU = "com.baidu.BaiduMap"
        const val TENCENT = "com.tencent.map"
        const val GOOGLE = "com.google.android.apps.maps"
        const val WAZE = "com.waze"
        /** For the apps that call themselves by their Chinese name only. */
        private val ENGLISH = mapOf(BAIDU to "Baidu Maps", TENCENT to "Tencent Maps")
        private val MAPS = setOf(AMAP, BAIDU, TENCENT, GOOGLE, WAZE, "app.organicmaps", "net.osmand", "net.osmand.plus", "com.mapswithme.maps.pro",
            "app.comaps.google", "app.comaps.fdroid", "com.huawei.maps.app", "com.here.app.maps", "com.sygic.aura", "com.generalmagic.magicearth",
            "com.citymapper.app.release", "de.komoot.android", "com.tomtom.gplay.navapp", "ru.yandex.yandexmaps", "ru.yandex.yandexnavi",
            "com.nhn.android.nmap", "net.daum.android.map", "com.sogou.map.android.maps")

        fun meters(a: Place, b: Place): Double {
            val y = Math.toRadians(b.lat - a.lat) * 6_371_000
            val x = Math.toRadians(b.lon - a.lon) * 6_371_000 * cos(Math.toRadians((a.lat + b.lat) / 2))
            return sqrt(x * x + y * y)
        }
    }
}

/** The offset of maps in mainland China. Hong Kong, Macau and Taiwan are drawn where they are. */
internal object China {
    // The border along the Shenzhen river, from OpenStreetMap to within 60 m, then around the islands. Latitude, longitude.
    private val hongKong = doubleArrayOf(
        22.4288, 113.8691, 22.4724, 113.9478, 22.5102, 113.9952, 22.5090, 114.0001, 22.5024, 114.0076, 22.5007, 114.0112,
        22.5020, 114.0167, 22.5068, 114.0254, 22.5057, 114.0372, 22.5025, 114.0495, 22.5026, 114.0527, 22.5047, 114.0564,
        22.5105, 114.0577, 22.5133, 114.0595, 22.5166, 114.0644, 22.5192, 114.0739, 22.5298, 114.0781, 22.5324, 114.0852,
        22.5365, 114.0890, 22.5369, 114.0927, 22.5341, 114.0973, 22.5351, 114.1041, 22.5337, 114.1076, 22.5306, 114.1096,
        22.5296, 114.1122, 22.5312, 114.1156, 22.5342, 114.1168, 22.5351, 114.1202, 22.5379, 114.1223, 22.5398, 114.1254,
        22.5398, 114.1283, 22.5418, 114.1304, 22.5416, 114.1344, 22.5436, 114.1380, 22.5420, 114.1440, 22.5412, 114.1446,
        22.5418, 114.1483, 22.5442, 114.1487, 22.5469, 114.1519, 22.5480, 114.1517, 22.5479, 114.1501, 22.5487, 114.1496,
        22.5505, 114.1499, 22.5518, 114.1516, 22.5547, 114.1520, 22.5544, 114.1548, 22.5551, 114.1567, 22.5591, 114.1584,
        22.5620, 114.1615, 22.5592, 114.1635, 22.5592, 114.1651, 22.5613, 114.1679, 22.5596, 114.1709, 22.5598, 114.1771,
        22.5557, 114.1777, 22.5541, 114.1810, 22.5554, 114.1817, 22.5546, 114.1866, 22.5557, 114.1877, 22.5542, 114.1892,
        22.5544, 114.1905, 22.5560, 114.1920, 22.5554, 114.1950, 22.5570, 114.1961, 22.5566, 114.1990, 22.5575, 114.2006,
        22.5561, 114.2015, 22.5569, 114.2085, 22.5559, 114.2106, 22.5565, 114.2113, 22.5548, 114.2134, 22.5560, 114.2179,
        22.5518, 114.2213, 22.5509, 114.2243, 22.5480, 114.2269, 22.5453, 114.2254, 22.5437, 114.2263, 22.5437, 114.2336,
        22.5507, 114.2371, 22.5557, 114.2487, 22.5655, 114.2760, 22.5683, 114.3330, 22.5620, 114.4340, 22.5450, 114.4551,
        22.4687, 114.4549, 22.12, 114.50, 22.12, 113.80, 22.36, 113.83,
    )
    private val macau = doubleArrayOf(22.216, 113.528, 22.217, 113.553, 22.205, 113.60, 22.10, 113.61, 22.10, 113.550, 22.18, 113.530)

    fun has(lat: Double, lon: Double): Boolean {
        if (lon < 73.5 || lon > 135.1 || lat < 18.0 || lat > 53.6) return false
        if (lon in 119.9..122.2 && lat in 21.7..25.5) return false
        return !inside(hongKong, lat, lon) && !inside(macau, lat, lon)
    }

    private fun inside(edge: DoubleArray, lat: Double, lon: Double): Boolean {
        var odd = false
        var j = edge.size - 2
        for (i in edge.indices step 2) {
            if ((edge[i] > lat) != (edge[j] > lat) &&
                lon < (edge[j + 1] - edge[i + 1]) * (lat - edge[i]) / (edge[j] - edge[i]) + edge[i + 1]) odd = !odd
            j = i
        }
        return odd
    }

    fun shift(lat: Double, lon: Double): Pair<Double, Double> {
        if (!has(lat, lon)) return lat to lon
        val x = lon - 105; val y = lat - 35
        val waves = (20 * sin(6 * x * PI) + 20 * sin(2 * x * PI)) * 2 / 3
        val north = -100 + 2 * x + 3 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * sqrt(abs(x)) + waves +
            (20 * sin(y * PI) + 40 * sin(y / 3 * PI)) * 2 / 3 + (160 * sin(y / 12 * PI) + 320 * sin(y * PI / 30)) * 2 / 3
        val east = 300 + x + 2 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * sqrt(abs(x)) + waves +
            (20 * sin(x * PI) + 40 * sin(x / 3 * PI)) * 2 / 3 + (150 * sin(x / 12 * PI) + 300 * sin(x / 30 * PI)) * 2 / 3
        val a = 6378245.0; val e = 0.00669342162296594323
        val rad = lat / 180 * PI
        val m = 1 - e * sin(rad) * sin(rad)
        return (lat + north * 180 / (a * (1 - e) / (m * sqrt(m)) * PI)) to (lon + east * 180 / (a / sqrt(m) * cos(rad) * PI))
    }
}
