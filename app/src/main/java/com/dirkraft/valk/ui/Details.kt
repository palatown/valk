package com.dirkraft.valk.ui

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
import com.dirkraft.valk.data.Item
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private fun itemColor(item: Item) = Color(0xFF000000.toInt() or (item.color ?: if (item.type == "waypoint") 0xF42410 else 0x5726C2))

@Composable
private fun Card(content: @Composable () -> Unit) {
    Surface(
        shape = RoundedCornerShape(16.dp), tonalElevation = 3.dp, shadowElevation = 6.dp,
        modifier = Modifier.fillMaxWidth().padding(12.dp),
    ) { content() }
}

/** Details for one track, route or waypoint. */
@Composable
fun DetailsCard(item: Item, onZoom: () -> Unit, onClose: () -> Unit) {
    Card {
        Column(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(12.dp).background(itemColor(item), CircleShape))
                Spacer(Modifier.width(8.dp))
                Text(item.name, style = MaterialTheme.typography.titleMedium, maxLines = 2,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                IconButton(onClick = onClose) { Icon(Icons.Default.Close, "Close") }
            }
            Text(
                listOfNotNull(item.type.replaceFirstChar { it.uppercase() }, item.folder.ifEmpty { null }?.replace("/", " › "), dateOf(item))
                    .joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = Color.Gray, modifier = Modifier.padding(end = 12.dp),
            )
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
            TextButton(onClick = onZoom, modifier = Modifier.padding(top = 4.dp)) { Text("Zoom to") }
        }
    }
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

private fun miles(m: Double) = (m / 1609.344).let { if (it < 10) "%.2f mi".format(it) else "%.1f mi".format(it) }
private fun feet(m: Double) = "%,d ft".format(Math.round(m * 3.28084))
private fun duration(s: Long) = if (s >= 3600) "%d h %02d m".format(s / 3600, s % 3600 / 60) else "%d min".format(s / 60)
