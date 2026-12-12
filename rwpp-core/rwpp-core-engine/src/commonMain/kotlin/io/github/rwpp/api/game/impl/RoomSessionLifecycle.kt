/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.game.impl

import io.github.rwpp.api.coroutines.GameMainDispatcher
import io.github.rwpp.api.coroutines.GameScope
import io.github.rwpp.api.logging.logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Serializes room and match lifecycle transitions in strict FIFO submission order via a single
 * sequential actor coroutine.
 *
 * Every transition registers its monotonic token and enqueues into an unbounded FIFO channel
 * synchronously under [submissionLock]. Because one actor drains entries strictly one at a time,
 * per-entry cancellation or failure can never break FIFO ordering or allow two transitions to
 * overlap.
 */
internal class RoomSessionCoordinator(
    private val scope: CoroutineScope = GameScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val mainDispatcher: CoroutineDispatcher = GameMainDispatcher,
) {
    private class QueuedTransition(
        val token: Long,
        val completion: CompletableDeferred<Unit>,
        val action: suspend TransitionScope.(token: Long, isCurrent: () -> Boolean) -> Unit,
    )

    private val generation = AtomicLong(0L)
    private val submissionLock = Any()
    private val queue = Channel<QueuedTransition>(Channel.UNLIMITED)
    private val actorJob: Job

    init {
        val transitionScope = TransitionScope(ioDispatcher, mainDispatcher)
        actorJob = scope.launch(ioDispatcher) {
            for (entry in queue) {
                try {
                    entry.action(transitionScope, entry.token) { isCurrent(entry.token) }
                } catch (cancelled: CancellationException) {
                    if (!scope.isActive) throw cancelled
                    // Per-entry cancellation must not kill the sequential actor.
                } catch (failure: Throwable) {
                    logger().warn("Room lifecycle transition failed", failure)
                } finally {
                    entry.completion.complete(Unit)
                }
            }
        }
    }

    val currentSessionId: Long get() = generation.get()

    fun beginSession(): Long = synchronized(submissionLock) {
        generation.incrementAndGet()
    }

    /**
     * Advances [generation] atomically ONLY if [expectedToken] is still the latest submitted token.
     * Returns true if [expectedToken] was cancelled, or false if a newer transition already superseded it.
     */
    fun cancelIfCurrent(expectedToken: Long): Boolean = synchronized(submissionLock) {
        if (generation.get() != expectedToken) return false
        generation.incrementAndGet()
        true
    }

    fun isCurrent(token: Long): Boolean = generation.get() == token

    fun submitTransition(
        onSubmitted: (Long) -> Unit = {},
        block: suspend TransitionScope.(token: Long, isCurrent: () -> Boolean) -> Unit,
    ): Pair<Long, Job> {
        val token: Long
        val completion = CompletableDeferred<Unit>()
        synchronized(submissionLock) {
            token = generation.incrementAndGet()
            onSubmitted(token)
            val sent = queue.trySend(QueuedTransition(token, completion, block))
            check(sent.isSuccess) { "RoomSessionCoordinator queue rejected transition" }
        }
        return token to completion
    }

    /**
     * Enqueues a session-scoped command onto the same FIFO actor WITHOUT advancing [generation].
     * Stale callbacks can thus be rejected safely without cancelling or invalidating a newer session.
     */
    fun submitScopedAction(
        block: suspend TransitionScope.() -> Unit,
    ): Job {
        val completion = CompletableDeferred<Unit>()
        synchronized(submissionLock) {
            val observedToken = generation.get()
            val sent = queue.trySend(
                QueuedTransition(observedToken, completion) { _, _ -> block() }
            )
            check(sent.isSuccess) { "RoomSessionCoordinator queue rejected scoped action" }
        }
        return completion
    }

    suspend fun <T> runOrdered(
        block: suspend TransitionScope.(token: Long, isCurrent: () -> Boolean) -> T,
    ): T {
        val token: Long
        val started = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Unit>()
        val callerCancelledBeforeStart = AtomicBoolean(false)
        synchronized(submissionLock) {
            token = generation.incrementAndGet()
            val sent = queue.trySend(
                QueuedTransition(token, CompletableDeferred()) { _, _ ->
                    if (callerCancelledBeforeStart.get()) return@QueuedTransition
                    started.complete(Unit)
                    withContext(NonCancellable) { finished.await() }
                }
            )
            check(sent.isSuccess) { "RoomSessionCoordinator queue rejected ordered transition" }
        }
        try {
            started.await()
        } catch (cancelled: CancellationException) {
            callerCancelledBeforeStart.set(true)
            finished.complete(Unit)
            throw cancelled
        }
        return try {
            TransitionScope(ioDispatcher, mainDispatcher).block(token) { isCurrent(token) }
        } finally {
            finished.complete(Unit)
        }
    }

    internal class TransitionScope(
        val ioDispatcher: CoroutineDispatcher,
        val mainDispatcher: CoroutineDispatcher,
    ) {
        suspend fun <T> onIo(block: suspend () -> T): T = withContext(ioDispatcher) { block() }
        suspend fun <T> onMain(block: suspend () -> T): T = withContext(mainDispatcher) { block() }
    }
}

internal object RoomSessionLifecycle {
    private val coordinator = RoomSessionCoordinator()

    val currentSessionId: Long get() = coordinator.currentSessionId

    fun beginSession(): Long = coordinator.beginSession()

    fun cancelIfCurrent(expectedToken: Long): Boolean = coordinator.cancelIfCurrent(expectedToken)

    fun isCurrent(token: Long): Boolean = coordinator.isCurrent(token)

    fun submitTransition(
        onSubmitted: (Long) -> Unit = {},
        block: suspend RoomSessionCoordinator.TransitionScope.(token: Long, isCurrent: () -> Boolean) -> Unit,
    ): Pair<Long, Job> = coordinator.submitTransition(onSubmitted, block)

    fun submitScopedAction(
        block: suspend RoomSessionCoordinator.TransitionScope.() -> Unit,
    ): Job = coordinator.submitScopedAction(block)

    suspend fun <T> runOrdered(
        block: suspend RoomSessionCoordinator.TransitionScope.(token: Long, isCurrent: () -> Boolean) -> T,
    ): T = coordinator.runOrdered(block)
}
