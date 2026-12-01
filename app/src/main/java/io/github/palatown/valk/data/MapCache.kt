package io.github.palatown.valk.data

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.maplibre.android.offline.OfflineManager
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Map tiles kept on the phone that offline areas don't need: elevation and USGS tiles seen
 * while browsing, or no longer covered after an area, layer or zoom was dropped, plus
 * MapLibre's own cache. Together they stay within [limit], least recently used going first.
 * Offline data is pinned (worked out from the areas table) and never counts or goes.
 */
class MapCache private constructor(private val context: Context) {
    private val store = OfflineStore.get(context)
    private val dem = Dem.get(context)
    private val worker = Executors.newSingleThreadExecutor()
    private val queued = AtomicBoolean(false)
    private val grown = AtomicLong(0)

    /** Bytes everything evictable may take, MapLibre's share included. */
    @Volatile var limit: Long = DEFAULT_LIMIT
        set(v) { field = v; applyAmbient() }

    /** What's on the phone: offline data, and the cache on top of it. */
    data class Usage(val offline: Long, val cache: Long)

    init {
        // Browsing keeps adding elevation tiles; trim now and then rather than on every one.
        dem.onGrow = { b -> if (grown.addAndGet(b) > TRIM_EVERY) { grown.set(0); trimSoon() } }
    }

    /** Trims in the background, once however many ask. */
    fun trimSoon() {
        if (queued.compareAndSet(false, true)) worker.execute { queued.set(false); try { trim() } catch (e: Exception) { Log.w(TAG, "cache trim", e) } }
    }

    /** Brings the cache within [limit], oldest first; returns what's left. */
    @Synchronized fun trim(): Usage {
        val t0 = System.currentTimeMillis()
        val budget = limit - ambientShare()
        val demPins = pins(OfflineLayer.DEM); val usgsPins = pins(OfflineLayer.USGS)
        val loose = ArrayList<Entry>()
        var pinnedDem = 0L
        for (t in dem.tiles()) if (demPins.has(t.z, t.x, t.y)) pinnedDem += t.size else loose.add(Entry(true, t.z, t.x, t.y, t.size, t.time))
        var looseRaster = 0L
        for (r in store.rasterEntries(OfflineLayer.USGS.id)) if (!usgsPins.has(r.z, r.x, r.y)) { loose.add(Entry(false, r.z, r.x, r.y, r.size, r.time)); looseRaster += r.size }
        var total = loose.sumOf { it.size }
        if (total > budget) {
            // Tiles from the last few minutes may belong to a download still marking its cells.
            val recent = System.currentTimeMillis() - 10 * 60_000L
            val gone = ArrayList<Entry>()
            for (e in loose.sortedBy { it.time }) {
                if (total <= budget * 9 / 10 || e.time > recent) break
                gone.add(e); total -= e.size
                if (!e.dem) looseRaster -= e.size
            }
            for (e in gone) if (e.dem) dem.delete(e.z, e.x, e.y)
            store.deleteRasters(OfflineLayer.USGS.id, gone.filter { !it.dem }.map { Triple(it.z, it.x, it.y) })
            Log.i(TAG, "cache: evicted ${gone.size} tiles")
        }
        val usage = Usage(offline = store.bytesOnDisk() - looseRaster + pinnedDem, cache = total + ambientBytes())
        Log.i(TAG, "cache: ${loose.size} loose tiles, ${OfflineWorker.mb(usage.cache)} cache, ${OfflineWorker.mb(usage.offline)} offline in ${System.currentTimeMillis() - t0} ms")
        return usage
    }

    /** Empties the cache; offline data stays. */
    @Synchronized fun clear(): Usage {
        val keep = limit
        try { limit = 0; trimAll() } finally { limit = keep }
        // MapLibre's too, then compact its file (emptying it doesn't shrink it); wait, so the size shown is right.
        val done = java.util.concurrent.CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            val om = OfflineManager.getInstance(context)
            om.clearAmbientCache(object : OfflineManager.FileSourceCallback {
                override fun onSuccess() {
                    om.packDatabase(object : OfflineManager.FileSourceCallback {
                        override fun onSuccess() = done.countDown()
                        override fun onError(message: String) { Log.w(TAG, "pack: $message"); done.countDown() }
                    })
                }
                override fun onError(message: String) { Log.w(TAG, "clear ambient: $message"); done.countDown() }
            })
        }
        done.await(30, java.util.concurrent.TimeUnit.SECONDS)
        return trim()
    }

    /** Everything evictable goes, however recent. */
    private fun trimAll() {
        val demPins = pins(OfflineLayer.DEM); val usgsPins = pins(OfflineLayer.USGS)
        for (t in dem.tiles()) if (!demPins.has(t.z, t.x, t.y)) dem.delete(t.z, t.x, t.y)
        store.deleteRasters(OfflineLayer.USGS.id, store.rasterEntries(OfflineLayer.USGS.id)
            .filter { !usgsPins.has(it.z, it.x, it.y) }.map { Triple(it.z, it.x, it.y) })
    }

    /** MapLibre keeps its own cache (base map tiles seen while browsing); it gets a quarter. */
    private fun ambientShare() = limit / 4

    /** Its database file; it reuses freed space rather than shrinking, so this is at most its share. */
    private fun ambientBytes() = minOf(File(context.filesDir, "mbgl-offline.db").length(), ambientShare())

    fun applyAmbient() {
        val share = ambientShare()
        Handler(Looper.getMainLooper()).post {
            OfflineManager.getInstance(context).setMaximumAmbientCacheSize(share, object : OfflineManager.FileSourceCallback {
                override fun onSuccess() {}
                override fun onError(message: String) { Log.w(TAG, "ambient size: $message") }
            })
        }
    }

    /** Tiles of [layer] the offline areas need, as downloaded so far. */
    private fun pins(layer: OfflineLayer): Pins =
        Pins(if (layer in store.layers()) store.haves(layer).filterValues { it > 0 } else emptyMap())

    private class Entry(val dem: Boolean, val z: Int, val x: Int, val y: Int, val size: Long, val time: Long)

    /** Whether a tile is within a cell's downloaded zooms: its block above the cell zoom, its ancestors below. */
    private class Pins(private val haves: Map<Int, Int>) {
        private val low = HashSet<Long>()
        init {
            for ((k, h) in haves) for (z in Cell.MIN_ZOOM until minOf(h + 1, Cell.Z)) {
                val s = Cell.Z - z
                low.add(PmTiles.zxyToId(z, Cell.x(k) shr s, Cell.y(k) shr s))
            }
        }
        fun has(z: Int, x: Int, y: Int): Boolean =
            if (z < Cell.Z) z >= Cell.MIN_ZOOM && PmTiles.zxyToId(z, x, y) in low
            else { val s = z - Cell.Z; (haves[Cell.key(x shr s, y shr s)] ?: 0) >= z }
    }

    companion object {
        private const val TAG = "valk"
        const val DEFAULT_LIMIT = 500_000_000L
        private const val TRIM_EVERY = 32_000_000L
        /** Sizes offered in Settings. */
        val LIMITS = listOf(250_000_000L, 500_000_000L, 1_000_000_000L, 2_000_000_000L, 4_000_000_000L)

        fun label(b: Long) = if (b >= 1_000_000_000) "${b / 1_000_000_000} GB" else "${b / 1_000_000} MB"

        @Volatile private var instance: MapCache? = null
        fun get(context: Context): MapCache = instance ?: synchronized(this) {
            instance ?: MapCache(context.applicationContext).also { instance = it }
        }
    }
}
