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
import io.github.rwpp.api.game.impl.NativeRoomInputModeration
import io.github.rwpp.api.net.*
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
    private const val NATIVE_ROOM_PROTOCOL_VERSION = 9
    private const val FILTERED_SYNC = 1
    private const val FULL_WORLD_SYNC = 3
    private val protectedHostEgress = setOf(108, 109, 111, 120, 122, 141, 150, 161, 1000)

    private val log = logger()
    private val hostBroken = AtomicBoolean(false)
    private val inbound = AoiInputGate<Connection>(INPUT_QUEUE_CAPACITY)
    private val guestInbound = ArrayBlockingQueue<ByteArray>(INPUT_QUEUE_CAPACITY)
    private val peers = ConcurrentHashMap<Connection, Int>()
    private val pendingRejoins = ConcurrentHashMap.newKeySet<Connection>()
    @Volatile private var matchSlots = emptyMap<Int, Team>()
    private val groupPeers = HashMap<Connection, NativeRoomGroupStream.Peer>()
    private val feedbackPeers = HashMap<Connection, NativeRoomFeedback.Peer>()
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
    private var renderThread: Thread? = null
    private var nextSequence = 0L
    @Volatile private var requestResync = false
    private val resetRequested = AtomicBoolean(false)
    private val guestStartResetRequested = AtomicBoolean(false)
    private val pendingNativeStart = AtomicReference<PendingNativeStart?>()
    @Volatile private var guestFailed = false

    private data class PendingNativeStart(val connection: Connection, val mode: Int, val modDigest: ByteArray)

    private fun nativeActivation(restricted: Boolean) =
        byteArrayOf(ACTIVATE_MARKER.toByte(), (if (restricted) FILTERED_SYNC else FULL_WORLD_SYNC).toByte()) + AoiUnitCatalog.hostDigest()
    private data class OriginalGuestFog(val map: NativeMap, val lineOfSightEnabled: Boolean)

    internal fun allowsProtectedHostEgress(packetType: Int): Boolean =
        packetType in protectedHostEgress || (packetType == 115 && SessionMode.nativeHost && !SessionMode.visibilityRestricted)

    fun showsCombatContact(unit: com.corrodinggames.rts.game.units.Unit, viewer: Team?): Boolean =
        SessionMode.visibilityRestricted && viewer != null && viewer === GameEngine.getInstance()?.playerTeam &&
            nativeProjection?.isCombatContact(unit) == true

    fun allowsReconnectControl(connection: Connection, packet: com.corrodinggames.rts.gameFramework.network.Packet): Boolean {
        if (packet.type != 106 && packet.type != 115) return false
        val player = connection.player ?: return false
        if (!connection.connected || matchSlots[player.teamId] !== player || peers.containsKey(connection)) return false
        // At the current native protocol version the first roster has a zero incremental-update flag.
        return packet.type == 106 || packet.data?.getOrNull(Int.SIZE_BYTES) == 0.toByte()
    }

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
                    if (!SessionMode.nativeHost || !SessionMode.visibilityRestricted || room == null || hostBroken.get()) {
                        throw CommandException(AoiText.text("veil.nativeRoom.visionRequiresMatch"))
                    }
                    hostVisionTest = enabled
                    for (connection in peers.keys) sendVisionTest(connection, enabled)
                    reply(AoiText.text(if (enabled) "veil.nativeRoom.visionEnabled" else "veil.nativeRoom.visionDisabled"))
                }
            }
        }, owner)
    }

    /** Called at the head of the native sendStartGame path. False means the native start is refused. */
    fun prepareNativeStart(network: NetworkEngine, target: Connection?): Boolean {
        if (!network.networked || !network.isServer || network.singlePlayerServer) return true
        val selectedNet = net ?: return false
        val gameRoom = appKoin.get<Game>().gameRoom
        val options = gameRoom.rwppOptions.value
        val restricted = options.aoiEnabled
        if (SessionMode.nativeHost) {
            if (!options.hybridSync || restricted != SessionMode.visibilityRestricted) return false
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
                    !selectedNet.supportsPayload(connection, serverPayloadKey)
                ) return false
                runCatching {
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
        val candidates = ArrayList<Pair<Connection, Int>>()
        for (connection in network.connections.filterIsInstance<Connection>().filter { it.connected && !it.isRelay }) {
            val team = connection.player
            if (team == null || (restricted && team.isSpectator) || team.teamId < 0 || team.teamId == network.localTeam?.teamId) {
                network.sendChatMessage("AOI protected rooms require every remote player to have an assigned team.")
                return false
            }
            if (!selectedNet.supportsPayload(connection, serverPayloadKey) ||
                !selectedNet.supportsPayload(connection, clientPayloadKey) ||
                !selectedNet.supportsPayload(connection, operationKey)
            ) {
                runCatching { selectedNet.negotiatePayloadsToClient(connection) }
                    .onFailure { log.warn("Could not negotiate AOI with a native room client", it) }
                network.sendChatMessage("AOI protected room start is waiting for all clients to support AOI.")
                return false
            }
            candidates += connection to team.teamId
        }
        if (candidates.map { it.second }.distinct().size != candidates.size) {
            network.sendChatMessage("AOI protected rooms require one connection per player team.")
            return false
        }
        if (target != null && candidates.none { it.first === target }) return false

        peers.clear()
        candidates.forEach { (connection, team) ->
            try {
                selectedNet.sendPayloadToClient(
                    connection,
                    serverPayloadKey,
                    nativeActivation(restricted),
                )
                peers[connection] = team
            } catch (failure: Throwable) {
                peers.clear()
                log.warn("Protected room start refused because AOI activation could not be queued", failure)
                network.sendChatMessage("AOI protected room start failed to initialize every client.")
                return false
            }
        }
        matchSlots = candidates.associate { (connection, team) -> team to requireNotNull(connection.player) }
        SessionMode.activateNativeHost(restricted)
        hostBroken.set(false)
        return true
    }

    fun protectsGuestStart(network: NetworkEngine): Boolean =
        network.networked && !network.isServer && appKoin.get<Game>().gameRoom.rwppOptions.value.hybridSync

    fun onNativeFrame(engine: GameEngine, delta: Float) {
        if (guestStartResetRequested.compareAndSet(true, false)) {
            resetRequested.set(false)
            resetRoomState(clearProtection = false)
        } else {
            performRequestedReset()
        }
        val network = engine.networkEngine
        if (pendingRejoins.isNotEmpty() && SessionMode.nativeHost && !hostBroken.get()) {
            val currentRoom = room
            if (currentRoom != null) {
                runCatching { resumePendingPeers(network, currentRoom) }
                    .onFailure { failHostClosed("AOI host reconnection failed", it) }
            }
        }
        updateGuest(engine, delta)
    }

    fun afterNativeMapLoad() {
        if (!SessionMode.nativeGuest) return
        val game = GameEngine.getInstance() as? RWGameEngine ?: return
        NativeFogProjection.reset()
        nativeProjection?.clear()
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
    }

    /** Refuses native starts unless the host negotiated this room's hybrid mode. */
    fun consumeNativeStartMode(
        network: NetworkEngine,
        packet: com.corrodinggames.rts.gameFramework.network.Packet,
    ): Int {
        if (!protectsGuestStart(network)) return 0
        val start = pendingNativeStart.getAndSet(null)?.takeIf { it.connection === network.clientConnection }
        val mode = start?.mode ?: 0
        val restricted = appKoin.get<Game>().gameRoom.rwppOptions.value.aoiEnabled
        if (mode != (if (restricted) FILTERED_SYNC else FULL_WORLD_SYNC)) {
            log.warn("Rejected native start packet without an explicit room-mode marker")
            network.disconnect("Native room mode was not negotiated")
            return -1
        }
        if (restricted && !AoiRoomMaps.restoreNativeMap(network, packet)) {
            log.warn("Rejected a protected room start with an unprepared map")
            network.disconnect(AoiText.text("veil.nativeRoom.terrainNotReady"))
            return -1
        }
        if (!AoiUnitCatalog.activateGuest(start!!.connection, start.modDigest)) {
            GameEventPublisher.systemMessage(AoiText.text("veil.nativeRoom.modCatalogChanged"))
            return -1
        }
        guestInbound.clear()
        guestFailed = false
        guestStartResetRequested.set(true)
        SessionMode.activateNativeGuest(restricted)
        return mode
    }

    private fun receiveServerPayload(connection: Connection?, payload: ByteArray) {
        val current = GameEngine.getInstance()?.networkEngine ?: return
        if (current.isServer || !current.networked) return
        val actual = current.clientConnection ?: return
        if (connection !== actual || net?.supportsPayload(actual, serverPayloadKey) != true) return
        if (payload.size >= 2 && (payload[0].toInt() and 0xff) == ACTIVATE_MARKER) {
            val mode = payload[1].toInt()
            if (mode in setOf(FILTERED_SYNC, FULL_WORLD_SYNC) && payload.size in setOf(2, 2 + AoiUnitCatalog.DIGEST_BYTES)) {
                pendingNativeStart.set(PendingNativeStart(actual, mode, payload.copyOfRange(2, payload.size)))
            } else log.warn("Ignored an invalid native room-mode marker")
            return
        }
        if (SessionMode.nativeGuest && !guestFailed && !guestInbound.offer(payload.copyOf())) {
            requestResync = true
            log.warn("AOI guest queue is full; requesting a complete projection")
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
                continue
            }
            if (!selectedNet.supportsPayload(connection, serverPayloadKey) ||
                !selectedNet.supportsPayload(connection, clientPayloadKey) ||
                !selectedNet.supportsPayload(connection, operationKey)
            ) continue
            val terrainReady = runCatching {
                !SessionMode.visibilityRestricted || AoiRoomMaps.readyForStart(network, connection)
            }.getOrElse {
                pendingRejoins.remove(connection)
                network.kickTeamAndAttachedPlayer(player)
                false
            }
            if (!terrainReady) continue
            val modsReady = runCatching { AoiUnitCatalog.ready(network, connection) }.getOrElse {
                pendingRejoins.remove(connection)
                network.sendKick(connection, it.message ?: AoiText.text("veil.nativeRoom.modCatalogChanged"))
                false
            }
            if (!modsReady) continue

            val team = player.teamId
            peers.entries.firstOrNull { it.value == team }?.key?.let { removePeer(it, currentRoom) }
            peers[connection] = team
            if (!network.sendStartGame(connection, true)) {
                peers.remove(connection)
                requireNotNull(adapter).setExternalAudience(peers.values.toSet())
                continue
            }
            pendingRejoins.remove(connection)
            connection.resyncRequested = false
            requireNotNull(adapter).setExternalAudience(peers.values.toSet())
            currentRoom.join(team, team, observer = player.isSpectator)
            groupPeers[connection] = NativeRoomGroupStream.Peer()
            hostVisionTest?.let { sendVisionTest(connection, it) }
            log.info("AOI restored the protected projection for reconnected team {}", team)
        }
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
        performRequestedReset()
        val network = engine.networkEngine
        if (!SessionMode.nativeHost || !network.isServer || !network.gameStarted || hostBroken.get()) return
        try {
            var currentRoom = room
            if (currentRoom == null) {
                require(engine.map != null && engine.map.mapLoaded) { "The native host map is not ready" }
                val currentAdapter = io.github.rwpp.api.aoi.rwml.RwGameAdapter(
                    engine,
                    allowNativeHostConnections = true,
                    fullWorld = !SessionMode.visibilityRestricted,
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
                    fullWorld = !SessionMode.visibilityRestricted,
                )
                currentRoom = HybridRoom(currentAdapter, limits)
                adapter = currentAdapter
                groupStream = NativeRoomGroupStream(currentAdapter, REPLICATION_TICK_HZ, fullWorld = limits.fullWorld)
                room = currentRoom
                for ((connection, team) in peers.toMap()) {
                    if (!isCurrentPeer(network, connection, team)) {
                        peers.remove(connection)
                        continue
                    }
                    currentRoom.join(team, team, observer = connection.player?.isSpectator == true)
                    groupPeers[connection] = NativeRoomGroupStream.Peer()
                }
                currentAdapter.setExternalAudience(peers.values.toSet())
            }
            drainHostInput(network, currentRoom)
            requireNotNull(adapter).beginExternalFrame()
            currentRoom.prepareExternalTick()
        } catch (failure: Throwable) {
            failHostClosed("AOI host tick preparation failed", failure)
        }
    }

    private fun afterNativeTick(engine: RWGameEngine) {
        val currentRoom = room ?: return
        if (!SessionMode.nativeHost || hostBroken.get()) return
        try {
            val selectedAdapter = requireNotNull(adapter)
            selectedAdapter.finishExternalFrame()
            val frames = currentRoom.captureExternalTick()
            for (frame in frames) {
                val connection = peers.entries.firstOrNull { it.value == frame.playerId }?.key ?: continue
                if (!connection.connected || connection.player?.teamId != frame.playerId ||
                    !engine.networkEngine.connections.filterIsInstance<Connection>().any { it === connection }
                ) continue
                val player = selectedAdapter.playerState(frame.playerId)
                if (player != null && lastPlayerStates[frame.playerId] != player) {
                    send(connection, WireCodec.encodePlayer(player))
                    lastPlayerStates[frame.playerId] = player
                }
                if (!lastFogStates.containsKey(frame.playerId) || currentRoom.tick % 4 == 0L) {
                    val fog = selectedAdapter.fogState(frame.playerId)
                    if (!lastFogStates.containsKey(frame.playerId) || fog != lastFogStates[frame.playerId]) {
                        if (fog == null) {
                            send(connection, WireCodec.fogClear(currentRoom.tick, frame.playerId))
                        } else {
                            WireCodec.encodeFog(currentRoom.tick, fog).forEach { send(connection, it) }
                        }
                        lastFogStates[frame.playerId] = fog
                    }
                }
                val feedback = feedbackPeers.getOrPut(connection) { NativeRoomFeedback.Peer() }
                requireNotNull(groupStream).send(
                    currentRoom, frame, groupPeers.getValue(connection),
                    feedback = { admitted, step, reset ->
                        feedback.sample(selectedAdapter, frame.playerId, admitted, step, reset)
                    },
                ) { send(connection, it) }
                for (batch in frame.receipts.chunked(1024)) {
                    send(connection, WireCodec.encodeReceipts(batch))
                }
            }
        } catch (failure: Throwable) {
            failHostClosed("AOI host projection failed", failure)
        }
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
            if (!isCurrentPeer(network, connection, team)) continue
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
            RwppCommandOperation.TransportLoad, RwppCommandOperation.HoldFire -> true
        }
    }

    private fun removePeer(connection: Connection, currentRoom: HybridRoom) {
        groupPeers.remove(connection)
        feedbackPeers.remove(connection)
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
        if (!isCurrentPeer(current, connection, team)) return
        try {
            net!!.sendPayloadToClient(connection, serverPayloadKey, bytes)
        } catch (failure: Throwable) {
            if (isCurrentPeer(current, connection, team)) failHostClosed("AOI projection delivery failed", failure)
        }
    }

    private fun failHostClosed(message: String, failure: Throwable) {
        if (hostBroken.compareAndSet(false, true)) {
            runCatching { adapter?.close() }
            log.error("{}; native world packets remain blocked for protected clients", message, failure)
            GameEngine.getInstance()?.networkEngine?.sendChatMessage("AOI protected room stopped sending projections.")
        }
    }

    /** Called from the native game frame hook; all native proxy work stays on that thread. */
    fun updateGuest(engine: GameEngine, delta: Float) {
        if (!SessionMode.nativeGuest || guestFailed) return
        val game = engine as? RWGameEngine ?: return
        val currentNetwork = game.networkEngine
        if (!currentNetwork.gameStarted || game.loadingGame || game.map?.mapLoaded != true || game.playerTeam == null) return
        val currentThread = Thread.currentThread()
        if (renderThread == null) renderThread = currentThread
        check(renderThread === currentThread) { "AOI native guest updates must run on the native game thread" }
        try {
            var projection = nativeProjection
            if (projection == null) {
                projection = NativeProjection(game, hybrid = true)
                projection.clearUntrackedUnits()
                nativeProjection = projection
            }
            if (requestResync) {
                requestResync = false
                awaitingFullReset = true
                sendGuest(WireCodec.resync())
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
                game.playerTeam.credits = player.credits
                game.playerTeam.defeated = player.defeated
                game.playerTeam.wipedOut = player.wipedOut
                NativeUnitAccounting.cap(game, player.unitCap)
            }
            localFog?.let { NativeFogProjection.applyFog(game, it) }
            groupResyncRequests.addAll(projection.drainResync(System.nanoTime()))
            if (groupResyncRequests.isNotEmpty() && !awaitingFullReset) {
                val batch = groupResyncRequests.take(WireCodec.MAX_GROUP_RESYNC)
                sendGuest(WireCodec.groupResync(batch))
                groupResyncRequests.removeAll(batch.toSet())
            }
            val view = snapshot
            val orders = translator.drain(game, projection, view, { command ->
                GameEventPublisher.localCommandTransport(command, LocalCommandTransportEvent.Stage.Rejected)
            }) { operation, batch ->
                if (view == null || awaitingFullReset || sentCommands.size + batch.size > INPUT_QUEUE_CAPACITY) return@drain false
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
            }
            projection.receipts(receipts)
            for (receipt in receipts) {
                val command = sentCommands.remove(receipt.sequence) ?: continue
                val stage = if (receipt.accepted && !awaitingFullReset) LocalCommandTransportEvent.Stage.Accepted
                else LocalCommandTransportEvent.Stage.Rejected
                GameEventPublisher.localCommandTransport(command, stage)
            }
            receipts.clear()
            if (orders.rejected > 0) log.info("Dropped {} unsupported protected-room orders", orders.rejected)
            // The native simulation is stopped, but preserve its ordinary render-side effects.
            com.corrodinggames.rts.gameFramework.effects.Blueprint.updateAll(delta)
            game.effectEngine.updateEffects(delta)
            game.clouds.updateScroll(delta)
            com.corrodinggames.rts.gameFramework.utility.GameUtils.updateTimedOverlays(delta)
            game.minimap.update(delta)
        } catch (failure: Throwable) {
            guestFailed = true
            log.error("AOI native guest projection failed; keeping native game packets blocked", failure)
            currentNetwork.disconnect("AOI projection failed")
        }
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

    fun acceptsProtectedNativeStart(network: NetworkEngine): Boolean =
        protectsGuestStart(network) && SessionMode.nativeGuest

    private fun requestReset() {
        SessionMode.clearNativeProtection()
        pendingNativeStart.set(null)
        guestStartResetRequested.set(false)
        resetRequested.set(true)
    }

    private fun performRequestedReset() {
        if (!resetRequested.compareAndSet(true, false)) return
        resetRoomState(clearProtection = true)
    }

    private fun resetRoomState(clearProtection: Boolean) {
        restoreGuestFog(GameEngine.getInstance())
        runCatching { adapter?.close() }
        adapter = null
        room = null
        groupStream = null
        peers.clear()
        pendingRejoins.clear()
        matchSlots = emptyMap()
        groupPeers.clear()
        feedbackPeers.clear()
        hostVisionTest = null
        guestVisionTest = null
        lastPlayerStates.clear()
        lastFogStates.clear()
        inbound.clear()
        if (clearProtection) guestInbound.clear()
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
        renderThread = null
        nextSequence = 0
        requestResync = false
        guestFailed = false
        hostBroken.set(false)
        if (clearProtection) SessionMode.clearNativeProtection()
    }
}
