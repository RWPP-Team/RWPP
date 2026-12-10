/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.ui

import io.github.rwpp.api.game.sandbox.SandboxUnitField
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
}
