package io.github.rwpp.api.aoi.core

import kotlin.test.*

class PointTargetActionProtocolTest {
    @Test
    fun `point-target action preserves action ID and coordinates on client and group timelines`() {
        val command = ClientCommand(
            sequence = 12,
            executeTick = 45,
            kind = CommandKind.ACTION_POINT,
            unitHandles = listOf(7, 8),
            x = 450.5f,
            y = 812.25f,
            actionId = "launch_nuke",
            queued = true,
        )

        assertEquals(
            ClientMessage.Command(command),
            WireCodec.decodeClient(WireCodec.encodeCommand(command)),
        )

        val frame = GroupTick(
            tick = 45,
            timeMillis = 720,
            randomSeed = 991,
            commands = listOf(
                GroupCommand(
                    playerId = 3,
                    sequence = 12,
                    team = 1,
                    unitIds = listOf(700, 800),
                    kind = CommandKind.ACTION_POINT,
                    x = command.x,
                    y = command.y,
                    actionId = command.actionId,
                    queued = command.queued,
                ),
            ),
        )

        val encoded = GroupProtocol.encode(frame).single()
        assertEquals(frame, GroupProtocol.decode(frame.tick, encoded.payload))
    }
}
