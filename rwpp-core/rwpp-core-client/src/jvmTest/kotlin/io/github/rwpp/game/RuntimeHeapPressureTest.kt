/*
 * Copyright 2023-2026 RWPP contributors
 * Use of this source code is governed by the RWPP-Team Shield license.
 */

package io.github.rwpp.game

import io.github.rwpp.game.RuntimeHeapPressure.Reclaim
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RuntimeHeapPressureTest {
    @Test
    fun escalatesBeforeHeapExhaustionAndBoundsReclaimsDuringSustainedPressure() {
        val pressure = RuntimeHeapPressure()
        val heap = 512 * MIB
        assertTrue(pressure.shouldSample(1_000))
        assertFalse(pressure.shouldSample(1_499))
        assertEquals(Reclaim.NONE, pressure.observe(1_000, heap, 350 * MIB))
        assertEquals(Reclaim.TRIM, pressure.observe(1_500, heap, 430 * MIB))
        assertEquals(Reclaim.NONE, pressure.observe(2_000, heap, 435 * MIB))
        assertEquals(Reclaim.CRITICAL, pressure.observe(2_500, heap, 484 * MIB))
        assertEquals(Reclaim.NONE, pressure.observe(3_000, heap, 500 * MIB))
        assertEquals(Reclaim.CRITICAL, pressure.observe(22_500, heap, 490 * MIB))
    }

    private companion object {
        const val MIB = 1024L * 1024L
    }
}
