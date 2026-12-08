package com.mysoftwares.todo

/** Quiet hours window in minutes after midnight; may cross midnight (22:00 → 07:00). */
object QuietHours {
    fun contains(fromMin: Int, toMin: Int, nowMin: Int): Boolean = when {
        fromMin == toMin -> false
        fromMin < toMin -> nowMin in fromMin until toMin
        else -> nowMin >= fromMin || nowMin < toMin
    }
}
