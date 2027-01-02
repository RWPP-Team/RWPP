package io.github.rwpp.api.aoi.rwml

import io.github.rwpp.api.aoi.client.rwml.RoomFlowField
import io.github.rwpp.api.aoi.client.rwml.WalkGrid
import io.github.rwpp.api.aoi.core.CombatInterest
import io.github.rwpp.api.aoi.core.NativeObjectState
import io.github.rwpp.api.aoi.core.NativeStateCodec
import io.github.rwpp.api.aoi.core.NativeStateFrame
import io.github.rwpp.api.aoi.core.ReplicaFog
import io.github.rwpp.api.aoi.core.WireCodec
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

class NativeStagesTest {
    @kotlin.test.BeforeTest
    fun loadTestLibrary() {
        val path = System.getenv("RWPP_BASE_ENGINE") ?: return
        io.github.rwpp.api.aoi.rwml.initializeNativeStages { java.nio.file.Path.of(path) }
        kotlin.test.assertNotNull(nativeStages)
    }

    private fun available(): Boolean {
        if (System.getenv("RWPP_BASE_ENGINE") != null) assertNotNull(nativeStages)
        return nativeStages != null
    }

    @Test fun fogPacketsAreByteIdenticalAcrossBlockAndRunBoundaries() {
        if (!available()) return
        val random = Random(812)
        for (size in listOf(1, 3, 4, 16, 17, 255, 256, 47999, 48000, 48001, 144003, 1000000)) {
            for (run in listOf(1, 3, 19, 256, size)) {
                val cells = ByteArray(size) { if (run == 1) random.nextInt(11).toByte() else (it / run % 11).toByte() }
                val fog = ReplicaFog(2, size, 1, cells)
                val expected = WireCodec.encodeFog(73, fog)
                val actual = WireCodec.encodeFog(73, fog, nativeStages)
                assertEquals(expected.size, actual.size)
                for (i in expected.indices) assertContentEquals(expected[i], actual[i])
            }
        }
        assertFailsWith<IllegalArgumentException> {
            WireCodec.encodeFog(0, ReplicaFog(0, 1, 1, byteArrayOf(-1)), nativeStages)
        }
    }

    @Test fun componentAdmissionIsPerTeamAndPerSnapshot() {
        if (!available()) return
        val random = Random(721)
        val ids = List(1500) { (it.toLong() shl 33) + 5 }
        val teams = (0..7).associateWith { ids.shuffled(random).take(it * 17).toSet() + 99L }
        for (size in listOf(1500, 7, 0, 73, 1025)) {
            val valid = ids.shuffled(random).take(size).toSet()
            for (count in listOf(size * 2, size / 2, 0)) {
                val edges = List(count) { ids.random(random) to ids.random(random) } +
                    listOf(ids.first() to 99L, 99L to ids.last(), 99L to 99L)
                val expected = teams.mapValues { CombatInterest.expand(it.value, edges, valid) }
                assertEquals(expected, combatVisibility(teams, edges, valid))
            }
        }
    }

    @Test fun eachFlowSliceAndRepairMatchesTheOriginalFrontier() {
        if (!available()) return
        val random = Random(713)
        for (edges in io.github.rwpp.api.game.map.MapEdges.entries) {
            for ((w, h) in listOf(1 to 81, 31 to 1, 47 to 35, 129 to 110)) {
                val n = w * h
                val terrain = ByteArray(n) { if (random.nextInt(10) == 0) -1 else random.nextInt(9).toByte() }
                terrain[0] = 0
                val grid = WalkGrid(w, h, 20, terrain, ByteArray(n), edges)
                val reference = RoomFlowField(grid, 0, 0)
                val actual = RoomFlowField(grid, 0, 0)
                repeat(8) {
                    for (budget in listOf(0, 1, 3, 127, 4096, 18000)) {
                        val start = random.nextInt(n)
                        assertEquals(reference.expandJvm(start, budget), actual.expand(start, budget))
                        for (cell in 0 until n) assertEquals(reference.next(cell), actual.next(cell))
                    }
                    val next = grid.buildings.copyOf()
                    repeat(12) { next[random.nextInt(1, n)] = if (random.nextBoolean()) -1 else 0 }
                    grid.updateBuildings(next)?.let { dirty ->
                        assertEquals(reference.repair(dirty), actual.repair(dirty))
                    }
                }
            }
        }
    }

    @Test fun captureClampsSignedCellsAndPreservesColumnOrder() {
        if (!available()) return
        for ((w, h) in listOf(1 to 1, 17 to 35, 512 to 512)) {
            val grid = Array(w) { x -> ByteArray(h) { y -> (x * h + y).toByte() } }
            val expected = ByteArray(w * h) { it.toByte().coerceIn(0, 10) }
            assertContentEquals(expected, nativeStages!!.captureFog(grid, w, h))
        }
    }

    @Test fun checkpointStreamsAreIndependentAcrossObjectsAndRejectCorruption() {
        val random = Random(814)
        val baseline = mutableMapOf<Int, ByteArray>()
        repeat(3) { tick ->
            val previous = baseline.toMap()
            val objects = listOf(65536, 512, 1, 8000, 251).mapIndexed { index, size ->
                val handle = index + 1
                val bytes = previous[handle]?.copyOf() ?: random.nextBytes(size)
                bytes[size - 1] = tick.toByte()
                NativeObjectState(handle, handle.toLong(), "tank", 0f, 0f, 0f, bytes)
            }
            val parts = NativeStateCodec.encode(NativeStateFrame(tick.toLong(), objects), baseline)
            val payload = java.io.ByteArrayOutputStream().apply { parts.forEach { write(it.payload) } }.toByteArray()
            val result = NativeStateCodec.decode(tick.toLong(), payload, previous)
            objects.forEachIndexed { i, obj -> assertContentEquals(obj.bytes, result.objects[i].bytes) }
            assertFailsWith<IllegalArgumentException> { NativeStateCodec.decode(0, payload + 0, previous) }
            if (tick > 0) {
                val stale = previous.mapValues { ByteArray(it.value.size) }
                assertFailsWith<IllegalArgumentException> { NativeStateCodec.decode(0, payload, stale) }
            }
        }
    }
}
