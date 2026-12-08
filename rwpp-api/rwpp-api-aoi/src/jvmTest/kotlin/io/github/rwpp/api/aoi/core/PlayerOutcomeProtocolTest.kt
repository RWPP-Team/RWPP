package io.github.rwpp.api.aoi.core

import kotlin.test.*

class PlayerOutcomeProtocolTest {
    @Test fun `native no-starting-units outcome reaches the observing client`() {
        for (defeated in listOf(false, true)) {
            for (wipedOut in listOf(false, true)) {
                val state = ReplicaPlayer(2, 4000.0, 200, 0, defeated, wipedOut)
                assertEquals(ServerMessage.Player(state), WireCodec.decodeServer(WireCodec.encodePlayer(state)))
            }
        }
    }
}
