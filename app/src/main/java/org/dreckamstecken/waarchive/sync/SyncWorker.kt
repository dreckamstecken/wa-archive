package org.dreckamstecken.waarchive.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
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

    // Non-suspend callback (onError) still needs to push progress into
    // WorkInfo; launch into our own scope for that.
    private val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override suspend fun doWork(): Result {
        val targetIds = inputData.getStringArray(EXTRA_TARGET_IDS)?.toSet()
        Logger.log("sync", "Worker started (targets=${targetIds ?: "all"})")
        SyncNotifier.start(applicationContext)
        // Last per-file error message, mirrored into WorkInfo so an open
        // MainActivity can show the same text the notification shows.
        var lastError: String? = null
        return try {
            val result = SyncManager.sync(
                applicationContext,
                targetIds,
                onProgress = { current, total ->
                    SyncNotifier.update(applicationContext, current, total)
                    // Mirror progress into WorkInfo so an open MainActivity
                    // can show it in the UI too.
                    setProgress(
                        workDataOf(
                            KEY_PROGRESS_CURRENT to current.toLong(),
                            KEY_PROGRESS_TOTAL to total.toLong(),
                            KEY_ERROR_TEXT to (lastError ?: ""),
                        ),
                    )
                },
                onError = {
                    SyncNotifier.reportError(applicationContext, it)
                    lastError = it
                    workerScope.launch {
                        setProgress(
                            workDataOf(
                                KEY_PROGRESS_CURRENT to -1L,
                                KEY_PROGRESS_TOTAL to -1L,
                                KEY_ERROR_TEXT to it,
                            ),
                        )
                    }
                },
            )
            Logger.log(
                "sync",
                "Worker finished: ${result.found} scanned, ${result.uploaded} uploaded, " +
                    "${result.failed} failed" +
                    if (result.lastError.isNotEmpty()) " (last error: ${result.lastError})" else "",
            )
            val doneText = result.note ?: when {
                result.failed > 0 ->
                    applicationContext.getString(
                        R.string.status_done_with_errors,
                        result.found, result.uploaded, result.failed, result.lastError,
                    )
                result.uploaded > 0 ->
                    applicationContext.getString(R.string.status_done, result.found, result.uploaded)
                else ->
                    applicationContext.getString(R.string.status_nothing_new)
            }
            SyncNotifier.finish(applicationContext, doneText)
            Result.success(workDataOf(KEY_FINAL_TEXT to doneText))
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
            setProgress(
                workDataOf(
                    KEY_PROGRESS_CURRENT to -1L,
                    KEY_PROGRESS_TOTAL to -1L,
                    KEY_ERROR_TEXT to (e.message ?: "Sync failed"),
                ),
            )
            // Retry with backoff on network errors.
            Result.retry()
        }
    }

    companion object {
        const val EXTRA_TARGET_IDS = "target_ids"
        const val KEY_PROGRESS_CURRENT = "progress_current"
        const val KEY_PROGRESS_TOTAL = "progress_total"
        const val KEY_ERROR_TEXT = "error_text"
        const val KEY_FINAL_TEXT = "final_text"
    }
}