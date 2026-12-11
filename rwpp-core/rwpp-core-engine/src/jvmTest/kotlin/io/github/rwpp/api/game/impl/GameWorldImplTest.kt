/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.game.impl

import android.graphics.RectF
import com.corrodinggames.rts.game.Player
import com.corrodinggames.rts.game.Projectile
import com.corrodinggames.rts.game.RWGameEngine
import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.game.map.Map as NativeMap
import com.corrodinggames.rts.game.map.MapLayer
import com.corrodinggames.rts.game.map.MapTile
import com.corrodinggames.rts.game.map.TileSet
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.network.NetworkEngine
import com.corrodinggames.rts.gameFramework.effects.EffectEngine
import com.corrodinggames.rts.gameFramework.effects.EffectObject
import io.github.rwpp.api.game.world.*
import sun.misc.Unsafe
import kotlin.test.*

class GameWorldImplTest {
    private val unsafe: Unsafe by lazy {
        val field = Unsafe::class.java.getDeclaredField("theUnsafe")
        field.isAccessible = true
        field.get(null) as Unsafe
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocate(cls: Class<T>): T = unsafe.allocateInstance(cls) as T

    private fun withMockGameEngine(engine: GameEngine, block: () -> Unit) {
        val field = GameEngine::class.java.getDeclaredField("al")
        field.isAccessible = true
        val previous = field.get(null)
        field.set(null, engine)
        try {
            block()
        } finally {
            field.set(null, previous)
        }
    }

    private fun prepareEffectEngine(): EffectEngine {
        val effectEngine = EffectEngine()
        val poolSize = 16
        EffectEngine.pool = Array(poolSize) {
            val ctor = EffectObject::class.java.getDeclaredConstructor(EffectEngine::class.java)
            ctor.isAccessible = true
            ctor.newInstance(effectEngine)
        }
        EffectEngine.poolActiveSize = 0
        return effectEngine
    }

    @Test
    fun spawnEffectCreatesConfiguredNativeEffectObjectAndResetsPriorityOverride() {
        val engine = allocate(RWGameEngine::class.java)
        listOf("viewRectFar", "viewRectNearF").forEach { name ->
            GameEngine::class.java.getDeclaredField(name).apply {
                isAccessible = true
                set(engine, RectF(0f, 0f, 2000f, 2000f))
            }
        }
        val effectEngine = prepareEffectEngine()
        engine.effectEngine = effectEngine
        val world = GameWorldImpl()

        withMockGameEngine(engine) {
            val spawned = world.spawnEffectInternal(
                effectEngine,
                WorldEffectSpec(
                    x = 320f,
                    y = 480f,
                    height = 12f,
                    preset = WorldEffectPreset.SHOCKWAVE,
                    priority = WorldEffectPriority.CRITICAL,
                    color = 0xFF33AAFF.toInt(),
                    alpha = 0.75f,
                    scaleFrom = 0.8f,
                    scaleTo = 2.4f,
                    life = 60f,
                    speedX = 1.5f,
                    speedY = -0.5f,
                    drawLayer = 3,
                    visibleInFog = true,
                    ignoreOnscreenCheck = true,
                ),
            )
            assertNotNull(spawned)
            assertEquals(320f, spawned.x)
            assertEquals(480f, spawned.y)
            assertEquals(12f, spawned.height)
            assertEquals(0xFF33AAFF.toInt(), spawned.color)
            assertEquals(0.75f, spawned.alpha)
            assertEquals(0.8f, spawned.scaleFrom)
            assertEquals(2.4f, spawned.scaleTo)
            assertEquals(60f, spawned.life)
            assertEquals(60f, spawned.lifeMax)
            assertEquals(1.5f, spawned.speedX)
            assertEquals(-0.5f, spawned.speedY)
            assertEquals(3.toShort(), spawned.drawLayer)
            assertTrue(spawned.visibleInFog)

            val priorityField = EffectEngine::class.java.getDeclaredField("priorityOverride")
            priorityField.isAccessible = true
            assertNull(priorityField.get(effectEngine), "priority override must not leak after spawnEffect")
        }
    }

    @Test
    fun spawnProjectileCreatesStaticTargetProjectileWithDamageAndKinematics() {
        val engine = allocate(RWGameEngine::class.java)
        engine.networkEngine = allocate(NetworkEngine::class.java).apply {
            nextUnitId = 100L
        }
        val world = GameWorldImpl()

        withMockGameEngine(engine) {
            val team = allocate(Player::class.java)
            engine.playerTeam = team
            val beforeCount = Projectile.allProjectiles.size
            val projectile = world.spawnProjectileInternal(
                engine,
                WorldProjectileSpec(
                    x = 100f,
                    y = 200f,
                    height = 15f,
                    targetX = 500f,
                    targetY = 600f,
                    targetHeight = 4f,
                    directDamage = 75f,
                    areaDamage = 40f,
                    areaRadius = 65f,
                    speed = 9f,
                    lifeTimer = 180f,
                    ballistic = true,
                    ballisticHeight = 30f,
                    smokeTrail = true,
                    color = 0xFFFF8800.toInt(),
                ),
            )
            try {
                assertNotNull(projectile)
                assertEquals(100f, projectile.x)
                assertEquals(200f, projectile.y)
                assertEquals(15f, projectile.height)
                assertTrue(projectile.usesTargetCoordinates)
                assertTrue(projectile.hasStaticTarget)
                assertEquals(500f, projectile.staticTargetX)
                assertEquals(600f, projectile.staticTargetY)
                assertEquals(4f, projectile.staticTargetHeight)
                assertEquals(75f, projectile.reloadTime)
                assertEquals(40f, projectile.areaDamage)
                assertEquals(65f, projectile.areaRadius)
                assertEquals(9f, projectile.speed)
                assertEquals(180f, projectile.lifeTimer)
                assertTrue(projectile.ballistic)
                assertEquals(30f, projectile.ballisticHeight)
                assertTrue(projectile.smokeTrail)
                assertEquals(0xFFFF8800.toInt(), projectile.color)
                assertEquals(beforeCount + 1, Projectile.allProjectiles.size)
            } finally {
                projectile?.destroy()
            }
        }
    }

    @Test
    fun setTilePropertiesClonesTileWithoutMutatingSiblingCellsAndClearTileWorks() {
        val engine = allocate(RWGameEngine::class.java)
        val map = NativeMap().apply {
            tileWidth = 20
            tileHeight = 20
            halfTileWidth = 10
            halfTileHeight = 10
            inverseTileWidth = 1f / 20f
            inverseTileHeight = 1f / 20f
            mapWidthInTiles = 8
            mapHeightInTiles = 8
            layers = ArrayList<MapLayer>()
            tileSets = ArrayList<TileSet>()
        }
        val ground = MapLayer(map, "ground", 8, 8).apply { isGroundLayer = true }
        map.groundLayer = ground
        map.layers.add(ground)

        val tileSet = allocate(TileSet::class.java).apply { name = "test_grass" }
        val baseTile = allocate(MapTile::class.java).apply {
            this.tileSet = tileSet
            this.tileIndex = 5
            this.water = false
            this.cliff = false
            this.blocksBuildings = false
        }
        baseTile.uniqueTileId = map.addUniqueTile(baseTile)
        ground.setTile(2, 3, baseTile, false)
        ground.setTile(4, 3, baseTile, false)
        engine.map = map

        val world = GameWorldImpl()
        assertTrue(
            world.setTilePropertiesInternal(
                engine,
                WorldTilePropertyEdit(tileX = 2, tileY = 3, water = true, blocksBuildings = true),
                refreshPathing = false,
            )
        )

        val edited = world.getTileInfoInternal(map, 2, 3, WorldMapLayer.GROUND)
        val sibling = world.getTileInfoInternal(map, 4, 3, WorldMapLayer.GROUND)
        assertNotNull(edited)
        assertNotNull(sibling)
        assertTrue(edited.water)
        assertTrue(edited.blocksBuildings)
        assertFalse(sibling.water, "editing one tile must not mutate shared MapTile on sibling cells")
        assertFalse(sibling.blocksBuildings)
        assertEquals("test_grass", edited.tilesetName)

        // Clearing a tile on ground layer sets it to null cleanly.
        val clearedCount = world.setTilesInternal(
            engine,
            listOf(WorldTileMutation(tileX = 2, tileY = 3, layer = WorldMapLayer.GROUND, tilesetName = null)),
            refreshPathing = false,
            refreshBuffers = false,
        )
        assertEquals(1, clearedCount)
        assertNull(world.getTileInfoInternal(map, 2, 3, WorldMapLayer.GROUND))
    }
}
