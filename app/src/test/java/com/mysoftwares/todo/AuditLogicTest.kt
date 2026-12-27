package com.mysoftwares.todo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** Faults found by reading the code line by line (no Android needed); each test failed before its fix. */
class AuditLogicTest {
    private val now = LocalDateTime.of(2026, 12, 7, 9, 0)

    @Test fun aLoneInchMarkInASheetDoesNotSwallowTheNextRows() {
        val r = CsvImport.parse("Title,Date\r\nBuy 5\" pipe,2027-01-20\r\nPay GST,2027-01-21\r\n", now = 0L, zone = ZoneId.of("Asia/Kolkata"))
        assertEquals(listOf("Buy 5\" pipe", "Pay GST"), r.tasks.map { it.title })
    }

    @Test fun skippedRowsHaveTheRowNumberOfTheSheet() {
        val r = CsvImport.parse("Title,Date\r\nPay GST,2027-01-21\r\n\r\n,\r\nPay TDS,someday\r\n", now = 0L, zone = ZoneId.of("Asia/Kolkata"))
        assertTrue(r.skipped.toString(), r.skipped.single().startsWith("Row 5 "))
    }

    @Test fun aDateThatDoesNotExistStaysInTheTitle() {
        val d = QuickAdd.parse("Pay rent 31/02/2027", now)
        assertEquals("Pay rent 31/02/2027", d.title); assertNull(d.whenAt)
        assertEquals("Audit 30 feb", QuickAdd.parse("Audit 30 feb", now).title)
        assertEquals("Audit feb 30", QuickAdd.parse("Audit feb 30", now).title)
        assertEquals("Room 45pm", QuickAdd.parse("Room 45pm", now).title)
        assertEquals("Meeting 32nd", QuickAdd.parse("Meeting 32nd", now).title)
    }

    @Test fun aSharedTitleCannotBecomeASheetFormula() {
        assertEquals("'=HYPERLINK(\"x\")", CsvImport.noFormula("=HYPERLINK(\"x\")"))
        assertEquals("'@cmd", CsvImport.noFormula("@cmd"))
        assertEquals("'-2+3+A1", CsvImport.noFormula("-2+3+A1"))
        assertEquals("-500", CsvImport.noFormula("-500"))
        assertEquals("Pay GST", CsvImport.noFormula("Pay GST"))
    }

    @Test fun pdfRowsNeverReachThePageNumber() {
        assertEquals(listOf(24, 24, 2), pdfPageSizes(List(50) { false }))
        assertEquals(emptyList<Int>(), pdfPageSizes(emptyList()))
        val sizes = pdfPageSizes(List(1000) { true })
        assertEquals(1000, sizes.sum())
        sizes.forEachIndexed { page, n -> // last baseline of a page: its top + rows before it + the note line
            assertTrue("page $page", (if (page == 0) 116 else 70) + (n - 1) * 30 + 12 <= 800)
        }
    }

    @Test fun impossibleTimesInADamagedBackupAreBroughtIntoRange() {
        val t = Backup.fromJson("""{"app":"OfficeToDo","tasks":[{"title":"x","dueAt":9223372036854775807,"startAt":-9000000000000000000,"repeat":"MONTHLY","snoozeUntil":-1}]}""").single()
        assertEquals(7_258_118_400_000L, t.dueAt)
        assertEquals(0L, t.startAt)
        assertEquals(0L, t.snoozeUntil)
        assertTrue(Recurrence.nextAfter(t.startAt, t.repeat, t.dueAt) != null)
    }

    @Test fun onlyTasksDatedTodayCountAsTodaysWork() {
        val start = 1_000_000L; val end = start + 86_400_000L
        fun done(due: Long, at: Long) = TaskDb.Done("x", "", dueAt = due, doneAt = at)
        val yesterdaysTickedThisMorning = done(start - 3_600_000L, start + 100)
        val tomorrowsTickedEarly = done(end + 100, start + 200)
        val todays = done(start + 500, start + 600)
        val todaysTickedYesterday = done(start + 500, start - 100)
        assertEquals(1, TaskAdapter.doneOfToday(listOf(yesterdaysTickedThisMorning, tomorrowsTickedEarly, todays, todaysTickedYesterday), start, end))
        assertEquals(0, TaskAdapter.doneOfToday(List(4) { yesterdaysTickedThisMorning }, start, end))
    }
}
