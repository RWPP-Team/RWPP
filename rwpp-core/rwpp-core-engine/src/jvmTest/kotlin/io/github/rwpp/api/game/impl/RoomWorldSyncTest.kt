package io.github.rwpp.api.game.impl

import io.github.rwpp.api.game.RwppRoomOptions
import io.github.rwpp.api.game.map.MapEdges
import kotlin.test.*

class RoomWorldSyncTest {
    private val base = WorldDigest(1, 2, 3, 4, 5)
    private val peer = PeerWorldChecks()
    private fun send(tick: Int, digest: WorldDigest = base): WorldCheck {
        val message = WorldCheck(tick, tick.toLong() + 10, base)
        peer.sent(message)
        return message.copy(digest = digest)
    }

    @Test fun onlyNetworkedExclusiveLockstep() {
        assertFalse(RoomWorldSync.enabled(RwppRoomOptions()))
        assertFalse(RoomWorldSync.enabled(RwppRoomOptions(true, localOnly = true)))
        assertFalse(RoomWorldSync.enabled(RwppRoomOptions(true, aoiEnabled = true)))
        assertTrue(RoomWorldSync.enabled(RwppRoomOptions(true)))
        assertTrue(RoomWorldSync.enabled(RwppRoomOptions(true, mapEdges = MapEdges.Horizontal)))
    }

    @Test fun frameAndDigestAreFixedSize() {
        val check = send(60)
        for (value in listOf(check, check.copy(digest = null))) {
            val data = WorldCheckCodec.encode(value)
            assertEquals(value, WorldCheckCodec.decode(data))
            assertFails { WorldCheckCodec.decode(data + 0.toByte()) }
            assertFails { WorldCheckCodec.decode(data.dropLast(1).toByteArray()) }
        }
        for (tick in listOf(-60, 0, 45)) {
            assertFails { WorldCheckCodec.decode(WorldCheckCodec.encode(check.copy(tick = tick))) }
        }
    }

    @Test fun onlyPersistentDifferencesInTheSameCategoryTriggerRecovery() {
        val drift = base.copy(motion = 0)
        assertEquals(0, peer.compare(send(60, drift)))
        assertEquals(0, peer.compare(send(120)))
        assertEquals(0, peer.compare(send(180, drift)))
        assertEquals(0, peer.compare(send(240, base.copy(orders = 9))))
        assertEquals(4, peer.compare(send(300, base.copy(orders = 17, teams = 12))))
        assertEquals(8, peer.compare(send(360, base.copy(teams = 44))))
        assertEquals(0, peer.compare(send(480, base.copy(teams = 3))))
        assertEquals(31, base.differences(WorldDigest(0, 0, 0, 0, 0)))
    }

    @Test fun duplicateStaleForeignAndPreSaveReportsNeverAuthorizeResync() {
        val report = send(60, base.copy(units = 22))
        assertNull(PeerWorldChecks().compare(report))
        assertNull(peer.compare(report.copy(ticket = -1)))
        assertNull(peer.compare(report.copy(digest = null)))
        assertEquals(0, peer.compare(report))
        assertNull(peer.compare(report))
        val beforeSave = send(120, base.copy(units = 8))
        peer.reset()
        assertNull(peer.compare(beforeSave))
        val late = send(180)
        send(540)
        assertNull(peer.compare(late))
        assertEquals(0, peer.compare(send(600, base.copy(units = 9))))
        assertNull(peer.compare(send(420)))
    }

    @Test fun recoveryBackoffSurvivesSaveAndClearsAfterHealthyPeriod() {
        assertTrue(peer.allowRecovery(0))
        peer.reset()
        assertFalse(peer.allowRecovery(9_999_999_999L))
        assertTrue(peer.allowRecovery(10_000_000_000L))
        assertFalse(peer.allowRecovery(20_000_000_000L))
        repeat(10) { assertEquals(0, peer.compare(send(60 * (it + 1)))) }
        assertTrue(peer.allowRecovery(30_000_000_000L))
        assertTrue(peer.allowRecovery(40_000_000_000L))
    }
}
