package com.dirkraft.valk.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Elevation tiles (AWS Terrain Tiles, "terrarium" PNGs, 256 px, zoom 0–15), kept on disk
 * for good once fetched so anything seen once works offline. Decoded tiles are held in a
 * small in-memory cache because contouring reads each tile's neighbors too.
 */
class Dem(private val root: File) {
    /** Heights in meters, row-major, [SIZE] x [SIZE]; null if the tile isn't available. */
    fun heights(z: Int, x: Int, y: Int): FloatArray? {
        val n = 1 shl z
        if (y < 0 || y >= n) return null
        val wx = ((x % n) + n) % n
        val key = "$z/$wx/$y"
        synchronized(memory) { memory[key]?.let { return it } }
        val file = File(root, "$key.png")
        if (!file.exists() && !download(z, wx, y, file)) return null
        val h = decode(file) ?: run { file.delete(); return null }
        synchronized(memory) { memory[key] = h }
        return h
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
                val part = File(file.path + ".part")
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

    companion object {
        const val SIZE = 256
        const val MAX_ZOOM = 15
        private const val URL = "https://s3.amazonaws.com/elevation-tiles-prod/terrarium"
        private const val TAG = "valk"
    }
}
