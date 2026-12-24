package com.mysoftwares.todo

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.snackbar.Snackbar
import java.io.File

class MainActivity : BaseActivity() {
    override val wrapWithToolbar = false
    override val lockable = false // the main screen shows its own lock cover

    private lateinit var adapter: TaskAdapter
    private lateinit var list: RecyclerView
    private var tab = Tab.TODAY
    private var onSettings = false
    private var query = ""
    private var searchOpen = false
    private lateinit var search: android.widget.EditText
    private lateinit var bottomNav: PillTabBar
    private lateinit var settingsPage: View
    private var askedPermission = false
    private val io = AppExecutors.io
    private val updates by lazy { UpdateUi(this) }
    private lateinit var listBox: androidx.swiperefreshlayout.widget.SwipeRefreshLayout
    /** New problems for the banner; checked in the background when the app opens (not on every refresh). */
    private var problemCount = 0
    /** Each refresh gets a number; an older background load never overwrites a newer one. */
    private var refreshGen = 0
    private var filter = TaskFilter.ALL
    /** Filter by colour label (null = all). */
    private var labelFilter: String? = null
    /** Show only tasks due in this date range (picked with the 📅 pill). */
    private var dateRange: Pair<java.time.LocalDate, java.time.LocalDate>? = null
    private var knownLabels: List<String> = emptyList()
    /** Upcoming: single day chosen in the week strip (null = all). */
    private var onlyDay: java.time.LocalDate? = null
    private val grouped by lazy { Appearance.listStyle(this) == Appearance.ListStyle.COMPACT }

    /** Refresh once a minute so "in 5 minutes" / overdue colours stay current. */
    private val ticker = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() { refresh(); ticker.postDelayed(this, 60_000) }
    }

    /** Select several tasks: ids of the selected ones. */
    private val selection = linkedSetOf<Long>()
    private var selecting = false

    /**
     * One Back handler, like WhatsApp: close selection → close search → clear filters →
     * go to the first tab (Today) → only then leave the app.
     */
    private val backHandler = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            when {
                selecting -> stopSelect()
                searchOpen -> toggleSearch()
                filter != TaskFilter.ALL || onlyDay != null || labelFilter != null || dateRange != null || dateRange != null -> {
                    filter = TaskFilter.ALL; onlyDay = null; labelFilter = null; dateRange = null
                    buildFilterChips(); refresh()
                }
                onSettings || tab != Tab.TODAY -> bottomNav.select(R.id.tab_today)
                else -> { isEnabled = false; onBackPressedDispatcher.onBackPressed() }
            }
            updateBackState()
        }
    }

    /** Back is handled here only while there is something to go back from; on Today it exits normally. */
    private fun updateBackState() {
        backHandler.isEnabled = selecting || searchOpen || filter != TaskFilter.ALL || onlyDay != null || labelFilter != null ||
            onSettings || tab != Tab.TODAY
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        val bar = findViewById<MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(bar)
        run {
            val maxW = resources.displayMetrics.widthPixels - (resources.displayMetrics.density * 215).toInt()
            findViewById<android.widget.TextView>(R.id.header_title).maxWidth = maxW
            findViewById<android.widget.TextView>(R.id.header_subtitle).maxWidth = maxW
        }
        supportActionBar?.setDisplayShowTitleEnabled(false) // own title + summary views (never cut off)
        list = findViewById(R.id.list)
        listBox = findViewById(R.id.list_box)
        listBox.setColorSchemeColors(com.google.android.material.color.MaterialColors.getColor(list, androidx.appcompat.R.attr.colorPrimary))
        // Pull down: re-arm every alarm and reload the list.
        listBox.setOnRefreshListener {
            io.execute {
                AlarmScheduler.rescheduleAll(this)
                val n = Reliability.newProblemCount(this)
                runOnUiThread {
                    problemCount = n
                    refresh()
                    listBox.isRefreshing = false
                    TopToast.show(this, getString(R.string.main_refreshed), extraTopDp = 72) // below the title, never over it
                }
            }
        }
        settingsPage = findViewById(R.id.settings_page)
        search = findViewById(R.id.search)
        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) { query = s?.toString().orEmpty(); refresh(); updateRecent() }
        })
        search.setOnEditorActionListener { _, _, _ -> saveRecent(search.text.toString()); true }
        bottomNav = findViewById(R.id.bottom_nav)
        bottomNav.setItems(listOf(
            PillTabBar.Item(R.id.tab_today, R.drawable.ic_calendar, getString(R.string.ui_today)),
            PillTabBar.Item(R.id.tab_upcoming, R.drawable.ic_clock, getString(R.string.ui_upcoming)),
            PillTabBar.Item(R.id.tab_done, R.drawable.ic_check_circle, getString(R.string.ui_done_2)),
            PillTabBar.Item(R.id.tab_settings, R.drawable.ic_settings, getString(R.string.ui_settings)),
        ))
        onBackPressedDispatcher.addCallback(this, backHandler)

        adapter = TaskAdapter(
            onClick = { startActivity(Intent(this, EditTaskActivity::class.java).putExtra(AlarmScheduler.EXTRA_TASK_ID, it.id)) },
            onCheck = { toggleDone(it) },
            onLongPress = { showTaskMenu(it) },
            onHistory = { h, longPress -> if (longPress) showHistoryMenu(h) else undoHistory(h) },
            onChecklist = { showChecklist(it) },
            onHeaderAction = { key -> if (key == "overdue") rescheduleMissed() },
            onBanner = { open ->
                Reliability.markSeen(this) // don't show it again after updates
                problemCount = 0
                if (open) startActivity(Intent(this, SetupActivity::class.java)) else refresh()
            },
            grouped = grouped,
            colorCards = Appearance.listStyle(this) == Appearance.ListStyle.COLOR,
        )
        adapter.onSelect = { t -> if (!selection.remove(t.id)) selection += t.id; updateSelect() }
        adapter.onSelectHistory = { h -> if (!histSelection.remove(h.id)) histSelection += h.id; updateSelect() }
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        list.itemAnimator?.changeDuration = 150

        buildFilterChips()
        findViewById<View>(R.id.fab_add).setOnClickListener {
            startActivity(Intent(this, EditTaskActivity::class.java))
        }
        findViewById<View>(R.id.fab_add).setOnLongClickListener { quickAdd(); true }
        bottomNav.onSelect = { id ->
            when (id) {
                R.id.tab_today -> showTab(Tab.TODAY)
                R.id.tab_upcoming -> showTab(Tab.UPCOMING)
                R.id.tab_done -> showTab(Tab.DONE)
                R.id.tab_settings -> showSettings()
            }
        }
        val saved = savedInstanceState?.getString("tab")
        bottomNav.select(when (saved) {
            "UPCOMING" -> R.id.tab_upcoming
            "DONE" -> R.id.tab_done
            "SETTINGS" -> R.id.tab_settings
            else -> R.id.tab_today
        }, animate = false, notify = false)
        when (saved) {
            "UPCOMING" -> showTab(Tab.UPCOMING)
            "DONE" -> showTab(Tab.DONE)
            "SETTINGS" -> showSettings()
            else -> showTab(Tab.TODAY)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("tab", if (onSettings) "SETTINGS" else tab.name)
    }

    private fun showTab(t: Tab) {
        if (selecting) stopSelect()
        if (t != Tab.UPCOMING) onlyDay = null
        if (t != Tab.TODAY && filter == TaskFilter.OVERDUE) filter = TaskFilter.ALL
        tab = t
        buildFilterChips()
        onSettings = false
        setHeader(t.title, null)
        listBox.visibility = View.VISIBLE
        findViewById<View>(R.id.filter_bar).visibility = View.VISIBLE
        findViewById<View>(R.id.fab_add).visibility = View.VISIBLE
        settingsPage.visibility = View.GONE
        search.visibility = if (searchOpen) View.VISIBLE else View.GONE
        updateBackState()
        invalidateOptionsMenu()
        refresh()
        list.scrollToPosition(0)
        // Live animation: the list slides in and tasks drop in one after another.
        animateIn(list)
        list.scheduleLayoutAnimation()
    }

    private fun showSettings() {
        if (selecting) stopSelect()
        onSettings = true
        setHeader(getString(R.string.ui_settings), getString(R.string.main_settings_sub, Updater.currentVersionName))
        listBox.visibility = View.GONE
        findViewById<View>(R.id.filter_bar).visibility = View.GONE
        findViewById<View>(R.id.week_strip).visibility = View.GONE
        findViewById<View>(R.id.fab_add).visibility = View.GONE
        settingsPage.visibility = View.VISIBLE
        search.visibility = View.GONE
        updateBackState()
        invalidateOptionsMenu()
        refreshSettings()
        animateIn(settingsPage)
    }

    // ---- Settings tab (short list; details are one tap deeper) ----

    private fun refreshSettings() {
        val list = IosList(this, findViewById(R.id.settings_content))
        list.clear()
        val accent = com.google.android.material.color.MaterialColors.getColor(list.root, androidx.appcompat.R.attr.colorPrimary)
        val problems = Reliability.problemCount(this)

        val dd = resources.displayMetrics.density
        fun pill(text: String, fg: Int, bg: Int, onTap: () -> Unit) = com.google.android.material.button.MaterialButton(this).apply {
            this.text = text; isAllCaps = false; textSize = 15f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
            setTextColor(fg); backgroundTintList = android.content.res.ColorStateList.valueOf(bg)
            cornerRadius = (16 * dd).toInt(); insetTop = 0; insetBottom = 0; elevation = 0f; stateListAnimator = null
            minHeight = (48 * dd).toInt(); minimumHeight = (48 * dd).toInt(); setPadding((8 * dd).toInt(), (10 * dd).toInt(), (8 * dd).toInt(), (10 * dd).toInt())
            setOnClickListener { onTap() }
        }
        // Two quick buttons at the top: Clear completed, Test alarm
        val buttons = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL }
        buttons.addView(pill(getString(R.string.msg_clear_completed), ContextCompat.getColor(this, R.color.card_hi_text), ContextCompat.getColor(this, R.color.card_hi)) { clearCompleted() },
            android.widget.LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = (5 * dd).toInt() })
        buttons.addView(pill(getString(R.string.set_test_short), ContextCompat.getColor(this, R.color.card_no_text), ContextCompat.getColor(this, R.color.accent_blue_container)) { testAlarm() },
            android.widget.LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = (5 * dd).toInt() })
        list.root.addView(buttons, android.widget.LinearLayout.LayoutParams(-1, -2).apply { topMargin = (8 * dd).toInt() })

        // Alarm health: a coloured card, green when all is well, amber when something needs fixing
        val ok = problems == 0
        val card = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding((16 * dd).toInt(), (14 * dd).toInt(), (16 * dd).toInt(), (14 * dd).toInt())
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 18 * dd
                setColor(ContextCompat.getColor(context, if (ok) R.color.ios_cell else R.color.card_md))
            }
            isClickable = true; isFocusable = true
            foreground = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x22000000), null, android.graphics.drawable.GradientDrawable().apply { cornerRadius = 18 * dd; setColor(android.graphics.Color.WHITE) })
            setOnClickListener { startActivity(Intent(this@MainActivity, SetupActivity::class.java)) }
            addView(View(context).apply {
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(ContextCompat.getColor(context, if (ok) R.color.ios_green else R.color.ios_orange))
                }
            }, android.widget.LinearLayout.LayoutParams((10 * dd).toInt(), (10 * dd).toInt()).apply { marginEnd = (12 * dd).toInt() })
            addView(android.widget.LinearLayout(context).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                addView(android.widget.TextView(context).apply {
                    text = getString(R.string.set_alarm_check); textSize = 16f
                    typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
                    setTextColor(ContextCompat.getColor(context, R.color.ios_label))
                })
                addView(android.widget.TextView(context).apply {
                    text = if (ok) getString(R.string.set_all_set) else getString(R.string.set_to_fix, problems); textSize = 13f
                    setTextColor(ContextCompat.getColor(context, if (ok) R.color.ios_secondary else R.color.card_md_text))
                })
            }, android.widget.LinearLayout.LayoutParams(0, -2, 1f))
            addView(android.widget.TextView(context).apply { text = "›"; textSize = 22f; setTextColor(ContextCompat.getColor(context, R.color.ios_secondary)) })
        }
        list.root.addView(card, android.widget.LinearLayout.LayoutParams(-1, -2).apply { topMargin = (12 * dd).toInt() })
        list.spacer()
        list.group().row(getString(R.string.diag_title), "›", dot = ContextCompat.getColor(this, R.color.ios_gray)) {
            startActivity(Intent(this, DiagnosticsActivity::class.java))
        }

        list.label(getString(R.string.set_sec_alarms))
        val alarms = list.group()
        alarms.row(getString(R.string.set_alarms_snooze), "›", dot = ContextCompat.getColor(this, R.color.ios_red)) {
            startActivity(Intent(this, AlarmSettingsActivity::class.java))
        }

        list.label(getString(R.string.set_sec_days_off))
        list.group().row(getString(R.string.set_workdays), "›", dot = ContextCompat.getColor(this, R.color.ios_orange)) {
            startActivity(Intent(this, WorkDaysActivity::class.java))
        }

        list.label(getString(R.string.set_sec_look))
        val look = list.group()
        look.row(getString(R.string.appearance_title), "›", dot = accent) {
            startActivity(Intent(this, AppearanceActivity::class.java))
        }
        look.row(getString(R.string.lock_setting), if (AppLock.enabled(this)) getString(R.string.main_on) else getString(R.string.main_off),
            dot = ContextCompat.getColor(this, R.color.ios_gray)) { toggleLock() }

        list.label(getString(R.string.set_sec_data))
        val data = list.group()
        data.row(getString(R.string.backup_title), if (Backup.isOn(this)) getString(R.string.main_on) else getString(R.string.main_off),
            dot = ContextCompat.getColor(this, R.color.ios_indigo)) { startActivity(Intent(this, BackupActivity::class.java)) }
        data.row(getString(R.string.msg_monthly_report), "›", dot = ContextCompat.getColor(this, R.color.ios_green)) {
            startActivity(Intent(this, ReportActivity::class.java))
        }
        data.row(getString(R.string.msg_check_for_updates), Updater.currentVersionName + " ›",
            dot = ContextCompat.getColor(this, R.color.ios_gray)) { updates.checkForUpdate(manual = true) }

        list.spacer()
        list.group().row(getString(R.string.del_all_title), titleColor = ContextCompat.getColor(this, R.color.ios_red), centered = true) {
            deleteAllTasks()
        }
        list.footer(getString(R.string.del_all_footer))
    }

    /** Settings: removes every task and its alarms, after one clear warning. Undo brings them all back. */
    private fun deleteAllTasks() {
        val tasks = TaskDb.get(this).all()
        if (tasks.isEmpty()) { toast(getString(R.string.del_all_none)); return }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.del_all_title))
            .setMessage(getString(R.string.del_all_msg, tasks.size))
            .setPositiveButton(getString(R.string.del_all_title)) { _, _ ->
                bg({
                    TaskDb.get(this).inTransaction { tasks.forEach { TaskActions.delete(this, it.id) } }
                }) {
                    refresh()
                    Snackbar.make(findViewById(R.id.root), getString(R.string.del_all_done, tasks.size), Snackbar.LENGTH_LONG)
                        .setAnchorView(R.id.bottom_nav)
                        .setAction(getString(R.string.main_undo)) {
                            bg({
                                tasks.forEach { t -> TaskDb.get(this).restore(t); TaskDb.get(this).get(t.id)?.let { AlarmScheduler.schedule(this, it) } }
                            }) { refresh() }
                        }
                        .show()
                }
            }
            .setNegativeButton(getString(R.string.ui_cancel), null)
            .show()
    }

    /** Turning the lock on or off asks for the fingerprint / PIN first. */
    private fun toggleLock() {
        if (!AppLock.available(this)) { toast(getString(R.string.lock_no_screen_lock)); return }
        val turnOn = !AppLock.enabled(this)
        AppLock.prompt(this, onSuccess = {
            AppLock.setEnabled(this, turnOn)
            toast(getString(if (turnOn) R.string.lock_on else R.string.lock_off))
            refreshSettings()
        })
    }

    private fun testAlarm() {
        val at = System.currentTimeMillis() + 60_000
        val task = Task(title = getString(R.string.msg_test_alarm), notes = getString(R.string.main_test_notes), startAt = at, dueAt = at)
        bg({
            AlarmScheduler.schedule(this, TaskDb.get(this).save(task))
            AlarmPrefs.markTested(this)
        }) { toast(getString(R.string.msg_test_alarm_in_1_minute_lock_the_phone_)) }
    }

    /** Full-screen cover while the app is locked. */
    private var lockCover: View? = null

    private fun showLockIfNeeded() {
        if (!AppLock.needsUnlock(this)) { removeLockCover(); return }
        // Cover already shown (e.g. the prompt was cancelled): wait for the Unlock button, no prompt loop.
        if (lockCover != null) return
        run {
            val root = findViewById<android.view.ViewGroup>(R.id.root)
            val cover = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                gravity = android.view.Gravity.CENTER
                setBackgroundColor(ContextCompat.getColor(context, R.color.ios_bg))
                isClickable = true; isFocusable = true // blocks touches to the list behind
                elevation = 100f
                addView(android.widget.TextView(context).apply {
                    text = "🔒"; textSize = 44f; gravity = android.view.Gravity.CENTER
                })
                addView(android.widget.TextView(context).apply {
                    text = getString(R.string.lock_locked); textSize = 17f; gravity = android.view.Gravity.CENTER
                    setTextColor(ContextCompat.getColor(context, R.color.ios_label))
                    setPadding(0, 16, 0, 24)
                })
                addView(com.google.android.material.button.MaterialButton(context).apply {
                    text = getString(R.string.lock_unlock)
                    setOnClickListener { askUnlock() }
                })
            }
            root.addView(cover, android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT))
            lockCover = cover
        }
        askUnlock()
    }

    private fun askUnlock() = AppLock.prompt(this, onSuccess = { removeLockCover() })

    private fun removeLockCover() {
        lockCover?.let { v -> v.animate().alpha(0f).setDuration(180).withEndAction { (v.parent as? android.view.ViewGroup)?.removeView(v) }.start() }
        lockCover = null
    }

    /** Fresh install only: open the 3-step setup once. Existing users are marked as done silently. */
    private fun maybeStartSetupWizard(): Boolean {
        val main = getSharedPreferences("main", MODE_PRIVATE)
        if (main.getBoolean("setup_done", false)) return false
        val existing = main.getBoolean("asked_notifications", false) || TaskDb.get(this).all().isNotEmpty()
        if (existing) { main.edit().putBoolean("setup_done", true).apply(); return false }
        startActivity(Intent(this, SetupWizardActivity::class.java))
        return true
    }

    /** A damaged database, and the monthly "test your alarms" reminder. */
    private fun gentleChecks() {
        val main = getSharedPreferences("main", MODE_PRIVATE)
        // After an update some phones switch "full-screen alarm" off again: ask once, with a one-tap shortcut.
        val lastCode = main.getInt("last_code", 0)
        if (lastCode != Updater.currentVersionCode) {
            main.edit().putInt("last_code", Updater.currentVersionCode).apply()
            if (lastCode != 0 && android.os.Build.VERSION.SDK_INT >= 34 &&
                !getSystemService(android.app.NotificationManager::class.java).canUseFullScreenIntent()) {
                AlertDialog.Builder(this)
                    .setTitle(getString(R.string.upd_fs_title))
                    .setMessage(getString(R.string.upd_fs_msg))
                    .setPositiveButton(getString(R.string.chk_allow)) { _, _ ->
                        runCatching {
                            startActivity(Intent(android.provider.Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                                android.net.Uri.parse("package:$packageName")))
                        }
                    }
                    .setNegativeButton(getString(R.string.ui_cancel), null)
                    .show()
                return
            }
        }
        if (main.getBoolean("db_bad", false)) { askRestoreFromBackup(); return }
        val now = System.currentTimeMillis()
        if (AlarmPrefs.lastTestAt(this) == 0L) { AlarmPrefs.markTested(this); return } // counts from the first start
        val month = 30L * 24 * 3600_000
        if (now - AlarmPrefs.lastTestAt(this) > month && now - AlarmPrefs.nudgeAt(this) > 7L * 24 * 3600_000 && !onSettings) {
            AlarmPrefs.markNudged(this)
            Snackbar.make(findViewById(R.id.root), getString(R.string.test_nudge), Snackbar.LENGTH_INDEFINITE)
                .setAnchorView(R.id.bottom_nav)
                .setAction(getString(R.string.test_nudge_action)) { testAlarm() }
                .show()
        }
    }

    /** The daily check found a damaged database: offer the newest backup from the backup folder. */
    private fun askRestoreFromBackup() {
        val main = getSharedPreferences("main", MODE_PRIVATE)
        val tree = Backup.autoTree(this)
        val latest = tree?.let { runCatching { Backup.listBackups(this, it).firstOrNull() }.getOrNull() }
        val b = AlertDialog.Builder(this)
            .setTitle(getString(R.string.dbbad_title))
            .setMessage(getString(if (latest != null) R.string.dbbad_msg_backup else R.string.dbbad_msg))
            .setNegativeButton(getString(R.string.msg_later)) { _, _ -> main.edit().putBoolean("db_bad", false).putLong("dbcheck_at", System.currentTimeMillis()).apply() }
        if (latest != null && tree != null) b.setPositiveButton(getString(R.string.dbbad_restore, latest.second)) { _, _ ->
            bg({
                val uri = android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, latest.first)
                val parsed = Backup.readFull(this, uri)
                Backup.restore(this, parsed.tasks, replace = true)
                Backup.restoreExtras(this, parsed.text, true)
            }) {
                main.edit().putBoolean("db_bad", false).apply()
                refresh(); toast(getString(R.string.dbbad_done))
            }
        }
        b.show()
    }

    override fun onResume() {
        super.onResume()
        if (maybeStartSetupWizard()) return
        showLockIfNeeded()
        window.decorView.postDelayed({ if (!isFinishing && !isDestroyed) gentleChecks() }, 1500)
        // Self-healing: every time the app is opened, all alarms are re-armed (in the background).
        io.execute {
            AlarmScheduler.rescheduleAll(this)
            TaskWidget.refresh(this)
            val n = Reliability.newProblemCount(this)
            runOnUiThread { if (problemCount != n) { problemCount = n; refresh() } }
        }
        ticker.removeCallbacks(tick)
        tick.run()
        // Ask for the notification permission once (at install), not after every update.
        val asked = getSharedPreferences("main", MODE_PRIVATE)
        if (!askedPermission && !asked.getBoolean("asked_notifications", false) && Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askedPermission = true
            asked.edit().putBoolean("asked_notifications", true).apply()
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        updates.onResume()
    }

    override fun onPause() {
        super.onPause()
        ticker.removeCallbacks(tick)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refresh()
    }

    /** Reloads the list. The database is read in the background so scrolling and taps never stutter. */
    private fun refresh() {
        val gen = ++refreshGen
        val t = tab; val q = query; val problems = problemCount; val f = filter; val day = onlyDay; val lbl = labelFilter; val rng = dateRange
        io.execute {
            val db = TaskDb.get(this)
            val tasks = db.all()
            // Completed dates of repeating tasks (last 60 days, since the last "Clear completed").
            val history = db.recentHistory(maxOf(AlarmPrefs.doneClearedAt(this), System.currentTimeMillis() - 60L * 24 * 3600_000))
            val rows = TaskAdapter.buildRows(tasks, t, problems, q, history, f, day, lbl, rng)
            val labelNames = Labels.all(this, tasks).filter { n -> tasks.any { it.labels.any { l -> l.equals(n, true) } } }
            // Days with tasks for the week strip (tomorrow .. +7 days)
            val zone = java.time.ZoneId.systemDefault()
            val busy = tasks.filter { !it.done }.map { java.time.Instant.ofEpochMilli(it.dueAt).atZone(zone).toLocalDate() }.toSet()
            val summary = TaskAdapter.summary(tasks, t, q, history)
            val now = System.currentTimeMillis()
            val overdue = tasks.count { !it.done && it.dueAt < now }
            // Today's progress: done today / (done today + still to do today or overdue)
            val zoneId = java.time.ZoneId.systemDefault()
            val startToday = java.time.LocalDate.now().atStartOfDay(zoneId).toInstant().toEpochMilli()
            val endToday = startToday + 24 * 3600_000L
            val doneToday = db.recentHistory(startToday).count { it.doneAt >= startToday }
            val leftToday = tasks.count { !it.done && it.dueAt < endToday }
            runOnUiThread {
                if (gen != refreshGen || isFinishing || isDestroyed) return@runOnUiThread
                if (lbl != null && labelNames.none { it.equals(lbl, true) } && labelFilter == lbl) { labelFilter = null; refresh() }
                if (labelNames != knownLabels) { knownLabels = labelNames; buildFilterChips() }
                adapter.setHighlight(q)
                adapter.submitList(rows)
                if (!onSettings && !selecting) setHeader(null, summary)
                buildWeekStrip(busy)
                // Red badge on the Today tab = number of overdue tasks.
                bottomNav.setBadge(R.id.tab_today, overdue)
                findViewById<ProgressRing>(R.id.progress_ring).apply {
                    visibility = if (!onSettings && t == Tab.TODAY && q.isBlank() && doneToday + leftToday > 0) View.VISIBLE else View.GONE
                    set(doneToday, doneToday + leftToday)
                }
            }
        }
        if (onSettings) refreshSettings()
    }

    /** Upcoming: the next 7 days as a strip. Dot = tasks that day, grey = off day. Tap = show only that day. */
    private fun buildWeekStrip(busy: Set<java.time.LocalDate>) {
        val strip = findViewById<android.widget.LinearLayout>(R.id.week_strip)
        if (onSettings || tab != Tab.UPCOMING) { strip.visibility = View.GONE; return }
        strip.visibility = View.VISIBLE
        strip.removeAllViews()
        val d = resources.displayMetrics.density
        val accent = com.google.android.material.color.MaterialColors.getColor(strip, androidx.appcompat.R.attr.colorPrimary)
        val today = java.time.LocalDate.now()
        for (i in 1..7) {
            val date = today.plusDays(i.toLong())
            val on = date == onlyDay
            val off = !WorkDays.isWorkingDay(date)
            val label = java.time.format.DateTimeFormatter.ofPattern("EEE").format(date)
            val cell = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                gravity = android.view.Gravity.CENTER_HORIZONTAL
                setPadding(0, (6 * d).toInt(), 0, (6 * d).toInt())
                minimumHeight = (64 * d).toInt()
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = 16 * d
                    setColor(if (on) accent else ContextCompat.getColor(context, R.color.ios_cell))
                }
                contentDescription = java.time.format.DateTimeFormatter.ofPattern("EEEE, d MMMM").format(date) +
                    (if (date in busy) ", " + getString(R.string.week_has_tasks) else "")
                setOnClickListener {
                    onlyDay = if (onlyDay == date) null else date
                    updateBackState(); refresh()
                }
            }
            val sec = ContextCompat.getColor(this, R.color.ios_secondary)
            val txt = ContextCompat.getColor(this, R.color.ios_label)
            cell.addView(android.widget.TextView(this).apply {
                text = label; textSize = 11f; gravity = android.view.Gravity.CENTER
                setTextColor(if (on) android.graphics.Color.WHITE else sec)
            })
            cell.addView(android.widget.TextView(this).apply {
                text = date.dayOfMonth.toString(); textSize = 16f; typeface = android.graphics.Typeface.DEFAULT_BOLD
                gravity = android.view.Gravity.CENTER
                setTextColor(if (on) android.graphics.Color.WHITE else if (off) ContextCompat.getColor(context, R.color.ios_gray) else txt)
            })
            cell.addView(View(this).apply {
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(if (date in busy) (if (on) android.graphics.Color.WHITE else accent) else 0)
                }
            }, android.widget.LinearLayout.LayoutParams((5 * d).toInt(), (5 * d).toInt()).apply { topMargin = (3 * d).toInt() })
            strip.addView(cell, android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = (3 * d).toInt(); marginEnd = (3 * d).toInt()
            })
        }
    }

    /** Filter pills: All · Important · High · Checklist · Repeating. */
    private fun buildFilterChips() {
        val box = findViewById<android.widget.LinearLayout>(R.id.filter_chips)
        box.removeAllViews()
        val d = resources.displayMetrics.density
        val accent = com.google.android.material.color.MaterialColors.getColor(box, androidx.appcompat.R.attr.colorPrimary)
        TaskFilter.entries.filter { it != TaskFilter.OVERDUE || tab == Tab.TODAY }.forEach { f ->
            val on = f == filter
            box.addView(android.widget.TextView(this).apply {
                text = f.label
                textSize = 13f
                setPadding((14 * d).toInt(), (9 * d).toInt(), (14 * d).toInt(), (9 * d).toInt()) // 40 dp touch height
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                val overdueChip = f == TaskFilter.OVERDUE
                setTextColor(when {
                    on -> ContextCompat.getColor(context, R.color.ios_bg)
                    overdueChip -> ContextCompat.getColor(context, R.color.card_hi_text)
                    else -> ContextCompat.getColor(context, R.color.ios_label)
                })
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = 18 * d
                    setColor(when {
                        on -> ContextCompat.getColor(context, R.color.ios_label)
                        overdueChip -> ContextCompat.getColor(context, R.color.card_hi)
                        else -> ContextCompat.getColor(context, R.color.ios_cell)
                    })
                }
                setOnClickListener {
                    filter = if (filter == f) TaskFilter.ALL else f
                    buildFilterChips(); updateBackState(); refresh()
                }
            }, android.widget.LinearLayout.LayoutParams(-2, -2).apply { marginEnd = (6 * d).toInt() })
        }
        // 📅 date range
        val range = dateRange
        box.addView(android.widget.TextView(this).apply {
            val f = java.time.format.DateTimeFormatter.ofPattern("d MMM")
            text = if (range == null) "📅 " + getString(R.string.rng_dates) else "📅 ${f.format(range.first)} – ${f.format(range.second)}  ✕"
            textSize = 13f
            setPadding((14 * d).toInt(), (9 * d).toInt(), (14 * d).toInt(), (9 * d).toInt())
            setTextColor(if (range != null) android.graphics.Color.WHITE else ContextCompat.getColor(context, R.color.ios_label))
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 16 * d
                setColor(if (range != null) accent else ContextCompat.getColor(context, R.color.ios_cell))
            }
            setOnClickListener {
                if (dateRange != null) { dateRange = null; buildFilterChips(); updateBackState(); refresh(); return@setOnClickListener }
                val picker = com.google.android.material.datepicker.MaterialDatePicker.Builder.dateRangePicker()
                    .setTitleText(getString(R.string.rng_dates)).build()
                picker.addOnPositiveButtonClickListener { sel ->
                    val a = java.time.Instant.ofEpochMilli(sel.first).atZone(java.time.ZoneOffset.UTC).toLocalDate()
                    val b = java.time.Instant.ofEpochMilli(sel.second).atZone(java.time.ZoneOffset.UTC).toLocalDate()
                    dateRange = a to b
                    buildFilterChips(); updateBackState(); refresh()
                }
                picker.show(supportFragmentManager, "date_range")
            }
        }, android.widget.LinearLayout.LayoutParams(-2, -2).apply { marginEnd = (6 * d).toInt() })

        // One pill per colour label in use
        knownLabels.forEach { name ->
            val on = labelFilter.equals(name, true)
            val color = Labels.color(name)
            box.addView(android.widget.TextView(this).apply {
                text = "● $name"
                textSize = 13f
                setPadding((14 * d).toInt(), (9 * d).toInt(), (14 * d).toInt(), (9 * d).toInt())
                setTextColor(if (on) android.graphics.Color.WHITE else color)
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = 16 * d
                    setColor(if (on) color else androidx.core.graphics.ColorUtils.setAlphaComponent(color, 0x26))
                }
                setOnClickListener {
                    labelFilter = if (on) null else name
                    buildFilterChips(); updateBackState(); refresh()
                }
            }, android.widget.LinearLayout.LayoutParams(-2, -2).apply { marginEnd = (6 * d).toInt() })
        }
    }

    /** "Reschedule all missed": ask whether to only ring again, or also move the due dates to today. */
    private fun rescheduleMissed() {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.ovd_choose_title))
            .setItems(arrayOf(getString(R.string.ovd_opt_ring), getString(R.string.ovd_opt_move))) { _, which ->
                if (which == 0) ringMissedAgain() else moveOverdueToToday()
            }
            .setNegativeButton(getString(R.string.ui_cancel), null)
            .show()
    }

    /** Missed tasks keep their due dates and get a new ring time: the next free working-hours slots, High priority first. */
    private fun ringMissedAgain() {
        bg({ TaskActions.rescheduleMissed(this) }) { n -> refresh(); toast(getString(R.string.ovd_rescheduled, n)) }
    }

    /** "Move all to today": overdue tasks get a time later today (or in an hour) and ring again. */
    private fun moveOverdueToToday() {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.ovd_move_title))
            .setMessage(getString(R.string.ovd_move_msg))
            .setPositiveButton(getString(R.string.ovd_move_yes)) { _, _ ->
                bg({
                    val now = System.currentTimeMillis()
                    val list = TaskDb.get(this).all().filter { !it.done && it.dueAt < now }
                        .sortedWith(compareByDescending<Task> { it.priority.ordinal }.thenBy { it.dueAt })
                    // Each task takes the next free time inside the working hours; times given out here count as taken.
                    val given = mutableListOf<Long>()
                    list.forEach { t ->
                        val at = Slots.upcoming(this, t.id, 1, extraTaken = given).firstOrNull() ?: (now + 3_600_000L)
                        given += at
                        AlarmScheduler.schedule(this, TaskDb.get(this).save(
                            t.copy(dueAt = at, snoozeUntil = 0, rangFor = 0, advanceShownFor = at, autoRepeat = false)
                        ))
                    }
                    list.size
                }) { n -> refresh(); toast(getString(R.string.ovd_moved, n)) }
            }
            .setNegativeButton(getString(R.string.ui_cancel), null)
            .show()
    }

    /** Tick checklist steps straight from the list. */
    private fun showChecklist(task: Task) {
        haptic()
        val fresh = task // the row was drawn from the database moments ago
        if (fresh.checklist.isEmpty()) return
        val checked = fresh.checklist.map { it.done }.toBooleanArray()
        AlertDialog.Builder(this)
            .setTitle(fresh.title)
            .setMultiChoiceItems(fresh.checklist.map { it.text }.toTypedArray(), checked) { _, i, on -> checked[i] = on }
            .setPositiveButton(getString(R.string.chk_dialog_save)) { _, _ ->
                bg({
                    val now = TaskDb.get(this).get(task.id)
                    if (now == null || now.dueAt != fresh.dueAt || now.done) null // changed meanwhile
                    else {
                        val list = now.checklist.mapIndexed { i, item -> item.copy(done = checked.getOrElse(i) { item.done }) }
                        TaskDb.get(this).save(now.copy(checklist = list))
                    }
                }) { saved ->
                refresh()
                val list = saved?.checklist ?: return@bg
                if (list.all { it.done } && !fresh.checklist.all { it.done }) {
                    AlertDialog.Builder(this)
                        .setTitle(getString(R.string.chk_all_done_title))
                        .setMessage(getString(R.string.chk_all_done_msg))
                        .setPositiveButton(getString(R.string.chk_all_done_yes)) { _, _ -> toggleDone(saved) }
                        .setNegativeButton(getString(R.string.chk_all_done_no), null)
                        .show()
                }
                }
            }
            .setNegativeButton(getString(R.string.ui_cancel), null)
            .show()
    }

    /** Nothing left for today: a short 🎉 moment. */
    private fun celebrate() {
        if (tab != Tab.TODAY || onSettings) return
        val root = findViewById<android.view.ViewGroup>(R.id.root)
        val v = android.widget.TextView(this).apply {
            text = "🎉\n" + getString(R.string.celebrate_text)
            textSize = 22f
            gravity = android.view.Gravity.CENTER
            setTextColor(ContextCompat.getColor(context, R.color.ios_label))
            alpha = 0f; scaleX = 0.4f; scaleY = 0.4f
        }
        root.addView(v, androidx.coordinatorlayout.widget.CoordinatorLayout.LayoutParams(
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { gravity = android.view.Gravity.CENTER })
        v.animate().alpha(1f).scaleX(1.15f).scaleY(1.15f).setDuration(350)
            .setInterpolator(android.view.animation.OvershootInterpolator())
            .withEndAction {
                v.animate().alpha(0f).translationY(-60 * resources.displayMetrics.density).setStartDelay(900).setDuration(400)
                    .withEndAction { root.removeView(v) }.start()
            }.start()
    }

    // ---- Done / Delete / Undo ----

    private fun haptic() {
        list.performHapticFeedback(
            if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY
        )
    }

    /** Runs database work in the background, then [ui] on the screen thread. */
    private fun <T> bg(work: () -> T, ui: (T) -> Unit) {
        io.execute {
            val r = work()
            runOnUiThread { if (!isFinishing && !isDestroyed) ui(r) }
        }
    }

    private fun toggleDone(task: Task, note: String = "") {
        haptic()
        // Result: null = stale tap, Pair(before, nextDue or null if undone)
        bg({
            val before = TaskDb.get(this).get(task.id)
            when {
                before == null -> null
                // Ignore a stale tap: the task already changed since this row was shown (double tap).
                before.done != task.done || before.dueAt != task.dueAt -> null
                before.done -> { TaskActions.undoDone(this, task.id); Triple(before, 0L, false) }
                else -> {
                    TaskActions.done(this, task.id, task.dueAt, note)
                    val endOfDay = java.time.LocalDate.now().plusDays(1).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
                    val dayDone = TaskDb.get(this).all().none { !it.done && it.dueAt < endOfDay }
                    Triple(before, TaskDb.get(this).get(task.id)?.dueAt ?: before.dueAt, dayDone)
                }
            }
        }) { r ->
            refresh()
            if (r == null || r.second == 0L) return@bg
            val (before, next, dayDone) = r
            val msg = if (before.repeat == Repeat.NONE) getString(R.string.main_completed, before.title)
            else getString(R.string.main_completed_next, TaskAdapter.friendlyTime(next))
            showUndo(msg, before, undoesDone = true)
            if (dayDone) celebrate()
        }
    }

    /** Undo one completed date of a repeating task (only the newest one). */
    private fun undoHistory(h: TaskDb.Done) {
        haptic()
        bg({ TaskActions.undoHistory(this, h) }) { ok ->
            if (!ok) toast(getString(R.string.done_undo_only_latest))
            refresh()
        }
    }

    private fun showHistoryMenu(h: TaskDb.Done) {
        haptic()
        val items = arrayOf(getString(R.string.menu_mark_not_done), getString(R.string.done_open_task), getString(R.string.menu_delete), getString(R.string.sel_select))
        AlertDialog.Builder(this)
            .setTitle(h.title)
            .setItems(items) { _, i ->
                when (i) {
                    0 -> undoHistory(h)
                    1 -> startActivity(Intent(this, EditTaskActivity::class.java).putExtra(AlarmScheduler.EXTRA_TASK_ID, h.taskId))
                    2 -> confirmDeleteHistory(h)
                    else -> startSelectHistory(h)
                }
            }
            .show()
    }

    /** Removes one completed entry from the Done list and the reports. The task itself and its repeats stay. */
    private fun confirmDeleteHistory(h: TaskDb.Done) {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.done_delete_title))
            .setMessage(getString(R.string.done_delete_msg, h.title))
            .setPositiveButton(getString(R.string.msg_delete)) { _, _ ->
                bg({ TaskDb.get(this).deleteHistory(h.id) }) { refresh(); toast(getString(R.string.done_deleted)) }
            }
            .setNegativeButton(getString(R.string.ui_cancel), null)
            .show()
    }

    /** Long-press menu on a task. */
    private fun showTaskMenu(task: Task) {
        haptic()
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        actions += (if (task.done) getString(R.string.menu_mark_not_done) else getString(R.string.menu_mark_done)) to { toggleDone(task) }
        if (!task.done) actions += getString(R.string.note_menu) to { doneWithNote(task) }
        if (task.repeat != Repeat.NONE && !task.done) {
            if (task.isPaused()) actions += getString(R.string.pause_resume) to {
                bg({ TaskActions.resume(this, task.id) }) { t ->
                    refresh(); t?.let { toast(getString(R.string.pause_resumed, TaskAdapter.friendlyTime(it.dueAt))) }
                }
            } else actions += getString(R.string.pause_menu) to { choosePause(task) }
        }
        if (!task.done) actions += getString(R.string.chg_menu) to { changeTime(task) }
        actions += getString(R.string.share_menu) to { shareTask(task) }
        actions += getString(R.string.sel_select) to { startSelect(task) }
        // Notes: copy, and open phone numbers / emails / links found in them.
        if (task.notes.isNotBlank()) {
            actions += getString(R.string.menu_copy_notes) to {
                getSystemService(android.content.ClipboardManager::class.java)
                    .setPrimaryClip(android.content.ClipData.newPlainText(task.title, task.notes))
                toast(getString(R.string.menu_copied))
            }
            noteLinks(task.notes).take(4).forEach { (label, intent) ->
                actions += label to {
                    if (intent.action == ACTION_COPY) {
                        getSystemService(android.content.ClipboardManager::class.java)
                            .setPrimaryClip(android.content.ClipData.newPlainText(task.title, intent.getStringExtra(Intent.EXTRA_TEXT)))
                        toast(getString(R.string.menu_copied))
                    } else runCatching { startActivity(intent) }.onFailure { toast(getString(R.string.menu_cannot_open)) }
                }
            }
        }
        if (!task.done) actions += getString(R.string.menu_snooze_hour) to {
            bg({ TaskActions.snooze(this, task.id, 60) }) { refresh() }
        }
        actions += getString(R.string.menu_duplicate) to {
            // Same settings, new task; the user can change the date afterwards.
            // A copy of a past task must not ring straight away: repeating tasks move to their next
            // date; one-time tasks keep their date but are marked as already rung (edit to change it).
            val now = System.currentTimeMillis()
            val nextDue = if (task.dueAt > now) task.dueAt
            else Recurrence.nextAfter(task.startAt, task.repeat, now, task.workday, task.endOffset) ?: task.dueAt
            val copy = task.copy(
                id = 0, title = getString(R.string.menu_copy_suffix, task.title), done = false,
                dueAt = nextDue, snoozeUntil = 0, advanceShownFor = 0, autoRepeat = false,
                rangFor = if (nextDue <= now) nextDue else 0,
            )
            bg({ AlarmScheduler.schedule(this, TaskDb.get(this).save(copy)) }) {
                refresh()
                toast(getString(R.string.menu_duplicated))
            }
        }
        actions += getString(R.string.menu_delete) to { deleteWithUndo(task) }
        AlertDialog.Builder(this)
            .setTitle(task.title)
            .setItems(actions.map { it.first }.toTypedArray()) { _, i -> actions[i].second() }
            .show()
    }

    private fun deleteWithUndo(task: Task) {
        haptic()
        bg({ TaskActions.delete(this, task.id) }) {
            refresh()
            showUndo(getString(R.string.main_deleted, task.title), task)
        }
    }

    private fun showUndo(msg: String, snapshot: Task, undoesDone: Boolean = false) {
        Snackbar.make(findViewById(R.id.root), msg, Snackbar.LENGTH_LONG)
            .setAnchorView(R.id.bottom_nav)
            .setAction(getString(R.string.main_undo)) {
                bg({
                    if (undoesDone) TaskDb.get(this).unlogLast(snapshot.id)
                    AlarmScheduler.schedule(this, TaskDb.get(this).restore(snapshot))
                }) { refresh() }
            }
            .show()
    }

    // ---- Recent searches ----

    private fun recents(): List<String> =
        (getSharedPreferences("main", MODE_PRIVATE).getString("recent_searches", "") ?: "").split("\n").filter { it.isNotBlank() }

    private fun saveRecent(q: String) {
        val t = q.trim()
        if (t.length < 2) return
        val list = (listOf(t) + recents().filter { !it.equals(t, true) }).take(6)
        getSharedPreferences("main", MODE_PRIVATE).edit().putString("recent_searches", list.joinToString("\n")).apply()
        updateRecent()
    }

    /** Pills with the last searches while the search box is open and empty. */
    private fun updateRecent() {
        val bar = findViewById<View>(R.id.recent_bar)
        val list = recents()
        if (!searchOpen || query.isNotEmpty() || list.isEmpty()) { bar.visibility = View.GONE; return }
        bar.visibility = View.VISIBLE
        val box = findViewById<android.widget.LinearLayout>(R.id.recent_chips)
        box.removeAllViews()
        val d = resources.displayMetrics.density
        list.forEach { word ->
            box.addView(android.widget.TextView(this).apply {
                text = "🕘 $word"
                textSize = 13f
                setTextColor(ContextCompat.getColor(context, R.color.ios_label))
                setPadding((14 * d).toInt(), (9 * d).toInt(), (14 * d).toInt(), (9 * d).toInt())
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = 16 * d; setColor(ContextCompat.getColor(context, R.color.ios_cell))
                }
                setOnClickListener { search.setText(word); search.setSelection(word.length) }
            }, android.widget.LinearLayout.LayoutParams(-2, -2).apply { marginEnd = (6 * d).toInt() })
        }
    }

    // ---- Quick add, change time, share ----

    /** "GST 20th 11am monthly": type a sentence; date, time, repeat and priority are found automatically. */
    private fun quickAdd() {
        val pad = (20 * resources.displayMetrics.density).toInt()
        val input = android.widget.EditText(this).apply {
            hint = getString(R.string.qa_hint)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setTextColor(ContextCompat.getColor(context, R.color.ios_label))
        }
        val preview = android.widget.TextView(this).apply {
            setTextColor(ContextCompat.getColor(context, R.color.ios_secondary)); textSize = 13f
            setPadding(0, pad / 3, 0, 0)
            text = getString(R.string.qa_examples)
        }
        val box = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(input); addView(preview)
        }
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                val t = s?.toString().orEmpty()
                preview.text = if (t.isBlank()) getString(R.string.qa_examples) else describe(QuickAdd.parse(t))
            }
        })
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.qa_title))
            .setView(box)
            .setPositiveButton(getString(R.string.wiz_next)) { _, _ ->
                val t = input.text.toString().trim()
                if (t.isEmpty()) return@setPositiveButton
                val d = QuickAdd.parse(t)
                val i = Intent(this, EditTaskActivity::class.java).putExtra("qa_title", d.title)
                d.whenAt?.let { i.putExtra("qa_when", it.toString()) }
                if (d.repeat != Repeat.NONE) i.putExtra("qa_repeat", d.repeat.name).putExtra("qa_param", d.param)
                if (d.priority != Priority.NONE) i.putExtra("qa_priority", d.priority.name)
                startActivity(i)
            }
            .setNegativeButton(getString(R.string.ui_cancel), null)
            .show()
        input.requestFocus()
    }

    /** "GST filing · Sun, 20 Dec, 11:00 AM · Monthly · High" */
    private fun describe(d: QuickAdd.Draft): String = buildList {
        add(d.title)
        d.whenAt?.let { add(java.time.format.DateTimeFormatter.ofPattern("EEE, d MMM, h:mm a").format(it)) }
        if (d.repeat != Repeat.NONE) add(repeatText(d.repeat, d.param))
        if (d.priority != Priority.NONE) add(d.priority.label)
    }.joinToString("  ·  ")

    /** Long-press → Change time: move this task to another date and time without opening the form. */
    private fun changeTime(task: Task) {
        val zone = java.time.ZoneId.systemDefault()
        val cur = java.time.Instant.ofEpochMilli(task.dueAt).atZone(zone).toLocalDateTime()
        val dp = com.google.android.material.datepicker.MaterialDatePicker.Builder.datePicker()
            .setTitleText(getString(R.string.chg_menu))
            .setSelection(cur.toLocalDate().atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli())
            .build()
        dp.addOnPositiveButtonClickListener { utc ->
            val date = java.time.Instant.ofEpochMilli(utc).atZone(java.time.ZoneOffset.UTC).toLocalDate()
            val tp = com.google.android.material.timepicker.MaterialTimePicker.Builder()
                .setTimeFormat(
                    if (android.text.format.DateFormat.is24HourFormat(this)) com.google.android.material.timepicker.TimeFormat.CLOCK_24H
                    else com.google.android.material.timepicker.TimeFormat.CLOCK_12H
                )
                .setHour(cur.hour).setMinute(cur.minute)
                .setTitleText(getString(R.string.resched_pick_time))
                .build()
            tp.addOnPositiveButtonClickListener {
                val at = date.atTime(tp.hour, tp.minute).atZone(zone).toInstant().toEpochMilli()
                if (at <= System.currentTimeMillis()) { toast(getString(R.string.resched_past)); return@addOnPositiveButtonClickListener }
                bg({
                    TaskDb.get(this).get(task.id)?.let { t ->
                        AlarmScheduler.schedule(this, TaskDb.get(this).save(t.copy(
                            dueAt = at, snoozeUntil = 0, rangFor = 0, advanceShownFor = 0, autoRepeat = false, snoozeCount = 0)))
                    }
                }) { refresh(); toast(getString(R.string.chg_done, TaskAdapter.friendlyTime(at))) }
            }
            tp.show(supportFragmentManager, "chg_time")
        }
        dp.show(supportFragmentManager, "chg_date")
    }

    /** Share a task by WhatsApp / email: a summary plus a line My To do on the other phone turns into a task. */
    private fun shareTask(task: Task) {
        val text = buildString {
            appendLine("📌 ${task.title}")
            appendLine(getString(R.string.alarm_due, TaskAdapter.friendlyTime(task.dueAt)))
            if (task.repeat != Repeat.NONE) appendLine("↻ ${task.repeatText}")
            if (task.notes.isNotBlank()) appendLine(task.notes)
            task.checklist.forEach { appendLine("☐ ${it.text}") }
            appendLine()
            appendLine(getString(R.string.share_open_line))
            appendLine(TaskShare.encode(task))
        }
        startActivity(Intent.createChooser(
            Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), getString(R.string.share_menu)))
    }

    /** Phone numbers, emails and links in the notes → "Call 98450…", "Open hdfcbank.com". */
    private fun noteLinks(notes: String): List<Pair<String, Intent>> {
        val out = mutableListOf<Pair<String, Intent>>()
        val m1 = android.util.Patterns.WEB_URL.matcher(notes)
        while (m1.find()) {
            val u = m1.group()
            if (!u.contains('.') || u.all { it.isDigit() || it == '.' }) continue // skip plain amounts like 1.5
            val url = if (u.startsWith("http", true)) u else "https://$u"
            out += getString(R.string.menu_open_link, u) to Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))
        }
        val m2 = android.util.Patterns.EMAIL_ADDRESS.matcher(notes)
        while (m2.find()) out += getString(R.string.menu_email, m2.group()) to Intent(Intent.ACTION_SENDTO, android.net.Uri.parse("mailto:" + m2.group()))
        // Phone numbers: Indian mobile (+91 / 0 optional, starts 6-9, 10 digits) or a landline with an STD code
        // written with a separator (080-12345678). Other long numbers (bank accounts, UTR) are offered as Copy.
        val phone = Regex("""^(\+?91[ -]?|0)?[6-9]\d{4}[ -]?\d{5}$|^0\d{2,4}[ -]\d{6,8}$""")
        Regex("""(?<![\dA-Za-z])(\+?\d[\d -]{7,20}\d)(?![\dA-Za-z])""").findAll(notes).forEach { r ->
            val v = r.value.trim()
            val digits = v.filter { it.isDigit() || it == '+' }
            if (phone.matches(v)) out += getString(R.string.menu_call, v) to Intent(Intent.ACTION_DIAL, android.net.Uri.parse("tel:$digits"))
            else if (digits.length >= 8) out += getString(R.string.menu_copy_number, v) to
                Intent(ACTION_COPY).putExtra(Intent.EXTRA_TEXT, digits)
        }
        return out.distinctBy { it.first }
    }

    /** "Done with note…": e.g. "Paid, UTR 1234". Shown in the Done tab and the report. */
    private fun doneWithNote(task: Task) {
        val pad = (20 * resources.displayMetrics.density).toInt()
        val input = android.widget.EditText(this).apply {
            hint = getString(R.string.note_hint)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setTextColor(ContextCompat.getColor(context, R.color.ios_label))
        }
        val box = android.widget.FrameLayout(this).apply { setPadding(pad, pad / 2, pad, 0); addView(input) }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.note_title))
            .setView(box)
            .setPositiveButton(getString(R.string.sel_done)) { _, _ -> toggleDone(task, input.text.toString()) }
            .setNegativeButton(getString(R.string.ui_cancel), null)
            .show()
        input.requestFocus()
    }

    /** Pause a repeating task: 1 week, 2 weeks, 1 month, 3 months or until a picked date. */
    private fun choosePause(task: Task) {
        val zone = java.time.ZoneId.systemDefault()
        fun at(d: java.time.LocalDate) = d.atStartOfDay(zone).toInstant().toEpochMilli()
        val today = java.time.LocalDate.now()
        val labels = arrayOf(getString(R.string.pause_1w), getString(R.string.pause_2w), getString(R.string.pause_1m),
            getString(R.string.pause_3m), getString(R.string.pause_until))
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.pause_title))
            .setItems(labels) { _, i ->
                when (i) {
                    0 -> doPause(task, at(today.plusWeeks(1)))
                    1 -> doPause(task, at(today.plusWeeks(2)))
                    2 -> doPause(task, at(today.plusMonths(1)))
                    3 -> doPause(task, at(today.plusMonths(3)))
                    else -> {
                        val picker = com.google.android.material.datepicker.MaterialDatePicker.Builder.datePicker()
                            .setTitleText(getString(R.string.pause_until)).build()
                        picker.addOnPositiveButtonClickListener { sel ->
                            val d = java.time.Instant.ofEpochMilli(sel).atZone(java.time.ZoneOffset.UTC).toLocalDate()
                            if (d.isAfter(today)) doPause(task, at(d))
                        }
                        picker.show(supportFragmentManager, "pause_date")
                    }
                }
            }
            .setNegativeButton(getString(R.string.ui_cancel), null)
            .show()
    }

    private fun doPause(task: Task, until: Long) {
        bg({ TaskActions.pause(this, task.id, until) }) { t ->
            refresh()
            if (t != null) toast(getString(R.string.pause_done,
                java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(until)),
                TaskAdapter.friendlyTime(t.dueAt)))
        }
    }

    // ---- Select several tasks ----

    /** Completed entries picked in the Done list (history ids). */
    private val histSelection = mutableSetOf<Long>()

    private fun startSelectHistory(first: TaskDb.Done) {
        selecting = true
        findViewById<View>(R.id.fab_add).visibility = View.GONE
        selection.clear(); histSelection.clear(); histSelection += first.id
        updateBackState()
        updateSelect()
    }

    private fun startSelect(first: Task) {
        selecting = true
        findViewById<View>(R.id.fab_add).visibility = View.GONE
        selection.clear(); histSelection.clear(); selection += first.id
        updateBackState()
        updateSelect()
    }

    private fun stopSelect() {
        selecting = false
        if (!onSettings) findViewById<View>(R.id.fab_add).visibility = View.VISIBLE
        selection.clear(); histSelection.clear()
        updateBackState()
        adapter.setSelection(false, emptySet())
        setHeader(if (onSettings) getString(R.string.ui_settings) else tab.title, null)
        invalidateOptionsMenu()
        refresh()
    }

    private fun updateSelect() {
        if (selection.isEmpty() && histSelection.isEmpty()) { stopSelect(); return }
        adapter.setSelection(true, selection.toSet(), histSelection.toSet())
        setHeader(getString(R.string.sel_count, selection.size + histSelection.size), getString(R.string.sel_hint))
        invalidateOptionsMenu()
    }

    /** Runs [action] for every selected task in the background, then leaves selection mode. */
    private fun forSelected(done: String, action: (Task) -> Unit) {
        val ids = selection.toList()
        haptic()
        bg({ ids.mapNotNull { TaskDb.get(this).get(it) }.forEach(action); ids.size }) { n ->
            stopSelect()
            toast(String.format(done, n))
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main, menu)
        menu.add(0, SEL_DONE, 0, getString(R.string.sel_done)).setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        menu.add(0, SEL_DELETE, 1, getString(R.string.sel_delete)).setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        menu.add(0, SEL_SNOOZE, 2, getString(R.string.menu_snooze_hour)).setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
        menu.add(0, SEL_ALL, 3, getString(R.string.sel_all)).setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
        menu.add(0, SEL_CANCEL, 4, getString(R.string.ui_cancel)).setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(R.id.menu_add)?.isVisible = !onSettings && !selecting // "+" and search on task tabs only
        menu.findItem(R.id.menu_search)?.isVisible = !onSettings && !selecting
        menu.findItem(R.id.menu_quick)?.isVisible = !onSettings && !selecting
        listOf(SEL_DONE, SEL_DELETE, SEL_SNOOZE, SEL_ALL, SEL_CANCEL).forEach { menu.findItem(it)?.isVisible = selecting }
        // Completed entries can only be deleted (or picked); "done" and "snooze" are for open tasks.
        if (histSelection.isNotEmpty()) listOf(SEL_DONE, SEL_SNOOZE).forEach { menu.findItem(it)?.isVisible = false }
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            SEL_DONE -> { forSelected(getString(R.string.sel_done_msg)) { if (!it.done) TaskActions.done(this, it.id, it.dueAt) }; return true }
            SEL_SNOOZE -> { forSelected(getString(R.string.sel_snoozed_msg)) { if (!it.done) TaskActions.snooze(this, it.id, 60) }; return true }
            SEL_DELETE -> {
                AlertDialog.Builder(this)
                    .setTitle(getString(R.string.sel_delete_q, selection.size + histSelection.size))
                    .setPositiveButton(getString(R.string.msg_delete)) { _, _ ->
                        val hist = histSelection.toList()
                        val deleteHist = { val db = TaskDb.get(this); hist.forEach { db.deleteHistory(it) } }
                        if (selection.isNotEmpty()) {
                            if (hist.isNotEmpty()) bg(deleteHist) { }
                            forSelected(getString(R.string.sel_deleted_msg)) { TaskActions.delete(this, it.id) }
                        } else bg(deleteHist) {
                            stopSelect(); refresh()
                            toast(String.format(getString(R.string.sel_deleted_msg), hist.size))
                        }
                    }
                    .setNegativeButton(getString(R.string.ui_cancel), null)
                    .show()
                return true
            }
            SEL_ALL -> {
                selection += adapter.selectableIds()
                histSelection += adapter.selectableHistoryIds()
                updateSelect(); return true
            }
            SEL_CANCEL -> { stopSelect(); return true }
        }
        if (item.itemId == R.id.menu_search) { toggleSearch(); return true }
        if (item.itemId == R.id.menu_quick) { quickAdd(); return true }
        if (item.itemId == R.id.menu_add) {
            startActivity(Intent(this, EditTaskActivity::class.java)); return true
        }
        return super.onOptionsItemSelected(item)
    }

    private fun toast(msg: String) = updates.toast(msg)

    /** Fade + slide a page in when its tab is opened. */
    private fun animateIn(v: View) {
        v.alpha = 0f
        v.translationY = 24 * resources.displayMetrics.density
        v.animate().alpha(1f).translationY(0f).setDuration(220)
            .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
    }

    /** Title and one-line summary in the top bar (null = keep the current text). */
    private fun setHeader(title: String?, subtitle: String?) {
        title?.let { findViewById<android.widget.TextView>(R.id.header_title).text = it }
        subtitle?.let { findViewById<android.widget.TextView>(R.id.header_subtitle).text = it }
    }

    /** 🔍 shows a search bar under the title; tapping it again closes and clears it. */
    private fun toggleSearch() {
        searchOpen = !searchOpen
        updateBackState()
        updateRecent()
        search.visibility = if (searchOpen) View.VISIBLE else View.GONE
        val imm = getSystemService(android.view.inputmethod.InputMethodManager::class.java)
        if (searchOpen) {
            search.requestFocus()
            imm.showSoftInput(search, 0)
        } else {
            imm.hideSoftInputFromWindow(search.windowToken, 0)
            search.setText("")
        }
    }

    private fun clearCompleted() {
        val tasks = TaskDb.get(this).all()
        val done = tasks.filter { it.done }
        val shown = TaskAdapter.doneItems(tasks, TaskDb.get(this).recentHistory(
            maxOf(AlarmPrefs.doneClearedAt(this), System.currentTimeMillis() - 60L * 24 * 3600_000)
        )).size
        if (shown == 0) { toast(getString(R.string.msg_no_completed_tasks)); return }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.msg_clear_completed))
            .setMessage(getString(R.string.done_clear_msg, shown))
            .setPositiveButton(getString(R.string.msg_clear)) { _, _ ->
                // Repeating tasks stay (they are on their next date); their past dates leave the list
                // but stay in the monthly report.
                val before = AlarmPrefs.doneClearedAt(this)
                bg({
                    TaskDb.get(this).inTransaction { done.forEach { TaskActions.delete(this, it.id) } }
                    AlarmPrefs.setDoneClearedAt(this, System.currentTimeMillis())
                }) {
                    refresh()
                    Snackbar.make(findViewById(R.id.root), getString(R.string.done_cleared, shown), Snackbar.LENGTH_LONG)
                        .setAnchorView(R.id.bottom_nav)
                        .setAction(getString(R.string.main_undo)) {
                            bg({
                                done.forEach { TaskDb.get(this).restore(it) }
                                AlarmPrefs.setDoneClearedAt(this, before)
                            }) { refresh() }
                        }
                        .show()
                }
            }
            .setNegativeButton(getString(R.string.ui_cancel), null)
            .show()
    }

    private companion object {
        const val SEL_DONE = 9001
        const val SEL_DELETE = 9002
        const val SEL_SNOOZE = 9003
        const val SEL_ALL = 9004
        const val SEL_CANCEL = 9005
        /** Marker for "copy this number" entries in the long-press menu (never started as an activity). */
        const val ACTION_COPY = "com.mysoftwares.todo.COPY"
    }
}
