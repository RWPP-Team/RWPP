package io.github.rwpp.game.camera

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import io.github.rwpp.api.game.map.MapEdges
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ConnectedMapCameraTest {
    @Test
    fun constructionUsesCanonicalTilesAndShowsTheGhostInThePointerCopy() {
        val screenPointer = Offset(1034f, -35f)
        val map = ConnectedMapPeriods(1000f, 800f)
        assertEquals(Offset(34f, 765f), map.canonical(screenPointer))
        val snappedSite = Offset(30f, 760f)
        assertEquals(Offset(1030f, -40f), map.imageNear(snappedSite, screenPointer))
        assertEquals(Offset(34f, -35f), ConnectedMapPeriods(x = 1000f).canonical(screenPointer))
        assertEquals(screenPointer, ConnectedMapPeriods.Closed.canonical(screenPointer))
    }

    @Test
    fun selectionAndMovementMarkersFollowTheVisibleCopy() {
        val map = ConnectedMapPeriods(1000f, 800f)
        val view = Rect(950f, 755f, 1100f, 875f)
        assertTrue(map.contains(view.left, view.top, view.right, view.bottom, 970f, 760f))
        assertTrue(map.contains(view.left, view.top, view.right, view.bottom, 30f, 20f))
        assertFalse(map.contains(view.left, view.top, view.right, view.bottom, 500f, 400f))
        val clicks = mutableListOf<Offset>()
        map.forEachSegment(Offset(30f, 20f), Offset(30f, 20f), view) { _, target -> clicks += target }
        assertEquals(listOf(Offset(1030f, 820f)), clicks)
    }

    @Test
    fun aCrossEdgeOrderDrawsShortSegmentsAndNeverACrossMapChord() {
        val map = ConnectedMapPeriods(x = 1000f)
        val segments = mutableListOf<Pair<Offset, Offset>>()
        map.forEachSegment(Offset(980f, 50f), Offset(20f, 50f), Rect(0f, 0f, 1000f, 100f)) { a, b ->
            segments += a to b
        }
        assertEquals(listOf(Offset(-20f, 50f) to Offset(20f, 50f), Offset(980f, 50f) to Offset(1020f, 50f)), segments)
        segments.clear()
        map.forEachSegment(Offset(980f, 50f), Offset(20f, 50f), Rect(120f, 0f, 880f, 100f)) { a, b ->
            segments += a to b
        }
        assertTrue(segments.isEmpty())
    }

    @Test
    fun viewAndMinimapShareContinuousCoverageAtTheSeam() {
        assertEquals(listOf(MapViewSpan(180f, 20f, 0f), MapViewSpan(0f, 60f, 20f)),
            mapViewSpans(180f, 80f, 200f, true))
        assertEquals(mapViewSpans(180f, 80f, 200f, true), mapViewSpans(-20f, 80f, 200f, true))
        assertEquals(listOf(MapViewSpan(180f, 80f, 0f)), mapViewSpans(180f, 80f, 200f, false))
        assertEquals(listOf(MapViewSpan(100f, 100f, 0f), MapViewSpan(0f, 200f, 100f), MapViewSpan(0f, 50f, 300f)),
            mapViewSpans(100f, 350f, 200f, true))
    }
}

class ConnectedMapSlicesTest {
    @Test
    fun verticalSeamDrawsTwoTranslatedCopiesThatTileTheScreen() {
        val slices = connectedMapSlices(50f, 180f, 80f, 80f, 1f, 200f, 200f, MapEdges.Vertical)
        assertEquals(
            listOf(
                ConnectedMapSlice(50f, 180f, 0f, 0f, 80f, 20f, 0, true),
                ConnectedMapSlice(50f, 0f, 0f, 20f, 80f, 80f, 2, true),
            ),
            slices,
        )
    }

    @Test
    fun bothEdgesTileTheViewWithOneCopyPerCorner() {
        val slices = connectedMapSlices(180f, 180f, 80f, 80f, 2f, 200f, 200f, MapEdges.Both)
        assertEquals(listOf(0, 1, 2, 3), slices.map { it.terrainCopy })
        assertEquals(listOf(0f, 40f, 0f, 40f), slices.map { it.left })
        assertEquals(listOf(0f, 0f, 40f, 40f), slices.map { it.top })
        assertEquals(listOf(40f, 160f, 40f, 160f), slices.map { it.right })
        assertEquals(listOf(40f, 40f, 160f, 160f), slices.map { it.bottom })
        assertEquals(listOf(true, true, true, true), slices.map { it.advancesTerrain })
        // Every copy keeps the native camera inside the map, so terrain never samples past the edge.
        for (slice in slices) {
            assertTrue(slice.cameraX in 0f..<200f, "cameraX ${slice.cameraX}")
            assertTrue(slice.cameraY in 0f..<200f, "cameraY ${slice.cameraY}")
        }
    }

    @Test
    fun closedEdgesProduceTheUntranslatedFastPath() {
        val slices = connectedMapSlices(30f, 40f, 80f, 60f, 1.5f, 200f, 200f, MapEdges.Closed)
        assertEquals(listOf(ConnectedMapSlice(30f, 40f, 0f, 0f, 120f, 90f, 0, true)), slices)
    }
}
