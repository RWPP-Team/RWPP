/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.game.impl

import android.graphics.PointF
import com.corrodinggames.rts.game.Projectile
import com.corrodinggames.rts.game.ScorchMark
import com.corrodinggames.rts.game.ScorchMarkType
import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.game.map.Map as NativeMap
import com.corrodinggames.rts.game.map.MapLayer
import com.corrodinggames.rts.game.map.MapTile
import com.corrodinggames.rts.game.units.EditorUnit
import com.corrodinggames.rts.game.units.TerrainTiler
import com.corrodinggames.rts.game.units.TerrainType
import com.corrodinggames.rts.game.units.Unit as GameUnit
import com.corrodinggames.rts.game.units.buildings.NukeLauncher
import com.corrodinggames.rts.game.units.custom.CustomUnitMetadata
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.effects.EffectEmitter
import com.corrodinggames.rts.gameFramework.effects.EffectEngine
import com.corrodinggames.rts.gameFramework.effects.EffectObject
import com.corrodinggames.rts.gameFramework.effects.EffectType
import com.corrodinggames.rts.gameFramework.effects.Priority
import io.github.rwpp.api.coroutines.GameMainDispatcher
import io.github.rwpp.api.game.world.*
import kotlinx.coroutines.withContext
import org.koin.core.annotation.Single

private const val DEFAULT_EFFECT_COLOR: Int = -1 // 0xFFFFFFFF
private const val MAX_TERRAIN_BRUSH_RADIUS_TILES: Int = 32

/** Engine-backed implementation of [GameWorld] available across client and server runtimes. */
@Single(binds = [GameWorld::class])
class GameWorldImpl : GameWorld {
    init {
        GameWorlds.register(this)
    }

    override suspend fun spawnEffect(spec: WorldEffectSpec): EffectObject? = withContext(GameMainDispatcher) {
        if (!spec.isValid()) return@withContext null
        val engine = GameEngine.getInstance() ?: return@withContext null
        val effectEngine = engine.effectEngine ?: return@withContext null
        spawnEffectInternal(effectEngine, spec)
    }

    internal fun spawnEffectInternal(
        effectEngine: EffectEngine,
        spec: WorldEffectSpec,
    ): EffectObject? {
        if (!spec.isValid()) return null
        val priority = spec.priority.toNative()
        effectEngine.setPriorityOverride(priority)
        if (spec.ignoreOnscreenCheck) effectEngine.setIgnoreOnscreenCheckOnce()
        val effect = try {
            val baseColor = spec.color ?: DEFAULT_EFFECT_COLOR
            when (spec.preset) {
                WorldEffectPreset.EXPLOSION -> effectEngine.spawnExplosion(spec.x, spec.y, spec.height)
                WorldEffectPreset.EXPLOSION_BIG -> effectEngine.spawnExplosionBig2(spec.x, spec.y, spec.height)
                WorldEffectPreset.DELAYED_EXPLOSIONS -> {
                    effectEngine.spawnDelayedExplosions(spec.x, spec.y, spec.height)
                    effectEngine.spawnExplosion(spec.x, spec.y, spec.height)
                }

                WorldEffectPreset.FLAME -> effectEngine.spawnFlame(spec.x, spec.y, spec.height, spec.direction)
                WorldEffectPreset.SMOKE_PUFF -> effectEngine.spawnSmokePuff(spec.x, spec.y, spec.height, spec.direction)
                WorldEffectPreset.DUST -> effectEngine.spawnDust(spec.x, spec.y, spec.height, spec.direction, baseColor)
                WorldEffectPreset.LIGHT_GLOW -> effectEngine.spawnLightGlow(spec.x, spec.y, spec.height, baseColor)
                WorldEffectPreset.SHOCKWAVE -> effectEngine.spawnShockwave(spec.x, spec.y, spec.height, baseColor)
                WorldEffectPreset.SHOCKWAVE_LARGE -> effectEngine.spawnShockwaveLarge(spec.x, spec.y, spec.height, baseColor)
                WorldEffectPreset.DEBRIS -> effectEngine.spawnDebris(spec.x, spec.y, spec.height)
                WorldEffectPreset.BUG_DEBRIS -> effectEngine.spawnBugDebris(spec.x, spec.y, spec.height)
                WorldEffectPreset.LAVA_BUBBLE -> effectEngine.spawnLavaBubble(spec.x, spec.y, spec.height)
                WorldEffectPreset.TELEPORT -> effectEngine.spawnEffect(spec.x, spec.y, spec.height, EffectType.teleport, spec.force, priority)
                WorldEffectPreset.HIT_GROUND -> effectEngine.spawnEffect(spec.x, spec.y, spec.height, EffectType.hitGround, spec.force, priority)
                WorldEffectPreset.BLOOD -> effectEngine.spawnEffect(spec.x, spec.y, spec.height, EffectType.blood, spec.force, priority)
            }
        } finally {
            effectEngine.setPriorityOverride(null)
        } ?: return null

        applyEffectOverrides(effect, spec)
        spec.attachToUnitId?.let { unitId ->
            findLiveUnit(unitId)?.let { unit -> EffectEngine.attachToGameObject(effect, unit) }
        }
        return effect
    }

    override suspend fun spawnLineEffect(
        x1: Float,
        y1: Float,
        height1: Float,
        x2: Float,
        y2: Float,
        height2: Float,
        color: Int?,
        alpha: Float?,
        life: Float?,
        scaleFrom: Float?,
        scaleTo: Float?,
    ): EffectObject? = withContext(GameMainDispatcher) {
        if (!x1.isFinite() || !y1.isFinite() || !height1.isFinite() ||
            !x2.isFinite() || !y2.isFinite() || !height2.isFinite()
        ) return@withContext null
        val effectEngine = GameEngine.getInstance()?.effectEngine ?: return@withContext null
        val effect = effectEngine.spawnLineEffect(x1, y1, height1, x2, y2, height2) ?: return@withContext null
        color?.let { effect.color = it }
        alpha?.takeIf { it.isFinite() && it >= 0f }?.let { effect.alpha = it }
        life?.takeIf { it.isFinite() && it > 0f }?.let {
            effect.life = it
            effect.lifeMax = it
        }
        scaleFrom?.takeIf { it.isFinite() && it > 0f }?.let { effect.scaleFrom = it }
        scaleTo?.takeIf { it.isFinite() && it >= 0f }?.let { effect.scaleTo = it }
        effect
    }

    override suspend fun spawnCustomUnitEffect(
        unitTypeName: String,
        effectName: String,
        x: Float,
        y: Float,
        height: Float,
        direction: Float,
        attachToUnitId: Long?,
        drawLayer: Short,
    ): EffectObject? = withContext(GameMainDispatcher) {
        if (unitTypeName.isBlank() || effectName.isBlank() ||
            !x.isFinite() || !y.isFinite() || !height.isFinite() || !direction.isFinite()
        ) return@withContext null
        if (GameEngine.getInstance()?.effectEngine == null) return@withContext null
        val metadata = resolveCustomUnitMetadata(unitTypeName) ?: return@withContext null
        val template = runCatching { metadata.parseEffectTemplate(effectName.trim()) }.getOrNull()
            ?: return@withContext null
        val parent = attachToUnitId?.let(::findLiveUnit)
        template.spawnEffect(x, y, height, direction, parent, 0, drawLayer)
    }

    override suspend fun spawnEffectEmitter(
        kind: WorldEmitterKind,
        x: Float,
        y: Float,
        height: Float,
        life: Float?,
        colorOverride: Int?,
    ): EffectEmitter? = withContext(GameMainDispatcher) {
        if (!x.isFinite() || !y.isFinite() || !height.isFinite()) return@withContext null
        if (GameEngine.getInstance()?.effectEngine == null) return@withContext null
        val emitter = when (kind) {
            WorldEmitterKind.SMOKE -> EffectEmitter.createSmokeEmitter(x, y)
            WorldEmitterKind.FIRE -> EffectEmitter.createFireEmitter(x, y)
        } ?: return@withContext null
        emitter.height = height
        life?.takeIf { it.isFinite() && it > 0f }?.let { emitter.emitterLife = it }
        colorOverride?.let { emitter.colorOverride = it }
        emitter
    }

    override suspend fun spawnScorchMark(
        x: Float,
        y: Float,
        type: WorldScorchMarkType,
    ): Boolean = withContext(GameMainDispatcher) {
        if (!x.isFinite() || !y.isFinite()) return@withContext false
        val engine = GameEngine.getInstance() ?: return@withContext false
        if (engine.map == null) return@withContext false
        val nativeType = when (type) {
            WorldScorchMarkType.NORMAL -> ScorchMarkType.normal
            WorldScorchMarkType.NUKE -> ScorchMarkType.nuke
        }
        ScorchMark.addScorchMark(x, y, nativeType)
        true
    }

    override suspend fun spawnProjectile(spec: WorldProjectileSpec): Projectile? = withContext(GameMainDispatcher) {
        if (!spec.isValid()) return@withContext null
        val engine = GameEngine.getInstance() ?: return@withContext null
        spawnProjectileInternal(engine, spec)
    }

    internal fun spawnProjectileInternal(
        engine: GameEngine,
        spec: WorldProjectileSpec,
    ): Projectile? {
        if (!spec.isValid()) return null
        val explicitSource = spec.sourceUnitId?.let { id ->
            findLiveUnit(id) ?: return null
        }
        val targetUnit = spec.targetUnitId?.let(::findLiveUnit)
        if (spec.targetUnitId != null && targetUnit == null && (spec.targetX == null || spec.targetY == null)) {
            return null
        }
        val team = explicitSource?.team
            ?: spec.teamId?.let(::safeTeam)
            ?: engine.playerTeam
            ?: Team.grayTeam
            ?: return null

        val sourceForCreation: GameUnit = explicitSource ?: EditorUnit(true).apply {
            this.x = spec.x
            this.y = spec.y
            this.height = spec.height
            setTeamDirect(team)
        }

        val tx = targetUnit?.x ?: spec.targetX ?: return null
        val ty = targetUnit?.y ?: spec.targetY ?: return null
        val th = targetUnit?.height ?: spec.targetHeight

        val useTemplate = !spec.sourceUnitTypeName.isNullOrBlank() && !spec.projectileTemplateName.isNullOrBlank()
        val template = if (useTemplate) {
            val metadata = resolveCustomUnitMetadata(spec.sourceUnitTypeName!!) ?: return null
            metadata.getProjectile(spec.projectileTemplateName!!.trim()) ?: return null
        } else null

        val projectile = if (spec.nukeWeapon == true && template == null) {
            NukeLauncher.createNukeProjectile(sourceForCreation, spec.x, spec.y, tx, ty)?.also {
                it.height = spec.height
            }
        } else {
            Projectile.createProjectileWithTurretNumber(
                sourceForCreation,
                spec.x,
                spec.y,
                spec.height,
                spec.turretNumber,
            )
        } ?: return null

        if (template != null) {
            template.applyToProjectile(sourceForCreation, projectile, targetUnit, tx, ty, th)
        } else if (spec.nukeWeapon != true) {
            if (targetUnit != null) {
                projectile.targetUnit = targetUnit
                projectile.usesTargetCoordinates = false
                projectile.hasStaticTarget = false
            } else {
                projectile.targetUnit = null
                projectile.usesTargetCoordinates = true
                projectile.hasStaticTarget = true
                projectile.staticTargetX = tx
                projectile.staticTargetY = ty
                projectile.staticTargetHeight = th
            }
            projectile.lifeTimer = spec.lifeTimer ?: 240f
            projectile.speed = spec.speed ?: 5f
        }

        applyProjectileOverrides(projectile, spec)
        return projectile
    }

    override suspend fun worldToTile(worldX: Float, worldY: Float): Pair<Int, Int>? = withContext(GameMainDispatcher) {
        if (!worldX.isFinite() || !worldY.isFinite()) return@withContext null
        val map = GameEngine.getInstance()?.map ?: return@withContext null
        val tx = (worldX * map.inverseTileWidth).toInt()
        val ty = (worldY * map.inverseTileHeight).toInt()
        if (!map.isTileInBounds(tx, ty)) return@withContext null
        tx to ty
    }

    override suspend fun tileToWorldCenter(tileX: Int, tileY: Int): Pair<Float, Float>? = withContext(GameMainDispatcher) {
        val map = GameEngine.getInstance()?.map ?: return@withContext null
        if (!map.isTileInBounds(tileX, tileY)) return@withContext null
        val wx = tileX * map.tileWidth + map.halfTileWidth.toFloat()
        val wy = tileY * map.tileHeight + map.halfTileHeight.toFloat()
        wx to wy
    }

    override suspend fun getTileInfo(
        tileX: Int,
        tileY: Int,
        layer: WorldMapLayer,
    ): WorldTileInfo? = withContext(GameMainDispatcher) {
        val map = GameEngine.getInstance()?.map ?: return@withContext null
        getTileInfoInternal(map, tileX, tileY, layer)
    }

    internal fun getTileInfoInternal(
        map: NativeMap,
        tileX: Int,
        tileY: Int,
        layer: WorldMapLayer,
    ): WorldTileInfo? {
        if (!map.isTileInBounds(tileX, tileY)) return null
        val mapLayer = resolveLayer(map, layer, createIfMissing = false) ?: return null
        val tile = mapLayer.getTile(tileX, tileY) ?: return null
        return WorldTileInfo(
            tileX = tileX,
            tileY = tileY,
            layer = layer,
            tilesetName = tile.tileSet?.name,
            tileIndex = tile.tileIndex,
            water = tile.water,
            waterBridge = tile.waterBridge,
            lava = tile.lava,
            cliff = tile.cliff,
            resourcePool = tile.resourcePool,
            trees = tile.trees,
            blocksBuildings = tile.blocksBuildings,
            blockLevel = tile.blockLevel,
        )
    }

    override suspend fun paintTerrain(
        brush: WorldTerrainBrush,
        worldX: Float,
        worldY: Float,
    ): Boolean = withContext(GameMainDispatcher) {
        if (!worldX.isFinite() || !worldY.isFinite()) return@withContext false
        val engine = GameEngine.getInstance() ?: return@withContext false
        val map = engine.map ?: return@withContext false
        val tx = (worldX * map.inverseTileWidth).toInt()
        val ty = (worldY * map.inverseTileHeight).toInt()
        if (!map.isTileInBounds(tx, ty)) return@withContext false
        TerrainTiler.a(brush.toNative(), PointF(worldX, worldY))
        engine.minimap?.fogRedrawPending = true
        true
    }

    override suspend fun paintTerrainArea(
        brush: WorldTerrainBrush,
        worldX: Float,
        worldY: Float,
        radiusTiles: Int,
    ): Int = withContext(GameMainDispatcher) {
        if (!worldX.isFinite() || !worldY.isFinite() || radiusTiles < 0) return@withContext 0
        val engine = GameEngine.getInstance() ?: return@withContext 0
        val map = engine.map ?: return@withContext 0
        val cx = (worldX * map.inverseTileWidth).toInt()
        val cy = (worldY * map.inverseTileHeight).toInt()
        val radius = radiusTiles.coerceAtMost(MAX_TERRAIN_BRUSH_RADIUS_TILES)
        val radiusSq = radius * radius
        val nativeBrush = brush.toNative()
        var painted = 0
        for (dy in -radius..radius) {
            for (dx in -radius..radius) {
                if (dx * dx + dy * dy > radiusSq) continue
                val tx = cx + dx
                val ty = cy + dy
                if (!map.isTileInBounds(tx, ty)) continue
                val px = tx * map.tileWidth + map.halfTileWidth.toFloat()
                val py = ty * map.tileHeight + map.halfTileHeight.toFloat()
                TerrainTiler.a(nativeBrush, PointF(px, py))
                painted++
            }
        }
        if (painted > 0) engine.minimap?.fogRedrawPending = true
        painted
    }

    override suspend fun setTile(mutation: WorldTileMutation, refreshMap: Boolean): Boolean =
        withContext(GameMainDispatcher) {
            val engine = GameEngine.getInstance() ?: return@withContext false
            setTilesInternal(engine, listOf(mutation), refreshPathing = refreshMap, refreshBuffers = refreshMap) > 0
        }

    override suspend fun setTiles(
        mutations: List<WorldTileMutation>,
        refreshPathing: Boolean,
        refreshBuffers: Boolean,
    ): Int = withContext(GameMainDispatcher) {
        if (mutations.isEmpty()) return@withContext 0
        val engine = GameEngine.getInstance() ?: return@withContext 0
        setTilesInternal(engine, mutations, refreshPathing = refreshPathing, refreshBuffers = refreshBuffers)
    }

    internal fun setTilesInternal(
        engine: GameEngine,
        mutations: List<WorldTileMutation>,
        refreshPathing: Boolean,
        refreshBuffers: Boolean,
    ): Int {
        val map = engine.map ?: return 0
        var updated = 0
        for (mutation in mutations) {
            if (!map.isTileInBounds(mutation.tileX, mutation.tileY)) continue
            val layer = resolveLayer(map, mutation.layer, createIfMissing = mutation.tilesetName != null) ?: continue
            val tile: MapTile? = if (mutation.tilesetName == null) {
                null
            } else {
                if (mutation.tilesetX < 0 || mutation.tilesetY < 0) continue
                runCatching {
                    map.getOrCreateMapTile(mutation.tilesetName, mutation.tilesetX, mutation.tilesetY)
                }.getOrNull() ?: continue
            }
            layer.needsSoftwareRender = true
            layer.setTile(mutation.tileX, mutation.tileY, tile, mutation.randomize)
            updated++
        }
        if (updated > 0) {
            refreshTerrainInternal(engine, map, refreshPathing = refreshPathing, refreshBuffers = refreshBuffers)
        }
        return updated
    }

    override suspend fun setTileProperties(
        edit: WorldTilePropertyEdit,
        refreshPathing: Boolean,
    ): Boolean = withContext(GameMainDispatcher) {
        val engine = GameEngine.getInstance() ?: return@withContext false
        setTilePropertiesInternal(engine, edit, refreshPathing = refreshPathing)
    }

    internal fun setTilePropertiesInternal(
        engine: GameEngine,
        edit: WorldTilePropertyEdit,
        refreshPathing: Boolean,
    ): Boolean {
        val map = engine.map ?: return false
        val ground = map.groundLayer ?: return false
        if (!map.isTileInBounds(edit.tileX, edit.tileY)) return false
        val existing = ground.getTile(edit.tileX, edit.tileY) ?: return false
        val cloned = existing.a()
        edit.water?.let { cloned.water = it }
        edit.waterBridge?.let { cloned.waterBridge = it }
        edit.lava?.let { cloned.lava = it }
        edit.cliff?.let { cloned.cliff = it }
        edit.resourcePool?.let { cloned.resourcePool = it }
        edit.trees?.let { cloned.trees = it }
        edit.blocksBuildings?.let { cloned.blocksBuildings = it }
        edit.blockLevel?.let { cloned.blockLevel = it }
        cloned.uniqueTileId = map.addUniqueTile(cloned)
        ground.needsSoftwareRender = true
        ground.setTile(edit.tileX, edit.tileY, cloned, false)
        refreshTerrainInternal(engine, map, refreshPathing = refreshPathing, refreshBuffers = false)
        return true
    }

    override suspend fun refreshTerrain(
        refreshPathing: Boolean,
        refreshBuffers: Boolean,
    ): Boolean = withContext(GameMainDispatcher) {
        val engine = GameEngine.getInstance() ?: return@withContext false
        val map = engine.map ?: return@withContext false
        refreshTerrainInternal(engine, map, refreshPathing = refreshPathing, refreshBuffers = refreshBuffers)
        true
    }

    override suspend fun revealFog(
        worldX: Float,
        worldY: Float,
        radiusTiles: Int,
        teamId: Int?,
        soft: Boolean,
    ): Boolean = withContext(GameMainDispatcher) {
        if (!worldX.isFinite() || !worldY.isFinite() || radiusTiles <= 0) return@withContext false
        val engine = GameEngine.getInstance() ?: return@withContext false
        val map = engine.map ?: return@withContext false
        if (teamId != null) {
            val team = safeTeam(teamId) ?: return@withContext false
            map.revealFogForTeam(worldX, worldY, radiusTiles, team, soft)
        } else {
            val team = engine.playerTeam ?: return@withContext false
            map.revealFogForTeams(worldX, worldY, radiusTiles, team, soft)
        }
        engine.minimap?.fogRedrawPending = true
        true
    }

    private fun refreshTerrainInternal(
        engine: GameEngine,
        map: NativeMap,
        refreshPathing: Boolean,
        refreshBuffers: Boolean,
    ) {
        if (refreshBuffers) {
            runCatching { map.invalidateLayerBuffers() }
        }
        if (refreshPathing) {
            runCatching { engine.pathEngine?.setupMapCosts(map, false) }
        }
        engine.minimap?.fogRedrawPending = true
    }

    private fun resolveLayer(map: NativeMap, layer: WorldMapLayer, createIfMissing: Boolean): MapLayer? = when (layer) {
        WorldMapLayer.GROUND -> map.groundLayer
        WorldMapLayer.GROUND_DETAILS -> map.groundDetailsLayer ?: if (createIfMissing) {
            createLayer(map, "grounddetails").also { map.groundDetailsLayer = it }
        } else null

        WorldMapLayer.GROUND_DETAILS_2 -> map.groundDetails2Layer ?: if (createIfMissing) {
            createLayer(map, "grounddetails2").also { map.groundDetails2Layer = it }
        } else null

        WorldMapLayer.PATHING_OVERRIDE -> map.pathingOverrideLayer ?: if (createIfMissing) {
            createLayer(map, "pathingoverride").also { map.pathingOverrideLayer = it }
        } else null

        WorldMapLayer.ITEMS -> map.itemsLayer ?: if (createIfMissing) {
            createLayer(map, "items").also { map.itemsLayer = it }
        } else null
    }

    private fun createLayer(map: NativeMap, name: String): MapLayer {
        val created = MapLayer(map, name, map.mapWidthInTiles, map.mapHeightInTiles)
        created.needsSoftwareRender = true
        map.layers?.add(created)
        return created
    }

    private fun applyEffectOverrides(effect: EffectObject, spec: WorldEffectSpec) {
        spec.color?.let { effect.color = it }
        spec.endColor?.let { effect.endColor = it }
        spec.endColorTransitionTime?.let { effect.endColorTransitionTime = it }
        spec.alpha?.let { effect.alpha = it }
        spec.scaleFrom?.let { effect.scaleFrom = it }
        spec.scaleTo?.let { effect.scaleTo = it }
        spec.life?.let {
            effect.life = it
            effect.lifeMax = it
        }
        spec.delayedStartTimer?.let { effect.delayedStartTimer = it }
        spec.speedX?.let { effect.speedX = it }
        spec.speedY?.let { effect.speedY = it }
        spec.speedHeight?.let { effect.speedHeight = it }
        if (spec.direction != 0f) effect.direction = spec.direction
        spec.dirSpeed?.let { effect.dirSpeed = it }
        spec.fadeOut?.let { effect.fadeOut = it }
        spec.fadeInTime?.let {
            effect.hasFadeIn = it > 0f
            effect.fadeInTime = it
        }
        spec.visibleInFog?.let { effect.visibleInFog = it }
        spec.atmospheric?.let { effect.atmospheric = it }
        spec.physics?.let { effect.physics = it }
        spec.physicsGravity?.let { effect.physicsGravity = it }
        spec.shadow?.let { effect.shadow = it }
        spec.drawLayer?.let { effect.drawLayer = it }
        spec.stripIndex?.let { effect.stripIndex = it }
        spec.frameIndex?.let { effect.frameIndex = it }
    }

    private fun applyProjectileOverrides(projectile: Projectile, spec: WorldProjectileSpec) {
        // In game-lib mappings, Projectile.reloadTime is the live directDamage field.
        spec.directDamage?.let { projectile.reloadTime = it }
        spec.areaDamage?.let { projectile.areaDamage = it }
        spec.areaRadius?.let { projectile.areaRadius = it }
        spec.areaDamageDelay?.let { projectile.areaDamageDelay = it }
        spec.speed?.let { projectile.speed = it }
        spec.targetSpeed?.let { projectile.targetSpeed = it }
        spec.targetSpeedAcceleration?.let { projectile.targetSpeedAcceleration = it }
        spec.lifeTimer?.let { projectile.lifeTimer = it }
        spec.delayedStartTimer?.let { projectile.delayedStartTimer = it }
        spec.ballistic?.let { projectile.ballistic = it }
        spec.ballisticHeight?.let { projectile.ballisticHeight = it }
        spec.ballisticDelaymoveHeight?.let { projectile.ballisticDelaymoveHeight = it }
        spec.instantHit?.let { projectile.instantHit = it }
        spec.beamWeapon?.let { projectile.beamWeapon = it }
        spec.lightningEffect?.let { projectile.lightningEffect = it }
        spec.drawLineToTarget?.let { projectile.drawLineToTarget = it }
        spec.nukeWeapon?.let { projectile.nukeWeapon = it }
        spec.smokeTrail?.let { projectile.smokeTrail = it }
        spec.spawnFireOnHit?.let { projectile.spawnFireOnHit = it }
        spec.largeHitEffect?.let { projectile.largeHitEffect = it }
        spec.playHitSound?.let { projectile.playHitSound = it }
        spec.collidesWithTerrain?.let { projectile.collidesWithTerrain = it }
        spec.hitEnemiesOnly?.let { projectile.hitEnemiesOnly = it }
        spec.hitAlliesOnly?.let { projectile.hitAlliesOnly = it }
        spec.hitUnderwater?.let { projectile.hitUnderwater = it }
        spec.autoTargetingOnDeadTarget?.let { projectile.autoTargetingOnDeadTarget = it }
        spec.explodeOnEndOfLife?.let { projectile.explodeOnEndOfLife = it }
        spec.shouldRevealFog?.let { projectile.shouldRevealFog = it }
        spec.color?.let { projectile.color = it }
        spec.drawSize?.let { projectile.drawSize = it }
        spec.frame?.let { projectile.frame = it }
        spec.drawType?.let { projectile.drawType = it }
        spec.pushForce?.let { projectile.pushForce = it }
        spec.pushVelocity?.let { projectile.pushVelocity = it }
        spec.armourIgnoreAmount?.let { projectile.armourIgnoreAmount = it }
        spec.buildingDamageMultiplier?.let { projectile.buildingDamageMultiplier = it }
        spec.airUnitDamageMultiplier?.let { projectile.airUnitDamageMultiplier = it }
        spec.shieldDamageMultiplier?.let { projectile.shieldDamageMultiplier = it }
        spec.hullDamageMultiplier?.let { projectile.hullDamageMultiplier = it }
    }

    private fun safeTeam(teamId: Int): Team? {
        if (teamId < 0 || teamId >= Team.totalTeamSlots) return null
        return runCatching { Team.getTeam(teamId) }.getOrNull()
    }

    private fun findLiveUnit(unitId: Long): GameUnit? {
        val list = GameUnit.unitList ?: return null
        val count = list.size
        val items = list.items()
        for (i in 0 until minOf(count, items.size)) {
            val unit = items[i] ?: continue
            if (unit.id == unitId && !unit.dead && !unit.removed) return unit
        }
        return null
    }

    private fun resolveCustomUnitMetadata(unitTypeName: String): CustomUnitMetadata? {
        val trimmed = unitTypeName.trim()
        if (trimmed.isEmpty()) return null
        val direct = runCatching { CustomUnitMetadata.findUnitTypeOrBuilder(trimmed) }.getOrNull() as? CustomUnitMetadata
        if (direct != null) return direct
        val active = CustomUnitMetadata.activeCustomUnits ?: return null
        for (item in active) {
            val meta = item as? CustomUnitMetadata ?: continue
            if (meta.internalName.equals(trimmed, ignoreCase = true)) return meta
        }
        return null
    }
}

private fun WorldEffectPriority.toNative(): Priority = when (this) {
    WorldEffectPriority.VERY_LOW -> Priority.verylow
    WorldEffectPriority.LOW -> Priority.low
    WorldEffectPriority.HIGH -> Priority.high
    WorldEffectPriority.VERY_HIGH -> Priority.veryhigh
    WorldEffectPriority.CRITICAL -> Priority.critical
}

private fun WorldTerrainBrush.toNative(): TerrainType = when (this) {
    WorldTerrainBrush.GRASS -> TerrainType.grass
    WorldTerrainBrush.SEA -> TerrainType.sea
    WorldTerrainBrush.SAND -> TerrainType.sand
    WorldTerrainBrush.DUST -> TerrainType.dust
}
