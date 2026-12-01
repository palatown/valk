package io.github.palatown.valk.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DownloadForOffline
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import io.github.palatown.valk.ValkViewModel
import kotlin.math.roundToInt

/** Base map and overlays, opened from its own map button. Changes apply immediately. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun LayersSheet(
    baseMap: BaseMap, onBaseMap: (BaseMap) -> Unit,
    lineWidth: Float, onLineWidth: (Float) -> Unit,
    relief: Boolean, onRelief: (Boolean) -> Unit,
    reliefStrength: Float, onReliefStrength: (Float) -> Unit,
    contours: ContourStyle, onContours: (ContourStyle) -> Unit,
    quakes: QuakeStyle, onQuakes: (QuakeStyle) -> Unit,
    /** Advanced zoom limits per layer; null hides them (advanced settings off). */
    zoomCaps: Map<String, Int>?, onZoomCap: (String, Int?) -> Unit,
    onOffline: () -> Unit,
    /** One line on the offline areas, e.g. "120 cells, 600 MB". */
    offlineSummary: String,
    /** Where the shown quakes came from and when, or why they couldn't be updated. */
    quakeStatus: String,
    /** Which page is showing (see [LayerPages]); kept by the caller so the sheet reopens there. */
    page: Int, onPage: (Int) -> Unit,
) {
    val pager = rememberPagerState(initialPage = page) { LayerPages.entries.size }
    LaunchedEffect(pager) { snapshotFlow { pager.currentPage }.collect(onPage) }
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxWidth()) {
        // Pages rather than more buttons over the map: both stay one tap (or a swipe) away while the map stays usable.
        // The tabs are the sheet's title.
        PrimaryTabRow(selectedTabIndex = pager.currentPage, containerColor = Color.Transparent) {
            for (pg in LayerPages.entries) Tab(
                selected = pager.currentPage == pg.ordinal,
                onClick = { scope.launch { pager.animateScrollToPage(pg.ordinal) } },
                text = {
                    // A dot says something on that page is showing on the map.
                    val on = pg == LayerPages.SCIENCE && quakes.on
                    Text(if (on) "${pg.label} •" else pg.label)
                },
            )
        }
        HorizontalPager(pager, verticalAlignment = Alignment.Top) { pg ->
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 24.dp)) {
                when (LayerPages.entries[pg]) {
                    LayerPages.MAP -> MapPage(baseMap, onBaseMap, lineWidth, onLineWidth, relief, onRelief, reliefStrength, onReliefStrength,
                        contours, onContours, zoomCaps, onZoomCap, onOffline, offlineSummary)
                    LayerPages.SCIENCE -> SciencePage(quakes, onQuakes, quakeStatus)
                }
            }
        }
    }
}

/** The layers sheet's pages. */
enum class LayerPages(val label: String) { MAP("Map layers"), SCIENCE("Scientific") }

@Composable
private fun MapPage(
    baseMap: BaseMap, onBaseMap: (BaseMap) -> Unit,
    lineWidth: Float, onLineWidth: (Float) -> Unit,
    relief: Boolean, onRelief: (Boolean) -> Unit,
    reliefStrength: Float, onReliefStrength: (Float) -> Unit,
    contours: ContourStyle, onContours: (ContourStyle) -> Unit,
    zoomCaps: Map<String, Int>?, onZoomCap: (String, Int?) -> Unit,
    onOffline: () -> Unit, offlineSummary: String,
) {
        Text("Base map", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(top = 12.dp))
        for (b in BaseMap.entries) {
            Row(
                Modifier.fillMaxWidth().clickable { onBaseMap(b) }.padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = b == baseMap, onClick = { onBaseMap(b) })
                Column(Modifier.weight(1f)) {
                    Text(b.label, style = MaterialTheme.typography.bodyLarge)
                    Text(b.note, style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                }
                zoomCaps?.let { ZoomCapPicker(it[b.id], ZoomCaps.range(b.id)) { z -> onZoomCap(b.id, z) } }
            }
            if (b == BaseMap.VECTOR && baseMap == BaseMap.VECTOR) Column(Modifier.padding(start = 48.dp, bottom = 8.dp)) {
                Terrain(relief, onRelief, reliefStrength, onReliefStrength, contours, onContours, zoomCaps, onZoomCap)
            }
        }

        Section("Your tracks and routes")
        ValueRow("Line width", "%.1f".format(lineWidth), lineWidth != ValkViewModel.DEFAULT_LINE_WIDTH) {
            onLineWidth(ValkViewModel.DEFAULT_LINE_WIDTH)
        }
        Slider(
            value = lineWidth,
            // 1.0 to 6.0 in steps of 0.5
            onValueChange = { onLineWidth((it * 2).roundToInt() / 2f) },
            valueRange = 1f..6f,
            steps = 9,
        )

        HorizontalDivider(Modifier.padding(top = 16.dp))
        FilledTonalButton(onClick = onOffline, modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            contentPadding = PaddingValues(start = 12.dp, end = 16.dp, top = 8.dp, bottom = 8.dp)) {
            Icon(Icons.Default.DownloadForOffline, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text("Offline maps", style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.weight(1f))
            Text(offlineSummary, style = MaterialTheme.typography.labelMedium)
        }
}

/** Relief and contours, drawn on the phone from elevation data; only OpenStreetMap needs them. */
@Composable
private fun Terrain(
    relief: Boolean, onRelief: (Boolean) -> Unit,
    reliefStrength: Float, onReliefStrength: (Float) -> Unit,
    contours: ContourStyle, onContours: (ContourStyle) -> Unit,
    zoomCaps: Map<String, Int>?, onZoomCap: (String, Int?) -> Unit,
) {
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Shaded relief", style = MaterialTheme.typography.bodyLarge)
                Text(LayerNotes.RELIEF,
                    style = MaterialTheme.typography.bodySmall, color = Color.Gray)
            }
            zoomCaps?.let { ZoomCapPicker(it[ZoomCaps.RELIEF], ZoomCaps.range(ZoomCaps.RELIEF)) { z -> onZoomCap(ZoomCaps.RELIEF, z) } }
            Switch(checked = relief, onCheckedChange = onRelief, modifier = Modifier.padding(start = 8.dp))
        }
        // Advanced; what's set still applies when hidden.
        if (relief && zoomCaps != null) Column(Modifier.padding(top = 4.dp).fillMaxWidth().advanced().padding(horizontal = 10.dp, vertical = 4.dp)) {
            ValueRow("Strength", "%.2f".format(reliefStrength), reliefStrength != ValkViewModel.DEFAULT_RELIEF_STRENGTH) {
                onReliefStrength(ValkViewModel.DEFAULT_RELIEF_STRENGTH)
            }
            Slider(
                value = reliefStrength,
                onValueChange = { onReliefStrength((it * 20).roundToInt() / 20f) },
                valueRange = 0.05f..1f,
            )
        }

        Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Contour lines", style = MaterialTheme.typography.bodyLarge)
                Text(LayerNotes.CONTOURS,
                    style = MaterialTheme.typography.bodySmall, color = Color.Gray)
            }
            zoomCaps?.let { ZoomCapPicker(it[ZoomCaps.CONTOURS], ZoomCaps.range(ZoomCaps.CONTOURS)) { z -> onZoomCap(ZoomCaps.CONTOURS, z) } }
            Switch(checked = contours.on, onCheckedChange = { onContours(contours.copy(on = it)) }, modifier = Modifier.padding(start = 8.dp))
        }
        if (contours.on) {
            Text("Color", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
            Chips(ContourStyle.COLORS.map { it.second }, contours.color, { c -> ContourStyle.COLORS.first { it.second == c }.first }) {
                onContours(contours.copy(color = it))
            }
            // Advanced (shown with the zoom limits); what's set here still applies when they're hidden.
            if (zoomCaps != null) Column(Modifier.padding(top = 8.dp).fillMaxWidth().advanced().padding(horizontal = 10.dp, vertical = 4.dp)) {
                ValueRow("Line width", "%.1f".format(contours.width), contours.width != ContourStyle().width) {
                    onContours(contours.copy(width = ContourStyle().width))
                }
                Slider(
                    value = contours.width,
                    // 0.2 to 1.0 in steps of 0.1
                    onValueChange = { onContours(contours.copy(width = (it * 10).roundToInt() / 10f)) },
                    valueRange = 0.2f..1f,
                    steps = 7,
                )
                ValueRow("Opacity", "%.2f".format(contours.opacity), contours.opacity != ContourStyle().opacity) {
                    onContours(contours.copy(opacity = ContourStyle().opacity))
                }
                Slider(
                    value = contours.opacity,
                    onValueChange = { onContours(contours.copy(opacity = (it * 20).roundToInt() / 20f)) },
                    valueRange = 0.1f..1f,
                )
                Text("Line spacing", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
                Text("Spacing follows the zoom; every ${ContourStyle.INDEX_EVERY}th line is labeled",
                    style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                Chips(ContourStyle.DENSITY.map { it.first }, contours.density, { d -> ContourStyle.DENSITY.first { it.first == d }.second }) {
                    onContours(contours.copy(density = it))
                }
                Text("Smoothing", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
                Chips(ContourStyle.SMOOTHING.map { it.first }, contours.smoothing, { sm -> ContourStyle.SMOOTHING.first { it.first == sm }.second }) {
                    onContours(contours.copy(smoothing = it))
                }
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Elevation labels", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    Switch(checked = contours.labels, onCheckedChange = { onContours(contours.copy(labels = it)) })
                }
            }
        }
}

@Composable
private fun SciencePage(quakes: QuakeStyle, onQuakes: (QuakeStyle) -> Unit, quakeStatus: String) {
        Text("Data drawn over whichever map is showing.",
            style = MaterialTheme.typography.bodySmall, color = Color.Gray, modifier = Modifier.padding(top = 12.dp))
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Earthquakes", style = MaterialTheme.typography.bodyLarge)
                Text(quakeStatus, style = MaterialTheme.typography.bodySmall, color = Color.Gray)
            }
            Switch(checked = quakes.on, onCheckedChange = { onQuakes(quakes.copy(on = it)) })
        }
        if (quakes.on) {
            Text("From", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
            Chips(QuakeStyle.WINDOWS.map { it.first }, quakes.window, { w -> QuakeStyle.WINDOWS.first { it.first == w }.second }) {
                onQuakes(quakes.copy(window = it))
            }
            Text("Magnitude", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
            Chips(QuakeStyle.MAGS.map { it.first }, quakes.minMag, { m -> QuakeStyle.MAGS.first { it.first == m }.second }) {
                onQuakes(quakes.copy(minMag = it))
            }
            Text("Size shows magnitude. Dark red: past hour; red: past day; orange: past week; yellow: older.",
                style = MaterialTheme.typography.bodySmall, color = Color.Gray, modifier = Modifier.padding(top = 6.dp))
        }
}

@Composable
internal fun Section(title: String) {
    HorizontalDivider(Modifier.padding(top = 16.dp, bottom = 8.dp))
    Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun ValueRow(label: String, value: String, canReset: Boolean, onReset: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Text(value, color = Color.Gray)
        if (canReset) TextButton(onClick = onReset) { Text("Reset") }
    }
}

@Composable
private fun <T> Chips(options: List<T>, selected: T, label: (T) -> String, onPick: (T) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (o in options) FilterChip(selected = o == selected, onClick = { onPick(o) }, label = { Text(label(o)) })
    }
}
