package com.mysoftwares.todo

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log

/**
 * Arms the system alarms for tasks.
 *
 * Main alarms use AlarmManager.setAlarmClock(): the highest-priority alarm type on
 * Android. It fires on time even in Doze / battery saver, wakes the device, and
 * shows the alarm icon in the status bar.
 */
object AlarmScheduler {
    private const val TAG = "AlarmScheduler"
    const val ACTION_ALARM = "com.mysoftwares.todo.ALARM"
    const val ACTION_ADVANCE = "com.mysoftwares.todo.ADVANCE"
    const val ACTION_SUMMARY = "com.mysoftwares.todo.SUMMARY"
    const val ACTION_BACKUP = "com.mysoftwares.todo.BACKUP"
    const val ACTION_STEP = "com.mysoftwares.todo.STEP"
    const val EXTRA_STEP = "step"
    /** Steps beyond this many have no alarm of their own. */
    const val MAX_STEPS = 16
    const val EXTRA_TASK_ID = "task_id"

    fun schedule(context: Context, task: Task) {
        cancel(context, task.id)
        if (task.done) return
        val now = System.currentTimeMillis()

        // Main alarm. If its time already passed (phone was off, app was killed…)
        // and it has not rung yet, ring a few seconds from now instead of skipping it.
        if (task.alarmAt != task.rangFor) {
            val at = maxOf(task.alarmAt, now + 3_000)
            setAlarm(context, at, alarmIntent(context, task.id, ACTION_ALARM))
        } else followUpAt(context, task, now)?.let { setAlarm(context, it, alarmIntent(context, task.id, ACTION_ALARM)) }

        // Checklist steps that have their own date and time ring on their own (first MAX_STEPS steps).
        task.checklist.take(MAX_STEPS).forEachIndexed { i, step ->
            if (step.done || step.at < 0) return@forEachIndexed
            val at = Spacing.stepAlarmAt(step.at, now, AlarmPrefs.stepRangAt(context, task.id, i)) ?: return@forEachIndexed
            setAlarm(context, at, stepIntent(context, task.id, i))
        }

        // Advance ("due tomorrow") reminder, only if still in the future, or the time an early
        // reminder was moved to so that reminders keep their gap.
        val deferred = AlarmPrefs.advanceDeferAt(context, task.id).takeIf { it > now }
        val advanceAt = listOfNotNull(task.nextAdvanceAfter(now), deferred).minOrNull()
        if (advanceAt != null && task.snoozeUntil == 0L) {
            setAlarm(context, advanceAt, alarmIntent(context, task.id, ACTION_ADVANCE))
        }
    }

    /**
     * The task rang and is still open. An Important one rings again after the wait (also if the phone killed the app
     * while it was ringing); a repeating one rings at its next time even if this one was never finished.
     */
    private fun followUpAt(context: Context, task: Task, now: Long): Long? {
        if (task.isPaused(now)) return null
        val nag = if (task.important) AlarmPrefs.nagAt(context, task.id, extraMin = AlarmPrefs.ringMinutes(context) + 1) else null
        val next = Recurrence.nextAfter(task.startAt, task.repeat, now, task.workday, task.endOffset)
        return listOfNotNull(nag, next).minOrNull()
    }

    fun cancel(context: Context, id: Long) {
        val am = context.getSystemService(AlarmManager::class.java)
        // Cancel the alarm and also drop the system's record of the PendingIntent, so nothing is left behind.
        fun drop(pi: PendingIntent) { am.cancel(pi); pi.cancel() }
        drop(alarmIntent(context, id, ACTION_ALARM))
        drop(alarmIntent(context, id, ACTION_ADVANCE))
        for (i in 0 until MAX_STEPS) drop(stepIntent(context, id, i))
    }

    /** Re-arm every pending task. Safe to call any time (app start, boot, time change). */
    fun rescheduleAll(context: Context) {
        try {
            val db = TaskDb.get(context)
            val now = System.currentTimeMillis()
            // Alarms missed hours ago (phone off, long update…) do not all ring at once: they stay as
            // overdue tasks and appear in ONE notice. Important tasks keep ringing (they nag until done).
            val staleLimit = now - 6 * 3_600_000L
            val stale = db.all().filter { !it.done && !it.important && it.alarmAt != it.rangFor && it.alarmAt < staleLimit }
            stale.forEach { db.save(it.copy(rangFor = it.alarmAt, snoozeUntil = 0, autoRepeat = false)) }
            if (stale.isNotEmpty()) Notifications.showCaughtUp(context, stale)
            // Important tasks keep nagging until Done: one whose nag was lost (phone off, update) starts again.
            // Never one that is ringing right now: that would silence it.
            db.all().filter { AlarmLogic.needsNag(it, now) && !AlarmService.isActive(it.id) }.forEach { old ->
                val t = db.get(old.id)?.takeIf { AlarmLogic.needsNag(it, now) && !AlarmService.isActive(it.id) } ?: return@forEach
                db.save(t.copy(snoozeUntil = AlarmPrefs.nagAt(context, t.id), autoRepeat = true))
            }
            db.all().forEach { t -> db.get(t.id)?.let { schedule(context, it) } } // read again: it may just have changed
            scheduleSummary(context)
            scheduleBackup(context)
            Notifications.updateBadge(context)
        } catch (e: Exception) {
            Log.e(TAG, "rescheduleAll failed", e)
        }
    }

    /** Arms the next timed automatic backup (hourly / daily / weekly), or cancels it. */
    fun scheduleBackup(context: Context) {
        val am = context.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(
            context, Int.MAX_VALUE - 6,
            Intent(context, AlarmReceiver::class.java).setAction(ACTION_BACKUP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        am.cancel(pi)
        val at = runCatching { Backup.nextTimedBackup(context) }.getOrNull() ?: return
        // A few minutes late is fine for a backup: no exact alarm needed.
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
    }

    /** Arms tomorrow's (or today's) morning summary, or cancels it when switched off. */
    fun scheduleSummary(context: Context) {
        val am = context.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(
            context, Int.MAX_VALUE - 3,
            Intent(context, AlarmReceiver::class.java).setAction(ACTION_SUMMARY),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        am.cancel(pi)
        if (!AlarmPrefs.summaryOn(context)) return
        val m = AlarmPrefs.summaryMinutes(context)
        var at = java.time.LocalDate.now().atTime(m / 60, m % 60)
        if (!at.isAfter(java.time.LocalDateTime.now())) at = at.plusDays(1)
        val ms = at.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        try {
            if (canScheduleExact(context)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, pi)
        } catch (e: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, pi)
        }
    }

    fun canScheduleExact(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    private fun setAlarm(context: Context, at: Long, op: PendingIntent) {
        val am = context.getSystemService(AlarmManager::class.java)
        try {
            if (canScheduleExact(context)) {
                val show = PendingIntent.getActivity(
                    context, 0, Intent(context, MainActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                am.setAlarmClock(AlarmManager.AlarmClockInfo(at, show), op)
                return
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "Exact alarm not allowed, falling back", e)
        }
        // Fallback (exact alarms disabled by the user): still fires in Doze, may be a few minutes late.
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, op)
    }

    /** True when the main alarm of this task is armed in the system (used by tests and the diagnostics). */
    fun isArmed(context: Context, id: Long): Boolean = alarmIntent(context, id, ACTION_ALARM, create = false) != null

    /** True when checklist step [step] of this task has its own alarm armed. */
    fun isStepArmed(context: Context, id: Long, step: Int): Boolean = stepIntent(context, id, step, create = false) != null

    private fun stepIntent(context: Context, id: Long, step: Int): PendingIntent = stepIntent(context, id, step, true)!!

    private fun stepIntent(context: Context, id: Long, step: Int, create: Boolean): PendingIntent? {
        val i = Intent(context, AlarmReceiver::class.java)
            .setAction(ACTION_STEP)
            .setData(Uri.parse("todo://task/$id/step/$step"))
            .putExtra(EXTRA_TASK_ID, id)
            .putExtra(EXTRA_STEP, step)
        val code = 1_000_000_000 + (id % 30_000).toInt() * 32 + step
        return PendingIntent.getBroadcast(context, code, i,
            (if (create) PendingIntent.FLAG_UPDATE_CURRENT else PendingIntent.FLAG_NO_CREATE) or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun alarmIntent(context: Context, id: Long, action: String): PendingIntent = alarmIntent(context, id, action, true)!!

    private fun alarmIntent(context: Context, id: Long, action: String, create: Boolean): PendingIntent? {
        val i = Intent(context, AlarmReceiver::class.java)
            .setAction(action)
            .setData(Uri.parse("todo://task/$id/$action")) // unique per task + type
            .putExtra(EXTRA_TASK_ID, id)
        val code = (id * 2 + if (action == ACTION_ADVANCE) 1 else 0).toInt()
        return PendingIntent.getBroadcast(
            context, code, i,
            (if (create) PendingIntent.FLAG_UPDATE_CURRENT else PendingIntent.FLAG_NO_CREATE) or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
