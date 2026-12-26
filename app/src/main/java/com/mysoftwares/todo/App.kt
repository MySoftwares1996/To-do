package com.mysoftwares.todo

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Res.ctx = applicationContext
        WorkDays.load(this)
        Notifications.createChannels(this)
        Appearance.init(this)
        CrashLog.install(this)
        AppLock.register(this)
        checkDatabaseDaily()
        AppExecutors.net.execute {
            runCatching {
                val db = TaskDb.get(this)
                db.pruneHistory()
                val tasks = db.all()
                Attachments.sweep(this, tasks)
                AlarmPrefs.forgetMissing(this, tasks.mapTo(HashSet()) { it.id })
            }
        }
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

    /** Once a day: SQLite's own quick check. A damaged database is reported on the next app start. */
    private fun checkDatabaseDaily() {
        val p = getSharedPreferences("main", MODE_PRIVATE)
        if (System.currentTimeMillis() - p.getLong("dbcheck_at", 0) < 24 * 3600_000L) return
        AppExecutors.io.execute {
            runCatching {
                val ok = TaskDb.get(this).integrityOk()
                p.edit().putLong("dbcheck_at", System.currentTimeMillis()).putBoolean("db_bad", !ok).apply()
            }.onFailure { p.edit().putBoolean("db_bad", true).apply() }
        }
    }
}
