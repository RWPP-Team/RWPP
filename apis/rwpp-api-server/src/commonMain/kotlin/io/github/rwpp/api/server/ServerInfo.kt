/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

package io.github.rwpp.api.server

import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.mod.Mod
import com.corrodinggames.rts.gameFramework.network.InputNetStream
import com.corrodinggames.rts.game.Team
import io.github.rwpp.api.config.ServerConfig
import io.github.rwpp.api.config.ServerType
import io.github.rwpp.api.coroutines.GameScope
import io.github.rwpp.api.event.EventOwner
import io.github.rwpp.api.game.Game
import io.github.rwpp.api.logging.logger
import io.github.rwpp.api.net.*
import io.github.rwpp.api.net.packets.ServerInfoPackets
import io.github.rwpp.api.net.packets.ServerPacket
import kotlinx.coroutines.launch
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.io.EOFException
import com.corrodinggames.rts.gameFramework.network.Packet as GamePacket

private val log = logger()

/**
 * Reads the server-info answer of one [ServerType.Server] entry.
 *
 * The protocol is specific to RWPP: a server that does not implement it either refuses the
 * connection or never answers, so implementations are expected to fail with an I/O error.
 */
fun interface ServerInfoQuery {
    fun query(config: ServerConfig): ServerPacket.ServerInfoReceivePacket
}

/**
 * Blocking socket implementation of the server-info query.
 *
 * Call it off the game thread. The read is limited to [MAX_ANSWER_BYTES], so a hostile or broken
 * server cannot make the caller allocate an arbitrary buffer.
 */
class SocketServerInfoQuery(
    private val timeoutMillis: Int = DEFAULT_TIMEOUT_MILLIS,
) : ServerInfoQuery {
    override fun query(config: ServerConfig): ServerPacket.ServerInfoReceivePacket {
        val (address, port) = parseServerEndpoint(config.ip, DEFAULT_PORT)
        val endpoint = InetSocketAddress(address, port)
        val query = ServerPacket.ServerInfoGetPacket().toBytes()
        val legacyType = InternalPacketType.PRE_GET_SERVER_INFO_FROM_LIST.type
        try {
            val carrier = CommandCarrierBridge.codec?.guestPacket(Team.grayTeam, legacyType, query)
            if (carrier != null) return query(endpoint, carrier)
        } catch (_: SocketTimeoutException) {
            // A saved server entry may still point to a host running the earlier discovery protocol.
        } catch (_: EOFException) {
            // An earlier host may close when it receives a command before registration.
        }
        return query(endpoint, GamePacket(legacyType).apply { data = query })
    }

    private fun query(endpoint: InetSocketAddress, query: GamePacket): ServerPacket.ServerInfoReceivePacket {
        Socket().use { socket ->
            socket.soTimeout = timeoutMillis
            socket.connect(endpoint, timeoutMillis)

            DataOutputStream(socket.getOutputStream()).apply {
                writeInt(query.data.size)
                writeInt(query.type)
                write(query.data)
                flush()
            }

            val answer = DataInputStream(socket.getInputStream())
            while (true) {
                val size = answer.readInt()
                val type = answer.readInt()
                require(size in 0..MAX_ANSWER_BYTES) { "Invalid server-info answer length: $size" }
                val body = ByteArray(size)
                answer.readFully(body)
                val frame = GamePacket(type).apply { data = body }
                val info = CommandCarrierBridge.codec?.unpack(frame, fromServer = true) ?: frame
                if (info.type == InternalPacketType.RECEIVE_SERVER_INFO_FROM_LIST.type) {
                    return ServerPacket.ServerInfoReceivePacket().apply {
                        readPacket(InputNetStream(DataInputStream(ByteArrayInputStream(info.data))))
                    }
                }
            }
        }
    }

    companion object {
        const val DEFAULT_PORT = DEFAULT_SERVER_PORT
        const val DEFAULT_TIMEOUT_MILLIS = 5000
        const val MAX_ANSWER_BYTES = 65 * 1024
    }
}

/**
 * Describes the room this process hosts.
 *
 * The answer is read from live game state, so implementations must produce it on the game thread.
 * Returning null means the process is not hosting and must stay silent.
 */
fun interface ServerInfoProvider {
    fun describe(): ServerPacket.ServerInfoReceivePacket?
}

/**
 * Builds the server-info answer of [game]'s room, using the enabled mod list of the running game.
 *
 * [productLabel] is the version string shown by the marketing list, for example the product name and
 * game version of the answering build. Returns null when this process is not the room host.
 */
fun serverInfoOfRoom(game: Game, productLabel: String): ServerPacket.ServerInfoReceivePacket? {
    val room = game.gameRoom
    if (!room.isHost) return null
    return ServerPacket.ServerInfoReceivePacket(
        room.localPlayer.name + "'s game",
        room.getPlayers().size,
        room.maxPlayerCount,
        room.selectedMap.mapName,
        "",
        productLabel,
        GameEngine.getInstance().modManager.refreshModList().filterIsInstance<Mod>()
            .filter { it.isEnabled }
            .joinToString(", ") { it.getTitle() ?: it.name.orEmpty() },
        if (game.state.isPlaying()) ServerStatus.InGame else ServerStatus.BattleRoom,
    )
}

/** Answers the server-info query of the multiplayer server list for this process. */
object ServerInfoResponder {
    /**
     * Installs the query listener owned by [owner]. The answer is built and sent on the game thread;
     * a provider that is not hosting returns null and the query is left unanswered.
     */
    fun install(owner: EventOwner, net: Net, provider: ServerInfoProvider): PacketListenerHandle =
        net.registerPacketListener(owner, ServerInfoPackets.QUERY) { client, _ ->
            if (client != null) {
                GameScope.launch {
                    val answer = try {
                        provider.describe()
                    } catch (failure: Throwable) {
                        log.error("Could not describe the hosted server", failure)
                        null
                    }
                    answer?.let { client.sendPacketToClient(it) }
                }
            }
            true
        }
}
