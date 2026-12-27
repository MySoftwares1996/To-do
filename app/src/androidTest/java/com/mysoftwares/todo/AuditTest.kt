package com.mysoftwares.todo

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/** Faults found by reading the code line by line; each test failed before its fix. */
@RunWith(AndroidJUnit4::class)
class AuditTest {
    private val c: Context = ApplicationProvider.getApplicationContext()
    private val db get() = TaskDb.get(c)
    private val zone = ZoneId.systemDefault()
    private val now get() = System.currentTimeMillis()
    private fun ms(d: LocalDate, h: Int, m: Int = 0) = d.atTime(h, m).atZone(zone).toInstant().toEpochMilli()
    private fun day(t: Long): LocalDate = Instant.ofEpochMilli(t).atZone(zone).toLocalDate()

    @Before fun setUp() {
        AppExecutors.io.submit {}.get() // the app's start-up upgrade step edits daily tasks: let it finish first
        c.getSharedPreferences("main", Context.MODE_PRIVATE).edit().putBoolean("setup_done", true).putBoolean("asked_notifications", true).apply()
        WorkDays.setHolidays(c, emptyMap()); WorkDays.setLeaves(c, emptyMap())
        AlarmPrefs.setGapMinutes(c, 0)
        db.all().forEach { db.delete(it.id) }
    }
    @After fun tearDown() { WorkDays.setHolidays(c, emptyMap()); db.all().forEach { runCatching { AlarmScheduler.cancel(c, it.id) }; db.delete(it.id) } }

    /** Monthly task due [due] with one step two days before it. */
    private fun monthly(due: LocalDate) = db.save(Task(
        title = "GST return", startAt = ms(due, 11), dueAt = ms(due, 11), repeat = Repeat.MONTHLY,
        checklist = listOf(CheckItem("Collect invoices", at = ms(due.minusDays(2), 11))),
    ))
    private fun assertStepTwoDaysBefore(t: Task) = assertEquals("step two days before the task", day(t.dueAt).minusDays(2), day(t.checklist[0].at))
    private val fifth: LocalDate = LocalDate.now().plusMonths(1).withDayOfMonth(5)

    // ---- step dates follow the task ----

    @Test fun stepDateAfterUndoFromTheDoneTab() {
        val t = monthly(fifth)
        TaskActions.done(c, t.id)
        assertStepTwoDaysBefore(db.get(t.id)!!)
        val h = db.history(0, Long.MAX_VALUE).last { it.taskId == t.id }
        assertTrue(TaskActions.undoHistory(c, h))
        assertEquals(t.dueAt, db.get(t.id)!!.dueAt); assertStepTwoDaysBefore(db.get(t.id)!!)
        TaskActions.done(c, t.id)
        assertStepTwoDaysBefore(db.get(t.id)!!)
    }

    @Test fun stepDateAfterResume() {
        val t = monthly(fifth)
        TaskActions.pause(c, t.id, ms(fifth.plusMonths(3).withDayOfMonth(1), 0))
        assertStepTwoDaysBefore(db.get(t.id)!!)
        TaskActions.resume(c, t.id)
        assertEquals(t.dueAt, db.get(t.id)!!.dueAt); assertStepTwoDaysBefore(db.get(t.id)!!)
    }

    @Test fun stepDateAfterMoveAllToToday() {
        val was = LocalDate.now().minusDays(10)
        val t = monthly(was)
        TaskActions.moveOverdue(c)
        assertEquals("the step itself does not jump", ms(was.minusDays(2), 11), db.get(t.id)!!.checklist[0].at)
        TaskActions.done(c, t.id)
        assertStepTwoDaysBefore(db.get(t.id)!!)
    }

    @Test fun stepDateAfterAHolidayMovedASnoozedStep() {
        val due = (0L..40L).map { fifth.plusDays(it) }.first { WorkDays.isWorkingDay(it) && WorkDays.isWorkingDay(it.minusDays(1)) }
        val t0 = monthly(due)
        val t = db.save(t0.copy(workday = WorkdayRule.PREVIOUS, checklist = t0.checklist.map { it.movedTo(it.at + 3_600_000L) }))
        WorkDays.setHolidays(c, mapOf(due to "Bank holiday"))
        TaskActions.recomputeWorkdays(c)
        val moved = db.get(t.id)!!
        assertTrue("moved before the holiday", moved.dueAt < t.dueAt)
        TaskActions.done(c, t.id)
        val n = db.get(t.id)!!
        assertEquals("same distance as at the start", t0.dueAt - t0.checklist[0].at, n.dueAt - n.checklist[0].at)
    }

    // ---- the task form ----

    /** Opens the form, lets [change] use it, presses Save. */
    private fun edit(id: Long, change: (EditTaskActivity) -> Unit) {
        ActivityScenario.launch<EditTaskActivity>(Intent(c, EditTaskActivity::class.java).putExtra(AlarmScheduler.EXTRA_TASK_ID, id)).use { sc ->
            sc.onActivity { a -> change(a); a.findViewById<android.view.View>(R.id.save_big).performClick() }
        }
    }
    private fun EditTaskActivity.whenAt(change: (LocalDateTime) -> LocalDateTime) {
        val f = EditTaskActivity::class.java.getDeclaredField("whenAt").apply { isAccessible = true }
        f.set(this, change(f.get(this) as LocalDateTime))
    }

    @Test fun newTimeKeepsTheMonthDate() {
        // On the 29th every month; this month's 29th is a holiday, so it shows on the working day before.
        val d29 = generateSequence(LocalDate.now().plusMonths(1).withDayOfMonth(1)) { it.plusMonths(1) }
            .map { it.withDayOfMonth(minOf(29, it.lengthOfMonth())) }.first { it.dayOfMonth == 29 && it.plusMonths(1).lengthOfMonth() >= 29 }
        WorkDays.setHolidays(c, mapOf(d29 to "Holiday"))
        val start = ms(d29, 11)
        val shown = Recurrence.adjust(start, Repeat.MONTHLY, WorkdayRule.PREVIOUS)
        val t = db.save(Task(title = "Salary MIS", startAt = start, dueAt = shown, repeat = Repeat.MONTHLY, workday = WorkdayRule.PREVIOUS))
        edit(t.id) { a -> a.whenAt { it.with(LocalTime.of(15, 30)) } }
        val s = db.get(t.id)!!
        assertEquals("this month stays on the day shown", ms(day(shown), 15, 30), s.dueAt)
        assertEquals("still counted from the 29th", ms(d29, 15, 30), s.startAt)
    }

    @Test fun savingTextAfterDoneElsewhereDoesNotBringTheOldDateBack() {
        val t = monthly(fifth)
        edit(t.id) { a ->
            TaskActions.done(c, t.id, t.dueAt) // Done on the notification while the form is open
            a.findViewById<android.widget.EditText>(R.id.notes).setText("Ref 4521")
        }
        val s = db.get(t.id)!!
        assertEquals("Ref 4521", s.notes)
        assertTrue("stays on the next month", s.dueAt > t.dueAt); assertStepTwoDaysBefore(s)
    }

    @Test fun savingAnOpenFormAfterDeleteReallySaves() {
        val t = monthly(fifth)
        edit(t.id) { TaskActions.delete(c, t.id) }
        assertNotNull("the form said Saved", db.get(t.id))
    }

    // ---- the rest ----

    @Test fun aDoneTaskIsLoggedOnce() {
        val t = db.save(Task(title = "Pay TDS", startAt = now + 60_000, dueAt = now + 60_000, repeat = Repeat.DAILY))
        val before = db.history(0, Long.MAX_VALUE).size
        repeat(30) { i ->
            val was = db.get(t.id)!!
            val gate = java.util.concurrent.CountDownLatch(1)
            val th = List(4) { Thread { gate.await(); TaskActions.done(c, t.id, was.dueAt) }.apply { start() } }
            gate.countDown(); th.forEach { it.join() }
            assertEquals("round $i, workday ${was.workday} -> ${db.get(t.id)!!.workday}", before + i + 1, db.history(0, Long.MAX_VALUE).size)
        }
    }

    @Test fun lockDoesNotAskAgainWhileTheAppIsInUse() {
        AppLock.setEnabled(c, true)
        try {
            val f = AppLock::class.java.getDeclaredField("leftAt").apply { isAccessible = true }
            ActivityScenario.launch(AlarmSettingsActivity::class.java).use {
                f.set(AppLock, android.os.SystemClock.elapsedRealtime() - 30_000) // was away for half a minute
            }
            ActivityScenario.launch(AlarmSettingsActivity::class.java).use { sc ->
                sc.onActivity { }
                assertEquals("back in time: the clock is stopped", 0L, f.get(AppLock))
            }
        } finally { AppLock.setEnabled(c, false) }
    }

    @Test fun lockOpensWhenThePhoneHasNoScreenLockAnyMore() {
        AppLock.setEnabled(c, true)
        try {
            AppLock::class.java.getDeclaredField("unlocked").apply { isAccessible = true }.set(AppLock, false)
            if (!AppLock.available(c)) assertFalse("nobody could unlock it", AppLock.needsUnlock(c))
        } finally { AppLock.setEnabled(c, false) }
    }

    @Test fun everyFixedNotificationIdIsListed() {
        val ids = NotificationIds::class.java.declaredFields.filter { it.type == Int::class.javaPrimitiveType }.map { it.isAccessible = true; it.get(null) as Int }
        assertEquals(ids.toSet(), NotificationIds.ALL.toSet()); assertEquals(ids.size, ids.toSet().size)
    }

    @Test fun aHugePastedNoteCanStillBeReadAfterwards() {
        val t = db.save(Task(title = "Statement " + "t".repeat(2_000_000), notes = "n".repeat(3_000_000), startAt = now + 60_000, dueAt = now + 60_000))
        for (field in listOf("byId", "sorted")) TaskDb::class.java.getDeclaredField(field).apply { isAccessible = true }.set(db, null) // as after a restart
        assertNotNull(db.get(t.id))
    }

    @Test fun aRowThatIsAlreadyTooBigIsRepairedNotFatal() {
        val t = db.save(Task(title = "Old row", startAt = now + 60_000, dueAt = now + 60_000))
        db.writableDatabase.execSQL("UPDATE tasks SET notes = replace(hex(zeroblob(1500000)), '0', 'n') WHERE id = ${t.id}") // 30 lakh characters, as an older version could leave
        for (field in listOf("byId", "sorted")) TaskDb::class.java.getDeclaredField(field).apply { isAccessible = true }.set(db, null)
        assertEquals("Old row", db.get(t.id)!!.title)
        assertEquals(TaskDb.MAX_NOTES, db.all().single { it.id == t.id }.notes.length)
    }
}
