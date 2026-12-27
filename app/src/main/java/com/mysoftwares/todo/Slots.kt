package com.mysoftwares.todo

import android.content.Context
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.TreeSet

/**
 * Free reminder times inside the working hours. A time is taken when another pending task rings
 * within [slotMs] of it, so two tasks never share a slot. Plain Kotlin core, unit-tested.
 */
object Slots {
    const val STEP_MIN = 5

    /**
     * A task at [taken] blocks the times less than one slot from it, on either side: with 20-minute slots and a task
     * at 11:20, the times from 11:01 to 11:39 are blocked; 11:00 and 11:40 are free.
     */
    fun blocks(taken: Long, at: Long, slotMs: Long): Boolean = kotlin.math.abs(taken - at) < slotMs

    /** True if no time in [taken] blocks [at]. */
    fun isFree(at: Long, taken: List<Long>, slotMs: Long): Boolean = taken.none { blocks(it, at, slotMs) }

    private fun isFree(at: Long, taken: TreeSet<Long>, slotMs: Long): Boolean = blocker(at, taken, slotMs) == null

    /** The latest time in [taken] that blocks [at], or null. Only the two neighbours have to be looked at. */
    private fun blocker(at: Long, taken: TreeSet<Long>, slotMs: Long): Long? =
        taken.ceiling(at)?.takeIf { blocks(it, at, slotMs) } ?: taken.floor(at)?.takeIf { blocks(it, at, slotMs) }

    /**
     * The next [count] free times at or after [from]: on working days, between [startMin] and [endMin]
     * (minutes after midnight, both included), every [STEP_MIN] minutes. Each suggestion also counts as taken
     * for the next one, so the list is spaced by [slotMs].
     */
    fun next(
        from: LocalDateTime, taken: Collection<Long>, startMin: Int, endMin: Int, slotMs: Long, count: Int,
        workingDay: (LocalDate) -> Boolean, zone: ZoneId = ZoneId.systemDefault(),
    ): List<Long> {
        // Sorted, so only the neighbours of a time have to be checked (a list of thousands stays fast).
        val used = taken as? TreeSet<Long> ?: TreeSet(taken)
        val out = TreeSet<Long>()
        var day = from.toLocalDate()
        var guard = 0
        while (out.size < count && guard++ < 370) {
            if (workingDay(day)) {
                var m = startMin
                if (day == from.toLocalDate()) {
                    val fm = from.hour * 60 + from.minute + if (from.second > 0 || from.nano > 0) 1 else 0
                    m = maxOf(m, (fm + STEP_MIN - 1) / STEP_MIN * STEP_MIN)
                }
                fun ms(min: Int) = day.atTime(min / 60, min % 60).atZone(zone).toInstant().toEpochMilli()
                val open = ms(startMin)
                val plain = ms(endMin) - open == (endMin - startMin) * 60_000L // no clock change inside the working hours
                while (m <= endMin && out.size < count) {
                    val at = if (plain) open + (m - startMin) * 60_000L else ms(m)
                    val by = blocker(at, used, slotMs) ?: blocker(at, out, slotMs)
                    if (by == null) { out += at; m += STEP_MIN }
                    // Blocked until one slot after that time: go straight there.
                    else m += if (plain) maxOf(STEP_MIN, ((by + slotMs - at + STEP_MIN * 60_000L - 1) / (STEP_MIN * 60_000L)).toInt() * STEP_MIN) else STEP_MIN
                }
            }
            day = day.plusDays(1)
        }
        return out.toList()
    }

    /** One existing task that has to move: its id, current time and new time. */
    data class Move(val id: Long, val from: Long, val to: Long)

    /**
     * Existing tasks closer than [gapMs] to an earlier one move to the next free time ([findFree] gets the time to
     * start from and every time already kept, and returns a free one). Tasks are kept in time order, so the earlier
     * task stays and the later one moves "above" it. Times before [nowMs] are left alone (overdue is handled elsewhere).
     */
    fun respace(tasks: List<Pair<Long, Long>>, gapMs: Long, nowMs: Long, findFree: (Long, Collection<Long>) -> Long?): List<Move> {
        if (gapMs <= 0) return emptyList()
        val kept = tasks.filter { it.second < nowMs }.mapTo(TreeSet()) { it.second }
        val moves = mutableListOf<Move>()
        // Everything before the last free time found is full, so the next search starts there, not at the task's own time.
        var searched = 0L
        val year = 370 * 86_400_000L
        tasks.filter { it.second >= nowMs }.sortedWith(compareBy({ it.second }, { it.first })).forEach { (id, at) ->
            if (isFree(at, kept, gapMs)) { kept += at; return@forEach }
            val to = findFree(maxOf(at, searched), kept)?.takeIf { it - at < year } ?: return@forEach
            searched = to
            kept += to
            moves += Move(id, at, to)
        }
        return moves
    }

    /** The slot start times of one day, in minutes after midnight: [startMin], then every [stepMin] up to [endMin]. */
    fun grid(startMin: Int, endMin: Int, stepMin: Int): List<Int> {
        val step = maxOf(stepMin, STEP_MIN)
        return generateSequence(startMin) { it + step }.takeWhile { it <= endMin }.toList()
    }

    /** Length of one slot in minutes: the reminder spacing, at least [STEP_MIN]. */
    fun slotMinutes(c: Context): Int = maxOf(AlarmPrefs.gapMinutes(c), STEP_MIN)

    /** True if [at] is on a working day inside the working hours. */
    fun inWorkingHours(at: Long, startMin: Int, endMin: Int, workingDay: (LocalDate) -> Boolean, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        val t = java.time.Instant.ofEpochMilli(at).atZone(zone)
        val m = t.hour * 60 + t.minute
        return workingDay(t.toLocalDate()) && m in startMin..endMin
    }

    // ---- With the app's settings and tasks ----

    private fun slotMs(c: Context): Long = maxOf(AlarmPrefs.gapMinutes(c), STEP_MIN) * 60_000L

    /** Alarm times of the other pending tasks. */
    fun takenTimes(c: Context, excludeId: Long): List<Long> = takenTimes(c, setOf(excludeId))

    private fun takenTimes(c: Context, exclude: Set<Long>): List<Long> {
        val now = System.currentTimeMillis()
        val pending = TaskDb.get(c).all().filter { !it.done && it.id !in exclude && !it.isPaused(now) }
        return pending.filter { it.alarmAt >= now - slotMs(c) && !AlarmLogic.isNag(it) }.map { it.alarmAt } +
            pending.flatMap { t -> t.checklist.filter { !it.done && it.at >= now - slotMs(c) }.map { it.at } } // steps ring too
    }

    fun upcoming(
        c: Context, excludeId: Long, count: Int, fromMs: Long = System.currentTimeMillis() + 2 * 60_000L,
        extraTaken: List<Long> = emptyList(),
    ): List<Long> = next(
        LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(fromMs), ZoneId.systemDefault()),
        takenTimes(c, excludeId) + extraTaken, AlarmPrefs.workStartMinutes(c), AlarmPrefs.workEndMinutes(c),
        slotMs(c), count, WorkDays::isWorkingDay,
    )

    /**
     * [tasks] in this order, each with the next free time from now on: none of them blocks another, and the times they
     * leave behind are free again. Null = nothing free in the coming year.
     */
    fun plan(c: Context, tasks: List<Task>): List<Pair<Task, Long?>> {
        val moving = tasks.mapTo(HashSet()) { it.id }
        val times = next(
            LocalDateTime.now().plusMinutes(2), takenTimes(c, moving), AlarmPrefs.workStartMinutes(c), AlarmPrefs.workEndMinutes(c),
            slotMs(c), tasks.size, WorkDays::isWorkingDay,
        )
        return tasks.mapIndexed { i, t -> t to times.getOrNull(i) }
    }

    /** Pending tasks that are closer than the gap to an earlier one, and where each would go. Nothing is changed yet. */
    fun planRespace(c: Context): List<Pair<Task, Move>> {
        val now = System.currentTimeMillis()
        val pending = TaskDb.get(c).all().filter { !it.done && !it.isPaused(now) && !AlarmLogic.isNag(it) }
        val byId = pending.associateBy { it.id }
        val moves = respace(pending.map { it.id to it.alarmAt }, slotMs(c), now) { from, taken ->
            next(
                LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(from), ZoneId.systemDefault()), taken,
                AlarmPrefs.workStartMinutes(c), AlarmPrefs.workEndMinutes(c), slotMs(c), 1, WorkDays::isWorkingDay,
            ).firstOrNull()
        }
        return moves.mapNotNull { m -> byId[m.id]?.let { it to m } }
    }

    /** Moves the planned tasks to their new times and re-arms their alarms. */
    fun applyRespace(c: Context, plan: List<Pair<Task, Move>>) {
        val db = TaskDb.get(c)
        val saved = ArrayList<Task>()
        db.inTransaction { plan.forEach { (t, m) ->
            val now = db.get(t.id) ?: return@forEach
            if (now.done || now.alarmAt != m.from) return@forEach // changed meanwhile
            val moved = if (now.snoozeUntil > 0) now.copy(snoozeUntil = m.to, autoRepeat = false)
            else now.copy(dueAt = m.to, rangFor = 0, autoRepeat = false, checklist = now.checklist.map { it.dueMoved(m.to - now.dueAt) })
            saved += db.save(moved)
        } }
        AlarmScheduler.schedule(c, saved)
    }

    /** Free and inside the working hours? */
    fun isAvailable(c: Context, at: Long, excludeId: Long): Boolean =
        inWorkingHours(at, AlarmPrefs.workStartMinutes(c), AlarmPrefs.workEndMinutes(c), WorkDays::isWorkingDay) &&
            isFree(at, takenTimes(c, excludeId), slotMs(c))
}
