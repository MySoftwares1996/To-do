package com.mysoftwares.todo

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextClock
import android.widget.TextView
import java.text.DateFormat
import java.time.LocalDate
import java.util.Date

/**
 * The full alarm drawn directly on top of whatever app is open ("Display over other apps"). Android shows only a
 * small banner for a full-screen notification while the phone is in use, and some phones also refuse to start a
 * screen from the background. A window the app draws itself works wherever the permission is allowed.
 *
 * Same content as the normal alarm screen: clock and date, "+N more due now", the task with its notes and a
 * checklist that can be ticked here, Done / snooze / Reschedule (next free times), and the step that is ringing.
 */
object AlarmOverlay {
    private var view: FrameLayout? = null
    private val main = Handler(Looper.getMainLooper())

    private const val BG = "#F2101216"
    private const val CARD = "#1A1D24"
    private const val MUTE = "#A9AFBD"
    private const val GREEN = "#34C759"
    private const val BTN = "#2C3140"
    private const val WARN = "#FFB04D"
    private const val BLUE = "#7DB2FF"

    private fun dp(c: Context, v: Int) = (v * c.resources.displayMetrics.density).toInt()

    /** The result of the last try, for Diagnostics: shows why a full-screen alarm did not appear. */
    fun note(c: Context, result: String) {
        val time = DateFormat.getTimeInstance(DateFormat.MEDIUM).format(Date())
        AlarmPrefs.setOverlayNote(c, "$time · $result")
    }

    fun lastNote(c: Context): String = AlarmPrefs.overlayNote(c)

    fun dismiss(c: Context) {
        val v = view ?: return
        view = null
        runCatching { c.getSystemService(WindowManager::class.java).removeView(v) }
    }

    private fun text(c: Context, t: String, size: Float, color: String, bold: Boolean = false, center: Boolean = false) =
        TextView(c).apply {
            text = t; textSize = size; setTextColor(Color.parseColor(color))
            if (bold) typeface = Typeface.DEFAULT_BOLD
            if (center) gravity = Gravity.CENTER
        }

    private fun button(c: Context, label: String, bg: String?, fg: String, size: Float = 18f, onClick: () -> Unit) = TextView(c).apply {
        text = label; textSize = size; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
        setTextColor(Color.parseColor(fg))
        setPadding(dp(c, 10), dp(c, 15), dp(c, 10), dp(c, 15))
        background = GradientDrawable().apply { cornerRadius = dp(c, 16).toFloat(); setColor(if (bg == null) Color.TRANSPARENT else Color.parseColor(bg)) }
        setOnClickListener { onClick() }
    }

    private fun slotLabel(c: Context, at: Long): String {
        val d = java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
        val today = LocalDate.now()
        val time = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(at))
        val day = when (d) {
            today -> c.getString(R.string.resched_today)
            today.plusDays(1) -> c.getString(R.string.resched_tomorrow)
            else -> java.time.format.DateTimeFormatter.ofPattern("EEE d MMM", java.util.Locale.getDefault()).format(d)
        }
        return "$day, $time"
    }

    /** Shows (or rebuilds) the overlay for [taskId]. Must run on the main thread. */
    fun show(c: Context, taskId: Long) {
        val task = TaskDb.get(c).get(taskId) ?: return
        if (task.done) return
        dismiss(c)

        val stepIdx = AlarmPrefs.stepDue(c, taskId)
        val step = task.checklist.getOrNull(stepIdx)?.takeIf { stepIdx >= 0 && !it.done }
        val partial = step == null && task.checklist.any { it.done } && !task.checklist.all { it.done }
        val s1 = AlarmPrefs.snooze1(c)
        val s2 = AlarmPrefs.snooze2(c)
        val due = task.dueAt.takeIf { it > 0 }

        lateinit var root: FrameLayout
        fun refresh() = main.post { if (view === root) show(c, taskId) }

        // Runs a change off the main thread and closes the overlay; the service moves on to the next alarm.
        fun act(work: () -> Unit) {
            dismiss(c)
            AppExecutors.io.execute { runCatching(work) }
        }
        fun openScreen() {
            dismiss(c)
            runCatching {
                c.startActivity(
                    Intent(c, AlarmActivity::class.java).putExtra(AlarmScheduler.EXTRA_TASK_ID, taskId)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
                )
            }
        }

        // A bottom sheet with rows (Reschedule times, the queued tasks).
        fun sheet(title: String, rows: List<Triple<String, String?, (() -> Unit)?>>) {
            val box = LinearLayout(c).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(c, 18), dp(c, 16), dp(c, 18), dp(c, 22))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#20242E"))
                    cornerRadii = floatArrayOf(dp(c, 22).toFloat(), dp(c, 22).toFloat(), dp(c, 22).toFloat(), dp(c, 22).toFloat(), 0f, 0f, 0f, 0f)
                }
                isClickable = true
            }
            box.addView(text(c, title, 16f, "#FFFFFF", bold = true))
            rows.forEach { (label, sub, click) ->
                box.addView(LinearLayout(c).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(dp(c, 14), dp(c, 13), dp(c, 14), dp(c, 13))
                    background = GradientDrawable().apply { cornerRadius = dp(c, 14).toFloat(); setColor(Color.parseColor(if (click != null) BTN else "#262A35")) }
                    addView(text(c, label, 16f, "#FFFFFF").apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f); maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
                    if (sub != null) addView(text(c, sub, 13f, GREEN))
                    if (click != null) setOnClickListener { click() }
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(c, 8) }
                })
            }
            box.addView(button(c, c.getString(R.string.msg_later), null, BLUE, 16f) { root.removeView(box.parent as View) }
                .apply { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(c, 6) } })
            val holder = FrameLayout(c).apply {
                setBackgroundColor(Color.parseColor("#99000000"))
                isClickable = true
                setOnClickListener { root.removeView(this) }
                addView(box, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
            }
            root.addView(holder, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }

        fun rescheduleSheet() {
            val slots = Slots.upcoming(c, taskId, 3)
            val rows = mutableListOf<Triple<String, String?, (() -> Unit)?>>()
            slots.forEachIndexed { i, at ->
                rows += Triple(slotLabel(c, at), if (i == 0) c.getString(R.string.resched_next_available) else null) {
                    act { TaskActions.snoozeUntil(c, taskId, at) }
                }
            }
            rows += Triple(c.getString(R.string.resched_pick), null) { openScreen() }
            rows += Triple(c.getString(R.string.snooze_5_min), null) { act { TaskActions.snooze(c, taskId, 5) } }
            rows += Triple(c.getString(R.string.snooze_30_min), null) { act { TaskActions.snooze(c, taskId, 30) } }
            rows += Triple(c.getString(R.string.snooze_2_hours), null) { act { TaskActions.snooze(c, taskId, 120) } }
            sheet(c.getString(R.string.ui_more), rows)
        }

        fun queueSheet() {
            val db = TaskDb.get(c)
            val queued = AlarmService.queuedIds().mapNotNull { db.get(it) }
            if (queued.isEmpty()) return
            val rows = mutableListOf<Triple<String, String?, (() -> Unit)?>>()
            queued.forEach { rows += Triple(it.title, null, null) }
            rows += Triple(c.getString(R.string.q_snooze_all, AlarmPrefs.label(s2)), null) {
                dismiss(c)
                AppExecutors.io.execute {
                    runCatching { queued.forEach { TaskActions.snooze(c, it.id, s2) } }
                    refresh2(c, taskId)
                }
            }
            sheet(c.getString(R.string.q_title, queued.size), rows)
        }

        // ---- the content ----
        val column = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(c, 18), dp(c, 48), dp(c, 18), dp(c, 28))
        }
        fun add(v: View, topDp: Int = 0) {
            column.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(c, topDp) })
        }

        // Clock and date
        val is24 = android.text.format.DateFormat.is24HourFormat(c)
        add(LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            addView(TextClock(c).apply { format12Hour = "h:mm"; format24Hour = "HH:mm"; textSize = 60f; setTextColor(Color.WHITE); typeface = Typeface.create("sans-serif-light", Typeface.NORMAL) })
            if (!is24) addView(TextClock(c).apply { format12Hour = "a"; format24Hour = "a"; textSize = 18f; setTextColor(Color.parseColor(MUTE)); setPadding(dp(c, 6), dp(c, 20), 0, 0) })
        })
        add(TextClock(c).apply {
            format12Hour = "EEEE, d MMMM"; format24Hour = "EEEE, d MMMM"; textSize = 15f; gravity = Gravity.CENTER
            setTextColor(Color.parseColor(MUTE))
        })

        // Waiting alarms
        val q = AlarmService.queuedCount()
        if (q > 0) add(text(c, c.getString(R.string.q_more_due, q) + " ›", 14f, WARN, center = true).apply {
            setPadding(dp(c, 14), dp(c, 6), dp(c, 14), dp(c, 6))
            background = GradientDrawable().apply { cornerRadius = dp(c, 20).toFloat(); setColor(Color.parseColor("#3A2C12")) }
            setOnClickListener { queueSheet() }
        }.also { (it.layoutParams as? LinearLayout.LayoutParams)?.gravity = Gravity.CENTER_HORIZONTAL }, 10)

        // The task card
        val card = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(c, 16), dp(c, 14), dp(c, 16), dp(c, 12))
            background = GradientDrawable().apply { cornerRadius = dp(c, 20).toFloat(); setColor(Color.parseColor(CARD)) }
        }
        fun inCard(v: View, topDp: Int = 6) = card.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(c, topDp) })
        if (task.important) inCard(text(c, "⚠ " + c.getString(R.string.alarm_tag_important), 12f, WARN, bold = true), 0)
        inCard(text(c, step?.text ?: task.title, 22f, "#FFFFFF", bold = true), 6)
        val dueLine = if (step != null) c.getString(R.string.alarm_step_of, task.title)
        else TaskAdapter.friendlyTime(task.dueAt) + if (task.repeat != Repeat.NONE) " · " + task.repeatText else ""
        inCard(text(c, dueLine, 14f, MUTE), 2)
        if (step == null && task.notes.isNotBlank()) inCard(text(c, task.notes, 14f, "#D3D7E0").apply {
            maxLines = 4; ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(c, 12), dp(c, 10), dp(c, 12), dp(c, 10))
            background = GradientDrawable().apply { cornerRadius = dp(c, 12).toFloat(); setColor(Color.parseColor("#232733")) }
        }, 8)

        // Checklist: tick steps here
        val items = task.checklist
        val shown = if (items.size <= 4) items.size else 3
        items.take(shown).forEachIndexed { i, it ->
            val ringing = step != null && i == stepIdx
            inCard(LinearLayout(c).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(c, 6), dp(c, 10), dp(c, 6), dp(c, 10))
                if (ringing) background = GradientDrawable().apply { cornerRadius = dp(c, 10).toFloat(); setColor(Color.parseColor("#16294A")) }
                addView(text(c, if (it.done) "☑" else "☐", 22f, if (it.done) GREEN else "#8A91A3"))
                addView(text(c, it.text, 16f, if (it.done) MUTE else "#FFFFFF").apply {
                    if (it.done) paintFlags = paintFlags or android.graphics.Paint.STRIKE_THRU_TEXT_FLAG
                    setPadding(dp(c, 10), 0, 0, 0)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                if (it.hasTime) addView(text(c, it.timeText(), 12f, BLUE))
                setOnClickListener {
                    AppExecutors.io.execute { runCatching { TaskActions.toggleStep(c, taskId, i) }; refresh() }
                }
            }, 2)
        }
        if (items.size > shown) inCard(text(c, "+${items.size - shown} …", 14f, BLUE).apply { setOnClickListener { openScreen() } }, 4)
        add(card, 12)

        // Buttons
        add(button(c, when {
            step != null -> c.getString(R.string.alarm_step_done)
            partial -> c.getString(R.string.alarm_next_ring)
            else -> c.getString(R.string.msg_done)
        }, GREEN, "#FFFFFF") {
            if (partial) openScreen()
            else act { if (step != null) TaskActions.stepDone(c, taskId, stepIdx) else TaskActions.done(c, taskId, due, offerUndo = true) }
        }, 16)
        val row = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
        fun cell(v: View, first: Boolean) = row.addView(v, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (!first) marginStart = dp(c, 8) })
        cell(button(c, AlarmPrefs.label(s1), BTN, "#FFFFFF", 15f) {
            act { if (step != null) TaskActions.snoozeStep(c, taskId, stepIdx, s1) else TaskActions.snooze(c, taskId, s1) }
        }, true)
        cell(button(c, AlarmPrefs.label(s2), BTN, "#FFFFFF", 15f) {
            act { if (step != null) TaskActions.snoozeStep(c, taskId, stepIdx, s2) else TaskActions.snooze(c, taskId, s2) }
        }, false)
        if (step == null) cell(button(c, c.getString(R.string.ui_more), BTN, "#FFFFFF", 15f) { rescheduleSheet() }, false)
        add(row, 10)
        add(button(c, c.getString(R.string.overlay_open), null, BLUE, 16f) { openScreen() }, 6)

        root = FrameLayout(c).apply {
            setBackgroundColor(Color.parseColor(BG))
            isClickable = true // swallows taps so nothing underneath is pressed
            addView(ScrollView(c).apply {
                isFillViewport = true
                addView(column, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT
        )
        try {
            c.getSystemService(WindowManager::class.java).addView(root, lp)
            view = root
            note(c, "shown")
        } catch (e: Exception) {
            note(c, "failed: ${e.javaClass.simpleName} ${e.message}")
        }
    }

    /** Rebuilds the overlay from the main thread after a background change. */
    private fun refresh2(c: Context, taskId: Long) {
        main.post { show(c, taskId) }
    }
}
