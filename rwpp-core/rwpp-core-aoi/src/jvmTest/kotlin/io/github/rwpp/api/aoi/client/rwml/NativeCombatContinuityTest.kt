package io.github.rwpp.api.aoi.client.rwml

import io.github.rwpp.api.aoi.core.CombatGroups
import io.github.rwpp.api.aoi.rwml.CombatCollisionLinks
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NativeCombatContinuityTest {
    @Test
    fun `brief collision gaps keep the component through repeated contact without sharing visibility`() {
        val collisions = CombatCollisionLinks()
        val components = CombatGroups()
        val units = setOf(10L, 20L)
        val contact = setOf(10L to 20L)

        val references = (0L until 60L).map { tick ->
            val current = if (tick % 2L == 0L) contact else emptySet()
            components.update(units, collisions.update(tick, current, units) { _, _ -> true }).single()
        }
        assertEquals(1, references.map { it.epoch }.distinct().size)

        val split = collisions.update(60, emptySet(), units) { _, _ -> false }
        assertTrue(split.isEmpty(), "A previous collision must not connect different audiences")
        assertEquals(2, components.update(units, split).size)
        assertTrue(collisions.update(61, emptySet(), units) { _, _ -> true }.isEmpty())

        collisions.update(62, contact, units) { _, _ -> true }
        assertTrue(collisions.update(81, emptySet(), units) { _, _ -> true }.isEmpty())
        collisions.update(82, contact, units) { _, _ -> true }
        assertTrue(collisions.update(83, emptySet(), setOf(10L)) { _, _ -> true }.isEmpty())
    }

    @Test
    fun `overlapping small corrections continue from the displayed position`() {
        val first = RenderOffset(100f, 0f)
        val remaining = decayRenderOffset(first, 120_000_000L)
        assertEquals(RenderOffset(50f, 0f), remaining)
        assertEquals(RenderOffset(150f, 0f), combineRenderCorrection(first, remaining))
        assertEquals(RenderOffset(256f, 0f), combineRenderCorrection(first, RenderOffset(200f, 0f)))
        assertEquals(RenderOffset(0f, 0f), decayRenderOffset(first, 240_000_000L))
        assertNull(combineRenderCorrection(RenderOffset(400f, 0f), remaining))
    }
}
