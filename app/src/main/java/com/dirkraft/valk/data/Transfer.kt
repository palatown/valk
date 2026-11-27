package com.dirkraft.valk.data

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.Log

/** A file in a picked folder (Storage Access Framework), path relative to the folder. */
private data class TreeFile(val docId: String, val path: String)

private fun Context.listTree(tree: Uri, onDir: () -> Unit = {}): List<TreeFile> {
    val out = ArrayList<TreeFile>()
    fun walk(docId: String, folder: String) {
        val subdirs = ArrayList<Pair<String, String>>()
        contentResolver.query(
            DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId),
            arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE),
            null, null, null,
        )?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(1) ?: continue
                val path = if (folder.isEmpty()) name else "$folder/$name"
                if (c.getString(2) == Document.MIME_TYPE_DIR) subdirs.add(c.getString(0) to path)
                else if (name.endsWith(".gpx", ignoreCase = true)) out.add(TreeFile(c.getString(0), path))
            }
        }
        onDir()
        for ((id, path) in subdirs) walk(id, path)
    }
    walk(DocumentsContract.getTreeDocumentId(tree), "")
    return out
}

/**
 * One-time copy of every GPX file under a picked folder into the [Library], keeping
 * the folder structure. A file at the same path is replaced. No link to the source
 * folder is kept afterwards.
 */
class Importer(private val context: Context, private val library: Library) {
    data class Result(val copied: Int, val failed: Int)

    fun import(tree: Uri, onProgress: (String) -> Unit): Result {
        onProgress("Finding files…")
        val files = context.listTree(tree)
        var copied = 0
        var failed = 0
        for ((i, f) in files.withIndex()) {
            try {
                val dest = library.file(f.path)
                dest.parentFile!!.mkdirs()
                val tmp = java.io.File(dest.parentFile, dest.name + ".part")
                context.contentResolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, f.docId))!!.use { inp ->
                    tmp.outputStream().use { inp.copyTo(it) }
                }
                if (!tmp.renameTo(dest)) { dest.delete(); check(tmp.renameTo(dest)) }
                copied++
            } catch (e: Exception) {
                failed++
                Log.w(TAG, "import failed: ${f.path}", e)
            }
            if (i % 10 == 0) onProgress("Importing ${i + 1} of ${files.size}…")
        }
        return Result(copied, failed)
    }

    /**
     * GPX files opened or shared from another app, each copied in on its own: into the folder the
     * file names for itself (`<valk:folder>`, valk's own extension) or else Unfiled, the inbox.
     * Never replaces a file: a name already taken gets a number. Returns the library paths added.
     */
    fun importFiles(uris: List<Uri>): Pair<List<String>, Int> {
        val added = ArrayList<String>(); var failed = 0
        for (uri in uris) try {
            val bytes = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
            val head = String(bytes, 0, minOf(bytes.size, 4096), Charsets.UTF_8)
            require("<gpx" in head) { "not a GPX file" }
            val folder = FOLDER.find(String(bytes, Charsets.UTF_8))?.groupValues?.get(1)
                ?.let { LibraryEdits.cleanFolder(it) }?.ifEmpty { null } ?: "Unfiled"
            val name = LibraryEdits.cleanFolder(displayName(uri)?.removeSuffix(".gpx")?.removeSuffix(".GPX") ?: "Shared").ifEmpty { "Shared" }
                .replace('/', '_')
            var path = "$folder/$name.gpx"; var n = 2
            while (library.file(path).exists()) path = "$folder/$name ($n).gpx".also { n++ }
            val dest = library.file(path)
            dest.parentFile!!.mkdirs()
            val tmp = java.io.File(dest.parentFile, dest.name + ".part")
            tmp.writeBytes(bytes)
            check(tmp.renameTo(dest))
            added.add(path)
        } catch (e: Exception) {
            failed++
            Log.w(TAG, "import failed: $uri", e)
        }
        return added to failed
    }

    private fun displayName(uri: Uri): String? = try {
        context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    } catch (e: Exception) { null } ?: uri.lastPathSegment?.substringAfterLast('/')

    companion object {
        private const val TAG = "valk.Import"
        private val FOLDER = Regex("""<valk:folder>([^<]+)</valk:folder>""")
    }
}

/**
 * Outbound-only mirror of the [Library] into a picked folder (e.g. in Google Drive):
 * writes files that are new or changed since they were last written there, and removes
 * files valk wrote there earlier that have since been moved, renamed or deleted. Nothing
 * in that folder is ever read back into valk, and files valk didn't write are left alone.
 */
class OutboundSync(private val context: Context, private val library: Library, private val db: ValkDb) {
    data class Result(val written: Int, val failed: Int, val upToDate: Int, val removed: Int = 0)

    suspend fun push(tree: Uri, onProgress: (String) -> Unit): Result {
        val done = db.synced().all().associateBy { it.path }
        val files = library.files()
        val todo = files.filter { f ->
            done[f.path].let { it == null || it.lastModified != f.file.lastModified() || it.size != f.file.length() }
        }
        val gone = done.keys - files.mapTo(HashSet()) { it.path }
        val upToDate = files.size - todo.size
        if (todo.isEmpty() && gone.isEmpty()) return Result(0, 0, upToDate)

        val dirs = DirCache(tree)
        var removed = 0
        for (path in gone) {
            try {
                val dirId = dirs.find(path.substringBeforeLast('/', ""))
                val id = dirId?.let { dirs.child(it, path.substringAfterLast('/')) }
                if (id != null) {
                    DocumentsContract.deleteDocument(context.contentResolver, DocumentsContract.buildDocumentUriUsingTree(tree, id))
                    dirs.forget(dirId, path.substringAfterLast('/'))
                    removed++
                }
                db.synced().delete(path)
            } catch (e: Exception) {
                Log.w(TAG, "sync remove failed: $path", e)
            }
        }
        var written = 0
        var failed = 0
        for ((i, f) in todo.withIndex()) {
            try {
                val modified = f.file.lastModified()
                val size = f.file.length()
                val dirId = dirs.dir(f.folder)
                val name = f.file.name
                val existing = dirs.child(dirId, name)
                val uri = if (existing != null) DocumentsContract.buildDocumentUriUsingTree(tree, existing)
                else DocumentsContract.createDocument(
                    context.contentResolver, DocumentsContract.buildDocumentUriUsingTree(tree, dirId),
                    "application/octet-stream", name,
                )!!.also { dirs.remember(dirId, name, DocumentsContract.getDocumentId(it)) }
                context.contentResolver.openOutputStream(uri, "wt")!!.use { out ->
                    f.file.inputStream().use { it.copyTo(out) }
                }
                db.synced().upsert(Synced(f.path, modified, size))
                written++
            } catch (e: Exception) {
                failed++
                Log.w(TAG, "sync failed: ${f.path}", e)
            }
            onProgress("Syncing ${i + 1} of ${todo.size}…")
        }
        return Result(written, failed, upToDate, removed)
    }

    /** Folder ids in the target tree, created on demand, with their children's names. */
    private inner class DirCache(private val tree: Uri) {
        private val rootId = DocumentsContract.getTreeDocumentId(tree)
        private val dirIds = HashMap<String, String>().apply { put("", rootId) }
        private val children = HashMap<String, MutableMap<String, Pair<String, Boolean>>>()

        private fun list(dirId: String) = children.getOrPut(dirId) {
            val m = HashMap<String, Pair<String, Boolean>>()
            context.contentResolver.query(
                DocumentsContract.buildChildDocumentsUriUsingTree(tree, dirId),
                arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE),
                null, null, null,
            )?.use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(1) ?: continue
                    m[name] = c.getString(0) to (c.getString(2) == Document.MIME_TYPE_DIR)
                }
            }
            m
        }

        fun child(dirId: String, name: String): String? = list(dirId)[name]?.takeIf { !it.second }?.first

        fun remember(dirId: String, name: String, id: String) { list(dirId)[name] = id to false }

        fun forget(dirId: String, name: String) { list(dirId).remove(name) }

        /** The folder's id if it already exists; never creates one. */
        fun find(folder: String): String? = dirIds[folder] ?: run {
            val parentId = find(folder.substringBeforeLast('/', "")) ?: return null
            list(parentId)[folder.substringAfterLast('/')]?.takeIf { it.second }?.first?.also { dirIds[folder] = it }
        }

        fun dir(folder: String): String = dirIds.getOrPut(folder) {
            val parentId = dir(folder.substringBeforeLast('/', ""))
            val name = folder.substringAfterLast('/')
            list(parentId)[name]?.takeIf { it.second }?.first
                ?: DocumentsContract.createDocument(
                    context.contentResolver, DocumentsContract.buildDocumentUriUsingTree(tree, parentId),
                    Document.MIME_TYPE_DIR, name,
                )!!.let { DocumentsContract.getDocumentId(it) }.also { list(parentId)[name] = it to true }
        }
    }

    companion object { private const val TAG = "valk.Sync" }
}
