package com.mysoftwares.todo

/** Keeps reminders a minimum distance apart. Plain Kotlin so it can be unit-tested. */
object Spacing {
    /** True if a reminder for another task already fired less than [gapMs] ago (so this one must wait). */
    fun tooSoon(now: Long, lastAt: Long, gapMs: Long, sameTask: Boolean): Boolean =
        gapMs > 0 && lastAt > 0 && !sameTask && now - lastAt < gapMs

    /**
     * The first time at or after [wanted] that is at least [gapMs] away from every time in [others].
     * Never moves a reminder earlier. A gap of 0 switches the feature off.
     */
    fun nextFree(wanted: Long, others: List<Long>, gapMs: Long): Long {
        if (gapMs <= 0) return wanted
        val sorted = others.sorted()
        var t = wanted
        var changed = true
        var guard = 0
        while (changed && guard++ < 2_000) {
            changed = false
            for (o in sorted) {
                if (kotlin.math.abs(o - t) < gapMs) { t = o + gapMs; changed = true }
            }
        }
        return t
    }
}
