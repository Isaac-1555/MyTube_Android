package com.example.mytube.util

import android.content.Context
import android.content.pm.ApplicationInfo
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Debug-only, passive playback diagnostics.
 *
 * Disabled in release builds. Records small timestamped events in a bounded
 * in-memory ring and appends them to a file so a rare stall can be inspected
 * after it happens. Nothing here controls playback or changes app behaviour.
 */
object PlaybackDiagnostics {
    private const val TAG = "MyTubeDiag"
    private const val MAX_ENTRIES = 500
    private const val MAX_FILE_BYTES = 256 * 1024L

    @Volatile
    var enabled: Boolean = false
        private set

    private val entries = ArrayDeque<String>()
    private val stamp = ThreadLocal.withInitial { SimpleDateFormat("HH:mm:ss.SSS", Locale.US) }
    private var logFile: File? = null
    private val io = Executors.newSingleThreadExecutor()

    fun init(context: Context) {
        enabled = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (!enabled) return
        val app = context.applicationContext
        logFile = File(app.filesDir, "playback_diagnostics.log")
        io.execute {
            runCatching {
                val f = logFile ?: return@runCatching
                if (f.length() > MAX_FILE_BYTES) {
                    val text = f.readText()
                    f.writeText(text.takeLast((MAX_FILE_BYTES / 2).toInt()))
                }
            }
        }
        record("diagnostics started")
    }

    fun record(event: String) {
        if (!enabled) return
        val line = "${stamp.get()!!.format(Date())} $event"
        synchronized(entries) {
            entries.addLast(line)
            while (entries.size > MAX_ENTRIES) entries.removeFirst()
        }
        Log.d(TAG, line)
        val f = logFile ?: return
        io.execute {
            runCatching { f.appendText(line + "\n") }
        }
    }

    fun dump(): String {
        if (!enabled) return ""
        return synchronized(entries) { entries.joinToString("\n") }
    }

    fun clear() {
        if (!enabled) return
        synchronized(entries) { entries.clear() }
        val f = logFile ?: return
        io.execute { runCatching { f.writeText("") } }
        record("diagnostics cleared")
    }
}
