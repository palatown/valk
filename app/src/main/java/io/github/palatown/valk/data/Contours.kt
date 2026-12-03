package io.github.palatown.valk.data

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** One contour line: its elevation index (elevation = k * step) and points in grid units. */
class ContourLine(val k: Int, val xy: FloatArray)

/**
 * Marching squares over a [w] x [h] grid of [heights] (row-major), at every multiple of
 * [step] (same units as the heights). Lines are joined across cells, so each comes back
 * as one polyline: closed loops repeat their first point, others end at the grid edge.
 * Neighboring grids that share an edge row/column produce lines that meet exactly.
 * Points closer than [tolerance] grid units to the simplified line are dropped.
 * Levels below [minK] (k * step < minK * step) aren't traced.
 * With a [keep] box (lo, hi in grid units, both ways), each line gets a point exactly where it
 * crosses the box's edges, and simplifying never moves it: neighbors tracing the same strip of
 * heights then put their halves of a line through the same spot on their shared edge.
 *
 * Primitive arrays throughout: a busy tile has hundreds of lines and tens of thousands of points.
 */
fun traceContours(
    heights: FloatArray, w: Int, h: Int, step: Float, onlyEvery: Int = 1, tolerance: Float = 0f,
    minK: Int = Int.MIN_VALUE, keep: Pair<Float, Float>? = null,
): List<ContourLine> {
    // Pass 1: crossing segments, as pairs of edge ids, grouped by level.
    // Edge ids: horizontal edge from (x,y) to (x+1,y) = 2*(y*w+x); vertical (x,y)-(x,y+1) = +1.
    val segs = HashMap<Int, IntList>()
    for (cy in 0 until h - 1) for (cx in 0 until w - 1) {
        val i = cy * w + cx
        val tl = heights[i]; val tr = heights[i + 1]; val bl = heights[i + w]; val br = heights[i + w + 1]
        val lo = min(min(tl, tr), min(bl, br)); val hi = max(max(tl, tr), max(bl, br))
        // Levels in (lo, hi]: corners at or above the level count as "above".
        var k = max(floor(lo / step).toInt() + 1, minK)
        val kEnd = floor(hi / step).toInt()
        while (k <= kEnd) {
            if (onlyEvery > 1 && Math.floorMod(k, onlyEvery) != 0) { k++; continue }
            val v = k * step
            val c = (if (tl >= v) 8 else 0) or (if (tr >= v) 4 else 0) or (if (br >= v) 2 else 0) or (if (bl >= v) 1 else 0)
            if (c != 0 && c != 15) {
                val s = segs.getOrPut(k) { IntList() }
                val top = 2 * i; val bottom = 2 * (i + w); val left = 2 * i + 1; val right = 2 * (i + 1) + 1
                val center = (tl + tr + bl + br) / 4 >= v
                when (c) {
                    1, 14 -> s.add2(left, bottom)
                    2, 13 -> s.add2(bottom, right)
                    3, 12 -> s.add2(left, right)
                    4, 11 -> s.add2(top, right)
                    6, 9 -> s.add2(top, bottom)
                    7, 8 -> s.add2(left, top)
                    5 -> if (center) { s.add2(top, left); s.add2(bottom, right) } else { s.add2(left, bottom); s.add2(top, right) }
                    10 -> if (center) { s.add2(top, right); s.add2(left, bottom) } else { s.add2(left, top); s.add2(bottom, right) }
                }
            }
            k++
        }
    }

    // Pass 2, per level: link segments through shared edges and walk them into lines.
    val edges = 2 * w * h
    val n1 = IntArray(edges) { -1 }; val n2 = IntArray(edges) { -1 }
    val used = BooleanArray(edges)
    val out = ArrayList<ContourLine>()
    val pts = FloatList()
    for ((k, s) in segs) {
        val v = k * step
        val a = s.data; val n = s.size
        for (j in 0 until n step 2) {
            val p = a[j]; val q = a[j + 1]
            if (n1[p] < 0) n1[p] = q else n2[p] = q
            if (n1[q] < 0) n1[q] = p else n2[q] = p
        }
        fun walk(start: Int) {
            pts.size = 0
            var prev = -1; var cur = start
            while (true) {
                used[cur] = true
                point(cur, heights, w, v, pts)
                val nx = if (n1[cur] >= 0 && n1[cur] != prev) n1[cur] else if (n2[cur] >= 0 && n2[cur] != prev) n2[cur] else -1
                if (nx < 0) break
                if (nx == start) { point(nx, heights, w, v, pts); break } // closed loop
                if (used[nx]) break
                prev = cur; cur = nx
            }
            if (pts.size < 4) return
            val line = if (keep != null) withEdgePoints(pts, keep.first, keep.second) else pts
            out.add(ContourLine(k, if (tolerance > 0f) simplify(line, tolerance, keep) else line.toArray()))
        }
        // Open lines from their ends first, then whatever is left is loops.
        for (j in 0 until n) { val e = a[j]; if (!used[e] && n2[e] < 0) walk(e) }
        for (j in 0 until n) { val e = a[j]; if (!used[e]) walk(e) }
        for (j in 0 until n) { val e = a[j]; n1[e] = -1; n2[e] = -1; used[e] = false }
    }
    return out
}

/** Where level [v] crosses edge [e]. */
private fun point(e: Int, hs: FloatArray, w: Int, v: Float, out: FloatList) {
    val cell = e shr 1
    val x = cell % w; val y = cell / w
    val h0 = hs[cell]
    if (e and 1 == 0) {
        out.add((x + (v - h0) / (hs[cell + 1] - h0))); out.add(y.toFloat())
    } else {
        out.add(x.toFloat()); out.add((y + (v - h0) / (hs[cell + w] - h0)))
    }
}

/** [p] with a point added wherever it crosses x or y = [lo] or [hi]. */
private fun withEdgePoints(p: FloatList, lo: Float, hi: Float): FloatList {
    val out = FloatList()
    val d = p.data
    val ts = FloatArray(4)
    for (i in 0 until p.size / 2) {
        val x = d[2 * i]; val y = d[2 * i + 1]
        if (i > 0) {
            val px = d[2 * i - 2]; val py = d[2 * i - 1]
            var m = 0
            for (e in floatArrayOf(lo, hi)) {
                if ((px - e) * (x - e) < 0) ts[m++] = (e - px) / (x - px)
                if ((py - e) * (y - e) < 0) ts[m++] = (e - py) / (y - py)
            }
            ts.sort(0, m)
            for (j in 0 until m) {
                val t = ts[j]
                // Exactly on the edge it crosses, so both tiles agree to the bit.
                var ex = px + t * (x - px); var ey = py + t * (y - py)
                for (e in floatArrayOf(lo, hi)) {
                    if ((px - e) * (x - e) < 0 && Math.abs(ex - e) < 1e-3f) ex = e
                    if ((py - e) * (y - e) < 0 && Math.abs(ey - e) < 1e-3f) ey = e
                }
                out.add(ex); out.add(ey)
            }
        }
        out.add(x); out.add(y)
    }
    return out
}

/** Douglas-Peucker on interleaved x,y points; keeps both ends, and points on the [box] edges. */
private fun simplify(p: FloatList, tol: Float, box: Pair<Float, Float>? = null): FloatArray {
    val n = p.size / 2
    val keep = BooleanArray(n); keep[0] = true; keep[n - 1] = true
    val stack = IntList()
    if (box == null) stack.add2(0, n - 1) else {
        // Split at the kept points and simplify each piece on its own.
        var from = 0
        for (i in 1 until n) {
            val x = p.data[2 * i]; val y = p.data[2 * i + 1]
            if (i == n - 1 || x == box.first || x == box.second || y == box.first || y == box.second) {
                keep[i] = true; stack.add2(from, i); from = i
            }
        }
    }
    val t2 = tol * tol
    val d = p.data
    while (stack.size > 0) {
        val last = stack.data[--stack.size]; val first = stack.data[--stack.size]
        val ax = d[2 * first]; val ay = d[2 * first + 1]
        val dx = d[2 * last] - ax; val dy = d[2 * last + 1] - ay
        val len2 = dx * dx + dy * dy
        var worst = -1; var worstD = t2
        for (i in first + 1 until last) {
            val px = d[2 * i] - ax; val py = d[2 * i + 1] - ay
            val dist2 = if (len2 == 0f) px * px + py * py else {
                val cr = px * dy - py * dx; cr * cr / len2
            }
            if (dist2 > worstD) { worstD = dist2; worst = i }
        }
        if (worst >= 0) { keep[worst] = true; stack.add2(first, worst); stack.add2(worst, last) }
    }
    var m = 0
    for (k in keep) if (k) m++
    val r = FloatArray(2 * m); var j = 0
    for (i in 0 until n) if (keep[i]) { r[j++] = d[2 * i]; r[j++] = d[2 * i + 1] }
    return r
}

private class IntList {
    var data = IntArray(64); var size = 0
    fun add2(a: Int, b: Int) {
        if (size + 2 > data.size) data = data.copyOf(data.size * 2)
        data[size++] = a; data[size++] = b
    }
}

private class FloatList {
    var data = FloatArray(256); var size = 0
    fun add(v: Float) {
        if (size == data.size) data = data.copyOf(size * 2)
        data[size++] = v
    }
    fun toArray(): FloatArray = data.copyOf(size)
}

/**
 * [passes] rounds of a 3x3 binomial blur ([1 2 1] each way) over a [w] x [h] grid, in place.
 * Each pass leaves the outermost ring unblurred, so callers pad by one cell per pass and crop.
 */
fun smoothGrid(g: FloatArray, w: Int, h: Int, passes: Int) {
    val tmp = FloatArray(g.size)
    repeat(passes) {
        for (y in 0 until h) {
            val r = y * w
            tmp[r] = g[r]; tmp[r + w - 1] = g[r + w - 1]
            for (x in 1 until w - 1) tmp[r + x] = (g[r + x - 1] + 2 * g[r + x] + g[r + x + 1]) * 0.25f
        }
        for (x in 0 until w) { g[x] = tmp[x]; g[(h - 1) * w + x] = tmp[(h - 1) * w + x] }
        for (y in 1 until h - 1) for (x in 0 until w) {
            val i = y * w + x
            g[i] = (tmp[i - w] + 2 * tmp[i] + tmp[i + w]) * 0.25f
        }
    }
}
