package io.github.rwpp.api.game.mode

import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.network.Connection
import io.github.rwpp.api.appKoin
import io.github.rwpp.api.coroutines.GameScope
import io.github.rwpp.api.event.EventOwner
import io.github.rwpp.api.event.GlobalEventChannel
import io.github.rwpp.api.event.events.DisconnectEvent
import io.github.rwpp.api.event.events.PlayerLeaveEvent
import io.github.rwpp.api.event.events.RoomReturnedEvent
import io.github.rwpp.api.game.Game
import io.github.rwpp.api.game.GameRoom
import io.github.rwpp.api.game.impl.RwppRoomProtocol
import io.github.rwpp.api.net.*
import java.io.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class RoomFeatureKey(val id: String, val version: Int = 1) {
    init {
        require(PayloadKey.isValidNamespace(id))
        require(version in 1..PayloadKey.MAX_SCHEMA_VERSION)
    }
}

data class RoomFeatureRow(val label: String, val value: String)

data class RoomFeatureAction(val id: String, val label: String) {
    init { require(id.length in 1..48 && id.all { it.isLetterOrDigit() || it == '_' || it == '-' }) }
}

/** Declarative display interpreted by the standard RWPP client. Use rows for scores and status. */
data class RoomFeatureBoard(
    val title: String,
    val rows: List<RoomFeatureRow> = emptyList(),
    val notice: String = "",
    val actions: List<RoomFeatureAction> = emptyList(),
) {
    init {
        require(title.length in 1..120 && notice.length <= 512)
        require(rows.size <= 16 && rows.all { it.label.length <= 120 && it.value.length <= 120 })
        require(actions.size <= 8 && actions.map { it.id }.distinct().size == actions.size)
        require(actions.all { it.label.length in 1..120 })
    }
}

/** A feature registered by an active host mode. Pass a player to deliver a private board. */
interface HostedRoomFeature : AutoCloseable {
    fun publish(board: RoomFeatureBoard, player: Team? = null)
}

class RoomFeatureSession internal constructor(private val room: GameRoom) {
    private val displayed = MutableStateFlow<Map<RoomFeatureKey, RoomFeatureBoard>>(emptyMap())
    val boards: StateFlow<Map<RoomFeatureKey, RoomFeatureBoard>> = displayed.asStateFlow()
    private val hosted = LinkedHashMap<RoomFeatureKey, HostFeature>()

    private class HostFeature(val action: (Team, String) -> Unit) {
        var public: RoomFeatureBoard? = null
        val private = HashMap<Team, RoomFeatureBoard>()
        val lastAction = HashMap<Team, Long>()
    }

    internal fun register(key: RoomFeatureKey, owner: EventOwner, handleAction: (Team, String) -> Unit): HostedRoomFeature {
        check(room.isHost && room.rwppOptions.value.exclusive) { "Room features require an RWPP exclusive host" }
        val feature = HostFeature(handleAction)
        synchronized(hosted) {
            check(hosted.size < MAX_FEATURES && hosted.keys.none { it.id == key.id }) { "Room feature already registered or capacity exceeded: $key" }
            hosted[key] = feature
        }
        return owner.own(object : HostedRoomFeature {
            override fun publish(board: RoomFeatureBoard, player: Team?) = synchronized(hosted) {
                check(hosted[key] === feature)
                check(room.isHost && room.rwppOptions.value.exclusive)
                val snapshot = board.copy(rows = board.rows.toList(), actions = board.actions.toList())
                val previous = if (player == null) feature.public.also { feature.public = snapshot }
                    else feature.private.put(player, snapshot)
                if (previous != snapshot) {
                    if (player == null || player === room.localPlayer) {
                        updateDisplayed(key, feature.private[room.localPlayer] ?: feature.public)
                    }
                    RoomFeatureProtocol.sendToPeers { connection ->
                        if (player != null && connection.player !== player) null
                        else RoomFeatureUpdate(key, feature.private[connection.player] ?: feature.public)
                    }
                }
            }

            override fun close() = synchronized(hosted) {
                if (hosted[key] === feature) {
                    hosted.remove(key)
                    updateDisplayed(key, null)
                    if (room.isHost && room.rwppOptions.value.exclusive) {
                        RoomFeatureProtocol.sendToPeers { RoomFeatureUpdate(key, null) }
                    }
                }
            }
        })
    }

    fun requestAction(key: RoomFeatureKey, action: String) {
        if (boards.value[key]?.actions?.none { it.id == action } != false) return
        if (room.isHost) {
            GameScope.launch { handleAction(room.localPlayer, RoomFeatureRequest(key, action)) }
        } else if (room.rwppOptions.value.exclusive) {
            RoomFeatureProtocol.request(RoomFeatureRequest(key, action))
        }
    }

    internal fun handleAction(player: Team, message: RoomFeatureRequest) {
        val callback = synchronized(hosted) {
            if (!room.isHost || !room.rwppOptions.value.exclusive || room.getPlayers().none { it === player }) return
            val entry = hosted[message.key] ?: return
            val board = entry.private[player] ?: entry.public ?: return
            if (board.actions.none { it.id == message.action }) return
            val now = System.nanoTime()
            if (entry.lastAction[player]?.let { now - it < 200_000_000L } == true) return
            entry.lastAction[player] = now
            entry.action
        }
        callback(player, message.action)
    }

    internal fun sendSnapshot(connection: Connection) = synchronized(hosted) {
        for ((key, state) in hosted) {
            val board = state.private[connection.player] ?: state.public ?: continue
            RoomFeatureProtocol.send(connection, RoomFeatureUpdate(key, board))
        }
    }

    internal fun clearPlayer(player: Team) = synchronized(hosted) {
        hosted.values.forEach { it.private.remove(player); it.lastAction.remove(player) }
    }

    internal fun clearMatch() = synchronized(hosted) {
        for (feature in hosted.values) {
            feature.public = null
            feature.private.clear()
            feature.lastAction.clear()
        }
        displayed.value = emptyMap()
    }

    internal fun updateDisplayed(key: RoomFeatureKey, board: RoomFeatureBoard?) = synchronized(displayed) {
        val current = displayed.value
        if (board == null) displayed.value = current - key
        else if (key in current || current.size < MAX_FEATURES) displayed.value = current + (key to board)
    }

    private companion object { const val MAX_FEATURES = 32 }
}

internal data class RoomFeatureUpdate(val key: RoomFeatureKey, val board: RoomFeatureBoard?)
internal data class RoomFeatureRequest(val key: RoomFeatureKey, val action: String)

internal object RoomFeatureProtocol {
    private val updateKey = PayloadKey("rwpp:room-feature-state", 1, PacketDirection.SERVER_TO_CLIENT,
        featureCodec<RoomFeatureUpdate>(
            write = {
                writeKey(it.key)
                val board = it.board
                writeBoolean(board != null)
                if (board != null) {
                    writeUTF(board.title)
                    writeUTF(board.notice)
                    writeByte(board.rows.size)
                    for (row in board.rows) { writeUTF(row.label); writeUTF(row.value) }
                    writeByte(board.actions.size)
                    for (action in board.actions) { writeUTF(action.id); writeUTF(action.label) }
                }
            },
            read = {
                val key = readKey()
                val board = if (readBoolean()) {
                    val title = readUTF()
                    val notice = readUTF()
                    val rows = List(readUnsignedByte().also { require(it <= 16) }) { RoomFeatureRow(readUTF(), readUTF()) }
                    val actions = List(readUnsignedByte().also { require(it <= 8) }) { RoomFeatureAction(readUTF(), readUTF()) }
                    RoomFeatureBoard(title, rows, notice, actions)
                } else null
                RoomFeatureUpdate(key, board)
            },
        ), maxPayloadBytes = 32 * 1024)
    private val requestKey = PayloadKey("rwpp:room-feature-action", 1, PacketDirection.CLIENT_TO_SERVER,
        featureCodec<RoomFeatureRequest>({ writeKey(it.key); writeUTF(it.action) }, {
            RoomFeatureRequest(readKey(), readUTF().also { require(it.length in 1..48) })
        }), maxPayloadBytes = 512)

    fun install(owner: EventOwner) {
        val net = appKoin.get<Net>()
        net.payloadRegistry.register(owner, updateKey) { connection, message ->
            val network = GameEngine.getInstance()?.networkEngine ?: return@register
            val room = appKoin.get<Game>().gameRoom
            if (!network.isServer && connection === network.clientConnection && room.rwppOptions.value.exclusive) {
                room.features?.updateDisplayed(message.key, message.board)
            }
        }
        net.payloadRegistry.register(owner, requestKey) { connection, message ->
            val peer = connection ?: return@register
            val player = peer.player ?: return@register
            GameScope.launch {
                if (peer.connected && peer.player === player && RwppRoomProtocol.isAdmitted(peer)) {
                    runCatching { session()?.handleAction(player, message) }
                        .onFailure { io.github.rwpp.api.logging.logger().warn("Room feature action failed", it) }
                }
            }
        }
        GlobalEventChannel.filter(RoomReturnedEvent::class).subscribeAlways(owner) {
            val room = appKoin.get<Game>().gameRoom
            room.gameModes.releaseMatchResources()
            room.features?.clearMatch()
        }
        GlobalEventChannel.filter(DisconnectEvent::class).subscribeAlways(owner) { session()?.clearMatch() }
        GlobalEventChannel.filter(PlayerLeaveEvent::class).subscribeAlways(owner) { event ->
            event.player?.let { session()?.clearPlayer(it) }
        }
    }

    fun sendSnapshot(connection: Connection) { session()?.sendSnapshot(connection) }

    fun request(message: RoomFeatureRequest) {
        val net = appKoin.get<Net>()
        if (net.supportsPayload(null, requestKey)) net.sendPayloadToServer(requestKey, message)
    }

    fun sendToPeers(message: (Connection) -> RoomFeatureUpdate?) {
        val network = GameEngine.getInstance()?.networkEngine ?: return
        if (!network.isServer) return
        for (peer in network.connections.filterIsInstance<Connection>()) {
            if (peer.connected && RwppRoomProtocol.isAdmitted(peer)) message(peer)?.let { send(peer, it) }
        }
    }

    fun send(peer: Connection, message: RoomFeatureUpdate) {
        val net = appKoin.get<Net>()
        if (net.supportsPayload(peer, updateKey)) runCatching { net.sendPayloadToClient(peer, updateKey, message) }
    }

    private fun session() = appKoin.get<Game>().gameRoom.features

    private fun DataOutputStream.writeKey(key: RoomFeatureKey) { writeUTF(key.id); writeShort(key.version) }
    private fun DataInputStream.readKey() = RoomFeatureKey(readUTF(), readUnsignedShort())

    private fun <T : Any> featureCodec(write: DataOutputStream.(T) -> Unit, read: DataInputStream.() -> T) =
        object : PayloadCodec<T> {
            override fun encode(value: T): ByteArray {
                val bytes = ByteArrayOutputStream()
                DataOutputStream(bytes).use { write(it, value) }
                return bytes.toByteArray()
            }

            override fun decode(payload: ByteArray): T = DataInputStream(ByteArrayInputStream(payload)).use {
                read(it).also { _ -> require(it.available() == 0) }
            }
        }
}
