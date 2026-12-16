/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused", "ArrayInDataClass")

package io.github.rwpp.api.aoi.client.rwml

import com.corrodinggames.rts.game.RWGameEngine
import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.game.map.Map as NativeMap
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.CommandControllerCommand
import com.corrodinggames.rts.gameFramework.network.Connection
import com.corrodinggames.rts.gameFramework.network.NetworkEngine
import io.github.rwpp.api.aoi.client.network.ClientSnapshot
import io.github.rwpp.api.aoi.client.network.CommandSubmission
import io.github.rwpp.api.aoi.client.network.GroupDelivery
import io.github.rwpp.api.aoi.api.i18n.AoiText
import io.github.rwpp.api.aoi.api.logging.logger
import io.github.rwpp.api.aoi.core.*
import io.github.rwpp.api.appKoin
import io.github.rwpp.api.command.CommandException
import io.github.rwpp.api.command.Commands
import io.github.rwpp.api.command.GameCommandRuntime
import io.github.rwpp.api.command.LOCAL_HOST_COMMAND_PERMISSION
import io.github.rwpp.api.event.EventOwner
import io.github.rwpp.api.event.GlobalEventChannel
import io.github.rwpp.api.event.GameEventPublisher
import io.github.rwpp.api.event.events.*
import io.github.rwpp.api.game.Game
import io.github.rwpp.api.game.commandPrefix
import io.github.rwpp.api.game.impl.RwppCommandOperation
import io.github.rwpp.api.game.impl.RwppOperationPacket
import io.github.rwpp.api.game.impl.RwppRoomProtocol
import io.github.rwpp.api.game.impl.NativeRoomInputModeration
import io.github.rwpp.api.game.impl.nativeGameFailure
import io.github.rwpp.api.net.*
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.milliseconds
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** AOI protected rooms run in the native room owner's client process and native engine. */
internal object ProtectedNativeRuntime {
    private const val ACTIVATE_MARKER = 0x7f
    private const val VISION_TEST_MARKER = 0x7e
    private const val INPUT_QUEUE_CAPACITY = 1024
    const val REPLICATION_TICK_HZ = 60
    private const val REPLICATION_UPDATE_HZ = 15
    private const val REPLICATION_BUDGET = 128 * 1024
    private const val NATIVE_ROOM_PROTOCOL_VERSION = 11
    private const val FILTERED_SYNC = 1
    private const val LOCKSTEP_SYNC = 4
    private const val RESYNC_RETRY_NANOS = 2_000_000_000L
    private const val PROJECTION_LOG_INTERVAL_NANOS = 5_000_000_000L
    private val protectedHostEgress = setOf(108, 109, 111, 120, 122, 141, 150, 161, 1000)

    private val log = logger()
    private val inbound = AoiInputGate<Connection>(INPUT_QUEUE_CAPACITY)
    private val guestInbound = ArrayBlockingQueue<ByteArray>(INPUT_QUEUE_CAPACITY)
    private val peers = ConcurrentHashMap<Connection, Int>()
    private val pendingRejoins = ConcurrentHashMap.newKeySet<Connection>()
    @Volatile private var matchSlots = emptyMap<Int, Team>()
    private val groupPeers = HashMap<Connection, NativeRoomGroupStream.Peer>()
    private val feedbackPeers = HashMap<Connection, NativeRoomFeedback.Peer>()
    private val interruptedDeliveries = ConcurrentHashMap.newKeySet<Connection>()
    private val lastPeerFailureLog = HashMap<Connection, Long>()
    private var lastHostFailureLog: Long? = null
    private val lastPlayerStates = HashMap<Int, ReplicaPlayer>()
    private val lastFogStates = HashMap<Int, ReplicaFog?>()
    private var net: Net? = null
    private var adapter: io.github.rwpp.api.aoi.rwml.RwGameAdapter? = null
    private var room: HybridRoom? = null
    private var groupStream: NativeRoomGroupStream? = null
    private var nativeProjection: NativeProjection? = null
    private var replicaView = ReplicaView()
    private var projectionSnapshot = emptyMap<Int, ReplicaUnit>()
    private var groupAssembler = GroupTickAssembler()
    private var nativeAssembler = NativeStateAssembler(100_000)
    private var groupCheckpoint: NativeStateFrame? = null
    private var groupReset = false
    private var fullProjectionAfterReset = false
    private var awaitingFullReset = false
    private val groupResyncRequests = LinkedHashSet<GroupRef>()
    private val translator = NativeCommandTranslator()
    private var fogAssembler = FogAssembler()
    private var localPlayer: ReplicaPlayer? = null
    private var localFog: ReplicaFog? = null
    private var hostVisionTest: Boolean? = null
    private var guestVisionTest: Boolean? = null
    private var originalGuestFog: OriginalGuestFog? = null
    private var receipts = ArrayList<CommandReceipt>()
    private val sentCommands = HashMap<Long, CommandControllerCommand>()
    private var snapshot: ClientSnapshot? = null
    private var nextSequence = 0L
    private val requestResync = AtomicBoolean(false)
    private var nextResyncRequest = 0L
    private enum class PendingReset { NONE, FULL, HOST_START, GUEST_START }

    private val pendingReset = AtomicReference(PendingReset.NONE)
    private val pendingNativeStart = AtomicReference<PendingNativeStart?>()

    private data class PendingNativeStart(val connection: Connection, val mode: Int, val modDigest: ByteArray)

    private fun nativeActivation(restricted: Boolean) =
        byteArrayOf(ACTIVATE_MARKER.toByte(), (if (restricted) FILTERED_SYNC else LOCKSTEP_SYNC).toByte()) +
            if (restricted) AoiUnitCatalog.hostDigest() else byteArrayOf()
    private data class OriginalGuestFog(val map: NativeMap, val lineOfSightEnabled: Boolean)

    internal fun allowsProtectedHostEgress(packetType: Int): Boolean =
        packetType in protectedHostEgress

    fun showsCombatContact(unit: com.corrodinggames.rts.game.units.Unit, viewer: Team?): Boolean =
        SessionMode.visibilityRestricted && viewer != null && viewer === GameEngine.getInstance()?.playerTeam &&
            nativeProjection?.isCombatContact(unit) == true

    fun productionProgress(
        factory: com.corrodinggames.rts.game.units.buildings.Factory,
        item: com.corrodinggames.rts.game.units.buildings.BuildQueueItem,
    ): Float? = if (SessionMode.nativeGuest) nativeProjection?.productionProgress(factory, item) else null

    fun constructionProgress(unit: com.corrodinggames.rts.game.units.Unit): Float? =
        if (SessionMode.nativeGuest) nativeProjection?.constructionProgress(unit) else null

    fun allowsReconnectControl(connection: Connection, packet: com.corrodinggames.rts.gameFramework.network.Packet): Boolean {
        if (packet.type != 106 && packet.type != 115) return false
        val player = connection.player ?: return false
        if (!connection.connected) return false
        if (isIncrementalRoster(packet, connection.version)) return peers[connection] == player.teamId
        // Reconnect needs the initial registration and roster before protected projection starts.
        return matchSlots[player.teamId] === player && !peers.containsKey(connection) &&
            (packet.type == 106 || packet.data?.getOrNull(Int.SIZE_BYTES) == 0.toByte())
    }

    internal fun isIncrementalRoster(packet: com.corrodinggames.rts.gameFramework.network.Packet, version: Int): Boolean =
        packet.type == 115 && version >= 141 &&
            packet.data?.getOrNull(Int.SIZE_BYTES) == 1.toByte()

    private val codec = object : PayloadCodec<ByteArray> {
        override fun encode(value: ByteArray): ByteArray {
            require(value.size in 1..MAX_PAYLOAD_BYTES)
            return value.copyOf()
        }

        override fun decode(payload: ByteArray): ByteArray {
            require(payload.size in 1..MAX_PAYLOAD_BYTES)
            return payload.copyOf()
        }
    }

    private const val MAX_PAYLOAD_BYTES = 64 * 1024
    val serverPayloadKey = PayloadKey(
        namespace = "aoiveil:native-room-s2c",
        version = NATIVE_ROOM_PROTOCOL_VERSION,
        direction = PacketDirection.SERVER_TO_CLIENT,
        codec = codec,
        maxPayloadBytes = MAX_PAYLOAD_BYTES,
    )
    val clientPayloadKey = PayloadKey(
        namespace = "aoiveil:native-room-c2s",
        version = NATIVE_ROOM_PROTOCOL_VERSION,
        direction = PacketDirection.CLIENT_TO_SERVER,
        codec = codec,
        maxPayloadBytes = MAX_PAYLOAD_BYTES,
    )
    private val operationKey = PayloadKey(
        namespace = "rwpp:aoi-operations",
        version = 1,
        direction = PacketDirection.CLIENT_TO_SERVER,
        codec = codec,
        maxPayloadBytes = RwppOperationPacket.MAX_BYTES,
    )

    fun install(owner: EventOwner) {
        val selectedNet = appKoin.get<Net>()
        net = selectedNet
        selectedNet.payloadRegistry.register(owner, serverPayloadKey, ::receiveServerPayload)
        selectedNet.payloadRegistry.register(owner, clientPayloadKey) { peer, bytes ->
            receiveClientPayload(peer, bytes, operation = false)
        }
        selectedNet.payloadRegistry.register(owner, operationKey) { peer, bytes ->
            receiveClientPayload(peer, bytes, operation = true)
        }
        registerVisionCommand(owner)
        GlobalEventChannel.filter(SimulationBeforeTickEvent::class).subscribeAlways(owner) { event ->
            beforeNativeTick(event.engine)
        }
        GlobalEventChannel.filter(SimulationAfterTickEvent::class).subscribeAlways(owner) { event ->
            afterNativeTick(event.engine)
        }
        GlobalEventChannel.filter(RoomReturnedEvent::class).subscribeAlways(owner) { requestReset() }
        GlobalEventChannel.filter(DisconnectEvent::class).subscribeAlways(owner) { requestReset() }
    }

    private fun registerVisionCommand(owner: EventOwner) {
        GameCommandRuntime.router.register("${commandPrefix}aoi-", Commands().apply {
            command("vision", { AoiText.text("veil.nativeRoom.visionCommand") }) {
                usage = "on|off"
                requirePermission(LOCAL_HOST_COMMAND_PERMISSION)
                onComplete { listOf("on", "off") }
                body {
                    val enabled = when (args.singleOrNull()?.lowercase()) {
                        "on" -> true
                        "off" -> false
                        else -> throw CommandException(AoiText.text("veil.nativeRoom.visionUsage"))
                    }
                    if (!SessionMode.nativeHost || !SessionMode.visibilityRestricted || room == null) {
                        throw CommandException(AoiText.text("veil.nativeRoom.visionRequiresMatch"))
                    }
                    hostVisionTest = enabled
                    for (connection in peers.keys) sendVisionTest(connection, enabled)
                    reply(AoiText.text(if (enabled) "veil.nativeRoom.visionEnabled" else "veil.nativeRoom.visionDisabled"))
                }
            }
        }, owner)
    }

    private const val PEER_SYNC_WAIT_MILLIS = 4_000L
    private const val PEER_SYNC_RETRY_MILLIS = 1_200L

    private fun supportsProtectedPayloads(selectedNet: Net, connection: Connection, restricted: Boolean): Boolean =
        RwppRoomProtocol.supportsOptions(selectedNet, connection) &&
            selectedNet.supportsPayload(connection, serverPayloadKey) &&
            (!restricted || (selectedNet.supportsPayload(connection, clientPayloadKey) &&
                selectedNet.supportsPayload(connection, operationKey)))

    fun peersNegotiated(network: NetworkEngine, restricted: Boolean): Boolean {
        if (!network.networked || !network.isServer || network.singlePlayerServer) return true
        val selectedNet = net ?: return false
        val connections = network.connections.filterIsInstance<Connection>().filter { it.connected && !it.isRelay }
        return connections.all { supportsProtectedPayloads(selectedNet, it, restricted) }
    }

    /** Gives unnegotiated peers a short window to finish capability exchange before native start. */
    suspend fun preparePeerSync(network: NetworkEngine, restricted: Boolean) {
        if (!network.networked || !network.isServer || network.singlePlayerServer) return
        val selectedNet = net ?: return
        val startNanos = System.nanoTime()
        val deadlineNanos = startNanos + PEER_SYNC_WAIT_MILLIS * 1_000_000L
        val lastNegotiated = java.util.IdentityHashMap<Connection, Long>()
        val syncedOptions = java.util.IdentityHashMap<Connection, Boolean>()
        while (network.networked && network.isServer && !network.gameStarted) {
            val connections = network.connections.filterIsInstance<Connection>().filter { it.connected && !it.isRelay }
            val now = System.nanoTime()
            var pending = false
            for (connection in connections) {
                if (supportsProtectedPayloads(selectedNet, connection, restricted)) {
                    if (syncedOptions.put(connection, true) == null) {
                        RwppRoomProtocol.onPeerPayload(connection, force = true)
                    }
                    continue
                }
                pending = true
                val previous = lastNegotiated[connection]
                if (previous == null || now - previous >= PEER_SYNC_RETRY_MILLIS * 1_000_000L) {
                    lastNegotiated[connection] = now
                    runCatching { selectedNet.negotiatePayloadsToClient(connection) }
                        .onFailure { log.warn("Could not negotiate AOI with a native room client", it) }
                }
            }
            if (!pending || now >= deadlineNanos) break
            delay(50.milliseconds)
        }
    }

    /** Called at the head of the native sendStartGame path. False means the native start is refused. */
    fun prepareNativeStart(network: NetworkEngine, target: Connection?): Boolean {
        if (!network.networked || !network.isServer || network.singlePlayerServer) return true
        val selectedNet = net ?: return false
        val gameRoom = appKoin.get<Game>().gameRoom
        val options = gameRoom.rwppOptions.value
        val restricted = options.aoiEnabled
        if (SessionMode.nativeHost) {
            if (!options.hybridSync || !restricted) return false
            if (target != null && !peers.containsKey(target)) {
                val player = target.player ?: return false
                if (!target.connected || matchSlots[player.teamId] !== player) return false
                if (pendingRejoins.add(target)) {
                    runCatching { selectedNet.negotiatePayloadsToClient(target) }
                        .onFailure { log.warn("Could not negotiate AOI with a reconnecting native client", it) }
                }
                return false
            }
            if ((restricted && !AoiRoomMaps.readyForStart(network, target)) || !AoiUnitCatalog.ready(network, target)) return false
            val recipients = if (target == null) peers.keys.toList() else listOf(target)
            for (connection in recipients) {
                val team = peers[connection] ?: return false
                if (!connection.connected || connection.player?.teamId != team ||
                    !network.connections.filterIsInstance<Connection>().any { it === connection } ||
                    !selectedNet.supportsPayload(connection, serverPayloadKey) ||
                    !RwppRoomProtocol.supportsOptions(selectedNet, connection)
                ) return false
                runCatching {
                    RwppRoomProtocol.syncOptionsForStart(connection)
                    selectedNet.sendPayloadToClient(
                        connection,
                        serverPayloadKey,
                        nativeActivation(restricted),
                    )
                }.onFailure {
                    log.warn("Could not refresh AOI activation before native start resend", it)
                    return false
                }
            }
            return true
        }
        if (!options.hybridSync) return true
        if (restricted) {
            runCatching { (gameRoom as io.github.rwpp.api.game.impl.GameRoomImpl).validateVisibilityStart() }.onFailure {
                network.sendSystemMessage(it.message ?: AoiText.text("veil.nativeRoom.visibilitySkirmishOnly"))
                return false
            }
        }
        if (restricted && !AoiRoomMaps.readyForStart(network, target)) {
            network.sendSystemMessage(AoiText.text("veil.nativeRoom.terrainNotReady"))
            return false
        }
        if (restricted) {
            val modsReady = runCatching {
                if (!AoiUnitCatalog.ready(network, null)) false
                else { AoiUnitCatalog.activateHost(network); true }
            }.getOrElse {
                network.sendSystemMessage(it.message ?: AoiText.text("veil.nativeRoom.modCatalogChanged"))
                return false
            }
            if (!modsReady) {
                network.sendSystemMessage(AoiText.text("veil.nativeRoom.modCatalogNotReady"))
                return false
            }
        } else {
            AoiUnitCatalog.clearHost()
        }
        val connections = network.connections.filterIsInstance<Connection>().filter { it.connected && !it.isRelay }
        val candidates = if (target == null || restricted) connections else connections.filter { it === target }
        if (target != null && target !in candidates) return false
        val teams = HashSet<Int>()
        for (connection in candidates) {
            val team = connection.player
            if (restricted && (team == null || team.isSpectator || team.teamId < 0 || team.teamId == network.localTeam?.teamId)) {
                network.sendChatMessage("AOI protected rooms require every remote player to have an assigned team.")
                return false
            }
            if (!supportsProtectedPayloads(selectedNet, connection, restricted)) {
                log.warn(
                    "AOI start blocked (syncNotReady): peer={} team={} relay={} remoteCaps={} optionsKey={} serverKey={} clientKey={} opKey={}",
                    connection.id,
                    team?.teamId,
                    network.usingRelayServer,
                    selectedNet.payloadRegistry.hasRemoteCapabilities(connection),
                    RwppRoomProtocol.supportsOptions(selectedNet, connection),
                    selectedNet.supportsPayload(connection, serverPayloadKey),
                    selectedNet.supportsPayload(connection, clientPayloadKey),
                    selectedNet.supportsPayload(connection, operationKey),
                )
                runCatching { selectedNet.negotiatePayloadsToClient(connection) }
                    .onFailure { log.warn("Could not negotiate AOI with a native room client", it) }
                network.sendSystemMessage(AoiText.text("veil.nativeRoom.syncNotReady"))
                return false
            }
            if (restricted && !teams.add(requireNotNull(team).teamId)) {
                network.sendChatMessage("AOI protected rooms require one connection per player team.")
                return false
            }
        }

        peers.clear()
        pendingRejoins.clear()
        matchSlots = emptyMap()
        for (connection in candidates) {
            try {
                // Always force-deliver the current room options (including aoiEnabled) ahead of
                // the activation marker and Packet 120 so an earlier dropped/unapplied options frame
                // cannot desynchronize guest start validation.
                RwppRoomProtocol.syncOptionsForStart(connection)
                selectedNet.sendPayloadToClient(
                    connection,
                    serverPayloadKey,
                    nativeActivation(restricted),
                )
                if (restricted) peers[connection] = requireNotNull(connection.player).teamId
            } catch (failure: Exception) {
                peers.clear()
                log.warn("Could not queue the RWPP room mode before start", failure)
                network.sendSystemMessage(AoiText.text("veil.nativeRoom.syncNotReady"))
                return false
            }
        }
        if (!restricted) return true
        matchSlots = candidates.associate { connection -> requireNotNull(connection.player).let { it.teamId to it } }
        markNativeHostStarted()
        return true
    }

    internal fun markNativeHostStarted() {
        pendingRejoins.clear()
        inbound.clear()
        pendingReset.set(PendingReset.HOST_START)
        SessionMode.activateNativeHost()
    }

    internal fun markNativeGuestStarted(restricted: Boolean) {
        guestInbound.clear()
        requestResync.set(false)
        if (restricted) pendingReset.set(PendingReset.GUEST_START)
        SessionMode.activateNativeGuest(restricted)
    }

    internal fun onNativeStartFailed(network: NetworkEngine) =
        onNativeStartFailed(network.isServer, network.gameStarted)

    internal fun onNativeStartFailed(isServer: Boolean, gameStarted: Boolean) {
        if (isServer && !gameStarted && SessionMode.nativeHost) {
            requestReset()
        }
    }

    internal fun drainPendingResets() {
        when (pendingReset.getAndSet(PendingReset.NONE)) {
            PendingReset.NONE -> Unit
            PendingReset.HOST_START -> resetRoomState(clearProtection = false, clearHostSession = false)
            PendingReset.GUEST_START -> resetRoomState(clearProtection = false, clearHostSession = true)
            PendingReset.FULL -> resetRoomState(clearProtection = true, clearHostSession = true)
        }
    }

    fun protectsGuestStart(network: NetworkEngine): Boolean =
        network.networked && !network.isServer &&
            (appKoin.get<Game>().gameRoom.rwppOptions.value.hybridSync ||
                pendingNativeStart.get()?.let { it.connection === network.clientConnection } == true)

    fun onNativeFrame(engine: GameEngine, delta: Float) {
        drainPendingResets()
        val network = engine.networkEngine
        if (pendingRejoins.isNotEmpty() && SessionMode.nativeHost && network.isServer && network.gameStarted) {
            room?.let { resumePendingPeers(network, it) }
        }
        updateGuest(engine, delta)
    }

    fun afterNativeMapLoad() {
        if (!SessionMode.nativeGuest) return
        val game = GameEngine.getInstance() as? RWGameEngine ?: return
        try {
            NativeFogProjection.reset()
            nativeProjection?.clear()
            nativeProjection = null
            nativeProjection = NativeProjection(game, hybrid = true).also { it.clearUntrackedUnits() }
            val team = game.playerTeam ?: return
            val map = game.map ?: return
            NativeFogProjection.applyFog(
                game,
                ReplicaFog(
                    team.teamId,
                    map.mapWidthInTiles,
                    map.mapHeightInTiles,
                    ByteArray(map.mapWidthInTiles * map.mapHeightInTiles) { 10 },
                ),
            )
        } catch (failure: Throwable) {
            recoverGuestProjection(failure)
        }
    }

    /**
     * Resolves the effective guest visibility restriction for an incoming start.
     * Returns null when the start must be refused (missing activation marker or an attempted
     * downgrade of a visibility-restricted room to lockstep).
     */
    internal fun resolveGuestStartRestricted(startMode: Int?, expectedRestricted: Boolean): Boolean? = when (startMode) {
        FILTERED_SYNC -> true
        LOCKSTEP_SYNC -> if (expectedRestricted) null else false
        else -> null
    }

    /** Refuses native starts unless the host negotiated this room's hybrid mode. */
    fun consumeNativeStartMode(
        network: NetworkEngine,
        packet: com.corrodinggames.rts.gameFramework.network.Packet,
    ): Int {
        if (!protectsGuestStart(network)) return 0
        val start = pendingNativeStart.getAndSet(null)?.takeIf { it.connection === network.clientConnection }
        val mode = start?.mode ?: 0
        val gameRoom = appKoin.get<Game>().gameRoom
        val roomOptions = gameRoom.rwppOptions.value
        val expectedRestricted = roomOptions.aoiEnabled
        // Never allow downgrading a visibility-protected room to lockstep, but if the host
        // authoritatively activated FILTERED_SYNC over the negotiated AOI channel before the
        // local room-options flow caught up, promote local state to visibility-restricted.
        val restricted = resolveGuestStartRestricted(start?.mode, expectedRestricted)
        if (start == null || restricted == null) {
            log.warn(
                "Ignored native start without a matching RWPP room mode (startPresent={}, mode={}, restricted={})",
                start != null,
                mode,
                expectedRestricted,
            )
            GameEventPublisher.systemMessage(AoiText.text("veil.nativeRoom.syncNotReady"))
            return -1
        }
        if (restricted && !expectedRestricted) {
            RwppRoomProtocol.promoteGuestAoiStartOptions()
        }
        if (restricted && !runCatching { AoiRoomMaps.restoreNativeMap(network, packet) }.getOrElse {
                log.warn("Could not prepare terrain for the protected start", nativeGameFailure(it))
                false
            }) {
            log.warn("Rejected a protected room start with an unprepared map")
            GameEventPublisher.systemMessage(AoiText.text("veil.nativeRoom.terrainNotReady"))
            return -1
        }
        if (restricted || start.modDigest.isNotEmpty()) {
            if (!runCatching { AoiUnitCatalog.activateGuest(start.connection, start.modDigest) }.getOrElse {
                    log.warn("Could not verify unit definitions for the RWPP start", nativeGameFailure(it))
                    false
                }) {
                GameEventPublisher.systemMessage(AoiText.text("veil.nativeRoom.modCatalogChanged"))
                return -1
            }
        } else {
            AoiUnitCatalog.clearHost()
        }
        markNativeGuestStarted(restricted)
        return mode
    }

    private fun receiveServerPayload(connection: Connection?, payload: ByteArray) {
        val current = GameEngine.getInstance()?.networkEngine ?: return
        if (current.isServer || !current.networked) return
        val actual = current.clientConnection ?: return
        if (connection !== actual || net?.supportsPayload(actual, serverPayloadKey) != true) return
        if (payload.size >= 2 && (payload[0].toInt() and 0xff) == ACTIVATE_MARKER) {
            val mode = payload[1].toInt()
            if (mode in setOf(FILTERED_SYNC, LOCKSTEP_SYNC) && payload.size in setOf(2, 2 + AoiUnitCatalog.DIGEST_BYTES)) {
                pendingNativeStart.set(PendingNativeStart(actual, mode, payload.copyOfRange(2, payload.size)))
            } else log.warn("Ignored an invalid native room-mode marker")
            return
        }
        if (SessionMode.nativeGuest && !guestInbound.offer(payload.copyOf()) && requestResync.compareAndSet(false, true)) {
            log.warn("AOI guest queue is full; requesting a fresh projection")
        }
    }

    private fun resumePendingPeers(network: NetworkEngine, currentRoom: HybridRoom) {
        val selectedNet = net ?: return
        val connections = network.connections
        for (connection in pendingRejoins) {
            val player = connection.player
            if (!connection.connected || player == null || matchSlots[player.teamId] !== player ||
                connections.none { it === connection }
            ) {
                pendingRejoins.remove(connection)
                lastPeerFailureLog.remove(connection)
                continue
            }
            if (!supportsProtectedPayloads(selectedNet, connection, restricted = true)) continue
            val terrainReady = runCatching {
                !SessionMode.visibilityRestricted || AoiRoomMaps.readyForStart(network, connection)
            }.getOrElse {
                pendingRejoins.remove(connection)
                log.warn("Protected reconnect terrain could not be prepared for team {}", player.teamId, it)
                false
            }
            if (!terrainReady) continue
            val modsReady = runCatching { AoiUnitCatalog.ready(network, connection) }.getOrElse {
                pendingRejoins.remove(connection)
                log.warn("Protected reconnect unit definitions did not match for team {}", player.teamId, it)
                false
            }
            if (!modsReady) continue

            val team = player.teamId
            val activePeer = peers.entries.firstOrNull { it.value == team }?.key
            try {
                activePeer?.let { removePeer(it, currentRoom) }
                peers[connection] = team
                requireNotNull(adapter).setExternalAudience(peers.values.toSet())
                joinProjection(currentRoom, connection, team)
                if (!network.sendStartGame(connection, true)) {
                    removePeer(connection, currentRoom)
                    requireNotNull(adapter).setExternalAudience(peers.values.toSet())
                    continue
                }
                pendingRejoins.remove(connection)
                connection.resyncRequested = false
                hostVisionTest?.let { sendVisionTest(connection, it) }
                log.info("AOI restored the protected projection for reconnected team {}", team)
            } catch (failure: Exception) {
                logPeerFailure(connection, team, "could not resume a protected reconnect", failure)
                removePeer(connection, currentRoom, keepFailureLog = true)
                adapter?.setExternalAudience(peers.values.toSet())
            }
        }
    }

    private fun joinProjection(currentRoom: HybridRoom, connection: Connection, team: Int) {
        currentRoom.join(team, team, observer = connection.player?.isSpectator == true)
        groupPeers[connection] = NativeRoomGroupStream.Peer()
    }

    private fun receiveClientPayload(connection: Connection?, payload: ByteArray, operation: Boolean) {
        val current = GameEngine.getInstance()?.networkEngine ?: return
        if (!current.isServer || !SessionMode.nativeHost) return
        val peer = connection ?: return
        val team = peers[peer] ?: return
        if (!peer.connected || matchSlots[team] !== peer.player) return
        val now = System.nanoTime()
        val gameplay = if (operation) !RwppOperationPacket.sequences(payload).isEmpty()
        else WireCodec.commandSequence(payload) != null
        val allowed = !gameplay || NativeRoomInputModeration.admit(current, peer, now)
        inbound.receive(team, peer, payload, operation, now, gameplayAllowed = allowed)
    }

    private fun beforeNativeTick(engine: RWGameEngine) {
        drainPendingResets()
        val network = engine.networkEngine
        if (!SessionMode.nativeHost || !network.isServer || !network.gameStarted) return
        try {
            var currentRoom = room
            if (currentRoom == null) {
                require(engine.map != null && engine.map.mapLoaded) { "The native host map is not ready" }
                val currentAdapter = io.github.rwpp.api.aoi.rwml.RwGameAdapter(
                    engine,
                    allowNativeHostConnections = true,
                    fullWorld = false,
                )
                currentAdapter.setExternalAudience(peers.values.toSet())
                val limits = RoomLimits(
                    maxPlayers = 64,
                    inputDelayTicks = 1,
                    maxCommandsPerTick = 88,
                    mapWidth = engine.map.mapWidthInTiles * engine.map.tileWidth.toFloat(),
                    mapHeight = engine.map.mapHeightInTiles * engine.map.tileHeight.toFloat(),
                    replication = ReplicationPolicy(
                        tickHz = REPLICATION_TICK_HZ,
                        updateHz = REPLICATION_UPDATE_HZ,
                        bytesPerSecond = REPLICATION_BUDGET,
                    ),
                    localSimulation = true,
                    fullWorld = false,
                )
                currentRoom = HybridRoom(currentAdapter, limits)
                adapter = currentAdapter
                groupStream = NativeRoomGroupStream(currentAdapter, REPLICATION_TICK_HZ, fullWorld = limits.fullWorld)
                room = currentRoom
            }
            for ((connection, team) in peers) {
                if (connection in groupPeers || !isCurrentPeer(network, connection, team)) continue
                try {
                    joinProjection(currentRoom, connection, team)
                } catch (failure: Exception) {
                    logPeerFailure(connection, team, "could not prepare a protected projection", failure)
                }
            }
            requireNotNull(adapter).beginExternalFrame()
            if (engine.simulationTick.toLong() == currentRoom.tick) {
                drainHostInput(network, currentRoom)
                currentRoom.prepareExternalTick()
            }
        } catch (failure: Exception) {
            logHostFailure("could not prepare the native tick", failure)
        }
    }

    private fun afterNativeTick(engine: RWGameEngine) {
        val currentRoom = room ?: return
        val network = engine.networkEngine
        if (!SessionMode.nativeHost || !network.isServer || !network.gameStarted ||
            engine.simulationTick.toLong() == currentRoom.tick
        ) return
        val selectedAdapter = requireNotNull(adapter)
        val connections = peers.entries.associate { (connection, team) -> team to connection }
        for (connection in interruptedDeliveries) {
            if (!interruptedDeliveries.remove(connection)) continue
            val team = peers[connection] ?: continue
            restartProjection(connection, team)
        }
        val captured = try {
            selectedAdapter.finishExternalFrame()
            currentRoom.captureExternalTick { team, failure ->
                connections[team]?.let { connection ->
                    restartProjection(connection, team)
                    logPeerFailure(connection, team, "could not capture a protected projection", failure)
                }
            }
        } catch (failure: Exception) {
            logHostFailure("could not capture the native tick", failure)
            return
        }
        if (captured.reset) {
            for ((team, connection) in connections) restartProjection(connection, team)
        }
        for (frame in captured.players) {
            val team = frame.playerId
            val connection = connections[team] ?: continue
            if (!isCurrentPeer(network, connection, team)) continue
            try {
                // A serialization failure must not leave a reset marker or half a frame on the wire.
                val payloads = ArrayList<ByteArray>()
                val player = selectedAdapter.playerState(team)
                if (player != null && lastPlayerStates[team] != player) {
                    payloads.add(WireCodec.encodePlayer(player))
                    lastPlayerStates[team] = player
                }
                if (team !in lastFogStates || currentRoom.tick % 4 == 0L) {
                    val fog = selectedAdapter.fogState(team)
                    if (team !in lastFogStates || fog != lastFogStates[team]) {
                        if (fog == null) payloads.add(WireCodec.fogClear(currentRoom.tick, team))
                        else payloads.addAll(WireCodec.encodeFog(currentRoom.tick, fog))
                        lastFogStates[team] = fog
                    }
                }
                val feedback = feedbackPeers.getOrPut(connection) { NativeRoomFeedback.Peer() }
                requireNotNull(groupStream).send(
                    currentRoom, frame, groupPeers.getValue(connection),
                    feedback = { admitted, step, reset -> feedback.sample(selectedAdapter, team, admitted, step, reset) },
                    send = { payloads.add(it) },
                )
                for (batch in frame.receipts.chunked(1024)) payloads.add(WireCodec.encodeReceipts(batch))
                for (payload in payloads) send(connection, payload)
                if (connection in interruptedDeliveries) currentRoom.retryReceipts(frame)
            } catch (failure: Exception) {
                currentRoom.retryReceipts(frame)
                restartProjection(connection, team)
                logPeerFailure(connection, team, "could not encode a protected projection", failure)
            }
        }
    }

    private fun restartProjection(connection: Connection, team: Int) {
        groupPeers[connection]?.restart()
        lastPlayerStates.remove(team)
        lastFogStates.remove(team)
    }

    private fun drainHostInput(network: NetworkEngine, currentRoom: HybridRoom) {
        for (index in 0 until 512) {
            val item = inbound.poll() ?: break
            val connection = item.peer
            val team = item.team
            if (peers[connection] != team || !isCurrentPeer(network, connection, team) ||
                NativeRoomInputModeration.isKicked(connection.player)) continue
            if (item.operation) {
                val batch = runCatching { RwppOperationPacket.decode(item.bytes) }.getOrNull()
                if (batch == null || batch.nativeIds.isNotEmpty() ||
                    !inbound.admitExpanded(team, item.arrival, batch.orders.size) ||
                    !validSpecialOrders(currentRoom, team, batch) ||
                    !currentRoom.submitBatchOnArrival(team, batch.orders)
                ) {
                    inbound.reject(team, connection, RwppOperationPacket.sequences(item.bytes))
                }
                continue
            }
            runCatching { WireCodec.decodeClient(item.bytes) }
                .onSuccess { message ->
                    when (message) {
                        is ClientMessage.Command -> {
                            if (!currentRoom.submitOnArrival(team, message.command)) {
                                inbound.reject(team, connection, message.command.sequence..message.command.sequence)
                            }
                        }
                        ClientMessage.Resync -> groupPeers[connection]?.recoverAll()
                        is ClientMessage.GroupResync -> groupPeers[connection]?.recover(message.refs)
                        else -> Unit
                    }
                }
                .onFailure { WireCodec.commandSequence(item.bytes)?.let { inbound.reject(team, connection, it..it) } }
        }
        for ((connection, team) in peers) {
            if (!isCurrentPeer(network, connection, team) || connection in interruptedDeliveries) continue
            val rejected = inbound.rejected(team, connection)
            if (rejected.isNotEmpty()) send(connection, WireCodec.encodeReceipts(rejected))
        }
        val gone = peers.entries.filter { (connection, team) ->
            !connection.connected ||
                !network.connections.filterIsInstance<Connection>().any { it === connection } ||
                connection.player?.teamId != team ||
                !net!!.supportsPayload(connection, clientPayloadKey)
        }.map { it.key }
        for (connection in gone) removePeer(connection, currentRoom)
        if (gone.isNotEmpty()) adapter?.setExternalAudience(peers.values.toSet())
    }

    private fun validSpecialOrders(room: HybridRoom, team: Int, batch: RwppOperationPacket): Boolean {
        val native = adapter ?: return false
        return when (batch.kind) {
            RwppCommandOperation.Production -> batch.orders.all { order ->
                val actionId = order.actionId ?: return false
                order.unitHandles.all { native.isProductionAction(room.resolveHandle(team, it), actionId) }
            }
            RwppCommandOperation.AssistedMove, RwppCommandOperation.ConstructionAssist -> batch.orders.all { order ->
                val target = order.targetHandle
                target == null || native.isUnfinishedBuilding(room.resolveHandle(team, target))
            }
            RwppCommandOperation.TargetedSalvo, RwppCommandOperation.RallyRoute,
            RwppCommandOperation.TransportLoad, RwppCommandOperation.HoldFire,
            RwppCommandOperation.ReverseMove -> true
        }
    }

    private fun removePeer(connection: Connection, currentRoom: HybridRoom, keepFailureLog: Boolean = false) {
        groupPeers.remove(connection)
        feedbackPeers.remove(connection)
        interruptedDeliveries.remove(connection)
        if (!keepFailureLog) lastPeerFailureLog.remove(connection)
        val team = peers.remove(connection) ?: return
        currentRoom.leave(team)
        lastPlayerStates.remove(team)
        lastFogStates.remove(team)
    }

    private fun sendVisionTest(connection: Connection, enabled: Boolean) =
        send(connection, byteArrayOf(VISION_TEST_MARKER.toByte(), if (enabled) 1 else 0))

    private fun isCurrentPeer(network: NetworkEngine, connection: Connection, team: Int): Boolean =
        connection.connected && connection.player?.teamId == team && network.connections.contains(connection)

    private fun send(connection: Connection, bytes: ByteArray) {
        val current = GameEngine.getInstance()?.networkEngine ?: return
        val team = peers[connection] ?: return
        if (connection in interruptedDeliveries || !isCurrentPeer(current, connection, team)) return
        try {
            net!!.sendPayloadToClient(connection, serverPayloadKey, bytes)
        } catch (failure: Exception) {
            interruptedDeliveries.add(connection)
            log.debug("Will retry AOI projection delivery for team {}", team, failure)
        }
    }

    private fun logHostFailure(message: String, failure: Exception) {
        val now = System.nanoTime()
        if (lastHostFailureLog?.let { now - it < PROJECTION_LOG_INTERVAL_NANOS } != true) {
            lastHostFailureLog = now
            log.warn("AOI host {}; will retry filtered synchronization", message, failure)
        }
    }

    private fun logPeerFailure(connection: Connection, team: Int, message: String, failure: Exception) {
        val now = System.nanoTime()
        if (lastPeerFailureLog[connection]?.let { now - it < PROJECTION_LOG_INTERVAL_NANOS } != true) {
            lastPeerFailureLog[connection] = now
            log.warn("AOI host {} for team {}", message, team, failure)
        }
    }

    /** Called from the native game frame hook; all native proxy work stays on that thread. */
    private fun updateGuest(engine: GameEngine, delta: Float) {
        if (!SessionMode.nativeGuest) return
        val game = engine as? RWGameEngine ?: return
        val currentNetwork = game.networkEngine
        if (!currentNetwork.gameStarted || game.loadingGame || game.map?.mapLoaded != true || game.playerTeam == null) return
        try {
            var projection = nativeProjection
            if (projection == null) {
                projection = NativeProjection(game, hybrid = true)
                projection.clearUntrackedUnits()
                nativeProjection = projection
            }
            if (requestResync.getAndSet(false)) {
                guestInbound.clear()
                awaitingFullReset = true
                groupReset = false
            }
            val now = System.nanoTime()
            if ((awaitingFullReset || groupReset && nextResyncRequest != 0L) &&
                (nextResyncRequest == 0L || now - nextResyncRequest >= 0L)
            ) {
                nextResyncRequest = now + RESYNC_RETRY_NANOS
                try {
                    sendGuest(WireCodec.resync())
                } catch (failure: Exception) {
                    log.debug("Could not request AOI projection recovery yet", failure)
                }
            }
            val deadline = System.nanoTime() + 4_000_000L
            for (index in 0 until 256) {
                val payload = guestInbound.poll() ?: break
                acceptGuestPayload(payload)
                if (System.nanoTime() >= deadline) break
            }
            updateGuestFogOverride(game)
            localPlayer?.let { player ->
                check(player.team == game.playerTeam.teamId)
                game.playerTeam.defeated = player.defeated
                game.playerTeam.wipedOut = player.wipedOut
                NativeUnitAccounting.cap(game, player.unitCap)
            }
            localFog?.let { NativeFogProjection.applyFog(game, it) }
            groupResyncRequests.addAll(projection.drainResync(System.nanoTime()))
            if (groupResyncRequests.isNotEmpty() && !awaitingFullReset && !groupReset) {
                val batch = groupResyncRequests.take(WireCodec.MAX_GROUP_RESYNC)
                sendGuest(WireCodec.groupResync(batch))
                groupResyncRequests.removeAll(batch.toSet())
            }
            val view = snapshot
            val orders = if (view != null && !awaitingFullReset && !groupReset &&
                sentCommands.size < INPUT_QUEUE_CAPACITY
            ) translator.drain(game, projection, view, { command ->
                GameEventPublisher.localCommandTransport(command, LocalCommandTransportEvent.Stage.Rejected)
            }) { operation, batch ->
                if (sentCommands.size + batch.size > INPUT_QUEUE_CAPACITY) return@drain false
                val executeTick = view.tick + 1
                val commands = batch.mapIndexed { index, (_, intent) ->
                    ClientCommand(nextSequence + index, executeTick, intent.kind, intent.unitHandles,
                        intent.x, intent.y, intent.targetHandle, intent.actionId, intent.queued, intent.cancel,
                        intent.attackMode, intent.finishNonBuild, intent.cancelDuplicate)
                }
                val sent = runCatching {
                    if (operation == null) sendGuest(WireCodec.encodeCommand(commands.single()))
                    else net!!.sendPayloadToServer(operationKey, RwppOperationPacket.encode(RwppOperationPacket(operation, commands)))
                }.isSuccess
                if (!sent) return@drain false
                for ((index, pair) in batch.withIndex()) {
                    val (original, intent) = pair
                    val sequence = commands[index].sequence
                    sentCommands[sequence] = original
                    GameEventPublisher.localCommandTransport(original, LocalCommandTransportEvent.Stage.Submitted)
                    projection.predict(intent, CommandSubmission(sequence, executeTick))
                }
                nextSequence += commands.size
                true
            } else null
            projection.receipts(receipts)
            for (receipt in receipts) {
                val command = sentCommands.remove(receipt.sequence) ?: continue
                val stage = if (receipt.accepted && !awaitingFullReset) LocalCommandTransportEvent.Stage.Accepted
                else LocalCommandTransportEvent.Stage.Rejected
                GameEventPublisher.localCommandTransport(command, stage)
            }
            receipts.clear()
            if (orders != null && orders.rejected > 0) log.info("Dropped {} unsupported protected-room orders", orders.rejected)
            // The native simulation is stopped, but preserve its ordinary render-side effects.
            com.corrodinggames.rts.gameFramework.effects.Blueprint.updateAll(delta)
            game.effectEngine.updateEffects(delta)
            game.clouds.updateScroll(delta)
            com.corrodinggames.rts.gameFramework.utility.GameUtils.updateTimedOverlays(delta)
            game.minimap.update(delta)
        } catch (failure: Throwable) {
            recoverGuestProjection(failure)
        }
    }

    private fun recoverGuestProjection(failure: Throwable) {
        val cause = nativeGameFailure(failure)
        if (nextResyncRequest == 0L && !awaitingFullReset) {
            log.warn("Recovering the AOI projection without leaving the match", cause)
        } else {
            log.debug("AOI projection still recovering", cause)
        }
        requestResync.set(true)
    }

    private fun acceptGuestPayload(bytes: ByteArray) {
        if (bytes.size == 2 && (bytes[0].toInt() and 0xff) == VISION_TEST_MARKER) {
            guestVisionTest = when (bytes[1].toInt()) {
                0 -> false
                1 -> true
                else -> return
            }
            return
        }
        val message = WireCodec.decodeServer(bytes)
        if (awaitingFullReset && message !is ServerMessage.GroupReset && message !is ServerMessage.Player &&
            message !is ServerMessage.Fog && message !is ServerMessage.FogClear && message !is ServerMessage.Receipts
        ) return
        when (message) {
            is ServerMessage.GroupReset -> {
                awaitingFullReset = false
                groupReset = true
                nextResyncRequest = System.nanoTime() + RESYNC_RETRY_NANOS
                fullProjectionAfterReset = false
                groupAssembler.reset()
                nativeAssembler = NativeStateAssembler(100_000)
                groupCheckpoint = null
                groupResyncRequests.clear()
                replicaView = ReplicaView()
                projectionSnapshot = emptyMap()
            }
            is ServerMessage.Projection -> if (replicaView.accept(message.part)) {
                projectionSnapshot = replicaView.entities
                if (groupReset && message.part.full) fullProjectionAfterReset = true
            }
            is ServerMessage.Native -> nativeAssembler.accept(message.part)?.let { groupCheckpoint = it }
            is ServerMessage.Group -> groupAssembler.accept(message.part)?.let(::commitGroup)
            is ServerMessage.Player -> localPlayer = message.state
            is ServerMessage.Fog -> {
                fogAssembler.accept(message.part)?.let { fog ->
                    localFog = fog
                }
            }
            is ServerMessage.FogClear -> {
                val game = GameEngine.getInstance() as? RWGameEngine ?: return
                if (message.team == game.playerTeam?.teamId) {
                    localFog = ReplicaFog(
                        message.team,
                        game.map.mapWidthInTiles,
                        game.map.mapHeightInTiles,
                        ByteArray(game.map.mapWidthInTiles * game.map.mapHeightInTiles),
                    )
                }
            }
            is ServerMessage.Receipts -> receipts.addAll(message.receipts)
            else -> Unit
        }
    }

    private fun commitGroup(frame: GroupTick) {
        val game = GameEngine.getInstance() as RWGameEngine
        val currentView = ClientSnapshot(
            generation = 1,
            tick = frame.tick,
            entities = projectionSnapshot,
            player = localPlayer,
            fog = localFog,
        )
        check(!groupReset || fullProjectionAfterReset)
        requireNotNull(nativeProjection).commit(GroupDelivery(
            frame, currentView, groupCheckpoint, game.playerTeam.teamId, groupReset, fullProjectionAfterReset,
        ))
        game.networkEngine.nextBlockingFrame = game.simulationTick
        snapshot = currentView
        nextResyncRequest = 0L
        groupCheckpoint = null
        groupReset = false
        fullProjectionAfterReset = false
    }

    /** Change only the guest's native rules. Host fog and incoming projections keep their normal path. */
    private fun updateGuestFogOverride(game: RWGameEngine) {
        val map = game.map
        val enabled = guestVisionTest == true
        val original = originalGuestFog
        if (original != null && (!enabled || original.map !== map)) restoreGuestFog(game)
        if (!enabled || !map.fogOfWarEnabled) return
        originalGuestFog = OriginalGuestFog(map, map.losFogEnabled)
        map.fogOfWarEnabled = false
        map.losFogEnabled = false
        map.invalidateLayerBuffers()
        game.minimap.fogRedrawPending = true
    }

    private fun restoreGuestFog(engine: GameEngine?) {
        val original = originalGuestFog ?: return
        originalGuestFog = null
        original.map.fogOfWarEnabled = true
        original.map.losFogEnabled = original.lineOfSightEnabled
        if (engine?.map === original.map) {
            original.map.invalidateLayerBuffers()
            engine.minimap.fogRedrawPending = true
        }
    }

    private fun sendGuest(bytes: ByteArray) {
        check(SessionMode.nativeGuest)
        net!!.sendPayloadToServer(clientPayloadKey, bytes)
    }

    internal fun requestReset() {
        SessionMode.clearNativeProtection()
        pendingNativeStart.set(null)
        pendingReset.set(PendingReset.FULL)
    }

    private fun resetRoomState(clearProtection: Boolean, clearHostSession: Boolean = true) {
        if (originalGuestFog != null) restoreGuestFog(GameEngine.getInstance())
        runCatching { adapter?.close() }
        adapter = null
        room = null
        groupStream = null
        if (clearHostSession) {
            peers.clear()
            pendingRejoins.clear()
            matchSlots = emptyMap()
            inbound.clear()
        }
        groupPeers.clear()
        feedbackPeers.clear()
        interruptedDeliveries.clear()
        lastPeerFailureLog.clear()
        lastHostFailureLog = null
        hostVisionTest = null
        guestVisionTest = null
        lastPlayerStates.clear()
        lastFogStates.clear()
        if (clearProtection || !SessionMode.nativeGuest) guestInbound.clear()
        nativeProjection?.clear()
        nativeProjection = null
        replicaView = ReplicaView()
        projectionSnapshot = emptyMap()
        groupAssembler.reset()
        nativeAssembler = NativeStateAssembler(100_000)
        groupCheckpoint = null
        groupReset = false
        fullProjectionAfterReset = false
        awaitingFullReset = false
        groupResyncRequests.clear()
        fogAssembler = FogAssembler()
        localPlayer = null
        localFog = null
        receipts.clear()
        sentCommands.clear()
        snapshot = null
        nextSequence = 0
        nextResyncRequest = 0L
        if (clearProtection) {
            requestResync.set(false)
            SessionMode.clearNativeProtection()
        }
    }
}
