package com.mysoftwares.todo

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout

/**
 * The alarm shown over the lock screen. It hosts the SAME view as the over-other-apps overlay
 * ([AlarmOverlay.build]), so the alarm looks and works identically whether the phone is locked or in use.
 */
class AlarmActivity : BaseActivity() {
    override val wrapWithToolbar = false
    override val lockable = false // alarms always show, even when the app is locked

    private var taskId: Long = -1
    private lateinit var frame: FrameLayout
    /** True while a button press is being saved, so a double tap cannot act twice. */
    private var busy = false

    private val host = object : AlarmOverlay.Host {
        /** Runs a database change off the main thread, then moves on to the next ringing task (or closes). */
        override fun act(work: () -> Unit) {
            if (busy) return
            busy = true
            AppExecutors.io.execute {
                runCatching(work).onFailure { android.util.Log.e("AlarmActivity", "action failed", it) }
                runOnUiThread {
                    busy = false
                    if (!isFinishing && !isDestroyed) next()
                }
            }
        }
        override fun rebuild() { if (!isFinishing && !isDestroyed) render() }
        override fun openApp() {
            startActivity(Intent(this@AlarmActivity, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            finish()
        }
    }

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
        frame = FrameLayout(this)
        setContentView(frame, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        show(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        show(intent)
    }

    private fun show(intent: Intent) {
        taskId = intent.getLongExtra(AlarmScheduler.EXTRA_TASK_ID, -1)
        // One alarm, one screen: the overlay is already showing this task, so do not open a second one.
        if (AlarmOverlay.isShowingFor(taskId)) { finish(); return }
        visibleFor = taskId
        render()
    }

    private fun render() {
        val v: View? = AlarmOverlay.build(this, taskId, host)
        if (v == null) { next(); return }
        frame.removeAllViews()
        frame.addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    /** The handled task is gone: show the next one that came due together with it, or close. */
    private fun next() {
        val nextId = AlarmService.ringingTaskId
        if (nextId >= 0 && nextId != taskId) {
            taskId = nextId
            visibleFor = nextId
            render()
        } else finish()
    }

    override fun onStart() {
        super.onStart()
        // "+N more due now" changes as other alarms come in.
        AlarmService.onQueueChanged = { if (!isFinishing && !isDestroyed) render() }
    }

    override fun onStop() {
        if (AlarmService.onQueueChanged != null) AlarmService.onQueueChanged = null
        super.onStop()
    }

    override fun onDestroy() {
        if (visibleFor == taskId) visibleFor = -1L
        super.onDestroy()
    }

    companion object {
        /** The task whose alarm screen is open right now (so the overlay is not drawn on top of it). */
        @Volatile var visibleFor = -1L
    }
}
