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
import android.widget.SeekBar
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
 * The alarm, kept simple: what is due, then "Done" or "Later…". A repeating task can also be finished for good.
 * "Later…" is one list of times; the last row picks any day and time.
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

    private const val WHITE = "#FFFFFF"
    private const val SOFT = "#C7FFFFFF"
    private const val GREEN = "#34D27B"
    private const val ON_GREEN = "#04210F"
    private const val GLASS = "#26FFFFFF"
    private const val SHEET = "#FF1E1B3A"
    private const val DARK = "#1B1A33"
    private const val LINK = "#9CC0FF"
    private const val TIME = "#7BE3A6"
    private const val WARN = "#FFB04D"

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

    /** The times offered by "Later…". They are the real ring times, already moved clear of other alarms. */
    fun laterOptions(c: Context, taskId: Long, isStep: Boolean): List<Later> {
        val now = System.currentTimeMillis()
        fun real(at: Long) = if (isStep) at else AlarmPrefs.spaced(c, at, taskId)
        val out = mutableListOf<Later>()
        listOf(AlarmPrefs.snooze1(c), AlarmPrefs.snooze2(c)).distinct().forEach {
            out += Later(c.getString(R.string.later_in, AlarmPrefs.label(it)), real(now + it * 60_000L))
        }
        laterTodayHour(LocalTime.now())?.let { h ->
            val at = LocalDate.now().atTime(h, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            out += Later(c.getString(R.string.later_today), real(at))
        }
        val morning = AlarmPrefs.tomorrowMorning(c)
        val isTomorrow = AlarmPrefs.nextWorkingDay() == LocalDate.now().plusDays(1)
        out += Later(c.getString(if (isTomorrow) R.string.later_tomorrow else R.string.later_next_workday), real(morning), tomorrow = true)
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
        fun act(work: () -> Unit) { expandedFor = -1L; host.act(work) }
        fun ringAt(at: Long, tomorrow: Boolean = false) = act {
            if (step != null) {
                val minutes = ((at - System.currentTimeMillis() + 59_999L) / 60_000L).toInt().coerceAtLeast(1)
                TaskActions.snoozeStep(c, taskId, stepIdx, minutes)
            } else TaskActions.snoozeUntil(c, taskId, at, resetCount = tomorrow)
        }

        // ---- small building blocks ----
        fun dp(v: Int) = (v * c.resources.displayMetrics.density).toInt()
        fun round(radius: Int, color: String, border: Boolean = false) = GradientDrawable().apply {
            cornerRadius = dp(radius).toFloat(); setColor(Color.parseColor(color))
            if (border) setStroke(dp(1), Color.parseColor("#40FFFFFF"))
        }
        fun text(t: String, size: Float, color: String = WHITE, bold: Boolean = false, center: Boolean = false) = TextView(c).apply {
            text = t; textSize = size; setTextColor(Color.parseColor(color))
            if (bold) typeface = Typeface.DEFAULT_BOLD
            if (center) gravity = Gravity.CENTER
        }
        fun LinearLayout.put(v: View, top: Int = 0, height: Int = WRAP) =
            addView(v, LinearLayout.LayoutParams(MATCH, height).apply { topMargin = dp(top) })
        fun link(label: String, onClick: () -> Unit) = text(label, 16f, LINK, bold = true, center = true).apply {
            minHeight = dp(48); setOnClickListener { onClick() }
        }
        /** A full-width button with an optional small second line. */
        fun big(label: String, sub: String?, main: Boolean, onClick: () -> Unit) = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            minimumHeight = dp(if (main) 64 else 56)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = round(22, if (main) GREEN else GLASS, border = !main)
            val fg = if (main) ON_GREEN else WHITE
            addView(text(label, if (main) 20f else 17f, fg, bold = true, center = true))
            if (sub != null) addView(text(sub, 13f, if (main) ON_GREEN else SOFT, center = true))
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
            fun real(at: Long) = if (step != null) at else AlarmPrefs.spaced(c, at, taskId)

            val ok = text("", 18f, ON_GREEN, bold = true, center = true).apply { background = round(22, GREEN); minHeight = dp(60) }
            fun update() {
                val at = wanted()
                val past = at <= System.currentTimeMillis()
                ok.text = if (past) c.getString(R.string.resched_past) else c.getString(R.string.later_ring_at, whenText(c, real(at)))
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
            ok.setOnClickListener { val at = wanted(); if (at > System.currentTimeMillis()) ringAt(real(at)) else update() }
            put(ok, 12)
            mark(); update()
        }

        fun laterSheet() = sheet(c.getString(R.string.later_title)) {
            laterOptions(c, taskId, step != null).forEach { o -> put(option(o.label, whenText(c, o.at)) { ringAt(o.at, o.tomorrow) }, 8) }
            put(option(c.getString(R.string.later_pick), "›") { root.removeViewAt(root.childCount - 1); pickSheet() }, 8)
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

        // ---- what is due ----
        val top = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(20), dp(48), dp(20), dp(12)) }
        top.put(TextClock(c).apply {
            format12Hour = "h:mm a"; format24Hour = "HH:mm"; textSize = 44f; gravity = Gravity.CENTER
            setTextColor(Color.WHITE); typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        })
        top.put(TextClock(c).apply {
            format12Hour = "EEEE, d MMMM"; format24Hour = "EEEE, d MMMM"; textSize = 16f; gravity = Gravity.CENTER
            setTextColor(Color.parseColor(SOFT))
        })
        top.put(text("⏰", 44f, center = true).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }, 22)
        top.put(text(step?.text ?: task.title, 28f, bold = true, center = true).apply { maxLines = 4; ellipsize = TextUtils.TruncateAt.END }, 8)
        top.put(text(if (step != null) c.getString(R.string.alarm_step_of, task.title) else TaskAdapter.friendlyTime(task.dueAt), 16f, SOFT, center = true), 6)
        val tags = listOfNotNull(
            if (task.important) "⚠ " + c.getString(R.string.alarm_tag_important) else null,
            if (step == null && task.repeat != Repeat.NONE) "↻ " + task.repeatText else null,
        )
        fun chip(t: String, onClick: (() -> Unit)? = null) = top.addView(text(t, 14f, bold = true, center = true).apply {
            background = round(20, GLASS); setPadding(dp(14), dp(7), dp(14), dp(7))
            if (onClick != null) { minHeight = dp(44); setOnClickListener { onClick() } }
        }, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(10) })
        if (tags.isNotEmpty()) chip(tags.joinToString("   "))
        val waiting = AlarmService.queuedCount()
        if (waiting > 0) chip(c.getString(R.string.q_more_due, waiting) + " ›") { queueSheet() }
        if (step == null && task.notes.isNotBlank()) top.put(text(task.notes, 16f, "#E6FFFFFF", center = true).apply { maxLines = 4; ellipsize = TextUtils.TruncateAt.END }, 12)

        val items = task.checklist
        if (items.isNotEmpty()) {
            val shown = if (items.size <= 4 || expandedFor == taskId) items.size else 3
            val list = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; background = round(18, "#1FFFFFFF") }
            items.take(shown).forEachIndexed { i, item ->
                list.put(LinearLayout(c).apply {
                    gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(52); setPadding(dp(14), dp(8), dp(14), dp(8))
                    if (step != null && i == stepIdx) background = round(18, "#4D3563E9")
                    addView(text(if (item.done) "✓" else "", 15f, ON_GREEN, bold = true, center = true).apply {
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            if (item.done) setColor(Color.parseColor(GREEN)) else setStroke(dp(2), Color.parseColor("#99FFFFFF"))
                        }
                    }, LinearLayout.LayoutParams(dp(26), dp(26)))
                    addView(text(item.text, 17f, if (item.done) "#99FFFFFF" else WHITE).apply {
                        if (item.done) paintFlags = paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
                        setPadding(dp(12), 0, dp(8), 0)
                    }, LinearLayout.LayoutParams(0, WRAP, 1f))
                    if (item.hasTime) addView(text(item.timeText(), 13f, SOFT))
                    setOnClickListener { AppExecutors.io.execute { runCatching { TaskActions.toggleStep(c, taskId, i) }; host.rebuild() } }
                })
            }
            if (items.size > shown) list.put(link(c.getString(R.string.alarm_show_steps, items.size - shown)) { expandedFor = taskId; host.rebuild() })
            top.put(list, 16)
        }

        // ---- what to do ----
        val dock = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(6), dp(16), dp(20)) }
        dock.put(LinearLayout(c).apply { // this app's alarm volume; changes the ring while it plays
            gravity = Gravity.CENTER_VERTICAL
            addView(text("🔈", 14f).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO })
            addView(SeekBar(c).apply {
                max = 90; progress = AlarmPrefs.ringVolume(c) - 10
                contentDescription = c.getString(R.string.alarm_volume_cd)
                progressTintList = android.content.res.ColorStateList.valueOf(Color.WHITE); thumbTintList = progressTintList
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                        if (fromUser) { AlarmPrefs.setRingVolume(c, p + 10); AlarmService.applyVolume() }
                    }
                    override fun onStartTrackingTouch(sb: SeekBar?) {}
                    override fun onStopTrackingTouch(sb: SeekBar?) {}
                })
            }, LinearLayout.LayoutParams(0, WRAP, 1f))
        })
        fun done() = act { TaskActions.done(c, taskId, due, offerUndo = true) }
        when {
            step != null -> dock.put(big(c.getString(R.string.alarm_step_done), null, true) { act { TaskActions.stepDone(c, taskId, stepIdx) } }, 8)
            // Some steps are ticked, some are not: the task is not finished, so the main button asks when to ring for the rest.
            partial -> dock.put(big(c.getString(R.string.alarm_next_ring), null, true) { laterSheet() }, 8)
            nextDate != null -> {
                dock.put(big(
                    c.getString(if (task.repeat == Repeat.DAILY) R.string.done_today else R.string.done_this_time),
                    c.getString(R.string.done_rings_again, whenText(c, nextDate)), true,
                ) { done() }, 8)
                dock.put(big(c.getString(R.string.finish_good), c.getString(R.string.finish_good_sub), false) { finishSheet() }, 10)
            }
            else -> dock.put(big(c.getString(R.string.msg_done), null, true) { done() }, 8)
        }
        if (partial) dock.put(big(c.getString(R.string.done_anyway), null, false) { done() }, 10)
        else dock.put(big(c.getString(R.string.later_button), null, false) { laterSheet() }, 10)
        dock.put(link(c.getString(R.string.alarm_open_app)) { host.openApp() }, 4)

        root.background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(Color.parseColor("#FF1F1A4D"), Color.parseColor("#FF4A2A7A"), Color.parseColor("#FF0B0A1C")))
        root.isClickable = true // swallows taps so nothing underneath is pressed
        root.addView(LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            addView(ScrollView(c).apply { isVerticalScrollBarEnabled = false; addView(top) }, LinearLayout.LayoutParams(MATCH, 0, 1f))
            addView(dock, LinearLayout.LayoutParams(MATCH, WRAP))
        }, FrameLayout.LayoutParams(MATCH, MATCH))
        return root
    }
}
