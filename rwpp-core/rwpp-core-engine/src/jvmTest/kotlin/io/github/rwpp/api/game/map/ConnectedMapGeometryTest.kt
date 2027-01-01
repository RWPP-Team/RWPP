package io.github.rwpp.api.game.map

import com.corrodinggames.rts.gameFramework.CommonUtils
import io.github.rwpp.api.game.RwppRoomOptions
import io.github.rwpp.api.game.impl.RwppRoomProtocol
import io.github.rwpp.api.mixin.game.ConnectedMapUnitMixin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ConnectedMapGeometryTest {
    @Test
    fun closedCollisionMathMatchesTheNativeCommonUtilsBits() {
        val previous = NativeMapEdges.edges
        val previousOptions = RwppRoomProtocol.movementOptions
        try {
            NativeMapEdges.edges = MapEdges.Closed
            RwppRoomProtocol.movementOptions = RwppRoomOptions(exclusive = true)
            for ((x, y, toX, toY) in listOf(
                floatArrayOf(0f, 0f, 1f, 1f),
                floatArrayOf(-17.25f, 91.5f, 33.75f, -4.5f),
                floatArrayOf(Float.MIN_VALUE, -0f, -Float.MIN_VALUE, 0f),
            )) {
                val expectedDistance = CommonUtils.distanceSquared(x, y, toX, toY)
                val actualDistance = ConnectedMapUnitMixin.collisionDistance(x, y, toX, toY)
                assertEquals(expectedDistance.toRawBits(), actualDistance.toRawBits())
                val expectedAngle = CommonUtils.angleBetweenPoints(x, y, toX, toY)
                val actualAngle = ConnectedMapUnitMixin.collisionDirection(x, y, toX, toY)
                assertEquals(expectedAngle.toRawBits(), actualAngle.toRawBits())
            }
        } finally {
            NativeMapEdges.edges = previous
            RwppRoomProtocol.movementOptions = previousOptions
        }
    }

    @Test
    fun movementUsesPairedPassableTilesAlongTheShorterRoute() {
        val leg = NativeMapEdges.route(MapEdges.Horizontal, 190f, 70f, 30f, 70f, 10, 10, 20, 20) { x, y ->
            x != 0 || y != 3
        }
        assertEquals(MapEdgeLeg(190f, 50f, 10f, 50f), leg)

        assertNull(NativeMapEdges.route(MapEdges.Vertical, 190f, 70f, 30f, 70f, 10, 10, 20, 20) { _, _ -> true })
        assertNull(NativeMapEdges.route(MapEdges.Both, 190f, 70f, 30f, 70f, 10, 10, 20, 20) { x, _ -> x != 0 })
    }

    @Test
    fun spatialSearchSplitsTheRangeAndKeepsShortDisplacements() {
        assertEquals(listOf(180f..200f, 0f..10f), ConnectedMapSpatial.bands(195f, 15f, 200f, wrap = true))
        assertEquals(listOf(0f..20f, 190f..200f), ConnectedMapSpatial.bands(5f, 15f, 200f, wrap = true))
        assertEquals(listOf(0f..200f), ConnectedMapSpatial.bands(5f, 100f, 200f, wrap = true))
        assertEquals(20f, NativeMapEdges.offset(-180f, 200f))
        assertEquals(-20f, NativeMapEdges.offset(180f, 200f))
    }
}
