package com.mysoftwares.todo

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters

enum class Repeat(private val labelRes: Int) {
    NONE(R.string.rep_none),
    DAILY(R.string.rep_daily),
    WEEKLY(R.string.rep_weekly),
    EVERY_N_DAYS(R.string.rep_every_n_days),
    EVERY_N_WEEKS(R.string.rep_every_n_weeks),
    MONTHLY(R.string.rep_monthly),
    MONTH_END(R.string.rep_month_end),
    MONTH_WORKDAY(R.string.rep_month_workday),
    QUARTERLY(R.string.rep_quarterly),
    QUARTER_END(R.string.rep_quarter_end),
    YEARLY(R.string.rep_yearly);

    val label: String get() = Res.s(labelRes)
}

/** What to do when a repeating task falls on a weekly off day. */
enum class WorkdayRule(private val labelRes: Int, private val shortRes: Int) {
    SAME_DAY(R.string.wd_same, R.string.wd_same_short),
    PREVIOUS(R.string.wd_prev, R.string.wd_prev_short),
    NEXT(R.string.wd_next, R.string.wd_next_short),
    /** Daily tasks: no task on weekly offs, holidays and leave days. */
    SKIP(R.string.wd_skip, R.string.wd_skip_short);

    companion object {
        /** Choices shown for a repeat type: daily skips or not; others move to a working day. */
        fun choicesFor(repeat: Repeat): List<WorkdayRule> =
            if (repeat == Repeat.DAILY) listOf(SKIP, SAME_DAY) else listOf(SAME_DAY, PREVIOUS, NEXT)

        /** Label in the picker/row: for daily, SAME_DAY reads "Every day". */
        fun labelFor(rule: WorkdayRule, repeat: Repeat, short: Boolean): String =
            if (repeat == Repeat.DAILY && rule == SAME_DAY) Res.s(if (short) R.string.wd_every_short else R.string.wd_every)
            else if (short) rule.short else rule.label
    }

    val label: String get() = Res.s(labelRes)
    val short: String get() = Res.s(shortRes)
}

/** Task priority, shown as ! / !! / !!! and used to sort the list. */
enum class Priority(private val labelRes: Int, val marks: String) {
    NONE(R.string.pri_none, ""), LOW(R.string.pri_low, "!"),
    MEDIUM(R.string.pri_medium, "!!"), HIGH(R.string.pri_high, "!!!");

    val label: String get() = Res.s(labelRes)
}

/** How the task reminds at its due time. */
enum class RemindType(private val labelRes: Int) {
    ALARM(R.string.rt_alarm), NOTIFICATION(R.string.rt_notification);

    val label: String get() = Res.s(labelRes)
}

/** Month-end and quarter-end tasks are set as "last day minus N" instead of a date. */
fun Repeat.usesEndOffset() = this == Repeat.MONTH_END || this == Repeat.QUARTER_END

/**
 * Repeats with a number stored in Task.endOffset: last day −N, every N days / weeks,
 * Nth working day of the month.
 */
fun Repeat.usesParam() = usesEndOffset() || this == Repeat.EVERY_N_DAYS || this == Repeat.EVERY_N_WEEKS || this == Repeat.MONTH_WORKDAY

/** The date is not picked but follows from the rule (last day −N, Nth working day). */
fun Repeat.dateFromRule() = usesEndOffset() || this == Repeat.MONTH_WORKDAY

/** The working-day rule applies to repeating tasks (not to "Nth working day", which is always one). */
fun Repeat.usesWorkdayRule() = this != Repeat.NONE && this != Repeat.MONTH_WORKDAY

/** "1st", "2nd", "3rd", "4th"… */
fun ordinal(n: Int): String = n.toString() + when {
    n % 100 in 11..13 -> "th"
    n % 10 == 1 -> "st"
    n % 10 == 2 -> "nd"
    n % 10 == 3 -> "rd"
    else -> "th"
}

/** Text for a repeat with its number: "Every 15 days", "3rd working day", "Month-end −2". */
fun repeatText(repeat: Repeat, param: Int): String = when (repeat) {
    Repeat.EVERY_N_DAYS -> Res.f(R.string.rep_every_n_days_fmt, param.coerceAtLeast(1))
    Repeat.EVERY_N_WEEKS -> Res.f(R.string.rep_every_n_weeks_fmt, param.coerceAtLeast(1))
    Repeat.MONTH_WORKDAY -> Res.f(R.string.rep_month_workday_fmt, ordinal(param.coerceAtLeast(1)))
    else -> repeat.label + if (repeat.usesEndOffset() && param > 0) " −$param" else ""
}

/** Options for "remind me before the due time" (in minutes). */
val ADVANCE_OPTIONS: List<Pair<Int, String>>
    get() = listOf(
        0 to Res.s(R.string.adv_none),
        15 to Res.s(R.string.adv_15m),
        60 to Res.s(R.string.adv_1h),
        24 * 60 to Res.s(R.string.adv_1d),
        2 * 24 * 60 to Res.s(R.string.adv_2d),
        3 * 24 * 60 to Res.s(R.string.adv_3d),
        7 * 24 * 60 to Res.s(R.string.adv_1w),
    )

/** One step of a task's checklist. */
data class CheckItem(val text: String, val done: Boolean = false, val minutes: Int = -1, val at: Long = -1L,
    /** The time the user set, when [at] was moved by a snooze (-1 = not moved). Repeats go back to it. */
    val base: Long = -1L,
) {
    /** Date and time of this step, or just a time of day (older steps), or "" when it has none. */
    fun timeText(): String {
        val zone = java.time.ZoneId.systemDefault()
        val timeFmt = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT)
        if (at >= 0) {
            val d = java.time.Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
            val today = java.time.LocalDate.now()
            val day = when (d) {
                today -> Res.s(R.string.resched_today)
                today.plusDays(1) -> Res.s(R.string.resched_tomorrow)
                else -> java.time.format.DateTimeFormatter.ofPattern(if (d.year == today.year) "d MMM" else "d MMM yy", java.util.Locale.getDefault()).format(d)
            }
            return day + " " + timeFmt.format(java.util.Date(at))
        }
        if (minutes < 0) return ""
        return timeFmt.format(java.util.Date(
            java.time.LocalDate.now().atTime(minutes / 60, minutes % 60).atZone(zone).toInstant().toEpochMilli()))
    }

    /** True if this step has a date or time. */
    val hasTime: Boolean get() = at >= 0 || minutes >= 0

    /** The task went to another of its dates, [shiftMs] away: this step's date moves with it (from the time the user set). */
    fun shifted(shiftMs: Long) = copy(at = if (at >= 0) (if (base >= 0) base else at) + shiftMs else -1L, base = -1L)

    /** Fresh copy for the next date of a repeating task: unticked, and its date moved by [shiftMs] like the task's. */
    fun nextRound(shiftMs: Long) = shifted(shiftMs).copy(done = false)

    /**
     * Only the task was put on another time, [shiftMs] away ("Move all to today", "Change time"): this step still rings
     * when it was going to, but the next date is counted from where it belongs now.
     */
    fun dueMoved(shiftMs: Long) = if (at < 0) this else copy(base = (if (base >= 0) base else at) + shiftMs)

    /** Rings at [time] this once; the next date keeps the original time. */
    fun movedTo(time: Long) = copy(at = time, minutes = -1, base = if (base >= 0) base else at)
}

/** List of texts ⇄ JSON text (labels, attachment file names). */
object StrList {
    fun toJson(items: List<String>): String = if (items.isEmpty()) "" else org.json.JSONArray(items).toString()
    fun fromJson(text: String?): List<String> {
        if (text.isNullOrBlank()) return emptyList()
        return runCatching { org.json.JSONArray(text).let { a -> (0 until a.length()).map { a.getString(it) } } }.getOrDefault(emptyList())
    }
}

/** Checklist ⇄ JSON text (stored in the database and in backups). */
object Checklist {
    fun toJson(items: List<CheckItem>): String = org.json.JSONArray().apply {
        items.forEach { put(org.json.JSONObject().put("t", it.text).put("d", it.done).apply { if (it.minutes >= 0) put("m", it.minutes); if (it.at >= 0) put("a", it.at); if (it.base >= 0) put("b", it.base) }) }
    }.toString()

    fun fromJson(text: String?): List<CheckItem> {
        if (text.isNullOrBlank()) return emptyList()
        return runCatching {
            val a = org.json.JSONArray(text)
            (0 until a.length()).map { a.getJSONObject(it).let { o -> CheckItem(o.optString("t"), o.optBoolean("d"), o.optInt("m", -1), o.optLong("a", -1L), o.optLong("b", -1L)) } }
        }.getOrDefault(emptyList())
    }
}

data class Task(
    val id: Long = 0,
    val title: String,
    val notes: String = "",
    /** First occurrence chosen by the user. Repeats are counted from here so dates never drift. */
    val startAt: Long,
    /** The current (next pending) occurrence. */
    val dueAt: Long,
    val repeat: Repeat = Repeat.NONE,
    val important: Boolean = true,
    /** Early reminders, in minutes before the due time (e.g. 1440 = 1 day). */
    val advances: List<Int> = emptyList(),
    val done: Boolean = false,
    /** If > 0 the user snoozed: ring at this time instead of dueAt. */
    val snoozeUntil: Long = 0,
    /** The alarm time that has already rung, so it is not rung twice. */
    val rangFor: Long = 0,
    /** Time of the last early reminder already shown for the current occurrence (0 = none yet). */
    val advanceShownFor: Long = 0,
    /** Move occurrences that fall on a weekly off day (repeating tasks except Daily). */
    val workday: WorkdayRule = WorkdayRule.SAME_DAY,
    /** Ring a full alarm, or only show a notification. */
    val remindType: RemindType = RemindType.ALARM,
    val priority: Priority = Priority.NONE,
    /** Month-end / quarter-end: ring this many days before the last day (0 = last day). */
    val endOffset: Int = 0,
    /** True when snoozeUntil was set automatically (important task repeating until Done), not by the user. */
    val autoRepeat: Boolean = false,
    /** Steps to tick off; unticked again when a repeating task moves to its next date. */
    val checklist: List<CheckItem> = emptyList(),
    /** Repeating task paused until this time (0 = not paused); the next date is after it. */
    val pausedUntil: Long = 0,
    /** How many times the user snoozed this occurrence (after 3 the alarm offers to move it to another day). */
    val snoozeCount: Int = 0,
    /** Colour labels, e.g. "HDFC", "GST". */
    val labels: List<String> = emptyList(),
    /** Attached files (names inside the app's attachments folder). */
    val attachments: List<String> = emptyList(),
) {
    val repeatText: String get() = repeatText(repeat, endOffset)
    fun isPaused(now: Long = System.currentTimeMillis()) = pausedUntil > now

    /** When the main alarm should ring. */
    val alarmAt: Long get() = if (snoozeUntil > 0) snoozeUntil else dueAt

    /** Early-reminder times of this occurrence that were not shown yet. */
    private fun pendingAdvances(): List<Long> =
        if (done) emptyList() else advances.filter { it > 0 }
            .map { dueAt - it * 60_000L }
            .filter { it > advanceShownFor && it < dueAt }

    /** The next early reminder still to show for this occurrence, or null. */
    val advanceAt: Long? get() = pendingAdvances().minOrNull()

    /**
     * The next early reminder to arm after [now]. Reminders whose time already passed
     * (e.g. "1 week before" on a task created 2 days before) are skipped, so the later
     * ones ("1 day before") still ring.
     */
    fun nextAdvanceAfter(now: Long): Long? = pendingAdvances().filter { it > now }.minOrNull()

    /** The early reminder that is due at [now] (the latest one not after now + 1 min), or null. */
    fun dueAdvance(now: Long): Long? = pendingAdvances().filter { it <= now + 60_000 }.maxOrNull()
}

object Recurrence {
    /** Occurrence number [k] (0 = start) of a repeating task, before working-day adjustment. */
    fun occurrence(start: Long, repeat: Repeat, k: Long, endOffset: Int = 0): Long {
        val s = ZonedDateTime.ofInstant(Instant.ofEpochMilli(start), ZoneId.systemDefault())
        val z = when (repeat) {
            Repeat.NONE -> s
            Repeat.DAILY -> s.plusDays(k)
            Repeat.WEEKLY -> s.plusWeeks(k)
            Repeat.EVERY_N_DAYS -> s.plusDays(k * endOffset.coerceAtLeast(1))
            Repeat.EVERY_N_WEEKS -> s.plusWeeks(k * endOffset.coerceAtLeast(1))
            Repeat.MONTH_WORKDAY -> { // Nth working day of the month (weekly offs, holidays and leave skipped)
                var d = s.plusMonths(k).withDayOfMonth(1)
                val month = d.month
                var n = 0
                while (true) {
                    if (WorkDays.isWorkingDay(d.toLocalDate())) n++
                    if (n >= endOffset.coerceAtLeast(1)) break
                    val next = d.plusDays(1)
                    if (next.month != month) break // fewer working days than N: last day of the month
                    d = next
                }
                d
            }
            Repeat.MONTHLY -> s.plusMonths(k) // clamps 31st -> 30th/28th without drifting
            Repeat.MONTH_END -> s.plusMonths(k).with(TemporalAdjusters.lastDayOfMonth()).minusDays(endOffset.toLong())
            Repeat.QUARTERLY -> s.plusMonths(3 * k) // same date every 3 months, clamped like monthly
            Repeat.QUARTER_END -> { // last day of Mar / Jun / Sep / Dec
                val first = s.plusMonths(((3 - s.monthValue % 3) % 3).toLong()) // move to the quarter's last month
                first.plusMonths(3 * k).with(TemporalAdjusters.lastDayOfMonth()).minusDays(endOffset.toLong())
            }
            Repeat.YEARLY -> s.plusYears(k)
        }
        return z.toInstant().toEpochMilli()
    }

    /** Moves [ms] off a weekly off day according to [rule] (keeps the time of day). */
    fun adjust(ms: Long, repeat: Repeat, rule: WorkdayRule): Long {
        // Daily tasks are never moved (they skip off days instead, with SKIP).
        if (!repeat.usesWorkdayRule() || repeat == Repeat.DAILY || rule == WorkdayRule.SAME_DAY || rule == WorkdayRule.SKIP) return ms
        var z = ZonedDateTime.ofInstant(Instant.ofEpochMilli(ms), ZoneId.systemDefault())
        var guard = 0
        while (!WorkDays.isWorkingDay(z.toLocalDate()) && guard++ < MAX_SHIFT_DAYS) {
            z = if (rule == WorkdayRule.PREVIOUS) z.minusDays(1) else z.plusDays(1)
        }
        return z.toInstant().toEpochMilli()
    }

    /** The furthest a date is moved to find a working day (long leave plus holidays). */
    private const val MAX_SHIFT_DAYS = 60

    /**
     * An occurrence number that is safely before [after], so a task that started years ago is not counted
     * day by day from its first date. Dates up to [MAX_SHIFT_DAYS] earlier are still looked at, because the
     * working-day rule may move them past [after].
     */
    private fun firstToCheck(start: Long, repeat: Repeat, after: Long, param: Int): Long {
        val zone = ZoneId.systemDefault()
        val s = ZonedDateTime.ofInstant(Instant.ofEpochMilli(start), zone).toLocalDate()
        val to = ZonedDateTime.ofInstant(Instant.ofEpochMilli(after), zone).toLocalDate().minusDays(MAX_SHIFT_DAYS + 3L)
        if (!to.isAfter(s)) return 0
        val n = param.coerceAtLeast(1).toLong()
        val days = java.time.temporal.ChronoUnit.DAYS.between(s, to)
        val months = java.time.temporal.ChronoUnit.MONTHS.between(s, to)
        return (when (repeat) {
            Repeat.NONE -> 0
            Repeat.DAILY -> days
            Repeat.WEEKLY -> days / 7
            Repeat.EVERY_N_DAYS -> days / n
            Repeat.EVERY_N_WEEKS -> days / (7 * n)
            Repeat.MONTHLY, Repeat.MONTH_END, Repeat.MONTH_WORKDAY -> months - 1
            Repeat.QUARTERLY, Repeat.QUARTER_END -> months / 3 - 1
            Repeat.YEARLY -> months / 12 - 1
        } - 1).coerceAtLeast(0)
    }

    /**
     * First (adjusted) occurrence strictly after [after]. Null for one-time tasks.
     * [keepThisPeriod]: used when a task is saved. If "Previous working day" moved this
     * period's date into the past (e.g. Sun 29 → Sat 28 9:00 and it is already 9:15), ring on
     * the real date instead of skipping the whole month.
     */
    fun nextAfter(
        start: Long, repeat: Repeat, after: Long, rule: WorkdayRule = WorkdayRule.SAME_DAY, endOffset: Int = 0,
        keepThisPeriod: Boolean = false,
    ): Long? {
        if (repeat == Repeat.NONE) return null
        var k = firstToCheck(start, repeat, after, endOffset)
        var skipped = 0
        while (true) {
            val nominal = occurrence(start, repeat, k, endOffset)
            // "Working days only" (daily tasks only): skip weekly offs, holidays and leave entirely.
            if (repeat == Repeat.DAILY && rule == WorkdayRule.SKIP && !WorkDays.isWorkingDay(
                    Instant.ofEpochMilli(nominal).atZone(ZoneId.systemDefault()).toLocalDate()) && skipped++ < 100_000
            ) { k++; continue }
            val t = adjust(nominal, repeat, rule)
            if (t > after) return t
            if (keepThisPeriod && rule == WorkdayRule.PREVIOUS && nominal > after) return nominal
            k++
        }
    }
}
