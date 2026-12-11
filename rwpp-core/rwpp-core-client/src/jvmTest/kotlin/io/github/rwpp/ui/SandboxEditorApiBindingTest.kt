/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.corrodinggames.rts.game.units.UnitTypeInterface
import com.corrodinggames.rts.game.units.actions.EditorActionButton
import com.corrodinggames.rts.game.units.actions.SpecialAction
import io.github.rwpp.api.game.sandbox.SandboxUnitField
import io.github.rwpp.api.ui.aero.AeroFocusTracker
import io.github.rwpp.game.hud.hudActionLabelForUnit
import io.github.rwpp.game.sandbox.SandboxUnitDataField
import io.github.rwpp.game.sandbox.toApiField
import io.github.rwpp.game.sandbox.toInternalField
import io.github.rwpp.mixin.sandbox.SandboxModReloadMixin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SandboxEditorApiBindingTest {
    @Test
    fun publicAndInternalUnitFieldsStayInStrictParity() {
        assertEquals(SandboxUnitDataField.entries.size, SandboxUnitField.entries.size)
        for (internalField in SandboxUnitDataField.entries) {
            val apiField = internalField.toApiField()
            assertEquals(internalField, apiField.toInternalField())
            assertEquals(internalField.labelKey, apiField.labelKey)
            assertEquals(internalField.minimum, apiField.minimum)
            assertEquals(internalField.maximum, apiField.maximum)
            assertEquals(internalField.integral, apiField.integral)
            assertEquals(internalField.customOnly, apiField.customOnly)
        }
    }

    @Test
    fun modReloadAlertCaptureCollectsDeduplicatedWarningsAndRestoresNesting() {
        assertFalse(SandboxModReloadMixin.captureAlert("outside"))
        val (outerResult, outerWarnings) = SandboxModReloadMixin.withAlertCapture {
            assertTrue(SandboxModReloadMixin.captureAlert("warn-1"))
            assertTrue(SandboxModReloadMixin.captureAlert("warn-1"))
            val (innerResult, innerWarnings) = SandboxModReloadMixin.withAlertCapture {
                assertTrue(SandboxModReloadMixin.captureAlert("inner-warn"))
                42
            }
            assertEquals(42, innerResult)
            assertEquals(listOf("inner-warn"), innerWarnings)
            assertTrue(SandboxModReloadMixin.captureAlert("warn-2"))
            "ok"
        }
        assertEquals("ok", outerResult)
        assertEquals(listOf("warn-1", "warn-2"), outerWarnings)
        assertFalse(SandboxModReloadMixin.captureAlert("after"))
    }

    @Test
    fun editorActionButtonUsesDynamicDisplayNameWithCount() {
        var aiFrozen = false
        val action = object : EditorActionButton("freezeAllAI_test") {
            override fun getDisplayDescription(): String = "Freeze all AI"
            override fun getDisplayName(): String = "Freeze AI"
            override fun getDisplayNameWithCount(): String = if (aiFrozen) "Unfreeze AIs" else "Freeze AI"
            override fun getUnitType(): UnitTypeInterface? = null
            override fun compareTo(other: Any?): Int = 0
        }
        assertEquals("Freeze AI", hudActionLabelForUnit(action, null))
        aiFrozen = true
        assertEquals("Unfreeze AIs", hudActionLabelForUnit(action, null))
        aiFrozen = false
        assertEquals("Freeze AI", hudActionLabelForUnit(action, null))
    }

    @Test
    fun aeroFocusTrackerTracksBoundsAndClearsOnBlur() {
        val tracker = AeroFocusTracker()
        val token = Any()
        assertFalse(tracker.hasActiveFocus())
        tracker.onFocused(token, Rect(10f, 20f, 110f, 60f))
        assertTrue(tracker.hasActiveFocus())
        assertTrue(tracker.containsRootPoint(Offset(50f, 40f)))
        assertFalse(tracker.containsRootPoint(Offset(200f, 40f)))
        tracker.updateBounds(token, Rect(100f, 20f, 200f, 60f))
        assertTrue(tracker.containsRootPoint(Offset(150f, 40f)))
        assertFalse(tracker.containsRootPoint(Offset(50f, 40f)))
        tracker.onBlurred(token)
        assertFalse(tracker.hasActiveFocus())
        assertFalse(tracker.containsRootPoint(Offset(150f, 40f)))
    }
}
