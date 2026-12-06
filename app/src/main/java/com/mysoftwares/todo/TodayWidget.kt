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
        ids.forEach { manager.updateAppWidget(it, build(context)) }
    }

    companion object {
        fun refresh(context: Context) {
            try {
                val manager = AppWidgetManager.getInstance(context) ?: return
                val ids = manager.getAppWidgetIds(ComponentName(context, TodayWidget::class.java))
                if (ids.isEmpty()) return
                val views = build(context)
                ids.forEach { manager.updateAppWidget(it, views) }
            } catch (e: Exception) {
                Log.w("TodayWidget", "refresh failed", e)
            }
        }

        private fun build(context: Context): RemoteViews {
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
