package com.mysoftwares.todo

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Three kinds of background work, kept apart so a slow one never blocks another:
 * [list] only loads what the main screen shows, so the list never waits for alarms being set again;
 * [io] is short database work (Done, snooze, setting alarms…); [net] is slow work that can wait
 * on the network or a cloud folder (update check and download, backups to Drive, CSV import).
 */
object AppExecutors {
    val list: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "office-todo-list").apply { isDaemon = true } }
    val io: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "office-todo-io").apply { isDaemon = true } }
    val net: ExecutorService = Executors.newFixedThreadPool(2) { r -> Thread(r, "office-todo-net").apply { isDaemon = true } }
}
