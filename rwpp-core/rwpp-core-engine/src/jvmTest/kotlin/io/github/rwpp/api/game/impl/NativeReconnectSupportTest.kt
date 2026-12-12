/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.game.impl

import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NativeReconnectSupportTest {

    private class FakeSocket(
        private val addr: InetAddress?,
        private val remotePort: Int,
    ) : Socket() {
        var closedByTest = false
        override fun getInetAddress(): InetAddress? = addr
        override fun getPort(): Int = remotePort
        override fun close() {
            closedByTest = true
        }
    }

    @Test
    fun endpointRegistryPreservesOriginalRelayAndForceTcpPerSocket() {
        val registry = ReconnectEndpointRegistry()
        val relaySocket = FakeSocket(InetAddress.getByName("127.0.0.1"), 5123)
        val otherSocket = FakeSocket(InetAddress.getByName("127.0.0.1"), 5123)

        registry.record(relaySocket, "[TCP]e.relay.corrodinggames.com/R12345", forceTcp = true)
        registry.record(otherSocket, "example.com:6123", forceTcp = false)

        val resolvedRelay = registry.resolve(relaySocket, queryString = "ignored-when-recorded")
        assertEquals(RecordedReconnectEndpoint("[TCP]e.relay.corrodinggames.com/R12345", forceTcp = true), resolvedRelay)

        val resolvedOther = registry.resolve(otherSocket, queryString = null)
        assertEquals(RecordedReconnectEndpoint("example.com:6123", forceTcp = false), resolvedOther)
    }

    @Test
    fun endpointFallbackBracketsIpv6AppendsQueryAndRejectsNullAddress() {
        val registry = ReconnectEndpointRegistry()
        val ipv6Socket = FakeSocket(InetAddress.getByName("2408:8207::1"), 5123)
        val steamLikeSocket = FakeSocket(null, 0)

        val resolvedIpv6 = registry.resolve(ipv6Socket, queryString = "/R98765")
        assertNotNull(resolvedIpv6)
        assertEquals("[2408:8207:0:0:0:0:0:1]:5123/R98765", resolvedIpv6.address)
        assertFalse(resolvedIpv6.forceTcp)

        assertNull(registry.resolve(steamLikeSocket, queryString = "R98765"))
    }

    @Test
    fun openConnectionsIteratorSkipsClosedWithoutMutatingSource() {
        data class Entry(val id: Int, val open: Boolean)
        val list = mutableListOf(
            Entry(1, open = false),
            Entry(2, open = true),
            Entry(3, open = false),
            Entry(4, open = true),
        )
        val iterated = OpenConnectionsIterator(list.iterator()) { it.open }.asSequence().toList()
        assertEquals(listOf(Entry(2, true), Entry(4, true)), iterated)
        assertEquals(4, list.size)
    }

    @Test
    fun packetScopeHandlesReentrancyAndCleansUpOnException() {
        val stack = PacketRegistrationScopeStack<String, Int>()
        val closed = mutableListOf<Pair<String, List<Int>>>()

        // Nested packet scopes stay isolated and unwind in LIFO order.
        stack.withScope(
            network = "netA",
            body = {
                stack.currentScope()!!.superseded.add(10)
                stack.withScope(
                    network = "netB",
                    body = {
                        stack.currentScope()!!.superseded.add(20)
                    },
                    onNormalExit = { n, list -> closed += n to list.toList() },
                )
                assertEquals("netA", stack.currentScope()!!.network)
            },
            onNormalExit = { n, list -> closed += n to list.toList() },
        )
        assertEquals(listOf("netB" to listOf(20), "netA" to listOf(10)), closed)
        assertNull(stack.currentScope())

        // Nested packet scopes for the same network defer closing until outermost unwinds.
        closed.clear()
        stack.withScope(
            network = "netA",
            body = {
                stack.currentScope()!!.superseded.add(1)
                stack.withScope(
                    network = "netA",
                    body = {
                        stack.currentScope()!!.superseded.add(2)
                    },
                    onNormalExit = { n, list -> closed += n to list.toList() },
                )
                assertTrue(closed.isEmpty(), "Inner same-network scope must defer until outermost scope unwinds")
            },
            onNormalExit = { n, list -> closed += n to list.toList() },
        )
        assertEquals(listOf("netA" to listOf(1, 2)), closed)
        assertNull(stack.currentScope())

        // 3-level nesting: a failed intermediate scope discards its own captures without losing a successful inner scope's captures.
        closed.clear()
        stack.withScope(
            network = "netA",
            body = {
                stack.currentScope()!!.superseded.add(1)
                runCatching {
                    stack.withScope(
                        network = "netA",
                        body = {
                            stack.currentScope()!!.superseded.add(2)
                            stack.withScope(
                                network = "netA",
                                body = {
                                    stack.currentScope()!!.superseded.add(3)
                                },
                                onNormalExit = { n, list -> closed += n to list.toList() },
                            )
                            throw IllegalStateException("middle failed")
                        },
                        onNormalExit = { n, list -> closed += n to list.toList() },
                    )
                }
            },
            onNormalExit = { n, list -> closed += n to list.toList() },
        )
        assertEquals(listOf("netA" to listOf(1, 3)), closed)
        assertNull(stack.currentScope())

        // If the outermost scope throws after a nested same-network scope succeeded,
        // drain the successful descendant capture while discarding the failed outer scope's own capture.
        closed.clear()
        assertFailsWith<IllegalStateException> {
            stack.withScope(
                network = "netA",
                body = {
                    stack.currentScope()!!.superseded.add(100)
                    stack.withScope(
                        network = "netA",
                        body = {
                            stack.currentScope()!!.superseded.add(200)
                        },
                        onNormalExit = { n, list -> closed += n to list.toList() },
                    )
                    assertTrue(closed.isEmpty())
                    throw IllegalStateException("outer failed after inner succeeded")
                },
                onNormalExit = { n, list -> closed += n to list.toList() },
            )
        }
        assertEquals(listOf("netA" to listOf(200)), closed)
        assertNull(stack.currentScope())

        // Exceptions clear scope without invoking onNormalExit.
        closed.clear()
        assertFailsWith<IllegalStateException> {
            stack.withScope(
                network = "netA",
                body = {
                    stack.currentScope()!!.superseded.add(99)
                    throw IllegalStateException("boom")
                },
                onNormalExit = { n, list -> closed += n to list.toList() },
            )
        }
        assertTrue(closed.isEmpty())
        assertNull(stack.currentScope())
    }

    @Test
    fun resyncRecoveryHandlesNegativeNanoTimeAndOrphanedQuickResyncLatch() {
        var now = -5_000_000_000L
        val state = ServerResyncRecoveryState(
            clockNanos = { now },
            orphanGraceNanos = TimeUnit.MILLISECONDS.toNanos(500),
            pausedDebounceNanos = TimeUnit.MILLISECONDS.toNanos(1500),
        )

        val orphaned = ServerResyncSnapshot(
            serverRunning = true,
            mapLoaded = true,
            aoiSession = false,
            allPlayersReady = true,
            gamePaused = false,
            pauseOnDesync = false,
            pausedDueToDesync = false,
            quickResyncCommandSent = true,
            quickResyncPending = false,
            hasLiveQuickResyncCommand = false,
            eligibleResyncConnectionIds = setOf(10),
        )

        assertEquals(ServerResyncAction.None, state.evaluate(orphaned))
        now += TimeUnit.MILLISECONDS.toNanos(499)
        assertEquals(ServerResyncAction.None, state.evaluate(orphaned))
        now += TimeUnit.MILLISECONDS.toNanos(1)
        assertEquals(ServerResyncAction.ResetOrphanedQuickResyncLatch, state.evaluate(orphaned))

        val live = orphaned.copy(hasLiveQuickResyncCommand = true)
        now += TimeUnit.SECONDS.toNanos(10)
        assertEquals(ServerResyncAction.None, state.evaluate(live))
    }

    @Test
    fun resyncRecoveryCarriesExactDebouncedIdsAndDefersWhenQuickResyncActive() {
        var now = -10_000_000_000L
        val state = ServerResyncRecoveryState(
            clockNanos = { now },
            pausedDebounceNanos = TimeUnit.MILLISECONDS.toNanos(1500),
            pausedCooldownNanos = TimeUnit.SECONDS.toNanos(5),
        )

        val base = ServerResyncSnapshot(
            serverRunning = true,
            mapLoaded = true,
            aoiSession = false,
            allPlayersReady = true,
            gamePaused = true,
            pauseOnDesync = false,
            pausedDueToDesync = false,
            quickResyncCommandSent = false,
            quickResyncPending = false,
            hasLiveQuickResyncCommand = false,
            eligibleResyncConnectionIds = setOf(7),
        )

        assertEquals(ServerResyncAction.None, state.evaluate(base))
        now += TimeUnit.MILLISECONDS.toNanos(1000)
        assertEquals(ServerResyncAction.None, state.evaluate(base))

        val addedPeer = base.copy(eligibleResyncConnectionIds = setOf(7, 8))
        assertEquals(ServerResyncAction.None, state.evaluate(addedPeer))
        now += TimeUnit.MILLISECONDS.toNanos(1499)
        assertEquals(ServerResyncAction.None, state.evaluate(addedPeer))

        now += TimeUnit.MILLISECONDS.toNanos(1)
        val action = assertIs<ServerResyncAction.SendPausedFullResync>(state.evaluate(addedPeer))
        assertEquals(setOf(7, 8), action.expectedConnectionIds)

        assertTrue(state.markPausedResyncStarting())
        assertFalse(state.markPausedResyncStarting())
        assertEquals(ServerResyncAction.None, state.evaluate(addedPeer))
        state.markPausedResyncFinished()

        // Cooldown prevents immediate spam even after debounce.
        assertEquals(ServerResyncAction.None, state.evaluate(addedPeer))
        now += TimeUnit.MILLISECONDS.toNanos(2000)
        assertEquals(ServerResyncAction.None, state.evaluate(addedPeer))
        now += TimeUnit.SECONDS.toNanos(4)
        assertIs<ServerResyncAction.SendPausedFullResync>(state.evaluate(addedPeer))

        // Must defer for diagnostic pauseOnDesync, AOI, !allPlayersReady, or live/pending quick resync.
        assertEquals(ServerResyncAction.None, state.evaluate(addedPeer.copy(pauseOnDesync = true)))
        assertEquals(ServerResyncAction.None, state.evaluate(addedPeer.copy(pausedDueToDesync = true)))
        assertEquals(ServerResyncAction.None, state.evaluate(addedPeer.copy(aoiSession = true)))
        assertEquals(ServerResyncAction.None, state.evaluate(addedPeer.copy(allPlayersReady = false)))
        assertEquals(ServerResyncAction.None, state.evaluate(addedPeer.copy(quickResyncPending = true)))
        assertEquals(ServerResyncAction.None, state.evaluate(addedPeer.copy(hasLiveQuickResyncCommand = true)))
    }

    private class FakeNetwork {
        var current: FakeAttempt? = null
    }

    private class FakeAttempt(
        val address: String,
        var active: Boolean = true,
        var error: String? = null,
        var socket: String? = null,
        var cancelled: Boolean = false,
    ) {
        var onDone: ((FakeAttempt) -> Unit)? = null
        fun complete(err: String? = null, sock: String? = null) {
            active = false
            error = err
            socket = sock
            onDone?.invoke(this)
        }
    }

    @Test
    fun joinFallbackTriesSubsequentAddressesAndClosesSocketOnStartupFailure() {
        val network = FakeNetwork()
        val tried = mutableListOf<String>()
        val closedSockets = mutableListOf<String>()
        var startupReturns = true
        var connectedSocket: String? = null
        var failedError: String? = null

        val coordinator = JoinServerFallbackCoordinator<FakeNetwork, FakeAttempt, String>(
            getCurrentRunnable = { it.current },
            setCurrentRunnable = { n, r -> n.current = r },
            isRunnableActive = { it.active },
            cancelRunnable = { it.cancelled = true; it.active = false },
            getError = { it.error },
            getSocket = { it.socket },
            closeSocket = { closedSockets += it },
            startAttempt = { _, addr, done ->
                tried += addr
                FakeAttempt(addr).apply { onDone = done }
            },
            onConnected = { _, sock ->
                if (startupReturns) {
                    connectedSocket = sock
                    true
                } else {
                    false
                }
            },
            onAllFailed = { _, err -> failedError = err },
        )

        // Pre-populate a leaked/dead runnable that is no longer active.
        network.current = FakeAttempt("dead:5123", active = false)

        assertTrue(coordinator.start(network, listOf("bad1:5123", "good2:5123", "bad1:5123"), showError = true))
        assertEquals(listOf("bad1:5123"), tried)
        val first = assertNotNull(network.current)

        // While active, a duplicate start is rejected.
        assertFalse(coordinator.start(network, listOf("other:5123"), showError = true))

        // First candidate fails -> automatically tries second candidate.
        first.complete(err = "Connection refused")
        assertEquals(listOf("bad1:5123", "good2:5123"), tried)
        assertNull(failedError)

        val second = assertNotNull(network.current)
        second.complete(sock = "socket-good2")
        assertEquals("socket-good2", connectedSocket)
        assertNull(failedError)
        assertTrue(closedSockets.isEmpty())

        // If startup returns false, socket must be closed.
        startupReturns = false
        assertTrue(coordinator.start(network, listOf("reject:5123"), showError = true))
        assertNotNull(network.current).complete(sock = "unadopted-socket")
        assertEquals(listOf("unadopted-socket"), closedSockets)
    }

    @Test
    fun joinFallbackDisconnectCancelsInFlightAndSyncReconnectClosesStaleSocket() {
        val network = FakeNetwork()
        val closedSockets = mutableListOf<String>()
        var connectedSocket: String? = null
        var failedError: String? = null

        val coordinator = JoinServerFallbackCoordinator<FakeNetwork, FakeAttempt, String>(
            getCurrentRunnable = { it.current },
            setCurrentRunnable = { n, r -> n.current = r },
            isRunnableActive = { it.active },
            cancelRunnable = { it.cancelled = true; it.active = false },
            getError = { it.error },
            getSocket = { it.socket },
            closeSocket = { closedSockets += it },
            startAttempt = { _, addr, done -> FakeAttempt(addr).apply { onDone = done } },
            onConnected = { _, sock ->
                connectedSocket = sock
                true
            },
            onAllFailed = { _, err -> failedError = err },
        )

        assertTrue(coordinator.start(network, listOf("host1:5123", "host2:5123"), showError = true))
        val attempt = assertNotNull(network.current)

        coordinator.onDisconnectOrReset(network)
        assertTrue(attempt.cancelled)
        assertNull(network.current)

        // Stale attempt later returns a socket -> must be closed and ignored.
        attempt.complete(sock = "stale-socket")
        assertNull(connectedSocket)
        assertNull(failedError)
        assertEquals(listOf("stale-socket"), closedSockets)

        // Sync reconnect invalidated mid-connect must close its socket and return false.
        val syncGen = coordinator.claimSyncReconnect(network)
        coordinator.onDisconnectOrReset(network)
        val committed = coordinator.commitSyncReconnect(network, syncGen, "late-sync-socket") { _, _ -> true }
        assertFalse(committed)
        assertEquals(listOf("stale-socket", "late-sync-socket"), closedSockets)
    }

    @Test
    fun joinFallbackHandlesSynchronousEarlyCompletionAndReportsAllFailed() {
        val network = FakeNetwork()
        val tried = mutableListOf<String>()
        var failedError: String? = null

        val coordinator = JoinServerFallbackCoordinator<FakeNetwork, FakeAttempt, String>(
            getCurrentRunnable = { it.current },
            setCurrentRunnable = { n, r -> n.current = r },
            isRunnableActive = { it.active },
            cancelRunnable = { it.cancelled = true; it.active = false },
            getError = { it.error },
            getSocket = { it.socket },
            closeSocket = {},
            startAttempt = { _, addr, done ->
                tried += addr
                FakeAttempt(addr, active = false, error = "timeout-$addr").also { done(it) }
            },
            onConnected = { _, _ -> true },
            onAllFailed = { _, err -> failedError = err },
        )

        assertTrue(coordinator.start(network, listOf("a:5123", "b:5123"), showError = true))
        assertEquals(listOf("a:5123", "b:5123"), tried)
        assertEquals("timeout-b:5123", failedError)
        assertNull(network.current)
    }

    @Test
    fun joinFallbackReleasesReservationOnLaunchExceptionAndClosesSocketOnUncheckedHandoffError() {
        val network = FakeNetwork()
        val closedSockets = mutableListOf<String>()
        var throwOnLaunch = true
        var throwOnConnect = false

        val coordinator = JoinServerFallbackCoordinator<FakeNetwork, FakeAttempt, String>(
            getCurrentRunnable = { it.current },
            setCurrentRunnable = { n, r -> n.current = r },
            isRunnableActive = { it.active },
            cancelRunnable = { it.cancelled = true; it.active = false },
            getError = { it.error },
            getSocket = { it.socket },
            closeSocket = { closedSockets += it },
            startAttempt = { _, addr, done ->
                if (throwOnLaunch) throw IllegalStateException("launch boom")
                FakeAttempt(addr).apply { onDone = done }
            },
            onConnected = { _, _ ->
                if (throwOnConnect) throw RuntimeException("unchecked handoff boom")
                true
            },
            onAllFailed = { _, _ -> },
        )

        assertFailsWith<IllegalStateException> {
            coordinator.start(network, listOf("fail-launch:5123"), showError = true)
        }

        // Reservation must be released so a subsequent start succeeds.
        throwOnLaunch = false
        throwOnConnect = true
        assertTrue(coordinator.start(network, listOf("ok:5123"), showError = true))
        val attempt = assertNotNull(network.current)
        assertFailsWith<RuntimeException> {
            attempt.complete(sock = "leaked-if-not-closed")
        }
        assertEquals(listOf("leaked-if-not-closed"), closedSockets)
    }
}
