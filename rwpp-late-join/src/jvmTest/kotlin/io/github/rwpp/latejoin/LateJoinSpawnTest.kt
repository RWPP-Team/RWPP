package io.github.rwpp.latejoin

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LateJoinSpawnTest {
    @Test
    fun usesTheNativeSpawnWhenItIsUsable() {
        val marker = SpawnTile(4, 2)
        assertEquals(marker, chooseSpawnTile(8, 7, marker, Random(1)) { true })
    }

    @Test
    fun findsTheOnlySafeTileWhenTheMapHasNoUsableMarker() {
        val open = SpawnTile(6, 5)
        assertEquals(open, chooseSpawnTile(8, 7, SpawnTile(3, 2), Random(2)) { it == open })
        assertEquals(open, chooseSpawnTile(8, 7, null, Random(2)) { it == open })
    }

    @Test
    fun visitsEveryInteriorTileOnceWhenNoSiteIsAvailable() {
        val checked = mutableListOf<SpawnTile>()
        assertNull(chooseSpawnTile(5, 4, SpawnTile(0, 0), Random(3)) {
            checked += it
            false
        })
        assertEquals((1..3).flatMap { column -> (1..2).map { row -> SpawnTile(column, row) } }.toSet(), checked.toSet())
        assertEquals(6, checked.size)
    }
}
