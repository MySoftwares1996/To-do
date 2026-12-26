package com.mysoftwares.todo

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator

/** Soft touch feedback: a pressed button or card shrinks a little and eases back, like iOS. */
object Soft {
    private val ease = DecelerateInterpolator(1.6f)

    @SuppressLint("ClickableViewAccessibility")
    fun press(v: View, scale: Float = 0.96f) {
        v.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> view.animate().scaleX(scale).scaleY(scale).setDuration(90).setInterpolator(ease).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> view.animate().scaleX(1f).scaleY(1f).setDuration(180).setInterpolator(ease).start()
            }
            false // the tap itself is handled as usual
        }
    }
}

fun <T : View> T.softPress(scale: Float = 0.96f): T = also { Soft.press(it, scale) }
