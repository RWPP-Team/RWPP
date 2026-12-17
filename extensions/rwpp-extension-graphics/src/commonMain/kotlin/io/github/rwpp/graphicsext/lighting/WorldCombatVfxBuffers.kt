/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphicsext.lighting

import java.util.concurrent.atomic.AtomicInteger

/**
 * Linearizable wait-free triple buffer (single atomic word packing slot index + dirty bit)
 * transferring pre-allocated primitive state buffers between a single producer thread and a
 * single consumer thread with zero locks, zero allocations, and zero race conditions.
 *
 * Invariant: `{producerIdx, middleState & 3, consumerIdx}` is always a permutation of `{0, 1, 2}`.
 * Only the single producer sets bit 2 (`DIRTY_BIT`) and only the single consumer clears it.
 */
internal class WaitFreeTripleBuffer<T : Any>(a: T, b: T, c: T) {
    private val slots = arrayOf<Any>(a, b, c)
    private var producerIdx: Int = 0
    private var consumerIdx: Int = 1
    private val middleState = AtomicInteger(2) // slot 2, dirty = 0

    /** Exclusive producer-owned buffer for writing the next state. */
    @Suppress("UNCHECKED_CAST")
    fun producerBuffer(): T = slots[producerIdx] as T

    /** Atomically publishes [producerBuffer] (full release semantics) and returns the recycled spare. */
    @Suppress("UNCHECKED_CAST")
    fun publishProducer(): T {
        val prev = middleState.getAndSet(producerIdx or DIRTY_BIT)
        producerIdx = prev and INDEX_MASK
        return slots[producerIdx] as T
    }

    /**
     * Consumer-only call: if a newer buffer has been published, atomically swaps it in
     * (full acquire semantics) and returns the consumer-owned buffer.
     */
    @Suppress("UNCHECKED_CAST")
    fun acquireConsumer(): T {
        if ((middleState.get() and DIRTY_BIT) != 0) {
            val prev = middleState.getAndSet(consumerIdx)
            consumerIdx = prev and INDEX_MASK
        }
        return slots[consumerIdx] as T
    }

    /** Consumer-only read of the currently held buffer without swapping. */
    @Suppress("UNCHECKED_CAST")
    fun currentConsumer(): T = slots[consumerIdx] as T

    private companion object {
        private const val INDEX_MASK = 0x3
        private const val DIRTY_BIT = 0x4
    }
}

/**
 * Pure-primitive per-frame input extracted briefly on the render thread and handed off to the
 * `RWPP-VfxLogic` worker thread. Holds ZERO references to live mutable game engine objects
 * (`Projectile`, `EffectObject`, `OrderableUnit`, `Map`) so the worker thread can never race
 * with `RWGameEngine.updateAllGame`.
 */
internal class VfxFrameFeed {
    companion object {
        const val MAX_FEED_PROJECTILES = 256
        const val MAX_FEED_MUZZLES = 64
        const val MAX_FEED_FRESH_FX = 64
        const val MAX_FEED_LIGHT_FX = 96
        const val MAX_FEED_CHARGES = 24
        const val MAX_FEED_SHIELDS = 24
        const val MAX_FEED_DAMAGE_UNITS = 48
        const val MAX_FEED_VESSELS = 96
        const val MAX_FEED_BARREL_POSES = 48

        // Projectile bitmask flags.
        const val PFLAG_NUKE = 1 shl 0
        const val PFLAG_BEAM = 1 shl 1
        const val PFLAG_DRAW_LINE = 1 shl 2
        const val PFLAG_FLAME_UNIT = 1 shl 3
        const val PFLAG_HEAVY_FLAME = 1 shl 4
        const val PFLAG_LIGHTNING = 1 shl 5
        const val PFLAG_SMOKE_TRAIL = 1 shl 6
        const val PFLAG_HIT_UNDERWATER = 1 shl 7
        const val PFLAG_BALLISTIC_HEAVY = 1 shl 8
        const val PFLAG_CANNON_TRAIL = 1 shl 9
        const val PFLAG_HEAVY_CANNON_TRAIL = 1 shl 10
        const val PFLAG_HEAVY_HOVER = 1 shl 11
        const val PFLAG_WATER_AT_HIT = 1 shl 12
        const val PFLAG_LARGE_HIT = 1 shl 13
        const val PFLAG_HAS_STATIC_TARGET = 1 shl 14
        const val PFLAG_LIGHT_SOURCE = 1 shl 15
        const val PFLAG_INSTANT_HIT = 1 shl 16

        // Muzzle bitmask flags.
        const val MFLAG_HEAVY_HOVER = 1 shl 0
        const val MFLAG_HOVER = 1 shl 1
        const val MFLAG_TORPEDO = 1 shl 2
        const val MFLAG_FLAME_UNIT = 1 shl 3
        const val MFLAG_LIGHTNING = 1 shl 4
        const val MFLAG_OVER_WATER = 1 shl 5
        const val MFLAG_HAS_SOURCE = 1 shl 6
        const val MFLAG_NUKE = 1 shl 7
    }

    var generation: Int = 0
    var mapIdentity: Int = 0
    var dt: Float = 0f
    var paused: Boolean = false
    var viewLeft: Float = 0f
    var viewTop: Float = 0f
    var viewRight: Float = 0f
    var viewBottom: Float = 0f
    var emitTrails: Boolean = false
    var emitCharge: Boolean = false
    var emitWakes: Boolean = false
    var emitDamageSmoke: Boolean = false
    var hdFiringActive: Boolean = false
    var hdChargeOrbsActive: Boolean = false
    var dynamicLightsEnabled: Boolean = false
    var combatParticlesEnabled: Boolean = false

    // 1. Fresh muzzle shots (already deduplicated by seenProjectileIds / turret cooldown on extraction).
    var muzzleCount: Int = 0
    val mX = FloatArray(MAX_FEED_MUZZLES)
    val mY = FloatArray(MAX_FEED_MUZZLES)
    val mZ = FloatArray(MAX_FEED_MUZZLES)
    val mDirRad = FloatArray(MAX_FEED_MUZZLES)
    val mCaliber = FloatArray(MAX_FEED_MUZZLES)
    val mUnitRadius = FloatArray(MAX_FEED_MUZZLES)
    val mUnitId = LongArray(MAX_FEED_MUZZLES)
    val mTurretIdx = IntArray(MAX_FEED_MUZZLES)
    val mHeatTurretIdx = IntArray(MAX_FEED_MUZZLES)
    val mWeaponClass = IntArray(MAX_FEED_MUZZLES)
    val mPalette = IntArray(MAX_FEED_MUZZLES)
    val mColor = IntArray(MAX_FEED_MUZZLES)
    val mFlags = IntArray(MAX_FEED_MUZZLES)

    // 2. Active visible projectiles (drives trails, flame heat-shimmer jackets, palette tracking, & dynamic lights).
    var projCount: Int = 0
    val pId = LongArray(MAX_FEED_PROJECTILES)
    val pX = FloatArray(MAX_FEED_PROJECTILES)
    val pY = FloatArray(MAX_FEED_PROJECTILES)
    val pZ = FloatArray(MAX_FEED_PROJECTILES)
    val pVx = FloatArray(MAX_FEED_PROJECTILES)
    val pVy = FloatArray(MAX_FEED_PROJECTILES)
    val pHitX = FloatArray(MAX_FEED_PROJECTILES)
    val pHitY = FloatArray(MAX_FEED_PROJECTILES)
    val pHitZ = FloatArray(MAX_FEED_PROJECTILES)
    val pTimeAlive = FloatArray(MAX_FEED_PROJECTILES)
    val pLifeTimer = FloatArray(MAX_FEED_PROJECTILES)
    val pCharge = FloatArray(MAX_FEED_PROJECTILES)
    val pDirRad = FloatArray(MAX_FEED_PROJECTILES)
    val pAreaRadius = FloatArray(MAX_FEED_PROJECTILES)
    val pPalette = IntArray(MAX_FEED_PROJECTILES)
    val pColor = IntArray(MAX_FEED_PROJECTILES)
    val pFlags = IntArray(MAX_FEED_PROJECTILES)

    // 3. Fresh combat effects (explosions, shockwaves, impacts, plasma, flame strips).
    var freshFxCount: Int = 0
    val fxX = FloatArray(MAX_FEED_FRESH_FX)
    val fxY = FloatArray(MAX_FEED_FRESH_FX)
    val fxZ = FloatArray(MAX_FEED_FRESH_FX)
    val fxScale = FloatArray(MAX_FEED_FRESH_FX)
    val fxColor = IntArray(MAX_FEED_FRESH_FX)
    val fxStripKind = IntArray(MAX_FEED_FRESH_FX)
    val fxOverWater = BooleanArray(MAX_FEED_FRESH_FX)

    // 4. Light-emitting native effects for off-thread dynamic-light clustering.
    var lightFxCount: Int = 0
    val lfxX = FloatArray(MAX_FEED_LIGHT_FX)
    val lfxY = FloatArray(MAX_FEED_LIGHT_FX)
    val lfxZ = FloatArray(MAX_FEED_LIGHT_FX)
    val lfxRadius = FloatArray(MAX_FEED_LIGHT_FX)
    val lfxIntensity = FloatArray(MAX_FEED_LIGHT_FX)
    val lfxR = FloatArray(MAX_FEED_LIGHT_FX)
    val lfxG = FloatArray(MAX_FEED_LIGHT_FX)
    val lfxB = FloatArray(MAX_FEED_LIGHT_FX)

    // 5. Charging combat turrets.
    var chargeCount: Int = 0
    val chX = FloatArray(MAX_FEED_CHARGES)
    val chY = FloatArray(MAX_FEED_CHARGES)
    val chZ = FloatArray(MAX_FEED_CHARGES)
    val chProgress = FloatArray(MAX_FEED_CHARGES)
    val chHasNativeOrb = BooleanArray(MAX_FEED_CHARGES)

    // 6. Active shield hits.
    var shieldCount: Int = 0
    val shX = FloatArray(MAX_FEED_SHIELDS)
    val shY = FloatArray(MAX_FEED_SHIELDS)
    val shZ = FloatArray(MAX_FEED_SHIELDS)
    val shRadius = FloatArray(MAX_FEED_SHIELDS)
    val shRatio = FloatArray(MAX_FEED_SHIELDS)

    // 7. Critically damaged hulls (smoke, embers & short-circuit electrical arcs).
    var dmgCount: Int = 0
    val dmX = FloatArray(MAX_FEED_DAMAGE_UNITS)
    val dmY = FloatArray(MAX_FEED_DAMAGE_UNITS)
    val dmZ = FloatArray(MAX_FEED_DAMAGE_UNITS)
    val dmRadius = FloatArray(MAX_FEED_DAMAGE_UNITS)
    val dmHpRatio = FloatArray(MAX_FEED_DAMAGE_UNITS)
    val dmIsBuilding = BooleanArray(MAX_FEED_DAMAGE_UNITS)

    // 8. Surface vessels moving on water (wake simulation).
    var vesselCount: Int = 0
    val vsId = LongArray(MAX_FEED_VESSELS)
    val vsX = FloatArray(MAX_FEED_VESSELS)
    val vsY = FloatArray(MAX_FEED_VESSELS)
    val vsRadius = FloatArray(MAX_FEED_VESSELS)

    // 9. Live muzzle poses for currently tracked hot barrels.
    var barrelPoseCount: Int = 0
    val bpUnitId = LongArray(MAX_FEED_BARREL_POSES)
    val bpTurretIdx = IntArray(MAX_FEED_BARREL_POSES)
    val bpX = FloatArray(MAX_FEED_BARREL_POSES)
    val bpY = FloatArray(MAX_FEED_BARREL_POSES)
    val bpZ = FloatArray(MAX_FEED_BARREL_POSES)
    val bpAngleRad = FloatArray(MAX_FEED_BARREL_POSES)

    fun resetCounts() {
        muzzleCount = 0
        projCount = 0
        freshFxCount = 0
        lightFxCount = 0
        chargeCount = 0
        shieldCount = 0
        dmgCount = 0
        vesselCount = 0
        barrelPoseCount = 0
    }
}

/**
 * Pre-baked, world-space flat render command snapshot produced exclusively by `RWPP-VfxLogic`
 * and read lock-free by the OpenGL / Canvas render thread.
 *
 * All coordinates are stored in **world space** `(wx, wy - wz)` so the render thread only
 * subtracts live `(engine.cameraRenderX, engine.cameraRenderY)` — guaranteeing zero camera-pan
 * lag even while physics & baking execute asynchronously on another core!
 */
internal class VfxRenderSnapshot {
    companion object {
        const val MAX_SNAP_PARTICLES = 768
        const val MAX_SNAP_DECALS = 360
        const val MAX_SNAP_BARRELS = 48
        const val MAX_SNAP_CHARGES = 24
        const val MAX_SNAP_SHIMMERS = 192
        const val MAX_SNAP_SUPPRESSED = 32
    }

    var generation: Int = 0
    var mapIdentity: Int = 0
    var builtNanos: Long = 0L
    var totalActiveParticles: Int = 0
    var totalActiveDecals: Int = 0
    var totalActiveHeatShimmers: Int = 0
    var totalActiveScorchZones: Int = 0

    // 1. Pre-baked ground decals (drawn after map.drawMap, under units & shadows).
    var decalCount: Int = 0
    val dWorldX = FloatArray(MAX_SNAP_DECALS)
    val dWorldY = FloatArray(MAX_SNAP_DECALS)
    val dW = FloatArray(MAX_SNAP_DECALS)
    val dH = FloatArray(MAX_SNAP_DECALS)
    val dAngleDeg = FloatArray(MAX_SNAP_DECALS)
    val dAlpha = IntArray(MAX_SNAP_DECALS)
    val dKind = IntArray(MAX_SNAP_DECALS)

    // 2. Pre-baked particles ordered strictly Back -> Mid -> Front (single flat draw loop on GL!).
    var particleCount: Int = 0
    val pWorldX = FloatArray(MAX_SNAP_PARTICLES)
    val pWorldY = FloatArray(MAX_SNAP_PARTICLES)
    val pW = FloatArray(MAX_SNAP_PARTICLES)
    val pH = FloatArray(MAX_SNAP_PARTICLES)
    val pAngleDeg = FloatArray(MAX_SNAP_PARTICLES)
    val pSpriteCode = IntArray(MAX_SNAP_PARTICLES) // Resolved atlas rect index (0..7 = fireball frames, 8+ = sprites)
    val pColorArgb = IntArray(MAX_SNAP_PARTICLES)  // Packed (alpha<<24)|(r<<16)|(g<<8)|b
    val pUntinted = BooleanArray(MAX_SNAP_PARTICLES)
    // Optional airborne brass-casing ground shadow (drawn right before the casing when pShadowAlpha > 0).
    val pShadowAlpha = IntArray(MAX_SNAP_PARTICLES)
    val pShadowWorldX = FloatArray(MAX_SNAP_PARTICLES)
    val pShadowWorldY = FloatArray(MAX_SNAP_PARTICLES)
    val pShadowW = FloatArray(MAX_SNAP_PARTICLES)
    val pShadowH = FloatArray(MAX_SNAP_PARTICLES)

    // 3. Pre-baked hot barrel overheat sleeves + hot tips.
    var barrelCount: Int = 0
    val bWorldX = FloatArray(MAX_SNAP_BARRELS)
    val bWorldY = FloatArray(MAX_SNAP_BARRELS)
    val bW = FloatArray(MAX_SNAP_BARRELS)
    val bH = FloatArray(MAX_SNAP_BARRELS)
    val bAngleDeg = FloatArray(MAX_SNAP_BARRELS)
    val bColorArgb = IntArray(MAX_SNAP_BARRELS)
    val bTipAlpha = IntArray(MAX_SNAP_BARRELS)
    val bTipWorldX = FloatArray(MAX_SNAP_BARRELS)
    val bTipWorldY = FloatArray(MAX_SNAP_BARRELS)
    val bTipSize = FloatArray(MAX_SNAP_BARRELS)
    val bTipColorArgb = IntArray(MAX_SNAP_BARRELS)

    // Active hot-barrel keys published back so GL extractor only queries turret poses for tracked hot barrels!
    var trackedBarrelKeyCount: Int = 0
    val trackedBarrelUnitIds = LongArray(MAX_SNAP_BARRELS)
    val trackedBarrelTurretIdx = IntArray(MAX_SNAP_BARRELS)

    // 4. Pre-baked immediate charge weapon cores.
    var chargeCount: Int = 0
    val cWorldX = FloatArray(MAX_SNAP_CHARGES)
    val cWorldY = FloatArray(MAX_SNAP_CHARGES)
    val cGlowSize = FloatArray(MAX_SNAP_CHARGES)
    val cGlowAlpha = IntArray(MAX_SNAP_CHARGES)
    val cGlintSize = FloatArray(MAX_SNAP_CHARGES)
    val cGlintAlpha = IntArray(MAX_SNAP_CHARGES)

    // 5. Pre-baked flamethrower stream + cooling scorch heat-air shimmer envelopes (layer3 displacement!).
    var shimmerCount: Int = 0
    val sWorldX = FloatArray(MAX_SNAP_SHIMMERS)
    val sWorldY = FloatArray(MAX_SNAP_SHIMMERS)
    val sW = FloatArray(MAX_SNAP_SHIMMERS)
    val sH = FloatArray(MAX_SNAP_SHIMMERS)
    val sAlpha = IntArray(MAX_SNAP_SHIMMERS)

    // 6. Pre-clustered world-space dynamic lights (top 6 brightest lights, projected to UV on GL in <0.001ms!).
    var dynamicLightsValid: Boolean = false
    var lightCount: Int = 0
    val lWorldX = FloatArray(WORLD_MAX_DYNAMIC_LIGHTS)
    val lScreenWorldY = FloatArray(WORLD_MAX_DYNAMIC_LIGHTS) // wy - height
    val lHeight = FloatArray(WORLD_MAX_DYNAMIC_LIGHTS)
    val lRadius = FloatArray(WORLD_MAX_DYNAMIC_LIGHTS)
    val lIntensity = FloatArray(WORLD_MAX_DYNAMIC_LIGHTS)
    val lR = FloatArray(WORLD_MAX_DYNAMIC_LIGHTS)
    val lG = FloatArray(WORLD_MAX_DYNAMIC_LIGHTS)
    val lB = FloatArray(WORLD_MAX_DYNAMIC_LIGHTS)

    // 7. Published orange-explosion suppression ring (read lock-free by EffectObject.draw mixin).
    var suppressedCount: Int = 0
    val supX = FloatArray(MAX_SNAP_SUPPRESSED)
    val supY = FloatArray(MAX_SNAP_SUPPRESSED)
    val supAgeSec = FloatArray(MAX_SNAP_SUPPRESSED)

    fun clearAll(gen: Int) {
        generation = gen
        mapIdentity = 0
        builtNanos = 0L
        totalActiveParticles = 0
        totalActiveDecals = 0
        totalActiveHeatShimmers = 0
        totalActiveScorchZones = 0
        decalCount = 0
        particleCount = 0
        barrelCount = 0
        trackedBarrelKeyCount = 0
        chargeCount = 0
        shimmerCount = 0
        dynamicLightsValid = false
        lightCount = 0
        suppressedCount = 0
    }
}
