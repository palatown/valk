package io.github.palatown.valk.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TrackLogTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun fix(i: Int, t0: Long = 1_700_000_000_000L) =
        Fix(47.5 + i * 0.0001, -121.7 + i * 0.0001, 100.0 + i, t0 + i * 5_000L, 5f)

    @Test fun writesAndReadsBack() {
        val log = TrackLog(tmp.root.resolve("rec/track.log"))
        log.start(1000)
        repeat(3) { log.add(fix(it)) }
        log.pause(2000)
        log.resume(3000)
        log.add(fix(10))
        log.close()

        val r = log.read()
        assertEquals(1000L, r.started)
        assertEquals(listOf(3, 1), r.segments.map { it.size })
        assertEquals(fix(1), r.segments[0][1])
        assertFalse(r.paused)
    }

    @Test fun pausedStateSurvives() {
        val log = TrackLog(tmp.root.resolve("t.log"))
        log.start(1); log.add(fix(0)); log.pause(2); log.close()
        assertTrue(log.read().paused)
    }

    @Test fun cutOffLastLineIsIgnored() {
        val f = tmp.root.resolve("t.log")
        f.writeText("start 1\nseg 1\npt 47.5 -121.7 100.0 1700000000000 5\npt 47.5001 -121.70")
        val r = TrackLog(f).read()
        assertEquals(1, r.points)
    }

    @Test fun missingElevation() {
        val log = TrackLog(tmp.root.resolve("t.log"))
        log.start(1); log.add(fix(0).copy(ele = null)); log.close()
        assertNull(log.read().segments[0][0].ele)
    }

    @Test fun startRefusesToOverwrite() {
        val log = TrackLog(tmp.root.resolve("t.log"))
        log.start(1); log.add(fix(0)); log.close()
        try { TrackLog(log.file).start(2); throw AssertionError("overwrote a recording") } catch (e: IllegalStateException) { }
        assertEquals(1, log.read().points)
    }

    @Test fun gpxParsesBackWithTheSamePoints() {
        val rec = Recorded(fix(0).time, listOf((0..4).map { fix(it) }, (10..12).map { fix(it) }), paused = false)
        val xml = TrackLog.gpx(rec, "Mount Si & back <loop>", now = rec.started + 60_000)
        val g = Gpx.parse(xml.byteInputStream())
        assertEquals("Mount Si & back <loop>", g.name)
        assertEquals("track", g.type)
        assertEquals(2, g.lines.size)
        assertEquals(5 * 2, g.lines[0].size)
        assertEquals(8, g.stats.points)
        assertEquals(rec.stats().distanceM, g.stats.distanceM, 0.5)
        assertEquals(fix(0).time, g.stats.startTime)
        assertEquals(fix(12).time, g.stats.endTime)
    }

    @Test fun keepDropsPoorAndRedundantFixes() {
        val a = fix(0)
        assertTrue(TrackLog.keep(null, a))
        assertFalse(TrackLog.keep(null, a.copy(accuracyM = 100f)))
        // A second later, a meter away: standing still.
        assertFalse(TrackLog.keep(a, a.copy(lat = a.lat + 0.00001, time = a.time + 1000)))
        // Still there a minute on: keep one.
        assertTrue(TrackLog.keep(a, a.copy(time = a.time + 60_000)))
        // Moved 11 m.
        assertTrue(TrackLog.keep(a, a.copy(lat = a.lat + 0.0001, time = a.time + 5000)))
    }
}
