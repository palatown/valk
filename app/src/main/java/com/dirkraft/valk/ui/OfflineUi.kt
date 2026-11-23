package com.dirkraft.valk.ui

import android.graphics.PointF
import androidx.compose.foundation.Canvas
import com.dirkraft.valk.data.OfflineLayer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.foundation.clickable
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material.icons.filled.Layers
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.dirkraft.valk.OfflineEstimate
import com.dirkraft.valk.data.Cell
import com.dirkraft.valk.data.OfflineWorker.Companion.mb
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression.get
import org.maplibre.android.style.expressions.Expression.literal
import org.maplibre.android.style.expressions.Expression.match
import org.maplibre.android.style.expressions.Expression.stop
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory.fillColor
import org.maplibre.android.style.layers.PropertyFactory.fillOpacity
import org.maplibre.android.style.layers.PropertyFactory.lineColor
import org.maplibre.android.style.layers.PropertyFactory.lineOpacity
import org.maplibre.android.style.layers.PropertyFactory.lineWidth
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.ln
import kotlin.math.sinh
import kotlin.math.tan

/** Colors for painted zooms, light (coarse) to dark (most detail). */
val OFFLINE_COLORS = mapOf(
    7 to "#FFE9A0", 8 to "#FFD27A", 9 to "#FFB458", 10 to "#FB9142", 11 to "#F06B3A",
    12 to "#D9493F", 13 to "#B83457", 14 to "#8C2C73", 15 to "#5B2A86",
)

private fun color(hex: String) = Color(android.graphics.Color.parseColor(hex))

/** The painted cells on the map, shaded by zoom, while editing. */
object OfflineCellsLayer {
    private const val ID = "valk-offline-cells"

    fun show(style: Style, draft: Map<Int, Int>?) {
        val src = style.getSourceAs<GeoJsonSource>(ID) ?: GeoJsonSource(ID).also { s ->
            style.addSource(s)
            val c = match(get("z"), literal("#5B2A86"), *OFFLINE_COLORS.map { (z, hex) -> stop(z, hex) }.toTypedArray())
            style.addLayer(FillLayer(ID, ID).withProperties(fillColor(c), fillOpacity(0.45f)))
            style.addLayer(LineLayer("$ID-edge", ID).withProperties(lineColor(c), lineWidth(0.6f), lineOpacity(0.8f)))
        }
        val n = 1 shl Cell.Z
        fun lon(x: Int) = x.toDouble() / n * 360 - 180
        fun lat(y: Int) = atan(sinh(PI * (1 - 2.0 * y / n))) * 180 / PI
        val features = (draft ?: emptyMap()).map { (k, z) ->
            val x = Cell.x(k); val y = Cell.y(k)
            val ring = listOf(Point.fromLngLat(lon(x), lat(y)), Point.fromLngLat(lon(x + 1), lat(y)),
                Point.fromLngLat(lon(x + 1), lat(y + 1)), Point.fromLngLat(lon(x), lat(y + 1)), Point.fromLngLat(lon(x), lat(y)))
            Feature.fromGeometry(Polygon.fromLngLats(listOf(ring))).also { it.addNumberProperty("z", z) }
        }
        src.setGeoJson(FeatureCollection.fromFeatures(features))
    }

    /** Cells under a screen-space box (the brush), via the map's projection. */
    fun cellsIn(map: MapLibreMap, cx: Float, cy: Float, r: Float): List<Int> {
        val n = 1 shl Cell.Z
        val a = map.projection.fromScreenLocation(PointF(cx - r, cy - r))
        val b = map.projection.fromScreenLocation(PointF(cx + r, cy + r))
        fun tx(lon: Double) = floor((lon + 180) / 360 * n).toInt().coerceIn(0, n - 1)
        fun ty(lat: Double): Int {
            val rr = Math.toRadians(lat.coerceIn(-85.0, 85.0))
            return floor((1 - ln(tan(rr) + 1 / Math.cos(rr)) / PI) / 2 * n).toInt().coerceIn(0, n - 1)
        }
        val x0 = tx(minOf(a.longitude, b.longitude)); val x1 = tx(maxOf(a.longitude, b.longitude))
        val y0 = ty(maxOf(a.latitude, b.latitude)); val y1 = ty(minOf(a.latitude, b.latitude))
        if ((x1 - x0 + 1).toLong() * (y1 - y0 + 1) > 20_000) return emptyList() // zoomed far out: too coarse to paint
        return (x0..x1).flatMap { x -> (y0..y1).map { y -> Cell.key(x, y) } }
    }
}

private enum class Tool { PAN, PAINT, ERASE }

/**
 * Painting offline areas over the map: pan to move around, paint at a zoom, or erase.
 * The map's own gestures work only in pan mode; the other tools take the finger.
 */
@Composable
fun OfflineEditor(
    map: MapLibreMap,
    estimate: OfflineEstimate?,
    onPaint: (cells: List<Int>, zoom: Int?) -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit,
) {
    var tool by rememberSaveable { mutableStateOf(Tool.PAINT) }
    var zoom by rememberSaveable { mutableStateOf(13) }
    var finger by remember { mutableStateOf<Offset?>(null) }
    val brush = with(LocalDensity.current) { 22.dp.toPx() }

    Box(Modifier.fillMaxSize()) {
        if (tool != Tool.PAN) {
            Box(Modifier.fillMaxSize().pointerInput(tool, zoom) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    fun at(p: Offset) {
                        finger = p
                        onPaint(OfflineCellsLayer.cellsIn(map, p.x, p.y, brush), if (tool == Tool.ERASE) null else zoom)
                    }
                    at(down.position); down.consume()
                    while (true) {
                        val e = awaitPointerEvent()
                        val c = e.changes.firstOrNull() ?: break
                        if (!c.pressed) break
                        at(c.position); c.consume()
                    }
                    finger = null
                }
            })
            finger?.let { f ->
                Canvas(Modifier.fillMaxSize()) {
                    drawCircle(Color.White, brush * 1.2f, f, style = Stroke(5f))
                    drawCircle(if (tool == Tool.ERASE) Color.Black else color(OFFLINE_COLORS.getValue(zoom)), brush * 1.2f, f, style = Stroke(2.5f))
                }
            }
        }

        // Top: cancel and save.
        Surface(
            shape = RoundedCornerShape(50), tonalElevation = 3.dp, shadowElevation = 4.dp,
            modifier = Modifier.align(Alignment.TopCenter).safeDrawingPadding().padding(12.dp),
        ) {
            Row(Modifier.padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onCancel) { Text("Cancel") }
                Text("Offline areas", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(horizontal = 12.dp))
                Button(onClick = onSave) { Text("Save") }
            }
        }

        // Bottom: tools, zoom, size.
        Surface(
            shape = RoundedCornerShape(16.dp), tonalElevation = 3.dp, shadowElevation = 6.dp,
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(12.dp).fillMaxWidth(),
        ) {
            Column(Modifier.padding(12.dp)) {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    val tools = listOf(Triple(Tool.PAN, "Pan", Icons.Default.PanTool), Triple(Tool.PAINT, "Highlight", Icons.Default.Brush),
                        Triple(Tool.ERASE, "Erase", Icons.Default.CleaningServices))
                    for ((i, t) in tools.withIndex()) SegmentedButton(
                        selected = tool == t.first, onClick = { tool = t.first },
                        shape = SegmentedButtonDefaults.itemShape(i, tools.size),
                        icon = { Icon(t.third, null, Modifier.size(18.dp)) },
                    ) { Text(t.second) }
                }
                if (tool == Tool.PAINT) {
                    Text("Most detailed zoom", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 10.dp, bottom = 4.dp))
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (z in Cell.MIN_ZOOM..Cell.MAX_ZOOM) FilterChip(
                            selected = z == zoom, onClick = { zoom = z },
                            leadingIcon = { Box(Modifier.size(10.dp).background(color(OFFLINE_COLORS.getValue(z)), CircleShape)) },
                            label = { Text("$z") },
                        )
                    }
                    Text(ZOOM_HINTS[zoom] ?: "", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                EstimateLines(estimate, "Highlight areas to see their size")
            }
        }
    }
}

/** What each zoom gets you, roughly. */
private val ZOOM_HINTS = mapOf(
    7 to "Highways and cities", 8 to "Main roads, towns", 9 to "More roads and towns", 10 to "Most roads, big parks",
    11 to "All roads, rivers, big trails", 12 to "Trails and streams", 13 to "All trails, buildings start",
    14 to "Full detail", 15 to "Full detail, sharpest when zoomed in",
)

/** Total, to download and free space, then the same per layer; shared by the editor and the menu. */
@Composable
private fun EstimateLines(e: OfflineEstimate?, empty: String) {
    Text(when {
        e == null -> empty
        e.total == null -> "Size unknown · ${mb(e.free)} free"
        else -> "Total ${mb(e.total)} · ${mb(e.download ?: 0)} to download · ${mb(e.free)} free"
    }, style = MaterialTheme.typography.bodyMedium)
    e?.parts?.takeIf { it.size > 1 }?.forEach { p ->
        val name = when (p.layer) { OfflineLayer.VECTOR -> "Streets & trails"; OfflineLayer.USGS -> "USGS Topo"; OfflineLayer.DEM -> "Elevation" }
        val ap = if (p.approx) "~" else ""
        Text("$name: $ap${mb(p.total)} · $ap${mb(p.download)} to download", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
    }
    e?.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Color.Gray) }
}

/** Roughly how far apart elevation samples are at zoom [z], mid-latitudes (256 px tiles). */
private fun demSpacing(z: Int): String {
    val m = 40_075_016.0 * 0.7 / (256.0 * (1 shl z))
    return if (m >= 1000) "%.1f km".format(m / 1000) else "${m.roundToInt()} m"
}

/** Download state from the background worker, for the menu. */
data class OfflineProgress(val running: Boolean, val waiting: Boolean, val done: Long, val total: Long)

/** The Offline maps menu: what's saved, download progress, and the way into the highlighter. */
@Composable
fun OfflineSheet(
    cells: Map<Int, Pair<Int, Int>>,
    bytes: Long,
    build: String?,
    status: String?,
    progress: OfflineProgress?,
    wifiOnly: Boolean,
    onWifiOnly: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDownload: () -> Unit,
    onPause: () -> Unit,
    onLayers: () -> Unit,
    /** Layers kept offline, and how to change that. */
    kept: Set<OfflineLayer>,
    onKeep: (OfflineLayer, Boolean) -> Unit,
    /** Cells with something not downloaded yet, over all kept layers. */
    pending: Int,
    /** Size of the saved areas with the layers kept now. */
    estimate: OfflineEstimate?,
    /** Most detailed elevation zoom kept offline, and how to change it. */
    demMax: Int,
    onDemMax: (Int) -> Unit,
) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 24.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Offline maps", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            FilledTonalButton(onClick = onLayers, contentPadding = PaddingValues(start = 12.dp, end = 16.dp)) {
                Icon(Icons.Default.Layers, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text("Map layers", style = MaterialTheme.typography.labelLarge)
            }
        }
        // Turning a layer off deletes its tiles, so ask first.
        var confirmOff by remember { mutableStateOf<Pair<OfflineLayer, String>?>(null) }
        fun keep(l: OfflineLayer, label: String, on: Boolean) = if (on) onKeep(l, true) else confirmOff = l to label

        Section("Base map")
        for (m in BaseMap.entries) {
            val layer = when (m) { BaseMap.VECTOR -> OfflineLayer.VECTOR; BaseMap.USGS -> OfflineLayer.USGS; BaseMap.OPENTOPO -> null }
            val on = layer != null && layer in kept
            val toggle = { if (layer != null) keep(layer, m.label, !on) }
            Row(
                Modifier.fillMaxWidth().clickable(enabled = layer != null, onClick = toggle).padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = on, onCheckedChange = { toggle() }, enabled = layer != null)
                Column {
                    Text(m.label, style = MaterialTheme.typography.bodyLarge, color = if (layer == null) Color.Gray else Color.Unspecified)
                    Text(m.note, style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                    // OpenTopoMap is run by volunteers, and its terms don't allow downloading areas.
                    if (layer == null) Text("Its terms don't allow downloading areas", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error)
                }
            }
        }

        // Relief and contours are both drawn from elevation data, so they go together.
        Section("Elevation")
        Text(LayerNotes.TOGETHER, style = MaterialTheme.typography.bodySmall, color = Color.Gray, modifier = Modifier.padding(top = 4.dp))
        val elevation = OfflineLayer.DEM in kept
        val setElevation = { v: Boolean -> keep(OfflineLayer.DEM, "elevation data", v) }
        ToggleRow("Elevation data", LayerNotes.ELEVATION, elevation, setElevation)
        Column(Modifier.padding(start = 16.dp)) {
            ToggleRow("Shaded relief", LayerNotes.RELIEF, elevation, setElevation)
            ToggleRow("Contour lines", LayerNotes.CONTOURS, elevation, setElevation)
        }
        if (elevation) {
            // Elevation is by far the biggest layer, so it gets its own limit.
            var lowerTo by remember { mutableStateOf<Int?>(null) }
            Text("Most detailed zoom", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (z in 10..Cell.MAX_ZOOM) FilterChip(
                    selected = z == demMax, onClick = { if (z < demMax) lowerTo = z else onDemMax(z) },
                    label = { Text("$z") },
                )
            }
            Text("A height about every ${demSpacing(demMax)}" +
                (if (demMax >= 14) " (US survey data is mostly ~10 m apart, so 15 adds little over 14)" else "") +
                ". Areas highlighted at a lower zoom stay lower. " +
                "Zoomed in further, relief and contours load more detail with signal, and are enlarged from this zoom without.",
                style = MaterialTheme.typography.bodySmall, color = Color.Gray)
            lowerTo?.let { z ->
                AlertDialog(
                    onDismissRequest = { lowerTo = null },
                    title = { Text("Keep elevation only to zoom $z?") },
                    text = { Text("Downloaded elevation tiles past zoom $z will be deleted from the phone.") },
                    confirmButton = { TextButton(onClick = { onDemMax(z); lowerTo = null }) { Text("Delete") } },
                    dismissButton = { TextButton(onClick = { lowerTo = null }) { Text("Cancel") } },
                )
            }
        }

        confirmOff?.let { (l, label) ->
            AlertDialog(
                onDismissRequest = { confirmOff = null },
                title = { Text("Stop keeping $label offline?") },
                text = { Text("Its downloaded tiles for your areas will be deleted from the phone. You can download them again later.") },
                confirmButton = { TextButton(onClick = { onKeep(l, false); confirmOff = null }) { Text("Delete") } },
                dismissButton = { TextButton(onClick = { confirmOff = null }) { Text("Cancel") } },
            )
        }

        Section("Areas")
        val wanted = cells.filterValues { it.first > 0 }
        Text(if (wanted.isEmpty()) "No offline areas yet" else "${wanted.size} cells highlighted · ${mb(bytes)} on the phone",
            style = MaterialTheme.typography.bodyLarge)
        build?.let { b ->
            val d = runCatching { LocalDate.parse(b, DateTimeFormatter.BASIC_ISO_DATE) }.getOrNull()
            Text("Streets & trails data from ${d?.format(DateTimeFormatter.ofPattern("MMM d, yyyy")) ?: b} (OpenStreetMap via Protomaps)",
                style = MaterialTheme.typography.bodySmall, color = Color.Gray)
        }
        if (wanted.isNotEmpty()) {
            Spacer(Modifier.size(8.dp))
            EstimateLines(estimate, "Measuring…")
        }
        status?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
        }

        if (progress?.running == true || progress?.waiting == true) {
            Spacer(Modifier.size(8.dp))
            if (progress.waiting) Text(if (wifiOnly) "Waiting for Wi-Fi…" else "Waiting for a connection…", style = MaterialTheme.typography.bodyMedium)
            else Text(if (progress.total > 0) "Downloading ${mb(progress.done)} of ${mb(progress.total)}" else "Starting download…",
                style = MaterialTheme.typography.bodyMedium)
            if (progress.total > 0) LinearProgressIndicator({ (progress.done.toFloat() / progress.total).coerceIn(0f, 1f) }, Modifier.fillMaxWidth().padding(top = 4.dp))
            else LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
            OutlinedButton(onClick = onPause, modifier = Modifier.padding(top = 8.dp)) { Text("Pause") }
        } else if (pending > 0 && status == null) {
            Text("$pending cells not downloaded yet", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
            Button(onClick = onDownload, modifier = Modifier.padding(top = 4.dp)) { Text("Download") }
        }

        Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Download on Wi-Fi only", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Switch(checked = wifiOnly, onCheckedChange = onWifiOnly)
        }
        Button(onClick = onEdit, enabled = status == null, modifier = Modifier.padding(top = 16.dp).fillMaxWidth()) {
            Text(if (wanted.isEmpty()) "Highlight areas" else "Edit areas")
        }
    }
}

@Composable
private fun ToggleRow(label: String, note: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Color.Gray) }
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
