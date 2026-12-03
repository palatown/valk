package io.github.palatown.valk.ui

import android.util.Log
import io.github.palatown.valk.data.Dem
import io.github.palatown.valk.data.smoothGrid
import io.github.palatown.valk.data.traceContours
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression.eq
import org.maplibre.android.style.expressions.Expression.get
import org.maplibre.android.style.expressions.Expression.literal
import org.maplibre.android.style.expressions.Expression.toString
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.lineColor
import org.maplibre.android.style.layers.PropertyFactory.lineJoin
import org.maplibre.android.style.layers.PropertyFactory.lineOpacity
import org.maplibre.android.style.layers.PropertyFactory.lineWidth
import org.maplibre.android.style.layers.PropertyFactory.symbolPlacement
import org.maplibre.android.style.layers.PropertyFactory.textColor
import org.maplibre.android.style.layers.PropertyFactory.textField
import org.maplibre.android.style.layers.PropertyFactory.textFont
import org.maplibre.android.style.layers.PropertyFactory.textHaloColor
import org.maplibre.android.style.layers.PropertyFactory.textHaloWidth
import org.maplibre.android.style.layers.PropertyFactory.textOpacity
import org.maplibre.android.style.layers.PropertyFactory.textSize
import org.maplibre.android.style.layers.PropertyFactory.visibility
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.CustomGeometrySource
import org.maplibre.android.style.sources.CustomGeometrySourceOptions
import org.maplibre.android.style.sources.GeometryTileProvider
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sinh
import kotlin.math.tan

/** How contour lines are drawn. Interval and index change the lines; the rest only their look. */
data class ContourStyle(
    val on: Boolean = true,
    /** How many lines for the zoom: an index into [DENSITY]; the interval follows the zoom. */
    val density: Int = 1,
    val labels: Boolean = true,
    val color: String = COLORS[0].second,
    val opacity: Float = 0.8f,
    /** Width of the ordinary lines, dp; index lines are drawn [INDEX_WIDTH] times wider. */
    val width: Float = 0.5f,
    /** Blur passes over the elevation data before tracing: 0 = raw, more = rounder lines. */
    val smoothing: Int = 1,
) {
    companion object {
        val DENSITY = listOf(0 to "Fewer", 1 to "Normal", 2 to "More")
        /** Every 5th line is an index line: thicker, labeled. */
        const val INDEX_EVERY = 5
        /** Intervals, ft, finest first; each zoom level in steps one rung finer. */
        private val LADDER = intArrayOf(10, 20, 40, 100, 200, 400, 1000, 2000, 5000)

        /** Feet between lines at map tile zoom [z]: Normal is 40 ft at z13, 20 at z14, 1000 at z9. */
        fun intervalFt(z: Int, density: Int): Int = LADDER[(15 - z + 1 - density).coerceIn(0, LADDER.size - 1)]
        const val INDEX_WIDTH = 2.2f
        val SMOOTHING = listOf(0 to "Off", 1 to "Light", 2 to "Strong")
        val COLORS = listOf("Brown" to "#8C5A2B", "Gray" to "#5F5F5F", "Black" to "#111111", "Orange" to "#E0661F")
    }
}

/**
 * Contour lines traced on the phone from elevation tiles, per map tile, as the map asks for them.
 * Tracing a tile takes milliseconds, so lines aren't stored; the elevation tiles are (see [Dem]).
 */
class ContourLayer(private val dem: Dem) : GeometryTileProvider {
    @Volatile private var density = 1
    @Volatile private var smoothing = 1
    /** Advanced: the elevation zoom lines are traced from, at most (enlarged past it); null for all. */
    @Volatile private var cap: Int? = null

    fun setCap(z: Int?) {
        if (z == cap) return
        cap = z
        source?.invalidateRegion(WORLD)
    }
    private var source: CustomGeometrySource? = null

    fun install(style: Style, below: String?) {
        val src = CustomGeometrySource(SOURCE, CustomGeometrySourceOptions()
            .withMinZoom(MIN_ZOOM).withMaxZoom(MAX_ZOOM).withTolerance(0f).withClip(false), this) // unclipped: lines overhang the tile edge; the map trims each tile to its own square
        style.addSource(src)
        source = src
        val minor = LineLayer(MINOR, SOURCE).withProperties(lineWidth(0.6f), lineJoin(Property.LINE_JOIN_ROUND))
            .withFilter(eq(get("index"), literal(false)))
        val index = LineLayer(INDEX, SOURCE).withProperties(lineWidth(1.3f), lineJoin(Property.LINE_JOIN_ROUND))
            .withFilter(eq(get("index"), literal(true)))
        val labels = SymbolLayer(LABELS, SOURCE).withProperties(
            symbolPlacement(Property.SYMBOL_PLACEMENT_LINE), textField(toString(get("ele"))),
            textFont(arrayOf("Noto Sans Regular")), textSize(10f),
            textHaloColor("#FFFFFF"), textHaloWidth(1.2f),
        ).withFilter(eq(get("index"), literal(true)))
        for (l in listOf(minor, index, labels)) if (below != null) style.addLayerBelow(l, below) else style.addLayer(l)
    }

    fun apply(style: Style, s: ContourStyle) {
        if (s.density != density || s.smoothing != smoothing) {
            density = s.density; smoothing = s.smoothing
            source?.invalidateRegion(WORLD)
        }
        val vis = visibility(if (s.on) Property.VISIBLE else Property.NONE)
        style.getLayerAs<LineLayer>(MINOR)?.setProperties(vis, lineColor(s.color), lineOpacity(s.opacity * 0.85f), lineWidth(s.width))
        style.getLayerAs<LineLayer>(INDEX)?.setProperties(vis, lineColor(s.color), lineOpacity(s.opacity), lineWidth(s.width * ContourStyle.INDEX_WIDTH))
        style.getLayerAs<SymbolLayer>(LABELS)?.setProperties(
            visibility(if (s.on && s.labels) Property.VISIBLE else Property.NONE),
            textColor(s.color), textOpacity(s.opacity),
        )
    }

    /** Called on MapLibre's worker threads, once per tile. */
    override fun getFeaturesForBounds(bounds: LatLngBounds, zoom: Int): FeatureCollection {
        val t0 = System.nanoTime()
        val n = 1 shl zoom
        val x = floor((bounds.center.longitude + 180) / 360 * n).toInt()
        val y = floor(mercY(bounds.center.latitude) * n).toInt()
        val stepFt = ContourStyle.intervalFt(zoom, density); val every = ContourStyle.INDEX_EVERY; val passes = smoothing
        val grid = grid(zoom, x, y, passes) ?: return EMPTY
        val t1 = System.nanoTime()
        // Nothing at or below sea level: the base map draws the shore, and the elevation data
        // around 0 is coarse bathymetry that wanders across open water.
        // The tile's own square in grid units is 0.5 to S + 0.5 (grid point i is pixel i - 1).
        val lines = traceContours(grid, G, G, (stepFt * FT).toFloat(), tolerance = 0.5f, minK = 1, keep = 0.5f to S + 0.5f)
        val t2 = System.nanoTime()
        val features = ArrayList<Feature>(lines.size)
        for (line in lines) {
            val pts = ArrayList<Point>(line.xy.size / 2)
            for (j in 0 until line.xy.size / 2) {
                // Grid point i is pixel i - 1 of the tile, whose center is half a pixel in.
                val fx = (x * S + line.xy[2 * j] - 0.5) / (S * n)
                val fy = (y * S + line.xy[2 * j + 1] - 0.5) / (S * n)
                pts.add(Point.fromLngLat(fx * 360 - 180, atan(sinh(PI * (1 - 2 * fy))) * 180 / PI))
            }
            val f = Feature.fromGeometry(LineString.fromLngLats(pts))
            f.addNumberProperty("ele", line.k * stepFt)
            f.addBooleanProperty("index", Math.floorMod(line.k, every) == 0)
            features.add(f)
        }
        val ms = (System.nanoTime() - t0) / 1e6
        if (ms > 50) Log.i(TAG, "contours $zoom/$x/$y: ${lines.size} lines, ${features.sumOf { (it.geometry() as LineString).coordinates().size }} pts in ${ms.roundToInt()} ms (grid ${(t1 - t0) / 1_000_000}, trace ${(t2 - t1) / 1_000_000})")
        return FeatureCollection.fromFeatures(features)
    }

    /**
     * The tile's heights plus one column and row from each neighbor. Pixel centers sit half a
     * pixel inside the tile, so lines traced from the tile's pixels alone stop half a pixel short
     * of its edges, and the map draws each tile only within its own square: the extra ring lets
     * the lines reach every edge, and neighbors' lines meet there. Smoothed with a border taken
     * from all around, so neighbors blur the shared edges identically. Missing neighbors repeat
     * the tile's own edge.
     */
    private fun grid(z: Int, x: Int, y: Int, passes: Int): FloatArray? {
        val tiles = arrayOfNulls<FloatArray>(9)
        val loaded = BooleanArray(9)
        val c = cap
        fun heights(tx: Int, ty: Int) = if (c == null || z <= c) dem.heights(z, tx, ty) else dem.enlarged(z, tx, ty, c)
        tiles[4] = heights(x, y) ?: return null; loaded[4] = true
        val p = passes // border width: each blur pass eats one cell
        val pw = G + 2 * p
        val g = FloatArray(pw * pw)
        for (py in 0 until pw) {
            val ty = py - p - 1
            val dy = Math.floorDiv(ty, S)
            for (px in 0 until pw) {
                val tx = px - p - 1
                val dx = Math.floorDiv(tx, S)
                val t = (dy + 1) * 3 + (dx + 1)
                if (!loaded[t]) { tiles[t] = heights(x + dx, y + dy); loaded[t] = true }
                val tile = tiles[t]
                g[py * pw + px] = if (tile != null) tile[Math.floorMod(ty, S) * S + Math.floorMod(tx, S)]
                    else tiles[4]!![ty.coerceIn(0, S - 1) * S + tx.coerceIn(0, S - 1)]
            }
        }
        if (p == 0) return g
        smoothGrid(g, pw, pw, passes)
        val out = FloatArray(G * G)
        for (j in 0 until G) System.arraycopy(g, (j + p) * pw + p, out, j * G, G)
        return out
    }

    private fun mercY(lat: Double): Double {
        val r = lat * PI / 180
        return (1 - ln(tan(r) + 1 / kotlin.math.cos(r)) / PI) / 2
    }

    companion object {
        private const val TAG = "valk"
        private const val SOURCE = "valk-contours"
        private const val MINOR = "valk-contours-minor"
        private const val INDEX = "valk-contours-index"
        private const val LABELS = "valk-contours-labels"
        private const val S = Dem.SIZE
        /** Grid width: the tile's pixels and one more each side. */
        private const val G = S + 2
        private const val FT = 0.3048
        /** Contours start here (2000 ft lines at Normal). */
        private const val MIN_ZOOM = 8
        /** Deepest elevation tiles we trace; MapLibre scales them up past this. */
        private const val MAX_ZOOM = 14
        private val EMPTY = FeatureCollection.fromFeatures(emptyList())
        private val WORLD = LatLngBounds.from(85.0, 180.0, -85.0, -180.0)
    }
}
