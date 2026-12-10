package com.mysoftwares.todo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.GZIPOutputStream

class SafetyTest {
    @Test fun fixedNotificationIdsNeverClash() {
        // two notifications with the same id replace (or remove) each other
        assertEquals(NotificationIds.ALL.size, NotificationIds.ALL.toSet().size)
        // and stay far above the per-task ids (task id, 1,000,000 + task id)
        assertTrue(NotificationIds.ALL.all { it > 2_000_000_000 })
    }

    @Test fun sampleCsvAlwaysReadsCleanly() {
        val r = CsvImport.parse(CsvImport.sample(java.time.LocalDate.of(2031, 5, 3)), now = 0L)
        assertEquals(3, r.tasks.size)
        assertEquals(emptyList<String>(), r.skipped)
    }

    @Test fun sharedMessageThatUnzipsToTooMuchIsRejected() {
        val big = ByteArray(300_000) { 'a'.code.toByte() }            // zips to a few hundred bytes
        val zipped = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(big) } }.toByteArray()
        val token = "mytodo1:" + Base64.getUrlEncoder().withoutPadding().encodeToString(zipped)
        assertNull(TaskShare.decode(token))
    }
}
