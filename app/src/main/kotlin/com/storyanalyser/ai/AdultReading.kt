package com.storyanalyser.ai

import com.storyanalyser.StoryApp
import com.storyanalyser.data.db.GameEntity
import com.storyanalyser.data.reading.AdultNotes
import com.storyanalyser.data.reading.AdultReader
import com.storyanalyser.data.reading.ModelPool
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.concurrent.ConcurrentHashMap

/** Finds the adult scenes of a story with the AI, in the background. Only for people who turned the section on. */
class AdultReading(private val app: StoryApp) {
    val version = MutableStateFlow(0)
    val problems = ConcurrentHashMap<Long, String>()

    fun running(gameId: Long): AiTask? = app.ai.running[jobKey(gameId)]

    fun start(game: GameEntity): Boolean {
        if (!app.prefs.adult.value || !app.reading.ready) return false
        problems.remove(game.id)
        fun reader() = AdultReader(app.db, app.irStore, app.reading.pool(), app.prefs.ai.value.contextChars)
        return app.ai.backgroundJob(jobKey(game.id), game.id, "Finding adult scenes in ${game.displayName}") { status ->
            try {
                var waits = 0
                while (true) {
                    try { reader().run(game.id, status) { version.value++ }; break } catch (e: ModelPool.NoAnswer) {
                        if (e.refused || waits++ >= MAX_WAITS) throw e
                        problems[game.id] = e.message.orEmpty(); version.value++
                        for (m in (if (waits <= 3) 1 else 5) downTo 1) { status((if (e.usedUp) "No key can be used now" else "Every model is busy") + " · trying again in $m min"); delay(60_000) }
                        problems.remove(game.id)
                    }
                }
                if (!app.inForeground) AiService.finished(app, game.id, "Scenes found · ${game.displayName}", "The list is ready")
            } catch (e: CancellationException) { throw e } catch (e: Throwable) {
                problems[game.id] = e.message ?: e.javaClass.simpleName
                com.storyanalyser.core.io.Problems.report("AI", "Reading for scenes", com.storyanalyser.core.io.Problems.Kind.UNREAD, "Stopped", e, game = game.id)
                if (!app.inForeground) AiService.finished(app, game.id, "Stopped · ${game.displayName}", problems.getValue(game.id))
            } finally { version.value++ }
        } != null
    }

    fun stop(gameId: Long) = app.ai.stopBackground(jobKey(gameId))

    /** Throws what was found away. Scenes the user marked or removed stay so. */
    fun forget(gameId: Long) { stop(gameId); app.irStore.writeAdultNotes(gameId, null); version.value++ }

    companion object {
        fun jobKey(gameId: Long) = -4_000_000L - gameId
        private const val MAX_WAITS = 24

        fun fraction(n: AdultNotes): Float = when (n.stage) {
            AdultNotes.Stage.READING -> 0.7f * n.partsDone / n.parts.size.coerceAtLeast(1)
            AdultNotes.Stage.CHECKING -> 0.7f + 0.28f * n.settled.size.coerceAtMost(n.found.size) / n.found.size.coerceAtLeast(1)
            AdultNotes.Stage.DONE -> 1f
        }
    }
}
