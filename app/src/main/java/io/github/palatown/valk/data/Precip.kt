package io.github.palatown.valk.data

import android.util.Base64
import android.util.Log
import okhttp3.Interceptor
import org.json.JSONObject
import java.io.File
import java.net.URL
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Precipitation and snow maps from NOAA's public map services (mapservices.weather.noaa.gov), US only:
 * - Forecast: Weather Prediction Center QPF, by day out to 7 days and as running totals.
 * - Past: River Forecast Center QPE (radar and gauges), totals over the last N days ending 12Z.
 * - Winter: Weather Prediction Center chances of heavy snow or ice, days 1 to 3, winter only.
 * - Snow on the ground: the NOHRSC National Snow Analysis, a 1 km snow model kept in step with
 *   stations, airborne and satellite observations, as of 06Z each day.
 * NOAA renders them as images in its standard colors; the map asks for them as tiles.
 */
enum class PrecipKind { FORECAST, PAST, WINTER, SNOW }

enum class PrecipProduct(val kind: PrecipKind, val label: String, private val service: String, val layer: Int, val hours: Int, val total: Boolean) {
    // The first 6 hours of the latest issue: the rest of today up to where Day 1 starts.
    NEXT6(PrecipKind.FORECAST, "Next 6 hours", WPC, 13, 6, false),
    DAY1(PrecipKind.FORECAST, "Day 1", WPC, 1, 24, false),
    DAY2(PrecipKind.FORECAST, "Day 2", WPC, 2, 24, false),
    DAY3(PrecipKind.FORECAST, "Day 3", WPC, 3, 24, false),
    DAY45(PrecipKind.FORECAST, "Days 4–5", WPC, 4, 48, false),
    DAY67(PrecipKind.FORECAST, "Days 6–7", WPC, 5, 48, false),
    NEXT2(PrecipKind.FORECAST, "2 days", WPC, 8, 48, true),
    NEXT3(PrecipKind.FORECAST, "3 days", WPC, 9, 72, true),
    NEXT5(PrecipKind.FORECAST, "5 days", WPC, 10, 120, true),
    NEXT7(PrecipKind.FORECAST, "7 days", WPC, 11, 168, true),
    // The rolling hourly 24-hour total is all "missing" in the Northwest (that River Forecast
    // Center makes daily estimates only), so use the daily one, ending 12Z like the rest.
    PAST1(PrecipKind.PAST, "1 day", RFC, 32, 24, true),
    LAST2(PrecipKind.PAST, "2 days", RFC, 36, 48, true),
    LAST3(PrecipKind.PAST, "3 days", RFC, 40, 72, true),
    LAST7(PrecipKind.PAST, "7 days", RFC, 56, 168, true),
    LAST14(PrecipKind.PAST, "14 days", RFC, 64, 336, true),
    LAST30(PrecipKind.PAST, "30 days", RFC, 68, 720, true),
    // Winter: for each of days 1 to 3 (12Z to 12Z), the chance of at least so much snow or ice.
    WIN1_4(PrecipKind.WINTER, "4 in snow", WINTER, 1, 24, false),
    WIN1_8(PrecipKind.WINTER, "8 in snow", WINTER, 2, 24, false),
    WIN1_12(PrecipKind.WINTER, "12 in snow", WINTER, 3, 24, false),
    WIN1_ICE(PrecipKind.WINTER, "¼ in ice", WINTER, 4, 24, false),
    WIN2_4(PrecipKind.WINTER, "4 in snow", WINTER, 6, 24, false),
    WIN2_8(PrecipKind.WINTER, "8 in snow", WINTER, 7, 24, false),
    WIN2_12(PrecipKind.WINTER, "12 in snow", WINTER, 8, 24, false),
    WIN2_ICE(PrecipKind.WINTER, "¼ in ice", WINTER, 9, 24, false),
    WIN3_4(PrecipKind.WINTER, "4 in snow", WINTER, 11, 24, false),
    WIN3_8(PrecipKind.WINTER, "8 in snow", WINTER, 12, 24, false),
    WIN3_12(PrecipKind.WINTER, "12 in snow", WINTER, 13, 24, false),
    WIN3_ICE(PrecipKind.WINTER, "¼ in ice", WINTER, 14, 24, false),
    SNOW_DEPTH(PrecipKind.SNOW, "Depth", SNOW, 3, 0, false),
    SNOW_WATER(PrecipKind.SNOW, "Water equivalent", SNOW, 7, 0, false);

    val serviceUrl get() = "$BASE/$service"
    val past get() = kind == PrecipKind.PAST
    val snow get() = kind == PrecipKind.SNOW
    val forecast get() = kind == PrecipKind.FORECAST
    val winter get() = kind == PrecipKind.WINTER
    /** Winter: which day (1 to 3) and which threshold (0 to 3: 4, 8, 12 in snow, ¼ in ice). */
    val winterDay get() = layer / 5 + 1
    val winterThreshold get() = layer % 5 - 1
    /**
     * The zoom where a tile pixel is about one grid cell (1 km for snow at US latitudes). NOAA draws
     * cells as hard squares, so past this the map enlarges these tiles itself, blending pixels
     * smoothly, rather than fetching tiles made of blocks.
     */
    val maxZoom get() = if (snow) 7 else 8

    companion object {
        const val BASE = "https://mapservices.weather.noaa.gov"
    }
}

private const val WPC = "vector/rest/services/precip/wpc_qpf/MapServer"
private const val RFC = "raster/rest/services/obs/rfc_qpe/MapServer"
private const val WINTER = "vector/rest/services/precip/wpc_prob_winter_precip/MapServer"
private const val SNOW = "raster/rest/services/snow/NOHRSC_Snow_Analysis/MapServer"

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
        val meta = if (p.forecast || p.winter) {
            val a = try {
                query("${p.serviceUrl}/${p.layer}/query?where=1%3D1&outFields=start_time,end_time,issue_time&returnGeometry=false&resultRecordCount=1&f=json")
            } catch (e: IllegalStateException) {
                // Out of season the winter layers have nothing at all.
                if (p.winter) throw IllegalStateException("WPC isn't issuing these now; they run in winter") else throw e
            }
            PrecipMeta(utc(a.getString("start_time")), utc(a.getString("end_time")), utc(a.getString("issue_time")), now)
        } else if (p.snow) {
            // One analysis, valid at 06Z; the footprint layer just before the image carries its time.
            val a = query("${p.serviceUrl}/${p.layer - 1}/query?where=1%3D1&outFields=idp_validtime&returnGeometry=false&f=json")
            val at = a.getLong("idp_validtime")
            PrecipMeta(at, at, at, now)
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
        val f = File(root, "legend-${p.kind.name.lowercase()}.json")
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
        val c = Http.open(url)
        c.connectTimeout = 10_000; c.readTimeout = 20_000
        try {
            check(c.responseCode == 200) { "HTTP ${c.responseCode}" }
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally { c.disconnect() }
    }

    private fun utc(s: String) = LocalDateTime.parse(s, TIME).toInstant(ZoneOffset.UTC).toEpochMilli()

    companion object {
        private const val TAG = "valk"

        /** WPC's winter classes as chances: slight, moderate, high. */
        fun winterLabel(l: String): String? = when {
            l.startsWith("SLGT") -> "10–39%"
            l.startsWith("MDT") -> "40–69%"
            l.startsWith("HIGH") -> "70% or more"
            else -> null
        }

        /** "0.98" → "1", "2.00" → "2", "0.39" → "0.4", "197" → "197": NOAA's classes are centimeters in inches. */
        fun inches(v: String): String {
            val d = v.trim().toDoubleOrNull() ?: return v.trim()
            return if (d >= 0.95) Math.round(d).toString() else "%.1f".format(d).trimEnd('0').trimEnd('.')
        }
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
     * Winter areas are drawn as outlines only, so the tile is clear inside them: ask NOAA which
     * areas hold the point instead, and take the likeliest. Needs signal; null without it.
     */
    private fun winterAt(p: PrecipProduct, lat: Double, lon: Double): String? = try {
        val fs = JSONObject(get("${p.serviceUrl}/${p.layer}/query?geometry=$lon,$lat&geometryType=esriGeometryPoint&inSR=4326" +
            "&spatialRel=esriSpatialRelIntersects&outFields=dn&returnGeometry=false&f=json")).getJSONArray("features")
        val top = (0 until fs.length()).maxOfOrNull { fs.getJSONObject(it).getJSONObject("attributes").optDouble("dn", 0.0) } ?: 0.0
        when {
            top >= 3 -> "70% or more"
            top >= 2 -> "40–69%"
            top >= 1 -> "10–39%"
            else -> "Under 10%"
        }
    } catch (e: Exception) { Log.w(TAG, "winter at point: ${e.message}"); null }

    /**
     * What [p] shows at a point, as a legend class ("0.5–1 in"), read off the map's own tile
     * for it: a kept copy if any (works offline), else fetched now. Null if neither works.
     */
    fun valueAt(p: PrecipProduct, meta: PrecipMeta, legend: List<LegendEntry>, lat: Double, lon: Double): String? {
        if (p.winter) return winterAt(p, lat, lon)
        if (legend.isEmpty()) return null
        val mx = lon * HALF / 180
        val my = Math.log(Math.tan((90 + lat) * Math.PI / 360)) * HALF / Math.PI
        // The map asks for tiles up to its max zoom; take the most detailed copy there is.
        for (z in p.maxZoom downTo 0) {
            val f = pointTile(p, meta, z, mx, my) ?: continue
            if (f.first.exists()) return classify(f.first, f.second, f.third, p, legend)
        }
        val (f, px, py) = pointTile(p, meta, p.maxZoom, mx, my) ?: return null
        return try {
            val size = 2 * HALF / (1 shl p.maxZoom)
            val x = Math.floor((mx + HALF) / size).toInt(); val y = Math.floor((HALF - my) / size).toInt()
            val bbox = "${-HALF + x * size},${HALF - (y + 1) * size},${-HALF + (x + 1) * size},${HALF - y * size}"
            val bytes = Http.open(tiles(p, meta).replace("{bbox-epsg-3857}", bbox)).inputStream.use { it.readBytes() }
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
        if (android.graphics.Color.alpha(c) < 40) return if (p.snow) "No snow" else if (p.winter) "Under 10%" else "None"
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

    /** "SLGT: AT LEAST 10% PROB" → "10–39%", and so on: WPC's slight, moderate and high. */
    private fun winterClass(l: String): String? = winterLabel(l)

    /** "0.98 -2.00" → "1–2 in"; the first class, under 1 cm, is a trace. */
    private fun snowClass(l: String): String {
        val (a, b) = l.split('-').map { it.trim() }.takeIf { it.size == 2 } ?: return l
        return if (a.toDoubleOrNull() == 0.0) "Trace (under $b in)" else "${inches(a)}–${inches(b)} in"
    }

    /**
     * A class as a range. Past (RFC) labels are ranges already ("1 to 1.5"); forecast (WPC)
     * labels are each band's floor, wettest first, so the range runs to the label above.
     */
    private fun className(legend: List<LegendEntry>, i: Int, p: PrecipProduct): String {
        val l = legend[i].label.replace(" (inches)", "").trim()
        if (p.snow) return snowClass(l)
        if (p.winter) return winterClass(l) ?: l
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
