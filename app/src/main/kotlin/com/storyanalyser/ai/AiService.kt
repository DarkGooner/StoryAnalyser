package com.storyanalyser.ai

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.storyanalyser.MainActivity
import com.storyanalyser.R
import com.storyanalyser.StoryApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Keeps the app alive while an AI answer (or a tree) is being written, so leaving the app or turning
 * the screen off doesn't stop it. Runs only while something is running; its notification shows
 * the progress and has a Stop button. When the answer is done and the app isn't on screen, a
 * "reply ready" notification opens the chat.
 */
class AiService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var watcher: Job? = null
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as StoryApp
        if (intent?.action == ACTION_STOP) {
            app.ai.stopAll()
            return START_NOT_STICKY
        }
        val started = runCatching {
            ServiceCompat.startForeground(
                this, ONGOING_ID, ongoing(app),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
            )
        }.isSuccess
        if (!started) { stopSelf(); return START_NOT_STICKY }
        if (wake == null) {
            wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "StoryAnalyser:ai").apply {
                setReferenceCounted(false); acquire(30 * 60_000L)
            }
        }
        if (watcher?.isActive != true) watcher = scope.launch {
            val nm = getSystemService(NotificationManager::class.java)
            var ticks = 0
            while (true) {
                delay(1000)
                if (app.ai.running.isEmpty()) break
                // reading a long story takes more than one lock's time
                if (++ticks % 600 == 0) runCatching { wake?.acquire(30 * 60_000L) }
                runCatching { nm.notify(ONGOING_ID, ongoing(app)) }
            }
            ServiceCompat.stopForeground(this@AiService, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    /** Android 15 ends this kind of service after 6 hours a day: stop tidily, everything read so far is saved. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        (application as StoryApp).ai.stopAll()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        runCatching { wake?.release() }
        wake = null
        super.onDestroy()
    }

    private fun ongoing(app: StoryApp): Notification {
        channels(this)
        val task = app.ai.running.values.firstOrNull()
        val more = app.ai.running.size - 1
        val text = buildString {
            append(task?.progress() ?: "Starting…")
            if (task != null) append(" · ").append(StoryReading.clock(System.currentTimeMillis() - task.startedAt))
            if (more > 0) append(" · $more more")
        }
        val stop = PendingIntent.getService(this, 1, Intent(this, AiService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL_RUNNING)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(task?.title ?: "AI is answering")
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setSilent(true)
            .setProgress(0, 0, true)
            .setContentIntent(openChat(this, task?.gameId))
            .addAction(0, "Stop", stop)
            .build()
    }

    companion object {
        private const val ACTION_STOP = "com.storyanalyser.ai.STOP"
        private const val CHANNEL_RUNNING = "ai_running"
        private const val CHANNEL_DONE = "ai_done"
        private const val ONGOING_ID = 52
        const val EXTRA_GAME = "open_ai_game"

        fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, AiService::class.java)) }
        }

        private fun channels(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val nm = context.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_RUNNING) == null)
                nm.createNotificationChannel(NotificationChannel(CHANNEL_RUNNING, "AI answering", NotificationManager.IMPORTANCE_LOW))
            if (nm.getNotificationChannel(CHANNEL_DONE) == null)
                nm.createNotificationChannel(NotificationChannel(CHANNEL_DONE, "AI replies", NotificationManager.IMPORTANCE_DEFAULT))
        }

        private fun openChat(context: Context, gameId: Long?): PendingIntent {
            val i = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            if (gameId != null) i.putExtra(EXTRA_GAME, gameId)
            return PendingIntent.getActivity(context, (gameId ?: 0L).toInt(), i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }

        /** "Reply ready" (or failed) when the app isn't on screen; tapping it opens the chat. */
        fun finished(context: Context, gameId: Long, title: String, text: String) {
            channels(context)
            val n = NotificationCompat.Builder(context, CHANNEL_DONE)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setContentIntent(openChat(context, gameId))
                .build()
            runCatching { context.getSystemService(NotificationManager::class.java).notify(DONE_ID_BASE + gameId.toInt(), n) }
        }

        fun clearFinished(context: Context, gameId: Long) {
            runCatching { context.getSystemService(NotificationManager::class.java).cancel(DONE_ID_BASE + gameId.toInt()) }
        }

        private const val DONE_ID_BASE = 6000
    }
}
