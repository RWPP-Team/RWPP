/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.ui
import io.github.rwpp.api.ui.hud.isHudSecondaryPress

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import io.github.rwpp.api.ui.theme.LocalRwppThemeStyle
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.corrodinggames.rts.game.units.actions.MapPingType
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.effects.EffectEngine
import com.corrodinggames.rts.gameFramework.effects.EffectObject
import com.corrodinggames.rts.gameFramework.gui.MinimapHandlerNotificationType
import io.github.rwpp.api.coroutines.GameScope
import io.github.rwpp.api.extension.MapOverlays
import io.github.rwpp.api.game.Game
import io.github.rwpp.api.logging.logger
import io.github.rwpp.config.Settings
import io.github.rwpp.game.camera.CameraConsole
import io.github.rwpp.game.camera.mapViewSpans
import io.github.rwpp.game.minimap.*
import io.github.rwpp.graphics.hudImageFromPixels
import io.github.rwpp.graphics.prepareHudTexture
import io.github.rwpp.graphics.readHudTexturePixels
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import kotlin.math.roundToInt

/** Letterbox projection shared by drawing and hit testing, including non-square maps. */
internal data class MinimapProjection(
    val worldWidth: Float,
    val worldHeight: Float,
    val width: Float,
    val height: Float
) {
    val scale = minOf(width / worldWidth.coerceAtLeast(1f), height / worldHeight.coerceAtLeast(1f))
    val left = (width - worldWidth * scale) / 2f
    val top = (height - worldHeight * scale) / 2f
    fun worldToMap(x: Float, y: Float) = Offset(left + x * scale, top + y * scale)
    fun mapToWorld(position: Offset): Offset? {
        if (scale <= 0 || position.x < left || position.y < top ||
            position.x > width - left || position.y > height - top
        ) return null
        return Offset(
            ((position.x - left) / scale).coerceIn(0f, worldWidth),
            ((position.y - top) / scale).coerceIn(0f, worldHeight)
        )
    }
}

// Frame offsets only; the strip/frame constants live in the game.minimap signals module.
internal const val MINIMAP_PING_ICON_OFFSET_Y = -0.5f
internal const val MINIMAP_PING_MARKER_OFFSET_Y = -0.7f

internal fun minimapPingMarkerFrame(type: MapPingType): Int = MINIMAP_PING_MARKER_FRAME_BASE + type.ordinal

internal fun minimapPingUnit(minimapWidth: Float, nativeMinimapWidth: Float): Float =
    minimapWidth / nativeMinimapWidth.coerceAtLeast(1f)

internal data class MinimapPingRect(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
)

/** Native pings draw from the top-left at the ping point, shifted by drawOffsetY * frame height. */
internal fun minimapPingRect(
    x: Float,
    y: Float,
    frameWidth: Float,
    frameHeight: Float,
    unit: Float,
    wobble: Float,
    drawOffsetY: Float,
): MinimapPingRect {
    val width = frameWidth * unit
    val height = frameHeight * unit
    return MinimapPingRect(
        left = x,
        top = y - MINIMAP_PING_Y_OFFSET * unit + wobble + height * drawOffsetY,
        width = width,
        height = height,
    )
}

private fun DrawScope.drawMinimapPingSprite(
    image: ImageBitmap,
    rect: MinimapPingRect,
    alpha: Float,
    colorFilter: ColorFilter? = null,
) {
    drawImage(
        image = image,
        dstOffset = IntOffset(rect.left.roundToInt(), rect.top.roundToInt()),
        dstSize = IntSize(
            rect.width.roundToInt().coerceAtLeast(1),
            rect.height.roundToInt().coerceAtLeast(1),
        ),
        alpha = alpha,
        colorFilter = colorFilter,
    )
}

private data class MinimapPingArtwork(
    val icon: ImageBitmap,
    val markers: List<ImageBitmap>,
    val frameWidth: Float,
    val frameHeight: Float,
)

/** Cache successful sprite reads per texture; retry transient failures while this HUD is active. */
@Composable
private fun rememberMinimapPingArtwork(): MinimapPingArtwork? {
    val strip = EffectEngine.strips?.getOrNull(MINIMAP_PING_STRIP) ?: return null
    val texture = strip.image ?: return null
    return produceState<MinimapPingArtwork?>(null, strip, texture, texture.version) {
        var reportedFailure = false
        do {
            value = runCatching {
                prepareHudTexture(texture)
                val rect = android.graphics.Rect()
                fun frame(index: Int): ImageBitmap {
                    EffectObject.computeFrameRect(index, strip, rect)
                    val width = rect.width().coerceAtLeast(1)
                    val height = rect.height().coerceAtLeast(1)
                    val pixels = readHudTexturePixels(texture, rect.left, rect.top, width, height, width, height)
                    return hudImageFromPixels(pixels, width, height)
                }
                MinimapPingArtwork(
                    icon = frame(MINIMAP_PING_ICON_FRAME),
                    markers = MapPingType.entries.map { type -> frame(minimapPingMarkerFrame(type)) },
                    frameWidth = strip.frameWidth.toFloat(),
                    frameHeight = strip.frameHeight.toFloat(),
                )
            }.onFailure { failure ->
                if (!reportedFailure) {
                    logger().warn("Could not read minimap ping sprites; retrying while the HUD is active", failure)
                    reportedFailure = true
                }
            }.getOrNull()
            if (value == null) delay(1_000L)
        } while (value == null)
    }.value
}

internal fun flatMinimapHeight(
    width: Float,
    consoleHeight: Float,
    reservedControlsHeight: Float,
    terrain: Size,
    compactAndroid: Boolean = false,
): Float {
    val ratio = if (terrain.width.isFinite() && terrain.height.isFinite() && terrain.width > 0f && terrain.height > 0f) {
        terrain.height / terrain.width
    } else 1f
    val share = if (compactAndroid) 3f else 4f
    return minOf(width * ratio, consoleHeight / share, consoleHeight - reservedControlsHeight).coerceAtLeast(0f)
}

@Composable
internal fun AeroMinimapPanel(
    terrain: Size,
    reservedControlsHeight: Dp,
    compactAndroid: Boolean,
    modifier: Modifier = Modifier,
    onDraw: DrawScope.() -> Unit,
) {
    val themeStyle = LocalRwppThemeStyle.current
    val shape = themeStyle.shapes.control
    val backdrop = themeStyle.panel.surfaceBottomColor ?: Color.Black
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val height = flatMinimapHeight(maxWidth.value, maxHeight.value, reservedControlsHeight.value, terrain, compactAndroid)
        Canvas(
            Modifier.fillMaxWidth().height(height.dp).clip(shape).testTag("rwpp.console.minimap").background(backdrop).then(modifier),
            onDraw = onDraw,
        )
    }
}

private data class MinimapFrame(
    val terrain: ImageBitmap,
    val terrainPixels: IntArray,
    val worldWidth: Float,
    val worldHeight: Float,
    val dots: List<MinimapDot>,
    val native: MinimapNativeSnapshot,
)

private data class MinimapCamera(val x: Float, val y: Float, val width: Float, val height: Float)

private data class MinimapDotStyle(val color: Int, val radiusDp: Float, val selected: Boolean)

private class MinimapDotBatches {
    private var dots: List<MinimapDot> = emptyList()
    private var projection: MinimapProjection? = null
    private val batches = LinkedHashMap<MinimapDotStyle, ArrayList<Offset>>()

    private var layer: ImageBitmap? = null
    private var layerDensity = 0f

    fun draw(scope: DrawScope, next: List<MinimapDot>, nextProjection: MinimapProjection) {
        if (nextProjection != projection || (dots !== next && dots != next)) {
            layer = null
            batches.clear()
            for (dot in next) {
                val style = MinimapDotStyle(dot.color, dot.radiusDp, dot.selected)
                batches.getOrPut(style, ::ArrayList).add(nextProjection.worldToMap(dot.x, dot.y))
            }
            projection = nextProjection
        }
        dots = next
        // Replaying a Skia picture normally expands every round point again on every HUD
        // redraw. Keep the unchanged marker plane separate from the live camera and pings.
        val width = nextProjection.width.roundToInt()
        val height = nextProjection.height.roundToInt()
        if (!nativeWorldCanvas || next.size < 512 || width !in 1..2048 || height !in 1..2048) {
            scope.drawBatches()
            return
        }
        val image = layer?.takeIf { layerDensity == scope.density } ?: run {
            // A picture on the render thread can still reference the previous image.
            val bitmap = ImageBitmap(width, height)
            CanvasDrawScope().draw(scope, scope.layoutDirection, androidx.compose.ui.graphics.Canvas(bitmap),
                scope.size) { drawBatches() }
            layerDensity = scope.density
            layer = bitmap
            bitmap
        }
        scope.drawImage(image)
    }

    private fun DrawScope.drawBatches() {
        for ((style, positions) in batches) if (style.selected) {
            drawPoints(positions, PointMode.Points, Color.White,
                (style.radiusDp * 2 + 1.95f).dp.toPx(), StrokeCap.Round)
        }
        for ((style, positions) in batches) {
            drawPoints(positions, PointMode.Points, Color(style.color),
                (style.radiusDp * 2).dp.toPx(), StrokeCap.Round)
        }
    }
}

@Composable
internal fun GameScreen.AeroMinimap(reservedControlsHeight: Dp, compactAndroid: Boolean) {
    val sampler = remember { NativeMinimapSampler() }
    val dotBatches = remember { MinimapDotBatches() }
    val pingArtwork = rememberMinimapPingArtwork()
    val settings = koinInject<Settings>()
    val roomOptions by koinInject<Game>().gameRoom.rwppOptions.collectAsState()
    var frame by remember { mutableStateOf<MinimapFrame?>(null) }
    val schedule = remember { MinimapRefreshSchedule() }
    val camera = remember { mutableStateOf(MinimapCamera(0f, 0f, 0f, 0f)) }
    var cameraTarget by remember { mutableStateOf<Offset?>(null) }
    var clickSignals by remember { mutableStateOf<List<MinimapSignal>>(emptyList()) }
    var clickTime by remember { mutableLongStateOf(0L) }
    OnGameUpdate {
        val engine = GameEngine.getInstance()
        val cameraWidth = CameraConsole.worldWidth(engine)
        cameraTarget?.let {
            engine.setCamera(it.x - cameraWidth / 2f, it.y - engine.viewHeight / 2f)
            engine.clampCamera()
            cameraTarget = null
        }
        val now = System.currentTimeMillis()
        clickSignals = AeroMinimapOrders.snapshot(now)
        if (clickSignals.isNotEmpty()) clickTime = now
        camera.value =
            MinimapCamera(engine.cameraWorldX, engine.cameraWorldY, cameraWidth, engine.viewHeight)
        if (schedule.unitsDue(now)) {
            val sampled = sampler.sample(engine, schedule.fogDue(now), settings.minimapUsePlayerColors)
            frame = sampled?.let { data ->
                // Pixel arrays are immutable after publication. Keep the previous ImageBitmap
                // while the sampler returns the same array; changed fog/map output gets a fresh
                // array which is copied into an owned platform image here.
                val previous = frame
                val terrain = previous?.takeIf { it.terrainPixels === data.terrainPixels }?.terrain
                    ?: hudImageFromPixels(data.terrainPixels, data.terrainWidth, data.terrainHeight)
                MinimapFrame(
                    terrain = terrain,
                    terrainPixels = data.terrainPixels,
                    worldWidth = data.worldWidth,
                    worldHeight = data.worldHeight,
                    dots = data.dots,
                    native = data.native,
                )
            }
        }
    }
    val accent = MaterialTheme.colorScheme.primary
    val themeStyle = LocalRwppThemeStyle.current
    // Cache baked minimap overlay bitmaps by identity without subscribing at AeroMinimap's composable
    // root, so territory updates never recompose AeroMinimap and unused matches pay zero cost.
    val overlayBitmapCache = remember {
        object {
            var sourceMap: Map<String, io.github.rwpp.api.extension.MapOverlayLayer>? = null
            var entries: List<Triple<ImageBitmap, Float, Float>> = emptyList()
            fun resolve(): List<Triple<ImageBitmap, Float, Float>> {
                val current = MapOverlays.layers.value
                if (current === sourceMap) return entries
                sourceMap = current
                entries = if (current.isEmpty()) emptyList() else current.values.mapNotNull { layer ->
                    val grid = layer.minimapGrid ?: return@mapNotNull null
                    val bitmap = runCatching { hudImageFromPixels(grid.cellColorsArgb, grid.columns, grid.rows) }.getOrNull()
                        ?: return@mapNotNull null
                    Triple(bitmap, grid.columns * grid.cellSize, grid.rows * grid.cellSize)
                }
                return entries
            }
        }
    }
    val terrain = frame?.let { Size(it.worldWidth, it.worldHeight) } ?: Size(1f, 1f)
    AeroMinimapPanel(terrain, reservedControlsHeight, compactAndroid, Modifier.pointerInput(isEditMode) {
                    if (!isEditMode) {
                        val touchSlop = viewConfiguration.touchSlop
                        awaitPointerEventScope {
                            fun toWorld(position: Offset): Offset? = frame?.let {
                                MinimapProjection(it.worldWidth, it.worldHeight, size.width.toFloat(), size.height.toFloat())
                                    .mapToWorld(position)
                            }
                            var down: Offset? = null
                            var dragged = false
                            var secondary = false
                            var touch = false
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val change = event.changes.firstOrNull() ?: continue
                                when (event.type) {
                                    PointerEventType.Press -> {
                                        down = change.position.takeIf { toWorld(it) != null }
                                        dragged = false
                                        secondary = isHudSecondaryPress(event)
                                        touch = change.type == PointerType.Touch
                                        change.consume()
                                    }

                                    PointerEventType.Move -> {
                                        val start = down
                                        if (start != null) {
                                            if ((change.position - start).getDistance() > touchSlop) dragged = true
                                            if (!secondary && dragged) cameraTarget = toWorld(change.position)
                                            change.consume()
                                        }
                                    }

                                    PointerEventType.Release -> {
                                        val world = if (down != null && !dragged) toWorld(change.position) else null
                                        world?.let { target ->
                                            val touchTap = touch
                                            val secondaryTap = secondary
                                            GameScope.launch {
                                                if (!issueMinimapTap(
                                                        target.x,
                                                        target.y,
                                                        touchTap,
                                                        secondaryTap
                                                    )
                                                ) cameraTarget =
                                                    target
                                            }
                                        }
                                        change.consume()
                                        down = null
                                        secondary = false
                                    }

                                    PointerEventType.Scroll -> Unit
                                    PointerEventType.Enter, PointerEventType.Exit -> Unit
                                }
                            }
                        }
                    }
                }) {
            val snapshot = frame
            if (snapshot != null) {
                val projection = MinimapProjection(snapshot.worldWidth, snapshot.worldHeight, size.width, size.height)
                if (projection.scale <= 0f) return@AeroMinimapPanel
                val extent = Size(snapshot.worldWidth * projection.scale, snapshot.worldHeight * projection.scale)
                val origin = Offset(projection.left, projection.top)
                drawImage(
                    snapshot.terrain, dstOffset = IntOffset(origin.x.roundToInt(), origin.y.roundToInt()),
                    dstSize = IntSize(
                        extent.width.roundToInt().coerceAtLeast(1),
                        extent.height.roundToInt().coerceAtLeast(1)
                    )
                )
                clipRect(origin.x, origin.y, origin.x + extent.width, origin.y + extent.height) {
                    val minimapOverlays = overlayBitmapCache.resolve()
                    for (i in minimapOverlays.indices) {
                        val (overlayBitmap, gridWorldW, gridWorldH) = minimapOverlays[i]
                        val dstW = (gridWorldW * projection.scale).roundToInt().coerceAtLeast(1)
                        val dstH = (gridWorldH * projection.scale).roundToInt().coerceAtLeast(1)
                        drawImage(
                            image = overlayBitmap,
                            dstOffset = IntOffset(origin.x.roundToInt(), origin.y.roundToInt()),
                            dstSize = IntSize(dstW, dstH),
                            filterQuality = FilterQuality.None,
                        )
                    }
                    if (snapshot.dots.size >= 64) {
                        dotBatches.draw(this, snapshot.dots, projection)
                    } else snapshot.dots.forEach { dot ->
                        val position = projection.worldToMap(dot.x, dot.y)
                        val radius = dot.radiusDp.dp.toPx()
                        drawCircle(Color(dot.color), radius, position)
                        if (dot.selected) {
                            drawCircle(Color.White, radius + 0.6.dp.toPx(), position, style = Stroke(0.75.dp.toPx()))
                        }
                    }
                    snapshot.native.projectileMarkers.forEach { marker ->
                        drawCircle(
                            Color(minimapNukeMarkerColor(marker.color, snapshot.native.notificationPulseAngle)),
                            marker.radiusFraction * minOf(extent.width, extent.height),
                            projection.worldToMap(marker.x, marker.y)
                        )
                    }
                    clickSignals.forEach { signal ->
                        val age = ((clickTime - signal.time) / 700f).coerceIn(0f, 1f)
                        val p = projection.worldToMap(signal.x, signal.y)
                        drawAeroOrderPulse(p, age, accent)
                    }
                    val view = camera.value
                    val edges = roomOptions.mapEdges
                    if (!edges.horizontal && !edges.vertical) {
                        drawRect(accent, projection.worldToMap(view.x, view.y),
                            Size(view.width * projection.scale, view.height * projection.scale), style = Stroke(1.dp.toPx()))
                    } else {
                        val xs = if (edges.horizontal && view.width >= snapshot.worldWidth) {
                            mapViewSpans(0f, snapshot.worldWidth, snapshot.worldWidth, true)
                        } else mapViewSpans(view.x, view.width, snapshot.worldWidth, edges.horizontal)
                        val ys = if (edges.vertical && view.height >= snapshot.worldHeight) {
                            mapViewSpans(0f, snapshot.worldHeight, snapshot.worldHeight, true)
                        } else mapViewSpans(view.y, view.height, snapshot.worldHeight, edges.vertical)
                        for (y in ys) for (x in xs) {
                            drawRect(accent, projection.worldToMap(x.start, y.start),
                                Size(x.length * projection.scale, y.length * projection.scale), style = Stroke(1.dp.toPx()))
                        }
                    }
                    // Preserve native X/plus alerts; unit damage adds the requested ring on that same pulse/fade.
                    snapshot.native.alerts.forEach { alert ->
                        val position = projection.worldToMap(alert.x, alert.y)
                        val scale = minimapAlertDrawScale(alert.type, alert.scaleX)
                        val halfWidth = extent.width * scale
                        val halfHeight = extent.height * scale
                        val color = Color(minimapAlertColor(alert.type, snapshot.native.notificationPulseAngle))
                        val stroke = 1.dp.toPx()
                        if (alert.type == MinimapHandlerNotificationType.unit) {
                            drawCircle(
                                color, minOf(extent.width, extent.height) * scale, position,
                                style = Stroke(1.5.dp.toPx())
                            )
                            drawLine(
                                color, Offset(position.x - halfWidth, position.y - halfHeight),
                                Offset(position.x + halfWidth, position.y + halfHeight), stroke
                            )
                            drawLine(
                                color, Offset(position.x + halfWidth, position.y - halfHeight),
                                Offset(position.x - halfWidth, position.y + halfHeight), stroke
                            )
                        } else {
                            drawLine(
                                color, Offset(position.x - halfWidth, position.y),
                                Offset(position.x + halfWidth, position.y), stroke
                            )
                            drawLine(
                                color, Offset(position.x, position.y - halfHeight),
                                Offset(position.x, position.y + halfHeight), stroke
                            )
                        }
                    }
                    // Native layer-4 pings paint on top of the minimap without clipping; the Aero
                    // canvas clips them to the panel bounds, which shaves edge pings. Accepted
                    // difference, keeps a stale ping from smearing outside the minimap.
                    snapshot.native.pings.forEach { ping ->
                        val artwork = pingArtwork ?: return@forEach
                        val marker = artwork.markers.getOrNull(ping.type.ordinal) ?: return@forEach
                        val point = projection.worldToMap(ping.x, ping.y)
                        // All pings scale from the latest observed native width so a minimap resize
                        // never leaves old pings at a different proportion than freshly spawned ones.
                        val unit = minimapPingUnit(extent.width, snapshot.native.nativeMinimapWidth)
                        val wobble = minimapPingWobble(ping.life, ping.lifeMax) * unit
                        fun rect(offsetY: Float) = minimapPingRect(
                            point.x, point.y, artwork.frameWidth, artwork.frameHeight, unit, wobble, offsetY,
                        )
                        drawMinimapPingSprite(
                            image = artwork.icon,
                            rect = rect(MINIMAP_PING_ICON_OFFSET_Y),
                            alpha = minimapPingOpacity(ping.life, ping.lifeMax),
                            // Native LightingColorFilter tints RGB only; drawImage applies paint alpha once.
                            colorFilter = if (ping.color != -1) {
                                ColorFilter.tint(Color(ping.color).copy(alpha = 1f), BlendMode.Modulate)
                            } else null,
                        )
                        drawMinimapPingSprite(
                            image = marker,
                            rect = rect(MINIMAP_PING_MARKER_OFFSET_Y),
                            alpha = minimapPingOpacity(ping.life, ping.lifeMax),
                        )
                    }
                }
                val flash = snapshot.native.borderFlashColor
                val strokeWidth = (if (flash == null) themeStyle.panel.borderWidth else 2.dp).toPx()
                val frameOutline = themeStyle.shapes.control.createOutline(size, layoutDirection, this)
                if (flash != null) {
                    drawOutline(
                        outline = frameOutline,
                        color = Color(flash),
                        style = Stroke(strokeWidth),
                    )
                } else {
                    val borderBrush = themeStyle.panel.borderBrush?.invoke(accent)
                    if (borderBrush != null) {
                        drawOutline(outline = frameOutline, brush = borderBrush, style = Stroke(strokeWidth))
                    } else {
                        drawOutline(outline = frameOutline, color = accent.copy(alpha = 0.55f), style = Stroke(strokeWidth))
                    }
                }
            }
        }
}
