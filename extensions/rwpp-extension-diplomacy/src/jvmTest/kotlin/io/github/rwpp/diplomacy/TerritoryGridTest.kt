/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

package io.github.rwpp.diplomacy

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TerritoryGridTest {
    private val grid = TerritoryGrid(cellSize = 100f, columns = 4, rows = 3)

    @Test
    fun ownerLookupAndRectangleMarking() {
        grid.mark(WorldRect(120f, 120f, 260f, 200f), owner = 2)
        assertEquals(2, grid.ownerAtWorld(150f, 150f))
        assertEquals(-1, grid.ownerAtWorld(50f, 50f))
        assertEquals(2, grid.ownerAtWorld(250f, 190f))
        assertEquals(-1, grid.ownerAtWorld(300f, 150f))
        assertEquals(2, grid.ownerAt(1, 1))
    }

    @Test
    fun movementIntoBlockedCellIsRejectedButLeavingIsAllowed() {
        grid.mark(WorldRect(200f, 0f, 300f, 100f), owner = 3)
        assertTrue(grid.blocksMovement(150f, 50f, 250f, 50f) { it == 3 })
        assertFalse(grid.blocksMovement(250f, 50f, 150f, 50f) { it == 3 })
        assertFalse(grid.blocksMovement(250f, 50f, 290f, 50f) { it == 3 })
        assertFalse(grid.blocksMovement(250f, 50f, 250f, 250f) { it == 3 })
        assertFalse(grid.blocksMovement(250f, 50f, 250f, 50f) { it == 3 })
    }

    @Test
    fun placementAndPreviewUseTheSameCells() {
        grid.mark(WorldRect(200f, 100f, 300f, 200f), owner = 4)
        assertTrue(grid.blocksPlacement(WorldRect(190f, 90f, 210f, 110f)) { it == 4 })
        assertFalse(grid.blocksPlacement(WorldRect(0f, 0f, 90f, 90f)) { it == 4 })
        assertEquals(listOf(2 to 1), grid.blockingCells(WorldRect(190f, 90f, 210f, 110f)) { it == 4 })
        assertFalse(grid.blocksPlacement(WorldRect(190f, 90f, 210f, 110f)) { it >= 0 && it != 4 })
    }

    @Test
    fun marginNeverOverwritesAnotherCore() {
        grid.mark(WorldRect(100f, 100f, 200f, 200f), owner = 2)
        grid.mark(WorldRect(200f, 100f, 300f, 200f), owner = 3)
        assertEquals(2, grid.ownerAtWorld(110f, 110f))
        assertEquals(3, grid.ownerAtWorld(210f, 110f))
        // A margin cannot take an existing core, but fills unclaimed cells.
        grid.markIfEmpty(WorldRect(50f, 50f, 350f, 250f), owner = 4)
        assertEquals(2, grid.ownerAtWorld(110f, 110f))
        assertEquals(3, grid.ownerAtWorld(210f, 110f))
        assertEquals(4, grid.ownerAtWorld(60f, 60f))
    }

    @Test
    fun copyAndRawOwnersRoundTrip() {
        grid.mark(WorldRect(0f, 0f, 400f, 300f), owner = 1)
        val copy = grid.copy()
        val decoded = TerritoryGrid.decode(copy.cellSize, copy.columns, copy.rows, copy.rawOwners())
        assertEquals(1, decoded.ownerAtWorld(399f, 299f))
        copy.clear()
        assertEquals(-1, copy.ownerAtWorld(10f, 10f))
        assertEquals(1, grid.ownerAtWorld(10f, 10f))
    }

    @Test
    fun teamZeroBlocksConstructionAndAnOutsideToOutsideCrossing() {
        grid.mark(WorldRect(100f, 0f, 200f, 100f), 0)
        assertEquals(0, grid.ownerAtWorld(150f, 50f))
        assertTrue(grid.blocksPlacement(WorldRect(90f, 25f, 110f, 75f)) { it == 0 })
        assertTrue(grid.blocksMovement(50f, 50f, 250f, 50f) { it == 0 })
        assertFalse(grid.blocksMovement(50f, 110f, 250f, 110f) { it == 0 })
    }
}
