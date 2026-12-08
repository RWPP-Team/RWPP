/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphics

import android.graphics.*
import android.os.Build
import androidx.annotation.RequiresApi
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.render.CanvasDirect
import com.corrodinggames.rts.gameFramework.render.GraphicsEngine
import io.github.rwpp.logic.GameVisualSettings
import io.github.rwpp.game.camera.ConnectedMapDraw
import io.github.rwpp.game.camera.ConnectedMapSlice
import kotlin.math.ceil
import kotlin.math.floor
import com.corrodinggames.rts.game.map.Map as NativeMap

internal actual fun clipNativeConnectedWorld(graphics: GraphicsEngine, bounds: RectF) = graphics.clipRect(bounds)

internal actual fun drawNativeWorld(engine: Any, canvas: Any?, frameDelta: Float) {
    if (Build.VERSION.SDK_INT >= 33) AndroidTerrainPost.drawWorld(engine, canvas, frameDelta)
    else invokeNativeWorld(engine, canvas, frameDelta)
}

internal actual fun drawNativeMap(map: NativeMap, frameDelta: Float) {
    if (Build.VERSION.SDK_INT >= 33) AndroidTerrainPost.drawMap(map, frameDelta) else map.drawMap(frameDelta)
}

internal actual fun replacesNativeProjectedShadow(unit: OrderableUnit): Boolean =
    Build.VERSION.SDK_INT >= 33 && AndroidTerrainPost.replaces(unit)

/** Resource adapters only: all five programs and sprite/material geometry come from commonMain. */
@RequiresApi(33)
private object AndroidTerrainPost {
    // A display list holds a reference to a RenderNode, not a snapshot. Each slice in the
    // destination display list must keep its own world and terrain nodes until the next frame.
    private class Layer {
        val world = RenderNode("RWPP complete world lighting")
        val terrain = RenderNode("RWPP terrain materials")
        val grid = WorldSceneMaterialGrid()
        var maskShader: BitmapShader? = null
        var maskVersion = -1L
        var maskUpdate = 0L
        val spriteSignature = WorldUnitMaterialFrameSignature()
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
    private var background: RuntimeShader? = null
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
    private val shadows = object : LinkedHashMap<String, Pair<RuntimeShader, Bitmap>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<RuntimeShader, Bitmap>>?) =
            size > 256
    }
    private val solids = object : LinkedHashMap<String, Bitmap>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>?) = size > 128
    }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { alpha = WORLD_PROJECTED_SHADOW_ALPHA }
    private val target = RectF()
    private val source = Rect()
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
            // The previous shader can still be drawing on HWUI's render thread.
            layer.maskShader = nearest(Bitmap.createBitmap(grid.pixels, grid.width, grid.height, Bitmap.Config.ARGB_8888))
            layer.maskVersion = grid.version
        }
        return true
    }

    private fun positionWorldLayer(node: RenderNode, canvas: Canvas, slice: ConnectedMapSlice?): Boolean {
        worldMatrix.set(canvas.matrix)
        if (slice == null) {
            node.setPosition(0, 0, canvas.width, canvas.height)
            return true
        }
        // The native matrix already positions the slice. Record in node-local device pixels
        // and put it back at the mapped position when presenting to the original canvas.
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

    fun drawWorld(owner: Any, nativeCanvas: Any?, delta: Float) {
        val engine = GameEngine.getInstance()
        val wrapper = engine.graphics.currentCanvas as? CanvasDirect
        val canvas = wrapper?.canvas
        coverage.beginDrawGame()
        if (!WorldGraphicsEnhancements.isEnhancedWorldRenderingEnabled()) {
            release(); invokeNativeWorld(owner, nativeCanvas, delta); return
        }
        if (canvas == null || !canvas.isHardwareAccelerated || canvas.width <= 0 || canvas.height <= 0 ||
            (failedWidth == canvas.width && failedHeight == canvas.height)
        ) {
            invokeNativeWorld(owner, nativeCanvas, delta); return
        }
        if (canvas.width > canvas.maximumBitmapWidth || canvas.height > canvas.maximumBitmapHeight) {
            fail(canvas, "world target exceeds Canvas limits")
            invokeNativeWorld(owner, nativeCanvas, delta); return
        }
        val map = engine.map ?: run { invokeNativeWorld(owner, nativeCanvas, delta); return }
        val slice = ConnectedMapDraw.currentSlice
        val index = if (slice == null) 0 else ConnectedMapDraw.sliceIndex
        val layer = attempt(canvas, "prepare world layers") {
            layers.getOrNull(index) ?: Layer().also(layers::add)
        } ?: run { invokeNativeWorld(owner, nativeCanvas, delta); return }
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
        } ?: run { invokeNativeWorld(owner, nativeCanvas, delta); return }
        time = advanceWorldLightingTime(time, delta)
        active = layer
        output = canvas
        val complete = try {
            record(frame, canvas, wrapper, recording, worldMatrix) { invokeNativeWorld(owner, nativeCanvas, delta) }
        } finally {
            output = null
            active = null
            coverage.endDrawGame()
        }
        if (!complete) {
            invokeNativeWorld(owner, nativeCanvas, delta); return
        }
        val effect = if (failedWidth == canvas.width && failedHeight == canvas.height) null else {
            attempt(canvas, "bind world lighting") {
                updateSprites(layer, engine, frame.width, frame.height, worldMatrix)
                bindPost(layer, engine, map, frame.width, frame.height)
                RenderEffect.createRuntimeShaderEffect(post!!, "u_texture")
            }
        }
        if (!present(frame, canvas, effect)) {
            invokeNativeWorld(owner, nativeCanvas, delta)
        }
    }

    fun drawMap(map: NativeMap, delta: Float) {
        val engine = GameEngine.getInstance()
        val wrapper = engine.graphics.currentCanvas as? CanvasDirect
        val canvas = wrapper?.canvas
        val layer = active
        if (layer == null || canvas == null) {
            map.drawMap(delta); return
        }
        val worldOutput = checkNotNull(output)
        val effect = attempt(worldOutput, "bind terrain materials") { terrainEffect(layer, engine, map, canvas) }
        val terrain = layer.terrain
        val recording = if (effect == null) null else attempt(worldOutput, "begin terrain recording") {
            terrain.setPosition(0, 0, canvas.width, canvas.height)
            terrain.beginRecording()
        }
        if (recording == null || !record(terrain, worldOutput, wrapper, recording, canvas.matrix) { map.drawMap(delta) } ||
            !present(terrain, canvas, effect, worldOutput)
        ) {
            map.drawMap(delta)
        }
        if (failedWidth != worldOutput.width || failedHeight != worldOutput.height) {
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
            grid.originY * map.tileHeight.toFloat()
        )
        program.setFloatUniform(
            "u_maskWorldScale",
            grid.resolution.toFloat() / (grid.width * map.tileWidth),
            grid.resolution.toFloat() / (grid.height * map.tileHeight)
        )
        program.setFloatUniform("u_maskExtent", 1f, 1f)
        program.setFloatUniform("u_maskTexel", 1f / grid.width, 1f / grid.height)
        program.setFloatUniform("u_sourceTexel", 1f / canvas.width, 1f / canvas.height)
        program.setFloatUniform("u_cacheScale", engine.zoomScale * engine.renderScale)
        program.setFloatUniform("u_time", time)
        program.setFloatUniform("u_lightStrength", WorldGraphicsEnhancements.worldLightingStrength())
        program.setFloatUniform("u_waveStrength", WorldGraphicsEnhancements.waterWaveStrength())
        program.setFloatUniform("u_wetStrength", WorldGraphicsEnhancements.wetGroundStrength())
        program.setFloatUniform(
            "u_terrainHighlights",
            if (WorldGraphicsEnhancements.surfaceHighlightsEnabled()) 1f else 0f
        )
        return RenderEffect.createRuntimeShaderEffect(program, "u_texture")
    }

    private inline fun record(
        node: RenderNode, output: Canvas, wrapper: CanvasDirect, recording: RecordingCanvas, matrix: Matrix, draw: () -> Unit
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
                // The node's position and the destination's existing clip are both in device pixels.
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

    private fun bindPost(layer: Layer, engine: GameEngine, map: NativeMap, w: Int, h: Int) {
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
            grid.originY * map.tileHeight.toFloat()
        )
        base.setFloatUniform(
            "u_maskWorldScale",
            grid.resolution.toFloat() / (grid.width * map.tileWidth),
            grid.resolution.toFloat() / (grid.height * map.tileHeight)
        )
        base.setFloatUniform("u_maskExtent", 1f, 1f)
        base.setFloatUniform("u_maskTexel", 1f / grid.width, 1f / grid.height)
        val program = post!!
        world(program, engine); sizes(program, "u_texture", w, h)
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
            if (WorldGraphicsEnhancements.isScreenSpaceReflectionsEnabled()) 1f else 0f
        )
        program.setFloatUniform(
            "u_postTraceSteps",
            if (WorldGraphicsEnhancements.isScreenSpaceRayTracingEnabled()) WorldGraphicsEnhancements.screenSpaceRayTraceSteps()
                .toFloat() else 2f
        )
        program.setFloatUniform(
            "u_surfaceHighlights",
            if (WorldGraphicsEnhancements.surfaceHighlightsEnabled()) 1f else 0f
        )
        program.setFloatUniform("u_dynamicBloom", if (WorldGraphicsEnhancements.dynamicBloomEnabled()) 1f else 0f)
        program.setFloatUniform("u_wetStrength", WorldGraphicsEnhancements.wetGroundStrength())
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
            // Enclose the rotated sprite and filtering margins without evaluating trigonometry twice.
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
        // Publish each bitmap once. Clearing and redrawing an already-published alpha buffer
        // races hardware composition and can change the lighting on a unit for one frame.
        val output = Bitmap.createBitmap(right - left, bottom - top, Bitmap.Config.ALPHA_8)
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
        texture: com.corrodinggames.rts.gameFramework.render.BitmapOrTexture,
        frame: Rect,
        bounds: RectF,
        angle: Float,
        x: Float,
        y: Float,
        scale: Float
    ) {
        signature.putIdentity(texture); signature.put(texture.version)
        signature.putIdentity(texture.loadedImage)
        signature.putIdentity(texture.bitmap ?: texture.loadedImage?.bitmap)
        signature.put(frame.left); signature.put(frame.top); signature.put(frame.right); signature.put(frame.bottom)
        signature.put(bounds.left); signature.put(bounds.top); signature.put(bounds.right); signature.put(bounds.bottom)
        signature.put(angle); signature.put(x); signature.put(y); signature.put(scale)
    }

    private fun drawShadows(engine: GameEngine, canvas: Canvas) {
        if (GameVisualSettings.get()?.drawUnitShadows == false) return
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
                            pixels,
                            0,
                            source.width(),
                            source.left,
                            source.top,
                            source.width(),
                            source.height()
                        )
                        Bitmap.createBitmap(
                            solidBuildingShadowPixels(pixels, source.width(), source.height()),
                            source.width(),
                            source.height(),
                            Bitmap.Config.ARGB_8888
                        )
                    }
                    source.set(0, 0, bitmap.width, bitmap.height)
                }
                val soft = worldShadowSoftness(unit.height)
                val key = originalKey + ":" + unit.isBuilding + ":" + soft.toRawBits()
                val shaderPair = shadows.getOrPut(key) {
                    val effect = RuntimeShader(WorldCanvasShaderSources.SHADOW)
                    sizes(effect, "u_texture", bitmap.width, bitmap.height)
                    effect.setFloatUniform("rwppWorldOrigin", 0f, 0f); effect.setFloatUniform(
                    "rwppWorldPerPixel",
                    1f,
                    1f
                )
                    effect.setFloatUniform(
                        "u_shadowUv", source.left.toFloat() / bitmap.width, source.top.toFloat() / bitmap.height,
                        source.right.toFloat() / bitmap.width, source.bottom.toFloat() / bitmap.height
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
                    bounds.bottom + offset.second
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
            failure
        )
    }

    private fun release() {
        coverage.endDrawGame()
        if (layers.isEmpty() && shader == null && post == null && background == null && failedWidth < 0) return
        for (layer in layers) {
            layer.world.discardDisplayList()
            layer.terrain.discardDisplayList()
        }
        layers.clear()
        shader = null; post = null; background = null
        sprites.clear()
        signature.reset(); shadows.clear(); solids.clear()
        failedWidth = -1; failedHeight = -1
    }
}
