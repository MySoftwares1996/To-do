package com.mysoftwares.todo

import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Saves the error of a crash on the phone (last 5), so a bug report can come with the real message.
 * Nothing is sent anywhere; the user shares the log from Alarm log → Share.
 */
object CrashLog {
    private fun dir(c: Context) = File(c.filesDir, "crash").apply { mkdirs() }

    fun install(app: Context) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val stamp = SimpleDateFormat("yyyy-MM-dd_HHmmss", Locale.US).format(Date())
                File(dir(app), "crash_$stamp.txt").writeText(
                    "Time: ${Date()}\nThread: ${thread.name}\nApp: ${BuildConfig.VERSION_NAME}\n" +
                        "Device: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n\n" +
                        error.stackTraceToString().take(8_000)
                )
                dir(app).listFiles()?.sortedBy { it.name }?.dropLast(5)?.forEach { it.delete() }
            }
            previous?.uncaughtException(thread, error)
        }
    }

    fun all(c: Context): List<File> = dir(c).listFiles()?.sortedByDescending { it.name }.orEmpty()
    fun clear(c: Context) = dir(c).listFiles()?.forEach { it.delete() }
}
