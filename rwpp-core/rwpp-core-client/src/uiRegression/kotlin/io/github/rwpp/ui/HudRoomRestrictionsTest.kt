package io.github.rwpp.ui

import io.github.rwpp.api.game.RwppRoomRules
import io.github.rwpp.game.hud.isHudActionRestricted
import io.github.rwpp.game.hud.isHudReclaimTargetRestricted
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HudRoomRestrictionsTest {
    @Test
    fun bannedUnitDisablesProductionWithoutDisablingOtherActions() {
        val rules = RwppRoomRules(bannedUnits = setOf("tank"))
        assertTrue(isHudActionRestricted(rules, "u_tank", null, producesUnit = true, reclaims = false, setsHoldFire = false))
        assertTrue(isHudActionRestricted(rules, null, "tank", producesUnit = true, reclaims = false, setsHoldFire = false))
        assertFalse(isHudActionRestricted(rules, "u_tank", "tank", producesUnit = false, reclaims = false, setsHoldFire = false))
        assertFalse(isHudActionRestricted(rules, "u_hoverTank", "hoverTank", producesUnit = true, reclaims = false, setsHoldFire = false))
    }

    @Test
    fun selectedReclaimTypesRejectTargetsWithoutDisablingTheWholeButton() {
        val rules = RwppRoomRules(recyclingDisabledUnits = setOf("tank"))
        assertFalse(isHudActionRestricted(rules, "c_2", null, producesUnit = false, reclaims = true, setsHoldFire = false))
        assertTrue(isHudReclaimTargetRestricted(rules, "u_Tank"))
        assertFalse(isHudReclaimTargetRestricted(rules, "builder"))
        assertTrue(isHudActionRestricted(rules.copy(recyclingDisabled = true), "c_2", null, producesUnit = false, reclaims = true, setsHoldFire = false))
    }

    @Test
    fun holdFireRestrictionStillAllowsResumingFire() {
        val rules = RwppRoomRules(holdFireDisabled = true)
        assertTrue(isHudActionRestricted(rules, null, null, producesUnit = false, reclaims = false, setsHoldFire = true))
        assertFalse(isHudActionRestricted(rules, null, null, producesUnit = false, reclaims = false, setsHoldFire = false))
    }
}
