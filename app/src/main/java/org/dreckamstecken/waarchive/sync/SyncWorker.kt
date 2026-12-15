package org.dreckamstecken.waarchive.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import org.dreckamstecken.waarchive.R

/**
 * Background sync. Runs [SyncManager.sync] and reports progress via the
 * system notification shade. Running through WorkManager (instead of a
 * coroutine on the Activity) keeps the sync alive even when the OS kills
 * the app process in the background.
 */
class SyncWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val targetIds = inputData.getStringArray(EXTRA_TARGET_IDS)?.toSet()
        SyncNotifier.start(applicationContext)
        return try {
            val count = SyncManager.sync(
                applicationContext,
                targetIds,
                onProgress = { current, total -> SyncNotifier.update(applicationContext, current, total) },
                onError = { SyncNotifier.reportError(applicationContext, it) },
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

    companion object {
        const val EXTRA_TARGET_IDS = "target_ids"
    }
}