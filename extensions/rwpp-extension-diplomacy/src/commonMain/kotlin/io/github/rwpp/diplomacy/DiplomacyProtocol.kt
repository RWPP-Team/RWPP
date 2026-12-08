/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

package io.github.rwpp.diplomacy

import com.corrodinggames.rts.gameFramework.network.Connection
import io.github.rwpp.api.appKoin
import io.github.rwpp.api.coroutines.GameScope
import io.github.rwpp.api.event.EventOwner
import io.github.rwml.api.Rwml
import io.github.rwpp.api.game.Game
import io.github.rwpp.api.net.Net
import io.github.rwpp.api.net.PacketDirection
import io.github.rwpp.api.net.PayloadCodec
import io.github.rwpp.api.net.PayloadKey
import kotlinx.coroutines.launch

/** Wire keys shared by host and guest. Version bumps must match on both sides. */
internal object DiplomacyProtocol {
    private object SnapshotCodec : PayloadCodec<ByteArray> {
        override fun encode(value: ByteArray): ByteArray = value
        override fun decode(payload: ByteArray): ByteArray = payload
    }

    val snapshotKey = PayloadKey("rwpp:diplomacy-snapshot", 1, PacketDirection.SERVER_TO_CLIENT, SnapshotCodec, 512 * 1024)
    val territoryKey = PayloadKey("rwpp:diplomacy-territory", 2, PacketDirection.SERVER_TO_CLIENT, SnapshotCodec, 512 * 1024)
    val requestKey = PayloadKey("rwpp:diplomacy-request", 2, PacketDirection.CLIENT_TO_SERVER, SnapshotCodec, 4 * 1024)
    private val chatKey = PayloadKey("rwpp:diplomacy-chat", 1, PacketDirection.SERVER_TO_CLIENT, SnapshotCodec, 512)

    fun install(owner: EventOwner) {
        val net = appKoin.get<Net>()
        net.payloadRegistry.register(owner, chatKey) { connection, bytes ->
            val endpoint = DiplomacyRuntime.clientOrNull() ?: return@register
            if (!endpoint.isCurrentConnection(connection)) return@register
            val fields = bytes.decodeToString().split('\u0000', limit = 3)
            if (fields.size != 3 || !fields[0].startsWith("rwpp.diplomacy.")) return@register
            GameScope.launch {
                if (DiplomacyRuntime.clientOrNull() === endpoint) showChat(endpoint.game, fields[0], fields[1], fields[2])
            }
        }
        net.payloadRegistry.register(owner, snapshotKey) { connection, bytes ->
            DiplomacyRuntime.clientOrNull()?.onSnapshot(connection, bytes)
        }
        net.payloadRegistry.register(owner, territoryKey) { connection, bytes ->
            DiplomacyRuntime.clientOrNull()?.onTerritory(connection, bytes)
        }
        net.payloadRegistry.register(owner, requestKey) { connection, bytes ->
            val endpoint = DiplomacyRuntime.hostOrNull() ?: return@register
            val player = connection?.player ?: return@register
            GameScope.launch {
                if (connection.player === player && DiplomacyRuntime.hostOrNull() === endpoint) endpoint.onRequest(connection, bytes)
            }
        }
    }

    fun sendSnapshot(connection: Connection, bytes: ByteArray): Boolean {
        val net = appKoin.get<Net>()
        if (!net.supportsPayload(connection, snapshotKey)) return false
        return runCatching { net.sendPayloadToClient(connection, snapshotKey, bytes) }.isSuccess
    }

    fun sendTerritory(connection: Connection, bytes: ByteArray): Boolean {
        val net = appKoin.get<Net>()
        if (!net.supportsPayload(connection, territoryKey)) return false
        return runCatching { net.sendPayloadToClient(connection, territoryKey, bytes) }.isSuccess
    }

    fun sendChat(connection: Connection, key: String, status: String, peer: String) {
        val net = appKoin.get<Net>()
        if (net.supportsPayload(connection, chatKey)) {
            net.sendPayloadToClient(connection, chatKey, "$key\u0000$status\u0000$peer".encodeToByteArray())
        }
    }

    fun showChat(game: Game, key: String, status: String, peer: String) {
        val messages = Rwml.get().ui().messages()
        val subject = messages.text(key)
        val state = messages.text("rwpp.diplomacy.status.$status")
        val color = when (status) {
            "failed", "declined" -> 0xffff8994
            "pending", "incoming" -> 0xffffd76f
            "accepted" -> 0xff90f0a6
            else -> when (key.substringAfterLast('.')) {
                "war" -> 0xffff8994
                "freeze" -> 0xffa3d8ff
                "unfreeze" -> 0xffffcc88
                "transferArea", "handoverAi", "territory" -> 0xff8dbbff
                "sharedControl" -> 0xff82eaff
                "economy", "tribute" -> 0xffb9ee78
                else -> 0xffe3eefb
            }
        }
        game.gameRoom.sendMessageToPlayer(null, messages.text("rwpp.diplomacy.hud.actions"),
            if (peer.isBlank()) "$subject: $state" else "$subject: $state · $peer", color.toInt())
    }

    fun request(bytes: ByteArray) {
        val net = appKoin.get<Net>()
        if (net.supportsPayload(null, requestKey)) {
            runCatching { net.sendPayloadToServer(requestKey, bytes) }
        }
    }
}
