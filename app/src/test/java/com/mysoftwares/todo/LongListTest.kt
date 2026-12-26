package com.mysoftwares.todo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.util.Random

/** Faster ways of working must give exactly the same answers as the simple ones, on thousands of random cases. */
class LongListTest {
    private val zone = ZoneId.systemDefault()
    private fun ms(d: LocalDateTime) = d.atZone(zone).toInstant().toEpochMilli()

    @Test fun aRepeatThatStartedYearsAgoGivesTheSameNextDateAsCountingEveryOne() {
        val r = Random(5)
        repeat(3_000) {
            val rep = Repeat.entries.filter { it != Repeat.NONE }.let { it[r.nextInt(it.size)] }
            val rule = WorkdayRule.choicesFor(rep).filter { it != WorkdayRule.SKIP }.let { it[r.nextInt(it.size)] }
            val p = 1 + r.nextInt(9)
            val start = ms(LocalDate.of(2018, 1, 1).plusDays(r.nextInt(1000).toLong()).atTime(r.nextInt(24), r.nextInt(60)))
            val after = ms(LocalDate.of(2021, 1, 1).plusDays(r.nextInt(2000).toLong()).atTime(r.nextInt(24), r.nextInt(60)))
            // The simple way: step from one date to the next, starting at the first.
            var simple = start - 1
            while (simple <= after) simple = Recurrence.nextAfter(start, rep, simple, rule, p)!!
            assertEquals("$rep $rule $p", simple, Recurrence.nextAfter(start, rep, after, rule, p))
        }
    }

    @Test fun workingDaysOnlyIsForDailyTasksAndNeverSendsAWeeklyTaskFarAway() {
        val sunday = ms(LocalDateTime.of(2026, 12, 27, 10, 0))
        assertEquals(sunday + 7 * 86_400_000L, Recurrence.nextAfter(sunday, Repeat.WEEKLY, sunday, WorkdayRule.SKIP))
    }

    @Test fun freeTimesAreTheSameAsCheckingEveryTimeOneByOne() {
        val r = Random(9)
        val from = LocalDateTime.of(2027, 1, 4, 9, 12)
        repeat(300) {
            val taken = List(r.nextInt(120)) { ms(from) + r.nextInt(5 * 24 * 60) * 60_000L }
            val slot = (1 + r.nextInt(9)) * 5 * 60_000L
            val simple = mutableListOf<Long>()
            var t = LocalDateTime.of(2027, 1, 4, 9, 15)
            while (simple.size < 25) {
                val m = t.hour * 60 + t.minute
                if (m in 600..1170 && t.dayOfWeek.value != 7 && (taken + simple).none { Slots.blocks(it, ms(t), slot) }) simple += ms(t)
                t = t.plusMinutes(5)
            }
            assertEquals(simple, Slots.next(from, taken, 600, 1170, slot, 25, { it.dayOfWeek.value != 7 }))
        }
    }

    @Test fun spacingPlanIsTheSameAsSearchingFromEachTasksOwnTime() {
        val r = Random(21)
        val from = LocalDateTime.of(2027, 1, 4, 9, 0)
        val gap = 20 * 60_000L
        fun free(at: Long, kept: Collection<Long>) = Slots.next(
            LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(at), zone), kept, 600, 1170, gap, 1, { it.dayOfWeek.value != 7 }).first()
        repeat(60) {
            val tasks = List(20 + r.nextInt(150)) { it.toLong() to ms(from) + r.nextInt(6 * 24 * 12) * 5 * 60_000L }
            val kept = mutableListOf<Long>()
            val simple = mutableListOf<Slots.Move>()
            tasks.sortedWith(compareBy({ it.second }, { it.first })).forEach { (id, at) ->
                if (Slots.isFree(at, kept.toList(), gap)) kept += at else free(at, kept).let { kept += it; simple += Slots.Move(id, at, it) }
            }
            assertEquals(simple, Slots.respace(tasks, gap, ms(from), ::free))
        }
    }

    @Test fun csvDatesAreStrictAndShortYearsAreRead() {
        assertNull(CsvImport.parseDate("31-02-2026")) // not turned into 28 Feb
        assertNull(CsvImport.parseDate("someday"))
        val d = LocalDate.of(2026, 12, 5)
        listOf("2026-12-05", "05-12-2026", "5/12/2026", "05/12/26", "5-12-26", "05.12.2026", "5 Dec 2026", "05-dec-26", "5-DEC-2026")
            .forEach { assertEquals(it, d, CsvImport.parseDate(it)) }
        listOf("17:30", "5:30 PM", "5:30pm", "17:30:00").forEach { assertEquals(it, LocalTime.of(17, 30), CsvImport.parseTime(it)) }
    }

    @Test fun quickAddNeverGivesATimeThatHasPassed() {
        val now = LocalDateTime.of(2026, 12, 5, 15, 20)
        assertEquals(LocalDateTime.of(2027, 1, 5, 9, 0), QuickAdd.parse("GST 5th 9am", now).whenAt)
        assertEquals(LocalDateTime.of(2026, 12, 5, 17, 0), QuickAdd.parse("GST 5th 5pm", now).whenAt)
        assertEquals(LocalDateTime.of(2026, 12, 5, 16, 0), QuickAdd.parse("Call bank today", now).whenAt)
        assertEquals(LocalDateTime.of(2026, 12, 5, 20, 0), QuickAdd.parse("Call bank tonight", now).whenAt)
    }

    @Test fun backupKeepsEverythingAndLeavesOutOnlyADamagedEntry() {
        val t = Task(id = 3, title = "KYC", startAt = 5, dueAt = 9, snoozeCount = 4, attachments = listOf("1_a b.pdf"), labels = listOf("HDFC"))
        assertEquals(listOf(t), Backup.fromJson(Backup.toJson(listOf(t))))
        val p = Backup.parseText(
            """{"app":"OfficeToDo","tasks":[{"id":1,"title":"Good","startAt":5,"dueAt":5},{"title":"No date"},7],
               "history":[[1,"Good",5,6,"Paid"],["bad"]]}"""
        )
        assertEquals(listOf("Good"), p.tasks.map { it.title })
        assertEquals("Paid", p.history.single().note)
    }

    @Test fun aVeryLongListIsCutAndTheNewestCompletedComeFirst() {
        val done = (1L..60L).map { Task(id = it, title = "T$it", startAt = 0, dueAt = 1_000 - it, done = true) }
        val history = done.map { TaskDb.Done(it.title, "", it.dueAt, doneAt = it.id * 10, id = it.id, taskId = it.id) }.reversed()
        val rows = TaskAdapter.doneItems(done, history)
        assertEquals(50, rows.size)
        assertEquals(listOf(60L, 59L), rows.take(2).map { it.task.id }) // by completion time, not by due date
        assertTrue(TaskAdapter.doneItems(done, history, "t7").map { it.task.id } == listOf(7L)) // search looks at all of them
    }
}
