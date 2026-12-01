package io.github.palatown.valk.data

import android.util.Log
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** The USGS National Map topo tiles (public domain); kept offline in the store's raster table. */
object Usgs {
    const val TILES = "https://basemap.nationalmap.gov/arcgis/rest/services/USGSTopo/MapServer/tile/{z}/{y}/{x}"
    private val TILE = Regex("""https://basemap\.nationalmap\.gov/arcgis/rest/services/USGSTopo/MapServer/tile/(\d+)/(\d+)/(\d+)""")

    fun url(z: Int, x: Int, y: Int) = "https://basemap.nationalmap.gov/arcgis/rest/services/USGSTopo/MapServer/tile/$z/$y/$x"

    /** (z, x, y) of a USGS tile URL, or null. */
    fun parse(url: String): Triple<Int, Int, Int>? = TILE.matchEntire(url)?.destructured?.let { (z, y, x) -> Triple(z.toInt(), x.toInt(), y.toInt()) }

    /** The tile's bytes; empty if USGS has none there (outside the US); null on any other failure. */
    fun fetch(z: Int, x: Int, y: Int): ByteArray? = try {
        val c = URL(url(z, x, y)).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = 20_000
        c.setRequestProperty("User-Agent", AGENT)
        try {
            when (c.responseCode) {
                200 -> c.inputStream.use { it.readBytes() }
                404 -> ByteArray(0)
                else -> { Log.w(OfflineStore.TAG, "usgs $z/$x/$y: HTTP ${c.responseCode}"); null }
            }
        } finally { c.disconnect() }
    } catch (e: Exception) {
        Log.w(OfflineStore.TAG, "usgs $z/$x/$y: ${e.message}"); null
    }

    /** Says who's asking, without anything about the user. */
    private const val AGENT = "valk (open-source outdoor map app; offline areas)"
}

/**
 * Downloads tile layers that come one image per request (elevation and USGS) for the
 * painted cells, a few cells at a time, marking each batch done so a stopped download resumes.
 * Requests run a few at once: enough to be quick, few enough to be a polite client.
 */
class TileLayerFetcher(private val store: OfflineStore, private val dem: Dem) {
    /** Cells needing [layer]: cell -> (from zoom, to zoom). */
    fun pending(layer: OfflineLayer): Map<Int, IntRange> {
        val haves = store.haves(layer)
        val cap = store.cap(layer)
        return store.cells().mapNotNull { (k, wh) ->
            val have = haves[k] ?: 0
            val want = minOf(wh.first, cap)
            if (want > have) k to (have + 1)..want else null
        }.toMap()
    }

    /** Downloads [cells] for [layer]; [onBytes] gets each tile's size as it arrives. False if stopped or a tile failed. */
    fun run(layer: OfflineLayer, cells: Map<Int, IntRange>, onBytes: (Long) -> Unit, cancelled: () -> Boolean): Boolean {
        val pool = Executors.newFixedThreadPool(if (layer == OfflineLayer.USGS) 4 else 8)
        try {
            val ordered = cells.keys.sortedBy { PmTiles.hilbert(Cell.Z, Cell.x(it), Cell.y(it)) }
            for (chunk in ordered.chunked(8)) {
                if (cancelled()) return false
                val tiles = LinkedHashSet<Triple<Int, Int, Int>>()
                for (k in chunk) { val r = cells.getValue(k); tiles.addAll(OfflineLayer.tiles(k, r.first, r.last)) }
                val jobs: List<Future<Boolean>> = tiles.map { (z, x, y) ->
                    pool.submit<Boolean> {
                        if (cancelled()) return@submit false
                        when (layer) {
                            OfflineLayer.DEM -> dem.ensure(z, x, y).also { if (it > 0) onBytes(it) } >= 0
                            OfflineLayer.USGS -> {
                                if (store.hasRaster(layer.id, z, x, y)) true
                                else Usgs.fetch(z, x, y)?.let { store.putRaster(layer.id, z, x, y, it); onBytes(it.size.toLong()); true } ?: false
                            }
                            OfflineLayer.VECTOR -> error("vector tiles come from PMTiles")
                        }
                    }
                }
                val ok = jobs.all { it.get() }
                if (!ok) return false
                store.markHave(layer, chunk)
            }
            return true
        } finally { pool.shutdownNow() }
    }
}

/**
 * Typical tile sizes per layer and zoom, measured from a few tiles where the user is
 * painting, for size estimates of layers that have no index to sum (elevation, USGS).
 */
class TileSizes(private val dem: Dem) {
    private val avg get() = measured

    companion object {
        /** Shared by every estimate in the process (the editor's and the download's), so tiles are sampled once. */
        private val measured = ConcurrentHashMap<String, Long>()
        private val pool = Executors.newFixedThreadPool(3)
    }

    /** Average bytes per tile of [layer] at [z], sampling around [cells]; null if it can't be measured. */
    fun average(layer: OfflineLayer, z: Int, cells: List<Int>): Long? {
        val key = "${layer.id}/$z"
        avg[key]?.let { return it }
        if (cells.isEmpty()) return null
        val sorted = cells.sorted()
        val picks = listOf(sorted.size / 4, sorted.size / 2, sorted.size * 3 / 4).distinct().map { sorted[it] }
        val t0 = System.currentTimeMillis()
        val sizes = picks.map { k ->
            val (x, y) = center(k, z)
            pool.submit<Long?> {
                when (layer) {
                    OfflineLayer.DEM -> dem.size(z, x, y)
                    OfflineLayer.USGS -> Usgs.fetch(z, x, y)?.size?.toLong()
                    OfflineLayer.VECTOR -> null
                }
            }
        }.mapNotNull { it.get() }
        Log.i(OfflineStore.TAG, "sampled $key: ${sizes.size} tiles in ${System.currentTimeMillis() - t0} ms")
        if (sizes.isEmpty()) return null
        return (sizes.sum() / sizes.size).also { avg[key] = it }
    }

    private fun center(k: Int, z: Int): Pair<Int, Int> =
        if (z < Cell.Z) (Cell.x(k) shr (Cell.Z - z)) to (Cell.y(k) shr (Cell.Z - z))
        else { val s = z - Cell.Z; val h = (1 shl s) / 2; ((Cell.x(k) shl s) + h) to ((Cell.y(k) shl s) + h) }

    /**
     * Estimated (total, to download) bytes of [layer] for cells painted to [want], given
     * what's downloaded ([have]). Null if sizes can't be measured.
     */
    fun estimate(layer: OfflineLayer, want: Map<Int, Int>, have: Map<Int, Int>): Pair<Long, Long>? {
        val cells = want.keys.toList()
        var total = 0L; var download = 0L
        val ancestors = HashSet<Triple<Int, Int, Int>>(); val ancestorsNew = HashSet<Triple<Int, Int, Int>>()
        for ((k, w) in want) {
            val h = have[k] ?: 0
            for (z in Cell.Z..w) {
                val a = average(layer, z, cells) ?: return null
                val b = (1L shl (2 * (z - Cell.Z))) * a
                total += b; if (z > h) download += b
            }
            for (z in Cell.MIN_ZOOM until minOf(Cell.Z, w + 1)) {
                val t = Triple(z, Cell.x(k) shr (Cell.Z - z), Cell.y(k) shr (Cell.Z - z))
                ancestors.add(t); if (z > h) ancestorsNew.add(t)
            }
        }
        for (t in ancestors) total += average(layer, t.first, cells) ?: return null
        for (t in ancestorsNew) download += average(layer, t.first, cells) ?: return null
        return total to download
    }
}
