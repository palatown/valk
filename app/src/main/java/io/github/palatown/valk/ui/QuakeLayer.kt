package io.github.palatown.valk.ui

import io.github.palatown.valk.data.QuakeFeed
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.expressions.Expression.coalesce
import org.maplibre.android.style.expressions.Expression.concat
import org.maplibre.android.style.expressions.Expression.eq
import org.maplibre.android.style.expressions.Expression.get
import org.maplibre.android.style.expressions.Expression.gte
import org.maplibre.android.style.expressions.Expression.interpolate
import org.maplibre.android.style.expressions.Expression.linear
import org.maplibre.android.style.expressions.Expression.literal
import org.maplibre.android.style.expressions.Expression.numberFormat
import org.maplibre.android.style.expressions.Expression.stop
import org.maplibre.android.style.expressions.Expression.NumberFormatOption
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.circleColor
import org.maplibre.android.style.layers.PropertyFactory.circleOpacity
import org.maplibre.android.style.layers.PropertyFactory.circleRadius
import org.maplibre.android.style.layers.PropertyFactory.circleSortKey
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeColor
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeWidth
import org.maplibre.android.style.layers.PropertyFactory.textAnchor
import org.maplibre.android.style.layers.PropertyFactory.textColor
import org.maplibre.android.style.layers.PropertyFactory.textField
import org.maplibre.android.style.layers.PropertyFactory.textFont
import org.maplibre.android.style.layers.PropertyFactory.textHaloColor
import org.maplibre.android.style.layers.PropertyFactory.textHaloWidth
import org.maplibre.android.style.layers.PropertyFactory.textOffset
import org.maplibre.android.style.layers.PropertyFactory.textSize
import org.maplibre.android.style.layers.PropertyFactory.visibility
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.maps.Style
import org.maplibre.android.style.sources.GeoJsonSource

/** Which earthquakes to show: a USGS feed is a magnitude floor plus a time window. */
data class QuakeStyle(
    val on: Boolean = true,
    /** "all", "1.0", "2.5" or "4.5". */
    val minMag: String = "1.0",
    /** "day", "week" or "month". */
    val window: String = "week",
) {
    val feed get() = "${minMag}_$window"

    companion object {
        val MAGS = listOf("all" to "All", "1.0" to "1+", "2.5" to "2.5+", "4.5" to "4.5+")
        val WINDOWS = listOf("day" to "Past day", "week" to "Past week", "month" to "Past month")
    }
}

/** Earthquakes as circles sized by magnitude and colored by age, as on the USGS map. */
object QuakeLayer {
    private const val SOURCE = "valk-quakes"
    private const val DOTS = "valk-quakes"
    private const val LABELS = "valk-quake-labels"
    private const val SEL = "valk-quake-sel"
    val TAPPABLE = arrayOf(DOTS)

    private const val HOUR = 3_600_000L
    private const val DAY = 24 * HOUR

    private val MAG = coalesce(get("mag"), literal(0))

    fun install(style: Style, below: String?) {
        style.addSource(GeoJsonSource(SOURCE))
        val dots = CircleLayer(DOTS, SOURCE).withProperties(
            circleRadius(interpolate(linear(), MAG,
                stop(-1, 2.5f), stop(1, 3.5f), stop(2.5, 6f), stop(4, 10f), stop(6, 18f), stop(8, 30f))),
            circleOpacity(0.85f), circleStrokeColor("#FFFFFF"), circleStrokeWidth(1f),
            circleSortKey(MAG), // bigger on top
        )
        val sel = CircleLayer(SEL, SOURCE).withProperties(
            circleRadius(interpolate(linear(), MAG,
                stop(-1, 7f), stop(1, 8f), stop(2.5, 10.5f), stop(4, 14.5f), stop(6, 22.5f), stop(8, 34.5f))),
            circleOpacity(0f), circleStrokeColor("#111111"), circleStrokeWidth(2.5f),
        ).withFilter(NONE)
        val labels = SymbolLayer(LABELS, SOURCE).withProperties(
            textField(concat(literal("M"), numberFormat(MAG, NumberFormatOption.maxFractionDigits(1), NumberFormatOption.minFractionDigits(1)))),
            textFont(arrayOf("Noto Sans Regular")), textSize(11f),
            textAnchor(Property.TEXT_ANCHOR_LEFT), textOffset(arrayOf(0.9f, 0f)),
            textColor("#333333"), textHaloColor("#FFFFFF"), textHaloWidth(1.4f),
        ).withFilter(gte(MAG, literal(2.5)))
        for (l in listOf(dots, sel, labels)) if (below != null) style.addLayerBelow(l, below) else style.addLayer(l)
    }

    /** Shows [feed] (or nothing), colored by age as of now. */
    fun show(style: Style, s: QuakeStyle, feed: QuakeFeed?) {
        val vis = visibility(if (s.on) Property.VISIBLE else Property.NONE)
        for (id in listOf(DOTS, SEL, LABELS)) style.getLayer(id)?.setProperties(vis)
        val src = style.getSourceAs<GeoJsonSource>(SOURCE) ?: return
        src.setGeoJson(if (s.on && feed != null) feed.json else EMPTY)
        val now = System.currentTimeMillis()
        // Newest first: past hour, past day, past week, older.
        style.getLayerAs<CircleLayer>(DOTS)?.setProperties(circleColor(Expression.step(get("time"), literal("#FDD835"),
            stop(now - 7 * DAY, "#FB8C00"), stop(now - DAY, "#E53935"), stop(now - HOUR, "#8E0000"))))
    }

    fun select(style: Style, id: String?) {
        style.getLayerAs<CircleLayer>(SEL)?.setFilter(if (id == null) NONE else eq(concat(get("net"), get("code")), literal(id)))
    }

    // A USGS event id is its network plus its code ("uw" + "714140682").
    private val NONE = eq(get("code"), literal(":none:"))
    private const val EMPTY = """{"type":"FeatureCollection","features":[]}"""
}
