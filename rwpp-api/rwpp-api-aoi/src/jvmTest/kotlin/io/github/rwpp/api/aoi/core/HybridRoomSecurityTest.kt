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
    fun `a room rule rejecting one order does not discard the next order or reset the native tick`() {
        val engine = TestEngine().also { it.rejectedSequence = 0 }
        val room = HybridRoom(engine, RoomLimits(inputDelayTicks = 1))
        val handle = room.join(1, 1).upserts.single { it.ownerTeam == 1 }.handle
        assertTrue(room.submitOnArrival(1, move(0, handle)))
        assertTrue(room.submitOnArrival(1, move(1, handle)))
        room.prepareExternalTick()
        engine.step()
        val frame = room.captureExternalTick { _, failure -> throw failure }
        assertFalse(frame.reset)
        assertEquals(listOf(CommandReceipt(0, false), CommandReceipt(1, true)), frame.players.single().receipts)
        assertEquals(listOf(1L), engine.commands.map { it.sequence })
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

    @Test
    fun `native room resumes from the current world after a failed frame during surrender`() {
        val engine = TestEngine().also { it.enemyVisible = false }
        val room = HybridRoom(engine, RoomLimits(inputDelayTicks = 1))
        val handle = room.join(1, 1).upserts.single().handle
        assertTrue(room.submitOnArrival(1, move(0, handle)))
        assertTrue(room.submit(1, move(1, handle)))
        room.prepareExternalTick()
        engine.step()
        engine.entities.removeAt(1)
        engine.entities.add(EntityState(30, 3, "hidden", 20f, 20f, 100f, 0f))
        engine.failSnapshot = true
        assertFailsWith<IllegalStateException> { room.captureExternalTick { _, failure -> throw failure } }
        assertEquals(0L, room.tick)

        engine.step()
        engine.failSnapshot = false
        val recovered = room.captureExternalTick { _, failure -> throw failure }
        assertTrue(recovered.reset)
        assertEquals(2L, room.tick)
        assertEquals(listOf(CommandReceipt(0, true), CommandReceipt(1, false)), recovered.players.single().receipts)
        assertEquals(listOf(0L), engine.commands.map { it.sequence })
        assertFalse(room.submitOnArrival(1, move(1, handle)))

        val wire = mutableListOf<ServerMessage>()
        val stream = NativeRoomGroupStream(engine, 60)
        val peer = NativeRoomGroupStream.Peer()
        stream.send(room, recovered.players.single(), peer, { _, _, _ -> null }) { wire.add(WireCodec.decodeServer(it)) }
        assertIs<ServerMessage.GroupReset>(wire.first())
        val full = wire.filterIsInstance<ServerMessage.Projection>().single().part
        assertTrue(full.full)
        assertEquals(listOf(1), full.upserts.map { it.ownerTeam })

        assertTrue(room.submitOnArrival(1, move(2, handle)))
        room.prepareExternalTick()
        engine.step()
        assertFalse(room.captureExternalTick { _, failure -> throw failure }.reset)
        assertEquals(listOf(0L, 2L), engine.commands.map { it.sequence })
    }

    @Test
    fun `a native projection failure leaves other players on the same tick`() {
        val engine = TestEngine().also { it.enemyVisible = false }
        val room = HybridRoom(engine)
        room.join(1, 1)
        room.join(2, 2)
        engine.failingViewer = 1
        room.prepareExternalTick()
        engine.step()
        val failures = mutableListOf<Int>()
        val captured = room.captureExternalTick { team, _ -> failures.add(team) }
        assertFalse(captured.reset)
        assertEquals(listOf(1), failures)
        assertEquals(listOf(2), captured.players.map { it.playerId })

        engine.failingViewer = null
        room.prepareExternalTick()
        engine.step()
        assertEquals(listOf(1, 2), room.captureExternalTick { _, failure -> throw failure }.players.map { it.playerId })
        assertEquals(listOf(1), room.resync(1).upserts.map { it.ownerTeam })
    }

    @Test
    fun `protected room staggers combat digests and sends replacements immediately`() {
        val engine = TestEngine()
        val groups = listOf(SimulationGroup(GroupRef(10, 1), listOf(10), true),
            SimulationGroup(GroupRef(20, 1), listOf(20), true))
        engine.nativeGroups = groups
        val room = HybridRoom(engine)
        room.join(1, 1)
        val stream = NativeRoomGroupStream(engine, 60)
        val peer = NativeRoomGroupStream.Peer()
        val assembler = GroupTickAssembler()
        val digestTicks = mutableListOf<Pair<Long, Long>>()
        val nativeTicks = mutableListOf<Long>()
        repeat(120) { index ->
            if (index == 29) engine.entities[0] = engine.entities[0].copy(type = "replacement")
            room.prepareExternalTick()
            engine.step()
            val frame = room.captureExternalTick { _, failure -> throw failure }.players.single()
            stream.send(room, frame, peer, { _, _, _ -> null }) { bytes ->
                when (val message = WireCodec.decodeServer(bytes)) {
                    is ServerMessage.Native -> nativeTicks.add(engine.tick)
                    is ServerMessage.Group -> assembler.accept(message.part)?.let { tick ->
                        digestTicks.addAll(tick.digests.map { tick.tick to it.ref.id })
                    }
                    else -> Unit
                }
            }
        }
        assertEquals(listOf(10L to 10L, 20L to 20L, 70L to 10L, 80L to 20L), digestTicks)
        assertEquals(listOf(1L, 30L), nativeTicks)
    }

    @Test
    fun `reverse move command round-trips wire and group codecs and executes with full authority checks`() {
        val engine = TestEngine()
        val room = HybridRoom(engine)
        val units = room.join(1, 1).upserts
        val own = units.single { it.ownerTeam == 1 }.handle
        val enemy = units.single { it.ownerTeam == 2 }.handle

        val reverse = ClientCommand(
            sequence = 0,
            executeTick = 2,
            kind = CommandKind.REVERSE_MOVE,
            unitHandles = listOf(own),
            x = 120f,
            y = 240f,
            queued = true,
            cancelDuplicate = true,
        )
        val decodedClient = WireCodec.decodeClient(WireCodec.encodeCommand(reverse))
        assertEquals(ClientMessage.Command(reverse), decodedClient)

        val groupTick = GroupTick(
            tick = 2,
            timeMillis = 200,
            randomSeed = 7,
            commands = listOf(
                GroupCommand(
                    playerId = 1,
                    sequence = 0,
                    team = 1,
                    unitIds = listOf(10L),
                    kind = CommandKind.REVERSE_MOVE,
                    x = 120f,
                    y = 240f,
                    queued = true,
                    cancelDuplicate = true,
                ),
            ),
        )
        val assembler = GroupTickAssembler()
        val decodedGroup = GroupProtocol.encode(groupTick).mapNotNull(assembler::accept).single()
        assertEquals(groupTick, decodedGroup)

        assertTrue(room.submit(1, reverse))
        assertFalse(room.submit(1, reverse.copy(sequence = 1, targetHandle = enemy)))
        assertFalse(room.submit(1, reverse.copy(sequence = 1, actionId = "forged")))
        assertTrue(room.submit(1, reverse.copy(sequence = 1, unitHandles = listOf(enemy))))
        room.advance()
        val receipts = room.advance().single().receipts
        assertEquals(listOf(CommandReceipt(0, true), CommandReceipt(1, false)), receipts)
        assertEquals(1, engine.commands.size)
        assertEquals(CommandKind.REVERSE_MOVE, engine.commands.single().kind)
        assertEquals(120f, engine.commands.single().x)
        assertEquals(240f, engine.commands.single().y)
        assertTrue(engine.commands.single().queued)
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
        var failSnapshot = false
        var failingViewer: Int? = null
        var rejectedSequence: Long? = null
        var nativeGroups = emptyList<SimulationGroup>()
        var onStep: (TestEngine) -> Unit = {}
        val commands = ArrayList<ValidatedCommand>()

        override fun snapshot(): WorldSnapshot {
            check(!failSnapshot)
            val visible = enemyVisible
            val failed = failingViewer
            return WorldSnapshot(tick, entities.toList()) { team, _ ->
                check(team != failed)
                visible
            }
        }

        override fun apply(command: ValidatedCommand) {
            commands.add(command)
        }

        override fun tryApply(command: ValidatedCommand): Boolean =
            command.sequence != rejectedSequence && super.tryApply(command)

        override fun groupFrame(): GroupTick = super.groupFrame().copy(groups = nativeGroups)

        override fun groupDigests(groups: List<SimulationGroup>): List<GroupDigest> =
            groups.map { GroupDigest(it.ref, it.ref.id) }

        override fun step() {
            tick++
            onStep(this)
        }
    }
}
