package com.mysoftwares.todo

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.widget.FrameLayout
import java.text.DateFormat
import java.util.Date

/**
 * The full alarm drawn directly on top of whatever app is open ("Display over other apps"). Android shows only a
 * small banner for a full-screen notification while the phone is in use, and some phones also refuse to start a
 * screen from the background. A window the app draws itself works wherever the permission is allowed.
 *
 * Only the window lives here; what it shows is [AlarmScreen], the same as over the lock screen.
 */
object AlarmOverlay {
    private var view: FrameLayout? = null
    @Volatile private var shownFor = -1L

    /** True while this task's alarm is drawn as the overlay (the lock-screen alarm must not open a second screen). */
    fun isShowingFor(taskId: Long) = view != null && shownFor == taskId
    fun isShowing() = view != null
    private val main = Handler(Looper.getMainLooper())

    /** The result of the last try, for Diagnostics: shows why a full-screen alarm did not appear. */
    fun note(c: Context, result: String) {
        val time = DateFormat.getTimeInstance(DateFormat.MEDIUM).format(Date())
        AlarmPrefs.setOverlayNote(c, "$time · $result")
    }

    fun lastNote(c: Context): String = AlarmPrefs.overlayNote(c)

    fun dismiss(c: Context) {
        val v = view ?: return
        view = null
        shownFor = -1L
        runCatching { c.getSystemService(WindowManager::class.java).removeView(v) }
    }

    /** Shows (or rebuilds) the overlay for [taskId]. Must run on the main thread. */
    fun show(c: Context, taskId: Long) {
        dismiss(c)
        val host = object : AlarmScreen.Host {
            override fun act(work: () -> Unit) {
                dismiss(c)
                // If saving fails the alarm must not be left ringing with no screen: show it again.
                AppExecutors.io.execute { runCatching(work).onFailure { main.post { show(c, taskId) } } }
            }
            override fun rebuild() { main.post { if (isShowingFor(taskId)) show(c, taskId) } }
            override fun openApp() {
                AlarmService.userOpenedApp(taskId)
                dismiss(c)
                runCatching { c.startActivity(Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
        }
        val root = AlarmScreen.build(c, taskId, host)
        if (root == null) return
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
            shownFor = taskId
            note(c, "shown")
        } catch (e: Exception) {
            note(c, "failed: ${e.javaClass.simpleName} ${e.message}")
        }
    }
}
