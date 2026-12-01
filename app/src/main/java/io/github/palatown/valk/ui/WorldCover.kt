package io.github.palatown.valk.ui

import io.github.palatown.valk.data.Cell
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.visibility
import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.tan

/**
 * Hides the built-in world map's layers while the screen is entirely inside downloaded
 * areas. There the offline layers cover them anyway, but the world's zoom-6 tiles, stretched
 * over the view, still cost most of each frame's work and made panning stutter.
 */
class WorldCover {
    private var style: Style? = null
    private var worldIds: List<String> = emptyList()
    private var shown: Boolean? = null
    private var lastKey: List<Int>? = null

    fun attach(style: Style) {
        this.style = style
        // World layers are the ones with an offline twin ("o-" + id).
        worldIds = style.layers.map { it.id }.filter { style.getLayer("o-$it") != null }
        shown = null; lastKey = null
    }

    /** Call as the camera moves (cheap when the view's cells haven't changed) and when [cells] change. */
    fun update(map: MapLibreMap, cells: Map<Int, Pair<Int, Int>>, force: Boolean = false) {
        val s = style ?: return
        if (!s.isFullyLoaded) return
        val zoom = map.cameraPosition.zoom
        val tileZoom = min(floor(zoom).toInt(), Cell.MAX_ZOOM)
        val b = map.projection.visibleRegion.latLngBounds
        val n = (1 shl Cell.Z).toDouble()
        fun cx(lon: Double) = floor((lon + 180) / 360 * n).toInt()
        fun cy(lat: Double): Int {
            val r = Math.toRadians(lat.coerceIn(-85.0, 85.0))
            return floor((1 - ln(tan(r) + 1 / kotlin.math.cos(r)) / PI) / 2 * n).toInt()
        }
        val x0 = cx(b.longitudeWest); val x1 = cx(b.longitudeEast)
        val y0 = cy(b.latitudeNorth); val y1 = cy(b.latitudeSouth)
        val key = listOf(tileZoom, x0, x1, y0, y1)
        if (!force && key == lastKey) return
        lastKey = key
        val covered = tileZoom >= Cell.MIN_ZOOM && x1 >= x0 && (x1 - x0 + 1).toLong() * (y1 - y0 + 1) <= 20_000 &&
            (x0..x1).all { x -> (y0..y1).all { y -> (cells[Cell.key(x, y)]?.second ?: 0) >= tileZoom } }
        if (shown == !covered) return
        shown = !covered
        val v = visibility(if (covered) Property.NONE else Property.VISIBLE)
        for (id in worldIds) s.getLayer(id)?.setProperties(v)
    }
}
