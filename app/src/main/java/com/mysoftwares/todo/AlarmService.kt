package com.mysoftwares.todo

import android.app.Service
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.ToneGenerator
import android.provider.Settings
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
        private const val FG_ID = NotificationIds.ALARM_FOREGROUND

        @Volatile var ringingTaskId: Long = -1
            private set

        /** Applies the app's alarm volume to the sound that is playing now (the overlay's slider). */
        fun applyVolume() { instance?.let { s -> s.handler.post { s.applyRingVolume() } } }

        /**
         * Tasks that came due while another one is ringing. They are not rung one after the other
         * with their own sound: there is one ringing session, and the next task is shown as soon as
         * the current one is handled (Done / Snooze).
         */
        private val queue = AlarmQueue()
        @Volatile private var instance: AlarmService? = null
        /** The alarm screen listens here to refresh its "+N more due now" chip. */
        @Volatile var onQueueChanged: (() -> Unit)? = null

        fun queuedIds(): List<Long> = queue.toList()
        fun queuedCount(): Int = queue.size()

        private fun isDueNow(t: Task?, now: Long) = t != null && !t.done && t.alarmAt <= now + 60_000

        /** Tasks whose ringing was just requested, until the service has started. */
        private val starting = java.util.concurrent.ConcurrentHashMap<Long, Long>()
        fun markStarting(id: Long) { starting[id] = System.currentTimeMillis() }

        /** True while this task rings, waits in the ringing session, or is about to ring. */
        fun isActive(id: Long): Boolean = ringingTaskId == id || id in queue.toList() ||
            (starting[id]?.let { System.currentTimeMillis() - it < 30_000L } ?: false)

        /**
         * A task was handled (done, snoozed, deleted…). If it was the ringing one, the next queued task
         * takes over at once (the sound keeps playing); if nothing is queued the ringing stops.
         * Runs on the main thread like every other change of the session, so no alarm can slip in between and get lost.
         */
        fun stopIfRinging(context: Context, id: Long) {
            starting.remove(id)
            val s = instance
            if (s == null) { queue.remove(id); return }
            s.handler.post { s.finishTask(id) }
        }

        /** The user went into the app from this task's alarm screen: it is not put back on top of the app. */
        @Volatile private var leftFor = -1L
        fun userOpenedApp(id: Long) {
            leftFor = id
            instance?.let { s -> s.handler.post { s.popUpButtons(id) } }
        }

        private fun notifyQueueChanged() {
            val cb = onQueueChanged ?: return
            Handler(Looper.getMainLooper()).post { cb() }
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var lastStartId = 0
    /** No alarm screen could be drawn (phone locked or screen off): draw it once the phone is unlocked. */
    private var needScreen = false
    /** When each waiting task joined, so one that joined just before the end still gets its own ringing time. */
    private val joinedAt = HashMap<Long, Long>()

    private fun phoneInUse(): Boolean = !getSystemService(KeyguardManager::class.java).isKeyguardLocked &&
        getSystemService(PowerManager::class.java).isInteractive

    /** Unlocked while it rings: the alarm must have a screen with buttons, not only a sound. */
    private fun showScreenAfterUnlock(id: Long) {
        if (leftFor == id || AlarmOverlay.isShowing() || AlarmActivity.visibleFor >= 0) return
        if (!phoneInUse()) needScreen = true
        else if (needScreen) { needScreen = false; openAlarmScreen(id) }
    }

    private fun finishTask(id: Long) {
        val changed = queue.remove(id)
        if (ringingTaskId != id) { if (changed) notifyQueueChanged(); return }
        if (poppedUp == id) { Notifications.cancel(this, id); poppedUp = -1L }
        val db = TaskDb.get(this)
        val now = System.currentTimeMillis()
        val next = queue.popNext(rank = { q -> db.get(q)?.let { Spacing.urgency(it.important, it.priority.ordinal) } ?: 0 }) {
            isDueNow(db.get(it), now) || AlarmPrefs.stepDue(this, it) >= 0
        }
        ringingTaskId = next
        // Does not stop when another alarm is already on its way to this service.
        if (next >= 0) showCurrent() else stopSelfResult(lastStartId)
        notifyQueueChanged()
    }
    private var player: MediaPlayer? = null
    private var tone: ToneGenerator? = null
    private var vibrator: Vibrator? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var restoreVolume: Int = -1
    /** The volume we set; only restore if the user has not changed it while ringing. */
    private var raisedVolume: Int = -1

    private val timeout = Runnable { onTimeout() }

    /** When this ringing session (or the current queued task) began; the watchdog uses it as a hard limit. */
    private var ringStartedAt = 0L

    /**
     * Safety net, every 2 seconds: the ringing stops by itself if the task is gone, done, moved to later, paused,
     * or if it has rung longer than the ring time (plus a minute). So an alarm can never ring on and on, whatever
     * screen changed the task or whichever message got lost.
     */
    private val watch = object : Runnable {
        override fun run() {
            val id = ringingTaskId
            if (id < 0) return
            val now = System.currentTimeMillis()
            if (now - ringStartedAt > AlarmPrefs.ringMinutes(this@AlarmService) * 60_000L + 60_000L) { onTimeout(); return }
            val t = TaskDb.get(this@AlarmService).get(id)
            if (!isDueNow(t, now) && AlarmPrefs.stepDue(this@AlarmService, id) < 0) stopIfRinging(this@AlarmService, id)
            else showScreenAfterUnlock(id)
            handler.postDelayed(this, 2_000)
        }
    }
    private fun startWatch() { ringStartedAt = System.currentTimeMillis(); handler.removeCallbacks(watch); handler.postDelayed(watch, 2_000) }
    private val beep = object : Runnable {
        override fun run() {
            tone?.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 1000)
            handler.postDelayed(this, 1500)
        }
    }

    /** Louder every second: from 15 % to 100 % in 30 seconds. */
    private var riseStep = 0
    private val rise = object : Runnable {
        override fun run() {
            riseStep++
            val top = AlarmPrefs.ringVolume(this@AlarmService) / 100f
            val v = ((0.15f + 0.85f * riseStep / 30f) * top).coerceAtMost(top)
            runCatching { player?.setVolume(v, v) }
            if (v < top) handler.postDelayed(this, 1000)
        }
    }
    private fun applyRingVolume() {
        handler.removeCallbacks(rise)
        val top = AlarmPrefs.ringVolume(this) / 100f
        runCatching { player?.setVolume(top, top) }
    }
    private fun startRise() { riseStep = 0; handler.removeCallbacks(rise); handler.postDelayed(rise, 1000) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    /**
     * True when the full-screen alarm is (or is about to be) drawn on top of the phone in use. The notification is then
     * kept quiet so there is no second pop-up banner over the alarm screen.
     */
    private fun screenWillShow(): Boolean {
        if (AlarmActivity.visibleFor >= 0 || AlarmOverlay.isShowing()) return true
        if (!Settings.canDrawOverlays(this)) return false
        return phoneInUse()
    }

    /**
     * The alarm screen was left for the app: a second notification with Done / Snooze pops up on the reminder channel.
     * Some phones (ColorOS) never show the ringing service's own notification, but they do show this channel.
     */
    private fun popUpButtons(id: Long) {
        if (ringingTaskId != id) return
        val t = TaskDb.get(this).get(id) ?: return
        Notifications.notify(this, t.id.toInt(), Notifications.buildAlarm(this, t, fallback = false, more = queuedCount(), reminder = true))
        poppedUp = id
    }

    /** The task whose second notification is out; it goes when that task stops ringing here. */
    private var poppedUp = -1L

    /** Foreground notification for the task that rings now, with "+N more due" when others wait. */
    fun showCurrent() {
        handler.post {
            val t = TaskDb.get(this).get(ringingTaskId) ?: return@post
            leftFor = -1L
            val up = openAlarmScreen(t.id)
            // Quiet only when the alarm screen really is up; otherwise the notification must pop up with its buttons.
            Notifications.notify(this, FG_ID, Notifications.buildAlarm(this, t, fallback = false, more = queuedCount(), quiet = up))
            Notifications.cancel(this, t.id)
            startRinging() // keeps the sound that is playing; renews the wake lock
            handler.removeCallbacks(timeout)
            handler.postDelayed(timeout, AlarmPrefs.ringMinutes(this) * 60_000L)
            startWatch()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        val id = intent?.getLongExtra(AlarmScheduler.EXTRA_TASK_ID, -1) ?: -1
        val task = if (id >= 0) TaskDb.get(this).get(id) else null

        // Another task is already ringing: this one waits in the queue (one session, no second sound).
        val ringing = if (ringingTaskId >= 0 && ringingTaskId != id) TaskDb.get(this).get(ringingTaskId) else null
        val queueing = ringing != null && !ringing.done && task != null && !task.done
        if (queueing && queue.add(task!!.id)) joinedAt[task.id] = System.currentTimeMillis()

        // Must call startForeground() promptly after startForegroundService().
        val shown = if (queueing) ringing!! else task ?: Task(title = getString(R.string.n_reminder_fallback), startAt = 0, dueAt = System.currentTimeMillis())
        val notification = Notifications.buildAlarm(this, shown, fallback = false, more = if (queueing) queuedCount() else 0, quiet = screenWillShow())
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
            if (ringingTaskId < 0) stopSelfResult(startId)
            return START_NOT_STICKY
        }

        starting.remove(id)
        if (queueing) { notifyQueueChanged(); return START_NOT_STICKY }
        ringingTaskId = task.id
        leftFor = -1L
        Notifications.cancel(this, task.id)
        startRinging()
        if (!openAlarmScreen(task.id) && screenWillShow()) {
            // The alarm screen could not be drawn although it should have been: bring the loud notification back,
            // so the alarm is always reachable (pop-up with Done / Snooze buttons).
            Notifications.notify(this, FG_ID, Notifications.buildAlarm(this, task, fallback = false, more = queuedCount(), quiet = false))
        }
        handler.removeCallbacks(timeout)
        handler.postDelayed(timeout, AlarmPrefs.ringMinutes(this) * 60_000L)
        startWatch()
        return START_NOT_STICKY
    }

    /**
     * Phone in use (unlocked, screen on): the full-screen alarm is drawn as an overlay window, which works on every
     * phone that allows "Display over other apps". On the lock screen the notification's full-screen intent is used.
     */
    private fun openAlarmScreen(id: Long): Boolean {
        if (!Settings.canDrawOverlays(this)) { AlarmOverlay.note(this, "skipped: Display over other apps is off"); return false }
        if (!phoneInUse()) { needScreen = true; AlarmOverlay.note(this, "skipped: phone locked or screen off (lock-screen alarm used)"); return false }
        if (AlarmActivity.visibleFor == id) { AlarmOverlay.note(this, "skipped: alarm screen already open"); return true }
        try { AlarmOverlay.show(this, id) } catch (e: Exception) {
            Log.w("AlarmService", "alarm overlay failed", e)
            AlarmOverlay.note(this, "failed: ${e.javaClass.simpleName} ${e.message}")
        }
        return AlarmOverlay.isShowing() || AlarmActivity.visibleFor == id
    }

    /** Plays [uri] over and over, or null when this phone cannot read it. */
    private fun play(uri: android.net.Uri, attrs: AudioAttributes): MediaPlayer? {
        val p = MediaPlayer()
        return try {
            p.setAudioAttributes(attrs)
            p.setDataSource(this, uri)
            p.isLooping = true
            p.prepare()
            val top = AlarmPrefs.ringVolume(this) / 100f
            if (AlarmPrefs.riseVolume(this)) p.setVolume(0.15f * top, 0.15f * top) else p.setVolume(top, top)
            p.start()
            p
        } catch (e: Exception) {
            Log.w("AlarmService", "Alarm sound failed: $uri", e)
            p.release()
            null
        }
    }

    private fun startRinging() {
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OfficeToDo:ringing")
                .apply { setReferenceCounted(false) }
        }
        wakeLock?.acquire(AlarmPrefs.ringMinutes(this) * 60_000L + 90_000) // renewed for every task of the session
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
        if (!vibrateOnly) {
            val high = TaskDb.get(this).get(ringingTaskId)?.priority == Priority.HIGH
            // The chosen sound may be gone (file deleted, settings restored on another phone): then the phone's own alarm sound.
            for (uri in listOfNotNull(if (high) AlarmPrefs.soundHigh(this) else null, AlarmPrefs.sound(this), Notifications.alarmSound()).distinct()) {
                player = play(uri, attrs)
                if (player != null) break
            }
            if (player != null) { if (AlarmPrefs.riseVolume(this)) startRise() }
            else try { // nothing readable, e.g. before the first unlock: a built-in tone
                tone = ToneGenerator(AudioManager.STREAM_ALARM, AlarmPrefs.ringVolume(this))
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
        val i = AlarmPrefs.stepDue(this, task.id)
        if (i >= 0) {
            // Only a step rang: that step comes back. The task's own alarm stays at its own time.
            AlarmPrefs.clearStepDue(this, task.id)
            val at = AlarmPrefs.nagAt(this, task.id)
            val again = task.important && task.checklist.getOrNull(i)?.done == false
            val saved = if (again) db.save(task.copy(checklist = task.checklist.mapIndexed { k, c -> if (k == i) c.movedTo(at) else c })) else task
            AlarmScheduler.schedule(this, saved)
            Notifications.showMissed(this, saved, if (again) at else 0)
            return
        }
        val updated = if (task.important) {
            db.save(task.copy(snoozeUntil = AlarmPrefs.nagAt(this, task.id), autoRepeat = true))
        } else task
        AlarmScheduler.schedule(this, updated)
        Notifications.showMissed(this, updated, updated.snoozeUntil.takeIf { updated.important } ?: 0)
    }

    /** Nobody answered: the ringing task and every waiting one stay as reminders (and nag if important). */
    private fun onTimeout() {
        val db = TaskDb.get(this)
        val now = System.currentTimeMillis()
        // A task that joined in the last minute was hardly heard: it rings on for its own time.
        val (late, waited) = queuedIds().partition { now - (joinedAt[it] ?: 0L) < 60_000L }
        val ended = listOf(ringingTaskId) + waited
        waited.forEach { queue.remove(it) }
        ended.forEach { id -> joinedAt.remove(id); db.get(id)?.let { if (!it.done) handleUnanswered(it) } }
        val next = if (late.isEmpty()) -1 else queue.popNext { isDueNow(db.get(it), now) || AlarmPrefs.stepDue(this, it) >= 0 }
        ringingTaskId = next
        if (next >= 0) showCurrent()
        else { handler.removeCallbacks(watch); stopSelfResult(lastStartId) } // not if a new alarm is already on its way
        notifyQueueChanged()
    }

    override fun onDestroy() {
        AlarmOverlay.dismiss(this)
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
        // Tasks still waiting in the session (the phone stopped the service) ring in a new one instead of being lost.
        val db = TaskDb.get(this)
        val now = System.currentTimeMillis()
        val left = queue.toList()
        queue.clear()
        left.mapNotNull { db.get(it) }.filter { isDueNow(it, now) || AlarmPrefs.stepDue(this, it.id) >= 0 }
            .forEach { AlarmReceiver.ring(applicationContext, it) }
        super.onDestroy()
    }
}
