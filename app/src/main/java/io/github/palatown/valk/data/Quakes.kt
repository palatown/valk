package io.github.palatown.valk.data

import android.util.Log
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** One earthquake from a USGS feed. */
data class Quake(
    val id: String,
    val mag: Double?,
    val magType: String?,
    val place: String?,
    /** Epoch ms. */
    val time: Long,
    val depthKm: Double,
    val lat: Double,
    val lon: Double,
    /** "Did you feel it?" reports. */
    val felt: Int?,
    val url: String?,
    val tsunami: Boolean,
)

/** A downloaded feed: the GeoJSON as USGS sent it (drawn as is) and the quakes in it. */
class QuakeFeed(val feed: String, val json: String, val fetched: Long, val quakes: List<Quake>) {
    val byId = quakes.associateBy { it.id }
}

/**
 * USGS real-time earthquake feeds (earthquake.usgs.gov, public domain, updated every minute):
 * one GeoJSON file per magnitude floor and time window, e.g. "2.5_week". The last download
 * of each is kept on disk, so the layer still shows something offline.
 */
class Quakes(private val root: File) {
    fun cached(feed: String): QuakeFeed? {
        val f = file(feed)
        if (!f.exists()) return null
        return try { parse(feed, f.readText(), f.lastModified()) } catch (e: Exception) {
            Log.w(TAG, "cached $feed unreadable", e); f.delete(); null
        }
    }

    /** Downloads [feed] and keeps it; throws if it can't. */
    fun fetch(feed: String): QuakeFeed {
        val c = URL("$URL/$feed.geojson").openConnection() as HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = 30_000
        val text = try {
            check(c.responseCode == 200) { "HTTP ${c.responseCode}" }
            c.inputStream.bufferedReader().use { it.readText() }
        } finally { c.disconnect() }
        val now = System.currentTimeMillis()
        val parsed = parse(feed, text, now) // before saving: don't keep a broken download
        root.mkdirs()
        val part = File(root, "$feed.part")
        part.writeText(text)
        part.renameTo(file(feed))
        return parsed
    }

    private fun file(feed: String) = File(root, "$feed.geojson")

    private fun parse(feed: String, json: String, fetched: Long): QuakeFeed {
        val fs = JSONObject(json).getJSONArray("features")
        val out = ArrayList<Quake>(fs.length())
        for (i in 0 until fs.length()) {
            val f = fs.getJSONObject(i)
            val p = f.getJSONObject("properties")
            val c = f.getJSONObject("geometry").getJSONArray("coordinates")
            out.add(Quake(
                id = f.getString("id"),
                mag = p.optDouble("mag").takeUnless { it.isNaN() },
                magType = p.optString("magType").ifEmpty { null }.takeIf { !p.isNull("magType") },
                place = p.optString("place").ifEmpty { null }.takeIf { !p.isNull("place") },
                time = p.getLong("time"),
                depthKm = c.optDouble(2, 0.0),
                lat = c.getDouble(1), lon = c.getDouble(0),
                felt = if (p.isNull("felt")) null else p.optInt("felt"),
                url = p.optString("url").ifEmpty { null },
                tsunami = p.optInt("tsunami", 0) == 1,
            ))
        }
        return QuakeFeed(feed, json, fetched, out)
    }

    companion object {
        private const val TAG = "valk"
        private const val URL = "https://earthquake.usgs.gov/earthquakes/feed/v1.0/summary"
    }
}
