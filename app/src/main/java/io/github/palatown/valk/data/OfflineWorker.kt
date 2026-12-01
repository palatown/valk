package io.github.palatown.valk.data

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.io.File

/**
 * Downloads the painted offline areas in the background, with a progress notification.
 * Removals are applied first (that's quick and frees space); then whatever is wanted but not
 * stored is fetched from the newest Protomaps build, a batch of cells at a time, so a stopped
 * download picks up where it left off.
 */
class OfflineWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val store = OfflineStore.get(applicationContext)
        return try {
            val dem = Dem.get(applicationContext)
            var t = System.currentTimeMillis()
            store.applyRemovals(dem)
            Log.i(OfflineStore.TAG, "download: removals in ${System.currentTimeMillis() - t} ms")
            val on = store.layers()
            val plan = OfflinePlan.of(store)
            val tiles = TileLayerFetcher(store, dem)
            val rasters = listOf(OfflineLayer.DEM, OfflineLayer.USGS).filter { it in on }.associateWith { tiles.pending(it) }.filterValues { it.isNotEmpty() }
            if (plan.batches.isEmpty() && rasters.isEmpty()) return Result.success()
            setForeground(info(0, 0))
            var total = 0L
            var done = 0L
            var lastNote = 0L
            fun progress() {
                if (isStopped) return
                setProgressAsync(workDataOf(DONE to done, TOTAL to maxOf(total, done)))
                val now = System.currentTimeMillis()
                if (now - lastNote > 1000) { lastNote = now; setForegroundAsync(info(done, maxOf(total, done))) }
            }
            // Sizes up front where they're cheap to know: exact for the vector map, estimated for the rest.
            val sizes = TileSizes(dem)
            val want = store.cells().mapValues { it.value.first }.filterValues { it > 0 }
            val t0 = System.currentTimeMillis()
            for (l in rasters.keys) total += sizes.estimate(l, store.capped(l, want), store.haves(l))?.second ?: 0
            Log.i(OfflineStore.TAG, "download: sizes in ${System.currentTimeMillis() - t0} ms")
            Log.i(OfflineStore.TAG, "download: vector ${plan.batches.size} batches, " +
                rasters.entries.joinToString { "${it.key.id} ${it.value.size} cells" } + ", ~${mb(total)} sampled")
            progress()
            if (plan.batches.isNotEmpty()) {
                val build = ProtomapsBuilds.latest()
                val source = PmTiles.HttpSource(ProtomapsBuilds.url(build))
                val archive = PmTiles.Archive(source, indexDir(applicationContext, build))
                val fetcher = OfflineFetcher(archive, source, store)
                total += fetcher.size(plan)
                progress()
                store.setMeta("build", build)
                val before = done
                fetcher.run(plan, onProgress = { d -> done = before + d; progress() }, cancelled = { isStopped })
                if (!isStopped) store.db.execSQL("DELETE FROM images WHERE tile_id NOT IN (SELECT DISTINCT tile_id FROM map)")
            }
            val lock = Any()
            for ((l, cells) in rasters) {
                if (isStopped) break
                Log.i(OfflineStore.TAG, "download: ${l.id} for ${cells.size} cells")
                val ok = tiles.run(l, cells, onBytes = { b -> synchronized(lock) { done += b; progress() } }, cancelled = { isStopped })
                Log.i(OfflineStore.TAG, "download: ${l.id} ${if (ok) "done" else "stopped"}")
                if (!ok && !isStopped) error("some ${l.id} tiles couldn't be downloaded")
            }
            Result.success()
        } catch (e: Exception) {
            Log.w(OfflineStore.TAG, "download: ${e.message}", e)
            if (runAttemptCount < 5) Result.retry() else Result.failure()
        }
    }

    private fun info(done: Long, total: Long): ForegroundInfo {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Offline map downloads", NotificationManager.IMPORTANCE_LOW))
        val pct = if (total > 0) (done * 100 / total).toInt() else 0
        val n = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Downloading offline maps")
            .setContentText(if (total > 0) "${mb(done)} of ${mb(total)}" else "Starting…")
            .setProgress(100, pct, total == 0L)
            .setOngoing(true).setOnlyAlertOnce(true)
            .build()
        return ForegroundInfo(NOTE_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    companion object {
        const val NAME = "offline-download"
        const val DONE = "done"
        const val TOTAL = "total"
        private const val CHANNEL = "offline"
        private const val NOTE_ID = 7

        fun file(context: Context) = File(context.filesDir, "maps/offline.mbtiles")
        /** Index pieces of a build, kept so estimates and downloads don't fetch them twice. */
        fun indexDir(context: Context, build: String) = File(context.filesDir, "maps/index/$build")

        fun start(context: Context, wifiOnly: Boolean) {
            val req = OneTimeWorkRequestBuilder<OfflineWorker>()
                .setConstraints(Constraints.Builder()
                    .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.REPLACE, req)
        }

        fun stop(context: Context) = WorkManager.getInstance(context).cancelUniqueWork(NAME)

        fun mb(b: Long) = when {
            b >= 1_000_000_000 -> "%.1f GB".format(b / 1e9)
            b >= 10_000_000 -> "%.0f MB".format(b / 1e6)
            b > 0 -> "%.1f MB".format(maxOf(b / 1e6, 0.1))
            else -> "0 MB"
        }
    }
}
