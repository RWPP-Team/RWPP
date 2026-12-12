/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.game.impl

import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.network.Connection
import com.corrodinggames.rts.gameFramework.network.NetworkEngine
import com.corrodinggames.rts.gameFramework.network.Packet
import io.github.rwml.api.Rwml
import io.github.rwpp.api.appKoin
import io.github.rwpp.api.command.CommandText
import io.github.rwpp.api.event.EventOwner
import io.github.rwpp.api.game.Game
import io.github.rwpp.api.game.RwppRoomOptions
import io.github.rwpp.api.game.RwppRoomRules
import io.github.rwpp.api.game.map.MapEdges
import io.github.rwpp.api.game.mode.GAME_MODE_NAME_LIMIT
import io.github.rwpp.api.game.mode.GAME_MODE_SELECTION_LIMIT
import io.github.rwpp.api.game.mode.RoomGameMode
import io.github.rwpp.api.game.mode.gameModes
import io.github.rwpp.api.game.mode.validGameModeId
import io.github.rwpp.api.net.*
import java.util.WeakHashMap
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

object RwppRoomProtocol {
    private val admissionVersions = WeakHashMap<Connection, Int>()
    private val sentOptions = WeakHashMap<Connection, RwppRoomOptions>()
    private val sentModes = WeakHashMap<Connection, List<RoomGameMode>>()
    private val lastForcedSyncNanos = WeakHashMap<Connection, Long>()
    private const val PEER_FORCED_SYNC_COOLDOWN_NANOS = 750_000_000L

    internal val optionsKey = PayloadKey("rwpp:room-options", 5, PacketDirection.SERVER_TO_CLIENT,
        RwppRoomOptionsCodec, maxPayloadBytes = RwppRoomOptionsCodec.MAX_BYTES)
    private val modesKey = PayloadKey("rwpp:room-game-modes", 1, PacketDirection.SERVER_TO_CLIENT,
        RoomGameModesCodec, maxPayloadBytes = RoomGameModesCodec.MAX_BYTES)

    fun install(owner: EventOwner) {
        NativeRoomOperations.install(owner)
        NativeRoomInputModeration.install(owner)
        val net = appKoin.get<Net>()
        net.payloadRegistry.register(owner, optionsKey) { connection, options ->
            val network = GameEngine.getInstance()?.networkEngine ?: return@register
            if (!network.isServer && connection === network.clientConnection) room()?.setSessionRwppOptions(options)
        }
        net.payloadRegistry.register(owner, modesKey) { connection, modes ->
            val network = GameEngine.getInstance()?.networkEngine ?: return@register
            if (!network.isServer && connection === network.clientConnection) {
                room()?.gameModes?.receiveAdvertisedModes(modes)
            }
        }
    }

    fun afterNativeRegistration(network: NetworkEngine, packet: Packet) {
        if (!network.isServer || packet.type != 110) return
        if (room()?.rwppOptions?.value?.exclusive != true) return
        val connection = packet.connection ?: return
        if (connection.connected && connection.player != null && eligiblePeer(network, connection)) {
            runCatching { appKoin.get<Net>().negotiatePayloadsToClient(connection) }
                .onFailure { io.github.rwpp.api.logging.logger().warn("Could not negotiate the RWPP room protocol", it) }
        }
    }

    fun beforeNativeSend(network: NetworkEngine, packet: Packet) {
        if (network.isServer || packet.type != 110 || isRcnRoomQuery(network.queryString) ||
            NativeGameLifecycle.isRcnConnection() || !hasRwppClient()) return
        packet.data = packet.data?.let(RwppRoomHello::append) ?: return
    }

    fun onNativePacketStarting(network: NetworkEngine, packet: Packet) {
        if (!network.isServer || packet.type != 110) return
        val connection = packet.connection ?: return
        synchronized(admissionVersions) {
            admissionVersions[connection] = RwppRoomHello.parse(packet.data ?: ByteArray(0))
        }
    }

    fun admissionRejection(connection: Connection): String? {
        if (room()?.rwppOptions?.value?.exclusive != true) return null
        // RCN forwards unmodified registration. The native command carrier negotiates after joining.
        if (GameEngine.getInstance().networkEngine.usingRelayServer) return null
        val reported = synchronized(admissionVersions) { admissionVersions[connection] }
        return when (reported) {
            RwppRoomHello.VERSION -> null
            null, RwppRoomHello.MISSING -> CommandText.text("rwpp.room.exclusive.required")
            // Name both versions: the usual cause is one side running an older extension build.
            else -> CommandText.text(
                "rwpp.room.exclusive.incompatibleVersion",
                reported.toString(),
                RwppRoomHello.VERSION.toString(),
            )
        }
    }

    fun isAdmitted(connection: Connection) = synchronized(admissionVersions) {
        admissionVersions[connection] == RwppRoomHello.VERSION
    }

    fun broadcastOptions(network: NetworkEngine) {
        val options = room()?.rwppOptions?.value
        val net = appKoin.get<Net>()
        for (candidate in network.connections) {
            val peer = candidate as? Connection ?: continue
            if (options?.hybridSync == true && peer.connected && peer.player != null &&
                eligiblePeer(network, peer) && !net.supportsPayload(peer, optionsKey)
            ) {
                runCatching { net.negotiatePayloadsToClient(peer) }
                    .onFailure { io.github.rwpp.api.logging.logger().warn("Could not re-negotiate RWPP options with peer", it) }
            }
            onPeerPayload(peer)
        }
    }

    fun negotiateRelayPeers(network: NetworkEngine) {
        if (room()?.rwppOptions?.value?.exclusive != true) return
        for (peer in network.connections.filterIsInstance<Connection>()) {
            if (peer.connected && peer.player != null && eligiblePeer(network, peer)) {
                runCatching { appKoin.get<Net>().negotiatePayloadsToClient(peer) }
                    .onFailure { io.github.rwpp.api.logging.logger().warn("Could not negotiate RWPP over RCN", it) }
            }
        }
    }

    fun supportsOptions(net: Net, connection: Connection?): Boolean =
        net.supportsPayload(connection, optionsKey)

    fun eligiblePeer(network: NetworkEngine, peer: Connection): Boolean =
        if (network.usingRelayServer) peer.parent != null
        else isAdmitted(peer) || appKoin.get<Net>().supportsPayload(peer, optionsKey)

    fun onPeerPayload(connection: Connection, force: Boolean = false) {
        val currentRoom = room() ?: return
        val options = currentRoom.rwppOptions.value
        if (!options.exclusive) return
        val network = GameEngine.getInstance()?.networkEngine ?: return
        if (!network.isServer || !eligiblePeer(network, connection)) return
        val net = appKoin.get<Net>()
        synchronized(sentOptions) {
            val now = System.nanoTime()
            val allowForce = if (!force) {
                false
            } else {
                val last = lastForcedSyncNanos[connection]
                if (last == null || now - last >= PEER_FORCED_SYNC_COOLDOWN_NANOS) {
                    lastForcedSyncNanos[connection] = now
                    true
                } else {
                    false
                }
            }
            if (options.hybridSync && (allowForce || sentOptions[connection] != options) && net.supportsPayload(connection, optionsKey)) {
                runCatching { net.sendPayloadToClient(connection, optionsKey, options) }
                    .onSuccess {
                        val first = sentOptions.put(connection, options) == null
                        if (first) {
                            io.github.rwpp.api.game.mode.RoomFeatureProtocol.sendSnapshot(connection)
                            ExtensionDataProtocol.sendSnapshot(connection)
                        }
                    }
            } else if (options.hybridSync && sentOptions[connection] != null) {
                ExtensionDataProtocol.ensurePeerSynced(connection)
            }
            val modes = currentRoom.gameModes.advertisedModes.value
            if ((allowForce || sentModes[connection] != modes) && net.supportsPayload(connection, modesKey)) {
                runCatching { net.sendPayloadToClient(connection, modesKey, modes) }
                    .onSuccess { sentModes[connection] = modes }
            }
        }
    }

    /** Force-delivers the current room options right before protected start/rejoin activation. */
    fun syncOptionsForStart(connection: Connection) {
        val currentRoom = room() ?: return
        val options = currentRoom.rwppOptions.value
        if (!options.hybridSync) return
        val network = GameEngine.getInstance()?.networkEngine ?: return
        if (!network.isServer) return
        val net = appKoin.get<Net>()
        synchronized(sentOptions) {
            net.sendPayloadToClient(connection, optionsKey, options)
            val first = sentOptions.put(connection, options) == null
            if (first) {
                io.github.rwpp.api.game.mode.RoomFeatureProtocol.sendSnapshot(connection)
                ExtensionDataProtocol.sendSnapshot(connection)
            }
            val modes = currentRoom.gameModes.advertisedModes.value
            if (net.supportsPayload(connection, modesKey)) {
                runCatching { net.sendPayloadToClient(connection, modesKey, modes) }
                    .onSuccess { sentModes[connection] = modes }
            }
        }
    }

    /** Promotes guest room options to visibility-restricted when an authoritative AOI start arrives first. */
    fun promoteGuestAoiStartOptions() {
        val currentRoom = room() ?: return
        val current = currentRoom.rwppOptions.value
        if (current.exclusive && current.aoiEnabled && !current.localOnly) return
        currentRoom.setSessionRwppOptions(
            current.copy(
                exclusive = true,
                aoiEnabled = true,
                localOnly = false,
                mapEdges = MapEdges.Closed,
            )
        )
    }

    private fun room() = appKoin.get<Game>().gameRoom as? GameRoomImpl

    private fun hasRwppClient() = runCatching {
        io.github.rwpp.api.ApiRuntime.extensionContext.extensionId() == "io.github.rwpp" ||
            Rwml.get()?.manager()?.handles().orEmpty().any { it.isEnabled && it.descriptor().id() == "io.github.rwpp" }
    }.getOrDefault(false)
}

internal object RoomGameModesCodec : PayloadCodec<List<RoomGameMode>> {
    const val MAX_BYTES = 100_000

    override fun encode(value: List<RoomGameMode>): ByteArray {
        require(value.size <= GAME_MODE_SELECTION_LIMIT && value.distinctBy { it.id }.size == value.size)
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).use { out ->
            out.writeShort(value.size)
            for (mode in value) {
                validate(mode)
                out.writeUTF(mode.id)
                out.writeUTF(mode.displayName)
                out.writeBoolean(mode.automatic)
            }
        }
        return buffer.toByteArray()
    }

    override fun decode(payload: ByteArray): List<RoomGameMode> {
        require(payload.size in 2..MAX_BYTES)
        return DataInputStream(ByteArrayInputStream(payload)).use { input ->
            val count = input.readUnsignedShort()
            require(count <= GAME_MODE_SELECTION_LIMIT)
            val ids = HashSet<String>()
            val modes = List(count) {
                RoomGameMode(input.readUTF(), input.readUTF(), input.readBoolean()).also {
                    validate(it)
                    require(ids.add(it.id))
                }
            }
            require(input.available() == 0)
            modes
        }
    }

    private fun validate(mode: RoomGameMode) {
        require(validGameModeId(mode.id) && mode.displayName.length in 1..GAME_MODE_NAME_LIMIT &&
            mode.displayName.none(Char::isISOControl))
    }
}

internal object RwppRoomOptionsCodec : PayloadCodec<RwppRoomOptions> {
    const val MAX_BYTES = 4_500_000

    override fun encode(value: RwppRoomOptions): ByteArray {
        require(value.hybridSync)
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).use { out ->
            val rules = value.rules
            var flags = if (value.aoiEnabled) 1 else 0
            if (rules.recyclingDisabled) flags = flags or 2
            if (rules.holdFireDisabled) flags = flags or 4
            if (rules.surrenderDisabled) flags = flags or 8
            if (value.limitScriptedInput) flags = flags or 16
            if (rules.diplomacyEnabled) flags = flags or 32
            if (rules.alliancesEnabled) flags = flags or 64
            if (rules.allianceDissolveEnabled) flags = flags or 128
            out.writeByte(flags)
            out.writeByte(value.mapEdges.ordinal)
            out.writeFloat(rules.gameSpeed)
            out.writeByte(rules.teamCapMode)
            out.writeByte(rules.teamCapTeams)
            out.writeShort(rules.teamIncomeNumerator)
            out.writeShort(rules.teamIncomeDenominator)
            out.writeShort(rules.vassalEconomyGapPercent)
            out.writeUnits(rules.bannedUnits)
            out.writeUnits(rules.recyclingDisabledUnits)
        }
        return buffer.toByteArray()
    }

    override fun decode(payload: ByteArray): RwppRoomOptions {
        require(payload.size in 18..MAX_BYTES)
        return DataInputStream(ByteArrayInputStream(payload)).use { input ->
            val flags = input.readUnsignedByte()
            val edges = requireNotNull(MapEdges.entries.getOrNull(input.readUnsignedByte()))
            val speed = input.readFloat()
            val capMode = input.readUnsignedByte()
            val capTeams = input.readUnsignedByte()
            val incomeNumerator = input.readUnsignedShort()
            val incomeDenominator = input.readUnsignedShort()
            val gap = input.readUnsignedShort()
            val rules = RwppRoomRules(
                speed, flags and 2 != 0, flags and 4 != 0,
                input.readUnits(), input.readUnits(), surrenderDisabled = flags and 8 != 0,
                diplomacyEnabled = flags and 32 != 0,
                alliancesEnabled = flags and 64 != 0,
                allianceDissolveEnabled = flags and 128 != 0,
                teamCapMode = capMode,
                teamCapTeams = capTeams,
                teamIncomeNumerator = incomeNumerator,
                teamIncomeDenominator = incomeDenominator,
                vassalEconomyGapPercent = gap,
            )
            require(input.available() == 0)
            RwppRoomOptions(true, flags and 1 != 0, edges, rules, limitScriptedInput = flags and 16 != 0)
        }
    }

    private fun DataOutputStream.writeUnits(units: Set<String>) {
        writeShort(units.size)
        units.sorted().forEach(::writeUTF)
    }

    private fun DataInputStream.readUnits(): Set<String> {
        val count = readUnsignedShort()
        require(count <= RwppRoomRules.MAX_UNITS)
        return buildSet(count) { repeat(count) { require(add(readUTF())) } }
    }
}

/** Fixed-length suffix on native registration packet 110, outside the original fields. */
object RwppRoomHello {
    const val MISSING = -1
    const val VERSION = 8
    private const val MAX_REGISTRATION_BYTES = 10_000
    private val magic = byteArrayOf(0x52, 0x57, 0x50, 0x50, 0x52, 0x4d, 0x0d, 0x0a)

    fun append(body: ByteArray): ByteArray = if (parse(body) == MISSING && body.size <= MAX_REGISTRATION_BYTES - magic.size - 1) {
        body + byteArrayOf(VERSION.toByte()) + magic
    } else body

    fun parse(body: ByteArray): Int {
        val start = body.size - magic.size
        if (start < 1 || body.size > MAX_REGISTRATION_BYTES) return MISSING
        for (i in magic.indices) if (body[start + i] != magic[i]) return MISSING
        return body[start - 1].toInt() and 0xff
    }
}
