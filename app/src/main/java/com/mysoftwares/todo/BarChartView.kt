package com.mysoftwares.todo

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import androidx.core.content.ContextCompat
import com.google.android.material.color.MaterialColors

/** Small bar chart: one bar per month, value 0–100 (%); null = no data that month. */
class BarChartView(context: Context) : View(context) {
    var labels: List<String> = emptyList()
    var values: List<Float?> = emptyList()
    private val d = resources.displayMetrics.density
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val grid = Paint().apply { strokeWidth = 1f }

    init { minimumHeight = (170 * d).toInt() }

    override fun onMeasure(w: Int, h: Int) {
        setMeasuredDimension(MeasureSpec.getSize(w), (170 * d).toInt())
    }

    override fun onDraw(c: Canvas) {
        if (values.isEmpty()) return
        val accent = MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary)
        val sec = ContextCompat.getColor(context, R.color.ios_secondary)
        val lab = ContextCompat.getColor(context, R.color.ios_label)
        grid.color = ContextCompat.getColor(context, R.color.ios_separator)
        val left = 16 * d; val right = width - 16 * d
        val top = 26 * d; val bottom = height - 26 * d
        // 50 % and 100 % lines
        listOf(0f, 0.5f, 1f).forEach { f ->
            val y = bottom - (bottom - top) * f
            c.drawLine(left, y, right, y, grid)
        }
        val n = values.size
        val slot = (right - left) / n
        val bw = slot * 0.5f
        values.forEachIndexed { i, v ->
            val cx = left + slot * i + slot / 2
            text.textSize = 11 * d; text.color = sec
            c.drawText(labels.getOrElse(i) { "" }, cx, height - 8 * d, text)
            if (v == null) {
                text.color = sec; text.textSize = 11 * d
                c.drawText("–", cx, bottom - 6 * d, text)
                return@forEachIndexed
            }
            val h = (bottom - top) * (v / 100f).coerceIn(0f, 1f)
            bar.color = if (i == n - 1) accent else androidx.core.graphics.ColorUtils.setAlphaComponent(accent, 0x55) // the chosen month stands out
            c.drawRoundRect(RectF(cx - bw / 2, bottom - h, cx + bw / 2, bottom), 9 * d, 9 * d, bar)
            text.color = lab; text.textSize = 11 * d
            c.drawText("${v.toInt()}%", cx, bottom - h - 5 * d, text)
        }
    }
}
