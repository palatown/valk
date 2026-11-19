package com.dirkraft.valk.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

class ContoursTest {
    /** A cone: height falls off with distance from (cx, cy). */
    private fun cone(w: Int, h: Int, cx: Double, cy: Double) =
        FloatArray(w * h) { i -> (100 - hypot(i % w - cx, (i / w) - cy)).toFloat() }

    @Test fun hillMakesOneClosedLoopPerLevel() {
        val g = cone(41, 41, 20.0, 20.0)
        val lines = traceContours(g, 41, 41, step = 5f)
        // Levels 85..95 lie fully inside the grid (radius 5..15): one closed loop each.
        for (k in 17..19) {
            val ls = lines.filter { it.k == k }
            assertEquals("level ${k * 5}", 1, ls.size)
            val xy = ls[0].xy
            assertEquals(xy[0], xy[xy.size - 2], 0f); assertEquals(xy[1], xy[xy.size - 1], 0f)
            // Every point sits near the right radius.
            for (j in 0 until xy.size / 2) {
                val r = hypot(xy[2 * j] - 20.0, xy[2 * j + 1] - 20.0)
                assertTrue("r=$r", abs(r - (100 - k * 5)) < 0.3)
            }
        }
    }

    @Test fun onlyEveryKeepsIndexLevels() {
        val lines = traceContours(cone(41, 41, 20.0, 20.0), 41, 41, step = 5f, onlyEvery = 4)
        assertTrue(lines.isNotEmpty())
        assertTrue(lines.all { it.k % 4 == 0 })
    }

    @Test fun neighborTilesMeetAtTheSeam() {
        // One 61x21 surface split into two grids that share column 30.
        val full = cone(61, 21, 30.0, 25.0)
        fun cols(from: Int) = FloatArray(31 * 21) { i -> full[(i / 31) * 61 + from + i % 31] }
        val left = traceContours(cols(0), 31, 21, 5f)
        val right = traceContours(cols(30), 31, 21, 5f)
        fun seamEnds(ls: List<ContourLine>, x: Float) = ls.flatMap { l ->
            listOf(0, l.xy.size / 2 - 1).filter { abs(l.xy[2 * it] - x) < 1e-4 }.map { l.k to l.xy[2 * it + 1] }
        }.sortedWith(compareBy({ it.first }, { it.second }))
        val a = seamEnds(left, 30f); val b = seamEnds(right, 0f)
        assertTrue(a.isNotEmpty())
        assertEquals(a, b)
    }
}
