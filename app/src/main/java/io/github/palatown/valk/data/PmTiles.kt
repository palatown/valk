package io.github.palatown.valk.data

import java.io.ByteArrayInputStream
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream

/**
 * Reading PMTiles v3 archives (https://github.com/protomaps/PMTiles/blob/main/spec/v3/spec.md):
 * one file of tiles plus an index of where each sits, so a region can be cut from a big
 * archive by reading its index and then just the byte ranges of the tiles wanted.
 */
object PmTiles {
    /** Tile id: tiles of all lower zooms first, then this zoom's tiles along a Hilbert curve. */
    fun zxyToId(z: Int, x: Int, y: Int): Long = base(z) + hilbert(z, x, y)

    /** Ids of the tiles before zoom [z]: (4^z - 1) / 3. */
    fun base(z: Int): Long = ((1L shl (2 * z)) - 1) / 3

    /** Position of (x, y) along zoom [z]'s Hilbert curve. Same steps as the reference implementation. */
    fun hilbert(z: Int, x: Int, y: Int): Long {
        var tx = x.toLong(); var ty = y.toLong()
        var d = 0L
        var s = (1L shl z) / 2
        while (s > 0) {
            val rx = if (tx and s > 0) 1L else 0L
            val ry = if (ty and s > 0) 1L else 0L
            d += s * s * ((3 * rx) xor ry)
            if (ry == 0L) {
                if (rx == 1L) { tx = s - 1 - tx; ty = s - 1 - ty }
                val t = tx; tx = ty; ty = t
            }
            s /= 2
        }
        return d
    }

    /** Inverse of [zxyToId]. */
    fun idToZxy(id: Long): Triple<Int, Int, Int> {
        var z = 0
        while (base(z + 1) <= id) z++
        val n = 1L shl z
        var t = id - base(z)
        var x = 0L; var y = 0L
        var s = 1L
        while (s < n) {
            val rx = (t / 2) and 1
            val ry = (t xor rx) and 1
            if (ry == 0L) {
                if (rx == 1L) { x = s - 1 - x; y = s - 1 - y }
                val tmp = x; x = y; y = tmp
            }
            x += s * rx; y += s * ry
            t /= 4; s *= 2
        }
        return Triple(z, x.toInt(), y.toInt())
    }

    /**
     * The ids of tile (z, x, y)'s descendants at zoom [dz] levels down: on a Hilbert curve a
     * tile's descendants are one unbroken run, so this is a range [first, first + 4^dz).
     */
    fun descendants(z: Int, x: Int, y: Int, toZoom: Int): LongRange {
        val dz = toZoom - z
        val first = base(toZoom) + (hilbert(z, x, y) shl (2 * dz))
        return first until first + (1L shl (2 * dz))
    }

    class Header(
        val rootOffset: Long, val rootLength: Long,
        val leafOffset: Long, val tileDataOffset: Long,
        val internalCompression: Int, val tileCompression: Int,
        val minZoom: Int, val maxZoom: Int,
    )

    /** An index entry: [runLength] tiles from [tileId] share one blob; runLength 0 points at a leaf directory. */
    class Entry(val tileId: Long, val offset: Long, val length: Int, val runLength: Int)

    fun parseHeader(b: ByteArray): Header {
        require(b.size >= 127 && String(b, 0, 7) == "PMTiles" && b[7].toInt() == 3) { "not a PMTiles v3 archive" }
        val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        return Header(
            rootOffset = bb.getLong(8), rootLength = bb.getLong(16),
            leafOffset = bb.getLong(40), tileDataOffset = bb.getLong(56),
            internalCompression = b[97].toInt(), tileCompression = b[98].toInt(),
            minZoom = b[100].toInt() and 0xFF, maxZoom = b[101].toInt() and 0xFF,
        )
    }

    fun parseDirectory(raw: ByteArray, compression: Int): List<Entry> {
        val bytes = when (compression) {
            1 -> raw
            2 -> GZIPInputStream(ByteArrayInputStream(raw)).use { it.readBytes() }
            else -> error("directory compression $compression not supported")
        }
        var pos = 0
        fun varint(): Long {
            var v = 0L; var shift = 0
            while (true) {
                val b = bytes[pos++].toInt() and 0xFF
                v = v or ((b and 0x7F).toLong() shl shift)
                if (b < 0x80) return v
                shift += 7
            }
        }
        val n = varint().toInt()
        val ids = LongArray(n); val runs = IntArray(n); val lens = IntArray(n); val offs = LongArray(n)
        var last = 0L
        for (i in 0 until n) { last += varint(); ids[i] = last }
        for (i in 0 until n) runs[i] = varint().toInt()
        for (i in 0 until n) lens[i] = varint().toInt()
        for (i in 0 until n) {
            val v = varint()
            offs[i] = if (v == 0L && i > 0) offs[i - 1] + lens[i - 1] else v - 1
        }
        return List(n) { Entry(ids[it], offs[it], lens[it], runs[it]) }
    }

    /** Byte-range access to an archive: a local file or a URL. */
    interface Source {
        fun read(offset: Long, length: Int): ByteArray
    }

    class FileSource(file: File) : Source {
        private val raf = RandomAccessFile(file, "r")
        @Synchronized override fun read(offset: Long, length: Int): ByteArray {
            val b = ByteArray(length); raf.seek(offset); raf.readFully(b); return b
        }
    }

    class HttpSource(private val url: String) : Source {
        override fun read(offset: Long, length: Int): ByteArray {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 15_000; c.readTimeout = 60_000
            c.setRequestProperty("Range", "bytes=$offset-${offset + length - 1}")
            try {
                check(c.responseCode == 206) { "HTTP ${c.responseCode} for a byte range" }
                val b = c.inputStream.use { it.readBytes() }
                check(b.size == length) { "got ${b.size} of $length bytes" }
                return b
            } finally { c.disconnect() }
        }
    }

    /**
     * An archive's index, read as needed. Leaf directories are kept in [cacheDir] (if given)
     * since a big archive's index is many MB and the same leaves get asked about repeatedly.
     */
    class Archive(private val source: Source, private val cacheDir: File? = null) {
        val header: Header
        private val root: List<Entry>
        private val leaves = object : LinkedHashMap<Long, List<Entry>>(64, 0.75f, true) {
            override fun removeEldestEntry(e: MutableMap.MutableEntry<Long, List<Entry>>) = size > 64
        }

        init {
            val start = cached("header") ?: source.read(0, 16384).also { save("header", it) }
            header = parseHeader(start)
            val rootRaw = if (header.rootOffset + header.rootLength <= start.size)
                start.copyOfRange(header.rootOffset.toInt(), (header.rootOffset + header.rootLength).toInt())
            else source.read(header.rootOffset, header.rootLength.toInt())
            root = parseDirectory(rootRaw, header.internalCompression)
        }

        private fun cached(name: String) = cacheDir?.let { File(it, name) }?.takeIf { it.exists() }?.readBytes()
        private fun save(name: String, b: ByteArray) {
            val d = cacheDir ?: return
            d.mkdirs(); val tmp = File(d, "$name.part"); tmp.writeBytes(b); tmp.renameTo(File(d, name))
        }

        private fun leaf(e: Entry): List<Entry> = synchronized(leaves) { leaves[e.offset] } ?: run {
            val name = "leaf-${e.offset}"
            val raw = cached(name) ?: source.read(header.leafOffset + e.offset, e.length).also { save(name, it) }
            parseDirectory(raw, header.internalCompression).also { synchronized(leaves) { leaves[e.offset] = it } }
        }

        /** Tile entries (runLength > 0) overlapping ids [from, to), in id order; offsets are absolute. */
        fun entries(from: Long, to: Long): List<Entry> {
            val out = ArrayList<Entry>()
            collect(root, from, to, out)
            return out
        }

        private fun collect(dir: List<Entry>, from: Long, to: Long, out: MutableList<Entry>) {
            // Last entry starting at or before `from`, then onward while entries start before `to`.
            var i = dir.binarySearchBy(from) { it.tileId }.let { if (it >= 0) it else -it - 2 }.coerceAtLeast(0)
            while (i < dir.size && dir[i].tileId < to) {
                val e = dir[i]
                if (e.runLength == 0) {
                    val next = if (i + 1 < dir.size) dir[i + 1].tileId else Long.MAX_VALUE
                    if (next > from) collect(leaf(e), from, to, out)
                } else if (e.tileId + e.runLength > from) {
                    out.add(Entry(e.tileId, header.tileDataOffset + e.offset, e.length, e.runLength))
                }
                i++
            }
        }

        /** One tile's bytes (as stored, usually gzipped), or null if the archive hasn't got it. */
        fun tile(z: Int, x: Int, y: Int): ByteArray? {
            val id = zxyToId(z, x, y)
            val e = entries(id, id + 1).firstOrNull() ?: return null
            return source.read(e.offset, e.length)
        }
    }
}
