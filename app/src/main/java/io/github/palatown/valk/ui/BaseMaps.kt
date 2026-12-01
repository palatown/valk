package io.github.palatown.valk.ui

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.HillshadeLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.layers.PropertyFactory.hillshadeExaggeration
import org.maplibre.android.style.layers.PropertyFactory.visibility
import java.io.File

/** The map under the user's tracks. */
enum class BaseMap(val id: String, val label: String, val note: String) {
    // Notes are shown in both the Map layers and Offline maps sheets.
    VECTOR("vector", "OpenStreetMap", "Roads, trails and places, drawn on the phone (Protomaps). Whole world built in, more detail offline"),
    USGS("usgs", "USGS Topo", "Classic US topo maps: contours, trails, public land"),
    OPENTOPO("opentopo", "OpenTopoMap", "Topo maps with contours and relief, worldwide");

    companion object {
        fun of(id: String?) = entries.firstOrNull { it.id == id } ?: VECTOR
    }
}

object BaseMaps {
    private const val RELIEF_LAYER = "valk-relief"
    private const val GLYPHS = "https://protomaps.github.io/basemaps-assets/fonts/{fontstack}/{range}.pbf"

    /**
     * Style JSON for [base], with a shaded-relief layer drawn on the phone from
     * elevation tiles (hidden until [setRelief] shows it).
     */
    fun styleJson(context: Context, base: BaseMap, world: File, offlineVersion: Int, caps: Map<String, Int> = emptyMap()): String {
        // Advanced zoom limits: a source's maxzoom makes MapLibre enlarge that zoom's tiles past it.
        fun cap(key: String, max: Int) = minOf(max, caps[key] ?: max)
        val style = when (base) {
            BaseMap.VECTOR -> vector(context, world, offlineVersion, cap(BaseMap.VECTOR.id, 15))
            BaseMap.USGS -> raster(
                listOf(io.github.palatown.valk.data.Usgs.TILES), // offline areas are served from the phone
                maxzoom = cap(BaseMap.USGS.id, 16), attribution = "USGS The National Map",
            )
            BaseMap.OPENTOPO -> raster(
                listOf("a", "b", "c").map { "https://$it.tile.opentopomap.org/{z}/{x}/{y}.png" },
                maxzoom = cap(BaseMap.OPENTOPO.id, 17), attribution = "© OpenStreetMap contributors, SRTM · style © OpenTopoMap (CC-BY-SA)",
            )
        }

        // Free elevation tiles (AWS Terrain Tiles, "terrarium" encoding) for MapLibre's hillshade.
        style.getJSONObject("sources").put("valk-dem", JSONObject()
            .put("type", "raster-dem")
            .put("tiles", JSONArray().put(io.github.palatown.valk.data.Dem.TILES))
            .put("encoding", "terrarium").put("tileSize", 256).put("maxzoom", cap(ZoomCaps.RELIEF, 15))
            .put("attribution", "Terrain: Mapzen, AWS Open Data"))
        val relief = JSONObject()
            .put("id", RELIEF_LAYER).put("type", "hillshade").put("source", "valk-dem")
            .put("layout", JSONObject().put("visibility", "none"))
            .put("paint", JSONObject().put("hillshade-shadow-color", "#3D3424").put("hillshade-exaggeration", 0.35))

        // Vector map: shade the land under water, roads and labels. Raster maps: on top.
        val layers = style.getJSONArray("layers")
        val ids = (0 until layers.length()).map { layers.getJSONObject(it).getString("id") }
        val at = ids.indexOf("$OFFLINE_PREFIX" + "water").takeIf { it >= 0 } ?: ids.indexOf("water").takeIf { it >= 0 } ?: layers.length()
        val out = JSONArray()
        for (i in 0 until layers.length()) {
            if (i == at) out.put(relief)
            out.put(layers.get(i))
        }
        if (at == layers.length()) out.put(relief)
        style.put("layers", out)
        return style.toString()
    }

    private const val OFFLINE_PREFIX = "o-"

    /** The base map's lowest label layer, for overlays to go under (null on raster maps: no labels). */
    fun firstLabel(style: Style): String? = style.layers.firstOrNull { it is SymbolLayer && !it.id.startsWith("valk-") }?.id

    /**
     * The Protomaps style twice over: once from the built-in world map (zooms 0-6, enlarged
     * past that) and again on top from the offline areas (7-15). Where an area is downloaded
     * its full-detail layers cover the world's; elsewhere the world map shows through.
     */
    private fun vector(context: Context, world: File, offlineVersion: Int, maxzoom: Int): JSONObject {
        val style = JSONObject(context.assets.open("style.json").bufferedReader().use { it.readText() })
        val attribution = "© OpenStreetMap contributors, Protomaps"
        // With a tile server, the detailed layers stream from it wherever nothing's stored offline;
        // MapLibre caches what streams (within the cache size). Offline tiles are answered from the phone.
        val server = io.github.palatown.valk.data.TileServer.tiles
        style.put("sources", JSONObject()
            .put("world", JSONObject().put("type", "vector").put("url", "pmtiles://file://${world.absolutePath}").put("attribution", attribution))
            .put("offline", JSONObject().put("type", "vector")
                // Without a server it's only the tile store; volatile keeps MapLibre from caching a second copy.
                // The version changes when downloads land, so tiles that were empty get asked for again.
                .put("tiles", JSONArray().put((server ?: "https://${io.github.palatown.valk.data.OfflineStore.HOST}/{z}/{x}/{y}") + "?v=$offlineVersion"))
                .put("minzoom", 7).put("maxzoom", maxzoom).put("volatile", server == null).put("attribution", attribution)))
        val layers = style.getJSONArray("layers")
        // Order: world shapes, offline shapes, then all labels, so relief and overlays slipped
        // in under the labels never cover text, whichever copy the text comes from.
        val out = JSONArray(); val top = JSONArray(); val worldLabels = JSONArray(); val offlineLabels = JSONArray()
        for (i in 0 until layers.length()) {
            val l = layers.getJSONObject(i)
            if (!l.has("source")) { out.put(l); continue } // background: once, at the bottom
            val label = l.getString("type") == "symbol"
            (if (label) worldLabels else out).put(JSONObject(l.toString()).put("source", "world"))
            val o = JSONObject(l.toString()).put("source", "offline").put("id", OFFLINE_PREFIX + l.getString("id"))
            o.put("minzoom", maxOf(l.optDouble("minzoom", 0.0), 7.0))
            (if (label) offlineLabels else top).put(o)
        }
        for (a in listOf(top, worldLabels, offlineLabels)) for (i in 0 until a.length()) out.put(a.get(i))
        style.put("layers", out)
        return style
    }

    private fun raster(tiles: List<String>, maxzoom: Int, attribution: String) = JSONObject()
        .put("version", 8)
        .put("glyphs", GLYPHS)
        .put("sources", JSONObject().put("base", JSONObject()
            .put("type", "raster").put("tiles", JSONArray(tiles)).put("tileSize", 256)
            .put("maxzoom", maxzoom).put("attribution", attribution)))
        .put("layers", JSONArray()
            .put(JSONObject().put("id", "background").put("type", "background")
                .put("paint", JSONObject().put("background-color", "#F2EFE9")))
            .put(JSONObject().put("id", "base").put("type", "raster").put("source", "base")))

    fun setRelief(style: Style, on: Boolean, strength: Float) {
        style.getLayerAs<HillshadeLayer>(RELIEF_LAYER)?.setProperties(
            visibility(if (on) Property.VISIBLE else Property.NONE),
            hillshadeExaggeration(strength),
        )
    }
}

/** Hints for the elevation layers, shared by the Map layers and Offline maps sheets. */
object LayerNotes {
    const val ELEVATION = "Ground heights, for relief, contours and point elevations"
    const val RELIEF = "Hillshading drawn on the phone from elevation data"
    const val CONTOURS = "Traced on the phone from elevation data"
    /** Why the offline elevation switches move together. */
    const val TOGETHER = "Relief and contours are both drawn from the elevation data, so they're kept offline together."
}
