package com.dirkraft.valk.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.dirkraft.valk.ValkViewModel
import kotlin.math.roundToInt

/** User preferences. Changes apply to the map immediately. */
@Composable
fun SettingsSheet(lineWidth: Float, onLineWidth: (Float) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 24.dp)) {
        Text("Settings", style = MaterialTheme.typography.titleMedium)

        Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Line width", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Text("%.1f".format(lineWidth), color = Color.Gray)
            if (lineWidth != ValkViewModel.DEFAULT_LINE_WIDTH) {
                TextButton(onClick = { onLineWidth(ValkViewModel.DEFAULT_LINE_WIDTH) }) { Text("Reset") }
            }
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
