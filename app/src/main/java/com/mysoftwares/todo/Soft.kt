package com.mysoftwares.todo

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator

/** Soft touch feedback: a pressed button or card shrinks a little and eases back, like iOS. */
object Soft {
    private val ease = DecelerateInterpolator(1.6f)
    private val spring = OvershootInterpolator(2f)

    /** The same soft press for rows in scrolling lists: it waits until the touch is not a scroll. */
    fun row(v: View) { v.stateListAnimator = android.animation.AnimatorInflater.loadStateListAnimator(v.context, R.animator.press_shrink) }

    @SuppressLint("ClickableViewAccessibility")
    fun press(v: View, scale: Float = 0.96f) {
        v.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> view.animate().scaleX(scale).scaleY(scale).setDuration(120).setInterpolator(ease).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> view.animate().scaleX(1f).scaleY(1f).setDuration(320).setInterpolator(spring).start()
            }
            false // the tap itself is handled as usual
        }
    }
}

fun <T : View> T.softPress(scale: Float = 0.96f): T = also { Soft.press(it, scale) }
