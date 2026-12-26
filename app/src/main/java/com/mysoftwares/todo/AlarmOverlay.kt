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
    private var expandedFor = -1L
    @Volatile private var shownFor = -1L

    /** True while this task's alarm is drawn as the overlay (the lock-screen alarm must not open a second screen). */
    fun isShowingFor(taskId: Long) = view != null && shownFor == taskId
    fun isShowing() = view != null
    private val main = Handler(Looper.getMainLooper())

    private const val BG = "#F2101216"
    private const val CARD = "#1A1D24"
    private const val MUTE = "#A9AFBD"
    private const val GREEN = "#30D158"
    private const val BTN = "#29FFFFFF"
    private const val GLASS = "#2EFFFFFF"
    private const val WARN = "#FFB04D"
    private const val BLUE = "#64B5FF"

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
        shownFor = -1L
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

    /** What the hosting screen (overlay window or lock-screen activity) does for the alarm view. */
    interface Host {
        /** Saves a change off the main thread, then moves on (closes, or shows the next ringing task). */
        fun act(work: () -> Unit)
        /** Draw the view again (a step was ticked, the list was expanded...). */
        fun rebuild()
        /** "Open in the app". */
        fun openApp()
    }

    /** Shows (or rebuilds) the overlay for [taskId]. Must run on the main thread. */
    fun show(c: Context, taskId: Long) {
        dismiss(c)
        val host = object : Host {
            override fun act(work: () -> Unit) {
                dismiss(c)
                // If saving fails the alarm must not be left ringing with no screen: show it again.
                AppExecutors.io.execute { runCatching(work).onFailure { main.post { show(c, taskId) } } }
            }
            override fun rebuild() { main.post { if (view != null) show(c, taskId) } }
            override fun openApp() {
                dismiss(c)
                runCatching { c.startActivity(Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
        }
        val root = build(c, taskId, host)
        if (root == null) return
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
            shownFor = taskId
            note(c, "shown")
        } catch (e: Exception) {
            note(c, "failed: ${e.javaClass.simpleName} ${e.message}")
        }
    }

    /** The alarm view itself (iPhone lock-screen look). Used by the overlay window and by the lock-screen activity. */
    fun build(c: Context, taskId: Long, host: Host): FrameLayout? {
        val task = TaskDb.get(c).get(taskId)
        if (task == null || task.done) return null

        val stepIdx = AlarmPrefs.stepDue(c, taskId)
        val step = task.checklist.getOrNull(stepIdx)?.takeIf { stepIdx >= 0 && !it.done }
        val partial = step == null && task.checklist.any { it.done } && !task.checklist.all { it.done }
        val s1 = AlarmPrefs.snooze1(c)
        val s2 = AlarmPrefs.snooze2(c)
        val due = task.dueAt.takeIf { it > 0 }

        lateinit var root: FrameLayout
        fun refresh() = host.rebuild()

        fun act(work: () -> Unit) { expandedFor = -1L; host.act(work) }
        fun openScreen() = host.openApp()

        // A bottom sheet with rows (Reschedule times, the queued tasks).
        fun sheet(title: String, rows: List<Triple<String, String?, (() -> Unit)?>>) {
            val box = LinearLayout(c).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(c, 18), dp(c, 16), dp(c, 18), dp(c, 22))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#F01E1B3A"))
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

        // One panel for everything about "when next": snooze-count nudge, free times, own day and time, short snoozes.
        fun rescheduleSheet() {
            val themed = android.view.ContextThemeWrapper(c, android.R.style.Theme_DeviceDefault)
            val box = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(c, 18), dp(c, 8), dp(c, 18), dp(c, 8)) }
            fun lp(top: Int = 0) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(c, top) }
            fun chipBg(on: Boolean) = GradientDrawable().apply { cornerRadius = dp(c, 14).toFloat(); setColor(Color.parseColor(if (on) "#FFFFFFFF" else "#29FFFFFF")) }
            fun label(t: String) = box.addView(text(c, t.uppercase(), 12f, "#A6FFFFFF", bold = true).apply { letterSpacing = 0.05f }, lp(16))
            fun rowBtn(t: String, sub: String?, click: () -> Unit) = LinearLayout(c).apply {
                setPadding(dp(c, 14), dp(c, 13), dp(c, 14), dp(c, 13)); background = chipBg(false)
                addView(text(c, t, 16f, "#FFFFFF").apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) })
                if (sub != null) addView(text(c, sub, 13f, GREEN, bold = true))
                setOnClickListener { click() }
            }

            // Snoozed many times: offer another day, here, not in a separate dialog.
            if (step == null && task.snoozeCount >= 3) {
                box.addView(LinearLayout(c).apply {
                    orientation = LinearLayout.VERTICAL; setPadding(dp(c, 14), dp(c, 12), dp(c, 14), dp(c, 12))
                    background = GradientDrawable().apply { cornerRadius = dp(c, 16).toFloat(); setColor(Color.parseColor("#4DFFB04D")) }
                    addView(text(c, c.getString(R.string.snz_title, task.snoozeCount), 16f, "#FFFFFF", bold = true))
                    addView(text(c, c.getString(R.string.snz_msg, task.title), 14f, "#E6FFFFFF"))
                    addView(button(c, c.getString(R.string.snz_next_day) + "  ·  " + AlarmPrefs.tomorrowLabel(c), "#FFFFFF", "#1B1A33", 15f) {
                        act { TaskActions.snoozeUntil(c, taskId, AlarmPrefs.tomorrowMorning(c), resetCount = true) }
                    }, lp(10))
                }, lp(8))
            }

            label(c.getString(R.string.resched_next_available))
            Slots.upcoming(c, taskId, 3).forEachIndexed { i, at ->
                box.addView(rowBtn(slotLabel(c, at), if (i == 0) c.getString(R.string.resched_next_available) else null) {
                    act { TaskActions.snoozeUntil(c, taskId, at) }
                }, lp(8))
            }

            // Own day and time
            label(c.getString(R.string.resched_pick))
            val zone = java.time.ZoneId.systemDefault()
            val days = (0..13).map { LocalDate.now().plusDays(it.toLong()) }
            var dayIdx = 0
            val dayRow = LinearLayout(c)
            val chips = days.mapIndexed { i, d ->
                val title = when (i) { 0 -> c.getString(R.string.resched_today); 1 -> c.getString(R.string.resched_tomorrow)
                    else -> java.time.format.DateTimeFormatter.ofPattern("EEE d", java.util.Locale.getDefault()).format(d) }
                text(c, title, 14f, "#FFFFFF", bold = true, center = true).apply {
                    setPadding(dp(c, 14), dp(c, 10), dp(c, 14), dp(c, 10)); background = chipBg(i == 0)
                    if (i == 0) setTextColor(Color.parseColor("#1B1A33"))
                }
            }
            fun markDay() = chips.forEachIndexed { i, v ->
                v.background = chipBg(i == dayIdx); v.setTextColor(Color.parseColor(if (i == dayIdx) "#1B1A33" else "#FFFFFF"))
            }
            chips.forEachIndexed { i, v ->
                v.setOnClickListener { dayIdx = i; markDay() }
                dayRow.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(c, 8) })
            }
            box.addView(android.widget.HorizontalScrollView(c).apply { isHorizontalScrollBarEnabled = false; addView(dayRow) }, lp(8))

            val is24 = android.text.format.DateFormat.is24HourFormat(c)
            val start = java.time.LocalDateTime.now().plusHours(1)
            fun picker(min: Int, max: Int, v: Int, fmt: android.widget.NumberPicker.Formatter? = null, names: Array<String>? = null) =
                android.widget.NumberPicker(themed).apply {
                    minValue = min; maxValue = max; value = v; wrapSelectorWheel = true
                    if (fmt != null) setFormatter(fmt)
                    if (names != null) displayedValues = names
                    descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                }
            val hourP = if (is24) picker(0, 23, start.hour, { "%02d".format(it) }) else picker(1, 12, (start.hour + 11) % 12 + 1)
            val minP = picker(0, 11, start.minute / 5, { "%02d".format(it * 5) }, Array(12) { "%02d".format(it * 5) })
            val ampmP = picker(0, 1, if (start.hour >= 12) 1 else 0, names = arrayOf("AM", "PM"))
            box.addView(LinearLayout(c).apply {
                gravity = Gravity.CENTER; background = GradientDrawable().apply { cornerRadius = dp(c, 16).toFloat(); setColor(Color.parseColor("#29FFFFFF")) }
                addView(hourP); addView(text(c, ":", 22f, "#FFFFFF", bold = true).apply { setPadding(dp(c, 6), 0, dp(c, 6), 0) }); addView(minP)
                if (!is24) addView(ampmP, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(c, 12) })
            }, lp(8))
            val hint = text(c, "", 13f, WARN)
            box.addView(hint, lp(6))
            box.addView(button(c, c.getString(R.string.msg_ok), GREEN, "#04210F", 17f) {
                val h = if (is24) hourP.value else (hourP.value % 12) + if (ampmP.value == 1) 12 else 0
                val at = days[dayIdx].atTime(h, minP.value * 5).atZone(zone).toInstant().toEpochMilli()
                if (at <= System.currentTimeMillis()) { hint.text = c.getString(R.string.resched_past); return@button }
                val free = if (Slots.isAvailable(c, at, taskId)) at else Slots.upcoming(c, taskId, 1, fromMs = at).firstOrNull() ?: at
                act { TaskActions.snoozeUntil(c, taskId, free, resetCount = task.snoozeCount >= 3) }
            }, lp(10))

            label(c.getString(R.string.msg_later))
            val quick = LinearLayout(c)
            listOf(5 to R.string.snooze_5_min, 30 to R.string.snooze_30_min, 120 to R.string.snooze_2_hours).forEachIndexed { i, (m, r) ->
                quick.addView(button(c, c.getString(r), "#29FFFFFF", "#FFFFFF", 14f) { act { TaskActions.snooze(c, taskId, m) } },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (i > 0) marginStart = dp(c, 8) })
            }
            box.addView(quick, lp(8))

            val panel = LinearLayout(c).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#F01E1B3A"))
                    cornerRadii = floatArrayOf(dp(c, 26).toFloat(), dp(c, 26).toFloat(), dp(c, 26).toFloat(), dp(c, 26).toFloat(), 0f, 0f, 0f, 0f)
                }
                isClickable = true
                addView(text(c, c.getString(R.string.ui_more), 18f, "#FFFFFF", bold = true, center = true).apply { setPadding(0, dp(c, 16), 0, dp(c, 4)) })
                addView(ScrollView(c).apply { addView(box) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
                addView(button(c, c.getString(R.string.ui_cancel), null, BLUE, 16f) { root.removeView(parent as View) }.apply { setPadding(0, dp(c, 10), 0, dp(c, 22)) })
            }
            val holder = FrameLayout(c).apply {
                setBackgroundColor(Color.parseColor("#99000000")); isClickable = true
                setOnClickListener { root.removeView(this) }
                addView(panel, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (c.resources.displayMetrics.heightPixels * 0.86f).toInt(), Gravity.BOTTOM))
            }
            root.addView(holder, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }

        fun queueSheet() {
            val db = TaskDb.get(c)
            val queued = AlarmService.queuedIds().mapNotNull { db.get(it) }
            if (queued.isEmpty()) return
            val rows = mutableListOf<Triple<String, String?, (() -> Unit)?>>()
            queued.forEach { rows += Triple(it.title, null, null) }
            rows += Triple(c.getString(R.string.q_snooze_all, AlarmPrefs.label(s2)), null) {
                AppExecutors.io.execute {
                    runCatching { queued.forEach { TaskActions.snooze(c, it.id, s2) } }
                    refresh()
                }
            }
            sheet(c.getString(R.string.q_title, queued.size), rows)
        }

        // ---- the content (iPhone lock-screen look: light clock, glass cards, pill buttons) ----
        fun glass(radiusDp: Int, tint: String = GLASS) = GradientDrawable().apply {
            cornerRadius = dp(c, radiusDp).toFloat(); setColor(Color.parseColor(tint)); setStroke(1, Color.parseColor("#38FFFFFF"))
        }
        val column = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(c, 14), dp(c, 44), dp(c, 14), dp(c, 10))
        }
        fun add(v: View, topDp: Int = 0) {
            column.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(c, topDp) })
        }
        add(TextClock(c).apply {
            format12Hour = "EEEE, d MMMM"; format24Hour = "EEEE, d MMMM"; textSize = 18f; gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#D9FFFFFF")); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        add(TextClock(c).apply {
            format12Hour = "h:mm"; format24Hour = "HH:mm"; textSize = 88f; gravity = Gravity.CENTER
            setTextColor(Color.WHITE); typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL)
            includeFontPadding = false; letterSpacing = -0.03f
        }, 2)

        val q = AlarmService.queuedCount()
        if (q > 0) column.addView(text(c, c.getString(R.string.q_more_due, q) + " ›", 13f, "#FFFFFF", bold = true, center = true).apply {
            setPadding(dp(c, 16), dp(c, 7), dp(c, 16), dp(c, 7)); background = glass(20)
            setOnClickListener { queueSheet() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(c, 10) })

        // The card reads like a notification: app name, title, due, notes, checklist
        val card = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; background = glass(24); setPadding(0, dp(c, 12), 0, dp(c, 6)) }
        fun inCard(v: View, topDp: Int = 0, side: Int = 16) = card.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(c, topDp); marginStart = dp(c, side); marginEnd = dp(c, side)
        })
        inCard(LinearLayout(c).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(text(c, "✓", 12f, "#FFFFFF", bold = true, center = true).apply {
                layoutParams = LinearLayout.LayoutParams(dp(c, 20), dp(c, 20))
                background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(Color.parseColor(GREEN), Color.parseColor("#0A84FF"))).apply { cornerRadius = dp(c, 6).toFloat() }
            })
            addView(text(c, "  " + c.getString(R.string.app_name).uppercase() + if (task.important) "  ·  ⚠ " + c.getString(R.string.alarm_tag_important).uppercase() else "", 12f, "#BFFFFFFF", bold = true).apply { letterSpacing = 0.04f })
        })
        inCard(text(c, step?.text ?: task.title, 24f, "#FFFFFF", bold = true), 6)
        val dueLine = if (step != null) c.getString(R.string.alarm_step_of, task.title)
        else TaskAdapter.friendlyTime(task.dueAt) + if (task.repeat != Repeat.NONE) " · " + task.repeatText else ""
        inCard(text(c, dueLine, 15f, "#B3FFFFFF"), 2)
        if (step == null && task.notes.isNotBlank()) inCard(text(c, task.notes, 15f, "#E6FFFFFF").apply { maxLines = 4; ellipsize = TextUtils.TruncateAt.END }, 8)

        val items = task.checklist
        val shown = if (items.size <= 4 || expandedFor == taskId) items.size else 3
        if (items.isNotEmpty()) {
            val list = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; background = glass(16, "#1AFFFFFF") }
            items.take(shown).forEachIndexed { i, it ->
                val ringing = step != null && i == stepIdx
                list.addView(LinearLayout(c).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(c, 14), dp(c, 12), dp(c, 14), dp(c, 12))
                    if (ringing) setBackgroundColor(Color.parseColor("#590A84FF"))
                    addView(text(c, if (it.done) "✓" else "", 14f, "#04210F", bold = true, center = true).apply {
                        layoutParams = LinearLayout.LayoutParams(dp(c, 24), dp(c, 24))
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            if (it.done) setColor(Color.parseColor(GREEN)) else { setColor(Color.TRANSPARENT); setStroke(dp(c, 2), Color.parseColor("#8CFFFFFF")) }
                        }
                    })
                    addView(text(c, it.text, 16f, if (it.done) "#80FFFFFF" else "#FFFFFF").apply {
                        if (it.done) paintFlags = paintFlags or android.graphics.Paint.STRIKE_THRU_TEXT_FLAG
                        setPadding(dp(c, 12), 0, 0, 0)
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    if (it.hasTime) addView(text(c, it.timeText(), 13f, "#A6FFFFFF"))
                    setOnClickListener { AppExecutors.io.execute { runCatching { TaskActions.toggleStep(c, taskId, i) }; refresh() } }
                })
            }
            if (items.size > shown) list.addView(text(c, "+${items.size - shown} …", 15f, BLUE).apply {
                setPadding(dp(c, 14), dp(c, 12), dp(c, 14), dp(c, 12)); setOnClickListener { expandedFor = taskId; refresh() }
            })
            inCard(list, 12, 12)
        }
        add(card, 12)

        // ---- bottom dock (stays visible; the card above scrolls) ----
        val dock = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(c, 14), dp(c, 8), dp(c, 14), dp(c, 24))
        }
        fun dockAdd(v: View, topDp: Int = 0, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT) =
            dock.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h).apply { topMargin = dp(c, topDp) })

        // Volume for this app's alarm only; changes the ring while it plays.
        dockAdd(LinearLayout(c).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(text(c, "🔈", 14f, "#FFFFFF"))
            addView(android.widget.SeekBar(c).apply {
                max = 90; progress = AlarmPrefs.ringVolume(c) - 10
                progressTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
                thumbTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
                setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: android.widget.SeekBar?, p: Int, fromUser: Boolean) {
                        if (fromUser) { AlarmPrefs.setRingVolume(c, p + 10); AlarmService.applyVolume() }
                    }
                    override fun onStartTrackingTouch(sb: android.widget.SeekBar?) {}
                    override fun onStopTrackingTouch(sb: android.widget.SeekBar?) {}
                })
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
        })
        fun pill(label: String, sub: String?, bg: String, fg: String, big: Boolean, onClick: () -> Unit) = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            background = GradientDrawable().apply { cornerRadius = dp(c, 30).toFloat(); setColor(Color.parseColor(bg)); if (!big) setStroke(1, Color.parseColor("#38FFFFFF")) }
            addView(text(c, label, if (big) 19f else 15f, fg, bold = true, center = true).apply { maxLines = 1 })
            if (sub != null) addView(text(c, sub, 11f, "#A6FFFFFF", center = true).apply { maxLines = 1 })
            setOnClickListener { onClick() }
            softPress(0.96f)
        }
        dockAdd(pill(when {
            step != null -> c.getString(R.string.alarm_step_done)
            partial -> c.getString(R.string.alarm_next_ring)
            else -> c.getString(R.string.msg_done)
        }, null, GREEN, "#04210F", true) {
            if (partial) rescheduleSheet()
            else act { if (step != null) TaskActions.stepDone(c, taskId, stepIdx) else TaskActions.done(c, taskId, due, offerUndo = true) }
        }, 8, dp(c, 58))
        val row = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
        fun cell(v: View, first: Boolean) = row.addView(v, LinearLayout.LayoutParams(0, dp(c, 56), 1f).apply { if (!first) marginStart = dp(c, 10) })
        val now = System.currentTimeMillis()
        fun at(min: Int) = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(Date(now + min * 60_000L))
        cell(pill(c.getString(R.string.n_snooze, AlarmPrefs.label(s1)), at(s1), GLASS, "#FFFFFF", false) {
            act { if (step != null) TaskActions.snoozeStep(c, taskId, stepIdx, s1) else TaskActions.snooze(c, taskId, s1) }
        }, true)
        cell(pill(c.getString(R.string.n_snooze, AlarmPrefs.label(s2)), at(s2), GLASS, "#FFFFFF", false) {
            act { if (step != null) TaskActions.snoozeStep(c, taskId, stepIdx, s2) else TaskActions.snooze(c, taskId, s2) }
        }, false)
        if (step == null) cell(pill(c.getString(R.string.ui_more), null, GLASS, "#FFFFFF", false) { rescheduleSheet() }, false)
        dockAdd(row, 10)
        dockAdd(text(c, c.getString(R.string.overlay_open), 15f, BLUE, bold = true, center = true).apply {
            setPadding(0, dp(c, 12), 0, 0); setOnClickListener { openScreen() }
        })

        val body = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            addView(ScrollView(c).apply {
                isVerticalScrollBarEnabled = false
                addView(column, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(dock, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        root = FrameLayout(c).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(Color.parseColor("#FF1F1A4D"), Color.parseColor("#FF4A2A7A"), Color.parseColor("#FF0B0A1C")))
            isClickable = true // swallows taps so nothing underneath is pressed
            addView(body, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        return root
    }
}
