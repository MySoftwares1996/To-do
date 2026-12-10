package com.mysoftwares.todo

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Re-arms all alarms after reboot, app update, time/timezone change, or permission change. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Off the main thread (many tasks, storage still waking up), released well inside the time limit.
        val pending = goAsync()
        AppExecutors.io.execute {
            try {
                AlarmScheduler.rescheduleAll(context)
                TaskWidget.refresh(context)
            } finally { runCatching { pending.finish() } }
        }
    }
}
