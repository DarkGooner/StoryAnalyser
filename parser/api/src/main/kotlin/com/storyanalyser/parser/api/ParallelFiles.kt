package com.storyanalyser.parser.api

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

/**
 * Runs [work] over [items] with at most [ParseContext.parallelism] files in flight,
 * reporting throttled progress. A failure in one item is logged and never cancels the others;
 * cancellation of the calling coroutine stops all workers.
 *
 * @return number of items that threw.
 */
suspend fun <T> processFilesInParallel(
    items: List<T>,
    ctx: ParseContext,
    sizeOf: (T) -> Long,
    pathOf: (T) -> String,
    onError: suspend (T, Throwable) -> Unit = { _, _ -> },
    /** Something about a file that failed, for the log (its size and first bytes). */
    look: (T) -> String? = { null },
    work: suspend (T) -> Unit,
): Int = coroutineScope {
    val totalBytes = items.sumOf { sizeOf(it) }
    val filesDone = AtomicInteger()
    val bytesDone = AtomicLong()
    val failures = AtomicInteger()
    val lastReport = AtomicLong(0)
    val queue = Channel<T>(capacity = 64)

    ctx.reportProgress(ParseProgress(ParsePhase.PARSING, 0, items.size, 0, totalBytes))

    launch {
        for (item in items) queue.send(item)
        queue.close()
    }

    val workers = ctx.parallelism.coerceIn(1, 32)
    repeat(workers) {
        launch(DeepStack.dispatcher) {
            for (item in queue) {
                coroutineContext.ensureActive()
                try {
                    work(item)
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) { // includes OutOfMemoryError / StackOverflowError on hostile files
                    failures.incrementAndGet()
                    val more = if (t is OutOfMemoryError) null else runCatching { look(item) }.getOrNull()
                    ctx.logger.warn(pathOf(item), com.storyanalyser.core.io.Problems.describe(t) + (more?.let { "\n$it" } ?: ""), t)
                    runCatching { onError(item, t) }
                }
                val done = filesDone.incrementAndGet()
                val bytes = bytesDone.addAndGet(sizeOf(item))
                val now = System.currentTimeMillis()
                val prev = lastReport.get()
                if (done == items.size || (now - prev >= 100 && lastReport.compareAndSet(prev, now))) {
                    ctx.reportProgress(ParseProgress(ParsePhase.PARSING, done, items.size, bytes, totalBytes, pathOf(item)))
                }
            }
        }
    }
    // coroutineScope waits for all children before returning.
    failures
}.get()
