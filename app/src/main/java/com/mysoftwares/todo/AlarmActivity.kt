package com.mysoftwares.todo

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/** Full-screen alarm shown over the lock screen. */
class AlarmActivity : BaseActivity() {
    override val wrapWithToolbar = false
    override val lockable = false // alarms always show, even when the app is locked

    private var taskId: Long = -1
    private var shownDue: Long = 0
    private var current: Task? = null
    /** A checklist step is ringing (its time came): Done / snooze act on that step only. */
    private var stepIdx = -1
    private var expandedSteps = false
    /** The "move it to another day?" question was already asked for this ring. */
    private var askedSnoozeFor = ""
    /** Running animations, stopped when the screen goes away (no battery use after the alarm). */
    private val animators = mutableListOf<android.animation.Animator>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_alarm)
        // AM/PM only for 12-hour phones.
        if (android.text.format.DateFormat.is24HourFormat(this)) findViewById<View>(R.id.ampm).visibility = View.GONE

        findViewById<View>(R.id.done).setOnClickListener {
            it.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
            val t = current
            if (stepIdx >= 0) { val step = stepIdx; act { TaskActions.stepDone(this, taskId, step) }; return@setOnClickListener }
            // Some steps ticked but not all: the task is not finished, so ask when to ring next.
            if (t != null && partial(t)) pickNextRing()
            else { val due = shownDue; act { TaskActions.done(this, taskId, due.takeIf { d -> d > 0 }, offerUndo = true) } }
        }
        val s1 = AlarmPrefs.snooze1(this)
        val s2 = AlarmPrefs.snooze2(this)
        findViewById<TextView>(R.id.snooze10).apply {
            text = AlarmPrefs.label(s1)
            setOnClickListener { val step = stepIdx; act { if (step >= 0) TaskActions.snoozeStep(this@AlarmActivity, taskId, step, s1) else TaskActions.snooze(this@AlarmActivity, taskId, s1) } }
        }
        findViewById<TextView>(R.id.snooze60).apply {
            text = AlarmPrefs.label(s2)
            setOnClickListener { val step = stepIdx; act { if (step >= 0) TaskActions.snoozeStep(this@AlarmActivity, taskId, step, s2) else TaskActions.snooze(this@AlarmActivity, taskId, s2) } }
        }
        findViewById<View>(R.id.snooze_more).setOnClickListener { moreSnooze() }
        show(intent)

        startAnimations()
    }

    /** Soft glow colours; the screen takes the one that matches the task's priority. */
    private enum class Glow(val center: Int, val mid: Int, val accent: Int, val tagText: Int) {
        CORAL(0xFF5A2A33.toInt(), 0xFF22161C.toInt(), 0xFFFF9682.toInt(), 0xFFFFC1B4.toInt()),
        AMBER(0xFF57421F.toInt(), 0xFF211B14.toInt(), 0xFFFFC56E.toInt(), 0xFFFFDDA8.toInt()),
        BLUE(0xFF263A63.toInt(), 0xFF151A26.toInt(), 0xFF8FB8FF.toInt(), 0xFFC4D8FF.toInt()),
    }

    private fun withAlpha(color: Int, alpha: Float) = (color and 0x00FFFFFF) or ((alpha * 255).toInt() shl 24)
    private fun dp(v: Float) = v * resources.displayMetrics.density

    private fun applyGlow(glow: Glow) {
        val root = findViewById<View>(R.id.alarm_root)
        val edge = getColor(R.color.alarm_bg)
        root.background = android.graphics.drawable.GradientDrawable().apply {
            gradientType = android.graphics.drawable.GradientDrawable.RADIAL_GRADIENT
            colors = intArrayOf(glow.center, glow.mid, edge)
            setGradientCenter(0.5f, 0.45f)
            gradientRadius = maxOf(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels) * 0.62f
        }
        fun oval(fill: Int, stroke: Int, strokeDp: Float) = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(fill)
            if (strokeDp > 0) setStroke(dp(strokeDp).toInt(), stroke)
        }
        findViewById<View>(R.id.bell_disc).background = oval(withAlpha(glow.accent, 0.16f), 0, 0f)
        findViewById<View>(R.id.ripple1).background = oval(0, withAlpha(glow.accent, 0.5f), 1.5f)
        findViewById<View>(R.id.ripple2).background = oval(0, withAlpha(glow.accent, 0.5f), 1.5f)
        findViewById<View>(R.id.card).background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = dp(24f)
            setColor(0x14FFFFFF)
            setStroke(dp(1f).toInt(), 0x17FFFFFF)
        }
        findViewById<TextView>(R.id.important).apply {
            setTextColor(glow.tagText)
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(12f); setColor(withAlpha(glow.accent, 0.2f))
            }
        }
    }

    private fun startAnimations() {
        // Two soft ripples spreading out from the bell, half a beat apart.
        listOf(R.id.ripple1 to 0L, R.id.ripple2 to 1200L).forEach { (id, delay) ->
            ObjectAnimator.ofPropertyValuesHolder(
                findViewById<View>(id),
                PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.7f),
                PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.7f),
                PropertyValuesHolder.ofFloat(View.ALPHA, 0.9f, 0f),
            ).apply {
                duration = 2400
                startDelay = delay
                interpolator = android.view.animation.DecelerateInterpolator()
                repeatCount = ValueAnimator.INFINITE
                animators += this
                start()
            }
        }
        // Calm breathing of the bell.
        ObjectAnimator.ofPropertyValuesHolder(
            findViewById<View>(R.id.bell_disc),
            PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.06f),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.06f),
        ).apply {
            duration = 1200
            interpolator = android.view.animation.AccelerateDecelerateInterpolator()
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            animators += this
            start()
        }
        // The card floats in gently.
        findViewById<View>(R.id.card).apply {
            alpha = 0f; translationY = dp(18f)
            animate().alpha(1f).translationY(0f).setDuration(450)
                .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        }
    }

    /**
     * "Reschedule": the next three free times inside your working hours (a time another task already
     * has is not offered), the first one marked as the default; or pick your own; or a short snooze.
     */
    private fun moreSnooze() {
        val slots = Slots.upcoming(this, taskId, 3)
        val labels = mutableListOf<String>()
        val actions = mutableListOf<() -> Unit>()
        slots.forEachIndexed { i, at ->
            labels += slotLabel(at) + if (i == 0) "  ·  " + getString(R.string.resched_next_available) else ""
            actions += { act { TaskActions.snoozeUntil(this, taskId, at) } }
        }
        labels += getString(R.string.resched_pick)
        actions += { pickDateTime() }
        labels += getString(R.string.snooze_5_min); actions += { act { TaskActions.snooze(this, taskId, 5) } }
        labels += getString(R.string.snooze_30_min); actions += { act { TaskActions.snooze(this, taskId, 30) } }
        labels += getString(R.string.snooze_2_hours); actions += { act { TaskActions.snooze(this, taskId, 120) } }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(getString(R.string.resched_title))
            .setItems(labels.toTypedArray()) { _, i -> actions[i]() }
            .show()
    }

    /** "Today, 11:40 AM", "Tomorrow, 10:00 AM" or "Mon 21 Dec, 10:00 AM". */
    private fun slotLabel(at: Long): String {
        val d = java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
        val today = java.time.LocalDate.now()
        val time = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(at))
        val day = when (d) {
            today -> getString(R.string.resched_today)
            today.plusDays(1) -> getString(R.string.resched_tomorrow)
            else -> java.time.format.DateTimeFormatter.ofPattern("EEE d MMM", java.util.Locale.getDefault()).format(d)
        }
        return "$day, $time"
    }

    /** A picked time that is taken, or outside the working hours, is not used: the next free time is offered. */
    private fun confirmPicked(at: Long, resetCount: Boolean) {
        if (Slots.isAvailable(this, at, taskId)) { act { TaskActions.snoozeUntil(this, taskId, at, resetCount) }; return }
        val free = Slots.upcoming(this, taskId, 1, fromMs = at).firstOrNull()
        if (free == null) { act { TaskActions.snoozeUntil(this, taskId, at, resetCount) }; return }
        val taken = Slots.takenTimes(this, taskId).any { Slots.blocks(it, at, Slots.slotMinutes(this) * 60_000L) }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(getString(if (taken) R.string.resched_taken else R.string.resched_outside, slotLabel(at)))
            .setMessage(getString(R.string.resched_use_next, slotLabel(free)))
            .setPositiveButton(getString(R.string.resched_use)) { _, _ -> act { TaskActions.snoozeUntil(this, taskId, free, resetCount) } }
            .setNegativeButton(getString(R.string.resched_pick_another)) { _, _ -> pickDateTime(resetCount) }
            .show()
    }

    /** Pick a date, then a time, and ring again then. */
    private fun pickDateTime(resetCount: Boolean = false) {
        val zone = java.time.ZoneId.systemDefault()
        val picker = com.google.android.material.datepicker.MaterialDatePicker.Builder.datePicker()
            .setTitleText(getString(R.string.resched_pick_date))
            .setCalendarConstraints(
                com.google.android.material.datepicker.CalendarConstraints.Builder()
                    .setValidator(com.google.android.material.datepicker.DateValidatorPointForward.now()).build()
            )
            .build()
        picker.addOnPositiveButtonClickListener { utcMs ->
            val date = java.time.Instant.ofEpochMilli(utcMs).atZone(java.time.ZoneOffset.UTC).toLocalDate()
            val m = AlarmPrefs.morningMinutes(this)
            val tp = com.google.android.material.timepicker.MaterialTimePicker.Builder()
                .setTimeFormat(
                    if (android.text.format.DateFormat.is24HourFormat(this)) com.google.android.material.timepicker.TimeFormat.CLOCK_24H
                    else com.google.android.material.timepicker.TimeFormat.CLOCK_12H
                )
                .setHour(m / 60).setMinute(m % 60)
                .setTitleText(getString(R.string.resched_pick_time))
                .build()
            tp.addOnPositiveButtonClickListener {
                val at = date.atTime(tp.hour, tp.minute).atZone(zone).toInstant().toEpochMilli()
                if (at <= System.currentTimeMillis()) {
                    TopToast.show(this, getString(R.string.resched_past), long = true)
                } else {
                    confirmPicked(at, resetCount)
                }
            }
            tp.show(supportFragmentManager, "resched_time")
        }
        picker.show(supportFragmentManager, "resched_date")
    }

    /** The handled task is gone: show the next one that came due together with it, or close. */
    /** True while a button press is being saved, so a double tap cannot act twice. */
    private var busy = false

    /**
     * Runs a database change (done, snooze…) off the main thread, then moves on to the next ringing task.
     * The single IO thread keeps the changes in order.
     */
    private fun act(work: () -> Unit) {
        if (busy) return
        busy = true
        AppExecutors.io.execute {
            runCatching(work).onFailure { android.util.Log.e("AlarmActivity", "action failed", it) }
            runOnUiThread {
                busy = false
                if (!isFinishing && !isDestroyed) next()
            }
        }
    }

    private fun next() {
        val nextId = AlarmService.ringingTaskId
        if (nextId >= 0 && nextId != taskId) {
            expandedSteps = false
            show(Intent().putExtra(AlarmScheduler.EXTRA_TASK_ID, nextId))
            findViewById<View>(R.id.alarm_scroll).scrollTo(0, 0)
        } else finish()
    }

    /** "+2 more due now": tap to see them and snooze them all at once. */
    private fun updateQueueChip() {
        val chip = findViewById<TextView>(R.id.queue_chip)
        val n = AlarmService.queuedCount()
        if (n == 0) { chip.visibility = View.GONE; return }
        chip.visibility = View.VISIBLE
        chip.text = getString(R.string.q_more_due, n) + " ›"
        chip.setOnClickListener {
            val db = TaskDb.get(this)
            val tasks = AlarmService.queuedIds().mapNotNull { db.get(it) }
            if (tasks.isEmpty()) return@setOnClickListener
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle(getString(R.string.q_title, tasks.size))
                .setMessage(tasks.joinToString("\n") { "• " + it.title })
                .setPositiveButton(getString(R.string.q_snooze_all, AlarmPrefs.label(AlarmPrefs.snooze2(this)))) { _, _ ->
                    tasks.forEach { TaskActions.snooze(this, it.id, AlarmPrefs.snooze2(this)) }
                    updateQueueChip()
                }
                .setNegativeButton(getString(R.string.msg_later), null)
                .show()
        }
    }

    override fun onStart() {
        super.onStart()
        AlarmService.onQueueChanged = { updateQueueChip() }
        updateQueueChip()
    }

    override fun onStop() {
        if (AlarmService.onQueueChanged != null) AlarmService.onQueueChanged = null
        super.onStop()
    }

    override fun onDestroy() {
        if (visibleFor == taskId) visibleFor = -1L
        animators.forEach { it.cancel() }
        animators.clear()
        super.onDestroy()
    }

    /** After 3 snoozes: "Move it to another day?" */
    private fun askMoveDay(task: Task) {
        if (isFinishing || isDestroyed) return
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(getString(R.string.snz_title, task.snoozeCount))
            .setMessage(getString(R.string.snz_msg, task.title))
            .setPositiveButton(getString(R.string.snz_next_day)) { _, _ ->
                act { TaskActions.snoozeUntil(this, taskId, AlarmPrefs.tomorrowMorning(this), resetCount = true) }
            }
            .setNeutralButton(getString(R.string.snz_pick_day)) { _, _ -> pickDateTime(resetCount = true) }
            .setNegativeButton(getString(R.string.snz_keep), null)
            .show()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        show(intent)
    }

    /** Tickable checklist inside the card: shows 4 steps, or 3 and "+N more" for longer lists. */
    private fun showChecklist(task: Task) {
        current = task
        val scroll = findViewById<View>(R.id.check_scroll)
        val box = findViewById<android.widget.LinearLayout>(R.id.check_list)
        box.removeAllViews()
        updateDoneButton(task)
        if (task.checklist.isEmpty()) { scroll.visibility = View.GONE; return }
        scroll.visibility = View.VISIBLE
        val rowH = dp(40f).toInt()
        val shown = if (expandedSteps || task.checklist.size <= 4) task.checklist.size else 3
        task.checklist.take(shown).forEachIndexed { i, item ->
            val cb = android.widget.CheckBox(this).apply {
                text = item.text + (if (item.hasTime) "  ·  " + item.timeText() else "")
                isChecked = item.done
                setTextColor(android.graphics.Color.WHITE)
                textSize = 14.5f
                minHeight = rowH
                buttonTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.WHITE)
                setOnCheckedChangeListener { v, on -> v.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY); tick(i, on) }
            }
            box.addView(cb, android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        if (shown < task.checklist.size) {
            val left = task.checklist.drop(shown)
            box.addView(TextView(this).apply {
                text = getString(R.string.alarm_more_steps, left.size) + if (left.all { it.done }) " ✓" else ""
                setTextColor(android.graphics.Color.WHITE); alpha = 0.7f; textSize = 13f
                setPadding(dp(8f).toInt(), dp(8f).toInt(), 0, dp(4f).toInt())
                setOnClickListener { expandedSteps = true; showChecklist(current ?: task) }
            })
        }
    }

    /** Some, but not all, steps are ticked. */
    private fun partial(t: Task) = t.checklist.any { it.done } && !t.checklist.all { it.done }

    /** Done stays "Done" (a repeating task moves to its next date by itself); with partial progress it asks the next ring time. */
    private fun updateDoneButton(task: Task) {
        findViewById<TextView>(R.id.done).text = getString(when {
            stepIdx >= 0 -> R.string.alarm_step_done
            partial(task) -> R.string.alarm_next_ring
            else -> R.string.alarm_done
        })
    }

    private fun tick(index: Int, on: Boolean) {
        val db = TaskDb.get(this)
        val now = db.get(taskId) ?: return
        if (now.done || now.dueAt != shownDue || index !in now.checklist.indices) return
        val list = now.checklist.mapIndexed { i, c -> if (i == index) c.copy(done = on) else c }
        val saved = db.save(now.copy(checklist = list))
        findViewById<TextView>(R.id.due).text =
            getString(R.string.alarm_due, TaskAdapter.friendlyTime(saved.dueAt)) + "\n" +
                getString(R.string.alarm_checklist, list.count { it.done }, list.size)
        current = saved
        updateDoneButton(saved)
    }

    /** Time only: ring again today at that time (tomorrow if it has already passed). Ticked steps stay ticked. */
    private fun pickNextRing() {
        val soon = java.time.LocalDateTime.now().plusHours(1)
        val picker = com.google.android.material.timepicker.MaterialTimePicker.Builder()
            .setTimeFormat(
                if (android.text.format.DateFormat.is24HourFormat(this)) com.google.android.material.timepicker.TimeFormat.CLOCK_24H
                else com.google.android.material.timepicker.TimeFormat.CLOCK_12H
            )
            .setHour(soon.hour).setMinute(soon.minute)
            .setTitleText(getString(R.string.alarm_next_ring_title))
            .build()
        picker.addOnPositiveButtonClickListener {
            var at = java.time.LocalDate.now().atTime(picker.hour, picker.minute)
            if (!at.isAfter(java.time.LocalDateTime.now())) at = at.plusDays(1)
            val ms = at.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
            act { TaskActions.snoozeUntil(this, taskId, ms) }
        }
        picker.show(supportFragmentManager, "next_ring")
    }

    companion object {
        /** The task whose alarm screen is open right now (so the overlay is not drawn on top of it). */
        @Volatile var visibleFor = -1L
    }

    private fun show(intent: Intent) {
        updateQueueChip()
        taskId = intent.getLongExtra(AlarmScheduler.EXTRA_TASK_ID, -1)
        val task = TaskDb.get(this).get(taskId)
        if (task == null || task.done) { finish(); return }
        // One alarm, one screen: the overlay is already showing this task, so do not open a second one.
        if (AlarmOverlay.isShowingFor(taskId)) { finish(); return }
        visibleFor = taskId
        shownDue = task.dueAt
        val si = AlarmPrefs.stepDue(this, taskId)
        val ringingStep = task.checklist.getOrNull(si)?.takeIf { si >= 0 && !it.done }
        stepIdx = if (ringingStep != null) si else -1
        findViewById<View>(R.id.snooze_more).visibility = if (stepIdx >= 0) View.GONE else View.VISIBLE
        findViewById<TextView>(R.id.title).text = ringingStep?.text ?: task.title
        val due = if (ringingStep != null) getString(R.string.alarm_step_of, task.title)
        else getString(R.string.alarm_due, TaskAdapter.friendlyTime(task.dueAt))
        findViewById<TextView>(R.id.due).text = if (task.checklist.isEmpty()) due
        else due + "\n" + getString(R.string.alarm_checklist, task.checklist.count { it.done }, task.checklist.size)
        showChecklist(task)
        // Snoozed again and again: offer to move the task to another day (once per ring).
        val key = "${task.id}:${task.dueAt}:${task.snoozeCount}"
        if (task.snoozeCount >= 3 && askedSnoozeFor != key) {
            askedSnoozeFor = key
            window.decorView.post { askMoveDay(task) }
        }
        findViewById<TextView>(R.id.notes).apply {
            text = task.notes
            // Phone numbers, emails and links open with a tap; long-press to copy.
            // Web links and emails, and phone numbers only when they look like one (not account numbers / UTR).
            android.text.util.Linkify.addLinks(this, android.text.util.Linkify.WEB_URLS or android.text.util.Linkify.EMAIL_ADDRESSES)
            android.text.util.Linkify.addLinks(
                this,
                java.util.regex.Pattern.compile("""(?<![\dA-Za-z])(?:(?:\+?91[ -]?|0)?[6-9]\d{4}[ -]?\d{5}|0\d{2,4}[ -]\d{6,8})(?![\dA-Za-z])"""),
                "tel:",
                null,
                { _, url -> url.filter { c -> c.isDigit() || c == '+' } },
            )
            setLinkTextColor(android.graphics.Color.WHITE)
            setTextIsSelectable(true)
            visibility = if (task.notes.isBlank()) View.GONE else View.VISIBLE
        }
        // Glow colour and tag follow the task: coral for important/high, amber for medium, blue otherwise.
        val glow = when {
            task.important || task.priority == Priority.HIGH -> Glow.CORAL
            task.priority == Priority.MEDIUM -> Glow.AMBER
            else -> Glow.BLUE
        }
        applyGlow(glow)
        findViewById<TextView>(R.id.important).apply {
            text = when {
                task.important -> getString(R.string.alarm_tag_important)
                task.priority != Priority.NONE -> getString(R.string.alarm_tag_priority, task.priority.label)
                else -> ""
            }
            visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
        }
    }
}
