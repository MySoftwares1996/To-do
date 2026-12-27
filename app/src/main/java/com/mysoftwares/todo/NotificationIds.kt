package com.mysoftwares.todo

/**
 * Fixed notification ids, all in one place so two of them can never be the same
 * (a clash makes one notification replace or remove the other). Per-task ids are small
 * numbers (task id, and 1,000,000 + task id for early reminders), far below these.
 */
object NotificationIds {
    const val SUMMARY = Int.MAX_VALUE - 4
    /** One silent notification for everything that came due during quiet hours. */
    const val QUIET = Int.MAX_VALUE - 11
    const val BADGE = Int.MAX_VALUE - 5
    /** The ringing alarm's foreground notification. */
    const val ALARM_FOREGROUND = Int.MAX_VALUE - 7
    const val CAUGHT_UP = Int.MAX_VALUE - 8
    const val UNDO = Int.MAX_VALUE - 9
    const val BACKUP_FAILED = Int.MAX_VALUE - 10

    val ALL = listOf(SUMMARY, QUIET, BADGE, ALARM_FOREGROUND, CAUGHT_UP, UNDO, BACKUP_FAILED)
}
