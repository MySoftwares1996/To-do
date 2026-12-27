package com.mysoftwares.todo

import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.NumberPicker
import android.widget.ScrollView
import android.widget.TextClock
import android.widget.TextView
import java.text.DateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale

/**
 * The alarm: the sky is the working day. Slide the sun to the time it should ring again, or tap a ready time, or Done.
 * A repeating task also has "Finish for good".
 *
 * The same view is used on top of other apps ([AlarmOverlay]) and over the lock screen ([AlarmActivity]).
 */
object AlarmScreen {
    /** What the hosting screen (overlay window or lock-screen activity) does for the alarm view. */
    interface Host {
        /** Saves a change off the main thread, then moves on (closes, or shows the next ringing task). */
        fun act(work: () -> Unit)
        /** Draw the view again (a step was ticked, the list was expanded...). */
        fun rebuild()
        /** "Open the app". */
        fun openApp()
    }

    /** The task whose long checklist was opened fully. */
    private var expandedFor = -1L
    /** Where the sun was put for which task, so a redraw (a step ticked, another alarm joined) does not move it back. */
    private var sunFor = -1L
    private var sunAt: LocalDateTime? = null

    private const val WHITE = "#FFFFFF"
    private const val SOFT = "#C7FFFFFF"
    private const val GREEN = "#34D27B"
    private const val ON_GREEN = "#04210F"
    private const val GLASS = "#26FFFFFF"
    private const val SHEET = "#FF1C2027"
    private const val DARK = "#14171C"
    private const val LINK = "#9CC0FF"
    private const val TIME = "#7BE3A6"
    private const val WARN = "#FFB04D"
    private const val INK = "#3A1C10"
    private const val GROUND = "#1F565C"
    private const val SUN = "#FFD27A"

    private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

    /** One row of the "Later…" list. */
    data class Later(val label: String, val at: Long, val tomorrow: Boolean = false)

    private fun clock(at: Long) = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(at))

    /** "4:30 PM" today, "Mon 28 Dec, 10:00 AM" on another day. */
    private fun whenText(c: Context, at: Long): String {
        val d = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate()
        return when (d) {
            LocalDate.now() -> clock(at)
            LocalDate.now().plusDays(1) -> c.getString(R.string.resched_tomorrow) + ", " + clock(at)
            else -> DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault()).format(d) + ", " + clock(at)
        }
    }

    /** Hour of the "Later today" row at [now], or null when the day is nearly over. */
    fun laterTodayHour(now: LocalTime): Int? = when {
        now < LocalTime.of(12, 30) -> 14
        now < LocalTime.of(15, 30) -> 17
        else -> null
    }

    /** The times offered by "Later…". It rings exactly then. */
    fun laterOptions(c: Context): List<Later> {
        val now = System.currentTimeMillis()
        val out = mutableListOf<Later>()
        listOf(AlarmPrefs.snooze1(c), AlarmPrefs.snooze2(c)).forEach {
            out += Later(c.getString(R.string.later_in, AlarmPrefs.label(it)), now + it * 60_000L)
        }
        laterTodayHour(LocalTime.now())?.let { h ->
            val at = LocalDate.now().atTime(h, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            out += Later(c.getString(R.string.later_today), at)
        }
        val morning = AlarmPrefs.tomorrowMorning(c)
        val isTomorrow = AlarmPrefs.nextWorkingDay() == LocalDate.now().plusDays(1)
        out += Later(c.getString(if (isTomorrow) R.string.later_tomorrow else R.string.later_next_workday), morning, tomorrow = true)
        return out
    }

    /** Builds the alarm for [taskId], or null if the task is gone or done. Main thread only. */
    fun build(c: Context, taskId: Long, host: Host): FrameLayout? {
        val task = TaskDb.get(c).get(taskId)
        if (task == null || task.done) return null

        val stepIdx = AlarmPrefs.stepDue(c, taskId)
        val step = task.checklist.getOrNull(stepIdx)?.takeIf { stepIdx >= 0 && !it.done }
        val partial = step == null && task.checklist.any { it.done } && !task.checklist.all { it.done }
        val due = task.dueAt.takeIf { it > 0 }
        val nextDate = if (step != null || task.repeat == Repeat.NONE) null
            else Recurrence.nextAfter(task.startAt, task.repeat, maxOf(System.currentTimeMillis(), task.dueAt), task.workday, task.endOffset)

        val root = FrameLayout(c)
        fun act(work: () -> Unit) { expandedFor = -1L; sunFor = -1L; sunAt = null; host.act(work) }
        fun ringAt(at: Long, tomorrow: Boolean = false) = act {
            if (step != null) {
                val minutes = ((at - System.currentTimeMillis() + 59_999L) / 60_000L).toInt().coerceAtLeast(1)
                TaskActions.snoozeStep(c, taskId, stepIdx, minutes)
            } else TaskActions.snoozeUntil(c, taskId, at, resetCount = tomorrow)
        }

        // ---- small building blocks ----
        fun dp(v: Int) = (v * c.resources.displayMetrics.density).toInt()
        fun round(radius: Int, color: String) = GradientDrawable().apply { cornerRadius = dp(radius).toFloat(); setColor(Color.parseColor(color)) }
        fun text(t: String, size: Float, color: String = WHITE, bold: Boolean = false, center: Boolean = false) = TextView(c).apply {
            text = t; textSize = size; setTextColor(Color.parseColor(color))
            if (bold) typeface = Typeface.DEFAULT_BOLD
            if (center) gravity = Gravity.CENTER
        }
        fun LinearLayout.put(v: View, top: Int = 0, height: Int = WRAP) =
            addView(v, LinearLayout.LayoutParams(MATCH, height).apply { topMargin = dp(top) })
        fun link(label: String, color: String = LINK, onClick: () -> Unit) = text(label, 16f, color, bold = true, center = true).apply {
            minHeight = dp(48); setOnClickListener { onClick() }
        }
        /** A full-width button with an optional small second line. */
        fun big(label: String, sub: String?, main: Boolean, fill: String = if (main) GREEN else GLASS, ink: String = if (main) ON_GREEN else WHITE, onClick: () -> Unit) = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            minimumHeight = dp(60)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = round(22, fill)
            addView(text(label, if (main) 20f else 16f, ink, bold = true, center = true))
            if (sub != null) addView(text(sub, 13f, ink, center = true))
            setOnClickListener { onClick() }
            softPress(0.97f)
        }
        /** One row of a list: what on the left, the time on the right. */
        fun option(label: String, value: String?, onClick: (() -> Unit)?) = LinearLayout(c).apply {
            gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(56)
            setPadding(dp(16), dp(10), dp(16), dp(10)); background = round(16, GLASS)
            addView(text(label, 17f).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, WRAP, 1f))
            if (value != null) addView(text(value, 15f, TIME, bold = true).apply { setPadding(dp(10), 0, 0, 0) })
            if (onClick != null) { setOnClickListener { onClick() }; softPress(0.98f) }
        }

        /** A panel from the bottom. Tapping outside or [closeLabel] goes back to the alarm. */
        fun sheet(title: String, closeLabel: String = c.getString(R.string.ui_cancel), fill: LinearLayout.() -> Unit) {
            val holder = FrameLayout(c).apply { setBackgroundColor(Color.parseColor("#A6000000")); setOnClickListener { root.removeView(this) } }
            val box = LinearLayout(c).apply {
                orientation = LinearLayout.VERTICAL; isClickable = true
                setPadding(dp(16), dp(18), dp(16), dp(20))
                background = GradientDrawable().apply {
                    val r = dp(26).toFloat(); setColor(Color.parseColor(SHEET)); cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
                }
                put(text(title, 20f, bold = true))
                fill()
                put(link(closeLabel) { root.removeView(holder) }, 8)
            }
            holder.addView(ScrollView(c).apply { isVerticalScrollBarEnabled = false; addView(box) }, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
            root.addView(holder, FrameLayout.LayoutParams(MATCH, MATCH))
        }

        fun pickSheet() = sheet(c.getString(R.string.later_pick)) {
            val zone = ZoneId.systemDefault()
            val start = LocalDateTime.now().plusHours(1)
            val days = (0..30).map { LocalDate.now().plusDays(it.toLong()) }
            var day = start.toLocalDate()
            val is24 = android.text.format.DateFormat.is24HourFormat(c)
            val themed = ContextThemeWrapper(c, android.R.style.Theme_DeviceDefault)
            fun wheel(max: Int, min: Int, v: Int, names: Array<String>? = null) = NumberPicker(themed).apply {
                minValue = min; maxValue = max; value = v
                if (names != null) displayedValues = names
                descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            }
            val hour = if (is24) wheel(23, 0, start.hour) else wheel(12, 1, (start.hour + 11) % 12 + 1)
            val minute = wheel(11, 0, start.minute / 5, Array(12) { "%02d".format(it * 5) })
            val half = wheel(1, 0, if (start.hour >= 12) 1 else 0, arrayOf("AM", "PM"))
            fun wanted(): Long {
                val h = if (is24) hour.value else hour.value % 12 + if (half.value == 1) 12 else 0
                return day.atTime(h, minute.value * 5).atZone(zone).toInstant().toEpochMilli()
            }

            val ok = text("", 18f, ON_GREEN, bold = true, center = true).apply { background = round(22, GREEN); minHeight = dp(60) }
            fun update() {
                val at = wanted()
                val past = at <= System.currentTimeMillis()
                ok.text = if (past) c.getString(R.string.resched_past) else c.getString(R.string.later_ring_at, whenText(c, at))
                ok.background = round(22, if (past) WARN else GREEN)
            }

            val chips = days.map { d ->
                val name = when (d) {
                    days[0] -> c.getString(R.string.resched_today)
                    days[1] -> c.getString(R.string.resched_tomorrow)
                    else -> DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault()).format(d)
                }
                text(name, 15f, bold = true, center = true).apply { minHeight = dp(48); setPadding(dp(16), 0, dp(16), 0) }
            }
            fun mark() = chips.forEachIndexed { i, v ->
                val on = days[i] == day
                v.background = round(16, if (on) WHITE else GLASS); v.setTextColor(Color.parseColor(if (on) DARK else WHITE))
            }
            val row = LinearLayout(c)
            chips.forEachIndexed { i, v ->
                v.setOnClickListener { day = days[i]; mark(); update() }
                row.addView(v, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginEnd = dp(8) })
            }
            put(HorizontalScrollView(c).apply { isHorizontalScrollBarEnabled = false; addView(row) }, 12)
            put(LinearLayout(c).apply {
                gravity = Gravity.CENTER; background = round(16, GLASS)
                addView(hour); addView(text(":", 22f, bold = true).apply { setPadding(dp(8), 0, dp(8), 0) }); addView(minute)
                if (!is24) addView(half, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(14) })
            }, 10)
            listOf(hour, minute, half).forEach { it.setOnValueChangedListener { _, _, _ -> update() } }
            ok.setOnClickListener { val at = wanted(); if (at > System.currentTimeMillis()) ringAt(at) else update() }
            put(ok, 12)
            mark(); update()
        }

        val options = laterOptions(c)
        val quick = options.take(2) + options.last()
        fun moreSheet() = sheet(c.getString(R.string.later_title)) {
            options.drop(2).dropLast(1).forEach { o -> put(option(o.label, whenText(c, o.at)) { ringAt(o.at, o.tomorrow) }, 10) }
            put(option(c.getString(R.string.later_pick), "›") { root.removeViewAt(root.childCount - 1); pickSheet() }, 8)
            put(option(c.getString(R.string.alarm_open_app), "›") { host.openApp() }, 8)
        }

        /** Ends a repeating task: asks once, because it will not ring again. */
        fun finishSheet() = sheet(c.getString(R.string.finish_ask)) {
            put(text(c.getString(R.string.finish_ask_msg, task.title), 16f, SOFT), 6)
            put(big(c.getString(R.string.finish_yes), null, true) { act { TaskActions.finishForGood(c, taskId, due) } }, 14)
        }

        fun queueSheet() {
            val db = TaskDb.get(c)
            val queued = AlarmService.queuedIds().mapNotNull { db.get(it) }
            if (queued.isEmpty()) return
            val wait = AlarmPrefs.snooze2(c)
            sheet(c.getString(R.string.q_title, queued.size)) {
                queued.forEach { put(option(it.title, null, null), 8) }
                put(big(c.getString(R.string.q_snooze_all, AlarmPrefs.label(wait)), null, false) {
                    AppExecutors.io.execute { runCatching { queued.forEach { TaskActions.snooze(c, it.id, wait) } }; host.rebuild() }
                }, 12)
            }
        }

        // ---- what is due (in the sky, dark letters) ----
        val small = c.resources.displayMetrics.heightPixels < dp(720)
        val top = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(24), dp(if (small) 30 else 48), dp(24), dp(8)) }
        top.put(TextClock(c).apply {
            format12Hour = "h:mm a"; format24Hour = "HH:mm"; textSize = 16f; gravity = Gravity.CENTER
            setTextColor(Color.parseColor(INK))
        })
        top.put(text(step?.text ?: task.title, if (small) 23f else 28f, INK, bold = true, center = true).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END }, 8)
        val dueLine = if (step != null) c.getString(R.string.alarm_step_of, task.title)
            else TaskAdapter.friendlyTime(task.dueAt)
        top.put(text(dueLine, 16f, INK, center = true), 4)
        // How often it comes back, on every alarm: "Done" means something else for a repeating task.
        val repeats = if (task.repeat == Repeat.NONE) c.getString(R.string.alarm_once) else c.getString(R.string.alarm_repeats, task.repeatText)
        top.put(text(repeats, 15f, INK, bold = true, center = true).apply { background = round(14, "#59FFFFFF"); setPadding(dp(14), dp(5), dp(14), dp(5)) }.let { pill ->
            FrameLayout(c).apply { addView(pill, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER_HORIZONTAL)) }
        }, 8)
        if (task.important) top.put(text(c.getString(R.string.alarm_tag_important), 15f, "#8A1C10", bold = true, center = true), 4)
        val waiting = AlarmService.queuedCount()
        if (waiting > 0) top.put(link(c.getString(R.string.q_more_due, waiting) + " ›", INK) { queueSheet() })
        if (step == null && task.notes.isNotBlank()) top.put(text(task.notes, 15f, INK, center = true).apply { maxLines = 4; ellipsize = TextUtils.TruncateAt.END }, 8)

        val items = task.checklist
        if (items.isNotEmpty()) {
            val shown = if (items.size <= 4 || expandedFor == taskId) items.size else 3
            val list = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; background = round(18, "#59FFFFFF") }
            items.take(shown).forEachIndexed { i, item ->
                list.put(LinearLayout(c).apply {
                    gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(52); setPadding(dp(14), dp(8), dp(14), dp(8))
                    if (step != null && i == stepIdx) background = round(18, "#8CFFFFFF")
                    addView(text(if (item.done) "✓" else "", 15f, ON_GREEN, bold = true, center = true).apply {
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            if (item.done) setColor(Color.parseColor(GREEN)) else setStroke(dp(2), Color.parseColor("#993A1C10"))
                        }
                    }, LinearLayout.LayoutParams(dp(26), dp(26)))
                    addView(text(item.text, 16f, if (item.done) "#B33A1C10" else INK).apply {
                        if (item.done) paintFlags = paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
                        setPadding(dp(12), 0, dp(8), 0)
                    }, LinearLayout.LayoutParams(0, WRAP, 1f))
                    if (item.hasTime) addView(text(item.timeText(), 13f, INK))
                    setOnClickListener {
                        if (step != null && i == stepIdx) act { TaskActions.stepDone(c, taskId, i) } // ticking the ringing step answers it
                        else AppExecutors.io.execute { runCatching { TaskActions.toggleStep(c, taskId, i) }; host.rebuild() }
                    }
                })
            }
            if (items.size > shown) list.put(link(c.getString(R.string.alarm_show_steps, items.size - shown), INK) { expandedFor = taskId; host.rebuild() })
            top.put(list, 16)
        }

        // ---- the sun: when to ring again ----
        val zone = ZoneId.systemDefault()
        fun ms(t: LocalDateTime) = t.atZone(zone).toInstant().toEpochMilli()
        val path = SunPath.range(LocalDateTime.now(), AlarmPrefs.workStartMinutes(c), AlarmPrefs.workEndMinutes(c), WorkDays::isWorkingDay)
        if (sunFor != taskId) { sunFor = taskId; sunAt = null }
        val first = sunAt?.takeIf { !it.isBefore(path.from) && !it.isAfter(path.to) }
            ?: path.at(path.fraction(LocalDateTime.now().plusMinutes(maxOf(60, AlarmPrefs.snooze2(c)).toLong())))
        val sky = GradientDrawable().apply { orientation = GradientDrawable.Orientation.TOP_BOTTOM }
        fun paintSky(t: LocalDateTime) { val (a, b) = SunPath.sky(t.hour * 60 + t.minute); sky.colors = intArrayOf(a, b) }
        val ringText = text("", 19f, INK, bold = true, center = true).apply { background = round(22, SUN); minHeight = dp(56); softPress(0.97f) }
        fun setTime(t: LocalDateTime) { ringText.text = c.getString(R.string.later_ring_at, whenText(c, ms(t))); paintSky(t) }
        val sunCaption = if (path.from.toLocalDate() == LocalDate.now()) c.getString(R.string.sun_slide)
            else DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault()).format(path.from)
        val sunView = SunView(c, path, first, sunCaption, { clock(ms(it)) }) { sunAt = it; setTime(it) }
        setTime(first)
        // The screen may have been open for a while: never a time that has gone by.
        ringText.setOnClickListener { val at = ms(sunView.time); if (at > System.currentTimeMillis()) ringAt(at) else host.rebuild() }

        // ---- what to do (on the ground) ----
        val dock = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(14), dp(16), dp(16)); setBackgroundColor(Color.parseColor(GROUND)) }
        dock.put(ringText)
        dock.put(LinearLayout(c).apply {
            quick.forEachIndexed { i, o ->
                val label = if (o.tomorrow) { // short: "Tomorrow", or the day when tomorrow is an off day
                    val d = Instant.ofEpochMilli(o.at).atZone(zone).toLocalDate()
                    if (d == LocalDate.now().plusDays(1)) c.getString(R.string.resched_tomorrow) else DateTimeFormatter.ofPattern("EEEE", Locale.getDefault()).format(d)
                } else AlarmPrefs.label(((o.at - System.currentTimeMillis() + 30_000L) / 60_000L).toInt())
                addView(big(label, clock(o.at), false) { ringAt(o.at, o.tomorrow) }, LinearLayout.LayoutParams(0, MATCH, 1f).apply { if (i > 0) marginStart = dp(9) })
            }
        }, 10)
        val mainLabel = c.getString(when {
            step != null -> R.string.alarm_step_done
            partial -> R.string.done_anyway // some steps are still open
            nextDate == null -> R.string.msg_done
            task.repeat == Repeat.DAILY -> R.string.done_today
            else -> R.string.done_this_time
        })
        dock.put(big(mainLabel, nextDate?.let { c.getString(R.string.done_rings_again, whenText(c, it)) }, true, WHITE, "#17484E") {
            act { if (step != null) TaskActions.stepDone(c, taskId, stepIdx) else TaskActions.done(c, taskId, due, offerUndo = true) }
        }, 10)
        dock.put(LinearLayout(c).apply {
            addView(link(c.getString(R.string.later_more), WHITE) { moreSheet() }, LinearLayout.LayoutParams(0, WRAP, 1f))
            if (nextDate != null) addView(link(c.getString(R.string.finish_good), WHITE) { finishSheet() }, LinearLayout.LayoutParams(0, WRAP, 1f))
        }, 4)

        root.background = sky
        root.isClickable = true // swallows taps so nothing underneath is pressed
        val screen = c.resources.displayMetrics
        val sunHeight = (screen.heightPixels * if (small) 0.24f else 0.30f).toInt().coerceIn(dp(150), dp(270))
        root.addView(LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            addView(ScrollView(c).apply { isVerticalScrollBarEnabled = false; addView(top) }, LinearLayout.LayoutParams(MATCH, 0, 1f))
            addView(sunView, LinearLayout.LayoutParams(MATCH, sunHeight))
            addView(dock, LinearLayout.LayoutParams(MATCH, WRAP))
        }, FrameLayout.LayoutParams(MATCH, MATCH))
        return root
    }
}
