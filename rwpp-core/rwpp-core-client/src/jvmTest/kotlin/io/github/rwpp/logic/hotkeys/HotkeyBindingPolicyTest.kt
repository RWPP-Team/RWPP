/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.logic.hotkeys

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HotkeyBindingPolicyTest {
    @Test
    fun canonicalHotkeyChordNormalizesModifierOrderCaseAndAliases() {
        assertEquals("CTRL+SHIFT+ALT+UP", canonicalHotkeyChord("alt+shift+ctrl+dpad_up"))
        assertEquals("CTRL+SHIFT+ALT+UP", canonicalHotkeyChord("CTRL+SHIFT+ALT+UP"))
        assertEquals("DEL", canonicalHotkeyChord("backspace"))
        assertEquals("FORWARD_DEL", canonicalHotkeyChord("delete"))
        assertEquals("ESCAPE", canonicalHotkeyChord("esc"))
        assertEquals("NUMPAD8", canonicalHotkeyChord("numpad_8"))
        assertEquals("", canonicalHotkeyChord(""))
        assertEquals("", canonicalHotkeyChord("UNKNOWN"))
        assertEquals("", canonicalHotkeyChord("CLEARED"))
    }

    @Test
    fun detectHotkeyConflictsFindsCrossActionAliasAndSameActionSlotDuplicates() {
        val report = detectHotkeyConflicts(
            mapOf(
                "camera_up" to listOf("UP", "NUMPAD8"),
                "rwpp_reverse_move" to listOf("DPAD_UP", "F"),
                "stop" to listOf("F", ""),
                "patrol" to listOf("SHIFT+CTRL+P", "CTRL+SHIFT+P"),
                "guard" to listOf("G", ""),
            )
        )

        assertTrue(report.hasConflicts)
        assertEquals(3, report.conflictCount)

        // Cross-action alias conflict (UP vs DPAD_UP)
        assertTrue(report.isConflicting("camera_up", 0))
        assertFalse(report.isConflicting("camera_up", 1))
        assertTrue(report.isConflicting("rwpp_reverse_move", 0))

        // Cross-action secondary slot conflict (F on slot 1 vs slot 0)
        assertTrue(report.isConflicting("rwpp_reverse_move", 1))
        assertTrue(report.isConflicting("stop", 0))

        // Same-action duplicate slots across different modifier orderings
        assertTrue(report.isConflicting("patrol", 0))
        assertTrue(report.isConflicting("patrol", 1))

        // Unrelated action remains unaffected
        assertFalse(report.isActionConflicting("guard"))
    }

    @Test
    fun detectHotkeyConflictsIgnoresBlanksAndClearsOnceResolved() {
        val clean = detectHotkeyConflicts(
            mapOf(
                "rwpp_reverse_move" to listOf("F", ""),
                "cycle_land_factories" to listOf("CTRL+L", ""),
                "reclaim" to listOf("", ""),
            )
        )
        assertFalse(clean.hasConflicts)
        assertEquals(0, clean.conflictCount)
        assertTrue(clean.conflictingSlots.isEmpty())
    }

    @Test
    fun editableSlotsPreserveDuplicateBindingsOnSameActionSoConflictsStayVisible() {
        val slots = hotkeyEditableSlots(listOf("f", "F")) { it.isNotBlank() }
        assertEquals(listOf("F", "F"), slots)
        val report = detectHotkeyConflicts(mapOf("rwpp_reverse_move" to slots))
        assertTrue(report.hasConflicts)
        assertTrue(report.isConflicting("rwpp_reverse_move", 0))
        assertTrue(report.isConflicting("rwpp_reverse_move", 1))
    }
}
