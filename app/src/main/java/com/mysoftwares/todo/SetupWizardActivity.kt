package com.mysoftwares.todo

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton

/**
 * First start after a fresh install: 1) allow alarms and notifications, 2) weekly off,
 * 3) national holidays. Every step can be skipped; existing users never see it.
 */
class SetupWizardActivity : BaseActivity() {
    override val wrapWithToolbar = false
    override val lockable = false
    private var step = 0
    private lateinit var content: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(ContextCompat.getColor(context, R.color.ios_bg))
            val p = (24 * resources.displayMetrics.density).toInt()
            setPadding(p, p * 2, p, p)
        }
        // Scrolls on a small phone or with large text; otherwise it fills the screen as before.
        setContentView(android.widget.ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(ContextCompat.getColor(context, R.color.ios_bg))
            addView(content, android.view.ViewGroup.LayoutParams(-1, -2))
        })
        step = savedInstanceState?.getInt("step") ?: -1 // -1 = the welcome screen
        // The notification question is asked here, so the main screen does not ask again.
        getSharedPreferences("main", MODE_PRIVATE).edit().putBoolean("asked_notifications", true).apply()
        render()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("step", step)
    }

    private fun finishSetup() {
        getSharedPreferences("main", MODE_PRIVATE).edit().putBoolean("setup_done", true).apply()
        finish()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    /** First screen: start a new setup, or bring everything back from a backup file. */
    private fun renderWelcome() {
        content.removeAllViews()
        content.gravity = Gravity.START
        fun label(t: String, size: Float, bold: Boolean, color: Int, top: Int) = content.addView(TextView(this).apply {
            text = t; textSize = size; setTextColor(ContextCompat.getColor(context, color))
            if (bold) typeface = android.graphics.Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) })
        label(getString(R.string.wel_title) + " 👋", 34f, true, R.color.ios_label, 8)
        label(getString(R.string.wel_sub), 17f, false, R.color.ios_secondary, 14)
        fun card(emoji: String, title: String, msg: String, onClick: () -> Unit) = content.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(18))
            background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(28).toFloat(); setColor(ContextCompat.getColor(context, R.color.ios_cell)) }
            elevation = dp(2).toFloat()
            isClickable = true
            setOnClickListener { onClick() }
            addView(TextView(context).apply { text = "$emoji  $title"; textSize = 22f; setTextColor(ContextCompat.getColor(context, R.color.ios_label)) })
            addView(TextView(context).apply { text = msg; textSize = 15f; setTextColor(ContextCompat.getColor(context, R.color.ios_secondary)); setPadding(0, dp(6), 0, 0) })
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(18) })
        card("✨", getString(R.string.wel_fresh_title), getString(R.string.wel_fresh_msg)) { step = 0; render() }
        card("♻️", getString(R.string.wel_restore_title), getString(R.string.wel_restore_msg)) {
            // The wizard is done once a backup is restored: the app already has its settings and tasks.
            getSharedPreferences("main", MODE_PRIVATE).edit().putBoolean("setup_done", true).apply()
            startActivity(Intent(this, BackupActivity::class.java).putExtra(BackupActivity.EXTRA_RESTORE_NOW, true))
            finish()
        }
        label(getString(R.string.wel_note), 14f, false, R.color.ios_secondary, 18)
    }

    private fun render() {
        if (step < 0) { renderWelcome(); return }
        content.gravity = Gravity.CENTER_HORIZONTAL
        content.removeAllViews()
        // progress dots
        content.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER
            for (i in 0..2) addView(View(context).apply {
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = dp(4).toFloat()
                    setColor(if (i == step) com.google.android.material.color.MaterialColors.getColor(this@SetupWizardActivity.content, androidx.appcompat.R.attr.colorPrimary) else 0xFFD1D1D6.toInt())
                }
            }, LinearLayout.LayoutParams(if (i == step) dp(18) else dp(7), dp(7)).apply { marginStart = dp(3); marginEnd = dp(3) })
        })
        fun text(t: String, size: Float, bold: Boolean = false, color: Int = R.color.ios_label, top: Int = 12) =
            content.addView(TextView(this).apply {
                text = t; textSize = size; gravity = Gravity.CENTER
                setTextColor(ContextCompat.getColor(context, color))
                if (bold) typeface = android.graphics.Typeface.DEFAULT_BOLD
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) })

        when (step) {
            0 -> {
                text("🔔", 46f, top = 28)
                text(getString(R.string.wiz_alarm_title), 22f, bold = true)
                text(getString(R.string.wiz_alarm_msg), 15f, color = R.color.ios_secondary)
                content.addView(MaterialButton(this).apply {
                    text = getString(R.string.wiz_allow)
                    setOnClickListener {
                        if (Build.VERSION.SDK_INT >= 33 &&
                            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                        ) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
                        else next()
                    }
                }, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(28) })
            }
            1 -> {
                text("🗓️", 46f, top = 28)
                text(getString(R.string.wiz_off_title), 22f, bold = true)
                text(getString(R.string.wiz_off_msg), 15f, color = R.color.ios_secondary)
                val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                WorkDays.OffDays.entries.forEach { o ->
                    box.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                        text = (if (WorkDays.offDays == o) "✓  " else "") + o.label
                        setOnClickListener { WorkDays.set(this@SetupWizardActivity, o); render() }
                    }, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(8) })
                }
                content.addView(box, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(20) })
                content.addView(MaterialButton(this).apply {
                    text = getString(R.string.wiz_next); setOnClickListener { next() }
                }, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(20) })
            }
            else -> {
                text("🏛️", 46f, top = 28)
                text(getString(R.string.wiz_hol_title), 22f, bold = true)
                text(getString(R.string.wiz_hol_msg), 15f, color = R.color.ios_secondary)
                content.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    text = getString(R.string.hol_national)
                    setOnClickListener {
                        WorkDays.setHolidays(this@SetupWizardActivity, WorkDays.holidays + WorkDays.nationalHolidays().toMap())
                        text = getString(R.string.wiz_added)
                        isEnabled = false
                    }
                }, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(24) })
                content.addView(MaterialButton(this).apply {
                    text = getString(R.string.wiz_finish); setOnClickListener { finishSetup() }
                }, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(12) })
            }
        }
        content.addView(View(this), LinearLayout.LayoutParams(-1, 0, 1f))
        content.addView(TextView(this).apply {
            text = getString(R.string.wiz_skip); textSize = 14f; gravity = Gravity.CENTER
            setTextColor(ContextCompat.getColor(context, R.color.ios_secondary))
            setPadding(dp(16), dp(14), dp(16), dp(14))
            setOnClickListener { if (step < 2) next() else finishSetup() }
            if (step == 0) setOnLongClickListener { finishSetup(); true }
        })
        if (step == 0) content.addView(TextView(this).apply {
            text = getString(R.string.wiz_skip_all); textSize = 12f; gravity = Gravity.CENTER
            setTextColor(ContextCompat.getColor(context, R.color.ios_secondary))
            setPadding(dp(16), 0, dp(16), dp(8))
            setOnClickListener { finishSetup() }
        })
    }

    private fun next() { step++; render() }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        next()
    }
}
