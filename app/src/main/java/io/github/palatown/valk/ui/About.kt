package io.github.palatown.valk.ui

import io.github.palatown.valk.data.PrecipKind
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import io.github.palatown.valk.BuildConfig
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Where some map data comes from. */
class DataSource(val name: String, val what: String, val credit: String, val url: String)

/** What's on the map now, so About can split sources into in use and available. */
data class InUse(val baseMap: BaseMap, val relief: Boolean, val contours: Boolean, val quakes: Boolean, val precip: PrecipKind?)

private val STREETS = DataSource("OpenStreetMap base map", "Roads, trails, places, water. Offline file on the phone; fonts and icons fetched once",
    "© OpenStreetMap contributors, map style and build by Protomaps", "https://protomaps.com")
private val USGS = DataSource("USGS Topo base map", "US topographic map tiles",
    "U.S. Geological Survey, The National Map (public domain)", "https://www.usgs.gov/programs/national-geospatial-program/national-map")
private val OTM = DataSource("OpenTopoMap base map", "Worldwide topographic map tiles",
    "© OpenStreetMap contributors, SRTM; style © OpenTopoMap (CC-BY-SA)", "https://opentopomap.org")
private val ELEVATION = DataSource("Elevation", "Shaded relief, contour lines and tapped-point elevation",
    "AWS Terrain Tiles (Mapzen), from USGS 3DEP, SRTM and others", "https://registry.opendata.aws/terrain-tiles/")
private val QUAKES = DataSource("Earthquakes", "Real-time earthquake feeds",
    "USGS Earthquake Hazards Program (public domain)", "https://earthquake.usgs.gov/earthquakes/feed/")
private val QPF = DataSource("Precipitation forecast", "Forecast amounts by day and running totals, out to 7 days",
    "NOAA Weather Prediction Center (public domain)", "https://www.wpc.ncep.noaa.gov/qpf/qpf2.shtml")
private val QPE = DataSource("Past precipitation", "Daily estimates from radar and rain gauges",
    "NOAA National Weather Service River Forecast Centers (public domain)", "https://water.noaa.gov/")
private val WINTER = DataSource("Winter outlook", "Chances of heavy snow or ice, days 1 to 3",
    "NOAA Weather Prediction Center (public domain)", "https://www.wpc.ncep.noaa.gov/wwd/winter_wx.shtml")
private val SNOW = DataSource("Snow on the ground", "Daily snow depth and water equivalent, 1 km grid",
    "NOAA National Operational Hydrologic Remote Sensing Center, National Snow Analyses (public domain)", "https://www.nohrsc.noaa.gov/nsa/")
private val FORECAST = DataSource("Point forecasts", "The forecast for a tapped spot, US only: 7 days, snow level and snowfall",
    "NOAA National Weather Service, api.weather.gov (public domain)", "https://www.weather.gov/documentation/services-web-api")
private val MAPLIBRE = DataSource("Map engine", "Draws the map", "MapLibre Native (BSD)", "https://maplibre.org")

/** Data sources, in use first, then build details. */
@Composable
fun AboutSheet(inUse: InUse, onOpen: (String) -> Unit) {
    val all = listOf(
        STREETS to (inUse.baseMap == BaseMap.VECTOR),
        USGS to (inUse.baseMap == BaseMap.USGS),
        OTM to (inUse.baseMap == BaseMap.OPENTOPO),
        ELEVATION to (inUse.relief || inUse.contours),
        QUAKES to inUse.quakes,
        QPF to (inUse.precip == PrecipKind.FORECAST),
        QPE to (inUse.precip == PrecipKind.PAST),
        WINTER to (inUse.precip == PrecipKind.WINTER),
        SNOW to (inUse.precip == PrecipKind.SNOW),
        FORECAST to false,
        MAPLIBRE to true,
    )
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 24.dp)) {
        Text("About valk", style = MaterialTheme.typography.titleMedium)

        Header("On the map now")
        for ((s, on) in all) if (on) Source(s, onOpen)
        Header("Also available")
        for ((s, on) in all) if (!on) Source(s, onOpen)
        Text("Your tracks, routes and waypoints are your own GPX files, kept on this phone.",
            style = MaterialTheme.typography.bodySmall, color = Color.Gray, modifier = Modifier.padding(top = 8.dp))

        Header("This build")
        val built = Instant.ofEpochMilli(BuildConfig.BUILD_TIME).atZone(ZoneId.systemDefault())
        Fact("Built", DateTimeFormatter.ofPattern("EEE MMM d, yyyy, h:mm a").format(built) + " · " + ago(BuildConfig.BUILD_TIME))
        Fact("Commit", BuildConfig.GIT_COMMIT + if (BuildConfig.GIT_COMMIT.endsWith("+")) " (plus uncommitted changes)" else "")
        Fact("Version", "${BuildConfig.VERSION_NAME} · ${if (BuildConfig.DEBUG) "debug" else "release"}")
    }
}

@Composable
private fun Header(title: String) {
    HorizontalDivider(Modifier.padding(top = 16.dp, bottom = 8.dp))
    Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun Source(s: DataSource, onOpen: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().clickable { onOpen(s.url) }.padding(vertical = 6.dp)) {
        Text(s.name, style = MaterialTheme.typography.bodyLarge)
        Text(s.what, style = MaterialTheme.typography.bodySmall)
        Text(s.credit, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun Fact(label: String, value: String) {
    Column(Modifier.padding(vertical = 4.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = Color.Gray)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

private fun ago(ms: Long): String {
    val m = (System.currentTimeMillis() - ms) / 60_000
    return when {
        m < 1 -> "just now"
        m < 60 -> "$m min ago"
        m < 48 * 60 -> "${m / 60} h ago"
        else -> "${m / 1440} days ago"
    }
}
