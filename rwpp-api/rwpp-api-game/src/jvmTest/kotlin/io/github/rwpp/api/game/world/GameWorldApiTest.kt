/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */

package io.github.rwpp.api.game.world

import com.corrodinggames.rts.game.Projectile
import com.corrodinggames.rts.gameFramework.effects.EffectEmitter
import com.corrodinggames.rts.gameFramework.effects.EffectObject
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class GameWorldApiTest {
    @Test
    fun effectSpecValidatesFiniteCoordinatesAndRanges() {
        assertTrue(WorldEffectSpec(x = 120f, y = 240f, preset = WorldEffectPreset.EXPLOSION).isValid())
        assertTrue(
            WorldEffectSpec(
                x = 10f,
                y = 20f,
                height = 5f,
                preset = WorldEffectPreset.SHOCKWAVE,
                alpha = 0.8f,
                scaleFrom = 1f,
                scaleTo = 2.5f,
                life = 45f,
            ).isValid()
        )
        assertFalse(WorldEffectSpec(x = Float.NaN, y = 10f).isValid())
        assertFalse(WorldEffectSpec(x = 10f, y = Float.POSITIVE_INFINITY).isValid())
        assertFalse(WorldEffectSpec(x = 10f, y = 20f, scaleFrom = 0f).isValid())
        assertFalse(WorldEffectSpec(x = 10f, y = 20f, life = -1f).isValid())
        assertFalse(WorldEffectSpec(x = 10f, y = 20f, alpha = -0.1f).isValid())
    }

    @Test
    fun projectileSpecRequiresTargetAndFiniteParameters() {
        assertTrue(WorldProjectileSpec(x = 0f, y = 0f, targetX = 100f, targetY = 200f, directDamage = 50f).isValid())
        assertTrue(WorldProjectileSpec(x = 0f, y = 0f, targetUnitId = 42L, speed = 8f).isValid())
        assertFalse(WorldProjectileSpec(x = 0f, y = 0f).isValid())
        assertFalse(WorldProjectileSpec(x = 0f, y = 0f, targetX = Float.NaN, targetY = 50f).isValid())
        assertFalse(WorldProjectileSpec(x = 0f, y = 0f, targetX = 50f, targetY = 50f, speed = -1f).isValid())
        assertFalse(WorldProjectileSpec(x = 0f, y = 0f, targetX = 50f, targetY = 50f, areaRadius = -5f).isValid())
        assertFalse(WorldProjectileSpec(x = 0f, y = 0f, targetX = 50f, targetY = 50f, lifeTimer = 0f).isValid())
    }

    @Test
    fun gameWorldsRegistryLifecycle() {
        val previous = GameWorlds.current
        try {
            GameWorlds.clear()
            assertNull(GameWorlds.current)
            assertFailsWith<IllegalStateException> { GameWorlds.require() }

            val stub = StubGameWorld()
            GameWorlds.register(stub)
            assertSame(stub, GameWorlds.current)
            assertSame(stub, GameWorlds.require())

            // Clearing with a different instance must not remove the active runtime.
            GameWorlds.clear(StubGameWorld())
            assertSame(stub, GameWorlds.current)

            GameWorlds.clear(stub)
            assertNull(GameWorlds.current)
        } finally {
            if (previous != null) GameWorlds.register(previous) else GameWorlds.clear()
        }
    }

    private class StubGameWorld : GameWorld {
        override suspend fun spawnEffect(spec: WorldEffectSpec): EffectObject? = null
        override suspend fun spawnLineEffect(
            x1: Float, y1: Float, height1: Float, x2: Float, y2: Float, height2: Float,
            color: Int?, alpha: Float?, life: Float?, scaleFrom: Float?, scaleTo: Float?,
        ): EffectObject? = null
        override suspend fun spawnCustomUnitEffect(
            unitTypeName: String, effectName: String, x: Float, y: Float, height: Float,
            direction: Float, attachToUnitId: Long?, drawLayer: Short,
        ): EffectObject? = null
        override suspend fun spawnEffectEmitter(
            kind: WorldEmitterKind, x: Float, y: Float, height: Float, life: Float?, colorOverride: Int?,
        ): EffectEmitter? = null
        override suspend fun spawnScorchMark(x: Float, y: Float, type: WorldScorchMarkType): Boolean = false
        override suspend fun spawnProjectile(spec: WorldProjectileSpec): Projectile? = null
        override suspend fun worldToTile(worldX: Float, worldY: Float): Pair<Int, Int>? = null
        override suspend fun tileToWorldCenter(tileX: Int, tileY: Int): Pair<Float, Float>? = null
        override suspend fun getTileInfo(tileX: Int, tileY: Int, layer: WorldMapLayer): WorldTileInfo? = null
        override suspend fun paintTerrain(brush: WorldTerrainBrush, worldX: Float, worldY: Float): Boolean = false
        override suspend fun paintTerrainArea(brush: WorldTerrainBrush, worldX: Float, worldY: Float, radiusTiles: Int): Int = 0
        override suspend fun setTile(mutation: WorldTileMutation, refreshMap: Boolean): Boolean = false
        override suspend fun setTiles(mutations: List<WorldTileMutation>, refreshPathing: Boolean, refreshBuffers: Boolean): Int = 0
        override suspend fun setTileProperties(edit: WorldTilePropertyEdit, refreshPathing: Boolean): Boolean = false
        override suspend fun refreshTerrain(refreshPathing: Boolean, refreshBuffers: Boolean): Boolean = false
        override suspend fun revealFog(worldX: Float, worldY: Float, radiusTiles: Int, teamId: Int?, soft: Boolean): Boolean = false
    }
}
