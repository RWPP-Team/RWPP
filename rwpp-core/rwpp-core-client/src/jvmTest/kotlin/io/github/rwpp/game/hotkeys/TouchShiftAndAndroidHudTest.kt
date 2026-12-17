/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.game.hotkeys

import io.github.rwpp.config.HudComponentData
import io.github.rwpp.config.HudComponentDataList
import io.github.rwpp.game.hud.NATIVE_TOUCH_CONTROL_HUD_IDS
import io.github.rwpp.mixin.building.BuildingPlanningRectPlacementMixin
import io.github.rwpp.mixin.building.BuildingPlanningSuppressCapturedMoveMixin
import io.github.rwpp.mixin.hud.AeroPlacementPromptMixin
import io.github.rwpp.mixin.hud.NativeInterfaceAccessMixin
import io.github.rwpp.mixin.hud.NativeMouseOrderButtonsMixin
import io.github.rwpp.mixin.hud.ReverseMoveInputMixin
import io.github.rwpp.mixin.hud.TouchShiftInputMixin
import io.github.rwpp.mixin.movement.SingleUnitMoveInputMixin
import io.github.rwpp.mixin.orders.AeroNativeOrderClickMixin
import io.github.rwpp.mixin.orders.AeroNativeOrderEffectCaptureMixin
import io.github.rwpp.ui.TouchQuickButton
import io.github.rwpp.ui.seedAndroidTouchControls
import kim.der.relaycn.asm.AsmRegistry
import kim.der.relaycn.asm.transformer.AsmProcessor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TouchShiftAndAndroidHudTest {
    @Test
    fun touchShiftMixinComposesWithInterfaceEngineMixinsWithoutTargetDescriptors() {
        val forbidden = setOf(
            "com.corrodinggames.rts.gameFramework.gui.InterfaceEngine",
            "com.corrodinggames.rts.gameFramework.GameEngine",
        )
        for (method in TouchShiftInputMixin::class.java.declaredMethods) {
            val referenced = method.parameterTypes.map { it.name } + method.returnType.name
            assertTrue(
                referenced.none { it in forbidden },
                "TouchShiftInputMixin.${method.name} must not expose target/engine classes in JVM descriptor: $referenced",
            )
        }

        val target = "com/corrodinggames/rts/gameFramework/gui/InterfaceEngine"
        val loader = javaClass.classLoader
        val source = loader.getResourceAsStream("$target.class")!!.use { it.readBytes() }
        AsmRegistry.clear()
        try {
            listOf(
                AeroNativeOrderEffectCaptureMixin::class.java,
                AeroNativeOrderClickMixin::class.java,
                AeroPlacementPromptMixin::class.java,
                BuildingPlanningSuppressCapturedMoveMixin::class.java,
                BuildingPlanningRectPlacementMixin::class.java,
                NativeInterfaceAccessMixin::class.java,
                NativeMouseOrderButtonsMixin::class.java,
                SingleUnitMoveInputMixin::class.java,
                ReverseMoveInputMixin::class.java,
                TouchShiftInputMixin::class.java,
            ).forEach(AsmRegistry::register)

            val node = ClassNode().also {
                ClassReader(AsmProcessor().transform(target, source, loader)).accept(it, 0)
            }
            val isShiftMethod = node.methods.single {
                it.name == "isShiftKeyDown" && it.desc == "(Lcom/corrodinggames/rts/gameFramework/GameEngine;)Z"
            }
            val shiftCalls = isShiftMethod.instructions.toArray().filterIsInstance<MethodInsnNode>()
            assertTrue(
                shiftCalls.any {
                    it.owner == "io/github/rwpp/mixin/hud/TouchShiftInputMixin" &&
                        it.name == "applyTouchShift"
                },
                "Transformed InterfaceEngine.isShiftKeyDown must invoke TouchShiftInputMixin.applyTouchShift",
            )

            val allCalls = node.methods.flatMap { method ->
                method.instructions.toArray().filterIsInstance<MethodInsnNode>()
            }
            assertTrue(
                allCalls.any {
                    it.owner.contains("BuildingPlanningRectPlacementMixin") &&
                        it.name == "keepPlanningBuildingArmed"
                },
                "BuildingPlanningRectPlacementMixin call-site hook on isShiftKeyDown must remain intact",
            )
        } finally {
            AsmRegistry.clear()
        }
    }

    @Test
    fun touchShiftControllerTogglesSafelyAndAutoResetsAcrossMapsOrReplays() {
        TouchShiftController.reset()
        try {
            val mapA = Any()
            val mapB = Any()

            assertFalse(TouchShiftController.isActive)
            assertFalse(TouchShiftController.isActiveForState(mapA, isReplay = false))

            // Blocked in replay, spectator, or without a loaded map.
            assertNull(TouchShiftController.toggleForState(null, isReplay = false, isSpectator = false))
            assertNull(TouchShiftController.toggleForState(mapA, isReplay = true, isSpectator = false))
            assertNull(TouchShiftController.toggleForState(mapA, isReplay = false, isSpectator = true))
            assertFalse(TouchShiftController.isActive)

            // Normal toggle ON -> active for mapA.
            assertEquals(true, TouchShiftController.toggleForState(mapA, isReplay = false, isSpectator = false))
            assertTrue(TouchShiftController.isActive)
            assertTrue(TouchShiftController.isActiveForState(mapA, isReplay = false))

            // Switching to a different map automatically drops Shift so it cannot leak across matches.
            assertFalse(TouchShiftController.isActiveForState(mapB, isReplay = false))
            assertFalse(TouchShiftController.isActive)

            // Re-enable on mapB, then toggle OFF cleanly.
            assertEquals(true, TouchShiftController.toggleForState(mapB, isReplay = false, isSpectator = false))
            assertTrue(TouchShiftController.isActiveForState(mapB, isReplay = false))
            assertEquals(false, TouchShiftController.toggleForState(mapB, isReplay = false, isSpectator = false))
            assertFalse(TouchShiftController.isActive)
            assertFalse(TouchShiftController.isActiveForState(mapB, isReplay = false))
        } finally {
            TouchShiftController.reset()
        }
    }

    @Test
    fun seedAndroidTouchControlsMigratesExistingLayoutsOnceWithoutRestoringDeletedButtons() {
        // Fresh Android install receives every TouchQuickButton and native touch control.
        val freshConfig = HudComponentDataList()
        val freshList = mutableListOf<HudComponentData>()
        seedAndroidTouchControls(freshList, freshConfig)
        assertTrue(freshConfig.touchControlsInitialized)
        assertTrue(freshConfig.touchExtendedControlsInitialized)
        assertTrue(freshConfig.touchNativeControlsInitialized)
        val freshIds = freshList.map { it.id }.toSet()
        assertTrue(TouchQuickButton.allHudIds.all { it in freshIds })
        assertTrue(NATIVE_TOUCH_CONTROL_HUD_IDS.all { it in freshIds })

        // Returning Android player (pre-upgrade layout where user kept FOLLOW + REVERSE_MOVE and deleted SELECT_ALL).
        val legacyConfig = HudComponentDataList(
            touchControlsInitialized = true,
            touchNativeControlsInitialized = true,
            touchExtendedControlsInitialized = false,
        )
        val legacyList = mutableListOf(
            HudComponentData(TouchQuickButton.FOLLOW.hudId, 0f, 0f, relativeX = 0.05f, relativeY = 0.55f),
            HudComponentData(TouchQuickButton.REVERSE_MOVE.hudId, 0f, 0f, relativeX = 0.30f, relativeY = 0.72f),
        )
        seedAndroidTouchControls(legacyList, legacyConfig)
        assertTrue(legacyConfig.touchExtendedControlsInitialized)
        val migratedIds = legacyList.map { it.id }
        // Existing custom positions preserved without duplicates; deleted SELECT_ALL is NOT re-added.
        assertEquals(1, migratedIds.count { it == TouchQuickButton.REVERSE_MOVE.hudId })
        assertFalse(TouchQuickButton.SELECT_ALL.hudId in migratedIds)
        for (extended in TouchQuickButton.extendedHudButtons) {
            assertTrue(extended.hudId in migratedIds, "Missing extended Android HUD button: ${extended.hudId}")
        }

        // If the user removes STOP later, subsequent launches must NOT re-add it.
        legacyList.removeAll { it.id == TouchQuickButton.STOP.hudId }
        seedAndroidTouchControls(legacyList, legacyConfig)
        assertFalse(TouchQuickButton.STOP.hudId in legacyList.map { it.id })
    }

    @Test
    fun allAndroidTouchButtonsAndShiftStopToastsHaveSymmetricI18nAndValidDefaults() {
        val zh = loadI18nProperties("composeResources/io.github.rwpp.generated/files/rwpp_zh.properties")
        val en = loadI18nProperties("composeResources/io.github.rwpp.generated/files/rwpp_en.properties")

        val expectedRequiredIds = setOf(
            "touch_btn_follow",
            "touch_btn_select_all",
            "touch_btn_same_type",
            "touch_btn_builder_types",
            "touch_btn_low_health",
            "touch_btn_auto_load",
            "touch_btn_planning_toggle",
            "touch_btn_select_blueprint",
            "touch_btn_reclaim",
            "touch_btn_reverse_move",
            "touch_btn_previous_unit",
            "touch_btn_next_unit",
            "touch_btn_previous_subgroup",
            "touch_btn_next_subgroup",
            "touch_btn_shift",
            "touch_btn_stop",
        )
        assertEquals(expectedRequiredIds, TouchQuickButton.allHudIds)
        assertEquals(TouchQuickButton.entries.size, TouchQuickButton.allHudIds.size)

        for (button in TouchQuickButton.entries) {
            assertTrue(button.defaultRelativeX in 0f..1f, "${button.hudId} relativeX out of range")
            assertTrue(button.defaultRelativeY in 0f..1f, "${button.hudId} relativeY out of range")
            for (key in listOf(button.displayNameKey, button.labelKey, button.descriptionKey)) {
                assertNotNull(zh.getProperty(key)?.takeIf { it.isNotBlank() }, "Missing zh key: $key")
                assertNotNull(en.getProperty(key)?.takeIf { it.isNotBlank() }, "Missing en key: $key")
            }
        }
        val extraToastKeys = listOf(
            "rwpp.selection.toast.shiftOn",
            "rwpp.selection.toast.shiftOff",
            "rwpp.selection.toast.stopOrdered",
            "rwpp.selection.toast.stopActionCancelled",
            "rwpp.selection.toast.stopNeedSelection",
        )
        for (key in extraToastKeys) {
            assertNotNull(zh.getProperty(key)?.takeIf { it.isNotBlank() }, "Missing zh toast key: $key")
            assertNotNull(en.getProperty(key)?.takeIf { it.isNotBlank() }, "Missing en toast key: $key")
        }
    }

    private fun loadI18nProperties(resourcePath: String): Properties {
        val stream = javaClass.classLoader.getResourceAsStream(resourcePath)
            ?: javaClass.classLoader.getResourceAsStream("files/${resourcePath.substringAfterLast('/')}")
            ?: error("Could not locate i18n properties at $resourcePath")
        return Properties().apply {
            stream.use { input ->
                InputStreamReader(input, StandardCharsets.UTF_8).use { load(it) }
            }
        }
    }
}
