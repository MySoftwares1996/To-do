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
            TaskActions.done(this, taskId, shownDue.takeIf { it > 0 }); finish() }
        val s1 = AlarmPrefs.snooze1(this)
        val s2 = AlarmPrefs.snooze2(this)
        findViewById<TextView>(R.id.snooze10).apply {
            text = AlarmPrefs.label(s1)
            setOnClickListener { TaskActions.snooze(this@AlarmActivity, taskId, s1); finish() }
        }
        findViewById<TextView>(R.id.snooze60).apply {
            text = AlarmPrefs.label(s2)
            setOnClickListener { TaskActions.snooze(this@AlarmActivity, taskId, s2); finish() }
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
        // Three small dots in the glow colours; the current one is lit.
        findViewById<android.widget.LinearLayout>(R.id.dots).apply {
            removeAllViews()
            Glow.entries.forEach { g ->
                addView(View(context).apply {
                    background = oval(if (g == glow) g.accent else withAlpha(g.accent, 0.28f), 0, 0f)
                }, android.widget.LinearLayout.LayoutParams(dp(7f).toInt(), dp(7f).toInt()).apply {
                    marginStart = dp(3f).toInt(); marginEnd = dp(3f).toInt()
                })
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
            start()
        }
        // The card floats in gently.
        findViewById<View>(R.id.card).apply {
            alpha = 0f; translationY = dp(18f)
            animate().alpha(1f).translationY(0f).setDuration(450)
                .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        }
    }

    /** More snooze choices: 5 min, 30 min, 2 hours, tomorrow 9 AM, or a picked time. */
    private fun moreSnooze() {
        val labels = arrayOf(
            getString(R.string.snooze_5_min), getString(R.string.snooze_30_min), getString(R.string.snooze_2_hours),
            AlarmPrefs.tomorrowLabel(this), getString(R.string.snooze_pick_time),
        )
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(getString(R.string.msg_snooze_until))
            .setItems(labels) { _, i ->
                when (i) {
                    0 -> { TaskActions.snooze(this, taskId, 5); finish() }
                    1 -> { TaskActions.snooze(this, taskId, 30); finish() }
                    2 -> { TaskActions.snooze(this, taskId, 120); finish() }
                    3 -> {
                        // Next working day (Friday evening → Monday morning)
                        TaskActions.snoozeUntil(this, taskId, AlarmPrefs.tomorrowMorning(this)); finish()
                    }
                    4 -> pickTime()
                }
            }
            .show()
    }

    private fun pickTime() {
        val now = java.time.LocalDateTime.now().plusHours(1)
        val picker = com.google.android.material.timepicker.MaterialTimePicker.Builder()
            .setTimeFormat(
                if (android.text.format.DateFormat.is24HourFormat(this)) com.google.android.material.timepicker.TimeFormat.CLOCK_24H
                else com.google.android.material.timepicker.TimeFormat.CLOCK_12H
            )
            .setHour(now.hour).setMinute(0)
            .setTitleText(getString(R.string.msg_snooze_until_2))
            .build()
        picker.addOnPositiveButtonClickListener {
            var at = java.time.LocalDate.now().atTime(picker.hour, picker.minute)
            if (!at.isAfter(java.time.LocalDateTime.now())) at = at.plusDays(1) // time passed → tomorrow
            TaskActions.snoozeUntil(this, taskId, at.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli())
            finish()
        }
        picker.show(supportFragmentManager, "snooze_time")
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        show(intent)
    }

    /** Tickable checklist inside the card. Ticking the last step asks for the next due date. */
    private fun showChecklist(task: Task) {
        val scroll = findViewById<android.widget.ScrollView>(R.id.check_scroll)
        val box = findViewById<android.widget.LinearLayout>(R.id.check_list)
        box.removeAllViews()
        if (task.checklist.isEmpty()) { scroll.visibility = View.GONE; return }
        scroll.visibility = View.VISIBLE
        val rowH = dp(44f).toInt()
        scroll.layoutParams = scroll.layoutParams.apply {
            height = if (task.checklist.size > 4) rowH * 4 else android.view.ViewGroup.LayoutParams.WRAP_CONTENT
        }
        task.checklist.forEachIndexed { i, item ->
            val cb = android.widget.CheckBox(this).apply {
                text = item.text
                isChecked = item.done
                setTextColor(android.graphics.Color.WHITE)
                textSize = 16f
                minHeight = rowH
                buttonTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.WHITE)
                setOnCheckedChangeListener { v, on -> v.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY); tick(i, on) }
            }
            box.addView(cb, android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
        }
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
        if (on && list.all { it.done }) askNextDue(saved)
    }

    /** Every step is ticked: ask when the task is due next (or just finish it). */
    private fun askNextDue(task: Task) {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(getString(R.string.alarm_all_done_title))
            .setMessage(getString(R.string.alarm_all_done_msg))
            .setPositiveButton(getString(R.string.alarm_next_date)) { _, _ -> pickNextDate(task) }
            .setNeutralButton(getString(R.string.alarm_mark_done)) { _, _ ->
                TaskActions.done(this, taskId, shownDue.takeIf { it > 0 }); finish()
            }
            .setNegativeButton(getString(R.string.ui_cancel), null)
            .show()
    }

    private fun pickNextDate(task: Task) {
        val zone = java.time.ZoneId.systemDefault()
        val suggested = Recurrence.nextAfter(task.startAt, task.repeat, maxOf(System.currentTimeMillis(), task.dueAt), task.workday, task.endOffset)
            ?.let { java.time.Instant.ofEpochMilli(it).atZone(zone).toLocalDateTime() }
            ?: java.time.Instant.ofEpochMilli(task.dueAt).atZone(zone).toLocalDateTime().plusDays(1)
        val dp = com.google.android.material.datepicker.MaterialDatePicker.Builder.datePicker()
            .setTitleText(getString(R.string.alarm_next_date_title))
            .setSelection(suggested.toLocalDate().atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli())
            .build()
        dp.addOnPositiveButtonClickListener { utcMs ->
            val date = java.time.Instant.ofEpochMilli(utcMs).atZone(java.time.ZoneOffset.UTC).toLocalDate()
            val tp = com.google.android.material.timepicker.MaterialTimePicker.Builder()
                .setTimeFormat(
                    if (android.text.format.DateFormat.is24HourFormat(this)) com.google.android.material.timepicker.TimeFormat.CLOCK_24H
                    else com.google.android.material.timepicker.TimeFormat.CLOCK_12H
                )
                .setHour(suggested.hour).setMinute(suggested.minute)
                .setTitleText(getString(R.string.alarm_next_time_title))
                .build()
            tp.addOnPositiveButtonClickListener {
                val at = date.atTime(tp.hour, tp.minute).atZone(zone).toInstant().toEpochMilli()
                TaskActions.doneWithNext(this, taskId, shownDue.takeIf { it > 0 }, at)
                finish()
            }
            tp.show(supportFragmentManager, "next_time")
        }
        dp.show(supportFragmentManager, "next_date")
    }

    private fun show(intent: Intent) {
        taskId = intent.getLongExtra(AlarmScheduler.EXTRA_TASK_ID, -1)
        val task = TaskDb.get(this).get(taskId)
        if (task == null || task.done) { finish(); return }
        shownDue = task.dueAt
        findViewById<TextView>(R.id.title).text = task.title
        val due = getString(R.string.alarm_due, TaskAdapter.friendlyTime(task.dueAt))
        findViewById<TextView>(R.id.due).text = if (task.checklist.isEmpty()) due
        else due + "\n" + getString(R.string.alarm_checklist, task.checklist.count { it.done }, task.checklist.size)
        showChecklist(task)
        findViewById<TextView>(R.id.notes).apply {
            text = task.notes
            // Phone numbers, emails and links open with a tap; long-press to copy.
            android.text.util.Linkify.addLinks(this, android.text.util.Linkify.ALL)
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
