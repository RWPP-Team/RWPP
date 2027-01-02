/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.ui

import android.graphics.Paint
import io.github.rwpp.graphics.WorldFilteredPaints
import io.github.rwpp.graphics.WorldGraphicsEnhancements
import io.github.rwpp.graphics.WorldRenderFlagState
import io.github.rwpp.graphics.WorldTextureFrame
import io.github.rwpp.mixin.graphics.ConnectedMapTerrainBufferMixin
import io.github.rwpp.mixin.graphics.UnitAppearanceJavaCanvasMixin
import io.github.rwpp.mixin.graphics.WorldCombatVfxMixin
import io.github.rwpp.mixin.graphics.WorldGraphicsDrawMixin
import io.github.rwpp.mixin.graphics.WorldMapTextureFilterMixin
import io.github.rwpp.mixin.graphics.WorldProjectedShadowMixin
import io.github.rwpp.mixin.graphics.WorldWaterSurfaceDrawMixin
import kim.der.relaycn.asm.AsmRegistry
import kim.der.relaycn.asm.transformer.AsmProcessor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WorldGraphicsEnhancementsTest {
    @Test
    fun multiplayerKeepsVanillaSamplingWithoutChangingSinglePlayerPreference() {
        assertFalse(WorldTextureFrame.useSmoothing(requested = true, multiplayer = true))
        assertFalse(WorldTextureFrame.useSmoothing(requested = false, multiplayer = true))
        assertTrue(WorldTextureFrame.useSmoothing(requested = true, multiplayer = false))
        assertFalse(WorldTextureFrame.useSmoothing(requested = false, multiplayer = false))
    }

    @Test
    fun nativeWorldQualityFlagsAreScopedAndRestoredWhenDrawingFails() {
        var flags = WorldRenderFlagState(
            extraShadows = false,
            fancyWater = true,
            clouds = false,
            antiAlias = false,
        )

        assertFailsWith<IllegalStateException> {
            WorldGraphicsEnhancements.withWorldQualityFlags(
                enhanced = true,
                smoothTextures = true,
                read = { flags },
                write = { flags = it },
            ) {
                assertTrue(flags.extraShadows)
                assertTrue(flags.fancyWater)
                assertFalse(flags.clouds)
                assertTrue(flags.antiAlias)
                error("native world draw failed")
            }
        }

        assertEquals(
            WorldRenderFlagState(extraShadows = false, fancyWater = true, clouds = false, antiAlias = false),
            flags,
        )
    }

    @Test
    fun disabledWorldQualityDoesNotTouchNativePreferences() {
        val original = WorldRenderFlagState(extraShadows = true, fancyWater = false, clouds = false, antiAlias = true)
        var flags = original
        var drew = false

        WorldGraphicsEnhancements.withWorldQualityFlags(
            enhanced = false,
            smoothTextures = false,
            read = { flags },
            write = { flags = it },
        ) {
            drew = true
            assertEquals(original, flags)
        }

        assertTrue(drew)
        assertEquals(original, flags)
    }

    @Test
    fun smoothTextureSettingEnablesOnlyNativeUnitAntialiasAndRestoresIt() {
        val original = WorldRenderFlagState(extraShadows = false, fancyWater = false, clouds = true, antiAlias = false)
        var flags = original

        WorldGraphicsEnhancements.withWorldQualityFlags(
            enhanced = false,
            smoothTextures = true,
            read = { flags },
            write = { flags = it },
        ) {
            assertFalse(flags.extraShadows)
            assertFalse(flags.fancyWater)
            assertTrue(flags.clouds)
            assertTrue(flags.antiAlias)
        }

        assertEquals(original, flags)
    }

    @Test
    fun smoothWorldTextureSamplingRestoresPaintAfterSuccessOrFailure() {
        val paint = Paint()
        assertFalse(readPaintFilterBitmap(paint))
        WorldFilteredPaints.draw(paint, configure = { copy ->
            Paint::class.java.getDeclaredField("flags").apply { isAccessible = true }.setInt(copy, 2)
        }) { filtered ->
            assertTrue(readPaintFilterBitmap(filtered))
            assertFalse(readPaintFilterBitmap(paint))
        }

        assertFailsWith<IllegalStateException> {
            WorldFilteredPaints.draw(paint, configure = { copy ->
                Paint::class.java.getDeclaredField("flags").apply { isAccessible = true }.setInt(copy, 2)
            }) { filtered ->
                assertTrue(readPaintFilterBitmap(filtered))
                error("map draw failed")
            }
        }
        assertFalse(readPaintFilterBitmap(paint))
    }

    @Test
    fun worldTextureFrameTracksNestedSmoothingScopes() {
        assertFalse(WorldTextureFrame.isFiltered())
        WorldTextureFrame.draw(true) {
            assertTrue(WorldTextureFrame.isFiltered())
            WorldTextureFrame.draw(false) { assertFalse(WorldTextureFrame.isFiltered()) }
            assertTrue(WorldTextureFrame.isFiltered())
        }
        assertFalse(WorldTextureFrame.isFiltered())
    }

    @Test
    fun coreClientWorldAndCanvasMixinsTransformCleanlyWithoutSelfTargetDescriptors() {
        assertHook(
            "com/corrodinggames/rts/java/JavaBitmap",
            io.github.rwpp.mixin.graphics.NativeTextureReadbackMixin::class.java,
            "recreateImageDataFromTexture",
            "readSource",
        )
        assertHook(
            "com/corrodinggames/rts/game/RWGameEngine",
            WorldGraphicsDrawMixin::class.java,
            "drawAll",
            "drawWorld",
        )
        assertHook(
            "com/corrodinggames/rts/game/RWGameEngine",
            WorldWaterSurfaceDrawMixin::class.java,
            "drawGame",
            "drawMapAndWaterSurfaces",
        )
        assertHook(
            "com/corrodinggames/rts/game/RWGameEngine",
            WorldCombatVfxMixin::class.java,
            "drawGame",
            "drawEffectLayerWithCombatParticles",
        )
        assertHook(
            "com/corrodinggames/rts/game/units/OrderableUnit",
            WorldProjectedShadowMixin::class.java,
            "drawTurretImage",
            "shadow",
        )
        assertHook(
            "com/corrodinggames/rts/game/map/MapLayerBuffer",
            ConnectedMapTerrainBufferMixin::class.java,
            "updateAndDraw",
            "clipTerrain",
        )
        assertHook(
            "com/corrodinggames/rts/game/map/MapLayer",
            WorldMapTextureFilterMixin::class.java,
            "draw",
            "drawMapTile",
        )

        // Guard UnitAppearanceJavaCanvasMixin against referencing JavaCanvas in any method/lambda descriptor.
        val mixinClass = UnitAppearanceJavaCanvasMixin::class.java
        val mixinPath = mixinClass.name.replace('.', '/') + ".class"
        val mixinBytes = requireNotNull(javaClass.classLoader.getResourceAsStream(mixinPath)).use { it.readBytes() }
        val mixinNode = ClassNode()
        ClassReader(mixinBytes).accept(mixinNode, 0)
        for (m in mixinNode.methods) {
            assertFalse(
                m.desc.contains("Lcom/corrodinggames/rts/java/JavaCanvas;"),
                "Mixin ${mixinClass.name}.${m.name}${m.desc} must not reference JavaCanvas in its descriptor",
            )
        }

        val target = "com/corrodinggames/rts/java/JavaCanvas"
        val source = requireNotNull(javaClass.classLoader.getResourceAsStream("$target.class")).use { it.readBytes() }
        AsmRegistry.clear()
        try {
            AsmRegistry.register(mixinClass)
            val transformed = AsmProcessor().transform(target, source, javaClass.classLoader)
            val node = ClassNode()
            ClassReader(transformed).accept(node, ClassReader.EXPAND_FRAMES)
            val owner = mixinClass.name.replace('.', '/')
            val calls = node.methods.flatMap { it.instructions.toArray().filterIsInstance<MethodInsnNode>() }
            assertTrue(calls.any { it.owner == owner && it.name == "registerHdDrawable" })
            assertTrue(calls.any { it.owner == owner && it.name == "registerHdAsset" })
            assertTrue(calls.any { it.owner == owner && it.name == "rectF" })
        } finally {
            AsmRegistry.clear()
        }
    }

    private fun assertHook(target: String, mixin: Class<*>, methodName: String, handlerName: String) {
        val classLoader = javaClass.classLoader
        val source = requireNotNull(classLoader.getResourceAsStream("$target.class")) {
            "native renderer target $target must be present in classpath"
        }.use { it.readBytes() }
        AsmRegistry.clear()
        try {
            AsmRegistry.register(mixin)
            val transformed = AsmProcessor().transform(target, source, classLoader)
            val node = ClassNode()
            ClassReader(transformed).accept(node, ClassReader.EXPAND_FRAMES)
            val injected = node.methods.single { it.name == methodName }.instructions.toArray()
                .filterIsInstance<MethodInsnNode>()
                .count { it.owner == mixin.name.replace('.', '/') && it.name == handlerName }
            assertTrue(injected > 0, "$target.$methodName must call $handlerName")
        } finally {
            AsmRegistry.clear()
        }
    }

    private fun readPaintFilterBitmap(paint: Paint): Boolean =
        Paint::class.java.getDeclaredField("flags").apply { isAccessible = true }.getInt(paint) and 2 != 0
}
