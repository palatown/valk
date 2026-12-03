package io.github.palatown.valk.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.palatown.valk.PointInfo
import io.github.palatown.valk.agoShort
import io.github.palatown.valk.data.PointForecast
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

private const val FT = 3.28084
private const val MM_IN = 25.4
private val UPDATED = DateTimeFormatter.ofPattern("EEE h:mm a")

/**
 * The NWS forecast in the point card: the next three periods, and all of them with NWS's own
 * words when tapped. Says what elevation it's for, the snow level and snow ahead.
 */
@Composable
fun ForecastSection(p: PointInfo) {
    val f = p.forecast
    var open by rememberSaveable(p.lat, p.lon) { mutableStateOf(false) }
    HorizontalDivider(Modifier.padding(top = 10.dp, bottom = 6.dp, end = 12.dp))
    if (f == null) {
        Text(
            "Forecast: " + when {
                !p.forecastDone -> "…"
                else -> p.forecastNote ?: "Not available"
            },
            style = MaterialTheme.typography.bodyMedium, color = Color.Gray,
        )
        return
    }
    Column(Modifier.padding(end = 12.dp).clip(RoundedCornerShape(8.dp)).clickable { open = !open }) {
        Text(forecastTitle(f, p.eleM), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        snowLine(f)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        val shown = if (open) f.periods else f.periods.take(3)
        Column(
            (if (open) Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState()) else Modifier).padding(top = 4.dp),
        ) {
            for (per in shown) {
                if (open || f.area != null) {
                    Text(per.name + (per.temp?.let { " · $it°" } ?: ""), style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 6.dp))
                    Text(per.detail, style = MaterialTheme.typography.bodySmall,
                        maxLines = if (open) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
                } else Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(per.name, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(104.dp),
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(per.temp?.let { "$it°" } ?: "", style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium, modifier = Modifier.width(44.dp))
                    Text(per.short ?: "", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f),
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(per.pop?.takeIf { it > 0 }?.let { "$it%" } ?: "", style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF1565C0), modifier = Modifier.padding(start = 6.dp))
                }
            }
        }
        Text(
            listOfNotNull(
                f.updated?.let { "NWS, issued ${UPDATED.format(local(it))}" } ?: "NWS",
                if (System.currentTimeMillis() - f.fetched > 2 * 3_600_000L) "fetched ${agoShort(f.fetched)}" else null,
                p.forecastNote?.takeIf { p.forecastDone },
                if (open) "Tap to show less" else "Tap for 7 days",
            ).joinToString(" · "),
            style = MaterialTheme.typography.labelSmall, color = Color.Gray, modifier = Modifier.padding(top = 4.dp),
        )
    }
}

/** "Forecast for 3,380 ft · Verlot, WA", or for a whole zone when that's what NWS had. */
private fun forecastTitle(f: PointForecast, pointEleM: Double?): String {
    if (f.area != null) return "Area forecast: ${f.area} (this spot's isn't available now)"
    val cell = f.cellEleM?.let { "%,d ft".format((it * FT).roundToInt()) }
    // The forecast is for a 2.5 km cell's average height; say so when the spot is well above or below it.
    val off = if (f.cellEleM != null && pointEleM != null && Math.abs(pointEleM - f.cellEleM) * FT >= 500)
        " (this spot ${"%,d".format((pointEleM * FT).roundToInt())} ft)" else ""
    return listOfNotNull(cell?.let { "Forecast for $it$off" } ?: "Forecast", f.place?.let { "near $it" }).joinToString(" ")
}

/** "Snow level 3,300–3,600 ft · snow 1 in next 24 h, 4 in next 3 days", only the parts there are. */
private fun snowLine(f: PointForecast): String? {
    val parts = mutableListOf<String>()
    f.snowLevelM?.let { r ->
        val lo = (r.start * FT / 100).roundToInt() * 100; val hi = (r.endInclusive * FT / 100).roundToInt() * 100
        parts += "Snow level " + if (lo == hi) "%,d ft".format(lo) else "%,d–%,d ft".format(lo, hi)
    }
    val s24 = f.snow24Mm?.div(MM_IN); val s72 = f.snow72Mm?.div(MM_IN)
    if (s72 != null) parts += when {
        s72 < 0.1 -> "no snow next 3 days"
        s24 != null && s24 >= 0.1 && s72 - s24 >= 0.1 -> "snow ${inch(s24)} next 24 h, ${inch(s72)} next 3 days"
        s24 != null && s24 >= 0.1 -> "snow ${inch(s24)} next 24 h"
        else -> "snow ${inch(s72)} next 3 days"
    }
    f.ice72Mm?.div(MM_IN)?.takeIf { it >= 0.01 }?.let { parts += "ice ${"%.2f".format(it)} in" }
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

private fun inch(v: Double) = if (v < 1) "%.1f in".format(v) else "${v.roundToInt()} in"

private fun local(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())
