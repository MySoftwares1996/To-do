package com.mysoftwares.todo

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.text.format.DateFormat
import android.view.Menu
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SwitchCompat
import androidx.appcompat.widget.Toolbar
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.google.android.material.color.MaterialColors
import com.google.android.material.datepicker.CalendarConstraints
import com.google.android.material.datepicker.DateValidatorPointForward
import com.google.android.material.datepicker.MaterialDatePicker
import com.google.android.material.timepicker.MaterialTimePicker
import com.google.android.material.timepicker.TimeFormat
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/** Task form: Cancel in the bar, one save button at the bottom, grouped rows, Android date and clock pickers. */
class EditTaskActivity : BaseActivity() {
    override val wrapWithToolbar = false // this screen has its own Cancel | Title | Add bar

    private var existing: Task? = null
    private var whenAt: LocalDateTime = LocalDateTime.now().plusHours(1).truncatedTo(ChronoUnit.HOURS)
    private var repeatIndex = 0
    private val advances = mutableSetOf<Int>()
    private var remindType = RemindType.ALARM
    private var priority = Priority.NONE
    private var workdayIndex = 0
    /** "More options" (reminders, priority, important) open or closed. */
    private var moreOpen = false
    /** Colour labels and attached files of the task being edited. */
    private val labels = mutableListOf<String>()
    private val attachments = mutableListOf<String>()
    /** Files copied in during this edit (deleted again if the edit is cancelled)… */
    private val addedFiles = mutableListOf<String>()
    /** …and files removed during this edit (deleted for good when saved). */
    private val removedFiles = mutableListOf<String>()
    private lateinit var rowLabels: View
    private val pickFile = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        AppExecutors.net.execute { // a 25 MB file takes a moment: the form stays usable
            val stored = Attachments.import(this, uri)
            runOnUiThread {
                when {
                    stored == null -> if (!isDestroyed) TopToast.show(this, getString(R.string.att_failed), long = true)
                    isDestroyed || isFinishing -> Attachments.delete(this, stored)
                    else -> { attachments += stored; addedFiles += stored; renderAttachments() }
                }
            }
        }
    }
    /** Month-end / quarter-end: days before the last day (0 = last day). */
    private var endOffset = 0
    /** Checklist being edited. */
    private val items = mutableListOf<CheckItem>()

    private lateinit var title: EditText
    private lateinit var notes: EditText
    private lateinit var important: SwitchCompat
    private lateinit var whenDate: TextView
    private lateinit var whenTime: TextView
    private lateinit var rowRepeat: View
    private lateinit var rowEarly: View
    private lateinit var rowWorkday: View
    private lateinit var rowPriority: View


    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_edit)

        title = findViewById(R.id.title)
        notes = findViewById(R.id.notes)
        title.filters += android.text.InputFilter.LengthFilter(TaskDb.MAX_TITLE)
        notes.filters += android.text.InputFilter.LengthFilter(TaskDb.MAX_NOTES)
        important = findViewById(R.id.important)
        whenDate = findViewById(R.id.when_date)
        whenTime = findViewById(R.id.when_time)
        rowRepeat = findViewById(R.id.row_repeat)
        rowEarly = findViewById(R.id.row_early)
        rowWorkday = findViewById(R.id.row_workday)
        rowPriority = findViewById(R.id.row_priority)
        rowLabels = findViewById(R.id.row_labels)
        setupRow(rowLabels, R.drawable.ic_tag, R.color.ios_teal, getString(R.string.lbl_title), chevron = true)
        rowLabels.setOnClickListener { chooseLabels() }

        softIcon(findViewById(R.id.when_icon), R.color.ios_red)
        softIcon(findViewById(R.id.remind_icon), R.color.brand)
        setupRow(rowRepeat, R.drawable.ic_repeat, R.color.ios_gray, getString(R.string.msg_repeat), chevron = true)
        setupRow(rowEarly, R.drawable.ic_bell_small, R.color.ios_indigo, getString(R.string.msg_early_reminders), chevron = true)
        setupRow(rowPriority, R.drawable.ic_priority, R.color.ios_red, getString(R.string.msg_priority), chevron = true)
        setupRow(rowWorkday, R.drawable.ic_calendar, R.color.ios_green, getString(R.string.msg_working_day), chevron = true)
        softIcon(findViewById(R.id.important_icon), R.color.ios_orange)

        val id = intent.getLongExtra(AlarmScheduler.EXTRA_TASK_ID, -1)
        existing = if (id > 0) TaskDb.get(this).get(id) else null

        val t = existing
        if (t != null) {
            findViewById<TextView>(R.id.bar_title).text = getString(R.string.msg_details)
            if (savedInstanceState == null) {
                title.setText(t.title)
                notes.setText(t.notes)
                important.isChecked = t.important
            }
            whenAt = LocalDateTime.ofInstant(Instant.ofEpochMilli(t.dueAt), ZoneId.systemDefault())
            repeatIndex = t.repeat.ordinal
            advances.addAll(t.advances)
            remindType = t.remindType
            priority = t.priority
            workdayIndex = t.workday.ordinal
            endOffset = t.endOffset
            if (savedInstanceState == null) {
                items.addAll(t.checklist)
                labels.addAll(t.labels)
                attachments.addAll(t.attachments)
            }
            findViewById<View>(R.id.delete_group).visibility = View.VISIBLE
            findViewById<View>(R.id.delete).setOnClickListener { confirmDelete() }
            findViewById<View>(R.id.template_save).setOnClickListener { saveAsTemplate() }
        } else {
            findViewById<TextView>(R.id.bar_title).text = getString(R.string.msg_new_task)
            if (savedInstanceState == null) {
                // A new task starts with the reminder choices of the last new task…
                val mem = FormMemory.load(this)
                important.isChecked = mem.important
                priority = mem.priority
                advances.addAll(mem.advances)
                remindType = mem.remind
                // …unless it comes from Quick add, a shared task or shared text.
                applyIncoming()
            }
            if (Templates.all(this).isNotEmpty()) {
                buildTemplateChips()
            }
            // Opened from the "Use a template" app shortcut
            if (savedInstanceState == null && (intent.getBooleanExtra("use_template", false) || intent.getStringExtra("use_template") == "true")) {
                if (Templates.all(this).isNotEmpty()) window.decorView.post { chooseTemplate() }
                else TopToast.show(this, getString(R.string.sc_no_templates), long = true)
            }
            title.requestFocus()
        }
        savedInstanceState?.let {
            whenAt = LocalDateTime.parse(it.getString("when"))
            repeatIndex = it.getInt("repeat")
            advances.clear(); advances.addAll(it.getIntArray("advances")?.toList().orEmpty())
            remindType = RemindType.valueOf(it.getString("remind") ?: "ALARM")
            priority = runCatching { Priority.valueOf(it.getString("priority") ?: "") }.getOrDefault(Priority.NONE)
            workdayIndex = it.getInt("workday")
            moreOpen = it.getBoolean("moreOpen")
            endOffset = it.getInt("endOffset")
            items.clear(); items.addAll(Checklist.fromJson(it.getString("checklist")))
            labels.clear(); labels.addAll(StrList.fromJson(it.getString("labels")))
            attachments.clear(); attachments.addAll(StrList.fromJson(it.getString("attachments")))
            addedFiles.clear(); addedFiles.addAll(StrList.fromJson(it.getString("addedFiles")))
            removedFiles.clear(); removedFiles.addAll(StrList.fromJson(it.getString("removedFiles")))
        }
        findViewById<View>(R.id.bar_cancel).setOnClickListener { cancelEdit() }
        findViewById<View>(R.id.save_big).setOnClickListener { save() }
        findViewById<View>(R.id.save_big).softPress(0.97f)
        updateSaveEnabled()
        renderChecklist()
        renderAttachments()
        showSelections()

        whenDate.setOnClickListener {
            val rep = Repeat.entries[repeatIndex]
            when {
                rep.usesEndOffset() -> chooseEndOffset()
                rep == Repeat.MONTH_WORKDAY -> chooseNth()
                else -> openPlanner()
            }
        }
        whenTime.setOnClickListener { pickTime() }
        rowRepeat.setOnClickListener { chooseRepeat() }
        rowWorkday.setOnClickListener {
            val rep = Repeat.entries[repeatIndex]
            val opts = WorkdayRule.choicesFor(rep)
            choose(
                getString(if (rep == Repeat.DAILY) R.string.wd_daily_title else R.string.msg_if_it_falls_on_a_weekly_off),
                opts.map { WorkdayRule.labelFor(it, rep, short = false) },
                opts.indexOf(WorkdayRule.entries[workdayIndex]).coerceAtLeast(0),
            ) { workdayIndex = opts[it].ordinal; showSelections() }
        }
        findViewById<View>(R.id.more_toggle).setOnClickListener {
            moreOpen = !moreOpen
            showSelections()
        }
        rowEarly.setOnClickListener { chooseAdvances() }
        rowPriority.setOnClickListener {
            choose(getString(R.string.msg_priority), Priority.entries.map { p -> if (p.marks.isEmpty()) p.label else "${p.label}   ${p.marks}" }, priority.ordinal) {
                priority = Priority.entries[it]; showSelections()
            }
        }
        val remindGroup = findViewById<com.google.android.material.button.MaterialButtonToggleGroup>(R.id.remind_group)
        remindGroup.check(if (remindType == RemindType.NOTIFICATION) R.id.remind_notification else R.id.remind_alarm)
        remindGroup.addOnButtonCheckedListener { _, btn, checked ->
            if (checked) { remindType = if (btn == R.id.remind_notification) RemindType.NOTIFICATION else RemindType.ALARM; showSelections() }
        }
        findViewById<View>(R.id.row_important).setOnClickListener { important.toggle() }
        important.setOnCheckedChangeListener { _, _ -> showSelections() }
        // Re-attach picker listeners after screen rotation.
        @Suppress("UNCHECKED_CAST")
        val oldDate = supportFragmentManager.findFragmentByTag("date") as? MaterialDatePicker<Long>
        oldDate?.let { attachDate(it) }
        (supportFragmentManager.findFragmentByTag("time") as? MaterialTimePicker)?.let { attachTime(it) }

        title.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) = updateSaveEnabled()
        })
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("when", whenAt.toString())
        outState.putBoolean("moreOpen", moreOpen)
        outState.putString("labels", StrList.toJson(labels))
        outState.putString("attachments", StrList.toJson(attachments))
        outState.putString("addedFiles", StrList.toJson(addedFiles))
        outState.putString("removedFiles", StrList.toJson(removedFiles))
        outState.putInt("repeat", repeatIndex)
        outState.putIntArray("advances", advances.toIntArray())
        outState.putString("remind", remindType.name)
        outState.putString("priority", priority.name)
        outState.putInt("workday", workdayIndex)
        outState.putInt("endOffset", endOffset)
        outState.putString("checklist", Checklist.toJson(items))
    }

    /** The save button is greyed out until a title is typed. */
    private fun updateSaveEnabled() {
        val ok = !title.text.isNullOrBlank()
        findViewById<View>(R.id.save_big).apply { isEnabled = ok; alpha = if (ok) 1f else 0.5f }
        updateBigSave()
    }

    private fun setupRow(row: View, icon: Int, color: Int, label: String, chevron: Boolean) {
        row.findViewById<ImageView>(R.id.row_icon).apply {
            setImageResource(icon)
            softIcon(this, color)
        }
        row.findViewById<TextView>(R.id.row_title).text = label
        row.findViewById<View>(R.id.row_chevron).visibility = if (chevron) View.VISIBLE else View.GONE
    }

    /** Coloured icon on a soft tint of the same colour. */
    private fun softIcon(v: ImageView, colorRes: Int) {
        val c = ContextCompat.getColor(this, colorRes)
        v.imageTintList = android.content.res.ColorStateList.valueOf(c)
        v.background.mutate().setTint(ColorUtils.compositeColors(ColorUtils.setAlphaComponent(c, 0x22), ContextCompat.getColor(this, R.color.ios_cell)))
    }

    private fun setValue(row: View, value: String, accent: Boolean) {
        row.findViewById<TextView>(R.id.row_value).apply {
            text = value
            setTextColor(
                if (accent) MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary)
                else ContextCompat.getColor(context, R.color.ios_secondary)
            )
        }
    }



    /** Android calendar date picker. */
    /** Day-wise time slots: free slots of a day inside the working hours; "Pick exact time…" opens the clock. */
    private fun openPlanner() {
        DayPlanner(this, existing?.id ?: -1, whenAt, onPick = { whenAt = it; showSelections() }, onExactTime = { d ->
            whenAt = LocalDateTime.of(d, whenAt.toLocalTime()); showSelections()
            pickTime()
        }).show()
    }

    private fun pickDate() {
        val todayUtc = LocalDate.now().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val picker = MaterialDatePicker.Builder.datePicker()
            .setTitleText(getString(R.string.msg_select_date))
            .setSelection(whenAt.toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
            .setCalendarConstraints(
                CalendarConstraints.Builder().setValidator(DateValidatorPointForward.from(todayUtc)).build()
            )
            .build()
        attachDate(picker)
        picker.show(supportFragmentManager, "date")
    }

    private fun attachDate(picker: MaterialDatePicker<Long>) {
        picker.addOnPositiveButtonClickListener { sel ->
            val ms: Long = sel ?: return@addOnPositiveButtonClickListener
            val d = Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate()
            whenAt = LocalDateTime.of(d, whenAt.toLocalTime())
            showSelections()
        }
    }

    /** Android clock-dial time picker. */
    private fun pickTime() {
        val picker = MaterialTimePicker.Builder()
            .setTimeFormat(if (DateFormat.is24HourFormat(this)) TimeFormat.CLOCK_24H else TimeFormat.CLOCK_12H)
            .setInputMode(MaterialTimePicker.INPUT_MODE_CLOCK)
            .setHour(whenAt.hour)
            .setMinute(whenAt.minute)
            .setTitleText(getString(R.string.msg_select_time))
            .build()
        attachTime(picker)
        picker.show(supportFragmentManager, "time")
    }

    private fun attachTime(picker: MaterialTimePicker) {
        picker.addOnPositiveButtonClickListener {
            whenAt = whenAt.withHour(picker.hour).withMinute(picker.minute).withSecond(0).withNano(0)
            showSelections()
        }
    }

    private fun chooseAdvances() {
        val options = ADVANCE_OPTIONS.filter { it.first > 0 }
        val checked = options.map { it.first in advances }.toBooleanArray()
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.msg_early_reminders))
            .setMultiChoiceItems(options.map { it.second }.toTypedArray(), checked) { _, i, on -> checked[i] = on }
            .setPositiveButton(getString(R.string.msg_ok)) { _, _ ->
                advances.clear()
                options.forEachIndexed { i, o -> if (checked[i]) advances.add(o.first) }
                showSelections()
            }
            .setNegativeButton(getString(R.string.ui_cancel), null)
            .show()
    }

    /** Everyday choices first; every N days, Nth working day and the rest sit behind "Custom…". */
    private fun chooseRepeat() {
        val simple = listOf(Repeat.NONE, Repeat.DAILY, Repeat.WEEKLY, Repeat.MONTHLY)
        val custom = getString(R.string.rep_custom)
        val current = Repeat.entries[repeatIndex]
        choose(
            getString(R.string.msg_repeat),
            simple.map { it.label } + custom,
            simple.indexOf(current).let { if (it < 0) simple.size else it },
        ) { i ->
            if (i < simple.size) applyRepeat(simple[i].ordinal)
            else choose(getString(R.string.msg_repeat), Repeat.entries.map { it.label }, repeatIndex) { applyRepeat(it) }
        }
    }

    private fun applyRepeat(it: Int) {
        val wasDaily = Repeat.entries[repeatIndex] == Repeat.DAILY
        val oldRep = Repeat.entries[repeatIndex]
        repeatIndex = it
        // Keep the working-day choice valid for the new repeat (daily defaults to working days only).
        val rep = Repeat.entries[it]
        if ((rep == Repeat.DAILY && !wasDaily) || WorkdayRule.entries[workdayIndex] !in WorkdayRule.choicesFor(rep))
            workdayIndex = (if (rep == Repeat.DAILY) WorkdayRule.SKIP else WorkdayRule.SAME_DAY).ordinal
        // The number means something different for each repeat: start from a sensible value.
        if (rep != oldRep) endOffset = when (rep) {
            Repeat.MONTH_WORKDAY -> 1
            Repeat.EVERY_N_DAYS, Repeat.EVERY_N_WEEKS -> 2
            else -> 0
        }
        showSelections()
        when (rep) {
            Repeat.EVERY_N_DAYS, Repeat.EVERY_N_WEEKS -> chooseInterval(rep)
            Repeat.MONTH_WORKDAY -> chooseNth()
            else -> {}
        }
    }

    private fun choose(titleText: String, items: List<String>, selected: Int, onPick: (Int) -> Unit) {
        AlertDialog.Builder(this)
            .setTitle(titleText)
            .setSingleChoiceItems(items.toTypedArray(), selected) { d, which -> onPick(which); d.dismiss() }
            .show() // tap a choice to pick it, tap outside to close
    }

    /** Today / Tomorrow / Next working day / Pick date, plus the big save button text. */
    private fun updateQuickDates() {
        val box = findViewById<android.widget.LinearLayout>(R.id.quick_dates)
        box.removeAllViews()
        val d = resources.displayMetrics.density
        val today = LocalDate.now()
        val day = whenAt.toLocalDate()
        val next = AlarmPrefs.nextWorkingDay()
        val opts = listOf(
            Triple(getString(R.string.qd_today), today, true),
            Triple(getString(R.string.qd_tomorrow), today.plusDays(1), true),
            Triple(getString(R.string.qd_next_work), next, next != today.plusDays(1)),
        ).filter { it.third }
        var matched = false
        opts.forEach { (label, date, _) ->
            val on = day == date; if (on) matched = true
            box.addView(quickChip(label, on, d) { whenAt = LocalDateTime.of(date, whenAt.toLocalTime()); showSelections() })
        }
        box.addView(quickChip(getString(R.string.qd_pick), !matched, d) { pickDate() })
    }

    private fun updateBigSave() {
        val btn = findViewById<com.google.android.material.button.MaterialButton>(R.id.save_big)
        if (title.text.isNullOrBlank()) { btn.text = getString(R.string.qd_need_title); return }
        val ms = whenAt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val when0 = java.text.SimpleDateFormat("EEE d MMM, ", java.util.Locale.getDefault()).format(java.util.Date(ms)) +
            java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(ms))
        btn.text = if (existing != null) getString(R.string.qd_save_changes) else getString(R.string.qd_set_alarm, when0)
    }

    private fun quickChip(label: String, on: Boolean, d: Float, onTap: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 13.5f // the four of them fit side by side on most phones
        maxLines = 1
        val accent = MaterialColors.getColor(this@EditTaskActivity, androidx.appcompat.R.attr.colorPrimary, 0)
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        setPadding((12 * d).toInt(), (11 * d).toInt(), (12 * d).toInt(), (11 * d).toInt())
        setTextColor(if (on) accent else ContextCompat.getColor(context, R.color.ios_label))
        background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = 20 * d
            setColor(if (on) ColorUtils.setAlphaComponent(accent, 0x24) else ContextCompat.getColor(context, R.color.ios_cell))
        }
        layoutParams = android.widget.LinearLayout.LayoutParams(-2, -2).apply { marginEnd = (8 * d).toInt() }
        setOnClickListener { onTap() }
        softPress(0.94f)
    }

    private fun showSelections() {
        val ms = whenAt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        updateQuickDates()
        updateBigSave()
        // Short date; the year is shown only when it is not this year.
        val pattern = if (whenAt.year == LocalDate.now().year) "EEE, d MMM" else "EEE, d MMM yyyy"
        val rep0 = Repeat.entries[repeatIndex]
        whenDate.text = if (rep0.usesEndOffset()) endOffsetLabel(endOffset)
        else if (rep0 == Repeat.MONTH_WORKDAY) getString(R.string.rep_month_workday_fmt, ordinal(endOffset.coerceAtLeast(1)))
        else java.text.SimpleDateFormat(pattern, java.util.Locale.getDefault()).format(java.util.Date(ms))
        whenTime.text = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(ms))
        setValue(rowRepeat, if (repeatIndex == 0) getString(R.string.edit_never) else repeatText(Repeat.entries[repeatIndex], endOffset), accent = false)
        setValue(rowEarly, when (advances.size) {
            0 -> getString(R.string.edit_none)
            else -> advances.sorted().joinToString(", ") { m ->
                // short labels: "1 day, 2 days"
                ADVANCE_OPTIONS.firstOrNull { it.first == m }?.second?.removeSuffix(getString(R.string.edit_before_suffix))
                    ?: getString(R.string.edit_min, m)
            }
        }, accent = false)
        setValue(rowLabels, if (labels.isEmpty()) getString(R.string.edit_none) else labels.joinToString(", "), accent = false)
        setValue(rowPriority, if (priority == Priority.NONE) getString(R.string.edit_none) else "${priority.label} ${priority.marks}", accent = false)
        // For month-end / quarter-end show the next actual date, e.g. "Next: Fri, 28 Nov".
        val nextText = if (rep0 != Repeat.NONE) {
            val rule = if (rep0.usesWorkdayRule()) WorkdayRule.entries[workdayIndex] else WorkdayRule.SAME_DAY
            val next = Recurrence.nextAfter(startFor(rep0), rep0, System.currentTimeMillis(), rule, endOffset, keepThisPeriod = true)
            val fmt = java.text.SimpleDateFormat("EEE, d MMM", java.util.Locale.getDefault())
            // The date before any working-day move, to explain "moved from Sun, 29 Nov".
            val plain = Recurrence.nextAfter(startFor(rep0), rep0, (next ?: 0L) - 7L * 86_400_000L, WorkdayRule.SAME_DAY, endOffset)
            val moved = if (next != null && plain != null && fmt.format(java.util.Date(plain)) != fmt.format(java.util.Date(next)) &&
                kotlin.math.abs(plain - next) < 8L * 86_400_000L
            ) getString(R.string.edit_moved_from, fmt.format(java.util.Date(plain))) else ""
            next?.let { getString(R.string.edit_next, fmt.format(java.util.Date(it)) + moved) + " " }.orEmpty()
        } else ""
        // Another reminder is too close: the form says where this one will be set.
        val gapMin = AlarmPrefs.gapMinutes(this)
        val moveTo = if (gapMin <= 0 || rep0.dateFromRule() || ms <= System.currentTimeMillis() ||
            (existing != null && existing?.dueAt == ms)) 0L else {
            val adj = AlarmPrefs.spaced(this, ms, existing?.id ?: -1, group = false)
            val z = ZoneId.systemDefault()
            if (adj != ms && Instant.ofEpochMilli(adj).atZone(z).toLocalDate() == Instant.ofEpochMilli(ms).atZone(z).toLocalDate()) adj else 0L
        }
        val clash = if (moveTo != 0L)
            getString(R.string.gap_hint, java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(moveTo)), gapMin) + " "
        else ""
        findViewById<TextView>(R.id.important_note).text = clash + nextText +
            getString(if (remindType == RemindType.ALARM) R.string.edit_note_alarm else R.string.edit_note_notification) + " " +
                getString(R.string.edit_note_important, AlarmPrefs.nagMinutes(this)) +
                if (advances.isNotEmpty()) " " + getString(R.string.edit_note_early, EarlyChime.TIMES) else ""
        // The whole form is always shown: no "More options" folding.
        findViewById<View>(R.id.more_box).visibility = View.VISIBLE
        findViewById<View>(R.id.more_toggle).visibility = View.GONE
        findViewById<View>(R.id.more_summary).visibility = View.GONE
        val rep = Repeat.entries[repeatIndex]
        val showWorkday = rep.usesWorkdayRule()
        findViewById<View>(R.id.workday_wrap).visibility = if (showWorkday) View.VISIBLE else View.GONE
        setValue(rowWorkday, WorkdayRule.labelFor(WorkdayRule.entries[workdayIndex], rep, short = true), accent = false)
        findViewById<TextView>(R.id.workday_note).apply {
            visibility = if (showWorkday) View.VISIBLE else View.GONE
            text = getString(R.string.edit_weekly_off_note, WorkDays.offDays.label)
        }
    }

    // ---- Templates ----

    private fun saveAsTemplate() {
        val name = title.text?.toString()?.trim().orEmpty()
        if (name.isEmpty()) { title.requestFocus(); return }
        val rep = Repeat.entries[repeatIndex]
        Templates.save(this, Templates.Template(
            title = name,
            notes = notes.text?.toString()?.trim().orEmpty(),
            repeat = rep,
            important = important.isChecked,
            priority = priority,
            advances = advances.sorted(),
            remindType = remindType,
            workday = if (rep.usesWorkdayRule()) WorkdayRule.entries[workdayIndex] else WorkdayRule.SAME_DAY,
            endOffset = if (rep.usesParam()) endOffset else 0,
            checklist = items.map { it.text.trim() }.filter { it.isNotEmpty() },
            minutes = whenAt.hour * 60 + whenAt.minute,
        ))
        TopToast.show(this, getString(R.string.tpl_saved, name))
    }

    /** One-tap template chips above the title (new tasks); the last chip opens the full list. */
    private fun buildTemplateChips() {
        val group = findViewById<View>(R.id.template_group)
        val box = findViewById<android.widget.LinearLayout>(R.id.template_chips)
        val list = Templates.all(this)
        box.removeAllViews()
        group.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
        val gap = (8 * resources.displayMetrics.density).toInt()
        fun chip(text: String, onTap: () -> Unit) = com.google.android.material.chip.Chip(this).apply {
            this.text = text
            setOnClickListener { onTap() }
        }.also { box.addView(it, android.widget.LinearLayout.LayoutParams(
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = gap }) }
        list.take(6).forEach { t -> chip(t.title) { applyTemplate(t) } }
        chip("⋯") { chooseTemplate() }
    }

    private fun chooseTemplate() {
        val list = Templates.all(this)
        if (list.isEmpty()) return
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.tpl_choose))
            .setItems(list.map { t ->
                t.title + if (t.checklist.isNotEmpty()) "  ·  ☑ ${t.checklist.size}" else ""
            }.toTypedArray()) { _, i -> applyTemplate(list[i]) }
            .setNeutralButton(getString(R.string.tpl_delete)) { _, _ -> deleteTemplate() }
            .setNegativeButton(getString(R.string.ui_cancel), null)
            .show()
    }

    private fun deleteTemplate() {
        val list = Templates.all(this)
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.tpl_delete))
            .setItems(list.map { it.title }.toTypedArray()) { _, i ->
                Templates.delete(this, list[i].title)
                buildTemplateChips()
            }
            .setNegativeButton(getString(R.string.ui_cancel), null)
            .show()
    }

    private fun applyTemplate(t: Templates.Template) {
        title.setText(t.title)
        notes.setText(t.notes)
        important.isChecked = t.important
        repeatIndex = t.repeat.ordinal
        priority = t.priority
        advances.clear(); advances.addAll(t.advances)
        remindType = t.remindType
        workdayIndex = t.workday.ordinal
        endOffset = t.endOffset
        whenAt = whenAt.toLocalDate().atTime(t.minutes / 60, t.minutes % 60)
        items.clear(); items.addAll(t.checklist.map { CheckItem(it) })
        showSelections()
        renderChecklist()
        updateSaveEnabled()
    }

    /** Quick add, a task shared from another phone, or text shared from another app. */
    private fun applyIncoming() {
        val json = intent.getStringExtra("import_task_json")
        if (json != null) {
            val t = runCatching { Backup.fromJson(json).firstOrNull() }.getOrNull() ?: return
            title.setText(t.title); notes.setText(t.notes)
            important.isChecked = t.important
            repeatIndex = t.repeat.ordinal; priority = t.priority
            advances.clear(); advances.addAll(t.advances)
            remindType = t.remindType; workdayIndex = t.workday.ordinal; endOffset = t.endOffset
            items.clear(); items.addAll(t.checklist.map { it.copy(done = false) })
            labels.clear(); labels.addAll(t.labels)
            val due = LocalDateTime.ofInstant(Instant.ofEpochMilli(t.dueAt), ZoneId.systemDefault())
            whenAt = if (due.isAfter(LocalDateTime.now())) due else LocalDateTime.now().plusHours(1).truncatedTo(ChronoUnit.HOURS)
            return
        }
        val qt = intent.getStringExtra("qa_title") ?: return
        title.setText(qt)
        intent.getStringExtra("qa_notes")?.let { notes.setText(it) }
        intent.getStringExtra("qa_when")?.let { runCatching { whenAt = LocalDateTime.parse(it) } }
        intent.getStringExtra("qa_repeat")?.let { r ->
            runCatching { Repeat.valueOf(r) }.getOrNull()?.let { rep ->
                repeatIndex = rep.ordinal
                endOffset = intent.getIntExtra("qa_param", 0)
                workdayIndex = (if (rep == Repeat.DAILY) WorkdayRule.SKIP else WorkdayRule.SAME_DAY).ordinal
            }
        }
        intent.getStringExtra("qa_priority")?.let { p ->
            runCatching { Priority.valueOf(p) }.getOrNull()?.let { priority = it; if (it == Priority.HIGH) important.isChecked = true }
        }
    }

    // ---- Labels, attachments, step times ----

    /** Date first, then time, for one checklist step. */
    private fun pickStepTime(i: Int) {
        val step = items.getOrNull(i) ?: return
        val zone = ZoneId.systemDefault()
        val start: LocalDateTime = when {
            step.at >= 0 -> LocalDateTime.ofInstant(Instant.ofEpochMilli(step.at), zone)
            step.minutes >= 0 -> whenAt.toLocalDate().atTime(step.minutes / 60, step.minutes % 60)
            else -> whenAt
        }
        val dates = com.google.android.material.datepicker.MaterialDatePicker.Builder.datePicker()
            .setTitleText(getString(R.string.chk_step_date))
            .setSelection(start.toLocalDate().atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli())
            .build()
        dates.addOnPositiveButtonClickListener { utcMs ->
            val date = Instant.ofEpochMilli(utcMs).atZone(java.time.ZoneOffset.UTC).toLocalDate()
            val picker = com.google.android.material.timepicker.MaterialTimePicker.Builder()
                .setTimeFormat(
                    if (android.text.format.DateFormat.is24HourFormat(this)) com.google.android.material.timepicker.TimeFormat.CLOCK_24H
                    else com.google.android.material.timepicker.TimeFormat.CLOCK_12H
                )
                .setHour(start.hour).setMinute(start.minute)
                .setTitleText(getString(R.string.chk_step_time))
                .build()
            picker.addOnPositiveButtonClickListener {
                if (i in items.indices) {
                    val at = date.atTime(picker.hour, picker.minute).atZone(zone).toInstant().toEpochMilli()
                    items[i] = items[i].copy(at = at, minutes = -1, base = -1L)
                    renderChecklist()
                }
            }
            picker.show(supportFragmentManager, "step_time")
        }
        dates.show(supportFragmentManager, "step_date")
    }

    private fun chooseLabels() {
        val all = Labels.all(this, TaskDb.get(this).all()).let { known -> (known + labels).distinctBy { it.lowercase() } }
        val checked = BooleanArray(all.size) { i -> labels.any { it.equals(all[i], true) } }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.lbl_title))
            .setMultiChoiceItems(all.toTypedArray(), checked) { _, i, on -> checked[i] = on }
            .setPositiveButton(getString(R.string.chk_dialog_save)) { _, _ ->
                labels.clear(); labels.addAll(all.filterIndexed { i, _ -> checked[i] }); showSelections()
            }
            .setNeutralButton(getString(R.string.lbl_new)) { _, _ ->
                labels.clear(); labels.addAll(all.filterIndexed { i, _ -> checked[i] })
                newLabel()
            }
            .setNegativeButton(getString(R.string.ui_cancel), null)
            .show()
    }

    private fun newLabel() {
        val pad = (20 * resources.displayMetrics.density).toInt()
        val input = EditText(this).apply {
            hint = getString(R.string.lbl_hint)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS
            setTextColor(ContextCompat.getColor(context, R.color.ios_label))
        }
        val box = android.widget.FrameLayout(this).apply { setPadding(pad, pad / 2, pad, 0); addView(input) }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.lbl_new))
            .setView(box)
            .setPositiveButton(getString(R.string.ui_add)) { _, _ ->
                val n = input.text.toString().trim()
                if (n.isNotEmpty()) {
                    Labels.add(this, n)
                    if (labels.none { it.equals(n, true) }) labels += n
                    showSelections()
                }
            }
            .setNegativeButton(getString(R.string.ui_cancel), null)
            .show()
        input.requestFocus()
    }

    private fun renderAttachments() {
        val box = findViewById<android.widget.LinearLayout>(R.id.attach_box)
        box.removeAllViews()
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        attachments.toList().forEach { stored ->
            val row = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                minimumHeight = dp(44)
                setPadding(dp(14), 0, dp(4), 0)
                val tv = android.util.TypedValue()
                theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
                setBackgroundResource(tv.resourceId)
                setOnClickListener {
                    if (!Attachments.open(this@EditTaskActivity, stored)) TopToast.show(this@EditTaskActivity, getString(R.string.att_cannot_open))
                }
            }
            row.addView(TextView(this).apply { text = "📎"; textSize = 16f })
            row.addView(TextView(this).apply {
                text = Attachments.displayName(stored)
                setTextColor(ContextCompat.getColor(context, R.color.ios_label))
                textSize = 15f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                setPadding(dp(10), 0, dp(6), 0)
            }, android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(TextView(this).apply {
                text = "✕"
                gravity = android.view.Gravity.CENTER
                setTextColor(ContextCompat.getColor(context, R.color.ios_secondary))
                contentDescription = getString(R.string.menu_delete)
                setOnClickListener {
                    attachments.remove(stored)
                    if (stored in addedFiles) { addedFiles.remove(stored); Attachments.delete(this@EditTaskActivity, stored) }
                    else removedFiles += stored
                    renderAttachments()
                }
            }, android.widget.LinearLayout.LayoutParams(dp(40), dp(40)))
            box.addView(row)
            box.addView(View(this).apply { setBackgroundColor(ContextCompat.getColor(context, R.color.ios_separator)) },
                android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.MATCH_PARENT, 1).apply { marginStart = dp(44) })
        }
        box.addView(TextView(this).apply {
            text = getString(R.string.att_add)
            setTextColor(com.google.android.material.color.MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary))
            textSize = 15f
            gravity = android.view.Gravity.CENTER_VERTICAL
            minHeight = dp(44)
            setPadding(dp(14), 0, dp(12), 0)
            val tv = android.util.TypedValue()
            theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
            setBackgroundResource(tv.resourceId)
            setOnClickListener { pickFile.launch(arrayOf("image/*", "application/pdf", "*/*")) }
        })
    }

    private fun cancelEdit() = finish()

    /** Left without saving (Cancel or Back): files added during this edit are removed again. */
    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing) addedFiles.forEach { Attachments.delete(this, it) }
    }

    override val keptPickers = setOf("date", "time")
    /** The task is saved and the form is closing: a second tap on Save must not make a second task. */
    private var saving = false

    // ---- Checklist ----

    private fun renderChecklist(focusLast: Boolean = false) {
        val box = findViewById<android.widget.LinearLayout>(R.id.checklist_box)
        box.removeAllViews()
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        fun divider() = box.addView(View(this).apply {
            setBackgroundColor(ContextCompat.getColor(context, R.color.ios_separator))
        }, android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.MATCH_PARENT, 1).apply { marginStart = dp(44) })

        // Header row: "Checklist  2/5"
        box.addView(TextView(this).apply {
            text = if (items.isEmpty()) getString(R.string.chk_list_title)
            else getString(R.string.chk_list_progress, items.count { it.done }, items.size)
            setTextColor(ContextCompat.getColor(context, R.color.ios_secondary))
            textSize = 13f
            setPadding(dp(12), dp(10), dp(12), dp(4))
        })

        items.forEachIndexed { i, item ->
            val row = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                minimumHeight = dp(44)
                setPadding(dp(4), 0, dp(4), 0)
            }
            row.addView(ImageView(this).apply {
                setImageResource(if (item.done) R.drawable.ic_circle_checked else R.drawable.ic_circle_empty)
                setPadding(dp(9), dp(9), dp(9), dp(9))
                contentDescription = getString(R.string.ui_mark_done)
                setOnClickListener {
                    items[i] = items[i].copy(done = !items[i].done); renderChecklist()
                    animate().scaleX(1.2f).scaleY(1.2f).setDuration(100).withEndAction { animate().scaleX(1f).scaleY(1f).setDuration(100).start() }.start()
                }
            }, android.widget.LinearLayout.LayoutParams(dp(40), dp(40)))
            val edit = EditText(this).apply {
                setText(item.text)
                hint = getString(R.string.chk_item_hint)
                background = null
                textSize = 15f
                inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                setTextColor(ContextCompat.getColor(context, if (item.done) R.color.ios_secondary else R.color.ios_label))
                setHintTextColor(ContextCompat.getColor(context, R.color.ios_secondary))
                paintFlags = if (item.done) paintFlags or android.graphics.Paint.STRIKE_THRU_TEXT_FLAG
                else paintFlags and android.graphics.Paint.STRIKE_THRU_TEXT_FLAG.inv()
                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    override fun afterTextChanged(s: Editable?) {
                        if (i < items.size) items[i] = items[i].copy(text = s?.toString().orEmpty())
                    }
                })
                // "Next" on the keyboard adds another step
                imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_NEXT
                setOnEditorActionListener { _, _, _ -> items.add(CheckItem("")); renderChecklist(focusLast = true); true }
            }
            row.addView(edit, android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            // optional time of this step ("+ time" = none; tap to set, long-press to clear)
            row.addView(TextView(this).apply {
                text = if (!item.hasTime) getString(R.string.chk_add_time) else item.timeText()
                textSize = 12f
                maxLines = 2
                gravity = android.view.Gravity.CENTER
                setTextColor(if (item.hasTime) MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary) else ContextCompat.getColor(context, R.color.ios_secondary))
                contentDescription = getString(R.string.chk_step_time)
                setOnClickListener { if (i < items.size) pickStepTime(i) }
                setOnLongClickListener { if (i < items.size) { items[i] = items[i].copy(minutes = -1, at = -1L, base = -1L); renderChecklist() }; true }
            }, android.widget.LinearLayout.LayoutParams(if (item.hasTime) dp(96) else dp(60), dp(40)))
            row.addView(TextView(this).apply {
                text = "✕"
                gravity = android.view.Gravity.CENTER
                setTextColor(ContextCompat.getColor(context, R.color.ios_secondary))
                contentDescription = getString(R.string.menu_delete)
                setOnClickListener { if (i < items.size) { items.removeAt(i); renderChecklist() } }
            }, android.widget.LinearLayout.LayoutParams(dp(40), dp(40)))
            box.addView(row)
            divider()
            if (focusLast && i == items.lastIndex) edit.post {
                edit.requestFocus()
                getSystemService(android.view.inputmethod.InputMethodManager::class.java).showSoftInput(edit, 0)
            }
        }

        // "+ Add item"
        box.addView(TextView(this).apply {
            text = getString(R.string.chk_add_item)
            setTextColor(com.google.android.material.color.MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary))
            textSize = 15f
            gravity = android.view.Gravity.CENTER_VERTICAL
            minHeight = dp(44)
            setPadding(dp(14), 0, dp(12), 0)
            val tv = android.util.TypedValue()
            theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
            setBackgroundResource(tv.resourceId)
            setOnClickListener { items.add(CheckItem("")); renderChecklist(focusLast = true) }
        })
    }

    /** "Last day", "Last day −2" */
    private fun endOffsetLabel(n: Int) = if (n == 0) getString(R.string.end_last_day) else getString(R.string.end_last_day_minus, n)

    /** "Every N days / weeks": pick N. */
    private fun chooseInterval(rep: Repeat) {
        val options = if (rep == Repeat.EVERY_N_DAYS) listOf(2, 3, 4, 5, 6, 10, 14, 15, 20, 21, 28, 30, 45, 60, 90)
        else listOf(2, 3, 4, 5, 6, 8, 12, 13, 26)
        choose(
            getString(if (rep == Repeat.EVERY_N_DAYS) R.string.rep_choose_days else R.string.rep_choose_weeks),
            options.map { repeatText(rep, it) }, options.indexOf(endOffset).coerceAtLeast(0),
        ) { endOffset = options[it]; showSelections() }
    }

    /** "Nth working day of the month": pick N (1st … 10th). */
    private fun chooseNth() {
        val options = (1..10).toList()
        choose(getString(R.string.rep_choose_nth), options.map { getString(R.string.rep_month_workday_fmt, ordinal(it)) },
            options.indexOf(endOffset).coerceAtLeast(0)) { endOffset = options[it]; showSelections() }
    }

    private fun chooseEndOffset() {
        val options = (0..7).toList()
        choose(getString(R.string.end_which_day), options.map { endOffsetLabel(it) }, endOffset) { endOffset = options[it]; showSelections() }
    }

    /**
     * First occurrence to count from. Month-end / quarter-end tasks need no date: they count from
     * this month at the chosen time; the "last day −N" is applied by the repeat rule.
     */
    private fun startFor(rep: Repeat): Long {
        val start = if (rep.dateFromRule()) LocalDate.now().withDayOfMonth(1).atTime(whenAt.toLocalTime()) else whenAt
        return start.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    }

    private fun save(markDone: Boolean? = null) {
        if (saving) return
        val name = title.text?.toString()?.trim().orEmpty()
        if (name.isEmpty()) { title.requestFocus(); return }
        val rep = Repeat.entries[repeatIndex]
        var startMs = startFor(rep)
        val now = System.currentTimeMillis()

        val rule = if (rep.usesWorkdayRule()) WorkdayRule.entries[workdayIndex] else WorkdayRule.SAME_DAY
        val offset = if (rep.usesParam()) endOffset else 0
        val checklist = items.map { it.copy(text = it.text.trim()) }.filter { it.text.isNotEmpty() }
        val old = existing

        // Every step ticked: ask once whether the task itself is finished.
        if (markDone == null && old != null && !old.done && checklist.isNotEmpty() && checklist.all { it.done } &&
            !old.checklist.all { it.done }
        ) {
            AlertDialog.Builder(this)
                .setTitle(getString(R.string.chk_all_done_title))
                .setMessage(getString(R.string.chk_all_done_msg))
                .setPositiveButton(getString(R.string.chk_all_done_yes)) { _, _ -> save(markDone = true) }
                .setNegativeButton(getString(R.string.chk_all_done_no)) { _, _ -> save(markDone = false) }
                .show()
            return
        }

        // Only the text, checklist, priority… changed (not the date, time or repeat):
        // keep the task on its current date, even if that is already past, so it
        // stays pending instead of jumping to the next month.
        val oldWhen = old?.let { LocalDateTime.ofInstant(Instant.ofEpochMilli(it.dueAt), ZoneId.systemDefault()) }
        val sameWhen = oldWhen != null && (if (rep.dateFromRule()) oldWhen.toLocalTime() == whenAt.toLocalTime() else oldWhen == whenAt)
        // A completed task keeps being completed: only its text and details change.
        if (old != null && sameWhen && old.repeat == rep &&
            (!rep.usesWorkdayRule() || old.workday == rule) && old.endOffset == offset
        ) {
            // It may have rung, been snoozed or marked done while this form was open: keep what it is now.
            val current = TaskDb.get(this).get(old.id) ?: old
            val movedOn = current.dueAt != old.dueAt || current.done != old.done
            val steps = when {
                checklist == old.checklist -> current.checklist // steps not touched here: keep the ticks made meanwhile
                current.dueAt != old.dueAt -> checklist.map { it.nextRound(current.dueAt - old.dueAt) }
                else -> checklist
            }
            saving = true
            val task = TaskDb.get(this).saveOrPutBack(
                current.copy(
                    title = name,
                    notes = notes.text?.toString()?.trim().orEmpty(),
                    important = important.isChecked,
                    advances = advances.sorted(),
                    remindType = remindType,
                    priority = priority,
                    checklist = steps,
                    labels = labels.toList(), attachments = attachments.toList(), snoozeCount = 0,
                )
            )
            TaskActions.pastStepsStayQuiet(this, old, task)
            AlarmScheduler.schedule(this, task)
            commitEdit(isNew = false)
            if (markDone == true && !movedOn) TaskActions.done(this, task.id, task.dueAt)
            else TopToast.show(this, getString(R.string.msg_saved))
            finish()
            return
        }

        // First occurrence (moved to a working day if asked) that is still in the future; a paused task stays paused.
        val pausedTo = old?.takeIf { rep != Repeat.NONE && it.isPaused(now) }?.pausedUntil ?: 0L
        // A repeating task whose date was not touched (only the time or the working-day rule) keeps its schedule: the
        // shown date may be one that a weekly off, a short month or "Move all to today" moved, and must not become the rule.
        var shownDue = 0L
        var after = maxOf(now, pausedTo) - 1
        if (old != null && oldWhen != null && rep != Repeat.NONE && !rep.dateFromRule() && old.repeat == rep &&
            old.endOffset == offset && oldWhen.toLocalDate() == whenAt.toLocalDate()
        ) {
            val zone = ZoneId.systemDefault()
            startMs = Instant.ofEpochMilli(old.startAt).atZone(zone).toLocalDate().atTime(whenAt.toLocalTime())
                .atZone(zone).toInstant().toEpochMilli()
            if (!rep.usesWorkdayRule() || old.workday == rule) shownDue = whenAt.atZone(zone).toInstant().toEpochMilli()
            else after = maxOf(after, TaskDb.get(this).lastDoneDue(old.id))
        }
        var due = if (rep == Repeat.NONE) startMs else if (shownDue > now) shownDue
        else Recurrence.nextAfter(startMs, rep, after, rule, endOffset, keepThisPeriod = true)!!
        if (due <= now) {
            if (rep == Repeat.NONE) {
                AlertDialog.Builder(this)
                    .setTitle(getString(R.string.msg_time_has_passed))
                    .setMessage(getString(R.string.msg_please_pick_a_time_in_the_future))
                    .setPositiveButton(getString(R.string.msg_ok), null)
                    .show()
                return
            }
            due = Recurrence.nextAfter(startMs, rep, now, rule, endOffset)!!
        }

        // Reminders stay apart (setting "Space reminders apart"): a new task, or one moved to another time,
        // takes the next free slot, on the same day only.
        var spacedTo = 0L
        if (old == null || old.dueAt != due) {
            val adj = AlarmPrefs.spaced(this, due, old?.id ?: -1, group = false)
            val zone = ZoneId.systemDefault()
            if (adj != due && Instant.ofEpochMilli(adj).atZone(zone).toLocalDate() == Instant.ofEpochMilli(due).atZone(zone).toLocalDate()) {
                startMs += adj - due   // later repeats keep the new time of day
                due = adj
                spacedTo = adj
            }
        }

        saving = true
        val base = existing ?: Task(title = name, startAt = startMs, dueAt = due)
        val task = TaskDb.get(this).saveOrPutBack(
            base.copy(
                title = name,
                notes = notes.text?.toString()?.trim().orEmpty(),
                startAt = startMs,
                dueAt = due,
                repeat = rep,
                important = important.isChecked,
                advances = advances.sorted(),
                remindType = remindType,
                priority = priority,
                done = false,
                snoozeUntil = 0,
                autoRepeat = false,
                checklist = checklist,
                labels = labels.toList(), attachments = attachments.toList(), snoozeCount = 0,
                rangFor = 0,
                advanceShownFor = 0,
                pausedUntil = pausedTo,
                workday = rule,
                endOffset = offset,
            )
        )
        Notifications.cancel(this, task.id)
        AlarmPrefs.setAdvanceDefer(this, task.id, 0) // a postponed early reminder belonged to the old time
        TaskActions.pastStepsStayQuiet(this, old, task)
        AlarmScheduler.schedule(this, task)
        commitEdit(isNew = old == null)
        if (markDone == true) TaskActions.done(this, task.id, task.dueAt)
        else TopToast.show(
            this,
            getString(R.string.msg_alarm_set, TaskAdapter.friendlyTime(task.dueAt)) +
                if (spacedTo != 0L) "\n" + getString(R.string.gap_moved, AlarmPrefs.gapMinutes(this)) else "",
            long = true
        )
        finish()
    }

    /** After a successful save: files taken off the task are deleted for good; a new task's choices are remembered. */
    private fun commitEdit(isNew: Boolean) {
        removedFiles.forEach { Attachments.touch(this, it) } // a copy of this task may still use them
        removedFiles.clear(); addedFiles.clear()
        if (isNew) FormMemory.save(this, important.isChecked, priority, advances, remindType)
    }

    private fun confirmDelete() {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.msg_delete_task))
            .setMessage(getString(R.string.msg_this_removes_the_task_and_its_alarms))
            .setPositiveButton(getString(R.string.msg_delete)) { _, _ -> existing?.let { TaskActions.delete(this, it.id) }; finish() }
            .setNegativeButton(getString(R.string.ui_cancel), null)
            .show()
    }

}
