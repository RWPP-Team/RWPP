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
        assertTrue(isHudActionRestricted(rules, "u_tank", null, true, false, false))
        assertTrue(isHudActionRestricted(rules, null, "tank", true, false, false))
        assertFalse(isHudActionRestricted(rules, "u_tank", "tank", false, false, false))
        assertFalse(isHudActionRestricted(rules, "u_hoverTank", "hoverTank", true, false, false))
    }

    @Test
    fun selectedReclaimTypesRejectTargetsWithoutDisablingTheWholeButton() {
        val rules = RwppRoomRules(recyclingDisabledUnits = setOf("tank"))
        assertFalse(isHudActionRestricted(rules, "c_2", null, false, true, false))
        assertTrue(isHudReclaimTargetRestricted(rules, "u_Tank"))
        assertFalse(isHudReclaimTargetRestricted(rules, "builder"))
        assertTrue(isHudActionRestricted(rules.copy(recyclingDisabled = true), "c_2", null, false, true, false))
    }

    @Test
    fun holdFireRestrictionStillAllowsResumingFire() {
        val rules = RwppRoomRules(holdFireDisabled = true)
        assertTrue(isHudActionRestricted(rules, null, null, false, false, true))
        assertFalse(isHudActionRestricted(rules, null, null, false, false, false))
    }
}
