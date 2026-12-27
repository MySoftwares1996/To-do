package com.mysoftwares.todo

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Backup and restore of tasks as JSON files.
 * Automatic backup: the user picks a folder; every backup is a NEW file
 * (ToDo_backup_26-11-28_113955.json) and only the newest [keepCount] files are kept.
 * (Older app versions kept one file up to date; that still works until a folder is chosen.)
 */
object Backup {
    private const val TAG = "Backup"
    private const val PREFS = "backup"
    private const val KEY_URI = "auto_uri"
    private const val KEY_LAST = "last_backup"
    private const val KEY_ERROR = "last_error"
    private const val KEY_TREE = "auto_tree"
    private const val KEY_KEEP = "keep_count"
    private const val KEY_LAST_NAME = "last_name"
    private const val KEY_TREE_NAME = "tree_name"

    /** Folder name saved when it was chosen (no storage access while drawing the screen). */
    fun cachedFolderName(context: Context, tree: Uri): String =
        prefs(context)?.getString(KEY_TREE_NAME, null) ?: folderName(context, tree).also {
            prefs(context)?.edit()?.putString(KEY_TREE_NAME, it)?.apply()
        }
    private const val PREFIX = "ToDo_backup_"

    /** Choices for "Keep last … backups". */
    val KEEP_OPTIONS = intArrayOf(5, 10, 20, 30, 50)

    private val worker = Executors.newSingleThreadScheduledExecutor()
    private var pending: ScheduledFuture<*>? = null

    // ---- JSON ----

    fun toJson(tasks: List<Task>): String = root(tasks).toString(2)

    private fun root(tasks: List<Task>): JSONObject {
        val arr = JSONArray()
        tasks.forEach { t ->
            arr.put(JSONObject().apply {
                put("id", t.id)
                put("title", t.title)
                put("notes", t.notes)
                put("startAt", t.startAt)
                put("dueAt", t.dueAt)
                put("repeat", t.repeat.name)
                put("important", t.important)
                put("advanceMinutes", t.advances.firstOrNull() ?: 0) // older app versions
                put("advances", JSONArray(t.advances))
                put("remindType", t.remindType.name)
                put("priority", t.priority.name)
                put("endOffset", t.endOffset)
                put("autoRepeat", t.autoRepeat)
                put("checklist", Checklist.toJson(t.checklist))
                put("done", t.done)
                put("snoozeUntil", t.snoozeUntil)
                put("rangFor", t.rangFor)
                put("advanceShownFor", t.advanceShownFor)
                put("workday", t.workday.name)
                put("pausedUntil", t.pausedUntil)
                put("labels", JSONArray(t.labels))
                put("snoozeCount", t.snoozeCount)
                put("attachments", JSONArray(t.attachments)) // names only: the files stay on this phone
            })
        }
        return JSONObject().apply {
            put("app", "OfficeToDo")
            put("format", 1)
            put("exportedAt", System.currentTimeMillis())
            put("tasks", arr)
        }
    }

    /** Throws IllegalArgumentException if the file is not a My To do backup. */
    fun fromJson(text: String): List<Task> = tasksOf(open(text))

    private fun open(text: String): JSONObject {
        val root = try { JSONObject(text) } catch (e: Exception) { null }
        if (root?.optString("app") != "OfficeToDo") throw IllegalArgumentException("This file is not a My To do backup.")
        return root
    }

    private fun strings(a: JSONArray?): List<String> = if (a == null) emptyList() else (0 until a.length()).map { a.getString(it) }

    /** The tasks in the file. One damaged entry is left out; it does not make the whole backup unusable. */
    private fun tasksOf(root: JSONObject): List<Task> {
        val arr = root.optJSONArray("tasks") ?: JSONArray()
        val tasks = (0 until arr.length()).mapNotNull { i -> runCatching { taskOf(arr.getJSONObject(i)) }.getOrNull() }
        if (tasks.isEmpty() && arr.length() > 0) throw IllegalArgumentException("The tasks in this backup are damaged and cannot be read.")
        return tasks
    }

    /** A damaged or hand-edited file can hold times no calendar has; reckoning with them would crash the app. */
    private fun time(ms: Long) = ms.coerceIn(0L, 7_258_118_400_000L) // 1970 to 2200

    private fun taskOf(o: JSONObject) =
            Task(
                id = o.optLong("id"),
                title = o.getString("title"),
                notes = o.optString("notes"),
                startAt = time(o.optLong("startAt", o.getLong("dueAt"))),
                dueAt = time(o.getLong("dueAt")),
                repeat = runCatching { Repeat.valueOf(o.optString("repeat")) }.getOrDefault(Repeat.NONE),
                important = o.optBoolean("important", true),
                advances = o.optJSONArray("advances")?.let { a -> (0 until a.length()).map { a.getInt(it) } }
                    ?: listOf(o.optInt("advanceMinutes")).filter { it > 0 },
                remindType = runCatching { RemindType.valueOf(o.optString("remindType")) }.getOrDefault(RemindType.ALARM),
                priority = runCatching { Priority.valueOf(o.optString("priority")) }.getOrDefault(Priority.NONE),
                endOffset = o.optInt("endOffset"),
                autoRepeat = o.optBoolean("autoRepeat"),
                checklist = Checklist.fromJson(o.optString("checklist")),
                done = o.optBoolean("done"),
                snoozeUntil = time(o.optLong("snoozeUntil")),
                rangFor = time(o.optLong("rangFor")),
                advanceShownFor = time(o.optLong("advanceShownFor")),
                workday = runCatching { WorkdayRule.valueOf(o.optString("workday")) }.getOrDefault(WorkdayRule.SAME_DAY),
                pausedUntil = time(o.optLong("pausedUntil", 0)),
                labels = strings(o.optJSONArray("labels")),
                snoozeCount = o.optInt("snoozeCount"),
                attachments = strings(o.optJSONArray("attachments")).filter { '/' !in it && '\\' !in it && it != ".." }, // plain file names only
            )

    // ---- Files ----

    fun writeTo(context: Context, uri: Uri, password: String? = null) {
        val plain = toFullJson(context)
        val json = if (password.isNullOrBlank()) plain else BackupCrypto.encrypt(plain, password)
        val out = try { context.contentResolver.openOutputStream(uri, "wt") } catch (_: Exception) { null }
            ?: context.contentResolver.openOutputStream(uri, "w")
            ?: throw IllegalStateException("Cannot open the backup file")
        out.use { it.write(json.toByteArray()) }
    }

    fun readFrom(context: Context, uri: Uri): List<Task> = readWithDate(context, uri).first

    /** Tasks in the file and when the backup was made (0 if unknown). */
    fun readWithDate(context: Context, uri: Uri): Pair<List<Task>, Long> = readFull(context, uri).let { it.tasks to it.at }

    /** A backup file: its tasks, when it was made, and the raw text (for holidays, leave, templates, settings). */
    class Parsed(val tasks: List<Task>, val at: Long, val text: String, val history: List<TaskDb.Done> = emptyList())

    fun readText(context: Context, uri: Uri): String =
        context.contentResolver.openInputStream(uri)?.use { it.bufferedReader().readText() }
            ?: throw IllegalStateException("Cannot open the file")

    fun parseText(text: String): Parsed {
        val root = open(text)
        return Parsed(tasksOf(root), root.optLong("exportedAt", 0), text, historyOf(root))
    }

    fun readFull(context: Context, uri: Uri): Parsed = parseText(readText(context, uri))

    // ---- Holidays, leave, templates and settings in the backup ----

    private fun dpPrefs(c: Context, name: String) =
        c.applicationContext.createDeviceProtectedStorageContext().getSharedPreferences(name, Context.MODE_PRIVATE)
    private fun cePrefs(c: Context, name: String) = try {
        c.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE)
    } catch (_: Exception) { null }

    /** SharedPreferences → JSON with a type tag per value. */
    private fun dump(p: android.content.SharedPreferences?, skip: (String) -> Boolean = { false }): JSONObject = JSONObject().apply {
        p?.all?.forEach { (k, v) ->
            if (skip(k)) return@forEach
            when (v) {
                is String -> put(k, JSONObject().put("t", "s").put("v", v))
                is Boolean -> put(k, JSONObject().put("t", "b").put("v", v))
                is Int -> put(k, JSONObject().put("t", "i").put("v", v))
                is Long -> put(k, JSONObject().put("t", "l").put("v", v))
                is Float -> put(k, JSONObject().put("t", "f").put("v", v.toDouble()))
                is Set<*> -> put(k, JSONObject().put("t", "ss").put("v", JSONArray(v.map { it.toString() })))
            }
        }
    }

    private fun load(p: android.content.SharedPreferences?, o: JSONObject?, skip: (String) -> Boolean = { false }) {
        if (p == null || o == null) return
        val e = p.edit()
        o.keys().forEach { k ->
            if (skip(k)) return@forEach
            val v = o.optJSONObject(k) ?: return@forEach
            when (v.optString("t")) {
                "s" -> e.putString(k, v.optString("v"))
                "b" -> e.putBoolean(k, v.optBoolean("v"))
                "i" -> e.putInt(k, v.optInt("v"))
                "l" -> e.putLong(k, v.optLong("v"))
                "f" -> e.putFloat(k, v.optDouble("v").toFloat())
                "ss" -> e.putStringSet(k, v.optJSONArray("v")?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() } ?: emptySet())
            }
        }
        e.apply()
    }

    /** Completed work of the last 2 years: [task id, title, due, done, note] per row, so the monthly report survives a new phone. */
    private fun historyJson(rows: List<TaskDb.Done>) = JSONArray().apply {
        rows.forEach { put(JSONArray().put(it.taskId).put(it.title).put(it.dueAt).put(it.doneAt).put(it.note)) }
    }

    private fun historyOf(root: JSONObject): List<TaskDb.Done> {
        val arr = root.optJSONArray("history") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            runCatching {
                val a = arr.getJSONArray(i)
                TaskDb.Done(title = a.getString(1), category = "", dueAt = a.getLong(2), doneAt = a.getLong(3), taskId = a.getLong(0), note = a.optString(4))
            }.getOrNull()
        }
    }

    /** Tasks plus completed work, holidays, leave, templates and settings. */
    fun toFullJson(context: Context): String = root(TaskDb.get(context).all()).apply {
        put("history", historyJson(TaskDb.get(context).history(0, Long.MAX_VALUE)))
        put("extras", JSONObject().apply {
            put("workdays", dump(runCatching { dpPrefs(context, "workdays") }.getOrNull()))
            put("alarm", dump(runCatching { dpPrefs(context, "alarm") }.getOrNull(), AlarmPrefs::isTemporary))
            put("appearance", dump(cePrefs(context, "appearance")))
            put("templates", dump(cePrefs(context, "templates")))
        })
    }.let { if (it.getJSONArray("tasks").length() > 200) it.toString() else it.toString(2) } // a long list: no spaces, half the size

    /**
     * Holidays, leave and templates are always added (merged). Weekly off, alarm and
     * appearance settings are taken from the backup only when replacing everything.
     */
    fun restoreExtras(context: Context, text: String, replace: Boolean) {
        val ex = runCatching { JSONObject(text).optJSONObject("extras") }.getOrNull() ?: return
        val wd = ex.optJSONObject("workdays")
        if (wd != null) {
            val p = dpPrefs(context, "workdays")
            fun set(k: String) = wd.optJSONObject(k)?.optJSONArray("v")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
            val e = p.edit()
            for (k in listOf("holidays", "leaves")) {
                val mine = p.getStringSet(k, emptySet())!!
                val mineDates = mine.map { it.substringBefore("|") }.toSet()
                e.putStringSet(k, mine + set(k).filter { it.substringBefore("|") !in mineDates })
            }
            if (replace) wd.optJSONObject("off")?.optString("v")?.let { e.putString("off", it) }
            e.apply()
            WorkDays.load(context)
        }
        // Templates: add the ones with a new name.
        ex.optJSONObject("templates")?.optJSONObject("list")?.optString("v")?.let { s ->
            runCatching {
                val theirs = JSONArray(s)
                val mine = Templates.all(context).map { it.title.lowercase() }.toSet()
                val p = cePrefs(context, "templates")
                val merged = JSONArray(p?.getString("list", "[]") ?: "[]")
                for (i in 0 until theirs.length()) {
                    val o = theirs.getJSONObject(i)
                    if (o.optString("title").lowercase() !in mine) merged.put(o)
                }
                p?.edit()?.putString("list", merged.toString())?.apply()
            }
        }
        if (replace) {
            load(runCatching { dpPrefs(context, "alarm") }.getOrNull(), ex.optJSONObject("alarm"), skip = AlarmPrefs::isTemporary)
            load(cePrefs(context, "appearance"), ex.optJSONObject("appearance"))
            Appearance.reload(context)
        }
        TaskActions.recomputeWorkdays(context)
        AlarmScheduler.rescheduleAll(context)
    }

    /** "ToDo_backup_26-11-28_113955.json": date and time of the backup in the file name. */
    fun fileNameNow(): String =
        "ToDo_backup_" + java.time.LocalDateTime.now()
            .format(java.time.format.DateTimeFormatter.ofPattern("yy-MM-dd_HHmmss")) + ".json"

    /**
     * Restores tasks and re-arms their alarms.
     * replace = true: delete current tasks first. false: add only tasks not already present.
     * [history]: completed work from the file; it is added to what is here, nothing is counted twice.
     * Returns the number of tasks restored.
     */
    fun restore(context: Context, tasks: List<Task>, replace: Boolean, history: List<TaskDb.Done> = emptyList()): Int {
        val db = TaskDb.get(context)
        val current = db.all()
        // One step: if anything fails halfway, the old tasks are still there (no half-restored list).
        val count = db.inTransaction {
            var n = 0
            fun key(t: Task) = t.title.trim().lowercase() to t.startAt
            val newId = HashMap<Long, Long>() // id in the file → id here, for the completed work
            // A file from another phone names attachments that are not here: only the ones that exist are kept.
            fun add(t: Task) {
                val saved = db.save(t.copy(id = 0, attachments = t.attachments.filter { Attachments.file(context, it).exists() }))
                newId[t.id] = saved.id
                if (!t.done) TaskActions.pastStepsStayQuiet(context, null, saved) // steps that rang this morning do not ring again
                n++
            }
            if (replace) {
                current.forEach { db.delete(it.id) }
                tasks.forEach { add(it) }
            } else {
                val existing = current.associateBy(::key)
                tasks.forEach { t -> existing[key(t)]?.let { newId[t.id] = it.id } ?: add(t) }
            }
            if (history.isNotEmpty()) {
                val here = db.history(0, Long.MAX_VALUE).associateBy { Triple(it.title, it.dueAt, it.doneAt) }
                // After "Replace" the tasks have new ids, so rows that are already here are written again with them.
                val rows = history.filter { replace || Triple(it.title, it.dueAt, it.doneAt) !in here }
                if (replace) rows.forEach { h -> here[Triple(h.title, h.dueAt, h.doneAt)]?.let { db.deleteHistory(it.id) } }
                db.addHistory(rows.map { it.copy(taskId = newId[it.taskId] ?: 0) })
            }
            n
        }
        if (replace) {
            val shown = context.getSystemService(android.app.NotificationManager::class.java).activeNotifications.orEmpty().mapTo(HashSet()) { it.id }
            current.forEach { t ->
                AlarmScheduler.cancel(context, t.id)
                if (AlarmService.isActive(t.id)) AlarmService.stopIfRinging(context, t.id)
                if (t.id.toInt() in shown || Notifications.ADVANCE_ID_OFFSET + t.id.toInt() in shown) Notifications.cancel(context, t.id)
            }
        }
        AlarmScheduler.rescheduleAll(context)
        return count
    }

    // ---- Backup folder (a new file every time) ----

    fun autoTree(context: Context): Uri? = prefs(context)?.getString(KEY_TREE, null)?.let(Uri::parse)
    fun keepCount(context: Context): Int = prefs(context)?.getInt(KEY_KEEP, 10) ?: 10
    fun setKeepCount(context: Context, n: Int) { prefs(context)?.edit()?.putInt(KEY_KEEP, n)?.apply() }
    fun lastFileName(context: Context): String? = prefs(context)?.getString(KEY_LAST_NAME, null)

    /** Use this folder for automatic backups (replaces the old single-file setting). */
    fun enableFolder(context: Context, tree: Uri) {
        try {
            context.contentResolver.takePersistableUriPermission(
                tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (e: Exception) {
            Log.w(TAG, "Could not keep access to backup folder", e)
        }
        disableAuto(context)
        prefs(context)?.edit()?.putString(KEY_TREE, tree.toString())?.remove(KEY_ERROR)
            ?.putString(KEY_TREE_NAME, folderName(context, tree))?.apply()
        AlarmScheduler.scheduleBackup(context)
    }

    private fun folderDoc(tree: Uri): Uri =
        DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))

    /** Name of the chosen folder, e.g. "ToDo backups". */
    fun folderName(context: Context, tree: Uri): String = try {
        context.contentResolver.query(folderDoc(tree), arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    } catch (_: Exception) { null } ?: tree.lastPathSegment.orEmpty().substringAfterLast(':').ifEmpty { "Folder" }

    /** Our backup files in the folder: (documentId, name), newest first. */
    fun listBackups(context: Context, tree: Uri): List<Pair<String, String>> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val cols = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        val out = mutableListOf<Pair<String, String>>()
        context.contentResolver.query(children, cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(1) ?: continue
                if (name.startsWith(PREFIX) && name.endsWith(".json")) out += c.getString(0) to name
            }
        }
        // The date and time in the name sort correctly as text.
        return out.sortedByDescending { it.second }
    }

    /** Writes a NEW backup file in the folder, then deletes the oldest ones beyond keepCount. Returns its name. */
    fun backupToFolder(context: Context, tree: Uri): String {
        val name = fileNameNow()
        val doc = DocumentsContract.createDocument(context.contentResolver, folderDoc(tree), "application/json", name)
            ?: throw IllegalStateException("Cannot create a file in the backup folder")
        try {
            writeTo(context, doc)
        } catch (e: Exception) {
            // Disk full or folder gone: do not leave an empty file that would count as the newest backup
            // (and make the cleanup delete good older ones).
            runCatching { DocumentsContract.deleteDocument(context.contentResolver, doc) }
            throw e
        }
        prefs(context)?.edit()?.putString(KEY_LAST_NAME, name)?.apply()
        prune(context, tree)
        return name
    }

    /** Deletes old backup files so only the newest keepCount remain. Returns how many were deleted. */
    fun prune(context: Context, tree: Uri): Int {
        var deleted = 0
        listBackups(context, tree).drop(keepCount(context)).forEach { (id, _) ->
            try {
                if (DocumentsContract.deleteDocument(context.contentResolver, DocumentsContract.buildDocumentUriUsingTree(tree, id))) deleted++
            } catch (e: Exception) { Log.w(TAG, "Could not delete old backup", e) }
        }
        return deleted
    }

    // ---- Automatic backup ----

    /** Remember this file and keep it updated after every change. */
    fun enableAuto(context: Context, uri: Uri) {
        try {
            context.contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (e: Exception) {
            Log.w(TAG, "Could not keep access to backup file", e)
        }
        prefs(context)?.edit()?.putString(KEY_URI, uri.toString())?.remove(KEY_ERROR)?.apply()
    }

    fun disableAuto(context: Context) {
        autoUri(context)?.let {
            try {
                context.contentResolver.releasePersistableUriPermission(
                    it, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            } catch (_: Exception) { }
        }
        prefs(context)?.edit()?.remove(KEY_URI)?.apply()
    }

    fun disableFolder(context: Context) {
        autoTree(context)?.let {
            try {
                context.contentResolver.releasePersistableUriPermission(
                    it, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            } catch (_: Exception) { }
        }
        prefs(context)?.edit()?.remove(KEY_TREE)?.apply()
        AlarmScheduler.scheduleBackup(context)
    }

    /** Automatic backup is on (folder, or the old single file). */
    fun isOn(context: Context) = autoTree(context) != null || autoUri(context) != null

    fun autoUri(context: Context): Uri? = prefs(context)?.getString(KEY_URI, null)?.let(Uri::parse)
    fun lastBackupAt(context: Context): Long = prefs(context)?.getLong(KEY_LAST, 0) ?: 0
    fun lastError(context: Context): String? = prefs(context)?.getString(KEY_ERROR, null)

    fun markDone(context: Context) {
        prefs(context)?.edit()?.putLong(KEY_LAST, System.currentTimeMillis())?.remove(KEY_ERROR)?.apply()
    }

    /**
     * Called on every task change. The backup is written 1 minute after the last change,
     * so a burst of edits makes one new file instead of many.
     */
    @Synchronized
    fun scheduleAuto(context: Context) {
        val app = context.applicationContext
        if (!isOn(app) || frequency(app) != Frequency.CHANGE) return // timed backups run from their alarm
        pending?.cancel(false)
        pending = worker.schedule({ runAuto(app) }, if (autoTree(app) != null) 60 else 3, TimeUnit.SECONDS)
    }

    /** How often the automatic backup runs. */
    enum class Frequency(val labelRes: Int) {
        CHANGE(R.string.bk_freq_change), HOURLY(R.string.bk_freq_hourly),
        DAILY(R.string.bk_freq_daily), WEEKLY(R.string.bk_freq_weekly);
    }

    fun frequency(c: Context): Frequency =
        runCatching { Frequency.valueOf(prefs(c)?.getString("freq", null) ?: "") }.getOrDefault(Frequency.CHANGE)
    fun setFrequency(c: Context, f: Frequency) { prefs(c)?.edit()?.putString("freq", f.name)?.apply(); AlarmScheduler.scheduleBackup(c) }
    /** Time of day for daily / weekly backups, in minutes (default 6:00 PM). */
    fun backupMinutes(c: Context): Int = prefs(c)?.getInt("freq_time", 18 * 60) ?: (18 * 60)
    fun setBackupMinutes(c: Context, m: Int) { prefs(c)?.edit()?.putInt("freq_time", m)?.apply(); AlarmScheduler.scheduleBackup(c) }

    /** Next timed backup, or null when backing up after every change (or when off). */
    fun nextTimedBackup(c: Context, now: java.time.LocalDateTime = java.time.LocalDateTime.now()): Long? {
        if (!isOn(c)) return null
        val m = backupMinutes(c)
        val at = when (frequency(c)) {
            Frequency.CHANGE -> return null
            Frequency.HOURLY -> now.plusHours(1).withMinute(0).withSecond(0).withNano(0)
            Frequency.DAILY -> now.toLocalDate().atTime(m / 60, m % 60).let { if (it.isAfter(now)) it else it.plusDays(1) }
            Frequency.WEEKLY -> { // every Monday
                var d = now.toLocalDate().atTime(m / 60, m % 60)
                while (d.dayOfWeek != java.time.DayOfWeek.MONDAY || !d.isAfter(now)) d = d.plusDays(1)
                d
            }
        }
        return at.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
    }

    /** Called by the backup alarm. */
    fun runTimed(context: Context) = runAuto(context.applicationContext)

    private fun runAuto(context: Context) {
        try {
            val tree = autoTree(context)
            if (tree != null) backupToFolder(context, tree)
            else writeTo(context, autoUri(context) ?: return)
            markDone(context)
        } catch (e: Exception) {
            Log.w(TAG, "Automatic backup failed", e)
            prefs(context)?.edit()?.putString(KEY_ERROR, "Last automatic backup failed. Tap “Back up now” to choose the folder again.")?.apply()
            notifyFailureOncePerDay(context)
        }
    }

    /** A failed automatic backup is not silent: one notification a day until a backup works again. */
    private fun notifyFailureOncePerDay(context: Context) {
        val p = prefs(context) ?: return
        val now = System.currentTimeMillis()
        if (now - p.getLong("fail_notified_at", 0) < 24 * 3600_000L) return
        p.edit().putLong("fail_notified_at", now).apply()
        Notifications.showBackupFailed(context)
    }

    /** Normal (credential-protected) prefs are unavailable before the first unlock after reboot. */
    private fun prefs(context: Context) = try {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    } catch (_: Exception) { null }
}
