package com.mysoftwares.todo

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * A full-screen alarm drawn directly on top of whatever app is open ("Display over other apps").
 * Android only shows a small banner for a full-screen notification while the phone is in use, and some phones
 * (OPPO, realme, Xiaomi…) also refuse to start a screen from the background. A window the app draws itself
 * works on every phone that allows the permission.
 */
object AlarmOverlay {
    private var view: View? = null

    private fun dp(c: Context, v: Int) = (v * c.resources.displayMetrics.density).toInt()

    /** The result of the last try, for Diagnostics: shows why a full-screen alarm did not appear. */
    fun note(c: Context, result: String) {
        val time = java.text.DateFormat.getTimeInstance(java.text.DateFormat.MEDIUM).format(java.util.Date())
        AlarmPrefs.prefs(c).edit().putString("overlay_last", "$time · $result").apply()
    }

    fun lastNote(c: Context): String = AlarmPrefs.prefs(c).getString("overlay_last", null) ?: ""

    fun dismiss(c: Context) {
        val v = view ?: return
        view = null
        runCatching { c.getSystemService(WindowManager::class.java).removeView(v) }
    }

    /** Shows (or replaces) the overlay for [taskId]. Must run on the main thread. */
    fun show(c: Context, taskId: Long) {
        val task = TaskDb.get(c).get(taskId) ?: return
        if (task.done) return
        dismiss(c)

        val stepIdx = AlarmPrefs.stepDue(c, taskId)
        val step = task.checklist.getOrNull(stepIdx)?.takeIf { stepIdx >= 0 && !it.done }

        fun button(text: String, bg: Int, fg: Int, onClick: () -> Unit) = TextView(c).apply {
            this.text = text
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(fg)
            setPadding(dp(c, 16), dp(c, 16), dp(c, 16), dp(c, 16))
            background = GradientDrawable().apply { cornerRadius = dp(c, 16).toFloat(); setColor(bg) }
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(c, 10) }
        }

        // Runs the change off the main thread, then closes the overlay; the service moves on to the next alarm.
        fun act(work: () -> Unit) {
            dismiss(c)
            AppExecutors.io.execute { runCatching(work) }
        }

        val s1 = AlarmPrefs.snooze1(c)
        val s2 = AlarmPrefs.snooze2(c)
        val due = task.dueAt.takeIf { it > 0 }
        // Some steps ticked but not all: the alarm screen asks for the next ring time instead of finishing the task.
        val partial = step == null && task.checklist.any { it.done } && !task.checklist.all { it.done }
        fun openScreen() {
            dismiss(c)
            runCatching {
                c.startActivity(
                    Intent(c, AlarmActivity::class.java).putExtra(AlarmScheduler.EXTRA_TASK_ID, taskId)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
                )
            }
        }

        val column = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(c, 24), dp(c, 56), dp(c, 24), dp(c, 40))
            addView(TextView(c).apply {
                text = if (step != null) c.getString(R.string.alarm_step_of, task.title)
                else (if (task.important) "⚠ " else "⏰ ") + TaskAdapter.friendlyTime(task.dueAt)
                textSize = 16f; setTextColor(Color.parseColor("#B8BECC")); gravity = Gravity.CENTER
            })
            addView(TextView(c).apply {
                text = step?.text ?: task.title
                textSize = 30f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE); gravity = Gravity.CENTER
                setPadding(0, dp(c, 16), 0, dp(c, 28))
            })
            val q = AlarmService.queuedCount()
            if (q > 0) addView(TextView(c).apply {
                text = c.getString(R.string.q_more_due, q); textSize = 14f
                setTextColor(Color.parseColor("#FFB04D")); gravity = Gravity.CENTER; setPadding(0, 0, 0, dp(c, 12))
            })
            addView(button(when {
                step != null -> c.getString(R.string.alarm_step_done)
                partial -> c.getString(R.string.alarm_next_ring)
                else -> c.getString(R.string.msg_done)
            }, Color.parseColor("#34C759"), Color.WHITE) {
                if (partial) openScreen()
                else act { if (step != null) TaskActions.stepDone(c, taskId, stepIdx) else TaskActions.done(c, taskId, due, offerUndo = true) }
            })
            addView(button(c.getString(R.string.n_snooze, AlarmPrefs.label(s1)), Color.parseColor("#2C3140"), Color.WHITE) {
                act { if (step != null) TaskActions.snoozeStep(c, taskId, stepIdx, s1) else TaskActions.snooze(c, taskId, s1) }
            })
            addView(button(c.getString(R.string.n_snooze, AlarmPrefs.label(s2)), Color.parseColor("#2C3140"), Color.WHITE) {
                act { if (step != null) TaskActions.snoozeStep(c, taskId, stepIdx, s2) else TaskActions.snooze(c, taskId, s2) }
            })
            addView(button(c.getString(R.string.overlay_open), Color.TRANSPARENT, Color.parseColor("#7DB2FF")) { openScreen() })
        }
        val root = FrameLayout(c).apply {
            setBackgroundColor(Color.parseColor("#F2101216"))
            isClickable = true // swallows taps so nothing underneath is pressed
            // Scrolls on small phones when the title is long or many alarms are waiting.
            addView(android.widget.ScrollView(c).apply {
                isFillViewport = true
                addView(column.apply { gravity = Gravity.CENTER_HORIZONTAL or Gravity.CENTER_VERTICAL },
                    FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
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
}
