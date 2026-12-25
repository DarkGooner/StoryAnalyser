package com.storyanalyser.scan

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.storyanalyser.MainActivity
import com.storyanalyser.R
import com.storyanalyser.StoryApp
import com.storyanalyser.data.scan.GameSource
import com.storyanalyser.data.scan.ScanPhase
import com.storyanalyser.data.scan.ScanProgress
import com.storyanalyser.data.scan.UnsupportedGameException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable

/**
 * Runs a scan as a foreground job: survives leaving the app, shows progress in a notification
 * with a Cancel action, and reports progress/results through WorkManager so the UI can reattach.
 */
class ScanWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val app = context.applicationContext as StoryApp
    private val source = GameSource(
        params.inputData.getString(K_URI) ?: "",
        params.inputData.getString(K_KIND) ?: "tree",
        params.inputData.getString(K_NAME) ?: "Game",
    )
    private var lastPush = 0L
    private var lastPhase: ScanPhase? = null

    override suspend fun getForegroundInfo(): ForegroundInfo = foreground(null)

    override suspend fun doWork(): Result {
        runCatching { setForeground(foreground(null)) }
        return try {
            val out = app.scanner.scan(source) { p ->
                val now = System.currentTimeMillis()
                if (now - lastPush > 250 || p.phase != lastPhase) {
                    lastPush = now; lastPhase = p.phase
                    setProgressAsync(progressData(p))
                    runCatching { notifications().notify(NOTIFICATION_ID, build(p)) }
                }
            }
            app.repository.invalidate(out.gameId)
            app.problems.remove(com.storyanalyser.data.ProblemLog.APP) { it.area == "Import" && it.file == source.displayName }
            app.assets.forget(out.gameId)
            if (app.prefs.aiReadAuto.value && app.reading.ready && app.irStore.readStoryNotes(out.gameId) == null) {
                // a game that asks who people are to you: that is asked first, on opening it
                if (app.irStore.readSetup(out.gameId).seen || app.scanner.blanks(out.gameId).all { it.isName }) app.db.scanDao().game(out.gameId)?.let { app.reading.start(it) }
            }
            Result.success(workDataOf(K_GAME to out.gameId, K_STATUS to out.status, K_WARN to out.warnings.size, K_LINES to out.lineCount))
        } catch (e: CancellationException) {
            withContext(NonCancellable) { runCatching { app.scanner.markInterrupted(source.uri) } }
            throw e
        } catch (e: UnsupportedGameException) {
            failed("No game was found", e)
            Result.failure(workDataOf(K_ERROR to (e.message ?: "No game found"), K_STATUS to "NOT_A_GAME", K_STEP to (lastPhase?.ordinal ?: 0)))
        } catch (t: Throwable) {
            android.util.Log.e("ScanWorker", "scan failed", t)
            failed("The import stopped at ${lastPhase?.label ?: "the start"}", t)
            Result.failure(workDataOf(K_ERROR to describe(t), K_STATUS to "FAILED", K_STEP to (lastPhase?.ordinal ?: 0)))
        }
    }

    private fun failed(reason: String, t: Throwable) = com.storyanalyser.core.io.Problems.report("Import", source.displayName, com.storyanalyser.core.io.Problems.Kind.UNREAD, reason, t, if (t is UnsupportedGameException) null else t.stackTraceToString().lines().take(25).joinToString("\n"), com.storyanalyser.data.ProblemLog.APP)

    /** A readable error: the deepest cause's message (class names are obfuscated in release builds). */
    private fun describe(t: Throwable): String {
        var root = t
        while (root.cause != null && root.cause !== root) root = root.cause!!
        if (root is StackOverflowError) return "The game's scripts loop or nest too deeply to follow (${root.stackTrace.firstOrNull()?.let { "${it.className.substringAfterLast('.')}.${it.methodName}" } ?: "unknown"})"
        if (root is OutOfMemoryError) return "Ran out of memory while reading the game"
        val msg = root.message?.lineSequence()?.firstOrNull()?.take(200) ?: t.message?.take(200)
        return if (msg.isNullOrBlank()) "Unexpected error while reading the game" else msg
    }

    private fun notifications(): NotificationManager {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Game import", NotificationManager.IMPORTANCE_LOW))
        }
        return nm
    }

    private fun build(p: ScanProgress?): android.app.Notification {
        notifications()
        val open = PendingIntent.getActivity(
            applicationContext, 0, Intent(applicationContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val cancel = WorkManager.getInstance(applicationContext).createCancelPendingIntent(id)
        val determinate = p != null && p.phase == ScanPhase.PARSING && p.filesTotal > 0
        return NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Importing ${source.displayName}")
            .setContentText(p?.let { phaseText(it) } ?: "Starting…")
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setContentIntent(open)
            .setProgress(100, ((p?.fraction ?: 0f) * 100).toInt(), !determinate)
            .addAction(0, "Cancel", cancel)
            .build()
    }

    private fun foreground(p: ScanProgress?): ForegroundInfo =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ForegroundInfo(NOTIFICATION_ID, build(p), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(NOTIFICATION_ID, build(p))

    companion object {
        const val WORK = "scan"
        private const val CHANNEL = "scan"
        private const val NOTIFICATION_ID = 41
        const val K_URI = "uri"; const val K_KIND = "kind"; const val K_NAME = "name"
        const val K_PHASE = "phase"; const val K_ENGINE = "engine"; const val K_DONE = "done"; const val K_TOTAL = "total"
        const val K_FRACTION = "fraction"; const val K_ETA = "eta"; const val K_PATH = "path"
        const val K_GAME = "game"; const val K_STATUS = "status"; const val K_WARN = "warn"; const val K_LINES = "lines"
        const val K_ERROR = "error"; const val K_STEP = "step"

        fun phaseText(p: ScanProgress): String = when (p.phase) {
            ScanPhase.PARSING -> "${p.filesDone} / ${p.filesTotal} files · ${(p.fraction * 100).toInt()}%"
            else -> p.phase.label
        }

        fun progressData(p: ScanProgress): Data = workDataOf(
            K_PHASE to p.phase.ordinal, K_ENGINE to p.engine, K_DONE to p.filesDone, K_TOTAL to p.filesTotal,
            K_FRACTION to p.fraction, K_ETA to (p.etaMillis ?: -1L), K_PATH to p.currentPath,
        )

        fun progressOf(d: Data): ScanProgress? {
            if (!d.keyValueMap.containsKey(K_PHASE)) return null
            return ScanProgress(
                ScanPhase.entries[d.getInt(K_PHASE, 0)], d.getString(K_ENGINE), d.getInt(K_DONE, 0), d.getInt(K_TOTAL, 0),
                d.getFloat(K_FRACTION, 0f), d.getLong(K_ETA, -1L).takeIf { it >= 0 }, d.getString(K_PATH),
            )
        }
    }
}

/** UI view of the current/last import. */
data class ScanUiState(
    val source: GameSource,
    val running: Boolean,
    val progress: ScanProgress? = null,
    /** Set when the import finished with a usable game. */
    val gameId: Long? = null,
    /** OK, PARTIAL, NO_DIALOGUE, ENCRYPTED, NOT_A_GAME, FAILED */
    val status: String? = null,
    val error: String? = null,
    val failedStep: Int = 0,
    val workId: java.util.UUID,
)

class ScanManager(private val app: StoryApp) {
    private val wm get() = WorkManager.getInstance(app)
    private val dismissed = java.util.Collections.synchronizedSet(HashSet<java.util.UUID>())
    private val dismissTick = kotlinx.coroutines.flow.MutableStateFlow(0)

    val state: StateFlow<ScanUiState?> = kotlinx.coroutines.flow.combine(
        wm.getWorkInfosForUniqueWorkFlow(ScanWorker.WORK), dismissTick,
    ) { infos, _ ->
        val w = infos.lastOrNull() ?: return@combine null
        if (w.id in dismissed) return@combine null
        val src = GameSource(
            w.progress.getString(ScanWorker.K_URI) ?: tags(w, "uri:") ?: "",
            tags(w, "kind:") ?: "tree",
            tags(w, "name:") ?: "Game",
        )
        when (w.state) {
            WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING, WorkInfo.State.BLOCKED ->
                ScanUiState(src, running = true, progress = ScanWorker.progressOf(w.progress), workId = w.id)
            WorkInfo.State.SUCCEEDED -> ScanUiState(
                src, running = false, gameId = w.outputData.getLong(ScanWorker.K_GAME, -1).takeIf { it > 0 },
                status = w.outputData.getString(ScanWorker.K_STATUS), workId = w.id,
            )
            WorkInfo.State.FAILED -> ScanUiState(
                src, running = false, status = w.outputData.getString(ScanWorker.K_STATUS),
                error = w.outputData.getString(ScanWorker.K_ERROR), failedStep = w.outputData.getInt(ScanWorker.K_STEP, 0), workId = w.id,
            )
            WorkInfo.State.CANCELLED -> null
        }
    }.stateIn(app.appScope, SharingStarted.Eagerly, null)

    private fun tags(w: WorkInfo, prefix: String) = w.tags.firstOrNull { it.startsWith(prefix) }?.removePrefix(prefix)

    fun start(source: GameSource) {
        if (state.value?.running == true) return
        val req = OneTimeWorkRequestBuilder<ScanWorker>()
            .setInputData(workDataOf(ScanWorker.K_URI to source.uri, ScanWorker.K_KIND to source.kind, ScanWorker.K_NAME to source.displayName))
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .addTag("uri:${source.uri}").addTag("kind:${source.kind}").addTag("name:${source.displayName}")
            .build()
        wm.enqueueUniqueWork(ScanWorker.WORK, ExistingWorkPolicy.REPLACE, req)
    }

    fun cancel() { wm.cancelUniqueWork(ScanWorker.WORK) }

    /** Hides a finished/failed result from the UI. */
    fun dismiss() {
        state.value?.let { if (!it.running) { dismissed += it.workId; dismissTick.value++ } }
    }
}
