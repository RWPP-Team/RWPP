package io.github.rwpp.api.aoi.core

import kotlin.test.*
import java.io.ByteArrayOutputStream
import java.util.Random

class GroupProtocolTest {
    @Test
    fun `global team rules round trip for fixed and variable steps with optional feedback`() {
        val states = listOf(
            GroupTeamState(0, 450.0, GlobalTeamRules(2, byteArrayOf(1, 2, 3))),
            GroupTeamState(1, 500.5),
        )
        for (step in listOf(1f, 2.125f)) {
            for (feedback in listOf(null, GroupFeedback(emptyList(), listOf(GroupCombatContact(2, true))))) {
                val frame = GroupTick(7, 300, 2, teams = states, stepDelta = step, feedback = feedback)
                val bytes = GroupProtocol.encode(frame).single().payload
                assertEquals(frame, GroupProtocol.decode(frame.tick, bytes))
            }
        }
    }

    @Test fun `native simulation preserves a fractional step delta`() {
        val frame = GroupTick(12, 420, 7, stepDelta = 2.125f)
        assertEquals(frame, GroupProtocol.decode(frame.tick, join(GroupProtocol.encode(frame))))
        assertFailsWith<IllegalArgumentException> {
            GroupProtocol.encode(frame.copy(stepDelta = Float.NaN))
        }
    }

    @Test fun `work changes and combat contacts share the native group frame`() {
        val feedback = GroupFeedback(
            work = listOf(
                GroupWorkUpdate(4, 0.35f, 0.005f),
                GroupWorkUpdate(9, 0f, 0f, orderKey = Int.MIN_VALUE, finished = true),
                GroupWorkUpdate(16, 1f, 0f, finished = true),
            ),
            contacts = listOf(GroupCombatContact(4, true), GroupCombatContact(Int.MAX_VALUE, false)),
        )
        for (step in listOf(1f, 2.125f)) {
            val frame = GroupTick(12, 420, 7, stepDelta = step, feedback = feedback)
            assertEquals(frame, GroupProtocol.decode(frame.tick, join(GroupProtocol.encode(frame))))
        }
        assertFailsWith<IllegalArgumentException> {
            GroupProtocol.encode(GroupTick(12, 420, 7, feedback = feedback.copy(work = feedback.work + feedback.work[0])))
        }
    }

    @Test fun `ordinary volley birth bookkeeping stays compact without dropping identities`() {
        val frame = GroupTick(
            12,
            192,
            7,
            births = List(1024) { GroupBirth(900, it, 100_000L + it) },
        )
        val bytes = join(GroupProtocol.encode(frame))
        val uncompressedSize = java.nio.ByteBuffer.wrap(bytes, 1, 4).int
        assertTrue(
            uncompressedSize < 5 * frame.births.size,
            "Birth bookkeeping must use less than a quarter of the old 20-byte-per-shot rows",
        )
        assertEquals(frame, GroupProtocol.decode(frame.tick, bytes))
    }

    @Test fun `birth identity compression preserves high sparse and reversed ids`() {
        val frame = GroupTick(
            1,
            16,
            3,
            births = listOf(
                GroupBirth(Long.MAX_VALUE, Int.MAX_VALUE, Long.MAX_VALUE),
                GroupBirth(0, 0, 1),
                GroupBirth(Long.MAX_VALUE - 1, 0, Long.MAX_VALUE - 1),
            ),
        )
        assertEquals(frame, GroupProtocol.decode(frame.tick, join(GroupProtocol.encode(frame))))
    }

    @Test fun `maximum group resync fits the authenticated client input envelope`() {
        val refs = (1L..WireCodec.MAX_GROUP_RESYNC.toLong()).map { GroupRef(it, 1) }
        val packet = WireCodec.groupResync(refs)
        assertTrue(packet.size + 30 <= 2048)
        assertEquals(ClientMessage.GroupResync(refs), WireCodec.decodeClient(packet))
        assertFailsWith<IllegalArgumentException> { WireCodec.groupResync(refs + GroupRef(999, 1)) }
    }

    @Test
    fun `roundtrip preserves timeline fields and signed path deltas`() {
        val frame = GroupTick(
            tick = 900,
            timeMillis = Int.MAX_VALUE,
            randomSeed = Int.MIN_VALUE,
            groups = listOf(
                SimulationGroup(GroupRef(101, 2), listOf(501, 502), true),
                SimulationGroup(GroupRef(202, 1), listOf(701), false),
            ),
            retired = listOf(GroupRef(101, 1)),
            commands = listOf(
                GroupCommand(
                    playerId = -1,
                    sequence = 0,
                    team = 0,
                    unitIds = listOf(501, 502),
                    kind = CommandKind.MOVE,
                    x = -123.5f,
                    y = 42.25f,
                    targetId = 801,
                    actionId = "动作✓",
                    queued = true,
                    finishNonBuild = true,
                ),
                GroupCommand(
                    playerId = 3,
                    sequence = 12,
                    team = 2,
                    unitIds = listOf(701),
                    kind = CommandKind.ATTACK_MODE,
                    x = 1.25f,
                    y = -2.5f,
                    actionId = "mode-five",
                    cancel = true,
                    attackMode = 5,
                    cancelDuplicate = true,
                ),
            ),
            paths = listOf(
                GroupPath(
                    unitId = 501,
                    revision = 7,
                    effectiveTick = 905,
                    nodes = listOf(
                        PathPoint(-1, 2),
                        PathPoint(Int.MIN_VALUE, Int.MAX_VALUE),
                        PathPoint(Int.MAX_VALUE, Int.MIN_VALUE),
                    ),
                    truncated = true,
                    total = 20,
                ),
                GroupPath(701, 0, 900, emptyList()),
            ),
            digests = listOf(
                GroupDigest(GroupRef(101, 2), Long.MIN_VALUE),
                GroupDigest(GroupRef(202, 1), Long.MAX_VALUE),
            ),
            births = listOf(
                GroupBirth(0, 0, 9001),
                GroupBirth(501, 1, 9002),
            ),
            teams = listOf(
                GroupTeamState(0, 1_234_567.125),
                GroupTeamState(2, -42.75),
            ),
        )

        val decoded = GroupProtocol.decode(frame.tick, join(GroupProtocol.encode(frame)))

        assertEquals(frame, decoded)
    }

    @Test
    fun `large frames split and assembler commits only after all ordered parts`() {
        val random = Random(20261016)
        val seen = HashSet<Long>()
        val members = ArrayList<Long>(12_000)
        while (members.size < 12_000) {
            val id = random.nextLong() and Long.MAX_VALUE
            if (id > 0 && seen.add(id)) members += id
        }
        val frame = GroupTick(
            tick = 40,
            timeMillis = 640,
            randomSeed = -1,
            groups = listOf(SimulationGroup(GroupRef(1, 1), members, true)),
        )

        val parts = GroupProtocol.encode(frame)

        assertTrue(parts.size > 1)
        assertTrue(parts.all { it.payload.size in 1..GroupProtocol.MAX_PART_BYTES })
        val assembler = GroupTickAssembler(maxPendingParts = parts.size)
        parts.forEachIndexed { index, part ->
            val result = assembler.accept(part)
            if (index == parts.lastIndex) {
                assertEquals(frame, result)
            } else {
                assertNull(result)
            }
        }
    }

    @Test
    fun `decode rejects truncated envelopes and impossible lengths`() {
        val frame = GroupTick(1, 16, 9)
        val encoded = join(GroupProtocol.encode(frame))

        assertFailsWith<Exception> {
            GroupProtocol.decode(frame.tick, encoded.copyOf(encoded.size - 1))
        }
        val impossibleLength = encoded.copyOf().also {
            it[1] = 1
            it[2] = 0
            it[3] = 0
            it[4] = 1
        }
        assertFailsWith<IllegalArgumentException> {
            GroupProtocol.decode(frame.tick, impossibleLength)
        }
    }

    @Test
    fun `encode rejects invalid identities duplicate members and over-limit groups`() {
        assertFailsWith<IllegalArgumentException> {
            GroupProtocol.encode(
                GroupTick(0, 0, 0, groups = listOf(SimulationGroup(GroupRef(0, 1), emptyList(), false))),
            )
        }
        assertFailsWith<IllegalArgumentException> {
            GroupProtocol.encode(
                GroupTick(
                    0,
                    0,
                    0,
                    groups = listOf(
                        SimulationGroup(GroupRef(1, 1), listOf(42), false),
                        SimulationGroup(GroupRef(2, 1), listOf(42), true),
                    ),
                ),
            )
        }
        assertFailsWith<IllegalArgumentException> {
            GroupProtocol.encode(
                GroupTick(
                    0,
                    0,
                    0,
                    groups = listOf(SimulationGroup(GroupRef(1, 1), (1L..100_000L).toList(), false)),
                ),
            )
        }
    }

    @Test
    fun `assembler rejects duplicate out-of-order and oversized parts`() {
        val random = Random(44)
        val seen = HashSet<Long>()
        val members = ArrayList<Long>(8_000)
        while (members.size < 8_000) {
            val id = random.nextLong() and Long.MAX_VALUE
            if (id > 0 && seen.add(id)) members += id
        }
        val parts = GroupProtocol.encode(
            GroupTick(7, 112, 3, groups = listOf(SimulationGroup(GroupRef(1, 1), members, false))),
        )
        assertTrue(parts.size > 1)

        val duplicateAssembler = GroupTickAssembler()
        assertNull(duplicateAssembler.accept(parts[0]))
        assertFailsWith<IllegalArgumentException> { duplicateAssembler.accept(parts[0]) }

        val outOfOrderAssembler = GroupTickAssembler()
        assertFailsWith<IllegalArgumentException> { outOfOrderAssembler.accept(parts[1]) }
        val missingPartAssembler = GroupTickAssembler()
        assertNull(missingPartAssembler.accept(parts[0]))
        assertFailsWith<IllegalArgumentException> {
            missingPartAssembler.accept(GroupProtocol.encode(GroupTick(8, 128, 3)).single())
        }
        assertFailsWith<IllegalArgumentException> {
            GroupTickAssembler().accept(GroupTickPart(0, 0, 1, ByteArray(GroupProtocol.MAX_PART_BYTES + 1)))
        }
    }

    @Test
    fun `assembler requires consecutive ticks until reset`() {
        val assembler = GroupTickAssembler()
        val first = GroupProtocol.encode(GroupTick(10, 160, 0)).single()
        assertEquals(GroupTick(10, 160, 0), assembler.accept(first))

        val skipped = GroupProtocol.encode(GroupTick(12, 192, 0)).single()
        assertFailsWith<IllegalArgumentException> { assembler.accept(skipped) }

        assembler.reset()
        assertEquals(GroupTick(12, 192, 0), assembler.accept(skipped))
        assertFailsWith<IllegalArgumentException> {
            assembler.accept(GroupProtocol.encode(GroupTick(12, 192, 0)).single())
        }
    }

    @Test
    fun `birth identities require unique parent ordinals and simulation ids`() {
        assertFailsWith<IllegalArgumentException> {
            GroupProtocol.encode(
                GroupTick(0, 0, 0, births = listOf(GroupBirth(0, 2, 50), GroupBirth(0, 2, 51))),
            )
        }
        assertFailsWith<IllegalArgumentException> {
            GroupProtocol.encode(
                GroupTick(0, 0, 0, births = listOf(GroupBirth(0, 2, 50), GroupBirth(7, 0, 50))),
            )
        }
        assertFailsWith<IllegalArgumentException> {
            GroupProtocol.encode(GroupTick(0, 0, 0, births = listOf(GroupBirth(-1, 0, 50))))
        }
        assertFailsWith<IllegalArgumentException> {
            GroupProtocol.encode(GroupTick(0, 0, 0, births = List(100_001) { GroupBirth(0, it, it + 1L) }))
        }
    }

    @Test
    fun `native command body roundtrips byte content`() {
        val body = ByteArray(GroupProtocol.MAX_NATIVE_BYTES) { ((it * 73 + 19) and 0xff).toByte() }
        val command = GroupCommand(
            playerId = -1,
            sequence = 15,
            team = 1,
            unitIds = listOf(7001),
            kind = CommandKind.ACTION,
            actionId = "native-waypoint",
            nativeBytes = body,
        )
        val frame = GroupTick(30, 480, 7, commands = listOf(command))

        val decoded = GroupProtocol.decode(frame.tick, join(GroupProtocol.encode(frame)))
        val decodedCommand = decoded.commands.single()

        assertTrue(body.contentEquals(decodedCommand.nativeBytes))
        assertEquals(command.copy(nativeBytes = null), decodedCommand.copy(nativeBytes = null))
    }

    @Test
    fun `native command body cannot exceed 64 KiB`() {
        val command = GroupCommand(
            playerId = 1,
            sequence = 1,
            team = 0,
            unitIds = listOf(7001),
            kind = CommandKind.ACTION,
            nativeBytes = ByteArray(GroupProtocol.MAX_NATIVE_BYTES + 1),
        )

        assertFailsWith<IllegalArgumentException> {
            GroupProtocol.encode(GroupTick(0, 0, 0, commands = listOf(command)))
        }
    }

    @Test
    fun `authority command supports more than client command unit limit`() {
        val command = GroupCommand(
            playerId = -1,
            sequence = 4,
            team = 0,
            unitIds = (1L..257L).toList(),
            kind = CommandKind.MOVE,
        )
        val frame = GroupTick(2, 32, 9, commands = listOf(command))

        assertEquals(frame, GroupProtocol.decode(frame.tick, join(GroupProtocol.encode(frame))))
    }

    @Test
    fun `team states roundtrip and reject duplicate invalid and excessive values`() {
        val frame = GroupTick(
            2,
            32,
            9,
            teams = listOf(GroupTeamState(0, -250.5), GroupTeamState(7, 1.0e15)),
        )
        assertEquals(frame, GroupProtocol.decode(frame.tick, join(GroupProtocol.encode(frame))))

        assertFailsWith<IllegalArgumentException> {
            GroupProtocol.encode(GroupTick(0, 0, 0, teams = listOf(GroupTeamState(2, 1.0), GroupTeamState(2, 2.0))))
        }
        assertFailsWith<IllegalArgumentException> {
            GroupProtocol.encode(GroupTick(0, 0, 0, teams = listOf(GroupTeamState(0, Double.NaN))))
        }
        assertFailsWith<IllegalArgumentException> {
            GroupProtocol.encode(GroupTick(0, 0, 0, teams = listOf(GroupTeamState(0, 1.0e15 + 1.0))))
        }
        assertFailsWith<IllegalArgumentException> {
            GroupProtocol.encode(GroupTick(0, 0, 0, teams = List(1025) { GroupTeamState(it, it.toDouble()) }))
        }
    }

    private fun join(parts: List<GroupTickPart>): ByteArray = ByteArrayOutputStream().apply {
        parts.forEach { write(it.payload) }
    }.toByteArray()
}
