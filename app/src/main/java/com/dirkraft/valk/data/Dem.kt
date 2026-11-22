package com.dirkraft.valk.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.buffer
import okio.source

/**
 * Elevation tiles (AWS Terrain Tiles, "terrarium" PNGs, 256 px, zoom 0–15), kept on disk
 * for good once fetched so anything seen once works offline. Decoded tiles are held in a
 * small in-memory cache because contouring reads each tile's neighbors too.
 *
 * One store for the whole app: contours read it directly, and MapLibre's hillshade gets its
 * tiles from it through [interceptor], so each tile is downloaded once and both work offline.
 * (MapLibre still keeps its own copy in its size-capped ambient cache; it ignores no-store.)
 */
class Dem private constructor(private val root: File) {
    /** Heights in meters, row-major, [SIZE] x [SIZE]; null if the tile isn't available. */
    fun heights(z: Int, x: Int, y: Int): FloatArray? {
        val n = 1 shl z
        if (y < 0 || y >= n) return null
        val wx = ((x % n) + n) % n
        val key = "$z/$wx/$y"
        synchronized(memory) { memory[key]?.let { return it } }
        val file = file(z, wx, y) ?: return null
        val h = decode(file) ?: run { file.delete(); return null }
        synchronized(memory) { memory[key] = h }
        return h
    }

    /** The tile's PNG on disk, downloading it first if needed; null if it can't be had. */
    private fun file(z: Int, x: Int, y: Int): File? {
        val key = "$z/$x/$y"
        val file = File(root, "$key.png")
        if (file.exists()) return file
        // One download per tile, however many map threads want it at once.
        synchronized(locks.computeIfAbsent(key) { Any() }) {
            return if (file.exists() || download(z, x, y, file)) file else null
        }
    }

    /**
     * For MapLibre's HTTP client: answers requests for elevation tiles from this store.
     * A tile that can't be had (offline, never seen) fails like a network error, so MapLibre
     * tries again later.
     */
    fun interceptor() = Interceptor { chain ->
        val req = chain.request()
        val m = TILE.matchEntire(req.url.toString()) ?: return@Interceptor chain.proceed(req)
        val (z, x, y) = m.destructured
        val f = file(z.toInt(), x.toInt(), y.toInt())
            ?: throw java.io.IOException("elevation tile $z/$x/$y unavailable")
        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(f.source().buffer().asResponseBody(PNG, f.length()))
            .build()
    }

    /**
     * Ground elevation in meters at a point: the most detailed stored tile from [z] down that
     * covers it (no download needed if it's been on screen), else [z] downloaded now.
     * Interpolated between the four nearest samples. Null if it can't be had.
     */
    fun elevationAt(lat: Double, lon: Double, z: Int = 13): Double? {
        val mercY = (1 - Math.log(Math.tan(Math.toRadians(lat)) + 1 / Math.cos(Math.toRadians(lat))) / Math.PI) / 2
        fun at(z: Int, h: FloatArray): Double {
            val n = 1 shl z
            val fx = ((lon + 180) / 360 * n % 1) * SIZE - 0.5; val fy = (mercY * n % 1) * SIZE - 0.5
            val x0 = fx.toInt().coerceIn(0, SIZE - 2); val y0 = fy.toInt().coerceIn(0, SIZE - 2)
            val tx = (fx - x0).coerceIn(0.0, 1.0); val ty = (fy - y0).coerceIn(0.0, 1.0)
            fun v(x: Int, y: Int) = h[y * SIZE + x].toDouble()
            return (v(x0, y0) * (1 - tx) + v(x0 + 1, y0) * tx) * (1 - ty) + (v(x0, y0 + 1) * (1 - tx) + v(x0 + 1, y0 + 1) * tx) * ty
        }
        fun tile(z: Int) = Pair(Math.floor((lon + 180) / 360 * (1 shl z)).toInt(), Math.floor(mercY * (1 shl z)).toInt())
        for (zz in z downTo 8) {
            val (x, y) = tile(zz)
            if (File(root, "$zz/$x/$y.png").exists()) return heights(zz, x, y)?.let { at(zz, it) }
        }
        val (x, y) = tile(z)
        return heights(z, x, y)?.let { at(z, it) }
    }

    /**
     * For offline downloads: makes sure tile z/x/y is on the phone. Returns the bytes
     * downloaded (0 if it was already here), or -1 if it couldn't be had.
     */
    fun ensure(z: Int, x: Int, y: Int): Long {
        val f = File(root, "$z/$x/$y.png")
        if (f.exists()) return 0
        return file(z, x, y)?.length() ?: -1
    }

    /** Deletes cell [cell]'s block of tiles at zoom [z] (z at or above the cell zoom). */
    fun deleteBlock(cell: Int, z: Int) {
        val s = z - Cell.Z
        val x0 = Cell.x(cell) shl s; val y0 = Cell.y(cell) shl s; val w = 1 shl s
        for (x in x0 until x0 + w) for (y in y0 until y0 + w) File(root, "$z/$x/$y.png").delete()
        synchronized(memory) { memory.keys.removeAll { it.startsWith("$z/") } }
    }

    /** Size of tile z/x/y: on the phone if it's here, else as the server reports it; null if unknown. */
    fun size(z: Int, x: Int, y: Int): Long? {
        val f = File(root, "$z/$x/$y.png")
        if (f.exists()) return f.length()
        return try {
            val c = URL("$URL/$z/$x/$y.png").openConnection() as HttpURLConnection
            c.requestMethod = "HEAD"; c.connectTimeout = 10_000; c.readTimeout = 10_000
            try { if (c.responseCode == 200) c.contentLengthLong.takeIf { it >= 0 } else null } finally { c.disconnect() }
        } catch (e: Exception) { null }
    }

    /** Bytes of elevation data stored on the phone. */
    fun diskBytes(): Long = root.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    private fun download(z: Int, x: Int, y: Int, file: File): Boolean = try {
        val c = URL("$URL/$z/$x/$y.png").openConnection() as HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = 20_000
        try {
            if (c.responseCode != 200) { Log.w(TAG, "dem $z/$x/$y: HTTP ${c.responseCode}"); false }
            else {
                file.parentFile!!.mkdirs()
                val part = File(file.path + ".${Thread.currentThread().id}.part")
                c.inputStream.use { i -> part.outputStream().use { i.copyTo(it) } }
                part.renameTo(file)
            }
        } finally { c.disconnect() }
    } catch (e: Exception) {
        Log.w(TAG, "dem $z/$x/$y: ${e.message}")
        false
    }

    private fun decode(file: File): FloatArray? {
        val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888; inPremultiplied = false }
        val bmp = BitmapFactory.decodeFile(file.path, opts) ?: return null
        if (bmp.width != SIZE || bmp.height != SIZE) { bmp.recycle(); return null }
        val px = IntArray(SIZE * SIZE)
        bmp.getPixels(px, 0, SIZE, 0, 0, SIZE, SIZE)
        bmp.recycle()
        // Terrarium: meters = R * 256 + G + B / 256 - 32768
        return FloatArray(px.size) { i ->
            val p = px[i]
            ((p shr 16) and 0xFF) * 256f + ((p shr 8) and 0xFF) + (p and 0xFF) / 256f - 32768f
        }
    }

    private val memory = object : LinkedHashMap<String, FloatArray>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FloatArray>) = size > 48
    }

    private val locks = ConcurrentHashMap<String, Any>()

    companion object {
        @Volatile private var instance: Dem? = null
        fun get(context: Context): Dem = instance ?: synchronized(this) {
            instance ?: Dem(File(context.applicationContext.filesDir, "dem")).also { instance = it }
        }

        /** Where MapLibre fetches elevation tiles from; see [interceptor]. */
        const val TILES = "https://s3.amazonaws.com/elevation-tiles-prod/terrarium/{z}/{x}/{y}.png"
        private val TILE = Regex("""https://s3\.amazonaws\.com/elevation-tiles-prod/terrarium/(\d+)/(\d+)/(\d+)\.png""")
        private val PNG = "image/png".toMediaType()
        const val SIZE = 256
        const val MAX_ZOOM = 15
        private const val URL = "https://s3.amazonaws.com/elevation-tiles-prod/terrarium"
        private const val TAG = "valk"
    }
}
