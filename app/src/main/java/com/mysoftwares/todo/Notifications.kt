package com.mysoftwares.todo

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.media.AudioAttributes
import android.media.RingtoneManager
import androidx.core.app.NotificationCompat
import java.text.DateFormat
import java.util.Date

object Notifications {
    /** Used while the alarm service is ringing (service plays the sound itself). */
    const val CH_ALARM = "alarm_ringing_v1"
    /** Used if the ringing service could not start: the notification itself loops the alarm sound. */
    const val CH_ALARM_FALLBACK = "alarm_fallback_v1"
    /** Same alarm notification, but silent and without a pop-up banner: used while the full-screen alarm is already on screen. */
    const val CH_ALARM_QUIET = "alarm_quiet_v2"
    /** Advance reminders and "you missed this" reminders. */
    const val CH_REMINDER = "reminder_v1"
    /** Early reminders: silent channel, the app plays the sound 5 times itself (EarlyChime). */
    const val CH_EARLY = "early_v1"
    /** Silent "3 overdue tasks" notification that puts the count on the app icon. */
    const val CH_BADGE = "badge_v2"
    /** Short "Marked done · Undo" notice. */
    const val CH_UNDO = "undo_v1"
    private const val UNDO_ID = NotificationIds.UNDO
    private const val BADGE_ID = NotificationIds.BADGE

    fun createChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        runCatching { nm.deleteNotificationChannel("badge_v1") } // replaced by badge_v2
        val alarmAudio = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

        nm.createNotificationChannel(
            NotificationChannel(CH_ALARM, context.getString(R.string.ch_alarm), NotificationManager.IMPORTANCE_HIGH).apply {
                description = context.getString(R.string.ch_alarm_desc)
                setSound(null, null)
                enableVibration(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                setBypassDnd(true)
            }
        )
        runCatching { nm.deleteNotificationChannel("alarm_quiet_v1") } // old, low-importance version
        nm.createNotificationChannel(
            NotificationChannel(CH_ALARM_QUIET, context.getString(R.string.ch_alarm_quiet), NotificationManager.IMPORTANCE_DEFAULT).apply {
                setSound(null, null)
                enableVibration(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                setShowBadge(false)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_ALARM_FALLBACK, context.getString(R.string.ch_backup), NotificationManager.IMPORTANCE_HIGH).apply {
                description = context.getString(R.string.ch_backup_desc)
                setSound(alarmSound(), alarmAudio)
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 800, 400, 800)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                setBypassDnd(true)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_EARLY, context.getString(R.string.ch_early), NotificationManager.IMPORTANCE_HIGH).apply {
                description = context.getString(R.string.ch_early_desc)
                setSound(null, null)
                enableVibration(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_UNDO, context.getString(R.string.ch_undo), NotificationManager.IMPORTANCE_LOW).apply {
                description = context.getString(R.string.ch_undo_desc)
                setSound(null, null)
                enableVibration(false)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_BADGE, context.getString(R.string.ch_badge), NotificationManager.IMPORTANCE_LOW).apply {
                description = context.getString(R.string.ch_badge_desc)
                setSound(null, null)
                enableVibration(false)
                setShowBadge(true)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_REMINDER, context.getString(R.string.ch_reminder), NotificationManager.IMPORTANCE_HIGH).apply {
                description = context.getString(R.string.ch_reminder_desc)
                enableVibration(true)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
        )
    }

    fun alarmSound() =
        RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)

    fun formatTime(millis: Long): String =
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(millis))

    fun alarmText(task: Task): String =
        if (task.important) Res.f(R.string.n_important_due, formatTime(task.dueAt))
        else Res.f(R.string.n_due, formatTime(task.dueAt))

    /** The ringing notification: full-screen alarm over the lock screen + Done/Snooze buttons. */
    fun buildAlarm(context: Context, task: Task, fallback: Boolean, more: Int = 0, quiet: Boolean = false, reminder: Boolean = false): Notification {
        val fullScreen = PendingIntent.getActivity(
            context, task.id.toInt(),
            Intent(context, AlarmActivity::class.java)
                .putExtra(AlarmScheduler.EXTRA_TASK_ID, task.id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        // A checklist step is ringing: its text is the title and the buttons act on that step only.
        val stepIdx = AlarmPrefs.stepDue(context, task.id)
        val step = task.checklist.getOrNull(stepIdx)?.takeIf { stepIdx >= 0 && !it.done }
        val b = NotificationCompat.Builder(context, if (reminder) CH_REMINDER else if (fallback) CH_ALARM_FALLBACK else if (quiet) CH_ALARM_QUIET else CH_ALARM)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle((if (task.important) "⚠ " else "⏰ ") + (step?.text ?: task.title))
            .setContentText((if (step != null) context.getString(R.string.alarm_step_of, task.title) else alarmText(task)) +
                if (more > 0) "  ·  " + context.getString(R.string.q_more_due, more) else "")
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                alarmText(task) + (if (more > 0) "\n" + context.getString(R.string.q_more_due, more) else "") +
                    if (task.notes.isNotBlank()) "\n${task.notes}" else ""))
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(if (quiet) NotificationCompat.PRIORITY_DEFAULT else NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(!reminder)
            .setAutoCancel(false)
            .apply { if (quiet) setSilent(true) else if (!reminder) setFullScreenIntent(fullScreen, true) }
            .setContentIntent(fullScreen)
        if (step != null) {
            b.addAction(0, context.getString(R.string.alarm_step_done), ActionReceiver.stepIntent(context, task.id, stepIdx, ActionReceiver.ACTION_STEP_DONE))
            b.addAction(0, context.getString(R.string.n_snooze, AlarmPrefs.label(AlarmPrefs.snooze1(context))), ActionReceiver.stepIntent(context, task.id, stepIdx, ActionReceiver.ACTION_STEP_SNOOZE))
        } else {
            // Some steps ticked but not all: ask the next ring time on the alarm screen instead of finishing the task.
            if (task.checklist.any { it.done } && !task.checklist.all { it.done })
                b.addAction(0, context.getString(R.string.alarm_next_ring), fullScreen)
            else b.addAction(0, context.getString(R.string.msg_done), ActionReceiver.intent(context, task.id, ActionReceiver.ACTION_DONE, task.dueAt))
            b.addAction(0, context.getString(R.string.n_snooze, AlarmPrefs.label(AlarmPrefs.snooze1(context))), ActionReceiver.intent(context, task.id, ActionReceiver.ACTION_SNOOZE))
            b.addAction(0, AlarmPrefs.tomorrowLabel(context), ActionReceiver.intent(context, task.id, ActionReceiver.ACTION_SNOOZE_TOMORROW))
        }
        if (fallback) {
            b.setSound(alarmSound(), android.media.AudioManager.STREAM_ALARM)
            b.setVibrate(longArrayOf(0, 800, 400, 800))
        }
        // The backup alarm repeats its sound until it is answered: end it after the ring time like the normal alarm.
        if (fallback) b.setTimeoutAfter(AlarmPrefs.ringMinutes(context) * 60_000L)
        val n = b.build()
        if (fallback) n.flags = n.flags or Notification.FLAG_INSISTENT // loop sound until handled
        return n
    }

    /** Sticky reminder left in the notification shade after an alarm was not answered. */
    fun showMissed(context: Context, task: Task, againAt: Long = 0) {
        val open = PendingIntent.getActivity(
            context, task.id.toInt(),
            Intent(context, AlarmActivity::class.java).putExtra(AlarmScheduler.EXTRA_TASK_ID, task.id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        // The real time it comes back: outside working hours that is the next working morning, not "in 10 minutes".
        val text = context.getString(R.string.n_not_done) +
            if (againAt > 0) " " + context.getString(R.string.ring_again, TaskAdapter.friendlyTime(againAt)) + "." else ""
        val n = NotificationCompat.Builder(context, CH_REMINDER)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.n_pending, task.title))
            .setContentText(text + " " + context.getString(R.string.n_due, formatTime(task.dueAt)))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setOngoing(task.important)
            .setContentIntent(open)
            .addAction(0, context.getString(R.string.msg_done), ActionReceiver.intent(context, task.id, ActionReceiver.ACTION_DONE, task.dueAt))
            .addAction(0, AlarmPrefs.tomorrowLabel(context), ActionReceiver.intent(context, task.id, ActionReceiver.ACTION_SNOOZE_TOMORROW))
            .addAction(ActionReceiver.noteAction(context, task.id, task.dueAt))
            .build()
        notify(context, task.id.toInt(), n)
    }

    /** When the last due-time reminder made a sound. */
    @Volatile private var lastDueSound = 0L

    /** Due-time reminder for tasks set to "Notification" (no ringing screen). */
    fun showDue(context: Context, task: Task, silent: Boolean = false) {
        // Several notification reminders at the same time: only the first one makes a sound.
        val nowMs = System.currentTimeMillis()
        val quiet = silent || nowMs - lastDueSound < 20_000
        if (!quiet) lastDueSound = nowMs
        val open = PendingIntent.getActivity(
            context, task.id.toInt(),
            Intent(context, AlarmActivity::class.java).putExtra(AlarmScheduler.EXTRA_TASK_ID, task.id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(context, CH_REMINDER)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle((if (task.important) "⚠ " else "") + task.title)
            .setContentText(alarmText(task))
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                alarmText(task) + if (task.notes.isNotBlank()) "\n${task.notes}" else ""))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setSilent(quiet)
            .setOngoing(task.important)
            .setContentIntent(open)
            .addAction(0, context.getString(R.string.msg_done), ActionReceiver.intent(context, task.id, ActionReceiver.ACTION_DONE, task.dueAt))
            .addAction(0, context.getString(R.string.n_snooze, AlarmPrefs.label(AlarmPrefs.snooze1(context))), ActionReceiver.intent(context, task.id, ActionReceiver.ACTION_SNOOZE))
            .addAction(ActionReceiver.noteAction(context, task.id, task.dueAt))
            .build()
        notify(context, task.id.toInt(), n)
    }

    /** The automatic backup could not be written (storage full, folder removed…). */
    fun showBackupFailed(context: Context) {
        val open = PendingIntent.getActivity(
            context, 10, Intent(context, BackupActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(context, CH_REMINDER)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.bkfail_title))
            .setContentText(context.getString(R.string.bkfail_text))
            .setStyle(NotificationCompat.BigTextStyle().bigText(context.getString(R.string.bkfail_text)))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        notify(context, NotificationIds.BACKUP_FAILED, n)
    }

    /** One notice for reminders that were missed while the phone was off. */
    fun showCaughtUp(context: Context, tasks: List<Task>) {
        val open = PendingIntent.getActivity(
            context, 9, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val style = NotificationCompat.InboxStyle()
        tasks.sortedBy { it.dueAt }.take(6).forEach { style.addLine(formatTime(it.dueAt) + "  " + it.title) }
        if (tasks.size > 6) style.setSummaryText(context.getString(R.string.summary_more, tasks.size - 6))
        val n = NotificationCompat.Builder(context, CH_REMINDER)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.caught_up_title, tasks.size))
            .setContentText(context.getString(R.string.caught_up_text))
            .setStyle(style)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        notify(context, NotificationIds.CAUGHT_UP, n)
    }

    /**
     * Quiet hours: tasks that come due are not shown one by one (that would be a pile of notifications by morning)
     * but as ONE silent notification that lists them all and is refreshed each time another one comes due.
     */
    fun showQuietDue(context: Context) {
        val now = System.currentTimeMillis()
        val waiting = TaskDb.get(context).all()
            .filter {
                // Only what actually came due inside the quiet window, not a task that was already overdue in the afternoon.
                val at = java.time.Instant.ofEpochMilli(it.alarmAt).atZone(java.time.ZoneId.systemDefault()).toLocalTime()
                !it.done && it.alarmAt <= now + 60_000 && it.alarmAt >= now - 12 * 3_600_000L && !it.important &&
                    QuietHours.contains(AlarmPrefs.quietFrom(context), AlarmPrefs.quietTo(context), at.hour * 60 + at.minute)
            }
            .sortedWith(compareByDescending<Task> { it.priority.ordinal }.thenBy { it.alarmAt })
        if (waiting.isEmpty()) return
        val style = NotificationCompat.InboxStyle()
        waiting.take(6).forEach { t ->
            val time = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(t.alarmAt))
            style.addLine("$time  ${t.priority.marks} ${t.title}".replace("  ", " "))
        }
        if (waiting.size > 6) style.setSummaryText(context.getString(R.string.summary_more, waiting.size - 6))
        val open = PendingIntent.getActivity(
            context, 8, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(context, CH_REMINDER)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.quiet_title, waiting.size))
            .setContentText(waiting.first().title)
            .setStyle(style)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        notify(context, NotificationIds.QUIET, n)
    }

    /** Morning summary: "Today: 3 tasks · 1 overdue" with the task names. Nothing if the day is empty. */
    fun showSummary(context: Context) {
        // No morning summary on weekly offs, holidays and leave days.
        context.getSystemService(NotificationManager::class.java).cancel(NotificationIds.QUIET) // replaced by this summary
        if (!WorkDays.isWorkingDay(java.time.LocalDate.now())) return
        val now = System.currentTimeMillis()
        val endOfDay = java.time.LocalDate.now().plusDays(1).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val due = TaskDb.get(context).all().filter { !it.done && it.dueAt < endOfDay }
            .sortedWith(compareByDescending<Task> { it.dueAt < now }.thenByDescending { it.priority.ordinal }.thenBy { it.dueAt })
        if (due.isEmpty()) return
        val overdue = due.count { it.dueAt < now }
        val title = context.getString(R.string.summary_title, due.size) +
            if (overdue > 0) context.getString(R.string.summary_overdue, overdue) else ""
        val style = NotificationCompat.InboxStyle()
        due.take(6).forEach { t ->
            val time = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(t.dueAt))
            style.addLine((if (t.dueAt < now) "⚠ " else "") + "$time  ${t.priority.marks} ${t.title}".replace("  ", " "))
        }
        if (due.size > 6) style.setSummaryText(context.getString(R.string.summary_more, due.size - 6))
        val open = PendingIntent.getActivity(
            context, 7, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        // Tasks whose alarm already went by and have nothing ahead: one tap gives them new ring times.
        val missed = due.count { !it.isPaused(now) && it.alarmAt < now }
        val builder = NotificationCompat.Builder(context, CH_REMINDER)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(if (missed > 0) context.getString(R.string.summary_missed, missed) else due.first().title)
            .setStyle(style)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
        if (missed > 0) builder.addAction(
            0, context.getString(R.string.summary_ring_missed),
            PendingIntent.getBroadcast(
                context, 10,
                Intent(context, ActionReceiver::class.java).setAction(ActionReceiver.ACTION_RESCHED_MISSED)
                    .setData(Uri.parse("todo://summary/missed")),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        )
        notify(context, NotificationIds.SUMMARY, builder.build())
    }

    fun showAdvance(context: Context, task: Task) {
        val open = PendingIntent.getActivity(
            context, task.id.toInt(),
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(context, CH_EARLY)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.n_coming, task.title))
            .setContentText(context.getString(R.string.n_due, formatTime(task.dueAt)) + if (task.important) context.getString(R.string.n_plan) else "")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(open)
            .setAutoCancel(true)
            .addAction(0, context.getString(R.string.msg_already_done), ActionReceiver.intent(context, task.id, ActionReceiver.ACTION_DONE, task.dueAt))
            .build()
        notify(context, ADVANCE_ID_OFFSET + task.id.toInt(), n)
    }

    /** Overdue count on the app icon (launchers show it from this silent notification). */
    fun updateBadge(context: Context) {
        try {
            val nm = context.getSystemService(NotificationManager::class.java)
            val now = System.currentTimeMillis()
            val overdue = if (AlarmPrefs.badgeOn(context)) TaskDb.get(context).all().count { !it.done && it.dueAt < now } else 0
            if (overdue == 0) { nm.cancel(BADGE_ID); return }
            val open = PendingIntent.getActivity(
                context, 8, Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val n = NotificationCompat.Builder(context, CH_BADGE)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(context.resources.getQuantityString(R.plurals.badge_overdue, overdue, overdue))
                .setNumber(overdue)
                .setBadgeIconType(NotificationCompat.BADGE_ICON_SMALL)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setContentIntent(open)
                .build()
            notify(context, BADGE_ID, n)
        } catch (_: Exception) { }
    }

    /** "✓ Marked done · UNDO" for one minute after Done on the alarm or a notification. */
    fun showUndo(context: Context, taskId: Long, title: String) {
        val n = NotificationCompat.Builder(context, CH_UNDO)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.undo_title))
            .setContentText(title)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setAutoCancel(true)
            .setTimeoutAfter(60_000)
            .addAction(0, context.getString(R.string.main_undo), ActionReceiver.intent(context, taskId, ActionReceiver.ACTION_UNDO))
            .build()
        notify(context, UNDO_ID, n)
    }

    fun cancelUndo(context: Context) {
        context.getSystemService(NotificationManager::class.java).cancel(UNDO_ID)
    }

    const val ADVANCE_ID_OFFSET = 1_000_000

    fun cancel(context: Context, taskId: Long) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.cancel(taskId.toInt())
        nm.cancel(ADVANCE_ID_OFFSET + taskId.toInt())
    }

    /** Removes the notices of many tasks; asks the phone first which ones are really shown. */
    fun cancelShown(context: Context, taskIds: List<Long>) {
        val shown = context.getSystemService(NotificationManager::class.java).activeNotifications.orEmpty().mapTo(HashSet()) { it.id }
        taskIds.forEach { if (it.toInt() in shown || ADVANCE_ID_OFFSET + it.toInt() in shown) cancel(context, it) }
    }

    fun notify(context: Context, id: Int, n: Notification) {
        try {
            context.getSystemService(NotificationManager::class.java).notify(id, n)
        } catch (_: SecurityException) {
            // Notification permission missing – Setup screen tells the user.
        }
    }
}
