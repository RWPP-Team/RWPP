package io.github.rwpp.graphicsext

import io.github.rwpp.graphicsext.lighting.*

import org.jetbrains.skia.*
import org.junit.Assume
import org.lwjgl.BufferUtils
import org.lwjgl.opengl.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Path
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private fun skiaImageFromArgb(pixels: IntArray, width: Int, height: Int): Image {
    val bytes = ByteBuffer.allocate(pixels.size * 4).order(ByteOrder.LITTLE_ENDIAN)
    pixels.forEach(bytes::putInt)
    return Bitmap().use { bitmap ->
        check(
            bitmap.installPixels(
                ImageInfo(width, height, ColorType.BGRA_8888, ColorAlphaType.UNPREMUL),
                bytes.array(),
                width * 4
            )
        )
        Image.makeFromBitmap(bitmap)
    }
}

/** Executes the same production programs on native GL and SkSL with equal material/scene inputs. */
class WorldShaderParityTest : DesktopComposeGraphicsTest() {
    private val w = 96;
    private val h = 64
    private val numbers = mapOf(
        "u_time" to floatArrayOf(7f),
        "u_cacheScale" to floatArrayOf(1f),
        "u_lightStrength" to floatArrayOf(1f),
        "u_waveStrength" to floatArrayOf(1f),
        "u_wetStrength" to floatArrayOf(1f),
        "u_terrainHighlights" to floatArrayOf(1f),
        "u_skipLavaSpill" to floatArrayOf(0f),
        "u_maskWorldOrigin" to floatArrayOf(0f, 0f),
        "u_maskWorldScale" to floatArrayOf(1f / w, 1f / h),
        "u_maskExtent" to floatArrayOf(1f, 1f),
        "u_maskTexel" to floatArrayOf(1f / w, 1f / h),
        "u_sourceTexel" to floatArrayOf(1f / w, 1f / h),
        "u_sourceExtent" to floatArrayOf(1f, 1f),
        "u_sunStrength" to floatArrayOf(1f),
        "u_materialPass" to floatArrayOf(1f),
        "u_postSSR" to floatArrayOf(1f),
        "u_postTraceSteps" to floatArrayOf(6f),
        "u_surfaceHighlights" to floatArrayOf(1f),
        "u_dynamicBloom" to floatArrayOf(1f),
        "u_materialUvScale" to floatArrayOf(1f, 1f),
        "u_spriteUvScale" to floatArrayOf(1f, 1f),
        "u_worldPerUv" to floatArrayOf(w.toFloat(), h.toFloat()),
        "u_mapWorldSize" to floatArrayOf(w.toFloat(), h.toFloat()),
        "u_sceneExtent" to floatArrayOf(1f, 1f),
        "u_atmosphereMood" to floatArrayOf(0f),
        "u_weatherMode" to floatArrayOf(0f),
        "u_dynLightCount" to floatArrayOf(0f),
        "u_cameraWorldOrigin" to floatArrayOf(0f, 0f),
        "u_dynLightPos0" to floatArrayOf(0f, 0f, 0f, 0f),
        "u_dynLightPos1" to floatArrayOf(0f, 0f, 0f, 0f),
        "u_dynLightPos2" to floatArrayOf(0f, 0f, 0f, 0f),
        "u_dynLightPos3" to floatArrayOf(0f, 0f, 0f, 0f),
        "u_dynLightPos4" to floatArrayOf(0f, 0f, 0f, 0f),
        "u_dynLightPos5" to floatArrayOf(0f, 0f, 0f, 0f),
        "u_dynLightCol0" to floatArrayOf(0f, 0f, 0f, 0f),
        "u_dynLightCol1" to floatArrayOf(0f, 0f, 0f, 0f),
        "u_dynLightCol2" to floatArrayOf(0f, 0f, 0f, 0f),
        "u_dynLightCol3" to floatArrayOf(0f, 0f, 0f, 0f),
        "u_dynLightCol4" to floatArrayOf(0f, 0f, 0f, 0f),
        "u_dynLightCol5" to floatArrayOf(0f, 0f, 0f, 0f),
        "u_shadowUv" to floatArrayOf(0f, 0f, 1f, 1f),
        "u_shadowTexel" to floatArrayOf(1f / w, 1f / h),
        "u_shadowSoft" to floatArrayOf(0.4f),
        "u_worldOrigin" to floatArrayOf(0f, 0f),
        "u_viewWorldSize" to floatArrayOf(w.toFloat(), h.toFloat()),
        "teamColor" to floatArrayOf(0.15f, 0.45f, 0.95f, 1f),
        "teamColorAmount" to floatArrayOf(0.35f),
        "screenBaseSize" to floatArrayOf(w.toFloat(), h.toFloat()),
        "u_resolution" to floatArrayOf(w.toFloat(), h.toFloat()),
        "u_offsetBy" to floatArrayOf(0.25f),
        "u_uiScaling" to floatArrayOf(1f),
    )

    private fun coverage(x: Int, y: Int) = x in 64..75 && y in 22..38

    @Test
    fun viewportMaterialProjectionDoesNotDependOnMaskTextureDimensions() {
        val size = 8
        val pixels =
            IntArray(size * size) { i -> worldSceneMaterialPixel(if (i % size >= 4) 1f else 0f, 0f, 0f, false) }
        RuntimeEffect.makeForShader(WorldCanvasShaderSources.BACKGROUND).use { effect ->
            RuntimeShaderBuilder(effect).use { builder ->
                skiaImageFromArgb(pixels, size, size).use { image ->
                    image.makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, SamplingMode.DEFAULT).use { input ->
                        builder.child("u_texture", input)
                        builder.uniform("rwppSize_u_texture", size.toFloat(), size.toFloat())
                        builder.uniform("rwppWorldOrigin", 100f, 50f); builder.uniform("rwppWorldPerPixel", 1f, 1f)
                        builder.uniform("u_worldOrigin", 100f, 50f)
                        builder.uniform("u_viewWorldSize", 8f, 8f)
                        builder.uniform("u_maskWorldOrigin", 100f, 50f)
                        builder.uniform("u_maskWorldScale", 1f / 40f, 1f / 40f)
                        builder.uniform("u_maskExtent", 1f, 1f); builder.uniform("u_maskTexel", 1f / size, 1f / size)
                        builder.makeShader().use { shader ->
                            Surface.makeRasterN32Premul(w, h).use { surface ->
                                Paint().use { paint ->
                                    paint.shader = shader; surface.canvas.drawRect(
                                    Rect.makeWH(
                                        w.toFloat(),
                                        h.toFloat()
                                    ), paint
                                )
                                }
                                surface.makeImageSnapshot().use { output ->
                                    Bitmap.makeFromImage(output).use { bitmap ->
                                        assertEquals(0, bitmap.getColor(2, 5) ushr 16 and 255)
                                        assertEquals(255, bitmap.getColor(26, 5) ushr 16 and 255)
                                        assertEquals(255, bitmap.getColor(w - 1, 5) ushr 16 and 255)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun source(alpha: Boolean) = IntArray(w * h) { i ->
        val x = i % w;
        val y = i / w;
        val a = if (alpha && (x !in 14..80 || y !in 10..52)) 0 else 255
        (a shl 24) or ((58 + x % 19 * 3) shl 16) or ((72 + y % 11 * 4) shl 8) or (52 + (x + y) % 13 * 3)
    }

    @Test
    fun coloredEmissiveSourcesRadiateTrueColoredHalos() {
        val pixels = IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            when {
                // Fiery orange explosion core on left
                x in 16..26 && y in 24..34 -> -0x1000000 or (255 shl 16) or (135 shl 8) or 18
                // Electric cobalt-cyan plasma reactor on right (marked as sprite coverage!)
                x in 66..73 && y in 25..33 -> -0x1000000 or (48 shl 16) or (175 shl 8) or 255
                // Midtone grass/earth battlefield
                else -> -0x1000000 or (64 shl 16) or (76 shl 8) or 60
            }
        }
        val androidInputs = inputs("post", pixels, android = true)
        val withBloom = renderSkia(WorldCanvasShaderSources.POST, androidInputs, separate = true)
        val noBloom = renderSkia(
            WorldCanvasShaderSources.POST,
            androidInputs,
            separate = true,
            uniforms = numbers + ("u_dynamicBloom" to floatArrayOf(0f)),
        )
        // 5px outside fiery orange core: red & orange halo lift must strongly exceed blue!
        val fireHalo = withBloom[29 * w + 31]
        val fireBase = noBloom[29 * w + 31]
        val dFireR = ((fireHalo ushr 16) and 255) - ((fireBase ushr 16) and 255)
        val dFireB = (fireHalo and 255) - (fireBase and 255)
        assertTrue(
            dFireR >= 6 && dFireR > dFireB + 5,
            "Fiery orange emissive must radiate subtle warm orange-red colored halo, got dR=$dFireR dB=$dFireB",
        )
        // 4px outside cobalt-cyan reactor on a building sprite: blue halo lift must exceed red without blinding glare!
        val blueHalo = withBloom[29 * w + 77]
        val blueBase = noBloom[29 * w + 77]
        val dBlueB = (blueHalo and 255) - (blueBase and 255)
        val dBlueR = ((blueHalo ushr 16) and 255) - ((blueBase ushr 16) and 255)
        assertTrue(
            dBlueB >= 6 && dBlueB > dBlueR + 5,
            "Glowing cyan-blue building core must radiate subtle electric blue halo, got dB=$dBlueB dR=$dBlueR",
        )
    }

    @Test
    fun mobileShadersRenderColoredHalosSafeSmokeAndLinearTerrainCleanly() {
        // 1. POST_MOBILE colored halos + dark smoke safety.
        val pixels = IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            when {
                x in 16..26 && y in 24..34 -> -0x1000000 or (255 shl 16) or (135 shl 8) or 18
                x in 66..73 && y in 25..33 -> -0x1000000 or (48 shl 16) or (175 shl 8) or 255
                x in 37..48 && y in 24..36 -> -0x1000000 or (if ((x + y) % 2 == 0) 1 else 0)
                else -> -0x1000000 or (64 shl 16) or (76 shl 8) or 60
            }
        }
        val postInputs = inputs("post", pixels, android = true)
        val withBloom = renderSkia(WorldCanvasShaderSources.POST_MOBILE, postInputs, separate = true)
        val noBloom = renderSkia(
            WorldCanvasShaderSources.POST_MOBILE,
            postInputs,
            separate = true,
            uniforms = numbers + ("u_dynamicBloom" to floatArrayOf(0f)),
        )
        val fireHalo = withBloom[29 * w + 31]
        val fireBase = noBloom[29 * w + 31]
        val dFireR = ((fireHalo ushr 16) and 255) - ((fireBase ushr 16) and 255)
        val dFireB = (fireHalo and 255) - (fireBase and 255)
        assertTrue(
            dFireR >= 5 && dFireR > dFireB + 4,
            "POST_MOBILE orange emissive must radiate warm halo, got dR=$dFireR dB=$dFireB",
        )
        val blueHalo = withBloom[29 * w + 77]
        val blueBase = noBloom[29 * w + 77]
        val dBlueB = (blueHalo and 255) - (blueBase and 255)
        val dBlueR = ((blueHalo ushr 16) and 255) - ((blueBase ushr 16) and 255)
        assertTrue(
            dBlueB >= 5 && dBlueB > dBlueR + 4,
            "POST_MOBILE cyan-blue core must radiate blue halo, got dB=$dBlueB dR=$dBlueR",
        )
        for (y in 26..34) for (x in 39..45) {
            val c = withBloom[y * w + x]
            val r = (c ushr 16) and 255
            val g = (c ushr 8) and 255
            val b = c and 255
            val chroma = maxOf(r, g, b) - minOf(r, g, b)
            assertTrue(
                chroma <= 6 && maxOf(r, g, b) <= 45,
                "POST_MOBILE dark smoke at ($x,$y) must stay dark & neutral, got rgb=($r,$g,$b)",
            )
        }

        // 2. TERRAIN_MOBILE linear opaque mask + separate lava alpha + transparent early-out.
        val terrainSrc = source(alpha = true)
        val linearMask = IntArray(w * h) { i ->
            val x = i % w
            val water = if (x >= w / 2) 1f else 0f
            val coast = ((x - w / 2) / 12f).coerceIn(-6f, 6f)
            AndroidLightingHelpers.encodeLinearTerrainMaskPixel(water, coast, cliff = x < 24)
        }
        val lavaMask = IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            if (x in 68..78 && y in 36..48) -1 else 0
        }
        val terrainOut = renderSkia(
            WorldCanvasShaderSources.TERRAIN_MOBILE,
            mapOf("u_texture" to terrainSrc, "u_terrainMask" to linearMask, "u_lavaMask" to lavaMask),
            separate = false,
            uniforms = numbers + ("u_maskPixelScale" to floatArrayOf(1f, 1f)),
        )
        // Transparent border pixel stays alpha=0 via early-out.
        assertEquals(0, (terrainOut[0] ushr 24) and 255)
        // Lit interior land & water pixels stay opaque and non-zero.
        val landPx = terrainOut[30 * w + 30]
        val waterPx = terrainOut[30 * w + 60]
        val lavaPx = terrainOut[42 * w + 72]
        assertEquals(255, (landPx ushr 24) and 255)
        assertEquals(255, (waterPx ushr 24) and 255)
        assertTrue(((lavaPx ushr 16) and 255) > ((lavaPx) and 255) + 40, "TERRAIN_MOBILE lava must emit warm red-orange glow")

        // 3. POST_DISPLACEMENT_MOBILE with neutral + heat-shimmer displacement layer.
        val dispLayer = IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            if (x in 20..40 && y in 20..40) (180 shl 24) or (128 shl 16) or (128 shl 8) or 0 else (0 shl 24) or (128 shl 16) or (128 shl 8) or 255
        }
        val dispOut = renderSkia(
            WorldCanvasShaderSources.POST_DISPLACEMENT_MOBILE,
            mapOf(
                "screenBase" to pixels,
                "u_texture" to dispLayer,
                "u_sceneMaterials" to postInputs.getValue("u_sceneMaterials"),
                "u_spriteCoverage" to postInputs.getValue("u_spriteCoverage"),
            ),
            separate = true,
        )
        assertEquals(255, (dispOut[30 * w + 30] ushr 24) and 255)

        // 4. Off-map border pixels MUST stay pure black in POST_MOBILE even under GoldenHour+Snow
        //    and transparent in TERRAIN_MOBILE so the area outside the map never turns blue.
        val blackBorderPixels = IntArray(w * h) { i ->
            val x = i % w
            if (x < 12) -0x1000000 else (-0x1000000 or (64 shl 16) or (76 shl 8) or 60)
        }
        val borderOut = renderSkia(
            WorldCanvasShaderSources.POST_MOBILE,
            inputs("post", blackBorderPixels, android = true),
            separate = true,
            uniforms = numbers + mapOf(
                "u_cameraWorldOrigin" to floatArrayOf(-12f, 0f),
                "u_mapWorldSize" to floatArrayOf(84f, h.toFloat()),
                "u_atmosphereMood" to floatArrayOf(1f), // GoldenHour
                "u_weatherMode" to floatArrayOf(3f),    // Snow
            ),
        )
        val offMapPx = borderOut[30 * w + 4]
        assertEquals(-0x1000000, offMapPx, "Off-map void must remain pure black, got 0x${Integer.toHexString(offMapPx)}")
    }

    @Test
    fun darkSmokePixelsNextToBrightFireNeverAmplifyIntoRainbowHues() {
        val pixels = IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            // Bright fire cluster right next to near-black smoke pixels with 1-LSB channel residuals.
            if (x in 24..36 && y in 24..36) {
                -0x1000000 or (255 shl 16) or (240 shl 8) or 190
            } else if (x in 37..48 && y in 24..36) {
                when ((x + y) % 4) {
                    0 -> -0x1000000 or (1 shl 16)
                    1 -> -0x1000000 or (1 shl 8)
                    2 -> -0x1000000 or 1
                    else -> -0x1000000
                }
            } else {
                -0x1000000 or (50 shl 16) or (65 shl 8) or 45
            }
        }
        val androidInputs = inputs("post", pixels, android = true)
        val out = renderSkia(WorldCanvasShaderSources.POST, androidInputs, separate = true)
        for (y in 26..34) for (x in 38..44) {
            val c = out[y * w + x]
            val r = (c ushr 16) and 255
            val g = (c ushr 8) and 255
            val b = c and 255
            val chroma = maxOf(r, g, b) - minOf(r, g, b)
            assertTrue(
                chroma <= 6 && maxOf(r, g, b) <= 45,
                "Near-black smoke pixel at ($x,$y) must stay dark & neutral near bright fire, got rgb=($r,$g,$b)",
            )
        }
    }

    @Test
    fun dynamicCombatLightsMoodAndWeatherMatchAcrossGlAndSksl() {
        val native = Path.of("D:/steam/steamapps/common/Rusted Warfare")
        Assume.assumeTrue("LWJGL native library is required", java.nio.file.Files.exists(native.resolve("lwjgl64.dll")))
        System.setProperty("org.lwjgl.librarypath", native.toString())
        val context = Pbuffer(w, h, PixelFormat().withAlphaBits(8), null, null, ContextAttribs(3, 0))
        try {
            context.makeCurrent()
            val pixels = source(alpha = false)
            val desktop = inputs("post", pixels, android = false)
            val android = inputs("post", pixels, android = true)
            val dynamicUniforms = numbers + mapOf(
                "u_atmosphereMood" to floatArrayOf(3f),
                "u_weatherMode" to floatArrayOf(2f),
                "u_dynLightCount" to floatArrayOf(2f),
                "u_dynLightPos0" to floatArrayOf(0.35f, 0.50f, 36f, 1.0f),
                "u_dynLightCol0" to floatArrayOf(1.0f, 0.48f, 0.12f, 0f),
                "u_dynLightPos1" to floatArrayOf(0.70f, 0.50f, 32f, 0.85f),
                "u_dynLightCol1" to floatArrayOf(0.35f, 0.80f, 1.0f, 0.2f),
            )
            val gl = renderGl(WorldPostShaderSources.FRAGMENT_SHADER, desktop, dynamicUniforms)
            val sk = renderSkia(WorldCanvasShaderSources.POST, android, separate = true, uniforms = dynamicUniforms)
            val darkNight = renderSkia(
                WorldCanvasShaderSources.POST,
                android,
                separate = true,
                uniforms = dynamicUniforms + ("u_dynLightCount" to floatArrayOf(0f)),
            )
            var error = 0L
            var samples = 0
            var maximum = 0
            var litPixels = 0
            for (y in 4 until h - 4) for (x in 4 until w - 4) {
                val i = y * w + x
                val litR = (sk[i] ushr 16) and 255
                val darkR = (darkNight[i] ushr 16) and 255
                if (litR > darkR + 8) litPixels++
                for (shift in intArrayOf(0, 8, 16)) {
                    val d = abs((gl[i] ushr shift and 255) - (sk[i] ushr shift and 255))
                    error += d; samples++; maximum = maxOf(maximum, d)
                }
            }
            val average = error.toDouble() / samples
            assertTrue(litPixels > 120, "Dynamic combat lights must visibly illuminate night battlefield; lit=$litPixels")
            assertTrue(average < 3.0 && maximum < 40, "Dynamic post differs between GL/SkSL: avg=$average max=$maximum")
        } finally {
            context.destroy()
        }
    }

    @Test
    fun allNativeReplacementShadersMatchAcrossGlAndSksl() {
        val native = Path.of("D:/steam/steamapps/common/Rusted Warfare")
        Assume.assumeTrue("LWJGL native library is required", java.nio.file.Files.exists(native.resolve("lwjgl64.dll")))
        System.setProperty("org.lwjgl.librarypath", native.toString())
        val context = Pbuffer(w, h, PixelFormat().withAlphaBits(8), null, null, ContextAttribs(3, 0))
        try {
            context.makeCurrent()
            val pixels = IntArray(w * h) { i ->
                val x = i % w
                val y = i / w
                if (x in 16..48 && y in 12..44) {
                    // Pure-green team-mask region (R == B, G > R).
                    -0x1000000 or (60 shl 16) or (210 shl 8) or 60
                } else {
                    -0x1000000 or ((50 + x * 2) shl 16) or ((70 + y * 2) shl 8) or (90 + (x + y) % 40)
                }
            }
            val stages = listOf(
                Triple("native-plain", NativeReplacementShaderSources.PLAIN_FRAGMENT_SHADER, WorldCanvasShaderSources.NATIVE_PLAIN),
                Triple("native-error", NativeReplacementShaderSources.ERROR_FRAGMENT_SHADER, WorldCanvasShaderSources.NATIVE_ERROR),
                Triple("native-post-base", NativeReplacementShaderSources.POST_BASE_FRAGMENT_SHADER, WorldCanvasShaderSources.NATIVE_POST_BASE),
                Triple("native-pure-green", NativeReplacementShaderSources.PURE_GREEN_TEAM_COLOR_FRAGMENT_SHADER, WorldCanvasShaderSources.NATIVE_PURE_GREEN_TEAM_COLOR),
                Triple("native-hue-shift", NativeReplacementShaderSources.HUE_SHIFT_TEAM_COLOR_FRAGMENT_SHADER, WorldCanvasShaderSources.NATIVE_HUE_SHIFT_TEAM_COLOR),
                Triple("native-hue-add", NativeReplacementShaderSources.HUE_ADD_TEAM_COLOR_FRAGMENT_SHADER, WorldCanvasShaderSources.NATIVE_HUE_ADD_TEAM_COLOR),
            )
            for ((stage, glsl, sksl) in stages) {
                val inputMap = mapOf("u_texture" to pixels)
                val gl = renderGl(glsl, inputMap)
                val sk = renderSkia(sksl, inputMap, separate = false)
                var err = 0L
                var maxErr = 0
                for (i in pixels.indices) for (shift in intArrayOf(0, 8, 16, 24)) {
                    val d = abs((gl[i] ushr shift and 255) - (sk[i] ushr shift and 255))
                    err += d; maxErr = maxOf(maxErr, d)
                }
                val avg = err.toDouble() / (pixels.size * 4)
                assertTrue(avg < 1.5 && maxErr <= 4, "$stage differs between GL and SkSL: avg=$avg max=$maxErr")
            }
            // Verify pure-green team color actually recolored the green mask toward blue teamColor.
            val recolored = renderSkia(WorldCanvasShaderSources.NATIVE_PURE_GREEN_TEAM_COLOR, mapOf("u_texture" to pixels), separate = false)
            val maskPixel = recolored[28 * w + 32]
            val r = (maskPixel ushr 16) and 255
            val g = (maskPixel ushr 8) and 255
            val b = maskPixel and 255
            assertTrue(b > g && b > r + 40, "Pure-green team shader must shift green mask to blue teamColor, got ($r,$g,$b)")
        } finally {
            context.destroy()
        }
    }

    @Test
    fun terrainWaterShadowsSpritesAndFullScenePostMatchAcrossDialects() {
        val native = Path.of("D:/steam/steamapps/common/Rusted Warfare")
        Assume.assumeTrue("LWJGL native library is required", java.nio.file.Files.exists(native.resolve("lwjgl64.dll")))
        System.setProperty("org.lwjgl.librarypath", native.toString())
        val context = Pbuffer(w, h, PixelFormat().withAlphaBits(8), null, null, ContextAttribs(3, 0))
        try {
            context.makeCurrent()
            val stages = listOf(
                Triple("terrain", WorldTerrainShaderSources.FRAGMENT_SHADER, WorldCanvasShaderSources.TERRAIN),
                Triple("post", WorldPostShaderSources.FRAGMENT_SHADER, WorldCanvasShaderSources.POST),
                Triple("shadow", WorldShadowShaderSources.FRAGMENT_SHADER, WorldCanvasShaderSources.SHADOW),
                Triple("unit-mask", WorldUnitShaderSources.FRAGMENT_SHADER, WorldCanvasShaderSources.UNIT_MASK),
                Triple(
                    "background",
                    WorldUnitShaderSources.BACKGROUND_FRAGMENT_SHADER,
                    WorldCanvasShaderSources.BACKGROUND
                )
            )
            val measurements = ArrayList<String>()
            for ((stage, glsl, sksl) in stages) {
                val pixels = source(stage == "shadow" || stage == "unit-mask")
                val desktop = inputs(stage, pixels, false)
                val android = inputs(stage, pixels, true)
                val gl = renderGl(glsl, desktop)
                val sk = renderSkia(sksl, android, stage == "post")
                var error = 0L;
                var samples = 0;
                var maximum = 0
                for (y in 4 until h - 4) for (x in 4 until w - 4) {
                    val i = y * w + x
                    for (shift in intArrayOf(0, 8, 16, 24)) {
                        if (shift != 24 && ((gl[i] ushr 24) < 16 || (sk[i] ushr 24) < 16)) continue
                        val d = abs((gl[i] ushr shift and 255) - (sk[i] ushr shift and 255))
                        error += d; samples++; maximum = maxOf(maximum, d)
                    }
                }
                val average = error.toDouble() / samples
                measurements.add("\"$stage\":{\"meanChannelError\":$average,\"maxChannelError\":$maximum}")
                assertTrue(average < 3.0 && maximum < 40, "$stage differs: average=$average max=$maximum")
                if (stage == "post") {
                    val i = 30 * w + 68
                    // Sprite over water must stay free of water reflection distortion while keeping
                    // close color fidelity under adaptive sunlit vibrance.
                    for (shift in intArrayOf(0, 8, 16)) assertTrue(
                        abs((sk[i] ushr shift and 255) - (pixels[i] ushr shift and 255)) <= 14,
                        "sprite over water must stay close to its original color without water bleed"
                    )
                }
            }
            val directory = Path.of("build/ui-regression")
            java.nio.file.Files.createDirectories(directory)
            java.nio.file.Files.writeString(
                directory.resolve("world-shader-parity.json"),
                measurements.joinToString(",\n", "{\n", "\n}")
            )
        } finally {
            context.destroy()
        }
    }

    private fun inputs(stage: String, pixels: IntArray, android: Boolean): Map<String, IntArray> {
        val material = IntArray(w * h) { i ->
            val x = i % w;
            val y = i / w;
            val water = if (x >= w / 2) 1f else 0f
            val coast = ((x - w / 2) / 12f).coerceIn(-6f, 6f)
            if (stage == "post") {
                val unit = !android && coverage(x, y)
                val r = if (unit) 0 else if (water > 0) 255 else 0
                val g = if (unit) 128 else ((coast / 12f + 0.5f) * 255).toInt()
                -0x1000000 or (r shl 16) or (g shl 8) or if (unit) 255 else 0
            } else {
                val cliff = x < 12;
                val lava = if (x > 76 && y > 46) 1f else 0f
                if (android) worldSceneMaterialPixel(water, coast, lava, cliff)
                else terrainMaterialMaskPixel(water, coast, lava, cliff)
            }
        }
        val result = linkedMapOf("u_texture" to if (stage == "background") material else pixels)
        if (stage == "terrain") result["u_terrainMask"] = material
        if (stage == "post") {
            result["u_sceneMaterials"] = material
            result["u_spriteCoverage"] = IntArray(w * h) { i -> if (coverage(i % w, i / w)) -1 else 0 }
        }
        return result
    }

    private fun renderSkia(
        source: String,
        inputs: Map<String, IntArray>,
        separate: Boolean,
        uniforms: Map<String, FloatArray> = numbers,
    ): IntArray {
        RuntimeEffect.makeForShader(source).use { effect ->
            RuntimeShaderBuilder(effect).use { builder ->
                val images = inputs.mapValues { skiaImageFromArgb(it.value, w, h) }
                val children = images.mapValues {
                    it.value.makeShader(
                        FilterTileMode.CLAMP,
                        FilterTileMode.CLAMP,
                        SamplingMode.DEFAULT
                    )
                }
                try {
                    children.forEach { (name, child) ->
                        builder.child(name, child)
                        if (source.contains("uniform float2 rwppSize_$name;")) {
                            builder.uniform("rwppSize_$name", w.toFloat(), h.toFloat())
                        }
                    }
                    if (source.contains("uniform float2 rwppWorldOrigin;")) {
                        builder.uniform("rwppWorldOrigin", 0f, 0f)
                    }
                    if (source.contains("uniform float2 rwppWorldPerPixel;")) {
                        builder.uniform("rwppWorldPerPixel", 1f, 1f)
                    }
                    for ((name, values) in uniforms) if (Regex("uniform\\s+float[234]?\\s+$name\\s*;").containsMatchIn(
                            source
                        )
                    ) builder.uniform(name, values)
                    if (source.contains("uniform float u_separateSpriteCoverage;")) builder.uniform(
                        "u_separateSpriteCoverage",
                        if (separate) 1f else 0f
                    )
                    builder.makeShader().use { shader ->
                        Surface.makeRasterN32Premul(w, h).use { surface ->
                            Paint().use { paint ->
                                paint.shader = shader; surface.canvas.drawRect(
                                Rect.makeWH(w.toFloat(), h.toFloat()),
                                paint
                            )
                            }
                            surface.makeImageSnapshot().use { image ->
                                Bitmap.makeFromImage(image).use { bitmap ->
                                    return IntArray(w * h) { i -> bitmap.getColor(i % w, i / w) }
                                }
                            }
                        }
                    }
                } finally {
                    children.values.forEach { it.close() }; images.values.forEach { it.close() }
                }
            }
        }
    }

    private fun compile(type: Int, text: String): Int {
        val shader = GL20.glCreateShader(type); GL20.glShaderSource(shader, text); GL20.glCompileShader(shader)
        assertEquals(
            GL11.GL_TRUE,
            GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS),
            GL20.glGetShaderInfoLog(shader, 8192)
        )
        return shader
    }

    private fun renderGl(
        source: String,
        inputs: Map<String, IntArray>,
        uniforms: Map<String, FloatArray> = numbers,
    ): IntArray {
        val vertex = compile(
            GL20.GL_VERTEX_SHADER, """
            #version 130
            varying vec4 v_color;varying vec2 v_texCoords;varying vec2 v_worldPosition;
            void main() { gl_Position=gl_ProjectionMatrix*gl_ModelViewMatrix*gl_Vertex;
              v_color=vec4(1.0);v_texCoords=gl_MultiTexCoord0.xy;v_worldPosition=v_texCoords*vec2(96.0,64.0); }
        """.trimIndent()
        )
        val fragment = compile(GL20.GL_FRAGMENT_SHADER, source)
        val program = GL20.glCreateProgram(); GL20.glAttachShader(program, vertex); GL20.glAttachShader(
            program,
            fragment
        ); GL20.glLinkProgram(program)
        assertEquals(
            GL11.GL_TRUE,
            GL20.glGetProgrami(program, GL20.GL_LINK_STATUS),
            GL20.glGetProgramInfoLog(program, 8192)
        )
        val textures = ArrayList<Int>()
        try {
            GL11.glViewport(0, 0, w, h); GL11.glDisable(GL11.GL_BLEND); GL11.glDisable(GL11.GL_DEPTH_TEST)
            GL11.glMatrixMode(GL11.GL_PROJECTION); GL11.glLoadIdentity(); GL11.glOrtho(
                0.0,
                w.toDouble(),
                h.toDouble(),
                0.0,
                -1.0,
                1.0
            )
            GL11.glMatrixMode(GL11.GL_MODELVIEW); GL11.glLoadIdentity(); GL20.glUseProgram(program)
            inputs.entries.forEachIndexed { unit, (name, pixels) ->
                val texture =
                    GL11.glGenTextures(); textures.add(texture); GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit); GL11.glBindTexture(
                GL11.GL_TEXTURE_2D,
                texture
            )
                GL11.glTexParameteri(
                    GL11.GL_TEXTURE_2D,
                    GL11.GL_TEXTURE_MIN_FILTER,
                    GL11.GL_NEAREST
                ); GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST)
                GL11.glTexParameteri(
                    GL11.GL_TEXTURE_2D,
                    GL11.GL_TEXTURE_WRAP_S,
                    GL12.GL_CLAMP_TO_EDGE
                ); GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE)
                val bytes = BufferUtils.createByteBuffer(w * h * 4)
                for (pixel in pixels) bytes.put((pixel ushr 16).toByte()).put((pixel ushr 8).toByte())
                    .put(pixel.toByte()).put((pixel ushr 24).toByte())
                bytes.flip(); GL11.glTexImage2D(
                GL11.GL_TEXTURE_2D,
                0,
                GL11.GL_RGBA8,
                w,
                h,
                0,
                GL11.GL_RGBA,
                GL11.GL_UNSIGNED_BYTE,
                bytes
            )
                GL20.glUniform1i(GL20.glGetUniformLocation(program, name), unit)
            }
            for ((name, values) in uniforms) {
                val location = GL20.glGetUniformLocation(program, name)
                when (values.size) {
                    1 -> GL20.glUniform1f(location, values[0]); 2 -> GL20.glUniform2f(
                    location,
                    values[0],
                    values[1]
                ); 4 -> GL20.glUniform4f(location, values[0], values[1], values[2], values[3])
                }
            }
            GL20.glUniform1f(GL20.glGetUniformLocation(program, "u_separateSpriteCoverage"), 0f)
            GL11.glBegin(GL11.GL_QUADS)
            GL11.glTexCoord2f(0f, 0f); GL11.glVertex2f(0f, 0f); GL11.glTexCoord2f(1f, 0f); GL11.glVertex2f(
                w.toFloat(),
                0f
            )
            GL11.glTexCoord2f(1f, 1f); GL11.glVertex2f(w.toFloat(), h.toFloat()); GL11.glTexCoord2f(
                0f,
                1f
            ); GL11.glVertex2f(0f, h.toFloat()); GL11.glEnd()
            val bytes = BufferUtils.createByteBuffer(w * h * 4); GL11.glReadPixels(
                0,
                0,
                w,
                h,
                GL11.GL_RGBA,
                GL11.GL_UNSIGNED_BYTE,
                bytes
            )
            return IntArray(w * h) { i ->
                val p = ((h - 1 - i / w) * w + i % w) * 4
                ((bytes.get(p + 3).toInt() and 255) shl 24) or ((bytes.get(p)
                    .toInt() and 255) shl 16) or ((bytes.get(p + 1).toInt() and 255) shl 8) or (bytes.get(p + 2)
                    .toInt() and 255)
            }
        } finally {
            GL20.glUseProgram(0); textures.forEach(GL11::glDeleteTextures); GL20.glDeleteProgram(program); GL20.glDeleteShader(
                vertex
            ); GL20.glDeleteShader(fragment)
        }
    }
}
