/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.logic.selection

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SameTypeSelectionTrackerTest {
    @Test
    fun secondTapWithinWindowExpandsMapWideAndDisarms() {
        val tracker = SameTypeSelectionTracker(windowMillis = 500L)
        val map = Any()

        assertFalse(tracker.recordTap(map, teamId = 0, unitTypeKey = "tank", nowMillis = 1_000L))
        assertTrue(tracker.recordTap(map, teamId = 0, unitTypeKey = "tank", nowMillis = 1_450L))
        // A third tap starts a fresh cycle rather than immediately expanding again.
        assertFalse(tracker.recordTap(map, teamId = 0, unitTypeKey = "tank", nowMillis = 1_600L))
        assertTrue(tracker.recordTap(map, teamId = 0, unitTypeKey = "tank", nowMillis = 2_100L))
    }

    @Test
    fun expiredOrDifferentContextResetsToSingleTap() {
        val tracker = SameTypeSelectionTracker(windowMillis = 500L)
        val mapA = Any()
        val mapB = Any()

        assertFalse(tracker.recordTap(mapA, teamId = 0, unitTypeKey = "tank", nowMillis = 1_000L))
        assertFalse(tracker.recordTap(mapA, teamId = 0, unitTypeKey = "tank", nowMillis = 1_501L))
        assertFalse(tracker.recordTap(mapA, teamId = 0, unitTypeKey = "heavyTank", nowMillis = 1_600L))
        assertFalse(tracker.recordTap(mapA, teamId = 1, unitTypeKey = "heavyTank", nowMillis = 1_700L))
        assertFalse(tracker.recordTap(mapB, teamId = 1, unitTypeKey = "heavyTank", nowMillis = 1_800L))
        assertTrue(tracker.recordTap(mapB, teamId = 1, unitTypeKey = "heavyTank", nowMillis = 2_000L))
    }

    @Test
    fun nonMonotonicTimestampOrNullTypeNeverExpands() {
        val tracker = SameTypeSelectionTracker(windowMillis = 500L)
        val map = Any()

        assertFalse(tracker.recordTap(map, teamId = 0, unitTypeKey = "tank", nowMillis = 2_000L))
        assertFalse(tracker.recordTap(map, teamId = 0, unitTypeKey = "tank", nowMillis = 1_900L))
        assertFalse(tracker.recordTap(map, teamId = 0, unitTypeKey = null, nowMillis = 1_950L))
        assertFalse(tracker.recordTap(map, teamId = 0, unitTypeKey = null, nowMillis = 2_000L))
    }
}
