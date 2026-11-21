package com.dirkraft.valk.data

import android.util.Base64
import android.util.Log
import okhttp3.Interceptor
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Precipitation maps from NOAA's public map services (mapservices.weather.noaa.gov), US only:
 * - Forecast: Weather Prediction Center QPF, by day out to 7 days and as running totals.
 * - Past: River Forecast Center QPE (radar and gauges), totals over the last N days ending 12Z.
 * NOAA renders both as images in its standard colors; the map asks for them as tiles.
 */
enum class PrecipProduct(val past: Boolean, val label: String, private val service: String, val layer: Int, val hours: Int, val total: Boolean) {
    DAY1(false, "Day 1", WPC, 1, 24, false),
    DAY2(false, "Day 2", WPC, 2, 24, false),
    DAY3(false, "Day 3", WPC, 3, 24, false),
    DAY45(false, "Days 4–5", WPC, 4, 48, false),
    DAY67(false, "Days 6–7", WPC, 5, 48, false),
    NEXT2(false, "2 days", WPC, 8, 48, true),
    NEXT3(false, "3 days", WPC, 9, 72, true),
    NEXT5(false, "5 days", WPC, 10, 120, true),
    NEXT7(false, "7 days", WPC, 11, 168, true),
    LAST1(true, "24 hours", RFC, 28, 24, true),
    LAST2(true, "2 days", RFC, 36, 48, true),
    LAST3(true, "3 days", RFC, 40, 72, true),
    LAST7(true, "7 days", RFC, 56, 168, true),
    LAST14(true, "14 days", RFC, 64, 336, true),
    LAST30(true, "30 days", RFC, 68, 720, true);

    val serviceUrl get() = "$BASE/$service"

    companion object {
        const val BASE = "https://mapservices.weather.noaa.gov"
    }
}

private const val WPC = "vector/rest/services/precip/wpc_qpf/MapServer"
private const val RFC = "raster/rest/services/obs/rfc_qpe/MapServer"

/** When a product's data is for (epoch ms), and when NOAA made it. */
data class PrecipMeta(val start: Long, val end: Long, val issued: Long, val fetched: Long)

class LegendEntry(val label: String, val png: ByteArray)

/** Product times and legends, kept on disk so the layer works offline; the images are kept by the map's cache. */
class Precip(private val root: File) {
    fun cachedMeta(p: PrecipProduct): PrecipMeta? = try {
        File(root, "meta-${p.name}.json").takeIf { it.exists() }?.readText()?.let { JSONObject(it) }?.let {
            PrecipMeta(it.getLong("start"), it.getLong("end"), it.getLong("issued"), it.getLong("fetched"))
        }
    } catch (e: Exception) { null }

    /** Asks NOAA which run of [p] is current; throws if it can't. */
    fun fetchMeta(p: PrecipProduct): PrecipMeta {
        val now = System.currentTimeMillis()
        val meta = if (!p.past) {
            val a = query("${p.serviceUrl}/${p.layer}/query?where=1%3D1&outFields=start_time,end_time,issue_time&returnGeometry=false&resultRecordCount=1&f=json")
            PrecipMeta(utc(a.getString("start_time")), utc(a.getString("end_time")), utc(a.getString("issue_time")), now)
        } else {
            // The footprint layer just before each image layer carries the analysis time (the end).
            val a = query("${p.serviceUrl}/${p.layer - 1}/query?where=name+like+%27%25conus%27&outFields=idp_issueddate&returnGeometry=false&f=json")
            val end = a.getLong("idp_issueddate")
            PrecipMeta(end - p.hours * 3_600_000L, end, end, now)
        }
        root.mkdirs()
        File(root, "meta-${p.name}.json").writeText(JSONObject()
            .put("start", meta.start).put("end", meta.end).put("issued", meta.issued).put("fetched", meta.fetched).toString())
        return meta
    }

    /** Color key for [p], from disk or NOAA; empty if neither has it. */
    fun legend(p: PrecipProduct): List<LegendEntry> {
        val f = File(root, "legend-${if (p.past) "rfc" else "wpc"}.json")
        val json = f.takeIf { it.exists() && System.currentTimeMillis() - it.lastModified() < 7 * 86_400_000L }?.readText()
            ?: try { get("${p.serviceUrl}/legend?f=json").also { root.mkdirs(); f.writeText(it) } } catch (e: Exception) {
                Log.w(TAG, "legend: ${e.message}"); f.takeIf { it.exists() }?.readText()
            } ?: return emptyList()
        val layers = JSONObject(json).getJSONArray("layers")
        for (i in 0 until layers.length()) {
            val l = layers.getJSONObject(i)
            if (l.getInt("layerId") != p.layer) continue
            val items = l.getJSONArray("legend")
            return List(items.length()) { j ->
                val e = items.getJSONObject(j)
                LegendEntry(e.getString("label"), Base64.decode(e.getString("imageData"), Base64.DEFAULT))
            }
        }
        return emptyList()
    }

    private fun query(url: String): JSONObject {
        val fs = JSONObject(get(url)).getJSONArray("features")
        check(fs.length() > 0) { "no data" }
        return fs.getJSONObject(0).getJSONObject("attributes")
    }

    private fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = 20_000
        try {
            check(c.responseCode == 200) { "HTTP ${c.responseCode}" }
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally { c.disconnect() }
    }

    private fun utc(s: String) = LocalDateTime.parse(s, TIME).toInstant(ZoneOffset.UTC).toEpochMilli()

    companion object {
        private const val TAG = "valk"
        private val TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

        /** Map tiles for [p] as of run [meta]: NOAA draws each 256 px tile for its box. */
        fun tiles(p: PrecipProduct, meta: PrecipMeta) = "${p.serviceUrl}/export?bbox={bbox-epsg-3857}&bboxSR=3857&imageSR=3857" +
            "&size=256,256&format=png32&transparent=true&layers=show:${p.layer}&f=image&run=${meta.issued}"

        /**
         * NOAA marks its images must-revalidate, so the map's cache wouldn't show them offline.
         * Each tile URL names its run, so a tile never changes: keep them a week.
         */
        fun interceptor() = Interceptor { chain ->
            val req = chain.request()
            val res = chain.proceed(req)
            if (req.url.host == "mapservices.weather.noaa.gov" && req.url.encodedPath.endsWith("/export") && res.isSuccessful) {
                res.newBuilder().header("Cache-Control", "max-age=604800").removeHeader("Expires").removeHeader("Pragma").build()
            } else res
        }
    }
}
