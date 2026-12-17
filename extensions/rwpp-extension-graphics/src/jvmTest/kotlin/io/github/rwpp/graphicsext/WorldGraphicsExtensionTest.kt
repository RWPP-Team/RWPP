/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphicsext

import android.graphics.Paint
import android.graphics.Rect
import com.corrodinggames.rts.R
import com.corrodinggames.rts.gameFramework.render.BitmapOrTexture
import com.corrodinggames.rts.gameFramework.render.PaintGLShader
import com.corrodinggames.rts.gameFramework.render.UniquePaint
import io.github.rwpp.graphicsext.lighting.AndroidLightingHelpers
import io.github.rwpp.graphicsext.lighting.DesktopWorldPostShaderEnhancements
import io.github.rwpp.graphicsext.lighting.WorldCanvasShaderSources
import io.github.rwpp.graphicsext.lighting.WorldCombatParticles
import io.github.rwpp.graphicsext.lighting.WorldCombatVfxSprites
import io.github.rwpp.graphicsext.lighting.WorldGraphicsAsyncWorker
import io.github.rwpp.graphicsext.lighting.WorldLaserDefenceVfx
import io.github.rwpp.graphicsext.lighting.WorldPostShaderSources
import io.github.rwpp.graphicsext.lighting.WorldProjectileVfxRenderer
import io.github.rwpp.graphicsext.lighting.WorldTurretHeatRenderer
import io.github.rwpp.graphicsext.lighting.downsampleMipLevelPremultiplied
import io.github.rwpp.graphicsext.lighting.postTargetFits
import io.github.rwpp.graphicsext.lighting.preparePostProgram
import io.github.rwpp.graphicsext.mixin.DesktopWorldPostImageMixin
import io.github.rwpp.graphicsext.mixin.DesktopWorldPostProcessingMixin
import io.github.rwpp.graphicsext.mixin.NativeDesktopWorldAccessMixin
import io.github.rwpp.graphicsext.mixin.NativeMapBufferAccessMixin
import io.github.rwpp.graphicsext.mixin.NativePaintShaderPathAccessMixin
import io.github.rwpp.graphicsext.mixin.NativeShaderReplacementMixin
import io.github.rwpp.graphicsext.mixin.TiledNinePatchSafetyMixin
import io.github.rwpp.graphicsext.mixin.WorldBuildBeamMixin
import io.github.rwpp.graphicsext.mixin.WorldBuildingTurretHeatMixin
import io.github.rwpp.graphicsext.mixin.WorldChromaticExplosionEffectMixin
import io.github.rwpp.graphicsext.mixin.WorldDisplacementSamplerMixin
import io.github.rwpp.graphicsext.mixin.WorldExperimentalHoverTankShieldMixin
import io.github.rwpp.graphicsext.mixin.WorldFactoryDoorBuildingMixin
import io.github.rwpp.graphicsext.mixin.WorldFactoryDoorCustomUnitMixin
import io.github.rwpp.graphicsext.mixin.WorldFixedBodyHeatOrderableUnitMixin
import io.github.rwpp.graphicsext.mixin.WorldHdMapLayerBufferScaleMixin
import io.github.rwpp.graphicsext.mixin.WorldHdMetaTileSetAtlasMixin
import io.github.rwpp.graphicsext.mixin.WorldHdTextureAndroidMixin
import io.github.rwpp.graphicsext.mixin.WorldHdTileSetLoadMixin
import io.github.rwpp.graphicsext.mixin.WorldHeatShimmerLayerMixin
import io.github.rwpp.graphicsext.mixin.WorldLaserDefenceInterceptMixin
import io.github.rwpp.graphicsext.mixin.WorldMechFactoryNativeDoorSuppressMixin
import io.github.rwpp.graphicsext.mixin.WorldPostSamplerLogMixin
import io.github.rwpp.graphicsext.mixin.WorldProjectileVfxMixin
import io.github.rwpp.graphicsext.mixin.WorldProjectedShadowFrameMixin
import io.github.rwpp.graphicsext.mixin.WorldShieldDamageHookMixin
import io.github.rwpp.graphicsext.mixin.WorldTerrainCacheMaterialMixin
import io.github.rwpp.graphicsext.mixin.WorldTerrainMutationMixin
import io.github.rwpp.graphicsext.mixin.WorldTurretHeatMixin
import io.github.rwpp.graphicsext.textures.WorldHdTextures
import kim.der.relaycn.asm.AsmRegistry
import kim.der.relaycn.asm.transformer.AsmProcessor
import org.jetbrains.skia.RuntimeEffect
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class WorldGraphicsExtensionTest : DesktopComposeGraphicsTest() {
    @BeforeTest
    fun setUp() {
        WorldHdTextures.resetForTesting()
        GraphicsExtensionSettings.resetDefaults()
    }

    @AfterTest
    fun tearDown() {
        WorldHdTextures.resetForTesting()
        GraphicsExtensionSettings.resetDefaults()
    }

    @Test
    fun settingsPersistAndMigrateLegacyClientTomlOnce() {
        val dir = Files.createTempDirectory("rwpp-graphics-ext-cfg").toFile()
        try {
            val legacyToml = dir.resolve("io.github.rwpp.config.Settings.toml")
            legacyToml.writeText(
                """
                enhancedWorldRendering = true
                worldAtmospherePreset = "GoldenHour"
                worldWeatherMode = "Rain"
                worldRayTraceSteps = 8
                communityDlss5Directory = "D:\\tools\\UniversalDLSS5"
                """.trimIndent(),
                Charsets.UTF_8,
            )
            val extData = dir.resolve("data")
            GraphicsExtensionSettings.initialize(extData, legacyToml)
            assertTrue(GraphicsExtensionSettings.enhancedWorldRendering)
            assertTrue(GraphicsExtensionSettings.hdRedrawnTextures)
            assertEquals("GoldenHour", GraphicsExtensionSettings.worldAtmospherePreset)
            assertEquals("Rain", GraphicsExtensionSettings.worldWeatherMode)
            assertEquals(8, GraphicsExtensionSettings.worldRayTraceSteps)
            assertEquals("D:\\tools\\UniversalDLSS5", GraphicsExtensionSettings.communityDlss5Directory)

            GraphicsExtensionSettings.hdRedrawnTextures = false
            GraphicsExtensionSettings.hdTerrainTilesets = false
            GraphicsExtensionSettings.worldLightingStrength = 1.65f
            GraphicsExtensionSettings.save()

            GraphicsExtensionSettings.resetDefaults()
            assertFalse(GraphicsExtensionSettings.enhancedWorldRendering)
            assertTrue(GraphicsExtensionSettings.hdTerrainTilesets)

            GraphicsExtensionSettings.initialize(extData, legacyToml)
            assertTrue(GraphicsExtensionSettings.enhancedWorldRendering)
            assertFalse(GraphicsExtensionSettings.hdRedrawnTextures)
            assertFalse(GraphicsExtensionSettings.hdTerrainTilesets)
            assertEquals(1.65f, GraphicsExtensionSettings.worldLightingStrength)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun bundledHdSpritesExistWithExpectedDimensionsAndCleanAlpha() {
        assertTrue(WorldHdTextures.specs.size >= 6)
        val loader = WorldHdTextures::class.java.classLoader
        for (spec in WorldHdTextures.specs) {
            val stream = loader.getResourceAsStream(spec.resourcePath)
            assertNotNull(stream, "Missing bundled HD sprite resource: ${spec.resourcePath}")
            val image = stream.use { ImageIO.read(it) }
            assertNotNull(image, "Failed to decode PNG: ${spec.resourcePath}")
            assertEquals(spec.expectedHdWidth, image.width, "${spec.key} width mismatch")
            assertEquals(spec.expectedHdHeight, image.height, "${spec.key} height mismatch")
            assertTrue(
                image.height >= 100,
                "${spec.key} height (${image.height}) must be >= 100 to bypass JavaCanvas textureAtlas",
            )
            if (!spec.isTileset) {
                assertTrue(image.colorModel.hasAlpha(), "${spec.key} must have an alpha channel")
                val corners = listOf(
                    image.getRGB(0, 0),
                    image.getRGB(image.width - 1, 0),
                    image.getRGB(0, image.height - 1),
                    image.getRGB(image.width - 1, image.height - 1),
                )
                for (argb in corners) {
                    val alpha = (argb ushr 24) and 0xFF
                    assertEquals(0, alpha, "${spec.key} perimeter corner must be fully transparent")
                }
            }
            var maxAlpha = 0
            var pureGreenTeamPixels = 0
            var nonExactRbGreenPixels = 0
            for (y in 0 until image.height) {
                for (x in 0 until image.width) {
                    val argb = image.getRGB(x, y)
                    val a = (argb ushr 24) and 0xFF
                    if (a > maxAlpha) maxAlpha = a
                    if (a > 0) {
                        val r = (argb ushr 16) and 0xFF
                        val g = (argb ushr 8) and 0xFF
                        val b = argb and 0xFF
                        if (r == b && g > r) pureGreenTeamPixels++
                        if (spec.teamColorable && a > 30 && g > maxOf(r, b) + 20 && r != b) {
                            nonExactRbGreenPixels++
                        }
                    }
                }
            }
            assertTrue(maxAlpha >= 120, "${spec.key} max alpha ($maxAlpha) unexpectedly dim")
            if (spec.teamColorable) {
                assertTrue(
                    pureGreenTeamPixels > 0,
                    "${spec.key} is marked teamColorable=true but has no R==B && G>R mask pixels",
                )
                assertEquals(
                    0,
                    nonExactRbGreenPixels,
                    "${spec.key} has $nonExactRbGreenPixels green pixels with R!=B (breaks CPU Team.applyHueNewColoring)",
                )
            }
        }
    }

    @Test
    fun hdTextureRegistryValidatesDimensionsTogglesLiveAndScalesRects() {
        val vanillaFlame = fakeTexture(100, 25)
        val moddedFlame = fakeTexture(200, 50)
        val hdFlame = fakeTexture(400, 100)
        var loadCalls = 0
        WorldHdTextures.resourceLoaderOverride = { _, path ->
            loadCalls++
            assertEquals("rwpp/hd_sprites/flame.png", path)
            hdFlame
        }

        WorldHdTextures.enabledOverride = true
        WorldHdTextures.registerVanillaDrawable(R.drawable.flame, moddedFlame)
        assertNull(WorldHdTextures.resolveForDraw(moddedFlame, null))
        assertEquals(0, loadCalls)

        WorldHdTextures.registerVanillaDrawable(R.drawable.flame, vanillaFlame)
        WorldHdTextures.enabledOverride = false
        assertNull(WorldHdTextures.resolveForDraw(vanillaFlame, null))
        assertFalse(WorldHdTextures.isHdFiringActive())
        assertEquals(0, loadCalls)

        WorldHdTextures.enabledOverride = true
        assertTrue(WorldHdTextures.isHdFiringActive())
        val resolved = WorldHdTextures.resolveForDraw(vanillaFlame, null)
        assertNotNull(resolved)
        assertSame(hdFlame, resolved.hdTexture)
        assertEquals(1, loadCalls)
        assertSame(resolved, WorldHdTextures.resolveForDraw(vanillaFlame, null))
        assertEquals(1, loadCalls)

        val scaled = WorldHdTextures.scaleSourceRect(resolved, Rect(60, 0, 80, 25))
        assertEquals(240, scaled.left)
        assertEquals(0, scaled.top)
        assertEquals(320, scaled.right)
        assertEquals(100, scaled.bottom)

        // Team.getTeamColorVariants puts source itself in slot 0: must never self-reference or stack-overflow.
        val vanillaBaseTank = fakeTexture(48, 30)
        val vanillaRedTank = fakeTexture(48, 30)
        val hdBaseTank = fakeTexture(192, 120)
        WorldHdTextures.resourceLoaderOverride = { _, path ->
            if (path == "rwpp/hd_sprites/tank2.png") hdBaseTank else null
        }
        WorldHdTextures.registerVanillaDrawable(R.drawable.tank2, vanillaBaseTank)
        WorldHdTextures.onTeamColorVariantsCreated(
            vanillaBaseTank,
            com.corrodinggames.rts.game.TeamColorMode.pureGreen,
            arrayOf(vanillaBaseTank, vanillaRedTank),
        )
        val resolvedBase = WorldHdTextures.resolveForDraw(vanillaBaseTank, null)
        assertNotNull(resolvedBase)
        assertSame(hdBaseTank, resolvedBase.hdTexture)

        // Turning off HD terrain tilesets switches back to vanilla terrain while keeping HD unit sprites active.
        val vanillaGrass = fakeTexture(100, 200)
        val hdGrass = fakeTexture(200, 400)
        WorldHdTextures.resourceLoaderOverride = { _, path ->
            when (path) {
                "rwpp/hd_tilesets/longgrass.png" -> hdGrass
                "rwpp/hd_sprites/tank2.png" -> hdBaseTank
                else -> null
            }
        }
        WorldHdTextures.onTilesetBitmapLoaded("longgrass.png", vanillaGrass)
        WorldHdTextures.terrainEnabledOverride = false
        assertFalse(WorldHdTextures.isHdTilesetsActive())
        assertNull(WorldHdTextures.resolveForDraw(vanillaGrass, null))
        assertNotNull(WorldHdTextures.resolveForDraw(vanillaBaseTank, null))
        WorldHdTextures.terrainEnabledOverride = true
        assertTrue(WorldHdTextures.isHdTilesetsActive())
        assertSame(hdGrass, WorldHdTextures.resolveForDraw(vanillaGrass, null)?.hdTexture)

        // HD terrain buffer scale must stay <= zoom and quantized into clean discrete steps to avoid zoom rebuild thrash.
        assertEquals(0.6f, WorldHdTextures.resolveHdTerrainBufferScaleForZoom(0.6f, 0.6f, isDesktop = true, hdTilesetsActive = true))
        assertEquals(1.0f, WorldHdTextures.resolveHdTerrainBufferScaleForZoom(1.25f, 1.0f, isDesktop = true, hdTilesetsActive = true))
        assertEquals(1.5f, WorldHdTextures.resolveHdTerrainBufferScaleForZoom(1.65f, 1.0f, isDesktop = true, hdTilesetsActive = true))
        assertEquals(2.0f, WorldHdTextures.resolveHdTerrainBufferScaleForZoom(2.1f, 1.0f, isDesktop = true, hdTilesetsActive = true))
        assertEquals(1.5f, WorldHdTextures.resolveHdTerrainBufferScaleForZoom(2.4f, 1.0f, isDesktop = false, hdTilesetsActive = true))
        assertEquals(1.0f, WorldHdTextures.resolveHdTerrainBufferScaleForZoom(2.4f, 1.0f, isDesktop = true, hdTilesetsActive = false))
    }

    @Test
    fun hdTexturesPreserveVanillaHasTransparencyFlagForAndroidSoftwareBlits() {
        // Mirrors ScorchMark.loadTextures(): loadImage() registers the vanilla drawable first,
        // then sets hasTransparency = true before drawImageSoftware() lazily loads the HD texture.
        val cases = listOf(
            Triple(R.drawable.scorch_mark, "rwpp/hd_sprites/scorch_mark.png", Pair(200 to 40, 800 to 160)),
            Triple(R.drawable.scorch_mark_nuke, "rwpp/hd_sprites/scorch_mark_nuke.png", Pair(180 to 160, 720 to 640)),
            Triple(R.drawable.blood_mark, "rwpp/hd_sprites/blood_mark.png", Pair(200 to 40, 800 to 160)),
        )
        WorldHdTextures.enabledOverride = true
        for ((drawableId, expectedPath, dims) in cases) {
            val (vanillaDims, hdDims) = dims
            val vanilla = fakeTexture(vanillaDims.first, vanillaDims.second)
            val hd = fakeTexture(hdDims.first, hdDims.second)
            assertFalse(hd.hasTransparency, "Synthetic HD texture starts with default hasTransparency=false")
            WorldHdTextures.registerVanillaDrawable(drawableId, vanilla)
            vanilla.hasTransparency = true
            WorldHdTextures.resourceLoaderOverride = { _, path ->
                if (path == expectedPath) hd else null
            }
            val resolved = WorldHdTextures.resolveForDraw(vanilla, null)
            assertNotNull(resolved, "Expected HD entry for $expectedPath")
            assertSame(hd, resolved.hdTexture)
            assertTrue(
                hd.hasTransparency,
                "$expectedPath must inherit hasTransparency=true so GraphicsEngineAndroid.drawImageSoftware alpha-blends craters/wrecks",
            )
        }
    }

    @Test
    fun smoothHdPaintEnablesAntiAliasWithoutMutatingCallerOrDroppingShaders() {
        val caller = Paint().apply {
            setAntiAlias(false)
            setColor(0x80FFCC44.toInt())
        }
        var copied: Paint? = null
        WorldHdTextures.withSmoothHdPaint(caller) { copied = it }
        assertNotNull(copied)
        assertTrue(copied!!.isAntiAlias)
        assertEquals(0x80FFCC44.toInt(), copied!!.color)
        assertFalse(caller.isAntiAlias)

        val shaderPaint = UniquePaint().apply {
            setAntiAlias(false)
            shader = PaintGLShader()
        }
        var forwarded: Paint? = null
        WorldHdTextures.withSmoothHdPaint(shaderPaint) { forwarded = it }
        assertSame(shaderPaint, forwarded)
    }

    @Test
    fun desktopPostShaderLifecycleAndSkslCompilationSucceed() {
        assertTrue(postTargetFits(4086, 2160, 4096))
        assertFalse(postTargetFits(4087, 2160, 4096))

        val shader = NativePostShader()
        val native = shader.fragmentSource
        val linkedSources = mutableListOf<String>()
        assertTrue(
            preparePostProgram(shader, true, DesktopWorldPostShaderEnhancements::updateSource) {
                linkedSources.add(it.fragmentSource)
                it.fragmentSource == native
            }
        )
        assertEquals(listOf(DesktopWorldPostShaderEnhancements.FRAGMENT_SHADER, native), linkedSources)

        val displacement = NativePostShader()
        assertTrue(DesktopWorldPostShaderEnhancements.updateDisplacementSource(displacement, true))
        assertEquals(WorldPostShaderSources.DESKTOP_DISPLACEMENT_FRAGMENT_SHADER, displacement.fragmentSource)
        assertFalse(DesktopWorldPostShaderEnhancements.updateDisplacementSource(displacement, false))
        assertEquals("native post shader", displacement.fragmentSource)

        for (sksl in listOf(
            WorldCanvasShaderSources.TERRAIN,
            WorldCanvasShaderSources.POST,
            WorldCanvasShaderSources.POST_DISPLACEMENT,
            WorldCanvasShaderSources.TERRAIN_MOBILE,
            WorldCanvasShaderSources.POST_MOBILE,
            WorldCanvasShaderSources.POST_DISPLACEMENT_MOBILE,
            WorldCanvasShaderSources.SHADOW,
            WorldCanvasShaderSources.UNIT_MASK,
            WorldCanvasShaderSources.BACKGROUND,
            WorldCanvasShaderSources.NATIVE_PLAIN,
            WorldCanvasShaderSources.NATIVE_POST_BASE,
            WorldCanvasShaderSources.NATIVE_POST_DISPLACEMENT,
        )) {
            RuntimeEffect.makeForShader(sksl).close()
        }
    }

    @Test
    fun allGraphicsExtensionMixinsTransformTargetsCleanlyWithoutSelfDescriptors() {
        assertHooks(
            "com/corrodinggames/rts/gameFramework/render/GraphicsEngineAndroid",
            WorldHdTextureAndroidMixin::class.java,
            listOf(
                "loadImage" to "(IZ)Lcom/corrodinggames/rts/gameFramework/render/BitmapOrTexture;" to "registerHdDrawable",
                "loadImageFromStream" to "(Ljava/io/InputStream;Z)Lcom/corrodinggames/rts/gameFramework/render/BitmapOrTexture;" to "registerHdAsset",
                "drawImageTiled" to "(Lcom/corrodinggames/rts/gameFramework/render/BitmapOrTexture;Landroid/graphics/Rect;Landroid/graphics/Paint;IIII)V" to "tiled",
                "drawImageWrapped" to "(Lcom/corrodinggames/rts/gameFramework/render/BitmapOrTexture;Landroid/graphics/RectF;Landroid/graphics/Paint;FFII)V" to "wrapped",
                "drawImageTopLeft" to "(Lcom/corrodinggames/rts/gameFramework/render/BitmapOrTexture;FFLandroid/graphics/Paint;)V" to "topLeft",
                "drawImage" to "(Lcom/corrodinggames/rts/gameFramework/render/BitmapOrTexture;Landroid/graphics/Rect;Landroid/graphics/Rect;Landroid/graphics/Paint;)V" to "rect",
                "drawImage" to "(Lcom/corrodinggames/rts/gameFramework/render/BitmapOrTexture;Landroid/graphics/Rect;Landroid/graphics/RectF;Landroid/graphics/Paint;)V" to "rectF",
                "drawImageSoftware" to "(Lcom/corrodinggames/rts/gameFramework/render/BitmapOrTexture;Landroid/graphics/Rect;Landroid/graphics/Rect;Landroid/graphics/Paint;)V" to "software",
            ),
        )
        // Verify WorldHdTextureAndroidMixin composes cleanly in BOTH registration orders with a
        // @WrapOperation mixin on GraphicsEngineAndroid.loadImageFromStream (like AndroidBitmapDecodeOomMixin).
        val geaTarget = "com/corrodinggames/rts/gameFramework/render/GraphicsEngineAndroid"
        val geaBytes = requireNotNull(javaClass.classLoader.getResourceAsStream("$geaTarget.class")).use { it.readBytes() }
        for (order in listOf(
            listOf(WorldHdTextureAndroidMixin::class.java, FakeDecodeStreamWrapOpMixin::class.java),
            listOf(FakeDecodeStreamWrapOpMixin::class.java, WorldHdTextureAndroidMixin::class.java),
        )) {
            AsmRegistry.clear()
            try {
                order.forEach { AsmRegistry.register(it) }
                val transformed = AsmProcessor().transform(geaTarget, geaBytes, javaClass.classLoader)
                val node = ClassNode()
                ClassReader(transformed).accept(node, ClassReader.EXPAND_FRAMES)
                val method = node.methods.single {
                    it.name == "loadImageFromStream" &&
                        it.desc == "(Ljava/io/InputStream;Z)Lcom/corrodinggames/rts/gameFramework/render/BitmapOrTexture;"
                }
                val hdOwner = WorldHdTextureAndroidMixin::class.java.name.replace('.', '/')
                val calls = method.instructions.toArray()
                    .filterIsInstance<MethodInsnNode>()
                    .count { it.owner == hdOwner && it.name == "registerHdAsset" }
                assertTrue(calls > 0, "registerHdAsset must remain woven regardless of mixin order $order")
            } finally {
                AsmRegistry.clear()
            }
        }
        assertSimpleHook("com/corrodinggames/rts/gameFramework/GameEngine", DesktopWorldPostProcessingMixin::class.java, "canUseShaderEffects", "enableSupportedPostProcessing")
        assertSimpleHook("com/corrodinggames/rts/game/RWGameEngine", DesktopWorldPostImageMixin::class.java, "setupPostprocessing", "prepareWorldPostProcessing")
        assertSimpleHook("com/corrodinggames/rts/game/RWGameEngine", WorldProjectedShadowFrameMixin::class.java, "drawGame", "clearCoveredUnits")
        assertSimpleHook("com/corrodinggames/rts/java/JavaCanvas", WorldPostSamplerLogMixin::class.java, "updateShaderUniforms", "samplerLog")
        assertSimpleHook("com/corrodinggames/rts/java/JavaCanvas", WorldDisplacementSamplerMixin::class.java, "updateShaderUniforms", "bindSamplers")
        assertSimpleHook("com/corrodinggames/rts/game/map/MapLayerBuffer", WorldTerrainCacheMaterialMixin::class.java, "updateAndDraw", "drawTerrain")
        assertSimpleHook("com/corrodinggames/rts/game/map/MapLayer", WorldTerrainMutationMixin::class.java, "setTile", "markTerrainMutation")
        assertSimpleHook("com/corrodinggames/rts/gameFramework/gui/elements/NinePatchStyledBox", TiledNinePatchSafetyMixin::class.java, "drawPatch", "drawTiledPatch")
        assertSimpleHook("com/corrodinggames/rts/gameFramework/render/PaintGLShader", NativeShaderReplacementMixin::class.java, "readSources", "replaceNativeSources")
        assertSimpleHook("com/corrodinggames/rts/game/map/TileSet", WorldHdTileSetLoadMixin::class.java, "loadTilesetBitmap", "registerTilesetBitmap")
        assertSimpleHook("com/corrodinggames/rts/game/map/Map", WorldHdMetaTileSetAtlasMixin::class.java, "loadSmoothFog", "upgradeMetaTileAtlases")
        assertSimpleHook("com/corrodinggames/rts/game/map/MapLayerBuffer", WorldHdMapLayerBufferScaleMixin::class.java, "getBufferScale", "resolveHdBufferScale")
        assertSimpleHook("com/corrodinggames/rts/game/Projectile", WorldProjectileVfxMixin::class.java, "draw", "drawEnhancedProjectile")
        assertSimpleHook("com/corrodinggames/rts/game/Projectile", WorldProjectileVfxMixin::class.java, "createProjectile", "captureCreatedProjectileTurret")
        assertSimpleHook("com/corrodinggames/rts/gameFramework/effects/EffectObject", WorldChromaticExplosionEffectMixin::class.java, "draw", "suppressMismatchedOrangeExplosion")
        assertSimpleHook("com/corrodinggames/rts/gameFramework/effects/EffectEngine", WorldHeatShimmerLayerMixin::class.java, "drawEffectsForLayer", "drawDisplacementWithHeatShimmer")
        assertSimpleHook("com/corrodinggames/rts/gameFramework/effects/EffectEngine", WorldHeatShimmerLayerMixin::class.java, "spawnLineEffect", "upgradeLaserDefenceInterceptLine")
        assertSimpleHook("com/corrodinggames/rts/game/units/buildings/LaserDefence", WorldLaserDefenceInterceptMixin::class.java, "tryInterceptProjectile", "enterLaserDefenceIntercept")
        assertSimpleHook("com/corrodinggames/rts/game/units/buildings/LaserDefence", WorldLaserDefenceInterceptMixin::class.java, "tryInterceptProjectile", "exitLaserDefenceIntercept")
        assertSimpleHook("com/corrodinggames/rts/game/units/buildings/Building", WorldFactoryDoorBuildingMixin::class.java, "PENDING_d_float", "drawFactoryDoorsUnderUnits")
        assertSimpleHook("com/corrodinggames/rts/game/units/buildings/Building", WorldFactoryDoorBuildingMixin::class.java, "draw", "drawAirFactoryDeckShutters")
        assertSimpleHook("com/corrodinggames/rts/game/units/buildings/turrets/Turret", WorldBuildingTurretHeatMixin::class.java, "drawTurretTop", "drawBuildingTurretHeat")
        assertSimpleHook("com/corrodinggames/rts/game/units/custom/CustomUnit", WorldFactoryDoorCustomUnitMixin::class.java, "PENDING_d_float", "drawMechFactoryDoorsUnderUnits")
        assertSimpleHook("com/corrodinggames/rts/game/units/custom/CustomUnit", WorldFactoryDoorCustomUnitMixin::class.java, "draw", "drawCustomUnitFixedBodyHeat")
        assertSimpleHook("com/corrodinggames/rts/game/units/custom/components/LegManager", WorldMechFactoryNativeDoorSuppressMixin::class.java, "draw", "suppressNativeMechFactoryDoor")
        assertSimpleHook("com/corrodinggames/rts/game/units/custom/components/LegManager", WorldMechFactoryNativeDoorSuppressMixin::class.java, "draw", "drawUnderBodyLegOverlays")
        assertSimpleHook("com/corrodinggames/rts/gameFramework/utility/GameUtils", WorldTurretHeatMixin::class.java, "drawTurret", "drawTurretHeat")
        assertSimpleHook("com/corrodinggames/rts/game/units/OrderableUnit", WorldFixedBodyHeatOrderableUnitMixin::class.java, "draw", "drawFixedBodyHeat")
        assertSimpleHook("com/corrodinggames/rts/game/units/OrderableUnit", WorldFixedBodyHeatOrderableUnitMixin::class.java, "tryFireTurret", "captureFiringTurretScope")
        assertSimpleHook("com/corrodinggames/rts/game/units/Unit", WorldShieldDamageHookMixin::class.java, "damage", "onUnitShieldDamage")
        assertSimpleHook("com/corrodinggames/rts/game/units/land/ExperimentalHoverTank", WorldExperimentalHoverTankShieldMixin::class.java, "draw", "drawExperimentalHoverTankShieldRipple")
        assertSimpleHook("com/corrodinggames/rts/game/units/land/Builder", WorldBuildBeamMixin::class.java, "drawWorkBeams", "drawEnhancedWorkBeams")

        assertInterfaceAdded("com/corrodinggames/rts/gameFramework/render/PaintGLShader", NativePaintShaderPathAccessMixin::class.java, "io/github/rwpp/graphicsext/lighting/NativePaintShaderPathAccess")
        assertInterfaceAdded("com/corrodinggames/rts/game/map/MapLayerBuffer", NativeMapBufferAccessMixin::class.java, "io/github/rwpp/graphicsext/lighting/NativeMapBufferAccess")
        assertInterfaceAdded("com/corrodinggames/rts/game/RWGameEngine", NativeDesktopWorldAccessMixin::class.java, "io/github/rwpp/graphicsext/lighting/NativeDesktopWorldAccess")

        // Guard against recursive JVMTI ClassFileLoadHook skips: no graphics mixin handler method
        // descriptor may reference another mixin-targeted game class (e.g. Unit -> Projectile or
        // EffectEngine -> EffectObject), which would force that class to load untransformed while
        // the outer ClassFileTransformer call is still in progress.
        val forbiddenCrossTargets = setOf(
            "com/corrodinggames/rts/game/Projectile",
            "com/corrodinggames/rts/game/units/Unit",
            "com/corrodinggames/rts/game/units/OrderableUnit",
            "com/corrodinggames/rts/game/units/custom/CustomUnit",
            "com/corrodinggames/rts/game/units/buildings/Building",
            "com/corrodinggames/rts/game/units/buildings/LaserDefence",
            "com/corrodinggames/rts/game/units/buildings/turrets/Turret",
            "com/corrodinggames/rts/game/units/land/Builder",
            "com/corrodinggames/rts/game/units/land/ExperimentalHoverTank",
            "com/corrodinggames/rts/gameFramework/GameEngine",
            "com/corrodinggames/rts/game/RWGameEngine",
            "com/corrodinggames/rts/gameFramework/effects/EffectEngine",
            "com/corrodinggames/rts/gameFramework/effects/EffectObject",
            "com/corrodinggames/rts/gameFramework/render/PaintGLShader",
            "com/corrodinggames/rts/java/JavaCanvas",
            "com/corrodinggames/rts/game/map/MapTile",
        )
        val graphicsMixins = listOf(
            WorldProjectileVfxMixin::class.java,
            WorldChromaticExplosionEffectMixin::class.java,
            WorldHeatShimmerLayerMixin::class.java,
            WorldLaserDefenceInterceptMixin::class.java,
            WorldFactoryDoorBuildingMixin::class.java,
            WorldFactoryDoorCustomUnitMixin::class.java,
            WorldShieldDamageHookMixin::class.java,
            WorldExperimentalHoverTankShieldMixin::class.java,
            WorldMechFactoryNativeDoorSuppressMixin::class.java,
            WorldTurretHeatMixin::class.java,
            WorldBuildingTurretHeatMixin::class.java,
            WorldFixedBodyHeatOrderableUnitMixin::class.java,
            WorldBuildBeamMixin::class.java,
            DesktopWorldPostProcessingMixin::class.java,
            DesktopWorldPostImageMixin::class.java,
            WorldPostSamplerLogMixin::class.java,
            WorldDisplacementSamplerMixin::class.java,
            WorldTerrainMutationMixin::class.java,
        )
        for (mixin in graphicsMixins) {
            val path = mixin.name.replace('.', '/') + ".class"
            val bytes = requireNotNull(javaClass.classLoader.getResourceAsStream(path)).use { it.readBytes() }
            val node = ClassNode()
            ClassReader(bytes).accept(node, 0)
            for (m in node.methods) {
                for (forbidden in forbiddenCrossTargets) {
                    assertFalse(
                        m.desc.contains("L$forbidden;"),
                        "Mixin ${mixin.name}.${m.name}${m.desc} must not reference mixin-targeted class $forbidden in its descriptor (use Any/Any? to avoid recursive untransformed loading)",
                    )
                }
            }
        }
    }

    @Test
    fun turretHeatOverlayResourcesAndProgressiveCurvesAreValid() {
        val loader = javaClass.classLoader
        assertTrue(WorldTurretHeatRenderer.specs.size >= 60, "Expected complete per-turret MDT heat overlay catalog")
        for (spec in WorldTurretHeatRenderer.specs) {
            val spriteStream = loader.getResourceAsStream("rwpp/hd_sprites/${spec.spriteBase}.png")
            assertNotNull(spriteStream, "Missing paired HD sprite for heat spec ${spec.spriteBase}")
            val spriteImg = spriteStream.use { ImageIO.read(it) }

            val heatStream = loader.getResourceAsStream(spec.resourcePath)
            assertNotNull(heatStream, "Missing MDT heat overlay resource ${spec.resourcePath}")
            val heatImg = heatStream.use { ImageIO.read(it) }

            assertEquals(spriteImg.width, heatImg.width, "Heat overlay width mismatch for ${spec.spriteBase}")
            assertEquals(spriteImg.height, heatImg.height, "Heat overlay height mismatch for ${spec.spriteBase}")
            assertTrue(heatImg.height >= 100, "Heat overlay ${spec.spriteBase} height (${heatImg.height}) must be >= 100 to bypass JavaCanvas textureAtlas")

            var hotPixels = 0
            for (y in 0 until heatImg.height) {
                for (x in 0 until heatImg.width) {
                    if ((heatImg.getRGB(x, y) ushr 24) > 20) hotPixels++
                }
            }
            assertTrue(hotPixels >= 50, "Expected non-empty MDT heat mask for ${spec.spriteBase}, got $hotPixels px")
        }

        // Verify progressive firing heat stacking and charge+firing combination.
        WorldTurretHeatRenderer.clear()
        WorldTurretHeatRenderer.applyShotHeatOnRenderThread(unitId = 9001L, turretIdx = 0, heatAdd = 0.25f, coolRate = 0.7f, now = 1.0f)
        val afterOneShot = WorldTurretHeatRenderer.queryFiringHeat(9001L, 0)
        WorldTurretHeatRenderer.applyShotHeatOnRenderThread(unitId = 9001L, turretIdx = 0, heatAdd = 0.25f, coolRate = 0.7f, now = 1.2f)
        val afterTwoShots = WorldTurretHeatRenderer.queryFiringHeat(9001L, 0)
        assertTrue(afterOneShot in 0.20f..0.30f, "Expected first shot heat ~0.25, got $afterOneShot")
        assertTrue(afterTwoShots > afterOneShot + 0.12f, "Expected rapid fire heat to stack progressively ($afterOneShot -> $afterTwoShots)")
        assertTrue(
            WorldTurretHeatRenderer.combineFiringAndChargeHeat(0.45f, 0.70f) > 0.75f,
            "Expected charging + residual barrel heat to combine progressively",
        )
        WorldTurretHeatRenderer.clear()

        // Verify newly added missing non-bug HD specs & LandFactory transparent archway doorway.
        val keys = WorldHdTextures.specs.mapTo(HashSet()) { it.key }
        for (reqKey in listOf(
            "interceptor_turret",
            "heavy_interceptor_turret",
            "builder_ship_dead",
            "robot_crab_turret",
            "robot_crab_leg",
            "turret_radar",
            "experimental_carrier_projectile",
        )) {
            assertTrue(keys.contains(reqKey), "Expected newly registered HD sprite key '$reqKey'")
        }
        val landFront = requireNotNull(loader.getResourceAsStream("rwpp/hd_sprites/land_factory_front.png")).use { ImageIO.read(it) }
        val centerDoorAlpha = (landFront.getRGB(landFront.width / 2, (landFront.height * 0.75f).toInt()) ushr 24) and 0xFF
        assertTrue(centerDoorAlpha < 20, "Expected transparent LandFactory archway tunnel opening for under-unit doors, got alpha=$centerDoorAlpha")

        // Verify premultiplied-alpha mipmap downsampling preserves clean transparent borders and bright interior RGB.
        val src = ByteArray(4 * 4 * 4)
        for (y in 0 until 4) {
            for (x in 0 until 4) {
                val o = (y * 4 + x) * 4
                if (x < 2) {
                    src[o] = 200.toByte(); src[o + 1] = 220.toByte(); src[o + 2] = 240.toByte(); src[o + 3] = 255.toByte()
                }
            }
        }
        val mip = downsampleMipLevelPremultiplied(src, 4, 4, 2, 2, preserveSilhouette = true)
        assertEquals(2 * 2 * 4, mip.size)
        assertTrue((mip[0].toInt() and 0xFF) >= 180, "Opaque half of mip must preserve crisp brightness")
        assertEquals(0, mip[7].toInt() and 0xFF, "Transparent half of mip must stay completely transparent")

        // Verify Laser Defence intercept scope tracks nested calls cleanly.
        WorldLaserDefenceVfx.clear()
        assertFalse(WorldLaserDefenceVfx.isInsideInterceptCall())
        WorldLaserDefenceVfx.beginInterceptCall()
        assertTrue(WorldLaserDefenceVfx.isInsideInterceptCall())
        WorldLaserDefenceVfx.endInterceptCall()
        assertFalse(WorldLaserDefenceVfx.isInsideInterceptCall())
    }

    @Test
    fun combatVfxAtlasSpritesAndProjectilePaletteClassification() {
        val pixels = WorldCombatVfxSprites.generateAtlasPixels()
        assertEquals(WorldCombatVfxSprites.ATLAS_WIDTH * WorldCombatVfxSprites.ATLAS_HEIGHT, pixels.size)
        val requiredRegions = listOf(
            "TRACER_SHELL" to WorldCombatVfxSprites.TRACER_SHELL,
            "LASER_BEAM_CORE" to WorldCombatVfxSprites.LASER_BEAM_CORE,
            "ENERGY_PLASMA_BURST" to WorldCombatVfxSprites.ENERGY_PLASMA_BURST,
            "ENERGY_PLASMA_RING" to WorldCombatVfxSprites.ENERGY_PLASMA_RING,
            "BARREL_HEAT_GLOW" to WorldCombatVfxSprites.BARREL_HEAT_GLOW,
            "HEAT_SHIMMER_NORMAL" to WorldCombatVfxSprites.HEAT_SHIMMER_NORMAL,
            "FLAME_TONGUE" to WorldCombatVfxSprites.FLAME_TONGUE,
            "FLAME_PLUME" to WorldCombatVfxSprites.FLAME_PLUME,
            "FACTORY_DOOR_PANEL" to WorldCombatVfxSprites.FACTORY_DOOR_PANEL,
            "FACTORY_BAY_GLOW" to WorldCombatVfxSprites.FACTORY_BAY_GLOW,
            "LIGHTNING_BURST_A" to WorldCombatVfxSprites.LIGHTNING_BURST_A,
            "LIGHTNING_BURST_B" to WorldCombatVfxSprites.LIGHTNING_BURST_B,
            "LIGHTNING_ARC_BOLT" to WorldCombatVfxSprites.LIGHTNING_ARC_BOLT,
            "LIGHTNING_CORONA_RING" to WorldCombatVfxSprites.LIGHTNING_CORONA_RING,
            "TURBINE_ROTOR_BLADES" to WorldCombatVfxSprites.TURBINE_ROTOR_BLADES,
            "AFTERBURNER_PLUME" to WorldCombatVfxSprites.AFTERBURNER_PLUME,
            "LASER_DEFENCE_RETICLE" to WorldCombatVfxSprites.LASER_DEFENCE_RETICLE,
        )
        for ((name, rect) in requiredRegions) {
            var nonZero = 0
            for (y in rect.top until rect.bottom) {
                for (x in rect.left until rect.right) {
                    if ((pixels[y * WorldCombatVfxSprites.ATLAS_WIDTH + x] ushr 24) > 20) nonZero++
                }
            }
            assertTrue(nonZero > 40, "Expected populated VFX atlas region $name, got $nonZero opaque pixels")
        }

        // Verify HEAT_SHIMMER_NORMAL encodes exact neutral RG=(128,128) with B=0 and smooth bell alpha
        // so it blends a clean scalar heat-air mask into the displacement buffer without RG edge bleed.
        val hs = WorldCombatVfxSprites.HEAT_SHIMMER_NORMAL
        var maxCenterA = 0
        for (y in hs.top until hs.bottom) {
            for (x in hs.left until hs.right) {
                val px = pixels[y * WorldCombatVfxSprites.ATLAS_WIDTH + x]
                val a = (px ushr 24) and 0xFF
                val r = (px ushr 16) and 0xFF
                val g = (px ushr 8) and 0xFF
                val b = px and 0xFF
                assertEquals(128, r, "HEAT_SHIMMER_NORMAL red channel must remain neutral 128")
                assertEquals(128, g, "HEAT_SHIMMER_NORMAL green channel must remain neutral 128")
                assertEquals(0, b, "HEAT_SHIMMER_NORMAL blue channel must encode heat mask (0)")
                if (a > maxCenterA) maxCenterA = a
            }
        }
        assertTrue(maxCenterA > 200, "Expected strong smooth radial heat mask peak alpha, got $maxCenterA")

        // Verify projectile palette classification:
        // 1. Conventional artillery / battleship / experimental cannon / torpedoes MUST classify as PALETTE_HE!
        val artilleryTurretShell = com.corrodinggames.rts.game.Projectile(true).apply {
            drawType = 2
            frame = 0
            color = android.graphics.Color.argb(255, 190, 190, 80)
            largeHitEffect = true
        }
        assertEquals(WorldProjectileVfxRenderer.PALETTE_HE, WorldProjectileVfxRenderer.classifyProjectilePalette(artilleryTurretShell))

        val artilleryTankShell = com.corrodinggames.rts.game.Projectile(true).apply {
            drawType = 0
            frame = 2
            color = android.graphics.Color.argb(255, 190, 190, 80)
            largeHitEffect = true
        }
        assertEquals(WorldProjectileVfxRenderer.PALETTE_HE, WorldProjectileVfxRenderer.classifyProjectilePalette(artilleryTankShell))

        val expTankShell = com.corrodinggames.rts.game.Projectile(true).apply {
            drawType = 0
            frame = 9
            largeHitEffect = true
        }
        assertEquals(WorldProjectileVfxRenderer.PALETTE_HE, WorldProjectileVfxRenderer.classifyProjectilePalette(expTankShell))

        val expGunshipOrangeOrb = com.corrodinggames.rts.game.Projectile(true).apply {
            drawType = 2
            frame = 4
            color = -1
        }
        assertEquals(WorldProjectileVfxRenderer.PALETTE_HE, WorldProjectileVfxRenderer.classifyProjectilePalette(expGunshipOrangeOrb))

        val torpedo = com.corrodinggames.rts.game.Projectile(true).apply {
            hitUnderwater = true
            color = android.graphics.Color.argb(255, 30, 30, 150) // #1E1E96 navy torpedo
            largeHitEffect = true
        }
        assertEquals(WorldProjectileVfxRenderer.PALETTE_HE, WorldProjectileVfxRenderer.classifyProjectilePalette(torpedo))

        // 2. Genuine blue plasma / ice-blue bolts, flame, lightning, beams, lasers, and green plasma.
        val blueBoltFrame11 = com.corrodinggames.rts.game.Projectile(true).apply {
            drawType = 0
            frame = 11
        }
        assertEquals(WorldProjectileVfxRenderer.PALETTE_PLASMA_BLUE, WorldProjectileVfxRenderer.classifyProjectilePalette(blueBoltFrame11))

        val cyanPlasma = com.corrodinggames.rts.game.Projectile(true).apply {
            drawType = 2
            frame = 4
            color = android.graphics.Color.argb(255, 99, 230, 232) // #63e6e8
        }
        assertEquals(WorldProjectileVfxRenderer.PALETTE_PLASMA_BLUE, WorldProjectileVfxRenderer.classifyProjectilePalette(cyanPlasma))

        val flame = com.corrodinggames.rts.game.Projectile(true).apply {
            spawnFireOnHit = true
        }
        assertEquals(WorldProjectileVfxRenderer.PALETTE_FLAME, WorldProjectileVfxRenderer.classifyProjectilePalette(flame))

        val lightning = com.corrodinggames.rts.game.Projectile(true).apply {
            lightningEffect = true
            instantHit = true
        }
        assertEquals(WorldProjectileVfxRenderer.PALETTE_LIGHTNING, WorldProjectileVfxRenderer.classifyProjectilePalette(lightning))

        val beam = com.corrodinggames.rts.game.Projectile(true).apply {
            beamWeapon = true
        }
        assertEquals(WorldProjectileVfxRenderer.PALETTE_BEAM_CYAN, WorldProjectileVfxRenderer.classifyProjectilePalette(beam))

        val laserLine = com.corrodinggames.rts.game.Projectile(true).apply {
            drawLineToTarget = true
            color = android.graphics.Color.argb(111, 255, 0, 0)
        }
        assertEquals(WorldProjectileVfxRenderer.PALETTE_LASER_RED, WorldProjectileVfxRenderer.classifyProjectilePalette(laserLine))

        val greenOrb = com.corrodinggames.rts.game.Projectile(true).apply {
            drawType = 0
            frame = 6
            color = android.graphics.Color.argb(255, 50, 230, 50)
        }
        assertEquals(WorldProjectileVfxRenderer.PALETTE_LASER_GREEN, WorldProjectileVfxRenderer.classifyProjectilePalette(greenOrb))

        val heShell = com.corrodinggames.rts.game.Projectile(true).apply {
            frame = -1
            color = android.graphics.Color.argb(235, 150, 230, 40)
            largeHitEffect = true
        }
        assertEquals(WorldProjectileVfxRenderer.PALETTE_HE, WorldProjectileVfxRenderer.classifyProjectilePalette(heShell))

        // 3. Verify closest-match spatial palette lookup prevents nearby plasma bolts from hijacking HE blasts.
        val prevAsync = WorldGraphicsAsyncWorker.asyncEnabled
        WorldGraphicsAsyncWorker.asyncEnabled = false
        try {
            WorldCombatParticles.clear()
            WorldCombatParticles.recordProjectilePalette(1001L, 120f, 100f, WorldProjectileVfxRenderer.PALETTE_PLASMA_BLUE, -1)
            WorldCombatParticles.recordProjectilePalette(1002L, 102f, 100f, WorldProjectileVfxRenderer.PALETTE_HE, -1)
            assertEquals(WorldProjectileVfxRenderer.PALETTE_HE, WorldCombatParticles.resolveImpactPalette(100f, 100f, -1))
            assertEquals(WorldProjectileVfxRenderer.PALETTE_PLASMA_BLUE, WorldCombatParticles.resolveImpactPalette(121f, 100f, -1))
            WorldCombatParticles.clear()
        } finally {
            WorldGraphicsAsyncWorker.asyncEnabled = prevAsync
        }

        // 4. Verify vanilla pixel-art `SHARED:lightning_shock.png` custom effect detection (Mammoth Tank / Tesla Mech).
        val fxCtor = com.corrodinggames.rts.gameFramework.effects.EffectObject::class.java
            .getDeclaredConstructor(com.corrodinggames.rts.gameFramework.effects.EffectEngine::class.java)
        fxCtor.isAccessible = true
        val tplCtor = com.corrodinggames.rts.game.units.custom.EffectTemplate::class.java
            .getDeclaredConstructor(String::class.java)
        tplCtor.isAccessible = true
        val shockFx = fxCtor.newInstance(null)
        val shockTpl = tplCtor.newInstance("lightningShock")
        shockTpl.imageStrip = com.corrodinggames.rts.gameFramework.effects.ImageStrip().apply {
            frameWidth = 40
            frameHeight = 43
            image = com.corrodinggames.rts.gameFramework.render.BitmapOrTexture().apply {
                width = 562
                height = 43
            }
        }
        shockFx.template = shockTpl
        assertTrue(WorldCombatParticles.isLightningShockEffect(shockFx))

        val normalFx = fxCtor.newInstance(null)
        assertFalse(WorldCombatParticles.isLightningShockEffect(normalFx))

        // Verify custom projectile direction resolution matches vanilla screen degrees (0 = +X, -90 = -Y) without -90 offset.
        val degToRad = (kotlin.math.PI / 180.0).toFloat()
        for (deg in listOf(0f, -90f, 90f, -45f, 135f, -150f)) {
            val p = com.corrodinggames.rts.game.Projectile(true).apply {
                drawAngleInitialized = true
                drawAngle = deg
                speedX = 0f
                speedY = 0f
            }
            val resolved = WorldProjectileVfxRenderer.resolveProjectileDirectionRad(p)
            assertTrue(
                kotlin.math.abs(resolved - deg * degToRad) < 0.001f,
                "Expected drawAngle=$deg deg to resolve to ${deg * degToRad} rad, got $resolved",
            )
        }
        // Frame-0 fallback before drawAngleInitialized uses vector toward static target cleanly.
        val frameZero = com.corrodinggames.rts.game.Projectile(true).apply {
            drawAngleInitialized = false
            x = 100f
            y = 100f
            hasStaticTarget = true
            staticTargetX = 200f
            staticTargetY = 100f
            targetX = 0f
            targetY = 0f
        }
        assertTrue(kotlin.math.abs(WorldProjectileVfxRenderer.resolveProjectileDirectionRad(frameZero)) < 0.001f)

        // Verify flamethrower heat-air shimmer & scorching are strictly gated to flamethrower turrets/mechs.
        assertFalse(WorldProjectileVfxRenderer.isFlamethrowerTurretOrMech(flame))
        assertFalse(WorldProjectileVfxRenderer.isFlamethrowerTurretOrMech(heShell))

        // Verify flamethrower attack zone registers localized rising hot-air shimmer and burning scorch zone,
        // and reports active custom displacement through WorldGraphicsRenderBackend so desktop never skips the FBO pass.
        val prevEnhanced = GraphicsExtensionSettings.enhancedWorldRendering
        val prevParticles = GraphicsExtensionSettings.worldCombatParticles
        GraphicsExtensionSettings.enhancedWorldRendering = true
        GraphicsExtensionSettings.worldCombatParticles = true
        WorldCombatParticles.clear()
        try {
            assertFalse(
                io.github.rwpp.graphicsext.lighting.WorldGraphicsRenderBackend.hasCustomDisplacementEffects(),
                "Idle scene should not report custom displacement effects",
            )
            WorldCombatParticles.triggerFlameAttackZone(map = null, x = 250f, y = 250f, z = 2f, isHeavy = true)
            assertTrue(WorldCombatParticles.activeHeatShimmerCount() > 0, "Expected rising hot-air shimmer on flame attack")
            assertTrue(WorldCombatParticles.activeScorchZoneCount() > 0, "Expected active burning scorch zone on flame attack")
            assertTrue(
                io.github.rwpp.graphicsext.lighting.WorldGraphicsRenderBackend.hasCustomDisplacementEffects(),
                "Active flame heat shimmer must keep desktop postDisplacementImage FBO pass enabled",
            )
        } finally {
            WorldCombatParticles.clear()
            GraphicsExtensionSettings.enhancedWorldRendering = prevEnhanced
            GraphicsExtensionSettings.worldCombatParticles = prevParticles
        }
    }

    @Test
    fun waitFreeTripleBufferAndAsyncWorkerSeparateLogicFromRenderWithoutTornState() {
        class FramePayload {
            var a: Int = 0
            var b: Int = 0
            var c: Int = 0
        }
        val triple = io.github.rwpp.graphicsext.lighting.WaitFreeTripleBuffer(
            FramePayload(), FramePayload(), FramePayload(),
        )
        val torn = java.util.concurrent.atomic.AtomicInteger(0)
        val lastSeen = java.util.concurrent.atomic.AtomicInteger(-1)
        val done = java.util.concurrent.atomic.AtomicBoolean(false)
        val producer = Thread {
            for (seq in 1..20_000) {
                val buf = triple.producerBuffer()
                buf.a = seq
                buf.b = seq * 3 + 7
                buf.c = seq xor 0x5A5A
                triple.publishProducer()
            }
            done.set(true)
        }
        producer.start()
        while (!done.get()) {
            val snap = triple.acquireConsumer()
            val seq = snap.a
            if (seq > 0) {
                if (snap.b != seq * 3 + 7 || snap.c != (seq xor 0x5A5A) || seq < lastSeen.get()) {
                    torn.incrementAndGet()
                }
                lastSeen.set(seq)
            }
        }
        producer.join(5_000L)
        val finalSnap = triple.acquireConsumer()
        assertEquals(0, torn.get(), "WaitFreeTripleBuffer must never expose torn or regressed frames")
        assertEquals(20_000, finalSnap.a, "Consumer must receive the final published frame")

        // Verify WorldGraphicsAsyncWorker runs VFX logic & compute tasks off the calling thread.
        val callerThread = Thread.currentThread()
        val vfxWorkerName = java.util.concurrent.atomic.AtomicReference<String>()
        io.github.rwpp.graphicsext.lighting.WorldGraphicsAsyncWorker.submitLatestVfxStep(Runnable {
            assertTrue(callerThread !== Thread.currentThread(), "VFX logic must execute off the caller thread")
            vfxWorkerName.set(Thread.currentThread().name)
        })
        assertTrue(io.github.rwpp.graphicsext.lighting.WorldGraphicsAsyncWorker.flushVfx(3_000L))
        assertEquals("RWPP-VfxLogic", vfxWorkerName.get())

        val computeLatch = java.util.concurrent.CountDownLatch(1)
        val computeThreadName = java.util.concurrent.atomic.AtomicReference<String>()
        io.github.rwpp.graphicsext.lighting.WorldGraphicsAsyncWorker.submitComputeTask(Runnable {
            computeThreadName.set(Thread.currentThread().name)
            computeLatch.countDown()
        })
        assertTrue(computeLatch.await(3_000L, java.util.concurrent.TimeUnit.MILLISECONDS))
        assertTrue(
            computeThreadName.get().orEmpty().startsWith("RWPP-GraphicsCompute-"),
            "Expected compute worker thread name, got ${computeThreadName.get()}",
        )
    }

    @Test
    fun `ambient aircraft rotor, wingtip, and thruster transforms align with Unit getDrawAngle across all headings`() {
        // Native Unit.getDrawAngle(false) = unit.angle + 90f:
        // North (unit.angle = -90° -> drawAngle = 0°):   forward=(0,-1), tail=(0,+1), right=(+1,0)
        // East  (unit.angle =   0° -> drawAngle = 90°):  forward=(+1,0), tail=(-1,0), right=(0,+1)
        // South (unit.angle = +90° -> drawAngle = 180°): forward=(0,+1), tail=(0,-1), right=(-1,0)
        // West  (unit.angle = 180° -> drawAngle = 270°): forward=(-1,0), tail=(+1,0), right=(0,-1)
        data class HeadingCase(
            val unitAngle: Float,
            val fwdX: Float, val fwdY: Float,
            val rightX: Float, val rightY: Float,
        )
        val cases = listOf(
            HeadingCase(-90f, 0f, -1f, 1f, 0f),
            HeadingCase(0f, 1f, 0f, 0f, 1f),
            HeadingCase(90f, 0f, 1f, -1f, 0f),
            HeadingCase(180f, -1f, 0f, 0f, -1f),
        )
        val renderer = io.github.rwpp.graphicsext.lighting.WorldUnitAmbientDetailsRenderer
        for (c in cases) {
            val drawAngle = c.unitAngle + 90f
            // Nose / forward offset (+10 forward)
            assertEquals(c.fwdX * 10f, renderer.localOffsetToScreenDx(drawAngle, 0f, 10f), 1e-4f)
            assertEquals(c.fwdY * 10f, renderer.localOffsetToScreenDy(drawAngle, 0f, 10f), 1e-4f)
            // Rear nozzle offset (-20 forward)
            assertEquals(-c.fwdX * 20f, renderer.localOffsetToScreenDx(drawAngle, 0f, -20f), 1e-4f)
            assertEquals(-c.fwdY * 20f, renderer.localOffsetToScreenDy(drawAngle, 0f, -20f), 1e-4f)
            // Starboard right wingtip / rotor (+12 right)
            assertEquals(c.rightX * 12f, renderer.localOffsetToScreenDx(drawAngle, 12f, 0f), 1e-4f)
            assertEquals(c.rightY * 12f, renderer.localOffsetToScreenDy(drawAngle, 12f, 0f), 1e-4f)
            // Exhaust tail direction must point strictly opposite forward!
            assertEquals(-c.fwdX, renderer.tailDirectionX(drawAngle), 1e-4f)
            assertEquals(-c.fwdY, renderer.tailDirectionY(drawAngle), 1e-4f)
        }
        // Stationary units must never show thruster plumes; moving units ramp smoothly.
        assertEquals(0f, renderer.computeMoveFactor(0f, 2.4f), 1e-6f)
        assertEquals(0f, renderer.computeMoveFactor(0.05f, 2.4f), 1e-6f)
        assertTrue(renderer.computeMoveFactor(1.2f, 2.4f) > 0.8f)

        // Experimental Gunship swivel turbines must stay hidden when deployed (retracted at x=0 under hull),
        // ramp smoothly during deploy/undeploy, and be full-visible at ±29/±34 across all 360° headings.
        for (bodyAngle in listOf(-90f, 0f, 45f, 90f, 180f, 225f)) {
            val rad = Math.toRadians(bodyAngle.toDouble()).toFloat()
            val cA = kotlin.math.cos(rad)
            val sA = kotlin.math.sin(rad)
            // LegManager formula: footX = cos(angle)*attachY - sin(angle)*attachX, footY = sin(angle)*attachY + cos(angle)*attachX
            val airborneX = cA * (-22f) - sA * (-29f)
            val airborneY = sA * (-22f) + cA * (-29f)
            val airborneLateral = renderer.computeExperimentalGunshipTurbineLateralDist(airborneX, airborneY, bodyAngle, 1f)
            assertEquals(29f, airborneLateral, 1e-3f, "Airborne turbine lateral distance mismatch at heading $bodyAngle")
            assertEquals(1f, renderer.computeExperimentalGunshipTurbineVisibility(airborneLateral), 1e-4f)

            val deployedX = cA * (-22f)
            val deployedY = sA * (-22f)
            val deployedLateral = renderer.computeExperimentalGunshipTurbineLateralDist(deployedX, deployedY, bodyAngle, 1f)
            assertEquals(0f, deployedLateral, 1e-3f, "Deployed turbine lateral distance must be 0 at heading $bodyAngle")
            assertEquals(0f, renderer.computeExperimentalGunshipTurbineVisibility(deployedLateral), 1e-4f)
        }
        assertEquals(0f, renderer.computeExperimentalGunshipTurbineVisibility(10f), 1e-6f)
        assertTrue(renderer.computeExperimentalGunshipTurbineVisibility(19f) in 0.4f..0.6f)
        assertEquals(1f, renderer.computeExperimentalGunshipTurbineVisibility(34f), 1e-6f)

        // Damaged voltage brownout curve stays 1.0 when healthy and dips below 1.0 when damaged.
        assertEquals(1.0f, renderer.computeBrownoutFactor(0.80f, 1.2f, 0.5f), 1e-6f)
        assertTrue(renderer.computeBrownoutFactor(0.20f, 1.2f, 0.5f) < 1.0f)
        // Mental Omega 3D flash wave spans dim unlit floor -> bright lit peak cleanly in [0, 1].
        var minWave = 1f
        var maxWave = 0f
        for (step in 0..40) {
            val w = renderer.computeFlashWave(step * 0.05f, 0f, 1.0f, doubleBeat = false)
            assertTrue(w in 0f..1f)
            if (w < minWave) minWave = w
            if (w > maxWave) maxWave = w
        }
        assertTrue(minWave < 0.15f && maxWave > 0.90f, "Expected full OFF/ON flash range, got [$minWave, $maxWave]")

        // All Mental Omega baked emissive AND 3D volumetric flash overlays must exist and satisfy height >= 100.
        val loader = renderer.javaClass.classLoader
        val emissivePaths = renderer.allRegisteredEmissiveResourcePaths().distinct()
        assertTrue(emissivePaths.size >= 20, "Expected at least 20 Mental Omega building emissive maps")
        for (resPath in emissivePaths) {
            val stream = loader.getResourceAsStream(resPath)
            assertNotNull(stream, "Missing building emissive resource: $resPath")
            val img = stream.use { javax.imageio.ImageIO.read(it) }
            assertNotNull(img, "Unreadable building emissive PNG: $resPath")
            assertTrue(img.height >= 100, "$resPath height=${img.height} must be >= 100 for desktop JavaCanvas")
        }
        val flashPaths = renderer.allRegisteredFlashResourcePaths().distinct()
        assertTrue(flashPaths.size >= 20, "Expected at least 20 Mental Omega 3D flashing light overlays")
        for (resPath in flashPaths) {
            val stream = loader.getResourceAsStream(resPath)
            assertNotNull(stream, "Missing 3D flashing light resource: $resPath")
            val img = stream.use { javax.imageio.ImageIO.read(it) }
            assertNotNull(img, "Unreadable 3D flashing light PNG: $resPath")
            assertTrue(img.height >= 100, "$resPath height=${img.height} must be >= 100 for desktop JavaCanvas")
        }

        // All 6 new procedural combat VFX sprites must contain valid non-transparent artwork in the 512x1024 atlas.
        val atlasPixels = io.github.rwpp.graphicsext.lighting.WorldCombatVfxSprites.generateAtlasPixels()
        val atlasW = io.github.rwpp.graphicsext.lighting.WorldCombatVfxSprites.ATLAS_WIDTH
        val newSprites = listOf(
            "HEX_SHIELD_RIPPLE" to io.github.rwpp.graphicsext.lighting.WorldCombatVfxSprites.HEX_SHIELD_RIPPLE,
            "SONIC_BOOM_CONE" to io.github.rwpp.graphicsext.lighting.WorldCombatVfxSprites.SONIC_BOOM_CONE,
            "TREAD_TRACK_MARK" to io.github.rwpp.graphicsext.lighting.WorldCombatVfxSprites.TREAD_TRACK_MARK,
            "CRATER_DEEP_3D" to io.github.rwpp.graphicsext.lighting.WorldCombatVfxSprites.CRATER_DEEP_3D,
            "OIL_SLICK_IRIDESCENT" to io.github.rwpp.graphicsext.lighting.WorldCombatVfxSprites.OIL_SLICK_IRIDESCENT,
            "HOLO_BLUEPRINT_SCAN" to io.github.rwpp.graphicsext.lighting.WorldCombatVfxSprites.HOLO_BLUEPRINT_SCAN,
        )
        for ((label, rect) in newSprites) {
            var opaqueCount = 0
            for (y in rect.top until rect.bottom) {
                for (x in rect.left until rect.right) {
                    val alpha = (atlasPixels[y * atlasW + x] ushr 24) and 0xFF
                    if (alpha > 40) opaqueCount++
                }
            }
            assertTrue(opaqueCount > 80, "$label sprite rect $rect must contain visible pixels (got $opaqueCount)")
        }

        // Geodesic shield ripple flipbook must stay STRICTLY clipped inside the circular shield boundary (r <= 1.0)
        // across all 8 frames, with early impact localized at 12 o'clock and later frames rippling across the dome!
        val shieldRenderer = io.github.rwpp.graphicsext.lighting.WorldShieldRippleRenderer
        val sPixels = shieldRenderer.generateShieldRippleAtlasPixels()
        val sW = shieldRenderer.ATLAS_WIDTH
        val fSz = shieldRenderer.FRAME_SIZE
        val halfR = (fSz - 4) * 0.5f
        var frame0TopMass = 0L
        var frame0BottomMass = 0L
        var frame5BottomMass = 0L
        for (f in 0 until shieldRenderer.FRAME_COUNT) {
            val ox = (f and 3) * fSz
            val oy = (f ushr 2) * fSz
            val cx = ox + fSz * 0.5f
            val cy = oy + fSz * 0.5f
            var insideVisible = 0
            for (py in oy until oy + fSz) {
                val dy = (py + 0.5f - cy) / halfR
                for (px in ox until ox + fSz) {
                    val dx = (px + 0.5f - cx) / halfR
                    val r = kotlin.math.hypot(dx, dy)
                    val a = (sPixels[py * sW + px] ushr 24) and 0xFF
                    if (r > 1.005f) {
                        assertEquals(0, a, "Shield ripple frame $f leaked outside unit shield circle at ($px,$py) r=$r")
                    } else if (a > 24) {
                        insideVisible++
                    }
                    if (f == 0) {
                        if (dy < -0.25f) frame0TopMass += a
                        if (dy > 0.25f) frame0BottomMass += a
                    } else if (f == 5) {
                        if (dy > 0.15f) frame5BottomMass += a
                    }
                }
            }
            assertTrue(insideVisible > 250, "Shield ripple frame $f must have visible dome ripple pixels (got $insideVisible)")
        }
        assertTrue(frame0TopMass > frame0BottomMass * 4L, "Frame 0 must localize disturbance near hit origin (top=$frame0TopMass, bot=$frame0BottomMass)")
        assertTrue(frame5BottomMass > frame0BottomMass * 2L, "Later ripple frames must propagate across dome (f5Bot=$frame5BottomMass vs f0Bot=$frame0BottomMass)")

        // Oval shield local impact mapping must align North/East/South/West hits accurately.
        assertEquals(0f, shieldRenderer.computeOvalLocalImpactDeg(-kotlin.math.PI.toFloat() * 0.5f, 0f, 34f, 44.5f), 1e-2f)
        assertEquals(90f, shieldRenderer.computeOvalLocalImpactDeg(0f, 0f, 34f, 44.5f), 1e-2f)
        assertEquals(180f, shieldRenderer.computeOvalLocalImpactDeg(kotlin.math.PI.toFloat() * 0.5f, 0f, 34f, 44.5f), 1e-2f)

        // All 11 multi-frame HD tracked tank sprites must have clear, visible tread animation between frames 0 and 1!
        val trackedTanks = listOf(
            "rwpp/hd_sprites/tank2.png" to 3,
            "rwpp/hd_sprites/heavy_tank.png" to 3,
            "rwpp/hd_sprites/v115_mammoth_tank_3f.png" to 3,
            "rwpp/hd_sprites/mammoth_tank.png" to 2,
            "rwpp/hd_sprites/v115_experimental_tank_3f.png" to 3,
            "rwpp/hd_sprites/experimental_tank.png" to 2,
            "rwpp/hd_sprites/v115_laser_tank_3f.png" to 3,
            "rwpp/hd_sprites/v115_artillery_3f.png" to 3,
            "rwpp/hd_sprites/v115_heavy_artillery_2f.png" to 2,
            "rwpp/hd_sprites/missile_tank.png" to 2,
            "rwpp/hd_sprites/plasma_tank.png" to 2,
        )
        for ((resPath, frames) in trackedTanks) {
            val img = requireNotNull(loader.getResourceAsStream(resPath)).use { javax.imageio.ImageIO.read(it) }
            val fw = img.width / frames
            var strongTreadPx = 0
            for (y in 0 until img.height) {
                for (x in 0 until fw) {
                    val c0 = img.getRGB(x, y)
                    val c1 = img.getRGB(x + fw, y)
                    val dr = kotlin.math.abs(((c0 ushr 16) and 0xFF) - ((c1 ushr 16) and 0xFF))
                    val dg = kotlin.math.abs(((c0 ushr 8) and 0xFF) - ((c1 ushr 8) and 0xFF))
                    val db = kotlin.math.abs((c0 and 0xFF) - (c1 and 0xFF))
                    if (maxOf(dr, maxOf(dg, db)) > 28) strongTreadPx++
                }
            }
            assertTrue(strongTreadPx >= 800, "$resPath must have unmistakable tread animation between f0 & f1 (got $strongTreadPx px)")
        }
    }

    private fun fakeTexture(width: Int, height: Int): BitmapOrTexture = BitmapOrTexture().apply {
        this.width = width
        this.height = height
        computeHalfSizes()
    }

    private fun assertNoSelfDescriptor(target: String, mixin: Class<*>) {
        val path = mixin.name.replace('.', '/') + ".class"
        val bytes = requireNotNull(javaClass.classLoader.getResourceAsStream(path)).use { it.readBytes() }
        val node = ClassNode()
        ClassReader(bytes).accept(node, 0)
        for (m in node.methods) {
            assertFalse(
                m.desc.contains("L$target;"),
                "Mixin ${mixin.name}.${m.name}${m.desc} must not reference target $target in its descriptor",
            )
        }
    }

    private fun assertHooks(target: String, mixin: Class<*>, expected: List<Pair<Pair<String, String>, String>>) {
        assertNoSelfDescriptor(target, mixin)
        val classLoader = javaClass.classLoader
        val source = requireNotNull(classLoader.getResourceAsStream("$target.class")).use { it.readBytes() }
        AsmRegistry.clear()
        try {
            AsmRegistry.register(mixin)
            val transformed = AsmProcessor().transform(target, source, classLoader)
            val node = ClassNode()
            ClassReader(transformed).accept(node, ClassReader.EXPAND_FRAMES)
            val owner = mixin.name.replace('.', '/')
            for ((sig, handlerName) in expected) {
                val (methodName, methodDesc) = sig
                val method = node.methods.single { it.name == methodName && it.desc == methodDesc }
                val calls = method.instructions.toArray()
                    .filterIsInstance<MethodInsnNode>()
                    .count { it.owner == owner && it.name == handlerName }
                assertTrue(calls > 0, "$target.$methodName$methodDesc must invoke $owner.$handlerName")
            }
        } finally {
            AsmRegistry.clear()
        }
    }

    private fun assertSimpleHook(target: String, mixin: Class<*>, methodName: String, handlerName: String) {
        assertNoSelfDescriptor(target, mixin)
        val classLoader = javaClass.classLoader
        val source = requireNotNull(classLoader.getResourceAsStream("$target.class")).use { it.readBytes() }
        AsmRegistry.clear()
        try {
            AsmRegistry.register(mixin)
            val transformed = AsmProcessor().transform(target, source, classLoader)
            val node = ClassNode()
            ClassReader(transformed).accept(node, ClassReader.EXPAND_FRAMES)
            val owner = mixin.name.replace('.', '/')
            val injected = node.methods.filter { it.name == methodName }.sumOf { method ->
                method.instructions.toArray()
                    .filterIsInstance<MethodInsnNode>()
                    .count { it.owner == owner && it.name == handlerName }
            }
            assertTrue(injected > 0, "$target.$methodName must invoke $owner.$handlerName")
        } finally {
            AsmRegistry.clear()
        }
    }

    private fun assertInterfaceAdded(target: String, mixin: Class<*>, iface: String) {
        val classLoader = javaClass.classLoader
        val source = requireNotNull(classLoader.getResourceAsStream("$target.class")).use { it.readBytes() }
        AsmRegistry.clear()
        try {
            AsmRegistry.register(mixin)
            val transformed = AsmProcessor().transform(target, source, classLoader)
            val node = ClassNode()
            ClassReader(transformed).accept(node, ClassReader.EXPAND_FRAMES)
            assertTrue(node.interfaces.contains(iface), "$target must implement $iface")
        } finally {
            AsmRegistry.clear()
        }
    }

    @Test
    fun androidLightingHelpersCapResolutionsEncodeLinearMasksAndBakeSoftShadows() {
        // Internal smooth masks (sprite coverage / displacement) cap cleanly while preserving aspect ratio.
        assertEquals(720 to 324, AndroidLightingHelpers.computeCappedSize(2800, 1260, AndroidLightingHelpers.MAX_SPRITE_MASK_LONG_EDGE))
        assertEquals(480 to 216, AndroidLightingHelpers.computeCappedSize(2800, 1260, AndroidLightingHelpers.MAX_DISPLACEMENT_LONG_EDGE))
        assertEquals(640 to 360, AndroidLightingHelpers.computeCappedSize(640, 360, AndroidLightingHelpers.MAX_SPRITE_MASK_LONG_EDGE))

        // Whole-map terrain mask picks the highest power-of-2 sub-tile resolution fitting <= 512.
        assertEquals(4, AndroidLightingHelpers.wholeMapMaskResolution(100, 100))
        assertEquals(2, AndroidLightingHelpers.wholeMapMaskResolution(200, 200))
        assertEquals(1, AndroidLightingHelpers.wholeMapMaskResolution(350, 350))

        // Linear terrain mask pixels are 100% opaque (A=255) so FILTER_MODE_LINEAR never suffers premul corruption.
        val landShore = AndroidLightingHelpers.encodeLinearTerrainMaskPixel(water = 0f, coast = -1.5f, cliff = false)
        assertEquals(255, (landShore ushr 24) and 0xFF)
        assertEquals(0, (landShore ushr 16) and 0xFF)
        assertEquals(255, landShore and 0xFF)
        val cliffWater = AndroidLightingHelpers.encodeLinearTerrainMaskPixel(water = 1f, coast = 6f, cliff = true)
        assertEquals(255, (cliffWater ushr 24) and 0xFF)
        assertEquals(255, (cliffWater ushr 16) and 0xFF)
        assertEquals(255, (cliffWater ushr 8) and 0xFF)
        assertEquals(38, cliffWater and 0xFF)
        assertEquals(0, AndroidLightingHelpers.encodeLavaAlphaByte(0f).toInt() and 0xFF)
        assertEquals(255, AndroidLightingHelpers.encodeLavaAlphaByte(1f).toInt() and 0xFF)

        // Soft shadow baking adds padded penumbra around opaque unit center while leaving corners clean.
        val srcW = 12
        val srcH = 12
        val sprite = IntArray(srcW * srcH) { i ->
            val x = i % srcW
            val y = i / srcH
            if (x in 4..7 && y in 4..7) -0x1000000 or 0x00808080 else 0
        }
        val baked = AndroidLightingHelpers.bakeSoftShadowAlpha(sprite, srcW, srcH, isBuilding = false)
        assertEquals(srcW + 4, baked.width)
        assertEquals(srcH + 4, baked.height)
        val centerA = baked.alphaBytes[(5 + baked.pad) * baked.width + (5 + baked.pad)].toInt() and 0xFF
        val penumbraA = baked.alphaBytes[(5 + baked.pad) * baked.width + (3 + baked.pad)].toInt() and 0xFF
        val cornerA = baked.alphaBytes[0].toInt() and 0xFF
        assertTrue(centerA >= 240, "Shadow interior must stay opaque, got $centerA")
        assertTrue(penumbraA in 10..200, "Shadow edge must have soft penumbra, got $penumbraA")
        assertEquals(0, cornerA, "Outer corner must stay completely transparent")
    }

    @kim.der.relaycn.asm.api.annotation.AsmMixin("com/corrodinggames/rts/gameFramework/render/GraphicsEngineAndroid")
    private object FakeDecodeStreamWrapOpMixin {
        @kim.der.relaycn.asm.api.annotation.WrapOperation(
            method = "loadImageFromStream(Ljava/io/InputStream;Z)Lcom/corrodinggames/rts/gameFramework/render/BitmapOrTexture;",
            at = kim.der.relaycn.asm.api.annotation.At(
                kim.der.relaycn.asm.api.annotation.InjectionPoint.INVOKE,
                target = "android/graphics/BitmapFactory.decodeStream(Ljava/io/InputStream;Landroid/graphics/Rect;Landroid/graphics/BitmapFactory\$Options;)Landroid/graphics/Bitmap;",
            ),
            require = 1,
        )
        fun wrapDecode(
            stream: java.io.InputStream?,
            pad: Rect?,
            opts: android.graphics.BitmapFactory.Options?,
            original: kim.der.relaycn.asm.api.annotation.Operation<android.graphics.Bitmap?>,
        ): android.graphics.Bitmap? = original.call(stream, pad, opts)
    }

    private class NativePostShader : PaintGLShader() {
        init {
            errorState = 0
            fragmentSource = "native post shader"
        }
    }
}
