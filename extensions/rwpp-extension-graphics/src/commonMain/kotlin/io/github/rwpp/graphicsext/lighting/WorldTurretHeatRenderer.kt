/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphicsext.lighting

import android.graphics.LightingColorFilter
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import com.corrodinggames.rts.game.Projectile
import com.corrodinggames.rts.game.map.Map as NativeMap
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.buildings.turrets.Turret as BuildingTurret
import com.corrodinggames.rts.game.units.custom.CustomUnit
import com.corrodinggames.rts.game.units.land.ExperimentalHoverTank
import com.corrodinggames.rts.game.units.land.HeavyTank
import com.corrodinggames.rts.game.units.land.LaserTank
import com.corrodinggames.rts.game.units.land.MammothTank
import com.corrodinggames.rts.game.units.land.MegaTank
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.render.BitmapOrTexture
import com.corrodinggames.rts.gameFramework.render.GraphicsEngine
import io.github.rwpp.graphicsext.textures.WorldHdTextures
import java.util.concurrent.atomic.AtomicIntegerArray
import java.util.concurrent.atomic.AtomicLongArray
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Mindustry-style per-turret & per-fixed-barrel progressive thermal/charge heat overlay renderer.
 *
 * Unlike generic oval stickers, each weapon turret and fixed-barrel unit maps 1:1 to a dedicated
 * shape-exact `-heat` texture (`rwpp/hd_heat/<sprite>_heat.png`) aligned directly to that weapon's
 * physical barrels, cooling vents, muzzle brake ports, emitter ribs, or Tesla coils.
 *
 * Heat intensity is driven progressively by BOTH:
 * 1. Live firing heat accumulation (rapid-fire cannons/miniguns/flak/flamethrowers stack heat smoothly
 *    from warm cherry-red -> molten orange -> incandescent yellow-white bore & cooling vents), AND
 * 2. Live native turret charging progress (`turret.warmupTimer / getTurretWarmup(idx)`), so charging
 *    weapons (Laser Tank, Heavy Interceptor, Modular Spider Artillery, Mammoth Tank, Lightning Turrets,
 *    Experimental Gunship) visibly build up progressive coil/barrel heat before discharge.
 *
 * Purely client-side visual overlay — zero simulation state mutation.
 */
internal object WorldTurretHeatRenderer {
    internal enum class HeatPalette {
        THERMAL,
        LASER_RED,
        PLASMA_CYAN,
        HOVER_GREEN,
        LIGHTNING_BLUE,
    }

    internal enum class WarmupHeatMode {
        NONE,
        CHARGE,
        SPINUP,
    }

    private class FiringScope {
        var depth: Int = 0
        val unitIds = LongArray(8)
        val turretIndices = IntArray(8)
    }

    internal data class HeatOverlaySpec(
        val spriteBase: String,
        val resourcePath: String,
        val palette: HeatPalette,
        val isFixedBody: Boolean = false,
    )

    private class LoadedHeatEntry(
        val spec: HeatOverlaySpec,
        @Volatile var texture: BitmapOrTexture? = null,
        @Volatile var loadFailed: Boolean = false,
        val fullSrc: Rect = Rect(),
    )

    private const val MAX_HEAT_SLOTS = 512
    private const val PENDING_CAPACITY = 256
    private const val CAPTURED_PROJ_SLOTS = 512
    private const val CAPTURED_PROJ_MASK = CAPTURED_PROJ_SLOTS - 1
    private const val LUT_STEPS = 32
    private const val VISIBLE_HEAT_THRESHOLD = 0.045f
    private const val CORE_STAGE_THRESHOLD = 0.38f

    // Curated catalog of all 62 dedicated shape-exact MDT per-turret & fixed-weapon `-heat` overlays.
    internal val specs: List<HeatOverlaySpec> = listOf(
        // Tanks & Land Vehicles (Rotatable Turrets)
        spec("tank1_turret", HeatPalette.THERMAL),
        spec("tank2_turret", HeatPalette.THERMAL),
        spec("heavy_tank_turret", HeatPalette.THERMAL),
        spec("mega_tank_turret", HeatPalette.THERMAL),
        spec("experimental_tank_turret", HeatPalette.THERMAL),
        HeatOverlaySpec(
            spriteBase = "v115_experimental_tank_barrel",
            resourcePath = "rwpp/hd_heat/experimental_tank_turret_heat.png",
            palette = HeatPalette.THERMAL,
        ),
        spec("experimental_hovertank_turret", HeatPalette.HOVER_GREEN),
        spec("laser_tank_turrent", HeatPalette.LASER_RED),
        spec("v115_laser_tank_barrel", HeatPalette.LASER_RED),
        spec("plasma_tank_turret", HeatPalette.PLASMA_CYAN),
        spec("mammoth_tank_turret", HeatPalette.LIGHTNING_BLUE),
        spec("v115_mammoth_tank_coil", HeatPalette.LIGHTNING_BLUE),
        spec("v115_heavy_artillery_turret", HeatPalette.THERMAL),
        spec("exp_spider_turret2", HeatPalette.THERMAL),

        // Stationary Defense Turrets
        spec("turret_top", HeatPalette.THERMAL),
        spec("turret_top_l2", HeatPalette.THERMAL),
        spec("turret_top_l3", HeatPalette.THERMAL),
        spec("turret_top_artillery", HeatPalette.THERMAL),
        spec("v115_turret_top_artillery_l2", HeatPalette.THERMAL),
        spec("turret_top_cannon", HeatPalette.THERMAL),
        spec("turret_top_flame", HeatPalette.THERMAL),
        spec("v115_turret_top_lightning", HeatPalette.LIGHTNING_BLUE),
        spec("v115_turret_top_lightning_l2", HeatPalette.LIGHTNING_BLUE),
        spec("anti_air_top", HeatPalette.THERMAL),
        spec("anti_air_top_l2", HeatPalette.THERMAL),
        spec("v115_anti_air_top_l3", HeatPalette.PLASMA_CYAN),
        spec("anti_air_top_flakgun", HeatPalette.THERMAL),
        spec("v115_anti_air_top_flakgun", HeatPalette.THERMAL),

        // Naval Turrets
        spec("battle_ship_turret", HeatPalette.THERMAL),
        spec("battle_ship2_turret", HeatPalette.THERMAL),
        spec("battle_ship_t2_turret", HeatPalette.THERMAL),
        spec("ship_scout_turret", HeatPalette.THERMAL),
        spec("naval_aa_flakgun", HeatPalette.THERMAL),
        spec("exp_carrier_flakgun", HeatPalette.THERMAL),
        spec("robot_crab_turret", HeatPalette.THERMAL),

        // Shared / Experimental / Air / Mech Rotatable Turrets
        spec("aa_beam_turret", HeatPalette.HOVER_GREEN),
        spec("shared_exp_turret2", HeatPalette.THERMAL),
        spec("shared_exp_turret3", HeatPalette.THERMAL),
        spec("shared_large_turret", HeatPalette.THERMAL),
        spec("shared_mega_tank_turret", HeatPalette.THERMAL),
        spec("shared_mega_tank_turret2", HeatPalette.PLASMA_CYAN),
        spec("shared_small_laser_turret", HeatPalette.LASER_RED),
        spec("shared_small_laser_turret_t2", HeatPalette.LASER_RED),
        spec("shared_turret_large_laser", HeatPalette.LASER_RED),
        spec("shared_turret_main", HeatPalette.THERMAL),
        spec("shared_turret_missile", HeatPalette.THERMAL),
        spec("mech_artillery_turret", HeatPalette.THERMAL),
        spec("mech_bunker_turret", HeatPalette.THERMAL),
        spec("mech_small_turret", HeatPalette.THERMAL),
        spec("mech_small_turret2", HeatPalette.THERMAL),
        spec("interceptor_turret", HeatPalette.PLASMA_CYAN),
        spec("heavy_interceptor_turret", HeatPalette.PLASMA_CYAN),

        // Fixed-Barrel Units (weapon baked into body sprite)
        spec("artillery1", HeatPalette.THERMAL, isFixedBody = true),
        spec("artillery2", HeatPalette.THERMAL, isFixedBody = true),
        spec("v115_artillery_3f", HeatPalette.THERMAL, isFixedBody = true),
        spec("hover_tank", HeatPalette.HOVER_GREEN, isFixedBody = true),
        spec("heavy_hover_tank", HeatPalette.HOVER_GREEN, isFixedBody = true),
        spec("mech_small_gun", HeatPalette.THERMAL, isFixedBody = true),
        spec("mech_large_minigun", HeatPalette.THERMAL, isFixedBody = true),
        spec("mech_large_artillery", HeatPalette.THERMAL, isFixedBody = true),
        spec("mech_large_laser", HeatPalette.LASER_RED, isFixedBody = true),
        spec("mech_large_flame", HeatPalette.THERMAL, isFixedBody = true),
        spec("mech_large_lightning", HeatPalette.LIGHTNING_BLUE, isFixedBody = true),
    )

    private fun spec(base: String, palette: HeatPalette, isFixedBody: Boolean = false) =
        HeatOverlaySpec(base, "rwpp/hd_heat/${base}_heat.png", palette, isFixedBody)

    private val turretEntriesByBase: Map<String, LoadedHeatEntry> =
        specs.filter { !it.isFixedBody }.associate { it.spriteBase to LoadedHeatEntry(it) }

    private val bodyEntriesByBase: Map<String, LoadedHeatEntry> =
        specs.filter { it.isFixedBody }.associate { it.spriteBase to LoadedHeatEntry(it) }

    // Pre-computed quantized blackbody & energy color filter LUTs (zero per-frame allocations).
    private val outerFilterLut: Array<Array<LightingColorFilter>> =
        Array(HeatPalette.entries.size) { pIdx ->
            val pal = HeatPalette.entries[pIdx]
            Array(LUT_STEPS) { step ->
                val t = step / (LUT_STEPS - 1).toFloat()
                LightingColorFilter(computeOuterStageRgb(pal, t), 0)
            }
        }

    private val coreFilterLut: Array<Array<LightingColorFilter>> =
        Array(HeatPalette.entries.size) { pIdx ->
            val pal = HeatPalette.entries[pIdx]
            Array(LUT_STEPS) { step ->
                val t = step / (LUT_STEPS - 1).toFloat()
                LightingColorFilter(computeCoreStageRgb(pal, t), 0)
            }
        }

    // Read-only firing-turret scope + wait-free projectile->turret capture ring for Java units that
    // spawn projectiles via Projectile.createProjectile(unit, x, y) (which leaves turretNumber == -1).
    private val firingScope: ThreadLocal<FiringScope> = ThreadLocal.withInitial { FiringScope() }
    private val capturedProjIds = AtomicLongArray(CAPTURED_PROJ_SLOTS).apply {
        for (i in 0 until CAPTURED_PROJ_SLOTS) set(i, Long.MIN_VALUE)
    }
    private val capturedProjTurret = AtomicIntegerArray(CAPTURED_PROJ_SLOTS)

    // Thread-safe pending firing-heat queue populated by WorldCombatParticles worker & drained on render thread.
    private val pendingLock = Any()
    private val pendingUnitId = LongArray(PENDING_CAPACITY)
    private val pendingTurret = IntArray(PENDING_CAPACITY)
    private val pendingHeatAdd = FloatArray(PENDING_CAPACITY)
    private val pendingCoolRate = FloatArray(PENDING_CAPACITY)
    private var pendingCount = 0

    // Render-thread open-addressed live firing heat pool keyed by (unitId, turretIdx).
    private val slotUnitId = LongArray(MAX_HEAT_SLOTS) { Long.MIN_VALUE }
    private val slotTurret = IntArray(MAX_HEAT_SLOTS)
    private val slotHeat = FloatArray(MAX_HEAT_SLOTS)
    private val slotCoolRate = FloatArray(MAX_HEAT_SLOTS)
    private val slotLastUpdateTime = FloatArray(MAX_HEAT_SLOTS) { -10f }

    private var activeMap: NativeMap? = null
    private var lastSyncTime: Float = -10f
    private var activeSlotCount: Int = 0

    private val heatPaint = Paint().apply {
        setAntiAlias(true)
        setFilterBitmap(true)
    }
    private val scratchSrc = Rect()
    private val scratchDst = RectF()

    internal fun clear() {
        synchronized(pendingLock) {
            pendingCount = 0
        }
        for (i in 0 until CAPTURED_PROJ_SLOTS) {
            capturedProjIds.set(i, Long.MIN_VALUE)
            capturedProjTurret.set(i, -1)
        }
        slotUnitId.fill(Long.MIN_VALUE)
        slotTurret.fill(0)
        slotHeat.fill(0f)
        slotCoolRate.fill(0f)
        slotLastUpdateTime.fill(-10f)
        activeSlotCount = 0
        activeMap = null
        lastSyncTime = -10f
    }

    internal fun beginFiringTurretScope(unitId: Long, turretIndex: Int) {
        val scope = firingScope.get()
        val d = scope.depth
        if (d < scope.unitIds.size) {
            scope.unitIds[d] = unitId
            scope.turretIndices[d] = turretIndex
        }
        scope.depth = d + 1
    }

    internal fun endFiringTurretScope() {
        val scope = firingScope.get()
        if (scope.depth > 0) {
            scope.depth--
        }
    }

    internal fun onProjectileCreated(proj: Projectile, source: OrderableUnit) {
        val scope = firingScope.get()
        val d = scope.depth
        if (d <= 0) return
        val top = (d - 1).coerceAtMost(scope.unitIds.size - 1)
        if (scope.unitIds[top] != source.id) return
        val turretIdx = scope.turretIndices[top]
        if (turretIdx < 0) return
        recordCapturedProjectileTurret(proj.id, turretIdx)
    }

    internal fun recordCapturedProjectileTurret(projId: Long, turretIdx: Int) {
        if (projId == 0L || projId == Long.MIN_VALUE || turretIdx < 0) return
        val slot = ((projId xor (projId ushr 16)).toInt()) and CAPTURED_PROJ_MASK
        // Write turret index before publishing projId so concurrent readers see a consistent pair.
        capturedProjTurret.set(slot, turretIdx)
        capturedProjIds.set(slot, projId)
    }

    internal fun lookupCapturedProjectileTurret(projId: Long): Int {
        if (projId == 0L || projId == Long.MIN_VALUE) return -1
        val slot = ((projId xor (projId ushr 16)).toInt()) and CAPTURED_PROJ_MASK
        if (capturedProjIds.get(slot) != projId) return -1
        val turretIdx = capturedProjTurret.get(slot)
        return if (capturedProjIds.get(slot) == projId) turretIdx else -1
    }

    /**
     * Resolves the true firing turret index for a projectile without ever blindly coalescing
     * unknown / multi-turret projectiles onto turret 0.
     */
    internal fun resolveAuthoritativeTurretIndex(proj: Projectile, source: OrderableUnit?): Int {
        if (source == null) return -1
        val tCount = source.turretCount
        if (tCount <= 0) return -1

        val direct = proj.turretNumber.toInt()
        if (direct in 0 until tCount) return direct

        val captured = lookupCapturedProjectileTurret(proj.id)
        if (captured in 0 until tCount) return captured

        val parent = proj.parentTurretNumber
        if (parent in 0 until tCount) return parent

        // Only single-turret Java units may safely fall back to turret 0; CustomUnit turret shots
        // always populate proj.turretNumber via createProjectileWithTurretNumber, so -1 means a
        // non-turret/sub-projectile event.
        return if (tCount == 1 && source !is CustomUnit) 0 else -1
    }

    /**
     * HeavyTank and MegaTank have only one cannon turret (0), but when targeting air units they
     * launch a ballistic AA missile from the hull center `(x, y)` instead of the cannon barrel.
     */
    internal fun isHullSecondaryMissile(proj: Projectile, source: OrderableUnit?): Boolean =
        (source is HeavyTank || source is MegaTank) && proj.ballistic

    /**
     * Walks attachment/link parents from an invisible firing barrel to find a visible non-shooting
     * turret mount (e.g., Experimental Carrier AA flak pivot, Heavy AA Ship, Flak/AA turrets,
     * Missile Tank, Heavy Missile Mech). Returns -1 if no such visible mount exists.
     */
    internal fun resolveVisibleParentTurret(unit: OrderableUnit, turretIdx: Int): Int {
        val tCount = unit.turretCount
        if (turretIdx !in 0 until tCount) return -1
        if (unit is BuildingTurret) {
            return if (turretIdx != 0 && unit.getTurretImage(0) != null) 0 else -1
        }
        if (unit is CustomUnit) {
            val templates = unit.meta?.turretTemplates ?: return -1
            var cur = turretIdx
            repeat(4) {
                if (cur !in templates.indices) return -1
                val tmpl = templates[cur] ?: return -1
                val parent = when {
                    tmpl.attachedToTurretIndex in templates.indices && tmpl.attachedToTurretIndex != cur ->
                        tmpl.attachedToTurretIndex
                    tmpl.linkedTurretIndex in templates.indices && tmpl.linkedTurretIndex != cur ->
                        tmpl.linkedTurretIndex
                    else -> -1
                }
                if (parent < 0) return -1
                val parentTmpl = templates[parent]
                if (parentTmpl != null && !parentTmpl.canAttack && unit.getTurretImage(parent) != null) {
                    return parent
                }
                cur = parent
            }
            return -1
        }
        var cur = turretIdx
        repeat(4) {
            val parent = unit.getLinkedTurretIndex(cur)
            if (parent !in 0 until tCount || parent == cur) return -1
            if (unit.getTurretImage(parent) != null) return parent
            cur = parent
        }
        return -1
    }

    /**
     * Resolves which turret index should visually heat up when [rawTurretIdx] fires:
     * - Vanilla Java building turrets (`Turret`, `AntiAirTurret`) only draw turret 0 in `drawTurretTop()`.
     * - Visible rotatable turrets always heat ONLY themselves (never their base mount or siblings).
     * - Invisible slave barrels attached to a visible non-shooting mount transfer heat to that mount.
     * - Unattached invisible barrels keep their own index (consumed by fixed-body overlays when applicable,
     *   and ignored by unrelated visible turrets).
     */
    internal fun resolveHeatTargetTurretIndex(unit: OrderableUnit, rawTurretIdx: Int): Int {
        val tCount = unit.turretCount
        if (rawTurretIdx !in 0 until tCount) return -1
        if (unit is BuildingTurret) return 0
        if (unit.getTurretImage(rawTurretIdx) != null) return rawTurretIdx
        val visibleParent = resolveVisibleParentTurret(unit, rawTurretIdx)
        return if (visibleParent >= 0) visibleParent else rawTurretIdx
    }

    /**
     * Distinguishes real charging / spin-up weapons from staggered-salvo delay timers and nano/build
     * turrets, which also use `warmup > 0` in Rusted Warfare.
     */
    internal fun classifyWarmupHeatMode(unit: OrderableUnit, turretIdx: Int): WarmupHeatMode {
        val tCount = unit.turretCount
        if (turretIdx !in 0 until tCount) return WarmupHeatMode.NONE
        val warmup = unit.getTurretWarmup(turretIdx)
        if (warmup <= 1.5f) return WarmupHeatMode.NONE

        if (unit is CustomUnit) {
            val templates = unit.meta?.turretTemplates ?: return WarmupHeatMode.NONE
            val tmpl = templates.getOrNull(turretIdx) ?: return WarmupHeatMode.NONE
            if (!tmpl.canAttack) return WarmupHeatMode.NONE
            if (tmpl.warmupNoReset) return WarmupHeatMode.SPINUP
            if (tmpl.chargeEffectImage != null) return WarmupHeatMode.CHARGE
            return WarmupHeatMode.NONE
        }

        return when (unit) {
            is LaserTank, is MammothTank, is ExperimentalHoverTank ->
                if (turretIdx == 0) WarmupHeatMode.CHARGE else WarmupHeatMode.NONE
            else -> WarmupHeatMode.NONE
        }
    }

    internal fun isMuzzleChargeOrbTurret(unit: OrderableUnit, turretIdx: Int): Boolean {
        if (classifyWarmupHeatMode(unit, turretIdx) != WarmupHeatMode.CHARGE) return false
        return unit.getTurretWarmup(turretIdx) >= 25f && unit.getTurretDamage(turretIdx) > 0.1f
    }

    internal fun isFixedBodyWeaponTurret(unit: OrderableUnit, turretIdx: Int): Boolean {
        val tCount = unit.turretCount
        if (turretIdx !in 0 until tCount) return false
        if (unit.getTurretImage(turretIdx) != null) return false
        if (resolveVisibleParentTurret(unit, turretIdx) >= 0) return false
        if (unit is CustomUnit) {
            val templates = unit.meta?.turretTemplates ?: return false
            val tmpl = templates.getOrNull(turretIdx) ?: return false
            return tmpl.canAttack
        }
        return unit.turretCanAttack(turretIdx)
    }

    internal fun onMemoryPressure(aggressive: Boolean) {
        val isAndroid = runCatching { !GameEngine.isDesktopVersion() }.getOrDefault(false)
        if (!isAndroid && !aggressive) return
        for (entry in turretEntriesByBase.values) {
            synchronized(entry) {
                entry.texture = null
                entry.loadFailed = false
            }
        }
        for (entry in bodyEntriesByBase.values) {
            synchronized(entry) {
                entry.texture = null
                entry.loadFailed = false
            }
        }
    }

    /**
     * Thread-safe firing heat impulse feed called whenever a unit fires a shot.
     * Multiple rapid shots stack heat smoothly toward 1.0 so sustained fire glows visibly brighter & hotter.
     */
    internal fun enqueueShotHeat(
        unitId: Long,
        turretIdx: Int,
        heatAdd: Float,
        cooldownSec: Float,
    ) {
        if (unitId == 0L || unitId == Long.MIN_VALUE || turretIdx < 0 || heatAdd <= 0f) return
        val coolRate = (1.65f / cooldownSec.coerceIn(0.6f, 6.0f))
        synchronized(pendingLock) {
            if (pendingCount < PENDING_CAPACITY) {
                val idx = pendingCount++
                pendingUnitId[idx] = unitId
                pendingTurret[idx] = turretIdx
                pendingHeatAdd[idx] = heatAdd.coerceIn(0.04f, 1.0f)
                pendingCoolRate[idx] = coolRate
            }
        }
    }

    /**
     * Called at RETURN of `com.corrodinggames.rts.game.units.buildings.turrets.Turret.drawTurretTop()`.
     * Vanilla Java building turrets (TurretGunT1/T2/T3, TurretArtillery, TurretFlamethrower, AntiAirTurret)
     * render their rotating top directly via `drawImageRotated` rather than `GameUtils.drawTurret`.
     */
    fun drawBuildingTurretHeatOverlay(unit: OrderableUnit) {
        if (!isEnabled() || unit.dead || unit.removed) return
        val turrets = unit.turrets ?: return
        if (turrets.isEmpty()) return
        val turretImage = unit.getTurretImage(0) ?: return
        val baseName = WorldHdTextures.lookupSpriteBasename(turretImage) ?: return
        val entry = turretEntriesByBase[baseName] ?: return

        val engine = GameEngine.getInstance() ?: return
        syncFrame(engine)

        val effectiveHeat = computeEffectiveTurretHeat(unit, 0)
        if (effectiveHeat < VISIBLE_HEAT_THRESHOLD) return

        val graphics = engine.graphics ?: return
        val heatTex = resolveHeatTexture(entry, graphics) ?: return

        val pos = unit.getTurretPosition(0) ?: return
        val sx = pos.x - engine.cameraRenderX
        val sy = pos.y - engine.cameraRenderY
        val left = sx - turretImage.halfWidthFloat
        val top = sy - turretImage.halfHeightFloat
        scratchDst.set(left, top, left + turretImage.width, top + turretImage.height)

        graphics.save()
        try {
            graphics.rotate(turrets[0].angle + 90.0f, sx, sy)
            drawProgressiveTwoStageHeat(graphics, heatTex, entry.fullSrc, scratchDst, entry.spec.palette, effectiveHeat)
        } finally {
            graphics.restore()
        }
    }

    /**
     * Called at RETURN of `GameUtils.drawTurret(OrderableUnit, int)`.
     * Renders the exact shape-matched `-heat` overlay directly onto this turret using the exact same
     * recoil position, scale, rotation, and offset as `GameUtils.drawTurret`.
     */
    fun drawTurretHeatOverlay(unit: OrderableUnit, turretIndex: Int) {
        if (!isEnabled() || unit.dead || unit.removed) return
        val turrets = unit.turrets ?: return
        if (turretIndex !in turrets.indices) return
        val turretImage = unit.getTurretImage(turretIndex) ?: return
        val baseName = WorldHdTextures.lookupSpriteBasename(turretImage) ?: return
        val entry = turretEntriesByBase[baseName] ?: return

        val engine = GameEngine.getInstance() ?: return
        syncFrame(engine)

        val effectiveHeat = computeEffectiveTurretHeat(unit, turretIndex)
        if (effectiveHeat < VISIBLE_HEAT_THRESHOLD) return

        val graphics = engine.graphics ?: return
        val heatTex = resolveHeatTexture(entry, graphics) ?: return

        val scale = unit.getTurretDrawScale(turretIndex)
        val pos = unit.getTurretPosition3F(turretIndex)
        val sx = pos.x - engine.cameraRenderX
        val sy = pos.y - engine.cameraRenderY - unit.height - pos.z
        val left = sx - turretImage.halfWidthFloat - unit.getTurretImageDrawOffsetX(turretIndex)
        val top = sy - turretImage.halfHeightFloat - unit.getTurretImageDrawOffsetY(turretIndex)
        scratchDst.set(left, top, left + turretImage.width, top + turretImage.height)

        graphics.save()
        try {
            if (scale != 1.0f) {
                graphics.scaleAroundPoint(scale, scale, sx, sy)
            }
            graphics.rotate(turrets[turretIndex].angle + 90.0f, sx, sy)
            drawProgressiveTwoStageHeat(graphics, heatTex, entry.fullSrc, scratchDst, entry.spec.palette, effectiveHeat)
        } finally {
            graphics.restore()
        }
    }

    /**
     * Called at RETURN of `OrderableUnit.draw(F)Z` and `CustomUnit.draw(F)Z` for units whose gun
     * barrel(s) or energy emitters are baked directly into `cachedBodyImage` (e.g., Artillery,
     * Hover Tank, Heavy Hover Tank, Minigun/Laser/Artillery/Flame/Lightning/Gun Mechs).
     */
    fun drawFixedBodyHeatOverlay(unit: OrderableUnit) {
        if (!isEnabled() || unit.dead || unit.removed) return
        val bodyImage = unit.getBodyImage() ?: return
        val baseName = WorldHdTextures.lookupSpriteBasename(bodyImage) ?: return
        val entry = bodyEntriesByBase[baseName] ?: return

        val engine = GameEngine.getInstance() ?: return
        syncFrame(engine)

        val effectiveHeat = computeEffectiveMaxUnitHeat(unit)
        if (effectiveHeat < VISIBLE_HEAT_THRESHOLD) return

        val graphics = engine.graphics ?: return
        val heatTex = resolveHeatTexture(entry, graphics) ?: return

        val scale = unit.getRenderScale()
        val drawOffset = unit.getTurretDrawOffset()

        if (unit.usingTextureSize) {
            val sx = unit.x + drawOffset.x - engine.cameraRenderX
            val sy = unit.y + drawOffset.y - engine.cameraRenderY - unit.height
            val hw = bodyImage.halfWidthFloat
            val hh = bodyImage.halfHeightFloat
            scratchDst.set(sx - hw, sy - hh, sx + hw, sy + hh)

            graphics.save()
            try {
                if (scale != 1.0f) {
                    graphics.scaleAroundPoint(scale, scale, sx, sy)
                }
                // OrderableUnit/CustomUnit passes (getDrawAngle(false) - 90f) to drawImageRotated,
                // which internally rotates by (angle + 90f) == getDrawAngle(false)!
                graphics.rotate(unit.getDrawAngle(false), sx, sy)
                drawProgressiveTwoStageHeat(graphics, heatTex, entry.fullSrc, scratchDst, entry.spec.palette, effectiveHeat)
            } finally {
                graphics.restore()
            }
        } else {
            val rect = unit.getScreenRect() ?: return
            val dx = drawOffset.x
            val dy = drawOffset.y - unit.height
            scratchDst.set(rect.left + dx, rect.top + dy, rect.right + dx, rect.bottom + dy)
            val frameSrc = unit.getSpriteFrameRect(false)
            val scaleX = heatTex.width.toFloat() / bodyImage.width.coerceAtLeast(1).toFloat()
            val scaleY = heatTex.height.toFloat() / bodyImage.height.coerceAtLeast(1).toFloat()
            val sl = (frameSrc.left * scaleX).roundToInt().coerceIn(0, heatTex.width)
            val st = (frameSrc.top * scaleY).roundToInt().coerceIn(0, heatTex.height)
            val sr = (frameSrc.right * scaleX).roundToInt().coerceIn(sl, heatTex.width)
            val sb = (frameSrc.bottom * scaleY).roundToInt().coerceIn(st, heatTex.height)
            if (sr <= sl || sb <= st) return
            scratchSrc.set(sl, st, sr, sb)

            val cx = (scratchDst.left + scratchDst.right) * 0.5f
            val cy = (scratchDst.top + scratchDst.bottom) * 0.5f
            graphics.save()
            try {
                if (scale != 1.0f) {
                    graphics.scaleAroundPoint(scale, scale, cx, cy)
                }
                graphics.rotate(unit.getDrawAngle(false), cx, cy)
                drawProgressiveTwoStageHeat(graphics, heatTex, scratchSrc, scratchDst, entry.spec.palette, effectiveHeat)
            } finally {
                graphics.restore()
            }
        }
    }

    /**
     * Progressive 2-stage Mindustry-style heat rendering:
     * - Stage 1 (`heat > 0.045`): outer glowing barrel jacket & coils, color shifts continuously along
     *   the weapon's blackbody / energy temperature curve as heat builds.
     * - Stage 2 (`heat > 0.38`): incandescent inner core / cooling vents / muzzle bore glow intensifies
     *   progressively as rapid fire or charge approaches peak!
     */
    private fun drawProgressiveTwoStageHeat(
        graphics: GraphicsEngine,
        heatTex: BitmapOrTexture,
        srcRect: Rect,
        dstRect: RectF,
        palette: HeatPalette,
        heat: Float,
    ) {
        val h = heat.coerceIn(0f, 1f)
        val palIdx = palette.ordinal
        val lutIdx = ((h * (LUT_STEPS - 1)).roundToInt()).coerceIn(0, LUT_STEPS - 1)

        // Stage 1: progressive outer thermal jacket / coil glow
        val outerNorm = ((h - VISIBLE_HEAT_THRESHOLD) / (1f - VISIBLE_HEAT_THRESHOLD)).coerceIn(0f, 1f)
        val outerAlpha = (outerNorm.pow(1.08f) * 242f).roundToInt().coerceIn(0, 244)
        if (outerAlpha >= 4) {
            heatPaint.setColorFilter(outerFilterLut[palIdx][lutIdx])
            heatPaint.setARGB(outerAlpha, 255, 255, 255)
            graphics.drawImage(heatTex, srcRect, dstRect, heatPaint)
        }

        // Stage 2: incandescent core pass (blazing yellow-white bore/vents/coils at high heat or charge)
        if (h > CORE_STAGE_THRESHOLD) {
            val coreNorm = ((h - CORE_STAGE_THRESHOLD) / (1f - CORE_STAGE_THRESHOLD)).coerceIn(0f, 1f)
            val coreAlpha = (coreNorm.pow(1.38f) * 195f).roundToInt().coerceIn(0, 200)
            if (coreAlpha >= 4) {
                heatPaint.setColorFilter(coreFilterLut[palIdx][lutIdx])
                heatPaint.setARGB(coreAlpha, 255, 255, 255)
                graphics.drawImage(heatTex, srcRect, dstRect, heatPaint)
            }
        }

        heatPaint.setColorFilter(null)
    }

    internal fun computeOwnWarmupHeat(unit: OrderableUnit, turretIndex: Int): Float {
        if (classifyWarmupHeatMode(unit, turretIndex) == WarmupHeatMode.NONE) return 0f
        val turrets = unit.turrets ?: return 0f
        if (turretIndex !in turrets.indices) return 0f
        val inst = turrets[turretIndex] ?: return 0f
        val warmup = unit.getTurretWarmup(turretIndex)
        if (warmup <= 1.5f) return 0f
        val raw = (inst.warmupTimer / warmup).coerceIn(0f, 1f)
        // Smooth perceptual curve so charging / spin-up glow builds visibly from early warmup to peak.
        return if (raw > 0.03f) raw.pow(0.88f) * 0.96f else 0f
    }

    internal fun computeEffectiveTurretHeat(unit: OrderableUnit, turretIndex: Int): Float {
        val firingHeat = queryFiringHeat(unit.id, turretIndex)
        var chargeHeat = computeOwnWarmupHeat(unit, turretIndex)
        // If this visible turret is a non-shooting pivot mount on a CustomUnit (e.g., modded spin-up
        // gun mount with invisible slave barrels), inherit genuine CHARGE/SPINUP warmup from its slaves.
        if (chargeHeat == 0f && unit is CustomUnit) {
            val templates = unit.meta?.turretTemplates
            val selfTmpl = templates?.getOrNull(turretIndex)
            if (selfTmpl != null && !selfTmpl.canAttack) {
                val tCount = unit.turretCount
                for (t in 0 until tCount) {
                    if (t == turretIndex) continue
                    if (unit.getTurretImage(t) != null) continue
                    if (resolveVisibleParentTurret(unit, t) == turretIndex) {
                        val childWarmup = computeOwnWarmupHeat(unit, t)
                        if (childWarmup > chargeHeat) chargeHeat = childWarmup
                    }
                }
            }
        }
        return combineFiringAndChargeHeat(firingHeat, chargeHeat)
    }

    internal fun computeEffectiveMaxUnitHeat(unit: OrderableUnit): Float {
        val tCount = unit.turretCount
        if (tCount <= 0) return 0f
        var best = 0f
        for (t in 0 until tCount) {
            if (!isFixedBodyWeaponTurret(unit, t)) continue
            val firingHeat = queryFiringHeat(unit.id, t)
            val chargeHeat = computeOwnWarmupHeat(unit, t)
            val combined = combineFiringAndChargeHeat(firingHeat, chargeHeat)
            if (combined > best) best = combined
        }
        return best
    }

    internal fun combineFiringAndChargeHeat(firingHeat: Float, chargeHeat: Float): Float {
        val f = firingHeat.coerceIn(0f, 1f)
        val c = chargeHeat.coerceIn(0f, 1f)
        // Both accumulate naturally: a hot barrel starting a new charge glows even hotter than either alone!
        return (maxOf(f, c) + minOf(f, c) * 0.25f).coerceIn(0f, 1f)
    }

    internal fun computeOuterStageRgb(palette: HeatPalette, heat: Float): Int {
        val t = heat.coerceIn(0f, 1f)
        return when (palette) {
            HeatPalette.THERMAL -> {
                // Realistic steel blackbody curve: dull cherry-red -> bright crimson-orange -> molten amber-orange
                if (t < 0.55f) {
                    val u = t / 0.55f
                    packRgb(lerp(168f, 255f, u), lerp(20f, 72f, u), lerp(6f, 12f, u))
                } else {
                    val u = (t - 0.55f) / 0.45f
                    packRgb(255f, lerp(72f, 146f, u), lerp(12f, 34f, u))
                }
            }
            HeatPalette.LASER_RED -> {
                packRgb(lerp(185f, 255f, t), lerp(16f, 74f, t), lerp(36f, 96f, t))
            }
            HeatPalette.PLASMA_CYAN -> {
                packRgb(lerp(18f, 96f, t), lerp(138f, 224f, t), 255f)
            }
            HeatPalette.HOVER_GREEN -> {
                packRgb(lerp(16f, 88f, t), lerp(188f, 255f, t), lerp(72f, 148f, t))
            }
            HeatPalette.LIGHTNING_BLUE -> {
                packRgb(lerp(64f, 138f, t), lerp(118f, 194f, t), 255f)
            }
        }
    }

    internal fun computeCoreStageRgb(palette: HeatPalette, heat: Float): Int {
        val t = ((heat - CORE_STAGE_THRESHOLD) / (1f - CORE_STAGE_THRESHOLD)).coerceIn(0f, 1f)
        return when (palette) {
            HeatPalette.THERMAL -> packRgb(255f, lerp(206f, 248f, t), lerp(82f, 198f, t))
            HeatPalette.LASER_RED -> packRgb(255f, lerp(168f, 232f, t), lerp(184f, 238f, t))
            HeatPalette.PLASMA_CYAN -> packRgb(lerp(168f, 236f, t), lerp(236f, 254f, t), 255f)
            HeatPalette.HOVER_GREEN -> packRgb(lerp(168f, 232f, t), 255f, lerp(196f, 240f, t))
            HeatPalette.LIGHTNING_BLUE -> packRgb(lerp(186f, 240f, t), lerp(218f, 248f, t), 255f)
        }
    }

    private fun resolveHeatTexture(entry: LoadedHeatEntry, graphics: GraphicsEngine): BitmapOrTexture? {
        val cached = entry.texture
        if (cached != null) return cached
        if (entry.loadFailed) return null
        synchronized(entry) {
            val recheck = entry.texture
            if (recheck != null) return recheck
            if (entry.loadFailed) return null
            val loaded = runCatching {
                loadHdTextureFromResource(graphics, entry.spec.resourcePath)
            }.getOrNull()
            if (loaded == null || loaded.width <= 0 || loaded.height <= 0) {
                entry.loadFailed = true
                return null
            }
            entry.fullSrc.set(0, 0, loaded.width, loaded.height)
            entry.texture = loaded
            return loaded
        }
    }

    private fun syncFrame(engine: GameEngine) {
        val map = engine.map
        if (activeMap !== map) {
            clear()
            activeMap = map
        }
        val now = WorldCombatParticles.currentVisualTime()
        if (abs(now - lastSyncTime) < 0.0005f && pendingCount == 0) return

        val dt = if (lastSyncTime < -1f) 0f else (now - lastSyncTime).coerceIn(0f, 0.25f)
        lastSyncTime = now

        // 1. Decay all active firing-heat slots exponentially (realistic thermal cooling curve).
        if (dt > 0f && activeSlotCount > 0) {
            var remaining = 0
            for (i in 0 until MAX_HEAT_SLOTS) {
                if (slotUnitId[i] == Long.MIN_VALUE) continue
                val next = slotHeat[i] * exp(-slotCoolRate[i] * dt)
                if (next < 0.018f) {
                    slotUnitId[i] = Long.MIN_VALUE
                    slotHeat[i] = 0f
                } else {
                    slotHeat[i] = next
                    remaining++
                }
            }
            activeSlotCount = remaining
        }

        // 2. Drain newly enqueued shot heat impulses from WorldCombatParticles worker.
        if (pendingCount > 0) {
            synchronized(pendingLock) {
                for (i in 0 until pendingCount) {
                    applyShotHeatOnRenderThread(
                        unitId = pendingUnitId[i],
                        turretIdx = pendingTurret[i],
                        heatAdd = pendingHeatAdd[i],
                        coolRate = pendingCoolRate[i],
                        now = now,
                    )
                }
                pendingCount = 0
            }
        }
    }

    internal fun applyShotHeatOnRenderThread(
        unitId: Long,
        turretIdx: Int,
        heatAdd: Float,
        coolRate: Float,
        now: Float,
    ) {
        if (unitId == 0L || unitId == Long.MIN_VALUE || turretIdx < 0 || heatAdd <= 0f) return
        val start = hashKey(unitId, turretIdx)
        var emptySlot = -1
        var coldestSlot = start
        var coldestHeat = Float.MAX_VALUE

        for (probe in 0 until 8) {
            val idx = (start + probe) and (MAX_HEAT_SLOTS - 1)
            val id = slotUnitId[idx]
            if (id == unitId && slotTurret[idx] == turretIdx) {
                // Progressive asymptotic heating: each successive shot pushes barrel closer to white-hot 1.0!
                val cur = slotHeat[idx]
                slotHeat[idx] = (cur + heatAdd * (1.0f - cur * 0.28f)).coerceIn(0f, 1f)
                slotCoolRate[idx] = coolRate
                slotLastUpdateTime[idx] = now
                return
            }
            if (id == Long.MIN_VALUE && emptySlot < 0) {
                emptySlot = idx
            }
            if (slotHeat[idx] < coldestHeat) {
                coldestHeat = slotHeat[idx]
                coldestSlot = idx
            }
        }
        val target = if (emptySlot >= 0) emptySlot else coldestSlot
        if (slotUnitId[target] == Long.MIN_VALUE) {
            activeSlotCount++
        }
        slotUnitId[target] = unitId
        slotTurret[target] = turretIdx
        slotHeat[target] = heatAdd.coerceIn(0f, 1f)
        slotCoolRate[target] = coolRate
        slotLastUpdateTime[target] = now
    }

    internal fun queryFiringHeat(unitId: Long, turretIdx: Int): Float {
        if (activeSlotCount <= 0 || turretIdx < 0) return 0f
        val start = hashKey(unitId, turretIdx)
        for (probe in 0 until 8) {
            val idx = (start + probe) and (MAX_HEAT_SLOTS - 1)
            val id = slotUnitId[idx]
            if (id == unitId && slotTurret[idx] == turretIdx) {
                return slotHeat[idx]
            }
        }
        return 0f
    }

    internal fun drainPendingForTesting(now: Float) {
        synchronized(pendingLock) {
            for (i in 0 until pendingCount) {
                applyShotHeatOnRenderThread(
                    unitId = pendingUnitId[i],
                    turretIdx = pendingTurret[i],
                    heatAdd = pendingHeatAdd[i],
                    coolRate = pendingCoolRate[i],
                    now = now,
                )
            }
            pendingCount = 0
        }
    }

    private fun hashKey(unitId: Long, turretIdx: Int): Int {
        val mixed = (unitId xor (unitId ushr 17)).toInt() xor (turretIdx * 0x9E3779B9.toInt())
        return abs(mixed) and (MAX_HEAT_SLOTS - 1)
    }

    private fun isEnabled(): Boolean =
        WorldGraphicsEnhancements.isEnhancedWorldRenderingEnabled() &&
            WorldGraphicsEnhancements.combatParticlesEnabled()

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    private fun packRgb(r: Float, g: Float, b: Float): Int =
        (0xFF shl 24) or
            (r.roundToInt().coerceIn(0, 255) shl 16) or
            (g.roundToInt().coerceIn(0, 255) shl 8) or
            b.roundToInt().coerceIn(0, 255)
}
