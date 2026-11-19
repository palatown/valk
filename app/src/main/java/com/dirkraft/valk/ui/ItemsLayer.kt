package com.dirkraft.valk.ui

import com.dirkraft.valk.data.Geometry
import com.dirkraft.valk.data.Item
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
    private const val DEFAULT_COLOR = "#5726C2" // Gaia's default track purple

    fun install(style: Style) {
        if (style.getSource(SOURCE) != null) return
        style.addSource(GeoJsonSource(SOURCE))
        style.addLayer(LineLayer("valk-tracks", SOURCE).withProperties(
            lineColor(get("color")), lineWidth(3.5f), lineOpacity(0.9f),
            lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND),
        ).withFilter(eq(get("type"), literal("track"))))
        style.addLayer(LineLayer("valk-routes", SOURCE).withProperties(
            lineColor(get("color")), lineWidth(3f), lineOpacity(0.9f),
            lineDasharray(arrayOf(2f, 1.5f)), lineJoin(Property.LINE_JOIN_ROUND),
        ).withFilter(eq(get("type"), literal("route"))))
        style.addLayer(CircleLayer("valk-points", SOURCE).withProperties(
            circleRadius(6f), circleColor(get("color")),
            circleStrokeColor("#FFFFFF"), circleStrokeWidth(2f),
        ).withFilter(eq(get("kind"), literal("point"))))
    }

    /** Built features per item, keyed by docId + lastModified; building is the slow part. */
    private val cache = java.util.concurrent.ConcurrentHashMap<String, List<Feature>>()

    /** Builds the GeoJSON for [items]. Call off the main thread. */
    fun features(items: List<Item>): FeatureCollection {
        val all = ArrayList<Feature>(items.size)
        for (item in items) all.addAll(cache.getOrPut(item.docId + "@" + item.lastModified) { build(item) })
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
                    addStringProperty("color", color); addStringProperty("id", item.docId)
                })
            }
            for (p in points) {
                features.add(Feature.fromGeometry(Point.fromLngLat(p[1].toDouble(), p[0].toDouble())).apply {
                    addStringProperty("type", item.type); addStringProperty("kind", "point")
                    addStringProperty("color", item.color?.let { color } ?: "#F42410"); addStringProperty("id", item.docId)
                })
            }
        }
        return features
    }
}
