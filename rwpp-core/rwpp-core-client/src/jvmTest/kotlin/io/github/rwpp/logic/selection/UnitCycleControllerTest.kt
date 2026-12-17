package io.github.rwpp.logic.selection

import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.InputController
import com.corrodinggames.rts.gameFramework.InputControllerInput
import com.corrodinggames.rts.gameFramework.utility.SlickToAndroidKeycodes
import io.github.rwpp.config.Settings
import io.github.rwpp.game.hotkeys.NativeGameHotkeys
import io.github.rwpp.game.hotkeys.SELECTION_TOAST_FADE_IN_MILLIS
import io.github.rwpp.game.hotkeys.SELECTION_TOAST_HOLD_MILLIS
import io.github.rwpp.game.hotkeys.SELECTION_TOAST_TOTAL_MILLIS
import io.github.rwpp.game.hotkeys.SelectionHotkeyFeedback
import io.github.rwpp.game.hotkeys.selectionHotkeyToastAlpha
import io.github.rwpp.logic.hotkeys.hotkeyActionLabel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UnitCycleControllerTest {
    private fun entry(id: Long, building: Boolean = false, type: String = "tank") =
        UnitCycleController.UnitEntry(unit = id, id = id, isBuilding = building, groupKey = type)

    @Test
    fun cyclesUnitsStrictlyWithinSelectedSubgroupAndPreservesMixedParentForTab() {
        val controller = UnitCycleController()
        val t1 = entry(1L, type = "heavyTank")
        val t2 = entry(2L, type = "heavyTank")
        val t3 = entry(3L, type = "heavyTank") // Outside the mixed selection!
        val a1 = entry(10L, type = "artillery")
        val a2 = entry(11L, type = "artillery")
        val b1 = entry(20L, type = "builder")
        val all = listOf(t1, t2, t3, a1, a2, b1)
        val mixed = listOf(t1, t2, a1, a2)

        // Pressing Next Unit directly on a mixed selection starts in subgroup 0 (t1, t2) without leaking to t3 or a1.
        val first = controller.cycleUnit("m", 0, all, mixed, forward = true)
        assertNotNull(first)
        assertEquals(1L, first.unit)
        assertEquals(0, first.index)
        assertEquals(2, first.total)

        val second = controller.cycleUnit("m", 0, all, listOf(t1), forward = true)
        assertNotNull(second)
        assertEquals(2L, second.unit)
        assertEquals(1, second.index)
        assertEquals(2, second.total)

        // Wraps inside [t1, t2] — never escapes to t3 or artillery!
        val wrapped = controller.cycleUnit("m", 0, all, listOf(t2), forward = true)
        assertNotNull(wrapped)
        assertEquals(1L, wrapped.unit)
        assertEquals(0, wrapped.index)

        // Pressing Tab after cycling single units inside subgroup 0 still switches to subgroup 1 (artillery)!
        val nextSubgroup = controller.cycleSubgroup("m", 0, all, listOf(t1), forward = true)
        assertNotNull(nextSubgroup)
        assertEquals(listOf(10L, 11L), nextSubgroup.units)
        assertEquals(1, nextSubgroup.subgroupIndex)
        assertEquals(2, nextSubgroup.subgroupCount)

        // Pressing Previous Unit now steps backward inside artillery [a1, a2].
        val artLast = controller.cycleUnit("m", 0, all, listOf(a1, a2), forward = false)
        assertNotNull(artLast)
        assertEquals(11L, artLast.unit)
        assertEquals(1, artLast.index)
        assertEquals(2, artLast.total)

        val artPrev = controller.cycleUnit("m", 0, all, listOf(a2), forward = false)
        assertNotNull(artPrev)
        assertEquals(10L, artPrev.unit)
        assertEquals(0, artPrev.index)
        assertEquals(2, artPrev.total)
    }

    @Test
    fun cyclesWithinManuallySelectedHomogeneousSubgroupAndSameTypeForSingleSelection() {
        val controller = UnitCycleController()
        val t1 = entry(1L, type = "tank")
        val t2 = entry(2L, type = "tank")
        val t3 = entry(3L, type = "tank")
        val a1 = entry(10L, type = "artillery")
        val all = listOf(t1, t2, t3, a1)

        // Box-selected 2 of 3 tanks: unit cycling stays strictly inside [t1, t2].
        assertEquals(1L, controller.cycleUnit("m", 0, all, listOf(t1, t2), forward = true)?.unit)
        assertEquals(2L, controller.cycleUnit("m", 0, all, listOf(t1), forward = true)?.unit)
        assertEquals(1L, controller.cycleUnit("m", 0, all, listOf(t2), forward = true)?.unit)

        // Manually selecting a single tank (outside previous cycle) cycles all controllable tanks (same-type subgroup).
        val fromSingle = controller.cycleUnit("m", 0, all, listOf(t3), forward = true)
        assertNotNull(fromSingle)
        assertEquals(1L, fromSingle.unit)
        assertEquals(0, fromSingle.index)
        assertEquals(3, fromSingle.total)
        assertEquals(2L, controller.cycleUnit("m", 0, all, listOf(t1), forward = true)?.unit)
        assertEquals(3L, controller.cycleUnit("m", 0, all, listOf(t2), forward = true)?.unit)
        assertEquals(2L, controller.cycleUnit("m", 0, all, listOf(t3), forward = false)?.unit)
    }

    @Test
    fun emptySelectionStartsWithFirstMobileSubgroupOrFallsBackToBuildings() {
        val controller = UnitCycleController()
        val factory = entry(30L, building = true, type = "factory")
        val t1 = entry(10L, building = false, type = "tank")
        val t2 = entry(12L, building = false, type = "tank")
        val a1 = entry(20L, building = false, type = "artillery")
        val all = listOf(factory, t1, t2, a1)

        val first = controller.cycleUnit("m", 0, all, emptyList(), forward = true)
        assertNotNull(first)
        assertEquals(10L, first.unit)
        assertEquals(0, first.index)
        assertEquals(2, first.total)
        assertEquals(12L, controller.cycleUnit("m", 0, all, listOf(t1), forward = true)?.unit)

        // Tab from empty-selection-started cycle jumps cleanly to artillery subgroup!
        val nextGroup = controller.cycleSubgroup("m", 0, all, listOf(t2), forward = true)
        assertNotNull(nextGroup)
        assertEquals(listOf(20L), nextGroup.units)

        val buildingController = UnitCycleController()
        val cc = entry(5L, building = true, type = "cc")
        val cc2 = entry(8L, building = true, type = "cc")
        val buildings = listOf(cc, cc2)
        assertEquals(5L, buildingController.cycleUnit("m", 0, buildings, emptyList(), forward = true)?.unit)
        assertEquals(8L, buildingController.cycleUnit("m", 0, buildings, listOf(cc), forward = true)?.unit)
        assertEquals(5L, buildingController.cycleUnit("m", 0, buildings, listOf(cc2), forward = false)?.unit)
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
        val sub0 = controller.cycleSubgroup("m", 0, all, mixed, forward = true)
        assertEquals(listOf(1L, 2L), sub0?.units)
        assertEquals(0, sub0?.subgroupIndex)
        assertEquals(3, sub0?.subgroupCount)

        // Second forward Tab advances to artillery from the remembered pool.
        assertEquals(listOf(3L), controller.cycleSubgroup("m", 0, all, listOf(t1, t2), forward = true)?.units)
        // Third forward Tab advances to builder.
        assertEquals(listOf(4L), controller.cycleSubgroup("m", 0, all, listOf(a1), forward = true)?.units)
        // Backward Shift+Tab steps back to artillery.
        assertEquals(listOf(3L), controller.cycleSubgroup("m", 0, all, listOf(b1), forward = false)?.units)
        // Manual selection of a single unrelated unit resets the remembered pool (returns null).
        assertNull(controller.cycleSubgroup("m", 0, all, listOf(extra), forward = true))

        // First backward Shift+Tab on a fresh mixed selection jumps directly to the last subgroup.
        val back = controller.cycleSubgroup("m", 0, all, mixed, forward = false)
        assertEquals(listOf(4L), back?.units)
        assertEquals(2, back?.subgroupIndex)
    }

    @Test
    fun selectionHotkeyFeedbackPublishesFadesAndExpiresCleanly() {
        SelectionHotkeyFeedback.clear()
        try {
            val first = SelectionHotkeyFeedback.publish("t", "选择屏幕内同类单位：坦克 × 6", nowMillis = 1000L)
            assertNotNull(first)
            assertEquals("T", first.keyBadge)
            assertEquals(first, SelectionHotkeyFeedback.current(nowMillis = 1500L))
            assertNull(SelectionHotkeyFeedback.current(nowMillis = 1000L + SELECTION_TOAST_TOTAL_MILLIS))

            assertTrue(selectionHotkeyToastAlpha(0L, animated = true) < 0.05f)
            assertEquals(1f, selectionHotkeyToastAlpha(SELECTION_TOAST_FADE_IN_MILLIS + 100L, animated = true))
            val fadeOutMid = selectionHotkeyToastAlpha(
                SELECTION_TOAST_FADE_IN_MILLIS + SELECTION_TOAST_HOLD_MILLIS + 150L,
                animated = true,
            )
            assertTrue(fadeOutMid in 0.4f..0.6f, "Expected mid fade-out alpha ~0.5, got $fadeOutMid")
            assertEquals(0f, selectionHotkeyToastAlpha(SELECTION_TOAST_TOTAL_MILLIS, animated = true))
            assertEquals(1f, selectionHotkeyToastAlpha(10L, animated = false))

            val second = SelectionHotkeyFeedback.publish("tab", "下一个子组", nowMillis = 1200L)
            assertNotNull(second)
            assertTrue(second.sequence > first.sequence)
            assertEquals("TAB", second.keyBadge)
        } finally {
            SelectionHotkeyFeedback.clear()
        }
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
