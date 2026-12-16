package org.dreckamstecken.waarchive.util

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Append-only in-app log. Every entry goes into an in-memory ring buffer
 * and to filesDir/app.log, so crashes (surviving via the uncaught exception
 * handler) can be inspected after a restart.
 */
object Logger {

    private const val MAX_ENTRIES = 1000
    private const val MAX_FILE_BYTES = 256 * 1024

    private val dateFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val entries = ArrayDeque<String>()
    private var logFile: File? = null

    fun init(context: Context) {
        val file = File(context.filesDir, "app.log")
        logFile = file
        // Keep an oversized log readable: truncate to the newest entries.
        runCatching {
            if (file.length() > MAX_FILE_BYTES) {
                file.writeText(file.readLines().takeLast(MAX_ENTRIES).joinToString("\n"))
            }
            file.takeIf { it.exists() }?.readLines()?.takeLast(MAX_ENTRIES)
                ?.forEach { entries.addLast(it) }
        }
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            log("CRASH", "Uncaught on ${thread.name}: ${e.javaClass.simpleName}: ${e.message}")
            e.stackTrace.take(20).forEach { log("CRASH", "\tat $it") }
            previous?.uncaughtException(thread, e)
        }
    }

    fun log(scope: String, message: String) {
        val line = "${dateFormat.format(Date())} $scope: $message"
        synchronized(entries) {
            entries.addLast(line)
            while (entries.size > MAX_ENTRIES) entries.removeFirst()
        }
        runCatching { logFile?.appendText(line + "\n") }
    }

    fun dump(): String = synchronized(entries) { entries.joinToString("\n") }

    fun clear() {
        synchronized(entries) { entries.clear() }
        runCatching { logFile?.writeText("") }
    }
}