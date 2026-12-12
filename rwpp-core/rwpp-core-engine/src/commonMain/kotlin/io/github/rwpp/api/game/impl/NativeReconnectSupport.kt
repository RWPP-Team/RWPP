/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.game.impl

import com.corrodinggames.rts.gameFramework.CommandControllerCommand
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.network.ConnectCancelledException
import com.corrodinggames.rts.gameFramework.network.ConnectSocketToServerRunnable
import com.corrodinggames.rts.gameFramework.network.Connection
import com.corrodinggames.rts.gameFramework.network.NetworkEngine
import io.github.rwpp.api.aoi.api.runtime.ProtectedSessionBridge
import io.github.rwpp.api.logging.logger
import io.github.rwpp.api.net.formatServerEndpoint
import java.io.IOException
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.net.InetAddress
import java.net.Socket
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit

internal data class RecordedReconnectEndpoint(
    val address: String,
    val forceTcp: Boolean,
)

/**
 * Preserves the original join endpoint per physical [Socket] so in-game reconnects keep relay room
 * query strings, domains, forceTcp flags, and properly bracketed IPv6 addresses.
 */
internal class ReconnectEndpointRegistry {
    private val bySocket = WeakHashMap<Socket, RecordedReconnectEndpoint>()

    @Synchronized
    fun record(socket: Socket, address: String?, forceTcp: Boolean) {
        val trimmed = address?.trim().orEmpty()
        if (trimmed.isEmpty()) return
        bySocket[socket] = RecordedReconnectEndpoint(trimmed, forceTcp)
    }

    @Synchronized
    fun recordedFor(socket: Socket): RecordedReconnectEndpoint? = bySocket[socket]

    fun resolve(socket: Socket, queryString: String?): RecordedReconnectEndpoint? {
        recordedFor(socket)?.let { return it }
        val inet = socket.inetAddress ?: return null
        val port = socket.port
        if (port !in 1..65535) return null
        return resolveFallback(inet, port, queryString)
    }

    companion object {
        fun resolveFallback(
            inetAddress: InetAddress?,
            port: Int,
            queryString: String?,
        ): RecordedReconnectEndpoint? {
            val host = inetAddress?.hostAddress?.trim().orEmpty()
            if (host.isEmpty() || port !in 1..65535) return null
            val endpoint = formatServerEndpoint(host, port)
            val query = queryString?.trim()?.trimStart('/', '\\').orEmpty()
            val fullAddress = if (query.isNotEmpty()) "$endpoint/$query" else endpoint
            return RecordedReconnectEndpoint(fullAddress, forceTcp = false)
        }
    }
}

/** Read-only filtering iterator over a queue of connections that skips closed entries. */
internal class OpenConnectionsIterator<T>(
    private val delegate: Iterator<T>,
    private val isOpen: (T) -> Boolean,
) : Iterator<T> {
    private var nextReady = false
    private var nextValue: T? = null

    override fun hasNext(): Boolean {
        if (nextReady) return true
        while (delegate.hasNext()) {
            val candidate = delegate.next()
            if (isOpen(candidate)) {
                nextValue = candidate
                nextReady = true
                return true
            }
        }
        return false
    }

    override fun next(): T {
        if (!hasNext()) throw NoSuchElementException()
        @Suppress("UNCHECKED_CAST")
        val value = nextValue as T
        nextValue = null
        nextReady = false
        return value
    }
}

/**
 * Per-invocation packet scope stack ensuring superseded connections captured inside `teamsLock`
 * are closed only after `teamsLock` unwinds on normal return, never leaking across exceptions or
 * reentrant `processSystemPacket` invocations.
 */
internal class PacketRegistrationScopeStack<N : Any, C : Any> {
    internal class Scope<N : Any, C : Any>(val network: N) {
        val superseded = ArrayList<C>()
        val committedDescendants = ArrayList<C>()
    }

    private val stack = ThreadLocal.withInitial { ArrayDeque<Scope<N, C>>() }

    fun <T> withScope(network: N, body: () -> T, onNormalExit: (N, List<C>) -> Unit): T {
        val scopes = stack.get()
        val scope = Scope<N, C>(network)
        scopes.addLast(scope)
        var succeeded = false
        var bodyFailure: Throwable? = null
        try {
            val result = body()
            succeeded = true
            return result
        } catch (problem: Throwable) {
            bodyFailure = problem
            throw problem
        } finally {
            scopes.removeLast()
            val outerSameNetwork = scopes.firstOrNull { it.network === scope.network }
            val readyToDrain = ArrayList<C>()
            if (succeeded && scope.superseded.isNotEmpty()) {
                readyToDrain.addAll(scope.superseded)
            }
            if (scope.committedDescendants.isNotEmpty()) {
                readyToDrain.addAll(scope.committedDescendants)
            }
            if (outerSameNetwork != null) {
                // Defer until the outermost scope for this network unwinds (so outer teamsLock is released).
                outerSameNetwork.committedDescendants.addAll(readyToDrain)
            }
            if (scopes.isEmpty()) {
                stack.remove()
            }
            if (outerSameNetwork == null && readyToDrain.isNotEmpty()) {
                if (bodyFailure != null) {
                    // Drain successful descendant captures without masking the outer exception.
                    runCatching { onNormalExit(scope.network, readyToDrain) }
                        .onFailure { cleanupError -> bodyFailure.addSuppressed(cleanupError) }
                } else {
                    onNormalExit(scope.network, readyToDrain)
                }
            }
        }
    }

    fun currentScope(): Scope<N, C>? = stack.get().lastOrNull()
}

internal sealed interface ServerResyncAction {
    data object None : ServerResyncAction
    data object ResetOrphanedQuickResyncLatch : ServerResyncAction
    data class SendPausedFullResync(val expectedConnectionIds: Set<Int>) : ServerResyncAction
}

internal data class ServerResyncSnapshot(
    val serverRunning: Boolean,
    val mapLoaded: Boolean,
    val aoiSession: Boolean,
    val allPlayersReady: Boolean,
    val gamePaused: Boolean,
    val pauseOnDesync: Boolean,
    val pausedDueToDesync: Boolean,
    val quickResyncCommandSent: Boolean,
    val quickResyncPending: Boolean,
    val hasLiveQuickResyncCommand: Boolean,
    val eligibleResyncConnectionIds: Set<Int>,
)

/**
 * Pure monotonic-clock state machine deciding when to clear an orphaned `quickResyncCommandSent`
 * latch or trigger a full-resync snapshot for reconnecting clients stuck behind a host pause.
 * Uses nullable timestamps so negative `System.nanoTime()` values work identically to positive ones.
 */
internal class ServerResyncRecoveryState(
    private val clockNanos: () -> Long = System::nanoTime,
    private val orphanGraceNanos: Long = TimeUnit.MILLISECONDS.toNanos(500),
    private val pausedDebounceNanos: Long = TimeUnit.MILLISECONDS.toNanos(1500),
    private val pausedCooldownNanos: Long = TimeUnit.SECONDS.toNanos(5),
) {
    private var orphanDetectedAtNanos: Long? = null
    private var pausedCandidateIds: Set<Int> = emptySet()
    private var pausedObservedAtNanos: Long? = null
    private var lastPausedResyncAttemptAtNanos: Long? = null
    private var pausedResyncInProgress: Boolean = false

    fun reset() {
        orphanDetectedAtNanos = null
        pausedCandidateIds = emptySet()
        pausedObservedAtNanos = null
    }

    fun markPausedResyncStarting(): Boolean {
        if (pausedResyncInProgress) return false
        pausedResyncInProgress = true
        lastPausedResyncAttemptAtNanos = clockNanos()
        reset()
        return true
    }

    fun markPausedResyncFinished() {
        pausedResyncInProgress = false
    }

    fun evaluate(snapshot: ServerResyncSnapshot): ServerResyncAction {
        if (!snapshot.serverRunning) {
            reset()
            return ServerResyncAction.None
        }
        val now = clockNanos()

        if (snapshot.quickResyncCommandSent && !snapshot.quickResyncPending && !snapshot.hasLiveQuickResyncCommand) {
            val detectedAt = orphanDetectedAtNanos
            if (detectedAt == null) {
                orphanDetectedAtNanos = now
            } else if (now - detectedAt >= orphanGraceNanos) {
                orphanDetectedAtNanos = null
                return ServerResyncAction.ResetOrphanedQuickResyncLatch
            }
        } else {
            orphanDetectedAtNanos = null
        }

        // Never overlap an active or scheduled quick resync, diagnostic pauseOnDesync, or AOI.
        val pausedStall = snapshot.mapLoaded &&
            !snapshot.aoiSession &&
            snapshot.allPlayersReady &&
            snapshot.gamePaused &&
            !snapshot.pauseOnDesync &&
            !snapshot.pausedDueToDesync &&
            !snapshot.quickResyncPending &&
            !snapshot.hasLiveQuickResyncCommand &&
            snapshot.eligibleResyncConnectionIds.isNotEmpty()

        if (!pausedStall || pausedResyncInProgress) {
            pausedCandidateIds = emptySet()
            pausedObservedAtNanos = null
            return ServerResyncAction.None
        }

        if (snapshot.eligibleResyncConnectionIds != pausedCandidateIds) {
            pausedCandidateIds = snapshot.eligibleResyncConnectionIds.toSet()
            pausedObservedAtNanos = now
            return ServerResyncAction.None
        }

        val observedAt = pausedObservedAtNanos
        val debounceElapsed = observedAt != null && (now - observedAt >= pausedDebounceNanos)
        val lastAttempt = lastPausedResyncAttemptAtNanos
        val cooldownElapsed = lastAttempt == null || (now - lastAttempt >= pausedCooldownNanos)

        return if (debounceElapsed && cooldownElapsed) {
            ServerResyncAction.SendPausedFullResync(pausedCandidateIds)
        } else {
            ServerResyncAction.None
        }
    }
}

/**
 * Serializes per-network reconnect lifecycle transitions across both asynchronous
 * `PACKET_RECONNECT_TO (178)` fallback chains and synchronous `reconnectToServer()` calls.
 *
 * Guarantees:
 * - A fallback chain remains reserved (`chainActive`) across candidate retries until terminal commit
 *   or cancellation so overlapping `start()` calls cannot race between attempts.
 * - Cancelled or superseded attempts never launch subsequent DNS/socket work and never install a
 *   late socket or disconnect a newer session.
 * - Terminal commits validate generation ownership atomically under the per-network lifecycle lock.
 */
internal class JoinServerFallbackCoordinator<N : Any, R : Any, S : Any>(
    private val getCurrentRunnable: (N) -> R?,
    private val setCurrentRunnable: (N, R?) -> Unit,
    private val isRunnableActive: (R) -> Boolean,
    private val cancelRunnable: (R) -> Unit,
    private val getError: (R) -> String?,
    private val getSocket: (R) -> S?,
    private val closeSocket: (S) -> Unit,
    private val startAttempt: (N, String, (R) -> Unit) -> R,
    private val onConnected: (N, S) -> Boolean,
    private val onAllFailed: (N, String) -> Unit,
) {
    private class NetworkState<R : Any> {
        val lock = Any()
        var generation: Long = 0L
        var chainActive: Boolean = false
        var currentAttempt: R? = null
    }

    private val states = WeakHashMap<N, NetworkState<R>>()
    private val handoffNetwork = ThreadLocal<N?>()

    @Synchronized
    private fun stateOf(network: N): NetworkState<R> = states.getOrPut(network) { NetworkState() }

    /**
     * Suppresses self-invalidation only for `disconnect()`/`resetNetworkState()` invoked by the
     * active handoff on this thread for this exact [network].
     */
    fun <T> withHandoffSuppression(network: N, block: () -> T): T {
        val previous = handoffNetwork.get()
        handoffNetwork.set(network)
        return try {
            block()
        } finally {
            if (previous == null) handoffNetwork.remove() else handoffNetwork.set(previous)
        }
    }

    /** Claims exclusive reconnect ownership for a synchronous `reconnectToServer()` attempt. */
    fun claimSyncReconnect(network: N): Long {
        val state = stateOf(network)
        val stale: R?
        val generation: Long
        synchronized(state.lock) {
            state.generation += 1L
            generation = state.generation
            state.chainActive = false
            stale = state.currentAttempt ?: getCurrentRunnable(network)
            state.currentAttempt = null
            if (getCurrentRunnable(network) != null) {
                setCurrentRunnable(network, null)
            }
        }
        if (stale != null) {
            runCatching { cancelRunnable(stale) }
        }
        return generation
    }

    /**
     * Atomically verifies that [generation] is still the latest owner for [network] and runs
     * [commit] while holding [network]'s monitor (consistent lock order: `network` -> `state.lock`).
     */
    fun commitSyncReconnect(network: N, generation: Long, socket: S, commit: (N, S) -> Boolean): Boolean {
        val state = stateOf(network)
        var adopted = false
        try {
            synchronized(network) {
                val stillOwner = synchronized(state.lock) { state.generation == generation }
                if (!stillOwner) {
                    return false
                }
                adopted = withHandoffSuppression(network) { commit(network, socket) }
                return adopted
            }
        } finally {
            if (!adopted) {
                runCatching { closeSocket(socket) }
            }
        }
    }

    fun onDisconnectOrReset(network: N) {
        if (handoffNetwork.get() === network) return
        val state = stateOf(network)
        val stale: R?
        synchronized(state.lock) {
            state.generation += 1L
            state.chainActive = false
            stale = state.currentAttempt ?: getCurrentRunnable(network)
            state.currentAttempt = null
            if (getCurrentRunnable(network) != null) {
                setCurrentRunnable(network, null)
            }
        }
        if (stale != null) {
            runCatching { cancelRunnable(stale) }
        }
    }

    fun start(network: N, rawServers: List<String>, showError: Boolean): Boolean {
        val candidates = rawServers.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .toList()
        if (candidates.isEmpty()) return false

        val state = stateOf(network)
        val generation: Long
        synchronized(network) {
            synchronized(state.lock) {
                if (state.chainActive) {
                    val activeAttempt = state.currentAttempt
                    if (activeAttempt == null || isRunnableActive(activeAttempt)) {
                        return false
                    }
                    state.chainActive = false
                    state.currentAttempt = null
                    setCurrentRunnable(network, null)
                } else {
                    val existing = getCurrentRunnable(network)
                    if (existing != null) {
                        if (isRunnableActive(existing)) {
                            return false
                        }
                        setCurrentRunnable(network, null)
                    }
                }
                state.generation += 1L
                generation = state.generation
                state.chainActive = true
                state.currentAttempt = null
            }
        }

        launchCandidate(network, state, candidates, 0, showError, generation)
        return true
    }

    private fun launchCandidate(
        network: N,
        state: NetworkState<R>,
        candidates: List<String>,
        index: Int,
        showError: Boolean,
        generation: Long,
    ) {
        val address = candidates[index]
        var publishedAttempt: R? = null
        var callbackArrivedEarly = false

        val attempt: R?
        val earlyCallback: Boolean
        synchronized(state.lock) {
            if (!state.chainActive || state.generation != generation) return
            val created = try {
                startAttempt(network, address) { completed ->
                    val dispatchNow = synchronized(state.lock) {
                        if (publishedAttempt == null) {
                            callbackArrivedEarly = true
                            false
                        } else {
                            true
                        }
                    }
                    if (dispatchNow) {
                        handleCompletion(network, state, candidates, index, showError, generation, completed)
                    }
                }
            } catch (problem: Throwable) {
                if (state.generation == generation) {
                    state.chainActive = false
                    state.currentAttempt = null
                }
                throw problem
            }
            publishedAttempt = created
            earlyCallback = callbackArrivedEarly
            state.currentAttempt = created
            setCurrentRunnable(network, created)
            attempt = created
        }

        if (earlyCallback && attempt != null) {
            handleCompletion(network, state, candidates, index, showError, generation, attempt)
        }
    }

    private fun handleCompletion(
        network: N,
        state: NetworkState<R>,
        candidates: List<String>,
        index: Int,
        showError: Boolean,
        generation: Long,
        attempt: R,
    ) {
        // Lock order is strictly `network` -> `state.lock` so terminal commit can never deadlock
        // with `synchronized` NetworkEngine.disconnect / reconnectToServer / startClientConnection.
        var launchNextIndex = -1
        var socketToClose: S? = null
        var terminalConnectSocket: S? = null
        var terminalFailureError: String? = null

        try {
            synchronized(network) {
                synchronized(state.lock) {
                    val ownsChain = state.chainActive &&
                        state.generation == generation &&
                        (state.currentAttempt === attempt || state.currentAttempt == null)

                    if (!ownsChain) {
                        socketToClose = getSocket(attempt)
                    } else {
                        state.currentAttempt = null
                        if (getCurrentRunnable(network) === attempt) {
                            setCurrentRunnable(network, null)
                        }

                        val error = getError(attempt)
                        val socket = getSocket(attempt)
                        when {
                            error != null -> {
                                socketToClose = socket
                                if (error.equals("cancelled", ignoreCase = true)) {
                                    state.chainActive = false
                                } else if (index + 1 < candidates.size) {
                                    // Keep chainActive = true across the gap until next candidate starts.
                                    launchNextIndex = index + 1
                                } else {
                                    state.chainActive = false
                                    if (showError) {
                                        terminalFailureError = error
                                    }
                                }
                            }

                            socket == null -> {
                                if (index + 1 < candidates.size) {
                                    launchNextIndex = index + 1
                                } else {
                                    state.chainActive = false
                                    if (showError) {
                                        terminalFailureError = "Connection failed"
                                    }
                                }
                            }

                            else -> {
                                state.chainActive = false
                                terminalConnectSocket = socket
                            }
                        }
                    }
                }

                // Still holding `synchronized(network)` (and NOT holding `state.lock`), commit atomically
                // so no concurrent disconnect/reconnect can interleave before handoff finishes.
                val connectSocket = terminalConnectSocket
                if (connectSocket != null) {
                    var adopted = false
                    try {
                        adopted = withHandoffSuppression(network) {
                            onConnected(network, connectSocket)
                        }
                    } finally {
                        if (!adopted) {
                            socketToClose = connectSocket
                        }
                    }
                } else {
                    val failure = terminalFailureError
                    if (failure != null) {
                        withHandoffSuppression(network) {
                            onAllFailed(network, failure)
                        }
                    }
                }
            }
        } finally {
            socketToClose?.let { runCatching { closeSocket(it) } }
        }

        if (launchNextIndex >= 0) {
            launchCandidate(network, state, candidates, launchNextIndex, showError, generation)
        }
    }
}

private class NativeReconnectReflection {
    val allPlayersReadyField: Field?
    val quickResyncCommandSentField: Field?
    val joinServerRunnableField: Field?
    val prepareClientsForResyncMethod: Method?
    val connectionEngineField: Field?
    val connectRunningField: Field?
    val connectThreadField: Field?
    val resyncRecoveryAvailable: Boolean
    val joinFallbackAvailable: Boolean

    init {
        fun bindField(owner: Class<*>, name: String): Field? = runCatching {
            owner.getDeclaredField(name).apply { isAccessible = true }
        }.onFailure { error ->
            logger().warn("NativeReconnectSupport failed to bind ${owner.simpleName}.$name: ${error.message}")
        }.getOrNull()

        fun bindMethod(owner: Class<*>, name: String): Method? = runCatching {
            owner.getDeclaredMethod(name).apply { isAccessible = true }
        }.onFailure { error ->
            logger().warn("NativeReconnectSupport failed to bind ${owner.simpleName}.$name(): ${error.message}")
        }.getOrNull()

        allPlayersReadyField = bindField(NetworkEngine::class.java, "allPlayersReady")
        quickResyncCommandSentField = bindField(NetworkEngine::class.java, "quickResyncCommandSent")
        joinServerRunnableField = bindField(NetworkEngine::class.java, "joinServerRunnable")
        prepareClientsForResyncMethod = bindMethod(NetworkEngine::class.java, "prepareClientsForResync")
        connectionEngineField = bindField(Connection::class.java, "engine")
        connectRunningField = bindField(ConnectSocketToServerRunnable::class.java, "PENDING_bool_c")
        connectThreadField = bindField(ConnectSocketToServerRunnable::class.java, "connectThread")

        resyncRecoveryAvailable = allPlayersReadyField != null &&
            quickResyncCommandSentField != null &&
            prepareClientsForResyncMethod != null
        joinFallbackAvailable = joinServerRunnableField != null &&
            connectRunningField != null &&
            connectThreadField != null
    }
}

internal object NativeReconnectSupport {
    private val reflection by lazy { NativeReconnectReflection() }
    private val endpoints = ReconnectEndpointRegistry()
    private val packetScopes = PacketRegistrationScopeStack<NetworkEngine, Connection>()
    private val resyncStates = WeakHashMap<NetworkEngine, ServerResyncRecoveryState>()

    private val joinCoordinator = JoinServerFallbackCoordinator<NetworkEngine, ConnectSocketToServerRunnable, Socket>(
        getCurrentRunnable = { network ->
            reflection.joinServerRunnableField?.get(network) as? ConnectSocketToServerRunnable
        },
        setCurrentRunnable = { network, runnable ->
            reflection.joinServerRunnableField?.set(network, runnable)
        },
        isRunnableActive = { runnable ->
            val runningFlag = reflection.connectRunningField?.getBoolean(runnable) == true
            val threadAlive = (reflection.connectThreadField?.get(runnable) as? Thread)?.isAlive == true
            runningFlag || threadAlive
        },
        cancelRunnable = { runnable -> runnable.cancel() },
        getError = { runnable -> runnable.PENDING_string_e },
        getSocket = { runnable -> runnable.connectedSocket },
        closeSocket = { socket -> socket.close() },
        startAttempt = { network, address, onDone ->
            val slotLock = Any()
            var bound: ConnectSocketToServerRunnable? = null
            var finishedEarly = false
            val runnable = network.connectToServerAsync(address, false, Runnable {
                val target = synchronized(slotLock) {
                    if (bound == null) {
                        finishedEarly = true
                        null
                    } else {
                        bound
                    }
                }
                if (target != null) {
                    onDone(target)
                }
            })
            val runNow = synchronized(slotLock) {
                bound = runnable
                finishedEarly
            }
            if (runNow) {
                onDone(runnable)
            }
            runnable
        },
        onConnected = { network, socket ->
            val engine = GameEngine.getInstance()?.takeIf { it.networkEngine === network }
            try {
                network.disconnect("starting new")
                network.startClientConnection(socket)
            } catch (error: IOException) {
                engine?.showMessageBox(error.message ?: "Connection failed", "Connection failed")
                error.printStackTrace()
                false
            }
        },
        onAllFailed = { network, error ->
            val engine = GameEngine.getInstance()?.takeIf { it.networkEngine === network }
            val message = "Reconnect failed: $error"
            network.disconnect(message)
            network.closeBattleroom("Reconnect failed", "reconnect failed")
            engine?.queueMessageBox("Reconnect failed", message)
            engine?.showAlert(message)
        },
    )

    fun recordConnectedSocket(socket: Socket, address: String?, forceTcp: Boolean) {
        endpoints.record(socket, address, forceTcp)
    }

    fun openConnectionsIterator(connections: ConcurrentLinkedQueue<*>): Iterator<Any?> =
        OpenConnectionsIterator(connections.iterator()) { candidate ->
            val connection = candidate as? Connection
            connection == null || connection.isOpen
        }

    fun reconnectToServer(network: NetworkEngine): Boolean {
        val lastSocket = network.lastConnectedSocket
        if (lastSocket == null) {
            GameEngine.log("reconnectToServer: lastConnectedTo==null")
            return false
        }
        GameEngine.log("reconnectToServer attempted")
        val savedQuery = network.queryString
        // Validate endpoint BEFORE tearing down the active session.
        val endpoint = endpoints.resolve(lastSocket, savedQuery)
        if (endpoint == null) {
            GameEngine.log("reconnectToServer: no reconnect endpoint available")
            return false
        }
        val generation = joinCoordinator.claimSyncReconnect(network)
        if (network.networked) {
            GameEngine.log("reconnectToServer: disconnecting")
            joinCoordinator.withHandoffSuppression(network) {
                network.disconnect("reconnecting")
            }
        }
        GameEngine.log("reconnectToServer: connecting to: ${endpoint.address}")
        val socket = try {
            NetworkEngine.connectToServer(endpoint.address, endpoint.forceTcp)
        } catch (error: IOException) {
            error.printStackTrace()
            return false
        } catch (error: ConnectCancelledException) {
            error.printStackTrace()
            return false
        }
        return joinCoordinator.commitSyncReconnect(network, generation, socket) { targetNetwork, connectedSocket ->
            try {
                targetNetwork.startClientConnection(connectedSocket)
            } catch (error: IOException) {
                error.printStackTrace()
                false
            }
        }
    }

    fun startJoinServerThread(network: NetworkEngine, servers: ArrayList<*>?, showError: Boolean): Boolean {
        if (!reflection.joinFallbackAvailable) return false
        val candidates = servers?.filterIsInstance<String>().orEmpty()
        if (candidates.isEmpty()) {
            GameEngine.log("startJoinServerInternalThread: no servers")
            return true
        }
        if (!joinCoordinator.start(network, candidates, showError)) {
            GameEngine.log("startJoinServerInternalThread: Already joining")
        }
        return true
    }

    fun onDisconnect(network: NetworkEngine) {
        joinCoordinator.onDisconnectOrReset(network)
        clearServerState(network)
    }

    fun onResetNetworkState(network: NetworkEngine) {
        joinCoordinator.onDisconnectOrReset(network)
        clearServerState(network)
    }

    fun resolveOwningNetwork(connection: Connection?): NetworkEngine? {
        if (connection != null) {
            val fromField = reflection.connectionEngineField?.get(connection) as? NetworkEngine
            if (fromField != null) return fromField
        }
        return GameEngine.getInstance()?.networkEngine
    }

    /** Wraps native `processSystemPacket` so registration scopes unwind safely on exceptions and reentrancy. */
    fun wrapSystemPacket(connection: Connection?, body: () -> Unit) {
        val network = resolveOwningNetwork(connection)
        if (network == null) {
            body()
            return
        }
        packetScopes.withScope(
            network = network,
            body = body,
            onNormalExit = { owner, superseded ->
                for (oldConnection in superseded) {
                    if (oldConnection.isOpen) {
                        logger().info(
                            "Closing superseded connection ${oldConnection.id} for reconnected player '${oldConnection.player?.name}'"
                        )
                        owner.disconnectConnection(oldConnection, "reconnected")
                    }
                }
            },
        )
    }

    /**
     * Runs INSIDE `synchronized (teamsLock)` when `REGISTER_CONNECTION (110)` succeeds,
     * snapshotting only the already-present superseded connections for this player so a newer
     * concurrent registration can never be closed by an older thread.
     */
    fun captureSupersededConnectionsInsideLock(connection: Connection?) {
        val scope = packetScopes.currentScope() ?: return
        val network = scope.network
        if (!network.isServer || connection == null) return
        val player = connection.player ?: return
        if (!connection.connected || !connection.isOpen) return

        for (candidate in network.connections) {
            val other = candidate as? Connection ?: continue
            if (other !== connection && other.isOpen && other.player === player) {
                scope.superseded.add(other)
            }
        }
    }

    fun onPrepareClientsForResync(network: NetworkEngine) {
        if (reflection.resyncRecoveryAvailable) {
            reflection.quickResyncCommandSentField?.setBoolean(network, false)
        }
        resyncStateFor(network).reset()
    }

    fun onServerUpdate(network: NetworkEngine) {
        if (!network.isServer || !reflection.resyncRecoveryAvailable) return
        val engine = GameEngine.getInstance() ?: return
        if (engine.networkEngine !== network) return

        val running = network.networked && network.gameStarted && !network.serverEndedGame
        val state = resyncStateFor(network)
        if (!running) {
            state.reset()
            return
        }

        val quickSent = reflection.quickResyncCommandSentField!!.getBoolean(network)
        val allReady = reflection.allPlayersReadyField!!.getBoolean(network)
        val eligibleIds = collectEligibleResyncConnectionIds(network)
        val snapshot = ServerResyncSnapshot(
            serverRunning = true,
            mapLoaded = engine.map?.mapLoaded == true,
            aoiSession = ProtectedSessionBridge.current.nativeHost || ProtectedSessionBridge.current.nativeGuest,
            allPlayersReady = allReady,
            gamePaused = network.gamePaused,
            pauseOnDesync = network.pauseOnDesync,
            pausedDueToDesync = network.pausedDueToDesync,
            quickResyncCommandSent = quickSent,
            quickResyncPending = network.quickResyncPending,
            hasLiveQuickResyncCommand = quickSent && hasLiveQuickResyncCommand(engine),
            eligibleResyncConnectionIds = eligibleIds,
        )

        when (val action = state.evaluate(snapshot)) {
            ServerResyncAction.None -> Unit
            ServerResyncAction.ResetOrphanedQuickResyncLatch -> {
                val stillOrphaned = reflection.quickResyncCommandSentField!!.getBoolean(network) &&
                    !network.quickResyncPending &&
                    !hasLiveQuickResyncCommand(engine)
                if (stillOrphaned) {
                    logger().warn("Resetting orphaned quickResyncCommandSent latch so pending resyncs can proceed")
                    reflection.quickResyncCommandSentField!!.setBoolean(network, false)
                }
            }
            is ServerResyncAction.SendPausedFullResync -> {
                if (!state.markPausedResyncStarting()) return
                try {
                    // Synchronize on `network` just like vanilla `updateDesyncTimers` before full resync.
                    synchronized(network) {
                        val currentEligible = collectEligibleResyncConnectionIds(network)
                        val stillValid = network.isServer &&
                            network.networked &&
                            network.gameStarted &&
                            !network.serverEndedGame &&
                            engine.map?.mapLoaded == true &&
                            !ProtectedSessionBridge.current.nativeHost &&
                            !ProtectedSessionBridge.current.nativeGuest &&
                            reflection.allPlayersReadyField!!.getBoolean(network) &&
                            network.gamePaused &&
                            !network.pauseOnDesync &&
                            !network.pausedDueToDesync &&
                            !network.quickResyncPending &&
                            !hasLiveQuickResyncCommand(engine) &&
                            currentEligible == action.expectedConnectionIds
                        if (!stillValid) return

                        logger().info("Sending full resync while paused for ${currentEligible.size} reconnecting connection(s)")
                        reflection.prepareClientsForResyncMethod!!.invoke(network)
                        reflection.quickResyncCommandSentField!!.setBoolean(network, false)
                        network.sendResyncSave(network.saveDesyncSaves, false, true)
                    }
                } catch (problem: Throwable) {
                    logger().warn("Paused reconnect resync failed: ${problem.message ?: problem::class.java.simpleName}", problem)
                } finally {
                    state.markPausedResyncFinished()
                }
            }
        }
    }

    private fun collectEligibleResyncConnectionIds(network: NetworkEngine): Set<Int> {
        val result = LinkedHashSet<Int>()
        for (candidate in network.connections) {
            val connection = candidate as? Connection ?: continue
            if (connection.connected && connection.isOpen && !connection.isRelay && connection.resyncRequested) {
                result.add(connection.id)
            }
        }
        return result
    }

    private fun hasLiveQuickResyncCommand(engine: GameEngine): Boolean {
        val controller = engine.commandController ?: return false
        val tick = engine.simulationTick
        val pending = controller.localPendingCommands ?: return false
        for (i in 0 until pending.size) {
            val cmd = pending[i] as? CommandControllerCommand ?: continue
            if (cmd.hasSystemAction && cmd.systemActionId == QUICK_RESYNC_SYSTEM_ACTION_ID && cmd.scheduledTick >= tick) {
                return true
            }
        }
        return false
    }

    @Synchronized
    private fun resyncStateFor(network: NetworkEngine): ServerResyncRecoveryState =
        resyncStates.getOrPut(network) { ServerResyncRecoveryState() }

    private fun clearServerState(network: NetworkEngine) {
        synchronized(this) { resyncStates.remove(network) }
    }

    private const val QUICK_RESYNC_SYSTEM_ACTION_ID = 200
}
