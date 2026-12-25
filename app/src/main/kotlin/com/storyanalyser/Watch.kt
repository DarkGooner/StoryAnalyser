package com.storyanalyser

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import coil3.EventListener
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import com.storyanalyser.core.io.Problems
import com.storyanalyser.data.scan.GameScanner
import com.storyanalyser.image.GameImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.Collections

/** Keeps the problem log for failures that no part of the app can report itself. */
class Watch(private val app: StoryApp) {
    /** Everything reported from here on goes into the log, a crash included. */
    fun start() {
        Problems.listener = { r -> app.problems.add(r) }
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                Problems.report("Crash", "thread ${t.name}", Problems.Kind.UNREAD, "The app closed unexpectedly", e, e.stackTraceToString().lines().take(30).joinToString("\n"), com.storyanalyser.data.ProblemLog.APP)
                app.problems.flush()
            }
            before?.uncaughtException(t, e)
        }
    }

    /** Notes where the app was when the screen stopped answering for [FROZEN] ms, before Android closes it. */
    fun freezes() {
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        Thread({
            while (true) {
                if (!app.inForeground) { Thread.sleep(5000); continue }
                val done = java.util.concurrent.atomic.AtomicBoolean()
                val asked = android.os.SystemClock.uptimeMillis()
                main.post { done.set(true) }
                var told = false
                do {
                    Thread.sleep(1000)
                    val waited = android.os.SystemClock.uptimeMillis() - asked
                    if (!done.get() && !told && waited >= FROZEN && app.inForeground) {
                        told = true
                        val at = android.os.Looper.getMainLooper().thread.stackTrace
                        Problems.report("Freeze", null, Problems.Kind.PARTLY, "The screen stopped answering", detail = at.take(25).joinToString("\n") { "at $it" }, game = com.storyanalyser.data.ProblemLog.APP)
                    }
                } while (!done.get())
            }
        }, "freezes").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }

    /** Why Android ended the app earlier: too little memory, not answering, a crash in native code. */
    fun lastExits() {
        if (Build.VERSION.SDK_INT < 30) return
        val sp = app.getSharedPreferences("log", Context.MODE_PRIVATE)
        val seen = sp.getLong("exits", 0L)
        val all = app.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 10)
        for (x in all) {
            if (x.timestamp <= seen) continue
            val why = when (x.reason) {
                ApplicationExitInfo.REASON_LOW_MEMORY -> "Android closed the app because the phone ran out of memory"
                ApplicationExitInfo.REASON_ANR -> "The app stopped answering and was closed"
                ApplicationExitInfo.REASON_CRASH_NATIVE -> "The app closed unexpectedly (in native code)"
                ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "Android closed the app for using too much power or processor time"
                else -> null
            } ?: continue
            // out of sight, being closed for memory is normal
            val shown = x.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE
            val main = if (x.reason == ApplicationExitInfo.REASON_ANR) runCatching { x.traceInputStream?.bufferedReader()?.use { r -> r.lineSequence().dropWhile { !it.startsWith("\"main\"") }.take(30).joinToString("\n") } }.getOrNull() else null
            Problems.report("Crash", null, if (shown) Problems.Kind.UNREAD else Problems.Kind.NOTE, why, detail = listOfNotNull("${java.util.Date(x.timestamp)}, using ${x.pss / 1024} MB, ${if (shown) "in use" else "in the background"}", x.description, main).joinToString("\n"), game = com.storyanalyser.data.ProblemLog.APP)
        }
        all.maxOfOrNull { it.timestamp }?.let { sp.edit().putLong("exits", maxOf(it, seen)).apply() }
    }

    private companion object { const val FROZEN = 4000L }

    private val told = Collections.synchronizedSet(HashSet<String>())

    /** Pictures of a game that can't be shown. */
    val pictures = object : EventListener() {
        override fun onError(request: ImageRequest, result: ErrorResult) {
            val g = request.data as? GameImage ?: return
            if (!told.add("${g.gameId}/${g.path}")) return
            app.appScope.launch(Dispatchers.IO) {
                val a = runCatching { app.repository.asset(g.gameId, g.path) }.getOrNull()
                val look = if (a == null) "It isn't in the list of the game's files" else runCatching { Problems.look(a.size) { runBlockingOpen(g) } }.getOrDefault("") + "\nstored in ${a.fsPath}" + (if (a.sliceOffset >= 0) " at ${a.sliceOffset}" else "") + (a.decoder?.let { ", decoder $it" } ?: "")
                Problems.report("Picture", g.path, Problems.Kind.UNREAD, "Can't be shown", result.throwable, look, g.gameId)
            }
        }
    }
    private fun runBlockingOpen(g: GameImage) = kotlinx.coroutines.runBlocking { app.assets.open(g.gameId, g.path) } ?: throw java.io.IOException("not found in the game's files")

    /** What is known about the app, the phone and the game: goes on top of the log that is sent. */
    suspend fun facts(gameId: Long?): List<String> = kotlinx.coroutines.withContext(Dispatchers.IO) {
        val p = runCatching { app.packageManager.getPackageInfo(app.packageName, 0) }.getOrNull()
        val mem = ActivityManager.MemoryInfo().also { app.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        val out = arrayListOf(
            "Story Analyser log · ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.ROOT).format(java.util.Date())}",
            "App ${p?.versionName} (${@Suppress("DEPRECATION") p?.versionCode}), analysis ${GameScanner.ANALYSIS_VERSION}",
            "Phone ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (${Build.VERSION.SDK_INT}), ${mem.totalMem shr 20} MB memory, app limit ${Runtime.getRuntime().maxMemory() shr 20} MB, ${app.filesDir.usableSpace shr 20} MB free",
        )
        gameId?.let { app.db.scanDao().game(it) }?.let { g ->
            out += "Game \"${g.displayName}\", ${g.engine}, opened as ${when (g.sourceKind) { "tree" -> "a folder"; "document" -> "a file"; else -> "a path" }}"
            out += "Status ${g.scanStatus}: ${g.fileCount} script files (${g.failedCount} failed), ${g.lineCount} lines, ${g.characterCount} characters, analysed by version ${g.analysisVersion}"
            val lang = app.prefs.renpyLanguage.value
            if (g.engine == "RENPY" && lang.isNotEmpty()) out += "Translation wanted: $lang"
        }
        out
    }
}
