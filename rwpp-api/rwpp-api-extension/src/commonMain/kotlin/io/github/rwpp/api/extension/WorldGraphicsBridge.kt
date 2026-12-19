/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.extension

import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.game.TeamColorMode
import com.corrodinggames.rts.game.map.Map as NativeMap
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.render.BitmapOrTexture
import com.corrodinggames.rts.gameFramework.render.CanvasLike
import com.corrodinggames.rts.gameFramework.render.GraphicsEngine
import com.corrodinggames.rts.gameFramework.utility.GameObjectList
import java.lang.ref.WeakReference

/** Active connected-map slice viewport geometry exposed to world graphics render hooks. */
data class ConnectedWorldSlice(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val width: Float,
    val height: Float,
    val index: Int,
)

/**
 * Core client services exposed to an optional world graphics extension without coupling the
 * extension to internal `rwpp-core-*` implementation packages.
 */
interface WorldGraphicsHost {
    fun presentationTeam(engine: GameEngine): Team?
    fun drawUnitShadowsEnabled(): Boolean
    fun visibleObjects(engine: GameEngine): GameObjectList
    fun drawNativeWorld(engine: GameEngine, canvas: CanvasLike?, frameDelta: Float)
    fun clipConnectedWorld(graphics: GraphicsEngine, bounds: RectF)
    fun currentConnectedMapSlice(): ConnectedWorldSlice?
    fun copyNativePaint(target: Paint, source: Paint)
    fun enableNativePaintFiltering(paint: Paint)
    fun <T> withFilteredPaint(original: Paint?, configure: (Paint) -> Unit, block: (Paint) -> T): T
    fun isDesktopPlatform(): Boolean
    fun isAndroidPlatform(): Boolean
}

/**
 * Optional world lighting, shader, shadow, terrain material, and combat VFX pipeline registered
 * by an extension (such as `io.github.rwpp.graphics`).
 */
interface WorldGraphicsRenderHook {
    fun isEnhancedWorldRenderingEnabled(): Boolean
    fun drawWorld(engine: GameEngine, canvas: Any?, frameDelta: Float, invokeNative: () -> Unit)
    fun drawMap(map: NativeMap, frameDelta: Float, invokeNative: () -> Unit)
    fun replacesNativeProjectedShadow(unit: OrderableUnit): Boolean
    fun onAfterEffectLayer(engine: GameEngine, frameDelta: Float, layer: Int)
    fun hasCustomDisplacementEffects(): Boolean = false
    fun onMemoryPressure(aggressive: Boolean = false) = Unit
}

/**
 * Optional draw-time HD texture replacement hook registered by an extension.
 * All `draw*` methods return `true` when they drew the replacement and the caller should cancel
 * the original native draw call.
 */
interface WorldTextureOverrideHook {
    fun onVanillaDrawableLoaded(resId: Int, texture: BitmapOrTexture)
    fun onAssetTextureLoaded(path: String, texture: BitmapOrTexture) = Unit
    fun onTeamColorVariantsCreated(
        source: BitmapOrTexture,
        mode: TeamColorMode,
        variants: Array<BitmapOrTexture>,
    ) = Unit
    fun onMemoryPressure(aggressive: Boolean = false) = Unit

    fun drawRotated(
        graphics: GraphicsEngine,
        texture: BitmapOrTexture,
        x: Float,
        y: Float,
        angle: Float,
        paint: Paint?,
    ): Boolean

    fun drawTopLeft(
        graphics: GraphicsEngine,
        texture: BitmapOrTexture,
        x: Float,
        y: Float,
        paint: Paint?,
    ): Boolean

    fun drawCentered(
        graphics: GraphicsEngine,
        texture: BitmapOrTexture,
        x: Float,
        y: Float,
        paint: Paint?,
    ): Boolean

    fun drawRect(
        graphics: GraphicsEngine,
        texture: BitmapOrTexture,
        source: Rect,
        destination: Rect,
        paint: Paint?,
    ): Boolean

    fun drawRectF(
        graphics: GraphicsEngine,
        texture: BitmapOrTexture,
        source: Rect,
        destination: RectF,
        paint: Paint?,
    ): Boolean

    fun drawSoftware(
        graphics: GraphicsEngine,
        texture: BitmapOrTexture,
        source: Rect,
        destination: Rect,
        paint: Paint?,
    ): Boolean
}

/**
 * Lock-free runtime bridge between the unified RWPP client (`io.github.rwpp`) and an optional
 * graphics/shaders/HD-textures extension (`io.github.rwpp.graphics`).
 */
object WorldGraphicsBridge {
    private val lock = Any()
    private val recordedDrawables = LinkedHashMap<Int, WeakReference<BitmapOrTexture>>()
    private val recordedAssets = LinkedHashMap<String, WeakReference<BitmapOrTexture>>()

    @Volatile
    var host: WorldGraphicsHost? = null

    @Volatile
    var renderHook: WorldGraphicsRenderHook? = null
        private set

    @Volatile
    var textureHook: WorldTextureOverrideHook? = null
        private set

    fun registerRenderHook(hook: WorldGraphicsRenderHook): AutoCloseable {
        synchronized(lock) {
            renderHook = hook
        }
        return AutoCloseable {
            synchronized(lock) {
                if (renderHook === hook) renderHook = null
            }
        }
    }

    fun registerTextureHook(hook: WorldTextureOverrideHook): AutoCloseable {
        val replayDrawables: List<Pair<Int, BitmapOrTexture>>
        val replayAssets: List<Pair<String, BitmapOrTexture>>
        synchronized(lock) {
            textureHook = hook
            recordedDrawables.values.removeAll { it.get() == null }
            recordedAssets.values.removeAll { it.get() == null }
            replayDrawables = recordedDrawables.mapNotNull { (id, ref) -> ref.get()?.let { id to it } }
            replayAssets = recordedAssets.mapNotNull { (path, ref) -> ref.get()?.let { path to it } }
        }
        for ((resId, texture) in replayDrawables) {
            hook.onVanillaDrawableLoaded(resId, texture)
        }
        for ((path, texture) in replayAssets) {
            hook.onAssetTextureLoaded(path, texture)
        }
        return AutoCloseable {
            synchronized(lock) {
                if (textureHook === hook) textureHook = null
            }
        }
    }

    /** Only retain built-in vanilla asset paths so large user mods are never pinned in memory after unload/reload. */
    private fun isRecordableVanillaAsset(path: String): Boolean {
        val normalized = path.replace('\\', '/').trimStart('/').lowercase()
        return normalized.startsWith("assets/units/") ||
            normalized.startsWith("assets/tilesets/") ||
            normalized.startsWith("units/") ||
            normalized.startsWith("tilesets/")
    }

    fun onVanillaDrawableLoaded(resId: Int, texture: BitmapOrTexture?) {
        if (texture == null) return
        val hook = synchronized(lock) {
            if (recordedDrawables.size < 512 || recordedDrawables.containsKey(resId)) {
                recordedDrawables[resId] = WeakReference(texture)
            }
            textureHook
        }
        hook?.onVanillaDrawableLoaded(resId, texture)
    }

    fun onAssetTextureLoaded(path: String?, texture: BitmapOrTexture?) {
        if (path.isNullOrBlank() || texture == null) return
        val hook = synchronized(lock) {
            if (isRecordableVanillaAsset(path) && (recordedAssets.size < 1024 || recordedAssets.containsKey(path))) {
                recordedAssets[path] = WeakReference(texture)
            }
            textureHook
        }
        hook?.onAssetTextureLoaded(path, texture)
    }

    /** Invoked on Android memory trim, before large mod loads, and when leaving a match. */
    fun trimMemory(aggressive: Boolean = false) {
        synchronized(lock) {
            recordedDrawables.values.removeAll { it.get() == null }
            recordedAssets.values.removeAll { it.get() == null }
        }
        val currentRender = renderHook
        val currentTexture = textureHook
        runCatching { currentTexture?.onMemoryPressure(aggressive) }
        runCatching { currentRender?.onMemoryPressure(aggressive) }
    }

    fun onTeamColorVariantsCreated(
        source: BitmapOrTexture,
        mode: TeamColorMode,
        variants: Array<BitmapOrTexture>,
    ) {
        textureHook?.onTeamColorVariantsCreated(source, mode, variants)
    }

    fun isEnhancedWorldRenderingEnabled(): Boolean =
        renderHook?.isEnhancedWorldRenderingEnabled() == true

    fun hasCustomDisplacementEffects(): Boolean =
        renderHook?.hasCustomDisplacementEffects() == true

    fun clearForTesting() {
        synchronized(lock) {
            renderHook = null
            textureHook = null
            recordedDrawables.clear()
            recordedAssets.clear()
        }
    }
}
