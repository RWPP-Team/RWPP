package io.github.rwpp.api.game.impl

import com.corrodinggames.rts.game.units.AttackMode
import io.github.rwpp.api.aoi.core.ClientCommand
import io.github.rwpp.api.aoi.core.CommandKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse

class RwppOperationPacketTest {
    @Test
    fun roundTripsAllOperationsInBothRoomModes() {
        val assisted = listOf(
            ClientCommand(30, 5, CommandKind.MOVE, listOf(1), 40f, 75f),
            ClientCommand(31, 5, CommandKind.REPAIR, listOf(1), targetHandle = 2, queued = true),
        )
        val production = List(10) { n ->
            ClientCommand(n.toLong(), 5, CommandKind.ACTION, listOf(1, 2), actionId = "tank")
        }
        val salvo = listOf(ClientCommand(3, 5, CommandKind.ACTION_POINT, listOf(2), 41f, 73f, actionId = "salvo"))
        val examples = mapOf(
            RwppCommandOperation.Production to production,
            RwppCommandOperation.AssistedMove to assisted,
            RwppCommandOperation.TargetedSalvo to salvo,
            RwppCommandOperation.RallyRoute to listOf(
                ClientCommand(3, 5, CommandKind.MOVE, listOf(2), 41f, 73f, queued = true),
            ),
            RwppCommandOperation.ConstructionAssist to listOf(
                ClientCommand(3, 5, CommandKind.REPAIR, listOf(1), targetHandle = 2, queued = true),
            ),
            RwppCommandOperation.TransportLoad to listOf(
                ClientCommand(3, 5, CommandKind.LOAD, listOf(1), targetHandle = 2),
            ),
            RwppCommandOperation.HoldFire to listOf(
                ClientCommand(3, 5, CommandKind.ATTACK_MODE, listOf(1), attackMode = AttackMode.holdFire.ordinal),
            ),
            RwppCommandOperation.ReverseMove to listOf(
                ClientCommand(3, 5, CommandKind.REVERSE_MOVE, listOf(1, 2), 120f, 240f, queued = true),
            ),
        )
        for ((kind, commands) in examples) {
            for (ids in listOf(emptyList(), listOf(4001L, 500_000_000_000L))) {
                val packet = RwppOperationPacket(kind, commands, ids)
                val bytes = RwppOperationPacket.encode(packet)
                assertEquals(packet, RwppOperationPacket.decode(bytes))
                assertEquals(commands.map { it.sequence }, RwppOperationPacket.sequences(bytes).toList())
                assertFails { RwppOperationPacket.decode(bytes.copyOf(bytes.size - 1)) }
                assertFails { RwppOperationPacket.decode(bytes + 0.toByte()) }
            }
        }
    }

    @Test
    fun operationPacketsCannotCarryUnrelatedOrdersOrUnboundedRepeats() {
        val move = ClientCommand(0, 0, CommandKind.MOVE, listOf(1), 10f, 20f)
        val production = move.copy(kind = CommandKind.ACTION, x = 0f, y = 0f, actionId = "tank")
        assertFalse(RwppOperationPacket(RwppCommandOperation.Production, listOf(move)).valid())
        assertFalse(RwppOperationPacket(RwppCommandOperation.Production,
            List(11) { production.copy(sequence = it.toLong()) }).valid())
        assertFalse(RwppOperationPacket(RwppCommandOperation.AssistedMove,
            listOf(move, move.copy(sequence = 1, queued = true, unitHandles = listOf(2)))).valid())
        assertFalse(RwppOperationPacket(RwppCommandOperation.AssistedMove,
            listOf(move, move.copy(sequence = 2, queued = true))).valid())
        assertFalse(RwppOperationPacket(RwppCommandOperation.Production,
            listOf(production.copy(unitHandles = listOf(2))), listOf(7000L)).valid())
        assertFalse(RwppOperationPacket(RwppCommandOperation.ReverseMove, listOf(move)).valid())
    }
}
