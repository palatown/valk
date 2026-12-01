package io.github.palatown.valk.data

import org.w3c.dom.Element
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.temporal.ChronoUnit
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

/** Changes to library files. Each returns the item's new path, relative to the library root. */
class LibraryEdits(private val library: Library) {
    private val root get() = library.root

    /** New name inside the GPX, and a file name to match. */
    fun rename(path: String, name: String): String {
        val f = library.file(path)
        setName(f, name)
        return place(f, path.substringBeforeLast('/', ""), fileName(name))
    }

    /** Into [folder] ("" for the top), created if new. */
    fun move(path: String, folder: String): String {
        val f = library.file(path)
        return place(f, cleanFolder(folder), f.name)
    }

    private fun place(f: File, folder: String, name: String): String {
        val dir = if (folder.isEmpty()) root else File(root, folder)
        if (File(dir, name).canonicalPath == f.canonicalPath) return rel(f)
        dir.mkdirs()
        val dest = unique(dir, name)
        check(f.renameTo(dest)) { "couldn't move ${rel(f)} to ${rel(dest)}" }
        pruneEmpty(f.parentFile)
        return rel(dest)
    }

    private fun rel(f: File) = f.relativeTo(root).invariantSeparatorsPath

    /** [name], or "name (2).gpx" and so on if that's taken. */
    private fun unique(dir: File, name: String): File {
        val base = name.removeSuffix(".gpx")
        var f = File(dir, name)
        var n = 2
        while (f.exists()) f = File(dir, "$base ($n).gpx").also { n++ }
        return f
    }

    /** Folders left empty by a move go too, up to the library root. */
    private fun pruneEmpty(start: File?) {
        var d = start
        while (d != null && d.canonicalPath != root.canonicalPath && d.list()?.isEmpty() == true) {
            d.delete(); d = d.parentFile
        }
    }

    /** Sets the item's name: in the metadata and on each track, route or waypoint that has one. */
    private fun setName(f: File, name: String) {
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(f)
        val gpx = doc.documentElement
        val ns = gpx.namespaceURI
        val meta = gpx.child("metadata") ?: doc.createElementNS(ns, "metadata").also { gpx.insertBefore(it, gpx.firstChild) }
        (meta.child("name") ?: doc.createElementNS(ns, "name").also { meta.insertBefore(it, meta.firstChild) }).textContent = name
        for (tag in listOf("trk", "rte", "wpt")) for (el in gpx.children(tag)) el.child("name")?.textContent = name
        meta.child("extensions")?.child("item")?.child("updated")?.textContent =
            Instant.now().truncatedTo(ChronoUnit.SECONDS).toString()

        val tmp = File(f.path + ".part")
        tmp.outputStream().use { TransformerFactory.newInstance().newTransformer().transform(DOMSource(doc), StreamResult(it)) }
        Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    private fun Element.children(local: String): List<Element> {
        val out = ArrayList<Element>()
        var n = firstChild
        while (n != null) { if (n is Element && (n.localName ?: n.nodeName) == local) out.add(n); n = n.nextSibling }
        return out
    }

    private fun Element.child(local: String) = children(local).firstOrNull()

    companion object {
        private val BAD = Regex("""[\\/:*?"<>|\x00-\x1F]""")

        /** A safe file name for an item called [name]. */
        fun fileName(name: String) = (BAD.replace(name, "_").trim().trimEnd('.').take(120).ifEmpty { "untitled" }) + ".gpx"

        /** "a / b/" -> "a/b", with each part made safe. */
        fun cleanFolder(folder: String) = folder.split('/')
            .map { BAD.replace(it, "_").trim().trimEnd('.') }.filter { it.isNotEmpty() }.joinToString("/")
    }
}
