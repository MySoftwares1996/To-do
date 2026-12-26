package com.mysoftwares.todo

/** Keeps reminders a minimum distance apart. Plain Kotlin so it can be unit-tested. */
object Spacing {
    /** True if a reminder for another task already fired less than [gapMs] ago (so this one must wait). */
    fun tooSoon(now: Long, lastAt: Long, gapMs: Long, sameTask: Boolean, groupMs: Long = 0): Boolean =
        gapMs > 0 && lastAt > 0 && !sameTask && now - lastAt < gapMs && now - lastAt > groupMs

    /**
     * When the alarm of one checklist step should be armed: at its own time if that is ahead; a few seconds from now
     * if it was due in the last 6 hours and has not rung yet (phone was off), like a whole task; otherwise not at all.
     */
    fun stepAlarmAt(stepAt: Long, now: Long, rungAt: Long): Long? = when {
        stepAt < 0 -> null
        stepAt > now -> stepAt
        stepAt > now - 6 * 3_600_000L && rungAt != stepAt -> now + 3_000L
        else -> null
    }

    /**
     * The longest a reminder may be held back, counted from its own due time. Past that it rings
     * (it joins the ringing session when another is ringing) instead of waiting behind others.
     */
    /** The time a new reminder is counted from: the start of the group it joins, or now when it starts a new one. */
    fun groupStart(now: Long, lastAt: Long, groupMs: Long, sameTask: Boolean): Long =
        if (!sameTask && groupMs > 0 && lastAt > 0 && now - lastAt in 0..groupMs) lastAt else now

    /** Which queued task rings first: Important before the rest, then by priority (High last = 3). */
    fun urgency(important: Boolean, priorityOrdinal: Int): Int = (if (important) 10 else 0) + priorityOrdinal

    /**
     * An Important task that rang, was never handled, and has no alarm ahead (its nag was lost while the phone was off
     * or the app was updated): it must start nagging again.
     */
    fun needsRevive(done: Boolean, important: Boolean, paused: Boolean, alarmAt: Long, rangFor: Long, now: Long): Boolean =
        !done && important && !paused && alarmAt == rangFor && alarmAt <= now

    fun mustRing(now: Long, dueAt: Long, capMs: Long): Boolean = capMs > 0 && now - dueAt >= capMs

    /** Where a held-back reminder is re-armed: the free slot, but never later than [dueAt] + [capMs]. */
    fun holdUntil(slot: Long, dueAt: Long, capMs: Long): Long = if (capMs > 0) minOf(slot, dueAt + capMs) else slot

    /**
     * The first time at or after [wanted] that is at least [gapMs] away from every time in [others].
     * Reminders no more than [groupMs] apart count as one group and are left together (-1 = no grouping).
     * Never moves a reminder earlier. A gap of 0 switches the feature off.
     */
    fun nextFree(wanted: Long, others: List<Long>, gapMs: Long, groupMs: Long = -1): Long {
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
                val tooClose = d < gapMs
                if (tooClose && !(groupMs >= 0 && d <= groupMs)) { t = o + gapMs; changed = true }
            }
        }
        return t
    }
}
