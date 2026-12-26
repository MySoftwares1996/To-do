package com.mysoftwares.todo

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import java.io.File

/** Files (photo, PDF…) attached to a task, kept in the app's own folder. */
object Attachments {
    private const val MAX_BYTES = 25L * 1024 * 1024

    private fun dir(c: Context) = File(c.filesDir, "attachments").apply { mkdirs() }
    fun file(c: Context, stored: String) = File(dir(c), stored)

    /** "1733650000000_invoice.pdf" → "invoice.pdf" */
    fun displayName(stored: String) = stored.substringAfter('_', stored)

    /** Copies the chosen file into the app. Returns the stored name, or null if it cannot be read or is too big. */
    fun import(c: Context, uri: Uri): String? = try {
        val name = c.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: uri.lastPathSegment ?: "file"
        val safe = name.replace(Regex("[^A-Za-z0-9._ -]"), "_").takeLast(80)
        val stored = "${System.currentTimeMillis()}_$safe"
        val out = file(c, stored)
        var total = 0L
        try { c.contentResolver.openInputStream(uri)?.use { input ->
            out.outputStream().use { o ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf); if (n < 0) break
                    total += n
                    if (total > MAX_BYTES) { throw java.io.IOException("too big") }
                    o.write(buf, 0, n)
                }
            }
        } ?: throw java.io.IOException("cannot open")
        } catch (e: Exception) { out.delete(); throw e } // no half-copied file is left behind
        stored
    } catch (_: Exception) { null }

    fun delete(c: Context, stored: String) { runCatching { file(c, stored).delete() } }

    /** Not needed by this task any more: it goes at the next [sweep], a day from now, unless a task still uses it. */
    fun touch(c: Context, stored: String) { runCatching { file(c, stored).setLastModified(System.currentTimeMillis()) } }

    /** Deletes files that no task uses and that have been left alone for a day. */
    fun sweep(c: Context, tasks: List<Task>) {
        val used = tasks.flatMapTo(HashSet()) { it.attachments }
        val dayAgo = System.currentTimeMillis() - 24 * 3_600_000L
        dir(c).listFiles()?.forEach { if (it.name !in used && it.lastModified() < dayAgo) it.delete() }
    }

    fun open(activity: Activity, stored: String): Boolean {
        val f = file(activity, stored)
        if (!f.exists()) return false
        val ext = f.name.substringAfterLast('.', "").lowercase() // also for names with spaces
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", f)
        return runCatching {
            activity.startActivity(
                Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        }.isSuccess
    }
}
