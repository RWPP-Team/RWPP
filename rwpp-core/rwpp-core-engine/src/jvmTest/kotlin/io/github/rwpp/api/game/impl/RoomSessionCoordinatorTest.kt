/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.game.impl

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import java.util.Collections

class RoomSessionCoordinatorTest {
    @Test
    fun transitionsExecuteStrictlyInSubmissionOrder() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val coordinator = RoomSessionCoordinator(
            scope = scope,
            ioDispatcher = Dispatchers.IO,
            mainDispatcher = Dispatchers.Default,
        )
        val events = Collections.synchronizedList(mutableListOf<String>())
        val firstEntered = CompletableDeferred<Unit>()
        val allowFirstFinish = CompletableDeferred<Unit>()

        val (_, firstJob) = coordinator.submitTransition { _, isCurrent ->
            events += "disconnect:start"
            firstEntered.complete(Unit)
            allowFirstFinish.await()
            events += "disconnect:isCurrent=${isCurrent()}"
            events += "disconnect:end"
        }

        firstEntered.await()

        val (_, secondJob) = coordinator.submitTransition { _, isCurrent ->
            events += "host:start:isCurrent=${isCurrent()}"
            events += "host:end"
        }

        // Release the first transition after the second has already been submitted.
        allowFirstFinish.complete(Unit)
        firstJob.join()
        secondJob.join()

        assertEquals(
            listOf(
                "disconnect:start",
                "disconnect:isCurrent=false",
                "disconnect:end",
                "host:start:isCurrent=true",
                "host:end",
            ),
            events,
        )
    }

    @Test
    fun supersededStartSkipsMainCommit() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val coordinator = RoomSessionCoordinator(
            scope = scope,
            ioDispatcher = Dispatchers.IO,
            mainDispatcher = Dispatchers.Default,
        )
        val ioStarted = CompletableDeferred<Unit>()
        val allowIoFinish = CompletableDeferred<Unit>()
        var committed = false

        val (_, hostJob) = coordinator.submitTransition { _, isCurrent ->
            onIo {
                ioStarted.complete(Unit)
                allowIoFinish.await()
            }
            onMain {
                if (isCurrent()) committed = true
            }
        }

        ioStarted.await()
        val (_, disconnectJob) = coordinator.submitTransition { _, _ -> }
        allowIoFinish.complete(Unit)

        hostJob.join()
        disconnectJob.join()

        assertFalse(committed)
    }

    @Test
    fun runOrderedReleasesGateEvenWhenCancelled() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val coordinator = RoomSessionCoordinator(
            scope = scope,
            ioDispatcher = Dispatchers.IO,
            mainDispatcher = Dispatchers.Default,
        )
        val joinStarted = CompletableDeferred<Unit>()
        val neverFinishes = CompletableDeferred<Unit>()

        val joinDeferred = async {
            coordinator.runOrdered { _, _ ->
                joinStarted.complete(Unit)
                neverFinishes.await()
            }
        }

        joinStarted.await()
        var afterRan = false
        val (_, afterJob) = coordinator.submitTransition { _, _ ->
            afterRan = true
        }

        joinDeferred.cancelAndJoin()
        afterJob.join()

        assertTrue(afterRan)
        assertTrue(joinDeferred.isCancelled)
    }

    @Test
    fun failedTransitionDoesNotBlockSubsequentTransition() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val coordinator = RoomSessionCoordinator(
            scope = scope,
            ioDispatcher = Dispatchers.IO,
            mainDispatcher = Dispatchers.Default,
        )
        var secondRan = false

        val (_, failingJob) = coordinator.submitTransition { _, _ ->
            throw IllegalStateException("boom")
        }
        val (_, nextJob) = coordinator.submitTransition { _, isCurrent ->
            secondRan = isCurrent()
        }

        failingJob.join()
        nextJob.join()

        assertTrue(secondRan)
    }

    @Test
    fun cancellingMiddleTransitionPreservesFifoBarrier() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val coordinator = RoomSessionCoordinator(
            scope = scope,
            ioDispatcher = Dispatchers.IO,
            mainDispatcher = Dispatchers.Default,
        )
        val events = Collections.synchronizedList(mutableListOf<String>())
        val firstEntered = CompletableDeferred<Unit>()
        val allowFirstFinish = CompletableDeferred<Unit>()

        val (_, firstJob) = coordinator.submitTransition { _, _ ->
            events += "first:start"
            firstEntered.complete(Unit)
            allowFirstFinish.await()
            events += "first:end"
        }
        firstEntered.await()

        val (_, middleJob) = coordinator.submitTransition { _, _ ->
            events += "middle:run"
            throw CancellationException("middle cancelled")
        }
        val (_, thirdJob) = coordinator.submitTransition { _, _ ->
            events += "third:run"
        }

        // Cancel the returned completion handle of the middle entry before first finishes;
        // third must still wait for first to finish completely.
        middleJob.cancel()
        allowFirstFinish.complete(Unit)
        firstJob.join()
        thirdJob.join()

        assertEquals("first:start", events.first())
        assertTrue(events.indexOf("first:end") < events.indexOf("third:run"))
    }

    @Test
    fun scopedActionPreservesCurrentSessionGeneration() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val coordinator = RoomSessionCoordinator(
            scope = scope,
            ioDispatcher = Dispatchers.IO,
            mainDispatcher = Dispatchers.Default,
        )
        val (hostToken, hostJob) = coordinator.submitTransition { _, isCurrent ->
            assertTrue(isCurrent())
        }
        hostJob.join()

        var scopedRan = false
        val scopedJob = coordinator.submitScopedAction {
            scopedRan = true
        }
        scopedJob.join()

        assertTrue(scopedRan)
        assertTrue(coordinator.isCurrent(hostToken))
        assertEquals(hostToken, coordinator.currentSessionId)
    }

    @Test
    fun localGameplayLoadCommitsSessionBeforeNativeStateTransitionAndRollsBackOnFailure() {
        var committedToken = 0L
        var observedDuringStateEvent = 0L
        val gameState = io.github.rwpp.api.game.GameState()
        val listener = io.github.rwpp.api.event.GlobalEventChannel
            .filter(io.github.rwpp.api.event.events.StateChangedEvent::class)
            .subscribeAlways { event ->
                if (event.state == io.github.rwpp.api.State.Playing) {
                    observedDuringStateEvent = committedToken
                }
            }
        try {
            val replayToken = 101L
            val loaded = commitLocalSessionForLoad(
                commit = { committedToken = replayToken; true },
                clear = { if (committedToken == replayToken) committedToken = 0L },
                load = {
                    // Native ReplayEngine.loadReplay / loadMission publishes StateChangedEvent(State.Playing)
                    // synchronously before returning, so sessionToken must already be committed here.
                    gameState.state = io.github.rwpp.api.State.Playing
                    true
                },
                succeeded = { it },
            )

            assertEquals(true, loaded)
            assertEquals(replayToken, observedDuringStateEvent)
            assertEquals(replayToken, committedToken)

            val failedToken = 102L
            val failed = commitLocalSessionForLoad(
                commit = { committedToken = failedToken; true },
                clear = { if (committedToken == failedToken) committedToken = 0L },
                load = {
                    assertEquals(failedToken, committedToken)
                    false
                },
                succeeded = { it },
            )

            assertEquals(false, failed)
            assertEquals(0L, committedToken)

            val throwingToken = 103L
            val thrown = runCatching {
                commitLocalSessionForLoad(
                    commit = { committedToken = throwingToken; true },
                    clear = { if (committedToken == throwingToken) committedToken = 0L },
                    load = {
                        assertEquals(throwingToken, committedToken)
                        error("load failed")
                    },
                    succeeded = { true },
                )
            }.exceptionOrNull()

            assertTrue(thrown is IllegalStateException)
            assertEquals(0L, committedToken)

            var skippedLoadRan = false
            val rejected = commitLocalSessionForLoad(
                commit = { false },
                clear = { error("should not clear when commit rejected") },
                load = { skippedLoadRan = true; true },
                succeeded = { it },
            )
            assertEquals(null, rejected)
            assertFalse(skippedLoadRan)
        } finally {
            listener.close()
        }
    }
}
