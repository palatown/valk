package io.github.palatown.valk.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.palatown.valk.PointInfo
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.PropertyFactory.circleColor
import org.maplibre.android.style.layers.PropertyFactory.circleRadius
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeColor
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeWidth
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Point

/** What's at a tapped spot: coordinates (tap to copy), elevation, the precipitation map's value and the forecast. */
@Composable
/** [precipName]: what the precipitation map is, e.g. "Past 7 days". */
fun PointCard(p: PointInfo, precipName: String?, onCopy: (String) -> Unit, onClose: () -> Unit) {
    val coords = "%.5f, %.5f".format(p.lat, p.lon)
    Surface(
        shape = RoundedCornerShape(16.dp), tonalElevation = 3.dp, shadowElevation = 6.dp,
        modifier = Modifier.fillMaxWidth().padding(12.dp),
    ) {
        Column(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).clickable { onCopy(coords) }.padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(coords, style = MaterialTheme.typography.titleMedium)
                    Icon(Icons.Default.ContentCopy, "Copy", Modifier.padding(start = 8.dp).size(16.dp), tint = Color.Gray)
                }
                IconButton(onClick = onClose) { Icon(Icons.Default.Close, "Close") }
            }
            Row(Modifier.fillMaxWidth().padding(top = 4.dp, end = 12.dp)) {
                Fact("Elevation", when {
                    p.eleM != null -> "%,d ft".format(Math.round(p.eleM * 3.28084))
                    p.eleDone -> "Not available"
                    else -> "…"
                }, Modifier.weight(1f))
                val pr = p.precip
                if (pr != null || !p.precipDone) Fact(
                    precipName ?: "Precipitation",
                    when {
                        !p.precipDone -> "…"
                        p.precipValue != null -> p.precipValue
                        else -> "Needs signal"
                    },
                    Modifier.weight(1f),
                ) else Spacer(Modifier.weight(1f))
            }
            ForecastSection(p)
        }
    }
}

@Composable
private fun Fact(label: String, value: String, modifier: Modifier) {
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = Color.Gray)
        Text(value, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
    }
}

/** A dot where the map was tapped, above everything. */
object PointMarker {
    private const val ID = "valk-point"

    fun show(style: Style, at: LatLng?) {
        val src = style.getSourceAs<GeoJsonSource>(ID) ?: GeoJsonSource(ID).also {
            style.addSource(it)
            style.addLayer(CircleLayer(ID, ID).withProperties(
                circleRadius(6f), circleColor("#1A1A1A"), circleStrokeColor("#FFFFFF"), circleStrokeWidth(2.5f),
            ))
        }
        if (at == null) src.setGeoJson(org.maplibre.geojson.FeatureCollection.fromFeatures(emptyList()))
        else src.setGeoJson(Point.fromLngLat(at.longitude, at.latitude))
    }
}
