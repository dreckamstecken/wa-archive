package org.dreckamstecken.waarchive

import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import org.dreckamstecken.waarchive.util.Logger

/** Shows the in-app log — mainly for diagnosing sync failures and crashes. */
class LogsActivity : AppCompatActivity() {

    private lateinit var logView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_logs)

        logView = findViewById(R.id.log_text)
        val scroll = findViewById<ScrollView>(R.id.log_scroll)
        render()
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }

        findViewById<Button>(R.id.clear_button).setOnClickListener {
            Logger.clear()
            render()
        }
    }

    private fun render() {
        logView.text = Logger.dump().ifEmpty { getString(R.string.logs_empty) }
    }
}