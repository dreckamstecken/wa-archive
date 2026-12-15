package org.dreckamstecken.waarchive.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import org.dreckamstecken.waarchive.R

/**
 * Periodic background sync. Runs [SyncManager.sync] and reports progress
 * via the system notification shade.
 */
class SyncWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = try {
        SyncNotifier.start(applicationContext)
        val count = SyncManager.sync(
            applicationContext,
            onProgress = { current, total -> SyncNotifier.update(applicationContext, current, total) },
        )
        SyncNotifier.finish(
            applicationContext,
            applicationContext.getString(R.string.sync_worker_done, count),
        )
        Result.success()
    } catch (e: Exception) {
        SyncNotifier.finish(applicationContext, e.message ?: "Sync failed")
        // Retry with backoff on network errors.
        Result.retry()
    }
}