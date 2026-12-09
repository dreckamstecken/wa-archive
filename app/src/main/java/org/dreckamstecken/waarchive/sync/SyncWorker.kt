package org.dreckamstecken.waarchive.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

/**
 * Periodic background sync. Runs [SyncManager.sync] without UI feedback.
 */
class SyncWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = try {
        SyncManager.sync(applicationContext)
        Result.success()
    } catch (e: Exception) {
        // Retry with backoff on network errors.
        Result.retry()
    }
}