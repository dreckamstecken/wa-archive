package org.dreckamstecken.waarchive

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.dreckamstecken.waarchive.settings.SettingsActivity
import org.dreckamstecken.waarchive.sync.SyncManager
import org.dreckamstecken.waarchive.sync.SyncWorker
import org.dreckamstecken.waarchive.target.TargetRegistry
import java.util.concurrent.TimeUnit

class MainActivity : ComponentActivity() {

    private lateinit var statusView: TextView
    private lateinit var syncButton: Button
    private lateinit var cancelButton: Button
    private lateinit var targetsTitle: TextView
    private lateinit var targetSelection: LinearLayout
    private val targetCheckBoxes = mutableMapOf<String, CheckBox>()
    private var syncJob: Job? = null

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
            if (grants.values.any { it }) sync() else setStatus(R.string.permission_rationale)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusView = findViewById(R.id.status)
        syncButton = findViewById(R.id.sync_button)
        cancelButton = findViewById(R.id.cancel_button)
        targetsTitle = findViewById(R.id.targets_title)
        targetSelection = findViewById(R.id.target_selection)
        val settingsButton = findViewById<Button>(R.id.settings_button)

        TargetRegistry.load(this)
        scheduleBackgroundSync()

        syncButton.setOnClickListener {
            if (hasMediaPermission()) sync() else permissionLauncher.launch(requiredPermissions())
        }
        cancelButton.setOnClickListener { syncJob?.cancel() }
        settingsButton.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
    }

    /** Refresh the checkbox list on (re)entry — targets may have changed in Settings. */
    override fun onResume() {
        super.onResume()
        renderTargetSelection()
    }

    private fun renderTargetSelection() {
        TargetRegistry.load(this)
        targetSelection.removeAllViews()
        targetCheckBoxes.clear()
        targetsTitle.visibility = if (TargetRegistry.all.isEmpty()) View.GONE else View.VISIBLE
        if (TargetRegistry.all.isEmpty()) {
            statusView.setText(R.string.no_targets)
            return
        }
        TargetRegistry.all.forEach { target ->
            CheckBox(this).apply {
                text = target.name
                isChecked = true
                targetSelection.addView(this)
            }.also { targetCheckBoxes[target.id] = it }
        }
    }

    private fun sync() {
        val selected = targetCheckBoxes.filterValues { it.isChecked }.keys.toSet()
        if (selected.isEmpty() && targetCheckBoxes.isNotEmpty()) {
            setStatus(R.string.no_targets_selected)
            return
        }
        syncButton.isEnabled = false
        cancelButton.isEnabled = true
        setStatus(R.string.status_syncing)
        syncJob = lifecycleScope.launch {
            try {
                val count = runCatching {
                    SyncManager.sync(this@MainActivity, selected.ifEmpty { null }) { setStatus(it) }
                }
                count.onFailure {
                    if (it is CancellationException) setStatus(R.string.status_cancelled)
                    else setStatus(it.message ?: "Sync failed")
                }
            } finally {
                syncButton.isEnabled = true
                cancelButton.isEnabled = false
                syncJob = null
            }
        }
    }

    private fun scheduleBackgroundSync() {
        val request = PeriodicWorkRequestBuilder<SyncWorker>(12, TimeUnit.HOURS).build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "wa-archive-sync",
            androidx.work.ExistingPeriodicWorkPolicy.KEEP,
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

    private fun requiredPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_AUDIO,
            )
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
}