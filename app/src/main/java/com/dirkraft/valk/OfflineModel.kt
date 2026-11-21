package com.dirkraft.valk

import android.app.Application
import android.content.SharedPreferences
import android.util.Log
import com.dirkraft.valk.data.Cell
import com.dirkraft.valk.data.OfflineFetcher
import com.dirkraft.valk.data.OfflinePlan
import com.dirkraft.valk.data.OfflineStore
import com.dirkraft.valk.data.OfflineWorker
import com.dirkraft.valk.data.PmTiles
import com.dirkraft.valk.data.ProtomapsBuilds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/** Size of the painted areas: everything, the part not yet downloaded, and free space; null sizes if unknown. */
data class OfflineEstimate(val total: Long?, val download: Long?, val free: Long, val note: String?)

/** Offline base map areas: what's stored, the painting draft and its size, saving and downloads. */
class OfflineModel(private val app: Application, private val scope: CoroutineScope, private val prefs: SharedPreferences) {
    val file = OfflineWorker.file(app)
    private val store = OfflineStore.get(app)

    /** cell -> (wanted zoom, downloaded zoom), as stored. */
    val cells = MutableStateFlow(store.cells())
    /** One-off work on the store the user should know about (moving the old Washington file in). */
    val status = MutableStateFlow<String?>(null)
    val wifiOnly = MutableStateFlow(prefs.getBoolean("offlineWifiOnly", true))
    /** Bytes the offline tiles take on the phone. */
    val bytes = MutableStateFlow(store.bytesOnDisk())
    /** Which Protomaps build (YYYYMMDD) the newest downloads came from. */
    val build = MutableStateFlow(store.meta("build"))

    /** The areas being painted (cell -> zoom), or null when not editing. */
    val draft = MutableStateFlow<Map<Int, Int>?>(null)
    val estimate = MutableStateFlow<OfflineEstimate?>(null)
    private var estimateJob: Job? = null
    @Volatile private var archive: PmTiles.Archive? = null
    /** Bytes of (cell, zoom)'s tiles in the newest build, as measured. */
    private val cellBytes = ConcurrentHashMap<Long, Long>()

    init { scope.launch(Dispatchers.IO) { migrateWashington() } }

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
            store.applyRemovals()
            refresh()
            if (cells.value.values.any { it.first > it.second }) OfflineWorker.start(app, wifiOnly.value)
        }
    }

    fun download() = OfflineWorker.start(app, wifiOnly.value)
    fun pause() = OfflineWorker.stop(app)

    /** Re-reads the store (after downloads move on). */
    fun refresh() {
        cells.value = store.cells(); bytes.value = store.bytesOnDisk(); build.value = store.meta("build")
    }

    private fun updateEstimate() {
        estimateJob?.cancel()
        estimateJob = scope.launch(Dispatchers.IO) {
            delay(300) // while painting, wait for a pause
            val d = draft.value ?: return@launch
            val have = cells.value
            val free = android.os.StatFs(app.filesDir.path).availableBytes
            val a = archive ?: try {
                val b = ProtomapsBuilds.latest()
                PmTiles.Archive(PmTiles.HttpSource(ProtomapsBuilds.url(b)), OfflineWorker.indexDir(app, b)).also { archive = it }
            } catch (e: Exception) {
                Log.w(OfflineStore.TAG, "estimate: ${e.message}")
                estimate.value = OfflineEstimate(null, null, free, "Sizes need a connection"); return@launch
            }
            var total = 0L; var download = 0L; var measured = 0; var shown = 0L
            for ((k, want) in d) {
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
                val now = System.currentTimeMillis()
                if (now - shown > 500) { shown = now; estimate.value = OfflineEstimate(total, download, free, "Measuring $measured of ${d.size} cells…") }
            }
            // Zooms 7-10: tiles bigger than a cell, shared by the cells under them; count each once.
            val stored = store.storedAncestors()
            for (id in d.flatMap { (k, want) -> Cell.ancestors(k, want) }.toSet()) {
                val b = cellBytes[-id - 1] ?: a.entries(id, id + 1).sumOf { it.length.toLong() }.also { cellBytes[-id - 1] = it }
                total += b
                if (id !in stored) download += b
            }
            estimate.value = OfflineEstimate(total, download, free, null)
        }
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
