package com.mysoftwares.todo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

class AlarmLogicTest {
    private val min = 60_000L
    private val now = System.currentTimeMillis()
    private val workday = { d: LocalDate -> d.dayOfWeek != DayOfWeek.SUNDAY }
    private fun nag(now: String, due: String?, quiet: (Int) -> Boolean = { false }) = AlarmLogic.nagTime(
        LocalDateTime.parse(now), due?.let { LocalDateTime.parse(it) }, 10, 10 * 60, 19 * 60 + 30, workday, quiet).toString()

    // 2026-12-26 is a Saturday (working day here), the 27th a Sunday
    @Test fun onlyALaterDayMovesTheTask() {
        fun ms(t: String) = LocalDateTime.parse(t).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val today = ms("2027-01-01T16:43")
        val overdue = ms("2026-12-29T16:20")
        assertTrue(AlarmLogic.movesDay(overdue, ms("2027-01-06T10:00"), today))
        assertTrue(AlarmLogic.movesDay(overdue, ms("2027-01-02T00:05"), today))
        assertFalse("later today only rings later", AlarmLogic.movesDay(overdue, ms("2027-01-01T18:00"), today))
        assertFalse("ringing again on the due day keeps the date", AlarmLogic.movesDay(ms("2027-01-06T09:00"), ms("2027-01-06T11:00"), today))
    }

    @Test fun nagStaysInsideWorkingHours() {
        assertEquals("2026-12-26T11:10", nag("2026-12-26T11:00", "2026-12-26T10:30"))
        assertEquals("evening goes to the next working morning", "2026-12-28T10:00", nag("2026-12-26T19:25", "2026-12-26T10:30"))
        assertEquals("before work waits for the start of work", "2026-12-26T10:00", nag("2026-12-26T02:00", "2026-12-25T10:30"))
        assertEquals("off day waits for the next working day", "2026-12-28T10:00", nag("2026-12-27T12:00", "2026-12-26T10:30"))
    }

    @Test fun lateTaskNagsForOneHourOnly() {
        assertEquals("2026-12-25T21:13", nag("2026-12-25T21:03", "2026-12-25T21:00"))
        assertEquals("2026-12-26T10:00", nag("2026-12-25T21:55", "2026-12-25T21:00"))
        assertEquals("quiet hours stay quiet", "2026-12-26T10:00", nag("2026-12-25T21:03", "2026-12-25T21:00") { it >= 21 * 60 })
    }

    @Test fun nagsRingTogether() {
        val wanted = now + 10 * min
        assertEquals("alone: at its own time", wanted, AlarmLogic.joinNag(wanted, now, 10 * min, emptyList(), emptyList()))
        assertEquals("joins another nag", now + 12 * min, AlarmLogic.joinNag(wanted, now, 10 * min, listOf(now + 12 * min, now + 40 * min), emptyList()))
        assertEquals("rings just after a real alarm", now + 8 * min + AlarmLogic.AFTER_REAL_MS,
            AlarmLogic.joinNag(wanted, now, 10 * min, emptyList(), listOf(now + 8 * min)))
        assertEquals("far ones are left alone", wanted, AlarmLogic.joinNag(wanted, now, 10 * min, listOf(now + 30 * min), emptyList()))
    }

    private fun rung(at: Long, repeat: Repeat = Repeat.NONE, important: Boolean = false) =
        Task(id = 1, title = "t", startAt = at, dueAt = at, rangFor = at, repeat = repeat, important = important)

    @Test fun unfinishedRepeatingTaskRingsAtItsNextTime() {
        val due = java.time.ZonedDateTime.now(ZoneId.systemDefault()).withNano(0)
        val t = rung(due.minusDays(1).toInstant().toEpochMilli(), Repeat.DAILY)
        val next = due.toInstant().toEpochMilli()
        assertTrue(AlarmLogic.ringsAgain(t, next, 10 * min))
        assertFalse("not in between", AlarmLogic.ringsAgain(t, next - 3 * 60 * min, 10 * min))
        assertFalse("not twice for the same time", AlarmLogic.ringsAgain(t.copy(snoozeUntil = next, rangFor = next, autoRepeat = true), next + min, 10 * min))
        assertFalse("done never rings", AlarmLogic.ringsAgain(t.copy(done = true), next, 10 * min))
        assertFalse("a one-time normal task rings once", AlarmLogic.ringsAgain(rung(now - 24 * 60 * min), now, 10 * min))
    }

    @Test fun importantTaskWhoseNagWasLostRingsAgain() {
        assertTrue(AlarmLogic.ringsAgain(rung(now - 11 * min, important = true), now, 10 * min))
        assertFalse(AlarmLogic.ringsAgain(rung(now - 5 * min, important = true), now, 10 * min))
        assertTrue(AlarmLogic.needsNag(rung(now - min, important = true), now))
        val lost = rung(now - 60 * min, important = true).copy(snoozeUntil = now - 20 * min, autoRepeat = true)
        assertTrue("nag time went by", AlarmLogic.needsNag(lost, now))
        assertFalse("nag still ahead", AlarmLogic.needsNag(lost.copy(snoozeUntil = now + 5 * min), now))
    }

    @Test fun onlyTheTasksOwnTimeMayBeHeldBack() {
        val t = Task(id = 1, title = "t", startAt = now, dueAt = now)
        assertTrue(AlarmLogic.mayHold(t))
        assertFalse("a time the user picked", AlarmLogic.mayHold(t.copy(snoozeUntil = now + min)))
        assertFalse("an automatic repeat", AlarmLogic.mayHold(t.copy(rangFor = now, snoozeUntil = now + min, autoRepeat = true)))
        assertTrue("already held once, still its first ring", AlarmLogic.mayHold(t.copy(snoozeUntil = now + min, autoRepeat = true)))
    }

    @Test fun snoozedStepGoesBackToItsTimeOnTheNextDate() {
        val day = 24 * 60 * min
        val s = CheckItem("Send mail", at = now).movedTo(now + 60 * min).movedTo(now + 90 * min)
        assertEquals(now + 90 * min, s.at)
        assertEquals(now + day, s.nextRound(day).at)
        assertEquals(s, Checklist.fromJson(Checklist.toJson(listOf(s))).single())
        assertEquals(now + day, CheckItem("Plain", at = now).nextRound(day).at)
    }
}
