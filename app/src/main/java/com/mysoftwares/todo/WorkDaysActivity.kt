package com.mysoftwares.todo

import android.content.Intent
import android.os.Bundle

/** Settings → Work days & holidays: weekly off days (one tap) and the holiday list. */
class WorkDaysActivity : BaseActivity() {
    private lateinit var list: IosList

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_list)
        setTitle(R.string.set_workdays)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        list = IosList(this, findViewById(R.id.content))
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun render() {
        list.clear()
        list.label(getString(R.string.msg_weekly_off))
        val off = list.group()
        WorkDays.OffDays.entries.forEach { o ->
            off.row(o.label, if (WorkDays.offDays == o) "✓" else "") {
                if (WorkDays.offDays != o) {
                    WorkDays.set(this, o)
                    AppExecutors.io.execute { TaskActions.recomputeWorkdays(applicationContext) } // move upcoming tasks to their new working days
                    render()
                }
            }
        }
        list.label(getString(R.string.msg_holidays))
        list.group().row(getString(R.string.msg_holidays), "${WorkDays.holidays.size} ›") {
            startActivity(Intent(this, HolidaysActivity::class.java))
        }
        list.label(getString(R.string.leave_title))
        val upcoming = WorkDays.leaves.keys.count { !it.isBefore(java.time.LocalDate.now()) }
        list.group().row(getString(R.string.leave_title), "$upcoming ›") {
            startActivity(Intent(this, HolidaysActivity::class.java).putExtra(HolidaysActivity.EXTRA_LEAVE, true))
        }
        list.footer(getString(R.string.ui_used_by_repeating_tasks_set_to_previous_))
    }

    override fun onSupportNavigateUp(): Boolean { finish(); return true }
}
