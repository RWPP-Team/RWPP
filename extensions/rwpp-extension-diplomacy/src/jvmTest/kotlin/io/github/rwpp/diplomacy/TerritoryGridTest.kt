/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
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

    @Test
    fun alliedBorderExtractionMergesAdjacentAlliesWithUnifiedColor() {
        // Team 1 occupies (0,0), Team 2 occupies (1,0) — adjacent horizontally.
        grid.mark(WorldRect(0f, 0f, 100f, 100f), owner = 1)
        grid.mark(WorldRect(100f, 0f, 200f, 100f), owner = 2)
        val blocMap = DiplomacySurfaceBuilder.allianceBlocMap(
            players = listOf(1, 2, 3),
            pacts = listOf(PactChange(1, 2, PactLevel.ALLIANCE)),
        )
        assertEquals(1, blocMap[1])
        assertEquals(1, blocMap[2])
        val allianceColor = 0xff33cc99.toInt()
        val borders = DiplomacyNative.extractBorderSegments(
            grid = grid,
            includeOwner = { it >= 0 },
            colorForGroup = { if (it == 1) allianceColor else 0xffff0000.toInt() },
            groupOf = { blocMap[it] ?: it },
            onlyWhenPlacing = false,
        )
        // Outer rectangle (0..200, 0..100) has 4 merged edges and ZERO internal seam at x=100!
        assertEquals(4, borders.size)
        assertTrue(borders.all { it.colorArgb == allianceColor })
        assertTrue(borders.none { it.x1 == 100f && it.x2 == 100f })
    }

    @Test
    fun sharedLensOverlayOnlyResolvesColorsForPresentOwners() {
        grid.mark(WorldRect(0f, 0f, 100f, 100f), owner = 0)
        grid.mark(WorldRect(200f, 100f, 300f, 200f), owner = 3)
        val queried = ArrayList<Int>()
        val lens = buildSharedLensOverlayData(
            current = grid,
            blocByTeam = mapOf(0 to 0, 1 to 0, 3 to 3),
            colorForBloc = { bloc ->
                queried += bloc
                if (bloc == 0) 0xff4cd964.toInt() else 0xff4da6ff.toInt()
            },
        )
        // Must only query colors for blocs actually present on the grid (0 and 3), never all 0..254 slots.
        assertEquals(setOf(0, 3), queried.toSet())
        assertEquals(2, queried.size)
        assertEquals(2, lens.tintAreas.size)
        assertEquals(8, lens.borders.size)
    }
}
