/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.graphicsext.lighting

import android.graphics.Rect
import android.graphics.RectF
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.render.PaintGLShader
import com.corrodinggames.rts.gameFramework.render.UniquePaint
import com.corrodinggames.rts.java.JavaBitmap
import com.corrodinggames.rts.java.JavaCanvas
import java.util.*
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/** Sprite alpha, not a rectangle, supplies a shared directional ground shadow for buildings too. */
internal object DesktopWorldProjectedShadows {
    /** Horizontal sun travel per unit of height, matching the terrain sun at (-0.55,-0.55,0.82). */
    private const val SUN_HORIZONTAL_PER_HEIGHT = 0.55f / 0.82f

    /** Keeps a thin contact edge visible below sprites that stand flat on the ground. */
    private const val SHADOW_CONTACT_ANCHOR = 1.5f

    /** Footprints contribute a bounded anchor only; a wide base must not push its shadow away. */
    private const val SHADOW_FOOTPRINT_SHARE = 0.08f
    private const val SHADOW_MAX_TRAVEL = 32f

    internal val FRAGMENT_SHADER get() = WorldShadowShaderSources.FRAGMENT_SHADER


    private val coverage = ProjectedShadowCoverage<OrderableUnit>()
    private var shader: ShadowShader? = null
    private var paint: UniquePaint? = null
    private var failed = false
    private val source = Rect()
    private val target = RectF()

    /** Compact per-texture frame cache using packed Long keys to avoid per-building allocations each frame. */
    private class BuildingShadowCache {
        var keys = LongArray(4)
        var values = arrayOfNulls<com.corrodinggames.rts.gameFramework.render.BitmapOrTexture>(4)
        var pending = BooleanArray(4)
        var count = 0

        fun indexOf(key: Long): Int {
            for (i in 0 until count) {
                if (keys[i] == key) return i
            }
            return -1
        }

        fun put(
            key: Long,
            value: com.corrodinggames.rts.gameFramework.render.BitmapOrTexture?,
            isPending: Boolean = false,
        ) {
            val existing = indexOf(key)
            if (existing >= 0) {
                values[existing]?.disposeBitmap()
                values[existing] = value
                pending[existing] = isPending
                return
            }
            if (count == keys.size) {
                keys = keys.copyOf(keys.size * 2)
                values = values.copyOf(values.size * 2)
                pending = pending.copyOf(pending.size * 2)
            }
            keys[count] = key
            values[count] = value
            pending[count] = isPending
            count++
        }

        fun disposeAll() {
            for (i in 0 until count) {
                values[i]?.disposeBitmap()
                values[i] = null
                pending[i] = false
            }
            count = 0
        }
    }

    private class CompletedBuildingShadow(
        val texture: com.corrodinggames.rts.gameFramework.render.BitmapOrTexture,
        val key: Long,
        val width: Int,
        val height: Int,
        val pixels: IntArray,
        val generation: Int,
    )

    private val buildingMasks = IdentityHashMap<com.corrodinggames.rts.gameFramework.render.BitmapOrTexture, BuildingShadowCache>()
    private val completedBuildingMasks = ConcurrentLinkedQueue<CompletedBuildingShadow>()
    private val maskGeneration = AtomicInteger(0)
    private var activeMap: Any? = null

    private fun clearBuildingMasks() {
        maskGeneration.incrementAndGet()
        completedBuildingMasks.clear()
        buildingMasks.values.forEach { it.disposeAll() }
        buildingMasks.clear()
    }

    /** Uploads up to 4 pre-computed building shadow silhouettes per frame to prevent GPU stalls. */
    private fun drainCompletedBuildingMasks(renderer: JavaCanvas) {
        if (completedBuildingMasks.isEmpty()) return
        val gen = maskGeneration.get()
        var uploaded = 0
        while (uploaded < 4) {
            val done = completedBuildingMasks.poll() ?: break
            if (done.generation != gen) continue
            val cache = buildingMasks[done.texture] ?: continue
            val idx = cache.indexOf(done.key)
            if (idx < 0 || !cache.pending[idx]) continue
            if (uploaded == 0) renderer.flushBitmap()
            val image = runCatching {
                renderer.createImageImpl(done.width, done.height, true).also { img ->
                    img.ensurePixelData()
                    val w = done.width
                    val h = done.height
                    val filled = done.pixels
                    for (y in 0 until h) {
                        val row = y * w
                        for (x in 0 until w) img.setPixel(x, y, filled[row + x])
                    }
                    img.commitPixelData()
                    (img.loadedImage as? JavaBitmap)?.slickImage?.filter = org.newdawn.slick.Image.FILTER_LINEAR
                }
            }.getOrNull()
            cache.put(done.key, image, isPending = false)
            uploaded++
        }
    }

    private fun buildingMask(
        renderer: JavaCanvas, texture: com.corrodinggames.rts.gameFramework.render.BitmapOrTexture,
        bitmap: JavaBitmap, frame: Rect
    ): com.corrodinggames.rts.gameFramework.render.BitmapOrTexture? {
        val left = frame.left
        val top = frame.top
        val width = frame.width()
        val height = frame.height()
        val key = (left.toLong() and 0xFFFFL) or
            ((top.toLong() and 0xFFFFL) shl 16) or
            ((width.toLong() and 0xFFFFL) shl 32) or
            ((height.toLong() and 0xFFFFL) shl 48)
        val cache = buildingMasks[texture] ?: BuildingShadowCache().also { buildingMasks[texture] = it }
        val existingIdx = cache.indexOf(key)
        if (existingIdx >= 0) return cache.values[existingIdx]

        // Extract raw frame pixels on GL thread, then compute solidBuildingShadowPixels off-thread
        // on RWPP-GraphicsCompute so scrolling over a large base never hitches the render thread!
        val pixels = runCatching {
            bitmap.ensurePixelData()
            IntArray(width * height) { i -> bitmap.getPixel(left + i % width, top + i / width) }
        }.getOrNull() ?: run {
            cache.put(key, null, isPending = false)
            return null
        }

        if (!WorldGraphicsAsyncWorker.asyncEnabled) {
            renderer.flushBitmap()
            val result = runCatching {
                val filled = solidBuildingShadowPixels(pixels, width, height)
                renderer.createImageImpl(width, height, true).also { image ->
                    image.ensurePixelData()
                    for (y in 0 until height) for (x in 0 until width) image.setPixel(x, y, filled[y * width + x])
                    image.commitPixelData()
                    (image.loadedImage as? JavaBitmap)?.slickImage?.filter = org.newdawn.slick.Image.FILTER_LINEAR
                }
            }.getOrNull()
            cache.put(key, result, isPending = false)
            return result
        }

        cache.put(key, null, isPending = true)
        val gen = maskGeneration.get()
        WorldGraphicsAsyncWorker.submitComputeTask(Runnable {
            if (maskGeneration.get() != gen) return@Runnable
            val filled = solidBuildingShadowPixels(pixels, width, height)
            if (maskGeneration.get() == gen) {
                completedBuildingMasks.add(CompletedBuildingShadow(texture, key, width, height, filled, gen))
            }
        })
        // Fallback to native body alpha silhouette for this single frame until async fill completes.
        return null
    }

    /**
     * Ground displacement of a projected shadow, in world units before the camera zoom. The sun
     * elevation fixes the travel per unit of height, so width no longer separates a building from
     * its base; the footprint contributes a small bounded anchor for flat ground sprites.
     */
    internal fun projectedOffset(radius: Float, height: Float): Pair<Float, Float> =
        worldProjectedOffset(radius, height)

    internal fun shadowSoftness(height: Float): Float = worldShadowSoftness(height)
    fun beginDrawGame() = coverage.beginDrawGame()

    fun endDrawGame() = coverage.endDrawGame()

    fun replacesNative(unit: OrderableUnit): Boolean = coverage.shouldReplace(
        unit,
        WorldGraphicsEnhancements.isEnhancedWorldRenderingEnabled()
    )

    fun drawVisible() {
        // The usual call is inside drawNativeWorld's try/finally. Begin again here so direct native
        // drawGame callers also get a fresh frame and never inherit last frame's covered units.
        coverage.beginDrawGame()
        if (!drawUnitShadowsEnabled()) return
        if (!WorldGraphicsEnhancements.isEnhancedWorldRenderingEnabled()) {
            clearBuildingMasks()
            if (failed) {
                shader = null; paint = null
            }
            failed = false
            return
        }
        if (failed) return
        val engine = GameEngine.getInstance() ?: return
        val world = nativeWorldFrame(engine) ?: run { clearBuildingMasks(); activeMap = null; return }
        val renderer = engine.graphics as? JavaCanvas ?: return
        if (activeMap !== engine.map) {
            clearBuildingMasks(); activeMap = engine.map
        }
        if (!renderer.shadersEnabled) return
        drainCompletedBuildingMasks(renderer)
        if (shader?.errorState?.let { it != 0 } == true) {
            failed = true; return
        }
        if (shader == null) {
            val created = ShadowShader()
            shader = created
            paint = UniquePaint().apply {
                // If the native program is rejected, the fallback is still a dark alpha silhouette.
                color = WORLD_PROJECTED_SHADOW_ALPHA shl 24
                setAntiAlias(true)
                setShader(created)
            }
        }
        val program = shader ?: return
        val shadowPaint = paint ?: return
        val objects = visibleWorldObjects(engine) ?: return
        val graphics = engine.graphics
        graphics.save()
        try {
            engine.applyZoomTransform()
            // JavaCanvas remaps small images to a shared atlas inside drawImage(). Atlas insertion
            // draws through a second JavaCanvas, which shares JavaCanvas.currentShader globally;
            // changing canvases mid shadow batch can flush earlier units with the wrong GL program.
            // These sprites are small and drawn once in this pass, so bypass atlas mapping here.
            withTextureAtlasTemporarilyDisabled(
                readAtlas = { renderer.textureAtlas },
                writeAtlas = { renderer.textureAtlas = it }
            ) {
                val items = objects.items()
                for (index in objects.indices) {
                    val unit = items[index] as? OrderableUnit ?: continue
                    if (unit.dead || unit.buildProgress < 1f || unit.transportedBy != null || unit.attachedToUnit != null || unit.height < -1f ||
                        !nativeUnitVisible(world, unit) || unit.isVirtualUnit
                    ) continue
                    val texture = unit.bodyImage ?: continue
                    val bitmap = texture.loadedImage as? JavaBitmap ?: continue
                    var image = bitmap.slickImage ?: continue
                    var shadowTexture = texture
                    val frame = unit.getSpriteFrameRect(false)
                    source.set(frame.left, frame.top, frame.right, frame.bottom)
                    if (source.width() <= 0 || source.height() <= 0) continue
                    if (unit.isBuilding) {
                        val solid = buildingMask(renderer, texture, bitmap, source)
                        val solidImage = (solid?.loadedImage as? JavaBitmap)?.slickImage
                        if (solid != null && solidImage != null) {
                            shadowTexture = solid; image = solidImage
                            source.set(0, 0, solid.width, solid.height)
                        }
                    }
                    val bounds = unit.bodyScreenRect
                    val offset = worldProjectedTravel(unit.radius, unit.height)
                    target.set(
                        bounds.left + offset, bounds.top + offset,
                        bounds.right + offset, bounds.bottom + offset
                    )
                    val centerX = (target.left + target.right) * 0.5f
                    val centerY = (target.top + target.bottom) * 0.5f
                    var uvImage = image
                    var uvLeft = source.left.toFloat()
                    var uvTop = source.top.toFloat()
                    var uvRight = source.right.toFloat()
                    var uvBottom = source.bottom.toFloat()
                    if (shadowTexture === texture) {
                        val hdEntry = io.github.rwpp.graphicsext.textures.WorldHdTextures.resolveForDraw(shadowTexture, graphics)
                        val hdSlick = (hdEntry?.hdTexture?.loadedImage as? JavaBitmap)?.slickImage
                        if (hdEntry != null && hdSlick != null) {
                            uvImage = hdSlick
                            uvLeft *= hdEntry.scaleX
                            uvTop *= hdEntry.scaleY
                            uvRight *= hdEntry.scaleX
                            uvBottom *= hdEntry.scaleY
                        }
                    }
                    val u = uvImage.textureWidth / uvImage.width
                    val v = uvImage.textureHeight / uvImage.height
                    program.shadowUvUniform.setShaderValue4(
                        uvLeft * u, uvTop * v, uvRight * u, uvBottom * v
                    )
                    program.shadowTexelUniform.setShaderValue2(u, v)
                    program.shadowSoftUniform.setShaderValue1(shadowSoftness(unit.height))
                    val drawAngle = unit.getDrawAngle(false)
                    if (unit.isBuilding && abs(drawAngle) <= 0.1f) {
                        val extraX = (target.right - target.left) * 0.02f
                        target.left -= extraX
                        target.right += extraX
                        graphics.drawImage(shadowTexture, source, target, shadowPaint)
                    } else {
                        graphics.save()
                        try {
                            graphics.scaleAroundPoint(1.04f, if (unit.isBuilding) 1f else 0.90f, centerX, centerY)
                            graphics.rotate(drawAngle, centerX, centerY)
                            graphics.drawImage(shadowTexture, source, target, shadowPaint)
                        } finally {
                            graphics.restore()
                        }
                    }
                    if (program.errorState != 0) {
                        failed = true; break
                    }
                    coverage.mark(unit)
                }
            }
        } finally {
            graphics.restore()
        }
    }

    internal class ShadowShader : PaintGLShader() {
        val shadowUvUniform: com.corrodinggames.rts.gameFramework.render.Paint
        val shadowTexelUniform: com.corrodinggames.rts.gameFramework.render.Paint
        val shadowSoftUniform: com.corrodinggames.rts.gameFramework.render.Paint

        init {
            name = "rwpp_shadow"
            errorState = 0
            readSources()
            shadowUvUniform = getUniform("u_shadowUv")
            shadowTexelUniform = getUniform("u_shadowTexel")
            shadowSoftUniform = getUniform("u_shadowSoft")
            needsReload = true
        }

        override fun readSources() {
            vertexSource = NativeReplacementShaderSources.PLAIN_VERTEX_SHADER
            fragmentSource = WorldShadowShaderSources.FRAGMENT_SHADER
        }

        override fun checkSourcesChanged(): Boolean = false

        override fun prepareDraw(
            paint: android.graphics.Paint?,
            texture: com.corrodinggames.rts.gameFramework.render.BitmapOrTexture?
        ): Boolean {
            super.prepareDraw(paint, texture)
            return values.any { it.dirty }
        }
    }
}
