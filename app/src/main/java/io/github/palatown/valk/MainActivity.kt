package io.github.palatown.valk

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.viewModels
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Layers
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.FiberManualRecord
import io.github.palatown.valk.ui.RecordRed
import io.github.palatown.valk.ui.RecordingBar
import io.github.palatown.valk.ui.RecordingLayer
import io.github.palatown.valk.ui.StopRecordingDialog
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.ui.draw.rotate
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.palatown.valk.data.Item
import android.graphics.RectF
import android.view.Gravity
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.foundation.layout.navigationBarsPadding
import io.github.palatown.valk.ui.ChooserCard
import io.github.palatown.valk.ui.DetailsCard
import io.github.palatown.valk.ui.FolderPickerDialog
import io.github.palatown.valk.ui.RenameDialog
import io.github.palatown.valk.ui.FolderSheet
import io.github.palatown.valk.ui.BaseMap
import io.github.palatown.valk.ui.BaseMaps
import io.github.palatown.valk.ui.ItemsLayer
import io.github.palatown.valk.ui.QuakeCard
import io.github.palatown.valk.ui.PointCard
import io.github.palatown.valk.ui.PointMarker
import android.net.Uri
import android.content.Intent
import android.util.Log
import io.github.palatown.valk.ui.QuakeLayer
import io.github.palatown.valk.ui.PrecipLayer
import io.github.palatown.valk.ui.OfflineCellsLayer
import io.github.palatown.valk.ui.OfflineEditor
import io.github.palatown.valk.ui.OfflineProgress
import io.github.palatown.valk.ui.OfflineSheet
import io.github.palatown.valk.ui.PrecipSheet
import io.github.palatown.valk.ui.precipBadge
import androidx.compose.material.icons.filled.WaterDrop
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import io.github.palatown.valk.ui.AboutSheet
import io.github.palatown.valk.ui.SettingsSheet
import io.github.palatown.valk.ui.MapSheet
import io.github.palatown.valk.ui.MapLegend
import io.github.palatown.valk.ui.ZoomCaps
import io.github.palatown.valk.ui.InUse
import io.github.palatown.valk.ui.LayersSheet
import io.github.palatown.valk.ui.ContourLayer
import io.github.palatown.valk.data.Dem
import okhttp3.OkHttpClient
import org.maplibre.android.module.http.HttpRequestUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.location.LocationComponentActivationOptions
import org.maplibre.android.location.modes.CameraMode
import org.maplibre.android.location.modes.RenderMode
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MapLibre.getInstance(this)
        // Offline areas, elevation and USGS tiles are answered from the phone through MapLibre's
        // HTTP client (see the interceptors below). Without a network MapLibre stops asking at
        // all, so keep it asking: requests that really need the internet just fail and retry.
        MapLibre.setConnected(true)
        // MapLibre race: when a style is replaced, the contour source's worker threads may still
        // hand back a tile and hit "invalid native peer". Those threads are being shut down
        // anyway; let that one error end the thread instead of the app.
        val default = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            if (t.name.startsWith("CustomGeom") && e is IllegalStateException && e.message == "invalid native peer") {
                android.util.Log.w("valk", "ignored ${e.message} on ${t.name} (style replaced)")
            } else default?.uncaughtException(t, e)
        }
        // Elevation tiles for the hillshade come from the same store the contours use.
        HttpRequestUtil.setOkHttpClient(OkHttpClient.Builder().addInterceptor(io.github.palatown.valk.data.Http.interceptor)
            .addInterceptor(Dem.get(this).interceptor())
            .addInterceptor(io.github.palatown.valk.data.Precip.interceptor(java.io.File(filesDir, "precip")))
            .addInterceptor(io.github.palatown.valk.data.Bundled.interceptor(this))
            .addInterceptor(io.github.palatown.valk.data.OfflineStore.interceptor(this)).build())
        setContent {
            MaterialTheme { MapScreen() }
        }
        if (savedInstanceState == null) importShared(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        importShared(intent)
        // Debug builds: move a running map too, smoothly (for recording the README demo).
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0)
            parseCamera(intent.getStringExtra("camera"))?.let { vm.debugCamera.value = it }
    }

    private val vm: ValkViewModel by viewModels()

    /** GPX files opened with or shared to valk. */
    private fun importShared(intent: Intent?) {
        val uris = when (intent?.action) {
            Intent.ACTION_VIEW -> listOfNotNull(intent.data)
            Intent.ACTION_SEND -> listOfNotNull(intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> emptyList()
        }
        if (uris.isNotEmpty()) vm.importFiles(uris)
    }
}

/** Where the hand-made Washington map used to live; moved into the offline store once, then deleted. */
fun legacyWashingtonFile(context: Context): File =
    File(context.getExternalFilesDir(null), "maps/washington.pmtiles")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapScreen(vm: ValkViewModel = viewModel()) {
    val context = LocalContext.current
    // The built-in world map is copied out of the app on first launch; the map waits for it.
    var world by remember { mutableStateOf<File?>(null) }
    LaunchedEffect(Unit) { world = withContext(Dispatchers.IO) { io.github.palatown.valk.data.Bundled.world(context) } }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    /** Map rotation in degrees, for valk's own compass button. */
    var bearing by remember { mutableStateOf(0.0) }
    /** Whether the map is already centered on the location dot (then no "go to my location"). */
    var atHere by remember { mutableStateOf(false) }
    fun trackCamera(m: MapLibreMap) {
        bearing = m.cameraPosition.bearing
        val lc = m.locationComponent
        val here = if (lc.isLocationComponentActivated) lc.lastKnownLocation else null
        atHere = here != null && m.cameraPosition.target?.let { t ->
            val a = m.projection.toScreenLocation(t)
            val b = m.projection.toScreenLocation(LatLng(here.latitude, here.longitude))
            kotlin.math.hypot(a.x - b.x, a.y - b.y) < 16 * context.resources.displayMetrics.density
        } == true
    }
    /** What the loaded style was built from; see the style effect. */
    val styleKey = remember { mutableStateOf<List<Any?>>(emptyList()) }
    var style by remember { mutableStateOf<Style?>(null) }
    var showFolders by remember { mutableStateOf(false) }
    var showAbout by remember { mutableStateOf(false) }
    var showLayers by remember { mutableStateOf(false) }
    var layersPage by remember { mutableStateOf(0) }
    var showPrecip by remember { mutableStateOf(false) }
    val precipStyle by vm.precipStyle.collectAsStateWithLifecycle()
    val precipMetas by vm.precipMetas.collectAsStateWithLifecycle()
    val precipLegend by vm.precipLegend.collectAsStateWithLifecycle()
    val precipError by vm.precipError.collectAsStateWithLifecycle()
    var renaming by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf(false) }
    val lineWidth by vm.lineWidth.collectAsStateWithLifecycle()
    val baseMap by vm.baseMap.collectAsStateWithLifecycle()
    val relief by vm.relief.collectAsStateWithLifecycle()
    val reliefStrength by vm.reliefStrength.collectAsStateWithLifecycle()
    val contourStyle by vm.contours.collectAsStateWithLifecycle()
    val contours = remember { ContourLayer(Dem.get(context)) }
    val terrain = baseMap == BaseMap.VECTOR
    val reliefShown = relief && terrain
    val contoursShown = if (terrain) contourStyle else contourStyle.copy(on = false)
    val advanced by vm.advanced.collectAsStateWithLifecycle()
    val savedCaps by vm.zoomCaps.collectAsStateWithLifecycle()
    // Advanced settings keep applying when their controls are hidden.
    val zoomCaps = savedCaps
    var showSettings by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val visible by vm.visible.collectAsStateWithLifecycle()
    val folders by vm.folders.collectAsStateWithLifecycle()
    val lastFolder by vm.lastFolder.collectAsStateWithLifecycle()
    val hidden by vm.hidden.collectAsStateWithLifecycle()
    val status by vm.status.collectAsStateWithLifecycle()
    val lastResult by vm.lastResult.collectAsStateWithLifecycle()
    val syncTree by vm.syncTree.collectAsStateWithLifecycle()
    val selected by vm.selected.collectAsStateWithLifecycle()
    // Something just imported: show it, once both it and the map are ready.
    val flyToPath by vm.flyToPath.collectAsStateWithLifecycle()
    val debugCamera by vm.debugCamera.collectAsStateWithLifecycle()
    LaunchedEffect(debugCamera, map) {
        val c = debugCamera; val m = map
        if (c != null && m != null) { m.animateCamera(CameraUpdateFactory.newCameraPosition(c), 2500); vm.debugCamera.value = null }
    }
    LaunchedEffect(flyToPath, selected, map) {
        val s = selected; val m = map
        if (flyToPath != null && s != null && s.path == flyToPath && m != null) { flyTo(m, s); vm.flyToPath.value = null }
    }
    val selectedPath by vm.selectedPath.collectAsStateWithLifecycle()
    val candidates by vm.candidates.collectAsStateWithLifecycle()
    val quakeStyle by vm.quakeStyle.collectAsStateWithLifecycle()
    val quakeFeed by vm.quakeFeed.collectAsStateWithLifecycle()
    val quakeError by vm.quakeError.collectAsStateWithLifecycle()
    val selectedQuake by vm.selectedQuake.collectAsStateWithLifecycle()
    val selectedQuakeId by vm.selectedQuakeId.collectAsStateWithLifecycle()
    val point by vm.point.collectAsStateWithLifecycle()
    val recording by vm.recording.collectAsStateWithLifecycle()
    var stoppingRecording by remember { mutableStateOf(false) }

    var hasLocation by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val askLocation = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted -> hasLocation = granted.values.any { it } }
    val pickImport = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) vm.import(uri)
    }
    val pickSync = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) vm.setSyncTree(uri)
    }

    LaunchedEffect(Unit) {
        if (!hasLocation) {
            askLocation.launch(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            )
        }
    }

    val mapView = rememberMapViewWithLifecycle()

    // Offline areas: the menu, the highlighter, and background download progress.
    var showOffline by remember { mutableStateOf(false) }
    // One menu at a time: opening one replaces whatever is up.
    fun closeMenus() { showFolders = false; showAbout = false; showLayers = false; showPrecip = false; showSettings = false; showOffline = false }
    var offlineVersion by remember { mutableStateOf(0) }
    val offlineCells by vm.offline.cells.collectAsStateWithLifecycle()
    val worldCover = remember { io.github.palatown.valk.ui.WorldCover() }
    val cellsNow = androidx.compose.runtime.rememberUpdatedState(offlineCells)
    val offlineBytes by vm.offline.bytes.collectAsStateWithLifecycle()
    val offlineBuild by vm.offline.build.collectAsStateWithLifecycle()
    val offlineStatus by vm.offline.status.collectAsStateWithLifecycle()
    val offlineWifi by vm.offline.wifiOnly.collectAsStateWithLifecycle()
    val offlineDraft by vm.offline.draft.collectAsStateWithLifecycle()
    val offlineEstimate by vm.offline.estimate.collectAsStateWithLifecycle()
    val offlineLayers by vm.offline.layers.collectAsStateWithLifecycle()
    val offlinePending by vm.offline.pending.collectAsStateWithLifecycle()
    val offlineDemMax by vm.offline.demMax.collectAsStateWithLifecycle()
    val offlineSaved by vm.offline.savedEstimate.collectAsStateWithLifecycle()
    val work by remember { androidx.work.WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(io.github.palatown.valk.data.OfflineWorker.NAME) }
        .collectAsStateWithLifecycle(emptyList())
    val offlineProgress = work.firstOrNull()?.let { w ->
        val running = w.state == androidx.work.WorkInfo.State.RUNNING
        val waiting = w.state == androidx.work.WorkInfo.State.ENQUEUED
        OfflineProgress(running, waiting, w.progress.getLong(io.github.palatown.valk.data.OfflineWorker.DONE, 0), w.progress.getLong(io.github.palatown.valk.data.OfflineWorker.TOTAL, 0))
    }
    // When a download or the Washington move finishes, re-read the store and have the map ask again.
    val workState = work.firstOrNull()?.state
    var wasBusy by remember { mutableStateOf(false) }
    LaunchedEffect(workState, offlineStatus) {
        val busy = workState != null && !workState.isFinished || offlineStatus != null
        if (wasBusy && !busy) { vm.offline.refresh(); offlineVersion++ }
        wasBusy = busy
    }
    val askNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    Box(Modifier.fillMaxSize()) {
        AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())

        val m = map
        if (offlineDraft != null && m != null) {
            OfflineEditor(
                m, offlineEstimate,
                onPaint = vm.offline::paint,
                onSave = {
                    if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                        askNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
                    vm.offline.save(); closeMenus(); showOffline = true
                },
                onCancel = { vm.offline.cancel(); closeMenus(); showOffline = true },
            )
        } else {

        Column(Modifier.align(Alignment.BottomCenter).navigationBarsPadding()) {
            recording?.let { rec ->
                RecordingBar(rec, onPause = vm::pauseRecording, onResume = vm::resumeRecording, onStop = { stoppingRecording = true })
            }
            val sel = selected
            if (sel != null) {
                DetailsCard(
                    sel, onZoom = { map?.let { flyTo(it, sel) } },
                    onRename = { renaming = true }, onMove = { moving = true },
                    onClose = { vm.select(null) },
                )
            } else if (candidates.isNotEmpty()) {
                ChooserCard(candidates, onPick = { vm.select(it.path) }, onClose = { vm.select(null) })
            } else if (selectedQuake != null) {
                val q = selectedQuake!!
                QuakeCard(
                    q,
                    onZoom = { map?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(q.lat, q.lon), 10.0), 800) },
                    onOpen = { q.url?.let { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(it))) } },
                    onClose = { vm.selectQuake(null) },
                )
            } else point?.let { pt ->
                PointCard(
                    pt, pt.precip?.let { precipBadge(it, precipMetas[it]).substringBefore(" · ") },
                    onCopy = { text ->
                        val cb = context.getSystemService(android.content.ClipboardManager::class.java)
                        cb.setPrimaryClip(android.content.ClipData.newPlainText("Coordinates", text))
                        // Android 13+ shows its own "copied" confirmation.
                    },
                    onClose = vm::closePoint,
                )
            }
        }

        // The menu buttons fold up under a handle, like a drawer, to leave the map clear.
        Column(
            Modifier.align(Alignment.TopEnd).safeDrawingPadding().padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val uiPrefs = remember { context.getSharedPreferences("valk", 0) }
            var folded by remember { mutableStateOf(uiPrefs.getBoolean("menuFolded", false)) }
            fun fold(f: Boolean) { if (f != folded) { folded = f; uiPrefs.edit().putBoolean("menuFolded", f).apply() } }
            Surface(
                onClick = { fold(!folded) },
                shape = RoundedCornerShape(50), tonalElevation = 3.dp, shadowElevation = 4.dp,
                modifier = Modifier
                    .semantics { contentDescription = if (folded) "Show menu buttons" else "Hide menu buttons" }
                    .pointerInput(Unit) {
                        detectVerticalDragGestures { _, dy -> if (dy < -4) fold(true) else if (dy > 4) fold(false) }
                    },
            ) {
                Box(Modifier.size(width = 56.dp, height = 24.dp), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(width = 28.dp, height = 4.dp).background(MaterialTheme.colorScheme.onSurfaceVariant, RoundedCornerShape(50)))
                }
            }
            AnimatedVisibility(visible = !folded, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    FloatingActionButton(onClick = { closeMenus(); showFolders = true }) { Icon(Icons.Default.Folder, contentDescription = "Folders") }
                    FloatingActionButton(onClick = { closeMenus(); showLayers = true }) { Icon(Icons.Default.Layers, contentDescription = "Map layers") }
                    FloatingActionButton(onClick = { closeMenus(); showPrecip = true }) { Icon(Icons.Default.WaterDrop, contentDescription = "Precipitation") }
                    if (recording == null) {
                        FloatingActionButton(onClick = {
                            closeMenus()
                            if (!hasLocation) {
                                askLocation.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                            } else {
                                if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                                    askNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
                                vm.startRecording()
                            }
                        }) { Icon(Icons.Default.FiberManualRecord, contentDescription = "Record a track", tint = RecordRed) }
                    }
                }
            }
            // These stay out when the others fold, and show only when they'd do something.
            val rotated = kotlin.math.abs(((bearing + 180) % 360 + 360) % 360 - 180) > 0.5
            if (rotated) {
                SmallFloatingActionButton(
                    onClick = {
                        map?.let { m ->
                            m.animateCamera(CameraUpdateFactory.newCameraPosition(CameraPosition.Builder(m.cameraPosition).bearing(0.0).tilt(0.0).build()), 400)
                        }
                    },
                    modifier = Modifier.padding(top = 12.dp),
                ) { Icon(Icons.Default.Navigation, contentDescription = "Point the map north", modifier = Modifier.rotate(-bearing.toFloat())) }
            }
            if (hasLocation && !atHere) {
                SmallFloatingActionButton(
                    onClick = {
                        val m = map ?: return@SmallFloatingActionButton
                        val here = if (m.locationComponent.isLocationComponentActivated) m.locationComponent.lastKnownLocation else null
                        if (here == null) {
                            android.widget.Toast.makeText(context, "No location fix yet", android.widget.Toast.LENGTH_SHORT).show()
                        } else {
                            m.animateCamera(CameraUpdateFactory.newLatLng(LatLng(here.latitude, here.longitude)), 600)
                        }
                    },
                    modifier = Modifier.padding(top = 12.dp),
                ) { Icon(Icons.Default.MyLocation, contentDescription = "Go to my location") }
            }
        }
        // What precipitation map is showing, so its colors aren't a mystery; tap for the menu.
        precipStyle.product?.let { p ->
            Column(Modifier.align(Alignment.TopStart).safeDrawingPadding().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(
                    onClick = { closeMenus(); showPrecip = true }, shape = RoundedCornerShape(50), tonalElevation = 3.dp, shadowElevation = 4.dp,
                ) {
                    Text(
                        precipBadge(p, precipMetas[p]),
                        style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
                // The colors' meaning, right where they are.
                MapLegend(precipLegend)
            }
        }
        } // not editing offline areas

        if (stoppingRecording) {
            val rec = recording
            if (rec == null) stoppingRecording = false
            else StopRecordingDialog(
                vm.trackName(rec.started),
                onSave = { stoppingRecording = false; vm.stopRecording(save = true, name = it) },
                onDiscard = { stoppingRecording = false; vm.stopRecording(save = false, name = "") },
                onDismiss = { stoppingRecording = false },
            )
        }

        // Menus sit over the map without covering or blocking the rest of it.
        if (showAbout) {
            MapSheet(onDismiss = { showAbout = false }) {
                AboutSheet(
                    InUse(baseMap, reliefShown, contoursShown.on, quakeStyle.on, precipStyle.product != null, precipStyle.product?.past == true),
                    onOpen = { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(it))) },
                )
            }
        }

        if (showSettings) {
            MapSheet(onDismiss = { showSettings = false }) {
                val cacheLimit by vm.offline.cacheLimit.collectAsStateWithLifecycle()
                val cacheUsed by vm.offline.cacheUsed.collectAsStateWithLifecycle()
                LaunchedEffect(Unit) { vm.offline.measureCache() }
                SettingsSheet(advanced, vm::setAdvanced, cacheLimit, cacheUsed, vm.offline::setCacheLimit, vm.offline::clearCache)
            }
        }

        if (showOffline) {
            MapSheet(onDismiss = { showOffline = false }) {
                OfflineSheet(
                    offlineCells, offlineBytes, offlineBuild, offlineStatus, offlineProgress, offlineWifi,
                    onWifiOnly = vm.offline::setWifiOnly,
                    onEdit = { showOffline = false; vm.select(null); vm.closePoint(); vm.offline.edit() },
                    onDownload = vm.offline::download,
                    onPause = vm.offline::pause,
                    kept = offlineLayers, onKeep = vm.offline::setLayer, pending = offlinePending,
                    estimate = offlineSaved, demMax = offlineDemMax, onDemMax = vm.offline::setDemMax,
                )
                LaunchedEffect(offlineLayers, offlineDemMax, offlineCells) { vm.offline.estimateSaved() }
            }
        }

        if (showPrecip) {
            LaunchedEffect(Unit) { vm.refreshPrecip(days = true) }
            MapSheet(onDismiss = { showPrecip = false }) {
                PrecipSheet(precipStyle, vm::setPrecipStyle, precipMetas, precipLegend, precipError)
            }
        }

        if (showLayers) {
            MapSheet(onDismiss = { showLayers = false }) {
                LayersSheet(
                    baseMap = baseMap, onBaseMap = vm::setBaseMap,
                    lineWidth = lineWidth, onLineWidth = vm::setLineWidth,
                    relief = relief, onRelief = vm::setRelief,
                    reliefStrength = reliefStrength, onReliefStrength = vm::setReliefStrength,
                    contours = contourStyle, onContours = vm::setContours,
                    quakes = quakeStyle, onQuakes = vm::setQuakeStyle,
                    zoomCaps = if (advanced) savedCaps else null, onZoomCap = vm::setZoomCap,
                    onOffline = { showLayers = false; showOffline = true },
                    offlineSummary = offlineCells.count { it.value.first > 0 }.let { n ->
                        if (n == 0) "None yet" else "$n cells · ${io.github.palatown.valk.data.OfflineWorker.mb(offlineBytes)}" +
                            if (offlineProgress?.running == true) " · downloading" else ""
                    },
                    quakeStatus = listOfNotNull(
                        quakeFeed?.let { "USGS: ${it.quakes.size} quakes, updated ${agoShort(it.fetched)}" } ?: "USGS real-time feed. Needs signal",
                        quakeError,
                    ).joinToString(". "),
                    page = layersPage, onPage = { layersPage = it },
                )
            }
        }

        if (showFolders) {
            MapSheet(onDismiss = { showFolders = false }) {
                FolderSheet(
                    folders = folders,
                    hidden = hidden,
                    status = status,
                    lastResult = lastResult,
                    syncFolder = syncTree?.let { vm.syncTreeName() },
                    onImport = { pickImport.launch(null) },
                    onAbout = { showFolders = false; showAbout = true },
                    onSettings = { showFolders = false; showSettings = true },
                    onPickSync = { pickSync.launch(null) },
                    onSyncNow = vm::syncNow,
                    onStopSync = vm::stopSync,
                    onToggle = vm::setFolderVisible,
                    onItem = { item ->
                        if (!vm.isFolderVisible(item.folder)) vm.setFolderVisible(item.folder, true)
                        vm.select(item.path)
                        map?.let { flyTo(it, item) }
                        showFolders = false
                    },
                )
            }
        }
    }

    selected?.let { sel ->
        if (renaming) RenameDialog(sel.name, onRename = { vm.rename(sel, it); renaming = false }, onDismiss = { renaming = false })
        if (moving) FolderPickerDialog(folders, sel.folder, lastFolder, onPick = { vm.move(sel, it); moving = false }, onDismiss = { moving = false })
    }


    LaunchedEffect(mapView) {
        mapView.getMapAsync { m ->
            map = m
            m.cameraPosition = startCamera(context)
            m.addOnCameraIdleListener { saveCamera(context, m.cameraPosition) }
            m.addOnCameraMoveListener { worldCover.update(m, cellsNow.value); trackCamera(m) }
            val tapRadius = 16 * context.resources.displayMetrics.density
            m.addOnMapClickListener { ll ->
                val pt = m.projection.toScreenLocation(ll)
                val hits = m.queryRenderedFeatures(
                    RectF(pt.x - tapRadius, pt.y - tapRadius, pt.x + tapRadius, pt.y + tapRadius), *ItemsLayer.TAPPABLE,
                )
                val paths = hits.mapNotNull { it.getStringProperty("id") }.distinct()
                // Your own things first; otherwise the biggest earthquake under the finger.
                val quake = if (paths.isNotEmpty()) null else m.queryRenderedFeatures(
                    RectF(pt.x - tapRadius, pt.y - tapRadius, pt.x + tapRadius, pt.y + tapRadius), *QuakeLayer.TAPPABLE,
                ).maxByOrNull { if (it.hasProperty("mag") && !it.getProperty("mag").isJsonNull) it.getNumberProperty("mag").toDouble() else -9.0 }
                when {
                    quake?.id() != null -> vm.selectQuake(quake.id())
                    paths.isNotEmpty() -> vm.tapped(paths)
                    else -> vm.selectPoint(ll.latitude, ll.longitude) // open ground: what's here
                }
                true
            }
        }
    }

    // A new style for each base map; the effects keyed on style re-add tracks, relief, location.
    LaunchedEffect(style, recording) {
        style?.let { RecordingLayer.show(it, recording) }
    }

    LaunchedEffect(style, offlineDraft) {
        style?.let { OfflineCellsLayer.show(it, offlineDraft) }
    }

    LaunchedEffect(map, baseMap, world, offlineVersion, zoomCaps) {
        val m = map ?: return@LaunchedEffect
        val w = world ?: return@LaunchedEffect
        // Only when something that shapes the style changed: replacing it drops every source.
        val caps = zoomCaps - ZoomCaps.CONTOURS
        val key = listOf(m, baseMap, w, offlineVersion, caps)
        if (styleKey.value == key) return@LaunchedEffect
        styleKey.value = key
        style = null
        m.setStyle(Style.Builder().fromJson(BaseMaps.styleJson(context, baseMap, w, offlineVersion, caps))) { s ->
            ItemsLayer.install(s)
            contours.install(s, below = BaseMaps.firstLabel(s) ?: "valk-sel-casing")
            QuakeLayer.install(s, below = "valk-sel-casing")
            RecordingLayer.install(s)
            worldCover.attach(s)
            style = s
        }
    }

    LaunchedEffect(style, offlineCells) {
        val m = map
        if (style != null && m != null) worldCover.update(m, offlineCells, force = true)
    }

    LaunchedEffect(style, contoursShown) {
        style?.let { contours.apply(it, contoursShown) }
    }

    LaunchedEffect(zoomCaps) { contours.setCap(zoomCaps[ZoomCaps.CONTOURS]) }

    LaunchedEffect(style, reliefShown, reliefStrength) {
        style?.let { BaseMaps.setRelief(it, reliefShown, reliefStrength) }
    }

    LaunchedEffect(style, visible) {
        val s = style ?: return@LaunchedEffect
        val features = withContext(Dispatchers.Default) { ItemsLayer.features(visible) }
        ItemsLayer.show(s, features)
    }

    // valk draws its own compass, next to "go to my location", so the two stay together.
    LaunchedEffect(map) { map?.uiSettings?.isCompassEnabled = false }

    LaunchedEffect(style, lineWidth) {
        style?.let { ItemsLayer.setLineWidth(it, lineWidth) }
    }

    LaunchedEffect(style, quakeStyle, quakeFeed) {
        style?.let { QuakeLayer.show(it, quakeStyle, quakeFeed) }
    }

    LaunchedEffect(style, point?.lat, point?.lon) {
        style?.let { PointMarker.show(it, point?.let { p -> LatLng(p.lat, p.lon) }) }
    }

    LaunchedEffect(style, selectedQuakeId) {
        style?.let { QuakeLayer.select(it, selectedQuakeId) }
    }

    // While the app is on screen and the layer is on: keep the feed fresh (it checks its own age).
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(style, precipStyle, precipMetas) {
        style?.let { PrecipLayer.show(it, precipStyle, precipStyle.product?.let { p -> precipMetas[p] }) }
    }

    LaunchedEffect(precipStyle.product) {
        if (precipStyle.product == null) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) { vm.refreshPrecip(); delay(5 * 60_000) }
        }
    }

    LaunchedEffect(quakeStyle.on) {
        if (!quakeStyle.on) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) { vm.refreshQuakes(); delay(60_000) }
        }
    }

    LaunchedEffect(style, selectedPath) {
        style?.let { ItemsLayer.select(it, selectedPath) }
    }

    LaunchedEffect(style, hasLocation) {
        val m = map ?: return@LaunchedEffect
        val s = style ?: return@LaunchedEffect
        if (hasLocation) {
            enableLocation(context, m, s)
            // The dot moves without the camera moving; check now and then whether it walked off center.
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) { trackCamera(m); delay(1000) }
            }
        }
    }
}

private fun flyTo(map: MapLibreMap, item: Item) {
    val update = if (item.maxLat - item.minLat < 1e-4 && item.maxLon - item.minLon < 1e-4) {
        CameraUpdateFactory.newLatLngZoom(LatLng((item.minLat + item.maxLat) / 2, (item.minLon + item.maxLon) / 2), 15.0)
    } else {
        // Fit it above the details card, which covers about the bottom half of the screen.
        val below = (android.content.res.Resources.getSystem().displayMetrics.heightPixels * 0.55).toInt()
        CameraUpdateFactory.newLatLngBounds(LatLngBounds.from(item.maxLat, item.maxLon, item.minLat, item.minLon), 120, 240, 120, below)
    }
    map.easeCamera(update, 800)
}

@SuppressLint("MissingPermission")
private fun enableLocation(context: Context, map: MapLibreMap, style: Style) {
    map.locationComponent.apply {
        // Compass mode redraws the whole map on every heading change; animated, that was a full CPU
        // core while idle. Unanimated and capped, the heading cone still keeps up with a hand.
        val options = org.maplibre.android.location.LocationComponentOptions.builder(context)
            .compassAnimationEnabled(false).accuracyAnimationEnabled(false).build()
        activateLocationComponent(LocationComponentActivationOptions.builder(context, style).locationComponentOptions(options).build())
        setMaxAnimationFps(10)
        isLocationComponentEnabled = true
        cameraMode = CameraMode.NONE
        renderMode = RenderMode.NORMAL
    }
}

@Composable
private fun rememberMapViewWithLifecycle(): MapView {
    val context = LocalContext.current
    val mapView = remember { MapView(context).apply { onCreate(null); if (BuildConfig.DEBUG) logFrames(this) } }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                Lifecycle.Event.ON_DESTROY -> mapView.onDestroy()
                else -> {}
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    return mapView
}

/**
 * Where the map was last left (saved whenever it stops moving), else north Seattle.
 * Debug builds also take a spot at launch, for screenshots:
 * adb shell am start -n io.github.palatown.valk/.MainActivity --es camera "lat,lon,zoom"
 * (sent again while it's running, the map flies there).
 */
private fun startCamera(context: Context): CameraPosition {
    val debuggable = context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0
    val arg = (context as? android.app.Activity)?.intent?.getStringExtra("camera")?.takeIf { debuggable }
    parseCamera(arg)?.let { return it }
    val prefs = context.getSharedPreferences(CAMERA_PREFS, 0)
    return CameraPosition.Builder()
        .target(LatLng(prefs.getFloat("lat", 47.72f).toDouble(), prefs.getFloat("lon", -122.34f).toDouble()))
        .zoom(prefs.getFloat("zoom", 10f).toDouble())
        .bearing(prefs.getFloat("bearing", 0f).toDouble())
        .tilt(prefs.getFloat("tilt", 0f).toDouble())
        .build()
}

/** "lat,lon,zoom", as the debug camera extra gives it. */
private fun parseCamera(arg: String?): CameraPosition? {
    val p = arg?.split(',')?.mapNotNull { it.trim().toDoubleOrNull() }?.takeIf { it.size == 3 } ?: return null
    return CameraPosition.Builder().target(LatLng(p[0], p[1])).zoom(p[2]).build()
}

private fun saveCamera(context: Context, c: CameraPosition) {
    val t = c.target ?: return
    context.getSharedPreferences(CAMERA_PREFS, 0).edit()
        .putFloat("lat", t.latitude.toFloat()).putFloat("lon", t.longitude.toFloat())
        .putFloat("zoom", c.zoom.toFloat()).putFloat("bearing", c.bearing.toFloat()).putFloat("tilt", c.tilt.toFloat())
        .apply()
}

private const val CAMERA_PREFS = "camera"

/** "3 min ago" and the like, for status lines. */
private fun agoShort(ms: Long): String {
    val m = (System.currentTimeMillis() - ms) / 60_000
    return when {
        m < 1 -> "just now"
        m < 60 -> "$m min ago"
        m < 48 * 60 -> "${m / 60} h ago"
        else -> "${m / 1440} days ago"
    }
}

/** Debug builds: every 2 s of rendering, logs frame rate, frame gaps and render cost ("adb logcat -s ValkFrames"). */
private fun logFrames(view: MapView) {
    val gaps = ArrayList<Double>(); val enc = ArrayList<Double>(); val ren = ArrayList<Double>()
    var draws = 0; var last = 0L; var start = 0L
    view.addOnDidFinishRenderingFrameListener(MapView.OnDidFinishRenderingFrameWithStatsListener { _, s ->
        val now = System.nanoTime()
        if (last != 0L && now - last < 500_000_000) gaps.add((now - last) / 1e6) else start = now
        last = now
        enc.add(s.encodingTime * 1000); ren.add(s.renderingTime * 1000); draws = s.numDrawCalls
        if (now - start > 2_000_000_000 && gaps.size > 10) {
            gaps.sort(); enc.sort()
            fun p(a: List<Double>, q: Double) = a[((a.size - 1) * q).toInt()]
            Log.i("ValkFrames", "fps %.0f  gap p50 %.1f p95 %.1f max %.1f ms  >20ms %d  encode p50 %.1f p95 %.1f max %.1f  render avg %.1f  draws %d".format(
                gaps.size * 1000 / gaps.sum(), p(gaps, .5), p(gaps, .95), gaps.last(), gaps.count { it > 20 },
                p(enc, .5), p(enc, .95), enc.last(), ren.average(), draws))
            gaps.clear(); enc.clear(); ren.clear(); start = now
        }
    })
}
