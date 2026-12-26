package com.mysoftwares.todo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlarmQueueTest {
    @Test fun keepsOrderAndIgnoresDuplicates() {
        val q = AlarmQueue()
        assertTrue(q.add(3)); assertTrue(q.add(1)); assertFalse(q.add(3)); assertTrue(q.add(2))
        assertEquals(listOf(3L, 1L, 2L), q.toList())
        assertEquals(3, q.size())
    }

    @Test fun popNextSkipsTasksThatAreNoLongerDue() {
        val q = AlarmQueue()
        q.add(10); q.add(11); q.add(12)
        val due = setOf(12L)
        assertEquals(12L, q.popNext { it in due }) // 10 and 11 were snoozed meanwhile
        assertEquals(0, q.size())
        assertEquals(-1L, q.popNext { true })
    }

    @Test fun removeReportsWhetherItWasQueued() {
        val q = AlarmQueue()
        q.add(5)
        assertTrue(q.remove(5)); assertFalse(q.remove(5))
    }

    @Test fun clearEmptiesTheQueue() {
        val q = AlarmQueue()
        q.add(1); q.add(2); q.clear()
        assertEquals(emptyList<Long>(), q.toList())
    }

    @Test fun quietHoursCrossMidnight() {
        // 22:00 -> 07:00
        assertTrue(QuietHours.contains(22 * 60, 7 * 60, 23 * 60))
        assertTrue(QuietHours.contains(22 * 60, 7 * 60, 3 * 60))
        assertFalse(QuietHours.contains(22 * 60, 7 * 60, 7 * 60))
        assertFalse(QuietHours.contains(22 * 60, 7 * 60, 12 * 60))
        // same-day window and empty window
        assertTrue(QuietHours.contains(13 * 60, 14 * 60, 13 * 60 + 30))
        assertFalse(QuietHours.contains(8 * 60, 8 * 60, 8 * 60))
    }

    @Test fun spacingMovesToTheNextFreeSlot() {
        val m = 60_000L
        val gap = 15 * m
        val ten = 10 * 60 * m
        assertEquals(ten + gap, Spacing.nextFree(ten, listOf(ten), gap))                   // same minute -> +15
        assertEquals(ten + 2 * gap, Spacing.nextFree(ten + 5 * m, listOf(ten, ten + gap), gap)) // chain of reminders
        assertEquals(ten, Spacing.nextFree(ten, listOf(ten + 3 * gap), gap))               // far away: unchanged
        assertEquals(ten, Spacing.nextFree(ten, listOf(ten), 0))                           // 0 = off
        assertEquals(ten + gap, Spacing.nextFree(ten + 10 * m, listOf(ten + 5 * m), gap).let { it - 5 * m }) // 10:20 vs 10:05 -> ok
    }

    @Test fun reminderWaitsOnlyForAnotherTasksReminder() {
        val m = 60_000L
        val gap = 20 * m
        // 10 minutes after another task's reminder: too soon
        assertTrue(Spacing.tooSoon(now = 10 * m, lastAt = 0 + 1, gapMs = gap, sameTask = false))
        // 25 minutes after: fine
        assertFalse(Spacing.tooSoon(now = 26 * m, lastAt = 1, gapMs = gap, sameTask = false))
        // the repeat of the same Important task follows its own interval
        assertFalse(Spacing.tooSoon(now = 10 * m, lastAt = 1, gapMs = gap, sameTask = true))
        // nothing fired yet, or the feature is off
        assertFalse(Spacing.tooSoon(now = 10 * m, lastAt = 0, gapMs = gap, sameTask = false))
        assertFalse(Spacing.tooSoon(now = 10 * m, lastAt = 1, gapMs = 0, sameTask = false))
    }

    @Test fun remindersCloseTogetherRingAsOneGroup() {
        val m = 60_000L
        val gap = 20 * m
        val group = 5 * m
        val ten = 10 * 60 * m
        // Same minute and 3 minutes apart share a time (one session); 10 minutes apart still spaced.
        assertEquals(ten, Spacing.nextFree(ten, listOf(ten), gap, group))
        assertEquals(ten + 3 * m, Spacing.nextFree(ten + 3 * m, listOf(ten), gap, group))
        assertEquals(ten + gap, Spacing.nextFree(ten + 10 * m, listOf(ten), gap, group))
        // Without grouping the old behaviour stays.
        assertEquals(ten + gap, Spacing.nextFree(ten, listOf(ten), gap))
        // A reminder 4 minutes after another is not "too soon": it joins the session.
        assertFalse(Spacing.tooSoon(now = 4 * m + 1, lastAt = 1, gapMs = gap, sameTask = false, groupMs = group))
        assertTrue(Spacing.tooSoon(now = 8 * m, lastAt = 1, gapMs = gap, sameTask = false, groupMs = group))
    }

    @Test fun heldBackReminderNeverWaitsPastTheLimit() {
        val m = 60_000L
        val due = 11 * 60 * m
        assertFalse(Spacing.mustRing(due + 9 * m, due, 10 * m))
        assertTrue(Spacing.mustRing(due + 10 * m, due, 10 * m))
        assertFalse(Spacing.mustRing(due + 90 * m, due, 0))                       // no limit
        assertEquals(due + 10 * m, Spacing.holdUntil(due + 40 * m, due, 10 * m))  // 3rd in line: clamped
        assertEquals(due + 7 * m, Spacing.holdUntil(due + 7 * m, due, 10 * m))
    }

    @Test fun nextFreeSlotsStayInWorkingHoursAndSkipTakenTimes() {
        val zone = java.time.ZoneOffset.UTC
        val day = java.time.LocalDate.of(2026, 12, 14) // a Monday
        val m = 60_000L
        fun at(h: Int, min: Int) = day.atTime(h, min).atZone(zone).toInstant().toEpochMilli()
        val start = 10 * 60; val end = 19 * 60 + 30; val slot = 20 * m
        val weekday = { d: java.time.LocalDate -> d.dayOfWeek.value <= 5 }
        // 11:20 is taken: 20 minutes either side is kept, so from 11:00 the next three are 11:00, 11:40, 12:00.
        val got = Slots.next(day.atTime(11, 0), listOf(at(11, 20)), start, end, slot, 3, weekday, zone)
        assertEquals(listOf(at(11, 0), at(11, 40), at(12, 0)), got)
        assertFalse(Slots.isFree(at(11, 10), listOf(at(11, 20)), slot))
        assertTrue(Slots.isFree(at(11, 0), listOf(at(11, 20)), slot))
        assertTrue(Slots.isFree(at(11, 40), listOf(at(11, 20)), slot))
        // The form's spacing: a task wanted at 11:15 next to a task at 11:15 goes to 11:35.
        assertEquals(at(11, 35), Spacing.nextFree(at(11, 15), listOf(at(11, 15)), slot, -1))
        // Before the day starts: begins at 10:00. After the day ends: next working morning.
        assertEquals(at(10, 0), Slots.next(day.atTime(7, 0), emptyList(), start, end, slot, 1, weekday, zone)[0])
        val friday = java.time.LocalDate.of(2026, 12, 18)
        val monday = java.time.LocalDate.of(2026, 12, 21)
        assertEquals(monday.atTime(10, 0).atZone(zone).toInstant().toEpochMilli(),
            Slots.next(friday.atTime(19, 45), emptyList(), start, end, slot, 1, weekday, zone)[0])
        assertTrue(Slots.inWorkingHours(at(19, 30), start, end, weekday, zone))
        assertFalse(Slots.inWorkingHours(at(19, 31), start, end, weekday, zone))
        assertFalse(Slots.isFree(at(11, 30), listOf(at(11, 20)), slot))
    }

    @Test fun checklistStepKeepsItsDateAndMovesWithARepeat() {
        val day = 24 * 60 * 60_000L
        val step = CheckItem("Send to bank", done = true, at = 1_000_000L)
        val back = Checklist.fromJson(Checklist.toJson(listOf(step, CheckItem("No time"), CheckItem("Old", minutes = 600))))
        assertEquals(1_000_000L, back[0].at)
        assertEquals(-1L, back[1].at)
        assertEquals(600, back[2].minutes)
        val next = step.nextRound(30 * day)
        assertFalse(next.done)
        assertEquals(1_000_000L + 30 * day, next.at)
        assertEquals(-1L, CheckItem("x").nextRound(day).at)
    }

    @Test fun daySlotsRunFromStartToEndInSteps() {
        assertEquals(listOf(600, 620, 640), Slots.grid(600, 640, 20))
        assertEquals(29, Slots.grid(10 * 60, 19 * 60 + 30, 20).size)          // 10:00 … 19:20
        assertEquals(listOf(600, 605), Slots.grid(600, 605, 1))               // never finer than 5 minutes
    }

    @Test fun existingTasksCloserThanTheGapMoveAfterTheEarlierOne() {
        val m = 60_000L
        val gap = 20 * m
        val base = 1_000 * 60 * m
        // free = first time at least gap after the latest kept time that is not already blocked
        val free = { from: Long, kept: Collection<Long> ->
            var t = from; while (kept.any { Slots.blocks(it, t, gap) }) t += 5 * m; t
        }
        val moves = Slots.respace(
            listOf(1L to base + 20 * m, 2L to base + 25 * m, 3L to base + 30 * m, 4L to base + 90 * m, 5L to base - 60 * m),
            gap, nowMs = base - 10 * m, findFree = free,
        )
        // 1 stays (11:20), 2 (11:25) -> 11:40, 3 (11:30) -> 12:00, 4 is far away, 5 is already past
        assertEquals(listOf(2L, 3L), moves.map { it.id })
        assertEquals(base + 40 * m, moves[0].to)
        assertEquals(base + 60 * m, moves[1].to)
        assertTrue(Slots.respace(listOf(1L to base), 0, 0) { f, _ -> f }.isEmpty())   // gap 0 = off
    }

    @Test fun checklistStepAlarmIsArmedAtItsOwnTime() {
        val m = 60_000L
        val now = 1_000 * 60 * m
        assertEquals(now + 30 * m, Spacing.stepAlarmAt(now + 30 * m, now, 0))          // ahead: at its time
        assertEquals(now + 3_000L, Spacing.stepAlarmAt(now - 5 * m, now, 0))           // missed 5 min ago: ring now
        assertEquals(null, Spacing.stepAlarmAt(now - 5 * m, now, now - 5 * m))         // already rang
        assertEquals(now + 3_000L, Spacing.stepAlarmAt(now - 60 * m, now, 0))          // phone was off for an hour: ring now
        assertEquals(null, Spacing.stepAlarmAt(now - 7 * 60 * m, now, 0))              // long past: stays quiet
        assertEquals(null, Spacing.stepAlarmAt(-1, now, 0))                            // no date
    }

    @Test fun queueRingsMostUrgentFirstThenInOrder() {
        val q = AlarmQueue()
        listOf(1L, 2L, 3L, 4L).forEach { q.add(it) }
        val rank = mapOf(1L to 0, 2L to 3, 3L to 3, 4L to 10)
        assertEquals(4L, q.popNext({ rank[it]!! }) { true })
        assertEquals(2L, q.popNext({ rank[it]!! }) { true })   // tie: first in, first out
        assertEquals(3L, q.popNext({ rank[it]!! }) { it != 1L })
        assertEquals(-1L, q.popNext({ rank[it]!! }) { it != 1L }) // 1 is no longer due: dropped
    }

    @Test fun groupGapCountsFromTheFirstReminder() {
        val m = 60_000L
        assertEquals(100 * m, Spacing.groupStart(103 * m, 100 * m, 5 * m, false)) // joins the group
        assertEquals(106 * m, Spacing.groupStart(106 * m, 100 * m, 5 * m, false)) // too late: new group
        assertEquals(103 * m, Spacing.groupStart(103 * m, 100 * m, 5 * m, true))  // same task repeat: now
    }

    @Test fun missedImportantTaskStartsNaggingAgain() {
        // rang at 100, nothing ahead, now 200
        assertEquals(true, Spacing.needsRevive(false, true, false, 100, 100, 200))
        assertEquals(false, Spacing.needsRevive(false, false, false, 100, 100, 200)) // not Important
        assertEquals(false, Spacing.needsRevive(true, true, false, 100, 100, 200))   // done
        assertEquals(false, Spacing.needsRevive(false, true, true, 100, 100, 200))   // paused
        assertEquals(false, Spacing.needsRevive(false, true, false, 300, 100, 200))  // alarm still ahead
        assertEquals(false, Spacing.needsRevive(false, true, false, 150, 100, 200))  // never rang: normal catch-up rings it
    }
}
