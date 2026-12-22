package org.dreckamstecken.waarchive.settings

import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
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
    private lateinit var listContainer: LinearLayout
    private lateinit var emptyLabel: TextView

    private var editingId: String? = null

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

        listContainer = findViewById(R.id.target_list)
        emptyLabel = findViewById(R.id.empty_targets)

        findViewById<Button>(R.id.save_button).setOnClickListener { save() }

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
                    SecureStore.delete(this@SettingsActivity, entry.id)
                    TargetRegistry.load(this@SettingsActivity)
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
        formSection.visibility = View.VISIBLE
    }

    private fun save() {
        val name = nameField.text.toString().trim()
        val url = urlField.text.toString().trim()
        if (name.isEmpty() || url.isEmpty()) return
        val entry = TargetEntry(
            id = editingId ?: UUID.randomUUID().toString(),
            type = "webdav",
            name = name,
            url = url,
            username = userField.text.toString().trim(),
            password = passField.text.toString(),
            remoteFolder = folderField.text.toString().trim(),
            network = if (networkSwitch.isChecked) "wifi" else "any",
        )
        SecureStore.save(this, entry)
        TargetRegistry.load(this)
        editingId = null
        formSection.visibility = View.GONE
        renderList()
    }
}