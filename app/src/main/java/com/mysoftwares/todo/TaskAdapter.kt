package com.mysoftwares.todo

import android.graphics.Paint
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors
import java.text.DateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date

/** The task tabs at the bottom of the main screen (Settings is a separate page). */
enum class Tab(private val titleRes: Int) {
    TODAY(R.string.ui_today), UPCOMING(R.string.ui_upcoming), DONE(R.string.ui_done_2);

    val title: String get() = Res.s(titleRes)
}

/** Filter chips above the list. */
enum class TaskFilter(private val labelRes: Int) {
    ALL(R.string.flt_all), OVERDUE(R.string.flt_overdue), IMPORTANT(R.string.flt_important), HIGH(R.string.flt_high),
    CHECKLIST(R.string.flt_checklist), REPEATING(R.string.flt_repeating);

    val label: String get() = Res.s(labelRes)

    fun matches(t: Task) = when (this) {
        ALL -> true
        OVERDUE -> !t.done && t.dueAt < System.currentTimeMillis()
        IMPORTANT -> t.important
        HIGH -> t.priority == Priority.HIGH
        CHECKLIST -> t.checklist.isNotEmpty()
        REPEATING -> t.repeat != Repeat.NONE
    }
}

/** A row in the list. */
sealed class Row {
    data class Banner(val problems: Int) : Row()
    /** [key]: section it belongs to ("… and 120 more"). */
    data class Summary(val text: String, val key: String = "") : Row()
    /** [action]: optional tappable text on the right instead of the count (e.g. "Move all to today"). */
    data class Header(val key: String, val title: String, val count: Int, val colorRes: Int?, val action: String? = null) : Row()
    /** [history] is set for a completed date of a repeating task; [task] then shows that date. */
    data class Item(
        val task: Task, val first: Boolean, val last: Boolean, val history: TaskDb.Done? = null, val nextDue: Long = 0,
        /** Completion note shown on Done rows. */
        val doneNote: String = "",
        /** Texts that depend on the clock. They are part of the row, so a row is redrawn when "in 21 min" changes. */
        val time: String = "", val ring: String? = null, val stepRing: String? = null, val overdue: Boolean = false,
    ) : Row()
    data class Empty(val text: String) : Row()
}

class TaskAdapter(
    private val onClick: (Task) -> Unit,
    private val onCheck: (Task) -> Unit,
    /** Long-press: Mark done / Snooze / Duplicate / Delete menu. */
    private val onLongPress: (Task) -> Unit,
    /** Banner tapped (open = true) or closed with ✕ (open = false). */
    private val onBanner: (open: Boolean) -> Unit,
    /** Check circle / long-press on a completed date of a repeating task. */
    private val onHistory: (TaskDb.Done, longPress: Boolean) -> Unit = { _, _ -> },
    /** Checklist tag tapped: tick steps without opening the task. */
    private val onChecklist: (Task) -> Unit = {},
    /** Section header action tapped (key of the section). */
    private val onHeaderAction: (String) -> Unit = {},
    /** How a task row looks (Settings → Appearance). */
    private val style: Appearance.ListStyle = Appearance.ListStyle.COMPACT,
    /** Bigger titles and times (Settings → Appearance → Large text). */
    private val largeText: Boolean = false,
) : ListAdapter<Row, RecyclerView.ViewHolder>(DIFF) {

    private val grouped = style.grouped
    private val colorCards = style == Appearance.ListStyle.COLOR
    private val timeFirst = style == Appearance.ListStyle.TIME

    /** Selection mode (select several tasks): taps toggle, the circle shows the selection. */
    private var selecting = false
    private var selected: Set<Long> = emptySet()
    /** Selected completed entries of repeating tasks (history ids). */
    private var selectedHist: Set<Long> = emptySet()
    /** Search text to highlight in titles. */
    private var highlight = ""
    fun setHighlight(q: String) {
        val t = q.trim()
        if (t == highlight) return
        highlight = t
        if (itemCount > 0) notifyItemRangeChanged(0, itemCount, IN_PLACE)
    }

    /** Title with the search text highlighted. */
    private fun highlighted(view: View, text: String): CharSequence {
        if (highlight.isEmpty()) return text
        val sp = android.text.SpannableString(text)
        val color = androidx.core.graphics.ColorUtils.setAlphaComponent(
            MaterialColors.getColor(view, androidx.appcompat.R.attr.colorPrimary), 0x44)
        var from = 0
        while (true) {
            val i = text.indexOf(highlight, from, ignoreCase = true)
            if (i < 0) break
            sp.setSpan(android.text.style.BackgroundColorSpan(color), i, i + highlight.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            from = i + highlight.length
        }
        return sp
    }
    var onSelect: (Task) -> Unit = {}
    var onSelectHistory: (TaskDb.Done) -> Unit = {}

    fun setSelection(on: Boolean, ids: Set<Long>, hist: Set<Long> = emptySet()) {
        val all = on != selecting
        val was = selected; val wasHist = selectedHist
        selecting = on; selected = ids; selectedHist = hist
        // Only the rows that changed are drawn again.
        currentList.forEachIndexed { i, row ->
            if (row !is Row.Item) return@forEachIndexed
            val changed = row.history?.let { (it.id in hist) != (it.id in wasHist) }
                ?: ((row.task.id in ids) != (row.task.id in was))
            if (all || changed) notifyItemChanged(i, IN_PLACE)
        }
    }

    companion object {
        private const val T_BANNER = 0
        private const val T_SUMMARY = 1
        private const val T_HEADER = 2
        private const val T_TASK = 3
        private const val T_EMPTY = 4
        private const val T_TASK_COLOR = 5
        private const val T_TASK_TIME = 6

        /** "Large text": how much bigger the texts of a task row are. */
        private const val LARGE = 1.18f

        private val DIFF = object : DiffUtil.ItemCallback<Row>() {
            override fun areItemsTheSame(a: Row, b: Row) = when {
                a is Row.Header && b is Row.Header -> a.key == b.key
                a is Row.Summary && b is Row.Summary -> a.key == b.key
                a is Row.Item && b is Row.Item -> a.task.id == b.task.id && a.history?.id == b.history?.id
                else -> a::class == b::class && a !is Row.Item && a !is Row.Header
            }
            override fun areContentsTheSame(a: Row, b: Row) = a == b
            /** A changed row is redrawn where it is: no fading old copy on top of the new one. */
            override fun getChangePayload(a: Row, b: Row): Any = IN_PLACE
        }

        private val IN_PLACE = Any()

        /** Rows drawn per section. More would never be read by scrolling, and only make the list heavy. */
        private const val MAX_ROWS = 300

        private fun day(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate()


        /**
         * How many of today's tasks are finished. A task dated another day (an old one cleared this morning, or one
         * finished early) is not today's work, even when it was ticked today.
         */
        fun doneOfToday(history: List<TaskDb.Done>, start: Long, end: Long) =
            history.count { it.doneAt >= start && it.dueAt >= start && it.dueAt < end }

        /**
         * Done tab entries: finished one-time tasks plus each completed date of a repeating
         * task (from the history), newest first.
         */
        fun doneItems(tasks: List<Task>, history: List<TaskDb.Done>, query: String = ""): List<Row.Item> {
            val byId = HashMap<Long, Task>()
            val latest = HashMap<Long, TaskDb.Done>()
            history.forEach { latest.putIfAbsent(it.taskId, it) } // newest first
            val found = ArrayList<Triple<Long, Task, TaskDb.Done?>>()
            fun hit(t: Task) = query.isEmpty() || t.title.contains(query, true) || t.notes.contains(query, true)
            tasks.forEach { t ->
                if (t.done) { if (hit(t)) found += Triple(latest[t.id]?.doneAt ?: t.dueAt, t, null) }
                else if (t.repeat != Repeat.NONE && hit(t)) byId[t.id] = t
            }
            // Completed dates of repeating tasks; a deleted task's dates are not listed.
            history.forEach { h -> byId[h.taskId]?.let { found += Triple(h.doneAt, it, h) } }
            return found.sortedByDescending { it.first }.take(50).map { (_, t, h) ->
                if (h == null) Row.Item(t, false, false, doneNote = latest[t.id]?.note.orEmpty())
                else Row.Item(
                    t.copy(dueAt = h.dueAt, done = true, snoozeUntil = 0, checklist = t.checklist.map { it.copy(done = true) }),
                    false, false, history = h, nextDue = t.dueAt, doneNote = h.note,
                )
            }
        }

        fun buildRows(
            allTasks: List<Task>, tab: Tab, problems: Int, query: String = "", history: List<TaskDb.Done> = emptyList(),
            filter: TaskFilter = TaskFilter.ALL,
            /** Upcoming only: show a single day picked in the week strip. */
            onlyDay: LocalDate? = null,
            /** Only tasks carrying this label. */
            label: String? = null,
            /** Only tasks due within these dates (inclusive). */
            range: Pair<LocalDate, LocalDate>? = null,
        ): List<Row> {
            val zone = ZoneId.systemDefault()
            fun startOf(d: LocalDate) = d.atStartOfDay(zone).toInstant().toEpochMilli()
            val inRange = if (range == null) allTasks else {
                val from = startOf(range.first); val to = startOf(range.second.plusDays(1))
                allTasks.filter { it.dueAt in from until to }
            }
            val byFilter = if (filter == TaskFilter.ALL) inRange else inRange.filter(filter::matches)
            val tasks = if (label == null) byFilter else byFilter.filter { t -> t.labels.any { it.equals(label, true) } }
            val now = System.currentTimeMillis()
            val today = LocalDate.now()
            val tomorrow = startOf(today.plusDays(1))
            val rows = mutableListOf<Row>()
            fun items(key: String, list: List<Row.Item>) {
                val n = minOf(list.size, MAX_ROWS)
                for (i in 0 until n) rows += withClock(list[i], now).copy(first = i == 0, last = i == n - 1)
                if (list.size > n) rows += Row.Summary(Res.f(R.string.list_more, list.size - n), key)
            }
            fun plain(list: List<Task>) = list.map { Row.Item(it, false, false) }
            val q = query.trim()
            if (q.isNotEmpty()) {
                // Search covers all tasks (pending first, then completed), whatever the tab.
                val hits = tasks.filter {
                    it.title.contains(q, true) || it.notes.contains(q, true)
                }.sortedWith(compareBy<Task> { it.done }.thenByDescending { it.priority.ordinal }.thenBy { it.dueAt })
                // Completed dates of repeating tasks match too.
                val past = doneItems(tasks, history, q).filter { it.history != null }
                if (hits.isNotEmpty()) {
                    rows += Row.Header("results", Res.s(R.string.sec_results), hits.size, null)
                    items("results", plain(hits))
                }
                if (past.isNotEmpty()) {
                    rows += Row.Header("results_past", Res.s(R.string.sec_completed_earlier), past.size, R.color.ios_secondary)
                    items("results_past", past)
                }
                if (hits.isEmpty() && past.isEmpty()) rows += Row.Empty(Res.f(R.string.empty_search, q))
                return rows
            }
            if (problems > 0 && tab == Tab.TODAY) rows += Row.Banner(problems)

            fun section(key: String, title: String, color: Int?, list: List<Task>, action: String? = null) {
                if (list.isEmpty()) return
                rows += Row.Header(key, title, list.size, color, action)
                items(key, plain(list))
            }
            // Within each section: higher priority first, then by time.
            val pending = tasks.filter { !it.done }
                .sortedWith(compareByDescending<Task> { it.priority.ordinal }.thenBy { it.dueAt })
            when (tab) {
                Tab.TODAY -> {
                    val overdue = pending.filter { it.dueAt < now }
                    val due = pending.filter { it.dueAt in now until tomorrow }
                    section("overdue", Res.s(R.string.sec_overdue), R.color.ios_red, overdue,
                        action = if (overdue.size > 1) Res.s(R.string.ovd_resched_all) else null)
                    section("today", Res.s(R.string.ui_today), null, due)
                    if (overdue.isEmpty() && due.isEmpty()) {
                        // Celebrate when something was finished today.
                        val startOfDay = startOf(today)
                        val doneToday = doneOfToday(history, startOfDay, tomorrow)
                        rows += Row.Empty(if (doneToday > 0) Res.f(R.string.empty_today_all_done, doneToday) else Res.s(R.string.empty_today))
                    }
                }
                Tab.UPCOMING -> {
                    val future = pending.filter { it.dueAt >= maxOf(now, tomorrow) }
                    if (onlyDay != null) {
                        val from = startOf(onlyDay); val to = startOf(onlyDay.plusDays(1))
                        val list = future.filter { it.dueAt in from until to }
                        section("day", java.time.format.DateTimeFormatter.ofPattern("EEEE, d MMM").format(onlyDay), null, list)
                        if (list.isEmpty()) rows += Row.Empty(Res.f(R.string.week_nothing, java.time.format.DateTimeFormatter.ofPattern("EEE, d MMM").format(onlyDay)))
                        return rows
                    }
                    val dayAfter = startOf(today.plusDays(2)); val nextWeek = startOf(today.plusDays(7))
                    section("tomorrow", Res.s(R.string.sec_tomorrow), null, future.filter { it.dueAt < dayAfter })
                    section("week", Res.s(R.string.sec_week), null, future.filter { it.dueAt in dayAfter until nextWeek })
                    section("later", Res.s(R.string.sec_later), null, future.filter { it.dueAt >= nextWeek })
                    if (future.isEmpty()) rows += Row.Empty(Res.s(R.string.empty_upcoming))
                }
                Tab.DONE -> {
                    val done = doneItems(tasks, history)
                    if (done.isNotEmpty()) {
                        rows += Row.Header("done", Res.s(R.string.sec_completed), done.size, R.color.ios_secondary)
                        items("done", done)
                    } else rows += Row.Empty(Res.s(R.string.empty_done))
                }
            }
            return rows
        }

        private fun withClock(row: Row.Item, now: Long): Row.Item {
            val t = row.task
            return row.copy(
                time = timeColumn(t, now), overdue = !t.done && t.dueAt < now,
                ring = if (!t.done && day(t.alarmAt) == LocalDate.now()) ringText(t, now) else null,
                stepRing = if (t.done) null else nextStepRing(t, now),
            )
        }

        /** One line under the title: the date on Today, how many tasks on the other tabs. */
        fun summary(tasks: List<Task>, tab: Tab, query: String, history: List<TaskDb.Done> = emptyList()): String {
            val now = System.currentTimeMillis()
            val today = LocalDate.now()
            val q = query.trim()
            if (q.isNotEmpty()) {
                val n = tasks.count { it.title.contains(q, true) || it.notes.contains(q, true) }
                return if (n == 0) Res.s(R.string.sum_no_results) else Res.f(R.string.sum_found, n)
            }
            val tomorrow = today.plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
            return when (tab) {
                Tab.TODAY -> { // the counts are in the card below
                    val c = android.content.res.Resources.getSystem().configuration
                    val narrow = c.screenWidthDp / c.fontScale < 320
                    java.time.format.DateTimeFormatter.ofPattern(if (narrow) "EEE, d MMM" else "EEEE, d MMMM").format(today)
                }
                Tab.UPCOMING -> Res.f(R.string.sum_scheduled, tasks.count { !it.done && it.dueAt >= maxOf(now, tomorrow) })
                Tab.DONE -> {
                    val n = doneItems(tasks, history).size
                    if (n == 0) Res.s(R.string.sum_no_done) else Res.f(R.string.sum_last_done, n)
                }
            }
        }

        /** Right-hand time column: "10:00 AM\nin 2 h", "Yesterday\n6:00 PM", "30 Nov\n6:00 PM". */
        fun timeColumn(t: Task, now: Long): String {
            val time = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(t.dueAt))
            val d = day(t.dueAt)
            val today = LocalDate.now()
            if (!t.done && d == today && t.dueAt >= now) {
                val mins = (t.dueAt - now) / 60_000
                val rel = when {
                    mins < 1 -> Res.s(R.string.rel_now)
                    mins < 60 -> Res.f(R.string.rel_min, mins)
                    else -> Res.f(R.string.rel_h, mins / 60)
                }
                return "$time\n$rel"
            }
            val dayText = when (d) {
                today -> Res.s(R.string.ui_today)
                today.plusDays(1) -> Res.s(R.string.sec_tomorrow)
                today.minusDays(1) -> Res.s(R.string.day_yesterday)
                else -> java.time.format.DateTimeFormatter.ofPattern(if (d.year == today.year) "d MMM" else "d MMM yy").format(d)
            }
            return "$dayText\n$time"
        }

        /**
         * When a pending task rings TODAY: "⏰ Rings today 4:55 pm", "⟳ Rings again 5:10 pm" (Important, repeating),
         * "🔕 Missed 11:40 am" when today's alarm already went by, or "🔕 No ring today" when its next alarm is on another day.
         */
        fun ringText(t: Task, now: Long): String {
            val at = t.alarmAt
            val time = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(at))
            return when {
                day(at) != LocalDate.now() -> "🔕 " + Res.s(R.string.ring_none)
                at <= now -> "🔕 " + Res.f(R.string.ring_rang, time)
                t.snoozeUntil > 0 && t.autoRepeat -> "⟳ " + Res.f(R.string.ring_again, time)
                else -> "⏰ " + Res.f(R.string.ring_rings, time)
            }
        }

        /** The soonest checklist step that rings today, e.g. "☑ Step rings 3:00 pm". */
        fun nextStepRing(t: Task, now: Long): String? =
            t.checklist.filter { !it.done && it.at > now && day(it.at) == LocalDate.now() }.minByOrNull { it.at }
                ?.let { "☑ " + Res.f(R.string.ring_step, DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it.at))) }

        fun friendlyTime(ms: Long): String {
            val d = day(ms)
            val today = LocalDate.now()
            val time = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(ms))
            val dayText = when (d) {
                today -> Res.s(R.string.ui_today)
                today.plusDays(1) -> Res.s(R.string.sec_tomorrow)
                today.minusDays(1) -> Res.s(R.string.day_yesterday)
                else -> DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(ms))
            }
            return "$dayText, $time"
        }
    }

    /** Tasks on screen that can be selected (not the completed dates of repeating tasks). */
    fun selectableIds(): List<Long> = currentList.mapNotNull { (it as? Row.Item)?.takeIf { r -> r.history == null }?.task?.id }
    fun selectableHistoryIds(): List<Long> = currentList.mapNotNull { (it as? Row.Item)?.history?.id }

    fun taskAt(position: Int): Task? =
        if (position in 0 until itemCount) (getItem(position) as? Row.Item)?.task else null

    override fun getItemViewType(position: Int) = when (getItem(position)) {
        is Row.Banner -> T_BANNER
        is Row.Summary -> T_SUMMARY
        is Row.Header -> T_HEADER
        is Row.Item -> if (colorCards) T_TASK_COLOR else if (timeFirst) T_TASK_TIME else T_TASK
        is Row.Empty -> T_EMPTY
    }

    /** The widest times of the day, written the way this phone writes them. */
    private val longTimes = listOf(10, 22).map { h ->
        DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(LocalDate.now().atTime(h, 58).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()))
    }

    class VH(v: View) : RecyclerView.ViewHolder(v)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inf = LayoutInflater.from(parent.context)
        val layout = when (viewType) {
            T_BANNER -> R.layout.item_banner
            T_SUMMARY -> R.layout.item_summary
            T_HEADER -> R.layout.item_header
            T_EMPTY -> R.layout.item_empty
            T_TASK_COLOR -> R.layout.item_task_color
            T_TASK_TIME -> R.layout.item_task_time
            else -> R.layout.item_task
        }
        val v = inf.inflate(layout, parent, false)
        if (largeText && (viewType == T_TASK || viewType == T_TASK_TIME || viewType == T_TASK_COLOR)) {
            for (id in intArrayOf(R.id.title, R.id.sub, R.id.sub2, R.id.repeat, R.id.foot_left, R.id.foot_time)) v.findViewById<TextView>(id)?.let {
                it.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, it.textSize * LARGE)
            }
        }
        // Time first: the time column is as wide as the longest time, whatever the text size or language.
        if (viewType == T_TASK_TIME) {
            val d = parent.resources.displayMetrics.density
            val paint = v.findViewById<TextView>(R.id.sub).paint
            val w = maxOf(68 * d, longTimes.maxOf { paint.measureText(it) } + 1) + 10 * d
            v.findViewById<View>(R.id.time_box).layoutParams.width = w.toInt()
            // the line under the row starts at the title
            (v.findViewById<View>(R.id.divider).layoutParams as ViewGroup.MarginLayoutParams).marginStart = (w + 27 * d).toInt()
        }
        return VH(v)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val v = holder.itemView
        when (val row = getItem(position)) {
            is Row.Banner -> {
                v.findViewById<TextView>(R.id.banner_text).text = v.context.getString(R.string.banner_problems, row.problems)
                v.setOnClickListener { onBanner(true) }
                v.findViewById<View>(R.id.banner_close).setOnClickListener { onBanner(false) }
            }
            is Row.Summary -> (v as TextView).text = row.text
            is Row.Header -> {
                val t = v.findViewById<TextView>(R.id.header)
                t.text = row.title
                t.setTextColor(ContextCompat.getColor(v.context, row.colorRes ?: R.color.ios_label))
                v.findViewById<TextView>(R.id.header_count).apply {
                    if (row.action != null) {
                        text = row.action
                        setTextColor(MaterialColors.getColor(v, androidx.appcompat.R.attr.colorPrimary))
                        setOnClickListener { onHeaderAction(row.key) }
                    } else {
                        text = row.count.toString()
                        setTextColor(ContextCompat.getColor(v.context, R.color.ios_secondary))
                        setOnClickListener(null); isClickable = false
                    }
                }
            }
            is Row.Empty -> v.findViewById<TextView>(R.id.empty_title).text = row.text
            is Row.Item -> if (colorCards) bindColorCard(v, row) else bindTask(v, row)
        }
    }


    private fun bindTask(v: View, row: Row.Item) {
        val t = row.task
        val ctx = v.context
        val now = System.currentTimeMillis()
        val overdue = row.overdue

        // Rounded corners only at the top/bottom of each group (iOS inset grouped list).
        val bg = when {
            !grouped || (row.first && row.last) -> R.drawable.bg_cell_single
            row.first -> R.drawable.bg_cell_top
            row.last -> R.drawable.bg_cell_bottom
            else -> R.drawable.bg_cell_middle
        }
        v.setBackgroundResource(bg)
        // Cards: each task floats on its own with a gap and a soft shadow. Grouped: one joined list.
        val d = ctx.resources.displayMetrics.density
        (v.layoutParams as? RecyclerView.LayoutParams)?.let {
            val m = if (grouped) 0 else (6 * d).toInt()
            val side = if (grouped) 0 else (2 * d).toInt()
            if (it.topMargin != m || it.leftMargin != side) { // set once per row view, not on every draw
                it.setMargins(side, m, side, m)
                v.layoutParams = it
            }
        }
        v.elevation = if (grouped) 0f else 3 * d
        v.findViewById<View>(R.id.divider).visibility = if (grouped && !row.last) View.VISIBLE else View.GONE

        val title = v.findViewById<TextView>(R.id.title)
        title.text = highlighted(v, t.title)
        title.paintFlags = if (t.done) title.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
        else title.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG.inv()
        title.setTextColor(ContextCompat.getColor(ctx, if (t.done) R.color.ios_secondary else R.color.ios_label))

        // Time column: bold time, then "in 21 min" / date in the accent colour (red when overdue).
        val (line1, line2) = row.time.split("\n").let { it[0] to it.getOrElse(1) { "" } }
        val accent = MaterialColors.getColor(v, androidx.appcompat.R.attr.colorPrimary)
        val red = ContextCompat.getColor(ctx, R.color.ios_red)
        val gray = ContextCompat.getColor(ctx, R.color.ios_secondary)
        // For today: line1 = time, line2 = "in 2 h". Otherwise line1 = day, line2 = time.
        val todayStyle = !t.done && !overdue && day(t.dueAt) == LocalDate.now()
        v.findViewById<TextView>(R.id.sub).apply {
            text = if (todayStyle) line1 else line2
            setTextColor(if (overdue) red else if (t.done) gray else ContextCompat.getColor(ctx, R.color.ios_label))
        }
        v.findViewById<TextView>(R.id.sub2).apply {
            text = if (todayStyle) line2 else line1
            setTextColor(if (overdue) red else if (t.done) gray else accent)
        }

        // Details in one quiet line: only what the time and the coloured circle do not already say.
        val tags = v.findViewById<ViewGroup>(R.id.tags)
        // The tag views are kept and filled again: creating new ones for every row makes scrolling stutter.
        var used = 0
        fun tag(text: String, color: Int): TextView {
            val tv = tags.getChildAt(used) as TextView? ?: TextView(ctx).apply {
                textSize = if (largeText) 13f * LARGE else 13f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END // a very long tag still fits the card
                layoutParams = ViewGroup.MarginLayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = (10 * d).toInt() }
                tags.addView(this)
            }
            used++
            if (tv.text.toString() != text) tv.text = text
            tv.setTextColor(color)
            tv.setOnClickListener(null); tv.isClickable = false
            return tv
        }
        fun words(s: String) = s.trimStart { !it.isLetterOrDigit() } // the same text without the symbol in front
        if (!t.done) {
            if (t.important) tag(ctx.getString(R.string.alarm_tag_important), ContextCompat.getColor(ctx, R.color.amber_text))
            // The alarm is named only when it differs from the time shown: a snooze, a repeat, or one that already went by.
            row.ring?.takeIf { t.alarmAt != t.dueAt || t.alarmAt <= now }?.let { tag(words(it), if (t.alarmAt <= now) red else accent) }
            row.stepRing?.let { tag(words(it), gray) }
        }
        if (row.history != null && row.nextDue > 0) {
            val next = java.time.format.DateTimeFormatter.ofPattern("d MMM").format(day(row.nextDue))
            tag(ctx.getString(R.string.done_next_tag, next), accent)
        }
        t.labels.forEach { tag("● $it", Labels.color(it)) }
        if (t.checklist.isNotEmpty()) {
            val n = t.checklist.count { it.done }
            val steps = tag(ctx.getString(R.string.tag_steps, n, t.checklist.size),
                if (n == t.checklist.size) ContextCompat.getColor(ctx, R.color.ios_green) else if (t.done) gray else accent)
            if (!t.done && row.history == null) steps.setOnClickListener { onChecklist(t) }
        }
        if (t.repeat != Repeat.NONE) tag(t.repeatText, gray)
        if (t.attachments.isNotEmpty()) tag(ctx.resources.getQuantityString(R.plurals.tag_files, t.attachments.size, t.attachments.size), gray)
        if (t.isPaused(now) && !t.done) tag(ctx.getString(R.string.pause_tag,
            java.time.format.DateTimeFormatter.ofPattern("d MMM").format(day(t.pausedUntil))), accent)
        if (t.remindType == RemindType.NOTIFICATION) tag(ctx.getString(R.string.ui_notification_short), gray)
        if (tags.childCount > used) tags.removeViews(used, tags.childCount - used)
        tags.visibility = if (used == 0) View.GONE else View.VISIBLE

        // First line of the notes
        v.findViewById<TextView>(R.id.repeat).apply {
            // Done rows show the completion note ("📝 Paid, UTR…"); others the first line of the notes.
            text = if (row.doneNote.isNotBlank()) "📝 " + row.doneNote else t.notes.lineSequence().firstOrNull().orEmpty()
            visibility = if (text.isBlank()) View.GONE else View.VISIBLE
        }

        bindActions(v, row)

        // Priority: red or orange circle (and the line in "Time first"); read aloud after the title.
        val color = when {
            t.done -> null
            t.priority == Priority.HIGH -> red
            t.priority == Priority.MEDIUM -> ContextCompat.getColor(ctx, R.color.ios_orange)
            else -> null
        }
        v.findViewById<ImageView>(R.id.check).apply {
            if (!selecting) imageTintList = color?.let { android.content.res.ColorStateList.valueOf(it) }
            if (!t.done && t.priority != Priority.NONE) contentDescription = "$contentDescription, ${t.priority.label}"
        }
        v.findViewById<View>(R.id.line)?.apply {
            val bar = background as? android.graphics.drawable.GradientDrawable
                ?: android.graphics.drawable.GradientDrawable().apply { cornerRadius = 2 * d }.also { background = it }
            bar.setColor(color ?: if (t.done) ContextCompat.getColor(ctx, R.color.ios_separator) else accent)
        }
    }

    /** Tick circle, tap and long-press (shared by both row layouts). */
    private fun bindActions(v: View, row: Row.Item) {
        val t = row.task
        val ctx = v.context
        // rows are reused: undo any slide-away animation
        v.animate().cancel(); v.alpha = 1f; v.translationX = 0f

        val check = v.findViewById<ImageView>(R.id.check)
        check.setImageResource(if (t.done) R.drawable.ic_circle_checked else R.drawable.ic_circle_empty)
        check.contentDescription = ctx.getString(if (t.done) R.string.cd_mark_not_done else R.string.cd_mark_done, t.title)
        check.isEnabled = true
        check.setOnClickListener {
            check.isEnabled = false // one tap only; re-enabled when the row is redrawn
            check.imageTintList = null // colour cards tint the empty circle; the tick keeps its own colour
            // Fill the circle first, then let the row move – feels like iOS.
            check.setImageResource(if (t.done) R.drawable.ic_circle_empty else R.drawable.ic_circle_checked)
            check.animate().scaleX(1.2f).scaleY(1.2f).setDuration(120).withEndAction {
                check.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
            }.start()
            // Live animation: the row slides away and fades, then the list updates.
            v.animate().translationX(48 * ctx.resources.displayMetrics.density).alpha(0.25f)
                .setStartDelay(180).setDuration(260).start()
            check.postDelayed({ row.history?.let { onHistory(it, false) } ?: onCheck(t) }, 460)
        }
        v.setOnClickListener { onClick(t) }
        v.setOnLongClickListener {
            v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            row.history?.let { onHistory(it, true) } ?: onLongPress(t); true
        }
        if (selecting) {
            val canPick = true
            val h = row.history
            val sel = if (h != null) h.id in selectedHist else t.id in selected
            val pickIt = { if (h != null) onSelectHistory(h) else onSelect(t) }
            check.setImageResource(if (sel) R.drawable.ic_circle_checked else R.drawable.ic_circle_empty)
            check.contentDescription = ctx.getString(if (sel) R.string.cd_deselect else R.string.cd_select, t.title)
            check.imageTintList = null
            val pick = View.OnClickListener { pickIt() }
            check.setOnClickListener(pick)
            v.setOnClickListener(pick)
            v.setOnLongClickListener { pickIt(); true }
            v.alpha = if (canPick) 1f else 0.45f
            v.foreground = if (sel) android.graphics.drawable.ColorDrawable(
                androidx.core.graphics.ColorUtils.setAlphaComponent(
                    MaterialColors.getColor(v, androidx.appcompat.R.attr.colorPrimary), 0x30)
            ) else null
        } else v.foreground = null
    }

    /** "Colour cards" row. */
    private fun bindColorCard(v: View, row: Row.Item) {
        val t = row.task
        val ctx = v.context
        val now = System.currentTimeMillis()
        val d = ctx.resources.displayMetrics.density
        fun c(id: Int) = ContextCompat.getColor(ctx, id)
        val overdue = row.overdue
        val (bgRes, footRes, textRes) = when {
            t.done -> Triple(R.color.card_done, R.color.card_done_foot, R.color.ios_secondary)
            t.important || t.priority == Priority.HIGH -> Triple(R.color.card_hi, R.color.card_hi_foot, R.color.card_hi_text)
            t.priority == Priority.MEDIUM -> Triple(R.color.card_md, R.color.card_md_foot, R.color.card_md_text)
            else -> Triple(R.color.card_no, R.color.card_no_foot, R.color.card_no_text)
        }
        val tint = c(textRes)
        v.background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 18 * d; setColor(c(bgRes)) }
        v.clipToOutline = true
        v.elevation = 0f
        (v.layoutParams as? RecyclerView.LayoutParams)?.let {
            val m = (5 * d).toInt(); val side = (2 * d).toInt()
            if (it.topMargin != m || it.leftMargin != side) { it.setMargins(side, m, side, m); v.layoutParams = it }
        }

        // Date chip: weekday for the coming week, month otherwise.
        val day = day(t.dueAt)
        val today = LocalDate.now()
        v.findViewById<View>(R.id.date_chip).background =
            android.graphics.drawable.GradientDrawable().apply { cornerRadius = 11 * d; setColor(c(R.color.card_chip)) }
        v.findViewById<TextView>(R.id.date_top).apply {
            val pattern = if (day.isAfter(today) && day.isBefore(today.plusDays(7))) "EEE" else "MMM"
            text = java.time.format.DateTimeFormatter.ofPattern(pattern).format(day)
            setTextColor(if (overdue) c(R.color.ios_red) else tint)
        }
        v.findViewById<TextView>(R.id.date_num).text = day.dayOfMonth.toString()

        v.findViewById<TextView>(R.id.title).apply {
            text = highlighted(v, t.title)
            paintFlags = if (t.done) paintFlags or Paint.STRIKE_THRU_TEXT_FLAG else paintFlags and Paint.STRIKE_THRU_TEXT_FLAG.inv()
            setTextColor(c(if (t.done) R.color.ios_secondary else R.color.ios_label))
        }
        v.findViewById<android.widget.ProgressBar>(R.id.bar).apply {
            visibility = if (t.checklist.isEmpty()) View.GONE else View.VISIBLE
            if (t.checklist.isNotEmpty()) progress = t.checklist.count { it.done } * 100 / t.checklist.size
        }
        v.findViewById<TextView>(R.id.repeat).apply {
            // Done rows show the completion note ("📝 Paid, UTR…"); others the first line of the notes.
            text = if (row.doneNote.isNotBlank()) "📝 " + row.doneNote else t.notes.lineSequence().firstOrNull().orEmpty()
            visibility = if (text.isBlank()) View.GONE else View.VISIBLE
        }

        // Footer: what kind of task on the left, the time on the right.
        val parts = mutableListOf<String>()
        if (!t.done) {
            if (t.important) parts += "⚠ " + ctx.getString(R.string.alarm_tag_important)
            if (t.priority != Priority.NONE) parts += t.priority.marks + " " + t.priority.label
            row.ring?.let { parts += it }
        }
        if (t.repeat != Repeat.NONE) parts += "↻ " + t.repeatText
        if (t.isPaused(now) && !t.done) parts += ctx.getString(R.string.pause_tag,
            java.time.format.DateTimeFormatter.ofPattern("d MMM").format(day(t.pausedUntil)))
        if (t.checklist.isNotEmpty()) parts += "☑ ${t.checklist.count { it.done }}/${t.checklist.size}"
        t.labels.forEach { parts += "● $it" }
        if (t.attachments.isNotEmpty()) parts += "📎 ${t.attachments.size}"
        if (row.history != null && row.nextDue > 0)
            parts += ctx.getString(R.string.done_next_tag, java.time.format.DateTimeFormatter.ofPattern("d MMM").format(day(row.nextDue)))
        if (t.remindType == RemindType.NOTIFICATION) parts += "🔔"
        v.findViewById<View>(R.id.foot).apply {
            setBackgroundColor(c(footRes))
            // Tap the footer (or the progress bar) to tick checklist steps from the list.
            val canTick = t.checklist.isNotEmpty() && !t.done && row.history == null
            setOnClickListener(if (canTick) View.OnClickListener { onChecklist(t) } else null)
            isClickable = canTick
            v.findViewById<View>(R.id.bar).apply {
                setOnClickListener(if (canTick) View.OnClickListener { onChecklist(t) } else null)
                isClickable = canTick
            }
        }
        v.findViewById<TextView>(R.id.foot_left).text = parts.joinToString("  ·  ")
        v.findViewById<TextView>(R.id.foot_time).apply {
            val time = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(t.dueAt))
            val (_, rel) = row.time.split("\n").let { it[0] to it.getOrElse(1) { "" } }
            text = if (!t.done && !overdue && day == today) "$time · $rel" else time
            setTextColor(if (overdue) c(R.color.ios_red) else tint)
        }

        bindActions(v, row)
        if (!selecting) v.findViewById<ImageView>(R.id.check).imageTintList =
            if (t.done) null else android.content.res.ColorStateList.valueOf(tint)
    }
}
