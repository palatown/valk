package io.github.palatown.valk.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import io.github.palatown.valk.data.LegendEntry
import io.github.palatown.valk.data.Precip
import io.github.palatown.valk.data.PrecipMeta
import io.github.palatown.valk.data.PrecipProduct
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.PropertyFactory.rasterOpacity
import org.maplibre.android.style.layers.PropertyFactory.rasterResampling
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.sources.RasterSource
import org.maplibre.android.style.sources.TileSet
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

/** Which precipitation map is showing, if any. */
data class PrecipStyle(val product: PrecipProduct? = null, val opacity: Float = 0.6f)

/** NOAA's precipitation images as a raster layer, under contours and tracks. */
object PrecipLayer {
    private const val SOURCE = "valk-precip"
    private const val LAYER = "valk-precip"
    /** Tile URL on the map now; a new run or product swaps the source. */
    private var shown: String? = null

    fun show(style: Style, s: PrecipStyle, meta: PrecipMeta?) {
        val p = s.product
        val url = if (p != null && meta != null) Precip.tiles(p, meta) else null
        if (style.getSource(SOURCE) == null || shown != url) {
            style.removeLayer(LAYER); style.removeSource(SOURCE)
            shown = url
            if (url == null) return
            style.addSource(RasterSource(SOURCE, TileSet("2.1.0", url).apply { maxZoom = p!!.maxZoom.toFloat() }, 256))
            val layer = RasterLayer(LAYER, SOURCE).withProperties(rasterResampling(Property.RASTER_RESAMPLING_LINEAR))
            val below = listOf("valk-contours-minor", "valk-sel-casing").firstOrNull { style.getLayer(it) != null }
            if (below != null) style.addLayerBelow(layer, below) else style.addLayer(layer)
        }
        style.getLayer(LAYER)?.setProperties(rasterOpacity(s.opacity))
    }
}

private val DAY = DateTimeFormatter.ofPattern("EEE")
private val WHEN = DateTimeFormatter.ofPattern("EEE h a")
private val WHEN_DATE = DateTimeFormatter.ofPattern("EEE MMM d, h a")
private val HOUR = DateTimeFormatter.ofPattern("h a")
private fun local(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())

/** Chip name: forecast days by weekday once their times are known ("Sun", "Wed–Thu"). */
fun precipChip(p: PrecipProduct, meta: PrecipMeta?): String {
    if (!p.forecast || p.total || meta == null) return p.label
    if (p.hours <= 6) return if (local(meta.start).toLocalDate() == java.time.LocalDate.now()) "Today" else p.label
    // Days run 00Z to 00Z (late afternoon to late afternoon here): name each by the day its middle falls on.
    val first = local(meta.start + 12 * 3_600_000L)
    return if (p.hours <= 24) DAY.format(first) else "${DAY.format(first)}–${DAY.format(first.plusDays(1))}"
}

/** "Sat Nov 14, 4 AM – Sat Nov 21, 4 AM" and, for forecasts, when NOAA made it. */
fun precipWindow(p: PrecipProduct, meta: PrecipMeta): String {
    if (p.snow) return "On the ground at ${WHEN_DATE.format(local(meta.end))}"
    val span = "${WHEN_DATE.format(local(meta.start))} – ${WHEN_DATE.format(local(meta.end))}"
    return if (p.past) "Total for $span" else "Forecast for $span\nIssued ${WHEN.format(local(meta.issued))}"
}

/** Short line for the map: "Past 7 days · to Sat 4 AM", "Sun · Sat 4 PM – Sun 4 PM", "Next 3 days · from Sat 4 PM". */
fun precipBadge(p: PrecipProduct, meta: PrecipMeta?): String {
    val name = if (p.snow) "Snow ${p.label.lowercase()}" else if (p.past) "Past ${p.label}" else if (p.total) "Next ${p.label}" else precipChip(p, meta)
    if (meta == null) return name
    return name + " · " + when {
        p.snow -> WHEN.format(local(meta.end))
        p.past -> "to ${WHEN.format(local(meta.end))}"
        p.total -> "from ${WHEN.format(local(meta.start))}"
        else -> "${WHEN.format(local(meta.start))} – ${WHEN.format(local(meta.end))}"
    }
}

/** The precipitation menu: forecast or past totals, one at a time. */
@Composable
fun PrecipSheet(
    style: PrecipStyle, onStyle: (PrecipStyle) -> Unit,
    metas: Map<PrecipProduct, PrecipMeta>, legend: List<LegendEntry>, status: String?,
) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 24.dp)) {
        Text("Precipitation and snow", style = MaterialTheme.typography.titleMedium)
        Text("NOAA, US only. Tap the selected one again to hide it.", style = MaterialTheme.typography.bodySmall, color = Color.Gray)

        @Composable
        fun row(title: String, products: List<PrecipProduct>) {
            Text(title, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 10.dp, bottom = 2.dp))
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (p in products) FilterChip(
                    selected = style.product == p,
                    onClick = { onStyle(style.copy(product = if (style.product == p) null else p)) },
                    label = { Text(precipChip(p, metas[p])) },
                )
            }
        }
        HorizontalDivider(Modifier.padding(top = 12.dp, bottom = 4.dp))
        Text("Forecast", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        row("By day", PrecipProduct.entries.filter { it.forecast && !it.total })
        row("Total over the next", PrecipProduct.entries.filter { it.forecast && it.total })
        HorizontalDivider(Modifier.padding(top = 12.dp, bottom = 4.dp))
        Text("Past", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        // NOAA makes these once a day, so they stop at early this morning; say so, with the time.
        val through = PrecipProduct.entries.filter { it.past }.mapNotNull { metas[it]?.end }.maxOrNull()
        Text(
            through?.let {
                val hour = HOUR.format(local(it))
                "Days run $hour to $hour. Latest through ${WHEN.format(local(it))}; totals up to now aren't available."
            } ?: "Days run early morning to early morning. Totals up to now aren't available.",
            style = MaterialTheme.typography.bodySmall, color = Color.Gray,
        )
        row("Total over the last", PrecipProduct.entries.filter { it.past })
        HorizontalDivider(Modifier.padding(top = 12.dp, bottom = 4.dp))
        Text("Snow on the ground", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Text(
            "NOAA's snow model on a 1 km grid, kept in step with stations, flights and satellites. Once a day, " +
                "as of 06 UTC (late evening in the US). Water equivalent is how much water the snow would melt to.",
            style = MaterialTheme.typography.bodySmall, color = Color.Gray,
        )
        row("Latest", PrecipProduct.entries.filter { it.snow })

        val p = style.product
        if (p != null) {
            HorizontalDivider(Modifier.padding(top = 12.dp, bottom = 8.dp))
            metas[p]?.let { Text(precipWindow(p, it), style = MaterialTheme.typography.bodyMedium) }
            status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Color.Gray) }
            if (legend.isNotEmpty()) Legend(legend, p.snow)
            Text("Opacity", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
            Slider(value = style.opacity, onValueChange = { onStyle(style.copy(opacity = (it * 20).roundToInt() / 20f)) }, valueRange = 0.2f..1f)
        }
    }
}

/** NOAA's color key, wettest last, without the "nothing" and "missing" entries. */
/** The legend's classes, driest first, with short labels and their swatches. */
@Composable
private fun rememberLegend(entries: List<LegendEntry>, snow: Boolean) = remember(entries, snow) {
    // The first class, a trace under 1 cm, is drawn clear like bare ground, so it has no swatch to show.
    if (snow) return@remember entries.mapNotNull { e ->
        val (a, b) = e.label.split('-').map { it.trim() }.let { it.getOrElse(0) { "" } to it.getOrElse(1) { "" } }
        if (a.toDoubleOrNull() == 0.0) null
        else "${Precip.inches(a)}–${Precip.inches(b)}" to BitmapFactory.decodeByteArray(e.png, 0, e.png.size)?.asImageBitmap()
    }
    entries.filter { e -> val l = e.label.lowercase(); !l.startsWith("missing") && !l.startsWith("less than") && l != "0" }
        .reversed()
        .map { it.label.replace(" (inches)", "").replace("Greater than or equal to ", "≥").replace(" to ", "–").replace(".00", "") to
            BitmapFactory.decodeByteArray(it.png, 0, it.png.size)?.asImageBitmap() }
}

/** The legend on the map, under the precipitation chip: a column of swatches, wettest at the bottom. */
@Composable
fun MapLegend(entries: List<LegendEntry>, modifier: Modifier = Modifier, snow: Boolean = false) {
    val shown = rememberLegend(entries, snow)
    if (shown.isEmpty()) return
    androidx.compose.material3.Surface(shape = androidx.compose.foundation.shape.RoundedCornerShape(10.dp), tonalElevation = 3.dp,
        shadowElevation = 4.dp, color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f), modifier = modifier) {
        Column(Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
            Text("Inches", style = MaterialTheme.typography.labelSmall, color = Color.Gray)
            for ((label, img) in shown) Row(verticalAlignment = Alignment.CenterVertically) {
                if (img != null) Image(img, null, Modifier.size(width = 18.dp, height = 11.dp))
                Text(label, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(start = 6.dp))
            }
        }
    }
}

@Composable
private fun Legend(entries: List<LegendEntry>, snow: Boolean) {
    val shown = rememberLegend(entries, snow)
    Text("Inches", style = MaterialTheme.typography.labelSmall, color = Color.Gray, modifier = Modifier.padding(top = 8.dp))
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((label, img) in shown) Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (img != null) Image(img, null, Modifier.size(width = 28.dp, height = 14.dp))
            Text(label, style = MaterialTheme.typography.labelSmall)
        }
    }
}
