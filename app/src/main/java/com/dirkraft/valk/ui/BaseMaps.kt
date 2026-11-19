package com.dirkraft.valk.ui

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.HillshadeLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.hillshadeExaggeration
import org.maplibre.android.style.layers.PropertyFactory.visibility
import java.io.File

/** The map under the user's tracks. */
enum class BaseMap(val id: String, val label: String, val note: String) {
    VECTOR("vector", "Streets & trails", "Offline, from the Washington map file"),
    USGS("usgs", "USGS Topo", "Contours, trails, public land. Needs signal"),
    OPENTOPO("opentopo", "OpenTopoMap", "Contours and relief, worldwide. Needs signal");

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
    fun styleJson(context: Context, base: BaseMap, vectorTiles: File): String {
        val style = when (base) {
            BaseMap.VECTOR -> JSONObject(
                context.assets.open("style.json").bufferedReader().use { it.readText() }
                    .replace("{PMTILES_URL}", "pmtiles://file://${vectorTiles.absolutePath}")
            )
            BaseMap.USGS -> raster(
                listOf("https://basemap.nationalmap.gov/arcgis/rest/services/USGSTopo/MapServer/tile/{z}/{y}/{x}"),
                maxzoom = 16, attribution = "USGS The National Map",
            )
            BaseMap.OPENTOPO -> raster(
                listOf("a", "b", "c").map { "https://$it.tile.opentopomap.org/{z}/{x}/{y}.png" },
                maxzoom = 17, attribution = "© OpenStreetMap contributors, SRTM · style © OpenTopoMap (CC-BY-SA)",
            )
        }

        // Free elevation tiles (AWS Terrain Tiles, "terrarium" encoding) for MapLibre's hillshade.
        style.getJSONObject("sources").put("valk-dem", JSONObject()
            .put("type", "raster-dem")
            .put("tiles", JSONArray().put("https://s3.amazonaws.com/elevation-tiles-prod/terrarium/{z}/{x}/{y}.png"))
            .put("encoding", "terrarium").put("tileSize", 256).put("maxzoom", 15)
            .put("attribution", "Terrain: Mapzen, AWS Open Data"))
        val relief = JSONObject()
            .put("id", RELIEF_LAYER).put("type", "hillshade").put("source", "valk-dem")
            .put("layout", JSONObject().put("visibility", "none"))
            .put("paint", JSONObject().put("hillshade-shadow-color", "#3D3424").put("hillshade-exaggeration", 0.35))

        // Vector map: shade the land under water, roads and labels. Raster maps: on top.
        val layers = style.getJSONArray("layers")
        val at = (0 until layers.length()).firstOrNull { layers.getJSONObject(it).getString("id") == "water" } ?: layers.length()
        val out = JSONArray()
        for (i in 0 until layers.length()) {
            if (i == at) out.put(relief)
            out.put(layers.get(i))
        }
        if (at == layers.length()) out.put(relief)
        style.put("layers", out)
        return style.toString()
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
