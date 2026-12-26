package com.mysoftwares.todo

import android.app.Activity
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import com.google.android.material.color.MaterialColors
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Day-wise time slots: pick a day, see its slots inside the working hours, and tap a free one.
 * A slot another task already has shows that task's name and cannot be chosen.
 */
class DayPlanner(
    private val activity: Activity,
    private val excludeId: Long,
    private var current: LocalDateTime,
    private val onPick: (LocalDateTime) -> Unit,
    private val onExactTime: (LocalDate) -> Unit,
) {
    private var day: LocalDate = current.toLocalDate()
    private val zone = ZoneId.systemDefault()
    private val d = activity.resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()
    private lateinit var dialog: AlertDialog
    private lateinit var dayLabel: TextView
    private lateinit var info: TextView
    private lateinit var rows: LinearLayout
    private val accent = MaterialColors.getColor(activity.window.decorView, androidx.appcompat.R.attr.colorPrimary)
    private val secondary = ContextCompat.getColor(activity, R.color.ios_secondary)
    private val label = ContextCompat.getColor(activity, R.color.ios_label)

    fun show() {
        val root = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), 0) }
        val nav = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        fun arrow(text: String, delta: Long) = TextView(activity).apply {
            this.text = text; textSize = 26f; gravity = Gravity.CENTER; setTextColor(accent)
            setOnClickListener { day = day.plusDays(delta); render() }
        }
        nav.addView(arrow("‹", -1), LinearLayout.LayoutParams(dp(48), dp(48)))
        dayLabel = TextView(activity).apply {
            textSize = 17f; gravity = Gravity.CENTER; setTextColor(label); typeface = Typeface.DEFAULT_BOLD
            setOnClickListener { pickDay() }
        }
        nav.addView(dayLabel, LinearLayout.LayoutParams(0, dp(48), 1f))
        nav.addView(arrow("›", 1), LinearLayout.LayoutParams(dp(48), dp(48)))
        root.addView(nav)
        info = TextView(activity).apply { textSize = 12.5f; setTextColor(secondary); gravity = Gravity.CENTER; setPadding(0, 0, 0, dp(6)) }
        root.addView(info)
        rows = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(activity).apply { addView(rows) }
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(380)))
        dialog = AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.plan_title))
            .setView(root)
            .setNeutralButton(activity.getString(R.string.plan_exact)) { _, _ -> onExactTime(day) }
            .setNegativeButton(activity.getString(R.string.ui_cancel), null)
            .show()
        render()
        // Start the list at the chosen time, not at the top of the day.
        scroll.post { (0 until rows.childCount).firstOrNull { rows.getChildAt(it).tag == "current" }
            ?.let { scroll.scrollTo(0, maxOf(0, rows.getChildAt(it).top - dp(96))) } }
    }

    private fun pickDay() {
        val picker = com.google.android.material.datepicker.MaterialDatePicker.Builder.datePicker()
            .setTitleText(activity.getString(R.string.msg_select_date))
            .setSelection(day.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
            .build()
        picker.addOnPositiveButtonClickListener { ms ->
            day = Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate(); render()
        }
        (activity as androidx.fragment.app.FragmentActivity).let { picker.show(it.supportFragmentManager, "plan_day") }
    }

    private fun render() {
        val today = LocalDate.now()
        dayLabel.text = when (day) {
            today -> activity.getString(R.string.resched_today)
            today.plusDays(1) -> activity.getString(R.string.resched_tomorrow)
            else -> ""
        }.let { rel -> (if (rel.isEmpty()) "" else "$rel · ") + java.time.format.DateTimeFormatter.ofPattern("EEE, d MMM", java.util.Locale.getDefault()).format(day) }
        val startMin = AlarmPrefs.workStartMinutes(activity)
        val endMin = AlarmPrefs.workEndMinutes(activity)
        val slotMin = Slots.slotMinutes(activity)
        val off = !WorkDays.isWorkingDay(day)
        info.text = if (off) activity.getString(R.string.plan_off_day)
        else activity.getString(R.string.plan_info, timeText(startMin), timeText(endMin), slotMin)
        val pending = TaskDb.get(activity).all().filter { !it.done && it.id != excludeId }
        val now = System.currentTimeMillis()
        val slotMs = slotMin * 60_000L
        val dayStart = day.atStartOfDay(zone).toInstant().toEpochMilli() - slotMs
        val dayEnd = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() + slotMs
        rows.removeAllViews()
        if (off) { rows.addView(note(activity.getString(R.string.plan_off_hint))) }
        val near = pending.filter { it.alarmAt in dayStart..dayEnd } // only this day's tasks matter
        Slots.grid(startMin, endMin, slotMin).forEach { m ->
            val at = day.atTime(m / 60, m % 60).atZone(zone).toInstant().toEpochMilli()
            val clash = near.filter { Slots.blocks(it.alarmAt, at, slotMs) }.minByOrNull { kotlin.math.abs(it.alarmAt - at) }
            val mine = current.toLocalDate() == day && current.hour * 60 + current.minute == m
            val past = at <= now
            rows.addView(row(timeText(m), when {
                mine -> activity.getString(R.string.plan_this_task)
                clash != null -> clash.title + "  ·  " + timeOf(clash.alarmAt)
                past -> activity.getString(R.string.plan_passed)
                else -> activity.getString(R.string.plan_free)
            }, free = clash == null && !past && !mine || mine, mine = mine) {
                onPick(LocalDateTime.of(day, java.time.LocalTime.of(m / 60, m % 60))); dialog.dismiss()
            }.also { if (mine) it.tag = "current" })
        }
    }

    private fun note(text: String) = TextView(activity).apply {
        this.text = text; textSize = 13f; setTextColor(secondary); setPadding(dp(4), dp(4), dp(4), dp(8))
    }

    private fun row(time: String, what: String, free: Boolean, mine: Boolean, onTap: () -> Unit): View =
        LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), 0, dp(4), 0)
            minimumHeight = dp(46)
            addView(TextView(activity).apply {
                text = time; textSize = 16f; typeface = Typeface.DEFAULT_BOLD
                setTextColor(if (free) label else secondary)
            }, LinearLayout.LayoutParams(dp(92), ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(TextView(activity).apply {
                text = if (mine) "✓ $what" else what; textSize = 14.5f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(if (mine) accent else if (free) accent else secondary)
                if (!free) alpha = 0.8f
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (free) { isClickable = true; setOnClickListener { it.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY); onTap() } }
            // thin divider look
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(if (mine) 0x1A007AFF else 0); setStroke(0, 0)
            }
        }

    private fun timeText(min: Int): String = timeOf(day.atTime(min / 60, min % 60).atZone(zone).toInstant().toEpochMilli())
    private fun timeOf(ms: Long): String = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(ms))
}
