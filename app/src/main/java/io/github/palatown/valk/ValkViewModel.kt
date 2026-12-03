package io.github.palatown.valk

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.palatown.valk.data.Importer
import io.github.palatown.valk.data.Indexer
import io.github.palatown.valk.data.Item
import io.github.palatown.valk.data.Library
import io.github.palatown.valk.data.LibraryEdits
import io.github.palatown.valk.data.OutboundSync
import io.github.palatown.valk.data.ValkDb
import io.github.palatown.valk.ui.BaseMap
import io.github.palatown.valk.ui.ContourStyle
import io.github.palatown.valk.ui.QuakeStyle
import io.github.palatown.valk.ui.PrecipStyle
import io.github.palatown.valk.data.LegendEntry
import io.github.palatown.valk.data.Precip
import io.github.palatown.valk.data.PrecipProduct
import io.github.palatown.valk.data.Quake
import io.github.palatown.valk.data.QuakeFeed
import io.github.palatown.valk.data.Quakes
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** A tapped point: elevation, the showing precipitation map's value and the forecast there, as they come in. */
data class PointInfo(
    val lat: Double, val lon: Double,
    val eleM: Double? = null, val eleDone: Boolean = false,
    val precip: PrecipProduct? = null, val precipValue: String? = null, val precipDone: Boolean = false,
    /** The NWS forecast: a kept one shows at once and is replaced when a newer one comes. */
    val forecast: io.github.palatown.valk.data.PointForecast? = null, val forecastDone: Boolean = false,
    /** Why there's no new forecast ("Needs signal", "No NWS forecast here"); null if there is one. */
    val forecastNote: String? = null,
)

/** One folder in the tree, with how many items sit anywhere beneath it. */
data class FolderNode(val path: String, val name: String, val depth: Int, val total: Int, val direct: List<Item>)

@OptIn(kotlinx.coroutines.FlowPreview::class)
class ValkViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("valk", 0)
    private val db = ValkDb.get(app)
    private val library = Library(app)
    private val indexer = Indexer(library, db)
    private val edits = LibraryEdits(library)
    /** Import, indexing and sync all touch the library; run one at a time. */
    private val work = Mutex()

    /** Preference: track line width, dp. */
    val lineWidth = MutableStateFlow(prefs.getFloat(KEY_LINE_WIDTH, DEFAULT_LINE_WIDTH))

    fun setLineWidth(w: Float) {
        lineWidth.value = w
        prefs.edit().putFloat(KEY_LINE_WIDTH, w).apply()
    }

    /** Preference: base map and shaded relief. */
    val baseMap = MutableStateFlow(BaseMap.of(prefs.getString(KEY_BASE_MAP, null)))
    val relief = MutableStateFlow(prefs.getBoolean(KEY_RELIEF, true))
    val reliefStrength = MutableStateFlow(prefs.getFloat(KEY_RELIEF_STRENGTH, DEFAULT_RELIEF_STRENGTH))

    fun setBaseMap(b: BaseMap) { baseMap.value = b; prefs.edit().putString(KEY_BASE_MAP, b.id).apply() }
    fun setRelief(on: Boolean) { relief.value = on; prefs.edit().putBoolean(KEY_RELIEF, on).apply() }
    fun setReliefStrength(s: Float) { reliefStrength.value = s; prefs.edit().putFloat(KEY_RELIEF_STRENGTH, s).apply() }

    /** Preference: show the advanced controls (see [io.github.palatown.valk.ui.Advanced]). */
    val advanced = MutableStateFlow(prefs.getBoolean(KEY_ADVANCED, false))
    fun setAdvanced(on: Boolean) { advanced.value = on; prefs.edit().putBoolean(KEY_ADVANCED, on).apply() }

    /**
     * Advanced: the highest zoom each layer is drawn from (base map ids, "relief", "contours");
     * missing means all of it. Only in effect while [advanced] is on.
     */
    val zoomCaps = MutableStateFlow(prefs.all.mapNotNull { (k, v) ->
        if (k.startsWith(KEY_CAP) && v is Int) k.removePrefix(KEY_CAP) to v else null
    }.toMap())
    fun setZoomCap(layer: String, z: Int?) {
        zoomCaps.value = if (z == null) zoomCaps.value - layer else zoomCaps.value + (layer to z)
        prefs.edit().apply { if (z == null) remove(KEY_CAP + layer) else putInt(KEY_CAP + layer, z) }.apply()
    }

    /** Preference: contour lines. */
    val contours = MutableStateFlow(prefs.run {
        val d = ContourStyle()
        ContourStyle(
            on = getBoolean("contours", d.on),
            density = getInt("contourDensity", d.density),
            labels = getBoolean("contourLabels", d.labels),
            color = getString("contourColor", d.color)!!,
            opacity = getFloat("contourOpacity", d.opacity),
            // Widths up to 2 used to be offered; the slider now stops at 1.
            width = getFloat("contourWidth", d.width).coerceIn(0.2f, 1f),
            smoothing = getInt("contourSmoothing", d.smoothing),
        )
    })

    fun setContours(s: ContourStyle) {
        contours.value = s
        prefs.edit().putBoolean("contours", s.on).putInt("contourDensity", s.density)
            .putBoolean("contourLabels", s.labels)
            .putString("contourColor", s.color).putFloat("contourOpacity", s.opacity).putFloat("contourWidth", s.width).putInt("contourSmoothing", s.smoothing).apply()
    }

    val hidden = MutableStateFlow(prefs.getStringSet(KEY_HIDDEN, emptySet())!!.toSet())
    /** Outbound sync folder, if one is set. */
    val syncTree = MutableStateFlow(prefs.getString(KEY_SYNC, null)?.let(Uri::parse))
    /** What's running now (import, indexing, sync), for the UI; null when idle. */
    val status = MutableStateFlow<String?>(null)
    /** Outcome of the last import or sync, for the UI. */
    val lastResult = MutableStateFlow<String?>(null)

    // Debounced: while indexing, the table changes every batch.
    val items: StateFlow<List<Item>> = db.items().all().debounce(500)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Items not inside a hidden folder. */
    val visible: StateFlow<List<Item>> = combine(items, hidden) { all, h ->
        if (h.isEmpty()) all else all.filter { !isHidden(it.folder, h) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** The item whose details are showing, by path. */
    val selectedPath = MutableStateFlow<String?>(null)
    /** Several items under a tap, waiting for the user to pick one. */
    private val candidatePaths = MutableStateFlow<List<String>>(emptyList())

    /** Where the item being renamed or moved will be once the index catches up. */
    @Volatile private var editedTo: String? = null

    // While a renamed or moved item is being re-read, keep showing it rather than blinking out.
    val selected: StateFlow<Item?> = combine(items, selectedPath, ::Pair)
        .scan(null as Item?) { prev, (all, p) ->
            if (p == null) null else all.find { it.path == p } ?: prev?.takeIf { p == editedTo }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val candidates: StateFlow<List<Item>> = combine(items, candidatePaths) { all, ps ->
        val byPath = all.associateBy { it.path }
        ps.mapNotNull(byPath::get).sortedByDescending { it.startTime ?: 0 }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun select(path: String?) { selectedPath.value = path; candidatePaths.value = emptyList(); selectedQuakeId.value = null; closePoint() }

    /** A map tap hit these items (may be empty). */
    fun tapped(paths: List<String>) {
        when (paths.size) {
            0 -> select(null)
            1 -> select(paths[0])
            else -> { selectedPath.value = null; candidatePaths.value = paths; selectedQuakeId.value = null; closePoint() }
        }
    }

    /** Preference: the earthquake layer. */
    val quakeStyle = MutableStateFlow(QuakeStyle(
        on = prefs.getBoolean("quakes", QuakeStyle().on),
        minMag = prefs.getString("quakeMinMag", QuakeStyle().minMag)!!,
        window = prefs.getString("quakeWindow", QuakeStyle().window)!!,
    ))
    /** The feed on the map: from disk at first, then as downloaded. */
    val quakeFeed = MutableStateFlow<QuakeFeed?>(null)
    /** Why the last download failed, if it did. */
    val quakeError = MutableStateFlow<String?>(null)
    private val quakes = Quakes(java.io.File(app.filesDir, "quakes"))
    private val quakeLock = Mutex()

    fun setQuakeStyle(s: QuakeStyle) {
        quakeStyle.value = s
        prefs.edit().putBoolean("quakes", s.on).putString("quakeMinMag", s.minMag).putString("quakeWindow", s.window).apply()
        if (!s.on) selectedQuakeId.value = null
        viewModelScope.launch { refreshQuakes() }
    }

    /** Shows the kept copy of the chosen feed, then downloads it if that's over [QUAKE_STALE_MS] old. */
    suspend fun refreshQuakes() = withContext(Dispatchers.IO) {
        quakeLock.withLock {
            val s = quakeStyle.value
            if (!s.on) return@withLock
            if (quakeFeed.value?.feed != s.feed) { quakeFeed.value = quakes.cached(s.feed); quakeError.value = null }
            val have = quakeFeed.value
            if (have != null && System.currentTimeMillis() - have.fetched < QUAKE_STALE_MS) return@withLock
            try {
                val got = quakes.fetch(s.feed)
                if (quakeStyle.value.feed == s.feed) { quakeFeed.value = got; quakeError.value = null }
            } catch (e: Exception) {
                Log.w(TAG, "quakes ${s.feed}: ${e.message}")
                quakeError.value = "Couldn't update: ${e.message ?: "no connection"}"
            }
        }
    }

    /** Preference: the precipitation map showing, if any. */
    val precipStyle = MutableStateFlow(PrecipStyle(
        product = prefs.getString("precip", null)?.let { n -> PrecipProduct.entries.find { it.name == n } },
        opacity = prefs.getFloat("precipOpacity", PrecipStyle().opacity),
    ))
    private val precip = Precip(java.io.File(app.filesDir, "precip"))
    /** Times of each product's current run: from disk at first, then from NOAA. */
    val precipMetas = MutableStateFlow(PrecipProduct.entries.mapNotNull { p -> precip.cachedMeta(p)?.let { p to it } }.toMap())
    val precipLegend = MutableStateFlow<List<LegendEntry>>(emptyList())
    val precipError = MutableStateFlow<String?>(null)

    fun setPrecipStyle(s: PrecipStyle) {
        val changed = s.product != precipStyle.value.product
        precipStyle.value = s
        prefs.edit().putString("precip", s.product?.name).putFloat("precipOpacity", s.opacity).apply()
        if (changed) viewModelScope.launch {
            refreshPrecip()
            point.value?.let { pt -> point.value = pt.copy(precip = null, precipValue = null, precipDone = false); withContext(Dispatchers.IO) { pointPrecip(pt.lat, pt.lon) } }
        }
    }

    /**
     * Checks NOAA for a newer run of the showing product (or of all the forecast days, whose
     * chips are named by weekday, when [days] is set) if what we have is over [PRECIP_STALE_MS] old.
     */
    suspend fun refreshPrecip(days: Boolean = false) = withContext(Dispatchers.IO) {
        val shown = precipStyle.value.product
        val want = (if (days) PrecipProduct.entries.filter { it.forecast && !it.total || it.winter && it.winterThreshold == 0 } else emptyList()) + listOfNotNull(shown)
        for (p in want.distinct()) {
            val have = precipMetas.value[p]
            if (have != null && System.currentTimeMillis() - have.fetched < PRECIP_STALE_MS) continue
            try {
                val m = precip.fetchMeta(p)
                precipMetas.value = precipMetas.value + (p to m)
                if (p == shown) precipError.value = null
            } catch (e: Exception) {
                Log.w(TAG, "precip ${p.name}: ${e.message}")
                if (p == shown) precipError.value = "Couldn't update: ${e.message ?: "no connection"}"
            }
        }
        precipLegend.value = shown?.let { precip.legend(it) } ?: emptyList()
    }

    val selectedQuakeId = MutableStateFlow<String?>(null)
    val selectedQuake: StateFlow<Quake?> = combine(quakeFeed, selectedQuakeId) { f, id -> id?.let { f?.byId?.get(it) } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun selectQuake(id: String?) {
        selectedPath.value = null; candidatePaths.value = emptyList(); closePoint()
        selectedQuakeId.value = id
    }

    /** A tapped spot on the map with nothing of yours there, and what's known about it. */
    val point = MutableStateFlow<PointInfo?>(null)
    private var pointJob: kotlinx.coroutines.Job? = null
    private val dem = io.github.palatown.valk.data.Dem.get(app)

    /** Offline base map areas. */
    val offline = OfflineModel(app, viewModelScope, prefs)

    fun selectPoint(lat: Double, lon: Double) {
        selectedPath.value = null; candidatePaths.value = emptyList(); selectedQuakeId.value = null
        point.value = PointInfo(lat, lon)
        pointJob?.cancel()
        pointJob = viewModelScope.launch(Dispatchers.IO) {
            launch {
                val e = try { dem.elevationAt(lat, lon) } catch (e: Exception) { null }
                point.value = point.value?.takeIf { it.lat == lat && it.lon == lon }?.copy(eleM = e, eleDone = true)
            }
            launch { pointPrecip(lat, lon) }
            launch { pointForecast(lat, lon) }
        }
    }

    private val forecasts = io.github.palatown.valk.data.Forecasts(java.io.File(app.filesDir, "forecast"))

    private fun pointForecast(lat: Double, lon: Double) {
        fun update(f: (PointInfo) -> PointInfo) { point.value = point.value?.takeIf { it.lat == lat && it.lon == lon }?.let(f) }
        forecasts.cached(lat, lon)?.let { kept -> update { it.copy(forecast = kept) } }
        try {
            val f = forecasts.get(lat, lon)
            update { it.copy(forecast = f, forecastDone = true, forecastNote = null) }
        } catch (e: io.github.palatown.valk.data.NoForecastHere) {
            update { it.copy(forecast = null, forecastDone = true, forecastNote = "No NWS forecast here (US only)") }
        } catch (e: Exception) {
            Log.w(TAG, "forecast: ${e.message}")
            update { it.copy(forecastDone = true, forecastNote = if (e is java.io.IOException) "Needs signal" else "Couldn't get it: ${e.message}") }
        }
    }

    fun closePoint() { pointJob?.cancel(); point.value = null }

    /** Reads the showing precipitation map at the point (again, when the map changes). */
    private suspend fun pointPrecip(lat: Double, lon: Double) {
        val p = precipStyle.value.product
        val m = p?.let { precipMetas.value[it] }
        val v = if (p != null && m != null) try { precip.valueAt(p, m, precip.legend(p), lat, lon) } catch (e: Exception) { null } else null
        point.value = point.value?.takeIf { it.lat == lat && it.lon == lon }?.copy(precip = p, precipValue = v, precipDone = true)
    }

    /** Depth-first folder list, "" (the root) first. */
    val folders: StateFlow<List<FolderNode>> = items.map(::buildTree).flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    init {
        viewModelScope.launch(Dispatchers.IO) { Precip.prune(java.io.File(app.filesDir, "precip")) }
        // Earlier builds read straight from a picked folder; that link is gone now.
        prefs.getString("tree", null)?.let { old ->
            runCatching { app.contentResolver.releasePersistableUriPermission(Uri.parse(old), RW) }
            prefs.edit().remove("tree").apply()
        }
        run("Reading library…") { reindex(); pushIfSet() }
        // A recording that was going when the app was killed carries on.
        if (io.github.palatown.valk.data.Recording.pending(app)) runCatching { RecordService.start(app) }
            .onFailure { Log.e(TAG, "couldn't resume recording", it) }
    }

    fun syncTreeName(): String? = syncTree.value?.let(::folderName)

    /** One-time copy of the GPX tree under [uri] into the library. */
    fun import(uri: Uri) = run("Importing…") {
        val t0 = System.currentTimeMillis()
        val r = Importer(getApplication(), library).import(uri) { status.value = it }
        reindex()
        Log.i(TAG, "import: $r in ${System.currentTimeMillis() - t0} ms")
        lastResult.value = "Imported ${r.copied} files from ${folderName(uri)}" +
            if (r.failed > 0) " (${r.failed} failed)" else ""
        pushIfSet()
    }

    /** An item the map should fly to once it's in the library (cleared when done). */
    val flyToPath = MutableStateFlow<String?>(null)
    /** Debug builds: where an `am start --es camera` asked the running map to fly. */
    val debugCamera = MutableStateFlow<org.maplibre.android.camera.CameraPosition?>(null)

    /** GPX files opened or shared from another app; the first one added is selected and shown. */
    fun importFiles(uris: List<Uri>) = run("Importing…") {
        val (added, failed) = Importer(getApplication(), library).importFiles(uris)
        reindex()
        lastResult.value = when {
            added.isEmpty() -> "Couldn't import: not a GPX file?"
            added.size == 1 -> "Added ${added[0].substringAfterLast('/').removeSuffix(".gpx")} to ${added[0].substringBeforeLast('/')}"
            else -> "Added ${added.size} files"
        } + if (failed > 0 && added.isNotEmpty()) " ($failed failed)" else ""
        added.firstOrNull()?.let { select(it); flyToPath.value = it }
        pushIfSet()
    }

    fun setSyncTree(uri: Uri) {
        val resolver = getApplication<Application>().contentResolver
        resolver.takePersistableUriPermission(uri, RW)
        syncTree.value?.takeIf { it != uri }?.let { old -> runCatching { resolver.releasePersistableUriPermission(old, RW) } }
        prefs.edit().putString(KEY_SYNC, uri.toString()).apply()
        syncTree.value = uri
        run("Syncing…") {
            db.synced().clear() // new folder: write everything
            pushIfSet()
        }
    }

    fun stopSync() {
        val uri = syncTree.value ?: return
        runCatching { getApplication<Application>().contentResolver.releasePersistableUriPermission(uri, RW) }
        prefs.edit().remove(KEY_SYNC).apply()
        syncTree.value = null
        lastResult.value = null
    }

    fun syncNow() = run("Syncing…") { pushIfSet() }

    private suspend fun reindex() {
        val t0 = System.currentTimeMillis()
        val p = indexer.sync { p -> status.value = "Reading ${p.parsed + p.failed} of ${p.scanned} files…" }
        Log.i(TAG, "index: $p in ${System.currentTimeMillis() - t0} ms")
    }

    private suspend fun pushIfSet() {
        val tree = syncTree.value ?: return
        status.value = "Checking sync folder…"
        val t0 = System.currentTimeMillis()
        try {
            val r = OutboundSync(getApplication(), library, db).push(tree) { status.value = it }
            Log.i(TAG, "sync: $r in ${System.currentTimeMillis() - t0} ms")
            if (r.written + r.failed + r.removed > 0) {
                lastResult.value = "Synced ${r.written} files to ${syncTreeName()}" +
                    (if (r.removed > 0) ", removed ${r.removed} old copies" else "") +
                    if (r.failed > 0) " (${r.failed} failed)" else ""
            }
        } catch (e: SecurityException) {
            Log.e(TAG, "sync folder access lost", e)
            lastResult.value = "Lost access to the sync folder; choose it again."
        }
    }

    private fun run(label: String, block: suspend () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            work.withLock {
                status.value = label
                try {
                    block()
                } catch (e: Exception) {
                    Log.e(TAG, "$label failed", e)
                    lastResult.value = "$label failed: ${e.message}"
                } finally {
                    status.value = null
                }
            }
        }
    }

    /** The track being recorded, or null. */
    val recording = io.github.palatown.valk.data.Recording.state

    fun startRecording() = RecordService.start(getApplication())
    fun pauseRecording() = RecordService.pause(getApplication())
    fun resumeRecording() = RecordService.resume(getApplication())

    /** A name for a track started at [started]: its date and time. */
    fun trackName(started: Long): String =
        java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.ROOT).format(java.util.Date(started))

    /**
     * Ends the recording. Saved, it becomes a GPX file in Unfiled, shown and selected; the
     * recording on disk is removed only once that file is safely written.
     */
    fun stopRecording(save: Boolean, name: String) = run(if (save) "Saving track…" else "Discarding track…") {
        val app = getApplication<Application>()
        val rec = io.github.palatown.valk.data.Recording.finish(app)
        RecordService.stop(app)
        if (!save || rec == null) { io.github.palatown.valk.data.Recording.delete(app); return@run }
        if (rec.points < 2) {
            io.github.palatown.valk.data.Recording.delete(app)
            lastResult.value = "Track not saved: too few GPS points"
            return@run
        }
        val path = try {
            saveTrack(rec, name.trim().ifEmpty { trackName(rec.started) })
        } catch (e: Exception) {
            Log.e(TAG, "saving track", e)
            lastResult.value = "Couldn't save the track: ${e.message}. It's kept; try again."
            // Recording.finish closed it; pick it up again (paused) so it can be saved later.
            io.github.palatown.valk.data.Recording.open(app, System.currentTimeMillis())
            io.github.palatown.valk.data.Recording.pause(System.currentTimeMillis())
            return@run
        }
        io.github.palatown.valk.data.Recording.delete(app)
        reindex()
        lastResult.value = "Saved ${path.substringAfterLast('/').removeSuffix(".gpx")} to Unfiled"
        select(path); flyToPath.value = path
        pushIfSet()
    }

    private fun saveTrack(rec: io.github.palatown.valk.data.Recorded, name: String): String {
        val dir = java.io.File(library.root, UNFILED).apply { mkdirs() }
        val base = LibraryEdits.fileName(name.replace(":", "")).removeSuffix(".gpx")
        var f = java.io.File(dir, "$base.gpx")
        var n = 2
        while (f.exists()) f = java.io.File(dir, "$base (${n++}).gpx")
        val tmp = java.io.File(dir, f.name + ".part")
        java.io.FileOutputStream(tmp).use { o ->
            o.write(io.github.palatown.valk.data.TrackLog.gpx(rec, name, System.currentTimeMillis()).toByteArray())
            o.fd.sync()
        }
        check(tmp.renameTo(f)) { "couldn't name ${f.name}" }
        return "$UNFILED/${f.name}"
    }

    fun rename(item: Item, name: String) {
        val n = name.trim()
        if (n.isEmpty() || n == item.name.trim()) return
        edit("Renaming…", item) { edits.rename(item.path, n) }
    }

    /** The folder last moved into, offered first next time (filing a run of unfiled things goes to one place). */
    val lastFolder = MutableStateFlow(prefs.getString("lastFolder", null))

    fun move(item: Item, folder: String) {
        val clean = LibraryEdits.cleanFolder(folder)
        lastFolder.value = clean; prefs.edit().putString("lastFolder", clean).apply()
        if (clean == item.folder) return
        edit("Moving…", item) { edits.move(item.path, folder) }
    }

    /** Changes [item]'s file, then re-reads the library and syncs; its details stay open. */
    private fun edit(label: String, item: Item, op: () -> String) = run(label) {
        val to = try { op() } catch (e: Exception) {
            Log.e(TAG, "$label ${item.path}", e)
            kotlinx.coroutines.withContext(Dispatchers.Main) {
                android.widget.Toast.makeText(getApplication(), "Couldn't save: ${e.message}", android.widget.Toast.LENGTH_LONG).show()
            }
            return@run
        }
        editedTo = to
        if (selectedPath.value == item.path) selectedPath.value = to
        reindex()
        pushIfSet()
    }

    fun setFolderVisible(path: String, visible: Boolean) {
        val h = hidden.value.toMutableSet()
        // Showing a folder also un-hides everything above and below it.
        h.removeAll { it == path || it.startsWith("$path/") || path.startsWith("$it/") || it == "" }
        if (!visible) h.add(path)
        hidden.value = h
        prefs.edit().putStringSet(KEY_HIDDEN, h).apply()
    }

    fun isFolderVisible(path: String) = !isHidden(path, hidden.value)

    private fun isHidden(folder: String, h: Set<String>) =
        h.any { it == "" || folder == it || folder.startsWith("$it/") }

    private fun folderName(uri: Uri) =
        DocumentsContract.getTreeDocumentId(uri).substringAfterLast('/').substringAfterLast(':').ifEmpty { "folder" }

    private fun buildTree(all: List<Item>): List<FolderNode> {
        val direct = all.groupBy { it.folder }
        val paths = HashSet<String>()
        for (f in direct.keys) {
            var p = f
            while (true) {
                paths.add(p)
                if (p.isEmpty()) break
                p = p.substringBeforeLast('/', "")
            }
        }
        val totals = paths.associateWith { p -> all.count { p.isEmpty() || it.folder == p || it.folder.startsWith("$p/") } }
        // Depth-first: compare segment by segment, so children always follow their parent.
        // "Unfiled" leads the top level.
        val key = { p: String ->
            if (p.isEmpty()) emptyList() else p.split('/').mapIndexed { i, s -> (if (i == 0 && s == "Unfiled") "0" else "1") + s.lowercase() }
        }
        val ordered = paths.sortedWith { a, b ->
            val ka = key(a); val kb = key(b)
            for (i in 0 until minOf(ka.size, kb.size)) {
                val c = ka[i].compareTo(kb[i])
                if (c != 0) return@sortedWith c
            }
            ka.size - kb.size
        }
        return ordered.map { p ->
            FolderNode(p, p.substringAfterLast('/').ifEmpty { "valk" },
                if (p.isEmpty()) 0 else p.count { it == '/' } + 1, totals[p] ?: 0, direct[p].orEmpty())
        }
    }

    companion object {
        private const val TAG = "valk"
        private const val KEY_SYNC = "sync"
        /** Where new recordings land until filed. */
        const val UNFILED = "Unfiled"
        private const val KEY_HIDDEN = "hidden"
        private const val KEY_LINE_WIDTH = "lineWidth"
        const val DEFAULT_LINE_WIDTH = 3.5f
        private const val KEY_BASE_MAP = "baseMap"
        private const val KEY_ADVANCED = "advanced"
        private const val KEY_CAP = "maxZoom."
        private const val KEY_RELIEF = "relief"
        private const val KEY_RELIEF_STRENGTH = "reliefStrength"
        const val DEFAULT_RELIEF_STRENGTH = 0.35f
        /** USGS regenerates its feeds every minute; 5 is plenty for a hiking map. */
        const val QUAKE_STALE_MS = 5 * 60_000L
        /** NOAA updates forecasts a few times a day and the 24-hour total hourly. */
        const val PRECIP_STALE_MS = 30 * 60_000L
        private const val RW = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    }
}
