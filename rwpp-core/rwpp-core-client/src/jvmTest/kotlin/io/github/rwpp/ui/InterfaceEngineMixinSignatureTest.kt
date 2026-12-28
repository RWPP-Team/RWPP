package io.github.rwpp.ui

import io.github.rwpp.mixin.building.AeroTerrainEdgeBuildingCommandMixin
import io.github.rwpp.mixin.building.AeroTerrainEdgeBuildingPreviewMixin
import io.github.rwpp.mixin.hud.AeroMinimapPingLifecycleMixin
import io.github.rwpp.mixin.hud.AeroMinimapPingMixin
import io.github.rwpp.mixin.hud.AeroPlacementPromptMixin
import io.github.rwpp.mixin.hud.NativeResourceHudMixin
import io.github.rwpp.mixin.hud.ReverseMoveInputMixin
import io.github.rwpp.mixin.hud.TouchShiftInputMixin
import io.github.rwpp.mixin.nativeaccess.NativeCommandsAccessMixin
import io.github.rwpp.mixin.orders.AeroNativeOrderClickMixin
import io.github.rwpp.mixin.orders.AeroNativeOrderEffectCaptureMixin
import io.github.rwpp.mixin.replay.AeroObserverCommandAccessMixin
import io.github.rwpp.mixin.sandbox.NativeSandboxEditorCommandAccessMixin
import io.github.rwpp.mixin.sandbox.SandboxEditorForceBuildMixin
import kim.der.relaycn.asm.AsmRegistry
import kim.der.relaycn.asm.transformer.AsmProcessor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.JumpInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class InterfaceEngineMixinSignatureTest {
    @Test
    fun minimapPingMixinTransformsTheRealCommandAndOnlyGatesTheMinimapDrawBranch() {
        val target = "com/corrodinggames/rts/gameFramework/gui/InterfaceEngine"
        val loader = javaClass.classLoader
        val original = requireNotNull(loader.getResourceAsStream("$target.class")).use { it.readBytes() }
        AsmRegistry.clear()
        try {
            AsmRegistry.register(AeroMinimapPingMixin::class.java)
            val node = ClassNode()
            ClassReader(AsmProcessor().transform(target, original, loader)).accept(node, 0)
            val command = node.methods.single { it.name == "executeMapPing" }
            val instructions = command.instructions.toArray().toList()
            val settingsReads = instructions.withIndex().filter { (_, instruction) ->
                instruction is FieldInsnNode && instruction.name == "showMapPingsOnMinimap"
            }.map { it.index }
            val gates = instructions.withIndex().filter { (_, instruction) ->
                instruction is MethodInsnNode && instruction.name == "drawNativeMinimapPings"
            }.map { it.index }
            assertEquals(2, settingsReads.size, "The first read belongs to the native disabled-ping warning")
            assertEquals(1, gates.size)
            val minimapBranch = instructions.withIndex().first { (index, instruction) ->
                index > settingsReads[1] && instruction is JumpInsnNode
            }.index
            assertTrue(gates.single() in settingsReads[1] + 1 until minimapBranch,
                "Only the actual minimap draw branch may be suppressed; preserve the native warning condition")
            val calls = instructions.filterIsInstance<MethodInsnNode>()
            assertEquals(4, calls.count { it.name == "spawnEffectMarked" },
                "Retain the original battlefield and minimap effect branches")
            assertTrue(calls.any {
                it.owner == "io/github/rwpp/mixin/hud/AeroMinimapPingMixin" && it.name == "capture"
            })
        } finally {
            AsmRegistry.clear()
        }
    }

    @Test
    fun interfaceEngineMixinCallbacksDoNotResolveTheTargetThroughTheirJvmDescriptors() {
        assertCallbacksDoNotMentionTarget(
            mixins = listOf(
                AeroMinimapPingMixin::class.java,
                AeroTerrainEdgeBuildingCommandMixin::class.java,
                AeroTerrainEdgeBuildingPreviewMixin::class.java,
                AeroObserverCommandAccessMixin::class.java,
                AeroNativeOrderEffectCaptureMixin::class.java,
                AeroNativeOrderClickMixin::class.java,
                NativeCommandsAccessMixin::class.java,
                NativeResourceHudMixin::class.java,
                AeroPlacementPromptMixin::class.java,
                ReverseMoveInputMixin::class.java,
                TouchShiftInputMixin::class.java,
                NativeSandboxEditorCommandAccessMixin::class.java,
                SandboxEditorForceBuildMixin::class.java,
            ),
            targetName = "com.corrodinggames.rts.gameFramework.gui.InterfaceEngine",
        )
    }

    @Test
    fun effectEngineMixinCallbacksDoNotResolveTheTargetThroughTheirJvmDescriptors() {
        assertCallbacksDoNotMentionTarget(
            mixins = listOf(AeroMinimapPingLifecycleMixin::class.java),
            targetName = "com.corrodinggames.rts.gameFramework.effects.EffectEngine",
        )
    }

    private fun assertCallbacksDoNotMentionTarget(
        mixins: List<Class<*>>,
        targetName: String,
    ) {
        val callbackAnnotations = setOf(
            "kim.der.relaycn.asm.api.annotation.AsmInject",
            "kim.der.relaycn.asm.api.annotation.ModifyReturnValue",
            "kim.der.relaycn.asm.api.annotation.ModifyExpressionValue",
            "kim.der.relaycn.asm.api.annotation.WrapMethod",
            "kim.der.relaycn.asm.api.annotation.WrapOperation",
        )
        val declaredMethods = mixins.flatMap { mixin ->
            mixin.declaredMethods.map { method -> mixin to method }
        }
        val callbacks = declaredMethods.filter { (_, method) ->
            method.annotations.any { it.annotationClass.java.name in callbackAnnotations }
        }
        assertTrue(callbacks.isNotEmpty(), "Mixins for $targetName should expose annotated callbacks")
        val targetTypedMethod = declaredMethods.firstOrNull { (_, method) ->
            method.parameterTypes.any { it.name == targetName } || method.returnType.name == targetName
        }
        assertFalse(
            targetTypedMethod != null,
            "${targetTypedMethod?.first?.name}.${targetTypedMethod?.second?.name} must not mention the transforming target in its JVM descriptor",
        )
    }
}
