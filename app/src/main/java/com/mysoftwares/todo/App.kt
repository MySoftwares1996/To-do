package com.mysoftwares.todo

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Res.ctx = applicationContext
        WorkDays.load(this)
        Notifications.createChannels(this)
        Appearance.init(this)
        AppLock.register(this)
        AppExecutors.io.execute { runCatching { TaskDb.get(this).pruneHistory() } }
        migrateDailyToWorkingDays()
    }

    /** One time: existing daily tasks stop on weekly offs, holidays and leave (they can choose "Every day"). */
    private fun migrateDailyToWorkingDays() {
        val prefs = createDeviceProtectedStorageContext().getSharedPreferences("migrations", MODE_PRIVATE)
        if (prefs.getBoolean("daily_skip", false)) return
        AppExecutors.io.execute {
            runCatching {
                val db = TaskDb.get(this)
                val now = System.currentTimeMillis()
                db.all().filter { it.repeat == Repeat.DAILY && it.workday == WorkdayRule.SAME_DAY }.forEach { t ->
                    val moved = t.copy(workday = WorkdayRule.SKIP)
                    val due = if (t.dueAt > now) Recurrence.nextAfter(t.startAt, t.repeat, now, WorkdayRule.SKIP) ?: t.dueAt else t.dueAt
                    AlarmScheduler.schedule(this, db.save(moved.copy(dueAt = due, rangFor = if (due != t.dueAt) 0 else t.rangFor)))
                }
                prefs.edit().putBoolean("daily_skip", true).apply()
            }
        }
    }
}
