package com.mysoftwares.todo

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri

/** Handles the Done / Snooze buttons on notifications. */
class ActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // "Ring missed again" on the morning summary: no single task, so it is handled before the id check.
        if (intent.action == ACTION_RESCHED_MISSED) {
            val pending = goAsync()
            AppExecutors.io.execute {
                try {
                    val n = TaskActions.rescheduleMissed(context)
                    context.getSystemService(android.app.NotificationManager::class.java).cancel(NotificationIds.SUMMARY)
                    Notifications.updateBadge(context)
                    if (n > 0) android.os.Handler(android.os.Looper.getMainLooper()).post {
                        android.widget.Toast.makeText(context, context.getString(R.string.ovd_rescheduled, n), android.widget.Toast.LENGTH_LONG).show()
                    }
                } finally { runCatching { pending.finish() } }
            }
            return
        }
        val id = intent.getLongExtra(AlarmScheduler.EXTRA_TASK_ID, -1)
        if (id < 0) return
        when (intent.action) {
            ACTION_DONE -> TaskActions.done(
                context, id, intent.getLongExtra(EXTRA_DUE, 0).takeIf { it > 0 }, offerUndo = true
            )
            ACTION_UNDO -> TaskActions.undoLastDone(context, id)
            ACTION_TICK -> TaskActions.tickStep(context, id, intent.getIntExtra(EXTRA_STEP, -1), intent.getLongExtra(EXTRA_DUE, 0))
            // "Done + note": the text typed in the notification becomes the completion note.
            ACTION_DONE_NOTE -> {
                val note = androidx.core.app.RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_NOTE)?.toString().orEmpty()
                TaskActions.done(context, id, intent.getLongExtra(EXTRA_DUE, 0).takeIf { it > 0 }, note, offerUndo = true)
            }
            ACTION_STEP_DONE -> TaskActions.stepDone(context, id, intent.getIntExtra(EXTRA_STEP, -1))
            ACTION_STEP_SNOOZE -> TaskActions.snoozeStep(context, id, intent.getIntExtra(EXTRA_STEP, -1), AlarmPrefs.snooze1(context))
            ACTION_SNOOZE -> TaskActions.snooze(context, id, AlarmPrefs.snooze1(context))
            ACTION_SNOOZE_HOUR -> TaskActions.snooze(context, id, 60)
            ACTION_SNOOZE_TOMORROW -> TaskActions.snoozeUntil(context, id, AlarmPrefs.tomorrowMorning(context))
        }
    }

    companion object {
        const val ACTION_DONE = "com.mysoftwares.todo.DONE"
        const val ACTION_SNOOZE = "com.mysoftwares.todo.SNOOZE"
        const val ACTION_SNOOZE_HOUR = "com.mysoftwares.todo.SNOOZE_HOUR"
        const val ACTION_SNOOZE_TOMORROW = "com.mysoftwares.todo.SNOOZE_TOMORROW"
        const val ACTION_UNDO = "com.mysoftwares.todo.UNDO_DONE"
        const val ACTION_DONE_NOTE = "com.mysoftwares.todo.DONE_NOTE"
        const val ACTION_TICK = "com.mysoftwares.todo.TICK_STEP"
        const val ACTION_RESCHED_MISSED = "com.mysoftwares.todo.RESCHED_MISSED"
        const val ACTION_STEP_DONE = "com.mysoftwares.todo.STEP_DONE"
        const val ACTION_STEP_SNOOZE = "com.mysoftwares.todo.STEP_SNOOZE"
        const val EXTRA_STEP = "step"

        /** Widget: tick one checklist step. */
        fun tickIntent(context: Context, id: Long, step: Int, due: Long): PendingIntent =
            PendingIntent.getBroadcast(
                context, (id * 100 + step).toInt() + 5_000_000,
                Intent(context, ActionReceiver::class.java)
                    .setAction(ACTION_TICK)
                    .setData(Uri.parse("todo://tick/$id/$step"))
                    .putExtra(AlarmScheduler.EXTRA_TASK_ID, id)
                    .putExtra(EXTRA_STEP, step)
                    .putExtra(EXTRA_DUE, due),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

        /** Notification button for a ringing checklist step (tick it, or snooze just that step). */
        fun stepIntent(context: Context, id: Long, step: Int, action: String): PendingIntent =
            PendingIntent.getBroadcast(
                context, (id * 100 + step).toInt() + if (action == ACTION_STEP_DONE) 9_000_000 else 9_500_000,
                Intent(context, ActionReceiver::class.java)
                    .setAction(action)
                    .setData(Uri.parse("todo://step/$id/$step/$action"))
                    .putExtra(AlarmScheduler.EXTRA_TASK_ID, id)
                    .putExtra(EXTRA_STEP, step),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        const val KEY_NOTE = "note"

        /** "✎ Done + note": a notification button with a text field for the completion note. */
        fun noteAction(context: Context, id: Long, due: Long): androidx.core.app.NotificationCompat.Action {
            val remote = androidx.core.app.RemoteInput.Builder(KEY_NOTE)
                .setLabel(context.getString(R.string.note_hint))
                .build()
            val pi = PendingIntent.getBroadcast(
                context, id.toInt() + 7_000_000,
                Intent(context, ActionReceiver::class.java)
                    .setAction(ACTION_DONE_NOTE)
                    .setData(Uri.parse("todo://action/$id/$ACTION_DONE_NOTE"))
                    .putExtra(AlarmScheduler.EXTRA_TASK_ID, id)
                    .putExtra(EXTRA_DUE, due),
                // a text field needs a mutable PendingIntent
                PendingIntent.FLAG_UPDATE_CURRENT or (if (android.os.Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            )
            return androidx.core.app.NotificationCompat.Action.Builder(0, context.getString(R.string.note_action), pi)
                .addRemoteInput(remote)
                .build()
        }
        /** The due time shown when the button was created (protects against double taps). */
        const val EXTRA_DUE = "due"

        fun intent(context: Context, id: Long, action: String, due: Long = 0): PendingIntent =
            PendingIntent.getBroadcast(
                context, id.toInt(),
                Intent(context, ActionReceiver::class.java)
                    .setAction(action)
                    .setData(Uri.parse("todo://action/$id/$action"))
                    .putExtra(AlarmScheduler.EXTRA_TASK_ID, id)
                    .putExtra(EXTRA_DUE, due),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
    }
}
