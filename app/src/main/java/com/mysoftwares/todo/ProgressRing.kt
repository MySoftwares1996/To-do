package com.mysoftwares.todo

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat

/** Small ring showing how much of today is done, with "3/8" in the middle. */
class ProgressRing @JvmOverloads constructor(c: Context, a: AttributeSet? = null) : View(c, a) {
    private val d = resources.displayMetrics.density
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 5 * d }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 5 * d; strokeCap = Paint.Cap.ROUND }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; textSize = 12 * d; isFakeBoldText = true }
    private val box = RectF()
    private var done = 0
    private var total = 0

    fun set(done: Int, total: Int) {
        this.done = done; this.total = total
        contentDescription = context.getString(R.string.ring_desc, done, total)
        invalidate()
    }

    override fun onMeasure(w: Int, h: Int) {
        val s = (48 * d).toInt()
        setMeasuredDimension(s, s)
    }

    override fun onDraw(canvas: Canvas) {
        track.color = ContextCompat.getColor(context, R.color.ios_fill)
        arc.color = com.google.android.material.color.MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary)
        txt.color = ContextCompat.getColor(context, R.color.ios_label)
        val pad = 4 * d
        box.set(pad, pad, width - pad, height - pad)
        canvas.drawOval(box, track)
        if (total > 0 && done > 0) canvas.drawArc(box, -90f, 360f * done.coerceAtMost(total) / total, false, arc)
        canvas.drawText("$done/$total", width / 2f, height / 2f + txt.textSize / 3f, txt)
    }
}
