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
}
