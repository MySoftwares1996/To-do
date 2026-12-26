package com.mysoftwares.todo

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat

/** Receives the system alarm and starts ringing. */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == AlarmScheduler.ACTION_BACKUP) {
            // A backup to a cloud folder can be slow: the broadcast is released after 8 seconds at the
            // latest (Android allows about 10), the backup carries on in the background.
            val pending = goAsync()
            val released = java.util.concurrent.atomic.AtomicBoolean(false)
            fun release() { if (released.compareAndSet(false, true)) runCatching { pending.finish() } }
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ release() }, 8_000)
            AppExecutors.net.execute {
                try { Backup.runTimed(context); AlarmScheduler.scheduleBackup(context) } finally { release() }
            }
            return
        }
        if (intent.action == AlarmScheduler.ACTION_SUMMARY) {
            Notifications.showSummary(context)
            AlarmScheduler.scheduleSummary(context) // tomorrow
            return
        }
        if (intent.action == AlarmScheduler.ACTION_REPLAN) {
            // A very long list: the next alarms are set before the ones already set run out.
            val pending = goAsync()
            AppExecutors.io.execute { try { AlarmScheduler.rescheduleAll(context) } finally { runCatching { pending.finish() } } }
            return
        }
        val id = intent.getLongExtra(AlarmScheduler.EXTRA_TASK_ID, -1)
        Notifications.updateBadge(context) // this task is now due: count it on the app icon
        if (id < 0) return
        // Keep the CPU awake until the ringing service has started.
        val wl = context.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OfficeToDo:alarm")
        wl.acquire(10_000) // enough to start the ringing service, which holds its own wake lock

        val db = TaskDb.get(context)
        val task = db.get(id) ?: return
        if (task.done) return
        val now = System.currentTimeMillis()

        when (intent.action) {
            AlarmScheduler.ACTION_ADVANCE -> {
                // Stale (task edited) – just re-arm the next one.
                val postponed = AlarmPrefs.advanceDeferAt(context, task.id).takeIf { it in 1..(now + 60_000) && now < task.dueAt }
                val at = task.dueAdvance(now) ?: postponed ?: run { AlarmScheduler.schedule(context, task); return }
                AlarmPrefs.setAdvanceDefer(context, task.id, 0)
                // Another reminder just fired: this early reminder waits for the next free time,
                // or is dropped when that would be too close to the due time (the alarm itself is coming).
                if (AlarmPrefs.tooSoon(context, task.id)) {
                    val slot = AlarmPrefs.spaced(context, AlarmPrefs.lastReminderAt(context) + AlarmPrefs.gapMinutes(context) * 60_000L, task.id)
                    if (slot < task.dueAt - 60_000L) AlarmPrefs.setAdvanceDefer(context, task.id, slot)
                    else db.save(task.copy(advanceShownFor = at))
                    AlarmScheduler.schedule(context, db.get(task.id) ?: task)
                    return
                }
                AlarmPrefs.markReminder(context, task.id)
                Notifications.showAdvance(context, task) // silent notification…
                if (AlarmPrefs.isQuietNow(context)) { /* quiet hours: no chime */ }
                else EarlyChime.play(context, task.id, goAsync())       // …plus the sound 5 times
                // Remember which early reminder was shown; the next one (if any) is armed.
                AlarmScheduler.schedule(context, db.save(task.copy(advanceShownFor = maxOf(at, task.advanceShownFor))))
            }
            AlarmScheduler.ACTION_STEP -> {
                // A checklist step reached its own date and time.
                val i = intent.getIntExtra(AlarmScheduler.EXTRA_STEP, -1)
                val step = task.checklist.getOrNull(i)
                if (step == null || step.done || step.at < 0 || step.at > now + 60_000 || AlarmPrefs.stepRangAt(context, task.id, i) == step.at) {
                    AlarmScheduler.schedule(context, task) // stale (step edited, ticked or already rung)
                    return
                }
                // This task is already ringing (itself, or another step): don't replace it, try this step again shortly.
                val other = AlarmPrefs.stepDue(context, task.id)
                if (AlarmService.isActive(task.id) && other != i && (other < 0 || task.checklist.getOrNull(other)?.done == false)) {
                    val later = task.checklist.mapIndexed { k, c -> if (k == i) c.movedTo(now + 2 * 60_000L) else c }
                    AlarmScheduler.schedule(context, db.save(task.copy(checklist = later)))
                    return
                }
                AlarmPrefs.markStepRang(context, task.id, i, step.at)
                AlarmPrefs.markReminder(context, task.id)
                AlarmPrefs.markAlarm(context, task.id)
                AlarmLog.record(context, step.at, now, step.text)
                AlarmPrefs.setStepDue(context, task.id, i)
                if (AlarmPrefs.isQuietNow(context) && !task.important) Notifications.showDue(context, task, silent = true)
                else if (task.remindType == RemindType.NOTIFICATION) Notifications.showDue(context, task)
                else ring(context, task)
            }
            AlarmScheduler.ACTION_ALARM -> {
                val rungBefore = task.alarmAt == task.rangFor
                // Stale alarm (edited to a later time), already ringing, or rung and not due again yet: just re-arm.
                if (task.alarmAt > now + 60_000 || (rungBefore && (AlarmService.isActive(task.id) ||
                        !AlarmLogic.ringsAgain(task, now, AlarmPrefs.nagMinutes(context) * 60_000L)))) {
                    AlarmScheduler.schedule(context, task)
                    return
                }
                val nag = rungBefore || AlarmLogic.isNag(task)
                // Another task's own alarm rang less than the gap ago: this one waits for the next free time, but only
                // up to the limit (shorter for High / Important). A time the user picked and automatic repeats are
                // never held, and an automatic repeat never makes a real alarm wait.
                val cap = AlarmPrefs.maxHoldMs(context, task)
                if (!nag && AlarmLogic.mayHold(task) && AlarmPrefs.alarmTooSoon(context, task.id) && !Spacing.mustRing(now, task.dueAt, cap)) {
                    val last = AlarmPrefs.lastAlarmAt(context) + AlarmPrefs.gapMinutes(context) * 60_000L
                    val slot = Spacing.holdUntil(AlarmPrefs.spaced(context, last, task.id), task.dueAt, cap)
                    AlarmScheduler.schedule(context, db.save(task.copy(snoozeUntil = slot, autoRepeat = true)))
                    return
                }
                if (!nag) { AlarmPrefs.markReminder(context, task.id); AlarmPrefs.markAlarm(context, task.id) }
                AlarmPrefs.clearStepDue(context, task.id) // the task's own alarm: show the whole task
                val due = if (rungBefore) task.copy(snoozeUntil = now, autoRepeat = true) else task
                AlarmLog.record(context, due.alarmAt, now, task.title) // for Alarm health → Last 7 days
                val quiet = AlarmPrefs.isQuietNow(context) && !task.important
                val rings = !quiet && task.remindType != RemindType.NOTIFICATION
                if (rings) AlarmService.markStarting(task.id) // before saving, so nothing else re-plans a ringing task
                val rang = db.save(due.copy(rangFor = due.alarmAt))
                AlarmScheduler.schedule(context, rang) // what comes after this ring is armed now, not only when it is answered
                // Quiet hours: only Important tasks ring; the others wait as a silent notification.
                if (quiet) Notifications.showQuietDue(context)
                else if (rings) ring(context, rang) else notifyOnly(context, rang)
            }
        }
    }

    companion object {
        /** "Notification" reminder type: one notification with sound, no ringing screen. */
        fun notifyOnly(context: Context, task: Task) {
            Notifications.showDue(context, task)
            if (task.important) {
                // Important: come back every few minutes until Done.
                val db = TaskDb.get(context)
                AlarmScheduler.schedule(
                    context,
                    db.save(task.copy(snoozeUntil = AlarmPrefs.nagAt(context, task.id), autoRepeat = true))
                )
            }
        }

        fun ring(context: Context, task: Task) {
            try {
                AlarmService.markStarting(task.id)
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, AlarmService::class.java)
                        .setAction(AlarmService.ACTION_RING)
                        .putExtra(AlarmScheduler.EXTRA_TASK_ID, task.id)
                )
            } catch (e: Exception) {
                // Backup path: a looping, insistent alarm notification.
                Log.e("AlarmReceiver", "Could not start ringing service, using backup alarm", e)
                Notifications.notify(context, task.id.toInt(), Notifications.buildAlarm(context, task, fallback = true))
            }
        }
    }
}
