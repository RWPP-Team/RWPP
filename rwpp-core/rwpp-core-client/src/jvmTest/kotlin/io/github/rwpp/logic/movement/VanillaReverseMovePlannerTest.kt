/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.logic.movement

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VanillaReverseMovePlannerTest {
    @Test
    fun unrestrictedAndNonReversibleUnitsGroupIntoSingleMove() {
        val units = listOf(
            VanillaReverseUnit(id = 1L, x = 100f, y = 100f, reverseSpeedPercentage = 1.0f, ignoresBody = false),
            VanillaReverseUnit(id = 2L, x = 120f, y = 100f, reverseSpeedPercentage = 0.25f, ignoresBody = false),
            VanillaReverseUnit(id = 3L, x = 140f, y = 100f, reverseSpeedPercentage = 0.80f, ignoresBody = true),
        )
        val commands = VanillaReverseMovePlanner.plan(
            units = units,
            targetX = 500f,
            targetY = 600f,
            mapWidth = 1000f,
            mapHeight = 1000f,
            initialQueued = false,
        )
        assertEquals(1, commands.size)
        assertEquals(listOf(1L, 2L, 3L), commands[0].unitIds)
        assertEquals(500f, commands[0].targetX, 0.01f)
        assertEquals(600f, commands[0].targetY, 0.01f)
        assertFalse(commands[0].queued)
    }

    @Test
    fun restrictedUnitsSubdivideIntoIndividualShortHopsByNativeTier() {
        val lowTier = VanillaReverseMovePlanner.plan(
            units = listOf(VanillaReverseUnit(10L, 100f, 100f, reverseSpeedPercentage = 0.60f, ignoresBody = false)),
            targetX = 325f,
            targetY = 100f,
            mapWidth = 1000f,
            mapHeight = 1000f,
            initialQueued = false,
        )
        assertEquals(3, lowTier.size)
        assertEquals(listOf(175f, 250f, 325f), lowTier.map { it.targetX })
        assertEquals(listOf(false, true, true), lowTier.map { it.queued })
        assertTrue(lowTier.all { it.unitIds == listOf(10L) })

        val midTier = VanillaReverseMovePlanner.plan(
            units = listOf(VanillaReverseUnit(11L, 50f, 50f, reverseSpeedPercentage = 0.75f, ignoresBody = false)),
            targetX = 50f,
            targetY = 350f,
            mapWidth = 1000f,
            mapHeight = 1000f,
            initialQueued = true,
        )
        assertEquals(2, midTier.size)
        assertEquals(listOf(200f, 350f), midTier.map { it.targetY })
        assertTrue(midTier.all { it.queued })

        val highTier = VanillaReverseMovePlanner.plan(
            units = listOf(VanillaReverseUnit(12L, 0f, 0f, reverseSpeedPercentage = 0.90f, ignoresBody = false)),
            targetX = 800f,
            targetY = 0f,
            mapWidth = 1000f,
            mapHeight = 1000f,
            initialQueued = false,
        )
        assertEquals(2, highTier.size)
        assertEquals(listOf(400f, 800f), highTier.map { it.targetX })
    }

    @Test
    fun respectsCommandBudgetAndGroupsOverflowUnits() {
        val units = (1L..40L).map { id ->
            VanillaReverseUnit(id = id, x = 100f, y = 100f, reverseSpeedPercentage = 0.60f, ignoresBody = false)
        }
        val commands = VanillaReverseMovePlanner.plan(
            units = units,
            targetX = 400f,
            targetY = 100f,
            mapWidth = 1000f,
            mapHeight = 1000f,
            initialQueued = false,
            maxCommands = 10,
        )
        assertEquals(10, commands.size)
        assertTrue(commands.take(9).all { it.unitIds.size == 1 && !it.queued })
        assertEquals(31, commands.last().unitIds.size)
        assertEquals((1L..40L).toSet(), commands.flatMap { it.unitIds }.toSet())
    }

    @Test
    fun clampsOutOfBoundsTargetsAndIgnoresInvalidInputs() {
        assertTrue(
            VanillaReverseMovePlanner.plan(
                emptyList(),
                targetX = 100f,
                targetY = 100f,
                mapWidth = 500f,
                mapHeight = 500f,
                initialQueued = false,
            ).isEmpty(),
        )
        assertTrue(
            VanillaReverseMovePlanner.plan(
                listOf(VanillaReverseUnit(1L, 10f, 10f, 0.6f, false)),
                targetX = Float.NaN,
                targetY = 100f,
                mapWidth = 500f,
                mapHeight = 500f,
                initialQueued = false,
            ).isEmpty(),
        )

        val clamped = VanillaReverseMovePlanner.plan(
            units = listOf(VanillaReverseUnit(1L, 10f, 10f, reverseSpeedPercentage = 1.0f, ignoresBody = false)),
            targetX = -50f,
            targetY = 900f,
            mapWidth = 500f,
            mapHeight = 500f,
            initialQueued = false,
        )
        assertEquals(1, clamped.size)
        assertEquals(0f, clamped[0].targetX, 0.01f)
        assertEquals(499f, clamped[0].targetY, 0.01f)
    }
}
