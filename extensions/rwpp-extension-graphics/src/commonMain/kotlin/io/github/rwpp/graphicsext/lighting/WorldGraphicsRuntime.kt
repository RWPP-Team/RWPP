/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphicsext.lighting

import android.graphics.Paint
import android.graphics.RectF
import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.game.map.Map as NativeMap
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.Unit as NativeUnit
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.render.BitmapOrTexture
import com.corrodinggames.rts.gameFramework.render.CanvasLike
import com.corrodinggames.rts.gameFramework.render.GraphicsEngine
import com.corrodinggames.rts.gameFramework.utility.GameObjectList
import io.github.rwpp.api.extension.WorldGraphicsBridge
import io.github.rwpp.api.extension.WorldGraphicsRenderHook
import io.github.rwpp.graphicsext.GraphicsExtensionSettings
import io.github.rwpp.graphicsext.textures.WorldHdTextures

internal expect fun drawNativeWorldBackend(
    engine: GameEngine,
    canvas: Any?,
    frameDelta: Float,
    invokeNative: () -> Unit,
)

internal expect fun drawNativeMapBackend(
    map: NativeMap,
    frameDelta: Float,
    invokeNative: () -> Unit,
)

internal expect fun replacesNativeProjectedShadowBackend(unit: OrderableUnit): Boolean
internal expect fun configureSmoothVfxAtlasTexture(graphics: GraphicsEngine, texture: BitmapOrTexture)
internal expect fun canShareVfxAtlasGraphics(cached: GraphicsEngine?, current: GraphicsEngine): Boolean
internal expect fun applyParticleTintPaint(
    paint: Paint,
    argb: Int,
    untinted: Boolean,
    androidFilterLookup: (Int) -> android.graphics.ColorFilter?,
)
internal expect fun loadHdTextureFromResource(graphics: GraphicsEngine?, resourcePath: String): BitmapOrTexture?
internal expect fun enableCrispMipmapsForTexture(
    graphics: GraphicsEngine?,
    texture: BitmapOrTexture?,
    maxMipLevel: Int = 4,
    preserveSilhouette: Boolean = true,
)
internal expect fun trimWorldGraphicsBackendMemory(aggressive: Boolean)
internal expect fun isPaintAlreadySmooth(paint: Paint): Boolean
internal expect fun drawAndroidWrappedFastPath(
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
): Boolean

internal object WorldGraphicsEnhancements {
    internal fun isEnhancedWorldRenderingEnabled(): Boolean = GraphicsExtensionSettings.enhancedWorldRendering
    internal fun isHdRedrawnTexturesEnabled(): Boolean = GraphicsExtensionSettings.hdRedrawnTextures
    internal fun isHdTerrainTilesetsEnabled(): Boolean = GraphicsExtensionSettings.hdTerrainTilesets
    internal fun isScreenSpaceReflectionsEnabled(): Boolean = GraphicsExtensionSettings.worldScreenSpaceReflections
    internal fun isScreenSpaceRayTracingEnabled(): Boolean = GraphicsExtensionSettings.worldScreenSpaceRayTracing
    internal fun screenSpaceRayTraceSteps(): Int = GraphicsExtensionSettings.worldRayTraceSteps.coerceIn(2, 8)
    internal fun worldLightingStrength(): Float = GraphicsExtensionSettings.worldLightingStrength.coerceIn(0f, 3f)
    internal fun waterWaveStrength(): Float = GraphicsExtensionSettings.worldWaterWaveStrength.coerceIn(0f, 1.5f)
    internal fun surfaceHighlightsEnabled(): Boolean = GraphicsExtensionSettings.worldSurfaceHighlights
    internal fun dynamicBloomEnabled(): Boolean = GraphicsExtensionSettings.worldDynamicBloom
    internal fun wetGroundStrength(): Float = GraphicsExtensionSettings.worldWetGroundStrength.coerceIn(0f, 2f)
    internal fun dynamicLightsEnabled(): Boolean = GraphicsExtensionSettings.worldDynamicLights
    internal fun combatParticlesEnabled(): Boolean = GraphicsExtensionSettings.worldCombatParticles

    internal fun atmosphereMoodCode(): Float = when (GraphicsExtensionSettings.worldAtmospherePreset) {
        "GoldenHour" -> 1f
        "Overcast" -> 2f
        "NightOps" -> 3f
        else -> 0f
    }

    internal fun weatherModeCode(): Float = when (GraphicsExtensionSettings.worldWeatherMode) {
        "Clouds" -> 1f
        "Rain" -> 2f
        "Snow" -> 3f
        "Embers" -> 4f
        else -> 0f
    }
}

internal object WorldGraphicsRenderBackend : WorldGraphicsRenderHook {
    override fun isEnhancedWorldRenderingEnabled(): Boolean =
        WorldGraphicsEnhancements.isEnhancedWorldRenderingEnabled()

    override fun drawWorld(
        engine: GameEngine,
        canvas: Any?,
        frameDelta: Float,
        invokeNative: () -> Unit,
    ) = drawNativeWorldBackend(engine, canvas, frameDelta, invokeNative)

    override fun drawMap(
        map: NativeMap,
        frameDelta: Float,
        invokeNative: () -> Unit,
    ) {
        WorldHdTextures.consumePendingTerrainRefresh(map)
        drawNativeMapBackend(map, frameDelta, invokeNative)
    }

    override fun replacesNativeProjectedShadow(unit: OrderableUnit): Boolean =
        replacesNativeProjectedShadowBackend(unit)

    override fun onAfterEffectLayer(engine: GameEngine, frameDelta: Float, layer: Int) {
        if (layer == 2) {
            WorldCombatParticles.drawWorldParticles(engine, frameDelta)
        }
    }

    override fun hasCustomDisplacementEffects(): Boolean =
        WorldCombatParticles.hasActiveHeatShimmers()

    override fun onMemoryPressure(aggressive: Boolean) {
        trimWorldGraphicsBackendMemory(aggressive)
    }
}

internal fun drawUnitShadowsEnabled(): Boolean =
    WorldGraphicsBridge.host?.drawUnitShadowsEnabled() ?: true

internal fun clipNativeConnectedWorld(graphics: GraphicsEngine, bounds: RectF) {
    val host = WorldGraphicsBridge.host
    if (host != null) host.clipConnectedWorld(graphics, bounds) else graphics.clipRect(bounds)
}

internal fun invokeNativeWorld(engine: GameEngine, canvas: Any?, frameDelta: Float) {
    val host = WorldGraphicsBridge.host
    if (host != null) {
        host.drawNativeWorld(engine, canvas as CanvasLike?, frameDelta)
    }
}

internal fun visibleWorldObjects(engine: GameEngine): GameObjectList? =
    WorldGraphicsBridge.host?.visibleObjects(engine)

internal fun enableNativePaintFilteringViaHost(paint: Paint) {
    val host = WorldGraphicsBridge.host
    if (host != null) host.enableNativePaintFiltering(paint) else paint.setFilterBitmap(true)
}

internal fun <T> withFilteredPaintViaHost(
    original: Paint?,
    configure: (Paint) -> Unit,
    block: (Paint) -> T,
): T {
    val host = WorldGraphicsBridge.host
    if (host != null) return host.withFilteredPaint(original, configure, block)
    val copy = if (original == null) Paint() else Paint(original)
    configure(copy)
    return block(copy)
}

internal data class NativeWorldFrame(val engine: GameEngine, val map: NativeMap, val viewer: Team) {
    fun sameWorld(other: NativeWorldFrame): Boolean =
        engine === other.engine && map === other.map && viewer === other.viewer
}

internal fun nativeWorldFrame(engine: GameEngine?): NativeWorldFrame? {
    if (engine == null || GameEngine.getInstance() !== engine || !engine.gameLoopActive) return null
    val map = engine.map ?: return null
    if (!map.mapLoaded) return null
    val viewer = WorldGraphicsBridge.host?.presentationTeam(engine) ?: engine.playerTeam ?: return null
    return NativeWorldFrame(engine, map, viewer)
}

internal fun nativeUnitVisible(
    world: NativeWorldFrame,
    unit: NativeUnit,
    viewer: Team = world.viewer,
): Boolean {
    val engine = world.engine
    return GameEngine.getInstance() === engine && synchronized(engine.gameUpdateLock) {
        val currentViewer = WorldGraphicsBridge.host?.presentationTeam(engine) ?: engine.playerTeam
        currentViewer === world.viewer && engine.map === world.map &&
            engine.gameLoopActive && world.map.mapLoaded && nativeUnitVisibleInFrame(world, unit, viewer)
    }
}

internal fun nativeUnitVisibleInFrame(
    world: NativeWorldFrame,
    unit: NativeUnit,
    viewer: Team = world.viewer,
): Boolean {
    if (unit.team == null || unit.removed || !unit.x.isFinite() || !unit.y.isFinite()) return false
    val map = world.map
    val fog = viewer.fogGrid
    if ((unit.team !== viewer || unit.attachedToUnit != null) && map.fogOfWarEnabled && fog != null) {
        map.pixelToTileCoords(unit.x, unit.y)
        val x = map.fogRevealTileX
        val y = map.fogRevealTileY
        if (map.isTileInBounds(x, y) && fog.getOrNull(x)?.getOrNull(y) == null) return false
    }
    return unit.isVisibleToTeam(viewer)
}
