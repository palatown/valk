package io.github.palatown.valk.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GpxTest {
    private fun parse(item: String) = Gpx.parse(
        """<?xml version='1.0' encoding='utf-8'?>
<gpx xmlns="http://www.topografix.com/GPX/1/1" xmlns:valk="https://github.com/palatown/valk/gpx/1" version="1.1" creator="test">
 <metadata><name>Spot</name><extensions><valk:item>$item</valk:item></extensions></metadata>
 <wpt lat="47.5" lon="-121.5"><name>Spot</name></wpt>
</gpx>""".byteInputStream()
    )

    @Test fun extraEntriesInOrder() {
        val g = parse(
            """<valk:type>waypoint</valk:type>
               <valk:extra>
                <valk:entry key="source">somewhere</valk:entry>
                <valk:entry key="id">abc-123</valk:entry>
               </valk:extra>"""
        )
        assertEquals(listOf("source" to "somewhere", "id" to "abc-123"), g.extra.toList())
        assertEquals("waypoint", g.type)
    }

    @Test fun unknownItemFieldsAreExtra() {
        val g = parse(
            """<valk:type>waypoint</valk:type><valk:created>2026-01-01T00:00:00Z</valk:created>
               <valk:marker-color>#F42410</valk:marker-color><valk:icon>pin.png</valk:icon>"""
        )
        assertEquals(mapOf("icon" to "pin.png"), g.extra)
        assertEquals(0xF42410, g.color)
        assertEquals("2026-01-01T00:00:00Z", g.created)
    }

    @Test fun noExtra() = assertTrue(parse("<valk:type>waypoint</valk:type>").extra.isEmpty())
}
