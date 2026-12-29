package com.mysoftwares.todo

import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.graphics.ColorUtils
import com.google.android.material.color.MaterialColors
import java.io.File
import java.text.DateFormat
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date

/**
 * How many rows go on each page of the PDF report: at most 24, fewer when completion notes (a second line each)
 * would run into the page number at the bottom. The first page also has the title.
 */
internal fun pdfPageSizes(hasNote: List<Boolean>): List<Int> {
    val pages = ArrayList<Int>()
    var rows = 0
    var y = 116 // first row on page 1 (A4 is 842 high; the other pages start at 70)
    for (note in hasNote) {
        val lastLine = y + if (note) 12 else 0
        if (rows == 24 || lastLine > 800) { pages += rows; rows = 0; y = 70 }
        rows++
        y += if (note) 30 else 18
    }
    if (rows > 0) pages += rows
    return pages
}

/** Settings → Monthly report: completed tasks for a month, shared as a CSV file (opens in Excel / Sheets). */
class ReportActivity : BaseActivity() {
    private lateinit var list: IosList
    private var month: YearMonth = YearMonth.now()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_list)
        title = getString(R.string.msg_monthly_report)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        list = IosList(this, findViewById(R.id.content))
        savedInstanceState?.getString("month")?.let { month = YearMonth.parse(it) }
        render()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("month", month.toString())
    }

    private fun range(m: YearMonth): Pair<Long, Long> {
        val zone = ZoneId.systemDefault()
        return m.atDay(1).atStartOfDay(zone).toInstant().toEpochMilli() to
            m.plusMonths(1).atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
    }

    /** Six months of completed work are read in the background; the newest request wins. */
    private var renderNo = 0

    private fun render() {
        val no = ++renderNo
        val months = (5L downTo 0L).map { month.minusMonths(it) }
        AppExecutors.list.execute {
            val db = TaskDb.get(this)
            val perMonth = months.map { m -> range(m).let { (f, t) -> db.history(f, t) } }
            runOnUiThread { if (no == renderNo && !isFinishing && !isDestroyed) show(months, perMonth) }
        }
    }

    private fun show(months: List<YearMonth>, perMonth: List<List<TaskDb.Done>>) {
        list.clear()
        val d = resources.displayMetrics.density
        list.root.addView(monthStrip(d), LinearLayout.LayoutParams(-1, -2).apply { topMargin = (12 * d).toInt() })
        val done = perMonth.last()
        val isOnTime = AlarmPrefs.onTimeRule(this)
        val late = done.count { !isOnTime(it.dueAt, it.doneAt) }
        list.root.addView(totals(done.size, late, d), LinearLayout.LayoutParams(-1, -2).apply { topMargin = (14 * d).toInt() })
        // On-time percentage of the last 6 months, and the tasks that are most often late
        list.label(getString(R.string.chart_title))
        val chart = BarChartView(this).apply {
            labels = months.map { DateTimeFormatter.ofPattern("MMM").format(it) }
            values = perMonth.map { h ->
                if (h.isEmpty()) null else 100f * h.count { isOnTime(it.dueAt, it.doneAt) } / h.size
            }
        }
        list.group().custom(chart)
        val lateTitles = perMonth.takeLast(3).flatten()
            .filter { !isOnTime(it.dueAt, it.doneAt) }
            .groupingBy { it.title.trim() }.eachCount()
            .entries.sortedByDescending { it.value }.take(5)
        if (lateTitles.isNotEmpty()) {
            list.label(getString(R.string.chart_late_title))
            val lg = list.group()
            lateTitles.forEach { (title, n) -> lg.row(title, resources.getQuantityString(R.plurals.chart_times, n, n)) }
        }

        list.label(getString(R.string.report_on_time_means))
        val onTime = list.group()
        AlarmPrefs.ON_TIME_CHOICES.forEach { (m, label) ->
            onTime.row(label, if (AlarmPrefs.onTimeMinutes(this) == m) "✓" else "") {
                AlarmPrefs.setOnTimeMinutes(this, m); render()
            }
        }
        list.group().row(
            getString(R.string.report_share), titleColor = ContextCompat.getColor(this, R.color.brand), centered = true
        ) { makeAndShare { csvFile(done) } }
        list.spacer()
        list.group().row(
            getString(R.string.rep_share_pdf), titleColor = ContextCompat.getColor(this, R.color.brand), centered = true
        ) { makeAndShare { pdfFile(done) } }
    }

    private var stripX = 0

    /** The last 12 months in one line, newest first; the chosen one is tinted. */
    private fun monthStrip(d: Float): View {
        val accent = MaterialColors.getColor(list.root, androidx.appcompat.R.attr.colorPrimary)
        val row = LinearLayout(this)
        val now = YearMonth.now()
        (0L until 12L).map { now.minusMonths(it) }.forEach { m ->
            val on = m == month
            row.addView(TextView(this).apply {
                text = DateTimeFormatter.ofPattern(if (m.year == now.year) "MMM" else "MMM yy").format(m)
                contentDescription = DateTimeFormatter.ofPattern("MMMM yyyy").format(m)
                isSelected = on
                textSize = 14.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding((18 * d).toInt(), (10 * d).toInt(), (18 * d).toInt(), (10 * d).toInt())
                setTextColor(if (on) accent else ContextCompat.getColor(context, R.color.ios_label))
                background = GradientDrawable().apply {
                    cornerRadius = 22 * d
                    setColor(if (on) ColorUtils.setAlphaComponent(accent, 0x24) else ContextCompat.getColor(context, R.color.ios_cell))
                }
                setOnClickListener { month = m; render() }
            }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = (8 * d).toInt() })
        }
        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
            // Drawn again after every choice: stay where the finger was.
            val x = stripX
            setOnScrollChangeListener { _, now, _, _, _ -> stripX = now }
            post { scrollTo(x, 0) }
        }
    }

    /** Three tiles: done, on time, late. */
    private fun totals(done: Int, late: Int, d: Float): View {
        val row = LinearLayout(this)
        listOf(
            Triple("$done", R.string.ui_done_2, R.color.ios_label),
            Triple(if (done == 0) "–" else "${100 * (done - late) / done}%", R.string.rep_col_on_time, if (done == 0) R.color.ios_label else R.color.ios_green),
            Triple("$late", R.string.rep_late, if (late > 0) R.color.ios_red else R.color.ios_label),
        ).forEachIndexed { i, (number, label, color) ->
            row.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((16 * d).toInt(), (14 * d).toInt(), (8 * d).toInt(), (14 * d).toInt())
                background = GradientDrawable().apply { cornerRadius = 22 * d; setColor(ContextCompat.getColor(context, R.color.ios_cell)) }
                addView(TextView(context).apply {
                    text = number; textSize = 26f; maxLines = 1
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(ContextCompat.getColor(context, color))
                })
                addView(TextView(context).apply {
                    text = getString(label); textSize = 13f
                    setTextColor(ContextCompat.getColor(context, R.color.ios_secondary))
                })
            }, LinearLayout.LayoutParams(0, -1, 1f).apply { if (i > 0) marginStart = (10 * d).toInt() })
        }
        return row
    }

    private var making = false

    /** Writes the file in the background (a busy month has many pages), then opens the share sheet. */
    private fun makeAndShare(make: () -> File) {
        if (making) return
        making = true
        val monthText = DateTimeFormatter.ofPattern("MMMM yyyy").format(month)
        AppExecutors.net.execute {
            val r = runCatching { FileProvider.getUriForFile(this, "$packageName.fileprovider", make()) }
            runOnUiThread {
                making = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                r.onSuccess { uri ->
                    startActivity(Intent.createChooser(
                        Intent(Intent.ACTION_SEND).setType(if (uri.path.orEmpty().endsWith(".pdf")) "application/pdf" else "text/csv")
                            .putExtra(Intent.EXTRA_STREAM, uri)
                            .putExtra(Intent.EXTRA_SUBJECT, getString(R.string.rep_subject, monthText))
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                        getString(R.string.rep_share)
                    ))
                }.onFailure { TopToast.show(this, getString(R.string.backup_failed, it.message), long = true) }
            }
        }
    }

    /** PDF: title, totals and a table of completed tasks, 24 on each page. */
    private fun pdfFile(done: List<TaskDb.Done>): File {
        val dt = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
        val monthText = DateTimeFormatter.ofPattern("MMMM yyyy").format(month)
        val pdf = android.graphics.pdf.PdfDocument()
        val w = 595; val h = 842; val margin = 40f
        val title = android.graphics.Paint().apply { textSize = 20f; isFakeBoldText = true; isAntiAlias = true }
        val sub = android.graphics.Paint().apply { textSize = 11f; color = 0xFF6E6E73.toInt(); isAntiAlias = true }
        val head = android.graphics.Paint().apply { textSize = 10.5f; isFakeBoldText = true; isAntiAlias = true }
        val body = android.graphics.Paint().apply { textSize = 10f; isAntiAlias = true }
        val late = android.graphics.Paint(body).apply { color = 0xFFD70015.toInt() }
        val line = android.graphics.Paint().apply { color = 0xFFE0E0E5.toInt(); strokeWidth = 0.8f }
        val cols = floatArrayOf(margin, 290f, 400f, 510f) // Task | Due | Completed | On time
        fun fit(text: String, p: android.graphics.Paint, width: Float): String {
            if (p.measureText(text) <= width) return text
            // Found in one pass: cutting one letter at a time freezes on a very long title or note.
            val n = p.breakText(text, true, maxOf(0f, width - p.measureText("…")), null)
            return text.take(n).trimEnd { it.isHighSurrogate() } + "…"
        }
        val isOnTime = AlarmPrefs.onTimeRule(this)
        val lateCount = done.count { !isOnTime(it.dueAt, it.doneAt) }
        var next = 0
        val chunks = pdfPageSizes(done.map { it.note.isNotBlank() }).map { n -> done.subList(next, next + n).also { next += n } }
        val pages = maxOf(1, chunks.size)
        for (pi in 0 until pages) {
            val page = pdf.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(w, h, pi + 1).create())
            val c = page.canvas
            var y = margin + 10
            if (pi == 0) {
                c.drawText(getString(R.string.rep_pdf_title, monthText), margin, y, title); y += 20
                c.drawText(getString(R.string.rep_footer, done.size, monthText) +
                    if (lateCount > 0) getString(R.string.rep_footer_late, lateCount) else ".", margin, y, sub); y += 26
            }
            listOf(R.string.rep_col_task, R.string.rep_col_due, R.string.rep_col_done, R.string.rep_col_on_time)
                .forEachIndexed { i, r -> c.drawText(getString(r), cols[i], y, head) }
            y += 6; c.drawLine(margin, y, w - margin, y, line); y += 14
            chunks.getOrNull(pi).orEmpty().forEach { d ->
                val onTime = isOnTime(d.dueAt, d.doneAt)
                c.drawText(fit(d.title, body, cols[1] - cols[0] - 8), cols[0], y, body)
                c.drawText(fit(dt.format(Date(d.dueAt)), body, cols[2] - cols[1] - 6), cols[1], y, body)
                c.drawText(fit(dt.format(Date(d.doneAt)), body, cols[3] - cols[2] - 6), cols[2], y, body)
                c.drawText(getString(if (onTime) R.string.rep_yes else R.string.rep_no), cols[3], y, if (onTime) body else late)
                if (d.note.isNotBlank()) { y += 12; c.drawText(fit("📝 " + d.note, sub, w - 2 * margin), cols[0] + 8, y, sub) }
                y += 5; c.drawLine(margin, y, w - margin, y, line); y += 13
            }
            c.drawText(getString(R.string.rep_page, pi + 1, pages), w - margin - 50, h - 24f, sub)
            pdf.finishPage(page)
        }
        val dir = File(cacheDir, "reports").apply { mkdirs() }
        val file = File(dir, "OfficeToDo-${DateTimeFormatter.ofPattern("MMM-yyyy").format(month)}.pdf")
        try { file.outputStream().use { pdf.writeTo(it) } } finally { pdf.close() }
        return file
    }

    private fun csvFile(done: List<TaskDb.Done>): File {
        val dt = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
        fun q(s: String) = "\"" + CsvImport.noFormula(s).replace("\"", "\"\"") + "\""
        val isOnTime = AlarmPrefs.onTimeRule(this)
        val csv = buildString {
            append("Task,Due,Completed,On time,Note\r\n")
            done.forEach {
                append(listOf(
                    q(it.title), q(dt.format(Date(it.dueAt))), q(dt.format(Date(it.doneAt))),
                    if (isOnTime(it.dueAt, it.doneAt)) "Yes" else "No",
                    q(it.note),
                ).joinToString(",")).append("\r\n")
            }
        }
        val dir = File(cacheDir, "reports").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val file = File(dir, "OfficeToDo-${DateTimeFormatter.ofPattern("MMM-yyyy").format(month)}.csv")
        file.writeText("\uFEFF" + csv) // BOM so Excel shows ₹ and other symbols correctly
        return file
    }

    override fun onSupportNavigateUp(): Boolean { finish(); return true }
}
