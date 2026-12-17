package com.kiftd.app.util

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * File logger: every line goes to logcat (tag "kiftd") and to
 * filesDir/logs/kiftd.log so issues can be diagnosed without adb.
 * Use the export action in the browse toolbar to copy the log into the
 * public Download folder for sharing; crashes export automatically.
 */
object Logger {
    private const val TAG = "kiftd"
    private const val MAX_FILE_BYTES = 512 * 1024

    private val timeFmt = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
    private val nameFmt = SimpleDateFormat("MMdd-HHmmss", Locale.US)
    private val lock = Any()
    private var file: File? = null

    fun init(context: Context) {
        val dir = File(context.filesDir, "logs").apply { mkdirs() }
        val f = File(dir, "kiftd.log")
        if (f.exists() && f.length() > MAX_FILE_BYTES) {
            val prev = File(dir, "kiftd.prev.log")
            prev.delete()
            f.renameTo(prev)
        }
        file = f
    }

    fun d(tag: String, msg: String) = log(Log.DEBUG, tag, msg, null)

    fun i(tag: String, msg: String) = log(Log.INFO, tag, msg, null)

    fun w(tag: String, msg: String) = log(Log.WARN, tag, msg, null)

    fun e(tag: String, msg: String, tr: Throwable? = null) = log(Log.ERROR, tag, msg, tr)

    private fun log(priority: Int, tag: String, msg: String, tr: Throwable?) {
        val level = when (priority) {
            Log.DEBUG -> "D"
            Log.INFO -> "I"
            Log.WARN -> "W"
            else -> "E"
        }
        val text = tr?.let { "$msg\n${it.stackTraceToString()}" } ?: msg
        val line = "${timeFmt.format(Date())} $level/$tag: $text"
        synchronized(lock) {
            try {
                file?.appendText(line + "\n")
            } catch (_: Throwable) {
            }
        }
        Log.println(priority, tag, text)
    }

    /** Copies the current log into the public Download folder. Returns the file name. */
    fun exportToDownloads(context: Context): Result<String> = synchronized(lock) {
        runCatching {
            val content = file?.readText() ?: ""
            require(content.isNotEmpty()) { "log is empty" }
            val name = "kiftd-log-${nameFmt.format(Date())}.txt"
            if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: error("MediaStore insert failed")
                resolver.openOutputStream(uri)?.use { it.write(content.toByteArray()) }
                    ?: error("openOutputStream failed")
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            } else {
                @Suppress("DEPRECATION")
                val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                if (!dir.exists()) dir.mkdirs()
                File(dir, name).writeText(content)
            }
            name
        }
    }
}

class CrashHandler(private val context: Context) : Thread.UncaughtExceptionHandler {
    private val systemHandler = Thread.getDefaultUncaughtExceptionHandler()

    override fun uncaughtException(thread: Thread, throwable: Throwable) {
        try {
            Logger.e("Crash", "thread=${thread.name}", throwable)
            Logger.exportToDownloads(context)
        } catch (_: Throwable) {
        }
        systemHandler?.uncaughtException(thread, throwable)
    }
}
