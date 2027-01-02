/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.game.performance

import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwpp.api.extension.WorldGraphicsBridge
import io.github.rwpp.api.extension.WorldGraphicsRenderHook
import io.github.rwpp.mixin.hud.SurvivalWaveTextMixin
import io.github.rwpp.mixin.performance.DesktopFontPerfCache
import io.github.rwpp.mixin.performance.NativeFontKeyCacheMixin
import io.github.rwpp.mixin.performance.NativeJavaCanvasFontWidthMixin
import io.github.rwpp.mixin.performance.NativePostDisplacementSkipMixin
import io.github.rwpp.mixin.performance.NativeTriggerEnginePerfMixin
import io.github.rwpp.mixin.performance.NativeUnitDetectPerfMixin
import io.github.rwpp.api.mixin.event.TriggerMoveDeterminismMixin
import kim.der.relaycn.asm.AsmRegistry
import kim.der.relaycn.asm.transformer.AsmProcessor
import org.newdawn.slick.Color
import org.newdawn.slick.Font
import org.objectweb.asm.ClassReader
import org.objectweb.asm.Type
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NativeEnginePerformanceTest {
    @Test
    fun mapTextViewportCullingRejectsOffscreenLabelsAndKeepsNearEdgeLabels() {
        assertTrue(NativeEnginePerformanceOptimizer.isMapTextPotentiallyVisible(640f, 360f, 1280f, 720f, 18f, false))
        assertTrue(NativeEnginePerformanceOptimizer.isMapTextPotentiallyVisible(-250f, 120f, 1280f, 720f, 18f, false))
        assertTrue(NativeEnginePerformanceOptimizer.isMapTextPotentiallyVisible(1500f, 700f, 1280f, 720f, 24f, true))
        assertFalse(NativeEnginePerformanceOptimizer.isMapTextPotentiallyVisible(-1200f, 360f, 1280f, 720f, 18f, false))
        assertFalse(NativeEnginePerformanceOptimizer.isMapTextPotentiallyVisible(3200f, 360f, 1280f, 720f, 18f, false))
        assertFalse(NativeEnginePerformanceOptimizer.isMapTextPotentiallyVisible(640f, -500f, 1280f, 720f, 18f, false))
        assertFalse(NativeEnginePerformanceOptimizer.isMapTextPotentiallyVisible(640f, 1400f, 1280f, 720f, 18f, false))
    }

    @Test
    fun unitDetectCountRangeMatchesVanillaBoundaries() {
        assertTrue(NativeEnginePerformanceOptimizer.matchesUnitCountRange(1, 1, null))
        assertFalse(NativeEnginePerformanceOptimizer.matchesUnitCountRange(0, 1, null))
        assertTrue(NativeEnginePerformanceOptimizer.matchesUnitCountRange(0, 0, 0))
        assertFalse(NativeEnginePerformanceOptimizer.matchesUnitCountRange(1, 0, 0))
        assertTrue(NativeEnginePerformanceOptimizer.matchesUnitCountRange(3, 1, 3))
        assertFalse(NativeEnginePerformanceOptimizer.matchesUnitCountRange(4, 1, 3))
    }

    @Test
    fun displacementFboSkipRespectsActiveCustomHeatShimmerDisplacement() {
        assertTrue(NativeEnginePerformanceOptimizer.shouldSkipDisplacementPass(nativeLayer3Used = false, hasCustomDisplacementEffects = false))
        assertFalse(NativeEnginePerformanceOptimizer.shouldSkipDisplacementPass(nativeLayer3Used = true, hasCustomDisplacementEffects = false))
        assertFalse(NativeEnginePerformanceOptimizer.shouldSkipDisplacementPass(nativeLayer3Used = false, hasCustomDisplacementEffects = true))
        assertFalse(NativeEnginePerformanceOptimizer.shouldSkipDisplacementPass(nativeLayer3Used = true, hasCustomDisplacementEffects = true))

        WorldGraphicsBridge.clearForTesting()
        try {
            assertFalse(WorldGraphicsBridge.hasCustomDisplacementEffects())
            var shimmerActive = false
            val reg = WorldGraphicsBridge.registerRenderHook(object : WorldGraphicsRenderHook {
                override fun isEnhancedWorldRenderingEnabled(): Boolean = true
                override fun drawWorld(engine: GameEngine, canvas: Any?, frameDelta: Float, invokeNative: () -> Unit) = Unit
                override fun drawMap(map: com.corrodinggames.rts.game.map.Map, frameDelta: Float, invokeNative: () -> Unit) = Unit
                override fun replacesNativeProjectedShadow(unit: com.corrodinggames.rts.game.units.OrderableUnit): Boolean = false
                override fun onAfterEffectLayer(engine: GameEngine, frameDelta: Float, layer: Int) = Unit
                override fun hasCustomDisplacementEffects(): Boolean = shimmerActive
            })
            try {
                assertFalse(WorldGraphicsBridge.hasCustomDisplacementEffects())
                shimmerActive = true
                assertTrue(WorldGraphicsBridge.hasCustomDisplacementEffects())
            } finally {
                reg.close()
            }
            assertFalse(WorldGraphicsBridge.hasCustomDisplacementEffects())
        } finally {
            WorldGraphicsBridge.clearForTesting()
        }
    }

    @Test
    fun desktopFontCodepointBitSetNeverThrashesAbove30ChineseStrings() {
        val fakeFontKey = Any()
        assertTrue(DesktopFontPerfCache.hasAllGlyphs(fakeFontKey, "ASCII 12345"))
        assertFalse(DesktopFontPerfCache.hasAllGlyphs(fakeFontKey, "君士坦丁堡"))

        // Simulate 1,651 distinct Chinese mapText city labels on 15th-century Europe.
        val labels = (0 until 1651).map { idx ->
            val a = (0x4E00 + (idx % 600)).toChar()
            val b = (0x4E00 + ((idx * 7) % 600)).toChar()
            val c = (0x4E00 + ((idx * 13) % 600)).toChar()
            "$a$b$c-$idx"
        }
        for (label in labels) {
            if (!DesktopFontPerfCache.hasAllGlyphs(fakeFontKey, label)) {
                DesktopFontPerfCache.recordGlyphs(fakeFontKey, label)
            }
        }
        // Second frame: 100% hit rate across all 1,651 labels (vanilla 30-slot cache had 0% hit rate).
        for (label in labels) {
            assertTrue(DesktopFontPerfCache.hasAllGlyphs(fakeFontKey, label), "Expected cached hit for $label")
        }

        // Supplementary codepoint (emoji / CJK Ext-B surrogate pair) support.
        val emoji = "\uD83D\uDE00"
        assertFalse(DesktopFontPerfCache.hasAllGlyphs(fakeFontKey, emoji))
        DesktopFontPerfCache.recordGlyphs(fakeFontKey, emoji)
        assertTrue(DesktopFontPerfCache.hasAllGlyphs(fakeFontKey, emoji))
    }

    @Test
    fun desktopFontWidthCacheAvoidsRepeatedGlyphWidthComputation() {
        var calls = 0
        val stubFont = object : Font {
            override fun getWidth(str: String): Int {
                calls++
                return str.length * 14
            }
            override fun getHeight(str: String): Int = 18
            override fun getLineHeight(): Int = 18
            override fun drawString(x: Float, y: Float, text: String) = Unit
            override fun drawString(x: Float, y: Float, text: String, col: Color) = Unit
            override fun drawString(x: Float, y: Float, text: String, col: Color, startIndex: Int, endIndex: Int) = Unit
        }
        assertEquals(56, DesktopFontPerfCache.cachedTextWidth(stubFont, "法兰西王"))
        assertEquals(56, DesktopFontPerfCache.cachedTextWidth(stubFont, "法兰西王"))
        assertEquals(56, DesktopFontPerfCache.cachedTextWidth(stubFont, "法兰西王"))
        assertEquals(1, calls)
    }

    @Test
    fun performanceMixinsWeaveCleanlyWithoutTargetDescriptorsOrConflicts() {
        val allMixins = listOf(
            NativeTriggerEnginePerfMixin::class.java,
            NativeUnitDetectPerfMixin::class.java,
            NativePostDisplacementSkipMixin::class.java,
            NativeFontKeyCacheMixin::class.java,
            NativeJavaCanvasFontWidthMixin::class.java,
        )
        for (mixin in allMixins) {
            for (method in mixin.declaredMethods) {
                val descriptor = Type.getMethodDescriptor(method)
                assertTrue(
                    "com/corrodinggames/rts/" !in descriptor,
                    "${mixin.simpleName}.${method.name} must not expose target classes in descriptor: $descriptor",
                )
            }
        }

        val loader = GameEngine::class.java.classLoader
        fun verifyWeave(
            targetInternalName: String,
            mixins: List<Class<*>>,
            expectedHooks: List<Triple<String, String, String>>,
        ) {
            val bytes = checkNotNull(
                loader.getResourceAsStream("$targetInternalName.class")?.use { it.readBytes() },
            ) { "Missing target class $targetInternalName" }
            AsmRegistry.clear()
            try {
                mixins.forEach { AsmRegistry.register(it) }
                val transformed = AsmProcessor().transform(targetInternalName, bytes, loader)
                val node = ClassNode()
                ClassReader(transformed).accept(node, 0)
                for ((methodName, methodDesc, hookName) in expectedHooks) {
                    val m = node.methods.single { it.name == methodName && it.desc == methodDesc }
                    val found = m.instructions.toArray().any { insn ->
                        insn is MethodInsnNode && insn.name == hookName
                    }
                    assertTrue(found, "Expected $targetInternalName.$methodName$methodDesc to invoke $hookName")
                }
            } finally {
                AsmRegistry.clear()
            }
        }

        // Verify TriggerEngine co-weaves cleanly with SurvivalWaveTextMixin!
        verifyWeave(
            targetInternalName = "com/corrodinggames/rts/gameFramework/trigger/TriggerEngine",
            mixins = listOf(SurvivalWaveTextMixin::class.java, NativeTriggerEnginePerfMixin::class.java),
            expectedHooks = listOf(
                Triple("drawMapTexts", "(F)V", "cullAndDrawMapTexts"),
                Triple("drawMapTexts", "(F)V", "restoreMapTextState"),
                Triple("drawMapTexts", "(F)V", "drawMapText"),
                Triple("findTriggerById", "(Ljava/lang/String;)Lcom/corrodinggames/rts/gameFramework/trigger/MapTrigger;", "findTriggerByIdFast"),
                Triple("findTriggerByUniqueId", "(Ljava/lang/String;)Lcom/corrodinggames/rts/gameFramework/trigger/MapTrigger;", "findTriggerByUniqueIdFast"),
                Triple("updateTriggers", "(I)V", "beginTriggerUpdateSpatialGrid"),
                Triple("updateTriggers", "(I)V", "endTriggerUpdateSpatialGrid"),
                Triple("captureNeutralUnit", "()Z", "captureNeutralUnitFast"),
            ),
        )
        verifyWeave(
            targetInternalName = "com/corrodinggames/rts/gameFramework/trigger/UnitDetectElement",
            mixins = listOf(NativeUnitDetectPerfMixin::class.java),
            expectedHooks = listOf(
                Triple("isUnitCountInRange", "(Lcom/corrodinggames/rts/gameFramework/trigger/MapTrigger;)Z", "evaluateSpatialUnitDetect"),
            ),
        )
        verifyWeave(
            targetInternalName = "com/corrodinggames/rts/gameFramework/trigger/TriggerActivator",
            mixins = listOf(TriggerMoveDeterminismMixin::class.java),
            expectedHooks = listOf(
                Triple(
                    "activate",
                    "(Lcom/corrodinggames/rts/gameFramework/trigger/TriggerEngine;" +
                        "Lcom/corrodinggames/rts/gameFramework/trigger/MapTrigger;)V",
                    "stableTriggerMove",
                ),
            ),
        )
        verifyWeave(
            targetInternalName = "com/corrodinggames/rts/game/RWGameEngine",
            mixins = listOf(NativePostDisplacementSkipMixin::class.java),
            expectedHooks = listOf(
                Triple("drawAll", "(Lcom/corrodinggames/rts/gameFramework/render/CanvasLike;F)V", "skipUnusedDisplacementFboPass"),
            ),
        )
        verifyWeave(
            targetInternalName = "com/corrodinggames/rts/java/FontKey",
            mixins = listOf(NativeFontKeyCacheMixin::class.java),
            expectedHooks = listOf(
                Triple("a", "(Ljava/lang/String;)Z", "checkLoadedCodepoints"),
                Triple("b", "(Ljava/lang/String;)V", "recordLoadedCodepoints"),
            ),
        )
        verifyWeave(
            targetInternalName = "com/corrodinggames/rts/java/JavaCanvas",
            mixins = listOf(NativeJavaCanvasFontWidthMixin::class.java),
            expectedHooks = listOf(
                Triple("drawText", "(Ljava/lang/String;FFLandroid/graphics/Paint;)V", "getCachedTextWidth"),
            ),
        )
    }
}
