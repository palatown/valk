package com.dirkraft.valk.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.dirkraft.valk.ValkViewModel
import kotlin.math.roundToInt

/** Base map and overlays, opened from its own map button. Changes apply immediately. */
@Composable
fun LayersSheet(
    baseMap: BaseMap, onBaseMap: (BaseMap) -> Unit,
    relief: Boolean, onRelief: (Boolean) -> Unit,
    reliefStrength: Float, onReliefStrength: (Float) -> Unit,
) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 24.dp)) {
        Text("Map layers", style = MaterialTheme.typography.titleMedium)

        Section("Base map")
        for (b in BaseMap.entries) {
            Row(
                Modifier.fillMaxWidth().clickable { onBaseMap(b) }.padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = b == baseMap, onClick = { onBaseMap(b) })
                Column {
                    Text(b.label, style = MaterialTheme.typography.bodyLarge)
                    Text(b.note, style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                }
            }
        }

        Section("Overlays")
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Shaded relief", style = MaterialTheme.typography.bodyLarge)
                Text("Hillshade from elevation data, over any base map. Needs signal",
                    style = MaterialTheme.typography.bodySmall, color = Color.Gray)
            }
            Switch(checked = relief, onCheckedChange = onRelief)
        }
        if (relief) {
            ValueRow("Strength", "%.2f".format(reliefStrength), reliefStrength != ValkViewModel.DEFAULT_RELIEF_STRENGTH) {
                onReliefStrength(ValkViewModel.DEFAULT_RELIEF_STRENGTH)
            }
            Slider(
                value = reliefStrength,
                onValueChange = { onReliefStrength((it * 20).roundToInt() / 20f) },
                valueRange = 0.05f..1f,
            )
        }
    }
}

/** User preferences. Changes apply to the map immediately. */
@Composable
fun SettingsSheet(lineWidth: Float, onLineWidth: (Float) -> Unit) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 24.dp)) {
        Text("Settings", style = MaterialTheme.typography.titleMedium)

        Section("Tracks")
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
    }
}

@Composable
private fun Section(title: String) {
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
