package com.mysoftwares.todo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime

class SunPathTest {
    private fun range(now: String) = SunPath.range(LocalDateTime.parse(now), 600, 1170) { d: LocalDate -> d.dayOfWeek != DayOfWeek.SUNDAY }

    @Test fun pathIsTheRestOfTheWorkingDay() {
        val r = range("2026-12-26T11:02:30")
        assertEquals("2026-12-26T11:05", r.from.toString()); assertEquals("2026-12-26T19:30", r.to.toString())
        assertEquals("before work it starts with the work", "2026-12-26T10:00", range("2026-12-26T07:00").from.toString())
        assertEquals("late: the next working day", "2026-12-28T10:00", range("2026-12-26T18:45").from.toString())
        assertEquals("off day", "2026-12-28T10:00", range("2026-12-27T12:00").from.toString())
    }

    @Test fun everyPlaceIsAFutureQuarterHour() {
        val r = range("2026-12-26T11:02")
        for (i in 0..100) {
            val t = r.at(i / 100f)
            assertTrue(!t.isBefore(r.from) && !t.isAfter(r.to))
            assertTrue(t == r.from || t == r.to || t.minute % 15 == 0)
        }
        assertEquals(r.from, r.at(0f)); assertEquals(r.to, r.at(1f))
        assertEquals("the sun rests where the time is", "2026-12-26T14:15", r.at(r.fraction(LocalDateTime.parse("2026-12-26T14:15"))).toString())
    }

    @Test fun fingerToPlace() {
        assertEquals(0f, SunPath.fractionAt(-1f, 0.001f), 0.01f)
        assertEquals(0.5f, SunPath.fractionAt(0f, 1f), 0.001f)
        assertEquals(1f, SunPath.fractionAt(1f, -0.4f), 0f) // finger below the horizon
        assertEquals(0f, SunPath.fractionAt(-1f, -0.4f), 0f)
    }

    @Test fun skyIsSolidAndChanges() {
        val all = (0 until 1440 step 10).map { SunPath.sky(it) }
        assertTrue(all.all { (it.first ushr 24) == 255 && (it.second ushr 24) == 255 })
        assertTrue(all.distinct().size > 20)
    }
}
