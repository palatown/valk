package io.github.palatown.valk.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import io.github.palatown.valk.data.Recorded
import kotlinx.coroutines.delay
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.lineCap
import org.maplibre.android.style.layers.PropertyFactory.lineColor
import org.maplibre.android.style.layers.PropertyFactory.lineJoin
import org.maplibre.android.style.layers.PropertyFactory.lineWidth
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.MultiLineString
import org.maplibre.geojson.Point

/** Red, like a recording light, so it can't be mistaken for a saved track. */
private const val RECORD_COLOR = "#D32F2F"
val RecordRed = Color(0xFFD32F2F)

/** The track being recorded, drawn as it grows. */
object RecordingLayer {
    private const val SOURCE = "valk-recording"

    fun install(style: Style) {
        style.addSource(GeoJsonSource(SOURCE))
        style.addLayer(LineLayer("valk-recording-casing", SOURCE).withProperties(
            lineColor("#FFFFFF"), lineWidth(6f), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND)))
        style.addLayer(LineLayer("valk-recording", SOURCE).withProperties(
            lineColor(RECORD_COLOR), lineWidth(3.5f), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND)))
    }

    fun show(style: Style, rec: Recorded?) {
        val src = style.getSourceAs<GeoJsonSource>(SOURCE) ?: return
        val lines = rec?.segments.orEmpty().filter { it.size >= 2 }
            .map { seg -> seg.map { Point.fromLngLat(it.lon, it.lat) } }
        src.setGeoJson(Feature.fromGeometry(MultiLineString.fromLngLats(lines)))
    }
}

/** Shows while recording: time, distance and climb so far, with pause and stop. */
@Composable
fun RecordingBar(rec: Recorded, onPause: () -> Unit, onResume: () -> Unit, onStop: () -> Unit) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(1000) } }
    val stats = remember(rec) { rec.stats() }
    Surface(
        shape = RoundedCornerShape(16.dp), tonalElevation = 3.dp, shadowElevation = 6.dp,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).background(if (rec.paused) Color.Gray else RecordRed, CircleShape))
            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                Text(
                    if (rec.paused) "Paused" else clock((now - rec.started).coerceAtLeast(0) / 1000),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    buildString {
                        append(miles(stats.distanceM))
                        if (stats.hasEle) append(" · ↑ ").append(feet(stats.ascentM))
                        if (rec.points == 0) append(" · waiting for GPS")
                    },
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (rec.paused) {
                    FilledTonalIconButton(onClick = onResume) { Icon(Icons.Default.PlayArrow, contentDescription = "Resume recording") }
                } else {
                    FilledTonalIconButton(onClick = onPause) { Icon(Icons.Default.Pause, contentDescription = "Pause recording") }
                }
                FilledTonalIconButton(onClick = onStop) { Icon(Icons.Default.Stop, contentDescription = "Stop recording") }
            }
        }
    }
}

/** Stopping: save under a name (the date and time to start with), or throw it away. */
@Composable
fun StopRecordingDialog(defaultName: String, onSave: (String) -> Unit, onDiscard: () -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(defaultName) }
    var confirmDiscard by remember { mutableStateOf(false) }
    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("Discard this track?") },
            text = { Text("The recording will be deleted.") },
            confirmButton = { TextButton(onClick = onDiscard) { Text("Discard", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("Cancel") } },
        )
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Stop recording") },
        text = {
            Column {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true)
                Text("Saved to Unfiled.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
            }
        },
        confirmButton = { TextButton(onClick = { onSave(name) }) { Text("Save") } },
        dismissButton = {
            Row {
                TextButton(onClick = { confirmDiscard = true }) { Text("Discard") }
                TextButton(onClick = onDismiss) { Text("Keep recording") }
            }
        },
    )
}

private fun clock(s: Long) = if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
