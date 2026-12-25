package com.storyanalyser.parser.api

import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Threads with a large stack for parsing and analysing game scripts. Android's default thread
 * stack is about 1 MB, and scripts from some games nest deeply enough (long elif chains compiled to
 * nested nodes, pickles, generated code) to overflow it in recursive readers. Idle threads go away
 * after a minute, so the reserved stack is only held while a scan runs.
 */
object DeepStack {
    const val STACK_BYTES = 64L shl 20

    private val n = AtomicInteger()

    val dispatcher: ExecutorCoroutineDispatcher = ThreadPoolExecutor(
        16, 16, 60, TimeUnit.SECONDS, LinkedBlockingQueue(),
    ) { r -> Thread(null, r, "deep-stack-${n.incrementAndGet()}", STACK_BYTES).apply { isDaemon = true } }
        .apply { allowCoreThreadTimeOut(true) }
        .asCoroutineDispatcher()
}
