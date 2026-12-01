package io.github.palatown.valk.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.palatown.valk.FolderNode
import io.github.palatown.valk.data.Item

/** Folder browser: show/hide folders, open them, tap an item to fly to it. */
@Composable
fun FolderSheet(
    folders: List<FolderNode>,
    hidden: Set<String>,
    status: String?,
    lastResult: String?,
    syncFolder: String?,
    onImport: () -> Unit,
    onAbout: () -> Unit,
    onSettings: () -> Unit,
    onPickSync: () -> Unit,
    onSyncNow: () -> Unit,
    onStopSync: () -> Unit,
    onToggle: (path: String, visible: Boolean) -> Unit,
    onItem: (Item) -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(setOf("")) }
    val isHidden = { p: String -> hidden.any { it == "" || p == it || p.startsWith("$it/") } }

    Column(Modifier.fillMaxWidth()) {
        val busy = status != null
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Library", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = onImport, enabled = !busy) { Text("Import…") }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (syncFolder == null) "Not syncing" else "Syncing to $syncFolder",
                style = MaterialTheme.typography.bodyMedium, color = Color.Gray, modifier = Modifier.weight(1f),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (syncFolder != null) {
                TextButton(onClick = onSyncNow, enabled = !busy) { Text("Sync now") }
                TextButton(onClick = onStopSync, enabled = !busy) { Text("Stop") }
            }
            TextButton(onClick = onPickSync, enabled = !busy) { Text(if (syncFolder == null) "Set up sync…" else "Change") }
        }
        if (status != null) {
            Text(status, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp))
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(16.dp, 4.dp))
        } else if (lastResult != null) {
            Text(lastResult, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp))
        }
        if (folders.isEmpty() && !busy) {
            Text(
                "Your library is empty. Import a folder of GPX files to get started; valk keeps its own copy.",
                modifier = Modifier.padding(16.dp),
            )
            Footer(onSettings, onAbout)
            return@Column
        }

        // Only show nodes whose ancestors are all expanded.
        val shown = folders.filter { f ->
            var p = f.path
            var ok = true
            while (p.isNotEmpty()) {
                p = p.substringBeforeLast('/', "")
                if (p !in expanded) { ok = false; break }
            }
            ok
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false)) {
            for (f in shown) {
                item(key = "f:" + f.path) {
                    val open = f.path in expanded
                    Row(
                        Modifier.fillMaxWidth()
                            .clickable { expanded = if (open) expanded - f.path else expanded + f.path }
                            .padding(start = (8 + 16 * f.depth).dp, end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(if (open) Icons.Default.ExpandMore else Icons.Default.ChevronRight, null, Modifier.size(20.dp))
                        Icon(Icons.Default.Folder, null, Modifier.padding(horizontal = 6.dp).size(20.dp), tint = Color(0xFF8A7A4A))
                        Text(f.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${f.total}", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                        Checkbox(checked = !isHidden(f.path), onCheckedChange = { onToggle(f.path, it) })
                    }
                }
                if (f.path in expanded) {
                    items(f.direct, key = { "i:" + it.path }) { item ->
                        Row(
                            Modifier.fillMaxWidth().clickable { onItem(item) }
                                .padding(start = (8 + 16 * (f.depth + 1) + 20).dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Start,
                        ) {
                            val tint = Color(0xFF000000.toInt() or (item.color ?: ItemsLayer.DEFAULT_LINE_COLOR))
                            Icon(
                                when (item.type) {
                                    "route" -> Icons.Default.Route
                                    "waypoint" -> Icons.Default.Place
                                    else -> Icons.Default.Timeline
                                },
                                null, Modifier.size(18.dp), tint = tint,
                            )
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                item.created?.take(10)?.let {
                                    Text(it, style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                                }
                            }
                        }
                    }
                }
            }
        }
        Footer(onSettings, onAbout)
    }
}

/** Settings and About, below the library. */
@Composable
private fun Footer(onSettings: () -> Unit, onAbout: () -> Unit) {
    HorizontalDivider(Modifier.padding(top = 4.dp))
    Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 4.dp, bottom = 12.dp)) {
        TextButton(onClick = onSettings) {
            Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Settings")
        }
        TextButton(onClick = onAbout) {
            Icon(Icons.Default.Info, contentDescription = null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("About")
        }
    }
}
