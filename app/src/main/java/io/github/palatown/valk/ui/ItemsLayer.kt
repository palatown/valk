package io.github.palatown.valk.ui

import io.github.palatown.valk.data.Geometry
import io.github.palatown.valk.data.Item
import org.maplibre.android.style.expressions.Expression.all
import org.maplibre.android.style.expressions.Expression.eq
import org.maplibre.android.style.expressions.Expression.get
import org.maplibre.android.style.expressions.Expression.literal
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.circleColor
import org.maplibre.android.style.layers.PropertyFactory.circleRadius
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeColor
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeWidth
import org.maplibre.android.style.layers.PropertyFactory.lineCap
import org.maplibre.android.style.layers.PropertyFactory.lineColor
import org.maplibre.android.style.layers.PropertyFactory.lineDasharray
import org.maplibre.android.style.layers.PropertyFactory.lineJoin
import org.maplibre.android.style.layers.PropertyFactory.lineOpacity
import org.maplibre.android.style.layers.PropertyFactory.lineWidth
import org.maplibre.android.maps.Style
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.MultiLineString
import org.maplibre.geojson.Point

/** Draws the user's tracks, routes and waypoints over the base map. */
object ItemsLayer {
    private const val SOURCE = "valk-items"
    /** Line color for tracks and routes that don't set one: valk's green, from the app icon, as 0xRRGGBB. */
    const val DEFAULT_LINE_COLOR = 0x2F4F3E
    private val DEFAULT_COLOR = String.format("#%06X", DEFAULT_LINE_COLOR)

    /** Layers that can be tapped. */
    val TAPPABLE = arrayOf("valk-tracks", "valk-routes", "valk-points")

    fun install(style: Style) {
        if (style.getSource(SOURCE) != null) return
        style.addSource(GeoJsonSource(SOURCE))
        // Selection: a white casing under a wider copy of the selected line.
        style.addLayer(LineLayer("valk-sel-casing", SOURCE).withProperties(
            lineColor("#FFFFFF"), lineWidth(10f), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND),
        ).withFilter(NONE))
        style.addLayer(LineLayer("valk-tracks", SOURCE).withProperties(
            lineColor(get("color")), lineWidth(3.5f), lineOpacity(0.9f),
            lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND),
        ).withFilter(eq(get("type"), literal("track"))))
        style.addLayer(LineLayer("valk-routes", SOURCE).withProperties(
            lineColor(get("color")), lineWidth(3f), lineOpacity(0.9f),
            lineDasharray(arrayOf(2f, 1.5f)), lineJoin(Property.LINE_JOIN_ROUND),
        ).withFilter(eq(get("type"), literal("route"))))
        style.addLayer(LineLayer("valk-sel", SOURCE).withProperties(
            lineColor(get("color")), lineWidth(6f), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND),
        ).withFilter(NONE))
        style.addLayer(CircleLayer("valk-points", SOURCE).withProperties(
            circleRadius(6f), circleColor(get("color")),
            circleStrokeColor("#FFFFFF"), circleStrokeWidth(2f),
        ).withFilter(eq(get("kind"), literal("point"))))
        style.addLayer(CircleLayer("valk-sel-point", SOURCE).withProperties(
            circleRadius(10f), circleColor(get("color")), circleStrokeColor("#FFFFFF"), circleStrokeWidth(3f),
        ).withFilter(NONE))
    }

    /** Line width in dp for tracks; routes, highlight and points scale from it. */
    fun setLineWidth(style: Style, w: Float) {
        style.getLayerAs<LineLayer>("valk-tracks")?.setProperties(lineWidth(w))
        style.getLayerAs<LineLayer>("valk-routes")?.setProperties(lineWidth(w * 0.85f))
        style.getLayerAs<LineLayer>("valk-sel")?.setProperties(lineWidth(w + 2.5f))
        style.getLayerAs<LineLayer>("valk-sel-casing")?.setProperties(lineWidth(w + 6.5f))
        style.getLayerAs<CircleLayer>("valk-points")?.setProperties(circleRadius(3.5f + w * 0.7f))
        style.getLayerAs<CircleLayer>("valk-sel-point")?.setProperties(circleRadius(6.5f + w * 0.9f))
    }

    private val NONE = eq(get("id"), literal(":none:"))

    /** Highlights the item at [path], or nothing. */
    fun select(style: Style, path: String?) {
        val line = if (path == null) NONE else all(eq(get("id"), literal(path)), eq(get("kind"), literal("line")))
        val point = if (path == null) NONE else all(eq(get("id"), literal(path)), eq(get("kind"), literal("point")))
        style.getLayerAs<LineLayer>("valk-sel-casing")?.setFilter(line)
        style.getLayerAs<LineLayer>("valk-sel")?.setFilter(line)
        style.getLayerAs<CircleLayer>("valk-sel-point")?.setFilter(point)
    }

    /** Built features per item, keyed by docId + lastModified; building is the slow part. */
    private val cache = java.util.concurrent.ConcurrentHashMap<String, List<Feature>>()

    /** Builds the GeoJSON for [items]. Call off the main thread. */
    fun features(items: List<Item>): FeatureCollection {
        val all = ArrayList<Feature>(items.size)
        for (item in items) all.addAll(cache.getOrPut(item.path + "@" + item.lastModified) { build(item) })
        return FeatureCollection.fromFeatures(all)
    }

    fun show(style: Style, features: FeatureCollection) {
        style.getSourceAs<GeoJsonSource>(SOURCE)?.setGeoJson(features)
    }

    private fun build(item: Item): List<Feature> {
        val features = ArrayList<Feature>(1)
        run {
            val (lines, points) = Geometry.decode(item.geometry)
            val color = item.color?.let { String.format("#%06X", it and 0xFFFFFF) } ?: DEFAULT_COLOR
            if (lines.isNotEmpty()) {
                val coords = lines.map { l -> List(l.size / 2) { Point.fromLngLat(l[2 * it + 1].toDouble(), l[2 * it].toDouble()) } }
                val geom = if (coords.size == 1) LineString.fromLngLats(coords[0]) else MultiLineString.fromLngLats(coords)
                features.add(Feature.fromGeometry(geom).apply {
                    addStringProperty("type", item.type); addStringProperty("kind", "line")
                    addStringProperty("color", color); addStringProperty("id", item.path)
                })
            }
            for (p in points) {
                features.add(Feature.fromGeometry(Point.fromLngLat(p[1].toDouble(), p[0].toDouble())).apply {
                    addStringProperty("type", item.type); addStringProperty("kind", "point")
                    addStringProperty("color", item.color?.let { color } ?: "#F42410"); addStringProperty("id", item.path)
                })
            }
        }
        return features
    }
}
