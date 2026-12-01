package io.github.palatown.valk.data

import android.content.Context
import android.util.Log
import java.io.File

/** valk's own copy of the user's data: a folder tree of GPX files in app storage. */
class Library(val root: File) {
    constructor(context: Context) : this(File(context.filesDir, "library"))

    data class Entry(val path: String, val file: File) {
        val folder get() = path.substringBeforeLast('/', "")
    }

    /** Every .gpx file, with paths relative to [root]. */
    fun files(): List<Entry> {
        if (!root.exists()) return emptyList()
        return root.walkTopDown()
            .filter { it.isFile && it.name.endsWith(".gpx", ignoreCase = true) }
            .map { Entry(it.relativeTo(root).invariantSeparatorsPath, it) }
            .toList()
    }

    fun file(path: String) = File(root, path)
}

/** Keeps the [ValkDb] index in step with the [Library] files. */
class Indexer(private val library: Library, private val db: ValkDb) {

    data class Progress(val scanned: Int, val parsed: Int, val failed: Int)

    suspend fun sync(onProgress: (Progress) -> Unit = {}): Progress {
        val files = library.files()
        val known = db.items().stamps().associateBy { it.path }
        val changed = files.filter { f ->
            known[f.path].let { it == null || it.lastModified != f.file.lastModified() || it.size != f.file.length() }
        }
        val gone = known.keys - files.mapTo(HashSet()) { it.path }
        if (gone.isNotEmpty()) db.items().delete(gone.toList())

        var parsed = 0
        var failed = 0
        var lastTick = 0L
        val batch = ArrayList<Item>()
        for (f in changed) {
            try {
                batch.add(read(f))
                parsed++
            } catch (e: Exception) {
                failed++
                Log.w(TAG, "skipping ${f.path}", e)
            }
            if (batch.size >= 100) { db.items().upsert(batch); batch.clear() }
            val now = System.currentTimeMillis()
            if (now - lastTick > 250) { lastTick = now; onProgress(Progress(files.size, parsed, failed)) }
        }
        if (batch.isNotEmpty()) db.items().upsert(batch)
        return Progress(files.size, parsed, failed)
    }

    private fun read(f: Library.Entry): Item {
        val gpx = f.file.inputStream().buffered().use { Gpx.parse(it) }
        var minLat = 90.0; var minLon = 180.0; var maxLat = -90.0; var maxLon = -180.0
        fun grow(lat: Double, lon: Double) {
            minLat = minOf(minLat, lat); maxLat = maxOf(maxLat, lat)
            minLon = minOf(minLon, lon); maxLon = maxOf(maxLon, lon)
        }
        gpx.lines.forEach { l -> for (i in l.indices step 2) grow(l[i], l[i + 1]) }
        gpx.points.forEach { grow(it[0], it[1]) }
        require(minLat <= maxLat) { "no coordinates" }
        return Item(
            path = f.path, folder = f.folder, fileName = f.file.name,
            name = gpx.name ?: f.file.name.removeSuffix(".gpx"), type = gpx.type, color = gpx.color,
            created = gpx.created, notes = gpx.notes, extra = extraJson(gpx.extra),
            minLat = minLat, minLon = minLon, maxLat = maxLat, maxLon = maxLon,
            geometry = Geometry.encode(gpx.lines, gpx.points),
            distanceM = gpx.stats.distanceM,
            ascentM = gpx.stats.ascentM.takeIf { gpx.stats.hasEle },
            descentM = gpx.stats.descentM.takeIf { gpx.stats.hasEle },
            minEle = gpx.stats.minEle, maxEle = gpx.stats.maxEle,
            startTime = gpx.stats.startTime, endTime = gpx.stats.endTime,
            movingS = gpx.stats.movingS.takeIf { gpx.stats.startTime != null },
            pointCount = gpx.stats.points,
            lastModified = f.file.lastModified(), size = f.file.length(),
        )
    }

    companion object { private const val TAG = "valk.Indexer" }
}
