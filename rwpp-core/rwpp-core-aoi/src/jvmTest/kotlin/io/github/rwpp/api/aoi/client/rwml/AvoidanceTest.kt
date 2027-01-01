/*
 * Copyright 2023-2026 RWPP contributors
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */
package io.github.rwpp.api.aoi.client.rwml

import io.github.rwpp.api.aoi.rwml.nativeStages
import kotlin.random.Random
import kotlin.test.*

class AvoidanceTest {
    @kotlin.test.BeforeTest
    fun loadTestLibrary() {
        val path = System.getenv("RWPP_BASE_ENGINE") ?: return
        io.github.rwpp.api.aoi.rwml.initializeNativeStages { java.nio.file.Path.of(path) }
        kotlin.test.assertNotNull(nativeStages)
    }

    @Test fun closingPairsShareBrakingAndSeparatingPairsKeepVelocity() {
        val out = IntArray(4)
        val pair = intArrayOf(0, 1, 24 * 64, 0, 128, 0, 24 * 64)
        ReciprocalAvoidance.project(pair, 1, out, 2)
        assertContentEquals(intArrayOf(-64, 0, 64, 0), out)
        pair[4] = -128
        ReciprocalAvoidance.project(pair, 1, out, 2)
        assertContentEquals(IntArray(4), out)
    }

    @Test fun batchMatchesFallbackExactly() {
        val random = Random(314)
        val pairs = IntArray(7 * 65536)
        val out = IntArray(100)
        val reference = IntArray(100)
        for (count in listOf(350, 8192, 16384, 1, 10000, 65536, 350)) {
            for (k in pairs.indices step 7) {
                pairs[k] = random.nextInt(25)
                pairs[k + 1] = random.nextInt(25, 50)
                for (i in 2..5) pairs[k + i] = random.nextInt(-4096, 4097)
                pairs[k + 6] = random.nextInt(1, 4097)
            }
            val loaded = nativeStages?.project(pairs, count, out, 50) == true
            if (!loaded && System.getenv("RWPP_BASE_ENGINE") == null) return
            assertTrue(loaded)
            ReciprocalAvoidance.project(pairs, count, reference, 50)
            assertContentEquals(reference, out)
        }
    }

    @Test fun cornerWidthsAreLimitedByFreeSpace() {
        val g = WalkGrid(36, 30, 20, ByteArray(1080), ByteArray(1080))
        for (x in 0..19) g.buildings[x * 30 + 14] = -1
        val start = 14 * 30 + 8
        val f = RoomFlowField(g, 14 * 30 + 24, 0)
        f.expand(start, 2000)
        fun arc(slot: Float): Float {
            val lane = RoomFlowField.Lane()
            assertTrue(f.bend(start, g.x(start), g.y(start), 9f, slot, lane))
            assertTrue(g.corridor(g.x(start), g.y(start), lane.x, lane.y, 9f))
            assertTrue(lane.y >= g.y(start))
            return lane.x
        }
        val inner = arc(0f)
        assertTrue(inner > 400f)
        assertTrue(arc(4f) > inner)
        for (x in 23..35) g.buildings[x * 30 + 14] = -1
        assertTrue(arc(4f) < 460f)
    }

    @Test fun spreadIsBoundedByWeaponReachAndEndsAtFiringRange() {
        assertEquals(0f, firingOffset(0f, 180f, 1f, 0f, 120f, 11f, 120f))
        val long = firingOffset(0f, 180f, 1f, 0f, 120f, 11f, 210f)
        val short = firingOffset(0f, 180f, 1f, 0f, 60f, 11f, 210f)
        assertTrue(long > short && long < 120f)
    }
}
