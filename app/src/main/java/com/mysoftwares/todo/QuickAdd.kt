package com.mysoftwares.todo

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.Month

/**
 * Natural-language quick add: "GST filing 20th 11am monthly", "call bank tomorrow 5pm !!!",
 * "pay rent every 15 days". Finds date, time, repeat and priority; the rest is the title.
 * Plain Kotlin so it can be unit-tested.
 */
object QuickAdd {
    data class Draft(
        val title: String,
        val whenAt: LocalDateTime?,
        val repeat: Repeat = Repeat.NONE,
        /** Number for "every N days / weeks". */
        val param: Int = 0,
        val priority: Priority = Priority.NONE,
        /** A date or time was found in the text. */
        val hasWhen: Boolean = false,
    )

    private val MONTHS = mapOf(
        "jan" to 1, "january" to 1, "feb" to 2, "february" to 2, "mar" to 3, "march" to 3, "apr" to 4, "april" to 4,
        "may" to 5, "jun" to 6, "june" to 6, "jul" to 7, "july" to 7, "aug" to 8, "august" to 8,
        "sep" to 9, "sept" to 9, "september" to 9, "oct" to 10, "october" to 10, "nov" to 11, "november" to 11,
        "dec" to 12, "december" to 12,
    )
    private val DAYS = mapOf(
        "mon" to DayOfWeek.MONDAY, "monday" to DayOfWeek.MONDAY, "tue" to DayOfWeek.TUESDAY, "tues" to DayOfWeek.TUESDAY,
        "tuesday" to DayOfWeek.TUESDAY, "wed" to DayOfWeek.WEDNESDAY, "wednesday" to DayOfWeek.WEDNESDAY,
        "thu" to DayOfWeek.THURSDAY, "thur" to DayOfWeek.THURSDAY, "thurs" to DayOfWeek.THURSDAY, "thursday" to DayOfWeek.THURSDAY,
        "fri" to DayOfWeek.FRIDAY, "friday" to DayOfWeek.FRIDAY, "sat" to DayOfWeek.SATURDAY, "saturday" to DayOfWeek.SATURDAY,
        "sun" to DayOfWeek.SUNDAY, "sunday" to DayOfWeek.SUNDAY,
    )

    fun parse(input: String, now: LocalDateTime = LocalDateTime.now()): Draft {
        var text = " " + input.trim() + " "
        // Removes the first match that [ok] accepts (so "5 apples" is not taken for a date).
        fun take(regex: Regex, ok: (MatchResult) -> Boolean = { true }): MatchResult? =
            regex.findAll(text).firstOrNull(ok)?.also { text = text.removeRange(it.range) }
        val opt = setOf(RegexOption.IGNORE_CASE)

        // ---- priority ----
        var priority = Priority.NONE
        take(Regex("""\s!!!(?=\s)""", opt))?.let { priority = Priority.HIGH }
        if (priority == Priority.NONE) take(Regex("""\s!!(?=\s)""", opt))?.let { priority = Priority.MEDIUM }
        if (priority == Priority.NONE) take(Regex("""\s(?:high priority|urgent)(?=\s)""", opt))?.let { priority = Priority.HIGH }

        // ---- repeat ----
        var repeat = Repeat.NONE
        var param = 0
        take(Regex("""\severy\s+(\d{1,3})\s+(day|days|week|weeks)(?=\s)""", opt))?.let {
            param = it.groupValues[1].toInt().coerceAtLeast(1)
            repeat = if (it.groupValues[2].lowercase().startsWith("day")) Repeat.EVERY_N_DAYS else Repeat.EVERY_N_WEEKS
            if (param == 1) repeat = if (repeat == Repeat.EVERY_N_DAYS) Repeat.DAILY else Repeat.WEEKLY
        }
        if (repeat == Repeat.NONE) {
            val patterns = listOf(
                Regex("""\s(?:every\s*day|daily)(?=\s)""", opt) to Repeat.DAILY,
                Regex("""\s(?:every\s*week|weekly)(?=\s)""", opt) to Repeat.WEEKLY,
                Regex("""\s(?:month[\s-]?end)(?=\s)""", opt) to Repeat.MONTH_END,
                Regex("""\s(?:every\s*month|monthly)(?=\s)""", opt) to Repeat.MONTHLY,
                Regex("""\s(?:quarter[\s-]?end)(?=\s)""", opt) to Repeat.QUARTER_END,
                Regex("""\s(?:every\s*quarter|quarterly)(?=\s)""", opt) to Repeat.QUARTERLY,
                Regex("""\s(?:every\s*year|yearly|annually|annual)(?=\s)""", opt) to Repeat.YEARLY,
            )
            for ((re, r) in patterns) { if (take(re) != null) { repeat = r; break } }
        }

        // ---- time ----
        var time: LocalTime? = null
        // Something that only looks like a time or a date ("45pm", "31 Feb") stays in the title.
        take(Regex("""\s(?:at\s+)?(\d{1,2})(?::(\d{2}))?\s*(am|pm)(?=\s|$)""", opt),
            { it.groupValues[1].toInt() in 1..12 && it.groupValues[2].ifEmpty { "0" }.toInt() in 0..59 })?.let {
            val pm = it.groupValues[3].lowercase() == "pm"
            time = LocalTime.of(it.groupValues[1].toInt() % 12 + if (pm) 12 else 0, it.groupValues[2].ifEmpty { "0" }.toInt())
        }
        if (time == null) take(Regex("""\s(?:at\s+)?([01]?\d|2[0-3]):([0-5]\d)(?=\s)""", opt))?.let {
            time = LocalTime.of(it.groupValues[1].toInt(), it.groupValues[2].toInt())
        }

        // ---- date ----
        val today = now.toLocalDate()
        var date: LocalDate? = null
        /** The date with this day and month (and year, or else the coming one), or null when there is no such date. */
        fun dated(day: Int, month: Int, year: Int?): LocalDate? = runCatching {
            val d = LocalDate.of(year ?: today.year, Month.of(month), day)
            if (year == null && d.isBefore(today)) d.plusYears(1) else d
        }.getOrNull()
        fun slashDate(m: MatchResult) = dated(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
        fun dayMonth(m: MatchResult) = MONTHS[m.groupValues[2].lowercase()]?.let { dated(m.groupValues[1].toInt(), it, m.groupValues[3].toIntOrNull()) }
        fun monthDay(m: MatchResult) = MONTHS[m.groupValues[1].lowercase()]?.let { dated(m.groupValues[2].toInt(), it, null) }
        fun nextDayOfMonth(day: Int, from: LocalDate = today): LocalDate? {
            var d = from
            repeat(14) {
                val len = d.lengthOfMonth()
                val candidate = d.withDayOfMonth(minOf(day, len))
                if (day <= len && !candidate.isBefore(from)) return candidate
                d = d.withDayOfMonth(1).plusMonths(1)
            }
            return null
        }
        take(Regex("""\s(?:on\s+)?(today|tonight)(?=\s)""", opt))?.let {
            date = today
            if (time == null) { // no time given: later today, never a time that has already passed
                val usual = LocalTime.of(if (it.groupValues[1].equals("tonight", true)) 20 else 10, 0)
                val soon = now.plusHours(1).withMinute(0).withSecond(0).withNano(0)
                time = if (usual.isAfter(now.toLocalTime())) usual
                else if (soon.toLocalDate() == today && soon.isAfter(now)) soon.toLocalTime() else LocalTime.of(23, 55)
            }
        }
        if (date == null) take(Regex("""\s(?:on\s+)?(tomorrow|tmrw|tmr)(?=\s)""", opt))?.let { date = today.plusDays(1) }
        if (date == null) take(Regex("""\s(?:on\s+)?(\d{1,2})[/-](\d{1,2})[/-](\d{4})(?=\s)""", opt), { slashDate(it) != null })
            ?.let { date = slashDate(it) }
        if (date == null) take(Regex("""\s(?:on\s+)?(\d{1,2})(?:st|nd|rd|th)?\s+([A-Za-z]{3,9})(?:\s+(\d{4}))?(?=\s)""", opt),
            { dayMonth(it) != null })?.let { date = dayMonth(it) }
        if (date == null) take(Regex("""\s(?:on\s+)?([A-Za-z]{3,9})\s+(\d{1,2})(?:st|nd|rd|th)?(?=\s)""", opt),
            { monthDay(it) != null })?.let { date = monthDay(it) }
        if (date == null) take(Regex("""\s(?:on\s+|by\s+)?(?:the\s+)?(\d{1,2})(?:st|nd|rd|th)(?=\s)""", opt),
            { it.groupValues[1].toInt() in 1..31 })?.let {
            val day = it.groupValues[1].toInt()
            date = nextDayOfMonth(day)
            // "5th 9am" typed on the 5th after 9 AM means the 5th of next month.
            if (date == today && !LocalDateTime.of(today, time ?: LocalTime.of(10, 0)).isAfter(now)) date = nextDayOfMonth(day, today.plusDays(1))
        }
        if (date == null) take(Regex("""\s(?:on\s+|next\s+)?(monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tues|tue|wed|thurs|thur|thu|fri|sat|sun)(?=\s)""", opt))?.let {
            val dow = DAYS[it.groupValues[1].lowercase()]
            if (dow != null) {
                var d = today
                do { d = d.plusDays(1) } while (d.dayOfWeek != dow)
                date = d
            }
        }

        // ---- when ----
        val hasWhen = date != null || time != null
        var whenAt: LocalDateTime? = null
        if (hasWhen) {
            val t = time ?: LocalTime.of(10, 0)
            val d = date ?: (if (LocalDateTime.of(today, t).isAfter(now)) today else today.plusDays(1))
            whenAt = LocalDateTime.of(d, t)
        }

        // ---- title ----
        val title = text.replace(Regex("""\s+"""), " ").trim()
            .replace(Regex("""^(?:to|on|at|by|due)\s+""", opt), "")
            .replace(Regex("""\s+(?:on|at|by|due|every|to)$""", opt), "")
            .trim()
        return Draft(title.ifBlank { input.trim() }, whenAt, repeat, param, priority, hasWhen)
    }
}
