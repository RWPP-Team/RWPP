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
import io.github.rwpp.api.aoi.api.runtime.ProtectedSessionBridge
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
import io.github.rwpp.api.net.impl.NativeCommandPayload
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.WeakHashMap

object RwppRoomProtocol {
    /** Same session boundary as NativeMapEdges. Read directly on the simulation thread. */
    @Volatile var movementOptions = RwppRoomOptions()
        internal set
    private val registrations = WeakHashMap<Connection, RwppRoomHello>()
    private val admitted = WeakHashMap<Connection, Boolean>()
    private val sentOptions = WeakHashMap<Connection, RwppRoomOptions>()
    private val sentModes = WeakHashMap<Connection, List<RoomGameMode>>()
    private val lastForcedSyncNanos = WeakHashMap<Connection, Long>()
    private const val PEER_FORCED_SYNC_COOLDOWN_NANOS = 750_000_000L

    internal val optionsKey = PayloadKey("rwpp:room-options", 6, PacketDirection.SERVER_TO_CLIENT,
        RwppRoomOptionsCodec, maxPayloadBytes = RwppRoomOptionsCodec.MAX_BYTES)
    private val modesKey = PayloadKey("rwpp:room-game-modes", 1, PacketDirection.SERVER_TO_CLIENT,
        RoomGameModesCodec, maxPayloadBytes = RoomGameModesCodec.MAX_BYTES)

    fun install(owner: EventOwner) {
        NativeRoomOperations.install(owner)
        NativeRoomInputModeration.install(owner)
        val net = appKoin.get<Net>()
        RoomWorldSync.install(owner, net)
        ModWorldSync.install(owner, net)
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

    private fun requiredRoutes() = appKoin.get<Net>().payloadRegistry.registrationCapabilities(
        buildList {
            addAll(ProtectedSessionBridge.current.admissionKeys)
            add(optionsKey)
            add(RoomWorldSync.key)
            if (!movementOptions.aoiEnabled) add(ModWorldSync.key)
        }
    )

    fun beforeNativeSend(network: NetworkEngine, packet: Packet) {
        if (network.isServer || packet.type != 110) return
        val version = clientVersion() ?: return
        val body = packet.data ?: return
        val routes = requiredRoutes() ?: byteArrayOf()
        packet.data = if (isRcnRoomQuery(network.queryString) || NativeCommandPayload.isRcn(network)) {
            RwppRoomHello.encodeRelay(body, version, routes)
        } else {
            RwppRoomHello.append(body, version, routes)
        }
    }

    fun onNativePacketStarting(network: NetworkEngine, packet: Packet) {
        if (!network.isServer || packet.type != 110) return
        val connection = packet.connection ?: return
        val body = packet.data ?: return
        val relay = connection.parent != null && NativeCommandPayload.isRcn(network)
        val registration = if (relay) RwppRoomHello.decodeRelay(body) else null
        if (registration != null) packet.data = registration.first
        if (room()?.rwppOptions?.value?.exclusive != true) return
        val hello = if (relay) registration?.second else RwppRoomHello.parse(body)
        synchronized(registrations) {
            if (hello == null) registrations.remove(connection) else registrations[connection] = hello
        }
    }

    // Called by onPlayerJoining before the engine assigns a slot, including reconnects.
    fun admissionRejection(connection: Connection): String? {
        if (room()?.rwppOptions?.value?.exclusive != true) return null
        val hello = synchronized(registrations) { registrations.remove(connection) }
        val version = clientVersion() ?: return CommandText.text("rwpp.room.exclusive.hostUnavailable")
        if (hello == null) return CommandText.text("rwpp.room.exclusive.required", version)
        if (hello.version != version) {
            return CommandText.text("rwpp.room.exclusive.incompatibleVersion", hello.version, version)
        }
        val routes = requiredRoutes()
        if (routes == null || !hello.supports(routes)) {
            return CommandText.text("rwpp.room.exclusive.incompatibleBuild", version)
        }
        // Seed only our own validated control frame. Optional extensions are advertised after registration.
        appKoin.get<Net>().payloadRegistry.dispatchEnvelope(routes, connection, PacketDirection.CLIENT_TO_SERVER, true)
        synchronized(admitted) { admitted[connection] = true }
        return null
    }

    fun isAdmitted(connection: Connection) = synchronized(admitted) { admitted[connection] == true }

    fun broadcastOptions(network: NetworkEngine) {
        for (peer in network.connections) if (peer is Connection && peer.connected && peer.player != null) {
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

    fun eligiblePeer(network: NetworkEngine, peer: Connection): Boolean =
        (!network.usingRelayServer || peer.parent != null) && isAdmitted(peer)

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

    private fun clientVersion(): String? = Rwml.get()?.manager()?.handles().orEmpty()
        .firstOrNull { it.isEnabled && it.descriptor().id() == "io.github.rwpp" }
        ?.descriptor()?.version()?.takeIf(RwppRoomHello::validVersion)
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

/** Native registration (110). Release versions and wire schemas are independent. */
internal class RwppRoomHello private constructor(
    val version: String,
    private val protocol: Int,
    private val routeDigest: ByteArray,
) {
    fun supports(expected: ByteArray) = protocol == VERSION && routeDigest.contentEquals(digest(expected))

    companion object {
        const val VERSION = 9
        private const val MAX_REGISTRATION_BYTES = 10_000
        private val magic = byteArrayOf(0x52, 0x57, 0x50, 0x50, 0x4a, 0x4e, 0x0d, 0x0a)
        private val release = Regex("[A-Za-z0-9][A-Za-z0-9._+~-]{0,95}")
        fun validVersion(value: String) = release.matches(value)

        private fun digest(routes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(routes)

        // RCN rebuilds 110 from its native fields. Restore gameTitle (Connection.packageName)
        // before native dispatch so other join hooks see the original package name.
        private const val MARKER = ";RWPP/"
        private val relaySuffix = Regex("([0-9]{1,3})/(${release.pattern})/([0-9a-f]{64})")

        fun encodeRelay(body: ByteArray, version: String, routes: ByteArray): ByteArray {
            if (!validVersion(version)) return body
            val field = titleField(body) ?: return body
            if (MARKER in field.title) return body
            val suffix = "$MARKER$VERSION/$version/${digest(routes).toHexString()}"
            if (body.size + suffix.length > MAX_REGISTRATION_BYTES) return body
            return field.replace(body, field.title + suffix)
        }

        fun decodeRelay(body: ByteArray): Pair<ByteArray, RwppRoomHello>? {
            val field = titleField(body) ?: return null
            val start = field.title.indexOf(MARKER)
            if (start < 0) return null
            val suffix = relaySuffix.matchEntire(field.title.substring(start + MARKER.length)) ?: return null
            val (protocol, version, hash) = suffix.destructured
            val original = field.replace(body, field.title.substring(0, start))
            return original to RwppRoomHello(version, protocol.toInt(), hash.hexToByteArray())
        }

        private class TitleField(val title: String, val start: Int, val end: Int) {
            fun replace(body: ByteArray, value: String): ByteArray {
                val buffer = ByteArrayOutputStream(body.size + value.length - title.length)
                DataOutputStream(buffer).use {
                    it.write(body, 0, start)
                    it.writeUTF(value)
                    it.write(body, end, body.size - end)
                }
                return buffer.toByteArray()
            }
        }

        private fun titleField(body: ByteArray): TitleField? {
            if (body.size > MAX_REGISTRATION_BYTES) return null
            return try {
                with(DataInputStream(ByteArrayInputStream(body))) {
                    if (readUTF() != "com.corrodinggames.rts" || readInt() != 5) return null
                    readInt() // game version
                    readInt() // version code
                    readUTF() // player name
                    if (readBoolean()) readUTF() // optional password hash
                    val start = body.size - available()
                    val title = readUTF()
                    val end = body.size - available()
                    readUTF() // client ID
                    readInt() // checksum
                    readUTF() // integrity response
                    readUTF() // extra challenge
                    TitleField(title, start, end)
                }
            } catch (_: IOException) {
                null
            }
        }

        fun append(body: ByteArray, version: String, routes: ByteArray): ByteArray {
            if (!validVersion(version) || parse(body) != null) return body
            val size = 1 + version.length + routes.size
            if (size > MAX_REGISTRATION_BYTES - body.size - magic.size - 3) return body
            val buffer = ByteArrayOutputStream(body.size + size + magic.size + 3)
            DataOutputStream(buffer).use {
                it.write(body)
                it.writeByte(version.length)
                it.writeBytes(version)
                it.write(routes)
                it.writeShort(size)
                it.writeByte(VERSION)
                it.write(magic)
            }
            return buffer.toByteArray()
        }

        fun parse(body: ByteArray): RwppRoomHello? {
            val end = body.size - magic.size - 3
            if (end < 2 || body.size > MAX_REGISTRATION_BYTES) return null
            for (i in magic.indices) if (body[end + 3 + i] != magic[i]) return null
            val size = ((body[end].toInt() and 255) shl 8) or (body[end + 1].toInt() and 255)
            if (size !in 2..end) return null
            val start = end - size
            val length = body[start].toInt() and 255
            if (length !in 1..96 || length >= size) return null
            val version = String(body, start + 1, length, Charsets.US_ASCII)
            if (!validVersion(version)) return null
            return RwppRoomHello(version, body[end + 2].toInt() and 255, digest(body.copyOfRange(start + 1 + length, end)))
        }
    }
}
