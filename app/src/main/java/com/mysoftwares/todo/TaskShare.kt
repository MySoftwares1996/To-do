package com.mysoftwares.todo

import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Sharing a task through WhatsApp / email / SMS: the message contains a readable summary and one
 * compact line "mytodo1:…" that My To do on the other phone turns back into a task.
 */
object TaskShare {
    private const val PREFIX = "mytodo1:"
    private val TOKEN = Regex("""mytodo1:([A-Za-z0-9_-]+)""")

    fun encode(task: Task): String {
        val plain = Backup.toJson(listOf(task.copy(id = 0, attachments = emptyList(), done = false, snoozeUntil = 0, rangFor = 0)))
        val bytes = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(plain.toByteArray(Charsets.UTF_8)) } }.toByteArray()
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    /** The task inside a shared message, or null if the text has no My To do line. */
    fun decode(text: String): Task? {
        val m = TOKEN.find(text) ?: return null
        return runCatching {
            val bytes = Base64.getUrlDecoder().decode(m.groupValues[1])
            if (bytes.size > 100_000) return null
            // read at most 200 KB after unzipping: a crafted message must not be able to exhaust memory
            val plain = GZIPInputStream(bytes.inputStream()).use { zin ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(8192)
                while (true) {
                    val n = zin.read(buf); if (n < 0) break
                    if (out.size() + n > 200_000) return null
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }.toString(Charsets.UTF_8)
            Backup.fromJson(plain).firstOrNull()
        }.getOrNull()
    }
}
