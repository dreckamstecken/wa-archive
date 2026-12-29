package org.dreckamstecken.waarchive.settings

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Bundle
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.work.WorkManager
import org.dreckamstecken.waarchive.LogsActivity
import org.dreckamstecken.waarchive.MainActivity
import org.dreckamstecken.waarchive.R
import org.dreckamstecken.waarchive.target.TargetRegistry
import java.util.UUID

/**
 * CRUD UI for backup targets. Only the WebDAV type exists so far;
 * SMB/SFTP/USB/S3 will add more type options later.
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var formSection: View
    private lateinit var nameField: EditText
    private lateinit var urlField: EditText
    private lateinit var userField: EditText
    private lateinit var passField: EditText
    private lateinit var folderField: EditText
    private lateinit var networkSwitch: Switch
    private lateinit var intervalGroup: RadioGroup
    private lateinit var syncHourSpinner: Spinner
    private lateinit var retentionSpinner: Spinner
    private lateinit var listContainer: LinearLayout
    private lateinit var emptyLabel: TextView

    private var editingId: String? = null

    private val activeGreen = Color.parseColor("#4CAF50")

    // Re-evaluate the switch colour whenever connectivity changes.
    private val wifiCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = updateWifiSwitch()
        override fun onLost(network: Network) = updateWifiSwitch()
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) =
            updateWifiSwitch()
    }

    private fun isOnWifi(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) } ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    /** Green only while the switch is on AND the phone is actually on Wi-Fi. */
    private fun updateWifiSwitch() {
        if (!::networkSwitch.isInitialized) return
        val active = networkSwitch.isChecked && isOnWifi()
        val tint = if (active) ColorStateList.valueOf(activeGreen) else null
        networkSwitch.thumbTintList = tint
        networkSwitch.trackTintList = tint
    }

    override fun onStart() {
        super.onStart()
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        cm.registerNetworkCallback(
            android.net.NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build(),
            wifiCallback,
        )
        updateWifiSwitch()
    }

    override fun onStop() {
        super.onStop()
        (getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager)
            .unregisterNetworkCallback(wifiCallback)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        formSection = findViewById(R.id.form_section)
        nameField = findViewById(R.id.field_name)
        urlField = findViewById(R.id.field_url)
        userField = findViewById(R.id.field_username)
        passField = findViewById(R.id.field_password)
        folderField = findViewById(R.id.field_folder)
        networkSwitch = findViewById(R.id.network_switch)
        networkSwitch.setOnCheckedChangeListener { _, _ -> updateWifiSwitch() }
        intervalGroup = findViewById(R.id.interval_group)
        syncHourSpinner = findViewById(R.id.sync_hour_spinner)

        // Hours 00:00..23:00 for the "run at" spinner.
        val hours = (0..23).map { String.format("%02d:00", it) }
        val spinnerAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, hours)
        spinnerAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        syncHourSpinner.adapter = spinnerAdapter

        // How many old (dated) chat-DB backups to keep: 1..10.
        val retentionOptions = (1..10).map { it.toString() }
        val retentionAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, retentionOptions)
        retentionAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        retentionSpinner = findViewById(R.id.retention_spinner)
        retentionSpinner.adapter = retentionAdapter

        listContainer = findViewById(R.id.target_list)
        emptyLabel = findViewById(R.id.empty_targets)

        findViewById<Button>(R.id.save_button).setOnClickListener { save() }
        findViewById<Button>(R.id.logs_button).setOnClickListener {
            startActivity(Intent(this, LogsActivity::class.java))
        }

        val darkSwitch = findViewById<Switch>(R.id.dark_mode_switch)
        darkSwitch.isChecked = ThemePreference.isDark(this)
        darkSwitch.setOnCheckedChangeListener { _, checked ->
            ThemePreference.setDark(this, checked)
            recreate()
        }
        findViewById<Button>(R.id.add_button).setOnClickListener {
            editingId = null
            nameField.text = null
            urlField.text = null
            userField.text = null
            passField.text = null
            folderField.text = null
            networkSwitch.isChecked = false
            updateWifiSwitch()
            intervalGroup.check(R.id.interval_daily)
            syncHourSpinner.setSelection(3)
            retentionSpinner.setSelection(2) // default: keep 3 old backups
            formSection.visibility = View.VISIBLE
        }
        findViewById<Button>(R.id.cancel_button).setOnClickListener {
            formSection.visibility = View.GONE
        }

        renderList()
    }

    private fun renderList() {
        listContainer.removeAllViews()
        val entries = SecureStore.targets(this)
        emptyLabel.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE

        entries.forEach { entry ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                )
            }
            val label = TextView(this).apply {
                text = "${entry.name}\n${entry.url}"
                layoutParams = LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                textSize = 14f
                setOnClickListener { edit(entry) }
            }
            val deleteButton = Button(this).apply {
                text = context.getString(R.string.delete)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                )
                setOnClickListener {
                    WorkManager.getInstance(this@SettingsActivity)
                        .cancelUniqueWork(MainActivity.syncWorkName(entry.id))
                    SecureStore.delete(this@SettingsActivity, entry.id)
                    TargetRegistry.load(this@SettingsActivity)
                    MainActivity.scheduleAllTargets(this@SettingsActivity)
                    renderList()
                }
            }
            row.addView(label)
            row.addView(deleteButton)
            listContainer.addView(row)
        }
    }

    private fun edit(entry: TargetEntry) {
        editingId = entry.id
        nameField.setText(entry.name)
        urlField.setText(entry.url)
        userField.setText(entry.username)
        passField.setText(entry.password)
        folderField.setText(entry.remoteFolder)
        networkSwitch.isChecked = entry.network == "wifi"
        updateWifiSwitch()
        intervalGroup.check(
            when (entry.interval) {
                "hourly" -> R.id.interval_hourly
                "weekly" -> R.id.interval_weekly
                else -> R.id.interval_daily
            },
        )
        syncHourSpinner.setSelection(entry.syncHour.coerceIn(0, 23))
        retentionSpinner.setSelection((entry.retention - 1).coerceIn(0, 9))
        formSection.visibility = View.VISIBLE
    }

    private fun save() {
        val name = nameField.text.toString().trim()
        val url = urlField.text.toString().trim()
        if (name.isEmpty() || url.isEmpty()) return
        val interval = when (intervalGroup.checkedRadioButtonId) {
            R.id.interval_hourly -> "hourly"
            R.id.interval_weekly -> "weekly"
            else -> "daily"
        }
        val entry = TargetEntry(
            id = editingId ?: UUID.randomUUID().toString(),
            type = "webdav",
            name = name,
            url = url,
            username = userField.text.toString().trim(),
            password = passField.text.toString(),
            remoteFolder = folderField.text.toString().trim(),
            network = if (networkSwitch.isChecked) "wifi" else "any",
            interval = interval,
            syncHour = syncHourSpinner.selectedItemPosition.coerceIn(0, 23),
            retention = retentionSpinner.selectedItemPosition.coerceIn(0, 9) + 1,
        )
        SecureStore.save(this, entry)
        TargetRegistry.load(this)
        // Apply the new schedule immediately (KEEP policy keeps a running
        // sync untouched; only the queued periodic work is replaced).
        WorkManager.getInstance(this).cancelUniqueWork(MainActivity.syncWorkName(entry.id))
        MainActivity.scheduleAllTargets(this)
        editingId = null
        formSection.visibility = View.GONE
        renderList()
    }
}