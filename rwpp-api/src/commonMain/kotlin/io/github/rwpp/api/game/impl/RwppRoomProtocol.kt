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
import io.github.rwpp.api.net.*
import java.util.WeakHashMap
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

internal object RwppRoomProtocol {
    private val admissionVersions = WeakHashMap<Connection, Int>()
    private val sentOptions = WeakHashMap<Connection, RwppRoomOptions>()

    private val optionsKey = PayloadKey("rwpp:room-options", 4, PacketDirection.SERVER_TO_CLIENT,
        RwppRoomOptionsCodec, maxPayloadBytes = RwppRoomOptionsCodec.MAX_BYTES)

    fun install(owner: EventOwner) {
        NativeRoomOperations.install(owner)
        NativeRoomInputModeration.install(owner)
        val net = appKoin.get<Net>()
        net.payloadRegistry.register(owner, optionsKey) { connection, options ->
            val network = GameEngine.getInstance()?.networkEngine ?: return@register
            if (!network.isServer && connection === network.clientConnection) room()?.setSessionRwppOptions(options)
        }
    }

    fun afterNativeRegistration(network: NetworkEngine, packet: Packet) {
        if (!network.isServer || packet.type != 110 || room()?.rwppOptions?.value?.exclusive != true) return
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
        return when (synchronized(admissionVersions) { admissionVersions[connection] }) {
            RwppRoomHello.VERSION -> null
            null, RwppRoomHello.MISSING -> CommandText.text("rwpp.room.exclusive.required")
            else -> CommandText.text("rwpp.room.exclusive.incompatible")
        }
    }

    fun isAdmitted(connection: Connection) = synchronized(admissionVersions) {
        admissionVersions[connection] == RwppRoomHello.VERSION
    }

    fun broadcastOptions(network: NetworkEngine) {
        for (candidate in network.connections) (candidate as? Connection)?.let(::onPeerPayload)
    }

    fun negotiateRelayPeers(network: NetworkEngine) {
        for (peer in network.connections.filterIsInstance<Connection>()) {
            if (peer.connected && peer.player != null && eligiblePeer(network, peer)) {
                runCatching { appKoin.get<Net>().negotiatePayloadsToClient(peer) }
                    .onFailure { io.github.rwpp.api.logging.logger().warn("Could not negotiate RWPP over RCN", it) }
            }
        }
    }

    private fun eligiblePeer(network: NetworkEngine, peer: Connection): Boolean =
        if (network.usingRelayServer) peer.parent != null else isAdmitted(peer)

    fun onPeerPayload(connection: Connection) {
        val options = room()?.rwppOptions?.value ?: return
        val network = GameEngine.getInstance()?.networkEngine ?: return
        if (!options.hybridSync || !eligiblePeer(network, connection)) return
        val net = appKoin.get<Net>()
        synchronized(sentOptions) {
            if (sentOptions[connection] == options || !net.supportsPayload(connection, optionsKey)) return
            runCatching { net.sendPayloadToClient(connection, optionsKey, options) }
                .onSuccess {
                    val first = sentOptions.put(connection, options) == null
                    if (first) io.github.rwpp.api.game.mode.RoomFeatureProtocol.sendSnapshot(connection)
                }
        }
    }

    private fun room() = appKoin.get<Game>().gameRoom as? GameRoomImpl

    private fun hasRwppClient() = runCatching {
        Rwml.get()?.manager()?.handles().orEmpty().any { it.isEnabled && it.descriptor().id() == "io.github.rwpp" }
    }.getOrDefault(false)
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
            out.writeByte(flags)
            out.writeByte(value.mapEdges.ordinal)
            out.writeFloat(rules.gameSpeed)
            out.writeUnits(rules.bannedUnits)
            out.writeUnits(rules.recyclingDisabledUnits)
        }
        return buffer.toByteArray()
    }

    override fun decode(payload: ByteArray): RwppRoomOptions {
        require(payload.size in 10..MAX_BYTES)
        return DataInputStream(ByteArrayInputStream(payload)).use { input ->
            val flags = input.readUnsignedByte()
            require(flags in 0..31)
            val edges = requireNotNull(MapEdges.entries.getOrNull(input.readUnsignedByte()))
            val rules = RwppRoomRules(input.readFloat(), flags and 2 != 0, flags and 4 != 0,
                input.readUnits(), input.readUnits(), surrenderDisabled = flags and 8 != 0)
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
internal object RwppRoomHello {
    const val MISSING = -1
    const val VERSION = 6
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
