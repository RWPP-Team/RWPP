package io.github.rwpp.api.aoi.client.rwml

import io.github.rwpp.api.aoi.core.ClientCommand
import io.github.rwpp.api.aoi.core.CommandKind
import io.github.rwpp.api.aoi.core.WireCodec
import io.github.rwpp.api.game.impl.RwppCommandOperation
import io.github.rwpp.api.game.impl.RwppOperationPacket
import kotlin.test.*

class AoiInputGateTest {
    @Test
    fun standardPacketsCannotFillSpaceReservedForOperations() {
        val gate = AoiInputGate<Any>(8)
        val peer = Any()
        repeat(12) { gate.receive(1, peer, move(it), operation = false, now = 0) }
        val order = ClientCommand(20, 0, CommandKind.ACTION, listOf(1), actionId = "tank")
        val bytes = RwppOperationPacket.encode(RwppOperationPacket(RwppCommandOperation.Production, listOf(order)))
        gate.receive(1, peer, bytes, operation = true, now = 0)
        val admitted = generateSequence { gate.poll() }.toList()
        assertEquals(7, admitted.size)
        assertTrue(admitted.last().operation)
    }

    @Test
    fun floodIsLimitedPerSeatBeforeDecodingAndReconnectKeepsTheBudget() {
        val gate = AoiInputGate<Any>(1024)
        val first = Any()
        val second = Any()
        val rejoined = Any()
        repeat(200) { gate.receive(1, first, move(it), operation = false, now = 0) }
        gate.receive(2, second, move(0), operation = false, now = 0)
        val admitted = generateSequence { gate.poll() }.toList()
        assertEquals(36, admitted.count { it.peer === first })
        assertEquals(1, admitted.count { it.peer === second })
        assertEquals((36L..163L).toList(), gate.rejected(1, first).map { it.sequence })
        assertTrue(gate.rejected(2, second).isEmpty())

        gate.receive(1, rejoined, move(201), operation = false, now = 0)
        assertNull(gate.poll())
        assertEquals(listOf(201L), gate.rejected(1, rejoined).map { it.sequence })
        gate.receive(1, rejoined, move(202), operation = false, now = 25_000_000)
        assertSame(rejoined, gate.poll()?.peer)
    }

    @Test
    fun aFullNativeBurstLeavesCapacityForOperationsAndExpandedCommandsStillHaveABudget() {
        val gate = AoiInputGate<Any>(1024)
        val peer = Any()
        repeat(40) { gate.receive(1, peer, move(it), operation = false, now = 0) }
        val orders = List(29) { i ->
            ClientCommand(40L + i, 0, CommandKind.MOVE, listOf(1), i.toFloat(), 10f, queued = i != 0)
        }
        val bytes = RwppOperationPacket.encode(RwppOperationPacket(RwppCommandOperation.AssistedMove, orders))
        gate.receive(1, peer, bytes, operation = true, now = 0)
        repeat(6) { gate.receive(1, peer, WireCodec.resync(), operation = false, now = 0) }

        val admitted = generateSequence { gate.poll() }.toList()
        assertEquals(1, admitted.count { it.operation })
        assertEquals(37, admitted.size)
        assertTrue(gate.admitExpanded(1, 0, orders.size))
        assertTrue(gate.admitExpanded(1, 0, orders.size))
        assertFalse(gate.admitExpanded(1, 0, orders.size))
        assertTrue(gate.admitExpanded(1, 1_000_000_000, orders.size))
    }

    @Test
    fun roomLimitPreservesReceiptsAndAllowsRecoveryTraffic() {
        val gate = AoiInputGate<Any>(128)
        val peer = Any()
        gate.receive(1, peer, move(0), operation = false, now = 0, gameplayAllowed = false)
        gate.receive(1, peer, WireCodec.resync(), operation = false, now = 0, gameplayAllowed = false)
        assertTrue(WireCodec.isFullResync(gate.poll()!!.bytes))
        assertNull(gate.poll())
        assertEquals(listOf(0L), gate.rejected(1, peer).map { it.sequence })
    }

    private fun move(sequence: Int) = WireCodec.encodeCommand(
        ClientCommand(sequence.toLong(), 0, CommandKind.MOVE, listOf(1), 10f, 10f),
    )
}
