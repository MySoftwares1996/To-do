package com.mysoftwares.todo

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The alarm path on a real (emulated) Android: arming, step alarms, ringing, Done, snooze and delete.
 * These run the same code the phone runs. What an emulator cannot show is a real lock screen and OEM battery rules.
 */
@RunWith(AndroidJUnit4::class)
class AlarmFlowTest {
    @get:Rule val perms: GrantPermissionRule = GrantPermissionRule.grant(android.Manifest.permission.POST_NOTIFICATIONS)

    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val db get() = TaskDb.get(ctx)

    @Before fun setUp() {
        ctx.getSharedPreferences("main", Context.MODE_PRIVATE).edit().putBoolean("setup_done", true).putBoolean("asked_notifications", true).apply()
        db.all().forEach { runCatching { TaskActions.delete(ctx, it.id) } }
    }

    @After fun tearDown() {
        db.all().forEach { runCatching { TaskActions.delete(ctx, it.id) } }
    }

    private fun waitFor(timeoutMs: Long = 8000, cond: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) { inst.waitForIdleSync(); if (cond()) return true; Thread.sleep(100) }
        return cond()
    }

    private fun task(title: String, inMs: Long = 3_600_000L, repeat: Repeat = Repeat.NONE, steps: List<CheckItem> = emptyList()): Task {
        val due = System.currentTimeMillis() + inMs
        val saved = db.save(Task(title = title, dueAt = due, startAt = due, repeat = repeat, checklist = steps))
        AlarmScheduler.schedule(ctx, saved)
        return saved
    }

    @Test fun mainAlarmIsArmedAndRemovedOnDelete() {
        val t = task("Pay ESI")
        assertTrue("alarm must be armed after saving", AlarmScheduler.isArmed(ctx, t.id))
        TaskActions.delete(ctx, t.id)
        assertFalse("alarm must be gone after deleting", AlarmScheduler.isArmed(ctx, t.id))
    }

    @Test fun stepWithOwnTimeGetsItsOwnAlarm() {
        val at = System.currentTimeMillis() + 2 * 3_600_000L
        val t = task("MIS report", steps = listOf(CheckItem("Collect data"), CheckItem("Send mail", at = at)))
        assertFalse("a step without a time has no alarm", AlarmScheduler.isStepArmed(ctx, t.id, 0))
        assertTrue("a step with a time must be armed", AlarmScheduler.isStepArmed(ctx, t.id, 1))
    }

    @Test fun tickedStepNoLongerRings() {
        val at = System.currentTimeMillis() + 2 * 3_600_000L
        val t = task("MIS report", steps = listOf(CheckItem("Send mail", at = at)))
        assertTrue(AlarmScheduler.isStepArmed(ctx, t.id, 0))
        TaskActions.toggleStep(ctx, t.id, 0)
        AlarmScheduler.schedule(ctx, db.get(t.id)!!)
        assertFalse(AlarmScheduler.isStepArmed(ctx, t.id, 0))
    }

    @Test fun doneOnOneOffTaskStopsItsAlarm() {
        val t = task("KYC")
        TaskActions.done(ctx, t.id)
        assertTrue(db.get(t.id)!!.done)
        assertFalse(AlarmScheduler.isArmed(ctx, t.id))
    }

    @Test fun doneOnRepeatingTaskMovesToNextDateAndStaysArmed() {
        val t = task("Daily follow-up", repeat = Repeat.DAILY)
        TaskActions.done(ctx, t.id)
        val after = db.get(t.id)!!
        assertFalse("a repeating task is not finished", after.done)
        assertTrue("its due date moves forward", after.dueAt > t.dueAt)
        assertTrue("and it is armed for the next date", AlarmScheduler.isArmed(ctx, t.id))
    }

    @Test fun laterDayMovesAnOverdueTaskToThatDay() {
        val t = task("Vendor payment", inMs = -3 * 86_400_000L, repeat = Repeat.DAILY)
        val at = System.currentTimeMillis() + 5 * 86_400_000L
        TaskActions.snoozeUntil(ctx, t.id, at)
        val after = db.get(t.id)!!
        assertEquals("the task is now due on the chosen day", at, after.dueAt)
        assertEquals(0L, after.snoozeUntil)
        assertTrue(AlarmScheduler.isArmed(ctx, t.id))
    }

    @Test fun taskAlreadySetToALaterDayIsMovedThere() {
        val t = task("Vendor payment", inMs = -3 * 86_400_000L)
        val at = System.currentTimeMillis() + 5 * 86_400_000L
        db.save(t.copy(snoozeUntil = at))
        AlarmScheduler.rescheduleAll(ctx)
        assertEquals(at, db.get(t.id)!!.dueAt)
    }

    @Test fun snoozeKeepsTaskPendingAndArmed() {
        val t = task("Call bank", inMs = 60_000L)
        TaskActions.snooze(ctx, t.id, 60)
        val after = db.get(t.id)!!
        assertFalse(after.done)
        assertTrue("snooze time is in the future", after.snoozeUntil > System.currentTimeMillis())
        assertEquals(1, after.snoozeCount)
        assertTrue(AlarmScheduler.isArmed(ctx, t.id))
    }

    @Test fun ringingServiceStartsAndStopsOnDone() {
        val t = task("Ring test", inMs = 1_000L)
        ContextCompat.startForegroundService(
            ctx, Intent(ctx, AlarmService::class.java).setAction(AlarmService.ACTION_RING).putExtra(AlarmScheduler.EXTRA_TASK_ID, t.id)
        )
        assertTrue("service must start ringing this task", waitFor { AlarmService.ringingTaskId == t.id })
        TaskActions.done(ctx, t.id)
        assertTrue("Done must stop the ringing", waitFor { AlarmService.ringingTaskId != t.id })
    }

    @Test fun finishForGoodEndsARepeatingTaskAndUndoBringsItBack() {
        val t = task("Daily follow-up", repeat = Repeat.DAILY)
        TaskActions.finishForGood(ctx, t.id)
        assertTrue(db.get(t.id)!!.done)
        assertFalse("it must never ring again", AlarmScheduler.isArmed(ctx, t.id))
        TaskActions.undoLastDone(ctx, t.id)
        assertFalse(db.get(t.id)!!.done)
        assertTrue(AlarmScheduler.isArmed(ctx, t.id))
    }

    @Test fun ringingStopsByItselfWhenTheTaskIsMovedToLater() {
        val t = task("Moved while ringing", inMs = 1_000L)
        ContextCompat.startForegroundService(
            ctx, Intent(ctx, AlarmService::class.java).setAction(AlarmService.ACTION_RING).putExtra(AlarmScheduler.EXTRA_TASK_ID, t.id)
        )
        assertTrue(waitFor { AlarmService.ringingTaskId == t.id })
        db.save(db.get(t.id)!!.copy(dueAt = System.currentTimeMillis() + 3 * 3_600_000L)) // no Done, no Snooze
        assertTrue("the ringing must stop on its own", waitFor(20_000) { AlarmService.ringingTaskId != t.id })
    }

    @Test fun deletingEveryTaskRemovesEveryAlarm() {
        val ids = (1..3).map { task("Task $it").id }
        ids.forEach { assertTrue(AlarmScheduler.isArmed(ctx, it)) }
        db.all().forEach { TaskActions.delete(ctx, it.id) }
        assertTrue(db.all().isEmpty())
        ids.forEach { assertFalse(AlarmScheduler.isArmed(ctx, it)) }
        assertNotNull(ctx)
    }
}
