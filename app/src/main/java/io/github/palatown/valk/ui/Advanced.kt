package io.github.palatown.valk.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.FilterChip
import androidx.compose.material3.TextButton
import io.github.palatown.valk.data.MapCache
import io.github.palatown.valk.data.OfflineWorker.Companion.mb
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * Advanced controls (shown only with "Show advanced settings" on) share one look: a blue
 * tint and blue text, so they never pass for everyday settings.
 */
object Advanced {
    @Composable
    fun color(): Color = if (isSystemInDarkTheme()) Color(0xFF8AB4FF) else Color(0xFF1F5FD6)

    @Composable
    fun tint(): Color = color().copy(alpha = 0.13f)
}

@Composable
fun Modifier.advanced(): Modifier = background(Advanced.tint(), RoundedCornerShape(8.dp))

/**
 * Advanced: the highest zoom a layer is drawn from ([cap]; null for all it has). Past it the
 * map enlarges that zoom's tiles, to show what a layer looks like with less detail.
 */
@Composable
fun ZoomCapPicker(cap: Int?, range: IntRange, onCap: (Int?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.advanced().clickable { open = true }.padding(start = 8.dp, end = 2.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(if (cap == null) "Max z: all" else "Max z$cap", style = MaterialTheme.typography.labelMedium, color = Advanced.color())
            Icon(Icons.Default.ArrowDropDown, contentDescription = null, tint = Advanced.color(), modifier = Modifier.size(18.dp))
        }
        DropdownMenu(open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("All (${range.last})") }, onClick = { onCap(null); open = false })
            for (z in range.last - 1 downTo range.first) DropdownMenuItem(
                text = { Text(if (z == cap) "$z ✓" else "$z") }, onClick = { onCap(z); open = false },
            )
        }
    }
}

/** Highest zooms each layer has, for [ZoomCapPicker]; keys as in [io.github.palatown.valk.ValkViewModel.zoomCaps]. */
object ZoomCaps {
    const val RELIEF = "relief"
    const val CONTOURS = "contours"

    fun range(key: String): IntRange = when (key) {
        BaseMap.VECTOR.id -> 7..15
        BaseMap.USGS.id -> 8..16
        BaseMap.OPENTOPO.id -> 8..17
        RELIEF -> 8..15
        else -> 8..14 // contours: traced to 14, enlarged past it
    }
}

/** App settings, opened from the Library sheet. */
@Composable
fun SettingsSheet(
    advanced: Boolean, onAdvanced: (Boolean) -> Unit,
    /** Map cache size limit and what it holds now (null: measuring). */
    cacheLimit: Long, cacheUsed: Long?, onCacheLimit: (Long) -> Unit, onClearCache: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 24.dp)) {
        Text("Settings", style = MaterialTheme.typography.titleMedium)

        Section("Map cache")
        Text("Map tiles kept from browsing, and ones your offline areas no longer need. They make the map quicker " +
            "and often work without signal; the oldest go when it's full. Offline areas don't count toward it.",
            style = MaterialTheme.typography.bodySmall, color = Color.Gray, modifier = Modifier.padding(top = 4.dp))
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (b in MapCache.LIMITS) FilterChip(selected = b == cacheLimit, onClick = { onCacheLimit(b) }, label = { Text(MapCache.label(b)) })
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (cacheUsed == null) "Measuring…" else "Using ${mb(cacheUsed)} of ${MapCache.label(cacheLimit)}",
                style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = onClearCache) { Text("Clear cache") }
        }

        Section("Advanced")
        Row(
            Modifier.fillMaxWidth().clickable { onAdvanced(!advanced) }.padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Show advanced settings", style = MaterialTheme.typography.bodyLarge)
                Text("Extra controls for trying things out, around the app. Turn off for a cleaner experience.", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
            }
            Switch(checked = advanced, onCheckedChange = onAdvanced)
        }
        Text(
            "Advanced controls look like this. Turning this off only hides them: what they're set to stays in effect. " +
                "If the map looks less detailed than it should, turn this on and check the layers for a zoom limit you set.",
            style = MaterialTheme.typography.bodySmall, color = Advanced.color(),
            modifier = Modifier.padding(top = 12.dp).fillMaxWidth().advanced().padding(10.dp),
        )
    }
}
