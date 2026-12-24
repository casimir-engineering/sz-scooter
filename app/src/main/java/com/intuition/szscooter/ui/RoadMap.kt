package com.intuition.szscooter.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.net.ConnectivityManager
import android.net.Uri
import android.view.Gravity
import android.view.MotionEvent
import android.widget.FrameLayout
import com.intuition.szscooter.Name
import com.intuition.szscooter.Names
import com.intuition.szscooter.Place
import com.intuition.szscooter.R
import com.intuition.szscooter.core.TracePoint
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.json.JSONObject
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.style.sources.VectorSource
import java.util.Locale
import kotlin.math.max

/**
 * The map in the colours of the sign, with a ride on it, the scooter and the phone. The road and the pins need no
 * internet; the streets under them come from OpenFreeMap.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class RoadMap(private val look: Look, private val scale: ColorScale, private val still: Boolean) : FrameLayout(look.context) {
    private val view: MapView
    private var map: MapLibreMap? = null
    private var style: Style? = null
    private var ride: List<TracePoint> = emptyList()
    private var parking: Place? = null
    private var here: Place? = null
    private var aim: (() -> Unit)? = null
    private var started = false
    private val names = Names(look.context)
    private val mapStyle = MapStyle(look)
    private val spelled = HashMap<String, String>()
    private val offline = look.text(15f, look.medium, look.ink).apply {
        setText(R.string.map_offline)
        background = look.shape(10f, look.panel)
        setPadding(look.dp(12), look.dp(8), look.dp(12), look.dp(8))
    }

    init {
        MapLibre.getInstance(look.context.applicationContext)
        // As a texture it moves and clips with everything around it, into the floating window too.
        val options = MapLibreMapOptions.createFromAttributes(look.context).textureMode(true)
            .logoEnabled(false).attributionEnabled(false).compassEnabled(false)
            .foregroundLoadColor(look.ground).minZoomPreference(3.0).maxZoomPreference(19.0)
        view = MapView(look.context, options)
        view.onCreate(null)
        addView(view, LayoutParams(-1, -1))
        // The map data's licence asks for these words where the map is.
        addView(look.text(12f, look.medium, look.ink2).apply {
            text = "OpenFreeMap © OpenMapTiles, data from OpenStreetMap"
            setPadding(look.dp(10), look.dp(10), look.dp(10), look.dp(6))
            setShadowLayer(look.dp(3f), 0f, 0f, look.ground)
            if (!still) setOnClickListener {
                try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.openstreetmap.org/copyright"))) } catch (_: Exception) {}
            }
        }, LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START))
        addView(offline, LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = look.dp(12) })
        offline.show(false)
        if (still) for (i in 0 until childCount) getChildAt(i).importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        if (still) { outlineProvider = Rounded(look.dp(14f)); clipToOutline = true; foreground = look.shape(14f, null, look.line) }
        view.addOnDidBecomeIdleListener { spellNames() }
        view.getMapAsync { m ->
            map = m
            m.uiSettings.setAllGesturesEnabled(!still)
            m.uiSettings.isRotateGesturesEnabled = false
            m.uiSettings.isTiltGesturesEnabled = false
            if (!still) m.addOnMapClickListener { at -> tapped(m, at); true }
            m.setStyle(Style.Builder().fromJson(mapStyle.json())) { s ->
                s.addImage("parking", sign())
                style = s
                draw(); aim?.invoke()
            }
        }
    }

    /** Someone tapped the name of a street or a place. */
    var onName: (String) -> Unit = {}

    private fun tapped(m: MapLibreMap, at: LatLng) {
        val p = m.projection.toScreenLocation(at)
        val finger = look.dp(18f)
        val hit = m.queryRenderedFeatures(RectF(p.x - finger, p.y - finger, p.x + finger, p.y + finger), *MapStyle.NAMED).firstOrNull() ?: return
        fun word(key: String) = if (hit.hasNonNullValueForProperty(key)) hit.getStringProperty(key) else null
        val local = word("name:nonlatin") ?: word("name") ?: return
        onName(names.both(Name(local, word("name:en") ?: word("name:latin") ?: Names.spell(local))))
    }

    /** Smaller places often have only their Chinese name on the map: those get their English one here. */
    private fun spellNames() {
        val m = map ?: return
        val center = m.cameraPosition.target ?: return
        // The same signs sound different in Japan and Korea.
        if (names.chinese || center.longitude !in 73.0..135.0 || center.latitude !in 18.0..54.0 || center.longitude > 124.5 && center.latitude < 39) return
        val earth = style?.getSourceAs<VectorSource>("earth") ?: return
        val more = earth.querySourceFeatures(arrayOf("place", "transportation_name", "poi"), UNSPELLED)
            .mapNotNullTo(HashSet()) { it.getStringProperty("name:nonlatin") } - spelled.keys
        if (more.isEmpty()) return
        if (spelled.size + more.size > 3000) spelled.clear()
        for (name in more) spelled[name] = Names.spell(name) ?: name
        val known = spelled.filter { it.key != it.value }
        for (id in MapStyle.NAMED) style?.getLayer(id)?.setProperties(PropertyFactory.textField(Expression.Converter.convert(mapStyle.words(id, known))))
    }

    /** A picture of the map lets every touch through to what it lies in. */
    override fun onInterceptTouchEvent(e: MotionEvent) = still

    fun start() {
        if (started) return
        started = true
        view.onStart(); view.onResume()
        val net = context.getSystemService(ConnectivityManager::class.java)
        offline.show(net.activeNetwork == null)
    }

    fun stop() {
        if (!started) return
        started = false
        view.onPause(); view.onStop()
    }

    fun close() { stop(); aim = null; view.onDestroy(); removeView(view) }

    fun set(ride: List<TracePoint>, parking: Place?) { this.ride = ride; this.parking = parking; draw() }

    fun here(place: Place?) {
        if (place == here) return
        here = place
        source("here", point(place))
    }

    /** Close around one place, once the map is there. */
    fun lookAt(place: Place, zoom: Double = 16.0, glide: Boolean = false) = towards {
        val to = CameraUpdateFactory.newLatLngZoom(LatLng(place.lat, place.lon), zoom)
        if (glide) map?.animateCamera(to, 500) else map?.moveCamera(to)
    }

    fun lookAt(points: List<Pair<Double, Double>>, glide: Boolean = false) {
        if (points.isEmpty()) return
        val south = points.minOf { it.first }; val north = points.maxOf { it.first }
        val west = points.minOf { it.second }; val east = points.maxOf { it.second }
        if (max(north - south, east - west) < 0.002) return lookAt(Place((south + north) / 2, (west + east) / 2, 0), glide = glide)
        towards {
            val room = look.dp(if (still) 34 else 48)
            val to = CameraUpdateFactory.newLatLngBounds(LatLngBounds.from(north, east, south, west), room, room, room, room)
            if (glide) map?.animateCamera(to, 500) else map?.moveCamera(to)
        }
    }

    private fun towards(move: () -> Unit) {
        aim = { if (width > 0) { aim = null; move() } }
        if (style != null) aim?.invoke()
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (style != null && aim != null) post { aim?.invoke() }
    }

    // ---------- What is drawn on it ----------

    private fun source(id: String, json: String) { style?.getSourceAs<GeoJsonSource>(id)?.setGeoJson(json) }

    private fun draw() {
        if (style == null) return
        source("ride", road()); source("start", point(ride.firstOrNull()?.let { Place(it.lat, it.lon, 0) }.takeIf { ride.size > 1 }))
        source("end", point(ride.lastOrNull()?.let { Place(it.lat, it.lon, 0) }.takeIf { ride.size > 1 && parking == null }))
        source("parking", point(parking)); source("here", point(here))
    }

    private fun point(p: Place?) = if (p == null) NOTHING else
        """{"type":"Feature","properties":{},"geometry":{"type":"Point","coordinates":${at(p.lat, p.lon)}}}"""

    private fun at(lat: Double, lon: Double) = String.format(Locale.ROOT, "[%.6f,%.6f]", lon, lat)

    /** In the colors of the scale, like the profile of the ride. */
    private fun road(): String {
        if (ride.size < 2) return NOTHING
        val values = scale.values(ride)
        return ride.indices.drop(1).joinToString(",", """{"type":"FeatureCollection","features":[""", "]}") { i ->
            val color = String.format(Locale.ROOT, "#%06X", scale.color(scale.shade(values[i])) and 0xFFFFFF)
            val a = ride[i - 1]; val b = ride[i]
            """{"type":"Feature","properties":{"color":"$color"},"geometry":{"type":"LineString","coordinates":[${at(a.lat, a.lon)},${at(b.lat, b.lon)}]}}"""
        }
    }

    /** The parking sign everyone knows, turned over so that it stands out on a blue map. */
    private fun sign(): Bitmap {
        val side = look.dp(44); val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap); val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val blue = look.context.getColor(R.color.sign_blue)
        val r = RectF(0f, 0f, side.toFloat(), side.toFloat())
        paint.color = blue; canvas.drawRoundRect(r, look.dp(11f), look.dp(11f), paint)
        r.inset(look.dp(2.5f), look.dp(2.5f))
        paint.color = 0xFFFFFFFF.toInt(); canvas.drawRoundRect(r, look.dp(8.5f), look.dp(8.5f), paint)
        val text = look.paint(look.bold, look.dp(34f), blue)
        canvas.drawText("P", side / 2f - text.measureText("P") / 2, side / 2f + text.textSize * CAP / 2, text)
        return bitmap
    }

    private class Rounded(private val radius: Float) : android.view.ViewOutlineProvider() {
        override fun getOutline(view: android.view.View, outline: android.graphics.Outline) = outline.setRoundRect(0, 0, view.width, view.height, radius)
    }

    private companion object {
        val UNSPELLED: Expression = Expression.Converter.convert("""["all",["has","name:nonlatin"],["!",["has","name:latin"]]]""")
        const val NOTHING = """{"type":"FeatureCollection","features":[]}"""
    }
}

/** Streets, water and names in the sign's colours; follows day and night with it. */
private class MapStyle(private val look: Look) {
    companion object { val NAMED = arrayOf("street-name", "stop-name", "quarter", "town", "city", "country") }

    private val night = look.context.resources.configuration.uiMode and 0x30 == 0x20
    private fun pick(day: String, night: String) = if (this.night) night else day
    private val land = pick("#0A4DB3", "#07122A")
    private val water = pick("#073A8C", "#030814")
    private val green = pick("#0D57B4", "#0A1B2F")
    private val built = pick("#1158C4", "#0D1D3B")
    private val lane = pick("#3F79D0", "#1C3258")
    private val street = pick("#6496E0", "#294676")
    private val main = pick("#8FB6EE", "#3A5F9B")
    private val rail = pick("#2C68C4", "#1A2D50")
    private val name = pick("#FFFFFF", "#C7D6F2")
    private val name2 = pick("#D6E5FF", "#8FA6CC")

    /** The local name with the English one in brackets. [spelled] has the English for names the map has none for. */
    fun words(layer: String, spelled: Map<String, String> = emptyMap()): String {
        if (Names(look.context).chinese) return """["coalesce",["get","name:zh-Hans"],["get","name:zh"],["get","name"]]"""
        val gap = if (layer == "street-name") " " else "\n"
        val more = if (spelled.isEmpty()) "" else spelled.entries.joinToString(",", """["has","name:nonlatin"],["match",["to-string",["get","name:nonlatin"]],""",
            ""","",["get","name:nonlatin"],["get","name:nonlatin"]],""") { (local, english) -> JSONObject.quote(local) + "," + JSONObject.quote("$local$gap($english)") }
        return """["case",["all",["has","name:nonlatin"],["has","name:latin"]],["concat",["get","name:nonlatin"],${JSONObject.quote("$gap(")},["get","name:latin"],")"],""" +
            more + """["coalesce",["get","name:en"],["get","name:latin"],["get","name"]]]"""
    }

    private fun fill(id: String, layer: String, color: String, filter: String = "", min: Int = 0) =
        """{"id":"$id","type":"fill","source":"earth","source-layer":"$layer","minzoom":$min${part("filter", filter)},"paint":{"fill-color":"$color"}}"""

    private fun part(key: String, value: String) = if (value.isEmpty()) "" else ",\"$key\":$value"

    /** [widths] are zoom and width by turns. */
    private fun road(id: String, classes: String, color: String, widths: String, min: Int) =
        """{"id":"$id","type":"line","source":"earth","source-layer":"transportation","minzoom":$min,"filter":["in",["get","class"],["literal",[$classes]]],""" +
            """"layout":{"line-cap":"round","line-join":"round"},"paint":{"line-color":"$color","line-width":["interpolate",["exponential",1.5],["zoom"],$widths]}}"""

    private fun place(id: String, classes: String, size: String, color: String, font: String, min: Int, max: Int) =
        """{"id":"$id","type":"symbol","source":"earth","source-layer":"place","minzoom":$min,"maxzoom":$max,"filter":["in",["get","class"],["literal",[$classes]]],""" +
            """"layout":{"text-field":${words(id)},"text-font":["Noto Sans $font"],"text-size":["interpolate",["linear"],["zoom"],$size],"text-max-width":9},""" +
            """"paint":{"text-color":"$color","text-halo-color":"$land","text-halo-width":1.4}}"""

    /** Without the tolerance of 0 the map leaves out short stretches of the ride when seen from afar. */
    private fun own(id: String) = """"$id":{"type":"geojson","tolerance":0,"data":{"type":"FeatureCollection","features":[]}}"""

    private fun dot(id: String, radius: Float, fill: String, ring: String, width: Float) =
        """{"id":"$id","type":"circle","source":"$id","paint":{"circle-radius":$radius,"circle-color":"$fill","circle-stroke-color":"$ring","circle-stroke-width":$width}}"""

    fun json(): String {
        val casing = if (night) "#000000" else "#06327A"
        val layers = listOf(
            """{"id":"land","type":"background","paint":{"background-color":"$land"}}""",
            fill("wood", "landcover", green, """["in",["get","class"],["literal",["wood","grass"]]]"""),
            fill("park", "park", green),
            fill("water", "water", water),
            """{"id":"river","type":"line","source":"earth","source-layer":"waterway","minzoom":11,"paint":{"line-color":"$water","line-width":["interpolate",["linear"],["zoom"],11,1,17,6]}}""",
            fill("building", "building", built, min = 14),
            road("rail", """"rail","transit"""", rail, "11,0.6,18,3", 11),
            road("path", """"path","pedestrian","track"""", lane, "15,0.8,19,5", 15),
            road("lane", """"minor","service"""", lane, "13,0.6,16,3.5,19,16", 13),
            road("street", """"secondary","tertiary"""", street, "10,0.7,14,2.6,16,6,19,24", 10),
            road("main", """"primary","trunk"""", main, "8,0.8,13,2.6,16,8,19,30", 8),
            road("motorway", """"motorway"""", main, "6,0.8,13,3.2,16,9,19,32", 6),
            """{"id":"street-name","type":"symbol","source":"earth","source-layer":"transportation_name","minzoom":14,"layout":{"symbol-placement":"line","symbol-spacing":320,"text-field":${words("street-name")},"text-font":["Noto Sans Regular"],"text-size":["interpolate",["linear"],["zoom"],14,12,18,15]},"paint":{"text-color":"$name2","text-halo-color":"$land","text-halo-width":1.4}}""",
            """{"id":"stop-name","type":"symbol","source":"earth","source-layer":"poi","minzoom":14,"filter":["any",["==",["get","class"],"railway"],["<=",["get","rank"],["step",["zoom"],4,16,12,17,40]]],"layout":{"text-field":${words("stop-name")},"text-font":["Noto Sans Regular"],"text-size":12,"text-max-width":8},"paint":{"text-color":"$name2","text-halo-color":"$land","text-halo-width":1.4}}""",
            place("quarter", """"suburb","quarter","neighbourhood","village","hamlet"""", "11,12,15,15", name2, "Regular", 11, 16),
            place("town", """"town"""", "8,13,14,18", name, "Regular", 8, 15),
            place("city", """"city"""", "4,13,12,22", name, "Bold", 4, 14),
            place("country", """"country"""", "2,13,6,18", name, "Bold", 1, 7),
            """{"id":"ride-edge","type":"line","source":"ride","layout":{"line-cap":"round","line-join":"round"},"paint":{"line-color":"$casing","line-width":["interpolate",["linear"],["zoom"],10,6,16,11]}}""",
            """{"id":"ride","type":"line","source":"ride","layout":{"line-cap":"round","line-join":"round"},"paint":{"line-color":["get","color"],"line-width":["interpolate",["linear"],["zoom"],10,3,16,6]}}""",
            dot("start", 5f, casing, "#FFFFFF", 3f),
            dot("end", 6f, "#FFFFFF", casing, 3f),
            dot("here", 8f, "#2FD36B", "#FFFFFF", 3f),
            """{"id":"parking","type":"symbol","source":"parking","layout":{"icon-image":"parking","icon-allow-overlap":true,"icon-ignore-placement":true}}""",
        )
        return """{"version":8,"glyphs":"https://tiles.openfreemap.org/fonts/{fontstack}/{range}.pbf","sources":{"earth":{"type":"vector","url":"https://tiles.openfreemap.org/planet"},""" +
            listOf("ride", "start", "end", "parking", "here").joinToString(",", transform = ::own) + """},"layers":[${layers.joinToString(",")}]}"""
    }
}
