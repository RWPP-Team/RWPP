package io.github.rwpp.api.aoi.client.rwml

import io.github.rwpp.api.aoi.core.EngineAdapter
import io.github.rwpp.api.aoi.core.EntityState
import io.github.rwpp.api.aoi.core.HybridRoom
import io.github.rwpp.api.aoi.core.ReplicaView
import io.github.rwpp.api.aoi.core.RoomLimits
import io.github.rwpp.api.aoi.core.VisibilityOracle
import io.github.rwpp.api.aoi.core.WorldSnapshot
import io.github.rwpp.api.aoi.core.WireCodec
import kotlin.test.*

class ProtectedNativeModeTest {
    @AfterTest
    fun resetSessionMode() {
        SessionMode.clearNativeProtection()
    }

    @Test
    fun `native room host projections contain only the receiving team's visible units`() {
        val room = HybridRoom(VisibleTeamsAdapter(), RoomLimits(localSimulation = false))

        val red = roundTrip(room.join(playerId = 41, team = 0))
        val blue = roundTrip(room.join(playerId = 42, team = 1))

        assertEquals(setOf(0), red.values.map { it.ownerTeam }.toSet())
        assertEquals(setOf(1), blue.values.map { it.ownerTeam }.toSet())
    }

    @Test
    fun `protected host egress admits only validated control packets and AOI payloads`() {
        val allowed = setOf(108, 109, 111, 120, 122, 141, 150, 161, 1000)
        allowed.forEach { assertTrue(ProtectedNativeRuntime.allowsProtectedHostEgress(it), "packet $it") }

        val blocked = setOf(4, 10, 20, 30, 31, 35, 106, 112, 115, 140, 151, 152, 900)
        blocked.forEach { assertFalse(ProtectedNativeRuntime.allowsProtectedHostEgress(it), "packet $it") }
    }

    @Test
    fun `native protected roles clear back to an ordinary client session`() {
        SessionMode.activateNativeHost()
        assertTrue(SessionMode.nativeHost)
        assertFalse(SessionMode.cancelNativeSimulation())

        SessionMode.activateNativeGuest()
        assertTrue(SessionMode.nativeGuest)
        assertTrue(SessionMode.cancelNativeSimulation())

        SessionMode.clearNativeProtection()
        assertFalse(SessionMode.nativeHost)
        assertFalse(SessionMode.nativeGuest)
        assertFalse(SessionMode.aoi)
        assertFalse(SessionMode.cancelNativeSimulation())
    }

    @Test
    fun `global hybrid still blocks native game commands while accepting the native roster`() {
        SessionMode.activateNativeHost(visibilityRestricted = false)
        assertTrue(ProtectedNativeRuntime.allowsProtectedHostEgress(115))
        assertFalse(ProtectedNativeRuntime.allowsProtectedHostEgress(10))
        assertFalse(ProtectedNativeRuntime.allowsProtectedHostEgress(35))
        SessionMode.activateNativeGuest(visibilityRestricted = false)
        assertTrue(SessionMode.cancelNativeSimulation())
        assertFalse(SessionMode.visibilityRestricted)
    }

    private fun roundTrip(frame: io.github.rwpp.api.aoi.core.ProjectionFrame): Map<Int, io.github.rwpp.api.aoi.core.ReplicaUnit> {
        val view = ReplicaView()
        WireCodec.encodeProjection(frame).forEach { part ->
            if (view.accept(WireCodec.decodeProjection(part))) return view.entities
        }
        error("The initial projection was incomplete")
    }

    private class VisibleTeamsAdapter : EngineAdapter {
        override val tick: Long = 12

        override fun snapshot() = WorldSnapshot(
            tick = tick,
            entities = listOf(
                EntityState(
                    id = 101,
                    ownerTeam = 0,
                    type = "builder",
                    x = 64f,
                    y = 64f,
                    hitPoints = 100f,
                    heading = 0f,
                ),
                EntityState(
                    id = 202,
                    ownerTeam = 1,
                    type = "builder",
                    x = 512f,
                    y = 512f,
                    hitPoints = 100f,
                    heading = 0f,
                ),
            ),
            visibility = object : VisibilityOracle {
                override fun visible(team: Int, entity: EntityState) = team == entity.ownerTeam
            },
        )

        override fun canControlTeam(playerTeam: Int, ownerTeam: Int) = playerTeam == ownerTeam
        override fun canApply(command: io.github.rwpp.api.aoi.core.ValidatedCommand) = false
        override fun apply(command: io.github.rwpp.api.aoi.core.ValidatedCommand) = Unit
        override fun step() = Unit
    }
}
