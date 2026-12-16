/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.game.impl

import com.corrodinggames.rts.game.units.AttackMode
import com.corrodinggames.rts.gameFramework.CommandControllerCommand
import io.github.rwpp.api.aoi.core.ClientCommand
import io.github.rwpp.api.aoi.core.ClientMessage
import io.github.rwpp.api.aoi.core.CommandKind
import io.github.rwpp.api.aoi.core.WireCodec
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.WeakHashMap

/** Identifies one RWPP gesture or automatic operation across its native commands. */
enum class RwppCommandOperation(val maxOrders: Int) {
    Production(32), AssistedMove(29), TargetedSalvo(1), RallyRoute(29), ConstructionAssist(32), TransportLoad(32), HoldFire(1), ReverseMove(1);

    fun track(commands: List<CommandControllerCommand>) {
        if (commands.isEmpty()) return
        require(commands.size <= maxOrders)
        val batch = CommandOperation(this, commands.size)
        synchronized(commandOperations) {
            commands.forEach { commandOperations[it] = batch }
        }
    }
}

class CommandOperation(val kind: RwppCommandOperation, val size: Int)

private val commandOperations = WeakHashMap<CommandControllerCommand, CommandOperation>()
fun CommandControllerCommand.rwppOperation(): CommandOperation? =
    synchronized(commandOperations) { commandOperations[this] }

data class RwppOperationPacket(
    val kind: RwppCommandOperation,
    val orders: List<ClientCommand>,
    val nativeIds: List<Long> = emptyList(),
) {
    fun valid(): Boolean {
        if (orders.size !in 1..kind.maxOrders || nativeIds.size > MAX_IDS ||
            nativeIds.any { it <= 0 } || nativeIds.distinct().size != nativeIds.size
        ) return false
        val first = orders.first()
        if (first.sequence !in 0..Long.MAX_VALUE - orders.size ||
            orders.withIndex().any { (i, order) ->
                order.sequence != first.sequence + i || order.unitHandles.size !in 1..256 ||
                    (order.attackMode != null && kind != RwppCommandOperation.HoldFire) ||
                    !order.x.isFinite() || !order.y.isFinite() ||
                    order.actionId?.let { it.isBlank() || it.toByteArray(Charsets.UTF_8).size > 128 } == true ||
                    order.unitHandles.any { it <= 0 || (nativeIds.isNotEmpty() && it > nativeIds.size) } ||
                    order.unitHandles.distinct().size != order.unitHandles.size ||
                    order.targetHandle?.let { it <= 0 || (nativeIds.isNotEmpty() && it > nativeIds.size) } == true
            }
        ) return false
        return when (kind) {
            RwppCommandOperation.Production ->
                orders.all {
                    it.kind == CommandKind.ACTION && !it.actionId.isNullOrEmpty() && it.targetHandle == null &&
                        it.x == 0f && it.y == 0f
                } && orders.groupingBy { it.actionId to it.cancel }.eachCount().values.all { it <= 10 }
            RwppCommandOperation.AssistedMove ->
                orders.size >= 2 && first.kind == CommandKind.MOVE && first.unitHandles.size == 1 &&
                    orders.withIndex().all { (i, order) ->
                        order.unitHandles == first.unitHandles && order.queued == (i != 0) && !order.cancel &&
                            when (order.kind) {
                                CommandKind.MOVE -> order.targetHandle == null && order.actionId == null
                                CommandKind.BUILD -> order.targetHandle == null && !order.actionId.isNullOrEmpty()
                                CommandKind.REPAIR -> order.targetHandle != null && order.actionId == null
                                else -> false
                            }
                    }
            RwppCommandOperation.TargetedSalvo ->
                first.kind == CommandKind.ACTION_POINT && !first.actionId.isNullOrEmpty() &&
                    first.targetHandle == null && !first.cancel
            RwppCommandOperation.RallyRoute ->
                if (first.kind == CommandKind.RALLY) orders.size == 1 && first.isPositionOrder()
                else first.unitHandles.size == 1 && orders.all {
                    it.kind == CommandKind.MOVE && it.queued && it.unitHandles == first.unitHandles && it.isPositionOrder()
                }
            RwppCommandOperation.ConstructionAssist -> orders.all {
                it.kind == CommandKind.REPAIR && it.queued && it.isTargetOrder()
            }
            RwppCommandOperation.TransportLoad -> orders.all {
                it.kind == CommandKind.LOAD && it.isTargetOrder()
            }
            RwppCommandOperation.HoldFire -> first.kind == CommandKind.ATTACK_MODE && first.isPositionOrder() &&
                first.x == 0f && first.y == 0f &&
                (first.attackMode == AttackMode.holdFire.ordinal || first.attackMode == AttackMode.onlyInRange.ordinal)
            RwppCommandOperation.ReverseMove -> first.kind == CommandKind.REVERSE_MOVE && first.isPositionOrder()
        }
    }

    private fun ClientCommand.isPositionOrder() = actionId == null && targetHandle == null && !cancel
    private fun ClientCommand.isTargetOrder() = actionId == null && targetHandle != null && !cancel && x == 0f && y == 0f

    companion object {
        const val MAX_IDS = 512
        const val MAX_BYTES = 48 * 1024
        private const val MAX_ORDER_BYTES = 1200

        fun encode(packet: RwppOperationPacket): ByteArray {
            require(packet.valid())
            val bytes = ByteArrayOutputStream()
            DataOutputStream(bytes).use { out ->
                out.writeByte(packet.kind.ordinal)
                out.writeByte(packet.orders.size)
                out.writeLong(packet.orders.first().sequence)
                out.writeShort(packet.nativeIds.size)
                packet.nativeIds.forEach(out::writeLong)
                for (order in packet.orders) {
                    val data = WireCodec.encodeCommand(order)
                    out.writeShort(data.size)
                    out.write(data)
                }
            }
            return bytes.toByteArray().also { require(it.size <= MAX_BYTES) }
        }

        fun decode(bytes: ByteArray): RwppOperationPacket {
            require(bytes.size in 12..MAX_BYTES)
            return DataInputStream(bytes.inputStream()).use { input ->
                val kind = RwppCommandOperation.entries.getOrNull(input.readUnsignedByte()) ?: error("Unknown operation")
                val count = input.readUnsignedByte()
                require(count in 1..kind.maxOrders)
                val sequence = input.readLong()
                val ids = input.readUnsignedShort()
                require(ids <= MAX_IDS && ids * Long.SIZE_BYTES <= input.available())
                val nativeIds = List(ids) { input.readLong() }
                val orders = List(count) {
                    val size = input.readUnsignedShort()
                    require(size in 1..MAX_ORDER_BYTES && size <= input.available())
                    val order = WireCodec.decodeClient(ByteArray(size).also(input::readFully)) as? ClientMessage.Command
                    requireNotNull(order).command
                }
                require(input.available() == 0 && sequence == orders.first().sequence)
                RwppOperationPacket(kind, orders, nativeIds).also { require(it.valid()) }
            }
        }

        /** Read only the bounded receipt header when an ingress limit rejects a packet. */
        fun sequences(bytes: ByteArray): LongRange {
            if (bytes.size !in 12..MAX_BYTES) return LongRange.EMPTY
            return DataInputStream(bytes.inputStream()).use { input ->
                val kind = RwppCommandOperation.entries.getOrNull(input.readUnsignedByte()) ?: return LongRange.EMPTY
                val count = input.readUnsignedByte()
                val first = input.readLong()
                if (count !in 1..kind.maxOrders || first !in 0..Long.MAX_VALUE - count) LongRange.EMPTY
                else first until first + count
            }
        }
    }
}
