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

    /**
     * Android allows an app about 500 alarms and refuses every one after that. Only the nearest [MAX_ARMED] are set;
     * a re-plan alarm sets the next ones long before these run out, so a list of any length keeps ringing.
     */
    const val MAX_ARMED = 400
    private const val REPLAN_BEFORE = 60 * 60_000L
    const val ACTION_REPLAN = "com.mysoftwares.todo.REPLAN"

    /** One system alarm of a task: its own alarm, its next early reminder, or one checklist step. */
    private class Want(val at: Long, val action: String, val step: Int = -1) {
        val key get() = if (step >= 0) "$action#$step" else action
    }

    /** The alarms that are set now: "task id|kind" and time. A leaf lock: nothing else is called while it is held. */
    private val armed = HashMap<String, Long>()
    private var armedLoaded = false
    /** When the next re-plan is set, or 0. It always comes before the first alarm that could not be set. */
    @Volatile internal var replanAt = 0L
        private set
    private var armedKnown = false

    private fun armedPrefs(c: Context) =
        c.applicationContext.createDeviceProtectedStorageContext().getSharedPreferences("armed", Context.MODE_PRIVATE)

    private fun loadArmed(c: Context) = synchronized(armed) {
        if (armedLoaded) return@synchronized
        armedLoaded = true
        val text = armedPrefs(c).getString("list", null)
        armedKnown = text != null
        replanAt = armedPrefs(c).getLong("replan", 0)
        text?.split(";")?.forEach { p -> p.split("=").takeIf { it.size == 2 }?.let { (k, at) -> at.toLongOrNull()?.let { armed[k] = it } } }
    }

    /** [complete]: every task was looked at, so from now on this list can be trusted. */
    private fun saveArmed(c: Context, complete: Boolean = false) {
        val text = synchronized(armed) { if (complete) armedKnown = true; if (!armedKnown) return; armed.entries.joinToString(";") { "${it.key}=${it.value}" } }
        armedPrefs(c).edit().putString("list", text).apply()
    }

    /**
     * Held while one task is read and its alarms are set, so a slower re-plan in the background can never put an old
     * time back over a new one. Never taken inside [TaskDb.inTransaction].
     */
    private val planLock = Any()

    fun schedule(context: Context, task: Task) = synchronized(planLock) {
        cancelAlarms(context, task.id, thorough = true)
        val now = System.currentTimeMillis()
        wanted(context, task, now).forEach { arm(context, task.id, it, now) }
        saveArmed(context)
    }

    /** Several tasks changed in one step. */
    fun schedule(context: Context, tasks: List<Task>) {
        if (tasks.size > 50) rescheduleAll(context) else tasks.forEach { schedule(context, it) }
    }

    /** Every alarm this task needs from [now] on. */
    private fun wanted(context: Context, task: Task, now: Long): List<Want> {
        if (task.done) return emptyList()
        val out = ArrayList<Want>(3)

        // Main alarm. If its time already passed (phone was off, app was killed…)
        // and it has not rung yet, ring a few seconds from now instead of skipping it.
        if (task.alarmAt != task.rangFor) out += Want(maxOf(task.alarmAt, now + 3_000), ACTION_ALARM)
        else followUpAt(context, task, now)?.let { out += Want(it, ACTION_ALARM) }

        // Checklist steps that have their own date and time ring on their own (first MAX_STEPS steps).
        task.checklist.take(MAX_STEPS).forEachIndexed { i, step ->
            if (step.done || step.at < 0) return@forEachIndexed
            Spacing.stepAlarmAt(step.at, now, AlarmPrefs.stepRangAt(context, task.id, i))?.let { out += Want(it, ACTION_STEP, i) }
        }

        // Advance ("due tomorrow") reminder, only if still in the future, or the time an early
        // reminder was moved to so that reminders keep their gap.
        val deferred = AlarmPrefs.advanceDeferAt(context, task.id).takeIf { it > now }
        val advanceAt = listOfNotNull(task.nextAdvanceAfter(now), deferred).minOrNull()
        if (advanceAt != null && task.snoozeUntil == 0L) out += Want(advanceAt, ACTION_ADVANCE)
        return out
    }

    private fun intentFor(context: Context, id: Long, w: Want, create: Boolean = true): PendingIntent? =
        if (w.step >= 0) stepIntent(context, id, w.step, create) else alarmIntent(context, id, w.action, create)

    /** Sets one alarm. At the limit, the furthest alarm makes room for a nearer one and is set again later. */
    private fun arm(context: Context, id: Long, w: Want, now: Long) {
        val key = "$id|${w.key}"
        var evict: String? = null
        var waiting = 0L // the time of the alarm that has to wait for the next round
        val fits = synchronized(armed) {
            if (armed.size >= MAX_ARMED) armed.values.removeAll { it < now - 60_000L } // already rang
            if (armed.size >= MAX_ARMED && key !in armed) {
                val last = armed.maxByOrNull { it.value }!!
                waiting = maxOf(last.value, w.at)
                if (last.value <= w.at) return@synchronized false
                evict = last.key
                armed.remove(last.key)
            }
            armed[key] = w.at
            true
        }
        evict?.let { drop(context, it) }
        if (waiting != 0L && (replanAt < now || waiting < replanAt + REPLAN_BEFORE)) planNextRound(context, waiting - REPLAN_BEFORE)
        if (fits && !setAlarm(context, w.at, intentFor(context, id, w)!!)) synchronized(armed) { armed.remove(key) }
    }

    /** Cancels one alarm by its key, and drops the system's record of it so nothing is left behind. */
    private fun drop(context: Context, key: String) {
        val id = key.substringBefore('|').toLongOrNull() ?: return
        val kind = key.substringAfter('|')
        val step = kind.substringAfter('#', "-1").toIntOrNull() ?: -1
        val pi = intentFor(context, id, Want(0, kind.substringBefore('#'), step), create = false) ?: return
        context.getSystemService(AlarmManager::class.java).cancel(pi)
        pi.cancel()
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
        if (cancelAlarms(context, id, thorough = true)) saveArmed(context)
    }

    /** Cancels all alarms of a task. [thorough]: also look for ones that are not on the list. Returns true if there were any. */
    private fun cancelAlarms(context: Context, id: Long, thorough: Boolean = false): Boolean {
        loadArmed(context)
        if (!synchronized(armed) { armedKnown }) {
            // Alarms set by an older version of the app are not on the list: look for each kind.
            drop(context, "$id|$ACTION_ALARM"); drop(context, "$id|$ACTION_ADVANCE")
            for (i in 0 until MAX_STEPS) drop(context, "$id|$ACTION_STEP#$i")
        } else if (thorough) { drop(context, "$id|$ACTION_ALARM"); drop(context, "$id|$ACTION_ADVANCE") }
        val prefix = "$id|"
        val mine = synchronized(armed) { armed.keys.filter { it.startsWith(prefix) }.onEach { armed.remove(it) } }
        mine.forEach { drop(context, it) }
        return mine.isNotEmpty()
    }

    /** Re-arm every pending task. Safe to call any time (app start, boot, time change). */
    fun rescheduleAll(context: Context) {
        try {
            val db = TaskDb.get(context)
            TaskActions.moveToRingDay(context)
            val now = System.currentTimeMillis()
            // Alarms missed hours ago (phone off, long update…) do not all ring at once: they stay as
            // overdue tasks and appear in ONE notice. Important tasks keep ringing (they nag until done).
            val staleLimit = now - 6 * 3_600_000L
            fun isStale(t: Task) = !t.done && !t.important && t.alarmAt != t.rangFor && t.alarmAt < staleLimit
            val stale = db.all().filter(::isStale)
            if (stale.isNotEmpty()) {
                db.inTransaction {
                    stale.forEach { old -> db.get(old.id)?.takeIf(::isStale)?.let { db.save(it.copy(rangFor = it.alarmAt, snoozeUntil = 0, autoRepeat = false)) } }
                }
                Notifications.showCaughtUp(context, stale)
            }
            // Important tasks keep nagging until Done: one whose nag was lost (phone off, update) starts again.
            // Never one that is ringing right now: that would silence it.
            fun lostNag(t: Task) = AlarmLogic.needsNag(t, now) && !AlarmService.isActive(t.id)
            val lost = db.all().filter(::lostNag).map { it.id to AlarmPrefs.nagAt(context, it.id) }
            if (lost.isNotEmpty()) db.inTransaction {
                lost.forEach { (id, at) -> db.get(id)?.takeIf(::lostNag)?.let { db.save(it.copy(snoozeUntil = at, autoRepeat = true)) } }
            }
            armNearest(context, db, now)
            scheduleSummary(context)
            scheduleBackup(context)
            Notifications.updateBadge(context)
        } catch (e: Exception) {
            Log.e(TAG, "rescheduleAll failed", e)
        }
    }

    /** Sets the nearest [MAX_ARMED] alarms of all tasks, cancels the ones no longer needed, and plans the next round. */
    private fun armNearest(context: Context, db: TaskDb, now: Long) {
        loadArmed(context)
        val first = !synchronized(armed) { armedKnown }
        class Plan(val id: Long, val at: Long)
        val plans = ArrayList<Plan>()
        val all = db.all()
        all.forEach { t ->
            if (first) cancelAlarms(context, t.id) // once after the update: clear what the older version had set
            wanted(context, t, now).forEach { plans += Plan(t.id, it.at) }
        }
        if (plans.size > MAX_ARMED) plans.sortBy { it.at }
        val chosen = plans.take(MAX_ARMED).mapTo(LinkedHashSet()) { it.id }
        val seen = all.associateBy { it.id }
        val spare = synchronized(armed) { armed.keys.mapNotNull { it.substringBefore('|').toLongOrNull() }.filter { it !in chosen }.toSet() }
        spare.forEach { id ->
            synchronized(planLock) {
                // Added or changed while this plan was made: its own alarms are already right.
                val t = db.get(id)
                if (t == null || t == seen[id]) cancelAlarms(context, id)
            }
        }
        // Read each task again: it may just have changed.
        chosen.forEach { id ->
            synchronized(planLock) {
                cancelAlarms(context, id)
                db.get(id)?.let { t -> wanted(context, t, now).forEach { arm(context, id, it, now) } }
            }
        }
        saveArmed(context, complete = true)
        planNextRound(context, if (plans.size > MAX_ARMED) minOf(plans[MAX_ARMED / 2].at, plans[MAX_ARMED].at - REPLAN_BEFORE) else null)
    }

    /** More alarms are waiting than Android allows: set the next ones when about half of these have rung. */
    private fun planNextRound(context: Context, at: Long?) {
        val am = context.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(
            context, Int.MAX_VALUE - 2, Intent(context, AlarmReceiver::class.java).setAction(ACTION_REPLAN),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        am.cancel(pi)
        replanAt = if (at == null) 0 else maxOf(at, System.currentTimeMillis() + 60_000L)
        armedPrefs(context).edit().putLong("replan", replanAt).apply()
        if (at != null) runCatching { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, replanAt, pi) }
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

    /** Returns false if the system refused the alarm (it allows an app only a limited number). */
    private fun setAlarm(context: Context, at: Long, op: PendingIntent): Boolean {
        val am = context.getSystemService(AlarmManager::class.java)
        try {
            if (canScheduleExact(context)) {
                val show = PendingIntent.getActivity(
                    context, 0, Intent(context, MainActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                am.setAlarmClock(AlarmManager.AlarmClockInfo(at, show), op)
                return true
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "Exact alarm not allowed, falling back", e)
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Too many alarms set", e)
            return false
        }
        // Fallback (exact alarms disabled by the user): still fires in Doze, may be a few minutes late.
        return try { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, op); true } catch (e: IllegalStateException) { false }
    }

    /** True when the main alarm of this task is armed in the system (used by tests and the diagnostics). */
    fun isArmed(context: Context, id: Long): Boolean = alarmIntent(context, id, ACTION_ALARM, create = false) != null

    /** True when checklist step [step] of this task has its own alarm armed. */
    fun isStepArmed(context: Context, id: Long, step: Int): Boolean = stepIntent(context, id, step, create = false) != null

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
