/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.net.impl

import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.gameFramework.CommandControllerCommand
import com.corrodinggames.rts.gameFramework.network.NetworkEngine
import com.corrodinggames.rts.gameFramework.network.OutputNetStream
import com.corrodinggames.rts.gameFramework.network.Packet
import io.github.rwpp.api.game.impl.NativeGameLifecycle
import io.github.rwpp.api.game.impl.NativeRoomOperations
import io.github.rwpp.api.appKoin
import io.github.rwpp.api.net.InternalPacketType
import io.github.rwpp.api.net.Net
import io.github.rwpp.api.net.PacketDirection
import io.github.rwpp.api.net.packets.ModPacket
import io.github.rwpp.api.net.rcnRoomCode
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentLinkedQueue

/** Carries RWPP traffic after an empty native command. The original command fields come first. */
object NativeCommandPayload {
    private const val HOST_COMMANDS = 10
    private const val CLIENT_COMMAND = 20
    private const val MAGIC = 0x52575050434d4431L
    private const val FOOTER_BYTES = 2 * Int.SIZE_BYTES + Long.SIZE_BYTES
    private const val MAX_RELAY_BYTES = 70_000
    private const val MAX_PAYLOAD_BYTES = ModPacket.MAX_MOD_BYTES + 128 * 1024
    private const val MAX_NATIVE_PREFIX = 256

    fun isRcn(network: NetworkEngine): Boolean = if (network.isServer) {
        network.usingRelayServer && rcnRoomCode(network.relayServerAddress) != null
    } else {
        NativeGameLifecycle.isRcnConnection()
    }

    fun blocksModTransfer(network: NetworkEngine, type: Int): Boolean = when (type) {
        ModPacket.MOD_DOWNLOAD_REQUEST, ModPacket.DOWNLOAD_MOD_PACK, ModPacket.MOD_RELOAD_FINISH -> isRcn(network)
        else -> false
    }

    fun pack(network: NetworkEngine, type: Int, payload: ByteArray): Packet {
        if (InternalPacketType.isNative(type)) return Packet(type).apply { data = payload }
        require(!blocksModTransfer(network, type)) { "RCN does not support mod-file transfer" }
        val packet = if (network.isServer) hostPacket(network.nextBlockingFrame, type, payload)
        else guestPacket(network.localTeam ?: Team.grayTeam, type, payload)
        require(!isRcn(network) || packet.data.size <= MAX_RELAY_BYTES) { "The RWPP message exceeds the RCN command limit" }
        return packet
    }

    private fun hostPacket(frame: Int, type: Int, payload: ByteArray): Packet {
        val output = OutputNetStream()
        output.writeInt(frame)
        output.writeInt(0)
        return append(output.createPacket(HOST_COMMANDS), type, payload)
    }

    fun guestPacket(team: Team, type: Int, payload: ByteArray): Packet {
        val output = OutputNetStream()
        val command = CommandControllerCommand(null).apply { this.team = team }
        command.write(output)
        return append(output.createPacket(CLIENT_COMMAND), type, payload)
    }

    private fun append(packet: Packet, type: Int, payload: ByteArray): Packet {
        require(payload.size <= MAX_PAYLOAD_BYTES) { "The RWPP message exceeds the command limit" }
        packet.data = ByteBuffer.allocate(packet.data.size + payload.size + FOOTER_BYTES)
            .put(packet.data).put(payload).putInt(payload.size).putInt(type).putLong(MAGIC).array()
        return packet
    }

    fun isCarrier(packet: Packet, fromServer: Boolean): Boolean = payloadOffset(packet, fromServer) >= 0

    fun isControl(type: Int, bytes: ByteArray, fromServer: Boolean): Boolean {
        if (type != if (fromServer) HOST_COMMANDS else CLIENT_COMMAND) return false
        if (bytes.size < FOOTER_BYTES) return false
        val footer = ByteBuffer.wrap(bytes)
        return footer.getLong(bytes.size - Long.SIZE_BYTES) == MAGIC &&
            footer.getInt(bytes.size - Long.SIZE_BYTES - Int.SIZE_BYTES) != NativeRoomOperations.PACKET_TYPE
    }

    fun unpack(packet: Packet, fromServer: Boolean): Packet? {
        val start = payloadOffset(packet, fromServer)
        if (start < 0) return null
        val end = packet.data.size - FOOTER_BYTES
        return Packet(ByteBuffer.wrap(packet.data).getInt(end + Int.SIZE_BYTES)).apply {
            data = packet.data.copyOfRange(start, end)
            connection = packet.connection
        }
    }

    fun receive(network: NetworkEngine, wire: Packet, queue: ConcurrentLinkedQueue<Packet>): Boolean {
        if (!isCarrier(wire, fromServer = !network.isServer)) return false
        if (isRcn(network) && wire.data.size > MAX_RELAY_BYTES) return true
        val packet = unpack(wire, fromServer = !network.isServer) ?: return false
        if (blocksModTransfer(network, packet.type)) return true
        if (packet.type == NativeRoomOperations.PACKET_TYPE) {
            // Grouped orders keep their place in the game's command queue.
            if (network.isServer && queue.size < 8192) queue.add(packet)
        } else {
            // Control messages must be handled before a subsequent native start on this connection.
            val direction = if (network.isServer) PacketDirection.CLIENT_TO_SERVER else PacketDirection.SERVER_TO_CLIENT
            appKoin.get<Net>().dispatchNativePacket(packet.type, packet.data, packet.connection, direction)
        }
        return true
    }

    private fun payloadOffset(packet: Packet, fromServer: Boolean): Int {
        if (packet.type != if (fromServer) HOST_COMMANDS else CLIENT_COMMAND) return -1
        val bytes = packet.data ?: return -1
        if (bytes.size !in FOOTER_BYTES..(MAX_PAYLOAD_BYTES + MAX_NATIVE_PREFIX + FOOTER_BYTES)) return -1
        val frame = ByteBuffer.wrap(bytes)
        if (frame.getLong(bytes.size - Long.SIZE_BYTES) != MAGIC) return -1
        val footer = bytes.size - FOOTER_BYTES
        val type = frame.getInt(footer + Int.SIZE_BYTES)
        if (type != NativeRoomOperations.PACKET_TYPE && (type <= 0 || InternalPacketType.isNative(type))) return -1
        val length = frame.getInt(footer)
        if (length !in 0..MAX_PAYLOAD_BYTES) return -1
        val offset = bytes.size - FOOTER_BYTES - length
        if (fromServer) return if (offset == 8 && frame.getInt(4) == 0) offset else -1
        return if (offset in 7..MAX_NATIVE_PREFIX && frame.getShort(0).toInt() == 1 && bytes[2] == 'c'.code.toByte() &&
            frame.getInt(3) == offset - 7) offset else -1
    }
}
