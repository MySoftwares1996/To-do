package com.mysoftwares.todo

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log
import android.widget.RemoteViews
import androidx.core.content.ContextCompat

/** Small home screen widget: tasks left today (overdue included) and the next one. */
class TodayWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        ids.forEach { update(context, manager, it) }
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, newOptions: android.os.Bundle) {
        update(context, manager, id) // resized: show more or fewer tasks
    }

    companion object {
        fun refresh(context: Context) {
            try {
                val manager = AppWidgetManager.getInstance(context) ?: return
                val ids = manager.getAppWidgetIds(ComponentName(context, TodayWidget::class.java))
                if (ids.isEmpty()) return
                ids.forEach { update(context, manager, it) }
            } catch (e: Exception) {
                Log.w("TodayWidget", "refresh failed", e)
            }
        }

        private fun update(context: Context, manager: AppWidgetManager, id: Int) {
            val heightDp = manager.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 70)
            // Room under the header (about 86 dp) for task rows of 46 dp each; a small widget keeps the one-line "next task".
            val rows = ((heightDp - 86) / 46).coerceIn(0, 8)
            manager.updateAppWidget(id, build(context, rows))
        }

        private fun build(context: Context, maxRows: Int): RemoteViews {
            val now = System.currentTimeMillis()
            val endOfDay = java.time.LocalDate.now().plusDays(1)
                .atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
            val left = TaskDb.get(context).all().filter { !it.done && it.dueAt < endOfDay }
                .sortedWith(compareByDescending<Task> { it.dueAt < now }.thenByDescending { it.priority.ordinal }.thenBy { it.dueAt })
            val overdue = left.count { it.dueAt < now }
            val views = RemoteViews(context.packageName, R.layout.widget_today)
            views.setTextViewText(R.id.today_count, if (left.isEmpty()) "🎉" else left.size.toString())
            views.setTextViewText(
                R.id.today_label,
                when {
                    left.isEmpty() -> context.getString(R.string.today_w_all_done)
                    overdue > 0 -> context.getString(R.string.today_w_left_overdue, overdue)
                    else -> context.getString(R.string.today_w_left)
                }
            )
            views.setTextColor(
                R.id.today_label,
                ContextCompat.getColor(context, if (overdue > 0) R.color.danger else R.color.widget_sub)
            )
            val next = left.firstOrNull()
            views.setTextViewText(R.id.today_next, next?.let { it.title } ?: "")
            views.removeAllViews(R.id.today_list)
            val showList = maxRows > 0 && left.isNotEmpty()
            views.setViewVisibility(R.id.today_next, if (showList) android.view.View.GONE else android.view.View.VISIBLE)
            views.setViewVisibility(R.id.today_list, if (showList) android.view.View.VISIBLE else android.view.View.GONE)
            views.setViewVisibility(R.id.today_more, if (showList && left.size > maxRows) android.view.View.VISIBLE else android.view.View.GONE)
            if (showList) {
                views.setTextViewText(R.id.today_more, context.getString(R.string.today_w_more, left.size - maxRows))
                for (t in left.take(maxRows)) {
                    val row = RemoteViews(context.packageName, R.layout.widget_row)
                    row.setTextViewText(R.id.row_title, if (t.priority.marks.isEmpty()) t.title else "${t.priority.marks} ${t.title}")
                    row.setTextViewText(R.id.row_time, (if (t.dueAt < now) context.getString(R.string.w_overdue_prefix) else "") + TaskAdapter.friendlyTime(t.dueAt))
                    val color = when { t.dueAt < now -> R.color.danger; t.important -> R.color.warn; else -> R.color.brand }
                    row.setTextColor(R.id.row_dot, ContextCompat.getColor(context, color))
                    if (t.dueAt < now) row.setTextColor(R.id.row_time, ContextCompat.getColor(context, R.color.danger))
                    row.setOnClickPendingIntent(R.id.row, PendingIntent.getActivity(
                        context, 10_000 + t.id.toInt(),
                        Intent(context, EditTaskActivity::class.java).putExtra(AlarmScheduler.EXTRA_TASK_ID, t.id)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
                    row.setOnClickPendingIntent(R.id.row_done, ActionReceiver.intent(context, t.id, ActionReceiver.ACTION_DONE, t.dueAt))
                    views.addView(R.id.today_list, row)
                }
            }
            fun open(code: Int, intent: Intent) = PendingIntent.getActivity(
                context, code, intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.today_root, open(21, Intent(context, MainActivity::class.java)))
            views.setOnClickPendingIntent(R.id.today_add, open(22, Intent(context, EditTaskActivity::class.java)))
            return views
        }
    }
}
