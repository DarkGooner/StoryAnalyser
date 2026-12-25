package com.storyanalyser.ai

import com.storyanalyser.StoryApp
import com.storyanalyser.data.db.GameEntity
import com.storyanalyser.data.reading.ModelPool
import com.storyanalyser.data.reading.StoryNotes
import com.storyanalyser.data.reading.StoryReader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/** Reads stories with the AI in the background and keeps the character tree in step with the notes. */
class StoryReading(private val app: StoryApp) {
    /** Changes whenever some story's notes did, so open screens load them again. */
    val version = MutableStateFlow(0)
    /** Why the last reading of a game stopped, until it is started again. */
    val problems = ConcurrentHashMap<Long, String>()

    fun running(gameId: Long): AiTask? = app.ai.running[jobKey(gameId)]
    fun pool() = ModelPool.of(app.prefs.ai.value, app.prefs.readerModels.value)
    val ready: Boolean get() = app.prefs.ai.value.enabled && pool().readers.isNotEmpty()

    /** Starts reading, or goes on where it stopped. False when it is running already. */
    fun start(game: GameEntity): Boolean {
        problems.remove(game.id)
        // made anew after each wait, so keys and models added meanwhile are used
        fun reader() = StoryReader(app.db, app.irStore, pool(), app.prefs.ai.value.contextChars, app.prefs.readOneByOne.value)
        return app.ai.backgroundJob(jobKey(game.id), game.id, "Reading ${game.displayName}") { status ->
            try {
                var waits = 0
                while (true) {
                    try {
                        reader().run(game.id, status) { app.scanner.applyStoryNotes(game.id); version.value++ }
                        break
                    } catch (e: ModelPool.NoAnswer) {
                        // every free model is busy: what was read is saved; look again in a while
                        if (e.refused || waits++ >= MAX_WAITS) throw e
                        problems[game.id] = e.message.orEmpty(); version.value++
                        for (m in (if (waits <= 3) 1 else WAIT_MINUTES) downTo 1) { status((if (e.usedUp) "No key can be used now" else "Every model is busy") + " · trying again in $m min"); delay(60_000) }
                        problems.remove(game.id)
                    }
                }
                // with who is who at hand, the scenes are next (only when that section is on)
                app.adultReading.start(game)
                if (!app.inForeground) AiService.finished(app, game.id, "Story read · ${game.displayName}", "The summary and character tree are ready")
            } catch (e: CancellationException) { throw e } catch (e: Throwable) {
                problems[game.id] = e.message ?: e.javaClass.simpleName
                com.storyanalyser.core.io.Problems.report("AI", "Reading the story", com.storyanalyser.core.io.Problems.Kind.UNREAD, "Stopped", e, game = game.id)
                if (!app.inForeground) AiService.finished(app, game.id, "Reading stopped · ${game.displayName}", problems.getValue(game.id))
            } finally { version.value++ }
        } != null
    }

    fun stop(gameId: Long) = app.ai.stopBackground(jobKey(gameId))

    /** Throws the notes away, with the relationships found from them. The user's own stay. */
    suspend fun forget(gameId: Long) = withContext(Dispatchers.IO) {
        stop(gameId)
        app.irStore.writeStoryNotes(gameId, null)
        app.scanner.applyStoryNotes(gameId)
        version.value++
    }

    companion object {
        fun jobKey(gameId: Long) = -3_000_000L - gameId
        private const val WAIT_MINUTES = 5
        private const val MAX_WAITS = 24

        /** "4 min", "1 h 12 min", "35 s". */
        fun duration(ms: Long): String {
            val s = ms / 1000
            return when { s < 60 -> "$s s"; s < 3600 -> "${s / 60} min"; else -> "${s / 3600} h ${s % 3600 / 60} min" }
        }

        /** "3:07", "1:04:09": a running clock. */
        fun clock(ms: Long): String {
            val s = (ms / 1000).coerceAtLeast(0)
            return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
        }

        /** How much of the whole job is done, 0 to 1. Read side by side, settling the relationships takes about a third of the time. */
        fun fraction(n: StoryNotes): Float {
            val total = n.parts.size.coerceAtLeast(1)
            val reading = if (n.sideBySide) 0.65f else 0.9f
            return when (n.stage) {
                StoryNotes.Stage.READING -> reading * n.partsDone / total
                StoryNotes.Stage.CHECKING -> if (n.sideBySide) {
                    val pairs = n.parts.flatMap { it.ties }.map { setOf(it.a, it.b) }.distinct().size
                    val settled = if (n.joined) pairs else n.links.map { it.pair }.distinct().size + n.dropped.size
                    reading + 0.33f * (settled.toFloat() / pairs.coerceAtLeast(1)).coerceAtMost(1f)
                } else reading + 0.08f * n.links.count { it.checked.isNotEmpty() } / n.links.size.coerceAtLeast(1)
                else -> 0.98f
            }
        }

        /** Time left, from how long it took to get this far. Null while that says too little. */
        fun remaining(n: StoryNotes, elapsed: Long): Long? {
            val f = fraction(n)
            if (f >= 0.98f || (f < 0.08f && n.partsDone < 3)) return null
            return (elapsed / f * (1 - f)).toLong()
        }
    }
}
