package io.github.palatown.valk.data

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import java.io.File
import kotlin.math.max
import kotlin.math.min

/**
 * Offline base map areas. The user paints [Cell]s, each with the most detailed zoom wanted
 * there (7..15); zooms 0..6 come with the app for the whole world. Tiles live in one MBTiles
 * database the map reads directly, so adding and removing areas is just inserts and deletes.
 */
object Cell {
    /** Cells are zoom-11 tiles: about 13 x 20 km in Washington. */
    const val Z = 11
    const val MIN_ZOOM = 7
    const val MAX_ZOOM = 15
    private const val N = 1 shl Z

    fun key(x: Int, y: Int) = x * N + y
    fun x(key: Int) = key / N
    fun y(key: Int) = key % N

    /** Every tile range (by PMTiles id) a cell painted at [zoom] needs, beyond the shared low zooms. */
    fun ranges(key: Int, from: Int, to: Int): List<LongRange> = (max(from, Z)..to).map { z ->
        PmTiles.descendants(Z, x(key), y(key), z)
    }

    /** The cell's ancestor tiles at zooms [MIN_ZOOM]..min(zoom, Z - 1), as PMTiles ids. */
    fun ancestors(key: Int, zoom: Int): List<Long> = (MIN_ZOOM..min(zoom, Z - 1)).map { z ->
        val s = Z - z
        PmTiles.zxyToId(z, x(key) shr s, y(key) shr s)
    }
}

/**
 * What can be kept offline for the painted areas, all at the cell's painted zoom. [column] is
 * the cells-table column holding the zoom downloaded so far.
 */
enum class OfflineLayer(val id: String, val column: String) {
    VECTOR("vector", "have"),
    USGS("usgs", "usgs"),
    DEM("dem", "dem");

    companion object {
        fun of(id: String) = entries.firstOrNull { it.id == id }

        /** One cell's tiles (z, x, y) at zooms [from]..[to]: its ancestors below the cell zoom, its whole block above. */
        fun tiles(key: Int, from: Int, to: Int): List<Triple<Int, Int, Int>> = buildList {
            for (z in maxOf(from, Cell.MIN_ZOOM)..to) {
                if (z < Cell.Z) { val sh = Cell.Z - z; add(Triple(z, Cell.x(key) shr sh, Cell.y(key) shr sh)) }
                else {
                    val sh = z - Cell.Z; val w = 1 shl sh
                    val x0 = Cell.x(key) shl sh; val y0 = Cell.y(key) shl sh
                    for (dx in 0 until w) for (dy in 0 until w) add(Triple(z, x0 + dx, y0 + dy))
                }
            }
        }
    }
}

/**
 * The MBTiles file plus which cells are wanted and which are downloaded. One per process
 * ([get]): the map reads tiles through [interceptor], never opening the file itself, because
 * MapLibre carries its own SQLite and two SQLites on one file in one process break each other's locks.
 */
class OfflineStore private constructor(val file: File) {
    val db: SQLiteDatabase

    init {
        file.parentFile!!.mkdirs()
        db = SQLiteDatabase.openOrCreateDatabase(file, null)
        db.enableWriteAheadLogging() // the map reads while downloads write
        db.execSQL("CREATE TABLE IF NOT EXISTS metadata (name TEXT PRIMARY KEY, value TEXT)")
        db.execSQL("CREATE TABLE IF NOT EXISTS images (tile_id INTEGER PRIMARY KEY, tile_data BLOB)")
        db.execSQL("CREATE TABLE IF NOT EXISTS map (zoom_level INTEGER, tile_column INTEGER, tile_row INTEGER, tile_id INTEGER, PRIMARY KEY (zoom_level, tile_column, tile_row)) WITHOUT ROWID")
        db.execSQL("CREATE VIEW IF NOT EXISTS tiles AS SELECT map.zoom_level AS zoom_level, map.tile_column AS tile_column, map.tile_row AS tile_row, images.tile_data AS tile_data FROM map JOIN images ON images.tile_id = map.tile_id")
        db.execSQL("CREATE TABLE IF NOT EXISTS cells (cell INTEGER PRIMARY KEY, want INTEGER NOT NULL, have INTEGER NOT NULL)")
        for (l in OfflineLayer.entries) if (l != OfflineLayer.VECTOR) try {
            db.execSQL("ALTER TABLE cells ADD COLUMN ${l.column} INTEGER NOT NULL DEFAULT 0")
        } catch (e: android.database.SQLException) { /* already there */ }
        // Image tiles of raster maps (USGS). An empty blob marks a tile the server doesn't have.
        db.execSQL("CREATE TABLE IF NOT EXISTS raster (src TEXT, z INTEGER, x INTEGER, y INTEGER, data BLOB, PRIMARY KEY (src, z, x, y)) WITHOUT ROWID")
        // When each was last used, for the cache (tiles no area needs any more stay until it's full).
        try { db.execSQL("ALTER TABLE raster ADD COLUMN used INTEGER NOT NULL DEFAULT 0") } catch (e: android.database.SQLException) { /* already there */ }
        for ((k, v) in listOf("name" to "valk offline", "format" to "pbf", "minzoom" to "${Cell.MIN_ZOOM}", "maxzoom" to "${Cell.MAX_ZOOM}",
            "bounds" to "-180,-85.0511,180,85.0511", "attribution" to "© OpenStreetMap contributors, Protomaps")) {
            db.execSQL("INSERT OR IGNORE INTO metadata (name, value) VALUES (?, ?)", arrayOf(k, v))
        }
    }

    fun meta(name: String): String? = db.rawQuery("SELECT value FROM metadata WHERE name = ?", arrayOf(name)).use { c ->
        if (c.moveToFirst()) c.getString(0) else null
    }

    fun setMeta(name: String, value: String) = db.execSQL("INSERT OR REPLACE INTO metadata (name, value) VALUES (?, ?)", arrayOf(name, value))

    /** cell -> (want, have) */
    fun cells(): Map<Int, Pair<Int, Int>> = db.rawQuery("SELECT cell, want, have FROM cells", null).use { c ->
        buildMap { while (c.moveToNext()) put(c.getInt(0), c.getInt(1) to c.getInt(2)) }
    }

    /** Replaces the wanted areas; downloaded state is kept for cells still wanted (and for removals until [applyRemovals]). */
    fun setWanted(want: Map<Int, Int>) {
        db.beginTransaction()
        try {
            db.execSQL("UPDATE cells SET want = 0")
            val cv = ContentValues()
            for ((k, z) in want) {
                cv.clear(); cv.put("cell", k); cv.put("want", z); cv.put("have", 0)
                db.insertWithOnConflict("cells", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
                db.execSQL("UPDATE cells SET want = ? WHERE cell = ?", arrayOf(z, k))
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    /** Which layers are kept offline (OpenStreetMap unless changed). */
    fun layers(): Set<OfflineLayer> =
        (meta("layers") ?: OfflineLayer.VECTOR.id).split(",").mapNotNull { OfflineLayer.of(it) }.toSet()

    fun setLayers(on: Set<OfflineLayer>) = setMeta("layers", on.joinToString(",") { it.id })

    /** cell -> zoom downloaded so far for [layer]. */
    fun haves(layer: OfflineLayer): Map<Int, Int> = db.rawQuery("SELECT cell, ${layer.column} FROM cells", null).use { c ->
        buildMap { while (c.moveToNext()) put(c.getInt(0), c.getInt(1)) }
    }

    fun markHave(layer: OfflineLayer, cells: Collection<Int>) {
        val cap = cap(layer)
        for (k in cells) db.execSQL("UPDATE cells SET ${layer.column} = MIN(want, ?) WHERE cell = ?", arrayOf(cap, k))
    }

    /** Most detailed elevation zoom kept offline, whatever the areas are painted at (elevation is the big one). */
    fun demMax(): Int = meta("dem_max")?.toIntOrNull() ?: Dem.MAX_ZOOM

    fun setDemMax(z: Int) = setMeta("dem_max", "$z")

    /** The highest zoom [layer] is kept to, painted areas aside. */
    fun cap(layer: OfflineLayer): Int = if (layer == OfflineLayer.DEM) demMax() else Cell.MAX_ZOOM

    /** Painted zooms as [layer] keeps them. */
    fun capped(layer: OfflineLayer, want: Map<Int, Int>): Map<Int, Int> { val c = cap(layer); return want.mapValues { minOf(it.value, c) } }

    /**
     * Deletes what's no longer wanted, for every layer: zooms above each cell's want (all of
     * it for unchecked layers), and low-zoom tiles no remaining cell needs. Elevation tiles
     * live in their own store, [dem].
     */
    fun applyRemovals(dem: Dem) {
        val on = layers()
        val want = cells().mapValues { it.value.first }
        val haves = OfflineLayer.entries.associateWith { haves(it) }
        // The orphaned-image sweep reads the whole store: only worth it when vector tiles went.
        var vectorRemoved = false
        db.beginTransaction()
        try {
            for ((k, w) in want) for (l in OfflineLayer.entries) {
                val target = if (l in on) minOf(w, cap(l)) else 0
                val have = haves.getValue(l)[k] ?: 0
                if (have <= target) continue
                // Elevation and USGS tiles stay as cache (see MapCache), going when it needs room.
                if (l == OfflineLayer.VECTOR) for (z in max(target + 1, Cell.Z)..have) { deleteDescendants(k, z); vectorRemoved = true }
                db.execSQL("UPDATE cells SET ${l.column} = ? WHERE cell = ?", arrayOf(target, k))
            }
            db.execSQL("DELETE FROM cells WHERE want = 0 AND " + OfflineLayer.entries.joinToString(" AND ") { "${it.column} = 0" })
            // Low zooms are shared between cells: keep those a wanted cell still needs.
            val needed = HashSet<Long>()
            for ((k, w) in want) if (w > 0) needed.addAll(Cell.ancestors(k, w))
            val vectorNeeded = if (OfflineLayer.VECTOR in on) needed else emptySet()
            for (z in Cell.MIN_ZOOM until Cell.Z) {
                val n = 1 shl z
                db.rawQuery("SELECT tile_column, tile_row FROM map WHERE zoom_level = ?", arrayOf("$z")).use { c ->
                    val gone = ArrayList<Pair<Int, Int>>()
                    while (c.moveToNext()) {
                        val x = c.getInt(0); val y = n - 1 - c.getInt(1)
                        if (PmTiles.zxyToId(z, x, y) !in vectorNeeded) gone.add(x to c.getInt(1))
                    }
                    for ((x, row) in gone) db.execSQL("DELETE FROM map WHERE zoom_level = ? AND tile_column = ? AND tile_row = ?", arrayOf(z, x, row))
                    if (gone.isNotEmpty()) vectorRemoved = true
                }
            }
            if (vectorRemoved) db.execSQL("DELETE FROM images WHERE tile_id NOT IN (SELECT DISTINCT tile_id FROM map)")
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    /** A raster tile row, for the cache. */
    class RasterEntry(val z: Int, val x: Int, val y: Int, val size: Long, val time: Long)

    fun rasterEntries(src: String): List<RasterEntry> =
        db.rawQuery("SELECT z, x, y, length(data), used FROM raster WHERE src = ?", arrayOf(src)).use { c ->
            buildList { while (c.moveToNext()) add(RasterEntry(c.getInt(0), c.getInt(1), c.getInt(2), c.getLong(3), c.getLong(4))) }
        }

    fun deleteRasters(src: String, tiles: List<Triple<Int, Int, Int>>) {
        if (tiles.isEmpty()) return
        db.beginTransaction()
        try {
            for ((z, x, y) in tiles) db.execSQL("DELETE FROM raster WHERE src = ? AND z = ? AND x = ? AND y = ?", arrayOf(src, z, x, y))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    /** Marks a raster tile used now; once per run per tile is enough. */
    fun touchRaster(src: String, z: Int, x: Int, y: Int) {
        if (touched.add("$src/$z/$x/$y")) db.execSQL("UPDATE raster SET used = ? WHERE src = ? AND z = ? AND x = ? AND y = ?",
            arrayOf<Any>(System.currentTimeMillis(), src, z, x, y))
    }
    private val touched = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())

    fun hasRaster(src: String, z: Int, x: Int, y: Int): Boolean =
        db.rawQuery("SELECT 1 FROM raster WHERE src = ? AND z = ? AND x = ? AND y = ?", arrayOf(src, "$z", "$x", "$y")).use { it.moveToFirst() }

    fun putRaster(src: String, z: Int, x: Int, y: Int, data: ByteArray) =
        db.execSQL("INSERT OR REPLACE INTO raster (src, z, x, y, data, used) VALUES (?, ?, ?, ?, ?, ?)", arrayOf<Any>(src, z, x, y, data, System.currentTimeMillis()))

    /** A stored raster tile's bytes; null if not stored or the server had none. */
    fun raster(src: String, z: Int, x: Int, y: Int): ByteArray? =
        db.rawQuery("SELECT data FROM raster WHERE src = ? AND z = ? AND x = ? AND y = ?", arrayOf(src, "$z", "$x", "$y")).use { c ->
            if (c.moveToFirst()) c.getBlob(0)?.takeIf { it.isNotEmpty() } else null
        }

    /** Removes cell [k]'s tiles at zoom [z] (its whole block of descendants, or itself at the cell zoom). */
    private fun deleteDescendants(k: Int, z: Int) {
        val s = z - Cell.Z
        val x0 = Cell.x(k) shl s; val y0 = Cell.y(k) shl s; val w = 1 shl s
        val n = 1 shl z
        // MBTiles rows count from the bottom (TMS).
        db.execSQL("DELETE FROM map WHERE zoom_level = ? AND tile_column BETWEEN ? AND ? AND tile_row BETWEEN ? AND ?",
            arrayOf(z, x0, x0 + w - 1, n - (y0 + w), n - 1 - y0))
    }

    /** Ancestor tiles (zooms 7..10) already stored. */
    fun storedAncestors(): Set<Long> {
        val out = HashSet<Long>()
        for (z in Cell.MIN_ZOOM until Cell.Z) {
            val n = 1 shl z
            db.rawQuery("SELECT tile_column, tile_row FROM map WHERE zoom_level = ?", arrayOf("$z")).use { c ->
                while (c.moveToNext()) out.add(PmTiles.zxyToId(z, c.getInt(0), n - 1 - c.getInt(1)))
            }
        }
        return out
    }

    /**
     * Stores the tiles in [entries] (with [data] holding each entry's bytes), limited to ids in
     * [want]. Entries with a run share one image row: big runs are open ocean or empty land.
     */
    fun put(entries: List<PmTiles.Entry>, data: List<ByteArray>, want: LongRange) {
        val img = db.compileStatement("INSERT INTO images (tile_data) VALUES (?)")
        val map = db.compileStatement("INSERT OR REPLACE INTO map (zoom_level, tile_column, tile_row, tile_id) VALUES (?, ?, ?, ?)")
        for ((i, e) in entries.withIndex()) {
            img.bindBlob(1, data[i])
            val imageId = img.executeInsert()
            val first = max(e.tileId, want.first); val last = min(e.tileId + e.runLength - 1, want.last)
            var id = first
            while (id <= last) {
                val (z, x, y) = PmTiles.idToZxy(id)
                map.bindLong(1, z.toLong()); map.bindLong(2, x.toLong()); map.bindLong(3, ((1L shl z) - 1 - y))
                map.bindLong(4, imageId)
                map.executeInsert()
                id++
            }
        }
    }

    fun markHave(cells: Collection<Int>) = markHave(OfflineLayer.VECTOR, cells)

    fun bytesOnDisk(): Long = file.length() + File(file.path + "-wal").length()

    /** One tile's bytes (gzipped vector tile), or null if it isn't stored. */
    fun tile(z: Int, x: Int, y: Int): ByteArray? = db.rawQuery(
        "SELECT images.tile_data FROM map JOIN images ON images.tile_id = map.tile_id WHERE zoom_level = ? AND tile_column = ? AND tile_row = ?",
        arrayOf("$z", "$x", "${(1 shl z) - 1 - y}"),
    ).use { c -> if (c.moveToFirst()) c.getBlob(0) else null }

    companion object {
        const val TAG = "valk.offline"
        /** Where the map asks for offline tiles; [interceptor] answers from the store. */
        const val HOST = "valk-offline.invalid"

        @Volatile private var instance: OfflineStore? = null
        fun get(context: android.content.Context): OfflineStore = instance ?: synchronized(this) {
            instance ?: OfflineStore(File(context.applicationContext.filesDir, "maps/offline.mbtiles")).also { instance = it }
        }

        /** Serves https://valk-offline.invalid/z/x/y from the store; 204 (empty) where nothing's stored. */
        fun interceptor(context: android.content.Context) = okhttp3.Interceptor { chain ->
            val req = chain.request()
            Usgs.parse(req.url.toString())?.let { (z, x, y) ->
                val t = try { get(context).run { raster(OfflineLayer.USGS.id, z, x, y)?.also { touchRaster(OfflineLayer.USGS.id, z, x, y) } } } catch (e: Exception) { null }
                return@Interceptor if (t == null) chain.proceed(req)
                else okhttp3.Response.Builder().request(req).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
                    .body(okhttp3.ResponseBody.Companion.run { t.toResponseBody(null) }).build()
            }
            // With a tile server the map asks it directly; offline tiles still come from the phone.
            val stream = TileServer.matches(req.url)
            if (req.url.host != HOST && !stream) return@Interceptor chain.proceed(req)
            val p = req.url.pathSegments.takeLast(3).map { it.substringBefore('.') }
            // Stored gzipped, as Protomaps serves them; over HTTP MapLibre expects them unzipped.
            val data = try {
                get(context).tile(p[0].toInt(), p[1].toInt(), p[2].toInt())?.let { t ->
                    if (t.size > 2 && t[0] == 0x1f.toByte() && t[1] == 0x8b.toByte()) java.util.zip.GZIPInputStream(t.inputStream()).use { it.readBytes() } else t
                }
            } catch (e: Exception) { null }
            // Not stored: stream it (the version is only for MapLibre's cache, the server doesn't need it).
            if (data == null && stream) return@Interceptor chain.proceed(
                req.newBuilder().url(req.url.newBuilder().removeAllQueryParameters("v").build()).build())
            val b = okhttp3.Response.Builder().request(req).protocol(okhttp3.Protocol.HTTP_1_1)
            if (data == null) b.code(204).message("No Content").body(okhttp3.ResponseBody.Companion.run { ByteArray(0).toResponseBody(null) }).build()
            else b.code(200).message("OK").body(okhttp3.ResponseBody.Companion.run { data.toResponseBody(null) }).build()
        }
    }
}

/** What saving the painted areas will fetch: id ranges with the cells each finishes. */
class OfflinePlan(val batches: List<Batch>) {
    class Batch(val ranges: List<LongRange>, val cells: List<Int>)

    companion object {
        /** Fetch everything wanted but not stored. Cells go in curve order so neighbors share requests. */
        fun of(store: OfflineStore, batchCells: Int = 48): OfflinePlan {
            if (OfflineLayer.VECTOR !in store.layers()) return OfflinePlan(emptyList())
            val cells = store.cells().filter { (_, wh) -> wh.first > wh.second }
            val haveAnc = store.storedAncestors()
            val ancestors = HashSet<Long>()
            for ((k, wh) in cells) ancestors.addAll(Cell.ancestors(k, wh.first))
            ancestors.removeAll(haveAnc)
            val ordered = cells.keys.sortedBy { PmTiles.hilbert(Cell.Z, Cell.x(it), Cell.y(it)) }
            val batches = ArrayList<Batch>()
            if (ancestors.isNotEmpty()) batches.add(Batch(merge(ancestors.map { it..it }), emptyList()))
            for (chunk in ordered.chunked(batchCells)) {
                val rs = chunk.flatMap { k -> val (want, have) = cells.getValue(k); Cell.ranges(k, have + 1, want) }
                batches.add(Batch(merge(rs), chunk))
            }
            return OfflinePlan(batches)
        }

        fun merge(rs: List<LongRange>): List<LongRange> {
            val out = ArrayList<LongRange>()
            for (r in rs.sortedBy { it.first }) {
                val last = out.lastOrNull()
                if (last != null && r.first <= last.last + 1) out[out.size - 1] = last.first..max(last.last, r.last)
                else out.add(r)
            }
            return out
        }
    }
}

/** Fetches a plan's tiles from an archive into the store, a batch at a time (so it resumes per batch). */
class OfflineFetcher(private val archive: PmTiles.Archive, private val source: PmTiles.Source, private val store: OfflineStore) {
    /** Bytes the plan will download. */
    fun size(plan: OfflinePlan): Long = plan.batches.sumOf { b -> b.ranges.sumOf { r -> archive.entries(r.first, r.last + 1).sumOf { it.length.toLong() } } }

    fun run(plan: OfflinePlan, onProgress: (Long) -> Unit, cancelled: () -> Boolean) {
        var done = 0L
        for (b in plan.batches) {
            if (cancelled()) return
            val fetched = ArrayList<Triple<LongRange, List<PmTiles.Entry>, List<ByteArray>>>()
            for (r in b.ranges) {
                val es = archive.entries(r.first, r.last + 1)
                val bytes = fetch(es)
                fetched.add(Triple(r, es, bytes))
                done += es.sumOf { it.length.toLong() }
                onProgress(done)
                if (cancelled()) return
            }
            store.db.beginTransaction()
            try {
                for ((r, es, bytes) in fetched) store.put(es, bytes, r)
                store.markHave(b.cells)
                store.db.setTransactionSuccessful()
            } finally { store.db.endTransaction() }
        }
    }

    /** Reads entries' bytes in as few requests as possible: neighbors in the file go together. */
    private fun fetch(es: List<PmTiles.Entry>): List<ByteArray> {
        val out = arrayOfNulls<ByteArray>(es.size)
        val order = es.indices.sortedBy { es[it].offset }
        var i = 0
        while (i < order.size) {
            val start = es[order[i]].offset
            var end = start + es[order[i]].length
            var j = i + 1
            while (j < order.size) {
                val e = es[order[j]]
                if (e.offset > end + GAP || e.offset + e.length - start > MAX_REQUEST) break
                end = max(end, e.offset + e.length); j++
            }
            val buf = source.read(start, (end - start).toInt())
            for (k in i until j) {
                val e = es[order[k]]
                val o = (e.offset - start).toInt()
                out[order[k]] = buf.copyOfRange(o, o + e.length)
            }
            i = j
        }
        return out.map { it!! }
    }

    companion object {
        /** Read across gaps up to this size rather than make another request. */
        private const val GAP = 64 * 1024
        private const val MAX_REQUEST = 8 * 1024 * 1024
    }
}

/** Protomaps' daily world builds: https://build.protomaps.com/YYYYMMDD.pmtiles, kept about a week. */
object ProtomapsBuilds {
    private const val BASE = "https://build.protomaps.com"

    fun url(date: String) = "$BASE/$date.pmtiles"

    /** The newest build there is, checking back from today. */
    fun latest(): String {
        val today = java.time.LocalDate.now(java.time.ZoneOffset.UTC)
        for (d in 0..8) {
            val date = today.minusDays(d.toLong()).format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE)
            val c = java.net.URL(url(date)).openConnection() as java.net.HttpURLConnection
            c.requestMethod = "HEAD"; c.connectTimeout = 10_000; c.readTimeout = 10_000
            try { if (c.responseCode == 200) return date } catch (e: Exception) { Log.w(OfflineStore.TAG, "build $date: ${e.message}") } finally { c.disconnect() }
        }
        error("no Protomaps build found")
    }
}
