package com.mysoftwares.todo

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Two kinds of background work, kept apart so a slow one never blocks the other:
 * [io] is short database work (list loading, Done, snooze…); [net] is slow work that can wait
 * on the network or a cloud folder (update check and download, backups to Drive, CSV import).
 */
object AppExecutors {
    val io: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "office-todo-io").apply { isDaemon = true } }
    val net: ExecutorService = Executors.newFixedThreadPool(2) { r -> Thread(r, "office-todo-net").apply { isDaemon = true } }
}
