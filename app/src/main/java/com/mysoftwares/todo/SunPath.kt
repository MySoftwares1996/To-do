package com.mysoftwares.todo

import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.roundToInt

/** The numbers behind the sun on the alarm screen: which times its path covers and the colour of the sky. No Android. */
object SunPath {
    const val STEP_MIN = 15

    data class Range(val from: LocalDateTime, val to: LocalDateTime) {
        val minutes: Int get() = java.time.Duration.between(from, to).toMinutes().toInt()
        fun at(f: Float): LocalDateTime {
            // Snapped to the quarter of an hour, but never outside the path.
            val raw = from.plusMinutes((minutes * f.coerceIn(0f, 1f)).roundToInt().toLong())
            val off = raw.minute % STEP_MIN
            val snapped = raw.plusMinutes((if (off * 2 >= STEP_MIN) STEP_MIN - off else -off).toLong())
            return minOf(maxOf(snapped, from), to)
        }
        fun fraction(t: LocalDateTime): Float =
            (java.time.Duration.between(from, t).toMinutes().toFloat() / minutes.coerceAtLeast(1)).coerceIn(0f, 1f)
    }

    /**
     * The rest of today's working hours; when less than an hour is left (or today is an off day), the next working day.
     * Every place on the path is a time that is still ahead.
     */
    fun range(now: LocalDateTime, workStart: Int, workEnd: Int, workingDay: (LocalDate) -> Boolean): Range {
        fun day(d: LocalDate, m: Int) = d.atStartOfDay().plusMinutes(m.toLong())
        val today = now.toLocalDate()
        val soon = now.withSecond(0).withNano(0).let { it.plusMinutes((5 - it.minute % 5).toLong()) }
        if (workingDay(today) && !soon.isAfter(day(today, workEnd).minusMinutes(60))) return Range(maxOf(soon, day(today, workStart)), day(today, workEnd))
        var d = today.plusDays(1)
        var guard = 0
        while (!workingDay(d) && guard++ < 60) d = d.plusDays(1)
        return Range(day(d, workStart), day(d, maxOf(workEnd, workStart + 60)))
    }

    /** Place on the path (0 = left end, 1 = right end) for a finger at [dx], [dy] from the middle of the horizon (dy up). */
    fun fractionAt(dx: Float, dy: Float): Float =
        if (dy <= 0f) (if (dx < 0f) 0f else 1f) else (1.0 - atan2(dy.toDouble(), dx.toDouble()) / PI).toFloat()

    private val SKY = listOf(
        10 * 60 to (0xFF9D6C to 0xFFE7C2),  // morning
        11 * 60 + 15 to (0xFBCB8B to 0xFFF0CE),
        12 * 60 + 30 to (0x7CC4F5 to 0xE3F4FF),
        15 * 60 + 30 to (0x8CCBF2 to 0xFFF1D6),
        19 * 60 to (0xE58BB0 to 0xFFD9A8),  // evening
    )

    /** Top and bottom colour of the sky at [minute] of the day (0xAARRGGBB). */
    fun sky(minute: Int): Pair<Int, Int> {
        if (minute <= SKY.first().first) return solid(SKY.first().second)
        if (minute >= SKY.last().first) return solid(SKY.last().second)
        val i = SKY.indexOfLast { it.first <= minute }
        val (a, b) = SKY[i] to SKY[i + 1]
        val f = (minute - a.first).toFloat() / (b.first - a.first)
        return solid(mix(a.second.first, b.second.first, f) to mix(a.second.second, b.second.second, f))
    }
    private fun solid(p: Pair<Int, Int>) = (p.first or 0xFF000000.toInt()) to (p.second or 0xFF000000.toInt())
    private fun mix(a: Int, b: Int, f: Float): Int = listOf(16, 8, 0).fold(0) { c, s ->
        val x = (a shr s) and 255; val y = (b shr s) and 255
        c or ((x + (y - x) * f).roundToInt() shl s)
    }
}
