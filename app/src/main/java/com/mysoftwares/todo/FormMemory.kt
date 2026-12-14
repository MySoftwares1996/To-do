package com.mysoftwares.todo

import android.content.Context

/** The reminder choices of the last new task, so the next new task starts with the same ones. */
object FormMemory {
    data class Last(val important: Boolean, val priority: Priority, val advances: List<Int>, val remind: RemindType)

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("form_memory", Context.MODE_PRIVATE)

    fun load(c: Context): Last {
        val p = prefs(c)
        return Last(
            important = p.getBoolean("important", true),
            priority = runCatching { Priority.valueOf(p.getString("priority", "") ?: "") }.getOrDefault(Priority.NONE),
            advances = (p.getString("advances", "") ?: "").split(",").mapNotNull { it.toIntOrNull() },
            remind = runCatching { RemindType.valueOf(p.getString("remind", "") ?: "") }.getOrDefault(RemindType.ALARM),
        )
    }

    fun save(c: Context, important: Boolean, priority: Priority, advances: Collection<Int>, remind: RemindType) {
        prefs(c).edit().putBoolean("important", important).putString("priority", priority.name)
            .putString("advances", advances.joinToString(",")).putString("remind", remind.name).apply()
    }
}
