package com.mysoftwares.todo

/** Keeps reminders a minimum distance apart. Plain Kotlin so it can be unit-tested. */
object Spacing {
    /** True if a reminder for another task already fired less than [gapMs] ago (so this one must wait). */
    fun tooSoon(now: Long, lastAt: Long, gapMs: Long, sameTask: Boolean, groupMs: Long = 0): Boolean =
        gapMs > 0 && lastAt > 0 && !sameTask && now - lastAt < gapMs && now - lastAt > groupMs

    /**
     * The longest a reminder may be held back, counted from its own due time. Past that it rings
     * (it joins the ringing session when another is ringing) instead of waiting behind others.
     */
    fun mustRing(now: Long, dueAt: Long, capMs: Long): Boolean = capMs > 0 && now - dueAt >= capMs

    /** Where a held-back reminder is re-armed: the free slot, but never later than [dueAt] + [capMs]. */
    fun holdUntil(slot: Long, dueAt: Long, capMs: Long): Long = if (capMs > 0) minOf(slot, dueAt + capMs) else slot

    /**
     * The first time at or after [wanted] that is at least [gapMs] away from every time in [others].
     * Reminders no more than [groupMs] apart count as one group and are left together (-1 = no grouping).
     * Never moves a reminder earlier. A gap of 0 switches the feature off.
     */
    fun nextFree(wanted: Long, others: List<Long>, gapMs: Long, groupMs: Long = -1, blockBefore: Boolean = false): Long {
        if (gapMs <= 0) return wanted
        val sorted = others.sorted()
        var t = wanted
        var changed = true
        var guard = 0
        while (changed && guard++ < 2_000) {
            changed = false
            for (o in sorted) {
                val d = kotlin.math.abs(o - t)
                // Reminders within [groupMs] of each other ring together as ONE session, so they may share a time.
                // [blockBefore]: the time one gap BEFORE a reminder is blocked too (11:00 next to 11:20), so the next one goes after it.
                val tooClose = d < gapMs || (blockBefore && o - t == gapMs)
                if (tooClose && !(groupMs >= 0 && d <= groupMs)) { t = o + gapMs; changed = true }
            }
        }
        return t
    }
}
