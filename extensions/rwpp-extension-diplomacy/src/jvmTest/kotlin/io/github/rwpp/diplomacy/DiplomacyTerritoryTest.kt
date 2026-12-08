package io.github.rwpp.diplomacy

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DiplomacyTerritoryTest {
    private val first = TerritoryClaim(1, 0f, 0f, 10f, 10f)
    private val second = TerritoryClaim(2, 8f, 0f, 18f, 10f)
    private val territory = DiplomacyTerritory(listOf(first, second))

    @Test
    fun footprintRequiresAreaAndFiltersByOwner() {
        assertTrue(territory.intersects(7f, 4f, 8.01f, 6f) { it == 2 })
        assertFalse(territory.intersects(7f, 4f, 8f, 6f) { it == 2 })
        assertFalse(territory.intersects(9f, 4f, 9f, 6f) { true })
        assertFalse(territory.intersects(-5f, -5f, 0f, 0f) { true })
        assertEquals(listOf(first, second), territory.claimsIntersecting(9f, -1f, 11f, 1f))
    }

    @Test
    fun sweepBlocksCrossingEvenWithOutsideEndpointsAndIgnoresAllowedOwners() {
        assertTrue(territory.blocksMovement(-2f, 5f, 20f, 5f) { it == 1 })
        assertTrue(territory.blocksMovement(5f, 12f, 5f, -2f) { it == 1 })
        assertFalse(territory.blocksMovement(-2f, 5f, 7f, 5f) { it == 2 })
    }

    @Test
    fun touchingOrFollowingTheBoundaryIsNotEntry() {
        assertFalse(territory.blocksMovement(-1f, 1f, 1f, -1f) { true })
        assertFalse(territory.blocksMovement(-1f, 0f, 19f, 0f) { true })
        assertFalse(territory.blocksMovement(-1f, 5f, 0f, 5f) { true })
        assertTrue(territory.blocksMovement(0f, 5f, 1f, 5f) { true })
    }

    @Test
    fun existingIntruderCanExitButCannotStayAtTheSameDepthOrGoDeeper() {
        assertFalse(territory.blocksMovement(2f, 5f, 1f, 5f) { true })
        assertFalse(territory.blocksMovement(2f, 5f, -1f, 5f) { true })
        assertFalse(territory.blocksMovement(2f, 5f, 2f, 1f) { true })
        assertFalse(territory.blocksMovement(2f, 5f, 2f, 5f) { true })
        assertTrue(territory.blocksMovement(2f, 5f, 2f, 4f) { true })
        assertTrue(territory.blocksMovement(2f, 5f, 3f, 5f) { true })
        assertTrue(territory.blocksMovement(2f, 5f, 15f, 5f) { it == 1 })
    }

    @Test
    fun diagonalCornerExitMustReduceDepthWithoutFirstGoingDeeper() {
        assertFalse(territory.blocksMovement(2f, 3f, 1f, -1f) { it == 1 })
        assertTrue(territory.blocksMovement(2f, 3f, 3f, 2f) { it == 1 })
        assertTrue(territory.blocksMovement(2f, 3f, 3f, -1f) { it == 1 })
        assertTrue(territory.blocksMovement(-1f, 2f, 2f, -1f) { it == 1 })
    }

    @Test
    fun exitFromOneClaimDoesNotOverrideAnotherClaim() {
        assertFalse(territory.blocksMovement(9f, 5f, 11f, 5f) { it == 1 })
        assertTrue(territory.blocksMovement(9f, 5f, 11f, 5f) { true })
        assertFalse(territory.blocksMovement(7f, 1f, 9f, 0.5f) { it == 1 })
        assertTrue(territory.blocksMovement(7f, 1f, 9f, 0.5f) { true })
    }
}
