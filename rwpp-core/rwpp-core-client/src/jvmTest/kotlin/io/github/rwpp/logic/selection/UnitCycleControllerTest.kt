package io.github.rwpp.logic.selection

import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.InputController
import com.corrodinggames.rts.gameFramework.InputControllerInput
import com.corrodinggames.rts.gameFramework.utility.SlickToAndroidKeycodes
import io.github.rwpp.config.Settings
import io.github.rwpp.game.hotkeys.NativeGameHotkeys
import io.github.rwpp.logic.hotkeys.hotkeyActionLabel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UnitCycleControllerTest {
    private fun entry(id: Long, building: Boolean = false, type: String = "tank") =
        UnitCycleController.UnitEntry(unit = id, id = id, isBuilding = building, groupKey = type)

    @Test
    fun cyclesMobileUnitsForwardAndBackwardWithWrapAround() {
        val controller = UnitCycleController()
        val units = listOf(
            entry(30L, building = true, type = "factory"),
            entry(10L, building = false, type = "tank"),
            entry(20L, building = false, type = "artillery"),
            entry(40L, building = false, type = "builder"),
        )
        assertEquals(10L, controller.cycleUnit("m", 0, units, emptySet(), forward = true))
        assertEquals(20L, controller.cycleUnit("m", 0, units, setOf(10L), forward = true))
        assertEquals(40L, controller.cycleUnit("m", 0, units, setOf(20L), forward = true))
        assertEquals(10L, controller.cycleUnit("m", 0, units, setOf(40L), forward = true))
        assertEquals(40L, controller.cycleUnit("m", 0, units, setOf(10L), forward = false))
        assertEquals(20L, controller.cycleUnit("m", 0, units, setOf(40L), forward = false))
    }

    @Test
    fun fallsBackToBuildingsWhenNoMobileUnitsExist() {
        val controller = UnitCycleController()
        val buildings = listOf(
            entry(5L, building = true, type = "cc"),
            entry(8L, building = true, type = "extractor"),
        )
        assertEquals(5L, controller.cycleUnit("m", 0, buildings, emptySet(), forward = true))
        assertEquals(8L, controller.cycleUnit("m", 0, buildings, setOf(5L), forward = true))
        assertEquals(5L, controller.cycleUnit("m", 0, buildings, setOf(8L), forward = false))
    }

    @Test
    fun cyclesSubgroupsWhileRememberingMixedParentSelectionAndResetsOnManualChange() {
        val controller = UnitCycleController()
        val t1 = entry(1L, type = "heavyTank")
        val t2 = entry(2L, type = "heavyTank")
        val a1 = entry(3L, type = "artillery")
        val b1 = entry(4L, type = "builder")
        val extra = entry(9L, type = "scout")
        val all = listOf(t1, t2, a1, b1, extra)
        val mixed = listOf(t1, t2, a1, b1)

        // First forward Tab isolates first subgroup (heavyTank) while remembering full mixed pool.
        assertEquals(listOf(1L, 2L), controller.cycleSubgroup("m", 0, all, mixed, forward = true))
        // Second forward Tab advances to artillery from the remembered pool.
        assertEquals(listOf(3L), controller.cycleSubgroup("m", 0, all, listOf(t1, t2), forward = true))
        // Third forward Tab advances to builder.
        assertEquals(listOf(4L), controller.cycleSubgroup("m", 0, all, listOf(a1), forward = true))
        // Backward Shift+Tab steps back to artillery.
        assertEquals(listOf(3L), controller.cycleSubgroup("m", 0, all, listOf(b1), forward = false))
        // Manual selection of a single unrelated unit resets the remembered pool (returns null).
        assertNull(controller.cycleSubgroup("m", 0, all, listOf(extra), forward = true))

        // First backward Shift+Tab on a fresh mixed selection jumps directly to the last subgroup.
        assertEquals(listOf(4L), controller.cycleSubgroup("m", 0, all, mixed, forward = false))
    }

    @Test
    fun newUnitAndSubgroupDefaultHotkeysHaveZeroConflictsAndValidLabels() {
        val previousDevices = InputController.inputDevices
        InputController.inputDevices = object : InputControllerInput() {
            override fun getKeyBindingLabel(keyCode: Int, modifiers: Int): String =
                GameEngine.modifierMaskToString(modifiers) + SlickToAndroidKeycodes.getAndroidKeyName(keyCode)
        }
        try {
            val input = InputController()
            val report = NativeGameHotkeys.detectConflicts(input, Settings(hotkeyBindingsMigrationVersion = 1))
            assertFalse(report.hasConflicts, "Unexpected default hotkey conflicts: ${report.groups}")
            val keys = NativeGameHotkeys.buttons(input).map { it.settingsKey }.toSet()
            assertTrue("rwpp_next_unit" in keys)
            assertTrue("rwpp_previous_unit" in keys)
            assertTrue("rwpp_next_subgroup" in keys)
            assertTrue("rwpp_previous_subgroup" in keys)
            assertEquals("rwpp.hotkeys.action.rwppNextUnit", hotkeyActionLabel("RWPP Next Unit") { k, _ -> k })
            assertEquals("rwpp.hotkeys.action.rwppPreviousUnit", hotkeyActionLabel("RWPP Previous Unit") { k, _ -> k })
            assertEquals("rwpp.hotkeys.action.rwppNextSubgroup", hotkeyActionLabel("RWPP Next Subgroup") { k, _ -> k })
            assertEquals("rwpp.hotkeys.action.rwppPreviousSubgroup", hotkeyActionLabel("RWPP Previous Subgroup") { k, _ -> k })
        } finally {
            InputController.inputDevices = previousDevices
        }
    }
}
