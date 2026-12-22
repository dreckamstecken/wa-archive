package org.dreckamstecken.waarchive.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import org.dreckamstecken.waarchive.R
import org.dreckamstecken.waarchive.util.Logger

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
        Logger.log("sync", "Worker started (targets=${targetIds ?: "all"})")
        SyncNotifier.start(applicationContext)
        return try {
            val count = SyncManager.sync(
                applicationContext,
                targetIds,
                onProgress = { current, total ->
                    SyncNotifier.update(applicationContext, current, total)
                    // Mirror progress into WorkInfo so an open MainActivity
                    // can show it in the UI too. progressFuture.set is the
                    // non-suspend variant (the lambda is not a coroutine).
                    progressFuture.set(
                        workDataOf(
                            KEY_PROGRESS_CURRENT to current.toLong(),
                            KEY_PROGRESS_TOTAL to total.toLong(),
                        ),
                    )
                },
                onError = { SyncNotifier.reportError(applicationContext, it) },
            )
            Logger.log("sync", "Worker finished, uploaded $count files")
            SyncNotifier.finish(
                applicationContext,
                applicationContext.getString(R.string.sync_worker_done, count),
            )
            Result.success()
        } catch (e: Exception) {
            if (e is java.util.concurrent.CancellationException ||
                e.javaClass.simpleName == "JobCancellationException"
            ) {
                // Worker cancelled mid-run (e.g. replaced by a newer sync or
                // the user tapped Cancel) — not a real failure, just retry.
                Logger.log("sync", "Worker cancelled mid-run, retrying later")
                return Result.retry()
            }
            Logger.log("sync", "Worker failed: ${e.javaClass.simpleName}: ${e.message}")
            SyncNotifier.finish(applicationContext, e.message ?: "Sync failed")
            // Retry with backoff on network errors.
            Result.retry()
        }
    }

    companion object {
        const val EXTRA_TARGET_IDS = "target_ids"
        const val KEY_PROGRESS_CURRENT = "progress_current"
        const val KEY_PROGRESS_TOTAL = "progress_total"
    }
}