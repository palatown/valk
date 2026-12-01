package io.github.palatown.valk.data

import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream

/** What valk needs from one GPX file to list and draw it. */
data class ParsedGpx(
    val name: String?,
    val type: String,
    val color: Int?,
    val created: String?,
    val notes: String?,
    /** Anything else the file says about itself; see [Gpx.parse]. */
    val extra: Map<String, String>,
    /** Lines (track segments or a route), each as [lat0, lon0, lat1, lon1, ...]. */
    val lines: List<DoubleArray>,
    /** Waypoints as [lat, lon] pairs. */
    val points: List<DoubleArray>,
    val stats: Stats,
)

/** Distance, time and elevation over all track segments / route points, at full resolution. */
class Stats {
    var distanceM = 0.0; private set
    var ascentM = 0.0; private set
    var descentM = 0.0; private set
    var minEle: Double? = null; private set
    var maxEle: Double? = null; private set
    var startTime: Long? = null; private set
    var endTime: Long? = null; private set
    var movingS = 0L; private set
    var points = 0; private set
    val hasEle get() = minEle != null

    private var lat = Double.NaN
    private var lon = Double.NaN
    private var time: Long? = null
    private var eleRef: Double? = null

    /** Next point starts a new segment: no distance or time is counted across the gap. */
    fun newSegment() { lat = Double.NaN; time = null }

    fun add(lat: Double, lon: Double, ele: Double?, time: Long?) {
        points++
        if (!this.lat.isNaN()) {
            val d = haversine(this.lat, this.lon, lat, lon)
            distanceM += d
            val prev = this.time
            if (prev != null && time != null) {
                val dt = (time - prev) / 1000.0
                // Moving: not paused (a GPS gap over 5 min is a pause) and faster than a shuffle.
                if (dt > 0 && dt <= 300 && d / dt > 0.4) movingS += dt.toLong()
            }
        }
        this.lat = lat; this.lon = lon
        if (time != null) {
            this.time = time
            if (startTime == null || time < startTime!!) startTime = time
            if (endTime == null || time > endTime!!) endTime = time
        }
        if (ele != null) addEle(ele)
    }

    fun addEle(ele: Double) {
        minEle = minOf(minEle ?: ele, ele); maxEle = maxOf(maxEle ?: ele, ele)
        // Count climbs in steps of 3 m or more, so GPS noise does not add up.
        val ref = eleRef
        when {
            ref == null -> eleRef = ele
            ele - ref >= 3 -> { ascentM += ele - ref; eleRef = ele }
            ref - ele >= 3 -> { descentM += ref - ele; eleRef = ele }
        }
    }

    private fun haversine(la1: Double, lo1: Double, la2: Double, lo2: Double): Double {
        val r = 6371008.8
        val p1 = Math.toRadians(la1); val p2 = Math.toRadians(la2)
        val dp = p2 - p1; val dl = Math.toRadians(lo2 - lo1)
        val a = Math.sin(dp / 2).let { it * it } + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2).let { it * it }
        return 2 * r * Math.asin(Math.sqrt(a))
    }
}

private fun parseTime(s: String): Long? = try {
    java.time.OffsetDateTime.parse(s).toInstant().toEpochMilli()
} catch (e: Exception) {
    try { java.time.Instant.parse(s).toEpochMilli() } catch (e: Exception) { null }
}

object Gpx {
    /** Streaming parse; keeps only what valk draws and lists. */
    fun parse(input: InputStream): ParsedGpx {
        val p = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }.newPullParser()
        p.setInput(input, null)
        val path = ArrayList<String>()
        val lines = ArrayList<DoubleArray>()
        val points = ArrayList<DoubleArray>()
        var cur: DoubleList? = null
        var metaName: String? = null
        var itemName: String? = null
        var color: Int? = null
        var created: String? = null
        var notes: String? = null
        val extra = LinkedHashMap<String, String>()
        var extraKey: String? = null
        var valkType: String? = null
        var sawTrk = false
        var sawRte = false
        val stats = Stats()
        var ptLat = 0.0
        var ptLon = 0.0
        var ptEle: Double? = null
        var ptTime: Long? = null

        while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.START_TAG -> {
                    val tag = p.name
                    path.add(tag)
                    when (tag) {
                        "trkseg" -> { cur = DoubleList(); stats.newSegment() }
                        "rte" -> { sawRte = true; cur = DoubleList(); stats.newSegment() }
                        "trk" -> sawTrk = true
                        "trkpt", "rtept" -> {
                            ptLat = p.lat(); ptLon = p.lon(); ptEle = null; ptTime = null
                            cur?.add(ptLat, ptLon)
                        }
                        "wpt" -> points.add(doubleArrayOf(p.lat(), p.lon()))
                        "entry" -> extraKey = p.getAttributeValue(null, "key")
                    }
                }
                XmlPullParser.TEXT -> {
                    val text = p.text.trim()
                    if (text.isEmpty()) continue
                    val tag = path.lastOrNull()
                    val parent = path.getOrNull(path.size - 2)
                    when {
                        tag == "name" && parent == "metadata" -> metaName = text
                        tag == "name" && (parent == "trk" || parent == "rte" || parent == "wpt") && itemName == null -> itemName = text
                        tag == "desc" && parent == "metadata" -> notes = text
                        tag == "color" && parent == "line" -> color = text.removePrefix("#").toIntOrNull(16)
                        tag == "marker-color" && parent == "item" && color == null -> color = text.removePrefix("#").toIntOrNull(16)
                        tag == "created" && parent == "item" -> created = text
                        tag == "entry" && parent == "extra" -> extraKey?.let { extra[it] = text }
                        // Older files put their own fields straight in <valk:item>; keep those too.
                        parent == "item" && tag != null && tag !in ITEM_FIELDS -> extra[tag] = text
                        tag == "type" && parent == "item" -> valkType = text
                        tag == "time" && parent == "metadata" && created == null -> created = text
                        tag == "ele" && (parent == "trkpt" || parent == "rtept") -> ptEle = text.toDoubleOrNull()
                        tag == "time" && (parent == "trkpt" || parent == "rtept") -> ptTime = parseTime(text)
                        tag == "ele" && parent == "wpt" -> text.toDoubleOrNull()?.let(stats::addEle)
                    }
                }
                XmlPullParser.END_TAG -> {
                    when (p.name) {
                        "trkpt", "rtept" -> stats.add(ptLat, ptLon, ptEle, ptTime)
                        "trkseg", "rte" -> cur?.let { if (it.size >= 4) lines.add(it.toArray()) }.also { cur = null }
                    }
                    path.removeAt(path.size - 1)
                }
            }
        }
        val type = valkType ?: when {
            sawTrk -> "track"
            sawRte -> "route"
            else -> "waypoint"
        }
        return ParsedGpx(metaName ?: itemName, type, color, created, notes, extra, lines, points, stats)
    }

    /** What valk itself reads from `<valk:item>`; anything else in it is extra. */
    private val ITEM_FIELDS = setOf("type", "created", "marker-color", "folder", "extra")

    private fun XmlPullParser.lat() = getAttributeValue(null, "lat").toDouble()
    private fun XmlPullParser.lon() = getAttributeValue(null, "lon").toDouble()
}

/** Growable DoubleArray. */
private class DoubleList {
    private var a = DoubleArray(256)
    var size = 0; private set
    fun add(x: Double, y: Double) {
        if (size + 2 > a.size) a = a.copyOf(a.size * 2)
        a[size++] = x; a[size++] = y
    }
    fun toArray(): DoubleArray = a.copyOf(size)
}

/**
 * Compact geometry for drawing: a list of lines and points, simplified with
 * Douglas-Peucker. Encoded as: lineCount, (pointCount, lat/lon floats)*, pointCount, (lat, lon)*.
 */
object Geometry {
    /** About 3 m at Washington latitudes; invisible at hiking zooms. */
    private const val TOLERANCE_DEG = 0.00003

    fun encode(lines: List<DoubleArray>, points: List<DoubleArray>): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(lines.size)
            for (line in lines) {
                val s = simplify(line)
                out.writeInt(s.size / 2)
                for (v in s) out.writeFloat(v.toFloat())
            }
            out.writeInt(points.size)
            for (pt in points) { out.writeFloat(pt[0].toFloat()); out.writeFloat(pt[1].toFloat()) }
        }
        return bytes.toByteArray()
    }

    /** Returns (lines, points), each as lat/lon float arrays. */
    fun decode(bytes: ByteArray): Pair<List<FloatArray>, List<FloatArray>> {
        val inp = DataInputStream(bytes.inputStream())
        val lines = List(inp.readInt()) { FloatArray(inp.readInt() * 2) { inp.readFloat() } }
        val points = List(inp.readInt()) { floatArrayOf(inp.readFloat(), inp.readFloat()) }
        return lines to points
    }

    private fun simplify(line: DoubleArray): DoubleArray {
        val n = line.size / 2
        if (n <= 2) return line
        val keep = BooleanArray(n).also { it[0] = true; it[n - 1] = true }
        val stack = ArrayDeque<IntArray>().apply { add(intArrayOf(0, n - 1)) }
        while (stack.isNotEmpty()) {
            val (s, e) = stack.removeLast()
            var maxD = 0.0
            var idx = -1
            for (i in s + 1 until e) {
                val d = segDist(line, i, s, e)
                if (d > maxD) { maxD = d; idx = i }
            }
            if (idx >= 0 && maxD > TOLERANCE_DEG) {
                keep[idx] = true
                stack.add(intArrayOf(s, idx)); stack.add(intArrayOf(idx, e))
            }
        }
        val out = DoubleList()
        for (i in 0 until n) if (keep[i]) out.add(line[2 * i], line[2 * i + 1])
        return out.toArray()
    }

    private fun segDist(l: DoubleArray, p: Int, a: Int, b: Int): Double {
        val px = l[2 * p]; val py = l[2 * p + 1]
        val ax = l[2 * a]; val ay = l[2 * a + 1]
        val bx = l[2 * b]; val by = l[2 * b + 1]
        val dx = bx - ax; val dy = by - ay
        val len2 = dx * dx + dy * dy
        val t = if (len2 == 0.0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0.0, 1.0)
        val qx = ax + t * dx - px; val qy = ay + t * dy - py
        return kotlin.math.sqrt(qx * qx + qy * qy)
    }
}
