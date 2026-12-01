package io.github.palatown.valk

import android.app.Application
import android.content.SharedPreferences
import android.util.Log
import io.github.palatown.valk.data.Cell
import io.github.palatown.valk.data.Dem
import io.github.palatown.valk.data.MapCache
import io.github.palatown.valk.data.OfflineLayer
import io.github.palatown.valk.data.TileLayerFetcher
import io.github.palatown.valk.data.TileSizes
import io.github.palatown.valk.data.OfflineFetcher
import io.github.palatown.valk.data.OfflinePlan
import io.github.palatown.valk.data.OfflineStore
import io.github.palatown.valk.data.OfflineWorker
import io.github.palatown.valk.data.PmTiles
import io.github.palatown.valk.data.ProtomapsBuilds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/** Size of the painted areas: everything, the part not yet downloaded, and free space; null sizes if unknown. */
data class OfflineEstimate(
    val total: Long?, val download: Long?, val free: Long, val note: String?,
    /** The same per kept layer; [EstimatePart.approx] where sizes are sampled rather than summed. */
    val parts: List<EstimatePart> = emptyList(),
)

data class EstimatePart(val layer: OfflineLayer, val total: Long, val download: Long, val approx: Boolean)

/** Offline base map areas: what's stored, the painting draft and its size, saving and downloads. */
class OfflineModel(private val app: Application, private val scope: CoroutineScope, private val prefs: SharedPreferences) {
    val file = OfflineWorker.file(app)
    private val store = OfflineStore.get(app)
    private val dem = Dem.get(app)
    private val sizes = TileSizes(dem)

    /** Layers kept offline for the painted areas. */
    val layers = MutableStateFlow(store.layers())
    /** Cells with something not yet downloaded, over all kept layers. */
    val pending = MutableStateFlow(0)
    /** Most detailed elevation zoom kept offline. */
    val demMax = MutableStateFlow(store.demMax())
    /** Size of the saved areas, for the Offline maps menu (see [estimateSaved]). */
    val savedEstimate = MutableStateFlow<OfflineEstimate?>(null)
    private var savedJob: Job? = null

    /** cell -> (wanted zoom, downloaded zoom), as stored. */
    val cells = MutableStateFlow(store.cells())
    /** One-off work on the store the user should know about (moving the old Washington file in). */
    val status = MutableStateFlow<String?>(null)
    val wifiOnly = MutableStateFlow(prefs.getBoolean("offlineWifiOnly", true))
    /** Bytes the offline areas take on the phone (cache not included). */
    val bytes = MutableStateFlow(store.bytesOnDisk())
    /** Map tiles kept beyond the offline areas, within a size the user picks (see [MapCache]). */
    private val cache = MapCache.get(app).also { it.limit = prefs.getLong("cacheLimit", MapCache.DEFAULT_LIMIT) }
    val cacheLimit = MutableStateFlow(cache.limit)
    /** Bytes the cache takes now; null until measured. */
    val cacheUsed = MutableStateFlow<Long?>(null)
    /** Which Protomaps build (YYYYMMDD) the newest downloads came from. */
    val build = MutableStateFlow(store.meta("build"))

    /** The areas being painted (cell -> zoom), or null when not editing. */
    val draft = MutableStateFlow<Map<Int, Int>?>(null)
    val estimate = MutableStateFlow<OfflineEstimate?>(null)
    private var estimateJob: Job? = null
    @Volatile private var archive: PmTiles.Archive? = null
    /** Bytes of (cell, zoom)'s tiles in the newest build, as measured. */
    private val cellBytes = ConcurrentHashMap<Long, Long>()

    init { scope.launch(Dispatchers.IO) { migrateWashington(); refresh() } }

    /**
     * Keeps [layer] offline or not. Turning one off deletes its downloaded tiles; turning one
     * on leaves the download to the user (see [download]).
     */
    fun setLayer(layer: OfflineLayer, on: Boolean) {
        val next = if (on) layers.value + layer else layers.value - layer
        layers.value = next
        scope.launch(Dispatchers.IO) {
            store.setLayers(next)
            if (!on) store.applyRemovals(dem)
            refresh()
            if (draft.value != null) updateEstimate()
        }
    }

    /** Keeps elevation offline only up to zoom [z]; more detailed tiles already here become cache. */
    fun setDemMax(z: Int) {
        val lower = z < demMax.value
        demMax.value = z
        scope.launch(Dispatchers.IO) {
            store.setDemMax(z)
            if (lower) store.applyRemovals(dem)
            refresh()
            if (draft.value != null) updateEstimate()
        }
    }

    /** Measures the saved areas for the menu, as they'd be with the layers now kept. */
    fun estimateSaved() {
        savedJob?.cancel()
        savedJob = scope.launch(Dispatchers.IO) {
            val d = store.cells().mapValues { it.value.first }.filterValues { it > 0 }
            if (d.isEmpty()) { savedEstimate.value = null; return@launch }
            measure(d, savedEstimate)
        }
    }

    fun setWifiOnly(on: Boolean) { wifiOnly.value = on; prefs.edit().putBoolean("offlineWifiOnly", on).apply() }

    /** Starts painting from what's saved. */
    fun edit() { draft.value = cells.value.filterValues { it.first > 0 }.mapValues { it.value.first }; updateEstimate() }

    fun cancel() { draft.value = null; estimateJob?.cancel(); estimate.value = null }

    /** Paints [cellKeys] at [zoom], or erases them if [zoom] is null. */
    fun paint(cellKeys: Collection<Int>, zoom: Int?) {
        val d = draft.value ?: return
        val next = d.toMutableMap()
        for (k in cellKeys) if (zoom == null) next.remove(k) else next[k] = zoom
        if (next != d) { draft.value = next; updateEstimate() }
    }

    /** Saves the painted areas: removals right away, downloads in the background. */
    fun save() {
        val d = draft.value ?: return
        cancel()
        scope.launch(Dispatchers.IO) {
            store.setWanted(d)
            store.applyRemovals(dem)
            refresh()
            if (pending.value > 0) OfflineWorker.start(app, wifiOnly.value)
        }
    }

    fun download() = OfflineWorker.start(app, wifiOnly.value)
    fun pause() = OfflineWorker.stop(app)

    /** Re-reads the store (after downloads move on). */
    fun refresh() {
        cells.value = store.cells(); build.value = store.meta("build")
        val f = TileLayerFetcher(store, dem)
        pending.value = store.layers().flatMap { l ->
            if (l == OfflineLayer.VECTOR) cells.value.filterValues { it.first > it.second }.keys else f.pending(l).keys
        }.toSet().size
        // Splitting offline data from cache walks the elevation folder, and trims while at it.
        scope.launch(Dispatchers.IO) { measured(cache.trim()) }
    }

    private fun measured(u: MapCache.Usage) { bytes.value = u.offline; cacheUsed.value = u.cache }

    fun setCacheLimit(b: Long) {
        cacheLimit.value = b; prefs.edit().putLong("cacheLimit", b).apply()
        scope.launch(Dispatchers.IO) { cache.limit = b; measured(cache.trim()) }
    }

    fun clearCache() { scope.launch(Dispatchers.IO) { measured(cache.clear()) } }

    /** Re-measures the cache (for Settings). */
    fun measureCache() { scope.launch(Dispatchers.IO) { measured(cache.trim()) } }

    private fun updateEstimate() {
        estimateJob?.cancel()
        estimateJob = scope.launch(Dispatchers.IO) {
            delay(300) // while painting, wait for a pause
            val d = draft.value ?: return@launch
            measure(d, estimate)
        }
    }

    /** Sizes of painted areas [d] into [out], step by step. */
    private suspend fun measure(d: Map<Int, Int>, out: MutableStateFlow<OfflineEstimate?>) {
        val have = cells.value
        val free = android.os.StatFs(app.filesDir.path).availableBytes
        val a = archive ?: try {
            val b = ProtomapsBuilds.latest()
            PmTiles.Archive(PmTiles.HttpSource(ProtomapsBuilds.url(b)), OfflineWorker.indexDir(app, b)).also { archive = it }
        } catch (e: Exception) {
            Log.w(OfflineStore.TAG, "estimate: ${e.message}")
            out.value = OfflineEstimate(null, null, free, "Sizes need a connection"); return
        }
        val on = layers.value
        val parts = ArrayList<EstimatePart>()
        var total = 0L; var download = 0L; var measured = 0; var shown = 0L
        if (OfflineLayer.VECTOR in on) for ((k, want) in d) {
            for (z in Cell.Z..want) {
                val key = k.toLong() * 16 + z
                val b = cellBytes[key] ?: run {
                    val r = PmTiles.descendants(Cell.Z, Cell.x(k), Cell.y(k), z)
                    a.entries(r.first, r.last + 1).sumOf { it.length.toLong() }.also { cellBytes[key] = it }
                }
                total += b
                if (z > (have[k]?.second ?: 0)) download += b
            }
            measured++
            currentCoroutineContext().ensureActive() // superseded by a newer estimate
            val now = System.currentTimeMillis()
            if (now - shown > 500) { shown = now; out.value = OfflineEstimate(total, download, free, "Measuring $measured of ${d.size} cells…", parts.toList()) }
        }
        // Zooms 7-10: tiles bigger than a cell, shared by the cells under them; count each once.
        if (OfflineLayer.VECTOR in on) {
            val stored = store.storedAncestors()
            for (id in d.flatMap { (k, want) -> Cell.ancestors(k, want) }.toSet()) {
                val b = cellBytes[-id - 1] ?: a.entries(id, id + 1).sumOf { it.length.toLong() }.also { cellBytes[-id - 1] = it }
                total += b
                if (id !in stored) download += b
            }
            parts.add(EstimatePart(OfflineLayer.VECTOR, total, download, approx = false))
        }
        // Elevation and USGS have no index to sum: a few tiles' sizes stand in for the rest.
        var note: String? = null
        for (l in listOf(OfflineLayer.USGS, OfflineLayer.DEM)) if (l in on) {
            currentCoroutineContext().ensureActive()
            out.value = OfflineEstimate(total, download, free, "Measuring ${l.id} tile sizes…", parts.toList())
            val e = sizes.estimate(l, store.capped(l, d), store.haves(l))
            if (e == null) { note = "Some sizes need a connection"; continue }
            total += e.first; download += e.second
            parts.add(EstimatePart(l, e.first, e.second, approx = true))
        }
        out.value = OfflineEstimate(total, download, free, note, parts)
    }

    /**
     * Moves the hand-made Washington file (zooms 0-15) into the store once: its area is painted
     * at 15, cells it fully covers are copied from it, and the edge cells are left to download.
     */
    private fun migrateWashington() {
        val wa = legacyWashingtonFile(app)
        if (!wa.exists()) return
        status.value = "Moving your Washington map into offline areas…"
        try {
            val w = -124.85; val s = 45.54; val e = -116.91; val n = 49.01
            val nn = 1 shl Cell.Z
            fun tx(lon: Double) = (lon + 180) / 360 * nn
            fun ty(lat: Double) = (1 - Math.log(Math.tan(Math.toRadians(lat)) + 1 / Math.cos(Math.toRadians(lat))) / Math.PI) / 2 * nn
            val all = ArrayList<Int>(); val inside = ArrayList<Int>()
            for (x in tx(w).toInt()..tx(e).toInt()) for (y in ty(n).toInt()..ty(s).toInt()) {
                all.add(Cell.key(x, y))
                if (x >= tx(w) && x + 1 <= tx(e) && y >= ty(n) && y + 1 <= ty(s)) inside.add(Cell.key(x, y))
            }
            store.setWanted(inside.associateWith { 15 })
            val src = PmTiles.FileSource(wa)
            OfflineFetcher(PmTiles.Archive(src), src, store).run(OfflinePlan.of(store), onProgress = {}, cancelled = { false })
            store.setWanted(all.associateWith { 15 })
            store.setMeta("build", "20261117")
            wa.delete()
            Log.i(OfflineStore.TAG, "moved Washington: ${inside.size} cells copied, ${all.size - inside.size} edge cells to download")
        } catch (ex: Exception) {
            Log.e(OfflineStore.TAG, "moving Washington", ex)
        } finally {
            status.value = null
            refresh()
        }
    }
}
