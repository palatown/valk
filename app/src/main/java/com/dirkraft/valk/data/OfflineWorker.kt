package com.dirkraft.valk.data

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
            store.applyRemovals()
            val plan = OfflinePlan.of(store)
            if (plan.batches.isEmpty()) return Result.success()
            setForeground(info(0, 0))
            val build = ProtomapsBuilds.latest()
            val source = PmTiles.HttpSource(ProtomapsBuilds.url(build))
            val archive = PmTiles.Archive(source, indexDir(applicationContext, build))
            val fetcher = OfflineFetcher(archive, source, store)
            val total = fetcher.size(plan)
            store.setMeta("build", build)
            var lastNote = 0L
            fetcher.run(plan, onProgress = { done ->
                setProgressAsync(workDataOf(DONE to done, TOTAL to total))
                val now = System.currentTimeMillis()
                if (now - lastNote > 1000) { lastNote = now; setForegroundAsync(info(done, total)) }
            }, cancelled = { isStopped })
            if (!isStopped) store.db.execSQL("DELETE FROM images WHERE tile_id NOT IN (SELECT DISTINCT tile_id FROM map)")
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
