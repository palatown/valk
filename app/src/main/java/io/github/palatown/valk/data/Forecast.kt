package io.github.palatown.valk.data

import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.time.Duration
import java.time.OffsetDateTime

/** One half-day of a forecast, as the National Weather Service words it. */
data class ForecastPeriod(
    val name: String, val start: Long, val temp: Int?, val pop: Int?,
    val wind: String?, val short: String?, val detail: String,
)

/**
 * The forecast for a point, US only, from the National Weather Service (api.weather.gov).
 * [area] is set when it's the forecast for a whole zone ("Cascades of Snohomish County"), which
 * NWS gives when the one for the point's own 2.5 km cell isn't available.
 */
data class PointForecast(
    val periods: List<ForecastPeriod>,
    val area: String?,
    /** The forecast cell's average elevation, which on a slope can be far from the point's. */
    val cellEleM: Double?,
    val place: String?,
    val updated: Long?,
    val fetched: Long,
    /** Over the next 24 hours, meters; null when the cell's numbers didn't come. */
    val snowLevelM: ClosedFloatingPointRange<Double>?,
    val snow24Mm: Double?, val snow72Mm: Double?, val ice72Mm: Double?,
)

/** There's no NWS forecast here: outside the US, or offshore. */
class NoForecastHere : Exception("No NWS forecast here")

/**
 * Point forecasts from the National Weather Service API. A point is looked up once to find its
 * forecast cell and zone (that doesn't change, so it's kept). Forecasts are kept an hour (NWS
 * updates them about hourly), and the last one is shown, with its age, when there's no signal.
 */
class Forecasts(private val root: File) {
    /** The last forecast kept for the point's cell, however old; null if none or the cell isn't known yet. */
    fun cached(lat: Double, lon: Double): PointForecast? = try {
        cell(lat, lon, fetch = false)?.let { c -> read(c) }
    } catch (e: Exception) { null }

    /** A forecast for the point: the kept one if under an hour old, else asked for now. Throws if it can't. */
    fun get(lat: Double, lon: Double): PointForecast {
        val c = cell(lat, lon, fetch = true)!!
        read(c)?.takeIf { System.currentTimeMillis() - it.fetched < FRESH_MS }?.let { return it }
        val now = System.currentTimeMillis()
        val cellUrl = "$API/gridpoints/${c.getString("office")}/${c.getInt("x")},${c.getInt("y")}"
        var area: String? = null
        val fc = try {
            fetchJson("$cellUrl/forecast", retry = true)
        } catch (e: Exception) {
            if (e is FileNotFoundException) throw e
            // NWS's own pages fall back to the zone's forecast when the cell's fails; so do we.
            Log.w(TAG, "cell forecast: ${e.message}; using the zone's")
            val zone = c.getString("zone")
            area = try { fetchJson("$API/zones/forecast/$zone").getJSONObject("properties").getString("name") } catch (e2: Exception) { zone }
            fetchJson("$API/zones/forecast/$zone/forecast")
        }
        // The numbers behind the words (snow level, snowfall); a big answer, and the forecast is fine without it.
        val grid = if (area == null) try { gridNumbers(fetchJson(cellUrl), now) } catch (e: Exception) {
            Log.w(TAG, "grid numbers: ${e.message}"); null
        } else null
        val p = fc.getJSONObject("properties")
        val saved = JSONObject()
            .put("fetched", now)
            .put("area", area)
            .put("place", c.optString("place").ifEmpty { null })
            .put("updated", p.optString("updateTime").ifEmpty { p.optString("updated") })
            .put("cellEleM", p.optJSONObject("elevation")?.optDouble("value")?.takeIf { !it.isNaN() })
            .put("periods", p.getJSONArray("periods"))
            .put("grid", grid)
        root.resolve("fc").mkdirs()
        fcFile(c).writeText(saved.toString())
        prune()
        return parse(saved)
    }

    /** The point's forecast office, cell and zone, kept per ~100 m spot. */
    private fun cell(lat: Double, lon: Double, fetch: Boolean): JSONObject? {
        val f = root.resolve("points/%.3f_%.3f.json".format(java.util.Locale.US, lat, lon))
        if (f.exists()) return JSONObject(f.readText()).also { if (it.optBoolean("none")) throw NoForecastHere() }
        if (!fetch) return null
        val p = try {
            fetchJson("$API/points/%.4f,%.4f".format(java.util.Locale.US, lat, lon)).getJSONObject("properties")
        } catch (e: FileNotFoundException) {
            f.parentFile!!.mkdirs(); f.writeText(JSONObject().put("none", true).toString())
            throw NoForecastHere()
        }
        val loc = p.optJSONObject("relativeLocation")?.optJSONObject("properties")
        val c = JSONObject()
            .put("office", p.getString("gridId")).put("x", p.getInt("gridX")).put("y", p.getInt("gridY"))
            .put("zone", p.getString("forecastZone").substringAfterLast('/'))
            .put("place", loc?.let { "${it.optString("city")}, ${it.optString("state")}" })
        f.parentFile!!.mkdirs(); f.writeText(c.toString())
        return c
    }

    private fun fcFile(c: JSONObject) = root.resolve("fc/${c.getString("office")}-${c.getInt("x")}-${c.getInt("y")}.json")

    private fun read(c: JSONObject): PointForecast? = fcFile(c).takeIf { it.exists() }?.let { parse(JSONObject(it.readText())) }

    private fun parse(s: JSONObject): PointForecast {
        val ps = s.getJSONArray("periods")
        val periods = List(ps.length()) { i ->
            val p = ps.getJSONObject(i)
            ForecastPeriod(
                name = p.getString("name"),
                start = p.optString("startTime").takeIf { it.isNotEmpty() }?.let { OffsetDateTime.parse(it).toInstant().toEpochMilli() } ?: 0L,
                temp = if (p.isNull("temperature") || !p.has("temperature")) null else p.optInt("temperature"),
                pop = p.optJSONObject("probabilityOfPrecipitation")?.let { if (it.isNull("value")) null else it.optInt("value") },
                wind = listOf(p.optString("windDirection"), p.optString("windSpeed")).filter { it.isNotEmpty() }.joinToString(" ").ifEmpty { null },
                short = p.optString("shortForecast").ifEmpty { null },
                detail = p.optString("detailedForecast"),
            )
        }
        val g = s.optJSONObject("grid")
        return PointForecast(
            periods = periods,
            area = s.optString("area").takeIf { !s.isNull("area") && it.isNotEmpty() },
            cellEleM = s.optDouble("cellEleM").takeIf { !it.isNaN() },
            place = s.optString("place").takeIf { !s.isNull("place") && it.isNotEmpty() },
            updated = s.optString("updated").takeIf { it.isNotEmpty() }?.let { runCatching { OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() },
            fetched = s.getLong("fetched"),
            snowLevelM = g?.let { if (it.has("snowLevelLo") && it.has("snowLevelHi")) it.getDouble("snowLevelLo")..it.getDouble("snowLevelHi") else null },
            snow24Mm = g?.optDouble("snow24")?.takeIf { !it.isNaN() },
            snow72Mm = g?.optDouble("snow72")?.takeIf { !it.isNaN() },
            ice72Mm = g?.optDouble("ice72")?.takeIf { !it.isNaN() },
        )
    }

    /** Snow level's range and snowfall and ice totals ahead, from the cell's hourly numbers. */
    private fun gridNumbers(grid: JSONObject, now: Long): JSONObject {
        val p = grid.getJSONObject("properties")
        val out = JSONObject()
        fun series(name: String): List<Triple<Long, Long, Double>> {
            val vs = p.optJSONObject(name)?.optJSONArray("values") ?: return emptyList()
            return List(vs.length()) { vs.getJSONObject(it) }.mapNotNull { v ->
                if (v.isNull("value")) return@mapNotNull null
                val (start, dur) = v.getString("validTime").split('/')
                val s = OffsetDateTime.parse(start).toInstant().toEpochMilli()
                Triple(s, s + Duration.parse(dur).toMillis(), v.getDouble("value"))
            }
        }
        // Amounts are per block of hours; count the part of each block that falls in the window.
        fun total(name: String, hours: Int): Double = series(name).sumOf { (s, e, v) ->
            val overlap = minOf(e, now + hours * 3_600_000L) - maxOf(s, now)
            if (overlap <= 0 || e <= s) 0.0 else v * overlap / (e - s)
        }
        val level = series("snowLevel").filter { (s, e, _) -> e > now && s < now + 24 * 3_600_000L }.map { it.third }
        if (level.isNotEmpty()) out.put("snowLevelLo", level.min()).put("snowLevelHi", level.max())
        if (p.has("snowfallAmount")) out.put("snow24", total("snowfallAmount", 24)).put("snow72", total("snowfallAmount", 72))
        if (p.has("iceAccumulation")) out.put("ice72", total("iceAccumulation", 72))
        return out
    }

    /** GETs JSON from NWS. A 404 throws FileNotFoundException; other failures throw too, after one retry if asked. */
    private fun fetchJson(url: String, retry: Boolean = false): JSONObject {
        repeat(if (retry) 2 else 1) { attempt ->
            val c = Http.open(url)
            c.connectTimeout = 10_000; c.readTimeout = 20_000
            c.setRequestProperty("Accept", "application/geo+json")
            try {
                val code = c.responseCode
                if (code == 200) return JSONObject(c.inputStream.bufferedReader().use { it.readText() })
                if (code == 404) throw FileNotFoundException(url)
                if (attempt == 0 && retry && code >= 500) { Thread.sleep(1500); return@repeat }
                error("HTTP $code")
            } finally { c.disconnect() }
        }
        error("no answer")
    }

    /** Drops kept forecasts over a week old. */
    private fun prune() {
        val cutoff = System.currentTimeMillis() - 7 * 86_400_000L
        root.resolve("fc").listFiles()?.forEach { if (it.lastModified() < cutoff) it.delete() }
    }

    companion object {
        private const val TAG = "valk"
        private const val API = "https://api.weather.gov"
        const val FRESH_MS = 60 * 60_000L
    }
}
