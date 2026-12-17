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
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.air.AirShip
import com.corrodinggames.rts.game.units.air.AmphibiousJet
import com.corrodinggames.rts.game.units.air.Dropship
import com.corrodinggames.rts.game.units.air.GunShip
import com.corrodinggames.rts.game.units.air.Helicopter
import com.corrodinggames.rts.game.units.buildings.AirFactory
import com.corrodinggames.rts.game.units.buildings.AntiNukeLauncher
import com.corrodinggames.rts.game.units.buildings.Building
import com.corrodinggames.rts.game.units.buildings.CommandCenter
import com.corrodinggames.rts.game.units.buildings.ExperimentalLandFactory
import com.corrodinggames.rts.game.units.buildings.Extractor
import com.corrodinggames.rts.game.units.buildings.LandFactory
import com.corrodinggames.rts.game.units.buildings.LaserDefence
import com.corrodinggames.rts.game.units.buildings.NukeLauncher
import com.corrodinggames.rts.game.units.buildings.RepairBay
import com.corrodinggames.rts.game.units.buildings.SeaFactory
import com.corrodinggames.rts.game.units.custom.CustomUnit
import com.corrodinggames.rts.game.units.land.ArtilleryTank
import com.corrodinggames.rts.game.units.land.ExperimentalHoverTank
import com.corrodinggames.rts.game.units.land.ExperimentalTank
import com.corrodinggames.rts.game.units.land.HeavyHoverTank
import com.corrodinggames.rts.game.units.land.HeavyTank
import com.corrodinggames.rts.game.units.land.HoverTank
import com.corrodinggames.rts.game.units.land.Hovercraft
import com.corrodinggames.rts.game.units.land.LaserTank
import com.corrodinggames.rts.game.units.land.MammothTank
import com.corrodinggames.rts.game.units.land.MegaTank
import com.corrodinggames.rts.game.units.land.Tank
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.render.BitmapOrTexture
import com.corrodinggames.rts.gameFramework.render.GraphicsEngine
import io.github.rwpp.graphicsext.textures.WorldHdTextures
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Purely client-side ambient aircraft, hovertank, helicopter, and Mental Omega-style baked
 * building emissive renderer (zero simulation mutation, zero per-frame heap allocations):
 *
 * - **Mental Omega baked building emissives** (`rwpp/hd_emissive/<name>_emissive.png`): shape-exact
 *   1:1 pixel-aligned glowing reactor cores, runway beacons, recessed console/tower slits, and
 *   armed silo warning lights strictly on buildings with real light fixtures (zero floating dots).
 * - **Motion-gated thruster plumes & supersonic contrails**: units NEVER display thruster flames
 *   while stationary (`computeMoveFactor(unit) <= 0.01f`). Moving high-speed aircraft emit sleek
 *   multi-stage Mach plumes + wingtip condensation contrails & exhaust wakes (`heavyInterceptor`,
 *   `c_interceptor`/`AirShip`, `Dropship`, `experimentalDropship` 5 differentiated engines with
 *   massive central fusion thruster, `bomber` 5 engines, `spyDrone`, `aaBeamGunship`, `fireBee`,
 *   `c_amphibiousJet`, `missileAirship`).
 * - **Aerodynamic rotor air-disturbance**: `Helicopter` and `lightGunship` (no jet flame!) emit
 *   subtle blade-tip air-shear shimmer + real `post_displacement` air-refraction ripples & swirling
 *   downwash rings beneath the rotor.
 * - **Hovertanks**: pixel-flush rear jets (`HoverTank` 1, `HeavyHoverTank` 2, `ExperimentalHoverTank` 3,
 *   `Hovercraft` 1) strictly while moving.
 */
internal object WorldUnitAmbientDetailsRenderer {
    private const val DEG_TO_RAD = 0.017453292f

    // Emissive additive tint filters (zero per-frame allocations)
    private val emissiveWhiteFilter = LightingColorFilter(0xFFFFFFFF.toInt(), 0)
    private val ledAmberFilter = LightingColorFilter(0xFFFFA826.toInt(), 0)
    private val ledRedFilter = LightingColorFilter(0xFFFF2E3A.toInt(), 0)
    private val ledRubyCoreFilter = LightingColorFilter(0xFFFF4864.toInt(), 0)
    private val ledWarmCoreFilter = LightingColorFilter(0xFFFFF2C2.toInt(), 0)

    // Thruster flame tint filters
    private val jetCyanOuter = LightingColorFilter(0xFF24B8FF.toInt(), 0)
    private val jetCyanCore = LightingColorFilter(0xFFDDFCFF.toInt(), 0)
    private val jetBlueOuter = LightingColorFilter(0xFF3E88FF.toInt(), 0)
    private val jetDeepFusionOuter = LightingColorFilter(0xFF1A78FF.toInt(), 0)
    private val jetAmberOuter = LightingColorFilter(0xFFFF6818.toInt(), 0)
    private val jetAmberMid = LightingColorFilter(0xFFFFB230.toInt(), 0)
    private val jetAmberCore = LightingColorFilter(0xFFFFF6CC.toInt(), 0)
    private val jetVioletOuter = LightingColorFilter(0xFF8C44FF.toInt(), 0)
    private val jetVioletCore = LightingColorFilter(0xFFE8D0FF.toInt(), 0)
    private val hoverGreenOuter = LightingColorFilter(0xFF20EA8C.toInt(), 0)
    private val rotorShearTint = LightingColorFilter(0xFFD8ECFF.toInt(), 0)
    private val holoScanCyanFilter = LightingColorFilter(0xFF38E4FF.toInt(), 0)
    private val holoWeldLineFilter = LightingColorFilter(0xFFCCF8FF.toInt(), 0)

    private val spritePaint = Paint().apply {
        setAntiAlias(true)
        setFilterBitmap(true)
    }
    private val emissivePaint = Paint().apply {
        setAntiAlias(true)
        setFilterBitmap(true)
        setColorFilter(emissiveWhiteFilter)
    }
    private val dstRect = RectF()
    private val srcRect = Rect()
    private val bodyRectScratch = RectF()

    // Mental Omega 3D artist-integrated volumetric flashing-light overlays (basename -> resource path).
    // Each *_flash.png holds 3D-rendered lit glass bulbs + realistic localized metallic armor reflections
    // seamlessly aligned 1:1 over the building's 3D unlit dark-glass housing.
    private val buildingFlashResourceMap: Map<String, String> = mapOf(
        "base" to "rwpp/hd_emissive/base_flash.png",
        "air_factory" to "rwpp/hd_emissive/air_factory_flash.png",
        "air_factory_t2" to "rwpp/hd_emissive/air_factory_t2_flash.png",
        "land_factory_front" to "rwpp/hd_emissive/land_factory_front_flash.png",
        "land_factory_front_t2" to "rwpp/hd_emissive/land_factory_front_t2_flash.png",
        "sea_factory" to "rwpp/hd_emissive/sea_factory_flash.png",
        "sea_factory_t2" to "rwpp/hd_emissive/sea_factory_t2_flash.png",
        "experimental_unit_factory_front" to "rwpp/hd_emissive/experimental_unit_factory_front_flash.png",
        "mech_factory_bottom" to "rwpp/hd_emissive/mech_factory_top_flash.png",
        "mech_factory_top" to "rwpp/hd_emissive/mech_factory_top_flash.png",
        "repair_bay" to "rwpp/hd_emissive/repair_bay_flash.png",
        "outpost" to "rwpp/hd_emissive/outpost_flash.png",
        "laboratory_base" to "rwpp/hd_emissive/laboratory_base_flash.png",
        "nuke_launcher" to "rwpp/hd_emissive/nuke_launcher_flash.png",
        "nuke_launcher_front" to "rwpp/hd_emissive/nuke_launcher_front_flash.png",
        "antinuke_launcher" to "rwpp/hd_emissive/antinuke_launcher_flash.png",
        "antinuke_launcher_front" to "rwpp/hd_emissive/antinuke_launcher_front_flash.png",
        "extractor" to "rwpp/hd_emissive/extractor_flash.png",
        "extractor_t2" to "rwpp/hd_emissive/extractor_t2_flash.png",
        "extractor_t3" to "rwpp/hd_emissive/extractor_t3_flash.png",
        "extractor_t3_reinforced" to "rwpp/hd_emissive/extractor_t3_reinforced_flash.png",
        "extractor_t3_overclocked" to "rwpp/hd_emissive/extractor_t3_overclocked_flash.png",
    )

    // Natural steady/breathing core emissive maps (e.g. crystal, reactor cores).
    private val buildingEmissiveResourceMap: Map<String, String> = mapOf(
        "base" to "rwpp/hd_emissive/base_emissive.png",
        "air_factory" to "rwpp/hd_emissive/air_factory_emissive.png",
        "air_factory_t2" to "rwpp/hd_emissive/air_factory_t2_emissive.png",
        "extractor" to "rwpp/hd_emissive/extractor_emissive.png",
        "extractor_t2" to "rwpp/hd_emissive/extractor_t2_emissive.png",
        "extractor_t3" to "rwpp/hd_emissive/extractor_t3_emissive.png",
        "extractor_t3_reinforced" to "rwpp/hd_emissive/extractor_t3_reinforced_emissive.png",
        "extractor_t3_overclocked" to "rwpp/hd_emissive/extractor_t3_overclocked_emissive.png",
        "repair_bay" to "rwpp/hd_emissive/repair_bay_emissive.png",
        "outpost" to "rwpp/hd_emissive/outpost_emissive.png",
        "laboratory_base" to "rwpp/hd_emissive/laboratory_base_emissive.png",
        "nuke_launcher" to "rwpp/hd_emissive/nuke_launcher_emissive.png",
        "nuke_launcher_front" to "rwpp/hd_emissive/nuke_launcher_front_emissive.png",
        "antinuke_launcher" to "rwpp/hd_emissive/antinuke_launcher_emissive.png",
        "antinuke_launcher_front" to "rwpp/hd_emissive/antinuke_launcher_front_emissive.png",
        "sea_factory" to "rwpp/hd_emissive/sea_factory_emissive.png",
        "sea_factory_t2" to "rwpp/hd_emissive/sea_factory_t2_emissive.png",
        "land_factory_front" to "rwpp/hd_emissive/land_factory_front_emissive.png",
        "land_factory_front_t2" to "rwpp/hd_emissive/land_factory_front_t2_emissive.png",
        "experimental_unit_factory_front" to "rwpp/hd_emissive/experimental_unit_factory_front_emissive.png",
        "mech_factory_bottom" to "rwpp/hd_emissive/mech_factory_top_emissive.png",
        "mech_factory_top" to "rwpp/hd_emissive/mech_factory_top_emissive.png",
        "crystal" to "rwpp/hd_emissive/crystal_emissive.png",
    )

    private class EmissiveCacheEntry(val resourcePath: String) {
        @Volatile
        var texture: BitmapOrTexture? = null
        @Volatile
        var loadFailed: Boolean = false
    }

    private val emissiveCache: Map<String, EmissiveCacheEntry> =
        buildingEmissiveResourceMap.mapValues { (_, path) -> EmissiveCacheEntry(path) }
    private val flashCache: Map<String, EmissiveCacheEntry> =
        buildingFlashResourceMap.mapValues { (_, path) -> EmissiveCacheEntry(path) }

    // Fixed-size zero-allocation per-unit emission timers (contrails, wakes, rotor downwash, treads, sonic boom, holo sparks, damaged arcs)
    private const val EMIT_SLOTS = 256
    private const val EMIT_MASK = EMIT_SLOTS - 1
    private val contrailUnitId = LongArray(EMIT_SLOTS) { Long.MIN_VALUE }
    private val contrailLastTime = FloatArray(EMIT_SLOTS) { -10f }
    private val rotorUnitId = LongArray(EMIT_SLOTS) { Long.MIN_VALUE }
    private val rotorLastTime = FloatArray(EMIT_SLOTS) { -10f }
    private val treadUnitId = LongArray(EMIT_SLOTS) { Long.MIN_VALUE }
    private val treadLastTime = FloatArray(EMIT_SLOTS) { -10f }
    private val treadLastAngle = FloatArray(EMIT_SLOTS)
    private val sonicUnitId = LongArray(EMIT_SLOTS) { Long.MIN_VALUE }
    private val sonicLastTime = FloatArray(EMIT_SLOTS) { -10f }
    private val afterburnActiveId = LongArray(EMIT_SLOTS) { Long.MIN_VALUE }
    private val afterburnActiveTime = FloatArray(EMIT_SLOTS) { -10f }
    private val holoSparkUnitId = LongArray(EMIT_SLOTS) { Long.MIN_VALUE }
    private val holoSparkLastTime = FloatArray(EMIT_SLOTS) { -10f }
    private val arcUnitId = LongArray(EMIT_SLOTS) { Long.MIN_VALUE }
    private val arcLastTime = FloatArray(EMIT_SLOTS) { -10f }

    private fun allowUnitEmit(
        ids: LongArray,
        times: FloatArray,
        unitId: Long,
        now: Float,
        minIntervalSec: Float,
    ): Boolean {
        val slot = ((unitId * 2654435761L) ushr 24).toInt() and EMIT_MASK
        val prev = times[slot]
        if (ids[slot] == unitId && now >= prev && (now - prev) < minIntervalSec) {
            return false
        }
        ids[slot] = unitId
        times[slot] = now
        return true
    }

    internal fun clearEmissiveCache() {
        for (entry in emissiveCache.values) {
            entry.texture = null
            entry.loadFailed = false
        }
        for (entry in flashCache.values) {
            entry.texture = null
            entry.loadFailed = false
        }
        contrailUnitId.fill(Long.MIN_VALUE)
        contrailLastTime.fill(-10f)
        rotorUnitId.fill(Long.MIN_VALUE)
        rotorLastTime.fill(-10f)
        treadUnitId.fill(Long.MIN_VALUE)
        treadLastTime.fill(-10f)
        sonicUnitId.fill(Long.MIN_VALUE)
        sonicLastTime.fill(-10f)
        afterburnActiveId.fill(Long.MIN_VALUE)
        afterburnActiveTime.fill(-10f)
        holoSparkUnitId.fill(Long.MIN_VALUE)
        holoSparkLastTime.fill(-10f)
        arcUnitId.fill(Long.MIN_VALUE)
        arcLastTime.fill(-10f)
    }

    internal fun allRegisteredEmissiveResourcePaths(): Collection<String> = buildingEmissiveResourceMap.values
    internal fun allRegisteredFlashResourcePaths(): Collection<String> = buildingFlashResourceMap.values

    // -------------------------------------------------------------------------
    // Mental Omega 3D Volumetric Flashing Building Lights, Brownout & Holo Build
    // -------------------------------------------------------------------------

    internal fun computeBrownoutFactor(hpRatio: Float, t: Float, phase: Float): Float {
        if (hpRatio >= 0.55f) return 1.0f
        val severity = ((0.55f - hpRatio) / 0.55f).coerceIn(0f, 1f)
        val wave = sin(t * 23.0f + phase * 3.7f) * sin(t * 37.0f + phase * 1.9f)
        val dropout = if (wave > (0.68f - severity * 0.42f)) 0.14f else 1.0f
        val sag = 1.0f - severity * 0.28f
        return (sag * dropout).coerceIn(0.10f, 1.0f)
    }

    /** Crisp Mental Omega rhythmic flashing wave (0.08 = dark smoked housing, 1.0 = full 3D lit dome + armor bounce). */
    internal fun computeFlashWave(t: Float, phase: Float, freqHz: Float, doubleBeat: Boolean = false): Float {
        val raw = if (doubleBeat) {
            val cyc = ((t * freqHz + phase) % 1.0f + 1.0f) % 1.0f
            when {
                cyc < 0.16f -> sin((cyc / 0.16f) * 3.1415927f)
                cyc in 0.24f..0.40f -> sin(((cyc - 0.24f) / 0.16f) * 3.1415927f)
                else -> 0f
            }
        } else {
            val s = 0.5f + 0.5f * sin(t * freqHz * 6.2831855f + phase)
            // Sharpen duty cycle cleanly so OFF housing & ON flash contrast vividly!
            ((s - 0.22f) / 0.78f).coerceIn(0f, 1f)
        }
        return (0.06f + 0.94f * raw * raw * (3f - 2f * raw)).coerceIn(0f, 1f)
    }

    fun onBuildingOverlay(building: Building) {
        if (!isEnabled() || building.dead || building.removed) return
        val engine = GameEngine.getInstance() ?: return
        val graphics = engine.graphics ?: return
        val t = WorldCombatParticles.currentVisualTime()
        val phase = ((building.id and 255L).toFloat()) * 0.53f

        // #7 Holographic construction blueprint scanline + laser weld seam while building is under construction.
        if (building.buildProgress < 0.995f) {
            if (building.buildProgress >= 0.02f) {
                drawConstructionHoloOverlay(graphics, engine, building, t, phase)
            }
            return
        }

        val hpRatio = if (building.maxHp > 1f) (building.hp / building.maxHp).coerceIn(0f, 1f) else 1f
        val brownout = computeBrownoutFactor(hpRatio, t, phase)
        if (hpRatio < 0.45f && allowUnitEmit(arcUnitId, arcLastTime, building.id, t, 0.78f)) {
            WorldCombatParticles.emitDamagedElectricArc(building.x, building.y, building.height, building.radius)
        }

        if (building is LaserDefence) {
            val atlas = WorldCombatVfxSprites.getAtlas(graphics) ?: return
            drawLaserDefenceDomeVisual(graphics, atlas, building, t, phase)
            spritePaint.setColorFilter(null)
            return
        }

        // 1. Natural core glow (reactor cores, plasma spheres) scaled by brownout voltage.
        val steadyIntensity = resolveBuildingEmissiveIntensity(building, t, phase) * brownout
        if (steadyIntensity > 0.04f) {
            drawUnitOverlayFromCache(graphics, engine, building, emissiveCache, steadyIntensity, maxAlpha = 210f)
        }
        // 2. Mental Omega 3D artist-integrated volumetric flashing-light texture (lit domes + real armor bounce!).
        val flashIntensity = resolveBuildingFlashIntensity(building, t, phase) * brownout
        if (flashIntensity > 0.04f) {
            drawUnitOverlayFromCache(graphics, engine, building, flashCache, flashIntensity, maxAlpha = 255f)
        }
    }

    private fun resolveBuildingEmissiveIntensity(building: Building, t: Float, phase: Float): Float = when (building) {
        is NukeLauncher -> 0f // Nuke silo lights are driven strictly by the 3D flashing beacon layer when armed!
        is AntiNukeLauncher -> if (building.ammo <= 0) 0.14f else 0.45f + 0.25f * sin(t * 2.6f + phase)
        is AirFactory -> 0.28f + 0.16f * sin(t * 2.4f + phase)
        is LandFactory, is SeaFactory, is ExperimentalLandFactory -> 0f
        is CommandCenter -> 0.56f + 0.22f * sin(t * 2.6f + phase)
        is Extractor -> 0.54f + 0.26f * sin(t * (2.6f + building.techLevel * 0.8f) + phase)
        is RepairBay -> 0.52f + 0.26f * sin(t * 3.0f + phase)
        else -> 0f
    }

    private fun resolveBuildingFlashIntensity(building: Building, t: Float, phase: Float): Float = when (building) {
        is NukeLauncher -> {
            if (building.ammo <= 0) 0f
            else computeFlashWave(t, phase, freqHz = 0.85f, doubleBeat = true)
        }
        is AntiNukeLauncher -> {
            if (building.ammo <= 0) 0.18f
            else computeFlashWave(t, phase, freqHz = 0.55f, doubleBeat = false)
        }
        is AirFactory -> {
            val active = !building.isQueueEmpty()
            computeFlashWave(t, phase, freqHz = if (active) 1.35f else 0.55f, doubleBeat = active)
        }
        is LandFactory, is SeaFactory, is ExperimentalLandFactory -> {
            val active = !building.isQueueEmpty()
            computeFlashWave(t, phase, freqHz = if (active) 1.25f else 0.48f, doubleBeat = active)
        }
        is CommandCenter -> computeFlashWave(t, phase, freqHz = 0.62f, doubleBeat = false)
        is Extractor -> computeFlashWave(t, phase, freqHz = 0.55f + building.techLevel * 0.22f, doubleBeat = false)
        is RepairBay -> computeFlashWave(t, phase, freqHz = 0.78f, doubleBeat = false)
        else -> 0f
    }

    private fun resolveCustomBuildingEmissiveIntensity(unit: CustomUnit, name: String, t: Float, phase: Float): Float = when {
        name.contains("nuke", ignoreCase = true) && !name.contains("antiNuke", ignoreCase = true) -> 0f
        name.contains("antiNuke", ignoreCase = true) -> if (unit.ammo <= 0) 0.14f else 0.45f + 0.25f * sin(t * 2.6f + phase)
        name.contains("extractor", ignoreCase = true) -> 0.54f + 0.26f * sin(t * (2.6f + unit.techLevel * 0.8f) + phase)
        name.contains("outpost", ignoreCase = true) || name.contains("fabricator", ignoreCase = true) -> 0.52f + 0.24f * sin(t * 2.4f + phase)
        name.contains("crystal", ignoreCase = true) -> 0.52f + 0.32f * sin(t * 2.1f + phase)
        else -> 0f
    }

    private fun resolveCustomBuildingFlashIntensity(unit: CustomUnit, name: String, t: Float, phase: Float): Float = when {
        name.contains("nuke", ignoreCase = true) && !name.contains("antiNuke", ignoreCase = true) -> {
            if (unit.ammo <= 0) 0f
            else computeFlashWave(t, phase, freqHz = 0.85f, doubleBeat = true)
        }
        name.contains("antiNuke", ignoreCase = true) -> {
            if (unit.ammo <= 0) 0.18f
            else computeFlashWave(t, phase, freqHz = 0.55f, doubleBeat = false)
        }
        name.equals("mechFactory", ignoreCase = true) || name.equals("mechFactoryT2", ignoreCase = true) -> {
            val active = !unit.isQueueEmpty()
            computeFlashWave(t, phase, freqHz = if (active) 1.25f else 0.48f, doubleBeat = active)
        }
        name.contains("extractor", ignoreCase = true) -> {
            computeFlashWave(t, phase, freqHz = 0.55f + unit.techLevel * 0.22f, doubleBeat = false)
        }
        name.contains("outpost", ignoreCase = true) || name.contains("fabricator", ignoreCase = true) -> {
            computeFlashWave(t, phase, freqHz = 0.65f, doubleBeat = false)
        }
        name.contains("laboratory", ignoreCase = true) -> {
            computeFlashWave(t, phase, freqHz = 0.72f, doubleBeat = true)
        }
        else -> 0f
    }

    private fun drawUnitOverlayFromCache(
        graphics: GraphicsEngine,
        engine: GameEngine,
        unit: OrderableUnit,
        cache: Map<String, EmissiveCacheEntry>,
        intensity: Float,
        maxAlpha: Float,
    ) {
        val body = unit.getBodyImage() ?: return
        val basename = WorldHdTextures.lookupSpriteBasename(body) ?: return
        val entry = cache[basename] ?: return
        if (entry.loadFailed) return
        val emTex = entry.texture ?: loadEmissiveTexture(entry, graphics) ?: return
        if (emTex.width <= 0 || emTex.height <= 0 || body.width <= 0 || body.height <= 0) return

        val alpha = (intensity.coerceIn(0f, 1f) * maxAlpha).roundToInt().coerceIn(0, 255)
        if (alpha < 10) return

        val off = unit.getTurretDrawOffset()
        val offX = off?.x ?: 0f
        val offY = (off?.y ?: 0f) - unit.height
        val scale = unit.getRenderScale()

        if (unit.usingTextureSize) {
            val cx = unit.x + offX - engine.cameraRenderX
            val cy = unit.y + offY - engine.cameraRenderY
            val hw = body.width * 0.5f * scale
            val hh = body.height * 0.5f * scale
            srcRect.set(0, 0, emTex.width, emTex.height)
            bodyRectScratch.set(cx - hw, cy - hh, cx + hw, cy + hh)
        } else {
            val screen = unit.getScreenRect() ?: return
            val frame = unit.getSpriteFrameRect(false) ?: return
            val sxScale = emTex.width.toFloat() / body.width.toFloat()
            val syScale = emTex.height.toFloat() / body.height.toFloat()
            val l = (frame.left * sxScale).roundToInt().coerceIn(0, emTex.width)
            val top = (frame.top * syScale).roundToInt().coerceIn(0, emTex.height)
            val r = (frame.right * sxScale).roundToInt().coerceIn(l, emTex.width)
            val b = (frame.bottom * syScale).roundToInt().coerceIn(top, emTex.height)
            if (r <= l || b <= top) return
            srcRect.set(l, top, r, b)
            bodyRectScratch.set(
                screen.left + offX,
                screen.top + offY,
                screen.right + offX,
                screen.bottom + offY,
            )
            if (scale != 1.0f) {
                val cx = (bodyRectScratch.left + bodyRectScratch.right) * 0.5f
                val cy = (bodyRectScratch.top + bodyRectScratch.bottom) * 0.5f
                val hw = bodyRectScratch.width() * 0.5f * scale
                val hh = bodyRectScratch.height() * 0.5f * scale
                bodyRectScratch.set(cx - hw, cy - hh, cx + hw, cy + hh)
            }
        }

        emissivePaint.setColorFilter(emissiveWhiteFilter)
        emissivePaint.setARGB(alpha, 255, 255, 255)
        graphics.drawImage(emTex, srcRect, bodyRectScratch, emissivePaint)
    }

    /** #7 Holographic sci-fi construction blueprint scanline + live horizontal laser weld seam. */
    private fun drawConstructionHoloOverlay(
        graphics: GraphicsEngine,
        engine: GameEngine,
        unit: OrderableUnit,
        t: Float,
        phase: Float,
    ) {
        val atlas = WorldCombatVfxSprites.getAtlas(graphics) ?: return
        val progress = unit.buildProgress.coerceIn(0.02f, 0.992f)
        val screen = unit.getScreenRect()
        val left: Float
        val top: Float
        val right: Float
        val bottom: Float
        val off = unit.getTurretDrawOffset()
        val offX = off?.x ?: 0f
        val offY = (off?.y ?: 0f) - unit.height
        if (screen != null && screen.width() > 6f && screen.height() > 6f) {
            left = screen.left + offX
            top = screen.top + offY
            right = screen.right + offX
            bottom = screen.bottom + offY
        } else {
            val r = (unit.radius * 1.15f).coerceIn(14f, 64f)
            val cx = unit.x + offX - engine.cameraRenderX
            val cy = unit.y + offY - engine.cameraRenderY
            left = cx - r; top = cy - r; right = cx + r; bottom = cy + r
        }
        val w = right - left
        val h = bottom - top
        val weldY = bottom - h * progress
        val pulse = 0.72f + 0.28f * sin(t * 7.5f + phase)

        // 1. Translucent cyan-blue holographic blueprint grid over the unbuilt upper silhouette strip.
        val holoH = (weldY - top).coerceAtLeast(3f)
        spritePaint.setColorFilter(holoScanCyanFilter)
        spritePaint.setARGB((pulse * 128f).roundToInt().coerceIn(32, 155), 255, 255, 255)
        dstRect.set(left + w * 0.05f, top, right - w * 0.05f, top + holoH)
        graphics.drawImage(atlas, WorldCombatVfxSprites.HOLO_BLUEPRINT_SCAN, dstRect, spritePaint)

        // 2. Razor-sharp glowing horizontal laser-weld frontier line right at live build height.
        val cx = (left + right) * 0.5f
        val barLen = w * 0.96f
        val barThick = (4.5f + w * 0.04f).coerceIn(4.5f, 9.5f)
        spritePaint.setColorFilter(holoWeldLineFilter)
        spritePaint.setARGB((pulse * 225f).roundToInt().coerceIn(110, 240), 255, 255, 255)
        dstRect.set(cx - barThick * 0.5f, weldY - barLen * 0.5f, cx + barThick * 0.5f, weldY + barLen * 0.5f)
        graphics.save()
        try {
            graphics.rotate(90f, cx, weldY)
            graphics.drawImage(atlas, WorldCombatVfxSprites.LASER_BEAM_CORE, dstRect, spritePaint)
        } finally {
            graphics.restore()
        }

        // 3. Soft glowing weld-spark node gliding horizontally back and forth across the construction frontier!
        val sweep = sin(t * 4.4f + phase * 1.7f)
        val nodeX = cx + sweep * (w * 0.38f)
        val nodeSz = (8.0f + w * 0.08f).coerceIn(8f, 16f)
        spritePaint.setColorFilter(holoWeldLineFilter)
        spritePaint.setARGB(215, 255, 255, 255)
        dstRect.set(nodeX - nodeSz * 0.5f, weldY - nodeSz * 0.5f, nodeX + nodeSz * 0.5f, weldY + nodeSz * 0.5f)
        graphics.drawImage(atlas, WorldCombatVfxSprites.OPTICAL_FLARE, dstRect, spritePaint)
        spritePaint.setColorFilter(null)

        if (allowUnitEmit(holoSparkUnitId, holoSparkLastTime, unit.id, t, 0.24f)) {
            val worldWeldX = nodeX + engine.cameraRenderX
            val worldWeldY = weldY + engine.cameraRenderY + unit.height
            WorldCombatParticles.emitFactoryWeldingSpark(worldWeldX, worldWeldY, unit.height + 2f)
        }
    }

    private fun loadEmissiveTexture(entry: EmissiveCacheEntry, graphics: GraphicsEngine): BitmapOrTexture? {
        synchronized(entry) {
            entry.texture?.let { return it }
            if (entry.loadFailed) return null
            val loaded = runCatching { loadHdTextureFromResource(graphics, entry.resourcePath) }.getOrNull()
            if (loaded == null || loaded.width <= 0 || loaded.height <= 0) {
                entry.loadFailed = true
                return null
            }
            entry.texture = loaded
            return loaded
        }
    }

    // -------------------------------------------------------------------------
    // Velocity & Motion-Gating Helper (Zero Thruster Plumes When Stationary!)
    // -------------------------------------------------------------------------

    /**
     * Computes true instantaneous world-space movement speed matching `OrderableUnit.java:644-705`:
     * sliding units (`isMoveSlidingMode()`) use `(speedX, speedY)`, while non-sliding units use
     * `abs(moveThrottle) * getMoveSpeed()`.
     */
    internal fun computeEffectiveSpeed(unit: OrderableUnit): Float {
        val slideSpeed = hypot(unit.speedX, unit.speedY)
        if (unit.isMoveSlidingMode()) return slideSpeed
        val throttleSpeed = abs(unit.moveThrottle) * unit.getMoveSpeed().coerceAtLeast(0f)
        return maxOf(slideSpeed, throttleSpeed)
    }

    /**
     * Returns `0f` when stationary (`speed <= 0.08f`), ramping smoothly from `0f -> 1f` as the
     * unit accelerates to cruise speed so parked/hovering aircraft & hovertanks never emit plumes.
     */
    internal fun computeMoveFactor(speed: Float, maxSpeed: Float): Float {
        if (!speed.isFinite() || speed <= 0.08f) return 0f
        val cruiseRef = (maxSpeed.coerceAtLeast(0.6f) * 0.42f).coerceAtLeast(0.28f)
        return ((speed - 0.08f) / cruiseRef).coerceIn(0f, 1.25f)
    }

    // -------------------------------------------------------------------------
    // Vanilla Java Mobile Units (Aircraft Plumes, Contrails, Rotor Wash, Hovertanks)
    // -------------------------------------------------------------------------

    fun onOrderableUnitOverlay(unit: OrderableUnit) {
        if (unit is Building || unit is CustomUnit) return
        if (!isEnabled() || unit.dead || unit.removed) return
        val engine = GameEngine.getInstance() ?: return
        val graphics = engine.graphics ?: return
        val t = WorldCombatParticles.currentVisualTime()
        val phase = ((unit.id and 255L).toFloat()) * 0.47f

        // #7 Holographic blueprint construction scanline on large experimental mobile units under construction.
        if (unit.buildProgress < 0.995f) {
            if (unit.buildProgress >= 0.02f && unit.radius >= 24f) {
                drawConstructionHoloOverlay(graphics, engine, unit, t, phase)
            }
            return
        }

        val atlas = WorldCombatVfxSprites.getAtlas(graphics) ?: return
        val camX = engine.cameraRenderX
        val camY = engine.cameraRenderY
        val off = unit.getTurretDrawOffset()
        val sx = unit.x + (off?.x ?: 0f) - camX
        val sy = unit.y + (off?.y ?: 0f) - camY - unit.height
        val angleDeg = unit.getDrawAngle(false)
        val scale = unit.getRenderScale()
        val speed = computeEffectiveSpeed(unit)
        val moveT = computeMoveFactor(speed, unit.getMoveSpeed())

        // #2 Dynamic battlefield tank tread tracks & turning dust on tracked land armor.
        if (moveT > 0.14f && unit.height <= 3f && isTrackedVanillaUnit(unit)) {
            maybeEmitTankTreadMark(engine, unit, angleDeg, t, trackW = (unit.radius * 1.38f).coerceIn(12f, 38f))
        }

        when (unit) {
            // === 武装直升机 (GunShip): 1 个中置尾喷口，仅移动时点火 ===
            is GunShip -> {
                if (moveT > 0.01f) {
                    val len = (6.5f + 8.5f * moveT) * scale
                    val w = (3.4f + 1.2f * moveT) * scale
                    drawThrusterPlume(graphics, atlas, sx, sy, angleDeg, 0f, -13.2f * scale, w, len, jetAmberOuter, jetAmberCore, t, phase)
                    if (moveT > 0.55f && allowUnitEmit(contrailUnitId, contrailLastTime, unit.id, t, 0.055f)) {
                        emitEngineWakeAt(unit, angleDeg, 0f, -14.2f * scale, speed, 0.72f * scale, amber = true)
                    }
                }
            }

            // === 原版拦截机 (AirShip): 1 个精确对齐喷口的超音速离子尾焰 + 高速尾迹 + 音爆云锥 ===
            is AirShip -> {
                if (moveT > 0.01f) {
                    val len = (8.0f + 10.5f * moveT) * scale
                    val w = (3.6f + 1.3f * moveT) * scale
                    drawThrusterPlume(graphics, atlas, sx, sy, angleDeg, -0.3f * scale, -9.5f * scale, w, len, jetCyanOuter, jetCyanCore, t, phase, extraOuter = jetBlueOuter)
                    if (moveT > 0.45f && allowUnitEmit(contrailUnitId, contrailLastTime, unit.id, t, 0.038f)) {
                        emitEngineWakeAt(unit, angleDeg, -0.3f * scale, -11.5f * scale, speed, 0.88f * scale, amber = false)
                        emitSingleContrailAt(unit, angleDeg, -0.3f * scale, -12.0f * scale, speed, 0.72f * scale)
                    }
                    if (moveT >= 1.02f && allowUnitEmit(sonicUnitId, sonicLastTime, unit.id, t, 5.0f)) {
                        WorldCombatParticles.emitSonicBoomCone(unit.x, unit.y, unit.height, angleDeg, 0.82f * scale)
                    }
                }
            }

            // === 运输机 (Dropship): 帅气双发蓝青涡喷尾焰 + 翼尖凝结尾迹 (仅移动时显示) ===
            is Dropship -> {
                if (moveT > 0.01f) {
                    val len = (9.0f + 11.0f * moveT) * scale
                    val w = (4.0f + 1.4f * moveT) * scale
                    drawThrusterPlume(graphics, atlas, sx, sy, angleDeg, -7.5f * scale, -18.2f * scale, w, len, jetCyanOuter, jetCyanCore, t, phase, extraOuter = jetBlueOuter)
                    drawThrusterPlume(graphics, atlas, sx, sy, angleDeg, 7.5f * scale, -18.2f * scale, w, len, jetCyanOuter, jetCyanCore, t, phase + 1.1f, extraOuter = jetBlueOuter)
                    if (moveT > 0.45f && allowUnitEmit(contrailUnitId, contrailLastTime, unit.id, t, 0.042f)) {
                        emitWingtipContrailPair(unit, angleDeg, 20.5f * scale, -2.5f * scale, speed, 0.92f * scale)
                        emitEngineWakeAt(unit, angleDeg, -7.5f * scale, -20.5f * scale, speed, 0.85f * scale, amber = false)
                        emitEngineWakeAt(unit, angleDeg, 7.5f * scale, -20.5f * scale, speed, 0.85f * scale, amber = false)
                    }
                }
            }

            // === 直升机 (Java Helicopter): 明显可见的旋翼空气扰动 (真位移折射 + 双层气流环 + 水/尘下洗) ===
            is Helicopter -> {
                if (unit.height > 4f) {
                    emitHelicopterRotorWash(graphics, atlas, engine, unit, sx, sy, 36f * scale, 30f * scale, t, phase)
                }
            }

            // === 两栖喷气机 (Java AmphibiousJet 兼容) ===
            is AmphibiousJet -> {
                if (unit.height > 2.0f && moveT > 0.01f) {
                    val len = (9.5f + 10.5f * moveT) * scale
                    val w = (4.6f + 1.4f * moveT) * scale
                    drawThrusterPlume(graphics, atlas, sx, sy, angleDeg, 0f, -6.5f * scale, w, len, jetAmberOuter, jetAmberCore, t, phase, extraOuter = jetAmberMid)
                    if (moveT > 0.50f && allowUnitEmit(contrailUnitId, contrailLastTime, unit.id, t, 0.045f)) {
                        emitWingtipContrailPair(unit, angleDeg, 12.0f * scale, -2.0f * scale, speed, 0.72f * scale)
                    }
                }
            }

            // === 悬浮坦克 (HoverTank): 精确贴合尾部 (-5.8)，仅移动时显示 ===
            is HoverTank -> {
                if (moveT > 0.01f) {
                    val len = (4.8f + 5.8f * moveT) * scale
                    val w = (2.8f + 0.9f * moveT) * scale
                    drawThrusterPlume(graphics, atlas, sx, sy, angleDeg, 0f, -5.8f * scale, w, len, hoverGreenOuter, jetCyanCore, t, phase)
                }
            }

            // === 重型气垫坦克 (HeavyHoverTank): 双喷口精确贴合尾部 (-8.5)，仅移动时显示 ===
            is HeavyHoverTank -> {
                if (moveT > 0.01f) {
                    val len = (5.8f + 6.5f * moveT) * scale
                    val w = (3.0f + 1.0f * moveT) * scale
                    drawThrusterPlume(graphics, atlas, sx, sy, angleDeg, -4.6f * scale, -8.5f * scale, w, len, hoverGreenOuter, jetCyanCore, t, phase)
                    drawThrusterPlume(graphics, atlas, sx, sy, angleDeg, 4.6f * scale, -8.5f * scale, w, len, hoverGreenOuter, jetCyanCore, t, phase + 1.4f)
                }
            }

            // === 气垫船 (Hovercraft): 精确贴合尾裙 (-14.2)，仅移动时显示 ===
            is Hovercraft -> {
                if (moveT > 0.01f) {
                    val len = (5.2f + 5.6f * moveT) * scale
                    val w = (3.2f + 0.9f * moveT) * scale
                    drawThrusterPlume(graphics, atlas, sx, sy, angleDeg, 0f, -14.2f * scale, w, len, jetCyanOuter, jetCyanCore, t, phase)
                }
            }

            // === 概念性悬浮坦克 (ExperimentalHoverTank): 3 个尾焰 (中主推 + 左右侧推)，精确贴合尾部，仅移动时显示 ===
            is ExperimentalHoverTank -> {
                if (moveT > 0.01f) {
                    val mainLen = (11.0f + 10.0f * moveT) * scale
                    val mainW = (5.8f + 1.6f * moveT) * scale
                    val sideLen = (7.5f + 7.2f * moveT) * scale
                    val sideW = (3.8f + 1.1f * moveT) * scale
                    // Central heavy emerald-cyan plasma main thruster
                    drawThrusterPlume(graphics, atlas, sx, sy, angleDeg, 0f, -36.5f * scale, mainW, mainLen, hoverGreenOuter, jetCyanCore, t, phase, extraOuter = jetCyanOuter)
                    // Twin flanking rear thrusters
                    drawThrusterPlume(graphics, atlas, sx, sy, angleDeg, -12.5f * scale, -35.2f * scale, sideW, sideLen, hoverGreenOuter, jetCyanCore, t, phase + 0.9f)
                    drawThrusterPlume(graphics, atlas, sx, sy, angleDeg, 12.5f * scale, -35.2f * scale, sideW, sideLen, hoverGreenOuter, jetCyanCore, t, phase + 1.8f)
                }
            }
        }
        spritePaint.setColorFilter(null)
    }

    // -------------------------------------------------------------------------
    // CustomUnit (Aircraft Plumes, Contrails, Rotors, Air Disturbance, MO Buildings)
    // -------------------------------------------------------------------------

    fun onCustomUnitOverlay(unit: CustomUnit) {
        if (!isEnabled() || unit.dead || unit.removed) return
        val name = unit.meta?.name ?: return
        val engine = GameEngine.getInstance() ?: return
        val graphics = engine.graphics ?: return

        val t = WorldCombatParticles.currentVisualTime()
        val phase = ((unit.id and 255L).toFloat()) * 0.43f

        // #7 Holographic construction blueprint scanline + live weld frontier on buildings & experimentals under construction.
        if (unit.buildProgress < 0.995f) {
            if (unit.buildProgress >= 0.02f && (unit.isBuilding || unit.radius >= 24f)) {
                drawConstructionHoloOverlay(graphics, engine, unit, t, phase)
            }
            return
        }

        // 1. Custom Buildings: Mental Omega 3D artist-integrated flashing lights + voltage brownout flicker & arcs (#1).
        if (unit.isBuilding) {
            val hpRatio = if (unit.maxHp > 1f) (unit.hp / unit.maxHp).coerceIn(0f, 1f) else 1f
            val brownout = computeBrownoutFactor(hpRatio, t, phase)
            if (hpRatio < 0.45f && allowUnitEmit(arcUnitId, arcLastTime, unit.id, t, 0.78f)) {
                WorldCombatParticles.emitDamagedElectricArc(unit.x, unit.y, unit.height, unit.radius)
            }
            val steadyIntensity = resolveCustomBuildingEmissiveIntensity(unit, name, t, phase) * brownout
            if (steadyIntensity > 0.04f) {
                drawUnitOverlayFromCache(graphics, engine, unit, emissiveCache, steadyIntensity, maxAlpha = 210f)
            }
            val flashIntensity = resolveCustomBuildingFlashIntensity(unit, name, t, phase) * brownout
            if (flashIntensity > 0.04f) {
                drawUnitOverlayFromCache(graphics, engine, unit, flashCache, flashIntensity, maxAlpha = 255f)
            }
            return
        }

        val atlas = WorldCombatVfxSprites.getAtlas(graphics) ?: return
        val camX = engine.cameraRenderX
        val camY = engine.cameraRenderY
        val off = unit.getTurretDrawOffset()
        val sx = unit.x + (off?.x ?: 0f) - camX
        val sy = unit.y + (off?.y ?: 0f) - camY - unit.height
        val angleDeg = unit.getDrawAngle(false)
        val scale = unit.getRenderScale()
        val speed = computeEffectiveSpeed(unit)
        val moveT = computeMoveFactor(speed, unit.getMoveSpeed())

        // #2 Dynamic tank tread tracks & turning dust on custom tracked armor.
        if (moveT > 0.14f && unit.height <= 3f && isTrackedCustomUnit(name)) {
            maybeEmitTankTreadMark(engine, unit, angleDeg, t, trackW = (unit.radius * 1.38f).coerceIn(12f, 40f))
        }

        when (name) {
            // === 原版替换直升机 (c_helicopter): 旋翼空气扰动 (真位移折射 + 双层气流环 + 下洗水花/沙尘)! ===
            "c_helicopter" -> {
                if (unit.height > 4f) {
                    emitHelicopterRotorWash(graphics, atlas, engine, unit, sx, sy, 36f * scale, 30f * scale, t, phase)
                }
            }

            // === AA 激光射束战机: 严格对齐双发引擎 (±10.0, -22.0, 无中置垂尾喷口!) + 加速瞬间超音速音爆云锥 (#4)! ===
            "aaBeamGunship", "aaBeamGunship_afterburn" -> {
                val isAfterburn = name.equals("aaBeamGunship_afterburn", ignoreCase = true)
                val abSlot = ((unit.id * 2654435761L) ushr 24).toInt() and EMIT_MASK
                if (isAfterburn) {
                    val wasRecentlyAfterburn = afterburnActiveId[abSlot] == unit.id && (t - afterburnActiveTime[abSlot]) < 0.45f
                    afterburnActiveId[abSlot] = unit.id
                    afterburnActiveTime[abSlot] = t
                    if (!wasRecentlyAfterburn && allowUnitEmit(sonicUnitId, sonicLastTime, unit.id, t, 1.4f)) {
                        WorldCombatParticles.emitSonicBoomCone(unit.x, unit.y, unit.height, angleDeg, 1.18f * scale)
                    }
                    if (moveT > 0.01f || unit.height > 8f) {
                        val boost = maxOf(moveT, 0.85f)
                        val surge = 1.0f + 0.15f * sin(t * 32f + phase)
                        val lenMain = (22.0f + 9.0f * boost) * surge * scale
                        val wMain = 6.8f * (0.94f + 0.08f * sin(t * 26f + phase)) * scale
                        drawThrusterPlume(graphics, atlas, sx, sy, angleDeg, -10.0f * scale, -22.0f * scale, wMain, lenMain, jetAmberOuter, jetAmberCore, t, phase, extraOuter = jetAmberMid)
                        drawThrusterPlume(graphics, atlas, sx, sy, angleDeg, 10.0f * scale, -22.0f * scale, wMain, lenMain, jetAmberOuter, jetAmberCore, t, phase + 1.5f, extraOuter = jetAmberMid)
                        if (moveT > 0.25f && allowUnitEmit(contrailUnitId, contrailLastTime, unit.id, t, 0.036f)) {
                            emitWingtipContrailPair(unit, angleDeg, 14.5f * scale, 12.0f * scale, speed, 1.05f * scale)
                            emitHeavyCenterWakeAt(unit, angleDeg, -10.0f * scale, -24.5f * scale, speed, 0.82f * scale)
                            emitHeavyCenterWakeAt(unit, angleDeg, 10.0f * scale, -24.5f * scale, speed, 0.82f * scale)
                        }
                    }
                } else if (moveT > 0.01f) {
                    val lenMain = (10.5f + 10.0f * moveT) * scale
                    val wMain = (4.6f + 1.2f * moveT) * scale
                    drawThrusterPlume(graphics, atlas, sx, sy, angleDeg, -10.0f * scale, -22.0f * scale, wMain, lenMain, jetCyanOuter, jetCyanCore, t, phase, extraOuter = jetBlueOuter)
                    drawThrusterPlume(graphics, atlas, sx, sy, angleDeg, 10.0f * scale, -22.0f * scale, wMain, lenMain, jetCyanOuter, jetCyanCore, t, phase + 1.4f, extraOuter = jetBlueOuter)
                    if (moveT > 0.45f && allowUnitEmit(contrailUnitId, contrailLastTime, unit.id, t, 0.044f)) {
                        emitWingtipContrailPair(unit, angleDeg, 14.5f * scale, 12.0f * scale, speed, 0.85f * scale)
                        emitEngineWakeAt(unit, angleDeg, -10.0f * scale, -24.2f * scale, speed, 0.80f * scale, amber = false)
                        emitEngineWakeAt(unit, angleDeg, 10.0f * scale, -24.2f * scale, speed, 0.80f * scale, amber = false)
                    }
                }
            }

            // === 两栖喷气机 (CustomUnit): 空中移动时单发超音速尾焰 + 翼尖尾迹 ===
            "c_amphibiousJet" -> {
                if (unit.height > 2.0f && moveT > 0.01f) {
                    val len = (9.5f + 11.0f * moveT) * scale
                    val w = (4.6f + 1.4f * moveT) * scale
                    drawThrusterPlume(graphics, atlas, sx, sy, angleDeg, 0f, -6.5f * scale, w, len, jetAmberOuter, jetAmberCore, t, phase, extraOuter = jetAmberMid)
                    if (moveT > 0.48f && allowUnitEmit(contrailUnitId, contrailLastTime, unit.id, t, 0.042f)) {
                        emitWingtipContrailPair(unit, angleDeg, 12.0f * scale, -2.0f * scale, speed, 0.78f * scale)
                        emitEngineWakeAt(unit, angleDeg, 0f, -9.0f * scale, speed, 0.82f * scale, amber = true)
                    }
                }
            }

            // === 拦截机 (c_interceptor): 精确对齐 (-0.3, -9.5) 超音速蓝青尾焰 + 尾迹 + 音爆云锥 ===
            "c_interceptor" -> {
                if (moveT > 0.01f) {
                    val len = (8.5f + 10.5f * moveT) * scale
                    val w = (3.6f + 1.3f * moveT) * scale
                    drawThrusterPlume(graphics, atlas, sx, sy, angleDeg, -0.3f * scale, -9.5f * scale, w, len, jetCyanOuter, jetCyanCore, t, phase, extraOuter = jetBlueOuter)
                    if (moveT > 0.42f && allowUnitEmit(contrailUnitId, contrailLastTime, unit.id, t, 0.038f)) {
                        emitEngineWakeAt(unit, angleDeg, -0.3f * scale, -11.5f * scale, speed, 0.88f * scale, amber = false)
                        emitSingleContrailAt(unit, angleDeg, -0.3f * scale, -12.0f * scale, speed, 0.72f * scale)
                    }
                    if (moveT >= 1.02f && allowUnitEmit(sonicUnitId, sonicLastTime, unit.id, t, 5.0f)) {
                        WorldCombatParticles.emitSonicBoomCone(unit.x, unit.y, unit.height, angleDeg, 0.84f * scale)
                    }
                }
            }

            // === 重型拦截机 (heavyInterceptor): 高速双发超音速锐利尾焰 + 双翼尖尾迹 + 音爆云锥 ===
            "heavyInterceptor" -> {
                if (moveT > 0.01f) {
                    val len = (11.5f + 13.5f * moveT) * scale
                    val w = (4.4f + 1.5f * moveT) * scale
                    drawThrusterPlume(graphics, atlas, sx, sy, angleDeg, -5.8f * scale, -16.0f * scale, w, len, jetCyanOuter, jetCyanCore, t, phase, extraOuter = jetBlueOuter)
                    drawThrusterPlume(graphics, atlas, sx, sy, angleDeg, 5.8f * scale, -16.0f * scale, w, len, jetCyanOuter, jetCyanCore, t, phase + 1.2f, extraOuter = jetBlueOuter)
                    if (moveT > 0.42f && allowUnitEmit(contrailUnitId, contrailLastTime, unit.id, t, 0.036f)) {
                        emitWingtipContrailPair(unit, angleDeg, 14.6f * scale, -4.5f * scale, speed, 0.90f * scale)
                        emitEngineWakeAt(unit, angleDeg, -5.8f * scale, -18.5f * scale, speed, 0.88f * scale, amber = false)
                        emitEngineWakeAt(unit, angleDeg, 5.8f * scale, -18.5f * scale, speed, 0.88f * scale, amber = false)
                    }
                    if (moveT >= 1.02f && allowUnitEmit(sonicUnitId, sonicLastTime, unit.id, t, 4.8f)) {
                        WorldCombatParticles.emitSonicBoomCone(unit.x, unit.y, unit.height, angleDeg, 1.05f * scale)
                    }
                }
            }

            // === 火蜂战机 (fireBee): 60fps 反向双涡轮 + 仅移动时启用的 3 尾喷口 + 尾迹 ===
            "fireBee" -> {
                val spinDeg = t * 340f + phase * 60f
                drawUnitSpinningRotor(graphics, atlas, sx, sy, angleDeg, -12.3f * scale, 6.4f * scale, 13.2f * scale, spinDeg)
                drawUnitSpinningRotor(graphics, atlas, sx, sy, angleDeg, 12.3f * scale, 6.4f * scale, 13.2f * scale, -spinDeg)
                if (moveT > 0.01f) {
                    val sideLen = (7.2f + 7.5f * moveT) * scale
                    val midLen = (9.0f + 9.2f * moveT) * scale
                    drawThrusterPlume(graphics, atlas, sx, sy, angleDeg, -12.0f * scale, -16.2f * scale, 3.8f * scale, sideLen, jetAmberOuter, jetAmberCore, t, phase, plumeAngleOffsetDeg = 18f)
                    drawThrusterPlume(graphics, atlas, sx, sy, angleDeg, 12.0f * scale, -16.2f * scale, 3.8f * scale, sideLen, jetAmberOuter, jetAmberCore, t, phase + 1.4f, plumeAngleOffsetDeg = -18f)
                    drawThrusterPlume(graphics, atlas, sx, sy, angleDeg, 0f, -21.8f * scale, 4.4f * scale, midLen, jetCyanOuter, jetCyanCore, t, phase + 0.7f, extraOuter = jetBlueOuter)
                    if (moveT > 0.50f && allowUnitEmit(contrailUnitId, contrailLastTime, unit.id, t, 0.048f)) {
                        emitEngineWakeAt(unit, angleDeg, 0f, -24.0f * scale, speed, 0.85f * scale, amber = false)
                    }
                }
            }

            // === 实验悬浮型气垫船 (experimentalGunship / Landed): 四翼涡轮改在 LegManager 本体下层绘制并随部署收拢隐藏，此处仅保留空中移动尾焰 ===
            "experimentalGunship", "experimentalGunshipLanded" -> {
                val landed = name.equals("experimentalGunshipLanded", ignoreCase = true)
                if (!landed && moveT > 0.01f) {
                    val len = (11.0f + 11.5f * moveT) * scale
                    val w = (5.4f + 1.5f * moveT) * scale
                    drawThrusterPlume(graphics, atlas, sx, sy, angleDeg, -22.5f * scale, -44.0f * scale, w, len, jetVioletOuter, jetVioletCore, t, phase, extraOuter = jetBlueOuter)
                    drawThrusterPlume(graphics, atlas, sx, sy, angleDeg, 22.5f * scale, -44.0f * scale, w, len, jetVioletOuter, jetVioletCore, t, phase + 1.5f, extraOuter = jetBlueOuter)
                    if (moveT > 0.45f && allowUnitEmit(contrailUnitId, contrailLastTime, unit.id, t, 0.050f)) {
                        emitEngineWakeAt(unit, angleDeg, -22.5f * scale, -47.0f * scale, speed, 1.05f * scale, amber = false)
                        emitEngineWakeAt(unit, angleDeg, 22.5f * scale, -47.0f * scale, speed, 1.05f * scale, amber = false)
                    }
                }
            }

            // === 飞行堡垒 (experimentalDropship): 5 个差异化引擎 (超大中置聚变主推 + 2 内侧离子推 + 2 外翼辅助琥珀推) + 重型尾迹 (仅移动时显示) ===
            "experimentalDropship" -> {
                if (moveT > 0.01f) {
                    val surge = 1.0f + 0.10f * sin(t * 24f + phase)
                    // 1. MASSIVE differentiated central main fusion thruster (3-layer magnetic sheath + Mach core + plasma wake + heat shimmer)
                    val centerLen = (21.0f + 14.5f * moveT) * surge * scale
                    val centerW = (8.2f + 2.2f * moveT) * scale
                    drawHeavyCentralFusionPlume(graphics, atlas, sx, sy, angleDeg, 0f, -38.8f * scale, centerW, centerLen, t, phase)

                    // 2. Twin inner main ion thrusters (crisp electric cyan)
                    val innerLen = (12.0f + 9.5f * moveT) * scale
                    val innerW = (4.8f + 1.2f * moveT) * scale
                    drawThrusterPlume(graphics, atlas, sx, sy, angleDeg, -10.2f * scale, -36.5f * scale, innerW, innerLen, jetCyanOuter, jetCyanCore, t, phase + 0.4f, extraOuter = jetBlueOuter)
                    drawThrusterPlume(graphics, atlas, sx, sy, angleDeg, 10.2f * scale, -36.5f * scale, innerW, innerLen, jetCyanOuter, jetCyanCore, t, phase + 1.5f, extraOuter = jetBlueOuter)

                    // 3. Twin outer swept-wing auxiliary booster jets (warm amber-orange contrast)
                    val outerLen = (8.8f + 6.8f * moveT) * scale
                    val outerW = (3.8f + 0.9f * moveT) * scale
                    drawThrusterPlume(graphics, atlas, sx, sy, angleDeg, -22.8f * scale, -25.5f * scale, outerW, outerLen, jetAmberOuter, jetAmberCore, t, phase + 0.8f)
                    drawThrusterPlume(graphics, atlas, sx, sy, angleDeg, 22.8f * scale, -25.5f * scale, outerW, outerLen, jetAmberOuter, jetAmberCore, t, phase + 2.1f)

                    if (moveT > 0.35f && allowUnitEmit(contrailUnitId, contrailLastTime, unit.id, t, 0.042f)) {
                        emitHeavyCenterWakeAt(unit, angleDeg, 0f, -43.5f * scale, speed, 1.35f * scale)
                        emitWingtipContrailPair(unit, angleDeg, 30.5f * scale, -22.5f * scale, speed, 1.15f * scale)
                    }
                }
            }

            // === 轰炸机 (bomber): 5 个引擎 (1 尾主推 + 2 内翼 + 2 外翼) + 翼尖尾迹 (仅移动时显示) ===
            "bomber" -> {
                if (moveT > 0.01f) {
                    val mainLen = (11.0f + 9.5f * moveT) * scale
                    val inLen = (7.2f + 6.5f * moveT) * scale
                    val outLen = (6.0f + 5.6f * moveT) * scale
                    // Center main tail jet
                    drawThrusterPlume(graphics, atlas, sx, sy, angleDeg, 0f, -21.5f * scale, 4.6f * scale, mainLen, jetAmberOuter, jetAmberCore, t, phase, extraOuter = jetAmberMid)
                    // Inner twin under-wing engines
                    drawThrusterPlume(graphics, atlas, sx, sy, angleDeg, -10.8f * scale, -6.2f * scale, 3.2f * scale, inLen, jetAmberOuter, jetAmberCore, t, phase + 0.7f)
                    drawThrusterPlume(graphics, atlas, sx, sy, angleDeg, 10.8f * scale, -6.2f * scale, 3.2f * scale, inLen, jetAmberOuter, jetAmberCore, t, phase + 1.5f)
                    // Outer twin under-wing engines
                    drawThrusterPlume(graphics, atlas, sx, sy, angleDeg, -16.8f * scale, -6.2f * scale, 2.7f * scale, outLen, jetAmberOuter, jetAmberCore, t, phase + 1.1f)
                    drawThrusterPlume(graphics, atlas, sx, sy, angleDeg, 16.8f * scale, -6.2f * scale, 2.7f * scale, outLen, jetAmberOuter, jetAmberCore, t, phase + 2.0f)
                    if (moveT > 0.40f && allowUnitEmit(contrailUnitId, contrailLastTime, unit.id, t, 0.044f)) {
                        emitWingtipContrailPair(unit, angleDeg, 21.4f * scale, -3.5f * scale, speed, 0.96f * scale)
                        emitEngineWakeAt(unit, angleDeg, 0f, -24.0f * scale, speed, 0.92f * scale, amber = true)
                    }
                }
            }

            // === 侦察无人机 (spyDrone): 高速锐利高空尾焰 + 细长高空翼尖凝结尾迹 (仅移动时显示) ===
            "spyDrone" -> {
                if (moveT > 0.01f) {
                    val len = (9.5f + 11.5f * moveT) * scale
                    val w = (3.1f + 1.1f * moveT) * scale
                    drawThrusterPlume(graphics, atlas, sx, sy, angleDeg, 0f, -19.8f * scale, w, len, jetCyanOuter, jetCyanCore, t, phase, extraOuter = jetBlueOuter)
                    if (moveT > 0.40f && allowUnitEmit(contrailUnitId, contrailLastTime, unit.id, t, 0.036f)) {
                        emitWingtipContrailPair(unit, angleDeg, 20.5f * scale, 1.5f * scale, speed, 0.78f * scale)
                        emitEngineWakeAt(unit, angleDeg, 0f, -22.2f * scale, speed, 0.78f * scale, amber = false)
                    }
                }
            }

            // === 导弹飞艇 (missileAirship): 3 发引擎仅移动时点火 + 尾迹 ===
            "missileAirship" -> {
                if (moveT > 0.01f) {
                    val sideLen = (8.0f + 7.5f * moveT) * scale
                    val midLen = (9.5f + 9.0f * moveT) * scale
                    drawThrusterPlume(graphics, atlas, sx, sy, angleDeg, -9.8f * scale, -8.5f * scale, 3.8f * scale, sideLen, jetAmberOuter, jetAmberCore, t, phase)
                    drawThrusterPlume(graphics, atlas, sx, sy, angleDeg, 9.8f * scale, -8.5f * scale, 3.8f * scale, sideLen, jetAmberOuter, jetAmberCore, t, phase + 1.2f)
                    drawThrusterPlume(graphics, atlas, sx, sy, angleDeg, 0f, -18.5f * scale, 4.4f * scale, midLen, jetAmberOuter, jetAmberCore, t, phase + 0.6f, extraOuter = jetAmberMid)
                    if (moveT > 0.45f && allowUnitEmit(contrailUnitId, contrailLastTime, unit.id, t, 0.050f)) {
                        emitEngineWakeAt(unit, angleDeg, 0f, -21.0f * scale, speed, 0.88f * scale, amber = true)
                    }
                }
            }

            // === 轻型武装直升机 (lightGunship, imageScale=0.7!): 无尾焰! 精确缩放居中双涵道旋翼 + 明显空气扰动下洗 ===
            "lightGunship" -> {
                val spinDeg = t * 420f + phase * 60f
                val rx = 8.0f * scale
                val rf = -0.6f * scale
                val rDiam = 6.6f * scale
                drawUnitSpinningRotor(graphics, atlas, sx, sy, angleDeg, -rx, rf, rDiam, spinDeg)
                drawUnitSpinningRotor(graphics, atlas, sx, sy, angleDeg, rx, rf, rDiam, -spinDeg)
                if (unit.height > 4f) {
                    val lx = sx + localOffsetToScreenDx(angleDeg, -rx, rf)
                    val ly = sy + localOffsetToScreenDy(angleDeg, -rx, rf)
                    val rxS = sx + localOffsetToScreenDx(angleDeg, rx, rf)
                    val ryS = sy + localOffsetToScreenDy(angleDeg, rx, rf)
                    drawRotorTipAirShear(graphics, atlas, lx, ly, rDiam * 1.55f, spinDeg * 1.2f, 0.32f)
                    drawRotorTipAirShear(graphics, atlas, rxS, ryS, rDiam * 1.55f, -spinDeg * 1.2f, 0.32f)
                    if (allowUnitEmit(rotorUnitId, rotorLastTime, unit.id, t, 0.19f)) {
                        val map = engine.map
                        val overWater = map != null && WorldCombatParticles.isWaterAt(map, unit.x, unit.y)
                        WorldCombatParticles.emitRotorAirDisturbance(
                            x = unit.x,
                            y = unit.y,
                            z = unit.height,
                            radius = 23f * scale,
                            strength = 0.64f,
                            overWater = overWater,
                        )
                    }
                }
            }

            // === 重型武装直升机 (largeGunship / heavyGunship): 缩放居中双旋翼 + 空气扰动 + 移动尾焰 ===
            "largeGunship", "heavyGunship" -> {
                val spinDeg = t * 340f + phase * 60f
                drawUnitSpinningRotor(graphics, atlas, sx, sy, angleDeg, -17.8f * scale, -1.5f * scale, 14.5f * scale, spinDeg)
                drawUnitSpinningRotor(graphics, atlas, sx, sy, angleDeg, 17.8f * scale, -1.5f * scale, 14.5f * scale, -spinDeg)
                if (unit.height > 4f && allowUnitEmit(rotorUnitId, rotorLastTime, unit.id, t, 0.26f)) {
                    val map = engine.map
                    val overWater = map != null && WorldCombatParticles.isWaterAt(map, unit.x, unit.y)
                    WorldCombatParticles.emitRotorAirDisturbance(
                        x = unit.x,
                        y = unit.y,
                        z = unit.height,
                        radius = 30f * scale,
                        strength = 0.42f,
                        overWater = overWater,
                    )
                }
                if (moveT > 0.01f) {
                    val len = (9.0f + 9.5f * moveT) * scale
                    drawThrusterPlume(graphics, atlas, sx, sy, angleDeg, 0f, -16.8f * scale, 4.8f * scale, len, jetCyanOuter, jetCyanCore, t, phase)
                }
            }

            // === 模块化蜘蛛激光防御 ===
            "modularSpider_laserdefense" -> {
                val maxE = unit.getMaxEnergy().coerceAtLeast(0.1f)
                val charge = (unit.currentEnergy / maxE).coerceIn(0f, 1f)
                drawLaserDefenceOpticalCore(graphics, atlas, sx, sy, charge, t, phase, scale = 0.72f * scale)
            }
        }
        spritePaint.setColorFilter(null)
    }

    // -------------------------------------------------------------------------
    // Helicopter Rotor Wash, Tank Tread Tracks & High-Speed Contrail Emitters
    // -------------------------------------------------------------------------

    private fun emitHelicopterRotorWash(
        graphics: GraphicsEngine,
        atlas: BitmapOrTexture,
        engine: GameEngine,
        unit: OrderableUnit,
        sx: Float,
        sy: Float,
        shearDiam: Float,
        washRadius: Float,
        t: Float,
        phase: Float,
    ) {
        drawRotorTipAirShear(graphics, atlas, sx, sy, shearDiam, t * 520f + phase * 40f, 0.36f)
        drawRotorTipAirShear(graphics, atlas, sx, sy, shearDiam * 0.72f, -t * 380f + phase * 22f, 0.24f)
        if (allowUnitEmit(rotorUnitId, rotorLastTime, unit.id, t, 0.18f)) {
            val map = engine.map
            val overWater = map != null && WorldCombatParticles.isWaterAt(map, unit.x, unit.y)
            val hoverStrength = (0.82f - (unit.height / 75f)).coerceIn(0.50f, 0.80f)
            WorldCombatParticles.emitRotorAirDisturbance(
                x = unit.x,
                y = unit.y,
                z = unit.height,
                radius = washRadius,
                strength = hoverStrength,
                overWater = overWater,
            )
        }
    }

    private fun isTrackedVanillaUnit(unit: OrderableUnit): Boolean =
        unit is Tank || unit is HeavyTank || unit is MegaTank || unit is ArtilleryTank ||
            unit is LaserTank || unit is MammothTank || unit is ExperimentalTank

    private fun isTrackedCustomUnit(name: String): Boolean = when (name) {
        "c_tank", "c_artillery", "heavyArtillery", "c_laserTank", "c_mammothTank",
        "c_experimentalTank", "plasmaTank", "missileTank", "heavyTank", "megaTank" -> true
        else -> false
    }

    private fun maybeEmitTankTreadMark(
        engine: GameEngine,
        unit: OrderableUnit,
        drawAngleDeg: Float,
        t: Float,
        trackW: Float,
    ) {
        val map = engine.map ?: return
        if (WorldCombatParticles.isWaterAt(map, unit.x, unit.y)) return
        val slot = ((unit.id * 2654435761L) ushr 24).toInt() and EMIT_MASK
        val prevT = treadLastTime[slot]
        val isSame = treadUnitId[slot] == unit.id
        if (isSame && t >= prevT && (t - prevT) < 0.11f) return
        val prevAng = treadLastAngle[slot]
        var dAng = abs(drawAngleDeg - prevAng) % 360f
        if (dAng > 180f) dAng = 360f - dAng
        val turningDust = isSame && dAng > 6.5f
        treadUnitId[slot] = unit.id
        treadLastTime[slot] = t
        treadLastAngle[slot] = drawAngleDeg
        WorldCombatParticles.emitTankTreadMark(unit.x, unit.y, drawAngleDeg, trackW, turningDust)
    }

    private fun emitSingleContrailAt(
        unit: OrderableUnit,
        drawAngleDeg: Float,
        localRight: Float,
        localForward: Float,
        speed: Float,
        scale: Float,
    ) {
        val tailX = tailDirectionX(drawAngleDeg)
        val tailY = tailDirectionY(drawAngleDeg)
        val drift = (14f + speed * 12f).coerceIn(14f, 44f)
        val dx = localOffsetToScreenDx(drawAngleDeg, localRight, localForward)
        val dy = localOffsetToScreenDy(drawAngleDeg, localRight, localForward)
        WorldCombatParticles.emitAircraftContrailWisp(
            x = unit.x + dx,
            y = unit.y + dy,
            z = unit.height.coerceAtLeast(2f),
            vx = tailX * drift,
            vy = tailY * drift,
            scale = scale,
        )
    }

    private fun emitWingtipContrailPair(
        unit: OrderableUnit,
        drawAngleDeg: Float,
        halfWingSpan: Float,
        localForward: Float,
        speed: Float,
        scale: Float,
    ) {
        val tailX = tailDirectionX(drawAngleDeg)
        val tailY = tailDirectionY(drawAngleDeg)
        val drift = (14f + speed * 12f).coerceIn(14f, 44f)
        val vx = tailX * drift
        val vy = tailY * drift
        val z = unit.height.coerceAtLeast(2f)

        val ldx = localOffsetToScreenDx(drawAngleDeg, -halfWingSpan, localForward)
        val ldy = localOffsetToScreenDy(drawAngleDeg, -halfWingSpan, localForward)
        WorldCombatParticles.emitAircraftContrailWisp(unit.x + ldx, unit.y + ldy, z, vx, vy, scale)

        val rdx = localOffsetToScreenDx(drawAngleDeg, halfWingSpan, localForward)
        val rdy = localOffsetToScreenDy(drawAngleDeg, halfWingSpan, localForward)
        WorldCombatParticles.emitAircraftContrailWisp(unit.x + rdx, unit.y + rdy, z, vx, vy, scale)
    }

    private fun emitEngineWakeAt(
        unit: OrderableUnit,
        drawAngleDeg: Float,
        localRight: Float,
        localForward: Float,
        speed: Float,
        scale: Float,
        amber: Boolean,
    ) {
        val dx = localOffsetToScreenDx(drawAngleDeg, localRight, localForward)
        val dy = localOffsetToScreenDy(drawAngleDeg, localRight, localForward)
        val tailX = tailDirectionX(drawAngleDeg)
        val tailY = tailDirectionY(drawAngleDeg)
        val jetSpd = (34f + speed * 18f).coerceIn(34f, 82f)
        WorldCombatParticles.emitAircraftJetWake(
            x = unit.x + dx,
            y = unit.y + dy,
            z = unit.height.coerceAtLeast(2f),
            vx = tailX * jetSpd,
            vy = tailY * jetSpd,
            scale = scale,
            amber = amber,
        )
    }

    private fun emitHeavyCenterWakeAt(
        unit: OrderableUnit,
        drawAngleDeg: Float,
        localRight: Float,
        localForward: Float,
        speed: Float,
        scale: Float,
    ) {
        val dx = localOffsetToScreenDx(drawAngleDeg, localRight, localForward)
        val dy = localOffsetToScreenDy(drawAngleDeg, localRight, localForward)
        val tailX = tailDirectionX(drawAngleDeg)
        val tailY = tailDirectionY(drawAngleDeg)
        val jetSpd = (42f + speed * 22f).coerceIn(42f, 96f)
        WorldCombatParticles.emitHeavyJetExhaustWake(
            x = unit.x + dx,
            y = unit.y + dy,
            z = unit.height.coerceAtLeast(2f),
            vx = tailX * jetSpd,
            vy = tailY * jetSpd,
            scale = scale,
        )
    }

    // -------------------------------------------------------------------------
    // Experimental Gunship 4-Corner Swivel VTOL Turbines (Drawn Under Body!)
    // -------------------------------------------------------------------------

    /**
     * Projects a leg's world-relative `(footX, footY)` onto the ship's unscaled lateral axis
     * matching `LegManager.java` (`attachX` aligns with `(-sin(angle), cos(angle))`).
     * Extended airborne turbines sit at `29..34`, while deployed turbines retract to `0`.
     */
    internal fun computeExperimentalGunshipTurbineLateralDist(
        footX: Float,
        footY: Float,
        bodyAngleDeg: Float,
        renderScale: Float = 1f,
    ): Float {
        val rad = bodyAngleDeg * DEG_TO_RAD
        val localRight = -sin(rad) * footX + cos(rad) * footY
        return abs(localRight) / renderScale.coerceAtLeast(0.1f)
    }

    /**
     * Maps a turbine pod's lateral distance from the hull centerline to `[0, 1]`:
     * `0` when deployed/retracted inside the hull (`<= 12`), smooth transition during deploy /
     * undeploy (`12..26`), and `1` when fully extended airborne (`>= 26`).
     */
    internal fun computeExperimentalGunshipTurbineVisibility(lateralDist: Float): Float =
        ((lateralDist - 12f) / 14f).coerceIn(0f, 1f)

    /**
     * Called at RETURN of `LegManager.draw(unit, frameDelta, drawOnTop = false, underAllUnits = false)`
     * so the 4 swivel turbines render strictly ON TOP of `turbine.png` and strictly UNDERNEATH the
     * ship's armored hull body — retracting cleanly inside the hull when deploying or deployed.
     */
    fun onAfterCustomUnitLegsUnderBody(unit: CustomUnit) {
        if (!isEnabled() || unit.dead || unit.removed || unit.isPlaceholder || unit.buildProgress < 0.995f) return
        val name = unit.meta?.name ?: return
        if (!name.equals("experimentalGunship", ignoreCase = true) &&
            !name.equals("experimentalGunshipLanded", ignoreCase = true)
        ) {
            return
        }
        val engine = GameEngine.getInstance() ?: return
        val graphics = engine.graphics ?: return
        val atlas = WorldCombatVfxSprites.getAtlas(graphics) ?: return
        val t = WorldCombatParticles.currentVisualTime()
        val phase = ((unit.id and 255L).toFloat()) * 0.43f
        val landed = name.equals("experimentalGunshipLanded", ignoreCase = true)
        drawExperimentalGunshipTurbines(graphics, atlas, engine, unit, landed, t, phase)
        spritePaint.setColorFilter(null)
    }

    private fun drawExperimentalGunshipTurbines(
        graphics: GraphicsEngine,
        atlas: BitmapOrTexture,
        engine: GameEngine,
        unit: CustomUnit,
        landed: Boolean,
        time: Float,
        phase: Float,
    ) {
        val legs = unit.legStates ?: return
        val meta = unit.meta ?: return
        val templates = meta.legTemplates ?: return
        val count = minOf(4, minOf(legs.size, templates.size))
        val camX = engine.cameraRenderX
        val camY = engine.cameraRenderY
        val scale = unit.getRenderScale()
        val bodyAngleDeg = if (meta.lock_leg_rotation_with_main_turret && unit.turrets != null &&
            meta.mainTurretIndex in unit.turrets.indices
        ) {
            unit.turrets[meta.mainTurretIndex].angle
        } else {
            unit.angle
        }

        for (i in 0 until count) {
            val leg = legs[i] ?: continue
            val tpl = templates[i] ?: continue
            if (tpl.isHidden || leg.alpha <= 0.01f) continue
            val lateralDist = computeExperimentalGunshipTurbineLateralDist(leg.footX, leg.footY, bodyAngleDeg, scale)
            val ext = computeExperimentalGunshipTurbineVisibility(lateralDist)
            if (ext <= 0.02f) continue

            val visAlpha = (ext * leg.alpha).coerceIn(0f, 1f)
            val armScreenX = unit.x + leg.footX - camX
            val armScreenY = unit.y + leg.footY - camY - leg.height - unit.height
            val rotDeg = leg.angle + leg.spinAngle + tpl.drawDirOffset + 90f
            val rotRad = rotDeg * DEG_TO_RAD
            val hubX = armScreenX - cos(rotRad) * (2.8f * scale)
            val hubY = armScreenY - sin(rotRad) * (2.8f * scale)

            val plasmaPulse = (if (landed) 0.30f else 0.65f) + 0.20f * sin(time * (if (landed) 4.2f else 7.5f) + phase + i * 1.4f)
            val glowSz = 16.0f * scale
            val glowAlpha = (plasmaPulse * 130f * visAlpha).roundToInt().coerceIn(0, 165)
            if (glowAlpha >= 8) {
                spritePaint.setColorFilter(jetVioletOuter)
                spritePaint.setARGB(glowAlpha, 255, 255, 255)
                dstRect.set(hubX - glowSz * 0.5f, hubY - glowSz * 0.5f, hubX + glowSz * 0.5f, hubY + glowSz * 0.5f)
                graphics.drawImage(atlas, WorldCombatVfxSprites.SOFT_GLOW, dstRect, spritePaint)
            }

            val dir = if (i == 0 || i == 3) 1f else -1f
            val spinSpeed = 75f + 240f * ext
            val rotorAngle = dir * (time * spinSpeed + phase * 55f + i * 33f)
            val rotorDiam = 12.6f * scale
            drawSpinningRotorAt(graphics, atlas, hubX, hubY, rotorDiam, rotorAngle, alphaByte = (245f * visAlpha).roundToInt().coerceIn(0, 245))
        }
    }

    // -------------------------------------------------------------------------
    // Laser Defence Building Optical Dome & Reticle Visual
    // -------------------------------------------------------------------------

    private fun drawLaserDefenceDomeVisual(
        graphics: GraphicsEngine,
        atlas: BitmapOrTexture,
        building: LaserDefence,
        time: Float,
        phase: Float,
    ) {
        val engine = GameEngine.getInstance() ?: return
        val maxE = building.getMaxEnergy().coerceAtLeast(0.1f)
        val charge = (building.currentEnergy / maxE).coerceIn(0f, 1f)
        val domeX = building.x - engine.cameraRenderX
        val domeY = building.y - 13.0f - engine.cameraRenderY - building.height
        val scale = if (building.techLevel >= 2) 1.15f else 1.0f
        drawLaserDefenceOpticalCore(graphics, atlas, domeX, domeY, charge, time, phase, scale)
    }

    private fun drawLaserDefenceOpticalCore(
        graphics: GraphicsEngine,
        atlas: BitmapOrTexture,
        cx: Float,
        cy: Float,
        charge: Float,
        time: Float,
        phase: Float,
        scale: Float,
    ) {
        val ready = charge >= 0.45f
        val pulse = 0.72f + 0.28f * sin(time * (if (ready) 4.4f else 2.2f) + phase)
        val glowFilter = if (ready) ledRubyCoreFilter else ledAmberFilter

        val auraSz = (11.5f + charge * 4.5f) * scale
        spritePaint.setColorFilter(glowFilter)
        spritePaint.setARGB(((0.28f + charge * 0.58f) * pulse * 210f).toInt().coerceIn(25, 220), 255, 255, 255)
        dstRect.set(cx - auraSz * 0.5f, cy - auraSz * 0.5f, cx + auraSz * 0.5f, cy + auraSz * 0.5f)
        graphics.drawImage(atlas, WorldCombatVfxSprites.SOFT_GLOW, dstRect, spritePaint)

        if (charge > 0.25f) {
            val retSz = (12.8f + charge * 2.2f) * scale
            val retAlpha = (((charge - 0.25f) / 0.75f) * pulse * 195f).toInt().coerceIn(0, 210)
            if (retAlpha > 10) {
                val rotDeg = (time * (if (ready) 36f else 14f) + phase * 45f) % 360f
                spritePaint.setColorFilter(if (ready) ledRedFilter else ledAmberFilter)
                spritePaint.setARGB(retAlpha, 255, 255, 255)
                dstRect.set(cx - retSz * 0.5f, cy - retSz * 0.5f, cx + retSz * 0.5f, cy + retSz * 0.5f)
                graphics.save()
                try {
                    graphics.rotate(rotDeg, cx, cy)
                    graphics.drawImage(atlas, WorldCombatVfxSprites.LASER_DEFENCE_RETICLE, dstRect, spritePaint)
                } finally {
                    graphics.restore()
                }
            }
        }

        val pinSz = (4.6f + charge * 1.8f) * scale
        spritePaint.setColorFilter(ledWarmCoreFilter)
        spritePaint.setARGB(((0.35f + charge * 0.65f) * pulse * 215f).toInt().coerceIn(30, 225), 255, 255, 255)
        dstRect.set(cx - pinSz * 0.5f, cy - pinSz * 0.5f, cx + pinSz * 0.5f, cy + pinSz * 0.5f)
        graphics.drawImage(atlas, WorldCombatVfxSprites.OPTICAL_FLARE, dstRect, spritePaint)
    }

    // -------------------------------------------------------------------------
    // Shared Low-Level Drawing Primitives (Zero Allocations)
    // -------------------------------------------------------------------------

    /**
     * Transforms a unit sprite-local offset `(localRight, localForward)` into screen-space offsets
     * matching `OrderableUnit.draw` / `CustomUnit.draw` / `JavaCanvas.a(...)` 1:1.
     *
     * Note: `drawAngleDeg = unit.getDrawAngle(false)` ALREADY equals `unit.angle + 90f`
     * (`0°` = facing North / up `-Y`, `+90°` = facing East / right `+X`, `+180°` = South `+Y`,
     * `+270°` = West `-X`). Never add another `+90f`!
     */
    internal fun localOffsetToScreenDx(drawAngleDeg: Float, localRight: Float, localForward: Float): Float {
        val rotRad = drawAngleDeg * DEG_TO_RAD
        val localY = -localForward
        return localRight * cos(rotRad) - localY * sin(rotRad)
    }

    internal fun localOffsetToScreenDy(drawAngleDeg: Float, localRight: Float, localForward: Float): Float {
        val rotRad = drawAngleDeg * DEG_TO_RAD
        val localY = -localForward
        return localRight * sin(rotRad) + localY * cos(rotRad)
    }

    internal fun tailDirectionX(plumeDrawAngleDeg: Float): Float = -sin(plumeDrawAngleDeg * DEG_TO_RAD)

    internal fun tailDirectionY(plumeDrawAngleDeg: Float): Float = cos(plumeDrawAngleDeg * DEG_TO_RAD)

    /**
     * Differentiated 4-layer heavy central fusion thruster for `experimentalDropship`:
     * glowing nozzle throat ring + wide deep-blue magnetic plasma sheath + bright golden-cyan
     * Mach diamond mantle + incandescent supersonic core spear.
     */
    private fun drawHeavyCentralFusionPlume(
        graphics: GraphicsEngine,
        atlas: BitmapOrTexture,
        unitScreenX: Float,
        unitScreenY: Float,
        drawAngleDeg: Float,
        localRight: Float,
        localForward: Float,
        width: Float,
        length: Float,
        time: Float,
        phase: Float,
    ) {
        val nozzleX = unitScreenX + localOffsetToScreenDx(drawAngleDeg, localRight, localForward)
        val nozzleY = unitScreenY + localOffsetToScreenDy(drawAngleDeg, localRight, localForward)
        val flicker = 0.90f + 0.10f * sin(time * 34f + phase) * sin(time * 19f + phase * 1.3f)
        val effLen = length * flicker
        val effW = width * (0.95f + 0.05f * flicker)
        val tailX = tailDirectionX(drawAngleDeg)
        val tailY = tailDirectionY(drawAngleDeg)

        // 1. Hot fusion nozzle throat halo right at exhaust aperture
        val throatSz = effW * 1.45f
        spritePaint.setColorFilter(jetCyanOuter)
        spritePaint.setARGB(165, 255, 255, 255)
        dstRect.set(nozzleX - throatSz * 0.5f, nozzleY - throatSz * 0.5f, nozzleX + throatSz * 0.5f, nozzleY + throatSz * 0.5f)
        graphics.drawImage(atlas, WorldCombatVfxSprites.SOFT_GLOW, dstRect, spritePaint)

        // 2. Wide deep-blue magnetic containment halo
        val haloL = effLen * 1.15f
        val haloW = effW * 1.68f
        val haloCx = nozzleX + tailX * (haloL * 0.46f)
        val haloCy = nozzleY + tailY * (haloL * 0.46f)
        graphics.save()
        try {
            graphics.rotate(drawAngleDeg, haloCx, haloCy)
            spritePaint.setColorFilter(jetDeepFusionOuter)
            spritePaint.setARGB(135, 255, 255, 255)
            dstRect.set(haloCx - haloW * 0.5f, haloCy - haloL * 0.5f, haloCx + haloW * 0.5f, haloCy + haloL * 0.5f)
            graphics.drawImage(atlas, WorldCombatVfxSprites.AFTERBURNER_PLUME, dstRect, spritePaint)
        } finally {
            graphics.restore()
        }

        // 3. Electric cyan supersonic Mach shock cone
        val midCx = nozzleX + tailX * (effLen * 0.46f)
        val midCy = nozzleY + tailY * (effLen * 0.46f)
        graphics.save()
        try {
            graphics.rotate(drawAngleDeg, midCx, midCy)
            spritePaint.setColorFilter(jetCyanOuter)
            spritePaint.setARGB(225, 255, 255, 255)
            dstRect.set(midCx - effW * 0.5f, midCy - effLen * 0.5f, midCx + effW * 0.5f, midCy + effLen * 0.5f)
            graphics.drawImage(atlas, WorldCombatVfxSprites.AFTERBURNER_PLUME, dstRect, spritePaint)
        } finally {
            graphics.restore()
        }

        // 4. Warm golden-amber plasma pinch ring + incandescent white-blue inner fusion spear
        val coreL = effLen * 0.76f
        val coreW = effW * 0.56f
        val coreCx = nozzleX + tailX * (coreL * 0.43f)
        val coreCy = nozzleY + tailY * (coreL * 0.43f)
        graphics.save()
        try {
            graphics.rotate(drawAngleDeg, coreCx, coreCy)
            spritePaint.setColorFilter(jetAmberCore)
            spritePaint.setARGB(150, 255, 255, 255)
            dstRect.set(coreCx - coreW * 0.68f, coreCy - coreL * 0.48f, coreCx + coreW * 0.68f, coreCy + coreL * 0.48f)
            graphics.drawImage(atlas, WorldCombatVfxSprites.AFTERBURNER_PLUME, dstRect, spritePaint)

            spritePaint.setColorFilter(jetCyanCore)
            spritePaint.setARGB(245, 255, 255, 255)
            dstRect.set(coreCx - coreW * 0.46f, coreCy - coreL * 0.5f, coreCx + coreW * 0.46f, coreCy + coreL * 0.5f)
            graphics.drawImage(atlas, WorldCombatVfxSprites.AFTERBURNER_PLUME, dstRect, spritePaint)
        } finally {
            graphics.restore()
        }
    }

    private fun drawThrusterPlume(
        graphics: GraphicsEngine,
        atlas: BitmapOrTexture,
        unitScreenX: Float,
        unitScreenY: Float,
        drawAngleDeg: Float,
        localRight: Float,
        localForward: Float,
        width: Float,
        length: Float,
        outerFilter: LightingColorFilter,
        coreFilter: LightingColorFilter,
        time: Float,
        phase: Float,
        extraOuter: LightingColorFilter? = null,
        plumeAngleOffsetDeg: Float = 0f,
    ) {
        val nozzleX = unitScreenX + localOffsetToScreenDx(drawAngleDeg, localRight, localForward)
        val nozzleY = unitScreenY + localOffsetToScreenDy(drawAngleDeg, localRight, localForward)

        val flicker = 0.88f + 0.12f * sin(time * 38f + phase) * sin(time * 23f + phase * 1.7f)
        val effLen = length * flicker
        val effW = width * (0.94f + 0.06f * flicker)

        val plumeRotDeg = drawAngleDeg + plumeAngleOffsetDeg
        val tailDirX = tailDirectionX(plumeRotDeg)
        val tailDirY = tailDirectionY(plumeRotDeg)
        val cx = nozzleX + tailDirX * (effLen * 0.46f)
        val cy = nozzleY + tailDirY * (effLen * 0.46f)

        graphics.save()
        try {
            graphics.rotate(plumeRotDeg, cx, cy)
            if (extraOuter != null) {
                val haloW = effW * 1.52f
                val haloL = effLen * 1.12f
                spritePaint.setColorFilter(extraOuter)
                spritePaint.setARGB(115, 255, 255, 255)
                dstRect.set(cx - haloW * 0.5f, cy - haloL * 0.5f, cx + haloW * 0.5f, cy + haloL * 0.5f)
                graphics.drawImage(atlas, WorldCombatVfxSprites.AFTERBURNER_PLUME, dstRect, spritePaint)
            }
            spritePaint.setColorFilter(outerFilter)
            spritePaint.setARGB(218, 255, 255, 255)
            dstRect.set(cx - effW * 0.5f, cy - effLen * 0.5f, cx + effW * 0.5f, cy + effLen * 0.5f)
            graphics.drawImage(atlas, WorldCombatVfxSprites.AFTERBURNER_PLUME, dstRect, spritePaint)
        } finally {
            graphics.restore()
        }

        // Inner incandescent core + Mach shock diamonds (own centered pivot for exact JVM/Android parity)
        val coreW = effW * 0.52f
        val coreL = effLen * 0.72f
        val coreCx = nozzleX + tailDirX * (coreL * 0.44f)
        val coreCy = nozzleY + tailDirY * (coreL * 0.44f)
        graphics.save()
        try {
            graphics.rotate(plumeRotDeg, coreCx, coreCy)
            spritePaint.setColorFilter(coreFilter)
            spritePaint.setARGB(238, 255, 255, 255)
            dstRect.set(coreCx - coreW * 0.5f, coreCy - coreL * 0.5f, coreCx + coreW * 0.5f, coreCy + coreL * 0.5f)
            graphics.drawImage(atlas, WorldCombatVfxSprites.AFTERBURNER_PLUME, dstRect, spritePaint)
        } finally {
            graphics.restore()
        }
    }

    /** Delicate spinning aerodynamic tip-vortex air-shear ring around helicopter / ducted rotors. */
    private fun drawRotorTipAirShear(
        graphics: GraphicsEngine,
        atlas: BitmapOrTexture,
        cx: Float,
        cy: Float,
        diameter: Float,
        angleDeg: Float,
        alpha: Float,
    ) {
        val aByte = (alpha.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 120)
        if (aByte < 6) return
        val half = diameter * 0.5f
        spritePaint.setColorFilter(rotorShearTint)
        spritePaint.setARGB(aByte, 255, 255, 255)
        dstRect.set(cx - half, cy - half, cx + half, cy + half)
        graphics.save()
        try {
            graphics.rotate(angleDeg % 360f, cx, cy)
            graphics.drawImage(atlas, WorldCombatVfxSprites.CIRCULAR_SHOCKWAVE, dstRect, spritePaint)
        } finally {
            graphics.restore()
        }
    }

    private fun drawUnitSpinningRotor(
        graphics: GraphicsEngine,
        atlas: BitmapOrTexture,
        unitScreenX: Float,
        unitScreenY: Float,
        drawAngleDeg: Float,
        localRight: Float,
        localForward: Float,
        diameter: Float,
        spinAngleDeg: Float,
    ) {
        val cx = unitScreenX + localOffsetToScreenDx(drawAngleDeg, localRight, localForward)
        val cy = unitScreenY + localOffsetToScreenDy(drawAngleDeg, localRight, localForward)
        drawSpinningRotorAt(graphics, atlas, cx, cy, diameter, drawAngleDeg + spinAngleDeg)
    }

    private fun drawSpinningRotorAt(
        graphics: GraphicsEngine,
        atlas: BitmapOrTexture,
        cx: Float,
        cy: Float,
        diameter: Float,
        angleDeg: Float,
        alphaByte: Int = 245,
    ) {
        if (alphaByte < 6) return
        val half = diameter * 0.5f
        spritePaint.setColorFilter(null)
        spritePaint.setARGB(alphaByte, 255, 255, 255)
        dstRect.set(cx - half, cy - half, cx + half, cy + half)
        graphics.save()
        try {
            graphics.rotate(angleDeg % 360f, cx, cy)
            graphics.drawImage(atlas, WorldCombatVfxSprites.TURBINE_ROTOR_BLADES, dstRect, spritePaint)
        } finally {
            graphics.restore()
        }
    }

    private fun isEnabled(): Boolean =
        WorldGraphicsEnhancements.isEnhancedWorldRenderingEnabled() &&
            WorldGraphicsEnhancements.combatParticlesEnabled()
}
