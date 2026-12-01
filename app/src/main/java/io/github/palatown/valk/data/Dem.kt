package io.github.palatown.valk.data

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
import okhttp3.ResponseBody.Companion.toResponseBody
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
class Dem private constructor(private val root: File, private val context: Context) {
    /** Heights in meters, row-major, [SIZE] x [SIZE]; null if the tile isn't available. */
    fun heights(z: Int, x: Int, y: Int): FloatArray? {
        val n = 1 shl z
        if (y < 0 || y >= n) return null
        val wx = ((x % n) + n) % n
        val key = "$z/$wx/$y"
        synchronized(memory) { memory[key]?.let { return it } }
        val file = file(z, wx, y) ?: return if (online()) null else stretched(z, wx, y)
        val h = decode(file) ?: run { file.delete(); return null }
        synchronized(memory) { memory[key] = h }
        return h
    }

    /** The tile's PNG on disk, downloading it first if needed; null if it can't be had. */
    private fun file(z: Int, x: Int, y: Int): File? {
        val key = "$z/$x/$y"
        val file = File(root, "$key.png")
        if (file.exists()) { touch(key, file); return file }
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
        if (f != null) return@Interceptor Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(f.source().buffer().asResponseBody(PNG, f.length()))
            .build()
        // Can't be had (offline, past the downloaded zoom): enlarge what's here, briefly, so the
        // real tile is asked for again once there's a connection.
        val h = (if (online()) null else stretched(z.toInt(), x.toInt(), y.toInt())) ?: throw java.io.IOException("elevation tile $z/$x/$y unavailable")
        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .header("Cache-Control", "max-age=60")
            .body(encode(h).toResponseBody(PNG))
            .build()
    }

    /**
     * Whether there's a connection: then a failed tile is worth asking for again (MapLibre
     * retries, contours try on the next pass) rather than standing in an enlarged one for good.
     */
    private fun online(): Boolean {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    /** z/x/y from the most detailed stored tile above it, for when the tile itself can't be had; null if none is here. */
    private fun stretched(z: Int, x: Int, y: Int): FloatArray? {
        for (from in z - 1 downTo maxOf(0, z - 6)) {
            val d = z - from
            if (File(root, "$from/${x shr d}/${y shr d}.png").exists()) return enlarged(z, x, y, from)
        }
        return null
    }

    /**
     * Heights for z/x/y made from its ancestor tile at zoom [from] (fetched if need be),
     * interpolated up: what the map looks like with elevation only to [from]. Null if unavailable.
     */
    fun enlarged(z: Int, x: Int, y: Int, from: Int): FloatArray? {
        if (from >= z) return heights(z, x, y)
        val n = 1 shl z
        if (y < 0 || y >= n) return null
        val wx = ((x % n) + n) % n
        val key = "$from>$z/$wx/$y"
        synchronized(memory) { memory[key]?.let { return it } }
        val d = z - from
        val src = heights(from, wx shr d, y shr d) ?: return null
        val scale = (1 shl d).toFloat()
        val ox = (wx - ((wx shr d) shl d)) * SIZE / scale; val oy = (y - ((y shr d) shl d)) * SIZE / scale
        val out = FloatArray(SIZE * SIZE)
        for (j in 0 until SIZE) {
            val sy = (oy + (j + 0.5f) / scale - 0.5f).coerceIn(0f, SIZE - 1f)
            val y0 = sy.toInt().coerceAtMost(SIZE - 2); val ty = sy - y0
            for (i in 0 until SIZE) {
                val sx = (ox + (i + 0.5f) / scale - 0.5f).coerceIn(0f, SIZE - 1f)
                val x0 = sx.toInt().coerceAtMost(SIZE - 2); val tx = sx - x0
                val a = src[y0 * SIZE + x0] * (1 - tx) + src[y0 * SIZE + x0 + 1] * tx
                val b = src[(y0 + 1) * SIZE + x0] * (1 - tx) + src[(y0 + 1) * SIZE + x0 + 1] * tx
                out[j * SIZE + i] = a * (1 - ty) + b * ty
            }
        }
        synchronized(memory) { memory[key] = out }
        return out
    }

    /** Heights back to a terrarium PNG, for MapLibre's hillshade. */
    private fun encode(h: FloatArray): ByteArray {
        val px = IntArray(h.size) { i ->
            val v = (h[i] + 32768f).coerceIn(0f, 65535.99f)
            val whole = v.toInt()
            (0xFF shl 24) or ((whole shr 8) shl 16) or ((whole and 0xFF) shl 8) or ((v - whole) * 256).toInt().coerceIn(0, 255)
        }
        val bmp = Bitmap.createBitmap(px, SIZE, SIZE, Bitmap.Config.ARGB_8888)
        return java.io.ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it); bmp.recycle() }.toByteArray()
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

    /** Called with the bytes of each tile downloaded, so the cache can trim as browsing adds up. */
    @Volatile var onGrow: ((Long) -> Unit)? = null

    /** A stored tile, for the cache: its age is when it was last used. */
    class Tile(val z: Int, val x: Int, val y: Int, val size: Long, val time: Long)

    /** Every tile on the phone. */
    fun tiles(): Sequence<Tile> = (root.listFiles() ?: emptyArray()).asSequence().flatMap { zd ->
        val z = zd.name.toIntOrNull() ?: return@flatMap emptySequence()
        (zd.listFiles() ?: emptyArray()).asSequence().flatMap { xd ->
            val x = xd.name.toIntOrNull() ?: return@flatMap emptySequence()
            (xd.listFiles() ?: emptyArray()).asSequence().mapNotNull { f ->
                val y = f.name.removeSuffix(".png").toIntOrNull() ?: return@mapNotNull null
                Tile(z, x, y, f.length(), f.lastModified())
            }
        }
    }

    fun delete(z: Int, x: Int, y: Int) {
        File(root, "$z/$x/$y.png").delete()
        synchronized(memory) { memory.remove("$z/$x/$y") }
    }

    /** Marks a tile used now (once per run is enough to keep it off the cache's oldest end). */
    private fun touch(key: String, file: File) {
        if (touched.add(key)) file.setLastModified(System.currentTimeMillis())
    }
    private val touched = java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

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


    private fun download(z: Int, x: Int, y: Int, file: File): Boolean = try {
        val c = URL("$URL/$z/$x/$y.png").openConnection() as HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = 20_000
        try {
            if (c.responseCode != 200) { Log.w(TAG, "dem $z/$x/$y: HTTP ${c.responseCode}"); false }
            else {
                file.parentFile!!.mkdirs()
                val part = File(file.path + ".${Thread.currentThread().id}.part")
                c.inputStream.use { i -> part.outputStream().use { i.copyTo(it) } }
                touched.add("$z/$x/$y")
                part.renameTo(file).also { if (it) onGrow?.invoke(file.length()) }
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
            instance ?: Dem(File(context.applicationContext.filesDir, "dem"), context.applicationContext).also { instance = it }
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
