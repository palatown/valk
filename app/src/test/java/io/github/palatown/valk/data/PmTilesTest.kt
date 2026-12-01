package io.github.palatown.valk.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.random.Random

class PmTilesTest {
    @Test fun idsMatchTheSpec() {
        // From the PMTiles v3 spec's examples.
        assertEquals(0L, PmTiles.zxyToId(0, 0, 0))
        assertEquals(1L, PmTiles.zxyToId(1, 0, 0))
        assertEquals(2L, PmTiles.zxyToId(1, 0, 1))
        assertEquals(3L, PmTiles.zxyToId(1, 1, 1))
        assertEquals(4L, PmTiles.zxyToId(1, 1, 0))
        assertEquals(5L, PmTiles.zxyToId(2, 0, 0))
        assertEquals(19078479L, PmTiles.zxyToId(12, 3423, 1763))
    }

    @Test fun idsRoundTrip() {
        val r = Random(1)
        repeat(2000) {
            val z = r.nextInt(0, 21); val n = 1 shl z
            val x = r.nextInt(n); val y = r.nextInt(n)
            assertEquals(Triple(z, x, y), PmTiles.idToZxy(PmTiles.zxyToId(z, x, y)))
        }
    }

    @Test fun descendantsAreOneRun() {
        for ((x, y) in listOf(0 to 0, 3 to 5, 7 to 2, 6 to 6)) {
            for (dz in 1..3) {
                val range = PmTiles.descendants(3, x, y, 3 + dz)
                val s = 1 shl dz
                val ids = (0 until s).flatMap { i -> (0 until s).map { j -> PmTiles.zxyToId(3 + dz, x * s + i, y * s + j) } }.sorted()
                assertEquals(range.toList(), ids)
            }
        }
    }

    private val fixture = File(javaClass.classLoader!!.getResource("snoqualmie.pmtiles")!!.toURI())

    @Test fun readsTilesLikeTheOfficialTool() {
        val a = PmTiles.Archive(PmTiles.FileSource(fixture))
        assertEquals(15, a.header.maxZoom)
        for (name in listOf("tile-0-0-0", "tile-7-20-44", "tile-10-166-358", "tile-13-1333-2867", "tile-15-5332-11469")) {
            val (z, x, y) = name.removePrefix("tile-").split('-').map { it.toInt() }
            val want = File(fixture.parentFile, "$name.bin").readBytes()
            val got = a.tile(z, x, y)!!
            // The tool prints tiles uncompressed; the archive stores them gzipped.
            val plain = if (got.size > 2 && got[0] == 0x1f.toByte() && got[1] == 0x8b.toByte())
                java.util.zip.GZIPInputStream(got.inputStream()).readBytes() else got
            assertArrayEquals(name, want, if (want.size == got.size) got else plain)
        }
        assertNull(a.tile(15, 0, 0))
    }

    @Test fun entriesCoverARange() {
        val a = PmTiles.Archive(PmTiles.FileSource(fixture))
        val r = PmTiles.descendants(13, 1333, 2867, 15)
        val es = a.entries(r.first, r.last + 1)
        assertTrue(es.isNotEmpty())
        assertTrue(es.all { it.tileId + it.runLength > r.first && it.tileId <= r.last })
        assertTrue(es.zipWithNext().all { (p, q) -> p.tileId < q.tileId })
    }
}
