/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphics

import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.game.map.Map as NativeMap
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.render.BitmapOrTexture
import com.corrodinggames.rts.gameFramework.render.CanvasLike
import com.corrodinggames.rts.gameFramework.render.GraphicsEngine
import com.corrodinggames.rts.gameFramework.utility.GameObjectList
import io.github.rwpp.AppContext
import io.github.rwpp.api.extension.ConnectedWorldSlice
import io.github.rwpp.api.extension.WorldGraphicsBridge
import io.github.rwpp.api.extension.WorldGraphicsHost
import io.github.rwpp.appKoin
import io.github.rwpp.config.Settings
import io.github.rwpp.game.camera.ConnectedMapDraw
import io.github.rwpp.game.replay.aeroPresentationTeam
import io.github.rwpp.logic.GameVisualSettings

internal expect fun clipNativeConnectedWorld(graphics: GraphicsEngine, bounds: RectF)

internal fun GameEngine.isMultiplayerWorld(): Boolean =
    networkEngine?.let { it.networked && !it.singlePlayerServer } == true

internal object WorldTextureFrame {
    fun useSmoothing(requested: Boolean, multiplayer: Boolean): Boolean = requested && !multiplayer

    private val filtered = ThreadLocal.withInitial { false }
    fun isFiltered(): Boolean = filtered.get() == true
    fun <T> draw(smooth: Boolean, block: () -> T): T {
        val previous = filtered.get()
        filtered.set(smooth)
        return try {
            block()
        } finally {
            filtered.set(previous)
        }
    }
}

internal data class WorldRenderFlagState(
    val extraShadows: Boolean,
    val fancyWater: Boolean,
    val clouds: Boolean,
    val antiAlias: Boolean,
)

private object ClientWorldGraphicsHost : WorldGraphicsHost {
    override fun presentationTeam(engine: GameEngine): Team? = aeroPresentationTeam(engine)

    override fun drawUnitShadowsEnabled(): Boolean = GameVisualSettings.get()?.drawUnitShadows != false

    override fun visibleObjects(engine: GameEngine): GameObjectList =
        (engine as NativeWorldAccess).rwppVisibleObjects()

    override fun drawNativeWorld(engine: GameEngine, canvas: CanvasLike?, frameDelta: Float) =
        invokeNativeWorld(engine, canvas, frameDelta)

    override fun clipConnectedWorld(graphics: GraphicsEngine, bounds: RectF) =
        clipNativeConnectedWorld(graphics, bounds)

    override fun currentConnectedMapSlice(): ConnectedWorldSlice? {
        val slice = ConnectedMapDraw.currentSlice ?: return null
        return ConnectedWorldSlice(
            left = slice.left,
            top = slice.top,
            right = slice.right,
            bottom = slice.bottom,
            width = slice.width,
            height = slice.height,
            index = ConnectedMapDraw.sliceIndex,
        )
    }

    override fun copyNativePaint(target: Paint, source: Paint) =
        io.github.rwpp.graphics.copyNativePaint(target, source)

    override fun enableNativePaintFiltering(paint: Paint) =
        io.github.rwpp.graphics.enableNativePaintFiltering(paint)

    override fun <T> withFilteredPaint(original: Paint?, configure: (Paint) -> Unit, block: (Paint) -> T): T =
        WorldFilteredPaints.draw(original, configure = configure, block = block)

    override fun isDesktopPlatform(): Boolean = runCatching { appKoin.get<AppContext>().isDesktop() }.getOrDefault(false)

    override fun isAndroidPlatform(): Boolean = runCatching { appKoin.get<AppContext>().isAndroid() }.getOrDefault(false)
}

/** Shared lifetime logic for native world draws; delegates optional lighting/HD hooks to [WorldGraphicsBridge]. */
internal object WorldGraphicsEnhancements {
    @Volatile
    private var cachedSettings: Settings? = null

    private fun settings(): Settings = cachedSettings ?: synchronized(this) {
        cachedSettings ?: appKoin.get<Settings>().also { cachedSettings = it }
    }

    internal fun installBridgeHost() {
        WorldGraphicsBridge.host = ClientWorldGraphicsHost
    }

    internal fun <T> withWorldQualityFlags(
        enhanced: Boolean,
        smoothTextures: Boolean,
        read: () -> WorldRenderFlagState,
        write: (WorldRenderFlagState) -> Unit,
        draw: () -> T,
    ): T {
        if (!enhanced && !smoothTextures) return draw()
        val original = read()
        val quality = original.copy(
            extraShadows = original.extraShadows || enhanced,
            fancyWater = original.fancyWater || enhanced,
            clouds = original.clouds,
            antiAlias = original.antiAlias || enhanced || smoothTextures,
        )
        return try {
            write(quality)
            draw()
        } finally {
            write(original)
        }
    }

    internal fun <T> withNativeWorldQuality(
        engine: GameEngine,
        enhanced: Boolean,
        smoothTextures: Boolean,
        draw: () -> T,
    ): T {
        val nativeSettings = engine.settings
        return withWorldQualityFlags(
            enhanced = enhanced,
            smoothTextures = smoothTextures,
            read = {
                WorldRenderFlagState(
                    extraShadows = nativeSettings.renderExtraShadows,
                    fancyWater = nativeSettings.renderFancyWater,
                    clouds = nativeSettings.renderClouds,
                    antiAlias = nativeSettings.renderAntiAlias,
                )
            },
            write = { flags ->
                nativeSettings.renderExtraShadows = flags.extraShadows
                nativeSettings.renderFancyWater = flags.fancyWater
                nativeSettings.renderClouds = flags.clouds
                nativeSettings.renderAntiAlias = flags.antiAlias
            },
            draw = draw,
        )
    }

    internal fun <T> withSmoothWorldTexture(paint: Paint, enabled: Boolean, draw: (Paint) -> T): T =
        if (enabled) WorldFilteredPaints.draw(paint, block = draw) else draw(paint)

    internal fun withEnhancedWorldDraw(engine: Any, canvas: Any?, frameDelta: Float) {
        if (WorldGraphicsBridge.host == null) installBridgeHost()
        val gameEngine = engine as GameEngine
        val currentSettings = settings()
        val hook = WorldGraphicsBridge.renderHook
        val enhanced = hook?.isEnhancedWorldRenderingEnabled() == true
        val smooth = WorldTextureFrame.useSmoothing(currentSettings.smoothGameTextures, gameEngine.isMultiplayerWorld())
        withNativeWorldQuality(gameEngine, enhanced, smooth) {
            WorldTextureFrame.draw(smooth) {
                if (hook != null) {
                    hook.drawWorld(gameEngine, canvas, frameDelta) {
                        invokeNativeWorld(engine, canvas, frameDelta)
                    }
                } else {
                    invokeNativeWorld(engine, canvas, frameDelta)
                }
            }
        }
    }

    internal fun drawNativeMap(map: NativeMap, frameDelta: Float) {
        val hook = WorldGraphicsBridge.renderHook
        if (hook != null) {
            hook.drawMap(map, frameDelta) { map.drawMap(frameDelta) }
        } else {
            map.drawMap(frameDelta)
        }
    }

    internal fun replacesNativeProjectedShadow(unit: OrderableUnit): Boolean =
        WorldGraphicsBridge.renderHook?.replacesNativeProjectedShadow(unit) == true

    internal fun drawFilteredMapTile(
        graphics: GraphicsEngine,
        texture: BitmapOrTexture,
        source: Rect,
        destination: RectF,
        paint: Paint,
    ) {
        // MapLayer selects its own UniquePaint for ground, overlay and zoom level.
        // Never override it during multiplayer or while building tiles outside a world draw.
        if (!WorldTextureFrame.isFiltered() ||
            graphics.currentCanvas is com.corrodinggames.rts.gameFramework.render.CanvasDirect
        ) {
            graphics.drawImage(texture, source, destination, paint)
            return
        }
        withSmoothWorldTexture(paint, enabled = true) { filtered ->
            graphics.drawImage(texture, source, destination, filtered)
        }
    }
}
