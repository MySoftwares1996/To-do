package com.mysoftwares.todo

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Saved task templates ("Month-end closing" with its checklist, repeat, time…). */
object Templates {
    data class Template(
        val title: String,
        val notes: String = "",
        val repeat: Repeat = Repeat.NONE,
        val important: Boolean = false,
        val priority: Priority = Priority.NONE,
        val advances: List<Int> = emptyList(),
        val remindType: RemindType = RemindType.ALARM,
        val workday: WorkdayRule = WorkdayRule.SAME_DAY,
        val endOffset: Int = 0,
        val checklist: List<String> = emptyList(),
        /** Time of day in minutes (the date is chosen when the template is used). */
        val minutes: Int = 10 * 60,
    )

    private fun prefs(c: Context) = try {
        c.applicationContext.getSharedPreferences("templates", Context.MODE_PRIVATE)
    } catch (_: Exception) { null }

    fun all(c: Context): List<Template> = runCatching {
        val arr = JSONArray(prefs(c)?.getString("list", "[]") ?: "[]")
        (0 until arr.length()).map { i -> fromJson(arr.getJSONObject(i)) }
    }.getOrDefault(emptyList())

    fun save(c: Context, t: Template) {
        val list = all(c).filter { !it.title.equals(t.title, true) } + t // same name replaces
        write(c, list.sortedBy { it.title.lowercase() })
    }

    fun delete(c: Context, title: String) = write(c, all(c).filter { it.title != title })

    private fun write(c: Context, list: List<Template>) {
        val arr = JSONArray()
        list.forEach { arr.put(toJson(it)) }
        prefs(c)?.edit()?.putString("list", arr.toString())?.apply()
    }

    private fun toJson(t: Template) = JSONObject().apply {
        put("title", t.title); put("notes", t.notes); put("repeat", t.repeat.name)
        put("important", t.important); put("priority", t.priority.name)
        put("advances", JSONArray(t.advances)); put("remindType", t.remindType.name)
        put("workday", t.workday.name); put("endOffset", t.endOffset)
        put("checklist", JSONArray(t.checklist)); put("minutes", t.minutes)
    }

    private fun fromJson(o: JSONObject): Template {
        fun <T> e(f: () -> T, d: T) = runCatching(f).getOrDefault(d)
        val adv = o.optJSONArray("advances") ?: JSONArray()
        val chk = o.optJSONArray("checklist") ?: JSONArray()
        return Template(
            title = o.getString("title"),
            notes = o.optString("notes"),
            repeat = e({ Repeat.valueOf(o.optString("repeat")) }, Repeat.NONE),
            important = o.optBoolean("important"),
            priority = e({ Priority.valueOf(o.optString("priority")) }, Priority.NONE),
            advances = (0 until adv.length()).map { adv.getInt(it) },
            remindType = e({ RemindType.valueOf(o.optString("remindType")) }, RemindType.ALARM),
            workday = e({ WorkdayRule.valueOf(o.optString("workday")) }, WorkdayRule.SAME_DAY),
            endOffset = o.optInt("endOffset"),
            checklist = (0 until chk.length()).map { chk.getString(it) },
            minutes = o.optInt("minutes", 10 * 60),
        )
    }
}
