package com.android.casipong.chesstify.core.diagnostics

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Temporary latency trace for the capture -> sync -> analysis -> arrow pipeline.
 *
 * Every stage records one line with a wall-clock timestamp so it can be correlated with the
 * move on screen. Lines are buffered and flushed to an app-specific text file every 500ms on a
 * dedicated thread, so the capture/engine threads never block on storage I/O.
 *
 * The file lives at:
 * `Android/data/<package>/files/diagnostics/chesstify-perf.txt`
 *
 * The main screen can share or copy it, which avoids needing adb.
 */
object PerfLog {

    private const val FILE_NAME = "chesstify-perf.txt"
    private const val DIR_NAME = "diagnostics"
    private const val MAX_FILE_BYTES = 2_000_000L
    private const val FLUSH_INTERVAL_MS = 500L
    private const val MAX_PENDING_CHARS = 128 * 1024

    private val lock = Any()
    private val pending = StringBuilder(8 * 1024)
    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private var logFile: File? = null
    private var writerHandler: Handler? = null
    private var flushScheduled = false

    private val flushRunnable = Runnable {
        flush()
        synchronized(lock) {
            flushScheduled = false
            if (pending.isNotEmpty()) scheduleFlushLocked()
        }
    }

    fun initialize(context: Context) {
        synchronized(lock) {
            if (logFile != null) return
            val file = resolveLogFile(context)
            runCatching {
                file.parentFile?.mkdirs()
                // Keep the file bounded across long sessions; truncate rather than grow forever.
                if (file.length() > MAX_FILE_BYTES) file.writeText("")
                file.appendText("===== session ${timeFormat.format(Date())} =====\n")
            }
            logFile = file
            if (writerHandler == null) {
                val thread = HandlerThread("ChesstifyPerfLog").apply { start() }
                writerHandler = Handler(thread.looper)
            }
        }
    }

    fun resolveLogFile(context: Context): File {
        val appContext = context.applicationContext
        val base = appContext.getExternalFilesDir(null) ?: appContext.filesDir
        return File(File(base, DIR_NAME), FILE_NAME)
    }

    fun describeLogPath(context: Context): String = resolveLogFile(context).absolutePath

    fun readLogText(context: Context): String =
        runCatching {
            flushNow()
            resolveLogFile(context).readText()
        }.getOrDefault("")

    /** Drains buffered lines synchronously. Call from a background thread. */
    fun flushNow() {
        flush()
    }

    fun d(tag: String, message: String) {
        Log.d(tag, message)
        append(message)
    }

    private fun append(message: String) {
        synchronized(lock) {
            if (logFile == null) return
            pending.append(timeFormat.format(Date())).append(' ').append(message).append('\n')
            if (pending.length > MAX_PENDING_CHARS) {
                // The writer could not keep up; keep the newest lines rather than growing forever.
                pending.delete(0, pending.length - MAX_PENDING_CHARS)
            }
            scheduleFlushLocked()
        }
    }

    private fun scheduleFlushLocked() {
        val handler = writerHandler ?: return
        if (flushScheduled) return
        flushScheduled = true
        handler.postDelayed(flushRunnable, FLUSH_INTERVAL_MS)
    }

    private fun flush() {
        val batch: String
        val file: File
        synchronized(lock) {
            file = logFile ?: return
            if (pending.isEmpty()) return
            batch = pending.toString()
            pending.setLength(0)
        }
        runCatching {
            if (file.length() > MAX_FILE_BYTES) file.writeText("")
            file.appendText(batch)
        }.onFailure { Log.w("ChesstifyPerf", "Perf log flush failed", it) }
    }
}
