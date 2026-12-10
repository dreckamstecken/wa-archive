package org.dreckamstecken.waarchive

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import kotlinx.coroutines.launch
import org.dreckamstecken.waarchive.settings.SettingsActivity
import org.dreckamstecken.waarchive.sync.SyncManager
import org.dreckamstecken.waarchive.sync.SyncWorker
import org.dreckamstecken.waarchive.target.TargetRegistry
import java.util.concurrent.TimeUnit

class MainActivity : ComponentActivity() {

    private lateinit var statusView: TextView
    private lateinit var syncButton: Button

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
            if (grants.values.any { it }) sync() else setStatus(R.string.permission_rationale)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusView = findViewById(R.id.status)
        syncButton = findViewById(R.id.sync_button)
        val settingsButton = findViewById<Button>(R.id.settings_button)

        TargetRegistry.load(this)
        scheduleBackgroundSync()

        if (TargetRegistry.all.isEmpty()) statusView.setText(R.string.no_targets)

        syncButton.setOnClickListener {
            if (hasMediaPermission()) sync() else permissionLauncher.launch(requiredPermissions())
        }
        settingsButton.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
    }

    private fun sync() {
        syncButton.isEnabled = false
        setStatus(R.string.status_syncing)
        lifecycleScope.launch {
            val count = runCatching { SyncManager.sync(this@MainActivity) { setStatus(it) } }
            syncButton.isEnabled = true
            count.onFailure { setStatus(it.message ?: "Sync failed") }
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