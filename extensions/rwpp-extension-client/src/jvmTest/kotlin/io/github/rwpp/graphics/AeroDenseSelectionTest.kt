package io.github.rwpp.graphics

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AeroDenseSelectionTest {
    @Test
    fun countScalesWithTheWorldArea() {
        val reference = aeroDenseSelectionReferenceSide(8192f, 2560f)
        assertEquals(20f, reference)
        assertEquals(13, aeroDenseSelectionRequiredUnits(10f, 10f, reference))
        assertEquals(50, aeroDenseSelectionRequiredUnits(20f, 20f, reference))
        assertEquals(100, aeroDenseSelectionRequiredUnits(40f, 20f, reference))
        assertEquals(200, aeroDenseSelectionRequiredUnits(40f, 40f, reference))
        assertEquals(2, aeroDenseSelectionRequiredUnits(1f, 1f, reference))
    }

    @Test
    fun aSmallerBoxQualifiesWithFewerUnits() {
        val mark = AeroSelectionMark(Offset(40f, 80f), 7f, Color.Cyan, false)
        val planner = AeroDenseSelection()
        assertTrue(planner.layout(List(12) { mark }, 40f, Color.White).boxes.isEmpty())
        val plan = planner.layout(List(13) { mark }, 40f, Color.White)
        assertEquals(Rect(30f, 70f, 50f, 90f), plan.boxes.single().bounds)
        assertTrue((0 until 13).all(plan::contains))
    }

    @Test
    fun aLargeBoxStaysWholeWhenItsCountMeetsTheAreaThreshold() {
        val planner = AeroDenseSelection()
        val marks = List(200) { index ->
            val x = if ((index / 50) % 2 == 0) 30f else 50f
            val y = if (index < 100) 30f else 50f
            AeroSelectionMark(Offset(x, y), 7f, Color.Cyan, false)
        }
        val wholeBounds = Rect(20f, 20f, 60f, 60f)
        val full = planner.layout(marks, 20f, Color.White)
        assertEquals(wholeBounds, full.boxes.single().bounds)
        assertTrue(marks.indices.all(full::contains))

        val fewer = planner.layout(marks.dropLast(1), 20f, Color.White)
        assertTrue(fewer.boxes.isNotEmpty())
        assertTrue(marks.dropLast(1).withIndex().all { (index, mark) ->
            fewer.boxes.none { it.bounds.contains(mark.center) } || fewer.contains(index)
        })

        val isolated = AeroSelectionMark(Offset(220f, 30f), 7f, Color.Cyan, false)
        val withIsolated = planner.layout(marks + isolated, 20f, Color.White)
        assertEquals(wholeBounds, withIsolated.boxes.single().bounds)
        assertFalse(withIsolated.contains(marks.size))
    }

    @Test
    fun sparseAreasSplitAndAnIsolatedUnitKeepsItsOwnCorners() {
        val marks =
            List(50) { AeroSelectionMark(Offset(30f, 30f), 7f, Color.Cyan, false) } +
            List(50) { AeroSelectionMark(Offset(100f, 30f), 7f, Color.Yellow, false) } +
            AeroSelectionMark(Offset(180f, 30f), 7f, Color.White, false)
        val plan = AeroDenseSelection().layout(marks, 20f, Color.White)
        assertEquals(listOf(Rect(20f, 20f, 40f, 40f), Rect(90f, 20f, 110f, 40f)), plan.boxes.map { it.bounds })
        assertEquals(listOf(Color.Cyan, Color.Yellow), plan.boxes.map { it.color })
        assertTrue((0 until 100).all(plan::contains))
        assertFalse(plan.contains(100))
    }

    @Test
    fun nearBoxesMergeEvenBelowTheCombinedDensityThreshold() {
        val marks = List(50) { AeroSelectionMark(Offset(30f, 30f), 7f, Color.Cyan, false) } +
            List(50) { AeroSelectionMark(Offset(55f, 30f), 7f, Color.Yellow, true) }
        val plan = AeroDenseSelection().layout(marks, 20f, Color.White)
        val box = plan.boxes.single()
        assertEquals(Rect(20f, 20f, 65f, 40f), box.bounds)
        assertTrue(aeroDenseSelectionRequiredUnits(box.bounds.width, box.bounds.height, 20f) > marks.size)
        assertEquals(Color.White, box.color)
        assertTrue(box.emphasized)
        assertTrue(marks.indices.all(plan::contains))
    }

    @Test
    fun boxesBeyondTheNearbyDistanceStaySeparate() {
        val marks = List(50) { AeroSelectionMark(Offset(30f, 30f), 7f, Color.Cyan, false) } +
            List(50) { AeroSelectionMark(Offset(56f, 30f), 7f, Color.Cyan, false) }
        val plan = AeroDenseSelection().layout(marks, 20f, Color.White)
        assertEquals(2, plan.boxes.size)
        assertTrue(marks.indices.all(plan::contains))
    }

    @Test
    fun existingBoxSurvivesDensityJitterAndReleasesWhenUnitsDisperse() {
        val planner = AeroDenseSelection()
        val mark = AeroSelectionMark(Offset(30f, 30f), 7f, Color.Cyan, false)
        val original = planner.layout(List(50) { mark }, 20f, Color.White)
        val jittered = List(40) { mark.copy(center = Offset(31f, 30f)) }
        assertTrue(planner.layout(jittered, 20f, Color.White).boxes.isEmpty())
        var last = original
        repeat(8) { index ->
            last = planner.layout(if (index % 2 == 0) jittered else List(50) { mark }, 20f, Color.White, last)
            assertEquals(1, last.boxes.size)
        }
        assertTrue(planner.layout(List(37) { mark }, 20f, Color.White, last).boxes.isEmpty())
        val elsewhere = List(40) { mark.copy(center = Offset(250f, 250f)) }
        assertTrue(planner.layout(elsewhere, 20f, Color.White, last).boxes.isEmpty())
    }

    @Test
    fun joinedBoxesStayTogetherAcrossSmallChangesInGapAndDensity() {
        val planner = AeroDenseSelection()
        val left = AeroSelectionMark(Offset(30f, 30f), 7f, Color.Cyan, false)
        fun marks(right: Float, count: Int) = List(count) { left } +
            List(count) { left.copy(center = Offset(right, 30f)) }
        var last = planner.layout(marks(55f, 50), 20f, Color.White)
        assertEquals(1, last.boxes.size)
        repeat(6) { i ->
            val moved = if (i % 2 == 0) marks(56f, 40) else marks(55f, 50)
            last = planner.layout(moved, 20f, Color.White, last)
            assertEquals(1, last.boxes.size)
            assertTrue(moved.indices.all(last::contains))
        }
        assertEquals(2, planner.layout(marks(59f, 50), 20f, Color.White, last).boxes.size)
    }
}
