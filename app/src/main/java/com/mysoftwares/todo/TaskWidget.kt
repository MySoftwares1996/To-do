package com.mysoftwares.todo

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import androidx.core.content.ContextCompat

/** Home screen widget: next pending tasks with a ✔ button to mark each done. */
class TaskWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        ids.forEach { update(context, manager, it) }
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, newOptions: Bundle) {
        update(context, manager, id) // resized: show more or fewer rows
    }

    companion object {
        /** Redraw all widgets. Called whenever tasks change. */
        fun refresh(context: Context) {
            try {
                val manager = AppWidgetManager.getInstance(context) ?: return
                val ids = manager.getAppWidgetIds(ComponentName(context, TaskWidget::class.java))
                ids.forEach { update(context, manager, it) }
                TodayWidget.refresh(context)
            } catch (e: Exception) {
                Log.w("TaskWidget", "refresh failed", e)
            }
        }

        private fun update(context: Context, manager: AppWidgetManager, id: Int) {
            val heightDp = manager.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 180)
            val maxRows = ((heightDp - 70) / 46).coerceIn(1, 6)
            manager.updateAppWidget(id, build(context, maxRows))
        }

        private fun build(context: Context, maxRows: Int): RemoteViews {
            val now = System.currentTimeMillis()
            // Overdue first, then higher priority, then the nearest time.
            val pending = TaskDb.get(context).all().filter { !it.done }
                .sortedWith(compareByDescending<Task> { it.dueAt < now }.thenByDescending { it.priority.ordinal }.thenBy { it.dueAt })
            val overdue = pending.count { it.dueAt < now }

            val views = RemoteViews(context.packageName, R.layout.widget_tasks)
            views.setTextViewText(
                R.id.widget_count,
                when {
                    pending.isEmpty() -> context.getString(R.string.w_all_done)
                    overdue > 0 -> context.getString(R.string.w_pending_overdue, pending.size, overdue)
                    else -> context.getString(R.string.w_pending, pending.size)
                }
            )
            views.setOnClickPendingIntent(R.id.widget_header, activity(context, 1, Intent(context, MainActivity::class.java)))
            views.setOnClickPendingIntent(R.id.widget_add, activity(context, 2, Intent(context, EditTaskActivity::class.java)))

            views.removeAllViews(R.id.widget_list)
            views.setViewVisibility(R.id.widget_empty, if (pending.isEmpty()) View.VISIBLE else View.GONE)
            views.setViewVisibility(R.id.widget_list, if (pending.isEmpty()) View.GONE else View.VISIBLE)

            val colorCards = Appearance.listStyle(context) == Appearance.ListStyle.COLOR
            var budget = maxRows // a task and each of its shown steps count as one row
            for (t in pending) {
                if (budget <= 0) break
                budget--
                // up to 2 unticked checklist steps under the task: tap one to tick it
                fun steps() {
                    t.checklist.withIndex().filter { !it.value.done }.take(2).forEach { (i, step) ->
                        if (budget <= 0) return
                        budget--
                        val sv = RemoteViews(context.packageName, R.layout.widget_step)
                        sv.setTextViewText(R.id.step_text, step.text + if (step.minutes >= 0) "  ·  " + step.timeText() else "")
                        sv.setOnClickPendingIntent(R.id.step_root, ActionReceiver.tickIntent(context, t.id, i, t.dueAt))
                        views.addView(R.id.widget_list, sv)
                    }
                }
                if (colorCards) { views.addView(R.id.widget_list, colorRow(context, t, now)); steps(); continue }
                val row = RemoteViews(context.packageName, R.layout.widget_row)
                row.setTextViewText(R.id.row_title, if (t.priority.marks.isEmpty()) t.title else "${t.priority.marks} ${t.title}")
                row.setTextViewText(R.id.row_time, (if (t.dueAt < now) context.getString(R.string.w_overdue_prefix) else "") + TaskAdapter.friendlyTime(t.dueAt))
                val color = when {
                    t.dueAt < now -> R.color.danger
                    t.important -> R.color.warn
                    else -> R.color.brand
                }
                row.setTextColor(R.id.row_dot, ContextCompat.getColor(context, color))
                if (t.dueAt < now) row.setTextColor(R.id.row_time, ContextCompat.getColor(context, R.color.danger))
                row.setOnClickPendingIntent(
                    R.id.row,
                    activity(
                        context, 10_000 + t.id.toInt(),
                        Intent(context, EditTaskActivity::class.java).putExtra(AlarmScheduler.EXTRA_TASK_ID, t.id)
                    )
                )
                row.setOnClickPendingIntent(R.id.row_done, ActionReceiver.intent(context, t.id, ActionReceiver.ACTION_DONE, t.dueAt))
                views.addView(R.id.widget_list, row)
                steps()
            }
            return views
        }

        /** Row in the "Colour cards" style: card colour follows the priority, with a date chip. */
        private fun colorRow(context: Context, t: Task, now: Long): RemoteViews {
            val row = RemoteViews(context.packageName, R.layout.widget_row_color)
            val (bg, text) = when {
                t.important || t.priority == Priority.HIGH -> R.drawable.bg_wcard_hi to R.color.card_hi_text
                t.priority == Priority.MEDIUM -> R.drawable.bg_wcard_md to R.color.card_md_text
                else -> R.drawable.bg_wcard_no to R.color.card_no_text
            }
            val tint = ContextCompat.getColor(context, text)
            val red = ContextCompat.getColor(context, R.color.danger)
            val overdue = t.dueAt < now
            row.setInt(R.id.row, "setBackgroundResource", bg)
            val day = java.time.Instant.ofEpochMilli(t.dueAt).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
            val today = java.time.LocalDate.now()
            val top = if (day.isAfter(today) && day.isBefore(today.plusDays(7))) "EEE" else "MMM"
            row.setTextViewText(R.id.row_date_top, java.time.format.DateTimeFormatter.ofPattern(top).format(day))
            row.setTextColor(R.id.row_date_top, if (overdue) red else tint)
            row.setTextViewText(R.id.row_date_num, day.dayOfMonth.toString())
            row.setTextViewText(R.id.row_title, t.title)
            val time = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(t.dueAt))
            val extra = buildList {
                if (t.checklist.isNotEmpty()) add("☑ ${t.checklist.count { it.done }}/${t.checklist.size}")
                if (t.repeat != Repeat.NONE) add("↻ " + t.repeatText)
            }
            row.setTextViewText(R.id.row_time, (listOf(time) + extra).joinToString("  ·  "))
            row.setTextColor(R.id.row_time, if (overdue) red else tint)
            row.setOnClickPendingIntent(
                R.id.row,
                activity(context, 10_000 + t.id.toInt(), Intent(context, EditTaskActivity::class.java).putExtra(AlarmScheduler.EXTRA_TASK_ID, t.id))
            )
            row.setOnClickPendingIntent(R.id.row_done, ActionReceiver.intent(context, t.id, ActionReceiver.ACTION_DONE, t.dueAt))
            return row
        }

        private fun activity(context: Context, code: Int, intent: Intent): PendingIntent =
            PendingIntent.getActivity(
                context, code,
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
    }
}
