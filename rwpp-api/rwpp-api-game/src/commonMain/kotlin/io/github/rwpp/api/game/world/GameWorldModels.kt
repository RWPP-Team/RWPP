/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.game.world

/** Built-in visual effect presets supported by the native EffectEngine. */
enum class WorldEffectPreset {
    EXPLOSION,
    EXPLOSION_BIG,
    DELAYED_EXPLOSIONS,
    FLAME,
    SMOKE_PUFF,
    DUST,
    LIGHT_GLOW,
    SHOCKWAVE,
    SHOCKWAVE_LARGE,
    DEBRIS,
    BUG_DEBRIS,
    LAVA_BUBBLE,
    TELEPORT,
    HIT_GROUND,
    BLOOD,
}

/** Particle budget priority mapped to native `com.corrodinggames.rts.gameFramework.effects.Priority`. */
enum class WorldEffectPriority {
    VERY_LOW,
    LOW,
    HIGH,
    VERY_HIGH,
    CRITICAL,
}

/** Continuous world emitter presets mapped to native `EffectEmitter`. */
enum class WorldEmitterKind {
    SMOKE,
    FIRE,
}

/** Ground decal / crater types mapped to native `ScorchMarkType`. */
enum class WorldScorchMarkType {
    NORMAL,
    NUKE,
}

/**
 * Specification for spawning a visual particle effect in the live world.
 *
 * Non-null optional fields override the defaults initialized by the selected [preset].
 */
data class WorldEffectSpec(
    val x: Float,
    val y: Float,
    val height: Float = 0f,
    val preset: WorldEffectPreset = WorldEffectPreset.EXPLOSION,
    val priority: WorldEffectPriority = WorldEffectPriority.HIGH,
    val direction: Float = 0f,
    val color: Int? = null,
    val endColor: Int? = null,
    val endColorTransitionTime: Float? = null,
    val alpha: Float? = null,
    val scaleFrom: Float? = null,
    val scaleTo: Float? = null,
    val life: Float? = null,
    val delayedStartTimer: Float? = null,
    val speedX: Float? = null,
    val speedY: Float? = null,
    val speedHeight: Float? = null,
    val dirSpeed: Float? = null,
    val fadeOut: Boolean? = null,
    val fadeInTime: Float? = null,
    val visibleInFog: Boolean? = null,
    val atmospheric: Boolean? = null,
    val physics: Boolean? = null,
    val physicsGravity: Float? = null,
    val shadow: Boolean? = null,
    val drawLayer: Short? = null,
    val stripIndex: Int? = null,
    val frameIndex: Int? = null,
    val attachToUnitId: Long? = null,
    val ignoreOnscreenCheck: Boolean = false,
    val force: Boolean = true,
) {
    fun isValid(): Boolean =
        x.isFinite() && y.isFinite() && height.isFinite() && direction.isFinite() &&
            (alpha == null || (alpha.isFinite() && alpha >= 0f)) &&
            (scaleFrom == null || (scaleFrom.isFinite() && scaleFrom > 0f)) &&
            (scaleTo == null || (scaleTo.isFinite() && scaleTo >= 0f)) &&
            (life == null || (life.isFinite() && life > 0f)) &&
            (delayedStartTimer == null || (delayedStartTimer.isFinite() && delayedStartTimer >= 0f)) &&
            (speedX == null || speedX.isFinite()) &&
            (speedY == null || speedY.isFinite()) &&
            (speedHeight == null || speedHeight.isFinite()) &&
            (dirSpeed == null || dirSpeed.isFinite()) &&
            (fadeInTime == null || (fadeInTime.isFinite() && fadeInTime >= 0f)) &&
            (physicsGravity == null || physicsGravity.isFinite()) &&
            (endColorTransitionTime == null || (endColorTransitionTime.isFinite() && endColorTransitionTime >= 0f))
}

/**
 * Specification for spawning a projectile in the live world.
 *
 * Callers can target either a live unit ([targetUnitId]) or world coordinates ([targetX], [targetY],
 * [targetHeight]), and can optionally apply a custom mod `ProjectileTemplate` by specifying both
 * [sourceUnitTypeName] and [projectileTemplateName].
 */
data class WorldProjectileSpec(
    val x: Float,
    val y: Float,
    val height: Float = 0f,
    val sourceUnitId: Long? = null,
    val teamId: Int? = null,
    val turretNumber: Int = 0,
    val targetUnitId: Long? = null,
    val targetX: Float? = null,
    val targetY: Float? = null,
    val targetHeight: Float = 0f,
    val sourceUnitTypeName: String? = null,
    val projectileTemplateName: String? = null,
    val directDamage: Float? = null,
    val areaDamage: Float? = null,
    val areaRadius: Float? = null,
    val areaDamageDelay: Float? = null,
    val speed: Float? = null,
    val targetSpeed: Float? = null,
    val targetSpeedAcceleration: Float? = null,
    val lifeTimer: Float? = null,
    val delayedStartTimer: Float? = null,
    val ballistic: Boolean? = null,
    val ballisticHeight: Float? = null,
    val ballisticDelaymoveHeight: Float? = null,
    val instantHit: Boolean? = null,
    val beamWeapon: Boolean? = null,
    val lightningEffect: Boolean? = null,
    val drawLineToTarget: Boolean? = null,
    val nukeWeapon: Boolean? = null,
    val smokeTrail: Boolean? = null,
    val spawnFireOnHit: Boolean? = null,
    val largeHitEffect: Boolean? = null,
    val playHitSound: Boolean? = null,
    val collidesWithTerrain: Boolean? = null,
    val hitEnemiesOnly: Boolean? = null,
    val hitAlliesOnly: Boolean? = null,
    val hitUnderwater: Boolean? = null,
    val autoTargetingOnDeadTarget: Boolean? = null,
    val explodeOnEndOfLife: Boolean? = null,
    val shouldRevealFog: Boolean? = null,
    val color: Int? = null,
    val drawSize: Float? = null,
    val frame: Short? = null,
    val drawType: Short? = null,
    val pushForce: Float? = null,
    val pushVelocity: Float? = null,
    val armourIgnoreAmount: Float? = null,
    val buildingDamageMultiplier: Float? = null,
    val airUnitDamageMultiplier: Float? = null,
    val shieldDamageMultiplier: Float? = null,
    val hullDamageMultiplier: Float? = null,
) {
    fun hasValidTarget(): Boolean =
        targetUnitId != null || (targetX != null && targetY != null && targetX.isFinite() && targetY.isFinite())

    fun isValid(): Boolean =
        x.isFinite() && y.isFinite() && height.isFinite() && targetHeight.isFinite() &&
            hasValidTarget() &&
            (directDamage == null || directDamage.isFinite()) &&
            (areaDamage == null || areaDamage.isFinite()) &&
            (areaRadius == null || (areaRadius.isFinite() && areaRadius >= 0f)) &&
            (areaDamageDelay == null || (areaDamageDelay.isFinite() && areaDamageDelay >= 0f)) &&
            (speed == null || (speed.isFinite() && speed >= 0f)) &&
            (targetSpeed == null || targetSpeed.isFinite()) &&
            (targetSpeedAcceleration == null || targetSpeedAcceleration.isFinite()) &&
            (lifeTimer == null || (lifeTimer.isFinite() && lifeTimer > 0f)) &&
            (delayedStartTimer == null || (delayedStartTimer.isFinite() && delayedStartTimer >= 0f)) &&
            (ballisticHeight == null || ballisticHeight.isFinite()) &&
            (ballisticDelaymoveHeight == null || ballisticDelaymoveHeight.isFinite()) &&
            (drawSize == null || (drawSize.isFinite() && drawSize > 0f)) &&
            (pushForce == null || pushForce.isFinite()) &&
            (pushVelocity == null || pushVelocity.isFinite()) &&
            (armourIgnoreAmount == null || armourIgnoreAmount.isFinite()) &&
            (buildingDamageMultiplier == null || buildingDamageMultiplier.isFinite()) &&
            (airUnitDamageMultiplier == null || airUnitDamageMultiplier.isFinite()) &&
            (shieldDamageMultiplier == null || shieldDamageMultiplier.isFinite()) &&
            (hullDamageMultiplier == null || hullDamageMultiplier.isFinite())
}

/** Auto-tiling terrain brushes supported by native `TerrainTiler`. */
enum class WorldTerrainBrush {
    GRASS,
    SEA,
    SAND,
    DUST,
}

/** Standard tile layers on a loaded Rusted Warfare `Map`. */
enum class WorldMapLayer {
    GROUND,
    GROUND_DETAILS,
    GROUND_DETAILS_2,
    PATHING_OVERRIDE,
    ITEMS,
}

/** Read-only snapshot of a single map tile's tileset coordinates and passability flags. */
data class WorldTileInfo(
    val tileX: Int,
    val tileY: Int,
    val layer: WorldMapLayer,
    val tilesetName: String?,
    val tileIndex: Int,
    val water: Boolean,
    val waterBridge: Boolean,
    val lava: Boolean,
    val cliff: Boolean,
    val resourcePool: Boolean,
    val trees: Boolean,
    val blocksBuildings: Boolean,
    val blockLevel: Byte,
)

/**
 * Tile write request for a single tile cell on [layer].
 *
 * When [tilesetName] is `null`, the tile at `([tileX], [tileY])` is cleared.
 */
data class WorldTileMutation(
    val tileX: Int,
    val tileY: Int,
    val layer: WorldMapLayer = WorldMapLayer.GROUND,
    val tilesetName: String? = null,
    val tilesetX: Int = 0,
    val tilesetY: Int = 0,
    val randomize: Boolean = false,
)

/** Partial passability/gameplay property update applied to a ground tile without mutating shared tile templates. */
data class WorldTilePropertyEdit(
    val tileX: Int,
    val tileY: Int,
    val water: Boolean? = null,
    val waterBridge: Boolean? = null,
    val lava: Boolean? = null,
    val cliff: Boolean? = null,
    val resourcePool: Boolean? = null,
    val trees: Boolean? = null,
    val blocksBuildings: Boolean? = null,
    val blockLevel: Byte? = null,
)
