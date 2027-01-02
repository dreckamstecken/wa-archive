package org.dreckamstecken.waarchive

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Observer
import androidx.lifecycle.lifecycleScope
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.dreckamstecken.waarchive.settings.SecureStore
import org.dreckamstecken.waarchive.settings.SettingsActivity
import org.dreckamstecken.waarchive.sync.SyncWorker
import org.dreckamstecken.waarchive.target.TargetRegistry
import org.dreckamstecken.waarchive.target.webdav.WebDavClient
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    private lateinit var statusView: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var syncButton: Button
    private lateinit var cancelButton: Button
    /** Action to run once all required permissions are granted. */
    private var pendingAction: (() -> Unit)? = null
    private val stateObserver = Observer<List<WorkInfo>> { infos ->
        val running = infos.any {
            it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED
        }
        syncButton.isEnabled = !running
        cancelButton.isEnabled = running
        infos.firstOrNull {
            it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED
        }?.let { info ->
            val current = info.progress.getLong(SyncWorker.KEY_PROGRESS_CURRENT, -1)
            val total = info.progress.getLong(SyncWorker.KEY_PROGRESS_TOTAL, -1)
            // Per-file error text, same as the notification shows.
            val error = info.progress.getString(SyncWorker.KEY_ERROR_TEXT).orEmpty()
            if (total > 0) {
                progressBar.max = total.toInt()
                progressBar.progress = current.coerceAtLeast(0).toInt()
                progressBar.visibility = View.VISIBLE
                if (error.isNotEmpty()) {
                    statusView.text = error
                } else {
                    // Numeric progress, same numbers as the notification.
                    statusView.text = getString(R.string.sync_progress, current.toInt(), total.toInt())
                }
            } else {
                // Scan phase (no total yet) — show indeterminate bar.
                progressBar.isIndeterminate = true
                progressBar.visibility = View.VISIBLE
                if (error.isNotEmpty()) {
                    statusView.text = error
                } else {
                    statusView.setText(R.string.status_scanning)
                }
            }
        } ?: run {
            progressBar.visibility = View.GONE
            // Show the final summary text, matching the notification.
            infos.firstOrNull {
                it.state == WorkInfo.State.SUCCEEDED || it.state == WorkInfo.State.FAILED
            }?.outputData?.getString(SyncWorker.KEY_FINAL_TEXT)?.let { final ->
                statusView.text = final
            }
        }
    }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
            if (grants.values.any { it }) {
                requestAccess()
            } else {
                setStatus(R.string.permission_rationale)
            }
        }

    /** Returns from the "all files access" settings screen. */
    private val allFilesLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (hasAllFilesAccess()) pendingAction?.invoke()
            else setStatus(R.string.all_files_rationale)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusView = findViewById(R.id.status)
        progressBar = findViewById(R.id.progress_bar)
        syncButton = findViewById(R.id.sync_button)
        cancelButton = findViewById(R.id.cancel_button)
        val settingsButton = findViewById<Button>(R.id.settings_button)

        TargetRegistry.load(this)
        scheduleAllTargets(this)

        syncButton.setOnClickListener {
            TargetRegistry.load(this)
            val targets = TargetRegistry.all
            if (targets.isEmpty()) {
                setStatus(R.string.no_targets)
            } else {
                showTargetDialog(targets)
            }
        }
        cancelButton.setOnClickListener {
            WorkManager.getInstance(this).cancelUniqueWork(MANUAL_SYNC_NAME)
        }
        settingsButton.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        // Keep sync/cancel buttons in sync with the actual worker state,
        // including after the process was restarted mid-sync.
        WorkManager.getInstance(this)
            .getWorkInfosForUniqueWorkLiveData(MANUAL_SYNC_NAME)
            .observeForever(stateObserver)
    }

    companion object {
        private const val MANUAL_SYNC_NAME = "wa-archive-manual-sync"

        /** Work name of a target's periodic job. */
        fun syncWorkName(targetId: String) = "wa-archive-sync-$targetId"

        /**
         * Schedules one periodic sync job per configured target ("hourly",
         * "daily" at [BackupTarget.syncHour], or "weekly" on Mondays).
         * Called from MainActivity.onCreate and after target edits so interval
         * changes take effect immediately.
         */
        fun scheduleAllTargets(context: Context) {
            TargetRegistry.load(context)
            val workManager = WorkManager.getInstance(context)
            TargetRegistry.all.forEach { target ->
                val (period, unit) = when (target.interval) {
                    "hourly" -> 1L to TimeUnit.HOURS
                    "weekly" -> 7L to TimeUnit.DAYS
                    else -> 24L to TimeUnit.HOURS
                }
                val request = PeriodicWorkRequestBuilder<SyncWorker>(period, unit)
                    .setInputData(
                        Data.Builder()
                            .putStringArray(SyncWorker.EXTRA_TARGET_IDS, arrayOf(target.id))
                            .build(),
                    )
                    .setConstraints(
                        androidx.work.Constraints.Builder()
                            // CONNECTED, not UNMETERED: a Wi-Fi flap (or a
                            // network entering "validating" state) used to
                            // cancel a running periodic worker mid-run, and
                            // Result.retry()'s growing backoff then stretched
                            // the gaps between runs to hours. Wi-Fi-only
                            // targets are filtered inside SyncManager instead
                            // (see isWifiConnected), so this stays network-
                            // type agnostic on purpose.
                            .setRequiredNetworkType(NetworkType.CONNECTED)
                            .setRequiresCharging(false)
                            .setRequiresBatteryNotLow(false)
                            .setRequiresDeviceIdle(false)
                            .build(),
                    )
                    .setInitialDelay(initialDelayUntilNextRun(target), TimeUnit.MILLISECONDS)
                    .build()
                workManager.enqueueUniquePeriodicWork(
                    syncWorkName(target.id),
                    // KEEP: re-launches don't restart an already-running sync.
                    // SettingsActivity cancels + reschedules after edits.
                    ExistingPeriodicWorkPolicy.KEEP,
                    request,
                )
            }
        }

        /** Milliseconds until this target's next run: [BackupTarget.syncHour]:00 today, tomorrow, or next Monday (weekly). */
        private fun initialDelayUntilNextRun(target: org.dreckamstecken.waarchive.target.BackupTarget): Long {
            val cal = java.util.Calendar.getInstance().apply {
                set(java.util.Calendar.HOUR_OF_DAY, target.syncHour)
                set(java.util.Calendar.MINUTE, 0)
                set(java.util.Calendar.SECOND, 0)
                set(java.util.Calendar.MILLISECOND, 0)
            }
            if (cal.timeInMillis <= System.currentTimeMillis()) {
                cal.add(if (target.interval == "weekly") java.util.Calendar.WEEK_OF_YEAR else java.util.Calendar.DAY_OF_YEAR, 1)
            }
            return cal.timeInMillis - System.currentTimeMillis()
        }
    }

    override fun onDestroy() {
        WorkManager.getInstance(this)
            .getWorkInfosForUniqueWorkLiveData(MANUAL_SYNC_NAME)
            .removeObserver(stateObserver)
        super.onDestroy()
    }

    /** Ask which targets to sync to — checkboxes, all ticked by default. */
    private fun showTargetDialog(targets: List<org.dreckamstecken.waarchive.target.BackupTarget>) {
        val names = targets.map { it.name }.toTypedArray()
        val checked = BooleanArray(targets.size) { true }
        AlertDialog.Builder(this)
            .setTitle(R.string.targets_title)
            .setMultiChoiceItems(names, checked) { _, which, isChecked -> checked[which] = isChecked }
            .setPositiveButton(R.string.sync_now) { _, _ ->
                val selected = targets.filterIndexed { i, _ -> checked[i] }.map { it.id }.toSet()
                if (selected.isEmpty()) {
                    setStatus(R.string.no_targets_selected)
                } else {
                    pendingAction = { runSync(selected) }
                    requestAccess()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /**
     * Starts the sync after checking certificate trust (TOFU): if a selected
     * target has an unknown fingerprint, ask whether to trust it first.
     */
    private fun runSync(selected: Set<String>) {
        if (selected.isEmpty()) {
            setStatus(R.string.no_targets_selected)
            return
        }
        val untrusted = TargetRegistry.all.firstOrNull { t ->
            t.baseUrl.isNotEmpty() &&
                hostOf(t.baseUrl)?.let { SecureStore.trustedFingerprint(this, it) } == null
        }
        val host = untrusted?.baseUrl?.let { hostOf(it) }
        if (untrusted == null || host == null) {
            setStatus(R.string.status_syncing)
            enqueueSync(selected)
            return
        }
        lifecycleScope.launch {
            val fingerprint = withContext(Dispatchers.IO) {
                WebDavClient.fetchFingerprint(untrusted.baseUrl).getOrNull()
            }
            if (fingerprint == null) {
                // Host unreachable entirely — let the sync attempt record the error.
                setStatus(R.string.status_syncing)
                enqueueSync(selected)
                return@launch
            }
            AlertDialog.Builder(this@MainActivity)
                .setTitle(R.string.trust_cert_title)
                .setMessage(getString(R.string.trust_cert_message, host, fingerprint))
                .setPositiveButton(R.string.trust_cert_yes) { _, _ ->
                    SecureStore.trustFingerprint(this@MainActivity, host, fingerprint)
                    TargetRegistry.load(this@MainActivity) // rebuild target with the trusted fingerprint
                    runSync(selected)
                }
                .setNegativeButton(R.string.trust_cert_no) { _, _ -> runSync(selected - untrusted.id) }
                .show()
        }
    }

    private fun hostOf(url: String): String? =
        runCatching { java.net.URI(url).host }.getOrNull()

    private fun enqueueSync(selected: Set<String>) {
        // Run through WorkManager: survives the process being killed in the
        // background, which used to abort manual syncs mid-upload.
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setInputData(
                Data.Builder()
                    // Data.Builder.put only accepts String/String[]/byte[]/Long —
                    // Kotlin's List (e.g. SingletonList) threw IllegalArgumentException.
                    .putStringArray(SyncWorker.EXTRA_TARGET_IDS, selected.toTypedArray())
                    .build(),
            )
            // Relaxed constraints: the old defaults (unmetered network + idle)
            // made the worker get cancelled ~10 min into every upload, which
            // restarted the whole sync. Now it just runs.
            .setConstraints(
                androidx.work.Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .setRequiresCharging(false)
                    .setRequiresBatteryNotLow(false)
                    .setRequiresDeviceIdle(false)
                    .build(),
            )
            .build()
        WorkManager.getInstance(this).enqueueUniqueWork(
            MANUAL_SYNC_NAME,
            // KEEP: a tap while a sync is already running must not cancel the
            // in-flight upload (REPLACE caused mid-upload JobCancellationException).
            ExistingWorkPolicy.KEEP,
            request,
        )
    }

    private fun setStatus(text: String) {
        statusView.post { statusView.text = text }
    }

    private fun setStatus(resId: Int) = setStatus(getString(resId))

    private fun hasMediaPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true // READ_EXTERNAL_STORAGE granted via manifest for ≤32; prompt covers it
        return requiredPermissions().all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }
    }

    /**
     * "All files access" (API 30+) — needed to read the `.crypt14` chat-DB
     * backups, which MediaStore does not index. Pre-R devices are covered by
     * READ_EXTERNAL_STORAGE.
     */
    private fun hasAllFilesAccess(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()

    /** Runs [pendingAction] once both media and all-files access are granted. */
    private fun requestAccess() {
        when {
            hasMediaPermission() && hasAllFilesAccess() -> pendingAction?.invoke()
            !hasMediaPermission() -> permissionLauncher.launch(requiredPermissions())
            else -> allFilesLauncher.launch(
                Intent(
                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:$packageName"),
                )
            )
        }
    }

    private fun requiredPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_AUDIO,
                Manifest.permission.POST_NOTIFICATIONS,
            )
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
}