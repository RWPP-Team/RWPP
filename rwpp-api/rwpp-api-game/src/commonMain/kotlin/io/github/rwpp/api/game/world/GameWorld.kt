/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.game.world

import com.corrodinggames.rts.game.Projectile
import com.corrodinggames.rts.gameFramework.effects.EffectEmitter
import com.corrodinggames.rts.gameFramework.effects.EffectObject

/**
 * Public gameplay/world mutation API for spawning visual effects, spawning projectiles,
 * and modifying live map terrain and fog.
 *
 * Unlike [io.github.rwpp.api.game.sandbox.SandboxEditor], [GameWorld] is available across all
 * game modes (extensions, custom modes, survival, sandbox, desktop, Android, and dedicated server).
 * All suspending operations serialize onto [io.github.rwpp.api.coroutines.GameMainDispatcher].
 *
 * Extensions can obtain the active service via `appKoin.get<GameWorld>()`, `game.world`,
 * or [GameWorlds.current].
 */
interface GameWorld {
    // -------------------------------------------------------------------------
    // Effects (特效)
    // -------------------------------------------------------------------------

    /** Spawns a native visual particle effect configured by [spec]. */
    suspend fun spawnEffect(spec: WorldEffectSpec): EffectObject?

    /** Spawns a line/beam visual effect between two 3D world points. */
    suspend fun spawnLineEffect(
        x1: Float,
        y1: Float,
        height1: Float = 0f,
        x2: Float,
        y2: Float,
        height2: Float = 0f,
        color: Int? = null,
        alpha: Float? = null,
        life: Float? = null,
        scaleFrom: Float? = null,
        scaleTo: Float? = null,
    ): EffectObject?

    /**
     * Spawns a custom mod `EffectTemplate` declared on the unit type [unitTypeName]
     * (for example `CUSTOM:myEffect` or a built-in template name recognized by `parseEffectTemplate`).
     */
    suspend fun spawnCustomUnitEffect(
        unitTypeName: String,
        effectName: String,
        x: Float,
        y: Float,
        height: Float = 0f,
        direction: Float = 0f,
        attachToUnitId: Long? = null,
        drawLayer: Short = 2,
    ): EffectObject?

    /** Spawns a persistent native smoke or fire [EffectEmitter] at world coordinates `([x], [y])`. */
    suspend fun spawnEffectEmitter(
        kind: WorldEmitterKind,
        x: Float,
        y: Float,
        height: Float = 0f,
        life: Float? = null,
        colorOverride: Int? = null,
    ): EffectEmitter?

    /** Places a ground crater / scorch decal at world coordinates `([x], [y])`. */
    suspend fun spawnScorchMark(
        x: Float,
        y: Float,
        type: WorldScorchMarkType = WorldScorchMarkType.NORMAL,
    ): Boolean

    // -------------------------------------------------------------------------
    // Projectiles (抛射体)
    // -------------------------------------------------------------------------

    /**
     * Spawns a native [Projectile] configured by [spec], supporting unit targets, static coordinate
     * targets, nuclear strikes, custom mod `ProjectileTemplate` definitions, and damage/kinematic
     * overrides.
     */
    suspend fun spawnProjectile(spec: WorldProjectileSpec): Projectile?

    // -------------------------------------------------------------------------
    // Terrain & Map (改变地形)
    // -------------------------------------------------------------------------

    /** Converts world pixel coordinates to `(tileX, tileY)` on the active map, or `null` if out of bounds. */
    suspend fun worldToTile(worldX: Float, worldY: Float): Pair<Int, Int>?

    /** Converts `(tileX, tileY)` to centered world pixel coordinates, or `null` if out of bounds. */
    suspend fun tileToWorldCenter(tileX: Int, tileY: Int): Pair<Float, Float>?

    /** Reads tile metadata and passability flags at `([tileX], [tileY])` on [layer]. */
    suspend fun getTileInfo(
        tileX: Int,
        tileY: Int,
        layer: WorldMapLayer = WorldMapLayer.GROUND,
    ): WorldTileInfo?

    /**
     * Paints auto-tiled terrain using native `TerrainTiler` at world coordinates `([worldX], [worldY])`,
     * refreshing map render buffers and pathing costs.
     */
    suspend fun paintTerrain(brush: WorldTerrainBrush, worldX: Float, worldY: Float): Boolean

    /**
     * Paints a circular brush of [radiusTiles] (in tiles; `0` paints a single tile) centered on
     * `([worldX], [worldY])` using native `TerrainTiler`. Returns the number of tiles painted.
     */
    suspend fun paintTerrainArea(
        brush: WorldTerrainBrush,
        worldX: Float,
        worldY: Float,
        radiusTiles: Int = 0,
    ): Int

    /**
     * Sets or clears a single map tile on [WorldTileMutation.layer] and optionally refreshes render
     * buffers and pathing costs.
     */
    suspend fun setTile(mutation: WorldTileMutation, refreshMap: Boolean = true): Boolean

    /**
     * Applies a batch of tile mutations across map layers, performing a single buffer and pathing
     * refresh at the end. Returns the number of tiles updated.
     */
    suspend fun setTiles(
        mutations: List<WorldTileMutation>,
        refreshPathing: Boolean = true,
        refreshBuffers: Boolean = true,
    ): Int

    /**
     * Updates passability/terrain flags on a ground tile by cloning its `MapTile` into a dedicated
     * unique tile entry (leaving other map cells untouched) and optionally rebuilding pathing costs.
     */
    suspend fun setTileProperties(
        edit: WorldTilePropertyEdit,
        refreshPathing: Boolean = true,
    ): Boolean

    /** Rebuilds cached map layer buffers, pathing costs, and minimap dirty state after batched edits. */
    suspend fun refreshTerrain(
        refreshPathing: Boolean = true,
        refreshBuffers: Boolean = true,
    ): Boolean

    /** Reveals fog of war for [teamId] (or all teams when `null`) around world coordinates `([worldX], [worldY])`. */
    suspend fun revealFog(
        worldX: Float,
        worldY: Float,
        radiusTiles: Int,
        teamId: Int? = null,
        soft: Boolean = false,
    ): Boolean
}

/**
 * Global runtime bridge for [GameWorld], mirroring [io.github.rwpp.api.game.sandbox.SandboxEditors].
 */
object GameWorlds {
    @Volatile
    var current: GameWorld? = null
        private set

    fun register(world: GameWorld) {
        current = world
    }

    fun clear(world: GameWorld? = null) {
        if (world == null || current === world) current = null
    }

    fun require(): GameWorld =
        current ?: error("GameWorld runtime is not registered")
}
