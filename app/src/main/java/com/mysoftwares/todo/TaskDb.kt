package com.mysoftwares.todo

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * Tasks are stored in *device-protected* storage so alarms can be re-armed and can
 * ring even right after a reboot, before the phone is unlocked.
 */
class TaskDb private constructor(private val appContext: Context) :
    SQLiteOpenHelper(appContext.createDeviceProtectedStorageContext(), "tasks.db", null, 10) {

    /**
     * Keep the widget, app-icon count and backup in sync. Several quick changes
     * (ticking a few tasks) are batched into one update 0.7 s after the last one.
     */
    private fun changed() {
        sorted = null
        if (inBatch) { batchChanged = true; return } // many changes in one step: announced once, at the end
        Backup.scheduleAuto(appContext)
        synchronized(this) {
            pendingSync?.cancel(false)
            pendingSync = syncWorker.schedule({
                TaskWidget.refresh(appContext)
                Notifications.updateBadge(appContext)
            }, 700, java.util.concurrent.TimeUnit.MILLISECONDS)
        }
    }

    private val syncWorker = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "todo-sync").apply { isDaemon = true }
    }
    private var pendingSync: java.util.concurrent.ScheduledFuture<*>? = null

    companion object {
        /*
         * The longest texts a row may hold. Android cannot read back a row of about 2 MB: saving one "worked", and then
         * the list could never be opened again. Far more than anyone types; a whole file pasted into Notes is cut here.
         */
        const val MAX_TITLE = 20_000
        const val MAX_NOTES = 200_000
        private const val MAX_STEPS = 200
        private const val MAX_STEP = 1_000

        private fun cut(s: String, max: Int) = if (s.length <= max) s else s.take(max).trimEnd { it.isHighSurrogate() }

        /** [t] with its texts within the limits (the same object when it already is). */
        fun readable(t: Task): Task =
            if (t.title.length <= MAX_TITLE && t.notes.length <= MAX_NOTES && t.checklist.size <= MAX_STEPS &&
                t.checklist.all { it.text.length <= MAX_STEP } && t.labels.size <= 50 && t.labels.all { it.length <= 100 }
            ) t
            else t.copy(
                title = cut(t.title, MAX_TITLE), notes = cut(t.notes, MAX_NOTES),
                checklist = t.checklist.take(MAX_STEPS).map { it.copy(text = cut(it.text, MAX_STEP)) },
                labels = t.labels.take(50).map { cut(it, 100) },
            )

        @Volatile private var instance: TaskDb? = null
        fun get(context: Context): TaskDb =
            instance ?: synchronized(this) {
                instance ?: TaskDb(context.applicationContext).also { instance = it }
            }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE tasks (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                title TEXT NOT NULL,
                notes TEXT NOT NULL DEFAULT '',
                start_at INTEGER NOT NULL,
                due_at INTEGER NOT NULL,
                repeat TEXT NOT NULL,
                important INTEGER NOT NULL,
                advance_min INTEGER NOT NULL,
                done INTEGER NOT NULL,
                snooze_until INTEGER NOT NULL,
                rang_for INTEGER NOT NULL,
                advance_shown_for INTEGER NOT NULL,
                workday TEXT NOT NULL DEFAULT 'SAME_DAY',
                advance_list TEXT NOT NULL DEFAULT '',
                remind_type TEXT NOT NULL DEFAULT 'ALARM',
                category TEXT NOT NULL DEFAULT '',
                priority TEXT NOT NULL DEFAULT 'NONE',
                end_offset INTEGER NOT NULL DEFAULT 0,
                snooze_auto INTEGER NOT NULL DEFAULT 0,
                checklist TEXT NOT NULL DEFAULT '',
                paused_until INTEGER NOT NULL DEFAULT 0,
                snooze_count INTEGER NOT NULL DEFAULT 0,
                labels TEXT NOT NULL DEFAULT '',
                attachments TEXT NOT NULL DEFAULT ''
            )"""
        )
        createHistory(db)
        createIndexes(db)
    }

    /** The Done tab, the report and Undo look up completions by date and by task. */
    private fun createIndexes(db: SQLiteDatabase) {
        db.execSQL("CREATE INDEX IF NOT EXISTS history_done_at ON history(done_at)")
        db.execSQL("CREATE INDEX IF NOT EXISTS history_task ON history(task_id)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) db.execSQL("ALTER TABLE tasks ADD COLUMN workday TEXT NOT NULL DEFAULT 'SAME_DAY'")
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE tasks ADD COLUMN advance_list TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE tasks ADD COLUMN remind_type TEXT NOT NULL DEFAULT 'ALARM'")
            db.execSQL("ALTER TABLE tasks ADD COLUMN category TEXT NOT NULL DEFAULT ''")
            db.execSQL("UPDATE tasks SET advance_list = advance_min WHERE advance_min > 0")
            createHistory(db)
        }
        if (oldVersion < 4) db.execSQL("ALTER TABLE tasks ADD COLUMN priority TEXT NOT NULL DEFAULT 'NONE'")
        if (oldVersion < 5) db.execSQL("ALTER TABLE tasks ADD COLUMN end_offset INTEGER NOT NULL DEFAULT 0")
        if (oldVersion < 6) db.execSQL("ALTER TABLE tasks ADD COLUMN snooze_auto INTEGER NOT NULL DEFAULT 0")
        if (oldVersion < 7) db.execSQL("ALTER TABLE tasks ADD COLUMN checklist TEXT NOT NULL DEFAULT ''")
        if (oldVersion < 8) {
            db.execSQL("ALTER TABLE tasks ADD COLUMN paused_until INTEGER NOT NULL DEFAULT 0")
            // the history table from v3-v7 has no note column (a v1/v2 upgrade just created it with one)
            if (oldVersion >= 3) db.execSQL("ALTER TABLE history ADD COLUMN note TEXT NOT NULL DEFAULT ''")
        }
        if (oldVersion < 9) {
            db.execSQL("ALTER TABLE tasks ADD COLUMN snooze_count INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE tasks ADD COLUMN labels TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE tasks ADD COLUMN attachments TEXT NOT NULL DEFAULT ''")
        }
        if (oldVersion < 10) createIndexes(db)
    }

    /** One row per completed occurrence – used by the monthly report. */
    private fun createHistory(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS history (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                task_id INTEGER NOT NULL,
                title TEXT NOT NULL,
                category TEXT NOT NULL,
                due_at INTEGER NOT NULL,
                done_at INTEGER NOT NULL,
                note TEXT NOT NULL DEFAULT ''
            )"""
        )
    }

    data class Done(
        val title: String, val category: String, val dueAt: Long, val doneAt: Long,
        val id: Long = 0, val taskId: Long = 0,
        /** Completion note, e.g. "Paid, UTR 1234…". */
        val note: String = "",
    )

    @Synchronized
    fun logDone(t: Task, doneAt: Long, note: String = "") {
        writableDatabase.insert("history", null, ContentValues().apply {
            put("task_id", t.id); put("title", t.title); put("category", "")
            put("due_at", t.dueAt); put("done_at", doneAt); put("note", cut(note, 10_000))
        })
    }

    /** Completions after [since], newest first (Done tab). */
    fun recentHistory(since: Long): List<Done> = history(since, Long.MAX_VALUE).reversed()

    /** Id of the newest completion of a task, or 0. */
    @Synchronized
    fun latestHistoryId(taskId: Long): Long =
        readableDatabase.rawQuery("SELECT MAX(id) FROM history WHERE task_id = ?", arrayOf(taskId.toString()))
            .use { if (it.moveToFirst()) it.getLong(0) else 0 }

    @Synchronized
    fun deleteHistory(id: Long) {
        writableDatabase.delete("history", "id = ?", arrayOf(id.toString()))
    }

    /** Removes the latest completion of a task (used by Undo). */
    @Synchronized
    fun unlogLast(taskId: Long) {
        writableDatabase.execSQL(
            "DELETE FROM history WHERE id = (SELECT MAX(id) FROM history WHERE task_id = ?)", arrayOf<Any>(taskId)
        )
    }

    /** Completions with done_at in [from, to). */
    @Synchronized
    fun history(from: Long, to: Long): List<Done> = reading {
        readableDatabase.query(
            "history", null, "done_at >= ? AND done_at < ?", arrayOf(from.toString(), to.toString()),
            null, null, "done_at ASC"
        ).use { c ->
            buildList {
                while (c.moveToNext()) add(
                    Done(
                        c.getString(c.getColumnIndexOrThrow("title")),
                        c.getString(c.getColumnIndexOrThrow("category")),
                        c.getLong(c.getColumnIndexOrThrow("due_at")),
                        c.getLong(c.getColumnIndexOrThrow("done_at")),
                        c.getLong(c.getColumnIndexOrThrow("id")),
                        c.getLong(c.getColumnIndexOrThrow("task_id")),
                        c.getString(c.getColumnIndexOrThrow("note")) ?: "",
                    )
                )
            }
        }
    }

    /** Due time of the newest completed date of a task, or 0. */
    @Synchronized
    fun lastDoneDue(taskId: Long): Long =
        readableDatabase.rawQuery("SELECT due_at FROM history WHERE task_id = ? ORDER BY id DESC LIMIT 1", arrayOf(taskId.toString()))
            .use { if (it.moveToFirst()) it.getLong(0) else 0 }

    /** Puts completions from a backup back (the report and the Done tab). */
    @Synchronized
    fun addHistory(rows: List<Done>) = inTransaction {
        val db = writableDatabase
        rows.forEach { h ->
            db.insert("history", null, ContentValues().apply {
                put("task_id", h.taskId); put("title", h.title); put("category", "")
                put("due_at", h.dueAt); put("done_at", h.doneAt); put("note", h.note)
            })
        }
    }

    /**
     * Every task by id, read once and then kept in step with each change, so ticking one task never
     * reads the whole table again. [sorted] is the same tasks in list order, rebuilt when it is next asked for.
     */
    private var byId: HashMap<Long, Task>? = null
    @Volatile private var sorted: List<Task>? = null
    private var inBatch = false
    private var batchChanged = false

    private fun loaded(): HashMap<Long, Task> = byId ?: reading {
        val map = HashMap<Long, Task>()
        readableDatabase.query("tasks", null, null, null, null, null, null).use { c ->
            val read = reader(c)
            while (c.moveToNext()) read(c).let { map[it.id] = it }
        }
        map.also { byId = it }
    }

    /** Older versions could save a row too big to read back: cut its texts to the limits and read again. */
    private fun <T> reading(read: () -> T): T = try {
        read()
    } catch (e: android.database.sqlite.SQLiteBlobTooBigException) {
        android.util.Log.e("TaskDb", "A row is too big to read; its texts are cut to the limits", e)
        val db = writableDatabase
        db.execSQL("UPDATE tasks SET title = substr(title, 1, $MAX_TITLE), notes = substr(notes, 1, $MAX_NOTES)")
        db.execSQL("UPDATE tasks SET checklist = '' WHERE length(checklist) > 600000")
        db.execSQL("UPDATE history SET title = substr(title, 1, $MAX_TITLE), note = substr(note, 1, 10000)")
        read()
    }

    /** All tasks: pending first, then by due time (widget, badge, summary and list share this list). */
    fun all(): List<Task> = sorted ?: synchronized(this) {
        sorted ?: loaded().values.sortedWith(compareBy<Task> { it.done }.thenBy { it.dueAt }.thenBy { it.id }).also { sorted = it }
    }

    /**
     * Runs [block] (many saves / deletes) as ONE database step: all of it or none of it, and much
     * faster than one disk write per task. Used by restore, CSV import and clearing completed tasks.
     */
    @Synchronized
    fun <T> inTransaction(block: () -> T): T {
        if (inBatch) return block() // already part of a bigger step
        val db = writableDatabase
        db.beginTransaction()
        inBatch = true; batchChanged = false
        var ok = false
        try {
            val result = block()
            db.setTransactionSuccessful()
            ok = true
            return result
        } finally {
            db.endTransaction()
            inBatch = false
            if (!ok) { byId = null; sorted = null } // rolled back: read the real contents again
            if (ok && batchChanged) changed()
        }
    }

    /** SQLite's quick integrity check ("ok" when the database file is healthy). */
    @Synchronized
    fun integrityOk(): Boolean =
        readableDatabase.rawQuery("PRAGMA quick_check", null).use { it.moveToFirst() && it.getString(0).equals("ok", true) }

    /** Deletes completion history older than 2 years (the report shows the last 12 months). */
    @Synchronized
    fun pruneHistory() {
        val cutoff = System.currentTimeMillis() - 730L * 86_400_000L
        writableDatabase.delete("history", "done_at < ?", arrayOf(cutoff.toString()))
    }

    @Synchronized
    fun get(id: Long): Task? = byId?.let { return it[id] } ?: reading {
        readableDatabase.query("tasks", null, "id=?", arrayOf(id.toString()), null, null, null).use { c ->
            if (c.moveToFirst()) reader(c)(c) else null
        }
    }

    /** Inserts (id == 0) or updates. Returns the saved task with its id. */
    @Synchronized
    fun save(task: Task): Task {
        val t = readable(task)
        val v = values(t)
        val saved = if (t.id == 0L) {
            t.copy(id = writableDatabase.insertOrThrow("tasks", null, v))
        } else {
            // Deleted meanwhile: nothing to update, and it must not come back in the list.
            if (writableDatabase.update("tasks", v, "id=?", arrayOf(t.id.toString())) == 0) return t
            t
        }
        remember(saved)
        return saved
    }

    /** Like [save], but a task that was deleted meanwhile (from another screen) is put back: the user pressed Save on it. */
    @Synchronized
    fun saveOrPutBack(t: Task): Task = if (t.id != 0L && get(t.id) == null) restore(t) else save(t)

    /** Keeps the copy in memory the same as the row just written. */
    private fun remember(t: Task) {
        val clean = t.advances.filter { it > 0 }.distinct().sorted()
        byId?.put(t.id, if (clean == t.advances) t else t.copy(advances = clean))
        changed()
    }

    /** Puts back an exact earlier copy of a task (used by Undo, also after delete). */
    @Synchronized
    fun restore(task: Task): Task {
        val t = readable(task)
        val v = values(t).apply { put("id", t.id) }
        writableDatabase.insertWithOnConflict("tasks", null, v, SQLiteDatabase.CONFLICT_REPLACE)
        remember(t)
        return t
    }

    private fun values(t: Task) = ContentValues().apply {
            put("title", t.title)
            put("notes", t.notes)
            put("start_at", t.startAt)
            put("due_at", t.dueAt)
            put("repeat", t.repeat.name)
            put("important", if (t.important) 1 else 0)
            put("advance_min", t.advances.firstOrNull() ?: 0)
            put("advance_list", t.advances.joinToString(","))
            put("remind_type", t.remindType.name)
            put("category", "") // categories were removed; column kept for old databases
            put("priority", t.priority.name)
            put("end_offset", t.endOffset)
            put("snooze_auto", if (t.autoRepeat) 1 else 0)
            put("checklist", if (t.checklist.isEmpty()) "" else Checklist.toJson(t.checklist))
            put("done", if (t.done) 1 else 0)
            put("snooze_until", t.snoozeUntil)
            put("rang_for", t.rangFor)
            put("advance_shown_for", t.advanceShownFor)
            put("workday", t.workday.name)
            put("paused_until", t.pausedUntil)
            put("snooze_count", t.snoozeCount)
            put("labels", StrList.toJson(t.labels))
            put("attachments", StrList.toJson(t.attachments))
        }

    @Synchronized
    fun delete(id: Long) {
        writableDatabase.delete("tasks", "id=?", arrayOf(id.toString()))
        byId?.remove(id)
        changed()
    }

    /** Looks the columns up once and returns a function that reads the row the cursor is on (fast for long lists). */
    private fun reader(cursor: Cursor): (Cursor) -> Task {
        val cId = cursor.getColumnIndexOrThrow("id")
        val cTitle = cursor.getColumnIndexOrThrow("title")
        val cNotes = cursor.getColumnIndexOrThrow("notes")
        val cStartAt = cursor.getColumnIndexOrThrow("start_at")
        val cDueAt = cursor.getColumnIndexOrThrow("due_at")
        val cRepeat = cursor.getColumnIndexOrThrow("repeat")
        val cImportant = cursor.getColumnIndexOrThrow("important")
        val cAdvanceList = cursor.getColumnIndexOrThrow("advance_list")
        val cAdvanceMin = cursor.getColumnIndexOrThrow("advance_min")
        val cRemindType = cursor.getColumnIndexOrThrow("remind_type")
        val cPriority = cursor.getColumnIndexOrThrow("priority")
        val cEndOffset = cursor.getColumnIndexOrThrow("end_offset")
        val cSnoozeAuto = cursor.getColumnIndexOrThrow("snooze_auto")
        val cChecklist = cursor.getColumnIndexOrThrow("checklist")
        val cDone = cursor.getColumnIndexOrThrow("done")
        val cSnoozeUntil = cursor.getColumnIndexOrThrow("snooze_until")
        val cRangFor = cursor.getColumnIndexOrThrow("rang_for")
        val cAdvanceShownFor = cursor.getColumnIndexOrThrow("advance_shown_for")
        val cWorkday = cursor.getColumnIndexOrThrow("workday")
        val cPausedUntil = cursor.getColumnIndexOrThrow("paused_until")
        val cSnoozeCount = cursor.getColumnIndexOrThrow("snooze_count")
        val cLabels = cursor.getColumnIndexOrThrow("labels")
        val cAttachments = cursor.getColumnIndexOrThrow("attachments")
        return { c -> Task(
            id = c.getLong(cId),
            title = c.getString(cTitle),
            notes = c.getString(cNotes),
            startAt = c.getLong(cStartAt),
            dueAt = c.getLong(cDueAt),
            repeat = runCatching { Repeat.valueOf(c.getString(cRepeat)) }.getOrDefault(Repeat.NONE),
            important = c.getInt(cImportant) == 1,
            advances = parseAdvances(c.getString(cAdvanceList), c.getInt(cAdvanceMin)),
            remindType = runCatching { RemindType.valueOf(c.getString(cRemindType)) }.getOrDefault(RemindType.ALARM),
            priority = runCatching { Priority.valueOf(c.getString(cPriority)) }.getOrDefault(Priority.NONE),
            endOffset = c.getInt(cEndOffset),
            autoRepeat = c.getInt(cSnoozeAuto) == 1,
            checklist = Checklist.fromJson(c.getString(cChecklist)),
            done = c.getInt(cDone) == 1,
            snoozeUntil = c.getLong(cSnoozeUntil),
            rangFor = c.getLong(cRangFor),
            advanceShownFor = c.getLong(cAdvanceShownFor),
            workday = runCatching { WorkdayRule.valueOf(c.getString(cWorkday)) }.getOrDefault(WorkdayRule.SAME_DAY),
            pausedUntil = c.getLong(cPausedUntil),
            snoozeCount = c.getInt(cSnoozeCount),
            labels = StrList.fromJson(c.getString(cLabels)),
            attachments = StrList.fromJson(c.getString(cAttachments)),
        ) }
    }

    private fun parseAdvances(list: String, single: Int): List<Int> {
        val parsed = list.split(",").mapNotNull { it.trim().toIntOrNull() }.filter { it > 0 }.distinct().sorted()
        return parsed.ifEmpty { if (single > 0) listOf(single) else emptyList() }
    }
}
