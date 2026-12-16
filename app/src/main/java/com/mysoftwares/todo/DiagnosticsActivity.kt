package com.mysoftwares.todo

import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import java.text.DateFormat
import java.util.Date

/** Settings → Alarm health → Alarm log: the last alarms (due, rang, how late), phone info and saved errors. */
class DiagnosticsActivity : BaseActivity() {
    private lateinit var list: IosList

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_list)
        setTitle(R.string.diag_title)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        list = IosList(this, findViewById(R.id.content))
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private val fmt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM)

    private fun entries() = AlarmLog.entries(this).takeLast(20).reversed()

    private fun render() {
        list.clear()
        val accent = com.google.android.material.color.MaterialColors.getColor(findViewById(R.id.content), androidx.appcompat.R.attr.colorPrimary)
        val e = entries()
        list.label(getString(R.string.diag_alarms))
        val g = list.group()
        if (e.isEmpty()) g.row(getString(R.string.health_no_alarms_yet), "", centered = true)
        e.forEach { a ->
            val late = a.lateBy / 60_000
            g.row(
                a.title.ifBlank { getString(R.string.diag_alarm) } + "  ·  " + fmt.format(Date(a.scheduled)),
                if (a.late) getString(R.string.diag_late, late) else getString(R.string.diag_on_time),
                titleColor = null,
            )
        }

        list.label(getString(R.string.diag_phone))
        val p = list.group()
        p.row(getString(R.string.diag_device), "${Build.MANUFACTURER} ${Build.MODEL}")
        p.row(getString(R.string.diag_android), "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        p.row(getString(R.string.diag_app), BuildConfig.VERSION_NAME)
        p.row(getString(R.string.diag_overlay), AlarmOverlay.lastNote(this).ifEmpty { getString(R.string.diag_overlay_none) })
        p.row(getString(R.string.diag_exact), if (AlarmScheduler.canScheduleExact(this)) getString(R.string.rep_yes) else getString(R.string.rep_no))
        val crashes = CrashLog.all(this)
        p.row(getString(R.string.diag_errors), crashes.size.toString()) {
            if (crashes.isEmpty()) return@row
            AlertDialog.Builder(this)
                .setTitle(getString(R.string.diag_errors))
                .setMessage(crashes.first().readText().take(1500))
                .setPositiveButton(getString(R.string.msg_ok), null)
                .setNegativeButton(getString(R.string.diag_clear)) { _, _ -> CrashLog.clear(this); render() }
                .show()
        }

        list.group().row(getString(R.string.diag_share), titleColor = accent, centered = true) { share() }
        list.footer(getString(R.string.diag_footer))
    }

    private fun share() {
        val text = buildString {
            appendLine("My To do ${BuildConfig.VERSION_NAME}")
            appendLine("${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("Exact alarms allowed: ${AlarmScheduler.canScheduleExact(this@DiagnosticsActivity)}")
            appendLine()
            appendLine("Alarms (due → rang):")
            entries().forEach { a ->
                appendLine("${fmt.format(Date(a.scheduled))} → ${fmt.format(Date(a.rang))}  ${a.title}  " +
                    if (a.late) "LATE ${a.lateBy / 60_000} min" else "on time")
            }
            CrashLog.all(this@DiagnosticsActivity).take(2).forEach { f ->
                appendLine(); appendLine("--- ${f.name} ---"); appendLine(f.readText().take(3000))
            }
        }
        startActivity(Intent.createChooser(
            Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, "My To do alarm log").putExtra(Intent.EXTRA_TEXT, text),
            getString(R.string.diag_share)
        ))
    }

    override fun onSupportNavigateUp(): Boolean { finish(); return true }
}
