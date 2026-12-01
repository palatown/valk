package io.github.palatown.valk.data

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
    // The first 6 hours of the latest issue: the rest of today up to where Day 1 starts.
    NEXT6(false, "Next 6 hours", WPC, 13, 6, false),
    DAY1(false, "Day 1", WPC, 1, 24, false),
    DAY2(false, "Day 2", WPC, 2, 24, false),
    DAY3(false, "Day 3", WPC, 3, 24, false),
    DAY45(false, "Days 4–5", WPC, 4, 48, false),
    DAY67(false, "Days 6–7", WPC, 5, 48, false),
    NEXT2(false, "2 days", WPC, 8, 48, true),
    NEXT3(false, "3 days", WPC, 9, 72, true),
    NEXT5(false, "5 days", WPC, 10, 120, true),
    NEXT7(false, "7 days", WPC, 11, 168, true),
    // The rolling hourly 24-hour total is all "missing" in the Northwest (that River Forecast
    // Center makes daily estimates only), so use the daily one, ending 12Z like the rest.
    PAST1(true, "1 day", RFC, 32, 24, true),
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

        private const val HALF = 20037508.342789244 // half the web mercator world, meters

        /**
         * NOAA marks its images must-revalidate, so the map's cache wouldn't show them offline.
         * Each tile URL names its run, so a tile never changes: keep them a week. A copy goes
         * to [root] too, so a tapped point can be read off the same image offline (see [valueAt]).
         */
        fun interceptor(root: File) = Interceptor { chain ->
            val req = chain.request()
            val res = chain.proceed(req)
            if (req.url.host == "mapservices.weather.noaa.gov" && req.url.encodedPath.endsWith("/export") && res.isSuccessful) {
                try {
                    tileFile(root, req.url.queryParameter("layers"), req.url.queryParameter("run"), req.url.queryParameter("bbox"))
                        ?.let { f -> f.parentFile!!.mkdirs(); f.writeBytes(res.peekBody(4_000_000).bytes()) }
                } catch (e: Exception) { Log.w(TAG, "precip tile copy: ${e.message}") }
                res.newBuilder().header("Cache-Control", "max-age=604800").removeHeader("Expires").removeHeader("Pragma").build()
            } else res
        }

        /** Where the copy of a tile lives: by layer, run and z/x/y worked out from its box. */
        private fun tileFile(root: File, layers: String?, run: String?, bbox: String?): File? {
            val layer = layers?.removePrefix("show:") ?: return null
            val b = bbox?.split(',')?.map { it.toDouble() }?.takeIf { it.size == 4 } ?: return null
            if (run == null) return null
            val size = b[2] - b[0]
            val z = Math.round(Math.log(2 * HALF / size) / Math.log(2.0)).toInt()
            val x = Math.round((b[0] + HALF) / size).toInt()
            val y = Math.round((HALF - b[3]) / size).toInt()
            return File(root, "tiles/$layer-$run/$z-$x-$y.png")
        }

        /** Drops tile copies from runs over a week old. */
        fun prune(root: File) {
            val cutoff = System.currentTimeMillis() - 8 * 86_400_000L
            File(root, "tiles").listFiles()?.forEach { d -> if (d.lastModified() < cutoff) d.deleteRecursively() }
        }
    }

    /**
     * What [p] shows at a point, as a legend class ("0.5–1 in"), read off the map's own tile
     * for it: a kept copy if any (works offline), else fetched now. Null if neither works.
     */
    fun valueAt(p: PrecipProduct, meta: PrecipMeta, legend: List<LegendEntry>, lat: Double, lon: Double): String? {
        if (legend.isEmpty()) return null
        val mx = lon * HALF / 180
        val my = Math.log(Math.tan((90 + lat) * Math.PI / 360)) * HALF / Math.PI
        // The map asks for tiles up to z8; take the most detailed copy there is.
        for (z in 8 downTo 0) {
            val f = pointTile(p, meta, z, mx, my) ?: continue
            if (f.first.exists()) return classify(f.first, f.second, f.third, p, legend)
        }
        val (f, px, py) = pointTile(p, meta, 8, mx, my) ?: return null
        return try {
            val size = 2 * HALF / 256
            val x = Math.floor((mx + HALF) / size).toInt(); val y = Math.floor((HALF - my) / size).toInt()
            val bbox = "${-HALF + x * size},${HALF - (y + 1) * size},${-HALF + (x + 1) * size},${HALF - y * size}"
            val bytes = URL(tiles(p, meta).replace("{bbox-epsg-3857}", bbox)).openStream().use { it.readBytes() }
            f.parentFile!!.mkdirs(); f.writeBytes(bytes)
            classify(f, px, py, p, legend)
        } catch (e: Exception) { Log.w(TAG, "precip at point: ${e.message}"); null }
    }

    private fun pointTile(p: PrecipProduct, meta: PrecipMeta, z: Int, mx: Double, my: Double): Triple<File, Int, Int>? {
        val size = 2 * HALF / (1 shl z)
        val fx = (mx + HALF) / size; val fy = (HALF - my) / size
        if (fy < 0 || fy >= (1 shl z)) return null
        val x = Math.floor(fx).toInt(); val y = Math.floor(fy).toInt()
        val f = File(root, "tiles/${p.layer}-${meta.issued}/$z-$x-$y.png")
        return Triple(f, ((fx - x) * 256).toInt().coerceIn(0, 255), ((fy - y) * 256).toInt().coerceIn(0, 255))
    }

    /** The legend class whose color is nearest the tile's pixel; "None" where the tile is clear. */
    private fun classify(f: File, px: Int, py: Int, p: PrecipProduct, legend: List<LegendEntry>): String? {
        val bmp = android.graphics.BitmapFactory.decodeFile(f.path) ?: return null
        val c = bmp.getPixel(px * bmp.width / 256, py * bmp.height / 256)
        bmp.recycle()
        if (android.graphics.Color.alpha(c) < 40) return "None"
        var best = -1; var bestD = Int.MAX_VALUE
        for ((i, e) in legend.withIndex()) {
            val sw = android.graphics.BitmapFactory.decodeByteArray(e.png, 0, e.png.size) ?: continue
            val s = sw.getPixel(sw.width / 2, sw.height / 2)
            if (android.graphics.Color.alpha(s) < 40) continue
            val d = sq(android.graphics.Color.red(c) - android.graphics.Color.red(s)) +
                sq(android.graphics.Color.green(c) - android.graphics.Color.green(s)) + sq(android.graphics.Color.blue(c) - android.graphics.Color.blue(s))
            if (d < bestD) { bestD = d; best = i }
        }
        if (best < 0 || bestD > 3 * 40 * 40) return null
        return className(legend, best, p)
    }

    private fun sq(v: Int) = v * v

    /**
     * A class as a range. Past (RFC) labels are ranges already ("1 to 1.5"); forecast (WPC)
     * labels are each band's floor, wettest first, so the range runs to the label above.
     */
    private fun className(legend: List<LegendEntry>, i: Int, p: PrecipProduct): String {
        val l = legend[i].label.replace(" (inches)", "").trim()
        if (p.past) return when {
            l.startsWith("Greater than or equal to") -> "≥" + l.removePrefix("Greater than or equal to").trim() + " in"
            l.startsWith("Less than") -> "Under " + l.removePrefix("Less than").trim() + " in"
            l.startsWith("Missing") -> "No data"
            else -> l.replace(" to ", "–") + " in"
        }
        fun n(s: String) = s.replace(" (inches)", "").trim().toDoubleOrNull()?.let { "%.2f".format(it).trimEnd('0').trimEnd('.') } ?: s
        if (n(l) == "0") return "None"
        return if (i == 0) "≥${n(l)} in" else "${n(l)}–${n(legend[i - 1].label)} in"
    }
}
