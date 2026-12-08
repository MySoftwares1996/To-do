package com.mysoftwares.todo

import android.content.Context

/** Colour labels ("HDFC", "GST", "Audit"…). A label's colour comes from its name, so it never changes. */
object Labels {
    private val PALETTE = intArrayOf(
        0xFF007AFF.toInt(), 0xFF34C759.toInt(), 0xFFFF9500.toInt(), 0xFFAF52DE.toInt(),
        0xFFFF2D55.toInt(), 0xFF30B0C7.toInt(), 0xFF5856D6.toInt(), 0xFFA2845E.toInt(),
    )

    fun color(name: String): Int = PALETTE[Math.floorMod(name.trim().lowercase().hashCode(), PALETTE.size)]

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("labels", Context.MODE_PRIVATE)

    /** Labels created in the form, even when no task uses them yet. */
    fun saved(c: Context): Set<String> = prefs(c).getStringSet("names", emptySet()) ?: emptySet()

    fun add(c: Context, name: String) {
        val n = name.trim()
        if (n.isEmpty()) return
        prefs(c).edit().putStringSet("names", saved(c) + n).apply()
    }

    /** Every known label: saved ones plus those used by tasks, A–Z. */
    fun all(c: Context, tasks: List<Task>): List<String> =
        (saved(c) + tasks.flatMap { it.labels }).distinctBy { it.lowercase() }.sortedBy { it.lowercase() }
}
