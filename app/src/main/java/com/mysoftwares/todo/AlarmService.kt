package com.mysoftwares.todo

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import androidx.core.app.ServiceCompat

/**
 * Foreground service that rings (looping alarm sound on the ALARM stream, so it is
 * heard even in silent mode) and vibrates until the user taps Done/Snooze, or
 * until it times out. Important tasks then ring again every 10 minutes until done.
 */
class AlarmService : Service() {

    companion object {
        const val ACTION_RING = "com.mysoftwares.todo.RING"
        private const val FG_ID = Int.MAX_VALUE - 7

        @Volatile var ringingTaskId: Long = -1
            private set

        /**
         * Tasks that came due while another one is ringing. They are not rung one after the other
         * with their own sound: there is one ringing session, and the next task is shown as soon as
         * the current one is handled (Done / Snooze).
         */
        private val queue = LinkedHashSet<Long>()
        @Volatile private var instance: AlarmService? = null
        /** The alarm screen listens here to refresh its "+N more due now" chip. */
        @Volatile var onQueueChanged: (() -> Unit)? = null

        fun queuedIds(): List<Long> = synchronized(queue) { queue.toList() }
        fun queuedCount(): Int = synchronized(queue) { queue.size }

        private fun isDueNow(t: Task?, now: Long) = t != null && !t.done && t.alarmAt <= now + 60_000

        /**
         * A task was handled (done, snoozed, deleted…). If it was the ringing one, the next queued task
         * takes over at once (the sound keeps playing); if nothing is queued the ringing stops.
         */
        fun stopIfRinging(context: Context, id: Long) {
            val changed = synchronized(queue) { queue.remove(id) }
            if (ringingTaskId != id) { if (changed) notifyQueueChanged(); return }
            val db = TaskDb.get(context)
            val now = System.currentTimeMillis()
            var next: Long = -1
            synchronized(queue) {
                while (queue.isNotEmpty()) {
                    val candidate = queue.first().also { queue.remove(it) }
                    if (isDueNow(db.get(candidate), now)) { next = candidate; break }
                }
            }
            if (next >= 0) {
                ringingTaskId = next
                instance?.showCurrent() ?: Notifications.notify(
                    context, FG_ID, Notifications.buildAlarm(context, db.get(next) ?: return, fallback = false)
                )
                notifyQueueChanged()
            } else {
                context.stopService(Intent(context, AlarmService::class.java))
                notifyQueueChanged()
            }
        }

        private fun notifyQueueChanged() {
            val cb = onQueueChanged ?: return
            Handler(Looper.getMainLooper()).post { cb() }
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var tone: ToneGenerator? = null
    private var vibrator: Vibrator? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var restoreVolume: Int = -1
    /** The volume we set; only restore if the user has not changed it while ringing. */
    private var raisedVolume: Int = -1

    private val timeout = Runnable { onTimeout() }
    private val beep = object : Runnable {
        override fun run() {
            tone?.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 1000)
            handler.postDelayed(this, 1500)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    /** Foreground notification for the task that rings now, with "+N more due" when others wait. */
    fun showCurrent() {
        handler.post {
            val t = TaskDb.get(this).get(ringingTaskId) ?: return@post
            Notifications.notify(this, FG_ID, Notifications.buildAlarm(this, t, fallback = false, more = queuedCount()))
            Notifications.cancel(this, t.id)
            handler.removeCallbacks(timeout)
            handler.postDelayed(timeout, AlarmPrefs.ringMinutes(this) * 60_000L)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getLongExtra(AlarmScheduler.EXTRA_TASK_ID, -1) ?: -1
        val task = if (id >= 0) TaskDb.get(this).get(id) else null

        // Another task is already ringing: this one waits in the queue (one session, no second sound).
        val ringing = if (ringingTaskId >= 0 && ringingTaskId != id) TaskDb.get(this).get(ringingTaskId) else null
        val queueing = ringing != null && !ringing.done && task != null && !task.done
        if (queueing) synchronized(queue) { queue.add(task!!.id) }

        // Must call startForeground() promptly after startForegroundService().
        val shown = if (queueing) ringing!! else task ?: Task(title = "Reminder", startAt = 0, dueAt = System.currentTimeMillis())
        val notification = Notifications.buildAlarm(this, shown, fallback = false, more = if (queueing) queuedCount() else 0)
        try {
            ServiceCompat.startForeground(
                this, FG_ID, notification,
                if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED else 0
            )
        } catch (e: Exception) {
            Log.e("AlarmService", "startForeground failed, using backup alarm", e)
            if (task != null) Notifications.notify(this, task.id.toInt(), Notifications.buildAlarm(this, task, true))
            stopSelf()
            return START_NOT_STICKY
        }

        if (task == null || task.done) {
            if (ringingTaskId < 0) stopSelf()
            return START_NOT_STICKY
        }

        if (queueing) { notifyQueueChanged(); return START_NOT_STICKY }
        ringingTaskId = task.id
        Notifications.cancel(this, task.id)
        startRinging()
        handler.removeCallbacks(timeout)
        handler.postDelayed(timeout, AlarmPrefs.ringMinutes(this) * 60_000L)
        return START_NOT_STICKY
    }

    private fun startRinging() {
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OfficeToDo:ringing")
                .apply { acquire(AlarmPrefs.ringMinutes(this@AlarmService) * 60_000L + 30_000) }
        }
        if (player != null || tone != null || vibrator != null) return
        val vibrateOnly = AlarmPrefs.vibrateOnly(this)

        val audio = getSystemService(AudioManager::class.java)
        // If the alarm volume is muted, raise it while ringing so the alarm is never silent.
        if (!vibrateOnly) try {
            if (audio.getStreamVolume(AudioManager.STREAM_ALARM) == 0) {
                restoreVolume = 0
                val max = audio.getStreamMaxVolume(AudioManager.STREAM_ALARM)
                raisedVolume = (max * 0.7).toInt().coerceAtLeast(1)
                audio.setStreamVolume(AudioManager.STREAM_ALARM, raisedVolume, 0)
            }
        } catch (_: Exception) { }

        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        if (!vibrateOnly) try {
            player = MediaPlayer().apply {
                setAudioAttributes(attrs)
                setDataSource(this@AlarmService, AlarmPrefs.sound(this@AlarmService) ?: Notifications.alarmSound()!!)
                isLooping = true
                prepare()
                start()
            }
        } catch (e: Exception) {
            // e.g. ringtone file not readable before first unlock – use a built-in tone.
            Log.w("AlarmService", "Alarm sound failed, using beep tone", e)
            player?.release(); player = null
            try {
                tone = ToneGenerator(AudioManager.STREAM_ALARM, 100)
                handler.post(beep)
            } catch (_: Exception) { }
        }

        try {
            vibrator = getSystemService(Vibrator::class.java)?.also {
                it.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 800, 600), 0), attrs)
            }
        } catch (_: Exception) { }
    }

    /** Alarm was not answered: leave a sticky reminder; important tasks ring again soon. */
    private fun handleUnanswered(task: Task) {
        val db = TaskDb.get(this)
        val updated = if (task.important) {
            db.save(task.copy(snoozeUntil = AlarmPrefs.nagAt(this), autoRepeat = true))
        } else task
        AlarmScheduler.schedule(this, updated)
        Notifications.showMissed(this, updated)
    }

    /** Nobody answered: the ringing task and every waiting one stay as reminders (and nag if important). */
    private fun onTimeout() {
        val db = TaskDb.get(this)
        val all = listOf(ringingTaskId) + queuedIds()
        synchronized(queue) { queue.clear() }
        all.forEach { id -> db.get(id)?.let { if (!it.done) handleUnanswered(it) } }
        ringingTaskId = -1
        notifyQueueChanged()
        stopSelf()
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        handler.removeCallbacksAndMessages(null)
        player?.run { try { stop() } catch (_: Exception) { }; release() }
        player = null
        tone?.release(); tone = null
        vibrator?.cancel()
        if (restoreVolume >= 0) {
            try {
                val audio = getSystemService(AudioManager::class.java)
                if (audio.getStreamVolume(AudioManager.STREAM_ALARM) == raisedVolume) {
                    audio.setStreamVolume(AudioManager.STREAM_ALARM, restoreVolume, 0)
                }
            } catch (_: Exception) { }
        }
        wakeLock?.let { if (it.isHeld) it.release() }
        ringingTaskId = -1
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
