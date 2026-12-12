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
}
