package io.github.palatown.valk.data

import android.content.Context
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.File
import java.net.URLDecoder

/**
 * What ships inside the app so the base map works offline from the first launch: the world
 * map at zooms 0-6, and the map's fonts (Latin, Greek and Cyrillic ranges) and icons.
 */
object Bundled {
    private const val ASSETS = "https://protomaps.github.io/basemaps-assets/"

    /** The world map, copied out of the app on first use (MapLibre reads PMTiles from a file). */
    fun world(context: Context): File {
        val f = File(context.filesDir, "maps/world.pmtiles")
        val size = context.assets.openFd("world.pmtiles").use { it.length }
        if (f.length() != size) {
            f.parentFile!!.mkdirs()
            val tmp = File(f.path + ".part")
            context.assets.open("world.pmtiles").use { i -> tmp.outputStream().use { i.copyTo(it) } }
            tmp.renameTo(f)
        }
        return f
    }

    /**
     * Answers the style's font and icon requests from the app's assets when they're bundled;
     * anything else (other scripts' glyphs) goes to the network and the map's cache as usual.
     */
    fun interceptor(context: Context) = Interceptor { chain ->
        val req = chain.request()
        val url = req.url.toString()
        val path = if (url.startsWith(ASSETS)) URLDecoder.decode(url.removePrefix(ASSETS), "UTF-8") else null
        val asset = when {
            path == null -> null
            path.startsWith("fonts/") -> path
            path.startsWith("sprites/v4/") -> "sprites/" + path.removePrefix("sprites/v4/")
            else -> null
        }
        val bytes = asset?.let { try { context.assets.open(it).use { s -> s.readBytes() } } catch (e: Exception) { null } }
        if (bytes == null) chain.proceed(req)
        else Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(bytes.toResponseBody((if (asset.endsWith(".png")) "image/png" else if (asset.endsWith(".json")) "application/json" else "application/x-protobuf").toMediaType()))
            .build()
    }
}
