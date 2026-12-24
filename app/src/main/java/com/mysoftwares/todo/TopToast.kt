package com.mysoftwares.todo

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast

/**
 * A short message that slides in at the TOP of the screen, under the status bar, where it never covers
 * the buttons and lists at the bottom. (The system Toast is always placed at the bottom on new Android.)
 * Outside an activity (a notification button) it falls back to the normal Toast.
 */
object TopToast {
    private val main = Handler(Looper.getMainLooper())
    private var current: View? = null
    private var hide: Runnable? = null

    fun show(c: Context, msg: String, long: Boolean = false, extraTopDp: Int = 0) {
        val a = c as? Activity
        if (a == null || a.isFinishing || a.isDestroyed) {
            Toast.makeText(c.applicationContext, msg, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show(); return
        }
        main.post {
            // The screen closed right after asking for the message (e.g. "Alarm set" then finish()): use the system one.
            if (a.isFinishing || a.isDestroyed) { Toast.makeText(a.applicationContext, msg, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show(); return@post }
            remove()
            val d = a.resources.displayMetrics.density
            val bar = a.resources.getIdentifier("status_bar_height", "dimen", "android").let { if (it > 0) a.resources.getDimensionPixelSize(it) else (24 * d).toInt() }
            val tv = TextView(a).apply {
                text = msg; textSize = 15f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD
                maxLines = 3; gravity = Gravity.CENTER_VERTICAL
                setPadding((18 * d).toInt(), (12 * d).toInt(), (18 * d).toInt(), (12 * d).toInt())
                background = GradientDrawable().apply { cornerRadius = 26 * d; setColor(Color.parseColor("#F21C1C1E")) }
                elevation = 8 * d
                isClickable = true
                setOnClickListener { remove() }
            }
            val lp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
                .apply { topMargin = bar + ((8 + extraTopDp) * d).toInt(); marginStart = (16 * d).toInt(); marginEnd = (16 * d).toInt() }
            (a.window.decorView as ViewGroup).addView(tv, lp)
            tv.alpha = 0f; tv.translationY = -20 * d
            tv.animate().alpha(1f).translationY(0f).setDuration(180).start()
            current = tv
            hide = Runnable { remove() }.also { main.postDelayed(it, if (long) 3500 else 2200) }
        }
    }

    private fun remove() {
        hide?.let { main.removeCallbacks(it) }; hide = null
        current?.let { v -> (v.parent as? ViewGroup)?.removeView(v) }
        current = null
    }
}
