package com.mysoftwares.todo

import android.os.Bundle
import android.text.InputType
import android.view.Menu
import android.view.MenuItem
import android.widget.EditText
import android.widget.FrameLayout
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import com.google.android.material.datepicker.MaterialDatePicker
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Settings → Holidays (or, with EXTRA_LEAVE, My leave): dates that count as off days.
 * Daily tasks set to "Working days only" skip them; other repeats move to a working day.
 */
class HolidaysActivity : BaseActivity() {
    private lateinit var list: IosList
    private val leaveMode by lazy { intent.getBooleanExtra(EXTRA_LEAVE, false) }
    private val days get() = if (leaveMode) WorkDays.leaves else WorkDays.holidays

    companion object { const val EXTRA_LEAVE = "leave" }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_list)
        title = getString(if (leaveMode) R.string.leave_title else R.string.msg_holidays)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        list = IosList(this, findViewById(R.id.content))
        WorkDays.pruneOld(this)
        @Suppress("UNCHECKED_CAST")
        (supportFragmentManager.findFragmentByTag("date") as? MaterialDatePicker<Long>)?.let { attach(it) }
        @Suppress("UNCHECKED_CAST")
        (supportFragmentManager.findFragmentByTag("range") as? MaterialDatePicker<androidx.core.util.Pair<Long, Long>>)?.let { attachRange(it) }
        render()
    }

    private fun render() {
        list.clear()
        val fmt = DateTimeFormatter.ofPattern("EEE, d MMM")
        val byYear = days.toSortedMap().entries.groupBy { it.key.year }
        if (byYear.isEmpty()) {
            list.label(getString(if (leaveMode) R.string.leave_title else R.string.msg_holidays))
            list.group().row(getString(if (leaveMode) R.string.leave_none else R.string.msg_no_holidays_yet), "", centered = true)
        }
        if (leaveMode) { renderLeaveRanges(); return }
        byYear.forEach { (year, items) ->
            list.label(year.toString())
            val g = list.group()
            items.forEach { (date, name) ->
                g.row(name.ifBlank { getString(if (leaveMode) R.string.leave_default else R.string.msg_holiday) }, fmt.format(date)) {
                    confirmDelete(date, name)
                }
            }
        }
        list.footer(getString(if (leaveMode) R.string.leave_footer else R.string.hol_footer))
    }

    /** Leave shown as ranges: "2 – 11 Dec · 10 days". Tap to remove the whole range. */
    private fun renderLeaveRanges() {
        val dates = days.keys.sorted()
        val ranges = mutableListOf<MutableList<LocalDate>>()
        dates.forEach { d ->
            val last = ranges.lastOrNull()
            if (last != null && last.last().plusDays(1) == d) last += d else ranges += mutableListOf(d)
        }
        val today = LocalDate.now()
        val (past, upcoming) = ranges.partition { it.last().isBefore(today) }
        fun group(label: String, list0: List<List<LocalDate>>) {
            if (list0.isEmpty()) return
            list.label(label)
            val g = list.group()
            list0.forEach { r ->
                val from = r.first(); val to = r.last()
                val text = if (from == to) DateTimeFormatter.ofPattern("EEE, d MMM yyyy").format(from)
                else DateTimeFormatter.ofPattern(if (from.month == to.month) "d" else "d MMM").format(from) + " – " +
                    DateTimeFormatter.ofPattern("d MMM yyyy").format(to)
                g.row(text, resources.getQuantityString(R.plurals.leave_days, r.size, r.size)) {
                    AlertDialog.Builder(this)
                        .setTitle(getString(R.string.leave_remove_q, text))
                        .setPositiveButton(getString(R.string.msg_delete)) { _, _ -> update(days - r.toSet()) }
                        .setNegativeButton(getString(R.string.ui_cancel), null)
                        .show()
                }
            }
        }
        group(getString(R.string.leave_upcoming), upcoming)
        group(getString(R.string.leave_past), past.reversed())
        list.footer(getString(R.string.leave_footer))
    }

    private fun confirmDelete(date: LocalDate, name: String) {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.hol_delete_q, name.ifBlank {
                getString(if (leaveMode) R.string.leave_default else R.string.msg_holiday_2)
            } + " – " + DateTimeFormatter.ofPattern("d MMM").format(date)))
            .setPositiveButton(getString(R.string.msg_delete)) { _, _ -> update(days - date) }
            .setNegativeButton(getString(R.string.ui_cancel), null)
            .show()
    }

    private fun update(newList: Map<LocalDate, String>) {
        if (leaveMode) WorkDays.setLeaves(this, newList) else WorkDays.setHolidays(this, newList)
        TaskActions.recomputeWorkdays(this) // move upcoming tasks off new holidays
        render()
    }

    /**
     * India's fixed-date national holidays for this year and next (future dates only).
     * Festival holidays (Holi, Diwali, Eid…) change every year and differ by state, so add those with "Add".
     */
    private fun addNational() {
        val today = LocalDate.now()
        val fixed = listOf(
            Triple(1, 26, R.string.hol_republic), Triple(4, 14, R.string.hol_ambedkar),
            Triple(8, 15, R.string.hol_independence), Triple(10, 2, R.string.hol_gandhi), Triple(12, 25, R.string.hol_christmas),
        )
        val items = (today.year..today.year + 1).flatMap { y -> fixed.map { (m, d, r) -> LocalDate.of(y, m, d) to getString(r) } }
            .filter { !it.first.isBefore(today) && it.first !in WorkDays.holidays }
        if (items.isEmpty()) { android.widget.Toast.makeText(this, getString(R.string.hol_national_none), android.widget.Toast.LENGTH_SHORT).show(); return }
        val fmt = DateTimeFormatter.ofPattern("d MMM yyyy")
        val checked = BooleanArray(items.size) { true }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.hol_national))
            .setMultiChoiceItems(items.map { "${it.second} – ${fmt.format(it.first)}" }.toTypedArray(), checked) { _, i, on -> checked[i] = on }
            .setPositiveButton(getString(R.string.ui_add)) { _, _ ->
                update(days + items.filterIndexed { i, _ -> checked[i] }.toMap())
                android.widget.Toast.makeText(this, getString(R.string.hol_national_tip), android.widget.Toast.LENGTH_LONG).show()
            }
            .setNegativeButton(getString(R.string.ui_cancel), null)
            .show()
    }

    /** Leave: pick a date range, e.g. 2–5 Dec. */
    private fun addLeave() {
        val picker = MaterialDatePicker.Builder.dateRangePicker().setTitleText(getString(R.string.leave_pick)).build()
        attachRange(picker)
        picker.show(supportFragmentManager, "range")
    }

    private fun attachRange(picker: MaterialDatePicker<androidx.core.util.Pair<Long, Long>>) {
        picker.addOnPositiveButtonClickListener { sel ->
            val from = Instant.ofEpochMilli(sel?.first ?: return@addOnPositiveButtonClickListener).atZone(ZoneOffset.UTC).toLocalDate()
            val to = Instant.ofEpochMilli(sel.second ?: sel.first!!).atZone(ZoneOffset.UTC).toLocalDate()
            val dates = generateSequence(from) { it.plusDays(1) }.takeWhile { !it.isAfter(to) }.take(370).toList()
            update(days + dates.associateWith { getString(R.string.leave_default) })
        }
    }

    private fun addHoliday() {
        val picker = MaterialDatePicker.Builder.datePicker().setTitleText(getString(R.string.msg_holiday_date)).build()
        attach(picker)
        picker.show(supportFragmentManager, "date")
    }

    private fun attach(picker: MaterialDatePicker<Long>) {
        picker.addOnPositiveButtonClickListener { sel ->
            val date = Instant.ofEpochMilli(sel ?: return@addOnPositiveButtonClickListener).atZone(ZoneOffset.UTC).toLocalDate()
            askName(date)
        }
    }

    private fun askName(date: LocalDate) {
        val pad = (20 * resources.displayMetrics.density).toInt()
        val input = EditText(this).apply {
            hint = getString(R.string.msg_name_e_g_diwali)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            setTextColor(ContextCompat.getColor(context, R.color.ios_label))
        }
        val box = FrameLayout(this).apply { setPadding(pad, pad / 2, pad, 0); addView(input) }
        AlertDialog.Builder(this)
            .setTitle(DateTimeFormatter.ofPattern(getString(R.string.msg_eeee_d_mmm_yyyy)).format(date))
            .setView(box)
            .setPositiveButton(getString(R.string.ui_add)) { _, _ -> update(days + (date to input.text.toString().trim())) }
            .setNegativeButton(getString(R.string.ui_cancel), null)
            .show()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, 1, 0, getString(R.string.ui_add)).setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        if (!leaveMode) menu.add(0, 2, 1, getString(R.string.hol_national)).setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == 1) { if (leaveMode) addLeave() else addHoliday(); return true }
        if (item.itemId == 2) { addNational(); return true }
        return super.onOptionsItemSelected(item)
    }

    override fun onSupportNavigateUp(): Boolean { finish(); return true }
}
