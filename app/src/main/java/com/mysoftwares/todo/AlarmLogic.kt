package com.mysoftwares.todo

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * The rules for WHEN something rings, in one place. Plain Kotlin (no Android), unit-tested.
 *
 * 1. A time the user chose (due time, snooze, picked time) is kept exactly.
 * 2. Automatic repeats ("nags") of unfinished tasks ring together, only in working hours, and never delay a real alarm.
 * 3. A repeating task that was not finished rings again at its next time.
 */
object AlarmLogic {
    /** A nag may still ring outside working hours this long after the task's own due time (e.g. a task set for 9 PM). */
    const val AFTER_DUE_MIN = 60L
    /** A nag that joins a real alarm rings this much after it, so the real alarm gets the screen first. */
    const val AFTER_REAL_MS = 20_000L

    /**
     * Setting a task to ring at [at] on a later day moves the task to that day: it leaves Overdue and is listed
     * there. A later time today only changes when it rings.
     */
    fun movesDay(dueAt: Long, at: Long, now: Long): Boolean {
        fun day(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate()
        return day(at) > day(now) && day(at) > day(dueAt)
    }

    /** True when the coming (or last) ring of this task is an automatic repeat, not a time the user set. */
    fun isNag(t: Task): Boolean = t.autoRepeat && t.snoozeUntil > 0 && t.rangFor >= t.dueAt

    /**
     * When an unanswered task may ring again: [waitMin] from [now] if that is inside working hours on a working day,
     * or within an hour of its [due] time and not in quiet hours. Otherwise at the next start of work.
     */
    fun nagTime(
        now: LocalDateTime, due: LocalDateTime?, waitMin: Int, workStart: Int, workEnd: Int,
        workingDay: (LocalDate) -> Boolean, quiet: (Int) -> Boolean = { false },
    ): LocalDateTime {
        val wanted = now.plusMinutes(waitMin.toLong())
        val m = wanted.hour * 60 + wanted.minute
        val day = wanted.toLocalDate()
        if (workingDay(day)) {
            if (m in workStart..workEnd && !quiet(m)) return wanted
            if (due != null && !wanted.isAfter(due.plusMinutes(AFTER_DUE_MIN)) && !quiet(m)) return wanted
            if (m < workStart) return day.atTime(workStart / 60, workStart % 60)
        }
        var d = day.plusDays(1)
        var guard = 0
        while (!workingDay(d) && guard++ < 60) d = d.plusDays(1)
        return d.atTime(workStart / 60, workStart % 60)
    }

    /**
     * Unfinished tasks ring as ONE session instead of one after another all day: a nag wanted at [wanted] takes the
     * nearest other alarm no more than half the wait ([waitMs]) away. [real] = alarms at a time the user set.
     */
    fun joinNag(wanted: Long, now: Long, waitMs: Long, nags: List<Long>, real: List<Long>): Long {
        val from = maxOf(now + 60_000L, wanted - waitMs / 2)
        val to = wanted + waitMs / 2
        return (nags + real.map { it + AFTER_REAL_MS }).filter { it in from..to }.minByOrNull { kotlin.math.abs(it - wanted) } ?: wanted
    }

    /**
     * A task that already rang and is still open: does it ring again at [now]? Yes for an Important one whose wait is
     * over (its nag was lost), and for a repeating one whose next time has come.
     */
    fun ringsAgain(t: Task, now: Long, nagMs: Long): Boolean {
        if (t.done || t.isPaused(now) || t.alarmAt != t.rangFor) return false
        if (t.important && now - t.rangFor >= nagMs) return true
        val occurrence = Recurrence.nextAfter(t.startAt, t.repeat, maxOf(t.rangFor, now - 15 * 60_000L), t.workday, t.endOffset)
        return occurrence != null && occurrence <= now + 60_000L
    }

    /** May this alarm be held back because another one just rang? Never a time the user picked, never a nag. */
    fun mayHold(t: Task): Boolean = !isNag(t) && !(t.snoozeUntil > 0 && !t.autoRepeat)

    /** True if an Important task needs a new nag: it rang and nothing is ahead, or its nag time went by unnoticed. */
    fun needsNag(t: Task, now: Long): Boolean =
        Spacing.needsRevive(t.done, t.important, t.isPaused(now), t.alarmAt, t.rangFor, now) ||
            (!t.done && t.important && !t.isPaused(now) && isNag(t) && t.alarmAt != t.rangFor && t.alarmAt < now - 60_000L)
}
