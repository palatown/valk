package com.dirkraft.valk

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dirkraft.valk.data.Indexer
import com.dirkraft.valk.data.Item
import com.dirkraft.valk.data.ValkDb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One folder in the tree, with how many items sit anywhere beneath it. */
data class FolderNode(val path: String, val name: String, val depth: Int, val total: Int, val direct: List<Item>)

@OptIn(kotlinx.coroutines.FlowPreview::class)
class ValkViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("valk", 0)
    private val db = ValkDb.get(app)

    val treeUri = MutableStateFlow(prefs.getString(KEY_TREE, null)?.let(Uri::parse))
    val hidden = MutableStateFlow(prefs.getStringSet(KEY_HIDDEN, emptySet())!!.toSet())
    val syncStatus = MutableStateFlow<String?>(null)

    // Debounced: while indexing, the table changes every batch.
    val items: StateFlow<List<Item>> = db.items().all().debounce(500)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Items not inside a hidden folder. */
    val visible: StateFlow<List<Item>> = combine(items, hidden) { all, h ->
        if (h.isEmpty()) all else all.filter { !isHidden(it.folder, h) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Depth-first folder list, "" (the root) first. */
    val folders: StateFlow<List<FolderNode>> = items.map(::buildTree).flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    init {
        if (treeUri.value != null) sync()
    }

    fun treeName(): String? = treeUri.value?.let { uri ->
        DocumentsContract.getTreeDocumentId(uri).substringAfterLast('/').substringAfterLast(':').ifEmpty { "folder" }
    }

    fun pickTree(uri: Uri) {
        val resolver = getApplication<Application>().contentResolver
        resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        treeUri.value?.takeIf { it != uri }?.let { old ->
            runCatching { resolver.releasePersistableUriPermission(old, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        }
        prefs.edit().putString(KEY_TREE, uri.toString()).remove(KEY_HIDDEN).apply()
        treeUri.value = uri
        hidden.value = emptySet()
        viewModelScope.launch {
            withContext(Dispatchers.IO) { db.items().clear() }
            sync()
        }
    }

    fun sync() {
        val tree = treeUri.value ?: return
        if (syncStatus.value != null) return
        syncStatus.value = "Reading folder…"
        viewModelScope.launch(Dispatchers.IO) {
            val t0 = System.currentTimeMillis()
            try {
                val p = Indexer(getApplication(), db).sync(tree) { p ->
                    syncStatus.value = if (p.parsed + p.failed == 0) "Found ${p.scanned} files…"
                    else "Reading ${p.parsed + p.failed} of changed files (${p.scanned} total)…"
                }
                Log.i(TAG, "sync: $p in ${System.currentTimeMillis() - t0} ms")
            } catch (e: Exception) {
                Log.e(TAG, "sync failed", e)
            } finally {
                syncStatus.value = null
            }
        }
    }

    fun setFolderVisible(path: String, visible: Boolean) {
        val h = hidden.value.toMutableSet()
        // Showing a folder also un-hides everything above and below it.
        h.removeAll { it == path || it.startsWith("$path/") || path.startsWith("$it/") || it == "" }
        if (!visible) h.add(path)
        hidden.value = h
        prefs.edit().putStringSet(KEY_HIDDEN, h).apply()
    }

    fun isFolderVisible(path: String) = !isHidden(path, hidden.value)

    private fun isHidden(folder: String, h: Set<String>) =
        h.any { it == "" || folder == it || folder.startsWith("$it/") }

    private fun buildTree(all: List<Item>): List<FolderNode> {
        val direct = all.groupBy { it.folder }
        val paths = sortedSetOf<String>()
        for (f in direct.keys) {
            var p = f
            while (true) {
                paths.add(p)
                if (p.isEmpty()) break
                p = p.substringBeforeLast('/', "")
            }
        }
        val totals = paths.associateWith { p -> all.count { it.folder == p || p.isEmpty() || it.folder.startsWith("$p/") } }
        // Sort so children follow parents; "Unfiled" first among top-level folders, like Gaia's inbox.
        val ordered = paths.sortedWith(compareBy<String>({ it.split('/').firstOrNull() != "Unfiled" }, { it.lowercase() }))
        return ordered.map { p ->
            FolderNode(p, p.substringAfterLast('/').ifEmpty { treeName() ?: "valk" },
                if (p.isEmpty()) 0 else p.count { it == '/' } + 1, totals[p] ?: 0, direct[p].orEmpty())
        }
    }

    companion object {
        private const val TAG = "valk"
        private const val KEY_TREE = "tree"
        private const val KEY_HIDDEN = "hidden"
    }
}
