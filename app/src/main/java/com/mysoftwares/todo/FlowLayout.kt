package com.mysoftwares.todo

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup

/**
 * Children sit side by side and wrap onto the next line when they do not fit, so a task card grows
 * taller instead of cutting its tags off. Children use their own margins; [rowGap] separates the lines.
 */
class FlowLayout @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : ViewGroup(context, attrs) {

    private val rowGap = (4 * resources.displayMetrics.density).toInt()

    override fun checkLayoutParams(p: LayoutParams?) = p is MarginLayoutParams
    override fun generateLayoutParams(attrs: AttributeSet?) = MarginLayoutParams(context, attrs)
    override fun generateLayoutParams(p: LayoutParams?) = MarginLayoutParams(p ?: MarginLayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    override fun generateDefaultLayoutParams() = MarginLayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val maxW = MeasureSpec.getSize(widthSpec) - paddingLeft - paddingRight
        var x = 0; var rowH = 0; var y = 0; var widest = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == View.GONE) continue
            measureChildWithMargins(c, widthSpec, 0, heightSpec, 0)
            val lp = c.layoutParams as MarginLayoutParams
            val w = c.measuredWidth + lp.leftMargin + lp.rightMargin
            val h = c.measuredHeight + lp.topMargin + lp.bottomMargin
            if (x > 0 && x + w > maxW) { y += rowH + rowGap; x = 0; rowH = 0 }
            x += w; rowH = maxOf(rowH, h); widest = maxOf(widest, x)
        }
        y += rowH
        setMeasuredDimension(
            resolveSize(widest + paddingLeft + paddingRight, widthSpec),
            resolveSize(y + paddingTop + paddingBottom, heightSpec),
        )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val maxW = r - l - paddingLeft - paddingRight
        var x = 0; var y = 0; var rowH = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == View.GONE) continue
            val lp = c.layoutParams as MarginLayoutParams
            val w = c.measuredWidth + lp.leftMargin + lp.rightMargin
            val h = c.measuredHeight + lp.topMargin + lp.bottomMargin
            if (x > 0 && x + w > maxW) { y += rowH + rowGap; x = 0; rowH = 0 }
            val left = paddingLeft + x + lp.leftMargin
            val top = paddingTop + y + lp.topMargin
            c.layout(left, top, left + c.measuredWidth, top + c.measuredHeight)
            x += w; rowH = maxOf(rowH, h)
        }
    }
}
