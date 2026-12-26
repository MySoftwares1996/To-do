package com.mysoftwares.todo

import android.content.Context
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Smoke tests that run on an emulator: every main screen opens and shows what it should. */
@RunWith(AndroidJUnit4::class)
class AppSmokeTest {
    @get:Rule val perms: GrantPermissionRule = GrantPermissionRule.grant(android.Manifest.permission.POST_NOTIFICATIONS)

    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val inst = InstrumentationRegistry.getInstrumentation()

    @Before fun setUp() {
        // Skip the first-run wizard and the app lock; start from an empty list.
        ctx.getSharedPreferences("main", Context.MODE_PRIVATE).edit().putBoolean("setup_done", true).putBoolean("asked_notifications", true).apply()
        TaskDb.get(ctx).all().forEach { TaskDb.get(ctx).delete(it.id) }
    }

    @After fun tearDown() {
        TaskDb.get(ctx).all().forEach { runCatching { AlarmScheduler.cancel(ctx, it.id) }; TaskDb.get(ctx).delete(it.id) }
    }

    private fun texts(v: View, out: MutableList<String> = mutableListOf()): List<String> {
        if (v is TextView && v.text.isNotBlank()) out += v.text.toString()
        if (v is ViewGroup) for (i in 0 until v.childCount) texts(v.getChildAt(i), out)
        return out
    }

    private fun waitFor(timeoutMs: Long = 4000, cond: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) { inst.waitForIdleSync(); if (cond()) return true; Thread.sleep(100) }
        return cond()
    }

    private fun saveTask(title: String, steps: List<String> = emptyList(), dueInMs: Long = 3_600_000L): Task {
        val due = System.currentTimeMillis() + dueInMs
        return TaskDb.get(ctx).save(Task(title = title, dueAt = due, startAt = due, checklist = steps.map { CheckItem(it) }))
    }

    @Test fun mainScreenOpensAndListsATask() {
        saveTask("Pay EPFO challan")
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            var found = false
            assertTrue(waitFor { sc.onActivity { a -> found = texts(a.window.decorView).any { it.contains("Pay EPFO challan") } }; found })
        }
    }

    @Test fun everyTabOpens() {
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            for (id in listOf(R.id.tab_upcoming, R.id.tab_done, R.id.tab_settings, R.id.tab_today)) {
                sc.onActivity { a -> val bar = a.findViewById<PillTabBar>(R.id.bottom_nav); assertNotNull(bar); bar.select(id) }
                inst.waitForIdleSync()
            }
        }
    }

    @Test fun settingsShowsClearCompletedFirst() {
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            sc.onActivity { a -> a.findViewById<PillTabBar>(R.id.bottom_nav).select(R.id.tab_settings) }
            var all = emptyList<String>()
            assertTrue(waitFor { sc.onActivity { a -> all = texts(a.window.decorView) }; all.contains(ctx.getString(R.string.msg_clear_completed)) })
            val clear = all.indexOf(ctx.getString(R.string.msg_clear_completed))
            val health = all.indexOf(ctx.getString(R.string.set_alarm_check))
            assertTrue("Clear completed must be above the alarm check", clear in 0 until health)
        }
    }

    @Test fun newTaskScreenOpens() {
        ActivityScenario.launch<EditTaskActivity>(Intent(ctx, EditTaskActivity::class.java)).use { sc ->
            sc.onActivity { assertNotNull(it.window.decorView) }
        }
    }

    @Test fun alarmScreenShowsTaskAndChecklist() {
        val t = saveTask("Prepare MIS report", listOf("Bank stock statement", "Credit-card MIS"))
        val intent = Intent(ctx, AlarmActivity::class.java).putExtra(AlarmScheduler.EXTRA_TASK_ID, t.id)
        ActivityScenario.launch<AlarmActivity>(intent).use { sc ->
            var all = emptyList<String>()
            assertTrue(waitFor { sc.onActivity { a -> all = texts(a.window.decorView) }; all.contains("Prepare MIS report") })
            assertTrue(all.contains("Bank stock statement"))
            assertTrue(all.contains(ctx.getString(R.string.msg_done)))
        }
    }

    @Test fun alarmViewTicksAStepAndKeepsTheTask() {
        val t = saveTask("Month end", listOf("One", "Two"))
        TaskActions.toggleStep(ctx, t.id, 0)
        assertEquals(true, TaskDb.get(ctx).get(t.id)!!.checklist[0].done)
        TaskActions.toggleStep(ctx, t.id, 0)
        assertEquals(false, TaskDb.get(ctx).get(t.id)!!.checklist[0].done)
    }

    @Test fun overlayViewBuildsWithPartialChecklistButton() {
        val t = saveTask("Quarterly report", listOf("A", "B"))
        TaskActions.toggleStep(ctx, t.id, 0)
        val host = object : AlarmScreen.Host { override fun act(work: () -> Unit) {}; override fun rebuild() {}; override fun openApp() {} }
        var all = emptyList<String>()
        inst.runOnMainSync { all = texts(AlarmScreen.build(ctx, t.id, host)!!) }
        assertTrue("partly ticked list asks for the next ring time", all.contains(ctx.getString(R.string.alarm_next_ring)))
    }

    private val noHost = object : AlarmScreen.Host { override fun act(work: () -> Unit) {}; override fun rebuild() {}; override fun openApp() {} }

    private fun tap(v: View, label: String): Boolean {
        if (v is TextView && v.text.toString() == label) {
            var p: View? = v
            while (p != null && !p.hasOnClickListeners()) p = p.parent as? View
            return p?.performClick() == true
        }
        if (v is ViewGroup) for (i in v.childCount - 1 downTo 0) if (tap(v.getChildAt(i), label)) return true
        return false
    }

    @Test fun repeatingTaskOffersDoneForTodayAndFinishForGood() {
        val t = saveTask("Update MIS sheet")
        TaskDb.get(ctx).save(TaskDb.get(ctx).get(t.id)!!.copy(repeat = Repeat.DAILY, startAt = t.dueAt))
        inst.runOnMainSync {
            val all = texts(AlarmScreen.build(ctx, t.id, noHost)!!)
            assertTrue(all.contains(ctx.getString(R.string.done_today)))
            assertTrue(all.contains(ctx.getString(R.string.finish_good)))
        }
    }

    @Test fun laterListAndDayPickerOpen() {
        val t = saveTask("Call bank")
        inst.runOnMainSync {
            val v = AlarmScreen.build(ctx, t.id, noHost)!!
            assertTrue(!texts(v).contains(ctx.getString(R.string.finish_good)))
            assertTrue(tap(v, ctx.getString(R.string.later_button)))
            assertTrue(texts(v).contains(ctx.getString(R.string.later_title)))
            assertTrue(tap(v, ctx.getString(R.string.later_pick)))
            assertTrue(!texts(v).contains(ctx.getString(R.string.later_title)))
            assertTrue(texts(v).contains(ctx.getString(R.string.resched_today)))
        }
    }

    @Test fun alarmIsArmedForATaskAndCancelled() {
        val t = saveTask("Armed", dueInMs = 600_000L)
        AlarmScheduler.schedule(ctx, t)
        val am = ctx.getSystemService(android.app.AlarmManager::class.java)
        assertNotNull(am.nextAlarmClock)
        AlarmScheduler.cancel(ctx, t.id)
    }
}
