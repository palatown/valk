package io.github.palatown.valk.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import io.github.palatown.valk.FolderNode
import io.github.palatown.valk.data.Quake
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.palatown.valk.data.Item
import io.github.palatown.valk.data.extras
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private fun itemColor(item: Item) = Color(0xFF000000.toInt() or (item.color ?: if (item.type == "waypoint") 0xF42410 else ItemsLayer.DEFAULT_LINE_COLOR))

@Composable
private fun Card(content: @Composable () -> Unit) {
    Surface(
        shape = RoundedCornerShape(16.dp), tonalElevation = 3.dp, shadowElevation = 6.dp,
        modifier = Modifier.fillMaxWidth().padding(12.dp),
    ) { content() }
}

/** Details for one track, route or waypoint. Tap the name to rename, the folder to move. */
@Composable
fun DetailsCard(item: Item, onZoom: () -> Unit, onRename: () -> Unit, onMove: () -> Unit, onClose: () -> Unit) {
    Card {
        Column(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).clickable(onClick = onRename).padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(12.dp).background(itemColor(item), CircleShape))
                    Spacer(Modifier.width(8.dp))
                    Text(item.name, style = MaterialTheme.typography.titleMedium, maxLines = 2,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    Icon(Icons.Default.Edit, "Rename", Modifier.padding(start = 6.dp).size(16.dp), tint = Color.Gray)
                }
                IconButton(onClick = onClose) { Icon(Icons.Default.Close, "Close") }
            }
            Text(
                listOfNotNull(item.type.replaceFirstChar { it.uppercase() }, dateOf(item)).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = Color.Gray, modifier = Modifier.padding(end = 12.dp),
            )
            Row(
                Modifier.padding(top = 6.dp, end = 12.dp).clip(RoundedCornerShape(8.dp)).clickable(onClick = onMove)
                    .padding(vertical = 4.dp, horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.Folder, "Folder", Modifier.size(16.dp), tint = FOLDER_TINT)
                Spacer(Modifier.width(6.dp))
                Text(folderLabel(item.folder), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            val stats = buildList {
                if (item.type != "waypoint") add("Distance" to miles(item.distanceM))
                val start = item.startTime; val end = item.endTime
                if (item.type == "track" && start != null && end != null && end > start) {
                    add("Time" to duration((end - start) / 1000))
                    item.movingS?.let { add("Moving" to duration(it)) }
                }
                if (item.type != "waypoint") {
                    item.ascentM?.let { add("Gain" to feet(it)) }
                    item.descentM?.let { add("Loss" to feet(it)) }
                    item.maxEle?.let { add("High" to feet(it)) }
                    item.minEle?.let { add("Low" to feet(it)) }
                } else {
                    item.maxEle?.let { add("Elevation" to feet(it)) }
                    add("Location" to "%.5f, %.5f".format(item.minLat, item.minLon))
                }
            }
            // Two columns of label/value pairs.
            for (row in stats.chunked(2)) {
                Row(Modifier.fillMaxWidth().padding(top = 8.dp, end = 12.dp)) {
                    for ((label, value) in row) {
                        Column(Modifier.weight(1f)) {
                            Text(label, style = MaterialTheme.typography.labelSmall, color = Color.Gray)
                            Text(value, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                        }
                    }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
            item.notes?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 10.dp, end = 12.dp))
            }
            // Extra metadata from the file, as it was written.
            for ((key, value) in item.extras) {
                Row(Modifier.fillMaxWidth().padding(top = 6.dp, end = 12.dp)) {
                    Text(key, style = MaterialTheme.typography.labelSmall, color = Color.Gray, modifier = Modifier.width(96.dp))
                    Text(value, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                }
            }
            TextButton(onClick = onZoom, modifier = Modifier.padding(top = 4.dp)) { Text("Zoom to") }
        }
    }
}

/** Details for one earthquake. */
@Composable
fun QuakeCard(q: Quake, onZoom: () -> Unit, onOpen: () -> Unit, onClose: () -> Unit) {
    Card {
        Column(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    (q.mag?.let { "M%.1f".format(it) } ?: "Earthquake") + (q.place?.let { " · $it" } ?: ""),
                    style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(vertical = 6.dp),
                )
                IconButton(onClick = onClose) { Icon(Icons.Default.Close, "Close") }
            }
            Text(
                "${QUAKE_TIME.format(Instant.ofEpochMilli(q.time).atZone(ZoneId.systemDefault()))} · ${ago(q.time)}",
                style = MaterialTheme.typography.bodySmall, color = Color.Gray, modifier = Modifier.padding(end = 12.dp),
            )
            val stats = buildList {
                q.mag?.let { add("Magnitude" to ("%.2f".format(it) + (q.magType?.let { t -> " $t" } ?: ""))) }
                add("Depth" to "%.1f mi (%.0f km)".format(q.depthKm / 1.609344, q.depthKm))
                add("Felt reports" to (q.felt?.let { "%,d".format(it) } ?: "None"))
                add("Location" to "%.4f, %.4f".format(q.lat, q.lon))
                if (q.tsunami) add("Tsunami" to "Flagged by USGS")
            }
            for (row in stats.chunked(2)) {
                Row(Modifier.fillMaxWidth().padding(top = 8.dp, end = 12.dp)) {
                    for ((label, value) in row) {
                        Column(Modifier.weight(1f)) {
                            Text(label, style = MaterialTheme.typography.labelSmall, color = Color.Gray)
                            Text(value, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                        }
                    }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
            Row(Modifier.padding(top = 4.dp)) {
                TextButton(onClick = onZoom) { Text("Zoom to") }
                if (q.url != null) TextButton(onClick = onOpen) { Text("USGS page") }
            }
        }
    }
}

private val QUAKE_TIME = DateTimeFormatter.ofPattern("EEE MMM d, h:mm a")

private fun ago(ms: Long): String {
    val m = (System.currentTimeMillis() - ms) / 60_000
    return when {
        m < 1 -> "just now"
        m < 60 -> "$m min ago"
        m < 48 * 60 -> "${m / 60} h ago"
        else -> "${m / 1440} days ago"
    }
}

private val FOLDER_TINT = Color(0xFF8A7A4A)

/** "Trips/2026" -> "Trips › 2026"; the top of the library is "valk", as in the folder list. */
private fun folderLabel(folder: String) = folder.ifEmpty { "valk" }.replace("/", " › ")

/** Rename an item. */
@Composable
fun RenameDialog(name: String, onRename: (String) -> Unit, onDismiss: () -> Unit) {
    val start = name.trim()
    var text by remember { mutableStateOf(TextFieldValue(start, TextRange(0, start.length))) }
    val focus = remember { FocusRequester() }
    val ok = text.text.isNotBlank()
    val done = { if (ok) onRename(text.text.trim()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename") },
        text = {
            OutlinedTextField(
                text, { text = it }, singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { done() }),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        },
        confirmButton = { TextButton(onClick = done, enabled = ok) { Text("Rename") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
    LaunchedEffect(Unit) { focus.requestFocus() }
}

/** Pick a folder to move an item into, or make a new one. */
@Composable
fun FolderPickerDialog(folders: List<FolderNode>, current: String, last: String?, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    var newFolder by remember { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Move to folder") },
        text = {
            Column {
                val nf = newFolder
                if (nf == null) {
                    // The last folder used, above the tree: filing a batch usually goes to one place.
                    val recent = last?.takeIf { l -> l != current && folders.any { it.path == l } }
                    if (recent != null) {
                        Text("Last used", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { onPick(recent) }
                                .padding(top = 10.dp, bottom = 10.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Default.Folder, null, Modifier.size(20.dp), tint = FOLDER_TINT)
                            Spacer(Modifier.width(8.dp))
                            // The whole path: out of the tree, the name alone may not say which one.
                            Text(recent, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                        }
                        HorizontalDivider(Modifier.padding(vertical = 6.dp))
                    }
                    LazyColumn(Modifier.heightIn(max = 360.dp)) {
                        items(folders, key = { it.path }) { f ->
                            val here = f.path == current
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                                    .clickable(enabled = !here) { onPick(f.path) }
                                    .padding(start = (16 * f.depth).dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Default.Folder, null, Modifier.size(20.dp), tint = FOLDER_TINT)
                                Spacer(Modifier.width(8.dp))
                                Text(f.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    fontWeight = if (here) FontWeight.Bold else null)
                                if (here) Text("here now", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                            }
                        }
                    }
                    TextButton(onClick = { newFolder = "" }) {
                        Icon(Icons.Default.CreateNewFolder, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("New folder")
                    }
                } else {
                    OutlinedTextField(
                        nf, { newFolder = it }, singleLine = true, label = { Text("New folder") },
                        supportingText = { Text("Use / to put it inside another, like Trips/2026") },
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { if (nf.isNotBlank()) onPick(nf) }),
                        modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    )
                    LaunchedEffect(Unit) { focus.requestFocus() }
                }
            }
        },
        confirmButton = {
            val nf = newFolder
            if (nf != null) TextButton(onClick = { onPick(nf) }, enabled = nf.isNotBlank()) { Text("Move") }
        },
        dismissButton = {
            TextButton(onClick = { if (newFolder != null) newFolder = null else onDismiss() }) {
                Text(if (newFolder != null) "Back" else "Cancel")
            }
        },
    )
}

/** Several things under the finger: pick one. */
@Composable
fun ChooserCard(items: List<Item>, onPick: (Item) -> Unit, onClose: () -> Unit) {
    Card {
        Column(Modifier.padding(vertical = 4.dp)) {
            Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${items.size} here", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                IconButton(onClick = onClose) { Icon(Icons.Default.Close, "Close") }
            }
            LazyColumn(Modifier.heightIn(max = 320.dp)) {
                items(items, key = { it.path }) { item ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onPick(item) }.padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(10.dp).background(itemColor(item), CircleShape))
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                listOfNotNull(dateOf(item), if (item.type != "waypoint") miles(item.distanceM) else null,
                                    item.folder.substringAfterLast('/').ifEmpty { null }).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall, color = Color.Gray,
                            )
                        }
                    }
                }
            }
        }
    }
}

private val DATE = DateTimeFormatter.ofPattern("MMM d, yyyy")

fun dateOf(item: Item): String? {
    val ms = item.startTime ?: item.created?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: return null
    return DATE.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))
}

internal fun miles(m: Double) = (m / 1609.344).let { if (it < 10) "%.2f mi".format(it) else "%.1f mi".format(it) }
internal fun feet(m: Double) = "%,d ft".format(Math.round(m * 3.28084))
internal fun duration(s: Long) = if (s >= 3600) "%d h %02d m".format(s / 3600, s % 3600 / 60) else "%d min".format(s / 60)
