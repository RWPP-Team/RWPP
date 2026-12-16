/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphicsext.lighting

import android.graphics.*
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import com.corrodinggames.rts.game.map.Map as NativeMap
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.effects.EffectEngine
import com.corrodinggames.rts.gameFramework.effects.EffectObject
import com.corrodinggames.rts.gameFramework.render.BitmapOrTexture
import com.corrodinggames.rts.gameFramework.render.CanvasDirect
import com.corrodinggames.rts.gameFramework.render.GraphicsEngine
import io.github.rwpp.api.extension.ConnectedWorldSlice
import io.github.rwpp.api.extension.WorldGraphicsBridge
import io.github.rwpp.graphicsext.textures.WorldHdTextures
import java.io.File
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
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

internal actual fun isPaintAlreadySmooth(paint: Paint): Boolean =
    paint.isFilterBitmap && paint.isAntiAlias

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
    val stream = classLoader.getResourceAsStream(resourcePath) ?: return null
    return stream.use { input ->
        val options = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inScaled = false
            inSampleSize = 1
        }
        val decoded = try {
            BitmapFactory.decodeStream(input, null, options)
        } catch (_: OutOfMemoryError) {
            null
        } ?: return null
        BitmapOrTexture().apply {
            setBitmap(decoded)
            setName(resourcePath)
            // Preserve PNG alpha for GraphicsEngineAndroid.drawImageSoftware (e.g. scorch marks & decals).
            hasTransparency = decoded.hasAlpha()
            // Keep Android HD textures evictable on memory trim rather than pinning permanently.
            setKeepInGpuMemory(false)
        }
    }
}

/**
 * Hardware-accelerated GPU repeat fast-path for `GraphicsEngineAndroid.drawImageWrapped` and
 * `drawImageTiled`.
 *
 * On Android, vanilla `water_layer1.png` and `water_layer2.png` are 1x1 dummy PNGs; vanilla
 * `GraphicsUtils.drawImageWrapped` loops 2,000 times per layer calling `drawImage` (4,000 draws and
 * ~26ms/frame CPU!) before hitting `"tileImage hit limit"`. Using a 1x1 early-out plus a triple-buffered
 * `BitmapShader(REPEAT, REPEAT)` reduces 4,000 draw calls to 0-1 GPU quad (~0.01ms).
 */
private object AndroidTiledImageFastPath {
    private class RepeatRing(
        val bitmap: Bitmap,
        val shaders: Array<BitmapShader>,
        var nextSlot: Int = 0,
    )

    private val repeatCache = object : LinkedHashMap<Int, RepeatRing>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, RepeatRing>?) = size > 24
    }
    private val tileMatrix = Matrix()
    private val repeatPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    fun draw(
        graphics: GraphicsEngine,
        texture: BitmapOrTexture,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        paint: Paint?,
        offsetX: Float,
        offsetY: Float,
        spacingX: Int,
        spacingY: Int,
    ): Boolean {
        if (spacingX !in 0..1 || spacingY !in 0..1) return false
        if (right <= left || bottom <= top) return true
        val wrapper = graphics.currentCanvas as? CanvasDirect ?: return false
        val canvas = wrapper.canvas ?: return false
        val bitmap = texture.bitmap ?: texture.loadedImage?.bitmap ?: return false
        if (bitmap.isRecycled) return false
        val bw = bitmap.width
        val bh = bitmap.height
        if (bw - spacingX <= 0 || bh - spacingY <= 0) return true

        // Fast-path 1: Android's stripped 1x1 water_layer1/water_layer2/water_cloud placeholders
        // must never run GraphicsUtils's 2,000-iteration loop or fill the off-map void with color.
        if (bw == 1 && bh == 1) return true

        // Fast-path 2: single GPU quad with hardware REPEAT tiling (eliminates nested tile loops).
        val key = System.identityHashCode(bitmap)
        var ring = repeatCache[key]
        if (ring == null || ring.bitmap !== bitmap) {
            val created = RepeatRing(
                bitmap = bitmap,
                shaders = Array(3) {
                    BitmapShader(bitmap, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).apply {
                        if (Build.VERSION.SDK_INT >= 33) {
                            filterMode = BitmapShader.FILTER_MODE_LINEAR
                        }
                    }
                },
            )
            repeatCache[key] = created
            ring = created
        }
        val slot = ring.nextSlot
        ring.nextSlot = (slot + 1) % ring.shaders.size
        val shader = ring.shaders[slot]
        var ox = if (offsetX != 0f) offsetX % bw else 0f
        if (ox < 0f) ox += bw
        var oy = if (offsetY != 0f) offsetY % bh else 0f
        if (oy < 0f) oy += bh
        tileMatrix.setTranslate(left - ox, top - oy)
        shader.setLocalMatrix(tileMatrix)

        repeatPaint.shader = shader
        repeatPaint.alpha = paint?.alpha ?: 255
        repeatPaint.colorFilter = paint?.colorFilter
        val clipSave = if (Build.VERSION.SDK_INT >= 33) {
            AndroidTerrainPost.clipFancyWaterBackgroundToMap(canvas, paint)
        } else {
            null
        }
        try {
            canvas.drawRect(left, top, right, bottom, repeatPaint)
        } finally {
            if (clipSave != null) {
                canvas.restoreToCount(clipSave)
            }
        }
        return true
    }

    fun clear() {
        repeatCache.clear()
        repeatPaint.shader = null
        repeatPaint.colorFilter = null
    }
}

internal actual fun drawAndroidWrappedFastPath(
    graphics: GraphicsEngine,
    texture: BitmapOrTexture,
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    paint: Paint?,
    offsetX: Float,
    offsetY: Float,
    spacingX: Int,
    spacingY: Int,
): Boolean = AndroidTiledImageFastPath.draw(
    graphics, texture, left, top, right, bottom, paint, offsetX, offsetY, spacingX, spacingY,
)

internal actual fun trimWorldGraphicsBackendMemory(aggressive: Boolean) {
    WorldCombatParticles.clear()
    AndroidTiledImageFastPath.clear()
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

/**
 * High-performance, race-free Android API 33+ world lighting & shadow pipeline:
 * - Whole-map async linear terrain mask (`<= 512x512`, `FILTER_MODE_LINEAR`, zero pan/250ms stalls,
 *   zero bit-packing, zero in-place bitmap mutation races).
 * - FP16 mobile SkSL shaders (`TERRAIN_MOBILE`, `POST_MOBILE`, `POST_DISPLACEMENT_MOBILE`) with
 *   direct `BitmapShader` material sampling (zero nested `BACKGROUND` child shader) and zero
 *   unpremultiply divisions on opaque scene inputs.
 * - Aspect-preserving resolution capping for >1080p screens (`1920` world / `1440` terrain) while
 *   keeping HUD & UI at full native resolution.
 * - Triple-buffered reduced-res `ALPHA_8` sprite coverage ring (`720` max, `FILTER_MODE_LINEAR`,
 *   zero per-frame bitmap allocations, zero HWUI RenderThread flicker).
 * - Zero-shader-switch async pre-baked `ALPHA_8` soft unit shadows (full HWUI batching, zero
 *   `RuntimeShader` thrashing/flicker).
 */
@RequiresApi(33)
private object AndroidTerrainPost {
    private const val RING_SIZE = 3

    private class TerrainMaskSnapshot(
        val map: NativeMap,
        val mutationGen: Long,
        val width: Int,
        val height: Int,
        val resolution: Int,
        val tileWidth: Int,
        val tileHeight: Int,
        val hasLava: Boolean,
        val maskBitmap: Bitmap,
        val terrainMaskShader: BitmapShader,
        val postMaskShaders: Array<BitmapShader>,
        val lavaBitmap: Bitmap?,
        val lavaMaskShader: BitmapShader,
    ) {
        var nextPostSlot = 0
    }

    private class SpriteRingSlot(
        val bitmap: Bitmap,
        val canvas: Canvas,
        val shader: BitmapShader,
    )

    private class DisplacementRingSlot(
        val bitmap: Bitmap,
        val canvas: Canvas,
        val shader: BitmapShader,
    )

    private class BakedShadowEntry(
        val bitmap: Bitmap,
        val srcW: Int,
        val srcH: Int,
        val pad: Int,
    )

    private class Layer {
        val world = RenderNode("RWPP complete world lighting")
        val terrain = RenderNode("RWPP terrain materials")
        val spriteSignature = WorldUnitMaterialFrameSignature()
        var spriteRing: Array<SpriteRingSlot>? = null
        var spriteRingW = 0
        var spriteRingH = 0
        var spriteFrameW = 0
        var spriteFrameH = 0
        var spriteSlot = 0
        var hasSpriteCoverage = false
        var spriteCameraX = 0f
        var spriteCameraY = 0f
    }

    private val layers = ArrayList<Layer>()
    private val layerBounds = RectF()
    private val worldMatrix = Matrix()
    private val terrainMatrix = Matrix()
    private val maskLocalMatrix = Matrix()
    private val surfaceOrigin = FloatArray(2)
    private var layerWorldX = 0f
    private var layerWorldY = 0f
    private var layerDstLeft = 0
    private var layerDstTop = 0
    private var layerDstW = 0
    private var layerDstH = 0
    private var layerFrameScaleX = 1f
    private var layerFrameScaleY = 1f
    private var layerBaseScale = 1f
    private var active: Layer? = null
    private var activeMaskForFrame: TerrainMaskSnapshot? = null
    private var activeMapWorldW = 0f
    private var activeMapWorldH = 0f
    private var recordingTerrain = false
    private var output: Canvas? = null

    fun clipFancyWaterBackgroundToMap(canvas: Canvas, paint: Paint?): Int? {
        if (active == null || recordingTerrain || paint != null) return null
        if (activeMapWorldW <= 0f || activeMapWorldH <= 0f) return null
        val engine = GameEngine.getInstance() ?: return null
        val zoom = engine.zoomScale
        if (!zoom.isFinite() || zoom <= 0f) return null
        val mapLeft = -engine.cameraRenderX * zoom
        val mapTop = -engine.cameraRenderY * zoom
        val mapRight = (activeMapWorldW - engine.cameraRenderX) * zoom
        val mapBottom = (activeMapWorldH - engine.cameraRenderY) * zoom
        val saved = canvas.save()
        canvas.clipRect(mapLeft, mapTop, mapRight, mapBottom)
        return saved
    }

    private var shader: RuntimeShader? = null
    private var post: RuntimeShader? = null
    private var postDisplacement: RuntimeShader? = null

    // Async whole-map linear terrain mask state (zero synchronous render-thread EDT stalls).
    private var activeMask: TerrainMaskSnapshot? = null
    private val readyMask = AtomicReference<TerrainMaskSnapshot?>(null)
    private val maskBuildRunning = AtomicBoolean(false)
    @Volatile
    private var requestedMaskMap: NativeMap? = null
    @Volatile
    private var requestedMaskGen = -1L
    private var maskWorkerMap: NativeMap? = null
    private var maskWorkerSampler = TerrainWaterTileSampler()
    private val maskWorkerWorkspace = WorldTerrainRasterWorkspace()

    // Shared 1x1 empty ALPHA_8 shader for non-lava maps and zero-unit frames.
    private val emptyAlphaBitmap: Bitmap by lazy {
        Bitmap.createBitmap(1, 1, Bitmap.Config.ALPHA_8).apply { eraseColor(0) }
    }
    private val emptyAlphaShader: BitmapShader by lazy {
        BitmapShader(emptyAlphaBitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            filterMode = BitmapShader.FILTER_MODE_LINEAR
        }
    }

    // Triple-buffered displacement ring.
    private var dispRing: Array<DisplacementRingSlot>? = null
    private var dispRingW = 0
    private var dispRingH = 0
    private var dispFrameW = 0
    private var dispFrameH = 0
    private var dispSlot = 0
    private val dispMatrix = Matrix()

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
    private val signature = WorldUnitMaterialFrameSignature()
    private val matrixValues = FloatArray(9)
    private val coverage = ProjectedShadowCoverage<OrderableUnit>()
    private var failedWidth = -1
    private var failedHeight = -1
    private var time = 0f
    // Unfiltered CPU rasterization for reduced-res ALPHA_8 mask; GPU FILTER_MODE_LINEAR smooths edges.
    private val spritePaint = Paint()

    // Async pre-baked ALPHA_8 soft shadow cache (zero RuntimeShader switches, full HWUI batching).
    private val bakedShadows = object : LinkedHashMap<String, BakedShadowEntry>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, BakedShadowEntry>?) = size > 192
    }
    private val pendingShadowKeys = HashSet<String>()
    private val completedShadows = ConcurrentLinkedQueue<Pair<String, BakedShadowEntry>>()
    private val bakedShadowPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val fallbackShadowPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        colorFilter = PorterDuffColorFilter(0xFF080D18.toInt(), PorterDuff.Mode.SRC_IN)
    }

    private val target = RectF()
    private val source = Rect()
    private val dynamicLights = WorldDynamicLightSet()
    private val dynLightPosNames = Array(WORLD_MAX_DYNAMIC_LIGHTS) { "u_dynLightPos$it" }
    private val dynLightColNames = Array(WORLD_MAX_DYNAMIC_LIGHTS) { "u_dynLightCol$it" }

    /**
     * Lightweight real-device per-stage profiler. Zero overhead when `/sdcard/rustedWarfare/rwpp-perf.flag`
     * is absent (checked once every 2s). When present, emits a 1-line ms breakdown every 2s to
     * `Log.i("RWPP-Perf", ...)` and appends to `/sdcard/rustedWarfare/rwpp-perf.log`.
     */
    private object PerfProbe {
        private val flagFile = File("/sdcard/rustedWarfare/rwpp-perf.flag")
        private val logFile = File("/sdcard/rustedWarfare/rwpp-perf.log")
        private var lastCheckNs = 0L
        var enabled = false
            private set
        private var windowStartNs = 0L
        private var frames = 0
        var worldTotalNs = 0L
        var maskNs = 0L
        var maskBuilds = 0
        var nativeRecordNs = 0L
        var terrainTotalNs = 0L
        var decalsNs = 0L
        var shadowsNs = 0L
        var shadowDraws = 0
        var shadowBakes = 0
        var spritesNs = 0L
        var spriteRedraws = 0
        var spriteReallocs = 0
        var spriteCountSum = 0
        var lastSpriteW = 0
        var lastSpriteH = 0
        var dispNs = 0L
        var dispActiveFrames = 0
        var bindPostNs = 0L
        var presentNs = 0L
        var lastCanvasW = 0
        var lastCanvasH = 0
        var lastFrameW = 0
        var lastFrameH = 0
        var lastTerrainW = 0
        var lastTerrainH = 0
        var lastZoom = 1f
        var lastRenderScale = 1f

        fun beginFrame(nowNs: Long) {
            if (nowNs - lastCheckNs > 2_000_000_000L) {
                lastCheckNs = nowNs
                val next = runCatching { flagFile.exists() }.getOrDefault(false)
                if (next && !enabled) reset(nowNs)
                enabled = next
            }
        }

        fun endFrame(nowNs: Long, totalNs: Long) {
            if (!enabled) return
            if (windowStartNs == 0L) windowStartNs = nowNs
            worldTotalNs += totalNs
            frames++
            val elapsedNs = nowNs - windowStartNs
            if (elapsedNs >= 2_000_000_000L && frames > 0) {
                val invF = 1.0 / (frames * 1_000_000.0)
                val fps = frames * 1_000_000_000.0 / elapsedNs.toDouble()
                val wallFrameMs = (elapsedNs / 1_000_000.0) / frames
                val line = String.format(
                    Locale.US,
                    "fps=%.1f wall=%.2fms worldCpu=%.2fms [mask=%.2f(%d) native=%.2f terrain=%.2f(%dx%d) decals=%.2f shadows=%.2f(n=%.1f,bake=%d) sprites=%.2f(draw=%d,alloc=%d,n=%.1f,%dx%d) disp=%.2f(act=%d) bindPost=%.2f present=%.2f] canvas=%dx%d frame=%dx%d zoom=%.2f rScale=%.2f",
                    fps,
                    wallFrameMs,
                    worldTotalNs * invF,
                    maskNs * invF,
                    maskBuilds,
                    nativeRecordNs * invF,
                    terrainTotalNs * invF,
                    lastTerrainW,
                    lastTerrainH,
                    decalsNs * invF,
                    shadowsNs * invF,
                    shadowDraws.toDouble() / frames,
                    shadowBakes,
                    spritesNs * invF,
                    spriteRedraws,
                    spriteReallocs,
                    spriteCountSum.toDouble() / frames,
                    lastSpriteW,
                    lastSpriteH,
                    dispNs * invF,
                    dispActiveFrames,
                    bindPostNs * invF,
                    presentNs * invF,
                    lastCanvasW,
                    lastCanvasH,
                    lastFrameW,
                    lastFrameH,
                    lastZoom,
                    lastRenderScale,
                )
                Log.i("RWPP-Perf", line)
                runCatching { logFile.appendText("${System.currentTimeMillis()} $line\n") }
                reset(nowNs)
            }
        }

        private fun reset(nowNs: Long) {
            windowStartNs = nowNs
            frames = 0
            worldTotalNs = 0L
            maskNs = 0L
            maskBuilds = 0
            nativeRecordNs = 0L
            terrainTotalNs = 0L
            decalsNs = 0L
            shadowsNs = 0L
            shadowDraws = 0
            shadowBakes = 0
            spritesNs = 0L
            spriteRedraws = 0
            spriteReallocs = 0
            spriteCountSum = 0
            dispNs = 0L
            dispActiveFrames = 0
            bindPostNs = 0L
            presentNs = 0L
        }
    }

    fun replaces(unit: OrderableUnit) = coverage.shouldReplace(unit, active != null)

    private fun linearClamp(bitmap: Bitmap) =
        BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            filterMode = BitmapShader.FILTER_MODE_LINEAR
        }

    private fun ensureTerrainMask(map: NativeMap): TerrainMaskSnapshot? {
        // Consume any completed async whole-map mask immediately (non-blocking).
        readyMask.getAndSet(null)?.let { ready ->
            if (ready.map === map) {
                activeMask = ready
            }
        }
        val mutGen = WorldTerrainMutationRegistry.generation.get()
        val current = activeMask
        val needBuild = current == null || current.map !== map || current.mutationGen != mutGen
        if (needBuild && (requestedMaskMap !== map || requestedMaskGen != mutGen)) {
            requestedMaskMap = map
            requestedMaskGen = mutGen
            scheduleTerrainMaskBuild(map, mutGen)
        }
        return activeMask?.takeIf { it.map === map }
    }

    private fun scheduleTerrainMaskBuild(map: NativeMap, targetGen: Long) {
        if (!maskBuildRunning.compareAndSet(false, true)) return
        if (PerfProbe.enabled) PerfProbe.maskBuilds++
        WorldGraphicsAsyncWorker.submitComputeTask(Runnable {
            try {
                var buildMap = map
                var buildGen = targetGen
                while (true) {
                    val snapshot = buildWholeMapTerrainMask(buildMap, buildGen)
                    if (snapshot != null) {
                        readyMask.set(snapshot)
                    }
                    val latestMap = requestedMaskMap
                    val latestGen = requestedMaskGen
                    if (latestMap == null || (latestMap === buildMap && latestGen == buildGen)) {
                        break
                    }
                    buildMap = latestMap
                    buildGen = latestGen
                }
            } catch (_: Throwable) {
                // Keep previous valid mask on transient map reload races.
            } finally {
                maskBuildRunning.set(false)
                // Re-check if a newer mutation arrived right as we released the flag.
                val latestMap = requestedMaskMap
                val latestGen = requestedMaskGen
                val published = readyMask.get() ?: activeMask
                if (latestMap != null && (published == null || published.map !== latestMap || published.mutationGen != latestGen)) {
                    scheduleTerrainMaskBuild(latestMap, latestGen)
                }
            }
        })
    }

    private fun buildWholeMapTerrainMask(map: NativeMap, mutationGen: Long): TerrainMaskSnapshot? {
        val tilesW = map.mapWidthInTiles
        val tilesH = map.mapHeightInTiles
        val tileW = map.tileWidth
        val tileH = map.tileHeight
        if (tilesW <= 0 || tilesH <= 0 || tileW <= 0 || tileH <= 0) return null
        val layers = worldTerrainLayers(map)
        if (layers.isEmpty()) return null
        val res = AndroidLightingHelpers.wholeMapMaskResolution(tilesW, tilesH)
        if (maskWorkerMap !== map) {
            maskWorkerMap = map
            maskWorkerSampler = TerrainWaterTileSampler()
        }
        val sample = sampleWorldTerrain(
            layers = layers,
            sampler = maskWorkerSampler,
            originX = 0,
            originY = 0,
            tilesWide = tilesW,
            tilesHigh = tilesH,
            resolution = res,
            workspace = maskWorkerWorkspace,
        )
        val width = tilesW * res
        val height = tilesH * res
        val total = width * height
        val argb = IntArray(total)
        var hasLava = false
        for (i in 0 until total) {
            if (sample.lava[i] > 0.004f) hasLava = true
            argb[i] = AndroidLightingHelpers.encodeLinearTerrainMaskPixel(
                sample.coverage[i],
                sample.distances[i],
                sample.cliffs[i],
            )
        }
        val maskBmp = Bitmap.createBitmap(argb, width, height, Bitmap.Config.ARGB_8888).apply {
            setHasAlpha(false)
        }
        val lavaBmp: Bitmap?
        val lavaShader: BitmapShader
        if (hasLava) {
            val lavaBytes = ByteArray(total)
            for (i in 0 until total) {
                lavaBytes[i] = AndroidLightingHelpers.encodeLavaAlphaByte(sample.lava[i])
            }
            lavaBmp = Bitmap.createBitmap(width, height, Bitmap.Config.ALPHA_8).apply {
                copyPixelsFromBuffer(ByteBuffer.wrap(lavaBytes))
            }
            lavaShader = linearClamp(lavaBmp)
        } else {
            lavaBmp = null
            lavaShader = emptyAlphaShader
        }
        return TerrainMaskSnapshot(
            map = map,
            mutationGen = mutationGen,
            width = width,
            height = height,
            resolution = res,
            tileWidth = tileW,
            tileHeight = tileH,
            hasLava = hasLava,
            maskBitmap = maskBmp,
            terrainMaskShader = linearClamp(maskBmp),
            postMaskShaders = Array(RING_SIZE) { linearClamp(maskBmp) },
            lavaBitmap = lavaBmp,
            lavaMaskShader = lavaShader,
        )
    }

    private fun positionWorldLayer(node: RenderNode, canvas: Canvas, slice: ConnectedWorldSlice?): Boolean {
        @Suppress("DEPRECATION")
        worldMatrix.set(canvas.matrix)
        val dstLeft: Int
        val dstTop: Int
        val dstRight: Int
        val dstBottom: Int
        if (slice == null) {
            dstLeft = 0
            dstTop = 0
            dstRight = canvas.width
            dstBottom = canvas.height
        } else {
            layerBounds.set(0f, 0f, slice.width, slice.height)
            worldMatrix.mapRect(layerBounds)
            dstLeft = floor(layerBounds.left).toInt().coerceIn(0, canvas.width)
            dstTop = floor(layerBounds.top).toInt().coerceIn(0, canvas.height)
            dstRight = ceil(layerBounds.right).toInt().coerceIn(dstLeft, canvas.width)
            dstBottom = ceil(layerBounds.bottom).toInt().coerceIn(dstTop, canvas.height)
            if (dstLeft == dstRight || dstTop == dstBottom) return false
            worldMatrix.postTranslate(-dstLeft.toFloat(), -dstTop.toFloat())
        }
        val dstW = dstRight - dstLeft
        val dstH = dstBottom - dstTop
        layerDstLeft = dstLeft
        layerDstTop = dstTop
        layerDstW = dstW
        layerDstH = dstH
        // Keep visible world RenderNode at full native screen resolution so HD sprites & terrain stay razor-sharp.
        node.setPosition(0, 0, dstW, dstH)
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

        val frameStartNs = System.nanoTime()
        PerfProbe.beginFrame(frameStartNs)
        val probe = PerfProbe.enabled

        val baseScale = (engine.zoomScale * engine.renderScale).coerceAtLeast(0.001f)
        surfaceOrigin.fill(0f)
        if (slice != null) worldMatrix.mapPoints(surfaceOrigin)
        layerWorldX = engine.cameraRenderX - surfaceOrigin[0] / baseScale
        layerWorldY = engine.cameraRenderY - surfaceOrigin[1] / baseScale
        val worldScaleX = frame.width.toFloat() / layerDstW.toFloat()
        val worldScaleY = frame.height.toFloat() / layerDstH.toFloat()
        if (frame.width != layerDstW || frame.height != layerDstH) {
            worldMatrix.postScale(worldScaleX, worldScaleY)
        }
        layerBaseScale = baseScale
        layerFrameScaleX = baseScale * worldScaleX
        layerFrameScaleY = baseScale * worldScaleY

        if (probe) {
            PerfProbe.lastCanvasW = canvas.width
            PerfProbe.lastCanvasH = canvas.height
            PerfProbe.lastFrameW = frame.width
            PerfProbe.lastFrameH = frame.height
            PerfProbe.lastZoom = engine.zoomScale
            PerfProbe.lastRenderScale = engine.renderScale
        }

        val tMask = if (probe) System.nanoTime() else 0L
        val mask = ensureTerrainMask(map)
        if (probe) PerfProbe.maskNs += System.nanoTime() - tMask
        if (mask == null) {
            // Whole-map async terrain mask is building on the very first frame of a newly loaded map.
            invokeNative(); return
        }

        val recording = attempt(canvas, "prepare world recording") {
            shader = shader ?: RuntimeShader(WorldCanvasShaderSources.TERRAIN_MOBILE)
            post = post ?: RuntimeShader(WorldCanvasShaderSources.POST_MOBILE)
            frame.beginRecording()
        } ?: run { invokeNative(); return }

        time = advanceWorldLightingTime(time, delta)
        active = layer
        activeMaskForFrame = mask
        activeMapWorldW = (map.mapWidthInTiles * map.tileWidth).toFloat()
        activeMapWorldH = (map.mapHeightInTiles * map.tileHeight).toFloat()
        recordingTerrain = false
        output = canvas
        val tNative = if (probe) System.nanoTime() else 0L
        val complete = try {
            record(frame, canvas, wrapper, recording, worldMatrix) { invokeNative() }
        } finally {
            output = null
            active = null
            activeMaskForFrame = null
            recordingTerrain = false
            coverage.endDrawGame()
        }
        if (probe) PerfProbe.nativeRecordNs += System.nanoTime() - tNative
        if (!complete) {
            invokeNative(); return
        }
        val effect = if (failedWidth == canvas.width && failedHeight == canvas.height) null else {
            attempt(canvas, "bind world lighting") {
                val tSprites = if (probe) System.nanoTime() else 0L
                updateSprites(layer, engine, frame.width, frame.height, worldMatrix)
                if (probe) PerfProbe.spritesNs += System.nanoTime() - tSprites
                val tDisp = if (probe) System.nanoTime() else 0L
                val dispShader = renderDisplacementLayer(engine, wrapper, delta, frame.width, frame.height, worldMatrix)
                if (probe) {
                    PerfProbe.dispNs += System.nanoTime() - tDisp
                    if (dispShader != null) PerfProbe.dispActiveFrames++
                }
                val tBind = if (probe) System.nanoTime() else 0L
                val fx = if (dispShader != null) {
                    val dispProgram = postDisplacement ?: RuntimeShader(WorldCanvasShaderSources.POST_DISPLACEMENT_MOBILE)
                        .also { postDisplacement = it }
                    bindPostProgram(dispProgram, layer, mask, engine, frame.width, frame.height, "screenBase")
                    dispProgram.setInputShader("u_texture", dispShader)
                    dispProgram.setFloatUniform("u_offsetBy", 0.2f * engine.zoomScale)
                    RenderEffect.createRuntimeShaderEffect(dispProgram, "screenBase")
                } else {
                    bindPostProgram(post!!, layer, mask, engine, frame.width, frame.height, "u_texture")
                    RenderEffect.createRuntimeShaderEffect(post!!, "u_texture")
                }
                if (probe) PerfProbe.bindPostNs += System.nanoTime() - tBind
                fx
            }
        }
        val tPresent = if (probe) System.nanoTime() else 0L
        if (!presentScaled(frame, canvas, effect, layerDstLeft, layerDstTop, layerDstW, layerDstH)) {
            invokeNative()
        }
        if (probe) {
            val endNs = System.nanoTime()
            PerfProbe.presentNs += endNs - tPresent
            PerfProbe.endFrame(endNs, endNs - frameStartNs)
        }
    }

    fun drawMap(map: NativeMap, delta: Float, invokeNative: () -> Unit) {
        val engine = GameEngine.getInstance()
        val wrapper = engine.graphics.currentCanvas as? CanvasDirect
        val canvas = wrapper?.canvas
        val layer = active
        val mask = activeMaskForFrame
        if (layer == null || canvas == null || mask == null) {
            invokeNative(); return
        }
        val worldOutput = checkNotNull(output)
        val probe = PerfProbe.enabled
        val tTerrain = if (probe) System.nanoTime() else 0L
        val nodeW = canvas.width
        val nodeH = canvas.height
        // Keep terrain RenderNode at full native resolution so HD tilesets retain 100% sharpness.
        val terrainW = nodeW
        val terrainH = nodeH
        if (probe) {
            PerfProbe.lastTerrainW = terrainW
            PerfProbe.lastTerrainH = terrainH
        }
        val effect = attempt(worldOutput, "bind terrain materials") {
            terrainEffect(mask, terrainW, terrainH)
        }
        val terrain = layer.terrain
        val recording = if (effect == null) null else attempt(worldOutput, "begin terrain recording") {
            terrain.setPosition(0, 0, terrainW, terrainH)
            terrain.beginRecording()
        }
        @Suppress("DEPRECATION")
        terrainMatrix.set(canvas.matrix)
        val recorded = if (recording == null) {
            false
        } else {
            recordingTerrain = true
            try {
                record(terrain, worldOutput, wrapper, recording, terrainMatrix) { invokeNative() }
            } finally {
                recordingTerrain = false
            }
        }
        if (!recorded || !presentScaled(terrain, canvas, effect, 0, 0, nodeW, nodeH, worldOutput)) {
            invokeNative()
        }
        if (probe) PerfProbe.terrainTotalNs += System.nanoTime() - tTerrain
        if (failedWidth != worldOutput.width || failedHeight != worldOutput.height) {
            val tDecals = if (probe) System.nanoTime() else 0L
            attempt(worldOutput, "draw combat ground decals") { WorldCombatParticles.drawGroundDecals(engine, delta) }
            if (probe) PerfProbe.decalsNs += System.nanoTime() - tDecals
            val tShadows = if (probe) System.nanoTime() else 0L
            attempt(worldOutput, "draw projected shadows") { drawShadows(engine, canvas) }
            if (probe) PerfProbe.shadowsNs += System.nanoTime() - tShadows
        }
    }

    private fun terrainEffect(
        mask: TerrainMaskSnapshot,
        terrainW: Int,
        terrainH: Int,
    ): RenderEffect {
        val program = shader!!
        val effScaleX = layerFrameScaleX.coerceAtLeast(0.001f)
        val effScaleY = layerFrameScaleY.coerceAtLeast(0.001f)
        program.setFloatUniform("rwppSize_u_texture", terrainW.toFloat(), terrainH.toFloat())
        program.setFloatUniform("rwppWorldOrigin", layerWorldX, layerWorldY)
        program.setFloatUniform("rwppWorldPerPixel", 1f / effScaleX, 1f / effScaleY)
        program.setInputBuffer("u_terrainMask", mask.terrainMaskShader)
        program.setInputBuffer("u_lavaMask", mask.lavaMaskShader)
        program.setFloatUniform("u_maskWorldOrigin", 0f, 0f)
        program.setFloatUniform(
            "u_maskPixelScale",
            mask.resolution.toFloat() / mask.tileWidth.toFloat(),
            mask.resolution.toFloat() / mask.tileHeight.toFloat(),
        )
        program.setFloatUniform("u_mapWorldSize", activeMapWorldW, activeMapWorldH)
        program.setFloatUniform("u_cacheScale", minOf(effScaleX, effScaleY))
        program.setFloatUniform("u_time", time)
        program.setFloatUniform("u_lightStrength", WorldGraphicsEnhancements.worldLightingStrength())
        program.setFloatUniform("u_waveStrength", WorldGraphicsEnhancements.waterWaveStrength())
        program.setFloatUniform("u_wetStrength", WorldGraphicsEnhancements.wetGroundStrength())
        program.setFloatUniform(
            "u_terrainHighlights",
            if (WorldGraphicsEnhancements.surfaceHighlightsEnabled()) 1f else 0f,
        )
        program.setFloatUniform("u_skipLavaSpill", if (mask.hasLava) 0f else 1f)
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

    private fun presentScaled(
        node: RenderNode,
        canvas: Canvas,
        effect: RenderEffect?,
        dstLeft: Int,
        dstTop: Int,
        dstW: Int,
        dstH: Int,
        output: Canvas = canvas,
    ): Boolean {
        fun draw(applied: RenderEffect?): Boolean = attempt(output, "present world layer") {
            node.setRenderEffect(applied)
            val saved = canvas.save()
            try {
                canvas.setMatrix(null)
                if (dstLeft != 0 || dstTop != 0) {
                    canvas.translate(dstLeft.toFloat(), dstTop.toFloat())
                }
                if (node.width != dstW || node.height != dstH) {
                    canvas.scale(dstW.toFloat() / node.width.toFloat(), dstH.toFloat() / node.height.toFloat())
                }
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

    private fun hasVisibleDisplacementEffects(engine: GameEngine): Boolean {
        if (WorldCombatParticles.hasActiveHeatShimmers()) return true
        val pool = EffectEngine.pool ?: return false
        val limit = EffectEngine.poolActiveSize.coerceIn(0, pool.size)
        val layer3 = EffectObject.layer3
        val zoom = engine.zoomScale.coerceAtLeast(0.05f)
        val margin = 160f
        val minX = layerWorldX - margin
        val minY = layerWorldY - margin
        val maxX = layerWorldX + layerDstW / layerBaseScale + margin
        val maxY = layerWorldY + layerDstH / layerBaseScale + margin
        for (i in 0 until limit) {
            val fx = pool[i] ?: continue
            if (fx.active && fx.layer == layer3 && fx.delayedStartTimer <= 0f) {
                val attached = fx.attachedTo
                val wx = if (attached != null) fx.x + attached.x else fx.x
                val wy = (if (attached != null) fx.y + attached.y else fx.y) - fx.height
                if (wx >= minX && wx <= maxX && wy >= minY && wy <= maxY) {
                    return true
                }
            }
        }
        return false
    }

    private fun renderDisplacementLayer(
        engine: GameEngine,
        wrapper: CanvasDirect,
        delta: Float,
        frameW: Int,
        frameH: Int,
        matrix: Matrix,
    ): BitmapShader? {
        if (!hasVisibleDisplacementEffects(engine)) return null
        val (dw, dh) = AndroidLightingHelpers.computeCappedSize(
            frameW, frameH, AndroidLightingHelpers.MAX_DISPLACEMENT_LONG_EDGE,
        )
        var ring = dispRing
        if (ring == null || dispRingW != dw || dispRingH != dh || dispFrameW != frameW || dispFrameH != frameH) {
            val scaleX = frameW.toFloat() / dw.toFloat()
            val scaleY = frameH.toFloat() / dh.toFloat()
            ring = Array(RING_SIZE) {
                val bmp = Bitmap.createBitmap(dw, dh, Bitmap.Config.ARGB_8888)
                val sh = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                    filterMode = BitmapShader.FILTER_MODE_LINEAR
                    dispMatrix.setScale(scaleX, scaleY)
                    setLocalMatrix(dispMatrix)
                }
                DisplacementRingSlot(bmp, Canvas(bmp), sh)
            }
            dispRing = ring
            dispRingW = dw
            dispRingH = dh
            dispFrameW = frameW
            dispFrameH = frameH
            dispSlot = 0
        }
        dispSlot = (dispSlot + 1) % RING_SIZE
        val slot = ring[dispSlot]
        slot.canvas.setMatrix(null)
        slot.canvas.drawColor(0xff8080ff.toInt())
        dispMatrix.set(matrix)
        dispMatrix.postScale(dw.toFloat() / frameW.toFloat(), dh.toFloat() / frameH.toFloat())
        slot.canvas.setMatrix(dispMatrix)
        val prevCanvas = wrapper.canvas
        val layer3 = EffectObject.layer3
        val drawn = try {
            wrapper.canvas = slot.canvas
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
        return if (drawn > 0) slot.shader else null
    }

    private fun bindPostProgram(
        program: RuntimeShader,
        layer: Layer,
        mask: TerrainMaskSnapshot,
        engine: GameEngine,
        w: Int,
        h: Int,
        sceneInputName: String,
    ) {
        // Map whole-map mask texels directly into capped frame pixels via hardware localMatrix
        // (eliminates nested BACKGROUND RuntimeShader completely; rotated across 3 slots to avoid RT race).
        val postMaskSlot = mask.nextPostSlot
        mask.nextPostSlot = (postMaskSlot + 1) % RING_SIZE
        val postMaskShader = mask.postMaskShaders[postMaskSlot]
        val texelWorldW = mask.tileWidth.toFloat() / mask.resolution.toFloat()
        val texelWorldH = mask.tileHeight.toFloat() / mask.resolution.toFloat()
        maskLocalMatrix.setScale(texelWorldW * layerFrameScaleX, texelWorldH * layerFrameScaleY)
        maskLocalMatrix.postTranslate(-layerWorldX * layerFrameScaleX, -layerWorldY * layerFrameScaleY)
        postMaskShader.setLocalMatrix(maskLocalMatrix)

        val spriteShader = if (layer.hasSpriteCoverage) {
            layer.spriteRing?.get(layer.spriteSlot)?.shader ?: emptyAlphaShader
        } else {
            emptyAlphaShader
        }

        program.setFloatUniform("rwppSize_$sceneInputName", w.toFloat(), h.toFloat())
        program.setFloatUniform("rwppWorldOrigin", layerWorldX, layerWorldY)
        program.setFloatUniform("rwppWorldPerPixel", 1f / layerFrameScaleX, 1f / layerFrameScaleY)
        program.setInputBuffer("u_sceneMaterials", postMaskShader)
        program.setInputBuffer("u_spriteCoverage", spriteShader)
        program.setFloatUniform("u_separateSpriteCoverage", if (layer.hasSpriteCoverage) 1f else 0f)
        program.setFloatUniform("u_sunStrength", WorldGraphicsEnhancements.worldLightingStrength())
        val viewWorldW = layerDstW / layerBaseScale
        val viewWorldH = layerDstH / layerBaseScale
        program.setFloatUniform("u_worldPerUv", viewWorldW, viewWorldH)
        program.setFloatUniform("u_mapWorldSize", activeMapWorldW, activeMapWorldH)
        program.setFloatUniform(
            "u_postSSR",
            if (WorldGraphicsEnhancements.isScreenSpaceReflectionsEnabled()) 1f else 0f,
        )
        program.setFloatUniform(
            "u_postTraceSteps",
            if (WorldGraphicsEnhancements.isScreenSpaceRayTracingEnabled()) {
                WorldGraphicsEnhancements.screenSpaceRayTraceSteps().toFloat().coerceAtMost(4f)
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
            viewWorldWidth = viewWorldW,
            viewWorldHeight = viewWorldH,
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

    private fun updateSprites(layer: Layer, engine: GameEngine, frameW: Int, frameH: Int, matrix: Matrix) {
        val cameraX = engine.cameraRenderX
        val cameraY = engine.cameraRenderY
        val cameraMoved = cameraX != layer.spriteCameraX || cameraY != layer.spriteCameraY
        layer.spriteCameraX = cameraX
        layer.spriteCameraY = cameraY
        signature.reset(); signature.put(frameW); signature.put(frameH); signature.put(engine.zoomScale)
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
        if (PerfProbe.enabled) PerfProbe.spriteCountSum += count
        if (count == 0) {
            layer.hasSpriteCoverage = false
            return
        }

        val (maskW, maskH) = AndroidLightingHelpers.computeCappedSize(
            frameW, frameH, AndroidLightingHelpers.MAX_SPRITE_MASK_LONG_EDGE,
        )
        if (PerfProbe.enabled) {
            PerfProbe.lastSpriteW = maskW
            PerfProbe.lastSpriteH = maskH
        }
        var ring = layer.spriteRing
        val needsAlloc = ring == null || layer.spriteRingW != maskW || layer.spriteRingH != maskH ||
            layer.spriteFrameW != frameW || layer.spriteFrameH != frameH
        if (!needsAlloc && !cameraMoved && layer.hasSpriteCoverage && signature.matches(layer.spriteSignature)) {
            return
        }
        if (needsAlloc) {
            val upScaleX = frameW.toFloat() / maskW.toFloat()
            val upScaleY = frameH.toFloat() / maskH.toFloat()
            ring = Array(RING_SIZE) {
                val bmp = Bitmap.createBitmap(maskW, maskH, Bitmap.Config.ALPHA_8)
                val sh = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                    filterMode = BitmapShader.FILTER_MODE_LINEAR
                    spriteMatrix.setScale(upScaleX, upScaleY)
                    setLocalMatrix(spriteMatrix)
                }
                SpriteRingSlot(bmp, Canvas(bmp), sh)
            }
            layer.spriteRing = ring
            layer.spriteRingW = maskW
            layer.spriteRingH = maskH
            layer.spriteFrameW = frameW
            layer.spriteFrameH = frameH
            layer.spriteSlot = 0
            if (PerfProbe.enabled) PerfProbe.spriteReallocs++
        }
        if (PerfProbe.enabled) PerfProbe.spriteRedraws++
        layer.spriteSlot = (layer.spriteSlot + 1) % RING_SIZE
        val slot = ring[layer.spriteSlot]
        slot.bitmap.eraseColor(0)

        spriteMatrix.set(matrix)
        spriteMatrix.preScale(engine.zoomScale, engine.zoomScale)
        spriteMatrix.postScale(maskW.toFloat() / frameW.toFloat(), maskH.toFloat() / frameH.toFloat())
        slot.canvas.setMatrix(spriteMatrix)
        for (sprite in sprites) {
            val saved = slot.canvas.save()
            try {
                slot.canvas.scale(sprite.scale, sprite.scale, sprite.x, sprite.y)
                slot.canvas.rotate(sprite.angle, sprite.x, sprite.y)
                slot.canvas.drawBitmap(sprite.bitmap, sprite.source, sprite.bounds, spritePaint)
            } finally {
                slot.canvas.restoreToCount(saved)
            }
        }
        layer.hasSpriteCoverage = true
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

    private fun drainCompletedShadows() {
        while (true) {
            val item = completedShadows.poll() ?: break
            pendingShadowKeys.remove(item.first)
            bakedShadows[item.first] = item.second
        }
    }

    private fun drawShadows(engine: GameEngine, canvas: Canvas) {
        if (!drawUnitShadowsEnabled()) return
        drainCompletedShadows()
        val saved = canvas.save()
        try {
            canvas.scale(engine.zoomScale, engine.zoomScale)
            WorldSceneSprites.visible(engine) { unit ->
                if (unit.buildProgress < 1f || unit.height < -1f) return@visible
                val texture = unit.bodyImage ?: return@visible
                val bitmap = texture.bitmap ?: texture.loadedImage?.bitmap ?: return@visible
                if (bitmap.isRecycled) return@visible
                val frame = unit.getSpriteFrameRect(false)
                source.set(frame.left, frame.top, frame.right, frame.bottom)
                val sw = source.width()
                val sh = source.height()
                if (sw <= 0 || sh <= 0) return@visible

                val key = "${texture.id}:${texture.version}:${source.left}:${source.top}:$sw:$sh:${unit.isBuilding}"
                val baked = bakedShadows[key]
                if (baked == null && pendingShadowKeys.add(key)) {
                    // Copy frame pixels into a small primitive array and bake soft ALPHA_8 off-thread.
                    val clampedL = source.left.coerceIn(0, bitmap.width - 1)
                    val clampedT = source.top.coerceIn(0, bitmap.height - 1)
                    val clampedW = sw.coerceAtMost(bitmap.width - clampedL)
                    val clampedH = sh.coerceAtMost(bitmap.height - clampedT)
                    if (clampedW > 0 && clampedH > 0) {
                        val pixels = IntArray(clampedW * clampedH)
                        bitmap.getPixels(pixels, 0, clampedW, clampedL, clampedT, clampedW, clampedH)
                        val isBldg = unit.isBuilding
                        if (PerfProbe.enabled) PerfProbe.shadowBakes++
                        WorldGraphicsAsyncWorker.submitComputeTask(Runnable {
                            try {
                                val soft = AndroidLightingHelpers.bakeSoftShadowAlpha(
                                    pixels, clampedW, clampedH, isBldg,
                                )
                                val alphaBmp = Bitmap.createBitmap(soft.width, soft.height, Bitmap.Config.ALPHA_8).apply {
                                    copyPixelsFromBuffer(ByteBuffer.wrap(soft.alphaBytes))
                                }
                                completedShadows.add(key to BakedShadowEntry(alphaBmp, clampedW, clampedH, soft.pad))
                            } catch (_: Throwable) {
                                pendingShadowKeys.remove(key)
                            }
                        })
                    } else {
                        pendingShadowKeys.remove(key)
                    }
                }

                val bounds = unit.bodyScreenRect
                val offset = worldProjectedOffset(unit.radius, unit.height)
                val soft = worldShadowSoftness(unit.height)
                val alpha = (WORLD_PROJECTED_SHADOW_ALPHA * (0.92f - 0.34f * soft)).toInt().coerceIn(20, 120)
                target.set(
                    bounds.left + offset.first,
                    bounds.top + offset.second,
                    bounds.right + offset.first,
                    bounds.bottom + offset.second,
                )
                val cx = target.centerX()
                val cy = target.centerY()
                val drawAngle = unit.getDrawAngle(false)
                val spread = 1f + soft * 0.08f
                val scaleX = 1.04f * spread
                val scaleY = (if (unit.isBuilding) 1f else 0.90f) * spread

                val checkpoint = canvas.save()
                try {
                    canvas.scale(scaleX, scaleY, cx, cy)
                    if (kotlin.math.abs(drawAngle) > 0.1f) {
                        canvas.rotate(drawAngle, cx, cy)
                    }
                    if (baked != null && !baked.bitmap.isRecycled) {
                        val padX = target.width() * baked.pad.toFloat() / baked.srcW.toFloat()
                        val padY = target.height() * baked.pad.toFloat() / baked.srcH.toFloat()
                        target.inset(-padX, -padY)
                        bakedShadowPaint.color = (alpha shl 24) or 0x080D18
                        canvas.drawBitmap(baked.bitmap, null, target, bakedShadowPaint)
                    } else {
                        fallbackShadowPaint.alpha = alpha
                        canvas.drawBitmap(bitmap, source, target, fallbackShadowPaint)
                    }
                    if (PerfProbe.enabled) PerfProbe.shadowDraws++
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
            bakedShadows.clear()
            pendingShadowKeys.clear()
            completedShadows.clear()
            return
        }
        bakedShadows.clear()
        pendingShadowKeys.clear()
        completedShadows.clear()
        dispRing = null
        dispRingW = 0; dispRingH = 0; dispFrameW = 0; dispFrameH = 0
        sprites.clear()
        if (aggressive) {
            release()
        }
    }

    private fun release() {
        coverage.endDrawGame()
        if (layers.isEmpty() && shader == null && post == null && activeMask == null && failedWidth < 0) return
        for (layer in layers) {
            layer.world.discardDisplayList()
            layer.terrain.discardDisplayList()
            layer.spriteRing = null
            layer.spriteRingW = 0; layer.spriteRingH = 0
            layer.hasSpriteCoverage = false
        }
        layers.clear()
        shader = null; post = null; postDisplacement = null
        activeMask = null; readyMask.set(null)
        requestedMaskMap = null; requestedMaskGen = -1L
        dispRing = null; dispRingW = 0; dispRingH = 0; dispFrameW = 0; dispFrameH = 0
        sprites.clear()
        signature.reset()
        bakedShadows.clear(); pendingShadowKeys.clear(); completedShadows.clear()
        failedWidth = -1; failedHeight = -1
    }
}
