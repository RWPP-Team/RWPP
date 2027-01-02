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

    @Test fun optionalWorldDetailsStayWithinExistingCarrierAndRejectInvalidData() {
        val unit = UnitSample(19, 31, 4f, 20f, 94f, 0f, 14, 1)
        val index = WorldIndex().apply { add(unit.id, unit.hashCode(), 60) }
        for (detail in listOf(unit, CreditSample(1, 425.75), index)) {
            val message = WorldCheck(60, -3L, detail = detail)
            val data = WorldCheckCodec.encode(message)
            assertTrue(data.size <= 52)
            val decoded = WorldCheckCodec.decode(data)
            if (detail is WorldIndex) assertContentEquals(index.bins, (decoded.detail as WorldIndex).bins)
            else assertEquals(message, decoded)
            assertFails { WorldCheckCodec.decode(data.dropLast(1).toByteArray()) }
            assertFails { WorldCheckCodec.decode(WorldCheckCodec.encode(message.copy(ticket = 3))) }
        }
        assertFails { unit.copy(x = Float.NaN) }
        assertFails { CreditSample(0, Double.POSITIVE_INFINITY) }
    }

    @Test fun guestCannotSupplyAuthoritativeValuesAndIndexIsBoundToOneComparison() {
        fun issue(tick: Int): WorldCheck {
            val check = WorldCheck(tick, -tick.toLong(), base)
            peer.sent(check)
            return check.copy(digest = base.copy(units = 88))
        }
        val first = issue(60)
        assertEquals(0, peer.compare(first))
        val next = issue(120)
        peer.receiveIndex(next.copy(digest = null, detail = CreditSample(1, 1000.0)))
        peer.receiveIndex(next.copy(ticket = -55, digest = null, detail = WorldIndex()))
        assertNull(peer.takeIndex(next, 124, 100))
        peer.receiveIndex(next.copy(digest = null, detail = WorldIndex()))
        assertEquals(1, peer.compare(next))
        assertNotNull(peer.takeIndex(next, 124, 100))
        assertNull(peer.takeIndex(next, 125, 110))
        val early = issue(180)
        peer.receiveIndex(early.copy(digest = null, detail = WorldIndex()))
        peer.compare(early)
        assertNull(peer.takeIndex(early, 185, 200_000_000))
        val late = issue(240)
        peer.receiveIndex(late.copy(digest = null, detail = WorldIndex()))
        peer.compare(late)
        assertNull(peer.takeIndex(late, 301, 2_000_000_000))
    }

    @Test fun delayedCorrectionsPreserveInterveningProgressAndCapEachBatch() {
        assertEquals(15f, corrected(25f, 20f, 10f))
        assertEquals(78f, corrected(73f, 85f, 90f))
        assertEquals(87f, corrected(87f, 80f, 80f))
        val samples = WorldSamples(60)
        repeat(40) { samples.capture(it, 80.0 + it) }
        assertTrue(samples.changes(samples.index, 8, 0).isEmpty())
        val other = WorldIndex(samples.index.bins.map { (it + 1).toByte() }.toByteArray())
        assertEquals(MAX_PATCHES, samples.changes(other, 8, 0).size)
        assertTrue(samples.changes(other, 2, 0).isEmpty())
    }

    @Test fun nativeChecksRequireNewerEvidenceAndCannotBlockReconnectIndefinitely() {
        val diff = base.copy(motion = 89)
        peer.compare(send(300, diff))
        peer.compare(send(360, diff))
        assertTrue(peer.awaitingPatch(301, 365))
        assertFalse(peer.awaitingPatch(301, 780))
        peer.patched(360)
        assertFalse(peer.repaired(301))
        peer.compare(send(420))
        assertTrue(peer.repaired(301))
        assertFalse(peer.repaired(100))
        assertFalse(peer.repaired(602))
        peer.reset()
        assertFalse(peer.repaired(301))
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
