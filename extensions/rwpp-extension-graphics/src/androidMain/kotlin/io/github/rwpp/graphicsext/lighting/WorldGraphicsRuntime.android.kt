/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphicsext.lighting

import android.graphics.*
import android.os.Build
import androidx.annotation.RequiresApi
import com.corrodinggames.rts.game.map.Map as NativeMap
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.render.BitmapOrTexture
import com.corrodinggames.rts.gameFramework.render.CanvasDirect
import com.corrodinggames.rts.gameFramework.render.GraphicsEngine
import io.github.rwpp.api.extension.ConnectedWorldSlice
import io.github.rwpp.api.extension.WorldGraphicsBridge
import io.github.rwpp.graphicsext.textures.WorldHdTextures
import kotlin.math.ceil
import kotlin.math.floor

internal actual fun configureSmoothVfxAtlasTexture(graphics: GraphicsEngine, texture: BitmapOrTexture) = Unit

internal actual fun enableCrispMipmapsForTexture(
    graphics: GraphicsEngine?,
    texture: BitmapOrTexture?,
    maxMipLevel: Int,
    preserveSilhouette: Boolean,
) = Unit

internal actual fun canShareVfxAtlasGraphics(cached: GraphicsEngine?, current: GraphicsEngine): Boolean =
    cached === current

internal actual fun applyParticleTintPaint(
    paint: Paint,
    argb: Int,
    untinted: Boolean,
    androidFilterLookup: (Int) -> ColorFilter?,
) {
    val filter = if (untinted) null else androidFilterLookup(argb)
    if (paint.colorFilter !== filter) paint.setColorFilter(filter)
    val alphaColor = (argb and -0x1000000) or 0x00FFFFFF
    if (paint.color != alphaColor) paint.setColor(alphaColor)
}

internal actual fun loadHdTextureFromResource(graphics: GraphicsEngine?, resourcePath: String): BitmapOrTexture? {
    val classLoader = WorldHdTextures::class.java.classLoader ?: return null
    val isSprite = resourcePath.startsWith("rwpp/hd_sprites/")
    var sampleSize = 1
    if (isSprite) {
        // Inspect dimensions first without allocating pixel memory. On Android, downsampling 4x/5x
        // HD sprites (>= 128px) to crisp 2x HD cuts HD sprite RAM by 75% while WorldHdTextures
        // computes entry.scaleX/scaleY dynamically from the decoded dimensions.
        classLoader.getResourceAsStream(resourcePath)?.use { probe ->
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeStream(probe, null, bounds)
            if (bounds.outWidth >= 128 && bounds.outHeight >= 128) {
                sampleSize = 2
            }
        }
    }
    val stream = classLoader.getResourceAsStream(resourcePath) ?: return null
    return stream.use { input ->
        val options = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inScaled = false
            inSampleSize = sampleSize
        }
        val decoded = try {
            BitmapFactory.decodeStream(input, null, options)
        } catch (_: OutOfMemoryError) {
            null
        } ?: return null
        BitmapOrTexture().apply {
            setBitmap(decoded)
            setName(resourcePath)
            // Keep Android HD textures evictable on memory trim rather than pinning permanently.
            setKeepInGpuMemory(false)
        }
    }
}

internal actual fun trimWorldGraphicsBackendMemory(aggressive: Boolean) {
    WorldCombatParticles.clear()
    if (Build.VERSION.SDK_INT >= 33) {
        AndroidTerrainPost.trimMemory(aggressive)
    }
}

internal actual fun drawNativeWorldBackend(
    engine: GameEngine,
    canvas: Any?,
    frameDelta: Float,
    invokeNative: () -> Unit,
) {
    if (Build.VERSION.SDK_INT >= 33) AndroidTerrainPost.drawWorld(engine, frameDelta, invokeNative)
    else invokeNative()
}

internal actual fun drawNativeMapBackend(
    map: NativeMap,
    frameDelta: Float,
    invokeNative: () -> Unit,
) {
    if (Build.VERSION.SDK_INT >= 33) {
        AndroidTerrainPost.drawMap(map, frameDelta, invokeNative)
    } else {
        invokeNative()
        GameEngine.getInstance()?.let { WorldCombatParticles.drawGroundDecals(it, frameDelta) }
    }
}

internal actual fun replacesNativeProjectedShadowBackend(unit: OrderableUnit): Boolean =
    Build.VERSION.SDK_INT >= 33 && AndroidTerrainPost.replaces(unit)

/** Resource adapters only: all five programs and sprite/material geometry come from commonMain. */
@RequiresApi(33)
private object AndroidTerrainPost {
    private class Layer {
        val world = RenderNode("RWPP complete world lighting")
        val terrain = RenderNode("RWPP terrain materials")
        val grid = WorldSceneMaterialGrid()
        var maskBitmap: Bitmap? = null
        var maskShader: BitmapShader? = null
        var maskVersion = -1L
        var maskUpdate = 0L
        var hasLava = false
        val spriteSignature = WorldUnitMaterialFrameSignature()
        var spriteBitmap: Bitmap? = null
        var spriteShader: BitmapShader? = null
        var spriteCameraX = 0f
        var spriteCameraY = 0f
        var map: NativeMap? = null
    }

    private val layers = ArrayList<Layer>()
    private val layerBounds = RectF()
    private val worldMatrix = Matrix()
    private val surfaceOrigin = FloatArray(2)
    private var layerWorldX = 0f
    private var layerWorldY = 0f
    private var active: Layer? = null
    private var output: Canvas? = null
    private var shader: RuntimeShader? = null
    private var post: RuntimeShader? = null
    private var postDisplacement: RuntimeShader? = null
    private var background: RuntimeShader? = null
    private var displacementBitmap: Bitmap? = null
    private var displacementShader: BitmapShader? = null
    private val displacementMatrix = Matrix()

    private class MaskSprite {
        lateinit var bitmap: Bitmap
        val source = Rect()
        val bounds = RectF()
        var angle = 0f
        var x = 0f
        var y = 0f
        var scale = 1f
    }

    private val sprites = ArrayList<MaskSprite>()
    private val spriteMatrix = Matrix()
    private val spriteBounds = RectF()
    private val spriteCrop = RectF()
    private val signature = WorldUnitMaterialFrameSignature()
    private val matrixValues = FloatArray(9)
    private val coverage = ProjectedShadowCoverage<OrderableUnit>()
    private var failedWidth = -1
    private var failedHeight = -1
    private var time = 0f
    private val spritePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val shadows = object : LinkedHashMap<String, Pair<RuntimeShader, Bitmap>>(48, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<RuntimeShader, Bitmap>>?) =
            size > 96
    }
    private val solids = object : LinkedHashMap<String, Bitmap>(24, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>?) = size > 48
    }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { alpha = WORLD_PROJECTED_SHADOW_ALPHA }
    private val target = RectF()
    private val source = Rect()
    private val dynamicLights = WorldDynamicLightSet()
    private val dynLightPosNames = Array(WORLD_MAX_DYNAMIC_LIGHTS) { "u_dynLightPos$it" }
    private val dynLightColNames = Array(WORLD_MAX_DYNAMIC_LIGHTS) { "u_dynLightCol$it" }

    fun replaces(unit: OrderableUnit) = coverage.shouldReplace(unit, active != null)

    private fun sizes(program: RuntimeShader, name: String, w: Int, h: Int) =
        program.setFloatUniform("rwppSize_$name", w.toFloat(), h.toFloat())

    private fun world(program: RuntimeShader, engine: GameEngine) {
        val scale = (engine.zoomScale * engine.renderScale).coerceAtLeast(0.001f)
        program.setFloatUniform("rwppWorldOrigin", layerWorldX, layerWorldY)
        program.setFloatUniform("rwppWorldPerPixel", 1f / scale, 1f / scale)
    }

    private fun nearest(bitmap: Bitmap) = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
        filterMode = BitmapShader.FILTER_MODE_NEAREST
    }

    private fun updateMask(layer: Layer, engine: GameEngine, map: NativeMap): Boolean {
        val grid = layer.grid
        val now = System.nanoTime()
        if (layer.map !== map || layer.maskShader == null || !grid.coversView(engine, map) || now - layer.maskUpdate > 250_000_000L) {
            if (!grid.update(engine, map)) return false
            layer.map = map; layer.maskUpdate = now
        }
        if (layer.maskVersion != grid.version) {
            var foundLava = false
            val px = grid.pixels
            for (i in 0 until grid.width * grid.height) {
                if ((px[i] and 0x3F) > 0) {
                    foundLava = true
                    break
                }
            }
            layer.hasLava = foundLava
            val maskBmp = layer.maskBitmap?.takeIf {
                !it.isRecycled && it.isMutable && it.width == grid.width && it.height == grid.height
            } ?: Bitmap.createBitmap(grid.width, grid.height, Bitmap.Config.ARGB_8888).also {
                layer.maskBitmap = it
            }
            maskBmp.setPixels(px, 0, grid.width, 0, 0, grid.width, grid.height)
            layer.maskShader = nearest(maskBmp)
            layer.maskVersion = grid.version
        }
        return true
    }

    private fun positionWorldLayer(node: RenderNode, canvas: Canvas, slice: ConnectedWorldSlice?): Boolean {
        worldMatrix.set(canvas.matrix)
        if (slice == null) {
            node.setPosition(0, 0, canvas.width, canvas.height)
            return true
        }
        layerBounds.set(0f, 0f, slice.width, slice.height)
        worldMatrix.mapRect(layerBounds)
        val left = floor(layerBounds.left).toInt().coerceIn(0, canvas.width)
        val top = floor(layerBounds.top).toInt().coerceIn(0, canvas.height)
        val right = ceil(layerBounds.right).toInt().coerceIn(left, canvas.width)
        val bottom = ceil(layerBounds.bottom).toInt().coerceIn(top, canvas.height)
        if (left == right || top == bottom) return false
        node.setPosition(left, top, right, bottom)
        worldMatrix.postTranslate(-left.toFloat(), -top.toFloat())
        return true
    }

    fun drawWorld(engine: GameEngine, delta: Float, invokeNative: () -> Unit) {
        val wrapper = engine.graphics.currentCanvas as? CanvasDirect
        val canvas = wrapper?.canvas
        coverage.beginDrawGame()
        if (!WorldGraphicsEnhancements.isEnhancedWorldRenderingEnabled()) {
            release(); invokeNative(); return
        }
        if (canvas == null || !canvas.isHardwareAccelerated || canvas.width <= 0 || canvas.height <= 0 ||
            (failedWidth == canvas.width && failedHeight == canvas.height)
        ) {
            invokeNative(); return
        }
        if (canvas.width > canvas.maximumBitmapWidth || canvas.height > canvas.maximumBitmapHeight) {
            fail(canvas, "world target exceeds Canvas limits")
            invokeNative(); return
        }
        val map = engine.map ?: run { invokeNative(); return }
        val slice = WorldGraphicsBridge.host?.currentConnectedMapSlice()
        val index = slice?.index ?: 0
        val layer = attempt(canvas, "prepare world layers") {
            layers.getOrNull(index) ?: Layer().also(layers::add)
        } ?: run { invokeNative(); return }
        val frame = layer.world
        if (!positionWorldLayer(frame, canvas, slice)) return
        val scale = (engine.zoomScale * engine.renderScale).coerceAtLeast(0.001f)
        surfaceOrigin.fill(0f)
        if (slice != null) worldMatrix.mapPoints(surfaceOrigin)
        layerWorldX = engine.cameraRenderX - surfaceOrigin[0] / scale
        layerWorldY = engine.cameraRenderY - surfaceOrigin[1] / scale
        val recording = attempt(canvas, "prepare world recording") {
            if (!updateMask(layer, engine, map)) return@attempt null
            shader = shader ?: RuntimeShader(WorldCanvasShaderSources.TERRAIN)
            post = post ?: RuntimeShader(WorldCanvasShaderSources.POST)
            background = background ?: RuntimeShader(WorldCanvasShaderSources.BACKGROUND)
            frame.beginRecording()
        } ?: run { invokeNative(); return }
        time = advanceWorldLightingTime(time, delta)
        active = layer
        output = canvas
        val complete = try {
            record(frame, canvas, wrapper, recording, worldMatrix) { invokeNative() }
        } finally {
            output = null
            active = null
            coverage.endDrawGame()
        }
        if (!complete) {
            invokeNative(); return
        }
        val effect = if (failedWidth == canvas.width && failedHeight == canvas.height) null else {
            attempt(canvas, "bind world lighting") {
                updateSprites(layer, engine, frame.width, frame.height, worldMatrix)
                val dispShader = renderDisplacementLayer(engine, wrapper, delta, frame.width, frame.height, worldMatrix)
                if (dispShader != null) {
                    val dispProgram = postDisplacement ?: RuntimeShader(WorldCanvasShaderSources.POST_DISPLACEMENT)
                        .also { postDisplacement = it }
                    bindPostProgram(dispProgram, layer, engine, map, frame.width, frame.height, "screenBase")
                    sizes(dispProgram, "u_texture", frame.width, frame.height)
                    dispProgram.setInputShader("u_texture", dispShader)
                    dispProgram.setFloatUniform("screenBaseSize", frame.width.toFloat(), frame.height.toFloat())
                    dispProgram.setFloatUniform("u_resolution", frame.width.toFloat(), frame.height.toFloat())
                    dispProgram.setFloatUniform("u_offsetBy", 0.2f * engine.zoomScale)
                    dispProgram.setFloatUniform("u_uiScaling", 1f)
                    RenderEffect.createRuntimeShaderEffect(dispProgram, "screenBase")
                } else {
                    bindPostProgram(post!!, layer, engine, map, frame.width, frame.height, "u_texture")
                    RenderEffect.createRuntimeShaderEffect(post!!, "u_texture")
                }
            }
        }
        if (!present(frame, canvas, effect)) {
            invokeNative()
        }
    }

    fun drawMap(map: NativeMap, delta: Float, invokeNative: () -> Unit) {
        val engine = GameEngine.getInstance()
        val wrapper = engine.graphics.currentCanvas as? CanvasDirect
        val canvas = wrapper?.canvas
        val layer = active
        if (layer == null || canvas == null) {
            invokeNative(); return
        }
        val worldOutput = checkNotNull(output)
        val effect = attempt(worldOutput, "bind terrain materials") { terrainEffect(layer, engine, map, canvas) }
        val terrain = layer.terrain
        val recording = if (effect == null) null else attempt(worldOutput, "begin terrain recording") {
            terrain.setPosition(0, 0, canvas.width, canvas.height)
            terrain.beginRecording()
        }
        if (recording == null || !record(terrain, worldOutput, wrapper, recording, canvas.matrix) { invokeNative() } ||
            !present(terrain, canvas, effect, worldOutput)
        ) {
            invokeNative()
        }
        if (failedWidth != worldOutput.width || failedHeight != worldOutput.height) {
            attempt(worldOutput, "draw combat ground decals") { WorldCombatParticles.drawGroundDecals(engine, delta) }
            attempt(worldOutput, "draw projected shadows") { drawShadows(engine, canvas) }
        }
    }

    private fun terrainEffect(layer: Layer, engine: GameEngine, map: NativeMap, canvas: Canvas): RenderEffect {
        val grid = layer.grid
        val program = shader!!
        world(program, engine); sizes(program, "u_texture", canvas.width, canvas.height)
        sizes(program, "u_terrainMask", grid.width, grid.height)
        program.setInputBuffer("u_terrainMask", layer.maskShader!!)
        program.setFloatUniform(
            "u_maskWorldOrigin",
            grid.originX * map.tileWidth.toFloat(),
            grid.originY * map.tileHeight.toFloat(),
        )
        program.setFloatUniform(
            "u_maskWorldScale",
            grid.resolution.toFloat() / (grid.width * map.tileWidth),
            grid.resolution.toFloat() / (grid.height * map.tileHeight),
        )
        program.setFloatUniform("u_maskExtent", 1f, 1f)
        program.setFloatUniform("u_maskTexel", 1f / grid.width, 1f / grid.height)
        program.setFloatUniform("u_sourceTexel", 1f / canvas.width, 1f / canvas.height)
        program.setFloatUniform("u_sourceExtent", 1f, 1f)
        program.setFloatUniform("u_cacheScale", engine.zoomScale * engine.renderScale)
        program.setFloatUniform("u_time", time)
        program.setFloatUniform("u_lightStrength", WorldGraphicsEnhancements.worldLightingStrength())
        program.setFloatUniform("u_waveStrength", WorldGraphicsEnhancements.waterWaveStrength())
        program.setFloatUniform("u_wetStrength", WorldGraphicsEnhancements.wetGroundStrength())
        program.setFloatUniform(
            "u_terrainHighlights",
            if (WorldGraphicsEnhancements.surfaceHighlightsEnabled()) 1f else 0f,
        )
        program.setFloatUniform("u_skipLavaSpill", if (layer.hasLava) 0f else 1f)
        return RenderEffect.createRuntimeShaderEffect(program, "u_texture")
    }

    private inline fun record(
        node: RenderNode,
        output: Canvas,
        wrapper: CanvasDirect,
        recording: RecordingCanvas,
        matrix: Matrix,
        draw: () -> Unit,
    ): Boolean {
        val previous = wrapper.canvas
        var ended = false
        try {
            if (attempt(output, "configure recording") { recording.setMatrix(matrix); true } != true) return false
            wrapper.canvas = recording
            draw()
        } finally {
            wrapper.canvas = previous
            ended = attempt(output, "finish recording") { node.endRecording(); node.hasDisplayList() } == true
        }
        return ended
    }

    private fun present(node: RenderNode, canvas: Canvas, effect: RenderEffect?, output: Canvas = canvas): Boolean {
        fun draw(applied: RenderEffect?): Boolean = attempt(output, "present world layer") {
            node.setRenderEffect(applied)
            val saved = canvas.save()
            try {
                canvas.setMatrix(null)
                canvas.drawRenderNode(node)
            } finally {
                canvas.restoreToCount(saved)
            }
            true
        } == true
        return draw(effect) || (effect != null && draw(null))
    }

    private inline fun <T> attempt(canvas: Canvas, stage: String, block: () -> T): T? {
        return try {
            block()
        } catch (failure: Exception) {
            fail(canvas, stage, failure)
            null
        } catch (failure: OutOfMemoryError) {
            fail(canvas, stage, failure)
            null
        }
    }

    private fun hasActiveDisplacementEffects(): Boolean {
        if (WorldCombatParticles.hasActiveHeatShimmers()) return true
        val pool = com.corrodinggames.rts.gameFramework.effects.EffectEngine.pool ?: return false
        val limit = com.corrodinggames.rts.gameFramework.effects.EffectEngine.poolActiveSize.coerceIn(0, pool.size)
        val layer3 = com.corrodinggames.rts.gameFramework.effects.EffectObject.layer3
        for (i in 0 until limit) {
            val fx = pool[i] ?: continue
            if (fx.active && fx.layer == layer3 && fx.delayedStartTimer <= 0f) return true
        }
        return false
    }

    private fun renderDisplacementLayer(
        engine: GameEngine,
        wrapper: CanvasDirect,
        delta: Float,
        w: Int,
        h: Int,
        matrix: Matrix,
    ): BitmapShader? {
        if (!hasActiveDisplacementEffects()) return null
        val dw = (w / 2).coerceAtLeast(1)
        val dh = (h / 2).coerceAtLeast(1)
        val bmp = displacementBitmap?.takeIf { it.width == dw && it.height == dh }
            ?: Bitmap.createBitmap(dw, dh, Bitmap.Config.ARGB_8888).also { displacementBitmap = it }
        val dispCanvas = Canvas(bmp)
        dispCanvas.drawColor(0xff8080ff.toInt())
        displacementMatrix.set(matrix)
        displacementMatrix.postScale(dw.toFloat() / w.toFloat(), dh.toFloat() / h.toFloat())
        dispCanvas.setMatrix(displacementMatrix)
        val prevCanvas = wrapper.canvas
        val layer3 = com.corrodinggames.rts.gameFramework.effects.EffectObject.layer3
        val drawn = try {
            wrapper.canvas = dispCanvas
            engine.graphics.save()
            try {
                engine.applyZoomTransform()
                engine.effectEngine.drawEffectsForLayer(delta, layer3)
            } finally {
                engine.graphics.restore()
            }
        } finally {
            wrapper.canvas = prevCanvas
        }
        if (drawn <= 0) return null
        val shaderObj = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            filterMode = BitmapShader.FILTER_MODE_LINEAR
            displacementMatrix.setScale(w.toFloat() / dw.toFloat(), h.toFloat() / dh.toFloat())
            setLocalMatrix(displacementMatrix)
        }
        displacementShader = shaderObj
        return shaderObj
    }

    private fun bindPostProgram(
        program: RuntimeShader,
        layer: Layer,
        engine: GameEngine,
        map: NativeMap,
        w: Int,
        h: Int,
        sceneInputName: String,
    ) {
        val grid = layer.grid
        val base = background!!
        world(base, engine); sizes(base, "u_texture", grid.width, grid.height)
        base.setInputBuffer("u_texture", layer.maskShader!!)
        val zoom = (engine.zoomScale * engine.renderScale).coerceAtLeast(0.001f)
        base.setFloatUniform("u_worldOrigin", layerWorldX, layerWorldY)
        base.setFloatUniform("u_viewWorldSize", grid.width / zoom, grid.height / zoom)
        base.setFloatUniform(
            "u_maskWorldOrigin",
            grid.originX * map.tileWidth.toFloat(),
            grid.originY * map.tileHeight.toFloat(),
        )
        base.setFloatUniform(
            "u_maskWorldScale",
            grid.resolution.toFloat() / (grid.width * map.tileWidth),
            grid.resolution.toFloat() / (grid.height * map.tileHeight),
        )
        base.setFloatUniform("u_maskExtent", 1f, 1f)
        base.setFloatUniform("u_maskTexel", 1f / grid.width, 1f / grid.height)
        world(program, engine); sizes(program, sceneInputName, w, h)
        sizes(program, "u_sceneMaterials", w, h)
        sizes(program, "u_spriteCoverage", w, h)
        program.setInputShader("u_sceneMaterials", base)
        program.setInputBuffer("u_spriteCoverage", layer.spriteShader!!)
        program.setFloatUniform("u_sunStrength", WorldGraphicsEnhancements.worldLightingStrength())
        program.setFloatUniform("u_materialPass", 1f)
        program.setFloatUniform("u_separateSpriteCoverage", 1f)
        program.setFloatUniform("u_spriteUvScale", 1f, 1f)
        program.setFloatUniform("u_materialUvScale", 1f, 1f)
        program.setFloatUniform("u_sceneExtent", 1f, 1f)
        program.setFloatUniform("u_worldPerUv", w / zoom, h / zoom)
        program.setFloatUniform(
            "u_postSSR",
            if (WorldGraphicsEnhancements.isScreenSpaceReflectionsEnabled()) 1f else 0f,
        )
        program.setFloatUniform(
            "u_postTraceSteps",
            if (WorldGraphicsEnhancements.isScreenSpaceRayTracingEnabled()) {
                WorldGraphicsEnhancements.screenSpaceRayTraceSteps().toFloat()
            } else {
                2f
            },
        )
        program.setFloatUniform(
            "u_surfaceHighlights",
            if (WorldGraphicsEnhancements.surfaceHighlightsEnabled()) 1f else 0f,
        )
        program.setFloatUniform("u_dynamicBloom", if (WorldGraphicsEnhancements.dynamicBloomEnabled()) 1f else 0f)
        program.setFloatUniform("u_wetStrength", WorldGraphicsEnhancements.wetGroundStrength())
        program.setFloatUniform("u_time", time)
        program.setFloatUniform("u_atmosphereMood", WorldGraphicsEnhancements.atmosphereMoodCode())
        program.setFloatUniform("u_weatherMode", WorldGraphicsEnhancements.weatherModeCode())
        program.setFloatUniform("u_cameraWorldOrigin", layerWorldX, layerWorldY)
        dynamicLights.sample(
            engine = engine,
            worldOriginX = layerWorldX,
            worldOriginY = layerWorldY,
            viewWorldWidth = w / zoom,
            viewWorldHeight = h / zoom,
            uvExtentX = 1f,
            uvExtentY = 1f,
        )
        program.setFloatUniform("u_dynLightCount", dynamicLights.count.toFloat())
        val pos = dynamicLights.positions
        val col = dynamicLights.colors
        for (i in 0 until WORLD_MAX_DYNAMIC_LIGHTS) {
            if (i < dynamicLights.count) {
                val b = i * 4
                program.setFloatUniform(dynLightPosNames[i], pos[b], pos[b + 1], pos[b + 2], pos[b + 3])
                program.setFloatUniform(dynLightColNames[i], col[b], col[b + 1], col[b + 2], col[b + 3])
            } else {
                program.setFloatUniform(dynLightPosNames[i], 0f, 0f, 0f, 0f)
                program.setFloatUniform(dynLightColNames[i], 0f, 0f, 0f, 0f)
            }
        }
    }

    private fun updateSprites(layer: Layer, engine: GameEngine, w: Int, h: Int, matrix: Matrix) {
        val cameraX = engine.cameraRenderX
        val cameraY = engine.cameraRenderY
        val cameraMoved = cameraX != layer.spriteCameraX || cameraY != layer.spriteCameraY
        layer.spriteCameraX = cameraX
        layer.spriteCameraY = cameraY
        signature.reset(); signature.put(w); signature.put(h); signature.put(engine.zoomScale)
        matrix.getValues(matrixValues); matrixValues.forEach(signature::put)
        var count = 0
        WorldSceneSprites.masks(engine) { texture, frame, bounds, angle, x, y, scale, _ ->
            val bitmap = texture.bitmap ?: texture.loadedImage?.bitmap ?: return@masks
            appendSpriteSignature(texture, frame, bounds, angle, x, y, scale)
            val sprite = if (count < sprites.size) sprites[count] else MaskSprite().also(sprites::add)
            count++
            sprite.bitmap = bitmap; sprite.source.set(frame); sprite.bounds.set(bounds)
            sprite.angle = angle; sprite.x = x; sprite.y = y; sprite.scale = scale
        }
        sprites.subList(count, sprites.size).clear()
        if (!cameraMoved && layer.spriteShader != null && signature.matches(layer.spriteSignature)) return

        spriteMatrix.set(matrix)
        spriteMatrix.preScale(engine.zoomScale, engine.zoomScale)
        spriteCrop.setEmpty()
        for (sprite in sprites) {
            val bounds = sprite.bounds
            val x = sprite.x
            val y = sprite.y
            val radius = (maxOf(kotlin.math.abs(bounds.left - x), kotlin.math.abs(bounds.right - x)) +
                maxOf(kotlin.math.abs(bounds.top - y), kotlin.math.abs(bounds.bottom - y))) * kotlin.math.abs(sprite.scale)
            if (!radius.isFinite() || radius <= 0f) continue
            spriteBounds.set(x - radius, y - radius, x + radius, y + radius)
            spriteMatrix.mapRect(spriteBounds)
            if (spriteBounds.intersect(0f, 0f, w.toFloat(), h.toFloat())) spriteCrop.union(spriteBounds)
        }
        val left = (floor(spriteCrop.left).toInt() - 2).coerceIn(0, w - 1)
        val top = (floor(spriteCrop.top).toInt() - 2).coerceIn(0, h - 1)
        val right = (ceil(spriteCrop.right).toInt() + 2).coerceIn(left + 1, w)
        val bottom = (ceil(spriteCrop.bottom).toInt() + 2).coerceIn(top + 1, h)
        val outW = (right - left).coerceAtLeast(1)
        val outH = (bottom - top).coerceAtLeast(1)
        val output = layer.spriteBitmap?.takeIf {
            !it.isRecycled && it.isMutable && it.width == outW && it.height == outH
        } ?: Bitmap.createBitmap(outW, outH, Bitmap.Config.ALPHA_8).also {
            layer.spriteBitmap = it
        }
        output.eraseColor(0)
        val canvas = Canvas(output)
        spriteMatrix.postTranslate(-left.toFloat(), -top.toFloat())
        canvas.setMatrix(spriteMatrix)
        for (sprite in sprites) {
            val saved = canvas.save()
            try {
                canvas.scale(sprite.scale, sprite.scale, sprite.x, sprite.y)
                canvas.rotate(sprite.angle, sprite.x, sprite.y)
                canvas.drawBitmap(sprite.bitmap, sprite.source, sprite.bounds, spritePaint)
            } finally {
                canvas.restoreToCount(saved)
            }
        }
        spriteMatrix.setTranslate(left.toFloat(), top.toFloat())
        layer.spriteShader = BitmapShader(output, Shader.TileMode.DECAL, Shader.TileMode.DECAL).apply {
            filterMode = BitmapShader.FILTER_MODE_NEAREST
            setLocalMatrix(spriteMatrix)
        }
        layer.spriteSignature.copyFrom(signature)
    }

    private fun appendSpriteSignature(
        texture: BitmapOrTexture,
        frame: Rect,
        bounds: RectF,
        angle: Float,
        x: Float,
        y: Float,
        scale: Float,
    ) {
        signature.putIdentity(texture); signature.put(texture.version)
        signature.putIdentity(texture.loadedImage)
        signature.putIdentity(texture.bitmap ?: texture.loadedImage?.bitmap)
        signature.put(frame.left); signature.put(frame.top); signature.put(frame.right); signature.put(frame.bottom)
        signature.put(bounds.left); signature.put(bounds.top); signature.put(bounds.right); signature.put(bounds.bottom)
        signature.put(angle); signature.put(x); signature.put(y); signature.put(scale)
    }

    private fun drawShadows(engine: GameEngine, canvas: Canvas) {
        if (!drawUnitShadowsEnabled()) return
        val saved = canvas.save()
        try {
            canvas.scale(engine.zoomScale, engine.zoomScale)
            WorldSceneSprites.visible(engine) { unit ->
                if (unit.buildProgress < 1f || unit.height < -1f) return@visible
                val texture = unit.bodyImage ?: return@visible
                var bitmap = texture.bitmap ?: texture.loadedImage?.bitmap ?: return@visible
                val frame = unit.getSpriteFrameRect(false)
                source.set(frame.left, frame.top, frame.right, frame.bottom)
                if (source.width() <= 0 || source.height() <= 0) return@visible
                val originalKey =
                    "${texture.id}:${texture.version}:${source.left}:${source.top}:${source.width()}:${source.height()}"
                if (unit.isBuilding) {
                    bitmap = solids.getOrPut(originalKey) {
                        val pixels = IntArray(source.width() * source.height())
                        bitmap.getPixels(
                            pixels, 0, source.width(), source.left, source.top, source.width(), source.height(),
                        )
                        Bitmap.createBitmap(
                            solidBuildingShadowPixels(pixels, source.width(), source.height()),
                            source.width(), source.height(), Bitmap.Config.ARGB_8888,
                        )
                    }
                    source.set(0, 0, bitmap.width, bitmap.height)
                }
                val soft = worldShadowSoftness(unit.height)
                val key = originalKey + ":" + unit.isBuilding + ":" + soft.toRawBits()
                val shaderPair = shadows.getOrPut(key) {
                    val effect = RuntimeShader(WorldCanvasShaderSources.SHADOW)
                    sizes(effect, "u_texture", bitmap.width, bitmap.height)
                    effect.setFloatUniform("rwppWorldOrigin", 0f, 0f)
                    effect.setFloatUniform("rwppWorldPerPixel", 1f, 1f)
                    effect.setFloatUniform(
                        "u_shadowUv",
                        source.left.toFloat() / bitmap.width,
                        source.top.toFloat() / bitmap.height,
                        source.right.toFloat() / bitmap.width,
                        source.bottom.toFloat() / bitmap.height,
                    )
                    effect.setFloatUniform("u_shadowTexel", 1f / bitmap.width, 1f / bitmap.height)
                    effect.setFloatUniform("u_shadowSoft", soft)
                    effect.setInputShader("u_texture", nearest(bitmap))
                    effect to bitmap
                }
                val bounds = unit.bodyScreenRect
                val offset = worldProjectedOffset(unit.radius, unit.height)
                target.set(
                    bounds.left + offset.first,
                    bounds.top + offset.second,
                    bounds.right + offset.first,
                    bounds.bottom + offset.second,
                )
                val cx = target.centerX()
                val cy = target.centerY()
                val checkpoint = canvas.save()
                try {
                    canvas.scale(1.04f, if (unit.isBuilding) 1f else 0.90f, cx, cy)
                    canvas.rotate(unit.getDrawAngle(false), cx, cy)
                    canvas.translate(target.left, target.top)
                    canvas.scale(target.width() / source.width(), target.height() / source.height())
                    canvas.translate(-source.left.toFloat(), -source.top.toFloat())
                    shadowPaint.shader = shaderPair.first
                    canvas.drawRect(source, shadowPaint)
                    coverage.mark(unit)
                } finally {
                    canvas.restoreToCount(checkpoint)
                }
            }
        } finally {
            canvas.restoreToCount(saved)
        }
    }

    private fun fail(canvas: Canvas, stage: String, failure: Throwable? = null) {
        if (failedWidth == canvas.width && failedHeight == canvas.height) return
        failedWidth = canvas.width; failedHeight = canvas.height
        io.github.rwpp.api.logging.logger().warn(
            "RWPP Android world effects off at ${failedWidth}x$failedHeight (API ${Build.VERSION.SDK_INT}): $stage",
            failure,
        )
    }

    fun trimMemory(aggressive: Boolean) {
        if (active != null) {
            // Avoid mutating live RenderNodes mid-frame; drop secondary LRU caches safely.
            shadows.clear()
            solids.clear()
            return
        }
        shadows.clear()
        solids.clear()
        displacementBitmap = null
        displacementShader = null
        sprites.clear()
        if (aggressive) {
            release()
        }
    }

    private fun release() {
        coverage.endDrawGame()
        if (layers.isEmpty() && shader == null && post == null && background == null && failedWidth < 0) return
        for (layer in layers) {
            layer.world.discardDisplayList()
            layer.terrain.discardDisplayList()
            layer.maskBitmap = null
            layer.maskShader = null
            layer.spriteBitmap = null
            layer.spriteShader = null
        }
        layers.clear()
        shader = null; post = null; postDisplacement = null; background = null
        displacementBitmap = null; displacementShader = null
        sprites.clear()
        signature.reset(); shadows.clear(); solids.clear()
        failedWidth = -1; failedHeight = -1
    }
}
