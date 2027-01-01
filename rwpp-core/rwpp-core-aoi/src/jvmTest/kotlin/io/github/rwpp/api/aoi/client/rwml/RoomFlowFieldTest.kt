/*
 * Copyright 2023-2026 RWPP contributors
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */
package io.github.rwpp.api.aoi.client.rwml

import kotlin.test.*
import io.github.rwpp.api.game.map.MapEdges
import com.corrodinggames.rts.game.units.WaypointType

class RoomFlowFieldTest {
    @Test fun smallAlternatingCorrectionsSettleWithoutDelayingSharpTurns() {
        var heading = 0f
        repeat(40) { tick ->
            heading = steadyTravelHeading(heading, if (tick % 2 == 0) .8f else -.8f)
            assertTrue(kotlin.math.abs(heading) < .3f)
        }
        assertEquals(12f, steadyTravelHeading(12f, 12.15f))
        assertEquals(-45f, steadyTravelHeading(10f, -45f))
        assertEquals(10f, steadyTravelHeading(2f, 10f))
        assertTrue(steadyTravelHeading(179f, -179f) in 179.1f..180f)
        assertTrue(steadyTravelHeading(-179f, 179f) in -180f..-179.1f)
        repeat(24) { heading = steadyTravelHeading(heading, 5f) }
        assertTrue(heading in 4.69f..5f)
    }

    @Test fun connectedRoutesUseOnlyEnabledAxesAndStopLookAheadAtEachSeam() {
        for (edges in MapEdges.entries) {
            val grid = WalkGrid(19, 13, 20, ByteArray(247), ByteArray(247), edges)
            val goal = 17 * 13 + 11
            val start = 13 + 1
            val field = RoomFlowField(grid, goal, 0)
            field.expand(start, 500)
            var cell = start
            var acrossX = 0
            var acrossY = 0
            repeat(grid.count) {
                if (cell == goal) return@repeat
                val n = field.next(cell)
                assertTrue(n >= 0)
                val dx = kotlin.math.abs(n / 13 - cell / 13)
                val dy = kotlin.math.abs(n % 13 - cell % 13)
                if (grid.crosses(cell, n)) {
                    assertEquals(cell, field.legEnd(cell))
                    assertEquals(-1, field.lookAhead(cell, grid.x(cell), grid.y(cell), 1f))
                    if (dx == 18 && dy == 0) acrossX++
                    else if (dy == 12 && dx == 0) acrossY++
                    else fail("Illegal diagonal seam transition")
                } else assertEquals(field.legEnd(n), field.legEnd(cell))
                cell = n
            }
            assertEquals(goal, cell)
            assertEquals(if (edges.horizontal) 1 else 0, acrossX)
            assertEquals(if (edges.vertical) 1 else 0, acrossY)
        }
    }

    @Test fun obstructedSeamFindsRemoteExitAndRepairsBothSides() {
        val w = 80
        val h = 48
        val grid = WalkGrid(w, h, 20, ByteArray(w * h), ByteArray(w * h), MapEdges.Horizontal)
        val start = h * 4 + 20
        val goal = h * (w - 5) + 20
        val field = RoomFlowField(grid, goal, 0)
        field.expand(start, grid.count)
        assertEquals(20, field.legEnd(start))
        fun change(wall: ByteArray) {
            val dirty = assertNotNull(grid.updateBuildings(wall))
            assertTrue(dirty[grid.block(0, 20)] && dirty[grid.block(w - 1, 20)])
            field.repair(dirty)
            while (!field.settled(start) && field.searching) field.expand(start, 31)
            val fresh = RoomFlowField(grid, goal, 0)
            fresh.expand(start, grid.count)
            assertEquals(fresh.legEnd(start), field.legEnd(start))
            assertEquals(fresh.next(start), field.next(start))
        }
        val wall = ByteArray(w * h)
        for (y in 10..30) wall[(w - 1) * h + y] = -1
        change(wall)
        val entry = field.legEnd(start)
        assertTrue(entry in 0 until h && entry !in 10..30)
        assertEquals(entry + (w - 1) * h, field.next(entry))
        change(ByteArray(w * h).apply { fill(-1, 0, h) })
        assertEquals(goal, field.legEnd(start))
        change(ByteArray(w * h))
        assertEquals(20, field.legEnd(start))
    }

    @Test fun seamCanBeatAnInteriorDetourEvenWhenGoalIsOnTheNearHalf() {
        val h = 40
        val grid = WalkGrid(32, h, 20, ByteArray(32 * h).apply { fill(-1, 8 * h, 9 * h) },
            ByteArray(32 * h), MapEdges.Horizontal)
        val start = 5 * h + 20
        val field = RoomFlowField(grid, 12 * h + 20, 0)
        field.expand(start, grid.count)
        assertEquals(20, field.legEnd(start))
        assertTrue(field.lookAhead(start, grid.x(start), grid.y(start), 2f) in 0 until start)
    }

    @Test fun columnsSeparateBeforeContactAndReleaseAfterPassing() {
        fun column(x: Float, gx: Float, team: Int = 0) = MarchColumn().apply {
            reset(team, gx, 0f)
            add(x, -15f, 11f)
            add(x, 15f, 11f)
        }
        val east = column(-150f, 320f)
        val west = column(150f, -320f)
        east.consider(column(150f, -320f, 1))
        assertEquals(0f, east.bias(-150f, 0f, 1f, 0f, 0f, 0f))
        east.consider(west)
        west.consider(east)
        val right = east.bias(-150f, 0f, 1f, 0f, 0f, 0f)
        assertTrue(right in .01f.. .45f)
        assertEquals(right, west.bias(150f, 0f, -1f, 0f, 0f, 0f))
        assertTrue(east.bias(-150f, 0f, 1f, 0f, 0f, 10f) > right)
        val passed = column(100f, 320f)
        passed.consider(column(-100f, -320f))
        assertEquals(0f, passed.bias(100f, 0f, 1f, 0f, 0f, 0f))
    }

    @Test fun travelDoesNotTakeOverScriptedActions() {
        for (type in listOf(WaypointType.attack, WaypointType.attackMove, WaypointType.patrol,
            WaypointType.guard, WaypointType.follow, WaypointType.repair, WaypointType.reclaim,
            WaypointType.build, WaypointType.loadInto, WaypointType.loadUp)) assertTrue(travelOrder(type))
        assertFalse(travelOrder(WaypointType.triggerAction))
        assertFalse(travelOrder(WaypointType.setPassiveTarget))
    }

    @Test fun reciprocalPassAndCrossingPriority() {
        fun passingBias(along: Float, across: Float, lateral: Float, clearance: Float, front: Float): Float {
            val oncoming = isOncoming(along, across)
            if (!oncoming && (!isCrossing(along, across) || lateral <= 0f)) return 0f
            return passingTurn(oncoming, lateral, clearance, front)
        }
        assertTrue(passingBias(-1f, 0f, 0f, 26f, 70f) > 0f)
        assertTrue(passingBias(-1f, 0f, 20f, 26f, 50f) < 0f)
        assertTrue(passingBias(0f, -1f, 30f, 26f, 30f) > 0f)
        assertEquals(0f, passingBias(0f, 1f, -30f, 26f, 30f))
        assertEquals(0f, passingBias(1f, 0f, 0f, 26f, 30f))
    }

    @Test fun detectOnlyClosingPaths() {
        assertEquals(5f, contactTime(20f, 0f, -2f, 0f, 10f))
        assertEquals(0f, contactTime(4f, 0f, -2f, 0f, 10f))
        assertFalse(contactTime(10f, 0f, 2f, 0f, 10f).isFinite())
        assertFalse(contactTime(10f, 12f, -2f, 0f, 10f).isFinite())
    }

    @Test fun passageClearsBeforeSwitchingDirections() {
        val gate = Passage(1, 10f, 10f, true)
        for (t in 0 until 11000 step 20) {
            assertTrue(gate.allow(t, 1, false))
            assertFalse(gate.allow(t, -1, false))
        }
        assertFalse(gate.allow(11000, -1, false))
        assertFalse(gate.allow(11020, 1, false))
        assertTrue(gate.allow(11040, 1, true))
        assertTrue(gate.allow(12500, -1, false))
        assertFalse(gate.allow(12500, 1, false))
    }

    @Test fun bothEntrancesOfThickWallShareTheSameGate() {
        for (opening in 1..2) {
            val g = grid()
            for (x in 5..6) for (y in 0..7) if (y !in 3 until 3 + opening) g.buildings[x * 8 + y] = -1
            for ((a, b) in listOf(11 to 83, 83 to 11)) {
                val f = RoomFlowField(g, b, 0)
                f.expand(a, 200)
                val lane = RoomFlowField.Lane()
                assertTrue(f.lane(a, g.x(a), g.y(a), 9f, lane))
                assertTrue(lane.singleFile)
                assertEquals(120f, lane.gateX)
                assertEquals(60f + opening * 10f, lane.gateY)
            }
        }
    }

    @Test fun incrementalWaveMatchesFreshSearchAcrossBlockBoundaries() {
        val grid = WalkGrid(80, 48, 20, ByteArray(3840), ByteArray(3840))
        val goal = 2 * 48 + 22
        val field = RoomFlowField(grid, goal, 0)
        val start = 77 * 48 + 22
        field.expand(start, 4000)
        assertNull(grid.updateBuildings(grid.buildings.copyOf()))
        for (column in listOf(63, 48, 31, 32, 63, 31, 32, 48)) {
            val next = grid.buildings.copyOf()
            for (y in 5..42) {
                val i = column * 48 + y
                next[i] = if (next[i].toInt() == -1) 0 else -1
            }
            val dirty = assertNotNull(grid.updateBuildings(next))
            assertTrue(field.repair(dirty))
            assertTrue(field.settled(goal))
            val fresh = RoomFlowField(grid, goal, 0)
            fresh.expand(start, 4000)
            repeat(600) { field.expand(start, 7) }
            for (i in 0 until grid.count) assertEquals(fresh.next(i), field.next(i), "column=$column cell=$i")
        }
    }

    private fun grid() = WalkGrid(12, 8, 20, ByteArray(96), ByteArray(96))

    @Test fun opposingRoutesKeepRightAndUseSeparateApproaches() {
        val g = grid()
        for (y in 0..7) if (y !in 2..5) g.buildings[5 * 8 + y] = -1
        fun approach(from: Int, to: Int): RoomFlowField.Lane {
            val f = RoomFlowField(g, to, 0)
            f.expand(from, 200)
            val lane = RoomFlowField.Lane()
            assertTrue(f.lane(from, g.x(from), g.y(from), 9f, lane))
            assertTrue(g.corridor(g.x(from), g.y(from), lane.x, lane.y, 9f))
            return lane
        }
        val east = approach(11, 83)
        val west = approach(83, 11)
        assertTrue(east.y - west.y > 22f)
        assertTrue(east.x < west.x)
    }

    @Test fun outsideFilesCanOnlyBypassAnExposedWallWithAClearExit() {
        val g = WalkGrid(64, 64, 20, ByteArray(4096), ByteArray(4096))
        for (y in 12..52) if (y !in 31..33) g.buildings[32 * 64 + y] = -1
        val east = 48 * 64 + 32
        val west = 16 * 64 + 32
        val f = RoomFlowField(g, east, 0)
        val out = RoomFlowField.Lane()
        fun flank(row: Int): Boolean {
            val start = 21 * 64 + row
            return f.flank(start, west, g.x(start), g.y(start), 9f, out)
        }
        assertFalse(flank(33))
        assertFalse(flank(17))
        assertTrue(flank(47))
        assertTrue(out.y > 53 * 20 && !out.singleFile)
        for (y in 53..63) g.buildings[32 * 64 + y] = -1
        assertFalse(flank(47))
    }

    @Test fun cornerAndNarrowClearanceAreCheckedInBothDirections() {
        val g = grid()
        g.buildings[1] = -1
        g.terrain[8] = -1
        assertFalse(g.clear(10f, 10f, 30f, 30f))
        assertFalse(g.clear(30f, 30f, 10f, 10f))
        assertTrue(g.clear(30f, 25f, 170f, 25f))
        assertFalse(g.corridor(30f, 25f, 170f, 25f, 9f))
        assertFalse(g.clear(-1f, 10f, 10f, 10f))
        val field = RoomFlowField(g, 9, 0)
        field.expand(0, 200)
        assertFalse(field.settled(0))
        assertEquals(-1, field.next(0))
    }

    @Test fun slicingExpansionDoesNotChangeThePathOrSkipTheOnlyOpening() {
        val g = grid()
        for (y in 0..7) if (y != 6) g.buildings[5 * 8 + y] = -1
        val start = 9
        val goal = 81
        val sliced = RoomFlowField(g, goal, 0)
        val all = RoomFlowField(g, goal, 0)
        all.expand(start, 200)
        repeat(100) { assertTrue(sliced.expand(start, 1) in 0..1) }
        var at = start
        val seen = mutableSetOf<Int>()
        while (at != goal) {
            assertTrue(seen.add(at))
            val next = sliced.next(at)
            assertEquals(all.next(at), next)
            assertTrue(next >= 0)
            val look = sliced.lookAhead(at, g.x(at), g.y(at), 8f)
            assertTrue(look >= 0 && g.clear(g.x(at), g.y(at), g.x(look), g.y(look)))
            at = next
        }
        assertTrue(5 * 8 + 6 in seen)
    }
    @Test fun bendProgressIsMonotonicAtTheWallTip() {
        assertEquals(0f, bendProgress(0f, 40f, 80f, 20f))
        assertTrue(bendProgress(30f, 40f, 80f, 20f) < bendProgress(40f, 40f, 20f, 20f))
        assertEquals(1f, bendProgress(40f, 40f, 0f, 20f))
    }
}
