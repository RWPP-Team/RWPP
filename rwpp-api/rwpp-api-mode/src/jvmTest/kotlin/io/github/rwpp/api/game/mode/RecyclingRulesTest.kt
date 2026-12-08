/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.game.mode

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RecyclingRulesTest {
    @Test
    fun globalRestrictionBlocksReclaimOrdersAndTargetActionOnly() {
        assertTrue(
            shouldCancelRecyclingCommand(
                actionId = null,
                isReclaimWaypoint = true,
                disableAllRecycling = true,
                disabledUnitNames = emptySet(),
                actionTargetName = null,
                waypointTargetName = null,
                reclaimTargetUnresolved = false,
            ),
        )
        assertTrue(
            shouldCancelRecyclingCommand(
                actionId = RecyclingRulesMode.RECLAIM_TARGET_ACTION_ID,
                isReclaimWaypoint = false,
                disableAllRecycling = true,
                disabledUnitNames = emptySet(),
                actionTargetName = null,
                waypointTargetName = null,
                reclaimTargetUnresolved = false,
            ),
        )
        assertFalse(
            shouldCancelRecyclingCommand(
                actionId = "move",
                isReclaimWaypoint = false,
                disableAllRecycling = true,
                disabledUnitNames = emptySet(),
                actionTargetName = null,
                waypointTargetName = null,
                reclaimTargetUnresolved = false,
            ),
        )
    }

    @Test
    fun targetedRestrictionMatchesWaypointAndActionTargetsByNormalizedName() {
        val disabledUnits = setOf(normalizeRecyclingUnitName("u_commandCenter"))

        assertTrue(
            shouldCancelRecyclingCommand(
                actionId = null,
                isReclaimWaypoint = true,
                disableAllRecycling = false,
                disabledUnitNames = disabledUnits,
                actionTargetName = null,
                waypointTargetName = "commandCenter",
                reclaimTargetUnresolved = false,
            ),
        )
        assertTrue(
            shouldCancelRecyclingCommand(
                actionId = RecyclingRulesMode.RECLAIM_TARGET_ACTION_ID,
                isReclaimWaypoint = false,
                disableAllRecycling = false,
                disabledUnitNames = disabledUnits,
                actionTargetName = "COMMANDCENTER",
                waypointTargetName = null,
                reclaimTargetUnresolved = false,
            ),
        )
        assertFalse(
            shouldCancelRecyclingCommand(
                actionId = null,
                isReclaimWaypoint = true,
                disableAllRecycling = false,
                disabledUnitNames = disabledUnits,
                actionTargetName = null,
                waypointTargetName = "tank",
                reclaimTargetUnresolved = false,
            ),
        )
    }

    @Test
    fun unresolvedReclaimTargetsAndTargetActionsFailClosedOnlyWhenSpecificRestrictionsExist() {
        assertTrue(
            shouldCancelRecyclingCommand(
                actionId = null,
                isReclaimWaypoint = true,
                disableAllRecycling = false,
                disabledUnitNames = setOf(normalizeRecyclingUnitName("commandCenter")),
                actionTargetName = null,
                waypointTargetName = null,
                reclaimTargetUnresolved = true,
            ),
        )
        assertFalse(
            shouldCancelRecyclingCommand(
                actionId = RecyclingRulesMode.RECLAIM_TARGET_ACTION_ID,
                isReclaimWaypoint = false,
                disableAllRecycling = false,
                disabledUnitNames = setOf(normalizeRecyclingUnitName("commandCenter")),
                actionTargetName = null,
                waypointTargetName = null,
                reclaimTargetUnresolved = false,
            ),
        )
        assertTrue(
            shouldCancelRecyclingCommand(
                actionId = RecyclingRulesMode.RECLAIM_TARGET_ACTION_ID,
                isReclaimWaypoint = false,
                disableAllRecycling = false,
                disabledUnitNames = setOf(normalizeRecyclingUnitName("commandCenter")),
                actionTargetName = null,
                waypointTargetName = null,
                reclaimTargetUnresolved = true,
            ),
            "an unresolved c_2 target must not bypass specific-unit recycling restrictions",
        )
        assertFalse(
            shouldCancelRecyclingCommand(
                actionId = RecyclingRulesMode.RECLAIM_TARGET_ACTION_ID,
                isReclaimWaypoint = false,
                disableAllRecycling = false,
                disabledUnitNames = emptySet(),
                actionTargetName = null,
                waypointTargetName = null,
                reclaimTargetUnresolved = true,
            ),
            "unknown targets remain allowed when no specific-unit restriction is active",
        )
    }
}
