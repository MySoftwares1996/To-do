package com.mysoftwares.todo

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.google.android.material.card.MaterialCardView

/** Builds iOS-style grouped lists from code: section labels, white rounded groups, rows, footers. */
class IosList(private val ctx: Context, val root: LinearLayout) {
    private val d = ctx.resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()

    fun clear() = root.removeAllViews()

    /** Vertical gap between groups (when no section label is used). */
    fun spacer() = root.addView(View(ctx), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(12)))

    fun label(text: String) {
        root.addView(TextView(ctx).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setTextColor(ContextCompat.getColor(ctx, R.color.ios_secondary))
            setPadding(dp(14), dp(20), dp(12), dp(8))
        })
    }

    fun footer(text: String) {
        root.addView(TextView(ctx).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(ContextCompat.getColor(ctx, R.color.ios_secondary))
            setPadding(dp(16), dp(6), dp(16), 0)
        })
    }

    /** A see-through rounded group; add rows with [Group.row]. */
    fun group(): Group {
        val card = MaterialCardView(ctx, null, 0).apply {
            setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.ios_cell))
            radius = 24 * d
            cardElevation = 0f
            strokeWidth = dp(1)
            strokeColor = ContextCompat.getColor(ctx, R.color.glass_edge)
        }
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        card.addView(box)
        root.addView(card, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = if (root.childCount > 0 && root.getChildAt(root.childCount - 1) is MaterialCardView) dp(16) else 0 })
        return Group(box)
    }

    inner class Group(private val box: LinearLayout) {
        /** Adds any custom view as a row (e.g. a grid of colour swatches). */
        fun custom(view: View) {
            if (box.childCount > 0) box.addView(View(ctx).apply {
                setBackgroundColor(ContextCompat.getColor(ctx, R.color.ios_separator))
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1).apply { marginStart = dp(16) })
            box.addView(view)
        }

        /** Title (+ optional subtitle) with an iOS-style switch on the right. */
        fun switchRow(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(54)
                setPadding(dp(16), dp(8), dp(16), dp(8))
            }
            val texts = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            texts.addView(TextView(ctx).apply {
                text = title
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setTextColor(ContextCompat.getColor(ctx, R.color.ios_label))
            })
            if (subtitle != null) texts.addView(TextView(ctx).apply {
                text = subtitle
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(ContextCompat.getColor(ctx, R.color.ios_secondary))
            })
            row.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            val sw = android.view.LayoutInflater.from(ctx).inflate(R.layout.ios_switch, row, false) as androidx.appcompat.widget.SwitchCompat
            sw.isChecked = checked
            sw.setOnCheckedChangeListener { _, on -> onChange(on) }
            row.addView(sw)
            row.setOnClickListener { sw.toggle() }
            Soft.row(row)
            custom(row)
        }

        /** A row that opens something: soft coloured icon, title, optional value and "›". */
        fun iconRow(icon: Int, color: Int, title: String, value: String = "", onClick: () -> Unit) {
            val first = box.childCount == 0
            val row = row(title, if (value.isEmpty()) "›" else "$value  ›", onClick = onClick) as LinearLayout
            // the line above starts under the title, not under the icon
            if (!first) (box.getChildAt(box.childCount - 2).layoutParams as LinearLayout.LayoutParams).marginStart = dp(62)
            row.addView(ImageView(ctx).apply {
                setImageResource(icon)
                setPadding(dp(7), dp(7), dp(7), dp(7))
                imageTintList = ColorStateList.valueOf(color)
                background = GradientDrawable().apply { cornerRadius = 11 * d; setColor(ColorUtils.setAlphaComponent(color, 0x22)) }
            }, 0, LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginEnd = dp(12) })
        }

        /** A row: optional colour dot, title, value on the right. Returns the row view. */
        fun row(
            title: String, value: String = "", dot: Int? = null, titleColor: Int? = null,
            centered: Boolean = false, onClick: (() -> Unit)? = null,
        ): View {
            if (box.childCount > 0) box.addView(View(ctx).apply {
                setBackgroundColor(ContextCompat.getColor(ctx, R.color.ios_separator))
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1).apply {
                marginStart = if (dot != null) dp(44) else dp(16)
            })
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = if (centered) Gravity.CENTER else Gravity.CENTER_VERTICAL
                minimumHeight = dp(52)
                setPadding(dp(16), dp(8), dp(16), dp(8))
                if (onClick != null) {
                    val tv = TypedValue()
                    ctx.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
                    setBackgroundResource(tv.resourceId)
                    setOnClickListener { onClick() }
                    Soft.row(this)
                }
            }
            if (dot != null) row.addView(View(ctx).apply {
                background = ContextCompat.getDrawable(ctx, R.drawable.bg_icon_circle)!!.mutate().also { it.setTint(dot) }
            }, LinearLayout.LayoutParams(dp(14), dp(14)).apply { marginEnd = dp(14) })
            row.addView(TextView(ctx).apply {
                text = title
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setTextColor(titleColor ?: ContextCompat.getColor(ctx, R.color.ios_label))
            }, LinearLayout.LayoutParams(if (centered) LinearLayout.LayoutParams.WRAP_CONTENT else 0, LinearLayout.LayoutParams.WRAP_CONTENT, if (centered) 0f else 1f))
            if (value.isNotEmpty()) row.addView(TextView(ctx).apply {
                text = value
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (value == "✓") 18f else 16f)
                setTextColor(
                    if (value == "✓") com.google.android.material.color.MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary)
                    else ContextCompat.getColor(ctx, R.color.ios_secondary)
                )
            })
            box.addView(row)
            return row
        }
    }
}
