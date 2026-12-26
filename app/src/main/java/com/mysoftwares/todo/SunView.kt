package com.mysoftwares.todo

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.util.TypedValue
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import java.time.LocalDateTime
import kotlin.math.cos
import kotlin.math.sin

/** The sun on its path. Slide it (or tap the path) to choose a time; [onMove] gets every new time. */
@SuppressLint("ViewConstructor")
class SunView(
    context: Context, private val range: SunPath.Range, start: LocalDateTime,
    private val caption: String, private val clock: (LocalDateTime) -> String,
    private val onMove: (LocalDateTime) -> Unit,
) : View(context) {
    var time: LocalDateTime = start
        private set
    private var fraction = range.fraction(start)

    private fun dp(v: Float) = v * resources.displayMetrics.density
    private fun sp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)
    private val ink = 0xFF3A1C10.toInt()
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = dp(3f); color = 0x733A1C10; strokeCap = Paint.Cap.ROUND
        pathEffect = DashPathEffect(floatArrayOf(dp(2f), dp(10f)), 0f)
    }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55FFFFFF }
    private val sun = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFF6D8.toInt() }
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF2A93B.toInt(); style = Paint.Style.STROKE; strokeWidth = dp(3f) }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink }

    private val side = dp(44f)
    private val cx get() = width / 2f
    private val rx get() = width / 2f - side
    private val cy get() = height - dp(54f)
    private val ry get() = cy - dp(38f)

    init { isFocusable = true; describe() }

    private fun describe() { contentDescription = caption + " " + clock(time) }

    override fun onDraw(c: Canvas) {
        c.drawArc(RectF(cx - rx, cy - ry, cx + rx, cy + ry), 180f, 180f, false, line)
        val a = Math.PI * fraction
        val x = cx - rx * cos(a).toFloat()
        val y = cy - ry * sin(a).toFloat()
        c.drawCircle(x, y, dp(38f), glow)
        c.drawCircle(x, y, dp(25f), sun)
        c.drawCircle(x, y, dp(25f), rim)

        fun put(s: String, size: Float, bold: Boolean, x: Float, y: Float, max: Float, align: Paint.Align = Paint.Align.CENTER) {
            text.textAlign = align
            text.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            text.textSize = sp(size)
            val w = text.measureText(s)
            if (w > max) text.textSize *= max / w
            c.drawText(s, x, y, text)
        }
        val inside = rx * 1.45f
        // A low path (small phone) has no room for two lines inside: the caption goes between the two end times.
        if (ry < dp(110f)) put(caption, 14f, false, cx, height - dp(8f), width * 0.4f)
        else put(caption, 16f, false, cx, cy - dp(58f), inside)
        put(clock(time), 38f, true, cx, cy - dp(14f), inside)
        put(clock(range.from), 14f, true, dp(20f), height - dp(8f), width * 0.45f, Paint.Align.LEFT)
        put(clock(range.to), 14f, true, width - dp(20f), height - dp(8f), width * 0.45f, Paint.Align.RIGHT)
    }

    private fun moveTo(f: Float) {
        fraction = f.coerceIn(0f, 1f)
        val t = range.at(fraction)
        if (t != time) {
            time = t
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            describe()
            onMove(t)
        }
        invalidate()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                if (rx > 0 && ry > 0) moveTo(SunPath.fractionAt((e.x - cx) / rx, (cy - e.y) / ry))
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { fraction = range.fraction(time); invalidate() } // rests on the chosen time
        }
        return true
    }

    // Screen reader: swipe up / down moves the time by a quarter of an hour, like a slider.
    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.SeekBar"
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        val by = when (action) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> SunPath.STEP_MIN
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> -SunPath.STEP_MIN
            else -> return super.performAccessibilityAction(action, arguments)
        }
        moveTo(range.fraction(time.plusMinutes(by.toLong())))
        return true
    }
}
