/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.game.hotkeys

import com.corrodinggames.rts.gameFramework.InputController
import com.corrodinggames.rts.gameFramework.InputControllerButton
import com.corrodinggames.rts.gameFramework.InputControllerInput
import com.corrodinggames.rts.gameFramework.utility.SlickToAndroidKeycodes
import io.github.rwpp.config.Settings
import io.github.rwpp.logic.hotkeys.HotkeySlotKey
import io.github.rwpp.mixin.building.BuildingPlanningSuppressCapturedMoveMixin
import io.github.rwpp.mixin.hud.NativeInterfaceAccessMixin
import io.github.rwpp.mixin.hud.NativeMouseOrderButtonsMixin
import io.github.rwpp.mixin.hud.ReverseMoveInputMixin
import io.github.rwpp.mixin.movement.SingleUnitMoveInputMixin
import io.github.rwpp.mixin.orders.AeroNativeOrderClickMixin
import io.github.rwpp.mixin.orders.AeroNativeOrderEffectCaptureMixin
import kim.der.relaycn.asm.AsmRegistry
import kim.der.relaycn.asm.transformer.AsmProcessor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReverseMoveInputMixinTest {
    @Test
    fun reverseMoveInputMixinComposesWithInterfaceEngineOrderAndPlanningMixins() {
        val forbidden = setOf(
            "com.corrodinggames.rts.gameFramework.gui.InterfaceEngine",
            "android.graphics.Point",
        )
        for (method in ReverseMoveInputMixin::class.java.declaredMethods) {
            val referenced = method.parameterTypes.map { it.name } + method.returnType.name
            assertTrue(
                referenced.none { it in forbidden },
                "ReverseMoveInputMixin.${method.name} must not expose target/platform classes in JVM descriptor: $referenced",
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
                BuildingPlanningSuppressCapturedMoveMixin::class.java,
                NativeInterfaceAccessMixin::class.java,
                NativeMouseOrderButtonsMixin::class.java,
                SingleUnitMoveInputMixin::class.java,
                ReverseMoveInputMixin::class.java,
            ).forEach(AsmRegistry::register)

            val node = ClassNode().also {
                ClassReader(AsmProcessor().transform(target, source, loader)).accept(it, 0)
            }
            val calls = node.methods.flatMap { method ->
                method.instructions.toArray().filterIsInstance<MethodInsnNode>()
            }
            assertTrue(
                calls.any {
                    it.owner == "io/github/rwpp/mixin/hud/ReverseMoveInputMixin" &&
                        it.name == "dispatchReverseMove"
                },
                "Transformed InterfaceEngine must invoke ReverseMoveInputMixin.dispatchReverseMove",
            )
            assertTrue(
                calls.any {
                    it.owner == "io/github/rwpp/mixin/hud/ReverseMoveInputMixin" &&
                        it.name == "dispatchHeldReverseMove"
                },
                "Transformed InterfaceEngine must invoke ReverseMoveInputMixin.dispatchHeldReverseMove on orderMove",
            )
            assertTrue(
                calls.any {
                    it.owner.contains("BuildingPlanningSuppressCapturedMoveMixin") &&
                        it.name == "suppressCapturedAttackMove"
                },
                "Building planning suppression on orderAttackMove must stay intact",
            )
            assertTrue(
                calls.any {
                    it.owner.contains("AeroNativeOrderEffectCaptureMixin") &&
                        it.name == "attackMoveEffect"
                },
                "Aero order effect capture on orderAttackMove must stay intact",
            )
            assertTrue(
                calls.any {
                    it.owner.contains("AeroNativeOrderClickMixin") &&
                        it.name == "attackMove"
                },
                "Aero order click wrapper on orderAttackMove must stay intact",
            )
        } finally {
            AsmRegistry.clear()
        }
    }

    @Test
    fun defaultReverseMoveIsFWithZeroConflictsAndUserCollisionsAreReported() {
        val previousDevices = InputController.inputDevices
        InputController.inputDevices = object : InputControllerInput() {
            override fun getKeyBindingLabel(keyCode: Int, modifiers: Int): String =
                com.corrodinggames.rts.gameFramework.GameEngine.modifierMaskToString(modifiers) +
                    SlickToAndroidKeycodes.getAndroidKeyName(keyCode)
        }
        try {
            val input = InputController()
            val settings = Settings(hotkeyBindingsMigrationVersion = 1)
            val defaultReport = NativeGameHotkeys.detectConflicts(input, settings)

            val reverseMove = input.allButtons.filterIsInstance<InputControllerButton>()
                .single { it.settingsKey == "rwpp_reverse_move" }
            assertEquals("F", reverseMove.bindingLabel)
            assertFalse(
                defaultReport.hasConflicts,
                "Clean default bindings must start without conflicts, found: ${defaultReport.groups}",
            )

            // Rebinding rwpp_reverse_move to CTRL+L must surface a conflict with cycle_land_factories instead of hiding it.
            settings.hotkeyBindings = mapOf("rwpp_reverse_move" to "CTRL+L")
            val ctrlLReport = NativeGameHotkeys.detectConflicts(input, settings)
            assertEquals("CTRL+L", reverseMove.bindingLabel)
            assertEquals("CTRL+L", input.cycleLandFactoriesButton.bindingLabel)
            assertTrue(ctrlLReport.hasConflicts)
            assertEquals(1, ctrlLReport.conflictCount)
            assertTrue(ctrlLReport.isConflicting("rwpp_reverse_move", 0))
            assertTrue(ctrlLReport.isConflicting("cycle_land_factories", 0))
            assertFalse(ctrlLReport.isConflicting("rwpp_reverse_move", 1))

            // Keycode aliases (DPAD_UP vs native UP on camera_up) must also be detected as conflicts.
            settings.hotkeyBindings = mapOf("rwpp_reverse_move" to "DPAD_UP")
            val aliasReport = NativeGameHotkeys.detectConflicts(input, settings)
            assertTrue(aliasReport.hasConflicts)
            assertTrue(HotkeySlotKey("rwpp_reverse_move", 0) in aliasReport.conflictingSlots)
            assertTrue(HotkeySlotKey("camera_up", 0) in aliasReport.conflictingSlots)

            // Clearing the competing native action resolves the CTRL+L conflict cleanly.
            settings.hotkeyBindings = mapOf(
                "rwpp_reverse_move" to "CTRL+L",
                "cycle_land_factories" to "",
            )
            val clearedReport = NativeGameHotkeys.detectConflicts(input, settings)
            assertFalse(clearedReport.hasConflicts)

            // Returning rwpp_reverse_move to default F with untouched defaults also has zero conflicts.
            val freshInput = InputController()
            val freshSettings = Settings(
                hotkeyBindingsMigrationVersion = 1,
                hotkeyBindings = mapOf("rwpp_reverse_move" to "F"),
            )
            assertFalse(NativeGameHotkeys.detectConflicts(freshInput, freshSettings).hasConflicts)
        } finally {
            InputController.inputDevices = previousDevices
        }
    }
}
