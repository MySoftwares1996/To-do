package com.mysoftwares.todo

import android.content.Intent
import android.media.RingtoneManager
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog

/** Settings → Alarms & snooze: sound, ring length, snooze buttons, tomorrow time, important repeat. */
class AlarmSettingsActivity : BaseActivity() {
    private lateinit var list: IosList

    private val soundPickerHigh = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == RESULT_OK) {
            @Suppress("DEPRECATION")
            val uri = r.data?.getParcelableExtra<android.net.Uri>(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
            AlarmPrefs.setSoundHigh(this, uri)
            render()
        }
    }

    private val soundPicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == RESULT_OK) {
            @Suppress("DEPRECATION")
            val uri = r.data?.getParcelableExtra<android.net.Uri>(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
            AlarmPrefs.setSound(this, uri)
            render()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_list)
        setTitle(R.string.set_alarms_snooze)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        list = IosList(this, findViewById(R.id.content))
        render()
    }

    private fun timeText(minutes: Int): String = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(
        java.util.Date(java.time.LocalDate.now().atTime(minutes / 60, minutes % 60)
            .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli())
    )

    private fun render() {
        list.clear()
        list.label(getString(R.string.set_sound))
        val sound = list.group()
        sound.row(getString(R.string.msg_alarm_sound), (if (AlarmPrefs.vibrateOnly(this)) getString(R.string.set_off) else soundName()) + " ›") { pickSound() }
        sound.row(getString(R.string.snd_high), soundNameHigh() + " ›") { pickSoundHigh() }
        sound.switchRow(getString(R.string.msg_vibrate_only), null, AlarmPrefs.vibrateOnly(this)) { on ->
            AlarmPrefs.setVibrateOnly(this, on); render()
        }
        sound.switchRow(getString(R.string.snd_rise), getString(R.string.snd_rise_hint), AlarmPrefs.riseVolume(this)) { on ->
            AlarmPrefs.setRiseVolume(this, on)
        }
        sound.row(getString(R.string.snd_volume), "${AlarmPrefs.ringVolume(this)} % ›") {
            val choices = intArrayOf(10, 25, 50, 75, 100)
            val cur = AlarmPrefs.ringVolume(this)
            androidx.appcompat.app.AlertDialog.Builder(this).setTitle(R.string.snd_volume)
                .setSingleChoiceItems(choices.map { "$it %" }.toTypedArray(), choices.indexOfFirst { it >= cur }.coerceAtLeast(0)) { d, i ->
                    AlarmPrefs.setRingVolume(this, choices[i]); d.dismiss(); render()
                    if (choices[i] < 50) TopToast.show(this, getString(R.string.snd_volume_low), long = true)
                }.setNegativeButton(R.string.msg_later, null).show()
        }
        sound.row(getString(R.string.msg_ring_for), "${AlarmPrefs.ringMinutes(this)} min ›") {
            pickMinutes(getString(R.string.msg_ring_for), AlarmPrefs.RING_CHOICES, AlarmPrefs.ringMinutes(this)) {
                AlarmPrefs.setRingMinutes(this, it); render()
            }
        }

        list.label(getString(R.string.msg_snooze_buttons))
        val snooze = list.group()
        snooze.row(getString(R.string.set_snooze_buttons_long),
            "${AlarmPrefs.label(AlarmPrefs.snooze1(this))} · ${AlarmPrefs.label(AlarmPrefs.snooze2(this))} ›") { chooseSnooze() }
        snooze.row(getString(R.string.set_morning), timeText(AlarmPrefs.morningMinutes(this)) + " ›") { pickMorning() }

        // Working hours: Reschedule offers free times only inside them
        list.label(getString(R.string.work_section))
        val work = list.group()
        work.row(getString(R.string.work_start), timeText(AlarmPrefs.workStartMinutes(this)) + " ›") { pickWorkTime(start = true) }
        work.row(getString(R.string.work_end), timeText(AlarmPrefs.workEndMinutes(this)) + " ›") { pickWorkTime(start = false) }
        list.footer(getString(R.string.work_footer))

        // Space reminders apart
        list.label(getString(R.string.gap_section))
        list.group().row(
            getString(R.string.gap_title),
            (if (AlarmPrefs.gapMinutes(this) == 0) getString(R.string.set_off) else "${AlarmPrefs.gapMinutes(this)} min") + " ›"
        ) {
            val opts = AlarmPrefs.GAP_CHOICES
            AlertDialog.Builder(this)
                .setTitle(getString(R.string.gap_title))
                .setSingleChoiceItems(
                    opts.map { if (it == 0) getString(R.string.set_off) else "$it min" }.toTypedArray(),
                    opts.indexOf(AlarmPrefs.gapMinutes(this))
                ) { d, i -> AlarmPrefs.setGapMinutes(this, opts[i]); d.dismiss(); render() }
                .show()
        }
        list.footer(getString(R.string.gap_footer))
        list.group().row(getString(R.string.respace_title), "›") { respaceExisting() }
        val together = list.group()
        together.row(
            getString(R.string.group_title),
            (if (AlarmPrefs.groupMinutes(this) == 0) getString(R.string.set_off) else "${AlarmPrefs.groupMinutes(this)} min") + " ›"
        ) {
            val opts = AlarmPrefs.GROUP_CHOICES
            AlertDialog.Builder(this)
                .setTitle(getString(R.string.group_title))
                .setSingleChoiceItems(
                    opts.map { if (it == 0) getString(R.string.set_off) else "$it min" }.toTypedArray(),
                    opts.indexOf(AlarmPrefs.groupMinutes(this))
                ) { d, i -> AlarmPrefs.setGroupMinutes(this, opts[i]); d.dismiss(); render() }
                .show()
        }
        together.row(
            getString(R.string.hold_title),
            (if (AlarmPrefs.maxHoldMinutes(this) == 0) getString(R.string.hold_no_limit) else "${AlarmPrefs.maxHoldMinutes(this)} min") + " ›"
        ) {
            val opts = AlarmPrefs.MAX_HOLD_CHOICES
            AlertDialog.Builder(this)
                .setTitle(getString(R.string.hold_title))
                .setSingleChoiceItems(
                    opts.map { if (it == 0) getString(R.string.hold_no_limit) else "$it min" }.toTypedArray(),
                    opts.indexOf(AlarmPrefs.maxHoldMinutes(this))
                ) { d, i -> AlarmPrefs.setMaxHoldMinutes(this, opts[i]); d.dismiss(); render() }
                .show()
        }
        list.footer(getString(R.string.group_footer))

        // Quiet hours
        list.label(getString(R.string.quiet_section))
        val quiet = list.group()
        quiet.switchRow(getString(R.string.quiet_switch), getString(R.string.quiet_hint), AlarmPrefs.quietOn(this)) { on ->
            AlarmPrefs.setQuietOn(this, on); render()
        }
        if (AlarmPrefs.quietOn(this)) {
            quiet.row(getString(R.string.quiet_from), timeText(AlarmPrefs.quietFrom(this)) + " ›") { pickQuiet(true) }
            quiet.row(getString(R.string.quiet_to), timeText(AlarmPrefs.quietTo(this)) + " ›") { pickQuiet(false) }
        }

        list.label(getString(R.string.set_important_tasks))
        list.group().row(getString(R.string.set_remind_again_every), "${AlarmPrefs.nagMinutes(this)} min ›") {
            pickMinutes(getString(R.string.set_remind_again_every), AlarmPrefs.NAG_CHOICES, AlarmPrefs.nagMinutes(this)) {
                AlarmPrefs.setNagMinutes(this, it); render()
            }
        }
        list.label(getString(R.string.badge_section))
        list.group().switchRow(getString(R.string.badge_switch), getString(R.string.badge_hint), AlarmPrefs.badgeOn(this)) { on ->
            AlarmPrefs.setBadgeOn(this, on)
            AppExecutors.io.execute { Notifications.updateBadge(this) }
        }

        list.label(getString(R.string.summary_section))
        val summary = list.group()
        summary.switchRow(getString(R.string.summary_switch), getString(R.string.summary_hint), AlarmPrefs.summaryOn(this)) { on ->
            AlarmPrefs.setSummaryOn(this, on); AlarmScheduler.scheduleSummary(this); render()
        }
        if (AlarmPrefs.summaryOn(this)) summary.row(getString(R.string.summary_time), timeText(AlarmPrefs.summaryMinutes(this)) + " ›") {
            val m = AlarmPrefs.summaryMinutes(this)
            val picker = com.google.android.material.timepicker.MaterialTimePicker.Builder()
                .setTimeFormat(
                    if (android.text.format.DateFormat.is24HourFormat(this)) com.google.android.material.timepicker.TimeFormat.CLOCK_24H
                    else com.google.android.material.timepicker.TimeFormat.CLOCK_12H
                )
                .setHour(m / 60).setMinute(m % 60)
                .setTitleText(getString(R.string.summary_time))
                .build()
            picker.addOnPositiveButtonClickListener {
                AlarmPrefs.setSummaryMinutes(this, picker.hour * 60 + picker.minute)
                AlarmScheduler.scheduleSummary(this); render()
            }
            picker.show(supportFragmentManager, "summary")
        }

        list.footer(getString(R.string.set_alarm_footer))
    }

    private fun pickSound() {
        soundPicker.launch(
            Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
                .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM)
                .putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, getString(R.string.msg_alarm_sound))
                .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
                .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
                .putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, AlarmPrefs.sound(this) ?: Notifications.alarmSound())
        )
    }

    private fun pickQuiet(from: Boolean) {
        val m = if (from) AlarmPrefs.quietFrom(this) else AlarmPrefs.quietTo(this)
        val picker = com.google.android.material.timepicker.MaterialTimePicker.Builder()
            .setTimeFormat(
                if (android.text.format.DateFormat.is24HourFormat(this)) com.google.android.material.timepicker.TimeFormat.CLOCK_24H
                else com.google.android.material.timepicker.TimeFormat.CLOCK_12H
            )
            .setHour(m / 60).setMinute(m % 60)
            .setTitleText(getString(if (from) R.string.quiet_from else R.string.quiet_to))
            .build()
        picker.addOnPositiveButtonClickListener {
            val v = picker.hour * 60 + picker.minute
            if (from) AlarmPrefs.setQuiet(this, v, AlarmPrefs.quietTo(this)) else AlarmPrefs.setQuiet(this, AlarmPrefs.quietFrom(this), v)
            render()
        }
        picker.show(supportFragmentManager, "quiet")
    }

    private fun soundNameHigh(): String {
        val uri = AlarmPrefs.soundHigh(this) ?: return getString(R.string.snd_same)
        return runCatching { RingtoneManager.getRingtone(this, uri)?.getTitle(this) }.getOrNull() ?: getString(R.string.set_custom)
    }

    private fun pickSoundHigh() {
        soundPickerHigh.launch(
            Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
                .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM)
                .putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, getString(R.string.snd_high))
                .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true) // "silent" = use the normal sound
                .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
                .putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, AlarmPrefs.soundHigh(this))
        )
    }

    private fun soundName(): String {
        val uri = AlarmPrefs.sound(this) ?: return getString(R.string.set_default)
        return runCatching { RingtoneManager.getRingtone(this, uri)?.getTitle(this) }.getOrNull() ?: getString(R.string.set_custom)
    }

    private fun pickMinutes(title: String, choices: List<Int>, current: Int, onPick: (Int) -> Unit) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setSingleChoiceItems(choices.map { AlarmPrefs.label(it) }.toTypedArray(), choices.indexOf(current)) { d, i ->
                onPick(choices[i]); d.dismiss()
            }
            .show()
    }

    /** Time used by "Snooze until tomorrow" on the alarm screen. */
    /** Existing tasks that are closer than the gap: show what would move, then move them on "Move". */
    private fun respaceExisting() {
        val plan = Slots.planRespace(this)
        if (plan.isEmpty()) {
            AlertDialog.Builder(this).setTitle(getString(R.string.respace_title)).setMessage(getString(R.string.respace_none))
                .setPositiveButton(getString(R.string.ui_cancel), null).show()
            return
        }
        val fmt = java.text.SimpleDateFormat("EEE d MMM, h:mm a", java.util.Locale.getDefault())
        val lines = plan.take(12).joinToString("\n") { (t, m) ->
            "• ${t.title.take(34)}\n   ${fmt.format(java.util.Date(m.from))}  →  ${fmt.format(java.util.Date(m.to))}"
        } + if (plan.size > 12) "\n…" else ""
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.respace_found, plan.size, AlarmPrefs.gapMinutes(this)))
            .setMessage(lines)
            .setPositiveButton(getString(R.string.respace_move)) { _, _ ->
                Slots.applyRespace(this, plan)
                TopToast.show(this, getString(R.string.respace_done, plan.size), long = true)
            }
            .setNegativeButton(getString(R.string.ui_cancel), null)
            .show()
    }

    private fun pickWorkTime(start: Boolean) {
        val m = if (start) AlarmPrefs.workStartMinutes(this) else AlarmPrefs.workEndMinutes(this)
        val picker = com.google.android.material.timepicker.MaterialTimePicker.Builder()
            .setTimeFormat(
                if (android.text.format.DateFormat.is24HourFormat(this)) com.google.android.material.timepicker.TimeFormat.CLOCK_24H
                else com.google.android.material.timepicker.TimeFormat.CLOCK_12H
            )
            .setHour(m / 60).setMinute(m % 60)
            .setTitleText(getString(if (start) R.string.work_start else R.string.work_end))
            .build()
        picker.addOnPositiveButtonClickListener {
            val v = picker.hour * 60 + picker.minute
            val s0 = if (start) v else AlarmPrefs.workStartMinutes(this)
            val e0 = if (start) AlarmPrefs.workEndMinutes(this) else v
            // The day must have some length: the end stays at least an hour after the start.
            if (e0 - s0 >= 60) AlarmPrefs.setWorkHours(this, s0, e0)
            else TopToast.show(this, getString(R.string.work_too_short), long = true)
            render()
        }
        picker.show(supportFragmentManager, "work_time")
    }

    private fun pickMorning() {
        val m = AlarmPrefs.morningMinutes(this)
        val picker = com.google.android.material.timepicker.MaterialTimePicker.Builder()
            .setTimeFormat(
                if (android.text.format.DateFormat.is24HourFormat(this)) com.google.android.material.timepicker.TimeFormat.CLOCK_24H
                else com.google.android.material.timepicker.TimeFormat.CLOCK_12H
            )
            .setHour(m / 60).setMinute(m % 60)
            .setTitleText(getString(R.string.set_morning))
            .build()
        picker.addOnPositiveButtonClickListener {
            AlarmPrefs.setMorningMinutes(this, picker.hour * 60 + picker.minute); render()
        }
        picker.show(supportFragmentManager, "morning")
    }

    /** Pick the two quick snooze buttons shown on the alarm screen. */
    private fun chooseSnooze() {
        val choices = AlarmPrefs.SNOOZE_CHOICES
        pickMinutes(getString(R.string.msg_first_snooze_button), choices, AlarmPrefs.snooze1(this)) { first ->
            pickMinutes(getString(R.string.msg_second_snooze_button), choices.filter { it != first }, AlarmPrefs.snooze2(this)) { second ->
                AlarmPrefs.setSnooze(this, minOf(first, second), maxOf(first, second))
                render()
            }
        }
    }

    override fun onSupportNavigateUp(): Boolean { finish(); return true }
}
