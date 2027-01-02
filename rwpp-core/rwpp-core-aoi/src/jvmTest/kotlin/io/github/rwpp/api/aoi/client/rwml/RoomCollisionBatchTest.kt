package io.github.rwpp.api.aoi.client.rwml

import com.corrodinggames.rts.game.units.Unit as GameUnit
import com.corrodinggames.rts.game.units.land.Tank
import com.corrodinggames.rts.gameFramework.utility.UnitList
import sun.misc.Unsafe
import io.github.rwpp.api.game.RwppRoomOptions
import io.github.rwpp.api.game.map.MapEdges
import kotlin.random.Random
import kotlin.test.*

class RoomCollisionBatchTest {
    @Test fun sectorMaskRetainsEveryPassingDirection() {
        val cosine = FloatArray(720) { kotlin.math.cos(Math.toRadians(it * .5)).toFloat() }
        val sine = FloatArray(720) { kotlin.math.sin(Math.toRadians(it * .5)).toFloat() }
        for (i in cosine.indices) {
            val mask = encounterMask(cosine[i], sine[i])
            for (j in cosine.indices) {
                val along = cosine[i] * cosine[j] + sine[i] * sine[j]
                val across = cosine[i] * sine[j] - sine[i] * cosine[j]
                if (isOncoming(along, across) || isCrossing(along, across)) {
                    assertTrue(mask and (1 shl trafficSector(cosine[j], sine[j])) != 0)
                }
            }
        }
    }

    @Test fun trafficWindowCoversImmediateTravelAcrossCellEdges() {
        for (start in 0..255) for (angle in 0..359) {
            val forward = kotlin.math.cos(Math.toRadians(angle.toDouble())).toFloat()
            val pivot = trafficPivot(start.toFloat(), forward)
            for (distance in 0..64 step 4) {
                val position = start + forward * distance
                if (position >= 0f) assertTrue((position.toInt() shr 6) in pivot - 1..pivot)
            }
        }
    }

    @Test fun roomBoundary() {
        assertFalse(RoomCollisionBatch.enabled(RwppRoomOptions()))
        assertFalse(RoomCollisionBatch.enabled(RwppRoomOptions(exclusive = true, mapEdges = MapEdges.Both)))
        assertTrue(RoomCollisionBatch.enabled(RwppRoomOptions(exclusive = true)))
    }

    @Test fun overlapsMatchBruteForceWithAliasesAndChangingPrefixes() {
        val random = Random(625)
        val grid = ContactGrid()
        grid.reserve(1024)
        for (count in listOf(1024, 47, 2, 0, 351, 1024)) {
            for (i in 0 until count) {
                val x = random.nextFloat() * 700 - 350 + if (i % 3 == 0) 3072 else 0
                val y = random.nextFloat() * 700 - 350
                val layer = random.nextInt(1, 4) * if (i % 3 == 1) -1 else 1
                grid.set(i, x, y, if (i % 7 == 0) 34f else 12f, layer)
            }
            val d = grid.data
            val expected = mutableSetOf<Pair<Int, Int>>()
            for (i in 0 until count) for (j in 0 until i) {
                val a = i * 4
                val b = j * 4
                val r = d[a + 2] + d[b + 2]
                val dx = d[a] - d[b]
                val dy = d[a + 1] - d[b + 1]
                if (dx * dx + dy * dy < r * r && (grid.active(i) || grid.active(j)) &&
                    kotlin.math.abs(d[a + 3]) == kotlin.math.abs(d[b + 3])) expected.add(j to i)
            }
            val n = grid.find(count)
            fun pairs() = buildList {
                for (run in 0 until grid.runs) {
                    val x = grid.owners[run]
                    val start = if (run == 0) 0 else grid.ends[run - 1]
                    assertTrue(grid.ends[run] > start)
                    for (k in start until grid.ends[run]) add(x to grid.targets[k])
                }
            }
            val ordered = pairs()
            val actual = ordered.map { (x, y) -> minOf(x, y) to maxOf(x, y) }
            assertEquals(n, actual.size)
            assertEquals(expected.size, n)
            assertEquals(expected, actual.toSet())
            val offsets = grid.offsets.copyOf(n * 2)
            assertEquals(n, grid.find(count))
            assertEquals(ordered, pairs())
            assertContentEquals(offsets, grid.offsets.copyOf(n * 2))
        }
    }

    @Test fun denseStackIsBoundedAndCoincidentCentersSeparate() {
        val grid = ContactGrid()
        grid.reserve(1000)
        repeat(1000) { grid.set(it, 0f, 0f, 10f, 1) }
        val n = grid.find(1000)
        assertEquals((0 until 1000).sumOf { minOf(it, 16) }, n)
        assertTrue((0 until n).all { grid.offsets[2 * it] == 3f && grid.offsets[2 * it + 1] == 0f })
        grid.set(1, 20f, 0f, 10f, 1)
        assertEquals(0, grid.find(2))
    }

    private class Body private constructor() : Tank(true) {
        var mass = 1f
        var fixed = false
        var handled = false
        var soft = 0
        var calls = 0
        override fun getUnitTypeInterface(): com.corrodinggames.rts.game.units.UnitTypeInterface =
            com.corrodinggames.rts.game.units.UnitType.tank
        override fun canReceiveOrders() = !fixed
        override fun getDamageOutput() = mass
        override fun getSoftCollisionOnAll(other: GameUnit) = soft
        override fun applyDamage(other: GameUnit, delta: Float): Boolean {
            calls++
            return handled
        }
    }

    private fun body(x: Float): Body {
        val unsafe = Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null) as Unsafe
        return (unsafe.allocateInstance(Body::class.java) as Body).also {
            it.mass = 1f
            it.x = x
            it.radius = 10f
            it.collisionEnabled = true
            it.positionDirty = true
        }
    }

    @Test fun pushesAccumulateOnceWithMassSoftnessAndExistingOffsets() {
        val a = body(0f)
        val b = body(19f)
        a.mass = 3f
        a.pendingPushX = 1f
        b.soft = 2
        val list = UnitList().apply { addUnchecked(a); addUnchecked(b) }
        RoomCollisionBatch.update(list, 1f, 77)
        assertEquals(1, a.calls)
        assertEquals(1, b.calls)
        assertEquals(1f - .55f * .25f, a.pendingPushX, .00001f)
        assertEquals(.55f * .75f, b.pendingPushX, .00001f)
        assertEquals(0f, b.pendingPushY)
        assertSame(b, a.lastCollisionUnit)
        assertSame(a, b.lastCollisionUnit)
        assertEquals(77, b.lastCollisionTick)
    }

    @Test fun runOwnerPreservesEarlierPushAndSkipsHandledContacts() {
        val left = body(0f)
        val middle = body(18f)
        val right = body(36f)
        val list = UnitList().apply { addUnchecked(left); addUnchecked(middle); addUnchecked(right) }
        RoomCollisionBatch.update(list, 1f, 8)
        assertEquals(-.55f, left.pendingPushX, .00001f)
        assertEquals(0f, middle.pendingPushX)
        assertEquals(.55f, right.pendingPushX, .00001f)
        assertEquals(2, middle.calls)
        assertSame(right, middle.lastCollisionUnit)
        right.handled = true
        RoomCollisionBatch.update(list, 1f, 9)
        // The first step's pending push already moved the left endpoint by .55.
        assertEquals((2f - .55f) * .55f * .5f, middle.pendingPushX, .00001f)
        assertEquals(8, right.lastCollisionTick)
        assertSame(left, middle.lastCollisionUnit)
    }

    @Test fun buildingAndModCallbacksAndTransportAreRespected() {
        val a = body(0f)
        val b = body(15f)
        b.fixed = true
        val list = UnitList().apply { addUnchecked(a); addUnchecked(b) }
        a.interactTargetUnit = b
        RoomCollisionBatch.update(list, 1f, 1)
        a.interactTargetUnit = null
        b.transportedBy = a
        RoomCollisionBatch.update(list, 1f, 2)
        assertEquals(0, b.calls)
        assertEquals(-1, b.collisionLayer)
        b.transportedBy = null
        b.handled = true
        RoomCollisionBatch.update(list, 1f, 3)
        assertEquals(1, b.calls)
        assertEquals(0, a.calls)
        assertEquals(0f, a.pendingPushX)
        b.handled = false
        RoomCollisionBatch.update(list, 1f, 4)
        assertEquals(-2.75f, a.pendingPushX)
        assertEquals(0f, b.pendingPushX)
        assertEquals(4, a.lastCollisionTick)
    }
}
