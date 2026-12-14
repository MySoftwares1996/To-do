package com.mysoftwares.todo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime

class QuickAddTest {
    // Monday 7 Dec 2026, 9:00
    private val now = LocalDateTime.of(2026, 12, 7, 9, 0)

    @Test fun dayOfMonthTimeAndRepeat() {
        val d = QuickAdd.parse("GST filing 20th 11am monthly", now)
        assertEquals("GST filing", d.title)
        assertEquals(LocalDateTime.of(2026, 12, 20, 11, 0), d.whenAt)
        assertEquals(Repeat.MONTHLY, d.repeat)
    }

    @Test fun tomorrowTimeAndPriority() {
        val d = QuickAdd.parse("call bank tomorrow 5:30pm !!!", now)
        assertEquals("call bank", d.title)
        assertEquals(LocalDateTime.of(2026, 12, 8, 17, 30), d.whenAt)
        assertEquals(Priority.HIGH, d.priority)
    }

    @Test fun everyNDays() {
        val d = QuickAdd.parse("pay rent every 15 days", now)
        assertEquals("pay rent", d.title)
        assertEquals(Repeat.EVERY_N_DAYS, d.repeat)
        assertEquals(15, d.param)
    }

    @Test fun monthNameDateAndWeekday() {
        assertEquals(LocalDateTime.of(2027, 1, 5, 10, 0), QuickAdd.parse("audit 5 jan", now).whenAt)
        assertEquals(LocalDateTime.of(2026, 12, 11, 10, 0), QuickAdd.parse("review report fri", now).whenAt)
    }

    @Test fun plainTitleStaysUntouched() {
        val d = QuickAdd.parse("Buy stationery", now)
        assertEquals("Buy stationery", d.title)
        assertNull(d.whenAt)
        assertFalse(d.hasWhen)
        assertEquals(Repeat.NONE, d.repeat)
    }

    @Test fun onlyTimeMeansTodayOrTomorrow() {
        assertEquals(LocalDateTime.of(2026, 12, 7, 17, 0), QuickAdd.parse("send mail at 5pm", now).whenAt)
        assertEquals(LocalDateTime.of(2026, 12, 8, 8, 0), QuickAdd.parse("send mail 8am", now).whenAt)
    }
}
