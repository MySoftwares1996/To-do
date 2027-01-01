package com.mysoftwares.todo

import android.content.Context

/** Done / Snooze logic shared by the alarm screen and notification buttons. */
object TaskActions {
    /**
     * Marks the task done (or moves a repeating task to its next date).
     * [expectedDue] is the due time the user saw; if the task has already moved on
     * (a double tap, or Done pressed on two places) the call is ignored, so a
     * repeating task never skips a date.
     */
    fun done(context: Context, id: Long, expectedDue: Long? = null, note: String = "", offerUndo: Boolean = false) {
        val db = TaskDb.get(context)
        // Checked, logged and moved on in one step: Done pressed in two places at once counts once.
        val saved = db.inTransaction {
            val t = db.get(id)?.takeIf { !it.done && (expectedDue == null || expectedDue == it.dueAt) } ?: return@inTransaction null
            if (offerUndo) rememberForUndo(context, t)
            db.logDone(t, System.currentTimeMillis(), note.trim()) // for the monthly report and the Done tab
            val next = Recurrence.nextAfter(t.startAt, t.repeat, maxOf(System.currentTimeMillis(), t.dueAt), t.workday, t.endOffset)
            if (next == null) {
                db.save(t.copy(done = true, snoozeUntil = 0, autoRepeat = false))
            } else {
                // Repeating task: move on to the next occurrence.
                db.save(t.copy(
                    dueAt = next, snoozeUntil = 0, rangFor = 0, advanceShownFor = 0, autoRepeat = false, snoozeCount = 0,
                    checklist = t.checklist.map { it.nextRound(next - t.dueAt) }, // fresh checklist for the next date, step dates move too
                ))
            }
        }
        if (saved != null) {
            AlarmPrefs.setAdvanceDefer(context, id, 0) // a postponed early reminder belonged to this date
            AlarmScheduler.schedule(context, saved)
        }
        finishAlarm(context, id)
    }

    /** Finishes a repeating task completely: logged as done now, and it never rings again. Undo brings it back. */
    fun finishForGood(context: Context, id: Long, expectedDue: Long? = null) {
        val db = TaskDb.get(context)
        val saved = db.inTransaction {
            val t = db.get(id)?.takeIf { !it.done && (expectedDue == null || expectedDue == it.dueAt) } ?: return@inTransaction null
            rememberForUndo(context, t)
            db.logDone(t, System.currentTimeMillis(), "")
            db.save(t.copy(done = true, snoozeUntil = 0, autoRepeat = false))
        }
        if (saved != null) {
            AlarmPrefs.setAdvanceDefer(context, id, 0)
            AlarmScheduler.schedule(context, saved)
        }
        finishAlarm(context, id)
    }

    /** Widget: ticks one checklist step (ignored if the task has changed since the widget was drawn). */
    fun tickStep(context: Context, id: Long, index: Int, expectedDue: Long) {
        val db = TaskDb.get(context)
        val t = db.get(id) ?: return
        if (t.done || (expectedDue != 0L && t.dueAt != expectedDue) || index !in t.checklist.indices) return
        afterTick(context, db.save(t.copy(checklist = t.checklist.mapIndexed { i, c -> if (i == index) c.copy(done = true) else c })))
    }

    /** Alarm overlay: ticks or unticks one checklist step. The task keeps ringing. */
    fun toggleStep(context: Context, id: Long, index: Int) {
        val db = TaskDb.get(context)
        val t = db.get(id) ?: return
        if (t.done || index !in t.checklist.indices) return
        afterTick(context, db.save(t.copy(checklist = t.checklist.mapIndexed { i, c -> if (i == index) c.copy(done = !c.done) else c })))
    }

    /** Steps were ticked or unticked: their alarms follow, and a step that is ringing right now stops when it is ticked. */
    fun afterTick(context: Context, saved: Task) {
        AlarmScheduler.schedule(context, saved)
        val ringing = AlarmPrefs.stepDue(context, saved.id)
        if (ringing >= 0 && saved.checklist.getOrNull(ringing)?.done == true) finishAlarm(context, saved.id)
    }

    // ---- Undo after Done (alarm screen / notification buttons) ----

    private fun undoPrefs(c: Context) = c.applicationContext.createDeviceProtectedStorageContext()
        .getSharedPreferences("undo", Context.MODE_PRIVATE)

    /** Keeps the task as it was and shows "✓ Marked done · Undo" for a minute. */
    private fun rememberForUndo(context: Context, before: Task) {
        undoPrefs(context).edit().putString("task", Backup.toJson(listOf(before))).apply()
        // The notice appears after the normal clean-up of the alarm notifications (see finishAlarm).
        pendingUndoId = before.id
    }

    @Volatile private var pendingUndoId = -1L

    /** The Undo button: puts the task back exactly as it was and removes the completion from history. */
    fun undoLastDone(context: Context, id: Long) {
        val json = undoPrefs(context).getString("task", null) ?: return
        val before = runCatching { Backup.fromJson(json).firstOrNull() }.getOrNull() ?: return
        if (before.id != id) return
        val db = TaskDb.get(context)
        db.unlogLast(id)
        AlarmScheduler.schedule(context, db.restore(before))
        undoPrefs(context).edit().remove("task").apply()
        Notifications.cancelUndo(context)
    }

    /**
     * Missed tasks (their alarm time passed, nothing ahead) get a new ring time: the next free working-hours slots,
     * Important and High priority first. Due dates stay, unless the slot is on a later day. Returns how many.
     */
    fun rescheduleMissed(context: Context): Int {
        val db = TaskDb.get(context)
        val now = System.currentTimeMillis()
        val list = db.all().filter { !it.done && !it.isPaused(now) && it.alarmAt < now }
            .sortedWith(compareByDescending<Task> { it.important }.thenByDescending { it.priority.ordinal }.thenBy { it.dueAt })
        val planned = Slots.plan(context, list)
        val saved = db.inTransaction {
            planned.mapNotNull { (t, at) ->
                db.get(t.id)?.takeIf { !it.done && it.dueAt == t.dueAt }?.let { db.save(ringOn(it, at ?: (now + 3_600_000L), it.snoozeCount)) }
            }
        }
        AlarmScheduler.schedule(context, saved)
        return saved.size
    }

    /** "Move all to today": overdue tasks get the next free working-hours times as their new due time. Returns how many. */
    fun moveOverdue(context: Context): Int {
        val db = TaskDb.get(context)
        val now = System.currentTimeMillis()
        val list = db.all().filter { !it.done && it.dueAt < now }
            .sortedWith(compareByDescending<Task> { it.priority.ordinal }.thenBy { it.dueAt })
        val planned = Slots.plan(context, list)
        val saved = db.inTransaction {
            planned.mapNotNull { (t, free) ->
                val at = free ?: (now + 3_600_000L)
                db.get(t.id)?.takeIf { !it.done && it.dueAt == t.dueAt }
                    ?.let { db.save(it.copy(dueAt = at, snoozeUntil = 0, rangFor = 0, advanceShownFor = at, autoRepeat = false,
                        checklist = it.checklist.map { s -> s.dueMoved(at - it.dueAt) })) }
            }
        }
        AlarmScheduler.schedule(context, saved)
        // Their "not done yet" notices belong to the old time: Done on them would do nothing.
        Notifications.cancelShown(context, saved.map { it.id })
        return saved.size
    }

    private fun putOn(t: Task, at: Long) = t.copy(
        dueAt = at, snoozeUntil = 0, rangFor = 0, advanceShownFor = 0, autoRepeat = false, snoozeCount = 0,
        checklist = t.checklist.map { it.dueMoved(at - t.dueAt) },
    )

    /** Rings at [at]; on a later day the task itself goes to that day (see [AlarmLogic.movesDay]). */
    private fun ringOn(t: Task, at: Long, snoozeCount: Int) =
        if (AlarmLogic.movesDay(t.dueAt, at, System.currentTimeMillis())) putOn(t, at)
        else t.copy(snoozeUntil = at, autoRepeat = false, snoozeCount = snoozeCount)

    /** Tasks put on a later day by an older version only got a new ring time and still showed as Overdue. */
    fun moveToRingDay(context: Context) {
        val db = TaskDb.get(context)
        val now = System.currentTimeMillis()
        fun waiting(t: Task) = !t.done && !t.autoRepeat && t.snoozeUntil > 0 && AlarmLogic.movesDay(t.dueAt, t.snoozeUntil, now)
        val ids = db.all().filter(::waiting).map { it.id }
        if (ids.isEmpty()) return
        db.inTransaction { ids.forEach { id -> db.get(id)?.takeIf(::waiting)?.let { db.save(putOn(it, it.snoozeUntil)) } } }
        Notifications.cancelShown(context, ids)
    }

    /** "Change time": the task goes to [at], once; its later dates stay as they are. */
    fun changeTime(context: Context, id: Long, at: Long): Task? {
        val db = TaskDb.get(context)
        val saved = db.inTransaction {
            db.get(id)?.let { t ->
                db.save(putOn(t, at))
            }
        } ?: return null
        AlarmPrefs.setAdvanceDefer(context, id, 0) // a postponed early reminder belonged to the old time
        Notifications.cancel(context, id)
        AlarmScheduler.schedule(context, saved)
        return saved
    }

    /**
     * Same settings, new task; the user can change the date afterwards. A copy of a past task must not ring straight
     * away: a repeating one goes to its next date, a one-time one keeps its date but counts as already rung.
     */
    fun duplicate(context: Context, t: Task, title: String): Task {
        val now = System.currentTimeMillis()
        val due = if (t.dueAt > now) t.dueAt
        else Recurrence.nextAfter(t.startAt, t.repeat, now, t.workday, t.endOffset) ?: t.dueAt
        val saved = TaskDb.get(context).save(t.copy(
            id = 0, title = title, done = false, dueAt = due, snoozeUntil = 0, advanceShownFor = 0, autoRepeat = false,
            rangFor = if (due <= now) due else 0,
            checklist = if (due != t.dueAt) t.checklist.map { it.shifted(due - t.dueAt) } else t.checklist,
        ))
        pastStepsStayQuiet(context, null, saved)
        AlarmScheduler.schedule(context, saved)
        return saved
    }

    /** A step given a time that has already passed does not ring the moment the task is saved. */
    fun pastStepsStayQuiet(context: Context, old: Task?, saved: Task) {
        val now = System.currentTimeMillis()
        saved.checklist.forEachIndexed { i, s ->
            if (s.at in 0..now && old?.checklist?.getOrNull(i)?.at != s.at) AlarmPrefs.markStepRang(context, saved.id, i, s.at)
        }
    }

    /** A ringing checklist step is done: tick it, stop ringing. The task itself stays pending. */
    fun stepDone(context: Context, id: Long, index: Int) {
        val db = TaskDb.get(context)
        val t = db.get(id)
        if (t != null && !t.done && index in t.checklist.indices) {
            AlarmScheduler.schedule(context, db.save(t.copy(checklist = t.checklist.mapIndexed { i, c -> if (i == index) c.copy(done = true) else c })))
        }
        finishAlarm(context, id)
    }

    /** Snooze just this checklist step: it rings again after [minutes]. */
    fun snoozeStep(context: Context, id: Long, index: Int, minutes: Int) {
        val db = TaskDb.get(context)
        val t = db.get(id)
        if (t != null && !t.done && index in t.checklist.indices) {
            val at = System.currentTimeMillis() + minutes * 60_000L
            AlarmScheduler.schedule(context, db.save(t.copy(checklist = t.checklist.mapIndexed { i, c -> if (i == index) c.movedTo(at) else c })))
        }
        finishAlarm(context, id)
    }

    /**
     * "Later" on an EARLY reminder (the task is not due yet): only the reminder comes back at [at]. The alarm at the
     * due time stays; snoozing it away would lose it.
     */
    private fun postponeEarly(context: Context, t: Task, at: Long): Boolean {
        if (t.done || System.currentTimeMillis() >= t.dueAt || at >= t.dueAt || t.snoozeUntil > 0) return false
        AlarmPrefs.setAdvanceDefer(context, t.id, at)
        AlarmScheduler.schedule(context, t)
        return true
    }

    fun snooze(context: Context, id: Long, minutes: Int) {
        val db = TaskDb.get(context)
        db.get(id)?.let { t ->
            if (!t.done && !postponeEarly(context, t, System.currentTimeMillis() + minutes * 60_000L)) {
                AlarmScheduler.schedule(
                    context,
                    db.save(t.copy(snoozeUntil = System.currentTimeMillis() + minutes * 60_000L,
                        autoRepeat = false, snoozeCount = t.snoozeCount + 1))
                )
            }
        }
        finishAlarm(context, id)
    }

    /** Snooze until an exact time (e.g. "Tomorrow 9:00 AM" or a picked time). */
    fun snoozeUntil(context: Context, id: Long, at: Long, resetCount: Boolean = false) {
        val db = TaskDb.get(context)
        db.get(id)?.let { t ->
            if (!t.done && !postponeEarly(context, t, at)) {
                AlarmScheduler.schedule(context, db.save(ringOn(t, at, if (resetCount) 0 else t.snoozeCount + 1)))
            }
        }
        finishAlarm(context, id)
    }

    /**
     * Undo a completed date of a repeating task: the task goes back to that date
     * (as already rung, so it shows as pending/overdue without ringing again).
     * Only the newest completion can be undone. Returns false if not possible.
     */
    fun undoHistory(context: Context, h: TaskDb.Done): Boolean {
        val db = TaskDb.get(context)
        val t = db.get(h.taskId) ?: return false
        if (t.done || db.latestHistoryId(t.id) != h.id) return false
        val now = System.currentTimeMillis()
        val back = db.save(t.copy(
            dueAt = h.dueAt, snoozeUntil = 0, autoRepeat = false,
            rangFor = if (h.dueAt <= now) h.dueAt else 0,
            advanceShownFor = if (h.dueAt <= now) h.dueAt - 1 else 0,
            checklist = t.checklist.map { it.shifted(h.dueAt - t.dueAt).copy(done = true) }, // their dates go back too
        ))
        db.deleteHistory(h.id)
        AlarmScheduler.schedule(context, back)
        return true
    }

    /** Pause a repeating task until [until]: nothing rings before; it continues on its first date after. */
    fun pause(context: Context, id: Long, until: Long): Task? {
        val db = TaskDb.get(context)
        val t = db.get(id) ?: return null
        if (t.repeat == Repeat.NONE || t.done) return null
        val next = Recurrence.nextAfter(t.startAt, t.repeat, until - 1, t.workday, t.endOffset) ?: return null
        val saved = db.save(t.copy(
            dueAt = next, pausedUntil = until, snoozeUntil = 0, rangFor = 0, advanceShownFor = 0, autoRepeat = false,
            checklist = t.checklist.map { it.nextRound(next - t.dueAt) },
        ))
        AlarmScheduler.schedule(context, saved)
        finishAlarm(context, id)
        return saved
    }

    /** End a pause now: the task goes to its next date from today. */
    fun resume(context: Context, id: Long): Task? {
        val db = TaskDb.get(context)
        val t = db.get(id) ?: return null
        val next = Recurrence.nextAfter(t.startAt, t.repeat, maxOf(System.currentTimeMillis(), db.lastDoneDue(id)), t.workday, t.endOffset) ?: t.dueAt
        val saved = db.save(t.copy(
            dueAt = next, pausedUntil = 0, rangFor = 0, advanceShownFor = 0,
            checklist = if (next != t.dueAt) t.checklist.map { it.shifted(next - t.dueAt) } else t.checklist,
        ))
        pastStepsStayQuiet(context, t, saved)
        AlarmScheduler.schedule(context, saved)
        return saved
    }

    fun undoDone(context: Context, id: Long) {
        val db = TaskDb.get(context)
        if (db.get(id)?.done == true) db.unlogLast(id) // keep the monthly report right
        db.get(id)?.let {
            // A due time that already passed counts as rung: undoing must not make the phone ring at once.
            val rang = if (it.dueAt <= System.currentTimeMillis()) it.dueAt else 0
            AlarmScheduler.schedule(context, db.save(it.copy(done = false, rangFor = rang, snoozeUntil = 0, autoRepeat = false)))
        }
    }

    /** Attached files stay for a day (Undo brings them back; a copy of the task may use them): see [Attachments.sweep]. */
    fun delete(context: Context, id: Long) {
        TaskDb.get(context).get(id)?.attachments?.forEach { Attachments.touch(context, it) }
        AlarmScheduler.cancel(context, id)
        TaskDb.get(context).delete(id)
        finishAlarm(context, id)
    }

    private fun finishAlarm(context: Context, id: Long) {
        AlarmPrefs.clearStepDue(context, id)
        EarlyChime.stop(id)
        Notifications.cancel(context, id)
        AlarmService.stopIfRinging(context, id)
        if (pendingUndoId == id) {
            pendingUndoId = -1
            val title = runCatching {
                Backup.fromJson(undoPrefs(context).getString("task", "") ?: "").firstOrNull()?.title
            }.getOrNull()
            if (title != null) Notifications.showUndo(context, id, title)
        }
    }

    private fun timeOfDay(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).toLocalTime()

    /** After the weekly off days change, move upcoming repeating tasks to their new dates. */
    fun recomputeWorkdays(context: Context) {
        val db = TaskDb.get(context)
        val now = System.currentTimeMillis()
        val saved = db.inTransaction {
            db.all().filter {
                !it.done && it.dueAt > now &&
                    (it.repeat == Repeat.MONTH_WORKDAY || (it.repeat.usesWorkdayRule() && it.workday != WorkdayRule.SAME_DAY))
            }.mapNotNull { t ->
                // A date already finished early does not come back, and a paused task stays paused.
                val after = maxOf(now, db.lastDoneDue(t.id), t.pausedUntil - 1)
                val due = Recurrence.nextAfter(t.startAt, t.repeat, after, t.workday, t.endOffset) ?: return@mapNotNull null
                // Moved by the user to a time of its own ("Move all to today"): that date stays.
                if (due == t.dueAt || timeOfDay(t.dueAt) != timeOfDay(t.startAt)) null
                else db.save(t.copy(dueAt = due, rangFor = 0, advanceShownFor = 0,
                    checklist = t.checklist.map { it.shifted(due - t.dueAt) }))
            }
        }
        AlarmScheduler.schedule(context, saved)
    }
}
