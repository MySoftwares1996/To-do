package com.mysoftwares.todo

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Bulk import of tasks from a CSV file (Excel / Sheets → Save as CSV).
 * Columns (first row = headers, any order, only Title and Date are required):
 *   Title, Date, Time, Repeat, Priority, Notes
 * Date: 2026-12-31, 31-12-2026, 31/12/2026, 31/12/26 or 31 Dec 2026. Time: 17:30 or 5:30 PM (default 10:00).
 * Repeat: Daily, Weekly, Monthly, Month-end, Quarterly, Quarter-end, Yearly (empty = one time).
 * Priority: High, Medium, Low (empty = none).
 */
object CsvImport {
    /** Example file with dates in the coming month, so it is never full of past dates. */
    fun sample(today: LocalDate = LocalDate.now()): String {
        val next = today.plusMonths(1)
        val fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd")
        return "Title,Date,Time,Repeat,Priority,Notes\r\n" +
            "GST return filing,${fmt.format(next.withDayOfMonth(minOf(20, next.lengthOfMonth())))},11:00,Monthly,High,GSTR-3B\r\n" +
            "Salary sheet to accounts,${fmt.format(next.withDayOfMonth(next.lengthOfMonth()))},17:00,Month-end,Medium,\r\n" +
            "Insurance premium,${DateTimeFormatter.ofPattern("dd/MM/yyyy").format(today.plusMonths(2).withDayOfMonth(15))},10:00 AM,Yearly,,Policy no. in notes\r\n"
    }

    /** For files we write: a sheet must show a title such as "=1+1" (perhaps from a shared task) as text, never run it. */
    fun noFormula(s: String) = if (s.isNotEmpty() && s[0] in "=+-@\t\r" && s.toDoubleOrNull() == null) "'$s" else s

    class Result(val tasks: List<Task>, val skipped: List<String>)

    /** Splits CSV text into rows of cells ("" quotes, commas and line breaks inside quotes; ; also accepted). An empty line is an empty row. */
    fun rows(text: String): List<List<String>> {
        val t = text.removePrefix("\uFEFF")
        val delimiter = if (t.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().let { it.count { c -> c == ';' } > it.count { c -> c == ',' } }) ';' else ','
        val out = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val cell = StringBuilder()
        var inQuotes = false
        var i = 0
        fun endCell() { row += cell.toString().trim(); cell.clear() }
        fun endRow() { endCell(); out += if (row.any { it.isNotEmpty() }) row else emptyList(); row = mutableListOf() }
        while (i < t.length) {
            val c = t[i]
            when {
                inQuotes && c == '"' && i + 1 < t.length && t[i + 1] == '"' -> { cell.append('"'); i++ }
                c == '"' && (inQuotes || cell.isBlank()) -> inQuotes = !inQuotes // a lone " inside a text (5" pipe) is just a character
                !inQuotes && c == delimiter -> endCell()
                !inQuotes && (c == '\n' || c == '\r') -> { if (c == '\r' && i + 1 < t.length && t[i + 1] == '\n') i++; endRow() }
                else -> cell.append(c)
            }
            i++
        }
        if (cell.isNotEmpty() || row.isNotEmpty()) endRow()
        return out
    }

    /** Strict: 31-02-2026 is reported as wrong, never turned into another date without telling. */
    private val DATE_FORMATS = listOf(
        "uuuu-M-d", "d-M-uuuu", "d/M/uuuu", "d.M.uuuu", "d MMM uuuu", "d-MMM-uuuu", "uuuu/M/d",
        "d-M-uu", "d/M/uu", "d.M.uu", "d MMM uu", "d-MMM-uu",
    ).map(::format)
    private val TIME_FORMATS = listOf("H:mm", "h:mm a", "h a", "H.mm", "H:mm:ss", "h:mm:ss a").map(::format)

    private fun format(pattern: String) = java.time.format.DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern(pattern)
        .toFormatter(Locale.ENGLISH).withResolverStyle(java.time.format.ResolverStyle.STRICT)

    /** The format that fitted last is tried first: a sheet mostly uses one format for every row. */
    private class Reader<T : Any>(private val formats: List<DateTimeFormatter>, private val read: (String, DateTimeFormatter) -> T) {
        @Volatile private var last = formats.first()
        private fun tryOne(v: String, f: DateTimeFormatter): T? = runCatching { read(v, f) }.getOrNull()
        fun parse(v: String): T? = if (v.isEmpty()) null else tryOne(v, last)
            ?: formats.firstNotNullOfOrNull { f -> tryOne(v, f)?.also { last = f } }
    }
    private val dates = Reader(DATE_FORMATS) { v, f -> LocalDate.parse(v, f) }
    private val times = Reader(TIME_FORMATS) { v, f -> LocalTime.parse(v, f) }
    private val SPACES = Regex("\\s+")

    fun parseDate(s: String): LocalDate? = dates.parse(s.trim())

    fun parseTime(s: String): LocalTime? =
        times.parse(s.trim().uppercase().replace("AM", " AM").replace("PM", " PM").replace(SPACES, " ").trim())

    fun parseRepeat(s: String): Repeat? = when (s.trim().lowercase().replace(Regex("[ _]"), "-")) {
        "", "none", "never", "once", "one-time" -> Repeat.NONE
        "daily", "every-day" -> Repeat.DAILY
        "weekly" -> Repeat.WEEKLY
        "monthly" -> Repeat.MONTHLY
        "month-end", "monthend" -> Repeat.MONTH_END
        "quarterly" -> Repeat.QUARTERLY
        "quarter-end", "quarterend" -> Repeat.QUARTER_END
        "yearly", "annual", "annually" -> Repeat.YEARLY
        else -> null
    }

    fun parsePriority(s: String): Priority? = when (s.trim().lowercase()) {
        "", "none" -> Priority.NONE
        "high", "!!!" -> Priority.HIGH
        "medium", "med", "!!" -> Priority.MEDIUM
        "low", "!" -> Priority.LOW
        else -> null
    }

    /** Parses the file. Rows that cannot be read are listed in [Result.skipped] ("row 4: date not understood"). */
    fun parse(text: String, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): Result {
        val data = rows(text)
        val first = data.indexOfFirst { it.isNotEmpty() }
        if (first < 0) return Result(emptyList(), emptyList())
        val header = data[first].map { it.lowercase().trim() }
        fun col(vararg names: String) = header.indexOfFirst { it in names }
        val cTitle = col("title", "task", "name", "task name")
        val cDate = col("date", "due", "due date")
        val cTime = col("time", "due time")
        val cRepeat = col("repeat", "frequency", "recurrence")
        val cPri = col("priority")
        val cNotes = col("notes", "note", "remarks", "description")
        if (cTitle < 0 || cDate < 0) return Result(emptyList(), listOf("The first row needs the headers Title and Date"))

        val tasks = mutableListOf<Task>()
        val skipped = mutableListOf<String>()
        data.drop(first + 1).forEachIndexed { idx, r ->
            val n = first + idx + 2 // row number in the sheet
            fun cell(c: Int) = r.getOrNull(c).orEmpty()
            val title = cell(cTitle)
            if (title.isBlank()) return@forEachIndexed
            val date = parseDate(cell(cDate)) ?: run { skipped += "Row $n ($title): date not understood"; return@forEachIndexed }
            val timeText = if (cTime >= 0) cell(cTime) else ""
            val time = if (timeText.isBlank()) LocalTime.of(10, 0) else parseTime(timeText)
                ?: run { skipped += "Row $n ($title): time not understood"; return@forEachIndexed }
            val repeat = if (cRepeat >= 0) parseRepeat(cell(cRepeat)) else Repeat.NONE
            repeat ?: run { skipped += "Row $n ($title): repeat not understood"; return@forEachIndexed }
            val priority = if (cPri >= 0) parsePriority(cell(cPri)) else Priority.NONE
            priority ?: run { skipped += "Row $n ($title): priority not understood"; return@forEachIndexed }

            val start = LocalDateTime.of(date, time).atZone(zone).toInstant().toEpochMilli()
            val workday = if (repeat == Repeat.DAILY) WorkdayRule.SKIP else WorkdayRule.SAME_DAY
            val due = if (repeat == Repeat.NONE || start > now) start
            else Recurrence.nextAfter(start, repeat, now, workday, 0, keepThisPeriod = true) ?: start
            tasks += Task(
                title = title, notes = if (cNotes >= 0) cell(cNotes) else "",
                startAt = start, dueAt = due, repeat = repeat, workday = workday,
                priority = priority, important = priority == Priority.HIGH,
                // a date already in the past is shown as overdue without ringing at once
                rangFor = if (due <= now) due else 0,
            )
        }
        return Result(tasks, skipped)
    }
}
