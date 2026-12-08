/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.game.impl

import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.network.Connection
import com.corrodinggames.rts.gameFramework.network.NetworkEngine
import io.github.rwpp.api.appKoin
import io.github.rwpp.api.command.CommandText
import io.github.rwpp.api.event.EventOwner
import io.github.rwpp.api.event.GlobalEventChannel
import io.github.rwpp.api.event.events.DisconnectEvent
import io.github.rwpp.api.event.events.RoomReturnedEvent
import io.github.rwpp.api.game.Game
import io.github.rwpp.api.logging.logger

object NativeRoomInputModeration {
    private val match = MatchInputModeration<Team>()
    private const val WARNING_PREFIX = "[RWPP:INPUT_LIMIT] "

    fun install(owner: EventOwner) {
        GlobalEventChannel.filter(RoomReturnedEvent::class).subscribeAlways(owner) { match.clear() }
        GlobalEventChannel.filter(DisconnectEvent::class).subscribeAlways(owner) { match.clear() }
    }

    /** Native command replies are system chat (packet 141), with no player name or seat ID. */
    fun consumeWarning(network: NetworkEngine, sender: String?, color: Int, message: String?): Boolean {
        if (sender != null || color != -1 || message?.startsWith(WARNING_PREFIX) != true || !network.gameStarted) return false
        if (!network.isServer) {
            GameEngine.getInstance().showMessageBox(
                CommandText.text("rwpp.room.inputLimit.title"), CommandText.text("rwpp.room.inputLimit.warning"),
            )
        }
        return true
    }

    fun enabled(network: NetworkEngine): Boolean = network.isServer && network.gameStarted &&
        appKoin.get<Game>().gameRoom.rwppOptions.value.limitScriptedInput

    fun admit(network: NetworkEngine, peer: Connection, now: Long = System.nanoTime()): Boolean {
        if (!enabled(network)) return true
        val player = peer.player ?: return false
        if (!peer.connected || !peer.isOpen || !network.connections.contains(peer) || player.isSpectator) return false
        return when (match.check(player, now)) {
            MatchInputModeration.Decision.ALLOW -> true
            MatchInputModeration.Decision.DROP -> false
            MatchInputModeration.Decision.WARN -> {
                runCatching {
                    network.sendCommandError(WARNING_PREFIX + CommandText.text("rwpp.room.inputLimit.warning"), peer)
                }
                    .onFailure {
                        match.warningFailed(player)
                        logger().warn("Could not send match input warning", it)
                    }
                false
            }
            MatchInputModeration.Decision.KICK -> {
                val reason = CommandText.text("rwpp.room.inputLimit.kicked")
                for (connection in network.connections.filterIsInstance<Connection>()) {
                    if (connection.player !== player || !connection.connected) continue
                    network.sendKick(connection, reason)
                    connection.sendKickWithReason(reason)
                }
                false
            }
        }
    }

    fun isKicked(player: Team?): Boolean = player != null && match.isKicked(player)

    fun reconnectRejection(player: Team?): String? {
        val network = GameEngine.getInstance()?.networkEngine ?: return null
        // The native registration has already matched the reconnecting client ID to its original seat.
        return if (network.isServer && network.gameStarted && isKicked(player)) {
            CommandText.text("rwpp.room.inputLimit.kicked")
        } else null
    }
}
