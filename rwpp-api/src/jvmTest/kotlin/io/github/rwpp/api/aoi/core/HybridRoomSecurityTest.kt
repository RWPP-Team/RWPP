package io.github.rwpp.api.aoi.core

import kotlin.test.*

class HybridRoomSecurityTest {
    @Test
    fun `global hybrid keeps hidden units in the same timeline without granting command authority`() {
        val engine = TestEngine().also { it.enemyVisible = false }
        val room = HybridRoom(engine, RoomLimits(fullWorld = true))
        val initial = room.join(1, 1).upserts
        val own = initial.single { it.ownerTeam == 1 }.handle
        val enemy = initial.single { it.ownerTeam == 2 }.handle
        assertTrue(room.submit(1, ClientCommand(0, 2, CommandKind.ATTACK, listOf(own), targetHandle = enemy)))
        assertTrue(room.advance().single().projection.forgotten.isEmpty())
        assertEquals(listOf(CommandReceipt(0, false)), room.advance().single().receipts)
        assertTrue(engine.commands.isEmpty())
        assertEquals(setOf(own, enemy), room.resync(1).upserts.map { it.handle }.toSet())
    }

    @Test
    fun `a rejected operation does not queue a prefix or consume its sequences`() {
        val engine = TestEngine()
        val room = HybridRoom(engine, RoomLimits(maxCommandsPerTick = 2))
        val handle = room.join(1, 1).upserts.single { it.ownerTeam == 1 }.handle
        assertFalse(room.submitBatchOnArrival(1, listOf(move(0, handle), move(1, handle).copy(x = Float.NaN))))
        assertTrue(room.submitBatchOnArrival(1, listOf(move(0, handle), move(1, handle).copy(queued = true))))
        assertFalse(room.submitOnArrival(1, move(2, handle)))
        room.advance()
        assertEquals(listOf(CommandReceipt(0, true), CommandReceipt(1, true)), room.advance().single().receipts)
        assertEquals(listOf(0L, 1L), engine.commands.map { it.sequence })
    }

    @Test
    fun `jitter-delayed orders are retimed and still validated while stale input stays rejected`() {
        val engine = TestEngine()
        val room = HybridRoom(engine)
        val handle = room.join(1, 1).upserts.single { it.ownerTeam == 1 }.handle
        repeat(8) { room.advance() }
        assertTrue(room.submit(1, move(0, handle)))
        assertTrue(room.submit(1, move(1, handle).copy(unitHandles = listOf(999))))
        room.advance()
        val receipts = room.advance().single().receipts
        assertEquals(listOf(CommandReceipt(0, true), CommandReceipt(1, false)), receipts)
        assertEquals(10L, engine.commands.single().executeTick)
        repeat(20) { room.advance() }
        assertFalse(room.submit(1, move(2, handle)))
    }

    @Test
    fun `commands execute at scheduled tick once and preserve deterministic player order`() {
        val engine = TestEngine()
        val room = HybridRoom(engine)
        val first = room.join(7, 1).upserts.single { it.ownerTeam == 1 }.handle
        val second = room.join(3, 2).upserts.single { it.ownerTeam == 2 }.handle
        assertTrue(room.submit(7, move(0, first)))
        assertFalse(room.submit(7, move(0, first)))
        assertTrue(room.submit(3, move(0, second)))
        room.advance()
        assertTrue(engine.commands.isEmpty())
        val result = room.advance()
        assertEquals(listOf(3, 7), engine.commands.map { it.playerId })
        assertTrue(result.flatMap { it.receipts }.all { it.accepted })
        room.advance()
        assertEquals(2, engine.commands.size)
    }

    @Test
    fun `enemy control and nonexistent target receive same execution rejection`() {
        val engine = TestEngine()
        val room = HybridRoom(engine)
        val units = room.join(1, 1).upserts
        val own = units.single { it.ownerTeam == 1 }.handle
        val enemy = units.single { it.ownerTeam == 2 }.handle
        assertTrue(room.submit(1, move(0, enemy)))
        assertTrue(room.submit(1, ClientCommand(1, 2, CommandKind.ATTACK, listOf(own), targetHandle = 123456)))
        room.advance()
        val receipts = room.advance().single().receipts
        assertEquals(listOf(CommandReceipt(0, false), CommandReceipt(1, false)), receipts)
        assertTrue(engine.commands.isEmpty())
    }

    @Test
    fun `target lost to fog after admission is rejected at execution`() {
        val engine = TestEngine()
        val room = HybridRoom(engine)
        val units = room.join(1, 1).upserts
        val own = units.single { it.ownerTeam == 1 }.handle
        val enemy = units.single { it.ownerTeam == 2 }.handle
        assertTrue(room.submit(1, ClientCommand(0, 2, CommandKind.ATTACK, listOf(own), targetHandle = enemy)))
        engine.onStep = { if (it.tick == 1L) it.enemyVisible = false }
        val hiddenFrame = room.advance().single().projection
        assertEquals(listOf(enemy), hiddenFrame.forgotten)
        assertEquals(listOf(CommandReceipt(0, false)), room.advance().single().receipts)
        assertTrue(engine.commands.isEmpty())
    }

    @Test
    fun `ownership revoked before execution rejects a previously accepted command`() {
        val engine = TestEngine()
        val room = HybridRoom(engine)
        val handle = room.join(1, 1).upserts.single { it.ownerTeam == 1 }.handle
        assertTrue(room.submit(1, move(0, handle)))
        engine.onStep = { if (it.tick == 1L) it.entities[0] = it.entities[0].copy(ownerTeam = 2) }
        room.advance()
        assertFalse(room.advance().single().receipts.single().accepted)
        assertTrue(engine.commands.isEmpty())
    }

    @Test
    fun `leave cancels pending commands and reconnect builds a filtered full view`() {
        val engine = TestEngine()
        val room = HybridRoom(engine)
        val handle = room.join(1, 1).upserts.single { it.ownerTeam == 1 }.handle
        assertTrue(room.submit(1, move(0, handle)))
        room.leave(1)
        engine.enemyVisible = false
        room.advance()
        val reconnect = room.join(1, 1)
        assertTrue(reconnect.full)
        assertEquals(listOf(1), reconnect.upserts.map { it.ownerTeam })
        room.advance()
        assertTrue(engine.commands.isEmpty())
        assertEquals(listOf(1), room.resync(1).upserts.map { it.ownerTeam })
    }

    @Test
    fun `malformed limits and command values cannot enter the scheduled queue`() {
        val engine = TestEngine()
        val room = HybridRoom(engine, RoomLimits(maxCommandsPerTick = 1, mapWidth = 100f, mapHeight = 100f))
        val handle = room.join(1, 1).upserts.single { it.ownerTeam == 1 }.handle
        val malformed = listOf(
            move(0, handle).copy(executeTick = -1),
            move(0, handle).copy(executeTick = 13), move(0, handle).copy(sequence = -1),
            move(0, handle).copy(unitHandles = emptyList()), move(0, handle).copy(unitHandles = listOf(handle, handle)),
            move(0, handle).copy(x = Float.NaN), move(0, handle).copy(y = Float.POSITIVE_INFINITY),
            move(0, handle).copy(x = -1f), move(0, handle).copy(y = 101f),
            move(0, handle).copy(targetHandle = 7), move(0, handle).copy(kind = CommandKind.ATTACK),
        )
        malformed.forEach { assertFalse(room.submit(1, it), it.toString()) }
        assertTrue(room.submit(1, move(0, handle)), "Rejected malformed commands must not consume sequence zero")
        assertFalse(room.submit(1, move(1, handle)), "Admission is bounded per simulation tick")
        room.advance()
        assertTrue(room.submit(1, move(1, handle).copy(executeTick = 3)))
    }

    @Test
    fun `engine violating fixed tick contract fails closed`() {
        val engine = TestEngine()
        engine.onStep = { it.tick += 1 }
        val room = HybridRoom(engine)
        assertFailsWith<IllegalStateException> { room.advance() }
    }

    private fun move(sequence: Long, handle: Int) =
        ClientCommand(sequence, 2, CommandKind.MOVE, listOf(handle), 10f, 10f)

    private class TestEngine : EngineAdapter {
        override var tick: Long = 0
        val entities = mutableListOf(
            EntityState(10, 1, "own", 5f, 5f, 100f, 0f),
            EntityState(20, 2, "enemy", 20f, 20f, 100f, 0f),
        )
        var enemyVisible = true
        var onStep: (TestEngine) -> Unit = {}
        val commands = ArrayList<ValidatedCommand>()

        override fun snapshot(): WorldSnapshot {
            val visible = enemyVisible
            return WorldSnapshot(tick, entities.toList(), VisibilityOracle { _, _ -> visible })
        }

        override fun apply(command: ValidatedCommand) {
            commands.add(command)
        }

        override fun step() {
            tick++
            onStep(this)
        }
    }
}
