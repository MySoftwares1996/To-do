package com.mysoftwares.todo

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView

class BackupActivity : BaseActivity() {
    private val io = AppExecutors.net // cloud folders can be slow: keep the list responsive

    /** Folder for automatic backups: a new file each time, old ones deleted. */
    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) {
            Backup.enableFolder(this, tree)
            backupNow(tree)
        } else render()
    }

    /** "Import tasks from CSV…" */
    private val openCsv = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importCsv(uri)
    }

    private val openFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) restoreFrom(uri)
    }

    /** "Save a copy…": writes an extra backup file without changing the automatic one. */
    private val copyFile = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val password = pendingPassword
        pendingPassword = null
        if (uri != null) io.execute {
            val r = runCatching {
                // The phone closed the app while the file was being chosen: the password is gone, so nothing is written.
                if (wantsPassword && password == null) error(getString(R.string.pw_again))
                Backup.writeTo(this, uri, password)
            }
            runOnUiThread {
                TopToast.show(this, if (r.isSuccess) getString(R.string.backup_copy_saved) else getString(R.string.backup_failed, r.exceptionOrNull()?.message), long = r.isFailure)
            }
        }
    }

    private lateinit var list: IosList
    companion object {
        const val EXTRA_RESTORE_NOW = "restore_now"
        /** Password chosen for the file being saved (null = no password). Kept while the file picker is open, also if this screen is rebuilt. */
        private var pendingPassword: String? = null
    }
    /** The file being saved must have a password: it is never written without one by mistake. */
    private var wantsPassword = false

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("wants_password", wantsPassword)
    }

    /** "Protect with a password?" Calls [then] with the password, or null for none. Cancel does nothing. */
    private fun askPassword(then: (String?) -> Unit) {
        val pad = (20 * resources.displayMetrics.density).toInt()
        val input = android.widget.EditText(this).apply {
            hint = getString(R.string.pw_hint)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setTextColor(androidx.core.content.ContextCompat.getColor(context, R.color.ios_label))
        }
        val box = android.widget.FrameLayout(this).apply { setPadding(pad, pad / 2, pad, 0); addView(input) }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.pw_title))
            .setMessage(getString(R.string.pw_msg))
            .setView(box)
            .setPositiveButton(getString(R.string.pw_protect)) { _, _ -> 
                // "Protect" with an empty box must not quietly save an open file.
                val pw = input.text.toString()
                if (pw.isBlank()) { TopToast.show(this, getString(R.string.pw_empty), long = true); askPassword(then) } else then(pw)
            }
            .setNeutralButton(getString(R.string.pw_none)) { _, _ -> then(null) }
            .setNegativeButton(getString(R.string.ui_cancel), null)
            .show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        wantsPassword = savedInstanceState?.getBoolean("wants_password") ?: false
        setContentView(R.layout.activity_list)
        setTitle(R.string.backup_title)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        list = IosList(this, findViewById(R.id.content))
        // From the welcome screen ("Restore from backup"): go straight to choosing the file.
        if (savedInstanceState == null && intent.getBooleanExtra(EXTRA_RESTORE_NOW, false)) {
            openFile.launch(arrayOf("application/json", "text/plain", "application/octet-stream", "*/*"))
        }
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun render() {
        list.clear()
        val auto = Backup.autoUri(this)
        val tree = Backup.autoTree(this)
        val last = Backup.lastBackupAt(this)
        val error = Backup.lastError(this)
        val count = TaskDb.get(this).all().size

        // Status
        list.label(getString(R.string.backup_status))
        val status = list.group()
        status.switchRow(getString(R.string.backup_auto), getString(R.string.backup_auto_hint), tree != null || auto != null) { on ->
            if (on) pickFolder.launch(null) // choose a folder; a new file is made each time
            else { Backup.disableFolder(this); Backup.disableAuto(this); render() }
        }
        if (tree != null) {
            status.row(getString(R.string.backup_folder), Backup.cachedFolderName(this, tree)) { pickFolder.launch(tree) }
            val keep = Backup.keepCount(this)
            status.row(getString(R.string.backup_keep), getString(R.string.backup_keep_value, keep)) { chooseKeep(tree) }
            // How often: after every change, every hour, every day or every Monday at a time
            val freq = Backup.frequency(this)
            status.row(getString(R.string.bk_freq), getString(freq.labelRes)) { chooseFrequency() }
            if (freq == Backup.Frequency.DAILY || freq == Backup.Frequency.WEEKLY) {
                val m = Backup.backupMinutes(this)
                status.row(getString(R.string.bk_time), timeText(m)) { chooseBackupTime() }
            }
            Backup.nextTimedBackup(this)?.let { status.row(getString(R.string.bk_next), TaskAdapter.friendlyTime(it)) }
            Backup.lastFileName(this)?.let { status.row(getString(R.string.backup_latest_file), it) }
            status.row(
                getString(R.string.backup_last),
                if (last > 0) TaskAdapter.friendlyTime(last) else getString(R.string.backup_not_yet),
                titleColor = null,
            )
        } else if (auto != null) {
            // Older setting: one file that is replaced each time. Offer the folder instead.
            status.row(getString(R.string.backup_file), fileName(auto))
            status.row(
                getString(R.string.backup_last),
                if (last > 0) TaskAdapter.friendlyTime(last) else getString(R.string.backup_not_yet),
                titleColor = null,
            )
        }
        if (error != null) list.footer("⚠ $error")
        else if (tree == null && auto != null) list.footer(getString(R.string.backup_old_single_file))
        else if (tree != null) list.footer(getString(
            if (Backup.frequency(this) == Backup.Frequency.CHANGE) R.string.backup_folder_footer else R.string.bk_footer_timed,
            Backup.keepCount(this)))

        // Back up
        list.label(getString(R.string.ui_back_up))
        val backup = list.group()
        val accent = com.google.android.material.color.MaterialColors.getColor(findViewById<android.view.View>(R.id.content), androidx.appcompat.R.attr.colorPrimary)
        backup.row(getString(R.string.ui_back_up_now), getString(R.string.backup_tasks_count, count), titleColor = accent) {
            if (tree != null && error == null) backupNow(tree) else pickFolder.launch(tree)
        }
        backup.row(getString(R.string.backup_save_copy), titleColor = accent) {
            askPassword { pw -> pendingPassword = pw; wantsPassword = pw != null; copyFile.launch(Backup.fileNameNow()) }
        }
        backup.row(getString(R.string.backup_share), titleColor = accent) { askPassword { pw -> share(pw) } }

        // Import from Excel / Sheets
        list.label(getString(R.string.csv_section))
        val imp = list.group()
        imp.row(getString(R.string.csv_import), titleColor = accent) {
            openCsv.launch(arrayOf("text/csv", "text/comma-separated-values", "text/plain", "application/vnd.ms-excel", "*/*"))
        }
        imp.row(getString(R.string.csv_sample), titleColor = accent) { shareSampleCsv() }
        list.footer(getString(R.string.csv_footer))

        // Restore
        list.label(getString(R.string.ui_restore))
        list.group().row(getString(R.string.backup_restore_from), titleColor = accent) {
            openFile.launch(arrayOf("application/json", "text/plain", "application/octet-stream", "*/*"))
        }
        list.footer(getString(R.string.backup_footer))
    }

    /** Back on the screen after background work; nothing to show when the user has left it meanwhile. */
    private fun ui(block: () -> Unit) = runOnUiThread { if (!isFinishing && !isDestroyed) block() }

    private fun importCsv(uri: Uri) {
        io.execute {
            val r = runCatching {
                val text = contentResolver.openInputStream(uri)?.use { it.bufferedReader().readText() } ?: error("Cannot open the file")
                CsvImport.parse(text)
            }
            ui {
                r.onFailure { TopToast.show(this, getString(R.string.backup_failed, it.message), long = true) }
                r.onSuccess { res ->
                    if (res.tasks.isEmpty()) {
                        AlertDialog.Builder(this).setTitle(getString(R.string.csv_none))
                            .setMessage(res.skipped.take(8).joinToString("\n").ifEmpty { getString(R.string.csv_none_msg) })
                            .setPositiveButton(getString(R.string.msg_ok), null).show()
                        return@onSuccess
                    }
                    val skipped = if (res.skipped.isEmpty()) "" else "\n\n" + getString(R.string.csv_skipped, res.skipped.size) +
                        "\n" + res.skipped.take(5).joinToString("\n")
                    AlertDialog.Builder(this)
                        .setTitle(getString(R.string.csv_found, res.tasks.size))
                        .setMessage(res.tasks.take(6).joinToString("\n") { "• " + it.title } +
                            (if (res.tasks.size > 6) "\n…" else "") + skipped)
                        .setPositiveButton(getString(R.string.ui_add)) { _, _ -> saveCsvTasks(res.tasks) }
                        .setNegativeButton(getString(R.string.ui_cancel), null)
                        .show()
                }
            }
        }
    }

    private fun saveCsvTasks(tasks: List<Task>) {
        io.execute {
            // Skip tasks that already exist (same title and date), so importing twice does not double them.
            val existing = TaskDb.get(this).all().map { it.title.trim().lowercase() to it.startAt }.toSet()
            val fresh = tasks.filter { (it.title.trim().lowercase() to it.startAt) !in existing }
            val saved = TaskDb.get(this).inTransaction { fresh.map { TaskDb.get(this).save(it) } }
            AlarmScheduler.schedule(this, saved)
            runOnUiThread {
                TopToast.show(this, getString(R.string.csv_added, fresh.size, tasks.size - fresh.size), long = true)
                render()
            }
        }
    }

    private fun shareSampleCsv() {
        io.execute {
            val r = runCatching {
                val dir = java.io.File(cacheDir, "reports").apply { mkdirs() }
                val file = java.io.File(dir, "MyToDo-import-sample.csv")
                file.writeText("\uFEFF" + CsvImport.sample())
                androidx.core.content.FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            }
            ui {
                r.onSuccess { uri ->
                    startActivity(Intent.createChooser(
                        Intent(Intent.ACTION_SEND).setType("text/csv").putExtra(Intent.EXTRA_STREAM, uri)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                        getString(R.string.csv_sample)
                    ))
                }.onFailure { TopToast.show(this, getString(R.string.backup_failed, it.message), long = true) }
            }
        }
    }

    /** "Share backup…": send the backup file with WhatsApp, Gmail, Drive… */
    private fun share(password: String? = null) {
        io.execute {
            val r = runCatching {
                val dir = java.io.File(cacheDir, "reports").apply { mkdirs() }
                val file = java.io.File(dir, Backup.fileNameNow())
                val plain = Backup.toFullJson(this)
                file.writeText(if (password.isNullOrBlank()) plain else BackupCrypto.encrypt(plain, password))
                androidx.core.content.FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            }
            ui {
                r.onSuccess { uri ->
                    startActivity(Intent.createChooser(
                        Intent(Intent.ACTION_SEND).setType("application/json").putExtra(Intent.EXTRA_STREAM, uri)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                        getString(R.string.backup_share)
                    ))
                }.onFailure { TopToast.show(this, getString(R.string.backup_failed, it.message), long = true) }
            }
        }
    }

    private fun backupNow(tree: Uri) {
        io.execute {
            val result = runCatching { Backup.backupToFolder(this, tree) }
            ui {
                result.onSuccess { name ->
                    Backup.markDone(this)
                    TopToast.show(this, getString(R.string.backup_saved_as, name))
                }.onFailure {
                    TopToast.show(this, getString(R.string.backup_failed, it.message), long = true)
                }
                render()
            }
        }
    }

    private fun timeText(m: Int) = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(
        java.util.Date(java.time.LocalDate.now().atTime(m / 60, m % 60).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()))

    private fun chooseFrequency() {
        val opts = Backup.Frequency.entries
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.bk_freq))
            .setSingleChoiceItems(opts.map { getString(it.labelRes) }.toTypedArray(), opts.indexOf(Backup.frequency(this))) { d, i ->
                d.dismiss(); Backup.setFrequency(this, opts[i]); render()
            }
            .show()
    }

    private fun chooseBackupTime() {
        val m = Backup.backupMinutes(this)
        val picker = com.google.android.material.timepicker.MaterialTimePicker.Builder()
            .setTimeFormat(
                if (android.text.format.DateFormat.is24HourFormat(this)) com.google.android.material.timepicker.TimeFormat.CLOCK_24H
                else com.google.android.material.timepicker.TimeFormat.CLOCK_12H
            )
            .setHour(m / 60).setMinute(m % 60)
            .setTitleText(getString(R.string.bk_time))
            .build()
        picker.addOnPositiveButtonClickListener { Backup.setBackupMinutes(this, picker.hour * 60 + picker.minute); render() }
        picker.show(supportFragmentManager, "backup_time")
    }

    private fun chooseKeep(tree: Uri) {
        val opts = Backup.KEEP_OPTIONS
        val current = opts.indexOf(Backup.keepCount(this)).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.backup_keep))
            .setSingleChoiceItems(opts.map { getString(R.string.backup_keep_value, it) }.toTypedArray(), current) { d, i ->
                d.dismiss()
                Backup.setKeepCount(this, opts[i])
                io.execute {
                    val n = runCatching { Backup.prune(this, tree) }.getOrDefault(0)
                    runOnUiThread {
                        if (n > 0) TopToast.show(this, getString(R.string.backup_deleted_old, n))
                        render()
                    }
                }
            }
            .show()
    }

    private fun restoreFrom(uri: Uri) {
        io.execute {
            val result = runCatching { Backup.readText(this, uri) }
            ui {
                result.onFailure { TopToast.show(this, it.message ?: getString(R.string.msg_could_not_read_the_file), long = true) }
                result.onSuccess { text ->
                    if (BackupCrypto.isEncrypted(text)) askRestorePassword(text) else openParsed(text)
                }
            }
        }
    }

    private fun openParsed(text: String) {
        io.execute {
            val r = runCatching { Backup.parseText(text) }
            ui {
                r.onSuccess { p -> confirmRestore(p) }
                    .onFailure { TopToast.show(this, it.message ?: getString(R.string.msg_could_not_read_the_file), long = true) }
            }
        }
    }

    /** The file is password protected: ask for the password and decrypt it. */
    private fun askRestorePassword(text: String) {
        val pad = (20 * resources.displayMetrics.density).toInt()
        val input = android.widget.EditText(this).apply {
            hint = getString(R.string.pw_hint)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setTextColor(androidx.core.content.ContextCompat.getColor(context, R.color.ios_label))
        }
        val box = android.widget.FrameLayout(this).apply { setPadding(pad, pad / 2, pad, 0); addView(input) }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.pw_restore_title))
            .setView(box)
            .setPositiveButton(getString(R.string.ui_restore)) { _, _ ->
                val pw = input.text.toString()
                io.execute {
                    val plain = BackupCrypto.decrypt(text, pw)
                    ui {
                        if (plain == null) {
                            TopToast.show(this, getString(R.string.pw_wrong), long = true)
                            askRestorePassword(text)
                        } else openParsed(plain)
                    }
                }
            }
            .setNegativeButton(getString(R.string.ui_cancel), null)
            .show()
    }

    private fun confirmRestore(p: Backup.Parsed) {
        val tasks = p.tasks
        val backupAt = p.at
        if (tasks.isEmpty()) {
            TopToast.show(this, getString(R.string.msg_this_backup_has_no_tasks), long = true); return
        }
        val have = TaskDb.get(this).all()
        val haveKeys = have.map { it.title.trim().lowercase() to it.startAt }.toSet()
        val fresh = tasks.count { (it.title.trim().lowercase() to it.startAt) !in haveKeys }
        val preview = getString(R.string.restore_preview, tasks.size, fresh, tasks.size - fresh) + "\n\n"
        val current = have.size
        // "Backup from 28 Nov 2026, 11:28 pm" so an old file is not restored by mistake.
        val from = if (backupAt > 0) getString(
            R.string.backup_made_at,
            java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(backupAt))
        ) + "\n\n" else ""
        val dialog = AlertDialog.Builder(this)
            .setTitle(getString(R.string.restore_title, tasks.size))
            .setNegativeButton(getString(R.string.ui_cancel), null)
        if (current == 0) {
            dialog.setMessage(from + preview + getString(R.string.msg_all_alarms_will_be_set_again))
                .setPositiveButton(getString(R.string.ui_restore)) { _, _ -> doRestore(p, replace = true) }
        } else {
            dialog.setMessage(
                from + preview + getString(R.string.restore_have, current)
            )
                .setPositiveButton(getString(R.string.ui_add)) { _, _ -> doRestore(p, replace = false) }
                .setNeutralButton(getString(R.string.msg_replace)) { _, _ -> doRestore(p, replace = true) }
        }
        dialog.show()
    }

    private fun doRestore(p: Backup.Parsed, replace: Boolean) {
        io.execute {
            val result = runCatching {
                Backup.restore(this, p.tasks, replace, p.history).also { runCatching { Backup.restoreExtras(this, p.text, replace) } }
            }
            runOnUiThread {
                result.onSuccess { n ->
                    TopToast.show(this, getString(R.string.restore_done, n), long = true)
                }.onFailure { TopToast.show(this, getString(R.string.restore_failed, it.message), long = true) }
            }
        }
    }

    private fun fileName(uri: Uri): String = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: uri.lastPathSegment ?: "backup file"
    } catch (_: Exception) {
        uri.lastPathSegment ?: "backup file"
    }

    override fun onSupportNavigateUp(): Boolean { finish(); return true }
}
