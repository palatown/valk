package io.github.palatown.valk.data

import io.github.palatown.valk.BuildConfig
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * A self-hosted OpenStreetMap tile server (Protomaps' planet, served as z/x/y vector tiles),
 * so the map can show full detail anywhere, not just in offline areas. Set at build time;
 * without one the map has the built-in world plus offline areas, as before.
 */
object TileServer {
    val base: String? = BuildConfig.TILE_SERVER.ifEmpty { null }

    /** Tile URL template for MapLibre; offline tiles are answered from the phone first. */
    val tiles: String? = base?.let { "$it/planet/{z}/{x}/{y}.mvt" }

    private val host = base?.toHttpUrlOrNull()

    fun matches(url: HttpUrl): Boolean = host != null && url.host == host.host && url.port == host.port &&
        url.pathSegments.firstOrNull() == "planet"
}
