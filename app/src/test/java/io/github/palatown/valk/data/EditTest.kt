package io.github.palatown.valk.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class EditTest {
    @get:Rule val tmp = TemporaryFolder()

    private val track = """<?xml version='1.0' encoding='utf-8'?>
<gpx xmlns="http://www.topografix.com/GPX/1/1" xmlns:valk="https://github.com/palatown/valk/gpx/1" version="1.1" creator="test">
 <metadata>
  <name>Old name </name>
  <extensions>
   <valk:item>
    <valk:type>track</valk:type>
    <valk:updated>2020-01-01T00:00:00Z</valk:updated>
   </valk:item>
  </extensions>
 </metadata>
 <trk>
  <name>Old name </name>
  <trkseg><trkpt lat="47.5" lon="-121.5"><ele>100</ele></trkpt><trkpt lat="47.6" lon="-121.6"><ele>110</ele></trkpt></trkseg>
 </trk>
</gpx>
"""

    private fun library(): Pair<Library, LibraryEdits> {
        val lib = Library(tmp.newFolder("library"))
        File(lib.root, "Trips/2026").mkdirs()
        File(lib.root, "Trips/2026/Old name.gpx").writeText(track)
        return lib to LibraryEdits(lib)
    }

    private fun names(f: File): List<String> {
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(f)
        val nodes = doc.getElementsByTagNameNS("http://www.topografix.com/GPX/1/1", "name")
        return List(nodes.length) { nodes.item(it).textContent }
    }

    @Test fun renameChangesNamesAndFile() {
        val (lib, edits) = library()
        val path = edits.rename("Trips/2026/Old name.gpx", "Lake: day 2")
        assertEquals("Trips/2026/Lake_ day 2.gpx", path)
        val f = lib.file(path)
        assertEquals(listOf("Lake: day 2", "Lake: day 2"), names(f))
        val text = f.readText()
        assertTrue(text.contains("<valk:type>track</valk:type>"))
        assertFalse(text.contains("2020-01-01T00:00:00Z")) // updated stamp moved on
        assertTrue(text.contains("""<trkpt lat="47.6" lon="-121.6">"""))
        assertFalse(lib.file("Trips/2026/Old name.gpx").exists())
    }

    @Test fun moveCreatesFolderAndPrunesEmptyOnes() {
        val (lib, edits) = library()
        val path = edits.move("Trips/2026/Old name.gpx", " Hikes / Snow ")
        assertEquals("Hikes/Snow/Old name.gpx", path)
        assertTrue(lib.file(path).exists())
        assertFalse(File(lib.root, "Trips").exists())
        assertEquals("Moved to the top", "Old name.gpx", edits.move(path, ""))
    }

    @Test fun clashesGetANumber() {
        val (lib, edits) = library()
        File(lib.root, "Other").mkdirs()
        File(lib.root, "Other/Old name.gpx").writeText(track)
        assertEquals("Other/Old name (2).gpx", edits.move("Trips/2026/Old name.gpx", "Other"))
    }

    @Test fun safeNames() {
        assertEquals("a_b.gpx", LibraryEdits.fileName("a/b"))
        assertEquals("untitled.gpx", LibraryEdits.fileName(" .. "))
        assertEquals("a/b", LibraryEdits.cleanFolder("/a//b/../"))
    }
}
