/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphicsext.lighting

import android.graphics.ColorFilter
import android.graphics.LightingColorFilter
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import com.corrodinggames.rts.game.Projectile
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.air.GunShip
import com.corrodinggames.rts.game.units.custom.CustomUnit
import com.corrodinggames.rts.game.units.land.HeavyHoverTank
import com.corrodinggames.rts.game.units.land.HeavyTank
import com.corrodinggames.rts.game.units.land.HoverTank
import com.corrodinggames.rts.game.units.land.LaserTank
import com.corrodinggames.rts.game.units.land.MammothTank
import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwpp.graphicsext.textures.WorldHdTextures
import com.corrodinggames.rts.gameFramework.effects.EffectEngine
import com.corrodinggames.rts.gameFramework.effects.EffectObject
import com.corrodinggames.rts.gameFramework.effects.ImageStrip
import com.corrodinggames.rts.gameFramework.render.BitmapOrTexture
import com.corrodinggames.rts.gameFramework.render.GraphicsEngine
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt
import com.corrodinggames.rts.game.map.Map as NativeMap

/**
 * Purely client-side, zero-desync combat VFX & particle renderer built on realistic pre-colored
 * procedural sprite textures ([WorldCombatVfxSprites]).
 *
 * Key design invariants:
 * - Uses a plain [Paint] (never `UniquePaint`) so desktop `JavaCanvas` never skips per-particle
 *   color, alpha, or `LightingColorFilter` updates when batching from a single atlas texture.
 * - Always computes anchored sprite center offsets analytically along the barrel direction and
 *   draws centered on `(drawCx, drawCy)` so desktop `JavaCanvas.rotate` never hits its unscaled
 *   off-center pivot path.
 * - Strictly gates heavy forward-arc muzzle impulse effects to slow-firing heavy ballistic cannons
 *   (checked via `OrderableUnit.getTurretShootDelay` + per-turret cooldown), keeping rapid-fire
 *   mechs, autocannons, lasers, and missiles clean, readable, and non-flickering.
 * - Uses blackbody start->end color cooling and dark-soot contrast layers for HD visual depth.
 */
internal object WorldCombatParticles {
    private const val MAX_PARTICLES = 768
    private const val MAX_GROUND_DECALS = 360
    private const val MAX_HOT_BARRELS = 48
    private const val MAX_HEAT_SHIMMERS = 72
    private const val MAX_SCORCH_ZONES = 28
    private const val MAX_SINKING_ZONES = 16
    private const val MAX_NUKE_TRACK = 8
    private const val MAX_NUKE_STAGES = 6
    private const val MAX_CHARGE_MUZZLES = 24
    private const val PROJ_PALETTE_TRACK_SLOTS = 192
    private const val SUPPRESSED_ORANGE_SLOTS = 32
    private const val WAKE_TRACK_SLOTS = 256
    private const val SEEN_PROJ_BUCKETS = 128 // 4-way set-associative = 512 slots, O(1) lookup
    private const val TURRET_COOLDOWN_SLOTS = 256
    private const val RECENT_EXPLOSION_SLOTS = 32
    private const val FILTER_CACHE_SIZE = 256

    private const val DEG_TO_RAD = (PI / 180.0).toFloat()
    private const val RAD_TO_DEG = (180.0 / PI).toFloat()
    private const val TWO_PI = (PI * 2.0).toFloat()

    // Weapon archetype classification.
    private const val WEAPON_RAPID_LIGHT = 0
    private const val WEAPON_MEDIUM_CANNON = 1
    private const val WEAPON_HEAVY_CANNON = 2
    private const val WEAPON_MISSILE_ROCKET = 3
    private const val WEAPON_ENERGY = 4

    // Sprite kinds mapped into WorldCombatVfxSprites atlas rects.
    private const val SPRITE_FIREBALL = 0
    private const val SPRITE_MUZZLE_FAN = 1
    private const val SPRITE_IMPULSE_ARC = 2
    private const val SPRITE_ELLIPTICAL_SHOCK = 3
    private const val SPRITE_MIST_SHOCK = 4
    private const val SPRITE_SHOCK_CRESCENT = 5
    private const val SPRITE_CIRCULAR_SHOCK = 6
    private const val SPRITE_SMOKE_A = 7
    private const val SPRITE_SMOKE_B = 8
    private const val SPRITE_DUST = 9
    private const val SPRITE_WATER_SPLASH = 10
    private const val SPRITE_OPTICAL_FLARE = 11
    private const val SPRITE_SOFT_GLOW = 12
    private const val SPRITE_MUZZLE_CORE = 13
    private const val SPRITE_CHARGE_VORTEX = 14
    private const val SPRITE_LONG_STREAK = 15
    private const val SPRITE_SPARK_FLECK = 16
    private const val SPRITE_DEBRIS_A = 17
    private const val SPRITE_DEBRIS_B = 18
    private const val SPRITE_DEBRIS_C = 19
    private const val SPRITE_SHELL_CASING = 20
    private const val SPRITE_ENERGY_PLASMA_BURST = 21
    private const val SPRITE_ENERGY_PLASMA_RING = 22
    private const val SPRITE_FLAME_PLUME = 23
    private const val SPRITE_FLAME_TONGUE = 24
    private const val SPRITE_LIGHTNING_BURST_A = 25
    private const val SPRITE_LIGHTNING_BURST_B = 26
    private const val SPRITE_LIGHTNING_ARC_BOLT = 27
    private const val SPRITE_LIGHTNING_CORONA_RING = 28
    private const val SPRITE_HEX_SHIELD_RIPPLE = 29
    private const val SPRITE_SONIC_BOOM_CONE = 30

    // Ground decal kinds.
    private const val DECAL_SCORCH = 0
    private const val DECAL_WATER_RING = 1
    private const val DECAL_BOW_WAVE = 2
    private const val DECAL_WAKE_FOAM = 3
    private const val DECAL_TREAD_MARK = 4
    private const val DECAL_CRATER_3D = 5
    private const val DECAL_OIL_SLICK = 6

    // Easing modes.
    private const val EASE_LINEAR = 0
    private const val EASE_SNAP_OUT = 1 // 1 - (1-t)^3
    private const val EASE_EASE_OUT = 2 // 1 - (1-t)^2

    // Draw order passes (0 = dark smoke/shockwaves, 1 = fireballs/splashes/shrapnel, 2 = bright muzzle/streaks/sparks).
    private const val LAYER_BACK = 0
    private const val LAYER_MID = 1
    private const val LAYER_FRONT = 2

    // Native effect strip classification.
    private const val STRIP_NONE = 0
    private const val STRIP_EXPLOSION_BIG = 1
    private const val STRIP_EXPLOSION_BITS = 2
    private const val STRIP_SHOCKWAVE = 3
    private const val STRIP_FLAME = 4
    private const val STRIP_PLASMA = 5
    private const val STRIP_LIGHTNING_SHOCK = 6
    private const val STRIP_SHOCKWAVE_LARGE = 7
    private const val STRIP_NUKE_DETONATION = 8

    // Structure-of-arrays fixed particle pool (zero per-particle allocations).
    private val px = FloatArray(MAX_PARTICLES)
    private val py = FloatArray(MAX_PARTICLES)
    private val pz = FloatArray(MAX_PARTICLES)
    private val vx = FloatArray(MAX_PARTICLES)
    private val vy = FloatArray(MAX_PARTICLES)
    private val vz = FloatArray(MAX_PARTICLES)
    private val age = FloatArray(MAX_PARTICLES)
    private val life = FloatArray(MAX_PARTICLES)
    private val wStart = FloatArray(MAX_PARTICLES)
    private val wEnd = FloatArray(MAX_PARTICLES)
    private val hStart = FloatArray(MAX_PARTICLES)
    private val hEnd = FloatArray(MAX_PARTICLES)
    private val anchorY = FloatArray(MAX_PARTICLES) // 0.5 = centered; 0.89 = anchored at barrel mouth
    private val dirRadArr = FloatArray(MAX_PARTICLES) // forward barrel direction (rad) for anchored offset math
    private val drag = FloatArray(MAX_PARTICLES)
    private val gravity = FloatArray(MAX_PARTICLES)
    private val rotDeg = FloatArray(MAX_PARTICLES)
    private val rotSpeed = FloatArray(MAX_PARTICLES)
    private val rStart = FloatArray(MAX_PARTICLES)
    private val gStart = FloatArray(MAX_PARTICLES)
    private val bStart = FloatArray(MAX_PARTICLES)
    private val rEnd = FloatArray(MAX_PARTICLES)
    private val gEnd = FloatArray(MAX_PARTICLES)
    private val bEnd = FloatArray(MAX_PARTICLES)
    private val baseAlpha = FloatArray(MAX_PARTICLES)
    private val spriteKind = IntArray(MAX_PARTICLES)
    private val easeMode = IntArray(MAX_PARTICLES)
    private val layerIdx = IntArray(MAX_PARTICLES)
    private val alignVel = BooleanArray(MAX_PARTICLES)
    private val untinted = BooleanArray(MAX_PARTICLES)
    private var activeCount = 0

    // Fixed ground decal pool (drawn UNDER units & shadows).
    private val dx = FloatArray(MAX_GROUND_DECALS)
    private val dy = FloatArray(MAX_GROUND_DECALS)
    private val dVx = FloatArray(MAX_GROUND_DECALS)
    private val dVy = FloatArray(MAX_GROUND_DECALS)
    private val dAge = FloatArray(MAX_GROUND_DECALS)
    private val dLife = FloatArray(MAX_GROUND_DECALS)
    private val dWStart = FloatArray(MAX_GROUND_DECALS)
    private val dWEnd = FloatArray(MAX_GROUND_DECALS)
    private val dHStart = FloatArray(MAX_GROUND_DECALS)
    private val dHEnd = FloatArray(MAX_GROUND_DECALS)
    private val dRotDeg = FloatArray(MAX_GROUND_DECALS)
    private val dAlpha = FloatArray(MAX_GROUND_DECALS)
    private val dKind = IntArray(MAX_GROUND_DECALS)
    private var activeDecalCount = 0

    // Per-vessel wake tracker (zero allocation open-addressed slot cache by unit id).
    private val wakeTrackId = LongArray(WAKE_TRACK_SLOTS) { Long.MIN_VALUE }
    private val wakeLastX = FloatArray(WAKE_TRACK_SLOTS)
    private val wakeLastY = FloatArray(WAKE_TRACK_SLOTS)
    private val wakeLastTime = FloatArray(WAKE_TRACK_SLOTS)
    private var wakeEmitAccum = 0f

    // Hot-barrel tracker (worker-owned, primitive unitId keys — zero OrderableUnit refs off-thread!).
    private val hbUnitId = LongArray(MAX_HOT_BARRELS) { Long.MIN_VALUE }
    private val hbTurret = IntArray(MAX_HOT_BARRELS)
    private val hbTimeLeft = FloatArray(MAX_HOT_BARRELS)
    private val hbMaxTime = FloatArray(MAX_HOT_BARRELS)
    private val hbEmitAccum = FloatArray(MAX_HOT_BARRELS)
    private val hbHeat = FloatArray(MAX_HOT_BARRELS)
    private val hbBarrelLen = FloatArray(MAX_HOT_BARRELS)
    private val hbHeavy = BooleanArray(MAX_HOT_BARRELS)
    private val hbLastX = FloatArray(MAX_HOT_BARRELS)
    private val hbLastY = FloatArray(MAX_HOT_BARRELS)
    private val hbLastZ = FloatArray(MAX_HOT_BARRELS)
    private val hbLastAngleRad = FloatArray(MAX_HOT_BARRELS)
    private val hbHasPose = BooleanArray(MAX_HOT_BARRELS)
    private var activeHotBarrelCount = 0

    // Localized rising hot-air shimmer distortion zones (strictly for flamethrower turrets & Flame Mech).
    private val hsX = FloatArray(MAX_HEAT_SHIMMERS)
    private val hsY = FloatArray(MAX_HEAT_SHIMMERS)
    private val hsZ = FloatArray(MAX_HEAT_SHIMMERS)
    private val hsAge = FloatArray(MAX_HEAT_SHIMMERS)
    private val hsLife = FloatArray(MAX_HEAT_SHIMMERS)
    private val hsRadius = FloatArray(MAX_HEAT_SHIMMERS)
    private val hsStrength = FloatArray(MAX_HEAT_SHIMMERS)
    private val hsPhase = FloatArray(MAX_HEAT_SHIMMERS)
    private var activeHeatShimmerCount = 0
    private var hasLiveFlameStream = false

    // Active scorching ground fire zones spawned strictly at flamethrower turret / flame-mech attack points.
    private val sfX = FloatArray(MAX_SCORCH_ZONES)
    private val sfY = FloatArray(MAX_SCORCH_ZONES)
    private val sfZ = FloatArray(MAX_SCORCH_ZONES)
    private val sfTimeLeft = FloatArray(MAX_SCORCH_ZONES)
    private val sfMaxTime = FloatArray(MAX_SCORCH_ZONES)
    private val sfEmitAccum = FloatArray(MAX_SCORCH_ZONES)
    private val sfRadius = FloatArray(MAX_SCORCH_ZONES)
    private val sfHeavy = BooleanArray(MAX_SCORCH_ZONES)
    private var activeScorchZoneCount = 0

    // Active sinking naval wreck zones (multi-second churning white bubbles + surface rings over iridescent oil slick).
    private val skX = FloatArray(MAX_SINKING_ZONES)
    private val skY = FloatArray(MAX_SINKING_ZONES)
    private val skRadius = FloatArray(MAX_SINKING_ZONES)
    private val skTimeLeft = FloatArray(MAX_SINKING_ZONES)
    private val skMaxTime = FloatArray(MAX_SINKING_ZONES)
    private val skEmitAccum = FloatArray(MAX_SINKING_ZONES)
    private var activeSinkingZoneCount = 0

    // Active nuke projectile position ring (keyed by projectile ID to avoid duplicate slots per nuke)
    // & multi-stage nuclear detonation sequencer.
    private val nkId = LongArray(MAX_NUKE_TRACK) { Long.MIN_VALUE }
    private val nkX = FloatArray(MAX_NUKE_TRACK)
    private val nkY = FloatArray(MAX_NUKE_TRACK)
    private val nkTime = FloatArray(MAX_NUKE_TRACK) { -10f }
    private var nkWrite = 0
    private val nsX = FloatArray(MAX_NUKE_STAGES)
    private val nsY = FloatArray(MAX_NUKE_STAGES)
    private val nsZ = FloatArray(MAX_NUKE_STAGES)
    private val nsAge = FloatArray(MAX_NUKE_STAGES)
    private val nsOverWater = BooleanArray(MAX_NUKE_STAGES)
    private val nsStageFlags = IntArray(MAX_NUKE_STAGES)
    private val nsAshAccum = FloatArray(MAX_NUKE_STAGES)
    private var activeNukeStageCount = 0

    // Chromatic projectile impact tracker: maps recent plasma/hover-laser/lightning projectile positions
    // to their exact impact palette so explosions & native explosion sprite tinting stay color-matched.
    private val ptId = LongArray(PROJ_PALETTE_TRACK_SLOTS) { Long.MIN_VALUE }
    private val ptX = FloatArray(PROJ_PALETTE_TRACK_SLOTS)
    private val ptY = FloatArray(PROJ_PALETTE_TRACK_SLOTS)
    private val ptPalette = IntArray(PROJ_PALETTE_TRACK_SLOTS)
    private val ptColor = IntArray(PROJ_PALETTE_TRACK_SLOTS)
    private val ptTime = FloatArray(PROJ_PALETTE_TRACK_SLOTS) { -10f }

    // Short-lived suppression markers so native orange explode_big/explode_bits sprites do not clash
    // underneath our blue plasma, green hover-laser, or electric lightning detonations.
    private val supX = FloatArray(SUPPRESSED_ORANGE_SLOTS)
    private val supY = FloatArray(SUPPRESSED_ORANGE_SLOTS)
    private val supTime = FloatArray(SUPPRESSED_ORANGE_SLOTS) { -10f }
    private var supWrite = 0
    private var damageSmokeAccum = 0f

    // Independent client-side xorshift RNG (never touches simulation RNG).
    private var rngState = 0x5EED1234

    // World identity, deduplication & rate-limiting caches.
    private var activeMap: NativeMap? = null
    private val seenProjectileIds = LongArray(SEEN_PROJ_BUCKETS * 4)
    private val seenProjectileNextWay = ByteArray(SEEN_PROJ_BUCKETS)
    private val turretCooldownKey = LongArray(TURRET_COOLDOWN_SLOTS) { Long.MIN_VALUE }
    private val turretCooldownTime = FloatArray(TURRET_COOLDOWN_SLOTS)
    private val recentExpX = FloatArray(RECENT_EXPLOSION_SLOTS)
    private val recentExpY = FloatArray(RECENT_EXPLOSION_SLOTS)
    private val recentExpTime = FloatArray(RECENT_EXPLOSION_SLOTS) { -10f }
    private var recentExpWrite = 0
    private var lastEffectLife = FloatArray(0)
    private var lastEffectActive = BooleanArray(0)
    private var cachedStrips: Array<ImageStrip>? = null
    private var stripKinds = IntArray(0)
    private var lightStripKinds = IntArray(0)
    private var trailEmitAccum = 0f
    private var chargeEmitAccum = 0f
    private var carriedDt = 0f
    @Volatile
    private var visualTime = 0f
    private var workerVisualTime = 0f
    private var workerGeneration = 0

    // Wait-free triple-buffered logic/render separation channels (GL Thread <-> RWPP-VfxLogic Worker).
    private val feedChannel = WaitFreeTripleBuffer(VfxFrameFeed(), VfxFrameFeed(), VfxFrameFeed())
    private val snapChannel = WaitFreeTripleBuffer(VfxRenderSnapshot(), VfxRenderSnapshot(), VfxRenderSnapshot())
    private val clearGen = AtomicInteger(0)
    private val workerStepRunnable = Runnable { runWorkerStep() }

    // Lock-free SPSC ring forwarding factory/ambient VFX events from GL draw hooks to worker.
    private const val FACTORY_FX_SIZE = 512
    private const val FACTORY_FX_MASK = FACTORY_FX_SIZE - 1
    private val ffWrite = AtomicInteger(0)
    private val ffRead = AtomicInteger(0)
    private val ffKind = IntArray(FACTORY_FX_SIZE) // 1=weld spark, 2=steam, 3=laser spark, 4=wingtip contrail, 5=jet wake, 6=heavy fusion wake, 7=rotor air disturbance, 8=damaged arc, 9=tank tread, 10=shield hex ripple, 11=sonic boom cone, 12=naval sinking zone
    private val ffX = FloatArray(FACTORY_FX_SIZE)
    private val ffY = FloatArray(FACTORY_FX_SIZE)
    private val ffZ = FloatArray(FACTORY_FX_SIZE)
    private val ffVx = FloatArray(FACTORY_FX_SIZE)
    private val ffVy = FloatArray(FACTORY_FX_SIZE)
    private val ffExtra = FloatArray(FACTORY_FX_SIZE)

    // GL-thread fast palette ring for zero-latency same-frame orange-explosion suppression.
    private const val GL_PAL_SLOTS = 128
    private val glPalX = FloatArray(GL_PAL_SLOTS)
    private val glPalY = FloatArray(GL_PAL_SLOTS)
    private val glPalKind = IntArray(GL_PAL_SLOTS)
    private val glPalTime = FloatArray(GL_PAL_SLOTS) { -10f }
    private var glPalWrite = 0

    // Worker-only dynamic light clustering buffers (top 6 brightest visible combat lights).
    private val wlScores = FloatArray(WORLD_MAX_DYNAMIC_LIGHTS)
    private val wlMergeRadiusSq = 22f * 22f
    private val lightKindNone = 0
    private val lightKindGlow = 1
    private val lightKindExplosion = 2
    private val lightKindFlame = 3
    private val lightKindShockwave = 4
    private val lightKindLightning = 5

    // Single-pass layered render index buckets (worker-only, zero per-frame allocations).
    private val bucketBack = IntArray(MAX_PARTICLES)
    private val bucketMid = IntArray(MAX_PARTICLES)
    private val bucketFront = IntArray(MAX_PARTICLES)

    // Pre-resolved flat sprite rect table indexed by snapshot pSpriteCode (0..7 fireball, 8+ sprites).
    private val spriteRectTable: Array<Rect> = arrayOf(
        WorldCombatVfxSprites.FIREBALL_FRAMES[0],
        WorldCombatVfxSprites.FIREBALL_FRAMES[1],
        WorldCombatVfxSprites.FIREBALL_FRAMES[2],
        WorldCombatVfxSprites.FIREBALL_FRAMES[3],
        WorldCombatVfxSprites.FIREBALL_FRAMES[4],
        WorldCombatVfxSprites.FIREBALL_FRAMES[5],
        WorldCombatVfxSprites.FIREBALL_FRAMES[6],
        WorldCombatVfxSprites.FIREBALL_FRAMES[7],
        WorldCombatVfxSprites.MUZZLE_BLAST_FAN,       // 8
        WorldCombatVfxSprites.IMPULSE_ARC_BURST,      // 9
        WorldCombatVfxSprites.ELLIPTICAL_SHOCKWAVE,   // 10
        WorldCombatVfxSprites.SOFT_MIST_SHOCK,        // 11
        WorldCombatVfxSprites.SHOCK_ARC_CRESCENT,     // 12
        WorldCombatVfxSprites.CIRCULAR_SHOCKWAVE,     // 13
        WorldCombatVfxSprites.SMOKE_PUFF_A,           // 14
        WorldCombatVfxSprites.SMOKE_PUFF_B,           // 15
        WorldCombatVfxSprites.DUST_CLUMP,             // 16
        WorldCombatVfxSprites.WATER_SPLASH,           // 17
        WorldCombatVfxSprites.OPTICAL_FLARE,          // 18
        WorldCombatVfxSprites.SOFT_GLOW,              // 19
        WorldCombatVfxSprites.MUZZLE_FLASH_CORE,      // 20
        WorldCombatVfxSprites.CHARGE_VORTEX,          // 21
        WorldCombatVfxSprites.LONG_STREAK,            // 22
        WorldCombatVfxSprites.SPARK_FLECK,            // 23
        WorldCombatVfxSprites.DEBRIS_SHARD_A,         // 24
        WorldCombatVfxSprites.DEBRIS_SHARD_B,         // 25
        WorldCombatVfxSprites.DEBRIS_SHARD_C,         // 26
        WorldCombatVfxSprites.SHELL_CASING,           // 27
        WorldCombatVfxSprites.ENERGY_PLASMA_BURST,    // 28
        WorldCombatVfxSprites.ENERGY_PLASMA_RING,     // 29
        WorldCombatVfxSprites.FLAME_PLUME,            // 30
        WorldCombatVfxSprites.FLAME_TONGUE,           // 31
        WorldCombatVfxSprites.LIGHTNING_BURST_A,      // 32
        WorldCombatVfxSprites.LIGHTNING_BURST_B,      // 33
        WorldCombatVfxSprites.LIGHTNING_ARC_BOLT,     // 34
        WorldCombatVfxSprites.LIGHTNING_CORONA_RING,  // 35
        WorldCombatVfxSprites.HEX_SHIELD_RIPPLE,      // 36
        WorldCombatVfxSprites.SONIC_BOOM_CONE,        // 37
    )

    // Frame-cached active heavy charge weapon muzzles (GL-side cache for WorldDynamicLights fallback).
    private val chargeMuzzleX = FloatArray(MAX_CHARGE_MUZZLES)
    private val chargeMuzzleY = FloatArray(MAX_CHARGE_MUZZLES)
    private val chargeMuzzleZ = FloatArray(MAX_CHARGE_MUZZLES)
    private val chargeMuzzleProgress = FloatArray(MAX_CHARGE_MUZZLES)
    private val chargeHasNativeOrb = BooleanArray(MAX_CHARGE_MUZZLES)
    private var activeChargeCount = 0
    private var chargeCacheMap: NativeMap? = null
    private var chargeCacheNanos = 0L

    // Zero-allocation RGB scratch fields for resolveRgbInto() (worker-side) and GL light extraction.
    private var tmpR = 1f
    private var tmpG = 1f
    private var tmpB = 1f
    private var glTmpR = 1f
    private var glTmpG = 1f
    private var glTmpB = 1f

    // CRITICAL: Plain Paint (NOT UniquePaint!) so JavaCanvas updates color/alpha on every draw.
    private val spritePaint = Paint().apply {
        setAntiAlias(true)
        setFilterBitmap(true)
    }
    private val drawDest = RectF()
    private val filterKeys = IntArray(FILTER_CACHE_SIZE) { -1 }
    private val filterValues = arrayOfNulls<LightingColorFilter>(FILTER_CACHE_SIZE)
    private val androidTintLookup: (Int) -> ColorFilter? = { argb -> getTintFilterArgb(argb) }

    internal fun activeParticleCount(): Int {
        val snap = snapChannel.currentConsumer()
        return if (snap.generation == clearGen.get() && snap.builtNanos != 0L) snap.totalActiveParticles else activeCount
    }

    internal fun activeGroundDecalCount(): Int {
        val snap = snapChannel.currentConsumer()
        return if (snap.generation == clearGen.get() && snap.builtNanos != 0L) snap.totalActiveDecals else activeDecalCount
    }

    internal fun activeHeatShimmerCount(): Int {
        val snap = snapChannel.currentConsumer()
        return if (snap.generation == clearGen.get() && snap.builtNanos != 0L) snap.totalActiveHeatShimmers else activeHeatShimmerCount
    }

    internal fun activeScorchZoneCount(): Int {
        val snap = snapChannel.currentConsumer()
        return if (snap.generation == clearGen.get() && snap.builtNanos != 0L) snap.totalActiveScorchZones else activeScorchZoneCount
    }

    internal fun currentVisualTime(): Float = visualTime

    internal fun hasActiveHeatShimmers(): Boolean {
        if (!WorldGraphicsEnhancements.isEnhancedWorldRenderingEnabled() ||
            !WorldGraphicsEnhancements.combatParticlesEnabled()
        ) {
            return false
        }
        val snap = snapChannel.currentConsumer()
        if (snap.generation == clearGen.get() && snap.shimmerCount > 0) return true
        return activeHeatShimmerCount > 0
    }

    internal fun hasFreshChargeCache(map: NativeMap): Boolean =
        chargeCacheMap === map && (System.nanoTime() - chargeCacheNanos) < 50_000_000L

    internal fun cachedChargeCount(): Int = activeChargeCount
    internal fun cachedChargeX(index: Int): Float = chargeMuzzleX[index]
    internal fun cachedChargeY(index: Int): Float = chargeMuzzleY[index]
    internal fun cachedChargeZ(index: Int): Float = chargeMuzzleZ[index]
    internal fun cachedChargeProgress(index: Int): Float = chargeMuzzleProgress[index]

    /**
     * Projects the top-6 world-space dynamic lights already clustered off-thread by `RWPP-VfxLogic`
     * into live screen UV coordinates. Returns `-1` if no fresh async light snapshot is available
     * for [map], allowing [WorldDynamicLightSet] to fall back cleanly to synchronous sampling.
     */
    internal fun projectAsyncDynamicLights(
        map: NativeMap,
        worldOriginX: Float,
        worldOriginY: Float,
        invViewW: Float,
        invViewH: Float,
        outPositions: FloatArray,
        outColors: FloatArray,
    ): Int {
        val snap = snapChannel.currentConsumer()
        if (!snap.dynamicLightsValid || snap.generation != clearGen.get()) return -1
        if (snap.mapIdentity != System.identityHashCode(map)) return -1
        if ((System.nanoTime() - snap.builtNanos) > 200_000_000L) return -1
        val count = snap.lightCount.coerceIn(0, WORLD_MAX_DYNAMIC_LIGHTS)
        for (i in 0 until count) {
            val base = i * 4
            outPositions[base] = (snap.lWorldX[i] - worldOriginX) * invViewW
            outPositions[base + 1] = (snap.lScreenWorldY[i] - worldOriginY) * invViewH
            outPositions[base + 2] = snap.lRadius[i]
            outPositions[base + 3] = snap.lIntensity[i]
            outColors[base] = snap.lR[i]
            outColors[base + 1] = snap.lG[i]
            outColors[base + 2] = snap.lB[i]
            outColors[base + 3] = (snap.lHeight[i].coerceAtLeast(0f) / 60f).coerceIn(0f, 1f)
        }
        return count
    }

    internal fun clear() {
        val nextGen = clearGen.incrementAndGet()
        activeMap = null
        seenProjectileIds.fill(0L)
        seenProjectileNextWay.fill(0)
        turretCooldownKey.fill(Long.MIN_VALUE)
        turretCooldownTime.fill(0f)
        lastEffectActive.fill(false)
        glPalTime.fill(-10f)
        glPalWrite = 0
        wakeEmitAccum = 0f
        trailEmitAccum = 0f
        chargeEmitAccum = 0f
        damageSmokeAccum = 0f
        carriedDt = 0f
        activeChargeCount = 0
        chargeCacheMap = null
        chargeCacheNanos = 0L
        visualTime = 0f
        ffRead.set(ffWrite.get())
        WorldFactoryAnimations.clear()
        WorldTurretHeatRenderer.clear()
        WorldLaserDefenceVfx.clear()
        WorldShieldRippleRenderer.clear()
        // Clear consumer snapshot immediately on GL thread so zero stale frames can ever render.
        snapChannel.currentConsumer().clearAll(nextGen)
        // Reset worker-side pools cleanly on the worker thread (or immediately if async disabled).
        WorldGraphicsAsyncWorker.submitVfxControl(Runnable {
            resetWorkerPools(nextGen)
            val prod = snapChannel.producerBuffer()
            prod.clearAll(nextGen)
            snapChannel.publishProducer()
        })
        if (!WorldGraphicsAsyncWorker.asyncEnabled) {
            snapChannel.acquireConsumer()
        }
    }

    private fun resetWorkerPools(gen: Int) {
        workerGeneration = gen
        workerVisualTime = 0f
        activeCount = 0
        activeDecalCount = 0
        hbUnitId.fill(Long.MIN_VALUE)
        hbHasPose.fill(false)
        activeHotBarrelCount = 0
        activeHeatShimmerCount = 0
        hasLiveFlameStream = false
        activeScorchZoneCount = 0
        activeSinkingZoneCount = 0
        nkId.fill(Long.MIN_VALUE)
        nkTime.fill(-10f)
        nkWrite = 0
        activeNukeStageCount = 0
        ptId.fill(Long.MIN_VALUE)
        ptTime.fill(-10f)
        supTime.fill(-10f)
        supWrite = 0
        recentExpTime.fill(-10f)
        recentExpWrite = 0
        wakeTrackId.fill(Long.MIN_VALUE)
        wakeLastTime.fill(-10f)
    }

    /**
     * Called right after `map.drawMap(frameDelta)` (BEFORE unit shadows & units) so charred
     * explosion craters and water impact rings sit naturally underneath units and shadows.
     * Reads strictly from the wait-free pre-baked front snapshot (zero locks, zero simulation).
     */
    fun drawGroundDecals(engine: GameEngine, frameDelta: Float) {
        if (!WorldGraphicsEnhancements.isEnhancedWorldRenderingEnabled() ||
            !WorldGraphicsEnhancements.combatParticlesEnabled()
        ) {
            return
        }
        val world = nativeWorldFrame(engine) ?: return
        if (activeMap !== world.map) {
            clear()
            activeMap = world.map
            return
        }
        val snap = snapChannel.acquireConsumer()
        val count = snap.decalCount
        if (count <= 0 || snap.generation != clearGen.get() || snap.mapIdentity != System.identityHashCode(world.map)) {
            return
        }
        val graphics = engine.graphics ?: return
        val atlas = WorldCombatVfxSprites.getAtlas(graphics) ?: return

        val viewLeft = engine.cameraRenderX
        val viewTop = engine.cameraRenderY
        val zoom = engine.zoomScale.coerceAtLeast(0.05f)
        val viewRight = viewLeft + engine.screenWidth / zoom
        val viewBottom = viewTop + engine.screenHeight / zoom

        graphics.save()
        try {
            engine.applyZoomTransform()
            spritePaint.setColorFilter(null)
            var lastAlpha = -1
            for (i in 0 until count) {
                val wx = snap.dWorldX[i]
                val wy = snap.dWorldY[i]
                val w = snap.dW[i]
                val h = snap.dH[i]
                val maxDim = if (w > h) w else h
                if (wx + maxDim < viewLeft || wx - maxDim > viewRight ||
                    wy + maxDim < viewTop || wy - maxDim > viewBottom
                ) {
                    continue
                }
                val alphaByte = snap.dAlpha[i]
                if (alphaByte != lastAlpha) {
                    spritePaint.setARGB(alphaByte, 255, 255, 255)
                    lastAlpha = alphaByte
                }
                val src = when (snap.dKind[i]) {
                    DECAL_SCORCH -> WorldCombatVfxSprites.GROUND_SCORCH
                    DECAL_BOW_WAVE -> WorldCombatVfxSprites.BOW_WAVE_CHEVRON
                    DECAL_WAKE_FOAM -> WorldCombatVfxSprites.WAKE_FOAM_STREAK
                    DECAL_TREAD_MARK -> WorldCombatVfxSprites.TREAD_TRACK_MARK
                    DECAL_CRATER_3D -> WorldCombatVfxSprites.CRATER_DEEP_3D
                    DECAL_OIL_SLICK -> WorldCombatVfxSprites.OIL_SLICK_IRIDESCENT
                    else -> WorldCombatVfxSprites.WATER_RING
                }
                drawSpriteCentered(graphics, atlas, src, wx - viewLeft, wy - viewTop, w, h, snap.dAngleDeg[i])
            }
        } finally {
            graphics.restore()
        }
    }

    /**
     * Called inside `RWGameEngine.drawGame` right after effect layer 2, while zoom transform is active.
     *
     * Multithreaded separation:
     * 1. Draws the latest pre-baked world-space snapshot lock-free on the OpenGL render thread
     *    (zero physics, zero easing, zero sorting, desktop vertex-color batching with zero GL flushes).
     * 2. Performs one compact primitive extraction pass and dispatches ALL particle/decal/barrel/
     *    scorch/wake/heat-shimmer simulation, dynamic-light clustering, and next-frame render baking
     *    asynchronously onto the dedicated `RWPP-VfxLogic` worker thread.
     */
    fun drawWorldParticles(engine: GameEngine, frameDelta: Float) {
        val enhanced = WorldGraphicsEnhancements.isEnhancedWorldRenderingEnabled()
        val particlesOn = enhanced && WorldGraphicsEnhancements.combatParticlesEnabled()
        val lightsOn = enhanced && WorldGraphicsEnhancements.dynamicLightsEnabled()
        if (!particlesOn && !lightsOn) {
            if (activeMap != null || snapChannel.currentConsumer().totalActiveParticles > 0) clear()
            return
        }
        val world = nativeWorldFrame(engine) ?: run {
            if (activeMap != null) clear()
            return
        }
        if (activeMap !== world.map) {
            clear()
            activeMap = world.map
        }

        val viewLeft = engine.cameraRenderX
        val viewTop = engine.cameraRenderY
        val zoom = engine.zoomScale.coerceAtLeast(0.05f)
        val viewRight = viewLeft + engine.screenWidth / zoom
        val viewBottom = viewTop + engine.screenHeight / zoom
        val mapId = System.identityHashCode(world.map)
        val gen = clearGen.get()

        // 1. Render latest completed pre-baked snapshot immediately on GL thread (lock-free!).
        val snap = snapChannel.acquireConsumer()
        if (particlesOn && snap.generation == gen && snap.mapIdentity == mapId) {
            val graphics = engine.graphics
            val atlas = if (graphics != null) WorldCombatVfxSprites.getAtlas(graphics) else null
            if (graphics != null && atlas != null) {
                renderSnapshotParticles(graphics, atlas, snap, viewLeft, viewTop, viewRight, viewBottom)
            // Per-turret & fixed-barrel heat is now rendered directly on each weapon's exact silhouette
            // by WorldTurretHeatRenderer (Mindustry-style -heat overlays); hot-barrel tracking still
            // drives rising cooling smoke wisps and muzzle heat shimmer.
                renderSnapshotCharges(graphics, atlas, snap, viewLeft, viewTop, viewRight, viewBottom)
                WorldLaserDefenceVfx.renderBeams(graphics, atlas, viewLeft, viewTop, viewRight, viewBottom)
            }
        }

        // 2. Extract pure-primitive frame inputs (no live game objects cross threads!) and dispatch
        //    all heavy simulation, culling, dynamic-light clustering, and baking to RWPP-VfxLogic.
        val paused = engine.isGamePaused(false)
        val rawDt = if (paused) 0f else (frameDelta.coerceIn(0f, 4f) / 60f)
        if (!paused && rawDt > 0f) {
            visualTime += rawDt
        }
        val stepDt = if (paused) 0f else (rawDt + carriedDt).coerceAtMost(0.085f)
        carriedDt = 0f

        var emitTrails = false
        var emitCharge = false
        var emitWakes = false
        var emitDamageSmoke = false
        if (!paused && stepDt > 0f && particlesOn) {
            trailEmitAccum = (trailEmitAccum + stepDt).coerceAtMost(0.12f)
            chargeEmitAccum = (chargeEmitAccum + stepDt).coerceAtMost(0.12f)
            wakeEmitAccum = (wakeEmitAccum + stepDt).coerceAtMost(0.16f)
            damageSmokeAccum = (damageSmokeAccum + stepDt).coerceAtMost(0.28f)
            if (trailEmitAccum >= 0.036f) {
                trailEmitAccum -= 0.036f
                emitTrails = true
            }
            if (chargeEmitAccum >= 0.048f) {
                chargeEmitAccum -= 0.048f
                emitCharge = true
            }
            if (wakeEmitAccum >= 0.065f) {
                wakeEmitAccum -= 0.065f
                emitWakes = true
            }
            if (damageSmokeAccum >= 0.19f) {
                damageSmokeAccum -= 0.19f
                emitDamageSmoke = true
            }
        }

        val feed = feedChannel.producerBuffer()
        feed.resetCounts()
        feed.generation = gen
        feed.mapIdentity = mapId
        feed.dt = stepDt
        feed.paused = paused
        feed.viewLeft = viewLeft
        feed.viewTop = viewTop
        feed.viewRight = viewRight
        feed.viewBottom = viewBottom
        feed.emitTrails = emitTrails
        feed.emitCharge = emitCharge
        feed.emitWakes = emitWakes
        feed.emitDamageSmoke = emitDamageSmoke
        feed.hdFiringActive = WorldHdTextures.isHdFiringActive()
        feed.hdChargeOrbsActive = WorldHdTextures.isHdChargeOrbsActive()
        feed.dynamicLightsEnabled = lightsOn
        feed.combatParticlesEnabled = particlesOn

        extractFrameFeed(world, feed, snap, viewLeft, viewTop, viewRight, viewBottom, particlesOn, lightsOn)

        feedChannel.publishProducer()
        WorldGraphicsAsyncWorker.submitLatestVfxStep(workerStepRunnable)
    }

    // -------------------------------------------------------------------------
    // Visibility, Terrain & Rate-Limiting Helpers
    // -------------------------------------------------------------------------

    private fun isVisibleInFog(world: NativeWorldFrame, wx: Float, wy: Float): Boolean {
        val map = world.map
        val fogGrid = world.viewer.fogGrid
        if (!map.fogOfWarEnabled || fogGrid == null) return true
        val tw = map.tileWidth
        val th = map.tileHeight
        if (tw <= 0 || th <= 0) return false
        val tx = floor(wx / tw).toInt()
        val ty = floor(wy / th).toInt()
        return tx in 0 until map.mapWidthInTiles && ty in 0 until map.mapHeightInTiles &&
            tx < fogGrid.size && ty < fogGrid[tx].size &&
            fogGrid[tx][ty].toInt() < 5
    }

    internal fun isWaterAt(map: NativeMap, wx: Float, wy: Float): Boolean {
        val ground = map.groundLayer ?: return false
        if (map.tileWidth <= 0 || map.tileHeight <= 0) return false
        val tx = floor(wx / map.tileWidth).toInt()
        val ty = floor(wy / map.tileHeight).toInt()
        if (tx !in 0 until ground.width || ty !in 0 until ground.height) return false
        val tile = ground.getTile(tx, ty) ?: return false
        return tile.water && !tile.waterBridge
    }

    private fun markProjectileSeen(id: Long): Boolean {
        if (id == 0L) return false
        val mix = (id xor (id ushr 16)) * 2654435761L
        val bucket = (mix ushr 24).toInt() and (SEEN_PROJ_BUCKETS - 1)
        val base = bucket shl 2
        if (seenProjectileIds[base] == id ||
            seenProjectileIds[base + 1] == id ||
            seenProjectileIds[base + 2] == id ||
            seenProjectileIds[base + 3] == id
        ) {
            return false
        }
        val way = seenProjectileNextWay[bucket].toInt() and 3
        seenProjectileIds[base + way] = id
        seenProjectileNextWay[bucket] = ((way + 1) and 3).toByte()
        return true
    }

    private fun allowTurretMuzzle(unitId: Long, turretIndex: Int, minIntervalSec: Float): Boolean {
        if (unitId == 0L) return true
        val key = (unitId shl 6) xor ((turretIndex.toLong() + 1L) and 0x3FL)
        val slot = ((key * 2654435761L) ushr 24).toInt() and (TURRET_COOLDOWN_SLOTS - 1)
        if (turretCooldownKey[slot] == key && (visualTime - turretCooldownTime[slot]) < minIntervalSec) {
            return false
        }
        turretCooldownKey[slot] = key
        turretCooldownTime[slot] = visualTime
        return true
    }

    /** Deduplicates simultaneous native explosions (worker-owned). */
    private fun allowExplosionAt(x: Float, y: Float, minRadius: Float, minIntervalSec: Float): Boolean {
        val r2 = minRadius * minRadius
        for (i in 0 until RECENT_EXPLOSION_SLOTS) {
            if (workerVisualTime - recentExpTime[i] <= minIntervalSec) {
                val ddx = x - recentExpX[i]
                val ddy = y - recentExpY[i]
                if (ddx * ddx + ddy * ddy <= r2) return false
            }
        }
        recentExpX[recentExpWrite] = x
        recentExpY[recentExpWrite] = y
        recentExpTime[recentExpWrite] = workerVisualTime
        recentExpWrite = (recentExpWrite + 1) % RECENT_EXPLOSION_SLOTS
        return true
    }

    private fun hasNearbyGroundDecal(x: Float, y: Float, minDist: Float): Boolean {
        val r2 = minDist * minDist
        for (i in 0 until activeDecalCount) {
            if (dKind[i] == DECAL_TREAD_MARK) continue
            val ddx = x - dx[i]
            val ddy = y - dy[i]
            if (ddx * ddx + ddy * ddy <= r2) return true
        }
        return false
    }

    private fun hasNearbyDecalOfKind(kind: Int, x: Float, y: Float, minDist: Float): Boolean {
        val r2 = minDist * minDist
        for (i in 0 until activeDecalCount) {
            if (dKind[i] != kind) continue
            val ddx = x - dx[i]
            val ddy = y - dy[i]
            if (ddx * ddx + ddy * ddy <= r2) return true
        }
        return false
    }

    // -------------------------------------------------------------------------
    // Stage A (GL Thread): Lightweight Pure-Primitive Frame Extraction
    // -------------------------------------------------------------------------

    private fun extractFrameFeed(
        world: NativeWorldFrame,
        feed: VfxFrameFeed,
        snap: VfxRenderSnapshot,
        viewLeft: Float,
        viewTop: Float,
        viewRight: Float,
        viewBottom: Float,
        particlesOn: Boolean,
        lightsOn: Boolean,
    ) {
        val map = world.map
        val margin = 120f
        val minX = viewLeft - margin
        val maxX = viewRight + margin
        val minY = viewTop - margin
        val maxY = viewBottom + margin

        // 1. Single pass over active projectiles -> populates muzzles, trails/shimmers, & light flags.
        val projList = Projectile.allProjectiles
        val projItems = projList?.items()
        val projSize = if (projList != null && projItems != null) projList.size.coerceIn(0, projItems.size) else 0
        for (i in 0 until projSize) {
            val proj = projItems!![i] as? Projectile ?: continue
            if (proj.removed || !proj.visible || proj.delayedStartTimer > 0f) continue
            val wx = proj.x
            val wy = proj.y
            val wz = proj.height.coerceAtLeast(0f)
            val sy = wy - wz
            val isAaBeam = WorldProjectileVfxRenderer.isAaBeamGunshipBeam(proj)
            val isBeam = proj.beamWeapon || isAaBeam
            val isDrawLine = proj.drawLineToTarget
            val isLightning = proj.lightningEffect
            val isInstant = proj.instantHit
            val tUnit = proj.targetUnit
            val hx = (if (tUnit != null) tUnit.x else if (proj.hasStaticTarget) proj.staticTargetX else wx) + proj.targetX
            val hy = (if (tUnit != null) tUnit.y else if (proj.hasStaticTarget) proj.staticTargetY else wy) + proj.targetY
            val hz = (if (tUnit != null) tUnit.height else proj.staticTargetHeight).coerceAtLeast(1f)
            val hitSy = hy - hz

            val originInView = wx >= minX && wx <= maxX && sy >= minY && sy <= maxY
            val hitInView = (isInstant || isLightning || isBeam || isDrawLine) &&
                hx >= minX && hx <= maxX && hitSy >= minY && hitSy <= maxY
            if (!originInView && !hitInView) continue
            val originFogVisible = originInView && isVisibleInFog(world, wx, wy)
            val hitFogVisible = hitInView && isVisibleInFog(world, hx, hy)
            if (!originFogVisible && !hitFogVisible) continue

            val palette = if (particlesOn) WorldProjectileVfxRenderer.classifyProjectilePalette(proj) else WorldProjectileVfxRenderer.PALETTE_HE
            val isFlameUnit = particlesOn && palette == WorldProjectileVfxRenderer.PALETTE_FLAME &&
                WorldProjectileVfxRenderer.isFlamethrowerTurretOrMech(proj)
            // Track EVERY visible projectile palette (including PALETTE_HE!) at its true impact/flight
            // coordinates so HE artillery/cannon shells win closest-match over nearby plasma bolts, and
            // instantHit / lightning projectiles track at (hx, hy) rather than the firing muzzle.
            if (particlesOn) {
                val trackX = if (isInstant || isLightning || isBeam || isDrawLine) hx else wx
                val trackY = if (isInstant || isLightning || isBeam || isDrawLine) hy else wy
                val recordPalette = if (palette == WorldProjectileVfxRenderer.PALETTE_FLAME && !isFlameUnit) {
                    WorldProjectileVfxRenderer.PALETTE_HE
                } else {
                    palette
                }
                glPalX[glPalWrite] = trackX
                glPalY[glPalWrite] = trackY
                glPalKind[glPalWrite] = recordPalette
                glPalTime[glPalWrite] = visualTime
                glPalWrite = (glPalWrite + 1) % GL_PAL_SLOTS
            }

            // Fresh muzzle firing event (only newly observed projectiles).
            if (particlesOn && originFogVisible && proj.timeAlive <= 4f && markProjectileSeen(proj.id) &&
                feed.muzzleCount < VfxFrameFeed.MAX_FEED_MUZZLES
            ) {
                val sourceOrderable = proj.sourceUnit as? OrderableUnit
                val rawTurretIdx = WorldTurretHeatRenderer.resolveAuthoritativeTurretIndex(proj, sourceOrderable)
                val isHullSecondary = WorldTurretHeatRenderer.isHullSecondaryMissile(proj, sourceOrderable)
                val effectiveMuzzleTurret = if (isHullSecondary) -1 else rawTurretIdx
                val heatTurretIdx = if (sourceOrderable == null || isHullSecondary || proj.nukeWeapon ||
                    proj.hitUnderwater || rawTurretIdx < 0
                ) {
                    -1
                } else {
                    WorldTurretHeatRenderer.resolveHeatTargetTurretIndex(sourceOrderable, rawTurretIdx)
                }
                val weaponClass = classifyWeapon(proj, sourceOrderable, effectiveMuzzleTurret, palette)
                val minCooldown = when (weaponClass) {
                    WEAPON_HEAVY_CANNON -> 0.42f
                    WEAPON_MEDIUM_CANNON -> 0.24f
                    WEAPON_MISSILE_ROCKET -> 0.24f
                    WEAPON_ENERGY -> 0.16f
                    else -> 0.085f
                }
                val unitId = sourceOrderable?.id ?: 0L
                if (allowTurretMuzzle(unitId, effectiveMuzzleTurret, minCooldown)) {
                    var mx = wx
                    var my = wy
                    var mz = wz
                    if (sourceOrderable != null && !sourceOrderable.dead && !isHullSecondary) {
                        val tCount = sourceOrderable.turretCount
                        if (rawTurretIdx in 0 until tCount) {
                            sourceOrderable.getTurretMuzzlePosition(rawTurretIdx)?.let { pos ->
                                mx = pos.x
                                my = pos.y
                                mz = (sourceOrderable.height + pos.z).coerceAtLeast(0f)
                            }
                        }
                    }
                    val dirRad = resolveAccurateFireDirectionRad(proj, sourceOrderable, effectiveMuzzleTurret, mx, my)
                    val slot = feed.muzzleCount++
                    feed.mX[slot] = mx
                    feed.mY[slot] = my
                    feed.mZ[slot] = mz
                    feed.mDirRad[slot] = dirRad
                    feed.mCaliber[slot] = if (weaponClass == WEAPON_HEAVY_CANNON) {
                        computeHeavyCaliberScale(proj, sourceOrderable, effectiveMuzzleTurret)
                    } else 1f
                    feed.mUnitRadius[slot] = sourceOrderable?.radius ?: 14f
                    feed.mUnitId[slot] = unitId
                    feed.mTurretIdx[slot] = effectiveMuzzleTurret
                    feed.mHeatTurretIdx[slot] = heatTurretIdx
                    feed.mWeaponClass[slot] = weaponClass
                    feed.mPalette[slot] = palette
                    feed.mColor[slot] = proj.color
                    var mFlags = 0
                    if (sourceOrderable != null) mFlags = mFlags or VfxFrameFeed.MFLAG_HAS_SOURCE
                    if (sourceOrderable is HoverTank) mFlags = mFlags or VfxFrameFeed.MFLAG_HOVER
                    if (sourceOrderable is HeavyHoverTank) mFlags = mFlags or VfxFrameFeed.MFLAG_HEAVY_HOVER
                    if (proj.hitUnderwater) mFlags = mFlags or VfxFrameFeed.MFLAG_TORPEDO
                    if (isFlameUnit) mFlags = mFlags or VfxFrameFeed.MFLAG_FLAME_UNIT
                    if (isLightning) mFlags = mFlags or VfxFrameFeed.MFLAG_LIGHTNING
                    if (proj.nukeWeapon) mFlags = mFlags or VfxFrameFeed.MFLAG_NUKE
                    if ((weaponClass == WEAPON_HEAVY_CANNON || weaponClass == WEAPON_MEDIUM_CANNON) && mz < 12f &&
                        isWaterAt(map, mx + cos(dirRad) * 10f, my + sin(dirRad) * 10f)
                    ) {
                        mFlags = mFlags or VfxFrameFeed.MFLAG_OVER_WATER
                    }
                    feed.mFlags[slot] = mFlags
                }
            }

            // Sustained continuous beam weapons (ExperimentalHoverTank, AA Beam Gunship, custom beams
            // using instantReuseLast) reuse a single projectile across ticks, so refresh their turret heat
            // smoothly while the beam stays live.
            if (particlesOn && originFogVisible && !feed.paused && feed.emitTrails &&
                (isBeam || proj.metadata.hasBeamImage) && !proj.nukeWeapon
            ) {
                val beamSource = proj.sourceUnit as? OrderableUnit
                if (beamSource != null && !beamSource.dead) {
                    val beamRawTurret = WorldTurretHeatRenderer.resolveAuthoritativeTurretIndex(proj, beamSource)
                    val beamHeatTurret = if (beamRawTurret >= 0) {
                        WorldTurretHeatRenderer.resolveHeatTargetTurretIndex(beamSource, beamRawTurret)
                    } else -1
                    if (beamHeatTurret >= 0) {
                        WorldTurretHeatRenderer.enqueueShotHeat(
                            unitId = beamSource.id,
                            turretIdx = beamHeatTurret,
                            heatAdd = 0.085f,
                            cooldownSec = 2.0f,
                        )
                    }
                }
            }

            val isNuke = proj.nukeWeapon
            val isLightSource = lightsOn && (isNuke || isBeam || isDrawLine || isLightning ||
                proj.areaRadius > 22f || proj.largeHitEffect)
            val isCannonTrail = particlesOn && (proj.sourceUnit is HeavyTank || proj.sourceUnit is GunShip ||
                proj.largeHitEffect || proj.areaRadius >= 12f || proj.drawSize >= 1.5f ||
                (proj.drawType.toInt() == 0 && proj.frame.toInt() == 1))
            val isExplodingOrdnance = particlesOn && (proj.largeHitEffect || proj.areaRadius >= 8f ||
                proj.ballistic || proj.hitUnderwater)
            val needsProjSample = isLightSource || (particlesOn && (
                isFlameUnit || isNuke || isBeam || isDrawLine || isLightning ||
                    palette != WorldProjectileVfxRenderer.PALETTE_HE ||
                    isExplodingOrdnance || proj.smokeTrail || isCannonTrail
                ))

            if (needsProjSample && feed.projCount < VfxFrameFeed.MAX_FEED_PROJECTILES) {
                val pSlot = feed.projCount++
                feed.pId[pSlot] = proj.id
                feed.pX[pSlot] = wx
                feed.pY[pSlot] = wy
                feed.pZ[pSlot] = wz
                feed.pVx[pSlot] = proj.speedX
                feed.pVy[pSlot] = proj.speedY
                feed.pTimeAlive[pSlot] = proj.timeAlive
                feed.pLifeTimer[pSlot] = proj.lifeTimer
                feed.pAreaRadius[pSlot] = proj.areaRadius
                feed.pPalette[pSlot] = palette
                feed.pColor[pSlot] = proj.color
                feed.pHitX[pSlot] = hx
                feed.pHitY[pSlot] = hy
                feed.pHitZ[pSlot] = hz
                feed.pCharge[pSlot] = when {
                    isAaBeam -> (proj.lifeTimer / 10f).coerceIn(0.20f, 1f)
                    isBeam -> proj.getChargeRatio().coerceIn(0.15f, 1f)
                    else -> 0.9f
                }
                feed.pDirRad[pSlot] = if (palette == WorldProjectileVfxRenderer.PALETTE_LASER_GREEN) {
                    WorldProjectileVfxRenderer.resolveProjectileDirectionRad(proj)
                } else 0f

                var pf = 0
                if (isNuke) pf = pf or VfxFrameFeed.PFLAG_NUKE
                if (isBeam) pf = pf or VfxFrameFeed.PFLAG_BEAM
                if (isDrawLine) pf = pf or VfxFrameFeed.PFLAG_DRAW_LINE
                if (isFlameUnit) {
                    pf = pf or VfxFrameFeed.PFLAG_FLAME_UNIT
                    val isHeavyFlame = proj.areaRadius >= 52f ||
                        (proj.sourceUnit as? CustomUnit)?.meta?.name?.contains("mech", ignoreCase = true) == true
                    if (isHeavyFlame) pf = pf or VfxFrameFeed.PFLAG_HEAVY_FLAME
                    if (wz < 8f && isWaterAt(map, hx, hy)) pf = pf or VfxFrameFeed.PFLAG_WATER_AT_HIT
                }
                if (isLightning) pf = pf or VfxFrameFeed.PFLAG_LIGHTNING
                if (proj.smokeTrail) pf = pf or VfxFrameFeed.PFLAG_SMOKE_TRAIL
                if (proj.hitUnderwater) pf = pf or VfxFrameFeed.PFLAG_HIT_UNDERWATER
                if (proj.ballistic && (proj.areaRadius >= 24f || proj.largeHitEffect)) {
                    pf = pf or VfxFrameFeed.PFLAG_BALLISTIC_HEAVY
                }
                if (isCannonTrail) pf = pf or VfxFrameFeed.PFLAG_CANNON_TRAIL
                if (proj.sourceUnit is HeavyTank || proj.largeHitEffect) {
                    pf = pf or VfxFrameFeed.PFLAG_HEAVY_CANNON_TRAIL
                }
                if (proj.sourceUnit is HeavyHoverTank) pf = pf or VfxFrameFeed.PFLAG_HEAVY_HOVER
                if (proj.largeHitEffect) pf = pf or VfxFrameFeed.PFLAG_LARGE_HIT
                if (proj.hasStaticTarget) pf = pf or VfxFrameFeed.PFLAG_HAS_STATIC_TARGET
                if (isLightSource) pf = pf or VfxFrameFeed.PFLAG_LIGHT_SOURCE
                if (isInstant) pf = pf or VfxFrameFeed.PFLAG_INSTANT_HIT
                feed.pFlags[pSlot] = pf
            }
        }

        // 2. Single pass over EffectEngine.pool -> fresh combat bursts + active dynamic-light emitters!
        val pool = EffectEngine.pool
        if (pool != null) {
            ensureStripKinds()
            if (lastEffectLife.size != pool.size) {
                lastEffectLife = FloatArray(pool.size)
                lastEffectActive = BooleanArray(pool.size)
            }
            val limit = EffectEngine.poolActiveSize.coerceIn(0, pool.size)
            for (i in 0 until limit) {
                val fx = pool[i]
                if (fx == null || !fx.active || fx.delayedStartTimer > 0f) {
                    lastEffectActive[i] = false
                    continue
                }
                val wasActive = lastEffectActive[i]
                val prevLife = lastEffectLife[i]
                lastEffectActive[i] = true
                lastEffectLife[i] = fx.life

                val isLightningShock = isLightningShockEffect(fx)
                val strip = fx.stripIndex
                val rawStripKind = when {
                    isLightningShock -> STRIP_LIGHTNING_SHOCK
                    strip in stripKinds.indices -> stripKinds[strip]
                    else -> STRIP_NONE
                }
                val isNonExplosionShockwave = isNonExplosionShockwaveEffect(
                    isShockwaveStrip = rawStripKind == STRIP_SHOCKWAVE,
                    isShockwaveLargeStrip = rawStripKind == STRIP_SHOCKWAVE_LARGE,
                    layer = fx.layer,
                    lifeMax = fx.lifeMax,
                    alpha = fx.alpha,
                    scaleTo = fx.scaleTo,
                    hasLightingFilter = fx.lightingColorFilter != null,
                )
                val sKind = when {
                    isNonExplosionShockwave -> STRIP_NONE
                    rawStripKind == STRIP_SHOCKWAVE_LARGE &&
                        isNativeNukeShockwaveEffect(
                            isShockwaveLargeStrip = true,
                            scaleTo = fx.scaleTo,
                            lifeMax = fx.lifeMax,
                            hasLightingFilter = fx.lightingColorFilter != null,
                        ) -> STRIP_NUKE_DETONATION
                    else -> rawStripKind
                }
                val lKind = when {
                    isNonExplosionShockwave -> lightKindNone
                    isLightningShock -> lightKindLightning
                    strip in lightStripKinds.indices -> lightStripKinds[strip]
                    else -> lightKindNone
                }
                val freshlySpawned = particlesOn && sKind != STRIP_NONE && (!wasActive || fx.life > prevLife + 2.5f)
                val emitsLight = lightsOn && !isNonExplosionShockwave && fx.alpha > 0.04f &&
                    (lKind != lightKindNone || fx.lightingColorFilter != null)
                if (!freshlySpawned && !emitsLight) continue

                // Resolve true world coordinates for unit-attached effects (e.g. mammoth_tank's lightningShock).
                var wx = fx.x
                var wy = fx.y
                var wz = fx.height
                val attached = fx.attachedTo
                if (attached != null) {
                    wx += attached.x
                    wy += attached.y
                    if (!fx.attachToBase) {
                        wz += attached.height
                    }
                }
                wz = wz.coerceAtLeast(0f)
                val sy = wy - wz
                if (wx < minX - 80f || wx > maxX + 80f || sy < minY - 80f || sy > maxY + 80f) continue
                if (!isVisibleInFog(world, wx, wy)) continue

                if (freshlySpawned && wx >= minX && wx <= maxX && sy >= minY && sy <= maxY &&
                    feed.freshFxCount < VfxFrameFeed.MAX_FEED_FRESH_FX
                ) {
                    val slot = feed.freshFxCount++
                    feed.fxX[slot] = wx
                    feed.fxY[slot] = wy
                    feed.fxZ[slot] = wz
                    feed.fxScale[slot] = maxOf(fx.scaleFrom, fx.scaleTo).coerceIn(0.45f, 3.6f)
                    feed.fxColor[slot] = fx.color
                    feed.fxStripKind[slot] = sKind
                    feed.fxOverWater[slot] = wz < 14f && isWaterAt(map, wx, wy)
                }

                if (emitsLight && feed.lightFxCount < VfxFrameFeed.MAX_FEED_LIGHT_FX) {
                    val lifeRatio = if (fx.lifeMax > 0.001f) (fx.life / fx.lifeMax).coerceIn(0f, 1f) else 0.7f
                    val fade = if (fx.fadeOut) lifeRatio * lifeRatio else lifeRatio.coerceAtLeast(0.35f)
                    val scale = maxOf(fx.scaleFrom, fx.scaleTo).coerceIn(0.35f, 4.5f)
                    val alpha = fx.alpha.coerceIn(0f, 1f)
                    val radius: Float
                    val intensity: Float
                    val lr: Float
                    val lg: Float
                    val lb: Float
                    when (lKind) {
                        lightKindExplosion -> {
                            radius = (72f + scale * 34f).coerceAtMost(175f)
                            intensity = (0.64f * fade * alpha.coerceAtLeast(0.45f)).coerceAtMost(0.76f)
                            lr = 1.0f
                            lg = 0.42f + 0.34f * lifeRatio
                            lb = 0.08f + 0.18f * lifeRatio * lifeRatio
                        }
                        lightKindFlame -> {
                            radius = (44f + scale * 22f).coerceAtMost(96f)
                            intensity = (0.34f * fade * alpha).coerceAtMost(0.46f)
                            lr = 1.0f; lg = 0.50f; lb = 0.12f
                        }
                        lightKindShockwave -> {
                            radius = (82f + scale * 40f).coerceAtMost(195f)
                            intensity = (0.56f * fade * alpha).coerceAtMost(0.72f)
                            resolveLightColorIntoGl(fx.color, 1.0f, 0.80f, 0.44f)
                            lr = glTmpR; lg = glTmpG; lb = glTmpB
                        }
                        lightKindLightning -> {
                            val pulseFade = lifeRatio * lifeRatio
                            radius = (84f + scale * 28f).coerceAtMost(148f)
                            intensity = (0.66f * pulseFade).coerceAtMost(0.74f)
                            lr = 0.42f; lg = 0.84f; lb = 1.00f
                        }
                        else -> {
                            radius = (54f + scale * 26f).coerceAtMost(135f)
                            intensity = (0.42f * fade * alpha).coerceAtMost(0.56f)
                            resolveLightColorIntoGl(fx.color, 1.0f, 0.68f, 0.28f)
                            lr = glTmpR; lg = glTmpG; lb = glTmpB
                        }
                    }
                    if (intensity > 0.02f && radius > 4f) {
                        val slot = feed.lightFxCount++
                        feed.lfxX[slot] = wx
                        feed.lfxY[slot] = wy
                        feed.lfxZ[slot] = wz
                        feed.lfxRadius[slot] = radius
                        feed.lfxIntensity[slot] = intensity
                        feed.lfxR[slot] = lr
                        feed.lfxG[slot] = lg
                        feed.lfxB[slot] = lb
                    }
                }
            }
        }

        // 3. Single pass over visibleWorldObjects -> charges, shields, damage smoke, naval wakes, & tracked hot barrel poses!
        val trackedKeyCount = if (snap.generation == feed.generation) snap.trackedBarrelKeyCount else 0
        val objects = visibleWorldObjects(world.engine)
        activeChargeCount = 0
        chargeCacheMap = map
        chargeCacheNanos = System.nanoTime()
        if (objects != null) {
            val items = objects.items()
            val count = objects.size
            val unitMargin = 72f
            val uMinX = viewLeft - unitMargin
            val uMaxX = viewRight + unitMargin
            val uMinY = viewTop - unitMargin
            val uMaxY = viewBottom + unitMargin
            for (i in 0 until count) {
                val unit = items[i] as? OrderableUnit ?: continue
                if (unit.team == null || unit.dead || unit.transportedBy != null || unit.attachedToUnit != null ||
                    unit.isVirtualUnit
                ) continue

                val ux = unit.x
                val uy = unit.y
                val uz = unit.height.coerceAtLeast(0f)
                if (ux < uMinX || ux > uMaxX || uy - uz < uMinY || uy - uz > uMaxY) continue

                val tCountRaw = unit.turretCount
                val hasShieldHit = particlesOn && feed.emitCharge && unit.maxShield > 0f && unit.shield > 0f && unit.shieldDamageTaken > 0.22f
                val hpRatio = if (unit.maxHp > 1f) unit.hp / unit.maxHp else 1f
                val needsDamageSmoke = particlesOn && feed.emitDamageSmoke && unit.buildProgress >= 1f && hpRatio > 0f && hpRatio < 0.42f
                val isVesselCandidate = particlesOn && feed.emitWakes && !unit.isBuilding && unit.height in -4.5f..6.5f
                val uid = unit.id
                var hasTrackedBarrel = false
                if (particlesOn && trackedKeyCount > 0 && tCountRaw > 0) {
                    for (b in 0 until trackedKeyCount) {
                        if (snap.trackedBarrelUnitIds[b] == uid) {
                            hasTrackedBarrel = true
                            break
                        }
                    }
                }
                if (tCountRaw <= 0 && !hasShieldHit && !needsDamageSmoke && !isVesselCandidate && !hasTrackedBarrel) continue
                if (!nativeUnitVisible(world, unit)) continue

                // Charging weapons & tracked hot-barrel live turret poses.
                val turrets = unit.turrets
                if (turrets != null && tCountRaw > 0) {
                    val tCount = minOf(tCountRaw, turrets.size)
                    for (t in 0 until tCount) {
                        val inst = turrets[t] ?: continue
                        if (inst.warmupTimer > 0.01f && feed.chargeCount < VfxFrameFeed.MAX_FEED_CHARGES &&
                            WorldTurretHeatRenderer.isMuzzleChargeOrbTurret(unit, t)
                        ) {
                            val warmup = unit.getTurretWarmup(t)
                            val progress = (inst.warmupTimer / warmup).coerceIn(0f, 1f)
                            if (progress >= 0.18f) {
                                val muzzle = unit.getTurretMuzzlePosition(t)
                                if (muzzle != null) {
                                    val mz = (uz + muzzle.z).coerceAtLeast(0f)
                                    val hasOrb = unit is LaserTank || unit is MammothTank
                                    val cSlot = feed.chargeCount++
                                    feed.chX[cSlot] = muzzle.x
                                    feed.chY[cSlot] = muzzle.y
                                    feed.chZ[cSlot] = mz
                                    feed.chProgress[cSlot] = progress
                                    feed.chHasNativeOrb[cSlot] = hasOrb
                                    if (activeChargeCount < MAX_CHARGE_MUZZLES) {
                                        val gSlot = activeChargeCount++
                                        chargeMuzzleX[gSlot] = muzzle.x
                                        chargeMuzzleY[gSlot] = muzzle.y
                                        chargeMuzzleZ[gSlot] = mz
                                        chargeMuzzleProgress[gSlot] = progress
                                        chargeHasNativeOrb[gSlot] = hasOrb
                                    }
                                }
                            }
                        }
                    }
                    if (hasTrackedBarrel) {
                        for (b in 0 until trackedKeyCount) {
                            if (snap.trackedBarrelUnitIds[b] != uid) continue
                            val tIdx = snap.trackedBarrelTurretIdx[b]
                            if (tIdx !in 0 until tCount || feed.barrelPoseCount >= VfxFrameFeed.MAX_FEED_BARREL_POSES) continue
                            val muzzle = unit.getTurretMuzzlePosition(tIdx) ?: continue
                            val inst = turrets[tIdx]
                            val angRad = if (inst != null) inst.angle * DEG_TO_RAD else unit.angle * DEG_TO_RAD
                            val pSlot = feed.barrelPoseCount++
                            feed.bpUnitId[pSlot] = uid
                            feed.bpTurretIdx[pSlot] = tIdx
                            feed.bpX[pSlot] = muzzle.x
                            feed.bpY[pSlot] = muzzle.y
                            feed.bpZ[pSlot] = (uz + muzzle.z).coerceAtLeast(0f)
                            feed.bpAngleRad[pSlot] = angRad
                        }
                    }
                }

                if (hasShieldHit && feed.shieldCount < VfxFrameFeed.MAX_FEED_SHIELDS) {
                    val slot = feed.shieldCount++
                    feed.shX[slot] = ux
                    feed.shY[slot] = uy
                    feed.shZ[slot] = uz
                    feed.shRadius[slot] = unit.radius
                    feed.shRatio[slot] = (unit.shield / unit.maxShield.coerceAtLeast(1f)).coerceIn(0f, 1f)
                }
                if (needsDamageSmoke && feed.dmgCount < VfxFrameFeed.MAX_FEED_DAMAGE_UNITS) {
                    val slot = feed.dmgCount++
                    feed.dmX[slot] = ux
                    feed.dmY[slot] = uy
                    feed.dmZ[slot] = uz
                    feed.dmRadius[slot] = unit.radius
                    feed.dmHpRatio[slot] = hpRatio
                    feed.dmIsBuilding[slot] = unit.isBuilding
                }
                if (isVesselCandidate && isWaterAt(map, ux, uy) && feed.vesselCount < VfxFrameFeed.MAX_FEED_VESSELS) {
                    val slot = feed.vesselCount++
                    feed.vsId[slot] = uid
                    feed.vsX[slot] = ux
                    feed.vsY[slot] = uy
                    feed.vsRadius[slot] = unit.radius
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Stage B (RWPP-VfxLogic Worker Thread): Full Off-Thread Simulation & Baking
    // -------------------------------------------------------------------------

    private fun runWorkerStep() {
        val feed = feedChannel.acquireConsumer()
        if (feed.generation != workerGeneration) {
            resetWorkerPools(feed.generation)
        }
        val dt = feed.dt
        if (!feed.paused && dt > 0f) {
            workerVisualTime += dt
        }
        if (feed.combatParticlesEnabled) {
            drainFactoryFxRing()
            if (!feed.paused && dt > 0f) {
                processFeedMuzzles(feed)
                processFeedProjectiles(feed)
                processFeedEffects(feed)
                processFeedUnitEvents(feed)
                if (feed.emitWakes) processFeedWakes(feed)
                stepHotBarrelsWorker(feed, dt)
                stepScorchZonesWorker(feed, dt)
                stepSinkingZonesWorker(feed, dt)
                stepNukeEvolutionsWorker(feed, dt)
                stepParticles(dt)
                stepGroundDecals(dt)
                stepHeatShimmers(dt)
            } else {
                // Keep live flame-stream flag fresh even while paused.
                updateHotBarrelPosesOnly(feed)
            }
        }

        val outSnap = snapChannel.producerBuffer()
        bakeRenderSnapshot(feed, outSnap)
        snapChannel.publishProducer()
    }

    private fun drainFactoryFxRing() {
        while (true) {
            val r = ffRead.get()
            if (r == ffWrite.get()) break
            val idx = r and FACTORY_FX_MASK
            val kind = ffKind[idx]
            val x = ffX[idx]
            val y = ffY[idx]
            val z = ffZ[idx]
            val vxInit = ffVx[idx]
            val vyInit = ffVy[idx]
            val extra = ffExtra[idx]
            ffRead.lazySet(r + 1)
            if (kind == 1) {
                val a = nextFloat() * TWO_PI
                val spd = 18f + nextFloat() * 34f
                spawn(
                    sprite = SPRITE_SPARK_FLECK,
                    layer = LAYER_FRONT,
                    x = x + randSigned() * 2f, y = y + randSigned() * 2f, z = z + 2f,
                    vx = cos(a) * spd, vy = sin(a) * spd + 10f, vz = 24f + nextFloat() * 32f,
                    life = 0.22f + nextFloat() * 0.18f,
                    wStart = 2.0f, wEnd = 0.6f, hStart = 2.0f, hEnd = 0.6f,
                    drag = 2.6f, gravity = 150f,
                    rotDeg = nextFloat() * 360f, rotSpeed = randSigned() * 220f,
                    r0 = 1.0f, g0 = 0.88f, b0 = 0.52f,
                    r1 = 0.96f, g1 = 0.42f, b1 = 0.08f,
                    alpha = 0.84f,
                )
            } else if (kind == 2) {
                spawn(
                    sprite = SPRITE_SMOKE_B,
                    layer = LAYER_BACK,
                    ease = EASE_EASE_OUT,
                    x = x, y = y, z = z + 1.5f,
                    vx = vxInit + randSigned() * 5f,
                    vy = vyInit + randSigned() * 5f,
                    vz = 10f + nextFloat() * 8f,
                    life = 0.48f + nextFloat() * 0.24f,
                    wStart = 4.2f, wEnd = 11.5f,
                    hStart = 4.2f, hEnd = 11.5f,
                    drag = 2.6f, gravity = -3.5f,
                    rotDeg = nextFloat() * 360f, rotSpeed = randSigned() * 36f,
                    r0 = 0.84f, g0 = 0.86f, b0 = 0.88f,
                    r1 = 0.66f, g1 = 0.68f, b1 = 0.72f,
                    alpha = 0.28f,
                )
            } else if (kind == 3) {
                // Laser Defence intercepted-projectile vaporization sparks (crimson-ruby -> amber-gold).
                for (s in 0 until 6) {
                    val a = nextFloat() * TWO_PI
                    val spd = 34f + nextFloat() * 62f
                    spawn(
                        sprite = if ((s and 1) == 0) SPRITE_LONG_STREAK else SPRITE_SPARK_FLECK,
                        layer = LAYER_FRONT,
                        x = x, y = y, z = z + 1f,
                        vx = cos(a) * spd, vy = sin(a) * spd, vz = 16f + nextFloat() * 28f,
                        life = 0.16f + nextFloat() * 0.14f,
                        wStart = 2.2f, wEnd = 0.7f,
                        hStart = if ((s and 1) == 0) 7.2f else 2.2f,
                        hEnd = if ((s and 1) == 0) 2.0f else 0.7f,
                        drag = 4.5f, gravity = 95f, alignVel = (s and 1) == 0,
                        rotDeg = nextFloat() * 360f, rotSpeed = randSigned() * 180f,
                        r0 = 1.0f, g0 = 0.78f, b0 = 0.82f,
                        r1 = 1.0f, g1 = 0.16f, b1 = 0.28f,
                        alpha = 0.92f,
                    )
                }
            } else if (kind == 4) {
                // High-speed aircraft wingtip aerodynamic condensation contrail ribbon.
                val sc = extra.coerceIn(0.45f, 2.2f)
                spawn(
                    sprite = SPRITE_LONG_STREAK,
                    layer = LAYER_BACK,
                    ease = EASE_EASE_OUT,
                    x = x, y = y, z = z,
                    vx = vxInit, vy = vyInit, vz = 0f,
                    life = 0.42f + nextFloat() * 0.18f,
                    wStart = 1.55f * sc, wEnd = 3.1f * sc,
                    hStart = 9.5f * sc, hEnd = 13.5f * sc,
                    drag = 2.4f, gravity = 0f, alignVel = true,
                    rotDeg = 0f, rotSpeed = 0f,
                    r0 = 0.90f, g0 = 0.95f, b0 = 1.00f,
                    r1 = 0.74f, g1 = 0.82f, b1 = 0.92f,
                    alpha = 0.34f,
                )
                spawn(
                    sprite = SPRITE_SMOKE_B,
                    layer = LAYER_BACK,
                    ease = EASE_EASE_OUT,
                    x = x + randSigned() * 0.8f, y = y + randSigned() * 0.8f, z = z,
                    vx = vxInit * 0.35f + randSigned() * 2.5f,
                    vy = vyInit * 0.35f + randSigned() * 2.5f,
                    vz = 0f,
                    life = 0.62f + nextFloat() * 0.28f,
                    wStart = 2.4f * sc, wEnd = 7.4f * sc,
                    hStart = 2.4f * sc, hEnd = 7.4f * sc,
                    drag = 2.0f, gravity = 0f,
                    rotDeg = nextFloat() * 360f, rotSpeed = randSigned() * 24f,
                    r0 = 0.88f, g0 = 0.93f, b0 = 0.98f,
                    r1 = 0.72f, g1 = 0.78f, b1 = 0.86f,
                    alpha = 0.22f,
                )
            } else if (kind == 5) {
                // Sleek high-speed jet / ion exhaust wake streak (positive extra = cyan ion, negative = amber jet).
                val isAmber = extra < 0f
                val sc = kotlin.math.abs(extra).coerceIn(0.45f, 2.2f)
                spawn(
                    sprite = SPRITE_LONG_STREAK,
                    layer = LAYER_MID,
                    ease = EASE_EASE_OUT,
                    x = x, y = y, z = z,
                    vx = vxInit, vy = vyInit, vz = 0f,
                    life = 0.22f + nextFloat() * 0.12f,
                    wStart = 2.4f * sc, wEnd = 4.6f * sc,
                    hStart = 10.5f * sc, hEnd = 15.5f * sc,
                    drag = 3.2f, gravity = 0f, alignVel = true,
                    rotDeg = 0f, rotSpeed = 0f,
                    r0 = if (isAmber) 1.00f else 0.56f,
                    g0 = if (isAmber) 0.76f else 0.94f,
                    b0 = if (isAmber) 0.34f else 1.00f,
                    r1 = if (isAmber) 0.92f else 0.24f,
                    g1 = if (isAmber) 0.38f else 0.62f,
                    b1 = if (isAmber) 0.12f else 0.96f,
                    alpha = 0.44f,
                )
            } else if (kind == 6) {
                // Heavy central fusion / overdrive exhaust wake (Experimental Dropship center engine & AA afterburn).
                val sc = extra.coerceIn(0.6f, 2.4f)
                registerHeatShimmer(
                    x = x, y = y, z = z,
                    radius = (18f * sc).coerceIn(18f, 34f),
                    lifeSec = 0.28f,
                    strength = 0.46f,
                )
                spawn(
                    sprite = SPRITE_LONG_STREAK,
                    layer = LAYER_MID,
                    ease = EASE_EASE_OUT,
                    x = x, y = y, z = z,
                    vx = vxInit, vy = vyInit, vz = 0f,
                    life = 0.28f + nextFloat() * 0.14f,
                    wStart = 4.2f * sc, wEnd = 8.4f * sc,
                    hStart = 14.5f * sc, hEnd = 22.0f * sc,
                    drag = 2.8f, gravity = 0f, alignVel = true,
                    rotDeg = 0f, rotSpeed = 0f,
                    r0 = 0.78f, g0 = 0.96f, b0 = 1.00f,
                    r1 = 0.28f, g1 = 0.64f, b1 = 0.98f,
                    alpha = 0.52f,
                )
                spawn(
                    sprite = SPRITE_SMOKE_B,
                    layer = LAYER_BACK,
                    ease = EASE_EASE_OUT,
                    x = x + randSigned() * 1.6f, y = y + randSigned() * 1.6f, z = z,
                    vx = vxInit * 0.42f + randSigned() * 4f,
                    vy = vyInit * 0.42f + randSigned() * 4f,
                    vz = 0f,
                    life = 0.55f + nextFloat() * 0.25f,
                    wStart = 5.5f * sc, wEnd = 15.5f * sc,
                    hStart = 5.5f * sc, hEnd = 15.5f * sc,
                    drag = 2.4f, gravity = 0f,
                    rotDeg = nextFloat() * 360f, rotSpeed = randSigned() * 45f,
                    r0 = 0.80f, g0 = 0.90f, b0 = 0.98f,
                    r1 = 0.58f, g1 = 0.66f, b1 = 0.76f,
                    alpha = 0.24f,
                )
            } else if (kind == 7) {
                // Helicopter & Light Gunship aerodynamic rotor air-disturbance (strong displacement refraction + layered swirling vortex wash + water ripples).
                val rad = extra.coerceIn(18f, 48f)
                val strength = vxInit.coerceIn(0.45f, 0.90f)
                val overWater = vyInit > 0.5f
                registerHeatShimmer(
                    x = x, y = y, z = (z * 0.22f).coerceAtLeast(1.5f),
                    radius = (rad * 1.18f).coerceIn(22f, 52f),
                    lifeSec = 0.40f,
                    strength = strength,
                )
                val spinDir = if (nextFloat() < 0.5f) 1f else -1f
                // Primary expanding aerodynamic downwash pressure ring at ground/low wash level.
                spawn(
                    sprite = SPRITE_CIRCULAR_SHOCK,
                    layer = LAYER_BACK,
                    ease = EASE_EASE_OUT,
                    x = x, y = y, z = 1.5f,
                    vx = 0f, vy = 0f, vz = 0f,
                    life = 0.42f + nextFloat() * 0.14f,
                    wStart = rad * 0.58f, wEnd = rad * 1.72f,
                    hStart = rad * 0.58f, hEnd = rad * 1.72f,
                    drag = 1.2f, gravity = 0f,
                    rotDeg = nextFloat() * 360f, rotSpeed = spinDir * (165f + nextFloat() * 75f),
                    r0 = if (overWater) 0.80f else 0.92f,
                    g0 = if (overWater) 0.94f else 0.92f,
                    b0 = if (overWater) 1.00f else 0.90f,
                    r1 = if (overWater) 0.62f else 0.78f,
                    g1 = if (overWater) 0.82f else 0.76f,
                    b1 = if (overWater) 0.96f else 0.74f,
                    alpha = if (overWater) 0.38f else 0.30f,
                )
                // Inner fast-spinning rotor air-shear mist ring right beneath blades for unmistakable air turbulence.
                spawn(
                    sprite = SPRITE_MIST_SHOCK,
                    layer = LAYER_BACK,
                    ease = EASE_EASE_OUT,
                    x = x, y = y, z = (z * 0.55f).coerceAtLeast(2.5f),
                    vx = 0f, vy = 0f, vz = 0f,
                    life = 0.28f + nextFloat() * 0.10f,
                    wStart = rad * 0.46f, wEnd = rad * 1.18f,
                    hStart = rad * 0.46f, hEnd = rad * 1.18f,
                    drag = 1.5f, gravity = 0f,
                    rotDeg = nextFloat() * 360f, rotSpeed = -spinDir * 240f,
                    r0 = if (overWater) 0.84f else 0.94f,
                    g0 = if (overWater) 0.95f else 0.95f,
                    b0 = 1.00f,
                    r1 = 0.72f, g1 = 0.82f, b1 = 0.90f,
                    alpha = if (overWater) 0.30f else 0.24f,
                )
                if (overWater) {
                    spawnGroundDecal(
                        kind = DECAL_WATER_RING,
                        x = x, y = y,
                        life = 0.56f,
                        wStart = rad * 0.48f, wEnd = rad * 1.65f,
                        hStart = rad * 0.30f, hEnd = rad * 1.05f,
                        rotDeg = randSigned() * 8f,
                        alpha = 0.32f,
                    )
                }
                // Swirling ground dust / water spray wisps swept radially outward by rotor downwash.
                for (k in 0 until 3) {
                    val a = nextFloat() * TWO_PI
                    val spd = (24f + nextFloat() * 24f) * (rad / 26f)
                    val startR = rad * 0.24f
                    spawn(
                        sprite = if (overWater) SPRITE_WATER_SPLASH else SPRITE_DUST,
                        layer = LAYER_BACK,
                        ease = EASE_EASE_OUT,
                        x = x + cos(a) * startR, y = y + sin(a) * startR, z = 1.2f,
                        vx = cos(a) * spd, vy = sin(a) * spd, vz = 4f + nextFloat() * 5f,
                        life = 0.38f + nextFloat() * 0.18f,
                        wStart = rad * 0.24f, wEnd = rad * 0.62f,
                        hStart = rad * 0.24f, hEnd = rad * 0.62f,
                        drag = 3.0f, gravity = 0f,
                        rotDeg = nextFloat() * 360f, rotSpeed = spinDir * 105f,
                        r0 = if (overWater) 0.86f else 0.82f,
                        g0 = if (overWater) 0.95f else 0.78f,
                        b0 = if (overWater) 1.00f else 0.72f,
                        r1 = if (overWater) 0.68f else 0.66f,
                        g1 = if (overWater) 0.84f else 0.64f,
                        b1 = if (overWater) 0.96f else 0.60f,
                        alpha = if (overWater) 0.28f else 0.24f,
                    )
                }
            } else if (kind == 8) {
                // #1 Damaged building / heavy unit high-voltage short-circuit blue electric arc + crackling sparks.
                spawnDamagedShortCircuitArc(x, y, z, extra.coerceIn(10f, 44f))
            } else if (kind == 9) {
                // #2 Dynamic tracked vehicle ground tread mark + optional turning mud/dust puff.
                val drawAngleDeg = vxInit
                val trackW = extra.coerceIn(10f, 42f)
                val turningDust = vyInit > 0.5f
                if (!hasNearbyDecalOfKind(DECAL_TREAD_MARK, x, y, trackW * 0.42f)) {
                    spawnGroundDecal(
                        kind = DECAL_TREAD_MARK,
                        x = x, y = y,
                        life = 13.0f + nextFloat() * 3.5f,
                        wStart = trackW, wEnd = trackW,
                        hStart = trackW * 0.86f, hEnd = trackW * 0.86f,
                        rotDeg = drawAngleDeg,
                        alpha = 0.38f,
                    )
                }
                if (turningDust) {
                    val a = (drawAngleDeg + 90f) * DEG_TO_RAD + randSigned() * 0.65f
                    val spd = 8f + nextFloat() * 14f
                    spawn(
                        sprite = SPRITE_DUST,
                        layer = LAYER_BACK,
                        ease = EASE_EASE_OUT,
                        x = x + randSigned() * (trackW * 0.32f),
                        y = y + randSigned() * (trackW * 0.32f),
                        z = 1f,
                        vx = cos(a) * spd, vy = sin(a) * spd, vz = 5f + nextFloat() * 7f,
                        life = 0.44f + nextFloat() * 0.22f,
                        wStart = trackW * 0.26f, wEnd = trackW * 0.68f,
                        hStart = trackW * 0.26f, hEnd = trackW * 0.68f,
                        drag = 2.8f, gravity = 12f,
                        rotDeg = nextFloat() * 360f, rotSpeed = randSigned() * 65f,
                        r0 = 0.46f, g0 = 0.38f, b0 = 0.30f,
                        r1 = 0.34f, g1 = 0.29f, b1 = 0.24f,
                        alpha = 0.28f,
                    )
                }
            } else if (kind == 10) {
                // #3 Localized hexagonal honeycomb energy shield impact ripple.
                val rad = extra.coerceIn(10f, 52f)
                val critical = vxInit > 0.5f
                spawnShieldHexRipple(x, y, z, rad, critical)
            } else if (kind == 11) {
                // #4 Supersonic Prandtl-Glauert condensation vapor cone + Mach air refraction pulse.
                spawnSonicBoomCone(x, y, z, drawAngleDeg = vxInit, scale = extra.coerceIn(0.65f, 2.2f))
            } else if (kind == 12) {
                // #5 Naval capital ship sinking oil slick & multi-second rising bubble zone.
                registerNavalSinkingZone(x, y, extra.coerceIn(16f, 48f))
            }
        }
    }

    private fun processFeedMuzzles(feed: VfxFrameFeed) {
        val count = feed.muzzleCount
        val hdFiring = feed.hdFiringActive
        for (i in 0 until count) {
            emitWeaponMuzzleVfx(
                x = feed.mX[i],
                y = feed.mY[i],
                z = feed.mZ[i],
                dirRad = feed.mDirRad[i],
                caliber = feed.mCaliber[i],
                unitId = feed.mUnitId[i],
                unitRadius = feed.mUnitRadius[i],
                turretIdx = feed.mTurretIdx[i],
                heatTurretIdx = feed.mHeatTurretIdx[i],
                weaponClass = feed.mWeaponClass[i],
                palette = feed.mPalette[i],
                projColor = feed.mColor[i],
                flags = feed.mFlags[i],
                hdFiring = hdFiring,
            )
        }
    }

    private fun processFeedProjectiles(feed: VfxFrameFeed) {
        hasLiveFlameStream = false
        val count = feed.projCount
        val emitTrails = feed.emitTrails
        val margin = 110f
        val viewLeft = feed.viewLeft
        val viewTop = feed.viewTop
        val viewRight = feed.viewRight
        val viewBottom = feed.viewBottom

        for (i in 0 until count) {
            val pf = feed.pFlags[i]
            val wx = feed.pX[i]
            val wy = feed.pY[i]
            val wz = feed.pZ[i]
            val palette = feed.pPalette[i]
            val isFlameUnit = (pf and VfxFrameFeed.PFLAG_FLAME_UNIT) != 0
            if (isFlameUnit) hasLiveFlameStream = true
            val useHitCoords = (pf and (
                VfxFrameFeed.PFLAG_INSTANT_HIT or VfxFrameFeed.PFLAG_LIGHTNING or
                    VfxFrameFeed.PFLAG_BEAM or VfxFrameFeed.PFLAG_DRAW_LINE
                )) != 0
            val trackX = if (useHitCoords) feed.pHitX[i] else wx
            val trackY = if (useHitCoords) feed.pHitY[i] else wy
            val recordPalette = if (palette == WorldProjectileVfxRenderer.PALETTE_FLAME && !isFlameUnit) {
                WorldProjectileVfxRenderer.PALETTE_HE
            } else {
                palette
            }
            recordProjectilePalette(feed.pId[i], trackX, trackY, recordPalette, feed.pColor[i])
            if (!emitTrails) continue

            when {
                (pf and VfxFrameFeed.PFLAG_NUKE) != 0 -> {
                    // Only arm nuke-impact proximity tracking when a real nuke projectile is near
                    // low-altitude terminal impact/detonation (never during silo liftoff or mid-air
                    // flight), keyed by projectile ID so one nuke never floods all 8 slots.
                    val dxHit = wx - feed.pHitX[i]
                    val dyHit = wy - feed.pHitY[i]
                    if (shouldArmNukeImpactTrack(wz, feed.pTimeAlive[i], dxHit, dyHit, feed.pLifeTimer[i])) {
                        recordTrackedNukeImpact(feed.pId[i], wx, wy)
                    }
                    emitTrailSmoke(wx, wy, wz, 0.34f, 0.30f, 0.28f, 7.5f, 20f, 0.70f, 0.34f)
                    emitTrailEmber(wx, wy, wz, 1.0f, 0.68f, 0.20f, 3.4f, 0.22f)
                }
                (pf and (VfxFrameFeed.PFLAG_BEAM or VfxFrameFeed.PFLAG_DRAW_LINE)) != 0 -> {
                    val hitX = feed.pHitX[i]
                    val hitY = feed.pHitY[i]
                    val hitZ = feed.pHitZ[i]
                    if (hitX >= viewLeft - margin && hitX <= viewRight + margin &&
                        hitY - hitZ >= viewTop - margin && hitY - hitZ <= viewBottom + margin
                    ) {
                        val charge = feed.pCharge[i]
                        if (nextFloat() < 0.45f + charge * 0.40f) {
                            val a = nextFloat() * TWO_PI
                            val spd = 52f + nextFloat() * 78f * charge
                            val isCyan = palette == WorldProjectileVfxRenderer.PALETTE_BEAM_CYAN ||
                                palette == WorldProjectileVfxRenderer.PALETTE_PLASMA_BLUE
                            val isGreen = palette == WorldProjectileVfxRenderer.PALETTE_LASER_GREEN
                            spawn(
                                sprite = SPRITE_LONG_STREAK,
                                layer = LAYER_FRONT,
                                x = hitX + randSigned() * 2f,
                                y = hitY + randSigned() * 2f,
                                z = hitZ + 2f,
                                vx = cos(a) * spd,
                                vy = sin(a) * spd,
                                vz = 24f + nextFloat() * 44f,
                                life = 0.14f + nextFloat() * 0.10f,
                                wStart = 1.8f + charge * 0.8f,
                                wEnd = 0.6f,
                                hStart = 6.5f + charge * 4.5f,
                                hEnd = 2.0f,
                                drag = 5.8f,
                                gravity = 105f,
                                alignVel = true,
                                r0 = if (isCyan) 0.56f else if (isGreen) 0.48f else 1.0f,
                                g0 = if (isCyan) 0.94f else if (isGreen) 1.0f else 0.78f,
                                b0 = if (isCyan) 1.0f else if (isGreen) 0.68f else 0.30f,
                                r1 = if (isCyan) 0.16f else if (isGreen) 0.12f else 0.86f,
                                g1 = if (isCyan) 0.56f else if (isGreen) 0.72f else 0.22f,
                                b1 = if (isCyan) 0.98f else if (isGreen) 0.34f else 0.06f,
                                alpha = 0.82f,
                            )
                        }
                        if (nextFloat() < 0.28f) {
                            emitTrailSmoke(hitX, hitY, hitZ + 2f, 0.34f, 0.32f, 0.32f, 4.2f, 11.5f, 0.45f, 0.20f)
                        }
                    }
                }
                isFlameUnit -> {
                    val hitX = feed.pHitX[i]
                    val hitY = feed.pHitY[i]
                    val ddx = hitX - wx
                    val ddy = hitY - wy
                    val distSq = ddx * ddx + ddy * ddy
                    val isHeavyFlame = (pf and VfxFrameFeed.PFLAG_HEAVY_FLAME) != 0
                    val overWaterAtHit = (pf and VfxFrameFeed.PFLAG_WATER_AT_HIT) != 0
                    if (distSq <= 42f * 42f || feed.pLifeTimer[i] <= 18f) {
                        triggerFlameAttackZoneInternal(overWaterAtHit, hitX, hitY, wz.coerceAtLeast(1f), isHeavyFlame)
                    } else if (nextFloat() < 0.42f) {
                        registerHeatShimmer(wx, wy, wz + 2f, radius = 18f + nextFloat() * 7f, lifeSec = 0.42f, strength = 0.62f)
                    }
                    if (nextFloat() < 0.28f) {
                        emitTrailSmoke(wx, wy, wz + 2f, 0.24f, 0.20f, 0.18f, 4.2f, 11.5f, 0.48f, 0.20f)
                    }
                    if (nextFloat() < 0.26f) {
                        emitTrailEmber(wx, wy, wz + 2f, 1.0f, 0.72f, 0.22f, 2.2f, 0.28f)
                    }
                }
                (pf and VfxFrameFeed.PFLAG_LIGHTNING) != 0 -> {
                    val hitX = feed.pHitX[i]
                    val hitY = feed.pHitY[i]
                    val hitZ = feed.pHitZ[i]
                    if (nextFloat() < 0.62f) emitElectricSpark(hitX, hitY, hitZ, feed.pColor[i])
                    if (nextFloat() < 0.30f) emitElectricSpark(wx, wy, wz, feed.pColor[i])
                }
                palette == WorldProjectileVfxRenderer.PALETTE_PLASMA_BLUE -> {
                    if (nextFloat() < 0.52f) emitTrailEmber(wx, wy, wz, 0.44f, 0.92f, 1.0f, 2.6f, 0.20f)
                }
                palette == WorldProjectileVfxRenderer.PALETTE_LASER_GREEN -> {
                    val isHeavyHover = (pf and VfxFrameFeed.PFLAG_HEAVY_HOVER) != 0
                    val dirRad = feed.pDirRad[i]
                    val bDirX = -cos(dirRad)
                    val bDirY = -sin(dirRad)
                    val perpX = -bDirY
                    val perpY = bDirX
                    val tailOff = if (isHeavyHover) 10f else 7f
                    val tx = wx + bDirX * tailOff
                    val ty = wy + bDirY * tailOff
                    if (nextFloat() < (if (isHeavyHover) 0.88f else 0.74f)) {
                        val side = randSigned() * (if (isHeavyHover) 24f else 18f)
                        val backSpd = 18f + nextFloat() * 28f
                        spawn(
                            sprite = SPRITE_SPARK_FLECK,
                            layer = LAYER_FRONT,
                            x = tx + randSigned() * 2.0f,
                            y = ty + randSigned() * 2.0f,
                            z = wz + randSigned() * 1.0f,
                            vx = bDirX * backSpd + perpX * side,
                            vy = bDirY * backSpd + perpY * side,
                            vz = 4f + randSigned() * 10f,
                            life = 0.20f + nextFloat() * 0.14f,
                            wStart = if (isHeavyHover) 2.7f else 2.2f,
                            wEnd = 0.7f,
                            hStart = if (isHeavyHover) 2.7f else 2.2f,
                            hEnd = 0.7f,
                            drag = 4.2f,
                            gravity = 8f,
                            rotDeg = nextFloat() * 360f,
                            rotSpeed = randSigned() * 220f,
                            r0 = 0.56f, g0 = 1.00f, b0 = 0.74f,
                            r1 = 0.08f, g1 = 0.78f, b1 = 0.36f,
                            alpha = 0.88f,
                        )
                    }
                    if (nextFloat() < (if (isHeavyHover) 0.62f else 0.44f)) {
                        val spread = randSigned() * 0.24f
                        val a = dirRad + PI.toFloat() + spread
                        val spd = 38f + nextFloat() * 36f
                        spawn(
                            sprite = SPRITE_LONG_STREAK,
                            layer = LAYER_FRONT,
                            x = tx, y = ty, z = wz,
                            vx = cos(a) * spd, vy = sin(a) * spd,
                            life = 0.11f + nextFloat() * 0.06f,
                            wStart = if (isHeavyHover) 1.55f else 1.25f,
                            wEnd = 0.45f,
                            hStart = if (isHeavyHover) 7.0f else 5.2f,
                            hEnd = 1.8f,
                            drag = 7.5f,
                            alignVel = true,
                            r0 = 0.46f, g0 = 1.00f, b0 = 0.68f,
                            r1 = 0.06f, g1 = 0.72f, b1 = 0.30f,
                            alpha = 0.80f,
                        )
                    }
                }
                (pf and VfxFrameFeed.PFLAG_SMOKE_TRAIL) != 0 -> {
                    if ((pf and VfxFrameFeed.PFLAG_HIT_UNDERWATER) != 0 && wz < 4f) {
                        emitTrailSmoke(wx, wy, 1f, 0.80f, 0.92f, 0.98f, 4.0f, 9.5f, 0.40f, 0.22f)
                    } else if (nextFloat() < 0.78f) {
                        emitTrailSmoke(wx, wy, wz, 0.56f, 0.52f, 0.49f, 4.4f, 12.5f, 0.54f, 0.22f)
                    }
                }
                (pf and VfxFrameFeed.PFLAG_BALLISTIC_HEAVY) != 0 -> {
                    if (nextFloat() < 0.65f) {
                        emitTrailSmoke(wx, wy, wz, 0.50f, 0.46f, 0.42f, 3.6f, 9.5f, 0.42f, 0.20f)
                    }
                }
                (pf and VfxFrameFeed.PFLAG_CANNON_TRAIL) != 0 -> {
                    val isHeavy = (pf and VfxFrameFeed.PFLAG_HEAVY_CANNON_TRAIL) != 0
                    val chance = if (isHeavy) 0.78f else 0.58f
                    if (nextFloat() < chance) {
                        val s0 = if (isHeavy) 3.1f else 2.3f
                        val s1 = if (isHeavy) 8.6f else 6.2f
                        emitTrailSmoke(
                            wx - feed.pVx[i] * 0.45f,
                            wy - feed.pVy[i] * 0.45f,
                            wz,
                            0.58f, 0.54f, 0.50f,
                            s0, s1,
                            if (isHeavy) 0.36f else 0.26f,
                            if (isHeavy) 0.20f else 0.15f,
                        )
                    }
                }
            }
        }
    }

    private fun processFeedEffects(feed: VfxFrameFeed) {
        val count = feed.freshFxCount
        for (i in 0 until count) {
            val wx = feed.fxX[i]
            val wy = feed.fxY[i]
            val wz = feed.fxZ[i]
            val scale = feed.fxScale[i]
            val color = feed.fxColor[i]
            val overWater = feed.fxOverWater[i]
            when (feed.fxStripKind[i]) {
                STRIP_NUKE_DETONATION -> {
                    clearTrackedNukesNear(wx, wy, 128f)
                    triggerNukeEvolution(overWater, wx, wy, wz)
                }
                STRIP_EXPLOSION_BIG -> {
                    if (consumeFallbackNukeDetonation(feed, wx, wy, scale)) {
                        triggerNukeEvolution(overWater, wx, wy, wz)
                    } else if (allowExplosionAt(wx, wy, 18f, 0.14f)) {
                        emitExplosionBurst(overWater, wx, wy, wz, scale, color, isShockwave = false)
                    }
                }
                STRIP_SHOCKWAVE_LARGE -> {
                    if (consumeFallbackNukeDetonation(feed, wx, wy, scale)) {
                        triggerNukeEvolution(overWater, wx, wy, wz)
                    } else if (allowExplosionAt(wx, wy, 22f, 0.16f)) {
                        emitExplosionBurst(overWater, wx, wy, wz, (scale * 1.15f).coerceAtMost(2.35f), color, isShockwave = true)
                    }
                }
                STRIP_SHOCKWAVE -> {
                    if (allowExplosionAt(wx, wy, 22f, 0.16f)) {
                        emitExplosionBurst(overWater, wx, wy, wz, (scale * 1.15f).coerceAtMost(2.35f), color, isShockwave = true)
                    }
                }
                STRIP_EXPLOSION_BITS -> {
                    if (allowExplosionAt(wx, wy, 14f, 0.12f)) {
                        emitCompactImpactBurst(overWater, wx, wy, wz, scale * 0.62f, color)
                    }
                }
                STRIP_PLASMA -> {
                    if (allowExplosionAt(wx, wy, 12f, 0.10f)) {
                        emitEnergyImpactBurst(wx, wy, wz, scale, color)
                    }
                }
                STRIP_LIGHTNING_SHOCK -> {
                    if (allowExplosionAt(wx, wy, 14f, 0.08f)) {
                        markSuppressOrangeExplosionAt(wx, wy)
                        emitLightningExplosionBurst(overWater, wx, wy, wz, scale, color, isCompact = false)
                    }
                }
                STRIP_FLAME -> {
                    if (nextFloat() < 0.30f) {
                        spawn(
                            sprite = SPRITE_SPARK_FLECK,
                            layer = LAYER_FRONT,
                            x = wx + randSigned() * 4f,
                            y = wy + randSigned() * 4f,
                            z = wz + 2f,
                            vx = randSigned() * 12f,
                            vy = randSigned() * 8f - 6f,
                            vz = 16f + nextFloat() * 18f,
                            life = 0.38f + nextFloat() * 0.30f,
                            wStart = 2.4f, wEnd = 0.8f, hStart = 2.4f, hEnd = 0.8f,
                            drag = 0.9f, gravity = -4f,
                            rotDeg = nextFloat() * 360f, rotSpeed = randSigned() * 120f,
                            r0 = 1.0f, g0 = 0.72f, b0 = 0.22f,
                            r1 = 0.72f, g1 = 0.16f, b1 = 0.03f,
                            alpha = 0.78f,
                        )
                    }
                    if (nextFloat() < 0.24f) {
                        emitTrailSmoke(wx, wy, wz + 3f, 0.24f, 0.20f, 0.18f, 5.2f, 14.5f, 0.65f, 0.22f)
                    }
                }
            }
        }
    }

    private fun processFeedUnitEvents(feed: VfxFrameFeed) {
        if (feed.emitCharge) {
            for (i in 0 until feed.chargeCount) {
                if (feed.chProgress[i] >= 0.72f && nextFloat() <= 0.32f) {
                    val theta = nextFloat() * TWO_PI
                    val spd = 18f + nextFloat() * 24f
                    spawn(
                        sprite = SPRITE_SPARK_FLECK,
                        layer = LAYER_FRONT,
                        x = feed.chX[i] + randSigned() * 2f,
                        y = feed.chY[i] + randSigned() * 2f,
                        z = feed.chZ[i] + 1f,
                        vx = cos(theta) * spd,
                        vy = sin(theta) * spd,
                        life = 0.14f,
                        wStart = 2.4f, wEnd = 0.8f, hStart = 2.4f, hEnd = 0.8f,
                        drag = 5.5f,
                        r0 = 0.62f, g0 = 0.90f, b0 = 1.0f,
                        r1 = 0.25f, g1 = 0.68f, b1 = 0.95f,
                        alpha = 0.58f,
                    )
                }
            }
            // Note: shield impact ripples are now captured at exact hit coordinates inside Unit.damage
            // and rendered strictly clipped to the shield's own area & render layer by WorldShieldRippleRenderer.
        }
        if (feed.emitDamageSmoke) {
            for (i in 0 until feed.dmgCount) {
                val hpRatio = feed.dmHpRatio[i]
                val r = feed.dmRadius[i].coerceIn(7f, 38f)
                val isBldg = feed.dmIsBuilding[i]
                // #1 Damaged building & heavy/experimental unit high-voltage short-circuit blue electric arcs.
                if ((isBldg || r >= 18f) && hpRatio < 0.45f && nextFloat() < (0.24f + (0.45f - hpRatio) * 0.75f)) {
                    spawnDamagedShortCircuitArc(feed.dmX[i], feed.dmY[i], feed.dmZ[i], r)
                }
                if (nextFloat() < (0.34f + (0.42f - hpRatio) * 1.1f)) {
                    val sx = feed.dmX[i] + randSigned() * (r * 0.35f)
                    val sy = feed.dmY[i] + randSigned() * (r * 0.35f)
                    val uz = feed.dmZ[i]
                    val s0 = (5.0f + r * 0.16f).coerceIn(5.0f, 12.0f)
                    val dark = hpRatio < 0.24f
                    spawn(
                        sprite = if (dark) SPRITE_SMOKE_A else SPRITE_SMOKE_B,
                        layer = LAYER_BACK,
                        ease = EASE_EASE_OUT,
                        x = sx, y = sy, z = uz + 3f,
                        vx = 5f + randSigned() * 6f,
                        vy = -4f + randSigned() * 5f,
                        vz = 14f + nextFloat() * 10f,
                        life = 0.95f + nextFloat() * 0.55f,
                        wStart = s0, wEnd = s0 * 2.45f, hStart = s0, hEnd = s0 * 2.45f,
                        drag = 1.4f, gravity = -4f,
                        rotDeg = nextFloat() * 360f, rotSpeed = randSigned() * 24f,
                        r0 = if (dark) 0.22f else 0.34f,
                        g0 = if (dark) 0.20f else 0.31f,
                        b0 = if (dark) 0.19f else 0.29f,
                        r1 = 0.18f, g1 = 0.18f, b1 = 0.18f,
                        alpha = if (dark) 0.32f else 0.22f,
                    )
                    if (dark && nextFloat() < 0.35f) {
                        emitTrailEmber(sx, sy, uz + 3f, 1.0f, 0.58f, 0.14f, 2.2f, 0.34f)
                    }
                }
            }
        }
    }

    private fun processFeedWakes(feed: VfxFrameFeed) {
        val count = feed.vesselCount
        for (i in 0 until count) {
            val uid = feed.vsId[i]
            val ux = feed.vsX[i]
            val uy = feed.vsY[i]
            val slot = (((uid xor (uid ushr 16)) * 2654435761L) ushr 24).toInt() and (WAKE_TRACK_SLOTS - 1)
            val hadPrev = wakeTrackId[slot] == uid
            val prevX = wakeLastX[slot]
            val prevY = wakeLastY[slot]
            val prevT = wakeLastTime[slot]
            wakeTrackId[slot] = uid
            wakeLastX[slot] = ux
            wakeLastY[slot] = uy
            wakeLastTime[slot] = workerVisualTime
            if (!hadPrev) continue

            val elapsed = (workerVisualTime - prevT).coerceIn(0.02f, 0.5f)
            val moveX = ux - prevX
            val moveY = uy - prevY
            val distSq = moveX * moveX + moveY * moveY
            if (distSq < 0.35f) continue
            val dist = sqrt(distSq)
            val speed = dist / elapsed
            if (speed < 10f) continue

            val dirX = moveX / dist
            val dirY = moveY / dist
            val perpX = -dirY
            val perpY = dirX
            val headingDeg = atan2(dirY, dirX) * RAD_TO_DEG
            val radius = feed.vsRadius[i].coerceIn(7f, 44f)
            val speedFactor = ((speed - 8f) / 55f).coerceIn(0.28f, 1.35f)
            val sizeFactor = (radius / 16f).coerceIn(0.60f, 2.25f)

            val prowDist = radius * 0.84f
            val prowX = ux + dirX * prowDist
            val prowY = uy + dirY * prowDist
            val bowW = (radius * 1.48f).coerceIn(14f, 64f)
            val bowH = (radius * 0.84f).coerceIn(8f, 36f)
            spawnGroundDecal(
                kind = DECAL_BOW_WAVE,
                x = prowX, y = prowY,
                life = (0.36f + 0.14f * sizeFactor).coerceAtMost(0.62f),
                wStart = bowW * 0.72f, wEnd = bowW * (1.28f + 0.18f * speedFactor),
                hStart = bowH * 0.66f, hEnd = bowH * (1.16f + 0.14f * speedFactor),
                rotDeg = headingDeg + 90f,
                alpha = (0.34f + 0.24f * speedFactor).coerceIn(0.28f, 0.68f),
                vx = dirX * speed * 0.14f, vy = dirY * speed * 0.14f,
            )

            val armOffsetFwd = radius * 0.34f
            val armOffsetSide = radius * 0.46f
            val armLen = (radius * 1.15f + speed * 0.12f).coerceIn(14f, 48f)
            val armThick = (radius * 0.34f).coerceIn(4.5f, 15f)
            val wakeLife = (0.85f + 0.45f * sizeFactor).coerceAtMost(1.75f)
            val lateralSpeed = (4.5f + speed * 0.14f).coerceAtMost(16f)
            for (side in -1..1 step 2) {
                val sx = ux + dirX * armOffsetFwd + perpX * (side * armOffsetSide)
                val sy = uy + dirY * armOffsetFwd + perpY * (side * armOffsetSide)
                val armAngle = headingDeg + 180f - side * 22f
                spawnGroundDecal(
                    kind = DECAL_WAKE_FOAM,
                    x = sx, y = sy, life = wakeLife,
                    wStart = armLen * 0.78f, wEnd = armLen * 1.42f,
                    hStart = armThick * 0.65f, hEnd = armThick * 1.55f,
                    rotDeg = armAngle,
                    alpha = (0.28f + 0.20f * speedFactor).coerceIn(0.24f, 0.56f),
                    vx = perpX * (side * lateralSpeed) - dirX * (speed * 0.05f),
                    vy = perpY * (side * lateralSpeed) - dirY * (speed * 0.05f),
                )
            }

            val sternX = ux - dirX * (radius * 0.82f)
            val sternY = uy - dirY * (radius * 0.82f)
            spawnGroundDecal(
                kind = DECAL_WAKE_FOAM,
                x = sternX, y = sternY, life = wakeLife * 1.12f,
                wStart = (radius * 0.90f).coerceIn(10f, 38f), wEnd = (radius * 1.55f).coerceIn(16f, 60f),
                hStart = (radius * 0.38f).coerceIn(5f, 16f), hEnd = (radius * 0.86f).coerceIn(10f, 34f),
                rotDeg = headingDeg + 180f,
                alpha = (0.24f + 0.16f * speedFactor).coerceIn(0.20f, 0.46f),
                vx = -dirX * (speed * 0.06f), vy = -dirY * (speed * 0.06f),
            )

            if (speedFactor > 0.55f && nextFloat() < (0.28f * sizeFactor).coerceAtMost(0.75f)) {
                val side = if (nextFloat() < 0.5f) -1f else 1f
                val spraySpd = (12f + nextFloat() * 14f) * speedFactor
                spawn(
                    sprite = SPRITE_WATER_SPLASH,
                    layer = LAYER_BACK,
                    x = prowX + perpX * side * (radius * 0.30f),
                    y = prowY + perpY * side * (radius * 0.30f),
                    z = 1f,
                    vx = perpX * side * spraySpd + dirX * speed * 0.25f,
                    vy = perpY * side * spraySpd + dirY * speed * 0.25f,
                    vz = 6f + nextFloat() * 8f,
                    life = 0.24f + nextFloat() * 0.16f,
                    wStart = (radius * 0.32f).coerceIn(4.5f, 13f),
                    wEnd = (radius * 0.72f).coerceIn(9f, 26f),
                    hStart = (radius * 0.32f).coerceIn(4.5f, 13f),
                    hEnd = (radius * 0.72f).coerceIn(9f, 26f),
                    drag = 3.2f, gravity = 26f,
                    rotDeg = nextFloat() * 360f, rotSpeed = side * 95f,
                    r0 = 0.90f, g0 = 0.97f, b0 = 1.0f,
                    r1 = 0.68f, g1 = 0.88f, b1 = 0.98f,
                    alpha = (0.34f + 0.18f * speedFactor).coerceAtMost(0.56f),
                    untinted = true,
                )
            }
        }
    }

    private fun resolveLightColorIntoGl(argb: Int, fallbackR: Float, fallbackG: Float, fallbackB: Float) {
        val r = ((argb ushr 16) and 0xff) / 255f
        val g = ((argb ushr 8) and 0xff) / 255f
        val b = (argb and 0xff) / 255f
        val maxCh = maxOf(r, maxOf(g, b))
        if (maxCh < 0.12f) {
            glTmpR = fallbackR; glTmpG = fallbackG; glTmpB = fallbackB
            return
        }
        val norm = 1f / maxCh
        glTmpR = r * norm
        glTmpG = g * norm
        glTmpB = b * norm
    }

    /**
     * Accurately classifies every projectile by its turret fire rate, damage, splash, and weapon type
     * so rapid-fire units (Experimental Mech, Spider, AA, Infantry, Light Gunships) NEVER trigger
     * heavy ballistic cannon blast fans or shockwaves.
     */
    private fun classifyWeapon(proj: Projectile, source: OrderableUnit?, turretIdx: Int, palette: Int): Int {
        if (palette == WorldProjectileVfxRenderer.PALETTE_FLAME) {
            return WEAPON_RAPID_LIGHT
        }
        if (proj.beamWeapon || proj.lightningEffect || proj.drawLineToTarget || proj.instantHit ||
            palette == WorldProjectileVfxRenderer.PALETTE_PLASMA_BLUE ||
            palette == WorldProjectileVfxRenderer.PALETTE_LASER_GREEN ||
            palette == WorldProjectileVfxRenderer.PALETTE_LASER_RED ||
            palette == WorldProjectileVfxRenderer.PALETTE_BEAM_CYAN
        ) {
            return WEAPON_ENERGY
        }
        if (proj.nukeWeapon) return WEAPON_HEAVY_CANNON
        if (proj.smokeTrail || proj.hitUnderwater || (proj.targetSpeed > 0f && proj.targetSpeedAcceleration > 0.02f)) {
            return WEAPON_MISSILE_ROCKET
        }

        var shootDelay = 45f
        var turretDmg = 0f
        if (source != null && turretIdx in 0 until source.turretCount) {
            shootDelay = source.getTurretShootDelay(turretIdx)
            turretDmg = source.getTurretDamage(turretIdx)
        }

        // Rapid-fire weapons (< 0.48s between shots) NEVER receive heavy cannon blast fans!
        if (shootDelay > 0f && shootDelay < 29f) {
            return WEAPON_RAPID_LIGHT
        }

        // Heavy ballistic cannons: slow deliberate reload (>= 0.83s) AND real shell power/splash.
        val isSlowHeavyReload = shootDelay >= 50f
        val hasHeavyPayload = proj.largeHitEffect || proj.ballistic ||
            proj.areaRadius >= 24f || proj.areaDamage >= 45f || turretDmg >= 55f
        if (isSlowHeavyReload && hasHeavyPayload) {
            return WEAPON_HEAVY_CANNON
        }

        // Medium cannons (standard tanks, cruisers, T1/T2 turrets): deliberate reload & moderate shell.
        val hasMediumPayload = turretDmg >= 22f || proj.areaRadius >= 10f || proj.areaDamage >= 18f || proj.drawSize >= 1.15f
        if (shootDelay >= 29f && hasMediumPayload) {
            return WEAPON_MEDIUM_CANNON
        }

        return WEAPON_RAPID_LIGHT
    }

    /**
     * Resolves the EXACT visual firing angle in radians (0 = +X right, PI/2 = +Y down).
     * Prefers the firing unit's visual turret barrel angle (`turrets[t].angle`) over projectile velocity!
     */
    private fun resolveAccurateFireDirectionRad(
        proj: Projectile,
        source: OrderableUnit?,
        turretIdx: Int,
        originX: Float,
        originY: Float,
    ): Float {
        if (source != null && !source.dead) {
            val turrets = source.turrets
            if (turrets != null && turretIdx in turrets.indices) {
                val inst = turrets[turretIdx]
                if (inst != null && inst.angle.isFinite()) {
                    return inst.angle * DEG_TO_RAD
                }
            }
        }
        val target = proj.targetUnit
        if (target != null && !target.dead) {
            val ddx = target.x - originX
            val ddy = target.y - originY
            if (ddx * ddx + ddy * ddy > 4f) return atan2(ddy, ddx)
        }
        if (proj.hasStaticTarget) {
            val ddx = (proj.staticTargetX + proj.targetX) - originX
            val ddy = (proj.staticTargetY + proj.targetY) - originY
            if (ddx * ddx + ddy * ddy > 4f) return atan2(ddy, ddx)
        }
        if (proj.drawAngleInitialized && proj.drawAngle.isFinite()) {
            return proj.drawAngle * DEG_TO_RAD
        }
        if (proj.angle.isFinite()) {
            return proj.angle * DEG_TO_RAD
        }
        return atan2(proj.speedY, proj.speedX)
    }

    private fun ensureStripKinds() {
        val strips = EffectEngine.strips ?: return
        if (strips === cachedStrips && stripKinds.size == strips.size && lightStripKinds.size == strips.size) return
        cachedStrips = strips
        stripKinds = IntArray(strips.size) { index ->
            val name = strips[index]?.name?.lowercase().orEmpty()
            when {
                name.startsWith("explode_big") -> STRIP_EXPLOSION_BIG
                name.startsWith("explode_bits") -> STRIP_EXPLOSION_BITS
                name == "shockwave_large" -> STRIP_SHOCKWAVE_LARGE
                name.startsWith("shockwave") -> STRIP_SHOCKWAVE
                name == "fire" || name == "flame" -> STRIP_FLAME
                name == "plasma_shot" -> STRIP_PLASMA
                else -> STRIP_NONE
            }
        }
        lightStripKinds = IntArray(strips.size) { index ->
            val name = strips[index]?.name?.lowercase().orEmpty()
            when {
                name == "light_50" -> lightKindGlow
                name.startsWith("explode_big") -> lightKindExplosion
                name == "fire" || name == "flame" -> lightKindFlame
                name.startsWith("shockwave") -> lightKindShockwave
                else -> lightKindNone
            }
        }
    }

    // -------------------------------------------------------------------------
    // Weapon-Specific Realistic Muzzle VFX (NO Abuse, True Color Depth)
    // -------------------------------------------------------------------------

    private fun emitWeaponMuzzleVfx(
        x: Float,
        y: Float,
        z: Float,
        dirRad: Float,
        caliber: Float,
        unitId: Long,
        unitRadius: Float,
        turretIdx: Int,
        heatTurretIdx: Int,
        weaponClass: Int,
        palette: Int,
        projColor: Int,
        flags: Int,
        hdFiring: Boolean,
    ) {
        val dirX = cos(dirRad)
        val dirY = sin(dirRad)
        // Directional sprites in atlas point UP (-Y); +90 deg maps -Y to (dirX, dirY).
        val spriteAngleDeg = dirRad * RAD_TO_DEG + 90f
        val hasSource = (flags and VfxFrameFeed.MFLAG_HAS_SOURCE) != 0 && unitId != 0L
        val isNuke = (flags and VfxFrameFeed.MFLAG_NUKE) != 0
        val isTorpedo = (flags and VfxFrameFeed.MFLAG_TORPEDO) != 0
        val canTrackBarrel = hasSource && !isNuke && !isTorpedo && turretIdx >= 0
        val canHeatTurret = hasSource && !isNuke && !isTorpedo && heatTurretIdx >= 0

        when (weaponClass) {
            WEAPON_HEAVY_CANNON -> {
                val overWater = (flags and VfxFrameFeed.MFLAG_OVER_WATER) != 0
                if (isNuke) {
                    // #4 Nuclear ICBM supersonic silo launch vapor cone + heavy exhaust backblast!
                    spawnSonicBoomCone(x, y, z + 6f, spriteAngleDeg, 1.55f)
                    emitMissileLaunchBackblast(x, y, z, dirRad, dirX, dirY, isTorpedo = false)
                } else {
                    emitHeavyCannonImpulse(overWater, x, y, z, dirRad, dirX, dirY, spriteAngleDeg, caliber, hdFiring)
                    emitBrassShellCasing(x, y, z, dirRad, dirX, dirY, caliber = 1.25f * caliber.coerceAtMost(1.25f), breechBack = 9f)
                }
                if (canTrackBarrel) {
                    registerHotBarrel(unitId, unitRadius, turretIdx, x, y, z, dirRad, durationSec = 2.45f, heatAdd = 0.85f, heavy = true)
                }
                if (canHeatTurret) {
                    WorldTurretHeatRenderer.enqueueShotHeat(unitId, heatTurretIdx, heatAdd = 0.62f, cooldownSec = 3.1f)
                }
            }
            WEAPON_MEDIUM_CANNON -> {
                val overWater = (flags and VfxFrameFeed.MFLAG_OVER_WATER) != 0
                emitMediumCannonShot(overWater, x, y, z, dirRad, dirX, dirY, spriteAngleDeg, hdFiring)
                emitBrassShellCasing(x, y, z, dirRad, dirX, dirY, caliber = 0.95f, breechBack = 7f)
                if (canTrackBarrel) {
                    registerHotBarrel(unitId, unitRadius, turretIdx, x, y, z, dirRad, durationSec = 1.75f, heatAdd = 0.52f, heavy = false)
                }
                if (canHeatTurret) {
                    WorldTurretHeatRenderer.enqueueShotHeat(unitId, heatTurretIdx, heatAdd = 0.36f, cooldownSec = 2.2f)
                }
            }
            WEAPON_RAPID_LIGHT -> {
                if (palette == WorldProjectileVfxRenderer.PALETTE_FLAME) {
                    if ((flags and VfxFrameFeed.MFLAG_FLAME_UNIT) != 0) {
                        registerHeatShimmer(x + dirX * 12f, y + dirY * 12f, z + 2f, radius = 18f, lifeSec = 0.36f, strength = 0.58f)
                    }
                    if (canTrackBarrel) {
                        registerHotBarrel(unitId, unitRadius, turretIdx, x, y, z, dirRad, durationSec = 1.45f, heatAdd = 0.14f, heavy = false)
                    }
                    if (canHeatTurret) {
                        WorldTurretHeatRenderer.enqueueShotHeat(unitId, heatTurretIdx, heatAdd = 0.15f, cooldownSec = 2.0f)
                    }
                } else {
                    emitRapidAutocannonPop(x, y, z, dirRad, dirX, dirY, spriteAngleDeg)
                    emitBrassShellCasing(x, y, z, dirRad, dirX, dirY, caliber = 0.68f, breechBack = 5.5f)
                    if (canTrackBarrel) {
                        registerHotBarrel(unitId, unitRadius, turretIdx, x, y, z, dirRad, durationSec = 1.45f, heatAdd = 0.20f, heavy = false)
                    }
                    if (canHeatTurret) {
                        WorldTurretHeatRenderer.enqueueShotHeat(unitId, heatTurretIdx, heatAdd = 0.18f, cooldownSec = 1.95f)
                    }
                }
            }
            WEAPON_MISSILE_ROCKET -> {
                emitMissileLaunchBackblast(x, y, z, dirRad, dirX, dirY, isTorpedo)
                if (canHeatTurret) {
                    WorldTurretHeatRenderer.enqueueShotHeat(unitId, heatTurretIdx, heatAdd = 0.34f, cooldownSec = 2.1f)
                }
            }
            WEAPON_ENERGY -> {
                val isHover = (flags and (VfxFrameFeed.MFLAG_HOVER or VfxFrameFeed.MFLAG_HEAVY_HOVER)) != 0
                if (isHover) {
                    emitHoverLaserMuzzleVfx(x, y, z, dirRad, dirX, dirY, spriteAngleDeg, isHeavy = (flags and VfxFrameFeed.MFLAG_HEAVY_HOVER) != 0)
                } else {
                    emitEnergyWeaponDischarge(x, y, z, dirRad, dirX, dirY, spriteAngleDeg, projColor, (flags and VfxFrameFeed.MFLAG_LIGHTNING) != 0, palette)
                }
                val isHeavyEnergy = palette == WorldProjectileVfxRenderer.PALETTE_BEAM_CYAN ||
                    palette == WorldProjectileVfxRenderer.PALETTE_LASER_RED ||
                    (flags and VfxFrameFeed.MFLAG_LIGHTNING) != 0
                if (canTrackBarrel && (palette == WorldProjectileVfxRenderer.PALETTE_BEAM_CYAN || palette == WorldProjectileVfxRenderer.PALETTE_LASER_RED)) {
                    registerHotBarrel(unitId, unitRadius, turretIdx, x, y, z, dirRad, durationSec = 1.65f, heatAdd = 0.55f, heavy = true)
                }
                if (canHeatTurret) {
                    WorldTurretHeatRenderer.enqueueShotHeat(
                        unitId = unitId,
                        turretIdx = heatTurretIdx,
                        heatAdd = if (isHeavyEnergy) 0.58f else 0.34f,
                        cooldownSec = if (isHeavyEnergy) 2.35f else 1.85f,
                    )
                }
            }
        }
    }

    /**
     * Ejects a tumbling metallic brass shell casing sideways from the turret breech (inspired by
     * `荒芜始源` `[effect_弹壳]` & *Company of Heroes*). Arcs upward with 3D gravity, casts a live
     * ground shadow while airborne, bounces on the ground, and rests briefly before fading out.
     */
    private fun emitBrassShellCasing(
        muzzleX: Float,
        muzzleY: Float,
        muzzleZ: Float,
        dirRad: Float,
        dirX: Float,
        dirY: Float,
        caliber: Float,
        breechBack: Float,
    ) {
        // Right-side ejection port perpendicular to barrel (+90 deg clockwise in screen space).
        val perpX = -dirY
        val perpY = dirX
        val spawnX = muzzleX - dirX * breechBack + perpX * (3.2f * caliber)
        val spawnY = muzzleY - dirY * breechBack + perpY * (3.2f * caliber)
        val sideSpeed = (56f + nextFloat() * 44f) * (0.85f + caliber * 0.18f)
        val axialJitter = -10f + randSigned() * 20f
        val sizeW = (6.4f * caliber).coerceIn(4.6f, 9.6f)
        val sizeH = sizeW * 0.82f

        spawn(
            sprite = SPRITE_SHELL_CASING,
            layer = LAYER_MID,
            x = spawnX,
            y = spawnY,
            z = (muzzleZ + 3f).coerceAtLeast(3f),
            vx = perpX * sideSpeed + dirX * axialJitter,
            vy = perpY * sideSpeed + dirY * axialJitter,
            vz = (56f + nextFloat() * 34f) * (0.90f + caliber * 0.12f),
            life = 2.0f + nextFloat() * 0.85f,
            wStart = sizeW,
            wEnd = sizeW,
            hStart = sizeH,
            hEnd = sizeH,
            drag = 0.80f,
            gravity = 245f,
            rotDeg = dirRad * RAD_TO_DEG + randSigned() * 25f,
            rotSpeed = (if (nextFloat() < 0.5f) 1f else -1f) * (310f + nextFloat() * 240f),
            untinted = true,
            alpha = 0.96f,
        )
    }

    private fun registerHotBarrel(
        unitId: Long,
        unitRadius: Float,
        turretIdx: Int,
        mx: Float,
        my: Float,
        mz: Float,
        angleRad: Float,
        durationSec: Float,
        heatAdd: Float,
        heavy: Boolean,
    ) {
        val estLen = (unitRadius * (if (heavy) 0.72f else 0.56f)).coerceIn(8.5f, 22f)
        for (i in 0 until activeHotBarrelCount) {
            if (hbUnitId[i] == unitId && hbTurret[i] == turretIdx) {
                hbTimeLeft[i] = maxOf(hbTimeLeft[i], durationSec)
                hbMaxTime[i] = maxOf(hbMaxTime[i], durationSec)
                hbHeat[i] = (hbHeat[i] + heatAdd).coerceAtMost(1.0f)
                hbBarrelLen[i] = maxOf(hbBarrelLen[i], estLen)
                hbHeavy[i] = hbHeavy[i] || heavy
                hbLastX[i] = mx; hbLastY[i] = my; hbLastZ[i] = mz; hbLastAngleRad[i] = angleRad; hbHasPose[i] = true
                return
            }
        }
        val idx = if (activeHotBarrelCount < MAX_HOT_BARRELS) {
            activeHotBarrelCount++
        } else {
            var lowest = 0
            var minLeft = Float.MAX_VALUE
            for (k in 0 until MAX_HOT_BARRELS) {
                if (hbTimeLeft[k] < minLeft) { minLeft = hbTimeLeft[k]; lowest = k }
            }
            lowest
        }
        hbUnitId[idx] = unitId
        hbTurret[idx] = turretIdx
        hbTimeLeft[idx] = durationSec
        hbMaxTime[idx] = durationSec
        hbEmitAccum[idx] = 0.06f
        hbHeat[idx] = heatAdd.coerceIn(0.18f, 1.0f)
        hbBarrelLen[idx] = estLen
        hbHeavy[idx] = heavy
        hbLastX[idx] = mx; hbLastY[idx] = my; hbLastZ[idx] = mz; hbLastAngleRad[idx] = angleRad; hbHasPose[idx] = true
    }

    private fun updateHotBarrelPosesOnly(feed: VfxFrameFeed) {
        val poseCount = feed.barrelPoseCount
        for (p in 0 until poseCount) {
            val uid = feed.bpUnitId[p]
            val tIdx = feed.bpTurretIdx[p]
            for (i in 0 until activeHotBarrelCount) {
                if (hbUnitId[i] == uid && hbTurret[i] == tIdx) {
                    hbLastX[i] = feed.bpX[p]
                    hbLastY[i] = feed.bpY[p]
                    hbLastZ[i] = feed.bpZ[p]
                    hbLastAngleRad[i] = feed.bpAngleRad[p]
                    hbHasPose[i] = true
                    break
                }
            }
        }
    }

    /** Worker-side stepping for lingering cooling smoke wisps & heat decay on recently-fired gun barrels. */
    private fun stepHotBarrelsWorker(feed: VfxFrameFeed, dt: Float) {
        updateHotBarrelPosesOnly(feed)
        val margin = 80f
        val viewLeft = feed.viewLeft
        val viewTop = feed.viewTop
        val viewRight = feed.viewRight
        val viewBottom = feed.viewBottom
        var i = 0
        while (i < activeHotBarrelCount) {
            val nextLeft = hbTimeLeft[i] - dt
            if (nextLeft <= 0f) {
                val last = activeHotBarrelCount - 1
                if (i != last) {
                    hbUnitId[i] = hbUnitId[last]; hbTurret[i] = hbTurret[last]
                    hbTimeLeft[i] = hbTimeLeft[last]; hbMaxTime[i] = hbMaxTime[last]
                    hbEmitAccum[i] = hbEmitAccum[last]; hbHeat[i] = hbHeat[last]
                    hbBarrelLen[i] = hbBarrelLen[last]; hbHeavy[i] = hbHeavy[last]
                    hbLastX[i] = hbLastX[last]; hbLastY[i] = hbLastY[last]
                    hbLastZ[i] = hbLastZ[last]; hbLastAngleRad[i] = hbLastAngleRad[last]
                    hbHasPose[i] = hbHasPose[last]
                }
                hbUnitId[last] = Long.MIN_VALUE
                hbHasPose[last] = false
                activeHotBarrelCount = last
                continue
            }
            hbTimeLeft[i] = nextLeft
            hbHeat[i] = (hbHeat[i] - dt * (if (hbHeavy[i]) 0.38f else 0.42f)).coerceAtLeast(0f)

            val interval = if (hbHeavy[i]) 0.13f else 0.17f
            hbEmitAccum[i] += dt
            if (hbEmitAccum[i] >= interval && hbHasPose[i]) {
                hbEmitAccum[i] -= interval
                val mx = hbLastX[i]
                val my = hbLastY[i]
                val mz = hbLastZ[i]
                if (mx >= viewLeft - margin && mx <= viewRight + margin &&
                    my - mz >= viewTop - margin && my - mz <= viewBottom + margin
                ) {
                    val coolRatio = (nextLeft / hbMaxTime[i].coerceAtLeast(0.1f)).coerceIn(0f, 1f)
                    val ang = hbLastAngleRad[i]
                    val heavy = hbHeavy[i]
                    val driftSpd = (if (heavy) 10f else 7f) + nextFloat() * 7f
                    val s0 = if (heavy) (3.6f + nextFloat() * 1.4f) else (2.6f + nextFloat() * 1.0f)
                    spawn(
                        sprite = SPRITE_SMOKE_B,
                        layer = LAYER_BACK,
                        ease = EASE_EASE_OUT,
                        x = mx + randSigned() * 1.0f,
                        y = my + randSigned() * 1.0f,
                        z = mz + 1f,
                        vx = cos(ang) * driftSpd + randSigned() * 4f,
                        vy = sin(ang) * driftSpd + randSigned() * 4f,
                        vz = (if (heavy) 14f else 11f) + nextFloat() * 8f,
                        life = (if (heavy) 0.78f else 0.58f) + nextFloat() * 0.26f,
                        wStart = s0, wEnd = s0 * 2.8f, hStart = s0, hEnd = s0 * 2.8f,
                        drag = 2.0f, gravity = -4f,
                        rotDeg = nextFloat() * 360f, rotSpeed = randSigned() * 32f,
                        r0 = 0.62f, g0 = 0.60f, b0 = 0.57f,
                        r1 = 0.44f, g1 = 0.44f, b1 = 0.44f,
                        alpha = (if (heavy) 0.26f else 0.18f) * (0.35f + coolRatio * 0.65f),
                    )
                }
            }
            i++
        }
    }

    private fun computeHeavyCaliberScale(proj: Projectile, source: OrderableUnit?, turretIdx: Int): Float {
        if (proj.nukeWeapon) return 1.65f
        val areaR = proj.areaRadius
        val dmg = if (source != null && turretIdx in 0 until source.turretCount) source.getTurretDamage(turretIdx) else 0f
        val raw = when {
            proj.largeHitEffect || areaR >= 65f || dmg >= 180f -> 1.35f
            areaR >= 40f || dmg >= 100f || proj.ballistic -> 1.10f
            else -> 0.88f
        }
        return raw.coerceIn(0.80f, 1.65f)
    }

    /**
     * Heavy Cannon / Artillery / Battleship / Mammoth Main Gun ONLY:
     * Grounded CoH-style scale (~24-42px): crisp directional muzzle-brake fire, compact forward-arc
     * powder spray, ultra-subtle elliptical concussion shimmer, fine high-drag sparks, and airy gunsmoke.
     */
    private fun emitHeavyCannonImpulse(
        overWater: Boolean,
        x: Float,
        y: Float,
        z: Float,
        dirRad: Float,
        dirX: Float,
        dirY: Float,
        spriteAngleDeg: Float,
        caliber: Float,
        hdFiring: Boolean,
    ) {
        val c = caliber.coerceIn(0.75f, 1.45f)

        // 1. Tight directional muzzle-brake flash right at barrel mouth (native HD flame.png carries this when active).
        if (!hdFiring) {
            val coreSize = 15f * c
            spawn(
                sprite = SPRITE_MUZZLE_CORE,
                layer = LAYER_FRONT,
                ease = EASE_SNAP_OUT,
                x = x,
                y = y,
                z = z,
                life = 0.095f,
                wStart = coreSize * 0.40f,
                wEnd = coreSize,
                hStart = coreSize * 0.45f,
                hEnd = coreSize * 1.15f,
                anchorYRatio = 0.82f,
                dirRad = dirRad,
                rotDeg = spriteAngleDeg,
                untinted = true,
                alpha = 0.84f,
            )
        }

        // 2. Compact forward-arc propellant blast (fiery orange-amber -> dark smoky outer tips).
        val fanSize = 28f * c
        spawn(
            sprite = SPRITE_MUZZLE_FAN,
            layer = LAYER_MID,
            ease = EASE_SNAP_OUT,
            x = x,
            y = y,
            z = z,
            life = 0.14f + c * 0.03f,
            wStart = fanSize * 0.20f,
            wEnd = fanSize,
            hStart = fanSize * 0.20f,
            hEnd = fanSize * 1.02f,
            anchorYRatio = 0.89f,
            dirRad = dirRad,
            rotDeg = spriteAngleDeg + randSigned() * 2.5f,
            untinted = true,
            alpha = if (hdFiring) 0.54f else 0.72f,
        )

        // 3. Fine forward-arc micro-spark & dark powder spray.
        spawn(
            sprite = SPRITE_IMPULSE_ARC,
            layer = LAYER_FRONT,
            ease = EASE_SNAP_OUT,
            x = x + dirX * 1.5f,
            y = y + dirY * 1.5f,
            z = z,
            life = 0.17f + c * 0.035f,
            wStart = fanSize * 0.22f,
            wEnd = fanSize * 1.10f,
            hStart = fanSize * 0.22f,
            hEnd = fanSize * 1.08f,
            anchorYRatio = 0.89f,
            dirRad = dirRad,
            rotDeg = spriteAngleDeg + randSigned() * 3.5f,
            untinted = true,
            alpha = 0.70f,
        )

        // 4. Ultra-subtle elliptical air-pressure shimmer perpendicular to barrel (felt, not intrusive).
        val ellipW = 26f * c
        val ellipH = ellipW * 0.40f
        spawn(
            sprite = SPRITE_ELLIPTICAL_SHOCK,
            layer = LAYER_BACK,
            ease = EASE_SNAP_OUT,
            x = x + dirX * (4f * c),
            y = y + dirY * (4f * c),
            z = z,
            vx = dirX * (12f * c),
            vy = dirY * (12f * c),
            drag = 4.6f,
            life = 0.22f + c * 0.04f,
            wStart = ellipW * 0.15f,
            wEnd = ellipW,
            hStart = ellipH * 0.15f,
            hEnd = ellipH,
            rotDeg = spriteAngleDeg,
            untinted = true,
            alpha = 0.28f,
        )

        // 5. Fine razor-sharp cooling ember sparks bursting into a tight forward arc with heavy air drag.
        val streakCount = (4 + (c * 1.8f).toInt()).coerceIn(4, 6)
        val halfArc = 0.50f
        repeat(streakCount) { idx ->
            val norm = (idx.toFloat() / (streakCount - 1) - 0.5f) * 2f
            val spread = (norm * 0.84f + randSigned() * 0.14f) * halfArc
            val a = dirRad + spread
            val spd = (155f + nextFloat() * 125f) * sqrt(c) * (1f - abs(spread) * 0.25f)
            val isFleck = idx % 3 == 2
            spawn(
                sprite = if (isFleck) SPRITE_SPARK_FLECK else SPRITE_LONG_STREAK,
                layer = LAYER_FRONT,
                x = x + dirX * 1.5f,
                y = y + dirY * 1.5f,
                z = z + 1f,
                vx = cos(a) * spd,
                vy = sin(a) * spd,
                vz = 10f + nextFloat() * 18f,
                life = (if (isFleck) 0.24f else 0.17f) + nextFloat() * 0.11f,
                wStart = if (isFleck) (2.6f * c) else (2.0f * c),
                wEnd = 0.8f,
                hStart = if (isFleck) (2.6f * c) else (9.5f * c),
                hEnd = if (isFleck) 0.8f else 2.8f,
                drag = if (isFleck) 6.4f else 9.2f,
                gravity = if (isFleck) 74f else 26f,
                rotDeg = nextFloat() * 360f,
                rotSpeed = if (isFleck) randSigned() * 200f else 0f,
                alignVel = !isFleck,
                r0 = 1.0f, g0 = 0.82f, b0 = 0.34f,
                r1 = 0.78f, g1 = 0.20f, b1 = 0.04f,
                alpha = 0.84f,
            )
        }

        // 6. Airy translucent gunsmoke wisps drifting forward cleanly without hiding the turret.
        val smokeCount = if (c >= 1.20f) 3 else 2
        repeat(smokeCount) { idx ->
            val a = dirRad + randSigned() * 0.38f
            val spd = (18f + nextFloat() * 28f) * c
            val s0 = (6.5f + nextFloat() * 3.0f) * c
            val tone = 0.44f + nextFloat() * 0.14f
            spawn(
                sprite = if (idx % 2 == 0) SPRITE_SMOKE_A else SPRITE_SMOKE_B,
                layer = LAYER_BACK,
                ease = EASE_EASE_OUT,
                x = x + dirX * (4f + idx * 2.5f) + randSigned() * 1.5f,
                y = y + dirY * (4f + idx * 2.5f) + randSigned() * 1.5f,
                z = z + 2f,
                vx = cos(a) * spd,
                vy = sin(a) * spd,
                vz = 6f + nextFloat() * 8f,
                life = 0.85f + nextFloat() * 0.48f,
                wStart = s0,
                wEnd = s0 * 2.3f,
                hStart = s0,
                hEnd = s0 * 2.3f,
                drag = 2.5f,
                gravity = -2.5f,
                rotDeg = nextFloat() * 360f,
                rotSpeed = randSigned() * 28f,
                r0 = tone * 1.04f, g0 = tone * 0.98f, b0 = tone * 0.92f,
                r1 = tone * 0.70f, g1 = tone * 0.68f, b1 = tone * 0.66f,
                alpha = 0.28f,
            )
        }

        // 7. Naval capital ship muzzle water-pressure blast ring (#5) + subtle lateral recoil dust near ground.
        if (overWater && z < 12f) {
            val ringW = (30f + c * 18f).coerceIn(32f, 64f)
            spawnGroundDecal(
                kind = DECAL_WATER_RING,
                x = x + dirX * 10f,
                y = y + dirY * 10f,
                life = 0.72f + c * 0.14f,
                wStart = ringW * 0.24f,
                wEnd = ringW,
                hStart = ringW * 0.14f,
                hEnd = ringW * 0.58f,
                rotDeg = randSigned() * 6f,
                alpha = 0.48f,
            )
        }
        if (c >= 1.22f && z < 8f) {
            repeat(2) { sideIdx ->
                val sideRad = dirRad + (if (sideIdx == 0) 1f else -1f) * (1.05f + nextFloat() * 0.32f)
                val spd = 18f + nextFloat() * 20f
                spawn(
                    sprite = if (overWater) SPRITE_WATER_SPLASH else SPRITE_DUST,
                    layer = LAYER_BACK,
                    ease = EASE_EASE_OUT,
                    x = x + dirX * 4f,
                    y = y + dirY * 4f,
                    z = 1f,
                    vx = cos(sideRad) * spd,
                    vy = sin(sideRad) * spd,
                    vz = 10f + nextFloat() * 10f,
                    life = 0.55f + nextFloat() * 0.24f,
                    wStart = 8f * c,
                    wEnd = 17f * c,
                    hStart = 8f * c,
                    hEnd = 17f * c,
                    drag = 2.8f,
                    gravity = 32f,
                    rotDeg = nextFloat() * 360f,
                    rotSpeed = randSigned() * 36f,
                    untinted = overWater,
                    r0 = 0.42f, g0 = 0.33f, b0 = 0.25f,
                    r1 = 0.32f, g1 = 0.26f, b1 = 0.21f,
                    alpha = 0.32f,
                )
            }
        }
    }

    /** Medium tank / cruiser / T1-T2 turret cannon: crisp, restrained, unit-scale muzzle flash & smoke. */
    private fun emitMediumCannonShot(
        overWater: Boolean,
        x: Float, y: Float, z: Float,
        dirRad: Float, dirX: Float, dirY: Float, spriteAngleDeg: Float,
        hdFiring: Boolean,
    ) {
        if (overWater && z < 10f) {
            spawnGroundDecal(
                kind = DECAL_WATER_RING,
                x = x + dirX * 8f,
                y = y + dirY * 8f,
                life = 0.55f,
                wStart = 9f,
                wEnd = 30f,
                hStart = 5.5f,
                hEnd = 18f,
                rotDeg = randSigned() * 6f,
                alpha = 0.36f,
            )
        }
        if (!hdFiring) {
            spawn(
                sprite = SPRITE_MUZZLE_CORE,
                layer = LAYER_FRONT,
                ease = EASE_SNAP_OUT,
                x = x,
                y = y,
                z = z,
                life = 0.085f,
                wStart = 5.5f,
                wEnd = 12.5f,
                hStart = 6.5f,
                hEnd = 14.5f,
                anchorYRatio = 0.82f,
                dirRad = dirRad,
                rotDeg = spriteAngleDeg,
                untinted = true,
                alpha = 0.76f,
            )
        }
        repeat(3) { idx ->
            val spread = ((idx - 1) * 0.34f + randSigned() * 0.12f)
            val a = dirRad + spread
            val spd = 125f + nextFloat() * 85f
            spawn(
                sprite = SPRITE_LONG_STREAK,
                layer = LAYER_FRONT,
                x = x + dirX * 1.5f,
                y = y + dirY * 1.5f,
                z = z + 1f,
                vx = cos(a) * spd,
                vy = sin(a) * spd,
                vz = 6f + nextFloat() * 12f,
                life = 0.14f + nextFloat() * 0.08f,
                wStart = 1.8f,
                wEnd = 0.7f,
                hStart = 7.5f,
                hEnd = 2.4f,
                drag = 9.0f,
                gravity = 22f,
                alignVel = true,
                r0 = 1.0f, g0 = 0.80f, b0 = 0.28f,
                r1 = 0.82f, g1 = 0.22f, b1 = 0.04f,
                alpha = 0.76f,
            )
        }
        val a = dirRad + randSigned() * 0.30f
        val spd = 14f + nextFloat() * 18f
        spawn(
            sprite = SPRITE_SMOKE_B,
            layer = LAYER_BACK,
            ease = EASE_EASE_OUT,
            x = x + dirX * 3f,
            y = y + dirY * 3f,
            z = z + 1f,
            vx = cos(a) * spd,
            vy = sin(a) * spd,
            vz = 5f + nextFloat() * 6f,
            life = 0.60f + nextFloat() * 0.28f,
            wStart = 5.5f,
            wEnd = 13.5f,
            hStart = 5.5f,
            hEnd = 13.5f,
            drag = 2.6f,
            gravity = -2.5f,
            rotDeg = nextFloat() * 360f,
            rotSpeed = randSigned() * 26f,
            r0 = 0.46f, g0 = 0.43f, b0 = 0.40f,
            r1 = 0.30f, g1 = 0.29f, b1 = 0.28f,
            alpha = 0.24f,
        )
    }

    /** Rapid-fire autocannons / Mech / AA / Infantry: tiny crisp warm muzzle flash, ZERO clutter. */
    private fun emitRapidAutocannonPop(
        x: Float, y: Float, z: Float,
        dirRad: Float, dirX: Float, dirY: Float, spriteAngleDeg: Float,
    ) {
        spawn(
            sprite = SPRITE_MUZZLE_CORE,
            layer = LAYER_FRONT,
            ease = EASE_SNAP_OUT,
            x = x,
            y = y,
            z = z,
            life = 0.06f,
            wStart = 4.0f,
            wEnd = 8.0f,
            hStart = 4.8f,
            hEnd = 9.5f,
            anchorYRatio = 0.82f,
            dirRad = dirRad,
            rotDeg = spriteAngleDeg,
            untinted = true,
            alpha = 0.56f,
        )
    }

    /** Missiles / Rockets / Torpedoes: light exhaust backblast wisp (NO cannon blast). */
    private fun emitMissileLaunchBackblast(
        x: Float, y: Float, z: Float,
        dirRad: Float, dirX: Float, dirY: Float,
        isTorpedo: Boolean,
    ) {
        val backRad = dirRad + PI.toFloat()
        val a = backRad + randSigned() * 0.35f
        val spd = 14f + nextFloat() * 18f
        spawn(
            sprite = SPRITE_SMOKE_B,
            layer = LAYER_BACK,
            ease = EASE_EASE_OUT,
            x = x - dirX * 2.5f,
            y = y - dirY * 2.5f,
            z = z + 1f,
            vx = cos(a) * spd,
            vy = sin(a) * spd,
            vz = 4f + nextFloat() * 5f,
            life = 0.55f + nextFloat() * 0.25f,
            wStart = 6.0f,
            wEnd = 14.5f,
            hStart = 6.0f,
            hEnd = 14.5f,
            drag = 2.5f,
            rotDeg = nextFloat() * 360f,
            rotSpeed = randSigned() * 28f,
            r0 = if (isTorpedo) 0.78f else 0.54f,
            g0 = if (isTorpedo) 0.90f else 0.50f,
            b0 = if (isTorpedo) 0.96f else 0.46f,
            r1 = if (isTorpedo) 0.65f else 0.34f,
            g1 = if (isTorpedo) 0.82f else 0.33f,
            b1 = if (isTorpedo) 0.92f else 0.32f,
            alpha = 0.28f,
        )
        if (!isTorpedo) {
            spawn(
                sprite = SPRITE_SOFT_GLOW,
                layer = LAYER_FRONT,
                x = x - dirX * 1.5f,
                y = y - dirY * 1.5f,
                z = z + 1f,
                life = 0.08f,
                wStart = 8.0f,
                wEnd = 3.5f,
                hStart = 8.0f,
                hEnd = 3.5f,
                r0 = 1.0f, g0 = 0.64f, b0 = 0.18f,
                r1 = 0.88f, g1 = 0.28f, b1 = 0.05f,
                alpha = 0.42f,
            )
        }
    }

    /**
     * Sci-fi emerald energy muzzle discharge for Hover Tank / Heavy Hover Tank:
     * crisp directional emerald energy flash, snappy energy pulse ring, optical condenser star,
     * forward-spraying emerald energy needles, and floating sci-fi mint-green energy flecks.
     */
    private fun emitHoverLaserMuzzleVfx(
        x: Float, y: Float, z: Float,
        dirRad: Float, dirX: Float, dirY: Float, spriteAngleDeg: Float,
        isHeavy: Boolean,
    ) {
        val sc = if (isHeavy) 1.25f else 1.0f

        // 1. Crisp directional forward emerald energy muzzle burst anchored at barrel tip.
        spawn(
            sprite = SPRITE_MUZZLE_CORE,
            layer = LAYER_FRONT,
            ease = EASE_SNAP_OUT,
            x = x,
            y = y,
            z = z + 1f,
            life = if (isHeavy) 0.11f else 0.09f,
            wStart = 4.5f * sc,
            wEnd = 11.0f * sc,
            hStart = 5.5f * sc,
            hEnd = 15.0f * sc,
            anchorYRatio = 0.82f,
            dirRad = dirRad,
            rotDeg = spriteAngleDeg,
            r0 = 0.38f, g0 = 1.00f, b0 = 0.64f,
            r1 = 0.08f, g1 = 0.78f, b1 = 0.34f,
            alpha = 0.88f,
        )

        // 2. Compact expanding sci-fi emerald electromagnetic pulse ring at barrel mouth.
        spawn(
            sprite = SPRITE_ENERGY_PLASMA_RING,
            layer = LAYER_BACK,
            ease = EASE_SNAP_OUT,
            x = x + dirX * 2.0f,
            y = y + dirY * 2.0f,
            z = z + 1f,
            vx = dirX * 16f,
            vy = dirY * 16f,
            drag = 5.5f,
            life = if (isHeavy) 0.16f else 0.135f,
            wStart = 4.0f * sc,
            wEnd = 15.5f * sc,
            hStart = 4.0f * sc,
            hEnd = 15.5f * sc,
            rotDeg = nextFloat() * 360f,
            r0 = 0.38f, g0 = 1.00f, b0 = 0.62f,
            r1 = 0.08f, g1 = 0.68f, b1 = 0.32f,
            alpha = 0.74f,
        )

        // 3. Sharp mint-white optical condenser star + subtle emerald emitter flash.
        spawn(
            sprite = SPRITE_OPTICAL_FLARE,
            layer = LAYER_FRONT,
            ease = EASE_SNAP_OUT,
            x = x + dirX * 1.5f,
            y = y + dirY * 1.5f,
            z = z + 1.5f,
            life = if (isHeavy) 0.13f else 0.105f,
            wStart = 7.0f * sc,
            wEnd = 14.0f * sc,
            hStart = 7.0f * sc,
            hEnd = 14.0f * sc,
            rotDeg = spriteAngleDeg,
            r0 = 0.68f, g0 = 1.00f, b0 = 0.82f,
            r1 = 0.16f, g1 = 0.86f, b1 = 0.44f,
            alpha = 0.90f,
        )
        spawn(
            sprite = SPRITE_SOFT_GLOW,
            layer = LAYER_MID,
            ease = EASE_SNAP_OUT,
            x = x + dirX * 1.5f,
            y = y + dirY * 1.5f,
            z = z + 1f,
            life = 0.12f,
            wStart = 8.5f * sc,
            wEnd = 16.5f * sc,
            hStart = 8.5f * sc,
            hEnd = 16.5f * sc,
            r0 = 0.16f, g0 = 1.00f, b0 = 0.48f,
            r1 = 0.06f, g1 = 0.56f, b1 = 0.24f,
            alpha = 0.42f,
        )

        // 4. Crisp forward cone of sci-fi emerald energy needles + glowing mint-emerald energy flecks.
        val streakCount = if (isHeavy) 5 else 4
        repeat(streakCount) { idx ->
            val norm = (idx.toFloat() / (streakCount - 1) - 0.5f) * 2f
            val spread = norm * 0.36f + randSigned() * 0.08f
            val a = dirRad + spread
            val spd = (92f + nextFloat() * 74f) * sc
            spawn(
                sprite = SPRITE_LONG_STREAK,
                layer = LAYER_FRONT,
                x = x + dirX * 2.0f,
                y = y + dirY * 2.0f,
                z = z + 1f,
                vx = cos(a) * spd,
                vy = sin(a) * spd,
                life = 0.13f + nextFloat() * 0.07f,
                wStart = 1.8f * sc,
                wEnd = 0.55f,
                hStart = 7.8f * sc,
                hEnd = 2.4f,
                drag = 6.8f,
                alignVel = true,
                r0 = 0.58f, g0 = 1.00f, b0 = 0.74f,
                r1 = 0.10f, g1 = 0.78f, b1 = 0.34f,
                alpha = 0.86f,
            )
        }
        val fleckCount = if (isHeavy) 4 else 3
        repeat(fleckCount) {
            val a = dirRad + randSigned() * 0.55f
            val spd = (42f + nextFloat() * 54f) * sc
            spawn(
                sprite = SPRITE_SPARK_FLECK,
                layer = LAYER_FRONT,
                x = x + dirX * 2.0f + randSigned() * 1.5f,
                y = y + dirY * 2.0f + randSigned() * 1.5f,
                z = z + 1f,
                vx = cos(a) * spd,
                vy = sin(a) * spd,
                vz = 6f + nextFloat() * 14f,
                life = 0.24f + nextFloat() * 0.16f,
                wStart = 2.5f * sc,
                wEnd = 0.7f,
                hStart = 2.5f * sc,
                hEnd = 0.7f,
                drag = 3.8f,
                gravity = 12f,
                rotDeg = nextFloat() * 360f,
                rotSpeed = randSigned() * 220f,
                r0 = 0.62f, g0 = 1.00f, b0 = 0.78f,
                r1 = 0.10f, g1 = 0.76f, b1 = 0.36f,
                alpha = 0.88f,
            )
        }
    }

    /** Lasers / Plasma / Hover-Lasers / Lightning: color-matched muzzle condenser flare + fine sparks (NO gunsmoke). */
    private fun emitEnergyWeaponDischarge(
        x: Float, y: Float, z: Float,
        dirRad: Float, dirX: Float, dirY: Float, spriteAngleDeg: Float,
        argb: Int, isLightning: Boolean, palette: Int,
    ) {
        when (palette) {
            WorldProjectileVfxRenderer.PALETTE_LASER_GREEN -> {
                tmpR = 0.24f; tmpG = 1.00f; tmpB = 0.52f
            }
            WorldProjectileVfxRenderer.PALETTE_PLASMA_BLUE, WorldProjectileVfxRenderer.PALETTE_BEAM_CYAN -> {
                tmpR = 0.28f; tmpG = 0.88f; tmpB = 1.00f
            }
            WorldProjectileVfxRenderer.PALETTE_LIGHTNING -> {
                tmpR = 0.44f; tmpG = 0.76f; tmpB = 1.00f
            }
            WorldProjectileVfxRenderer.PALETTE_LASER_RED -> {
                resolveRgbInto(argb, 1.00f, 0.22f, 0.18f)
            }
            else -> {
                if (isLightning) resolveRgbInto(argb, 0.34f, 0.82f, 1.0f)
                else resolveRgbInto(argb, 0.96f, 0.28f, 0.22f)
            }
        }
        val r = tmpR; val g = tmpG; val b = tmpB
        val flareScale = if (palette == WorldProjectileVfxRenderer.PALETTE_LASER_GREEN ||
            palette == WorldProjectileVfxRenderer.PALETTE_PLASMA_BLUE
        ) 1.15f else 1.0f
        spawn(
            sprite = SPRITE_OPTICAL_FLARE,
            layer = LAYER_FRONT,
            ease = EASE_SNAP_OUT,
            x = x + dirX * 1.5f,
            y = y + dirY * 1.5f,
            z = z + 1f,
            life = 0.11f,
            wStart = 6.5f * flareScale,
            wEnd = 14.5f * flareScale,
            hStart = 6.5f * flareScale,
            hEnd = 14.5f * flareScale,
            rotDeg = spriteAngleDeg,
            r0 = r, g0 = g, b0 = b,
            r1 = r * 0.55f, g1 = g * 0.55f, b1 = b * 0.55f,
            alpha = 0.72f,
        )
        if (palette == WorldProjectileVfxRenderer.PALETTE_LASER_GREEN ||
            palette == WorldProjectileVfxRenderer.PALETTE_PLASMA_BLUE
        ) {
            spawn(
                sprite = SPRITE_SOFT_GLOW,
                layer = LAYER_MID,
                ease = EASE_SNAP_OUT,
                x = x + dirX * 1.5f,
                y = y + dirY * 1.5f,
                z = z + 1f,
                life = 0.12f,
                wStart = 8.0f,
                wEnd = 16.0f,
                hStart = 8.0f,
                hEnd = 16.0f,
                r0 = r, g0 = g, b0 = b,
                r1 = r * 0.4f, g1 = g * 0.4f, b1 = b * 0.4f,
                alpha = 0.44f,
            )
        }
        repeat(2) { idx ->
            val spread = (if (idx == 0) -0.28f else 0.28f) + randSigned() * 0.12f
            val a = dirRad + spread
            val spd = 72f + nextFloat() * 58f
            spawn(
                sprite = SPRITE_LONG_STREAK,
                layer = LAYER_FRONT,
                x = x + dirX * 1.5f,
                y = y + dirY * 1.5f,
                z = z + 1f,
                vx = cos(a) * spd,
                vy = sin(a) * spd,
                life = 0.13f + nextFloat() * 0.06f,
                wStart = 2.0f,
                wEnd = 0.7f,
                hStart = 7.5f,
                hEnd = 2.5f,
                drag = 6.8f,
                alignVel = true,
                r0 = lerp(r, 1f, 0.22f), g0 = lerp(g, 1f, 0.22f), b0 = lerp(b, 1f, 0.22f),
                r1 = r * 0.50f, g1 = g * 0.50f, b1 = b * 0.50f,
                alpha = 0.68f,
            )
        }
    }

    // -------------------------------------------------------------------------
    // CoH-Grade Grounded Explosions (Proportionate, Gritty, Tactically Readable)
    // -------------------------------------------------------------------------

    private fun emitExplosionBurst(
        overWater: Boolean,
        x: Float,
        y: Float,
        z: Float,
        scale: Float,
        argb: Int,
        isShockwave: Boolean,
    ) {
        // Strictly bounded scale so standard tank/turret blasts stay proportionate (~26-44px),
        // and even large artillery/experimental blasts stay crisp without swallowing the screen.
        val s = scale.coerceIn(0.55f, 2.2f)

        val matchedPalette = resolveImpactPalette(x, y, argb)
        if (matchedPalette == WorldProjectileVfxRenderer.PALETTE_LIGHTNING) {
            markSuppressOrangeExplosionAt(x, y)
            emitLightningExplosionBurst(overWater, x, y, z, s, argb, isCompact = false)
            return
        }
        if (matchedPalette == WorldProjectileVfxRenderer.PALETTE_PLASMA_BLUE ||
            matchedPalette == WorldProjectileVfxRenderer.PALETTE_BEAM_CYAN ||
            matchedPalette == WorldProjectileVfxRenderer.PALETTE_LASER_GREEN ||
            matchedPalette == WorldProjectileVfxRenderer.PALETTE_LASER_RED
        ) {
            markSuppressOrangeExplosionAt(x, y)
            emitChromaticEnergyExplosion(overWater, x, y, z, s, matchedPalette, argb, isCompact = false, isShockwave = isShockwave)
            return
        }
        if (matchedPalette == WorldProjectileVfxRenderer.PALETTE_FLAME) {
            emitFlameImpactBurst(overWater, x, y, z, s)
            return
        }

        // 1. Weathered 3D parallax-shaded impact crater (heavy/experimental blasts) or compact scorch mark UNDER units (#2, #5).
        if (z < 6f && !hasNearbyGroundDecal(x, y, 22f)) {
            if (!overWater) {
                val isHeavyCrater = s >= 1.05f || isShockwave
                val craterSize = if (isHeavyCrater) (30f + s * 18f).coerceIn(34f, 72f) else (22f + s * 12f).coerceIn(24f, 48f)
                spawnGroundDecal(
                    kind = if (isHeavyCrater) DECAL_CRATER_3D else DECAL_SCORCH,
                    x = x,
                    y = y,
                    life = if (isHeavyCrater) (14.5f + nextFloat() * 4.5f) else (8.0f + nextFloat() * 3.5f),
                    wStart = craterSize * 0.92f,
                    wEnd = craterSize,
                    hStart = craterSize * 0.92f,
                    hEnd = craterSize,
                    rotDeg = nextFloat() * 360f,
                    alpha = if (isHeavyCrater) (0.58f + s * 0.08f).coerceAtMost(0.74f) else (0.36f + s * 0.06f).coerceAtMost(0.48f),
                )
            } else {
                val ringW = (30f + s * 22f).coerceIn(34f, 78f)
                spawnGroundDecal(
                    kind = DECAL_WATER_RING,
                    x = x,
                    y = y,
                    life = 0.85f + s * 0.18f,
                    wStart = ringW * 0.22f,
                    wEnd = ringW,
                    hStart = ringW * 0.12f,
                    hEnd = ringW * 0.54f,
                    rotDeg = randSigned() * 6f,
                    alpha = 0.44f,
                )
                // #5 Large naval destruction / heavy ordnance over water leaves iridescent oil slick + churning rising bubbles!
                if (s >= 1.05f || isShockwave) {
                    registerNavalSinkingZone(x, y, (18f + s * 11f).coerceIn(20f, 46f))
                }
            }
        }

        // 2. Brief, tight warm ignition glint (never washing out nearby units).
        val flashSize = (20f + s * 14f).coerceIn(22f, 52f)
        spawn(
            sprite = SPRITE_SOFT_GLOW,
            layer = LAYER_FRONT,
            ease = EASE_SNAP_OUT,
            x = x,
            y = y,
            z = z + 2f,
            life = 0.11f + s * 0.02f,
            wStart = flashSize * 0.45f,
            wEnd = flashSize,
            hStart = flashSize * 0.45f,
            hEnd = flashSize,
            r0 = 1.0f, g0 = 0.72f, b0 = 0.26f,
            r1 = 0.85f, g1 = 0.28f, b1 = 0.04f,
            alpha = 0.34f,
        )

        // 3. Subtle atmospheric shockwave shimmer ONLY for real shockwaves / heavy blasts.
        if (isShockwave || s >= 1.15f) {
            val shockSize = (28f + s * 26f).coerceIn(32f, 88f)
            spawn(
                sprite = SPRITE_CIRCULAR_SHOCK,
                layer = LAYER_BACK,
                ease = EASE_SNAP_OUT,
                x = x,
                y = y,
                z = z + 2f,
                life = if (isShockwave) (0.28f + s * 0.06f) else (0.22f + s * 0.04f),
                wStart = shockSize * 0.14f,
                wEnd = shockSize,
                hStart = shockSize * 0.14f,
                hEnd = shockSize,
                rotDeg = nextFloat() * 360f,
                untinted = true,
                alpha = if (isShockwave) 0.38f else 0.26f,
            )
        }

        // 4. Single compact, snappy 8-frame turbulent fire core enriching vanilla's explosion (NOT burying it!).
        val fbSize = (20f + s * 16f).coerceIn(24f, 56f)
        spawn(
            sprite = SPRITE_FIREBALL,
            layer = LAYER_MID,
            ease = EASE_EASE_OUT,
            x = x,
            y = y,
            z = z + 2f,
            vz = 5f + nextFloat() * 5f,
            life = 0.38f + s * 0.09f,
            wStart = fbSize * 0.78f,
            wEnd = fbSize * 1.10f,
            hStart = fbSize * 0.78f,
            hEnd = fbSize * 1.10f,
            drag = 1.6f,
            gravity = -3f,
            rotDeg = nextFloat() * 360f,
            rotSpeed = randSigned() * 18f,
            untinted = true,
            alpha = if (overWater) 0.62f else 0.78f,
        )

        // 5. Fine, crisp cooling sparks & bouncing pinpoint embers (CoH precision!).
        val streakCount = (3 + (s * 2.2f).toInt()).coerceIn(3, 7)
        repeat(streakCount) {
            val a = nextFloat() * TWO_PI
            val spd = (95f + nextFloat() * 135f) * (0.75f + s * 0.22f)
            spawn(
                sprite = SPRITE_LONG_STREAK,
                layer = LAYER_FRONT,
                x = x + cos(a) * 2f,
                y = y + sin(a) * 2f,
                z = z + 3f,
                vx = cos(a) * spd,
                vy = sin(a) * spd,
                vz = 32f + nextFloat() * 58f,
                life = 0.18f + nextFloat() * 0.16f,
                wStart = 1.9f + s * 0.5f,
                wEnd = 0.7f,
                hStart = 8.5f + s * 3.8f,
                hEnd = 2.6f,
                drag = 6.2f + nextFloat() * 1.8f,
                gravity = 115f,
                alignVel = true,
                r0 = 1.0f, g0 = 0.80f, b0 = 0.28f,
                r1 = 0.78f, g1 = 0.18f, b1 = 0.03f,
                alpha = 0.84f,
            )
        }

        val emberCount = (3 + (s * 1.8f).toInt()).coerceIn(3, 6)
        repeat(emberCount) {
            val a = nextFloat() * TWO_PI
            val spd = (38f + nextFloat() * 72f) * (0.75f + s * 0.22f)
            spawn(
                sprite = SPRITE_SPARK_FLECK,
                layer = LAYER_FRONT,
                x = x + randSigned() * 3f,
                y = y + randSigned() * 3f,
                z = z + 3f,
                vx = cos(a) * spd,
                vy = sin(a) * spd,
                vz = 52f + nextFloat() * 78f,
                life = 0.42f + nextFloat() * 0.36f,
                wStart = 2.4f + s * 0.6f,
                wEnd = 0.8f,
                hStart = 2.4f + s * 0.6f,
                hEnd = 0.8f,
                drag = 2.2f + nextFloat() * 1.0f,
                gravity = 180f,
                rotDeg = nextFloat() * 360f,
                rotSpeed = randSigned() * 260f,
                r0 = 1.0f, g0 = 0.76f, b0 = 0.22f,
                r1 = 0.64f, g1 = 0.12f, b1 = 0.02f,
                alpha = 0.84f,
            )
        }

        // 6. Authentic flying dark metal & glowing hot shrapnel splinters (3.6-6.4px, bounce with ground sparks!).
        val debrisCount = (4 + (s * 2.4f).toInt()).coerceIn(4, 9)
        repeat(debrisCount) { idx ->
            val a = nextFloat() * TWO_PI
            val spd = (42f + nextFloat() * 82f) * (0.75f + s * 0.24f)
            val shardSize = (3.5f + nextFloat() * 2.4f) * (0.82f + s * 0.16f)
            val kind = when (idx % 3) {
                0 -> SPRITE_DEBRIS_A
                1 -> SPRITE_DEBRIS_B
                else -> SPRITE_DEBRIS_C
            }
            spawn(
                sprite = kind,
                layer = LAYER_MID,
                x = x + randSigned() * 3f,
                y = y + randSigned() * 3f,
                z = z + 3f,
                vx = cos(a) * spd,
                vy = sin(a) * spd,
                vz = 66f + nextFloat() * 96f,
                life = 0.64f + nextFloat() * 0.46f,
                wStart = shardSize,
                wEnd = shardSize * 0.82f,
                hStart = shardSize,
                hEnd = shardSize * 0.82f,
                drag = 1.35f + nextFloat() * 0.45f,
                gravity = 215f,
                rotDeg = nextFloat() * 360f,
                rotSpeed = randSigned() * 420f,
                untinted = true,
                alpha = 0.92f,
            )
        }

        // 7. CoH signature: gritty kicked-up earth/dust plumes & airy smoke (land) OR crisp water plumes (water).
        if (overWater) {
            val splashCount = (3 + (s * 2.0f).toInt()).coerceIn(3, 6)
            repeat(splashCount) {
                val a = nextFloat() * TWO_PI
                val spd = (16f + nextFloat() * 44f) * (0.75f + s * 0.22f)
                val sz = (10f + nextFloat() * 7f) * (0.78f + s * 0.22f)
                spawn(
                    sprite = SPRITE_WATER_SPLASH,
                    layer = LAYER_MID,
                    ease = EASE_EASE_OUT,
                    x = x + cos(a) * (3f + nextFloat() * 5f),
                    y = y + sin(a) * (3f + nextFloat() * 5f),
                    z = 2f,
                    vx = cos(a) * spd,
                    vy = sin(a) * spd,
                    vz = 64f + nextFloat() * 82f,
                    life = 0.48f + nextFloat() * 0.30f,
                    wStart = sz * 0.78f,
                    wEnd = sz * 1.35f,
                    hStart = sz * 0.88f,
                    hEnd = sz * 1.45f,
                    drag = 2.0f,
                    gravity = 205f,
                    rotDeg = randSigned() * 20f,
                    rotSpeed = randSigned() * 30f,
                    untinted = true,
                    alpha = 0.72f,
                )
            }
            repeat(2) { idx ->
                val a = nextFloat() * TWO_PI
                val spd = 10f + nextFloat() * 16f
                val s0 = (11f + nextFloat() * 5f) * s.coerceAtMost(1.6f)
                spawn(
                    sprite = if (idx == 0) SPRITE_SMOKE_A else SPRITE_SMOKE_B,
                    layer = LAYER_BACK,
                    ease = EASE_EASE_OUT,
                    x = x + cos(a) * 4f,
                    y = y + sin(a) * 4f,
                    z = z + 3f,
                    vx = cos(a) * spd,
                    vy = sin(a) * spd,
                    vz = 10f + nextFloat() * 12f,
                    life = 0.90f + nextFloat() * 0.45f,
                    wStart = s0,
                    wEnd = s0 * 2.1f,
                    hStart = s0,
                    hEnd = s0 * 2.1f,
                    drag = 1.7f,
                    gravity = -4f,
                    rotDeg = nextFloat() * 360f,
                    rotSpeed = randSigned() * 20f,
                    r0 = 0.84f, g0 = 0.91f, b0 = 0.96f,
                    r1 = 0.70f, g1 = 0.78f, b1 = 0.86f,
                    alpha = 0.26f,
                )
            }
        } else {
            // Land: rich two-stage battle smoke (charcoal base + drifting lofted gray plume) + gritty flying dirt clumps!
            val smokeCount = (3 + (s * 1.6f).toInt()).coerceIn(3, 6)
            repeat(smokeCount) { idx ->
                val a = nextFloat() * TWO_PI
                val spd = 10f + nextFloat() * 22f
                val s0 = (11.5f + nextFloat() * 6.0f) * s.coerceAtMost(1.70f)
                val dark = idx % 2 == 0
                spawn(
                    sprite = if (dark) SPRITE_SMOKE_A else SPRITE_SMOKE_B,
                    layer = LAYER_BACK,
                    ease = EASE_EASE_OUT,
                    x = x + cos(a) * 4.5f,
                    y = y + sin(a) * 4.5f,
                    z = z + 3f,
                    vx = cos(a) * spd + 3f,
                    vy = sin(a) * spd - 2f,
                    vz = (if (dark) 12f else 18f) + nextFloat() * 14f,
                    life = (if (dark) 1.25f else 1.50f) + nextFloat() * 0.70f,
                    wStart = s0,
                    wEnd = s0 * 2.35f,
                    hStart = s0,
                    hEnd = s0 * 2.35f,
                    drag = 1.45f,
                    gravity = -4.5f,
                    rotDeg = nextFloat() * 360f,
                    rotSpeed = randSigned() * 22f,
                    r0 = if (dark) 0.26f else 0.40f,
                    g0 = if (dark) 0.23f else 0.35f,
                    b0 = if (dark) 0.21f else 0.31f,
                    r1 = 0.21f, g1 = 0.20f, b1 = 0.19f,
                    alpha = if (dark) 0.38f else 0.30f,
                )
            }
            val dustCount = (2 + (s * 1.4f).toInt()).coerceIn(2, 4)
            repeat(dustCount) {
                val a = nextFloat() * TWO_PI
                val spd = (20f + nextFloat() * 42f) * (0.75f + s * 0.22f)
                val s0 = (8.5f + nextFloat() * 4.5f) * s.coerceAtMost(1.6f)
                spawn(
                    sprite = SPRITE_DUST,
                    layer = LAYER_BACK,
                    ease = EASE_EASE_OUT,
                    x = x + randSigned() * 4f,
                    y = y + randSigned() * 4f,
                    z = z + 2f,
                    vx = cos(a) * spd,
                    vy = sin(a) * spd,
                    vz = 38f + nextFloat() * 48f,
                    life = 0.65f + nextFloat() * 0.38f,
                    wStart = s0,
                    wEnd = s0 * 1.80f,
                    hStart = s0,
                    hEnd = s0 * 1.80f,
                    drag = 2.1f,
                    gravity = 115f,
                    rotDeg = nextFloat() * 360f,
                    rotSpeed = randSigned() * 65f,
                    r0 = 0.44f, g0 = 0.34f, b0 = 0.26f,
                    r1 = 0.32f, g1 = 0.26f, b1 = 0.21f,
                    alpha = 0.44f,
                )
            }
        }
    }

    /** Small shell hit (`explode_bits`): routes plasma/laser/flame to matched bursts, or gritty CoH HE ricochet. */
    private fun emitCompactImpactBurst(overWater: Boolean, x: Float, y: Float, z: Float, scale: Float, argb: Int) {
        val s = scale.coerceIn(0.45f, 1.15f)
        val matchedPalette = resolveImpactPalette(x, y, argb)
        if (matchedPalette == WorldProjectileVfxRenderer.PALETTE_LIGHTNING) {
            markSuppressOrangeExplosionAt(x, y)
            emitLightningExplosionBurst(overWater, x, y, z, s, argb, isCompact = true)
            return
        }
        if (matchedPalette == WorldProjectileVfxRenderer.PALETTE_PLASMA_BLUE ||
            matchedPalette == WorldProjectileVfxRenderer.PALETTE_BEAM_CYAN ||
            matchedPalette == WorldProjectileVfxRenderer.PALETTE_LASER_GREEN ||
            matchedPalette == WorldProjectileVfxRenderer.PALETTE_LASER_RED
        ) {
            markSuppressOrangeExplosionAt(x, y)
            emitChromaticEnergyExplosion(overWater, x, y, z, s, matchedPalette, argb, isCompact = true, isShockwave = false)
            return
        }
        if (matchedPalette == WorldProjectileVfxRenderer.PALETTE_FLAME) {
            emitFlameImpactBurst(overWater, x, y, z, s * 0.78f)
            return
        }
        repeat(2) {
            val a = nextFloat() * TWO_PI
            val spd = 70f + nextFloat() * 88f
            spawn(
                sprite = SPRITE_LONG_STREAK,
                layer = LAYER_FRONT,
                x = x,
                y = y,
                z = z + 2f,
                vx = cos(a) * spd,
                vy = sin(a) * spd,
                vz = 22f + nextFloat() * 36f,
                life = 0.14f + nextFloat() * 0.08f,
                wStart = 1.6f,
                wEnd = 0.6f,
                hStart = 6.5f * s,
                hEnd = 2.2f,
                drag = 6.8f,
                gravity = 95f,
                alignVel = true,
                r0 = 1.0f, g0 = 0.78f, b0 = 0.26f,
                r1 = 0.80f, g1 = 0.18f, b1 = 0.04f,
                alpha = 0.78f,
            )
        }
        // 2 crisp tiny armor-ricochet spark flecks (mod `方粒` detail) + 1 small metallic chip.
        repeat(2) {
            val fa = nextFloat() * TWO_PI
            val fspd = 36f + nextFloat() * 58f
            spawn(
                sprite = SPRITE_SPARK_FLECK,
                layer = LAYER_FRONT,
                x = x,
                y = y,
                z = z + 2f,
                vx = cos(fa) * fspd,
                vy = sin(fa) * fspd,
                vz = 38f + nextFloat() * 44f,
                life = 0.28f + nextFloat() * 0.18f,
                wStart = 2.2f,
                wEnd = 0.7f,
                hStart = 2.2f,
                hEnd = 0.7f,
                drag = 2.4f,
                gravity = 175f,
                rotDeg = nextFloat() * 360f,
                rotSpeed = randSigned() * 260f,
                r0 = 1.0f, g0 = 0.84f, b0 = 0.30f,
                r1 = 0.76f, g1 = 0.18f, b1 = 0.03f,
                alpha = 0.82f,
            )
        }
        val da = nextFloat() * TWO_PI
        val dspd = 30f + nextFloat() * 48f
        spawn(
            sprite = SPRITE_DEBRIS_A,
            layer = LAYER_MID,
            x = x,
            y = y,
            z = z + 2f,
            vx = cos(da) * dspd,
            vy = sin(da) * dspd,
            vz = 42f + nextFloat() * 48f,
            life = 0.44f,
            wStart = 3.2f,
            wEnd = 2.4f,
            hStart = 3.2f,
            hEnd = 2.4f,
            drag = 1.6f,
            gravity = 195f,
            rotDeg = nextFloat() * 360f,
            rotSpeed = randSigned() * 340f,
            untinted = true,
            alpha = 0.84f,
        )
        if (overWater) {
            spawn(
                sprite = SPRITE_WATER_SPLASH,
                layer = LAYER_MID,
                ease = EASE_EASE_OUT,
                x = x,
                y = y,
                z = 1f,
                vz = 46f + nextFloat() * 32f,
                life = 0.40f,
                wStart = 8f * s,
                wEnd = 15f * s,
                hStart = 10f * s,
                hEnd = 18f * s,
                gravity = 175f,
                untinted = true,
                alpha = 0.66f,
            )
        } else {
            spawn(
                sprite = SPRITE_DUST,
                layer = LAYER_BACK,
                ease = EASE_EASE_OUT,
                x = x,
                y = y,
                z = z + 1f,
                vz = 26f + nextFloat() * 24f,
                life = 0.48f,
                wStart = 7.5f * s,
                wEnd = 15f * s,
                hStart = 7.5f * s,
                hEnd = 15f * s,
                drag = 2.2f,
                gravity = 95f,
                rotDeg = nextFloat() * 360f,
                rotSpeed = randSigned() * 55f,
                r0 = 0.44f, g0 = 0.34f, b0 = 0.26f,
                r1 = 0.30f, g1 = 0.25f, b1 = 0.20f,
                alpha = 0.38f,
            )
        }
    }

    private fun emitEnergyImpactBurst(x: Float, y: Float, z: Float, scale: Float, argb: Int) {
        resolveRgbInto(argb, 0.36f, 0.84f, 1.0f)
        val r = tmpR; val g = tmpG; val b = tmpB
        val s = scale.coerceIn(0.55f, 1.4f)
        spawn(
            sprite = SPRITE_OPTICAL_FLARE,
            layer = LAYER_FRONT,
            ease = EASE_SNAP_OUT,
            x = x,
            y = y,
            z = z + 2f,
            life = 0.13f,
            wStart = 7f * s,
            wEnd = 16f * s,
            hStart = 7f * s,
            hEnd = 16f * s,
            rotDeg = nextFloat() * 90f,
            r0 = r, g0 = g, b0 = b,
            r1 = r * 0.5f, g1 = g * 0.5f, b1 = b * 0.5f,
            alpha = 0.64f,
        )
        repeat(3) {
            val a = nextFloat() * TWO_PI
            val spd = 62f + nextFloat() * 78f
            spawn(
                sprite = SPRITE_LONG_STREAK,
                layer = LAYER_FRONT,
                x = x,
                y = y,
                z = z + 2f,
                vx = cos(a) * spd,
                vy = sin(a) * spd,
                vz = 14f + nextFloat() * 24f,
                life = 0.15f + nextFloat() * 0.08f,
                wStart = 2.0f,
                wEnd = 0.7f,
                hStart = 7.5f * s,
                hEnd = 2.4f,
                drag = 6.2f,
                gravity = 55f,
                alignVel = true,
                r0 = lerp(r, 1f, 0.20f), g0 = lerp(g, 1f, 0.20f), b0 = lerp(b, 1f, 0.20f),
                r1 = r * 0.45f, g1 = g * 0.45f, b1 = b * 0.45f,
                alpha = 0.72f,
            )
        }
    }

    /**
     * High-resolution procedural electric-arc lightning detonation for Mammoth Tank, Tesla Mech,
     * Lightning Turrets (T1/T2), Modular Spider Lightning, and Amphibious Jet.
     *
     * Completely replaces vanilla's low-res pixel-art `SHARED:lightning_shock.png` strip with:
     * 1. Blazing white-cyan dielectric breakdown core flash
     * 2. Multi-phase counter-rotated 128x128 anti-aliased branching Tesla starbursts (re-arc flicker)
     * 3. Crackling high-voltage electromagnetic corona shock ring
     * 4. Hull-grounding forked whip-arc tendrils snapping radially off the target
     * 5. High-velocity ionized spark needles, sizzling bouncing spark flecks, ozone vapor, & burn decal
     */
    private fun emitLightningExplosionBurst(
        overWater: Boolean,
        x: Float,
        y: Float,
        z: Float,
        scale: Float,
        argb: Int,
        isCompact: Boolean,
    ) {
        val s = (if (isCompact) scale * 0.78f else scale).coerceIn(0.65f, 1.90f)
        // Default signature high-voltage white-cyan -> sapphire-electric-blue; honors custom tinted mods.
        val rCore: Float; val gCore: Float; val bCore: Float
        val rOuter: Float; val gOuter: Float; val bOuter: Float
        if (argb != -1 && argb != 0) {
            resolveRgbInto(argb, 0.24f, 0.72f, 1.00f)
            rOuter = tmpR; gOuter = tmpG; bOuter = tmpB
            rCore = lerp(rOuter, 1f, 0.62f)
            gCore = lerp(gOuter, 1f, 0.62f)
            bCore = lerp(bOuter, 1f, 0.62f)
        } else {
            rCore = 0.78f; gCore = 0.96f; bCore = 1.00f
            rOuter = 0.16f; gOuter = 0.56f; bOuter = 1.00f
        }

        // 1. Subtle electrical scorch / electrified water ripple under ground-level strikes.
        if (!isCompact && z < 8f && !hasNearbyGroundDecal(x, y, 18f)) {
            if (overWater) {
                val ringW = (28f + s * 18f).coerceIn(30f, 64f)
                spawnGroundDecal(
                    kind = DECAL_WATER_RING, x = x, y = y, life = 0.68f + s * 0.14f,
                    wStart = ringW * 0.20f, wEnd = ringW,
                    hStart = ringW * 0.12f, hEnd = ringW * 0.54f,
                    rotDeg = randSigned() * 8f, alpha = 0.44f,
                )
            } else {
                val crater = (18f + s * 10f).coerceIn(20f, 40f)
                spawnGroundDecal(
                    kind = DECAL_SCORCH, x = x, y = y, life = 6.0f + nextFloat() * 3.0f,
                    wStart = crater * 0.88f, wEnd = crater,
                    hStart = crater * 0.88f, hEnd = crater,
                    rotDeg = nextFloat() * 360f, alpha = 0.30f,
                )
            }
        }

        // 2. Compact blinding dielectric breakdown flash core (sharp optical flare + blue ionization glow).
        val glowSz = (22f + s * 14f).coerceIn(24f, 48f)
        spawn(
            sprite = SPRITE_SOFT_GLOW,
            layer = LAYER_MID,
            ease = EASE_SNAP_OUT,
            x = x, y = y, z = z + 2f,
            life = 0.15f + s * 0.025f,
            wStart = glowSz * 0.48f, wEnd = glowSz * 1.15f,
            hStart = glowSz * 0.48f, hEnd = glowSz * 1.15f,
            r0 = rOuter, g0 = gOuter, b0 = bOuter,
            r1 = rOuter * 0.25f, g1 = gOuter * 0.25f, b1 = bOuter * 0.25f,
            alpha = 0.46f,
        )
        val flareSz = (16f + s * 10f).coerceIn(18f, 34f)
        spawn(
            sprite = SPRITE_OPTICAL_FLARE,
            layer = LAYER_FRONT,
            ease = EASE_SNAP_OUT,
            x = x, y = y, z = z + 3f,
            life = 0.11f + s * 0.02f,
            wStart = flareSz * 0.52f, wEnd = flareSz,
            hStart = flareSz * 0.52f, hEnd = flareSz,
            rotDeg = nextFloat() * 90f,
            r0 = 0.94f, g0 = 0.99f, b0 = 1.00f,
            r1 = rCore, g1 = gCore, b1 = bCore,
            alpha = 0.92f,
        )

        // 3. Primary 128x128 anti-aliased branching Tesla starburst (snappy initial discharge).
        val burstA = (32f + s * 18f).coerceIn(34f, 64f)
        val rotA = nextFloat() * 360f
        spawn(
            sprite = SPRITE_LIGHTNING_BURST_A,
            layer = LAYER_FRONT,
            ease = EASE_SNAP_OUT,
            x = x, y = y, z = z + 2.8f,
            life = (if (isCompact) 0.13f else 0.17f) + s * 0.02f,
            wStart = burstA * 0.42f, wEnd = burstA,
            hStart = burstA * 0.42f, hEnd = burstA,
            rotDeg = rotA, rotSpeed = randSigned() * 36f,
            r0 = 0.92f, g0 = 0.99f, b0 = 1.00f,
            r1 = rOuter, g1 = gOuter, b1 = bOuter,
            alpha = 0.98f,
        )

        // 4. Secondary counter-rotated crackling spider-web starburst (visible re-arc flicker as burst A fades).
        val burstB = (36f + s * 22f).coerceIn(38f, 72f)
        spawn(
            sprite = SPRITE_LIGHTNING_BURST_B,
            layer = LAYER_MID,
            ease = EASE_SNAP_OUT,
            x = x + randSigned() * 2.0f, y = y + randSigned() * 2.0f, z = z + 2.4f,
            life = (if (isCompact) 0.21f else 0.28f) + s * 0.03f,
            wStart = burstB * 0.36f, wEnd = burstB,
            hStart = burstB * 0.36f, hEnd = burstB,
            rotDeg = rotA + 42f + randSigned() * 28f, rotSpeed = randSigned() * 48f,
            r0 = rCore, g0 = gCore, b0 = bCore,
            r1 = rOuter * 0.55f, g1 = gOuter * 0.55f, b1 = bOuter * 0.78f,
            alpha = 0.90f,
        )

        // 5. Expanding electromagnetic corona ring with crackling electric perimeter arcs.
        val ringSz = (34f + s * 22f).coerceIn(36f, 74f)
        spawn(
            sprite = SPRITE_LIGHTNING_CORONA_RING,
            layer = LAYER_BACK,
            ease = EASE_SNAP_OUT,
            x = x, y = y, z = z + 2f,
            life = (if (isCompact) 0.22f else 0.30f) + s * 0.03f,
            wStart = ringSz * 0.22f, wEnd = ringSz,
            hStart = ringSz * 0.22f, hEnd = ringSz,
            rotDeg = nextFloat() * 360f, rotSpeed = randSigned() * 26f,
            r0 = rCore, g0 = gCore, b0 = bCore,
            r1 = rOuter * 0.48f, g1 = gOuter * 0.48f, b1 = bOuter * 0.75f,
            alpha = if (isCompact) 0.66f else 0.80f,
        )

        // 6. 3-4 hull-grounding forked whip-arc tendrils snapping radially off the impact point.
        val whipCount = if (isCompact) 2 else (3 + if (s >= 1.15f) 1 else 0)
        val baseWhipAng = nextFloat() * TWO_PI
        repeat(whipCount) { idx ->
            val a = baseWhipAng + idx * (TWO_PI / whipCount) + randSigned() * 0.45f
            val whipLen = (18f + s * 10f + nextFloat() * 6f).coerceIn(18f, 38f)
            val whipW = whipLen * 0.72f
            spawn(
                sprite = SPRITE_LIGHTNING_ARC_BOLT,
                layer = LAYER_FRONT,
                ease = EASE_SNAP_OUT,
                x = x + cos(a) * 2.0f, y = y + sin(a) * 2.0f, z = z + 2.6f,
                life = 0.14f + nextFloat() * 0.10f,
                wStart = whipW * 0.65f, wEnd = whipW,
                hStart = whipLen * 0.45f, hEnd = whipLen,
                anchorYRatio = 0.88f,
                dirRad = a,
                rotDeg = a * RAD_TO_DEG + 90f,
                r0 = 0.90f, g0 = 0.98f, b0 = 1.00f,
                r1 = rOuter, g1 = gOuter, b1 = bOuter,
                alpha = 0.86f,
            )
        }

        // 7. High-velocity sizzling electric spark needles & bouncing crackling flecks.
        val streakCount = if (isCompact) 4 else (5 + (s * 1.6f).toInt()).coerceIn(5, 8)
        repeat(streakCount) {
            val a = nextFloat() * TWO_PI
            val spd = (95f + nextFloat() * 125f) * (0.78f + s * 0.18f)
            spawn(
                sprite = SPRITE_LONG_STREAK,
                layer = LAYER_FRONT,
                x = x + cos(a) * 2.5f, y = y + sin(a) * 2.5f, z = z + 2.5f,
                vx = cos(a) * spd, vy = sin(a) * spd, vz = 28f + nextFloat() * 52f,
                life = 0.15f + nextFloat() * 0.12f,
                wStart = 1.7f + s * 0.35f, wEnd = 0.55f,
                hStart = 8.0f + s * 3.2f, hEnd = 2.2f,
                drag = 6.0f, gravity = 92f, alignVel = true,
                r0 = 0.92f, g0 = 0.99f, b0 = 1.00f,
                r1 = rOuter, g1 = gOuter, b1 = bOuter,
                alpha = 0.90f,
            )
        }
        val sparkCount = if (isCompact) 4 else (5 + (s * 1.5f).toInt()).coerceIn(5, 8)
        repeat(sparkCount) {
            val a = nextFloat() * TWO_PI
            val spd = (36f + nextFloat() * 76f) * (0.78f + s * 0.18f)
            spawn(
                sprite = SPRITE_SPARK_FLECK,
                layer = LAYER_FRONT,
                x = x + randSigned() * 4f, y = y + randSigned() * 4f, z = z + 2.5f,
                vx = cos(a) * spd, vy = sin(a) * spd, vz = 48f + nextFloat() * 72f,
                life = 0.32f + nextFloat() * 0.28f,
                wStart = 2.4f + s * 0.45f, wEnd = 0.65f,
                hStart = 2.4f + s * 0.45f, hEnd = 0.65f,
                drag = 2.1f, gravity = 175f,
                rotDeg = nextFloat() * 360f, rotSpeed = randSigned() * 300f,
                r0 = rCore, g0 = gCore, b0 = bCore,
                r1 = rOuter * 0.45f, g1 = gOuter * 0.45f, b1 = bOuter * 0.72f,
                alpha = 0.92f,
            )
        }

        // 8. Delicate cool-tinted ionized ozone vapor wisp (grounded depth without muddying arcs).
        if (!isCompact) {
            val s0 = (9.0f + nextFloat() * 4.0f) * s.coerceAtMost(1.45f)
            val a = nextFloat() * TWO_PI
            spawn(
                sprite = SPRITE_SMOKE_B,
                layer = LAYER_BACK,
                ease = EASE_EASE_OUT,
                x = x + cos(a) * 2.5f, y = y + sin(a) * 2.5f, z = z + 3f,
                vx = cos(a) * 10f, vy = sin(a) * 10f, vz = 12f + nextFloat() * 10f,
                life = 0.64f + nextFloat() * 0.28f,
                wStart = s0, wEnd = s0 * 1.95f,
                hStart = s0, hEnd = s0 * 1.95f,
                drag = 1.8f, gravity = -3.5f,
                rotDeg = nextFloat() * 360f, rotSpeed = randSigned() * 24f,
                r0 = 0.24f, g0 = 0.32f, b0 = 0.42f,
                r1 = 0.18f, g1 = 0.22f, b1 = 0.28f,
                alpha = 0.22f,
            )
        }
    }

    /**
     * Color-matched chromatic detonation for Plasma Tank (electric blue-cyan), Hover Tank family
     * (emerald-mint laser), Laser Tank (crimson-ruby), and Tesla/Lightning (electric blue-violet).
     * Replaces mismatched orange explosions with crisp, dimensional energy detonations.
     */
    private fun emitChromaticEnergyExplosion(
        overWater: Boolean,
        x: Float,
        y: Float,
        z: Float,
        scale: Float,
        palette: Int,
        argb: Int,
        isCompact: Boolean,
        isShockwave: Boolean,
    ) {
        val rCore: Float; val gCore: Float; val bCore: Float
        val rOuter: Float; val gOuter: Float; val bOuter: Float
        when (palette) {
            WorldProjectileVfxRenderer.PALETTE_PLASMA_BLUE, WorldProjectileVfxRenderer.PALETTE_BEAM_CYAN -> {
                rCore = 0.48f; gCore = 0.94f; bCore = 1.00f
                rOuter = 0.10f; gOuter = 0.56f; bOuter = 1.00f
            }
            WorldProjectileVfxRenderer.PALETTE_LASER_GREEN -> {
                rCore = 0.54f; gCore = 1.00f; bCore = 0.68f
                rOuter = 0.10f; gOuter = 0.86f; bOuter = 0.36f
            }
            WorldProjectileVfxRenderer.PALETTE_LIGHTNING -> {
                rCore = 0.64f; gCore = 0.88f; bCore = 1.00f
                rOuter = 0.28f; gOuter = 0.52f; bOuter = 1.00f
            }
            WorldProjectileVfxRenderer.PALETTE_LASER_RED -> {
                resolveRgbInto(argb, 1.00f, 0.22f, 0.18f)
                rOuter = tmpR; gOuter = tmpG; bOuter = tmpB
                rCore = lerp(rOuter, 1f, 0.48f); gCore = lerp(gOuter, 1f, 0.48f); bCore = lerp(bOuter, 1f, 0.48f)
            }
            else -> {
                rCore = 0.50f; gCore = 0.92f; bCore = 1.00f
                rOuter = 0.14f; gOuter = 0.62f; bOuter = 1.00f
            }
        }
        val s = (if (isCompact) scale * 0.82f else scale).coerceIn(0.50f, 2.0f)

        // 1. Subtle scorch / water ring under ground-level energy blasts.
        if (!isCompact && z < 6f && !hasNearbyGroundDecal(x, y, 20f)) {
            if (overWater) {
                val ringW = (26f + s * 18f).coerceIn(28f, 64f)
                spawnGroundDecal(
                    kind = DECAL_WATER_RING, x = x, y = y, life = 0.72f + s * 0.15f,
                    wStart = ringW * 0.22f, wEnd = ringW, hStart = ringW * 0.12f, hEnd = ringW * 0.54f,
                    rotDeg = randSigned() * 6f, alpha = 0.40f,
                )
            } else {
                val crater = (18f + s * 11f).coerceIn(20f, 44f)
                spawnGroundDecal(
                    kind = DECAL_SCORCH, x = x, y = y, life = 6.5f + nextFloat() * 3f,
                    wStart = crater * 0.9f, wEnd = crater, hStart = crater * 0.9f, hEnd = crater,
                    rotDeg = nextFloat() * 360f, alpha = 0.30f,
                )
            }
        }

        // 2. Blazing chromatic plasma detonation cloud (outer deep hue + bright inner core).
        val burstSz = (if (isCompact) 18f else 24f) + s * (if (isCompact) 11f else 18f)
        spawn(
            sprite = SPRITE_ENERGY_PLASMA_BURST,
            layer = LAYER_MID,
            ease = EASE_SNAP_OUT,
            x = x, y = y, z = z + 2f,
            life = (if (isCompact) 0.24f else 0.34f) + s * 0.05f,
            wStart = burstSz * 0.42f, wEnd = burstSz * 1.15f,
            hStart = burstSz * 0.42f, hEnd = burstSz * 1.15f,
            rotDeg = nextFloat() * 360f, rotSpeed = randSigned() * 48f,
            r0 = rOuter, g0 = gOuter, b0 = bOuter,
            r1 = rOuter * 0.32f, g1 = gOuter * 0.32f, b1 = bOuter * 0.32f,
            alpha = if (isCompact) 0.78f else 0.88f,
        )
        spawn(
            sprite = SPRITE_ENERGY_PLASMA_BURST,
            layer = LAYER_FRONT,
            ease = EASE_SNAP_OUT,
            x = x, y = y, z = z + 2.5f,
            life = (if (isCompact) 0.16f else 0.22f) + s * 0.03f,
            wStart = burstSz * 0.30f, wEnd = burstSz * 0.76f,
            hStart = burstSz * 0.30f, hEnd = burstSz * 0.76f,
            rotDeg = nextFloat() * 360f, rotSpeed = randSigned() * 75f,
            r0 = lerp(rCore, 1f, 0.45f), g0 = lerp(gCore, 1f, 0.45f), b0 = lerp(bCore, 1f, 0.45f),
            r1 = rCore * 0.55f, g1 = gCore * 0.55f, b1 = bCore * 0.55f,
            alpha = 0.88f,
        )

        // 3. Expanding ionized energy shockwave ring.
        val ringSz = (if (isCompact) 22f else 30f) + s * (if (isShockwave) 26f else 18f)
        spawn(
            sprite = SPRITE_ENERGY_PLASMA_RING,
            layer = LAYER_BACK,
            ease = EASE_SNAP_OUT,
            x = x, y = y, z = z + 2f,
            life = if (isCompact) 0.20f else (0.26f + s * 0.05f),
            wStart = ringSz * 0.18f, wEnd = ringSz,
            hStart = ringSz * 0.18f, hEnd = ringSz,
            rotDeg = nextFloat() * 360f,
            r0 = rCore, g0 = gCore, b0 = bCore,
            r1 = rOuter * 0.45f, g1 = gOuter * 0.45f, b1 = bOuter * 0.45f,
            alpha = if (isCompact) 0.52f else 0.66f,
        )

        // 4. Crisp focal optical flare flash.
        val flareSz = (if (isCompact) 14f else 20f) + s * 10f
        spawn(
            sprite = SPRITE_OPTICAL_FLARE,
            layer = LAYER_FRONT,
            ease = EASE_SNAP_OUT,
            x = x, y = y, z = z + 3f,
            life = 0.13f + s * 0.02f,
            wStart = flareSz * 0.50f, wEnd = flareSz,
            hStart = flareSz * 0.50f, hEnd = flareSz,
            rotDeg = nextFloat() * 90f,
            r0 = lerp(rCore, 1f, 0.35f), g0 = lerp(gCore, 1f, 0.35f), b0 = lerp(bCore, 1f, 0.35f),
            r1 = rOuter * 0.45f, g1 = gOuter * 0.45f, b1 = bOuter * 0.45f,
            alpha = 0.78f,
        )

        // 5. High-speed color-matched ionized streaks & sci-fi drifting energy motes.
        val isGreenSciFi = palette == WorldProjectileVfxRenderer.PALETTE_LASER_GREEN
        if (isGreenSciFi) {
            // Crisp secondary inner sci-fi emerald energy shock ring for extra high-tech detonation texture.
            spawn(
                sprite = SPRITE_ENERGY_PLASMA_RING,
                layer = LAYER_MID,
                ease = EASE_SNAP_OUT,
                x = x, y = y, z = z + 2.5f,
                life = if (isCompact) 0.15f else 0.19f,
                wStart = ringSz * 0.14f, wEnd = ringSz * 0.68f,
                hStart = ringSz * 0.14f, hEnd = ringSz * 0.68f,
                rotDeg = nextFloat() * 360f,
                r0 = 0.68f, g0 = 1.00f, b0 = 0.82f,
                r1 = 0.14f, g1 = 0.88f, b1 = 0.42f,
                alpha = 0.74f,
            )
        }
        val streakCount = if (isCompact) (if (isGreenSciFi) 4 else 3) else (if (isGreenSciFi) 6 else (4 + (s * 2.0f).toInt()).coerceIn(4, 7))
        repeat(streakCount) {
            val a = nextFloat() * TWO_PI
            val spd = (82f + nextFloat() * 115f) * (0.75f + s * 0.20f)
            spawn(
                sprite = SPRITE_LONG_STREAK,
                layer = LAYER_FRONT,
                x = x + cos(a) * 2f, y = y + sin(a) * 2f, z = z + 2.5f,
                vx = cos(a) * spd, vy = sin(a) * spd, vz = 24f + nextFloat() * 44f,
                life = 0.16f + nextFloat() * 0.12f,
                wStart = 1.8f + s * 0.4f, wEnd = 0.6f,
                hStart = 7.5f + s * 3.5f, hEnd = 2.2f,
                drag = 5.8f, gravity = if (isGreenSciFi) 32f else 82f, alignVel = true,
                r0 = lerp(rCore, 1f, 0.30f), g0 = lerp(gCore, 1f, 0.30f), b0 = lerp(bCore, 1f, 0.30f),
                r1 = rOuter * 0.45f, g1 = gOuter * 0.45f, b1 = bOuter * 0.45f,
                alpha = 0.86f,
            )
        }
        val sparkCount = if (isCompact) (if (isGreenSciFi) 5 else 3) else (if (isGreenSciFi) 8 else (4 + (s * 1.5f).toInt()).coerceIn(4, 6))
        repeat(sparkCount) {
            val a = nextFloat() * TWO_PI
            val spd = (if (isGreenSciFi) (26f + nextFloat() * 58f) else (32f + nextFloat() * 64f)) * (0.75f + s * 0.20f)
            spawn(
                sprite = SPRITE_SPARK_FLECK,
                layer = LAYER_FRONT,
                x = x + randSigned() * 3f, y = y + randSigned() * 3f, z = z + 2.5f,
                vx = cos(a) * spd, vy = sin(a) * spd,
                vz = if (isGreenSciFi) (18f + nextFloat() * 36f) else (44f + nextFloat() * 62f),
                life = if (isGreenSciFi) (0.38f + nextFloat() * 0.30f) else (0.34f + nextFloat() * 0.26f),
                wStart = 2.4f + s * 0.5f, wEnd = 0.7f,
                hStart = 2.4f + s * 0.5f, hEnd = 0.7f,
                drag = if (isGreenSciFi) 3.4f else 2.2f,
                gravity = if (isGreenSciFi) 16f else 155f,
                rotDeg = nextFloat() * 360f, rotSpeed = randSigned() * 240f,
                r0 = rCore, g0 = gCore, b0 = bCore,
                r1 = rOuter * 0.40f, g1 = gOuter * 0.40f, b1 = bOuter * 0.40f,
                alpha = 0.88f,
            )
        }

        // 6. Subtle cool-tinted ionized vapor curl (keeps the explosion dimensional without muddying its hue).
        if (!isCompact) {
            repeat(2) {
                val a = nextFloat() * TWO_PI
                val spd = 8f + nextFloat() * 14f
                val s0 = (9.5f + nextFloat() * 4.5f) * s.coerceAtMost(1.5f)
                spawn(
                    sprite = SPRITE_SMOKE_B,
                    layer = LAYER_BACK,
                    ease = EASE_EASE_OUT,
                    x = x + cos(a) * 3f, y = y + sin(a) * 3f, z = z + 3f,
                    vx = cos(a) * spd, vy = sin(a) * spd, vz = 10f + nextFloat() * 10f,
                    life = 0.72f + nextFloat() * 0.35f,
                    wStart = s0, wEnd = s0 * 2.0f, hStart = s0, hEnd = s0 * 2.0f,
                    drag = 1.7f, gravity = -3.5f,
                    rotDeg = nextFloat() * 360f, rotSpeed = randSigned() * 26f,
                    r0 = lerp(0.24f, rOuter, 0.35f), g0 = lerp(0.26f, gOuter, 0.35f), b0 = lerp(0.30f, bOuter, 0.35f),
                    r1 = 0.20f, g1 = 0.22f, b1 = 0.26f,
                    alpha = 0.26f,
                )
            }
        }
    }

    /** Unified turbulent napalm flame impact & persistent ground scorching. */
    private fun emitFlameImpactBurst(overWater: Boolean, x: Float, y: Float, z: Float, scale: Float) {
        val s = scale.coerceIn(0.55f, 1.8f)
        triggerFlameAttackZoneInternal(overWater, x, y, z, isHeavy = s >= 1.05f)
        val sz = (16f + s * 14f).coerceIn(18f, 42f)
        spawn(
            sprite = SPRITE_FLAME_PLUME,
            layer = LAYER_MID,
            ease = EASE_EASE_OUT,
            x = x, y = y, z = z + 2f,
            vz = 12f + nextFloat() * 10f,
            life = 0.36f + s * 0.08f,
            wStart = sz * 0.72f, wEnd = sz * 1.25f,
            hStart = sz * 0.72f, hEnd = sz * 1.25f,
            drag = 1.8f, gravity = -5f,
            rotDeg = nextFloat() * 360f, rotSpeed = randSigned() * 65f,
            untinted = true, alpha = 0.86f,
        )
        repeat(3) {
            emitTrailEmber(x + randSigned() * 4f, y + randSigned() * 4f, z + 3f, 1.0f, 0.72f, 0.22f, 2.6f, 0.38f)
        }
        emitTrailSmoke(x, y, z + 4f, 0.24f, 0.20f, 0.18f, 7.0f * s, 18f * s, 0.85f, 0.28f)
    }

    /**
     * Triggered strictly at flamethrower turret / flame-mech attack points:
     * 1. Emits a subtle, localized rising hot-air refraction shimmer (`HEAT_SHIMMER_NORMAL` on `drawLayer = 3`),
     *    recreating the shimmer of air scorched by intense flames.
     * 2. Creates/refreshes a compact localized burning ground scorch zone with charred soot,
     *    rising cinders, scorch smoke, and cooling thermal shimmer.
     */
    internal fun triggerFlameAttackZone(map: NativeMap?, x: Float, y: Float, z: Float, isHeavy: Boolean) {
        val overWater = map != null && z < 8f && isWaterAt(map, x, y)
        triggerFlameAttackZoneInternal(overWater, x, y, z, isHeavy)
    }

    private fun triggerFlameAttackZoneInternal(overWater: Boolean, x: Float, y: Float, z: Float, isHeavy: Boolean) {
        registerHeatShimmer(
            x = x + randSigned() * 4f,
            y = y + randSigned() * 4f,
            z = z + 2f,
            radius = if (isHeavy) (22f + nextFloat() * 8f) else (18f + nextFloat() * 6f),
            lifeSec = if (isHeavy) 0.62f else 0.50f,
            strength = if (isHeavy) 0.78f else 0.66f,
        )

        // Register or refresh a compact burning-ground scorch zone (spatial merge within 24px).
        var existingSlot = -1
        for (i in 0 until activeScorchZoneCount) {
            val ddx = x - sfX[i]
            val ddy = y - sfY[i]
            if (ddx * ddx + ddy * ddy <= 24f * 24f) {
                existingSlot = i
                break
            }
        }
        val dur = if (isHeavy) (1.9f + nextFloat() * 0.6f) else (1.4f + nextFloat() * 0.5f)
        if (existingSlot >= 0) {
            sfX[existingSlot] = lerp(sfX[existingSlot], x, 0.25f)
            sfY[existingSlot] = lerp(sfY[existingSlot], y, 0.25f)
            sfTimeLeft[existingSlot] = maxOf(sfTimeLeft[existingSlot], dur)
            sfMaxTime[existingSlot] = maxOf(sfMaxTime[existingSlot], dur)
            sfHeavy[existingSlot] = sfHeavy[existingSlot] || isHeavy
            return
        }

        val slot = if (activeScorchZoneCount < MAX_SCORCH_ZONES) {
            activeScorchZoneCount++
        } else {
            var lowest = 0
            var minLeft = Float.MAX_VALUE
            for (k in 0 until MAX_SCORCH_ZONES) {
                if (sfTimeLeft[k] < minLeft) { minLeft = sfTimeLeft[k]; lowest = k }
            }
            lowest
        }
        sfX[slot] = x
        sfY[slot] = y
        sfZ[slot] = z.coerceAtLeast(0f)
        sfTimeLeft[slot] = dur
        sfMaxTime[slot] = dur
        sfEmitAccum[slot] = 0.08f
        sfRadius[slot] = if (isHeavy) (15f + nextFloat() * 5f) else (11f + nextFloat() * 4f)
        sfHeavy[slot] = isHeavy

        // Restrained charred ground soot mark strictly under flamethrower burn spot (no artificial glow blobs).
        if (!overWater && z < 10f && !hasNearbyGroundDecal(x, y, 18f)) {
            val craterSz = if (isHeavy) (28f + nextFloat() * 7f) else (22f + nextFloat() * 6f)
            spawnGroundDecal(
                kind = DECAL_SCORCH,
                x = x,
                y = y,
                life = 8.0f + nextFloat() * 3.0f,
                wStart = craterSz * 0.86f,
                wEnd = craterSz,
                hStart = craterSz * 0.86f,
                hEnd = craterSz,
                rotDeg = nextFloat() * 360f,
                alpha = if (isHeavy) 0.44f else 0.36f,
            )
        }
    }

    /** Worker-side stepping for active flamethrower scorching ground zones (no engine refs). */
    private fun stepScorchZonesWorker(feed: VfxFrameFeed, dt: Float) {
        val margin = 90f
        val viewLeft = feed.viewLeft
        val viewTop = feed.viewTop
        val viewRight = feed.viewRight
        val viewBottom = feed.viewBottom
        var i = 0
        while (i < activeScorchZoneCount) {
            val nextLeft = sfTimeLeft[i] - dt
            if (nextLeft <= 0f) {
                val last = activeScorchZoneCount - 1
                if (i != last) {
                    sfX[i] = sfX[last]; sfY[i] = sfY[last]; sfZ[i] = sfZ[last]
                    sfTimeLeft[i] = sfTimeLeft[last]; sfMaxTime[i] = sfMaxTime[last]
                    sfEmitAccum[i] = sfEmitAccum[last]; sfRadius[i] = sfRadius[last]; sfHeavy[i] = sfHeavy[last]
                }
                activeScorchZoneCount = last
                continue
            }
            sfTimeLeft[i] = nextLeft
            val interval = if (sfHeavy[i]) 0.14f else 0.18f
            sfEmitAccum[i] += dt
            if (sfEmitAccum[i] >= interval) {
                sfEmitAccum[i] -= interval
                val wx = sfX[i]
                val wy = sfY[i]
                val wz = sfZ[i]
                if (wx >= viewLeft - margin && wx <= viewRight + margin &&
                    wy - wz >= viewTop - margin && wy - wz <= viewBottom + margin
                ) {
                    val intensity = (nextLeft / sfMaxTime[i].coerceAtLeast(0.2f)).coerceIn(0f, 1f)
                    val r = sfRadius[i] * (0.50f + 0.50f * intensity)
                    val fx = wx + randSigned() * r * 0.72f
                    val fy = wy + randSigned() * r * 0.62f
                    val heavy = sfHeavy[i]

                    // Fine incandescent cinders drifting upward off the scorched surface.
                    if (nextFloat() < 0.48f) {
                        spawn(
                            sprite = SPRITE_SPARK_FLECK,
                            layer = LAYER_FRONT,
                            x = fx + randSigned() * 4f,
                            y = fy + randSigned() * 4f,
                            z = wz + 2f,
                            vx = randSigned() * 14f,
                            vy = randSigned() * 10f - 4f,
                            vz = 20f + nextFloat() * 24f,
                            life = 0.40f + nextFloat() * 0.30f,
                            wStart = 2.2f, wEnd = 0.7f, hStart = 2.2f, hEnd = 0.7f,
                            drag = 1.2f, gravity = -4f,
                            rotDeg = nextFloat() * 360f, rotSpeed = randSigned() * 150f,
                            r0 = 1.0f, g0 = 0.70f, b0 = 0.18f,
                            r1 = 0.78f, g1 = 0.14f, b1 = 0.02f,
                            alpha = 0.76f * (0.45f + 0.55f * intensity),
                        )
                    }
                    // Lingering convective hot-air refraction around the scorched patch as it cools.
                    if (nextFloat() < 0.50f) {
                        registerHeatShimmer(
                            x = wx + randSigned() * r * 0.4f,
                            y = wy + randSigned() * r * 0.4f,
                            z = wz + 4f,
                            radius = (if (heavy) 38f else 30f) * (0.72f + 0.28f * intensity),
                            lifeSec = 0.60f,
                            strength = (0.42f + 0.34f * intensity),
                        )
                    }
                    // Delicate curling dark scorch smoke wisps.
                    if (nextFloat() < 0.38f) {
                        val s0 = if (heavy) 6.0f else 4.8f
                        spawn(
                            sprite = SPRITE_SMOKE_A,
                            layer = LAYER_BACK,
                            ease = EASE_EASE_OUT,
                            x = fx, y = fy, z = wz + 4f,
                            vx = 4f + randSigned() * 7f,
                            vy = -4f + randSigned() * 5f,
                            vz = 15f + nextFloat() * 11f,
                            life = 0.76f + nextFloat() * 0.42f,
                            wStart = s0, wEnd = s0 * 2.4f, hStart = s0, hEnd = s0 * 2.4f,
                            drag = 1.5f, gravity = -4f,
                            rotDeg = nextFloat() * 360f, rotSpeed = randSigned() * 26f,
                            r0 = 0.20f, g0 = 0.17f, b0 = 0.15f,
                            r1 = 0.15f, g1 = 0.14f, b1 = 0.14f,
                            alpha = 0.26f * (0.45f + 0.55f * intensity),
                        )
                    }
                }
            }
            i++
        }
    }

    // -------------------------------------------------------------------------
    // Chromatic Impact Tracking, Lightning-Shock Detection & Industrial Helpers
    // -------------------------------------------------------------------------

    /**
     * Identifies vanilla's raw pixel-art `SHARED:lightning_shock.png` custom effect strip spawned by
     * Mammoth Tank (`mammoth_tank.ini`), Tesla Mech (`mech_lightning.ini`), Lightning Turrets T1/T2,
     * Modular Spider Lightning, and Amphibious Jet so we can suppress the pixel strip and render our
     * high-resolution procedural electric-arc detonation in its place.
     */
    internal fun isLightningShockEffect(fx: EffectObject): Boolean {
        val tpl = fx.template ?: return false
        val imgStrip = tpl.imageStrip ?: return false
        val tplName = tpl.name
        if (tplName != null && tplName.equals("lightningshock", ignoreCase = true)) {
            return true
        }
        val img = imgStrip.image ?: return false
        val imgName = img.name
        if (imgName != null && imgName.contains("lightning_shock", ignoreCase = true)) {
            return true
        }
        return img.width == 562 && img.height == 43 && imgStrip.frameHeight == 43 && imgStrip.frameWidth in 38..42
    }

    internal fun recordProjectilePalette(id: Long, x: Float, y: Float, palette: Int, color: Int) {
        if (id == 0L) return
        val slot = (((id xor (id ushr 16)) * 2654435761L) ushr 24).toInt() % PROJ_PALETTE_TRACK_SLOTS
        val idx = if (slot < 0) slot + PROJ_PALETTE_TRACK_SLOTS else slot
        ptId[idx] = id
        ptX[idx] = x
        ptY[idx] = y
        ptPalette[idx] = palette
        ptColor[idx] = color
        ptTime[idx] = workerVisualTime
    }

    internal fun resolveImpactPalette(x: Float, y: Float, argb: Int): Int {
        var bestDistSq = 28f * 28f
        var foundMatch = false
        var bestPalette = WorldProjectileVfxRenderer.PALETTE_HE
        for (i in 0 until PROJ_PALETTE_TRACK_SLOTS) {
            val dt = workerVisualTime - ptTime[i]
            if (dt < 0f || dt > 0.26f) continue
            val ddx = x - ptX[i]
            val ddy = y - ptY[i]
            val dSq = ddx * ddx + ddy * ddy
            if (dSq < bestDistSq) {
                bestDistSq = dSq
                bestPalette = ptPalette[i]
                foundMatch = true
            }
        }
        // If a closer conventional HE shell matched, NEVER let a distant plasma/laser bolt hijack it!
        if (foundMatch) return bestPalette
        if (WorldProjectileVfxRenderer.isLuminousBlueOrCyanTint(argb)) return WorldProjectileVfxRenderer.PALETTE_PLASMA_BLUE
        if (WorldProjectileVfxRenderer.isGreenTint(argb)) return WorldProjectileVfxRenderer.PALETTE_LASER_GREEN
        return WorldProjectileVfxRenderer.PALETTE_HE
    }

    private fun markSuppressOrangeExplosionAt(x: Float, y: Float) {
        supX[supWrite] = x
        supY[supWrite] = y
        supTime[supWrite] = workerVisualTime
        supWrite = (supWrite + 1) % SUPPRESSED_ORANGE_SLOTS
    }

    /**
     * Used by `EffectObject.draw` mixin on the GL thread to suppress native orange `explode_big` /
     * `explode_bits` sprites right at a blue plasma, green hover-laser, or lightning impact.
     * Reads lock-free from the GL-side closest-match projectile palette ring + front snapshot.
     */
    internal fun shouldSuppressOrangeExplosionAt(x: Float, y: Float, argb: Int): Boolean {
        if (!WorldGraphicsEnhancements.isEnhancedWorldRenderingEnabled() ||
            !WorldGraphicsEnhancements.combatParticlesEnabled()
        ) {
            return false
        }
        // Closest-match across ALL recent projectiles (including PALETTE_HE) on the GL thread so an
        // HE artillery/cannon shell landing near a plasma/laser bolt is NEVER falsely suppressed.
        var bestDistSq = 26f * 26f
        var bestPal = -1
        val now = visualTime
        for (i in 0 until GL_PAL_SLOTS) {
            val dt = now - glPalTime[i]
            if (dt < 0f || dt > 0.24f) continue
            val ddx = x - glPalX[i]
            val ddy = y - glPalY[i]
            val dSq = ddx * ddx + ddy * ddy
            if (dSq < bestDistSq) {
                bestDistSq = dSq
                bestPal = glPalKind[i]
            }
        }
        if (bestPal != -1) {
            return bestPal == WorldProjectileVfxRenderer.PALETTE_PLASMA_BLUE ||
                bestPal == WorldProjectileVfxRenderer.PALETTE_LASER_GREEN ||
                bestPal == WorldProjectileVfxRenderer.PALETTE_LIGHTNING ||
                bestPal == WorldProjectileVfxRenderer.PALETTE_BEAM_CYAN
        }

        val maxDistSq = 18f * 18f
        val snap = snapChannel.currentConsumer()
        if (snap.generation == clearGen.get()) {
            val count = snap.suppressedCount
            for (i in 0 until count) {
                val ddx = x - snap.supX[i]
                val ddy = y - snap.supY[i]
                if (ddx * ddx + ddy * ddy <= maxDistSq) return true
            }
        }
        return WorldProjectileVfxRenderer.isLuminousBlueOrCyanTint(argb) || WorldProjectileVfxRenderer.isGreenTint(argb)
    }

    /**
     * Registers a localized rising hot-air heat-haze shimmer puff (drawn into `layer3` displacement)
     * strictly for flamethrower turrets and Flame Mech burning air distortion.
     */
    internal fun registerHeatShimmer(x: Float, y: Float, z: Float, radius: Float, lifeSec: Float, strength: Float) {
        val mergeDistSq = (radius * 0.55f) * (radius * 0.55f)
        for (i in 0 until activeHeatShimmerCount) {
            val ddx = x - hsX[i]
            val ddy = y - hsY[i]
            if (ddx * ddx + ddy * ddy <= mergeDistSq) {
                hsX[i] = lerp(hsX[i], x, 0.30f)
                hsY[i] = lerp(hsY[i], y, 0.30f)
                hsZ[i] = maxOf(hsZ[i], z)
                hsAge[i] = minOf(hsAge[i], hsLife[i] * 0.28f)
                hsLife[i] = maxOf(hsLife[i], lifeSec)
                hsRadius[i] = maxOf(hsRadius[i], radius)
                hsStrength[i] = maxOf(hsStrength[i], strength)
                return
            }
        }
        val idx = if (activeHeatShimmerCount < MAX_HEAT_SHIMMERS) {
            activeHeatShimmerCount++
        } else {
            var oldest = 0
            var bestRatio = -1f
            for (k in 0 until activeHeatShimmerCount) {
                val r = hsAge[k] / hsLife[k]
                if (r > bestRatio) { bestRatio = r; oldest = k }
            }
            oldest
        }
        hsX[idx] = x; hsY[idx] = y; hsZ[idx] = z
        hsAge[idx] = 0f; hsLife[idx] = lifeSec.coerceIn(0.25f, 0.95f)
        hsRadius[idx] = radius.coerceIn(18f, 54f)
        hsStrength[idx] = strength.coerceIn(0.25f, 0.95f)
        hsPhase[idx] = nextFloat() * TWO_PI
    }

    private fun stepHeatShimmers(dt: Float) {
        var i = 0
        while (i < activeHeatShimmerCount) {
            val nextAge = hsAge[i] + dt
            if (nextAge >= hsLife[i]) {
                val last = activeHeatShimmerCount - 1
                if (i != last) {
                    hsX[i] = hsX[last]; hsY[i] = hsY[last]; hsZ[i] = hsZ[last]
                    hsAge[i] = hsAge[last]; hsLife[i] = hsLife[last]
                    hsRadius[i] = hsRadius[last]; hsStrength[i] = hsStrength[last]; hsPhase[i] = hsPhase[last]
                }
                activeHeatShimmerCount = last
                continue
            }
            hsAge[i] = nextAge
            hsZ[i] += 18f * dt // Convective updraft of heated air rising after flames pass
            i++
        }
    }

    /**
     * Renders pre-baked smooth thermal heat-field masks (`HEAT_SHIMMER_NORMAL`: `R=128, G=128, B=0`)
     * into `layer3` directly from the lock-free front snapshot — zero `gameUpdateLock` acquisition
     * and zero `Projectile.allProjectiles` scan on the OpenGL render thread!
     */
    internal fun drawHeatShimmerDisplacement(engine: GameEngine, frameDelta: Float): Int {
        if (!hasActiveHeatShimmers()) return 0
        val world = nativeWorldFrame(engine) ?: return 0
        val snap = snapChannel.currentConsumer()
        if (snap.generation != clearGen.get() || snap.mapIdentity != System.identityHashCode(world.map)) {
            return 0
        }
        val count = snap.shimmerCount
        if (count <= 0) return 0
        val graphics = engine.graphics ?: return 0
        val atlas = WorldCombatVfxSprites.getAtlas(graphics) ?: return 0

        val viewLeft = engine.cameraRenderX
        val viewTop = engine.cameraRenderY
        val zoom = engine.zoomScale.coerceAtLeast(0.05f)
        val viewRight = viewLeft + engine.screenWidth / zoom
        val viewBottom = viewTop + engine.screenHeight / zoom

        spritePaint.setColorFilter(null)
        var lastAlpha = -1
        var drawn = 0
        for (i in 0 until count) {
            val wx = snap.sWorldX[i]
            val wy = snap.sWorldY[i]
            val w = snap.sW[i]
            val h = snap.sH[i]
            val halfW = w * 0.6f
            val halfH = h * 0.6f
            if (wx + halfW < viewLeft || wx - halfW > viewRight ||
                wy + halfH < viewTop || wy - halfH > viewBottom
            ) {
                continue
            }
            val alphaByte = snap.sAlpha[i]
            if (alphaByte != lastAlpha) {
                spritePaint.setARGB(alphaByte, 255, 255, 255)
                lastAlpha = alphaByte
            }
            drawSpriteCentered(
                graphics, atlas, WorldCombatVfxSprites.HEAT_SHIMMER_NORMAL,
                wx - viewLeft, wy - viewTop,
                w, h, 0f,
            )
            drawn++
        }
        return drawn
    }

    /** Subtle industrial welding sparks inside active factory bays (`WorldFactoryAnimations`, lock-free SPSC push). */
    internal fun emitFactoryWeldingSpark(x: Float, y: Float, z: Float) {
        pushAmbientFxEvent(kind = 1, x = x, y = y, z = z, vx = 0f, vy = 0f, extra = 0f)
    }

    /** Delicate pressurized hydraulic steam puff vented when factory blast doors actuate (lock-free SPSC push). */
    internal fun emitFactorySteamPuff(x: Float, y: Float, z: Float, vxInit: Float, vyInit: Float) {
        pushAmbientFxEvent(kind = 2, x = x, y = y, z = z, vx = vxInit, vy = vyInit, extra = 0f)
    }

    /** Crimson-ruby & gold vaporization spark scatter when Laser Defence intercepts an enemy shot. */
    internal fun emitLaserDefenceInterceptSpark(x: Float, y: Float, z: Float) {
        pushAmbientFxEvent(kind = 3, x = x, y = y, z = z, vx = 0f, vy = 0f, extra = 0f)
    }

    /** High-speed aircraft aerodynamic wingtip condensation contrail ribbon (lock-free SPSC push). */
    internal fun emitAircraftContrailWisp(x: Float, y: Float, z: Float, vx: Float, vy: Float, scale: Float = 1f) {
        pushAmbientFxEvent(kind = 4, x = x, y = y, z = z, vx = vx, vy = vy, extra = scale)
    }

    /** Sleek high-speed engine exhaust wake streak (lock-free SPSC push). */
    internal fun emitAircraftJetWake(
        x: Float,
        y: Float,
        z: Float,
        vx: Float,
        vy: Float,
        scale: Float = 1f,
        amber: Boolean = false,
    ) {
        val signedScale = if (amber) -kotlin.math.abs(scale) else kotlin.math.abs(scale)
        pushAmbientFxEvent(kind = 5, x = x, y = y, z = z, vx = vx, vy = vy, extra = signedScale)
    }

    /** Heavy central main engine fusion/overdrive wake + localized air heat-shimmer (lock-free SPSC push). */
    internal fun emitHeavyJetExhaustWake(x: Float, y: Float, z: Float, vx: Float, vy: Float, scale: Float = 1f) {
        pushAmbientFxEvent(kind = 6, x = x, y = y, z = z, vx = vx, vy = vy, extra = scale)
    }

    /** Helicopter & Light Gunship aerodynamic rotor air-disturbance (refraction ripple + swirling vortex wash). */
    internal fun emitRotorAirDisturbance(
        x: Float,
        y: Float,
        z: Float,
        radius: Float,
        strength: Float,
        overWater: Boolean,
    ) {
        pushAmbientFxEvent(
            kind = 7,
            x = x,
            y = y,
            z = z,
            vx = strength,
            vy = if (overWater) 1f else 0f,
            extra = radius,
        )
    }

    /** #1 Damaged building / heavy unit high-voltage short-circuit blue electric arc (lock-free SPSC push). */
    internal fun emitDamagedElectricArc(x: Float, y: Float, z: Float, radius: Float) {
        pushAmbientFxEvent(kind = 8, x = x, y = y, z = z, vx = 0f, vy = 0f, extra = radius)
    }

    /** #2 Dynamic ground tank tread track mark + optional turning dust (lock-free SPSC push). */
    internal fun emitTankTreadMark(x: Float, y: Float, drawAngleDeg: Float, trackWidth: Float, turningDust: Boolean) {
        pushAmbientFxEvent(
            kind = 9,
            x = x,
            y = y,
            z = 0f,
            vx = drawAngleDeg,
            vy = if (turningDust) 1f else 0f,
            extra = trackWidth,
        )
    }

    /** #3 Localized hexagonal honeycomb energy shield ripple (lock-free SPSC push). */
    internal fun emitShieldHexImpact(x: Float, y: Float, z: Float, radius: Float, critical: Boolean) {
        pushAmbientFxEvent(
            kind = 10,
            x = x,
            y = y,
            z = z,
            vx = if (critical) 1f else 0f,
            vy = 0f,
            extra = radius,
        )
    }

    /** #4 Supersonic Prandtl-Glauert condensation vapor cone + Mach air refraction pulse (lock-free SPSC push). */
    internal fun emitSonicBoomCone(x: Float, y: Float, z: Float, drawAngleDeg: Float, scale: Float = 1f) {
        pushAmbientFxEvent(kind = 11, x = x, y = y, z = z, vx = drawAngleDeg, vy = 0f, extra = scale)
    }

    /** #5 Sinking naval wreck oil slick + rising white bubbles zone (lock-free SPSC push). */
    internal fun emitNavalSinkingZone(x: Float, y: Float, radius: Float) {
        pushAmbientFxEvent(kind = 12, x = x, y = y, z = 0f, vx = 0f, vy = 0f, extra = radius)
    }

    // -------------------------------------------------------------------------
    // New Tactical Battlefield VFX Helpers (#1, #3, #4, #5, #8) — Worker-Only
    // -------------------------------------------------------------------------

    private fun spawnDamagedShortCircuitArc(x: Float, y: Float, z: Float, radius: Float) {
        val ox = x + randSigned() * (radius * 0.42f)
        val oy = y + randSigned() * (radius * 0.42f)
        val oz = z + 3f + nextFloat() * 4f
        val a = nextFloat() * TWO_PI
        val arcLen = (11f + radius * 0.38f).coerceIn(12f, 26f)
        spawn(
            sprite = SPRITE_LIGHTNING_ARC_BOLT,
            layer = LAYER_FRONT,
            ease = EASE_SNAP_OUT,
            x = ox, y = oy, z = oz,
            life = 0.12f + nextFloat() * 0.08f,
            wStart = arcLen * 0.65f, wEnd = arcLen * 0.85f,
            hStart = arcLen * 0.55f, hEnd = arcLen,
            anchorYRatio = 0.84f,
            dirRad = a,
            rotDeg = a * RAD_TO_DEG + 90f,
            r0 = 0.86f, g0 = 0.97f, b0 = 1.00f,
            r1 = 0.18f, g1 = 0.62f, b1 = 1.00f,
            alpha = 0.92f,
        )
        spawn(
            sprite = SPRITE_OPTICAL_FLARE,
            layer = LAYER_FRONT,
            ease = EASE_SNAP_OUT,
            x = ox, y = oy, z = oz,
            life = 0.09f,
            wStart = 7f, wEnd = 13f, hStart = 7f, hEnd = 13f,
            rotDeg = nextFloat() * 90f,
            r0 = 0.78f, g0 = 0.95f, b0 = 1.00f,
            r1 = 0.22f, g1 = 0.68f, b1 = 1.00f,
            alpha = 0.78f,
        )
        repeat(3) {
            val sa = nextFloat() * TWO_PI
            val spd = 28f + nextFloat() * 48f
            spawn(
                sprite = SPRITE_SPARK_FLECK,
                layer = LAYER_FRONT,
                x = ox, y = oy, z = oz,
                vx = cos(sa) * spd, vy = sin(sa) * spd, vz = 24f + nextFloat() * 34f,
                life = 0.20f + nextFloat() * 0.16f,
                wStart = 2.0f, wEnd = 0.6f, hStart = 2.0f, hEnd = 0.6f,
                drag = 2.6f, gravity = 155f,
                rotDeg = nextFloat() * 360f, rotSpeed = randSigned() * 260f,
                r0 = 0.82f, g0 = 0.96f, b0 = 1.00f,
                r1 = 0.24f, g1 = 0.62f, b1 = 1.00f,
                alpha = 0.86f,
            )
        }
    }

    private fun spawnShieldHexRipple(x: Float, y: Float, z: Float, radius: Float, critical: Boolean) {
        val sz = (radius * 1.45f).coerceIn(16f, 54f)
        val r0 = if (critical) 1.00f else 0.42f
        val g0 = if (critical) 0.28f else 0.92f
        val b0 = if (critical) 0.68f else 1.00f
        val r1 = if (critical) 0.78f else 0.12f
        val g1 = if (critical) 0.08f else 0.52f
        val b1 = if (critical) 0.92f else 0.98f
        spawn(
            sprite = SPRITE_HEX_SHIELD_RIPPLE,
            layer = LAYER_FRONT,
            ease = EASE_SNAP_OUT,
            x = x, y = y, z = z,
            life = if (critical) 0.30f else 0.24f,
            wStart = sz * 0.34f, wEnd = sz,
            hStart = sz * 0.34f, hEnd = sz,
            rotDeg = nextFloat() * 60f,
            rotSpeed = randSigned() * 24f,
            r0 = r0, g0 = g0, b0 = b0,
            r1 = r1, g1 = g1, b1 = b1,
            alpha = if (critical) 0.90f else 0.82f,
        )
        spawn(
            sprite = SPRITE_OPTICAL_FLARE,
            layer = LAYER_FRONT,
            ease = EASE_SNAP_OUT,
            x = x, y = y, z = z + 0.5f,
            life = 0.13f,
            wStart = sz * 0.24f, wEnd = sz * 0.52f,
            hStart = sz * 0.24f, hEnd = sz * 0.52f,
            rotDeg = nextFloat() * 90f,
            r0 = lerp(r0, 1f, 0.45f), g0 = lerp(g0, 1f, 0.45f), b0 = lerp(b0, 1f, 0.45f),
            r1 = r1, g1 = g1, b1 = b1,
            alpha = 0.72f,
        )
    }

    private fun spawnSonicBoomCone(x: Float, y: Float, z: Float, drawAngleDeg: Float, scale: Float) {
        val sc = scale.coerceIn(0.65f, 2.2f)
        val w0 = 14f * sc
        val w1 = 44f * sc
        val h0 = 12f * sc
        val h1 = 36f * sc
        spawn(
            sprite = SPRITE_SONIC_BOOM_CONE,
            layer = LAYER_FRONT,
            ease = EASE_SNAP_OUT,
            x = x, y = y, z = z,
            life = 0.24f,
            wStart = w0, wEnd = w1,
            hStart = h0, hEnd = h1,
            rotDeg = drawAngleDeg,
            r0 = 0.94f, g0 = 0.98f, b0 = 1.00f,
            r1 = 0.64f, g1 = 0.86f, b1 = 1.00f,
            alpha = 0.86f,
        )
        registerHeatShimmer(
            x = x, y = y, z = z,
            radius = (26f * sc).coerceIn(22f, 52f),
            lifeSec = 0.28f,
            strength = 0.74f,
        )
    }

    private fun registerNavalSinkingZone(x: Float, y: Float, radius: Float) {
        for (i in 0 until activeSinkingZoneCount) {
            val ddx = x - skX[i]
            val ddy = y - skY[i]
            if (ddx * ddx + ddy * ddy <= 32f * 32f) {
                skTimeLeft[i] = maxOf(skTimeLeft[i], 5.8f)
                skMaxTime[i] = maxOf(skMaxTime[i], 5.8f)
                skRadius[i] = maxOf(skRadius[i], radius)
                return
            }
        }
        val slickSz = (radius * 2.15f).coerceIn(34f, 88f)
        if (!hasNearbyDecalOfKind(DECAL_OIL_SLICK, x, y, 26f)) {
            spawnGroundDecal(
                kind = DECAL_OIL_SLICK,
                x = x, y = y,
                life = 13.5f + nextFloat() * 3.5f,
                wStart = slickSz * 0.42f, wEnd = slickSz,
                hStart = slickSz * 0.42f, hEnd = slickSz,
                rotDeg = nextFloat() * 360f,
                alpha = 0.68f,
            )
        }
        val slot = if (activeSinkingZoneCount < MAX_SINKING_ZONES) {
            activeSinkingZoneCount++
        } else {
            var lowest = 0
            var minLeft = Float.MAX_VALUE
            for (k in 0 until MAX_SINKING_ZONES) {
                if (skTimeLeft[k] < minLeft) { minLeft = skTimeLeft[k]; lowest = k }
            }
            lowest
        }
        val dur = 5.6f + nextFloat() * 1.6f
        skX[slot] = x
        skY[slot] = y
        skRadius[slot] = radius
        skTimeLeft[slot] = dur
        skMaxTime[slot] = dur
        skEmitAccum[slot] = 0.14f
    }

    private fun stepSinkingZonesWorker(feed: VfxFrameFeed, dt: Float) {
        val margin = 90f
        val viewLeft = feed.viewLeft
        val viewTop = feed.viewTop
        val viewRight = feed.viewRight
        val viewBottom = feed.viewBottom
        var i = 0
        while (i < activeSinkingZoneCount) {
            val nextLeft = skTimeLeft[i] - dt
            if (nextLeft <= 0f) {
                val last = activeSinkingZoneCount - 1
                if (i != last) {
                    skX[i] = skX[last]; skY[i] = skY[last]; skRadius[i] = skRadius[last]
                    skTimeLeft[i] = skTimeLeft[last]; skMaxTime[i] = skMaxTime[last]
                    skEmitAccum[i] = skEmitAccum[last]
                }
                activeSinkingZoneCount = last
                continue
            }
            skTimeLeft[i] = nextLeft
            skEmitAccum[i] += dt
            val interval = 0.24f
            if (skEmitAccum[i] >= interval) {
                skEmitAccum[i] -= interval
                val wx = skX[i]
                val wy = skY[i]
                if (wx >= viewLeft - margin && wx <= viewRight + margin &&
                    wy >= viewTop - margin && wy <= viewBottom + margin
                ) {
                    val intensity = (nextLeft / skMaxTime[i].coerceAtLeast(0.5f)).coerceIn(0f, 1f)
                    val r = skRadius[i] * (0.45f + 0.55f * intensity)
                    val bx = wx + randSigned() * r * 0.58f
                    val by = wy + randSigned() * r * 0.58f
                    // Churning surface bubble ring
                    spawnGroundDecal(
                        kind = DECAL_WATER_RING,
                        x = bx, y = by,
                        life = 0.65f + nextFloat() * 0.25f,
                        wStart = 5f, wEnd = (16f + r * 0.55f).coerceIn(16f, 38f),
                        hStart = 3.2f, hEnd = (10f + r * 0.34f).coerceIn(10f, 24f),
                        rotDeg = randSigned() * 10f,
                        alpha = 0.36f * (0.35f + 0.65f * intensity),
                    )
                    // Rising frothy white air bubbles & seafoam puffs from sinking hull
                    repeat(2) {
                        val a = nextFloat() * TWO_PI
                        val spd = 6f + nextFloat() * 12f
                        val s0 = 4.2f + nextFloat() * 3.8f
                        spawn(
                            sprite = if ((it and 1) == 0) SPRITE_WATER_SPLASH else SPRITE_SMOKE_B,
                            layer = LAYER_BACK,
                            ease = EASE_EASE_OUT,
                            x = bx + randSigned() * 4f, y = by + randSigned() * 4f, z = 1f,
                            vx = cos(a) * spd, vy = sin(a) * spd, vz = 5f + nextFloat() * 7f,
                            life = 0.55f + nextFloat() * 0.35f,
                            wStart = s0, wEnd = s0 * 1.9f,
                            hStart = s0, hEnd = s0 * 1.9f,
                            drag = 2.6f, gravity = 10f,
                            rotDeg = nextFloat() * 360f, rotSpeed = randSigned() * 45f,
                            r0 = 0.88f, g0 = 0.96f, b0 = 1.00f,
                            r1 = 0.68f, g1 = 0.86f, b1 = 0.96f,
                            alpha = 0.36f * (0.35f + 0.65f * intensity),
                        )
                    }
                }
            }
            i++
        }
    }

    /**
     * Exact native signature from `Projectile.java` (`nukeWeapon && explodeEffect == null`) +
     * `EffectEngine.spawnShockwaveLarge`: only nuclear detonations spawn `shockwave_large`
     * (strip 11) with `scaleTo == 5.0f`, `lifeMax == 65.0f`, and a non-null `lightingColorFilter`.
     * Flak/AA turrets (`shockwave`, strip 6, `scaleTo = areaRadius/25`), blink waves, nuke launch
     * waves (`shockwave`, `scaleTo = 2.5`), and large unit deaths (`shockwave_large`,
     * `scaleTo = 2.0`, `lifeMax = 45.0`) never match this predicate.
     */
    internal fun isNativeNukeShockwaveEffect(
        isShockwaveLargeStrip: Boolean,
        scaleTo: Float,
        lifeMax: Float,
        hasLightingFilter: Boolean,
    ): Boolean =
        isShockwaveLargeStrip && scaleTo >= 4.75f && lifeMax >= 60f && hasLightingFilter

    /**
     * Filters non-explosive water-entry ripples and unit splashdown/landing rings that reuse the
     * native `shockwave` (strip 6) or `shockwave_large` (strip 11) textures:
     * - `EffectEngine.spawnShockwaveMoving` / `spawnShockwaveRing` (SubmarineUnit diving/surfacing,
     *   AmphibiousJet entering/leaving water, LegManager mech footsteps over water, water splashes)
     *   always puts water ripples on `EffectObject.layer5` (`5`) with `lifeMax = 120`, `alpha = 0.5`.
     * - `CustomUnit` heavy fall/splashdown spawns an untinted `shockwave_large` (`lifeMax = 60`,
     *   `scaleTo = 1.4`, `lightingColorFilter == null`), unlike combat/death explosions (`-1127220`).
     */
    internal fun isNonExplosionShockwaveEffect(
        isShockwaveStrip: Boolean,
        isShockwaveLargeStrip: Boolean,
        layer: Int,
        lifeMax: Float,
        alpha: Float,
        scaleTo: Float,
        hasLightingFilter: Boolean,
    ): Boolean {
        if (!isShockwaveStrip && !isShockwaveLargeStrip) return false
        if (layer == EffectObject.layer5) return true
        if (isShockwaveStrip && !hasLightingFilter && lifeMax >= 80f && alpha <= 0.6f && scaleTo <= 1.25f) {
            return true
        }
        if (isShockwaveLargeStrip && !hasLightingFilter && lifeMax >= 55f && scaleTo <= 1.55f) {
            return true
        }
        return false
    }

    internal fun shouldArmNukeImpactTrack(
        altitudeZ: Float,
        timeAlive: Float,
        dxToHit: Float,
        dyToHit: Float,
        lifeTimer: Float,
    ): Boolean {
        if (altitudeZ > 24f || timeAlive < 45f) return false
        return (dxToHit * dxToHit + dyToHit * dyToHit <= 36f * 36f) || (lifeTimer in 0.001f..6f)
    }

    internal fun isFallbackNukeExplosionCandidate(
        scale: Float,
        ageSec: Float,
        distSq: Float,
        projectileStillAlive: Boolean,
    ): Boolean {
        if (projectileStillAlive) return false
        if (scale < 1.6f) return false
        if (ageSec < 0f || ageSec > 0.14f) return false
        return distSq <= 32f * 32f
    }

    private fun recordTrackedNukeImpact(id: Long, x: Float, y: Float) {
        if (id != Long.MIN_VALUE) {
            for (i in 0 until MAX_NUKE_TRACK) {
                if (nkId[i] == id) {
                    nkX[i] = x
                    nkY[i] = y
                    nkTime[i] = workerVisualTime
                    return
                }
            }
        }
        nkId[nkWrite] = id
        nkX[nkWrite] = x
        nkY[nkWrite] = y
        nkTime[nkWrite] = workerVisualTime
        nkWrite = (nkWrite + 1) % MAX_NUKE_TRACK
    }

    private fun isNukeProjectileStillAlive(feed: VfxFrameFeed, id: Long): Boolean {
        if (id == Long.MIN_VALUE) return false
        for (j in 0 until feed.projCount) {
            if ((feed.pFlags[j] and VfxFrameFeed.PFLAG_NUKE) != 0 && feed.pId[j] == id) {
                return feed.pLifeTimer[j] > 0f
            }
        }
        return false
    }

    private fun clearTrackedNukesNear(x: Float, y: Float, radius: Float) {
        val r2 = radius * radius
        for (i in 0 until MAX_NUKE_TRACK) {
            if (nkTime[i] <= -5f) continue
            val ddx = x - nkX[i]
            val ddy = y - nkY[i]
            if (ddx * ddx + ddy * ddy <= r2) {
                nkId[i] = Long.MIN_VALUE
                nkTime[i] = -10f
            }
        }
    }

    private fun consumeFallbackNukeDetonation(feed: VfxFrameFeed, x: Float, y: Float, scale: Float): Boolean {
        if (scale < 1.6f) return false
        for (i in 0 until MAX_NUKE_TRACK) {
            val dt = workerVisualTime - nkTime[i]
            if (dt < 0f || dt > 0.14f) continue
            val ddx = x - nkX[i]
            val ddy = y - nkY[i]
            if (isFallbackNukeExplosionCandidate(scale, dt, ddx * ddx + ddy * ddy, isNukeProjectileStillAlive(feed, nkId[i]))) {
                clearTrackedNukesNear(x, y, 128f)
                return true
            }
        }
        return false
    }

    /** #8 Multi-stage cinematic nuclear detonation evolution (Stage 0..5, 0..7.2s). */
    private fun triggerNukeEvolution(overWater: Boolean, x: Float, y: Float, z: Float) {
        // Deduplicate if a nuke evolution already started at this spot within 1.5s.
        for (i in 0 until activeNukeStageCount) {
            val ddx = x - nsX[i]
            val ddy = y - nsY[i]
            if (ddx * ddx + ddy * ddy <= 120f * 120f && nsAge[i] < 1.5f) return
        }
        val slot = if (activeNukeStageCount < MAX_NUKE_STAGES) {
            activeNukeStageCount++
        } else {
            var oldest = 0
            for (k in 1 until MAX_NUKE_STAGES) {
                if (nsAge[k] > nsAge[oldest]) oldest = k
            }
            oldest
        }
        nsX[slot] = x
        nsY[slot] = y
        nsZ[slot] = z
        nsAge[slot] = 0f
        nsOverWater[slot] = overWater
        nsStageFlags[slot] = 0
        nsAshAccum[slot] = 0f

        // Stage 0 (T = 0.00s): Blinding actinic flash, vaporization dome, ground crater / tsunami geyser, and plasma shrapnel.
        if (!overWater) {
            spawnGroundDecal(
                kind = DECAL_CRATER_3D,
                x = x, y = y,
                life = 42.0f,
                wStart = 148f, wEnd = 215f,
                hStart = 148f, hEnd = 215f,
                rotDeg = nextFloat() * 360f,
                alpha = 0.92f,
            )
            spawnGroundDecal(
                kind = DECAL_CRATER_3D,
                x = x, y = y,
                life = 30.0f,
                wStart = 76f, wEnd = 112f,
                hStart = 76f, hEnd = 112f,
                rotDeg = nextFloat() * 360f,
                alpha = 0.76f,
            )
            // Lingering molten ground-zero thermal burn glow
            spawn(
                sprite = SPRITE_SOFT_GLOW,
                layer = LAYER_BACK,
                ease = EASE_EASE_OUT,
                x = x, y = y, z = z + 2f,
                life = 3.80f,
                wStart = 110f, wEnd = 215f, hStart = 110f, hEnd = 215f,
                r0 = 1.00f, g0 = 0.64f, b0 = 0.22f,
                r1 = 0.62f, g1 = 0.14f, b1 = 0.03f,
                alpha = 0.62f,
            )
        } else {
            spawnGroundDecal(
                kind = DECAL_WATER_RING,
                x = x, y = y,
                life = 2.60f,
                wStart = 44f, wEnd = 360f,
                hStart = 28f, hEnd = 224f,
                rotDeg = 0f,
                alpha = 0.78f,
            )
            registerNavalSinkingZone(x, y, 86f)
            // Towering white aquatic geyser column
            repeat(8) { k ->
                val a = k * (TWO_PI / 8f) + randSigned() * 0.22f
                spawn(
                    sprite = SPRITE_WATER_SPLASH,
                    layer = LAYER_MID,
                    ease = EASE_EASE_OUT,
                    x = x + cos(a) * (10f + nextFloat() * 14f),
                    y = y + sin(a) * (10f + nextFloat() * 14f),
                    z = z + 6f + k * 4f,
                    vx = cos(a) * (24f + nextFloat() * 34f),
                    vy = sin(a) * (24f + nextFloat() * 34f),
                    vz = 92f + nextFloat() * 68f,
                    life = 1.75f + nextFloat() * 0.65f,
                    wStart = 34f, wEnd = 92f, hStart = 42f, hEnd = 108f,
                    drag = 1.05f, gravity = 64f,
                    rotDeg = nextFloat() * 360f, rotSpeed = randSigned() * 36f,
                    untinted = true,
                    alpha = 0.86f,
                )
            }
        }

        // Blinding twin-axis actinic optical flare + wide thermal flash wash
        val baseRot = nextFloat() * 45f
        spawn(
            sprite = SPRITE_OPTICAL_FLARE,
            layer = LAYER_FRONT,
            ease = EASE_SNAP_OUT,
            x = x, y = y, z = z + 10f,
            life = 0.42f,
            wStart = 76f, wEnd = 345f, hStart = 64f, hEnd = 285f,
            rotDeg = baseRot,
            r0 = 0.94f, g0 = 0.98f, b0 = 1.00f,
            r1 = 1.00f, g1 = 0.80f, b1 = 0.36f,
            alpha = 1.00f,
        )
        spawn(
            sprite = SPRITE_OPTICAL_FLARE,
            layer = LAYER_FRONT,
            ease = EASE_SNAP_OUT,
            x = x, y = y, z = z + 12f,
            life = 0.34f,
            wStart = 62f, wEnd = 265f, hStart = 62f, hEnd = 265f,
            rotDeg = baseRot + 45f,
            r0 = 1.00f, g0 = 0.99f, b0 = 0.96f,
            r1 = 1.00f, g1 = 0.68f, b1 = 0.22f,
            alpha = 0.92f,
        )
        spawn(
            sprite = SPRITE_SOFT_GLOW,
            layer = LAYER_FRONT,
            ease = EASE_SNAP_OUT,
            x = x, y = y, z = z + 8f,
            life = 0.88f,
            wStart = 96f, wEnd = 445f, hStart = 96f, hEnd = 445f,
            r0 = 0.92f, g0 = 0.97f, b0 = 1.00f,
            r1 = 1.00f, g1 = 0.48f, b1 = 0.10f,
            alpha = 0.84f,
        )

        // Blinding white-hot ionization plasma dome + primary nuclear fireball core
        spawn(
            sprite = SPRITE_ENERGY_PLASMA_BURST,
            layer = LAYER_FRONT,
            ease = EASE_SNAP_OUT,
            x = x, y = y, z = z + 10f,
            vz = 18f,
            life = 0.48f,
            wStart = 58f, wEnd = 205f, hStart = 58f, hEnd = 205f,
            rotDeg = nextFloat() * 360f, rotSpeed = randSigned() * 30f,
            r0 = 0.95f, g0 = 0.98f, b0 = 1.00f,
            r1 = 1.00f, g1 = 0.72f, b1 = 0.24f,
            alpha = 0.94f,
        )
        spawn(
            sprite = SPRITE_FIREBALL,
            layer = LAYER_MID,
            ease = EASE_EASE_OUT,
            x = x, y = y, z = z + 8f,
            vz = 24f,
            life = 1.35f,
            wStart = 78f, wEnd = 196f, hStart = 78f, hEnd = 196f,
            drag = 0.95f, gravity = -8f,
            rotDeg = nextFloat() * 360f, rotSpeed = randSigned() * 14f,
            untinted = true,
            alpha = 0.98f,
        )

        // Radial superheated plasma & incandescent shrapnel streaks
        repeat(16) { k ->
            val a = k * (TWO_PI / 16f) + randSigned() * 0.14f
            val spd = 190f + nextFloat() * 155f
            spawn(
                sprite = SPRITE_LONG_STREAK,
                layer = LAYER_FRONT,
                ease = EASE_SNAP_OUT,
                x = x + cos(a) * 18f, y = y + sin(a) * 18f, z = z + 8f + nextFloat() * 12f,
                vx = cos(a) * spd, vy = sin(a) * spd, vz = 32f + nextFloat() * 58f,
                life = 0.42f + nextFloat() * 0.34f,
                wStart = 5.5f, wEnd = 1.8f, hStart = 34f, hEnd = 10f,
                drag = 1.4f, gravity = 46f, alignVel = true,
                r0 = 1.00f, g0 = 0.95f, b0 = 0.78f,
                r1 = 1.00f, g1 = 0.38f, b1 = 0.08f,
                alpha = 0.92f,
            )
        }
        registerHeatShimmer(x, y, z + 10f, radius = 96f, lifeSec = 1.40f, strength = 1.00f)
    }

    private fun stepNukeEvolutionsWorker(feed: VfxFrameFeed, dt: Float) {
        var i = 0
        while (i < activeNukeStageCount) {
            val prevAge = nsAge[i]
            val age = prevAge + dt
            if (age >= 7.2f) {
                val last = activeNukeStageCount - 1
                if (i != last) {
                    nsX[i] = nsX[last]; nsY[i] = nsY[last]; nsZ[i] = nsZ[last]
                    nsAge[i] = nsAge[last]; nsOverWater[i] = nsOverWater[last]
                    nsStageFlags[i] = nsStageFlags[last]; nsAshAccum[i] = nsAshAccum[last]
                }
                activeNukeStageCount = last
                continue
            }
            nsAge[i] = age
            val x = nsX[i]
            val y = nsY[i]
            val z = nsZ[i]
            val overWater = nsOverWater[i]
            var flags = nsStageFlags[i]

            // Stage 1 (T >= 0.05s): Primary sweeping Mach ground shockwave (full 520px blast span), ionization rim,
            // lofted Wilson condensation dome, and 10-point blast-front heat refraction wave.
            if ((flags and 1) == 0 && age >= 0.05f) {
                flags = flags or 1
                spawn(
                    sprite = SPRITE_CIRCULAR_SHOCK,
                    layer = LAYER_BACK,
                    ease = EASE_SNAP_OUT,
                    x = x, y = y, z = z + 4f,
                    life = 0.96f,
                    wStart = 54f, wEnd = 520f, hStart = 54f, hEnd = 520f,
                    rotDeg = nextFloat() * 360f,
                    r0 = 1.00f, g0 = 0.97f, b0 = 0.88f,
                    r1 = 0.92f, g1 = 0.78f, b1 = 0.56f,
                    alpha = 0.84f,
                )
                spawn(
                    sprite = SPRITE_ENERGY_PLASMA_RING,
                    layer = LAYER_FRONT,
                    ease = EASE_SNAP_OUT,
                    x = x, y = y, z = z + 8f,
                    life = 0.58f,
                    wStart = 42f, wEnd = 315f, hStart = 42f, hEnd = 315f,
                    rotDeg = nextFloat() * 360f,
                    r0 = 0.92f, g0 = 0.97f, b0 = 1.00f,
                    r1 = 1.00f, g1 = 0.62f, b1 = 0.18f,
                    alpha = 0.74f,
                )
                // Primary & upper Wilson atmospheric moisture condensation domes
                spawn(
                    sprite = SPRITE_MIST_SHOCK,
                    layer = LAYER_FRONT,
                    ease = EASE_EASE_OUT,
                    x = x, y = y, z = z + 34f,
                    vz = 18f,
                    life = 1.35f,
                    wStart = 48f, wEnd = 278f, hStart = 32f, hEnd = 176f,
                    rotDeg = 0f,
                    r0 = 0.97f, g0 = 0.98f, b0 = 1.00f,
                    r1 = 0.80f, g1 = 0.84f, b1 = 0.90f,
                    alpha = 0.72f,
                )
                spawn(
                    sprite = SPRITE_MIST_SHOCK,
                    layer = LAYER_FRONT,
                    ease = EASE_EASE_OUT,
                    x = x, y = y, z = z + 56f,
                    vz = 24f,
                    life = 1.10f,
                    wStart = 34f, wEnd = 212f, hStart = 22f, hEnd = 132f,
                    rotDeg = 0f,
                    r0 = 0.95f, g0 = 0.97f, b0 = 1.00f,
                    r1 = 0.76f, g1 = 0.80f, b1 = 0.86f,
                    alpha = 0.56f,
                )
                repeat(10) { k ->
                    val a = k * (TWO_PI / 10f) + nextFloat() * 0.20f
                    registerHeatShimmer(
                        x = x + cos(a) * 78f,
                        y = y + sin(a) * 78f,
                        z = z + 5f,
                        radius = 72f,
                        lifeSec = 0.85f,
                        strength = 0.95f,
                    )
                }
            }

            // Stage 2 (T >= 0.22s): Reflected secondary Mach wave, rolling pyroclastic base-surge skirt,
            // rising incandescent toroidal stem fireballs, ground suction column, and ballistic debris.
            if ((flags and 2) == 0 && age >= 0.22f) {
                flags = flags or 2
                spawn(
                    sprite = SPRITE_CIRCULAR_SHOCK,
                    layer = LAYER_BACK,
                    ease = EASE_EASE_OUT,
                    x = x, y = y, z = z + 3f,
                    life = 1.15f,
                    wStart = 46f, wEnd = 420f, hStart = 46f, hEnd = 420f,
                    rotDeg = nextFloat() * 360f,
                    r0 = 1.00f, g0 = 0.86f, b0 = 0.64f,
                    r1 = 0.62f, g1 = 0.54f, b1 = 0.46f,
                    alpha = 0.62f,
                )
                if (overWater) {
                    spawnGroundDecal(
                        kind = DECAL_WATER_RING,
                        x = x, y = y,
                        life = 2.40f,
                        wStart = 36f, wEnd = 290f,
                        hStart = 22f, hEnd = 180f,
                        rotDeg = 0f,
                        alpha = 0.64f,
                    )
                }
                // Dense 16-sector rolling base-surge skirt
                repeat(16) { k ->
                    val a = k * (TWO_PI / 16f) + randSigned() * 0.14f
                    val spd = 88f + nextFloat() * 72f
                    spawn(
                        sprite = if (overWater) SPRITE_WATER_SPLASH else SPRITE_DUST,
                        layer = LAYER_BACK,
                        ease = EASE_EASE_OUT,
                        x = x + cos(a) * 26f, y = y + sin(a) * 26f, z = 3f,
                        vx = cos(a) * spd, vy = sin(a) * spd, vz = 16f + nextFloat() * 20f,
                        life = 1.95f + nextFloat() * 0.85f,
                        wStart = 28f, wEnd = 82f, hStart = 28f, hEnd = 82f,
                        drag = 1.55f, gravity = 15f,
                        rotDeg = nextFloat() * 360f, rotSpeed = randSigned() * 44f,
                        untinted = overWater,
                        r0 = 0.54f, g0 = 0.40f, b0 = 0.28f,
                        r1 = 0.26f, g1 = 0.23f, b1 = 0.20f,
                        alpha = 0.64f,
                    )
                }
                // Multi-tiered rising incandescent nuclear stem & boiling torus fireballs
                repeat(5) { k ->
                    val a = k * (TWO_PI / 5f) + nextFloat()
                    val rOff = if (k == 0) 0f else 14f + nextFloat() * 10f
                    spawn(
                        sprite = SPRITE_FIREBALL,
                        layer = LAYER_MID,
                        ease = EASE_EASE_OUT,
                        x = x + cos(a) * rOff, y = y + sin(a) * rOff, z = z + 16f + k * 12f,
                        vx = cos(a) * (12f + nextFloat() * 12f),
                        vy = sin(a) * (12f + nextFloat() * 12f),
                        vz = 38f + k * 7f,
                        life = 1.45f + nextFloat() * 0.45f,
                        wStart = 48f + k * 3f, wEnd = 112f + k * 6f,
                        hStart = 48f + k * 3f, hEnd = 112f + k * 6f,
                        drag = 1.00f, gravity = -9f,
                        rotDeg = nextFloat() * 360f, rotSpeed = randSigned() * 20f,
                        untinted = true,
                        alpha = 0.92f,
                    )
                }
                // Vertical charcoal suction stem column drawn up from ground zero
                repeat(6) { k ->
                    val a = k * (TWO_PI / 6f) + randSigned() * 0.25f
                    spawn(
                        sprite = if ((k and 1) == 0) SPRITE_SMOKE_A else SPRITE_SMOKE_B,
                        layer = LAYER_MID,
                        ease = EASE_EASE_OUT,
                        x = x + cos(a) * 14f, y = y + sin(a) * 14f, z = z + 10f + k * 11f,
                        vx = cos(a) * 6f, vy = sin(a) * 6f, vz = 32f + nextFloat() * 18f,
                        life = 2.60f + nextFloat() * 0.90f,
                        wStart = 28f, wEnd = 68f, hStart = 32f, hEnd = 78f,
                        drag = 1.25f, gravity = -4f,
                        rotDeg = nextFloat() * 360f, rotSpeed = randSigned() * 22f,
                        r0 = 0.42f, g0 = 0.20f, b0 = 0.10f,
                        r1 = 0.16f, g1 = 0.15f, b1 = 0.15f,
                        alpha = 0.62f,
                    )
                }
                // High-arcing dark blast debris hurled outward
                if (!overWater) {
                    repeat(10) { k ->
                        val a = k * (TWO_PI / 10f) + randSigned() * 0.24f
                        val spd = 72f + nextFloat() * 115f
                        val debSprite = when (k % 3) {
                            0 -> SPRITE_DEBRIS_A
                            1 -> SPRITE_DEBRIS_B
                            else -> SPRITE_DEBRIS_C
                        }
                        spawn(
                            sprite = debSprite,
                            layer = LAYER_MID,
                            x = x + cos(a) * 18f, y = y + sin(a) * 18f, z = z + 10f,
                            vx = cos(a) * spd, vy = sin(a) * spd, vz = 85f + nextFloat() * 95f,
                            life = 1.35f + nextFloat() * 0.85f,
                            wStart = 9f + nextFloat() * 6f, wEnd = 6f,
                            hStart = 9f + nextFloat() * 6f, hEnd = 6f,
                            drag = 0.45f, gravity = 115f,
                            rotDeg = nextFloat() * 360f, rotSpeed = randSigned() * 280f,
                            r0 = 0.34f, g0 = 0.24f, b0 = 0.18f,
                            r1 = 0.16f, g1 = 0.14f, b1 = 0.13f,
                            alpha = 0.88f,
                        )
                    }
                }
            }

            // Stage 3 (T >= 0.62s): Towering mushroom cap, glowing orange-crimson underbelly,
            // internal toroidal crown fireballs, and stem condensation collar.
            if ((flags and 4) == 0 && age >= 0.62f) {
                flags = flags or 4
                // Crisp high-altitude condensation collar around stem neck
                spawn(
                    sprite = SPRITE_MIST_SHOCK,
                    layer = LAYER_FRONT,
                    ease = EASE_EASE_OUT,
                    x = x, y = y, z = z + 64f,
                    vz = 14f,
                    life = 1.55f,
                    wStart = 58f, wEnd = 224f, hStart = 34f, hEnd = 128f,
                    rotDeg = 0f,
                    r0 = 0.92f, g0 = 0.94f, b0 = 0.96f,
                    r1 = 0.68f, g1 = 0.72f, b1 = 0.76f,
                    alpha = 0.50f,
                )
                // Internal fire-core inside the rolling toroidal cap
                repeat(4) { k ->
                    val a = k * (TWO_PI / 4f) + nextFloat()
                    spawn(
                        sprite = SPRITE_FIREBALL,
                        layer = LAYER_MID,
                        ease = EASE_EASE_OUT,
                        x = x + cos(a) * 20f, y = y + sin(a) * 20f, z = z + 64f + nextFloat() * 18f,
                        vx = cos(a) * 18f, vy = sin(a) * 18f, vz = 22f + nextFloat() * 14f,
                        life = 1.55f + nextFloat() * 0.45f,
                        wStart = 44f, wEnd = 96f, hStart = 44f, hEnd = 96f,
                        drag = 1.15f, gravity = -5f,
                        rotDeg = nextFloat() * 360f, rotSpeed = randSigned() * 18f,
                        untinted = true,
                        alpha = 0.84f,
                    )
                }
                // 8 blazing incandescent underbelly clouds lit from below by the fireball
                repeat(8) { k ->
                    val a = k * (TWO_PI / 8f) + randSigned() * 0.18f
                    val spd = 24f + nextFloat() * 22f
                    spawn(
                        sprite = SPRITE_SMOKE_A,
                        layer = LAYER_MID,
                        ease = EASE_EASE_OUT,
                        x = x + cos(a) * 24f, y = y + sin(a) * 24f, z = z + 56f + nextFloat() * 16f,
                        vx = cos(a) * spd, vy = sin(a) * spd, vz = 18f + nextFloat() * 14f,
                        life = 2.80f + nextFloat() * 0.90f,
                        wStart = 42f, wEnd = 98f, hStart = 42f, hEnd = 98f,
                        drag = 1.20f, gravity = -4.0f,
                        rotDeg = nextFloat() * 360f, rotSpeed = randSigned() * 18f,
                        r0 = 0.86f, g0 = 0.34f, b0 = 0.12f,
                        r1 = 0.24f, g1 = 0.14f, b1 = 0.12f,
                        alpha = 0.68f,
                    )
                }
                // 12 outer dark volcanic charcoal billowing mushroom crown clouds
                repeat(12) { k ->
                    val a = k * (TWO_PI / 12f) + randSigned() * 0.18f
                    val spd = 28f + nextFloat() * 26f
                    spawn(
                        sprite = if ((k and 1) == 0) SPRITE_SMOKE_B else SPRITE_SMOKE_A,
                        layer = LAYER_FRONT,
                        ease = EASE_EASE_OUT,
                        x = x + cos(a) * 28f, y = y + sin(a) * 28f, z = z + 72f + nextFloat() * 24f,
                        vx = cos(a) * spd, vy = sin(a) * spd, vz = 16f + nextFloat() * 14f,
                        life = 3.50f + nextFloat() * 1.15f,
                        wStart = 46f, wEnd = 112f, hStart = 46f, hEnd = 112f,
                        drag = 1.25f, gravity = -3.0f,
                        rotDeg = nextFloat() * 360f, rotSpeed = randSigned() * 15f,
                        r0 = 0.28f, g0 = 0.21f, b0 = 0.18f,
                        r1 = 0.14f, g1 = 0.13f, b1 = 0.13f,
                        alpha = 0.60f,
                    )
                }
            }

            // Stage 4 (T >= 1.45s): High-altitude anvil cap billow + lingering ground-zero heat distortion.
            if ((flags and 8) == 0 && age >= 1.45f) {
                flags = flags or 8
                repeat(6) { k ->
                    val a = k * (TWO_PI / 6f) + randSigned() * 0.25f
                    val spd = 16f + nextFloat() * 18f
                    spawn(
                        sprite = SPRITE_SMOKE_B,
                        layer = LAYER_FRONT,
                        ease = EASE_EASE_OUT,
                        x = x + cos(a) * 34f, y = y + sin(a) * 34f, z = z + 94f + nextFloat() * 24f,
                        vx = cos(a) * spd, vy = sin(a) * spd, vz = 10f + nextFloat() * 8f,
                        life = 3.80f + nextFloat() * 1.20f,
                        wStart = 58f, wEnd = 132f, hStart = 54f, hEnd = 122f,
                        drag = 1.30f, gravity = -1.5f,
                        rotDeg = nextFloat() * 360f, rotSpeed = randSigned() * 10f,
                        r0 = 0.22f, g0 = 0.19f, b0 = 0.18f,
                        r1 = 0.12f, g1 = 0.12f, b1 = 0.12f,
                        alpha = 0.50f,
                    )
                }
                registerHeatShimmer(x, y, z + 12f, radius = 88f, lifeSec = 2.40f, strength = 0.65f)
            }

            // Stage 5 (T = 0.90s .. 6.40s): Drifting radioactive glowing embers & fallout ash over ground zero.
            if (age in 0.90f..6.40f) {
                nsAshAccum[i] += dt
                if (nsAshAccum[i] >= 0.14f) {
                    nsAshAccum[i] -= 0.14f
                    repeat(3) {
                        val a = nextFloat() * TWO_PI
                        val r = nextFloat() * 118f
                        spawn(
                            sprite = SPRITE_SPARK_FLECK,
                            layer = LAYER_FRONT,
                            x = x + cos(a) * r, y = y + sin(a) * r, z = z + 10f + nextFloat() * 86f,
                            vx = 12f + randSigned() * 20f, vy = -4f + randSigned() * 16f, vz = 10f + nextFloat() * 18f,
                            life = 1.35f + nextFloat() * 0.85f,
                            wStart = 3.4f, wEnd = 1.1f, hStart = 3.4f, hEnd = 1.1f,
                            drag = 0.78f, gravity = 14f,
                            rotDeg = nextFloat() * 360f, rotSpeed = randSigned() * 120f,
                            r0 = 1.00f, g0 = 0.64f, b0 = 0.18f,
                            r1 = 0.56f, g1 = 0.16f, b1 = 0.05f,
                            alpha = 0.86f,
                        )
                    }
                }
            }

            nsStageFlags[i] = flags
            i++
        }
    }

    private fun pushAmbientFxEvent(kind: Int, x: Float, y: Float, z: Float, vx: Float, vy: Float, extra: Float) {
        if (!WorldGraphicsEnhancements.isEnhancedWorldRenderingEnabled() ||
            !WorldGraphicsEnhancements.combatParticlesEnabled()
        ) return
        val w = ffWrite.get()
        if (w - ffRead.get() >= FACTORY_FX_SIZE) return
        val idx = w and FACTORY_FX_MASK
        ffKind[idx] = kind
        ffX[idx] = x; ffY[idx] = y; ffZ[idx] = z
        ffVx[idx] = vx; ffVy[idx] = vy; ffExtra[idx] = extra
        ffWrite.lazySet(w + 1)
    }

    private fun emitTrailSmoke(
        x: Float, y: Float, z: Float,
        r: Float, g: Float, b: Float,
        s0: Float, s1: Float, lifeSec: Float, alpha: Float,
    ) {
        spawn(
            sprite = SPRITE_SMOKE_B,
            layer = LAYER_BACK,
            ease = EASE_EASE_OUT,
            x = x + randSigned() * 1.5f,
            y = y + randSigned() * 1.5f,
            z = z,
            vx = randSigned() * 6f,
            vy = randSigned() * 6f,
            vz = 4f + nextFloat() * 5f,
            life = lifeSec,
            wStart = s0,
            wEnd = s1,
            hStart = s0,
            hEnd = s1,
            drag = 1.8f,
            gravity = -2.5f,
            rotDeg = nextFloat() * 360f,
            rotSpeed = randSigned() * 36f,
            r0 = r, g0 = g, b0 = b,
            r1 = r * 0.65f, g1 = g * 0.65f, b1 = b * 0.65f,
            alpha = alpha,
        )
    }

    private fun emitTrailEmber(x: Float, y: Float, z: Float, r: Float, g: Float, b: Float, size: Float, lifeSec: Float) {
        spawn(
            sprite = SPRITE_SPARK_FLECK,
            layer = LAYER_FRONT,
            x = x + randSigned() * 1.5f,
            y = y + randSigned() * 1.5f,
            z = z,
            vx = randSigned() * 16f,
            vy = randSigned() * 16f,
            life = lifeSec,
            wStart = size,
            wEnd = 1.2f,
            hStart = size,
            hEnd = 1.2f,
            drag = 2.8f,
            gravity = 38f,
            rotDeg = nextFloat() * 360f,
            rotSpeed = randSigned() * 180f,
            r0 = r, g0 = g, b0 = b,
            r1 = 0.72f, g1 = 0.14f, b1 = 0.03f,
            alpha = 0.80f,
        )
    }

    private fun emitElectricSpark(x: Float, y: Float, z: Float, argb: Int) {
        resolveRgbInto(argb, 0.34f, 0.84f, 1.0f)
        val r = tmpR; val g = tmpG; val b = tmpB
        val a = nextFloat() * TWO_PI
        val spd = 38f + nextFloat() * 62f
        spawn(
            sprite = SPRITE_LONG_STREAK,
            layer = LAYER_FRONT,
            x = x + randSigned() * 2.5f,
            y = y + randSigned() * 2.5f,
            z = z + randSigned() * 2f,
            vx = cos(a) * spd,
            vy = sin(a) * spd,
            life = 0.12f + nextFloat() * 0.06f,
            wStart = 1.8f,
            wEnd = 0.7f,
            hStart = 7.0f,
            hEnd = 2.4f,
            drag = 5.0f,
            alignVel = true,
            r0 = r, g0 = g, b0 = b,
            r1 = r * 0.45f, g1 = g * 0.45f, b1 = b * 0.45f,
            alpha = 0.80f,
        )
    }

    // -------------------------------------------------------------------------
    // Pool Allocation & Physics Integration
    // -------------------------------------------------------------------------

    private fun spawn(
        sprite: Int,
        layer: Int,
        ease: Int = EASE_LINEAR,
        x: Float,
        y: Float,
        z: Float,
        vx: Float = 0f,
        vy: Float = 0f,
        vz: Float = 0f,
        life: Float,
        wStart: Float,
        wEnd: Float,
        hStart: Float,
        hEnd: Float,
        anchorYRatio: Float = 0.5f,
        dirRad: Float = 0f,
        drag: Float = 0f,
        gravity: Float = 0f,
        rotDeg: Float = 0f,
        rotSpeed: Float = 0f,
        alignVel: Boolean = false,
        untinted: Boolean = false,
        r0: Float = 1f,
        g0: Float = 1f,
        b0: Float = 1f,
        r1: Float = r0,
        g1: Float = g0,
        b1: Float = b0,
        alpha: Float = 1f,
    ) {
        val idx = if (activeCount < MAX_PARTICLES) {
            activeCount++
        } else {
            var oldestIdx = 0
            var oldestRatio = -1f
            val scan = minOf(activeCount, 40)
            for (k in 0 until scan) {
                val ratio = age[k] / this.life[k]
                if (ratio > oldestRatio) {
                    oldestRatio = ratio
                    oldestIdx = k
                }
            }
            oldestIdx
        }
        px[idx] = x; py[idx] = y; pz[idx] = z
        this.vx[idx] = vx; this.vy[idx] = vy; this.vz[idx] = vz
        age[idx] = 0f
        this.life[idx] = life.coerceAtLeast(0.03f)
        this.wStart[idx] = wStart; this.wEnd[idx] = wEnd
        this.hStart[idx] = hStart; this.hEnd[idx] = hEnd
        this.anchorY[idx] = anchorYRatio
        this.dirRadArr[idx] = dirRad
        this.drag[idx] = drag; this.gravity[idx] = gravity
        this.rotDeg[idx] = rotDeg; this.rotSpeed[idx] = rotSpeed
        rStart[idx] = r0.coerceIn(0f, 1f); gStart[idx] = g0.coerceIn(0f, 1f); bStart[idx] = b0.coerceIn(0f, 1f)
        rEnd[idx] = r1.coerceIn(0f, 1f); gEnd[idx] = g1.coerceIn(0f, 1f); bEnd[idx] = b1.coerceIn(0f, 1f)
        baseAlpha[idx] = alpha.coerceIn(0f, 1f)
        spriteKind[idx] = sprite; easeMode[idx] = ease; layerIdx[idx] = layer
        this.alignVel[idx] = alignVel
        this.untinted[idx] = untinted
    }

    private fun spawnGroundDecal(
        kind: Int, x: Float, y: Float, life: Float,
        wStart: Float, wEnd: Float, hStart: Float, hEnd: Float,
        rotDeg: Float, alpha: Float,
        vx: Float = 0f, vy: Float = 0f,
    ) {
        val idx = if (activeDecalCount < MAX_GROUND_DECALS) {
            activeDecalCount++
        } else {
            var oldest = 0
            var bestRatio = -1f
            for (k in 0 until activeDecalCount) {
                val ratio = dAge[k] / dLife[k]
                if (ratio > bestRatio) { bestRatio = ratio; oldest = k }
            }
            oldest
        }
        dx[idx] = x; dy[idx] = y; dVx[idx] = vx; dVy[idx] = vy
        dAge[idx] = 0f; dLife[idx] = life.coerceAtLeast(0.2f)
        dWStart[idx] = wStart; dWEnd[idx] = wEnd; dHStart[idx] = hStart; dHEnd[idx] = hEnd
        dRotDeg[idx] = rotDeg; dAlpha[idx] = alpha.coerceIn(0f, 1f); dKind[idx] = kind
    }

    private fun stepParticles(dt: Float) {
        var i = 0
        while (i < activeCount) {
            val nextAge = age[i] + dt
            if (nextAge >= life[i]) {
                val last = activeCount - 1
                if (i != last) copyParticle(last, i)
                activeCount = last
                continue
            }
            age[i] = nextAge
            val d = drag[i]
            val damp = if (d > 0f) {
                val x = d * dt
                1f / (1f + x * (1f + 0.5f * x))
            } else {
                1f
            }
            vx[i] *= damp; vy[i] *= damp
            vz[i] = vz[i] * damp - gravity[i] * dt
            px[i] += vx[i] * dt; py[i] += vy[i] * dt
            val nextZ = pz[i] + vz[i] * dt
            if (nextZ < 0f && vz[i] < 0f) {
                pz[i] = 0f
                val k = spriteKind[i]
                if (k == SPRITE_SHELL_CASING) {
                    if (abs(vz[i]) < 16f) {
                        // Shell casing settles cleanly on the ground until fade-out!
                        vz[i] = 0f; vx[i] = 0f; vy[i] = 0f; rotSpeed[i] = 0f
                    } else {
                        vz[i] = -vz[i] * 0.34f
                        vx[i] *= 0.48f
                        vy[i] *= 0.48f
                        rotSpeed[i] *= 0.38f
                    }
                } else if (k == SPRITE_DEBRIS_A || k == SPRITE_DEBRIS_B || k == SPRITE_DEBRIS_C || k == SPRITE_SPARK_FLECK) {
                    val impactVz = -vz[i]
                    vz[i] = impactVz * 0.30f; vx[i] *= 0.55f; vy[i] *= 0.55f; rotSpeed[i] *= 0.45f
                    // Hot shrapnel splinter sparks crisply when striking the ground at speed!
                    if (k == SPRITE_DEBRIS_B && impactVz > 48f && activeCount < MAX_PARTICLES - 8 && nextFloat() < 0.55f) {
                        val sa = nextFloat() * TWO_PI
                        spawn(
                            sprite = SPRITE_SPARK_FLECK,
                            layer = LAYER_FRONT,
                            x = px[i], y = py[i], z = 1f,
                            vx = cos(sa) * 28f, vy = sin(sa) * 28f, vz = 24f + nextFloat() * 24f,
                            life = 0.18f, wStart = 2.0f, wEnd = 0.6f, hStart = 2.0f, hEnd = 0.6f,
                            drag = 3.0f, gravity = 140f,
                            r0 = 1.0f, g0 = 0.76f, b0 = 0.22f, r1 = 0.78f, g1 = 0.20f, b1 = 0.04f,
                            alpha = 0.80f,
                        )
                    }
                } else {
                    vz[i] = 0f
                }
            } else {
                pz[i] = nextZ
            }
            if (!alignVel[i] && rotSpeed[i] != 0f) rotDeg[i] += rotSpeed[i] * dt
            i++
        }
    }

    private fun stepGroundDecals(dt: Float) {
        var i = 0
        while (i < activeDecalCount) {
            val nextAge = dAge[i] + dt
            if (nextAge >= dLife[i]) {
                val last = activeDecalCount - 1
                if (i != last) {
                    dx[i] = dx[last]; dy[i] = dy[last]; dVx[i] = dVx[last]; dVy[i] = dVy[last]
                    dAge[i] = dAge[last]; dLife[i] = dLife[last]
                    dWStart[i] = dWStart[last]; dWEnd[i] = dWEnd[last]
                    dHStart[i] = dHStart[last]; dHEnd[i] = dHEnd[last]
                    dRotDeg[i] = dRotDeg[last]; dAlpha[i] = dAlpha[last]; dKind[i] = dKind[last]
                }
                activeDecalCount = last
                continue
            }
            if (dVx[i] != 0f || dVy[i] != 0f) {
                val damp = 1f / (1f + 1.8f * dt)
                dVx[i] *= damp; dVy[i] *= damp
                dx[i] += dVx[i] * dt; dy[i] += dVy[i] * dt
            }
            dAge[i] = nextAge
            i++
        }
    }

    private fun copyParticle(from: Int, to: Int) {
        px[to] = px[from]; py[to] = py[from]; pz[to] = pz[from]
        vx[to] = vx[from]; vy[to] = vy[from]; vz[to] = vz[from]
        age[to] = age[from]; life[to] = life[from]
        wStart[to] = wStart[from]; wEnd[to] = wEnd[from]; hStart[to] = hStart[from]; hEnd[to] = hEnd[from]
        anchorY[to] = anchorY[from]; dirRadArr[to] = dirRadArr[from]
        drag[to] = drag[from]; gravity[to] = gravity[from]
        rotDeg[to] = rotDeg[from]; rotSpeed[to] = rotSpeed[from]
        rStart[to] = rStart[from]; gStart[to] = gStart[from]; bStart[to] = bStart[from]
        rEnd[to] = rEnd[from]; gEnd[to] = gEnd[from]; bEnd[to] = bEnd[from]
        baseAlpha[to] = baseAlpha[from]
        spriteKind[to] = spriteKind[from]; easeMode[to] = easeMode[from]; layerIdx[to] = layerIdx[from]
        alignVel[to] = alignVel[from]; untinted[to] = untinted[from]
    }

    // -------------------------------------------------------------------------
    // Stage B.2 (Worker Thread): Bake World-Space Render Snapshot & Light Cluster
    // -------------------------------------------------------------------------

    private fun bakeRenderSnapshot(feed: VfxFrameFeed, out: VfxRenderSnapshot) {
        out.generation = feed.generation
        out.mapIdentity = feed.mapIdentity
        out.builtNanos = System.nanoTime()
        out.totalActiveParticles = activeCount
        out.totalActiveDecals = activeDecalCount
        out.totalActiveHeatShimmers = activeHeatShimmerCount
        out.totalActiveScorchZones = activeScorchZoneCount

        val viewLeft = feed.viewLeft
        val viewTop = feed.viewTop
        val viewRight = feed.viewRight
        val viewBottom = feed.viewBottom
        // Generous world-space margin so fast camera panning between async bakes never clips edges!
        val cullMargin = 160f
        val minX = viewLeft - cullMargin
        val maxX = viewRight + cullMargin
        val minY = viewTop - cullMargin
        val maxY = viewBottom + cullMargin

        if (feed.combatParticlesEnabled) {
            // 1. Bake ground decals.
            var dOut = 0
            for (i in 0 until activeDecalCount) {
                val wx = dx[i]
                val wy = dy[i]
                val maxDim = maxOf(dWStart[i], dWEnd[i], dHStart[i], dHEnd[i])
                if (wx + maxDim < minX || wx - maxDim > maxX || wy + maxDim < minY || wy - maxDim > maxY) continue
                val t = (dAge[i] / dLife[i]).coerceIn(0f, 1f)
                val kind = dKind[i]
                val eased = when (kind) {
                    DECAL_WATER_RING, DECAL_BOW_WAVE -> easeSnapOut(t)
                    DECAL_WAKE_FOAM, DECAL_OIL_SLICK -> 1f - (1f - t) * (1f - t)
                    else -> t
                }
                val w = dWStart[i] + (dWEnd[i] - dWStart[i]) * eased
                val h = dHStart[i] + (dHEnd[i] - dHStart[i]) * eased
                if (w < 1f || h < 1f) continue
                val fade = when (kind) {
                    DECAL_SCORCH -> {
                        val fadeIn = (t / 0.04f).coerceIn(0f, 1f)
                        val fadeT = ((t - 0.55f) / 0.45f).coerceIn(0f, 1f)
                        fadeIn * (1f - fadeT * fadeT)
                    }
                    DECAL_CRATER_3D -> {
                        val fadeIn = (t / 0.03f).coerceIn(0f, 1f)
                        val fadeT = ((t - 0.65f) / 0.35f).coerceIn(0f, 1f)
                        fadeIn * (1f - fadeT * fadeT)
                    }
                    DECAL_TREAD_MARK -> {
                        val fadeIn = (t / 0.05f).coerceIn(0f, 1f)
                        val fadeT = ((t - 0.50f) / 0.50f).coerceIn(0f, 1f)
                        fadeIn * (1f - fadeT * fadeT)
                    }
                    DECAL_OIL_SLICK -> {
                        val fadeIn = (t / 0.14f).coerceIn(0f, 1f)
                        val fadeT = ((t - 0.55f) / 0.45f).coerceIn(0f, 1f)
                        fadeIn * (1f - fadeT * fadeT)
                    }
                    DECAL_BOW_WAVE, DECAL_WAKE_FOAM -> {
                        val fadeIn = (t / 0.14f).coerceIn(0f, 1f)
                        val inv = 1f - t
                        fadeIn * inv * inv
                    }
                    else -> {
                        val fadeIn = (t / 0.10f).coerceIn(0f, 1f)
                        val inv = 1f - t
                        fadeIn * inv * (0.20f + 0.80f * sqrt(inv))
                    }
                }
                val alphaByte = (dAlpha[i] * fade * 255f).toInt().coerceIn(0, 255)
                if (alphaByte < 3) continue
                out.dWorldX[dOut] = wx
                out.dWorldY[dOut] = wy
                out.dW[dOut] = w
                out.dH[dOut] = h
                out.dAngleDeg[dOut] = dRotDeg[i]
                out.dAlpha[dOut] = alphaByte
                out.dKind[dOut] = kind
                dOut++
            }
            out.decalCount = dOut

            // 2. Bake particles strictly ordered Back -> Mid -> Front in world coordinates!
            var countBack = 0
            var countMid = 0
            var countFront = 0
            for (i in 0 until activeCount) {
                val wx = px[i]
                val wy = py[i] - pz[i]
                if (wx < minX || wx > maxX || wy < minY || wy > maxY) continue
                when (layerIdx[i]) {
                    LAYER_BACK -> bucketBack[countBack++] = i
                    LAYER_MID -> bucketMid[countMid++] = i
                    else -> bucketFront[countFront++] = i
                }
            }
            var pOut = 0
            for (pass in LAYER_BACK..LAYER_FRONT) {
                val bucket: IntArray
                val bCount: Int
                when (pass) {
                    LAYER_BACK -> { bucket = bucketBack; bCount = countBack }
                    LAYER_MID -> { bucket = bucketMid; bCount = countMid }
                    else -> { bucket = bucketFront; bCount = countFront }
                }
                for (bi in 0 until bCount) {
                    val i = bucket[bi]
                    val t = (age[i] / life[i]).coerceIn(0f, 1f)
                    val eased = when (easeMode[i]) {
                        EASE_SNAP_OUT -> easeSnapOut(t)
                        EASE_EASE_OUT -> 1f - (1f - t) * (1f - t)
                        else -> t
                    }
                    val w = wStart[i] + (wEnd[i] - wStart[i]) * eased
                    val h = hStart[i] + (hEnd[i] - hStart[i]) * eased
                    if (w < 0.8f || h < 0.8f) continue

                    val kind = spriteKind[i]
                    val alphaByte = (baseAlpha[i] * computeParticleAlpha(kind, t) * 255f).toInt().coerceIn(0, 255)
                    if (alphaByte < 3) continue

                    var wx = px[i]
                    var wy = py[i] - pz[i]
                    var drawH = h
                    val angleDeg = if (alignVel[i]) {
                        val vxi = vx[i]
                        val vyi = vy[i]
                        val speedSq = vxi * vxi + vyi * vyi
                        val speed = if (speedSq > 2.25f || kind == SPRITE_LONG_STREAK) sqrt(speedSq) else 0f
                        if (kind == SPRITE_LONG_STREAK) {
                            drawH = h * (speed / 155f).coerceIn(0.45f, 1.65f)
                        }
                        if (speedSq > 2.25f) atan2(vyi, vxi) * RAD_TO_DEG + 90f else rotDeg[i]
                    } else if (kind == SPRITE_SOFT_GLOW) {
                        0f
                    } else {
                        rotDeg[i]
                    }

                    val aY = anchorY[i]
                    if (abs(aY - 0.5f) > 0.005f) {
                        val forwardOffset = (aY - 0.5f) * drawH
                        val dRad = dirRadArr[i]
                        wx += cos(dRad) * forwardOffset
                        wy += sin(dRad) * forwardOffset
                    }

                    var shAlpha = 0
                    if (kind == SPRITE_SHELL_CASING && pz[i] > 0.6f) {
                        val shScale = (1f - (pz[i] / 50f).coerceIn(0f, 0.45f))
                        val computed = ((alphaByte * 0.68f) * shScale).toInt().coerceIn(0, 180)
                        if (computed >= 4) {
                            shAlpha = computed
                            out.pShadowWorldX[pOut] = px[i] + 1.2f
                            out.pShadowWorldY[pOut] = py[i] + 1.2f
                            out.pShadowW[pOut] = w * 0.92f * shScale
                            out.pShadowH[pOut] = h * 0.72f * shScale
                        }
                    }

                    val untint = untinted[i]
                    val argb = if (untint) {
                        (alphaByte shl 24) or 0x00FFFFFF
                    } else {
                        val r8 = (lerp(rStart[i], rEnd[i], t).coerceIn(0f, 1f) * 255f + 0.5f).toInt()
                        val g8 = (lerp(gStart[i], gEnd[i], t).coerceIn(0f, 1f) * 255f + 0.5f).toInt()
                        val b8 = (lerp(bStart[i], bEnd[i], t).coerceIn(0f, 1f) * 255f + 0.5f).toInt()
                        (alphaByte shl 24) or (r8 shl 16) or (g8 shl 8) or b8
                    }

                    out.pWorldX[pOut] = wx
                    out.pWorldY[pOut] = wy
                    out.pW[pOut] = w
                    out.pH[pOut] = drawH
                    out.pAngleDeg[pOut] = angleDeg
                    out.pSpriteCode[pOut] = resolveSpriteCode(kind, t)
                    out.pColorArgb[pOut] = argb
                    out.pUntinted[pOut] = untint
                    out.pShadowAlpha[pOut] = shAlpha
                    pOut++
                }
            }
            out.particleCount = pOut

            // 3. Bake hot barrel overheat glows & publish tracked barrel keys for next frame's extractor.
            var bOut = 0
            var keyOut = 0
            for (i in 0 until activeHotBarrelCount) {
                val uid = hbUnitId[i]
                if (uid == Long.MIN_VALUE) continue
                if (keyOut < VfxRenderSnapshot.MAX_SNAP_BARRELS) {
                    out.trackedBarrelUnitIds[keyOut] = uid
                    out.trackedBarrelTurretIdx[keyOut] = hbTurret[i]
                    keyOut++
                }
                val heat = hbHeat[i]
                if (heat < 0.22f || !hbHasPose[i]) continue
                val mx = hbLastX[i]
                val sy = hbLastY[i] - hbLastZ[i]
                if (mx < minX || mx > maxX || sy < minY || sy > maxY) continue
                val angleRad = hbLastAngleRad[i]
                val dirX = cos(angleRad)
                val dirY = sin(angleRad)
                val hNorm = ((heat - 0.22f) / 0.78f).coerceIn(0f, 1f)
                val sleeveLen = hbBarrelLen[i] * (0.58f + hNorm * 0.42f)
                val sleeveW = (if (hbHeavy[i]) 4.8f else 3.4f) + hNorm * (if (hbHeavy[i]) 2.4f else 1.6f)
                val cg = if (hNorm < 0.50f) lerp(0.14f, 0.38f, hNorm * 2f) else lerp(0.38f, 0.74f, (hNorm - 0.50f) * 2f)
                val cb = if (hNorm < 0.60f) 0.04f else lerp(0.04f, 0.24f, (hNorm - 0.60f) / 0.40f)
                val sleeveAlpha = (hNorm * (if (hbHeavy[i]) 175f else 148f)).toInt().coerceIn(0, 195)
                if (sleeveAlpha < 8 && hNorm <= 0.35f) continue
                out.bWorldX[bOut] = mx - dirX * (sleeveLen * 0.44f)
                out.bWorldY[bOut] = sy - dirY * (sleeveLen * 0.44f)
                out.bW[bOut] = sleeveW
                out.bH[bOut] = sleeveLen
                out.bAngleDeg[bOut] = angleRad * RAD_TO_DEG + 90f
                out.bColorArgb[bOut] = packArgb(sleeveAlpha, 1.0f, cg, cb)
                if (hNorm > 0.35f) {
                    out.bTipAlpha[bOut] = (((hNorm - 0.35f) / 0.65f) * 115f).toInt().coerceIn(0, 125)
                    out.bTipWorldX[bOut] = mx
                    out.bTipWorldY[bOut] = sy
                    out.bTipSize[bOut] = (if (hbHeavy[i]) 6.0f else 4.2f) + hNorm * 3.8f
                    out.bTipColorArgb[bOut] = packArgb(
                        out.bTipAlpha[bOut], 1.0f, lerp(0.45f, 0.85f, hNorm), lerp(0.08f, 0.38f, hNorm),
                    )
                } else {
                    out.bTipAlpha[bOut] = 0
                }
                bOut++
            }
            out.barrelCount = bOut
            out.trackedBarrelKeyCount = keyOut

            // 4. Bake immediate charge weapon cores.
            var cOut = 0
            val skipNativeOrbs = feed.hdChargeOrbsActive
            for (i in 0 until feed.chargeCount) {
                if (skipNativeOrbs && feed.chHasNativeOrb[i]) continue
                val progress = feed.chProgress[i]
                val smoothP = progress * progress * (3f - 2f * progress)
                out.cWorldX[cOut] = feed.chX[i]
                out.cWorldY[cOut] = feed.chY[i] - feed.chZ[i]
                out.cGlowSize[cOut] = 4.5f + smoothP * 6.5f
                out.cGlowAlpha[cOut] = (smoothP * 115f).toInt().coerceIn(0, 255)
                if (progress >= 0.40f) {
                    out.cGlintSize[cOut] = 3.0f + smoothP * 5.0f
                    out.cGlintAlpha[cOut] = ((progress - 0.35f) / 0.65f * 155f).toInt().coerceIn(0, 255)
                } else {
                    out.cGlintAlpha[cOut] = 0
                }
                cOut++
            }
            out.chargeCount = cOut

            // 5. Bake Pass-1 live flamethrower thermal jackets + Pass-2 lingering scorch heat shimmers!
            var sOut = 0
            for (i in 0 until feed.projCount) {
                if (sOut >= VfxRenderSnapshot.MAX_SNAP_SHIMMERS) break
                val pf = feed.pFlags[i]
                if ((pf and VfxFrameFeed.PFLAG_FLAME_UNIT) == 0) continue
                val timeAlive = feed.pTimeAlive[i]
                val ageT = (timeAlive / 54f).coerceIn(0f, 1f)
                val isHeavyFlame = (pf and VfxFrameFeed.PFLAG_HEAVY_FLAME) != 0
                val fadeIn = (timeAlive / 3.5f).coerceIn(0.35f, 1f)
                val fadeOut = 1f - ((ageT - 0.70f) / 0.30f).coerceIn(0f, 1f)
                val alphaByte = (fadeIn * fadeOut * (if (isHeavyFlame) 156f else 138f)).toInt().coerceIn(0, 175)
                if (alphaByte < 8) continue
                val envW = lerp(48f, if (isHeavyFlame) 104f else 88f, ageT)
                val riseOffset = 5f + ageT * 10f
                out.sWorldX[sOut] = feed.pX[i]
                out.sWorldY[sOut] = (feed.pY[i] - feed.pZ[i]) - riseOffset
                out.sW[sOut] = envW
                out.sH[sOut] = envW * 1.18f
                out.sAlpha[sOut] = alphaByte
                sOut++
            }
            for (i in 0 until activeHeatShimmerCount) {
                if (sOut >= VfxRenderSnapshot.MAX_SNAP_SHIMMERS) break
                val wx = hsX[i]
                val wy = hsY[i] - hsZ[i]
                val r = hsRadius[i]
                if (wx + r * 1.5f < minX || wx - r * 1.5f > maxX || wy + r * 1.5f < minY || wy - r * 1.5f > maxY) continue
                val t = (hsAge[i] / hsLife[i]).coerceIn(0f, 1f)
                val fadeIn = (t / 0.14f).coerceIn(0f, 1f)
                val fadeOut = 1f - ((t - 0.38f) / 0.62f).coerceIn(0f, 1f)
                val alphaByte = (hsStrength[i] * fadeIn * fadeOut * 145f).toInt().coerceIn(0, 165)
                if (alphaByte < 8) continue
                out.sWorldX[sOut] = wx
                out.sWorldY[sOut] = wy
                out.sW[sOut] = r * (1.75f + t * 0.55f)
                out.sH[sOut] = r * (2.05f + t * 0.68f)
                out.sAlpha[sOut] = alphaByte
                sOut++
            }
            out.shimmerCount = sOut

            // 6. Publish active orange-explosion suppression ring.
            var supOut = 0
            for (i in 0 until SUPPRESSED_ORANGE_SLOTS) {
                val dtAge = workerVisualTime - supTime[i]
                if (dtAge < 0f || dtAge > 0.65f) continue
                out.supX[supOut] = supX[i]
                out.supY[supOut] = supY[i]
                out.supAgeSec[supOut] = dtAge
                supOut++
            }
            out.suppressedCount = supOut
        } else {
            out.decalCount = 0
            out.particleCount = 0
            out.barrelCount = 0
            out.trackedBarrelKeyCount = 0
            out.chargeCount = 0
            out.shimmerCount = 0
            out.suppressedCount = 0
        }

        // 7. Cluster top-6 world-space dynamic lights completely off-thread!
        if (feed.dynamicLightsEnabled) {
            clusterDynamicLightsIntoSnapshot(feed, out)
            out.dynamicLightsValid = true
        } else {
            out.lightCount = 0
            out.dynamicLightsValid = false
        }
    }

    private fun clusterDynamicLightsIntoSnapshot(feed: VfxFrameFeed, out: VfxRenderSnapshot) {
        var count = 0
        val minX = feed.viewLeft
        val maxX = feed.viewRight
        val minY = feed.viewTop
        val maxY = feed.viewBottom

        fun submitLight(wx: Float, wy: Float, h: Float, radius: Float, intensity: Float, r: Float, g: Float, b: Float) {
            if (!wx.isFinite() || !wy.isFinite() || intensity <= 0.02f || radius <= 4f) return
            val screenY = wy - h.coerceAtLeast(0f)
            val margin = radius * 1.15f
            if (wx < minX - margin || wx > maxX + margin || screenY < minY - margin || screenY > maxY + margin) return
            for (k in 0 until count) {
                val ddx = out.lWorldX[k] - wx
                val ddy = out.lScreenWorldY[k] - screenY
                if (ddx * ddx + ddy * ddy <= wlMergeRadiusSq) {
                    val oldI = out.lIntensity[k]
                    val combinedI = (oldI + intensity * 0.30f).coerceAtMost(0.92f)
                    val combinedR = maxOf(out.lRadius[k], radius)
                    val blend = (intensity / (oldI + intensity)).coerceIn(0.15f, 0.55f)
                    out.lRadius[k] = combinedR
                    out.lIntensity[k] = combinedI
                    out.lR[k] = out.lR[k] + (r - out.lR[k]) * blend
                    out.lG[k] = out.lG[k] + (g - out.lG[k]) * blend
                    out.lB[k] = out.lB[k] + (b - out.lB[k]) * blend
                    wlScores[k] = combinedI * combinedR
                    return
                }
            }
            val score = intensity * radius
            var slot = count
            if (slot < WORLD_MAX_DYNAMIC_LIGHTS) {
                count = slot + 1
            } else {
                var weakest = 0
                var weakestScore = wlScores[0]
                for (k in 1 until WORLD_MAX_DYNAMIC_LIGHTS) {
                    if (wlScores[k] < weakestScore) {
                        weakestScore = wlScores[k]
                        weakest = k
                    }
                }
                if (score <= weakestScore) return
                slot = weakest
            }
            out.lWorldX[slot] = wx
            out.lScreenWorldY[slot] = screenY
            out.lHeight[slot] = h
            out.lRadius[slot] = radius
            out.lIntensity[slot] = intensity.coerceAtMost(0.92f)
            out.lR[slot] = r.coerceIn(0f, 1.5f)
            out.lG[slot] = g.coerceIn(0f, 1.5f)
            out.lB[slot] = b.coerceIn(0f, 1.5f)
            wlScores[slot] = score
        }

        // Active nuclear detonations cast a battlefield-wide multi-phase flash and molten afterglow.
        for (i in 0 until activeNukeStageCount) {
            val age = nsAge[i]
            val nx = nsX[i]
            val ny = nsY[i]
            val nz = nsZ[i]
            when {
                age < 0.26f -> {
                    val t = age / 0.26f
                    submitLight(
                        wx = nx,
                        wy = ny,
                        h = nz + 36f + t * 24f,
                        radius = 480f + t * 200f,
                        intensity = 0.92f,
                        r = 1.32f + t * 0.14f,
                        g = 1.40f - t * 0.18f,
                        b = 1.48f - t * 0.68f,
                    )
                }
                age < 1.95f -> {
                    val t = (age - 0.26f) / 1.69f
                    submitLight(
                        wx = nx,
                        wy = ny,
                        h = nz + 60f + t * 54f,
                        radius = 540f - t * 200f,
                        intensity = 0.90f * (1f - t * 0.42f),
                        r = 1.42f - t * 0.16f,
                        g = 0.90f - t * 0.42f,
                        b = 0.30f - t * 0.20f,
                    )
                }
                age < 6.40f -> {
                    val t = (age - 1.95f) / 4.45f
                    val pulse = 0.88f + 0.12f * sin(age * 7.2f)
                    val fade = (1f - t) * (1f - t)
                    submitLight(
                        wx = nx,
                        wy = ny,
                        h = nz + 18f,
                        radius = 330f - t * 180f,
                        intensity = 0.50f * fade * pulse,
                        r = 1.18f,
                        g = 0.36f * (1f - t * 0.45f),
                        b = 0.08f,
                    )
                }
            }
        }
        for (i in 0 until feed.lightFxCount) {
            submitLight(
                feed.lfxX[i], feed.lfxY[i], feed.lfxZ[i],
                feed.lfxRadius[i], feed.lfxIntensity[i],
                feed.lfxR[i], feed.lfxG[i], feed.lfxB[i],
            )
        }
        for (i in 0 until feed.projCount) {
            val pf = feed.pFlags[i]
            if ((pf and VfxFrameFeed.PFLAG_LIGHT_SOURCE) == 0) continue
            val radius: Float
            val intensity: Float
            when {
                (pf and VfxFrameFeed.PFLAG_NUKE) != 0 -> {
                    tmpR = 1.0f; tmpG = 0.72f; tmpB = 0.24f
                    radius = 165f; intensity = 0.72f
                }
                (pf and VfxFrameFeed.PFLAG_LIGHTNING) != 0 -> {
                    resolveLightColorWorker(feed.pColor[i], 0.35f, 0.82f, 1.0f)
                    radius = 96f; intensity = 0.46f
                }
                (pf and (VfxFrameFeed.PFLAG_BEAM or VfxFrameFeed.PFLAG_DRAW_LINE)) != 0 -> {
                    resolveLightColorWorker(feed.pColor[i], 0.48f, 0.84f, 1.0f)
                    radius = 88f; intensity = 0.42f
                }
                else -> {
                    resolveLightColorWorker(feed.pColor[i], 1.0f, 0.64f, 0.20f)
                    radius = (42f + feed.pAreaRadius[i] * 0.42f).coerceIn(46f, 96f)
                    intensity = 0.24f
                }
            }
            submitLight(feed.pX[i], feed.pY[i], feed.pZ[i], radius, intensity, tmpR, tmpG, tmpB)
        }
        for (i in 0 until feed.chargeCount) {
            val progress = feed.chProgress[i]
            if (progress < 0.28f) continue
            submitLight(
                feed.chX[i], feed.chY[i], feed.chZ[i],
                radius = 22f + progress * 24f,
                intensity = 0.12f + progress * progress * 0.28f,
                r = 0.42f + progress * 0.35f,
                g = 0.86f + progress * 0.12f,
                b = 1.0f,
            )
        }
        out.lightCount = count
    }

    private fun resolveLightColorWorker(argb: Int, fallbackR: Float, fallbackG: Float, fallbackB: Float) {
        val r = ((argb ushr 16) and 0xff) / 255f
        val g = ((argb ushr 8) and 0xff) / 255f
        val b = (argb and 0xff) / 255f
        val maxCh = maxOf(r, maxOf(g, b))
        if (maxCh < 0.12f) {
            tmpR = fallbackR; tmpG = fallbackG; tmpB = fallbackB
            return
        }
        val norm = 1f / maxCh
        tmpR = r * norm
        tmpG = g * norm
        tmpB = b * norm
    }

    // -------------------------------------------------------------------------
    // Stage C (GL Thread): Lock-Free Snapshot Rendering (Zero Physics, Zero Batch Breaks)
    // -------------------------------------------------------------------------

    private fun renderSnapshotParticles(
        graphics: GraphicsEngine,
        atlas: BitmapOrTexture,
        snap: VfxRenderSnapshot,
        viewLeft: Float,
        viewTop: Float,
        viewRight: Float,
        viewBottom: Float,
    ) {
        val count = snap.particleCount
        if (count <= 0) return
        val margin = 96f
        val minX = viewLeft - margin
        val maxX = viewRight + margin
        val minY = viewTop - margin
        val maxY = viewBottom + margin

        for (i in 0 until count) {
            val wx = snap.pWorldX[i]
            val wy = snap.pWorldY[i]
            if (wx < minX || wx > maxX || wy < minY || wy > maxY) continue

            val shAlpha = snap.pShadowAlpha[i]
            if (shAlpha > 0) {
                if (spritePaint.colorFilter != null) spritePaint.setColorFilter(null)
                val shColor = (shAlpha shl 24) or 0x00FFFFFF
                if (spritePaint.color != shColor) spritePaint.setColor(shColor)
                drawSpriteCentered(
                    graphics, atlas, WorldCombatVfxSprites.CASING_SHADOW,
                    snap.pShadowWorldX[i] - viewLeft, snap.pShadowWorldY[i] - viewTop,
                    snap.pShadowW[i], snap.pShadowH[i], snap.pAngleDeg[i],
                )
            }

            applyParticleTintPaint(spritePaint, snap.pColorArgb[i], snap.pUntinted[i], androidTintLookup)
            val code = snap.pSpriteCode[i]
            val src = if (code in spriteRectTable.indices) spriteRectTable[code] else WorldCombatVfxSprites.SOFT_GLOW
            drawSpriteCentered(
                graphics, atlas, src,
                wx - viewLeft, wy - viewTop,
                snap.pW[i], snap.pH[i], snap.pAngleDeg[i],
            )
        }
        if (spritePaint.colorFilter != null) spritePaint.setColorFilter(null)
        spritePaint.setColor(-1)
    }

    private fun renderSnapshotBarrels(
        graphics: GraphicsEngine,
        atlas: BitmapOrTexture,
        snap: VfxRenderSnapshot,
        viewLeft: Float,
        viewTop: Float,
        viewRight: Float,
        viewBottom: Float,
    ) {
        val count = snap.barrelCount
        if (count <= 0) return
        val margin = 56f
        val minX = viewLeft - margin
        val maxX = viewRight + margin
        val minY = viewTop - margin
        val maxY = viewBottom + margin

        for (i in 0 until count) {
            val wx = snap.bWorldX[i]
            val wy = snap.bWorldY[i]
            if (wx < minX || wx > maxX || wy < minY || wy > maxY) continue
            val argb = snap.bColorArgb[i]
            if (((argb ushr 24) and 0xFF) >= 8) {
                applyParticleTintPaint(spritePaint, argb, untinted = false, androidTintLookup)
                drawSpriteCentered(
                    graphics, atlas, WorldCombatVfxSprites.BARREL_HEAT_GLOW,
                    wx - viewLeft, wy - viewTop,
                    snap.bW[i], snap.bH[i], snap.bAngleDeg[i],
                )
            }
            if (snap.bTipAlpha[i] >= 8) {
                applyParticleTintPaint(spritePaint, snap.bTipColorArgb[i], untinted = false, androidTintLookup)
                val sz = snap.bTipSize[i]
                drawSpriteCentered(
                    graphics, atlas, WorldCombatVfxSprites.SOFT_GLOW,
                    snap.bTipWorldX[i] - viewLeft, snap.bTipWorldY[i] - viewTop,
                    sz, sz, 0f,
                )
            }
        }
        if (spritePaint.colorFilter != null) spritePaint.setColorFilter(null)
        spritePaint.setColor(-1)
    }

    private fun renderSnapshotCharges(
        graphics: GraphicsEngine,
        atlas: BitmapOrTexture,
        snap: VfxRenderSnapshot,
        viewLeft: Float,
        viewTop: Float,
        viewRight: Float,
        viewBottom: Float,
    ) {
        val count = snap.chargeCount
        if (count <= 0) return
        val margin = 48f
        val minX = viewLeft - margin
        val maxX = viewRight + margin
        val minY = viewTop - margin
        val maxY = viewBottom + margin

        for (i in 0 until count) {
            val wx = snap.cWorldX[i]
            val wy = snap.cWorldY[i]
            if (wx < minX || wx > maxX || wy < minY || wy > maxY) continue
            val sx = wx - viewLeft
            val sy = wy - viewTop
            val glowAlpha = snap.cGlowAlpha[i]
            if (glowAlpha >= 4) {
                val glowArgb = (glowAlpha shl 24) or 0x0052CCFF
                applyParticleTintPaint(spritePaint, glowArgb, untinted = false, androidTintLookup)
                val glowSize = snap.cGlowSize[i]
                drawSpriteCentered(graphics, atlas, WorldCombatVfxSprites.SOFT_GLOW, sx, sy, glowSize, glowSize, 0f)
            }
            val glintAlpha = snap.cGlintAlpha[i]
            if (glintAlpha >= 4) {
                val glintArgb = (glintAlpha shl 24) or 0x00C2F0FF
                applyParticleTintPaint(spritePaint, glintArgb, untinted = false, androidTintLookup)
                val glintSize = snap.cGlintSize[i]
                drawSpriteCentered(graphics, atlas, WorldCombatVfxSprites.OPTICAL_FLARE, sx, sy, glintSize, glintSize, 0f)
            }
        }
        if (spritePaint.colorFilter != null) spritePaint.setColorFilter(null)
        spritePaint.setColor(-1)
    }

    private fun computeParticleAlpha(kind: Int, t: Float): Float = when (kind) {
        SPRITE_FIREBALL -> 1f - ((t - 0.82f) / 0.18f).coerceIn(0f, 1f)
        SPRITE_ENERGY_PLASMA_BURST, SPRITE_FLAME_PLUME, SPRITE_FLAME_TONGUE -> {
            val fadeIn = (t / 0.08f).coerceIn(0f, 1f)
            val inv = 1f - t
            fadeIn * inv * (0.35f + 0.65f * sqrt(inv))
        }
        SPRITE_SMOKE_A, SPRITE_SMOKE_B, SPRITE_DUST -> {
            val fadeIn = (t / 0.12f).coerceIn(0f, 1f)
            val inv = 1f - t
            fadeIn * inv * (0.50f + 0.50f * sqrt(inv))
        }
        SPRITE_MUZZLE_FAN, SPRITE_IMPULSE_ARC, SPRITE_MUZZLE_CORE, SPRITE_OPTICAL_FLARE -> {
            val inv = 1f - t
            inv * sqrt(inv)
        }
        SPRITE_ELLIPTICAL_SHOCK, SPRITE_MIST_SHOCK, SPRITE_SHOCK_CRESCENT, SPRITE_CIRCULAR_SHOCK,
        SPRITE_ENERGY_PLASMA_RING, SPRITE_LIGHTNING_CORONA_RING, SPRITE_HEX_SHIELD_RIPPLE,
        SPRITE_SONIC_BOOM_CONE -> {
            val fadeIn = (t / 0.06f).coerceIn(0f, 1f)
            val inv = 1f - t
            fadeIn * inv * (0.30f + 0.70f * sqrt(inv))
        }
        SPRITE_LIGHTNING_BURST_A, SPRITE_LIGHTNING_ARC_BOLT -> {
            val inv = 1f - t
            if (t < 0.25f) 1.0f else inv * (0.38f + 0.62f * sqrt(inv)) / 0.75f
        }
        SPRITE_LIGHTNING_BURST_B -> {
            val rise = (t / 0.16f).coerceIn(0f, 1f)
            val inv = 1f - t
            rise * inv * (0.36f + 0.64f * sqrt(inv))
        }
        SPRITE_DEBRIS_A, SPRITE_DEBRIS_B, SPRITE_DEBRIS_C -> 1f - ((t - 0.68f) / 0.32f).coerceIn(0f, 1f)
        SPRITE_SHELL_CASING -> {
            val fadeIn = (t / 0.04f).coerceIn(0f, 1f)
            fadeIn * (1f - ((t - 0.76f) / 0.24f).coerceIn(0f, 1f))
        }
        else -> {
            val inv = 1f - t
            inv * (0.30f + 0.70f * sqrt(inv))
        }
    }

    /** Draws sprite ALWAYS centered on `(cx, cy)` so rotation pivot is 100% exact on Desktop & Android. */
    private fun drawSpriteCentered(
        graphics: GraphicsEngine,
        atlas: BitmapOrTexture,
        src: Rect,
        cx: Float,
        cy: Float,
        w: Float,
        h: Float,
        angleDeg: Float,
    ) {
        val hw = w * 0.5f
        val hh = h * 0.5f
        drawDest.set(cx - hw, cy - hh, cx + hw, cy + hh)
        if (abs(angleDeg) > 0.25f) {
            graphics.saveMatrix()
            graphics.rotate(angleDeg, cx, cy)
            graphics.drawImage(atlas, src, drawDest, spritePaint)
            graphics.restoreMatrix()
        } else {
            graphics.drawImage(atlas, src, drawDest, spritePaint)
        }
    }

    private fun resolveSpriteCode(kind: Int, t: Float): Int = when (kind) {
        SPRITE_FIREBALL -> (t * WorldCombatVfxSprites.FIREBALL_FRAMES.size).toInt().coerceIn(0, 7)
        SPRITE_MUZZLE_FAN -> 8
        SPRITE_IMPULSE_ARC -> 9
        SPRITE_ELLIPTICAL_SHOCK -> 10
        SPRITE_MIST_SHOCK -> 11
        SPRITE_SHOCK_CRESCENT -> 12
        SPRITE_CIRCULAR_SHOCK -> 13
        SPRITE_SMOKE_A -> 14
        SPRITE_SMOKE_B -> 15
        SPRITE_DUST -> 16
        SPRITE_WATER_SPLASH -> 17
        SPRITE_OPTICAL_FLARE -> 18
        SPRITE_SOFT_GLOW -> 19
        SPRITE_MUZZLE_CORE -> 20
        SPRITE_CHARGE_VORTEX -> 21
        SPRITE_LONG_STREAK -> 22
        SPRITE_SPARK_FLECK -> 23
        SPRITE_DEBRIS_A -> 24
        SPRITE_DEBRIS_B -> 25
        SPRITE_DEBRIS_C -> 26
        SPRITE_SHELL_CASING -> 27
        SPRITE_ENERGY_PLASMA_BURST -> 28
        SPRITE_ENERGY_PLASMA_RING -> 29
        SPRITE_FLAME_PLUME -> 30
        SPRITE_FLAME_TONGUE -> 31
        SPRITE_LIGHTNING_BURST_A -> 32
        SPRITE_LIGHTNING_BURST_B -> 33
        SPRITE_LIGHTNING_ARC_BOLT -> 34
        SPRITE_LIGHTNING_CORONA_RING -> 35
        SPRITE_HEX_SHIELD_RIPPLE -> 36
        SPRITE_SONIC_BOOM_CONE -> 37
        else -> 19
    }

    private fun packArgb(alphaByte: Int, r: Float, g: Float, b: Float): Int {
        val a = alphaByte.coerceIn(0, 255)
        val r8 = (r.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
        val g8 = (g.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
        val b8 = (b.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
        return (a shl 24) or (r8 shl 16) or (g8 shl 8) or b8
    }

    // -------------------------------------------------------------------------
    // Math, Color & Cross-Platform Tinting Helpers
    // -------------------------------------------------------------------------

    private fun getTintFilterArgb(argb: Int): ColorFilter? {
        val r5 = ((argb ushr 19) and 0x1F)
        val g5 = ((argb ushr 11) and 0x1F)
        val b5 = ((argb ushr 3) and 0x1F)
        if (r5 == 31 && g5 == 31 && b5 == 31) return null
        val key = (r5 shl 10) or (g5 shl 5) or b5
        val slot = (key * 2654435761L).toInt() ushr 24
        if (filterKeys[slot] == key) {
            filterValues[slot]?.let { return it }
        }
        val r8 = (r5 * 255) / 31
        val g8 = (g5 * 255) / 31
        val b8 = (b5 * 255) / 31
        val mul = (0xFF shl 24) or (r8 shl 16) or (g8 shl 8) or b8
        val created = LightingColorFilter(mul, 0)
        filterKeys[slot] = key
        filterValues[slot] = created
        return created
    }

    private fun easeSnapOut(t: Float): Float {
        val inv = 1f - t
        return 1f - inv * inv * inv
    }

    private fun resolveRgbInto(argb: Int, fallbackR: Float, fallbackG: Float, fallbackB: Float) {
        val a = (argb ushr 24) and 0xFF
        val r = ((argb ushr 16) and 0xFF) / 255f
        val g = ((argb ushr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        val luma = r * 0.299f + g * 0.587f + b * 0.114f
        if (a < 32 || luma < 0.08f || (r > 0.96f && g > 0.96f && b > 0.96f)) {
            tmpR = fallbackR; tmpG = fallbackG; tmpB = fallbackB
        } else {
            tmpR = r; tmpG = g; tmpB = b
        }
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    private fun nextFloat(): Float {
        var x = rngState
        x = x xor (x shl 13)
        x = x xor (x ushr 17)
        x = x xor (x shl 5)
        rngState = x
        return (x ushr 8).toFloat() / 16777216f
    }

    private fun randSigned(): Float = nextFloat() * 2f - 1f
}
