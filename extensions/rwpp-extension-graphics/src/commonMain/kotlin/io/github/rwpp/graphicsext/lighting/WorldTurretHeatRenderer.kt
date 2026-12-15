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
import com.corrodinggames.rts.game.map.Map as NativeMap
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.custom.CustomUnit
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.render.BitmapOrTexture
import com.corrodinggames.rts.gameFramework.render.GraphicsEngine
import io.github.rwpp.graphicsext.textures.WorldHdTextures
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

    private const val MAX_HEAT_SLOTS = 256
    private const val PENDING_CAPACITY = 128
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
        slotUnitId.fill(Long.MIN_VALUE)
        slotTurret.fill(0)
        slotHeat.fill(0f)
        slotCoolRate.fill(0f)
        slotLastUpdateTime.fill(-10f)
        activeSlotCount = 0
        activeMap = null
        lastSyncTime = -10f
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
        if (unitId == 0L || unitId == Long.MIN_VALUE || heatAdd <= 0f) return
        val coolRate = (1.65f / cooldownSec.coerceIn(0.6f, 6.0f))
        synchronized(pendingLock) {
            if (pendingCount < PENDING_CAPACITY) {
                val idx = pendingCount++
                pendingUnitId[idx] = unitId
                pendingTurret[idx] = turretIdx.coerceAtLeast(0)
                pendingHeatAdd[idx] = heatAdd.coerceIn(0.04f, 1.0f)
                pendingCoolRate[idx] = coolRate
            }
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

    internal fun computeEffectiveTurretHeat(unit: OrderableUnit, turretIndex: Int): Float {
        val firingHeat = queryFiringHeat(unit.id, turretIndex)
        val turrets = unit.turrets
        var chargeHeat = 0f
        if (turrets != null && turretIndex in turrets.indices) {
            val warmup = unit.getTurretWarmup(turretIndex)
            if (warmup > 1.5f) {
                val raw = (turrets[turretIndex].warmupTimer / warmup).coerceIn(0f, 1f)
                // Smooth perceptual curve so charging glow builds visibly from early charge to peak!
                if (raw > 0.03f) {
                    chargeHeat = raw.pow(0.88f) * 0.96f
                }
            }
        }
        return combineFiringAndChargeHeat(firingHeat, chargeHeat)
    }

    private fun computeEffectiveMaxUnitHeat(unit: OrderableUnit): Float {
        val tCount = unit.getTurretCount().coerceAtMost(8)
        var best = queryMaxUnitFiringHeat(unit.id)
        val turrets = unit.turrets
        if (turrets != null) {
            val limit = minOf(tCount, turrets.size)
            for (t in 0 until limit) {
                val warmup = unit.getTurretWarmup(t)
                if (warmup > 1.5f) {
                    val raw = (turrets[t].warmupTimer / warmup).coerceIn(0f, 1f)
                    if (raw > 0.03f) {
                        val ch = raw.pow(0.88f) * 0.96f
                        best = combineFiringAndChargeHeat(best, ch)
                    }
                }
            }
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
                slotCoolRate[idx] = minOf(slotCoolRate[idx], coolRate)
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
        if (activeSlotCount <= 0) return 0f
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

    private fun queryMaxUnitFiringHeat(unitId: Long): Float {
        if (activeSlotCount <= 0) return 0f
        var best = 0f
        for (t in 0 until 4) {
            val h = queryFiringHeat(unitId, t)
            if (h > best) best = h
        }
        return best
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
