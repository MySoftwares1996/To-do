package com.mysoftwares.todo

import android.content.Context
import android.net.Uri

/**
 * Alarm settings: sound, vibrate only, the two quick snooze buttons, how often important
 * tasks ring again and how long an alarm rings. Device-protected storage, so they work
 * right after a reboot before the phone is unlocked.
 */
object AlarmPrefs {
    /** Choices offered in Settings (minutes). */
    val SNOOZE_CHOICES = listOf(5, 10, 15, 30, 60, 120)
    val NAG_CHOICES = listOf(5, 10, 15, 30)
    val RING_CHOICES = listOf(1, 3, 5, 10)

    private fun prefs(c: Context) =
        c.applicationContext.createDeviceProtectedStorageContext().getSharedPreferences("alarm", Context.MODE_PRIVATE)

    /** The result of the last full-screen alarm attempt, for Diagnostics. */
    fun overlayNote(c: Context): String = prefs(c).getString("overlay_last", null) ?: ""
    fun setOverlayNote(c: Context, text: String) = prefs(c).edit().putString("overlay_last", text).apply()

    fun sound(c: Context): Uri? = prefs(c).getString("sound", null)?.let(Uri::parse)
    fun setSound(c: Context, uri: Uri?) = prefs(c).edit().putString("sound", uri?.toString()).apply()

    /** Another sound for High-priority tasks (null = same as the normal sound). */
    fun soundHigh(c: Context): Uri? = prefs(c).getString("sound_high", null)?.let(Uri::parse)
    fun setSoundHigh(c: Context, uri: Uri?) = prefs(c).edit().putString("sound_high", uri?.toString()).apply()

    /** Start quietly and get louder over 30 seconds. */
    /** Loudness of this app's alarm, 10-100 %, on top of the phone's alarm volume. Other apps are not affected. */
    fun ringVolume(c: Context) = prefs(c).getInt("ring_volume", 100).coerceIn(10, 100)
    fun setRingVolume(c: Context, pct: Int) = prefs(c).edit().putInt("ring_volume", pct.coerceIn(10, 100)).apply()
    fun riseVolume(c: Context) = prefs(c).getBoolean("rise_volume", false)
    fun setRiseVolume(c: Context, on: Boolean) = prefs(c).edit().putBoolean("rise_volume", on).apply()

    /** Quiet hours: only Important tasks ring, the rest wait as silent notifications. */
    fun quietOn(c: Context) = prefs(c).getBoolean("quiet_on", false)
    fun setQuietOn(c: Context, on: Boolean) = prefs(c).edit().putBoolean("quiet_on", on).apply()
    fun quietFrom(c: Context) = prefs(c).getInt("quiet_from", 22 * 60)
    fun quietTo(c: Context) = prefs(c).getInt("quiet_to", 7 * 60)
    fun setQuiet(c: Context, from: Int, to: Int) = prefs(c).edit().putInt("quiet_from", from).putInt("quiet_to", to).apply()
    fun isQuietNow(c: Context): Boolean {
        if (!quietOn(c)) return false
        val t = java.time.LocalTime.now()
        return QuietHours.contains(quietFrom(c), quietTo(c), t.hour * 60 + t.minute)
    }

    /** Last time a test alarm was set (a monthly reminder to test is shown when it was long ago). */
    fun lastTestAt(c: Context): Long = prefs(c).getLong("last_test", 0)
    fun markTested(c: Context) = prefs(c).edit().putLong("last_test", System.currentTimeMillis()).apply()
    fun nudgeAt(c: Context): Long = prefs(c).getLong("test_nudge", 0)
    fun markNudged(c: Context) = prefs(c).edit().putLong("test_nudge", System.currentTimeMillis()).apply()

    fun vibrateOnly(c: Context) = prefs(c).getBoolean("vibrate_only", false)
    fun setVibrateOnly(c: Context, on: Boolean) = prefs(c).edit().putBoolean("vibrate_only", on).apply()

    fun snooze1(c: Context) = prefs(c).getInt("snooze1", 10)
    fun snooze2(c: Context) = prefs(c).getInt("snooze2", 60)
    fun setSnooze(c: Context, first: Int, second: Int) =
        prefs(c).edit().putInt("snooze1", first).putInt("snooze2", second).apply()

    fun nagMinutes(c: Context) = prefs(c).getInt("nag", 10)
    fun setNagMinutes(c: Context, m: Int) = prefs(c).edit().putInt("nag", m).apply()

    fun ringMinutes(c: Context) = prefs(c).getInt("ring", 3)
    fun setRingMinutes(c: Context, m: Int) = prefs(c).edit().putInt("ring", m).apply()

    /** Morning summary notification: on/off and time (minutes after midnight, default 8:30). */
    /** "Clear completed" time: older completions of repeating tasks are hidden from the Done tab. */
    fun doneClearedAt(c: Context) = prefs(c).getLong("done_cleared_at", 0)
    fun setDoneClearedAt(c: Context, ms: Long) = prefs(c).edit().putLong("done_cleared_at", ms).apply()

    fun summaryOn(c: Context) = prefs(c).getBoolean("summary_on", true)
    fun setSummaryOn(c: Context, on: Boolean) = prefs(c).edit().putBoolean("summary_on", on).apply()
    fun summaryMinutes(c: Context) = prefs(c).getInt("summary_at", 8 * 60 + 30)
    fun setSummaryMinutes(c: Context, m: Int) = prefs(c).edit().putInt("summary_at", m).apply()

    /** Time used by "Snooze until tomorrow" (minutes after midnight, default 9:00). */
    fun morningMinutes(c: Context) = prefs(c).getInt("morning", workStartMinutes(c)) // not chosen: when work starts

    /** Overdue count on the app icon. */
    fun badgeOn(c: Context) = prefs(c).getBoolean("badge_on", true)
    fun setBadgeOn(c: Context, on: Boolean) = prefs(c).edit().putBoolean("badge_on", on).apply()

    /** The next working day (skips weekly offs, holidays, leave), e.g. Friday → Monday. */
    fun nextWorkingDay(): java.time.LocalDate {
        var d = java.time.LocalDate.now().plusDays(1)
        var guard = 0
        while (!WorkDays.isWorkingDay(d) && guard++ < 60) d = d.plusDays(1)
        return d
    }

    /**
     * When an unanswered task rings again ([extraMin] = added to the wait): in working hours only, together with other
     * waiting tasks. See [AlarmLogic.nagTime] and [AlarmLogic.joinNag].
     */
    fun nagAt(c: Context, taskId: Long = -1, extraMin: Int = 0): Long {
        val zone = java.time.ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val due = TaskDb.get(c).get(taskId)?.dueAt?.let { java.time.LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(it), zone) }
        val wait = nagMinutes(c)
        val quiet = { m: Int -> quietOn(c) && QuietHours.contains(quietFrom(c), quietTo(c), m) }
        val wanted = AlarmLogic.nagTime(java.time.LocalDateTime.now(), due, wait + extraMin, workStartMinutes(c), workEndMinutes(c), WorkDays::isWorkingDay, quiet)
            .atZone(zone).toInstant().toEpochMilli()
        val near = alarmsAround(TaskDb.get(c).all(), wanted, wait * 60_000L).filter { it.id != taskId && !it.isPaused(now) }
        val (nags, real) = near.partition { AlarmLogic.isNag(it) }
        return AlarmLogic.joinNag(wanted, now, wait * 60_000L, nags.map { it.alarmAt }, real.map { it.alarmAt })
    }

    /** Tasks with an alarm still to ring, by alarm time; kept until the task list changes. */
    @Volatile private var coming: Pair<List<Task>, List<Task>>? = null

    /** Tasks whose coming alarm is within [range] of [at] (found by halving, not by reading the whole list). */
    private fun alarmsAround(all: List<Task>, at: Long, range: Long): List<Task> {
        val list = coming?.takeIf { it.first === all }?.second
            ?: all.filter { !it.done && it.alarmAt != it.rangFor }.sortedBy { it.alarmAt }.also { coming = all to it }
        fun firstFrom(t: Long): Int { val i = list.binarySearch { if (it.alarmAt < t) -1 else 1 }; return if (i < 0) -i - 1 else i }
        return list.subList(firstFrom(at - range), firstFrom(at + range + 1))
    }

    /** Settings that belong to one task or one moment on this phone: never part of a backup. */
    fun isTemporary(key: String) = key.startsWith("step_due_") || key.startsWith("step_rang_") || key.startsWith("adv_defer_") ||
        key.startsWith("last_") || key == "overlay_last" || key == "test_nudge" || key == "done_cleared_at"

    /** Removes what was remembered for tasks that no longer exist. */
    fun forgetMissing(c: Context, ids: Set<Long>) {
        val p = prefs(c)
        val old = p.all.keys.filter { k ->
            (k.startsWith("step_due_") || k.startsWith("step_rang_") || k.startsWith("adv_defer_")) &&
                k.removePrefix("step_due_").removePrefix("step_rang_").removePrefix("adv_defer_").substringBefore('_').toLongOrNull() !in ids
        }
        if (old.isNotEmpty()) p.edit().apply { old.forEach { remove(it) } }.apply()
    }

    /** Minimum gap between reminders, in minutes (0 = off). */
    val GAP_CHOICES = listOf(0, 5, 10, 15, 20, 30, 45, 60)
    fun gapMinutes(c: Context) = prefs(c).getInt("gap_min", 20)

    /** The last reminder that was shown or rung (time and task), for the gap between reminders. */
    fun lastReminderAt(c: Context): Long = prefs(c).getLong("last_reminder_at", 0)
    fun lastReminderTask(c: Context): Long = prefs(c).getLong("last_reminder_task", -1)
    /** A reminder was shown: a task joining a group keeps the group's start time, so the gap counts from the FIRST one. */
    fun markReminder(c: Context, taskId: Long) {
        val now = System.currentTimeMillis()
        val at = Spacing.groupStart(now, lastReminderAt(c), groupMinutes(c) * 60_000L, lastReminderTask(c) == taskId)
        prefs(c).edit().putLong("last_reminder_at", at).putLong("last_reminder_task", taskId).apply()
    }

    /**
     * A real alarm rang (not an automatic repeat, not an early reminder): only these make another alarm wait.
     */
    fun markAlarm(c: Context, taskId: Long) {
        val now = System.currentTimeMillis()
        val p = prefs(c)
        val at = Spacing.groupStart(now, p.getLong("last_alarm_at", 0), groupMinutes(c) * 60_000L, p.getLong("last_alarm_task", -1) == taskId)
        p.edit().putLong("last_alarm_at", at).putLong("last_alarm_task", taskId).apply()
    }
    fun lastAlarmAt(c: Context): Long = prefs(c).getLong("last_alarm_at", 0)
    fun alarmTooSoon(c: Context, taskId: Long): Boolean = Spacing.tooSoon(
        System.currentTimeMillis(), lastAlarmAt(c), gapMinutes(c) * 60_000L, prefs(c).getLong("last_alarm_task", -1) == taskId,
        groupMinutes(c) * 60_000L,
    )

    /**
     * True if this reminder comes less than the gap after a reminder of ANOTHER task: it must wait
     * (same task = the repeat of an Important task, which follows its own interval).
     */
    fun tooSoon(c: Context, taskId: Long): Boolean = Spacing.tooSoon(
        System.currentTimeMillis(), lastReminderAt(c), gapMinutes(c) * 60_000L, lastReminderTask(c) == taskId,
        groupMinutes(c) * 60_000L,
    )

    /** The checklist step that is ringing for a task (-1 = none), and the time of the last step alarm that rang. */
    fun stepDue(c: Context, taskId: Long): Int = prefs(c).getInt("step_due_$taskId", -1)
    fun setStepDue(c: Context, taskId: Long, index: Int) = prefs(c).edit().putInt("step_due_$taskId", index).apply()
    fun clearStepDue(c: Context, taskId: Long) {
        if (prefs(c).contains("step_due_$taskId")) prefs(c).edit().remove("step_due_$taskId").apply()
    }
    fun stepRangAt(c: Context, taskId: Long, index: Int): Long = prefs(c).getLong("step_rang_${taskId}_$index", 0)
    fun markStepRang(c: Context, taskId: Long, index: Int, at: Long) = prefs(c).edit().putLong("step_rang_${taskId}_$index", at).apply()

    /** Working hours (minutes after midnight): reminders are offered only inside them. Default 10:00 to 7:30 PM. */
    fun workStartMinutes(c: Context) = prefs(c).getInt("work_start", 10 * 60)
    fun workEndMinutes(c: Context) = prefs(c).getInt("work_end", 19 * 60 + 30)
    fun setWorkHours(c: Context, start: Int, end: Int) = prefs(c).edit().putInt("work_start", start).putInt("work_end", end).apply()

    /** Reminders this close together ring as ONE session (the others wait in the queue, nothing is delayed). */
    val GROUP_CHOICES = listOf(0, 2, 5, 10)
    fun groupMinutes(c: Context) = prefs(c).getInt("group_min", 5)
    fun setGroupMinutes(c: Context, m: Int) = prefs(c).edit().putInt("group_min", m).apply()

    /** The longest a reminder may be held back by the gap (0 = no limit). High and Important tasks: at most 5 minutes. */
    val MAX_HOLD_CHOICES = listOf(5, 10, 15, 20, 0)
    fun maxHoldMinutes(c: Context) = prefs(c).getInt("max_hold_min", 10)
    fun setMaxHoldMinutes(c: Context, m: Int) = prefs(c).edit().putInt("max_hold_min", m).apply()
    fun maxHoldMs(c: Context, t: Task): Long {
        val m = maxHoldMinutes(c)
        val urgent = t.important || t.priority == Priority.HIGH
        return (if (urgent && (m == 0 || m > 5)) 5 else m) * 60_000L
    }

    /** An early reminder that had to wait: when it will be shown (0 = none). */
    fun advanceDeferAt(c: Context, taskId: Long): Long = prefs(c).getLong("adv_defer_$taskId", 0)
    fun setAdvanceDefer(c: Context, taskId: Long, at: Long) {
        val e = prefs(c).edit()
        if (at > 0) e.putLong("adv_defer_$taskId", at) else e.remove("adv_defer_$taskId")
        e.apply()
    }
    fun setGapMinutes(c: Context, m: Int) = prefs(c).edit().putInt("gap_min", m).apply()

    /**
     * [wanted] moved forward to the next free slot so it is at least the gap away from the alarm
     * of every other pending task. [excludeId] is the task itself. Used for new tasks and early reminders, never for a
     * snooze: a time the user picks is kept. Alarms that already rang and automatic repeats do not take a slot.
     */
    fun spaced(c: Context, wanted: Long, excludeId: Long = -1, group: Boolean = true): Long {
        val gap = gapMinutes(c) * 60_000L
        if (gap <= 0) return wanted
        val now = System.currentTimeMillis()
        val others = TaskDb.get(c).all()
            .filter { !it.done && it.id != excludeId && !it.isPaused(now) && it.alarmAt >= now - gap && it.alarmAt != it.rangFor && !AlarmLogic.isNag(it) }
            .map { it.alarmAt }
        return Spacing.nextFree(wanted, others, gap, if (group) groupMinutes(c) * 60_000L else -1)
    }

    /** Next working day at the "tomorrow snooze" time, as epoch millis. */
    fun tomorrowMorning(c: Context): Long {
        val m = morningMinutes(c)
        return nextWorkingDay().atTime(m / 60, m % 60)
            .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
    }

    /** "Tomorrow 9:00 AM", or "Mon 9:00 AM" when tomorrow is an off day. */
    fun tomorrowLabel(c: Context): String {
        val at = tomorrowMorning(c)
        val time = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(at))
        val d = nextWorkingDay()
        return if (d == java.time.LocalDate.now().plusDays(1)) c.getString(R.string.n_snooze_tomorrow, time)
        else java.time.format.DateTimeFormatter.ofPattern("EEE").format(d) + " " + time
    }
    fun setMorningMinutes(c: Context, m: Int) = prefs(c).edit().putInt("morning", m).apply()

    /** Report: how late a completion may be and still count as "on time" (minutes; -1 = same day). */
    val ON_TIME_CHOICES: List<Pair<Int, String>>
        get() = listOf(0 to Res.s(R.string.ontime_due), 60 to Res.s(R.string.ontime_hour), -1 to Res.s(R.string.ontime_day))
    fun onTimeMinutes(c: Context) = prefs(c).getInt("on_time", 60)
    fun setOnTimeMinutes(c: Context, m: Int) = prefs(c).edit().putInt("on_time", m).apply()

    /** True if a task done at [doneAt] counts as on time for [dueAt]. */
    fun isOnTime(c: Context, dueAt: Long, doneAt: Long): Boolean = onTimeRule(c)(dueAt, doneAt)

    /** The same, with the setting read once: the report asks this for every completed task. */
    fun onTimeRule(c: Context): (Long, Long) -> Boolean {
        val m = onTimeMinutes(c)
        val zone = java.time.ZoneId.systemDefault()
        fun day(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
        return { dueAt, doneAt -> if (m >= 0) doneAt <= dueAt + m * 60_000L else !day(doneAt).isAfter(day(dueAt)) }
    }

    /** "10 min", "1 hour", "2 hours" */
    fun label(minutes: Int): String = when {
        minutes < 60 -> Res.f(R.string.dur_min, minutes)
        minutes == 60 -> Res.s(R.string.dur_1h)
        minutes % 60 == 0 -> Res.f(R.string.dur_hours, minutes / 60)
        else -> Res.f(R.string.dur_h_min, minutes / 60, minutes % 60)
    }
}
