/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphicsext.audio

import com.corrodinggames.rts.game.map.Map as NativeMap
import com.corrodinggames.rts.game.units.MovementType
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.Unit as GameUnit
import com.corrodinggames.rts.game.units.WaypointType
import com.corrodinggames.rts.game.units.buildings.AntiNukeLauncher
import com.corrodinggames.rts.game.units.buildings.CommandCenter
import com.corrodinggames.rts.game.units.buildings.Extractor
import com.corrodinggames.rts.game.units.buildings.FactoryInterface
import com.corrodinggames.rts.game.units.buildings.LaserDefence
import com.corrodinggames.rts.game.units.buildings.NukeLauncher
import com.corrodinggames.rts.game.units.buildings.RepairBay
import com.corrodinggames.rts.game.units.custom.CustomUnit
import com.corrodinggames.rts.game.units.custom.ProjectileTemplate
import com.corrodinggames.rts.game.units.custom.SoundSet
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.sound.SoundEngine
import com.corrodinggames.rts.gameFramework.sound.SoundHandle
import com.corrodinggames.rts.gameFramework.utility.AssetInputStream
import io.github.rwpp.api.logging.logger
import io.github.rwpp.graphicsext.GraphicsExtensionSettings
import java.io.InputStream
import java.lang.reflect.Field
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Mindustry-style continuous spatial RTS world soundscape & missing-SFX enrichment engine:
 * 1. Supplies weapon/ability SFX for silent or sub-audible vanilla units (plasmaTank, mechLaser,
 *    mechFlame, aaBeamGunship, bomber, lightSub/heavySub/nautilus torpedoes, ExperimentalHoverTank,
 *    blink, shield hits, water splashes).
 * 2. Drives continuous real-time looping audio channels for moving vehicles/aircraft/ships and
 *    active/idle buildings.
 * 3. Evaluates camera-to-source distance & stereo pan continuously at ~30 Hz over a wide
 *    2.45x camera radius so panning away smoothly attenuates audio instead of cutting off at
 *    the viewport border, while halted units smoothly fade to silence and release their channel
 *    in ~0.15s with zero lingering tail.
 */
internal object WorldSoundscapeEngine {
    private const val RESOURCE_PREFIX = "rwpp/sounds/soundscape/"
    private const val ENVELOPE_TICK_NANOS = 33_000_000L // ~30 Hz smooth camera-distance volume & pan
    private const val SCAN_INTERVAL_NANOS = 66_000_000L // ~15 Hz world unit/terrain spatial scan

    internal const val INNER_RADIUS_RATIO = 0.32f
    internal const val OUTER_RADIUS_RATIO = 2.45f
    private const val LOOP_START_GAIN = 0.008f
    private const val LOOP_STOP_GAIN = 0.004f
    private const val PAN_SMOOTH_SECONDS = 0.11f
    private const val PITCH_SMOOTH_SECONDS = 0.14f

    internal enum class Clip(val fileName: String) {
        // Missing / silent vanilla weapons & combat details
        WEAPON_PLASMA_CANNON("weapon_plasma_cannon.ogg"),
        WEAPON_PLASMA_BURST("weapon_plasma_burst.ogg"),
        WEAPON_FLAMETHROWER("weapon_flamethrower.ogg"),
        WEAPON_AA_BEAM("weapon_aa_beam.ogg"),
        WEAPON_LASER_DEFENSE("weapon_laser_defense.ogg"),
        WEAPON_BOMB_DROP("weapon_bomb_drop.ogg"),
        WEAPON_TORPEDO("weapon_torpedo.ogg"),
        ABILITY_BLINK("ability_blink.ogg"),
        COMBAT_SHIELD_HIT("combat_shield_hit.ogg"),
        COMBAT_WATER_SPLASH("combat_water_splash.ogg"),

        // Construction & locomotion
        UNIT_WELD_1("unit_weld_1.ogg"),
        UNIT_WELD_2("unit_weld_2.ogg"),
        MOVE_TANK_TREAD("move_tank_tread.ogg"),
        MOVE_MECH_STEP("move_mech_step.ogg"),
        MOVE_HEAVY_MECH("move_heavy_mech.ogg"),
        MOVE_HOVER_GLIDE("move_hover_glide.ogg"),
        MOVE_JET_FLIGHT("move_jet_flight.ogg"),
        MOVE_ROTOR_HOVER("move_rotor_hover.ogg"),
        MOVE_NAVAL_WAKE("move_naval_wake.ogg"),

        // Building idle ambiences
        BLDG_EXTRACTOR("bldg_extractor.ogg"),
        BLDG_POWER_HUM("bldg_power_hum.ogg"),
        BLDG_FACTORY_STEAM("bldg_factory_steam.ogg"),
        BLDG_RADAR_ECM("bldg_radar_ecm.ogg"),
        ;

        val resourcePath: String get() = RESOURCE_PREFIX + fileName
    }

    internal enum class BuildingAmbience { NONE, EXTRACTOR, POWER_HUM, FACTORY_STEAM, RADAR_ECM }
    internal enum class LocomotionCategory { NONE, TANK_TREAD, MECH_STEP, HEAVY_MECH, HOVER_GLIDE, JET_FLIGHT, ROTOR_HOVER, NAVAL_WAKE }
    internal enum class SilentWeaponCategory { NONE, PLASMA_CANNON, PLASMA_BURST, FLAMETHROWER, AA_BEAM, LASER_DEFENSE, BOMB_DROP, TORPEDO, BLINK }

    private enum class LoopChannel(
        val clip: Clip,
        val spatial: Boolean,
        val maxGain: Float,
        val priorityBias: Float,
        val attackSeconds: Float,
        val releaseSeconds: Float,
        val basePitch: Float,
    ) {
        TANK_TREAD(Clip.MOVE_TANK_TREAD, true, 0.56f, 0.22f, 0.08f, 0.12f, 0.96f),
        HEAVY_MECH(Clip.MOVE_HEAVY_MECH, true, 0.52f, 0.22f, 0.08f, 0.12f, 0.86f),
        HOVER_GLIDE(Clip.MOVE_HOVER_GLIDE, true, 0.44f, 0.20f, 0.09f, 0.13f, 1.00f),
        JET_FLIGHT(Clip.MOVE_JET_FLIGHT, true, 0.50f, 0.21f, 0.08f, 0.14f, 1.00f),
        ROTOR_HOVER(Clip.MOVE_ROTOR_HOVER, true, 0.46f, 0.20f, 0.09f, 0.14f, 0.98f),
        NAVAL_WAKE(Clip.MOVE_NAVAL_WAKE, true, 0.40f, 0.16f, 0.11f, 0.15f, 0.92f),
        BLDG_EXTRACTOR(Clip.BLDG_EXTRACTOR, true, 0.34f, 0.06f, 0.14f, 0.18f, 0.98f),
        BLDG_POWER_HUM(Clip.BLDG_POWER_HUM, true, 0.30f, 0.04f, 0.15f, 0.18f, 0.98f),
        BLDG_FACTORY_STEAM(Clip.BLDG_FACTORY_STEAM, true, 0.34f, 0.06f, 0.14f, 0.18f, 0.98f),
    }

    private class SpatialLoopSlot(val channel: LoopChannel) {
        var streamId: Long = -1L
        var sourcePresent: Boolean = false
        var nearestX: Float = 0f
        var nearestY: Float = 0f
        var centroidX: Float = 0f
        var centroidY: Float = 0f
        var baseIntensity: Float = 0f
        var targetPitch: Float = channel.basePitch
        var targetGain: Float = 0f
        var effectiveTargetGain: Float = 0f
        var targetPan: Float = 0f
        var currentGain: Float = 0f
        var currentPan: Float = 0f
        var currentPitch: Float = channel.basePitch

        fun clearSource() {
            sourcePresent = false
            baseIntensity = 0f
            targetGain = 0f
            effectiveTargetGain = 0f
        }
    }

    private val loopLock = Any()
    private val loopSlots = Array(LoopChannel.entries.size) { SpatialLoopSlot(LoopChannel.entries[it]) }
    private val loopOrderScratch = IntArray(LoopChannel.entries.size) { it }

    private val handles = arrayOfNulls<SoundHandle>(Clip.entries.size)
    @Volatile
    private var loadedCount = 0

    // Deterministic lightweight PRNG (never touches simulation RNG).
    private var rng = 0x4A1C9E37

    // Scheduler timers (nanoseconds).
    private var lastMap: NativeMap? = null
    private var lastEnvelopeNanos = 0L
    private var lastScanNanos = 0L
    private var nextWeldNanos = 0L
    private var nextRadarNanos = 0L
    private var nextMechStepNanos = 0L
    private var nextShieldNanos = 0L
    private var nextSplashNanos = 0L
    private var weldToggle = false
    private var prevMechMoving = false

    private val nextWeaponNanos = LongArray(SilentWeaponCategory.entries.size)

    // Reusable per-scan spatial accumulators (zero per-tick allocations).
    private val bldgBestDistSq = FloatArray(BuildingAmbience.entries.size)
    private val bldgNearestX = FloatArray(BuildingAmbience.entries.size)
    private val bldgNearestY = FloatArray(BuildingAmbience.entries.size)
    private val bldgWeightSum = FloatArray(BuildingAmbience.entries.size)
    private val bldgWeightedX = FloatArray(BuildingAmbience.entries.size)
    private val bldgWeightedY = FloatArray(BuildingAmbience.entries.size)
    private val bldgEffectiveCount = FloatArray(BuildingAmbience.entries.size)
    private val bldgActiveCount = IntArray(BuildingAmbience.entries.size)

    private val moveBestDistSq = FloatArray(LocomotionCategory.entries.size)
    private val moveNearestX = FloatArray(LocomotionCategory.entries.size)
    private val moveNearestY = FloatArray(LocomotionCategory.entries.size)
    private val moveWeightSum = FloatArray(LocomotionCategory.entries.size)
    private val moveWeightedX = FloatArray(LocomotionCategory.entries.size)
    private val moveWeightedY = FloatArray(LocomotionCategory.entries.size)
    private val moveEffectiveCount = FloatArray(LocomotionCategory.entries.size)
    private val moveBestSpeed = FloatArray(LocomotionCategory.entries.size)
    private val movePeakFactor = FloatArray(LocomotionCategory.entries.size)

    // `SoundSet.parse` always instantiates a non-null SoundSet even when `shoot_sound` is omitted
    // or commented out (e.g. plasmaTank, modularSpider blink, mechFlame), and some vanilla units
    // configure `shoot_sound_vol` <= 0.07 (e.g. mechLaser / 等离子机甲 at 0.07, mechGun at 0.03)
    // which SoundEngine.playSoundAt drops when zoomed out or off-center (`<= 0.05`).
    private val soundSetSoundsField: Field? by lazy {
        runCatching {
            SoundSet::class.java.getDeclaredField("sounds").apply { isAccessible = true }
        }.getOrNull()
    }

    @Volatile
    private var cachedSoundEntryVolumeField: Field? = null

    private fun resolveEntryVolumeField(entry: Any): Field? {
        cachedSoundEntryVolumeField?.let { return it }
        val clazz = entry.javaClass
        val field = runCatching {
            clazz.getDeclaredField("volume").apply { isAccessible = true }
        }.getOrElse {
            runCatching {
                clazz.declaredFields
                    .firstOrNull { it.type == Float::class.javaPrimitiveType }
                    ?.apply { isAccessible = true }
            }.getOrNull()
        }
        if (field != null) cachedSoundEntryVolumeField = field
        return field
    }

    internal fun hasConfiguredSounds(soundSet: SoundSet?): Boolean {
        if (soundSet == null) return false
        val field = soundSetSoundsField ?: return false
        val list = runCatching { field.get(soundSet) as? Collection<*> }.getOrNull()
        return list != null && list.isNotEmpty()
    }

    internal fun maxConfiguredSoundVolume(soundSet: SoundSet?): Float {
        if (soundSet == null) return 0f
        val field = soundSetSoundsField ?: return 0f
        val list = runCatching { field.get(soundSet) as? Collection<*> }.getOrNull() ?: return 0f
        if (list.isEmpty()) return 0f
        var maxVol = 0f
        for (entry in list) {
            if (entry == null) continue
            val volField = resolveEntryVolumeField(entry) ?: return 0.3f
            val vol = runCatching { volField.getFloat(entry) }.getOrDefault(0.3f)
            if (vol > maxVol) maxVol = vol
        }
        return maxVol
    }

    fun isEnabled(): Boolean =
        GraphicsExtensionSettings.audioPreferences().enhancedWorldAmbience

    fun ambienceVolume(): Float =
        (GraphicsExtensionSettings.audioPreferences().worldAmbienceVolume).coerceIn(0f, 1.5f)

    internal fun openResource(path: String): InputStream? =
        WorldSoundscapeEngine::class.java.classLoader?.getResourceAsStream(path)
            ?: Thread.currentThread().contextClassLoader?.getResourceAsStream(path)

    /** Loaded right after native `SoundEngine.loadSounds` finishes. */
    fun onNativeSoundsLoaded() {
        val factory = SoundEngine.factory ?: return
        var loaded = 0
        for (clip in Clip.entries) {
            if (handles[clip.ordinal] != null) {
                loaded++
                continue
            }
            val stream = openResource(clip.resourcePath)
            if (stream == null) {
                logger().warn("Missing soundscape SFX resource: ${clip.resourcePath}")
                continue
            }
            val handle = try {
                val assetStream = AssetInputStream(stream, clip.resourcePath)
                factory.createSoundFromStream("rwpp_sc_${clip.name.lowercase()}", assetStream, false)
            } catch (failure: Throwable) {
                runCatching { stream.close() }
                logger().warn("Failed to decode soundscape SFX ${clip.resourcePath}", failure)
                null
            }
            if (handle != null) {
                handles[clip.ordinal] = handle
                loaded++
            }
        }
        loadedCount = loaded
        val summary = "RWPP world soundscape loaded: $loaded/${Clip.entries.size} spatial & ambient SFX clips"
        logger().info(summary)
        runCatching { GameEngine.log(summary) }
    }

    fun reset() {
        stopAllLoops()
        lastMap = null
        lastEnvelopeNanos = 0L
        lastScanNanos = 0L
        nextWeldNanos = 0L
        nextRadarNanos = 0L
        nextMechStepNanos = 0L
        nextShieldNanos = 0L
        nextSplashNanos = 0L
        prevMechMoving = false
        nextWeaponNanos.fill(0L)
    }

    private fun stopAllLoops() {
        synchronized(loopLock) {
            for (slot in loopSlots) {
                if (slot.streamId >= 0L) {
                    val handle = handles[slot.channel.clip.ordinal]
                    if (handle != null) {
                        NativeLoopingAudioBackend.stopLoop(handle, slot.streamId)
                    }
                    slot.streamId = -1L
                }
                slot.clearSource()
                slot.currentGain = 0f
                slot.currentPan = 0f
                slot.currentPitch = slot.channel.basePitch
            }
        }
    }

    // -------------------------------------------------------------------------
    // Event-Driven Missing Unit Combat & Water Impact SFX
    // -------------------------------------------------------------------------

    fun onCustomUnitTurretFired(unitObj: Any, turretIndex: Int, templateObj: Any?) {
        if (loadedCount == 0 || !isEnabled()) return
        val unit = unitObj as? CustomUnit ?: return
        val engine = GameEngine.getInstance() ?: return
        if (!engine.sound.isGameSoundEnabled()) return
        val meta = unit.meta ?: return
        val turrets = meta.turretTemplates ?: return
        if (turretIndex !in turrets.indices) return
        val turret = turrets[turretIndex] ?: return
        // Never override units/mods that already have an audible configured shoot_sound (> 0.08).
        // Units with no shoot_sound (plasmaTank, mechFlame, blink) OR sub-audible shoot_sound_vol
        // (mechLaser / 等离子机甲 at 0.07, mechGun at 0.03, modularSpider_smallgunturret at 0.05)
        // fall through so their weapon audio is clearly heard and never dropped by playSoundAt's 0.05 floor.
        if (hasConfiguredSounds(turret.shootSound) && maxConfiguredSoundVolume(turret.shootSound) > 0.08f) return
        if (unit.team !== engine.playerTeam && !unit.isVisibleToPlayer()) return

        val template = (templateObj as? ProjectileTemplate) ?: run {
            val pid = runCatching { turret.getResolvedProjectileId(unit) }.getOrDefault(-1)
            meta.projectileTemplates?.getOrNull(pid)
        }
        val category = classifySilentWeapon(
            unitName = meta.name.orEmpty(),
            turretName = turret.name.orEmpty(),
            hasBeam = template?.laserEffect == true || template?.hasBeamImage == true || template?.beamImage != null,
            isFlame = template?.flameWeapon == true,
            isUnderwater = unit.isUnderwater || template?.areaHitUnderwaterAlways == true,
            isBlink = template?.teleportSource == true ||
                turret.name?.contains("blink", ignoreCase = true) == true ||
                meta.name?.contains("blink", ignoreCase = true) == true,
            isBomber = unit.isAirUnit && meta.name?.contains("bomber", ignoreCase = true) == true,
            hasDamage = template != null && (template.directDamage > 0 || template.areaDamage > 0),
        )
        if (category == SilentWeaponCategory.NONE) return

        val now = System.nanoTime()
        val cooldownNanos = when (category) {
            SilentWeaponCategory.FLAMETHROWER -> 300_000_000L
            SilentWeaponCategory.AA_BEAM -> 190_000_000L
            SilentWeaponCategory.LASER_DEFENSE -> 130_000_000L
            SilentWeaponCategory.PLASMA_CANNON -> 75_000_000L
            SilentWeaponCategory.PLASMA_BURST -> 95_000_000L
            else -> 90_000_000L
        }
        if (now < nextWeaponNanos[category.ordinal]) return

        val (clip, baseVol) = when (category) {
            SilentWeaponCategory.PLASMA_CANNON -> Clip.WEAPON_PLASMA_CANNON to 0.56f
            SilentWeaponCategory.PLASMA_BURST -> Clip.WEAPON_PLASMA_BURST to 0.34f
            SilentWeaponCategory.FLAMETHROWER -> Clip.WEAPON_FLAMETHROWER to 0.56f
            SilentWeaponCategory.AA_BEAM -> Clip.WEAPON_AA_BEAM to 0.50f
            SilentWeaponCategory.LASER_DEFENSE -> Clip.WEAPON_LASER_DEFENSE to 0.46f
            SilentWeaponCategory.BOMB_DROP -> Clip.WEAPON_BOMB_DROP to 0.54f
            SilentWeaponCategory.TORPEDO -> Clip.WEAPON_TORPEDO to 0.54f
            SilentWeaponCategory.BLINK -> Clip.ABILITY_BLINK to 0.66f
            SilentWeaponCategory.NONE -> return
        }
        val pitch = 0.93f + nextUnitFloat() * 0.14f
        if (playSpatialOneShot(engine, clip, baseVol, pitch, unit.x, unit.y, applyAmbienceScale = false)) {
            nextWeaponNanos[category.ordinal] = now + cooldownNanos
        }
    }

    fun onExperimentalHoverTankFired(unitObj: Any) {
        if (loadedCount == 0 || !isEnabled()) return
        val unit = unitObj as? OrderableUnit ?: return
        val engine = GameEngine.getInstance() ?: return
        if (!engine.sound.isGameSoundEnabled()) return
        if (unit.team !== engine.playerTeam && !unit.isVisibleToPlayer()) return
        val now = System.nanoTime()
        val idx = SilentWeaponCategory.PLASMA_BURST.ordinal
        if (now < nextWeaponNanos[idx]) return
        val pitch = 0.90f + nextUnitFloat() * 0.16f
        if (playSpatialOneShot(engine, Clip.WEAPON_PLASMA_BURST, 0.66f, pitch, unit.x, unit.y, applyAmbienceScale = false)) {
            nextWeaponNanos[idx] = now + 220_000_000L
        }
    }

    fun onWorldExplosion(x: Float, y: Float, z: Float) {
        if (loadedCount == 0 || !isEnabled() || z > 12f) return
        val engine = GameEngine.getInstance() ?: return
        if (!engine.sound.isGameSoundEnabled()) return
        val map = engine.map ?: return
        val now = System.nanoTime()
        if (now < nextSplashNanos) return
        if (!isWaterTileAt(map, x, y)) return
        val pitch = 0.88f + nextUnitFloat() * 0.22f
        if (playSpatialOneShot(engine, Clip.COMBAT_WATER_SPLASH, 0.58f, pitch, x, y, applyAmbienceScale = false)) {
            nextSplashNanos = now + 280_000_000L
        }
    }

    // -------------------------------------------------------------------------
    // Real-Time Mindustry-Style Continuous Spatial Soundscape Pass
    // -------------------------------------------------------------------------

    fun updateOnGameThread(engine: GameEngine) {
        if (loadedCount == 0 || !isEnabled()) {
            stopAllLoops()
            return
        }
        val map = engine.map
        if (map == null || !map.mapLoaded || !engine.gameLoopActive) {
            if (lastMap != null) reset() else stopAllLoops()
            return
        }
        if (engine.paused || engine.gamePaused || engine.gameSpeed <= 0.01f || !engine.sound.isGameSoundEnabled()) {
            stopAllLoops()
            return
        }

        val now = System.nanoTime()
        if (lastMap !== map) {
            reset()
            lastMap = map
            seedInitialTimers(now)
        }

        if (lastEnvelopeNanos != 0L && now - lastEnvelopeNanos < ENVELOPE_TICK_NANOS) return
        val dtSeconds = if (lastEnvelopeNanos == 0L) {
            0.033f
        } else {
            ((now - lastEnvelopeNanos) / 1_000_000_000.0).toFloat().coerceIn(0.01f, 0.15f)
        }
        lastEnvelopeNanos = now

        val camX = engine.cameraRenderX + engine.viewCenterWorldX
        val camY = engine.cameraRenderY + engine.viewCenterWorldY
        val halfW = engine.viewCenterWorldX.coerceAtLeast(120f)
        val halfH = engine.viewCenterWorldY.coerceAtLeast(120f)
        val viewRadius = max(halfW, halfH).coerceAtLeast(220f)
        val ambScale = ambienceVolume()
        val zoomDetail = computeZoomDetailAttenuation(engine.zoomScale)

        // 1. Refresh world unit spatial sources at ~15 Hz over a wide 2.55x camera radius.
        if (lastScanNanos == 0L || now - lastScanNanos >= SCAN_INTERVAL_NANOS) {
            lastScanNanos = now
            scanWorldSources(engine, now, camX, camY, viewRadius, ambScale, zoomDetail)
        }

        // 2. Continuously update all loop gains, stereo pan & fast stop envelopes at ~30 Hz
        //    directly from the live camera position.
        if (ambScale <= 0.01f) {
            stopAllLoops()
            return
        }
        val masterScale = computeMasterGameScale(engine)
        if (masterScale < 0.01f) {
            stopAllLoops()
            return
        }
        stepSpatialLoopMix(camX, camY, viewRadius, ambScale, masterScale, dtSeconds)
    }

    private fun scanWorldSources(
        engine: GameEngine,
        now: Long,
        camX: Float,
        camY: Float,
        viewRadius: Float,
        ambScale: Float,
        zoomDetail: Float,
    ) {
        val scanRange = viewRadius * (OUTER_RADIUS_RATIO + 0.10f)
        val minX = camX - scanRange
        val maxX = camX + scanRange
        val minY = camY - scanRange
        val maxY = camY + scanRange

        // Reset reusable accumulators (zero allocations).
        bldgBestDistSq.fill(Float.MAX_VALUE)
        bldgWeightSum.fill(0f)
        bldgWeightedX.fill(0f)
        bldgWeightedY.fill(0f)
        bldgEffectiveCount.fill(0f)
        bldgActiveCount.fill(0)

        moveBestDistSq.fill(Float.MAX_VALUE)
        moveWeightSum.fill(0f)
        moveWeightedX.fill(0f)
        moveWeightedY.fill(0f)
        moveEffectiveCount.fill(0f)
        moveBestSpeed.fill(0f)
        movePeakFactor.fill(0f)

        var weldBestDistSq = Float.MAX_VALUE
        var weldX = 0f
        var weldY = 0f
        var weldCount = 0

        var shieldBestDistSq = Float.MAX_VALUE
        var shieldX = 0f
        var shieldY = 0f

        val units = GameUnit.unitList
        for (item in units) {
            val unit = item as? OrderableUnit ?: continue
            if (unit.dead || unit.removed || unit.transportedBy != null || unit.isVirtualUnit) continue
            val ux = unit.x
            val uy = unit.y
            if (ux < minX || ux > maxX || uy < minY || uy > maxY) continue
            if (unit.team !== engine.playerTeam && !unit.isVisibleToPlayer()) continue

            val dx = ux - camX
            val dy = uy - camY
            val distSq = dx * dx + dy * dy
            val dist = sqrt(distSq)
            val atten = computeCameraDistanceAttenuation(dist, viewRadius)
            if (atten <= 0.003f) continue

            val weight = atten * atten
            val internalName = unit.unitTypeInterface?.internalName.orEmpty()

            // Shield impact crackle for shielded units taking active hits within hearing range.
            if (unit.maxShield > 0f && unit.shield > 0f && unit.shieldDamageTaken > 0.22f && distSq < shieldBestDistSq) {
                shieldBestDistSq = distSq
                shieldX = ux
                shieldY = uy
            }

            // Active construction site or active builder/repairer -> nano-welding audio.
            val underConstruction = unit.isBuilding && unit.buildProgress > 0.01f && unit.buildProgress < 0.999f
            if (underConstruction || isActivelyWelding(unit)) {
                weldCount++
                if (distSq < weldBestDistSq) {
                    weldBestDistSq = distSq
                    weldX = ux
                    weldY = uy
                }
            }

            if (unit.isBuilding) {
                if (unit.buildProgress >= 0.99f) {
                    val cat = classifyBuildingAmbience(
                        internalName = internalName,
                        isExtractor = unit is Extractor,
                        isCommandCenter = unit is CommandCenter,
                        isLaserDefence = unit is LaserDefence,
                        isFactory = unit is FactoryInterface && unit !is NukeLauncher && unit !is AntiNukeLauncher && unit !is CommandCenter,
                        isPowerOrSpecial = unit is NukeLauncher || unit is AntiNukeLauncher || unit is RepairBay,
                    )
                    if (cat != BuildingAmbience.NONE) {
                        val idx = cat.ordinal
                        bldgWeightSum[idx] += weight
                        bldgWeightedX[idx] += ux * weight
                        bldgWeightedY[idx] += uy * weight
                        bldgEffectiveCount[idx] += atten
                        if (unit is FactoryInterface && !unit.isQueueEmpty) bldgActiveCount[idx]++
                        if (distSq < bldgBestDistSq[idx]) {
                            bldgBestDistSq[idx] = distSq
                            bldgNearestX[idx] = ux
                            bldgNearestY[idx] = uy
                        }
                    }
                }
            } else {
                // Exact physical velocity: sliding units (hover/air/ships) move via speedX/speedY,
                // while non-sliding land units (tanks/mechs/builders) move via moveThrottle * moveSpeed.
                val effectiveSpeed = if (unit.isMoveSlidingMode) {
                    sqrt(unit.speedX * unit.speedX + unit.speedY * unit.speedY)
                } else {
                    abs(unit.moveThrottle) * unit.moveSpeed
                }
                val isAir = unit.isAirUnit || unit.movementType == MovementType.AIR
                val airborne = isAir && unit.height > 7f
                val cat = classifyLocomotion(
                    internalName = internalName,
                    movementType = unit.movementType,
                    isBuilding = false,
                    isAirUnit = isAir,
                    isUnderwater = unit.isUnderwater,
                )
                if (cat != LocomotionCategory.NONE) {
                    // Only emit locomotion while genuinely moving (or quietly hovering for rotorcraft).
                    val activityFactor = when (cat) {
                        LocomotionCategory.JET_FLIGHT ->
                            if (effectiveSpeed > 0.22f) (effectiveSpeed / 0.85f).coerceIn(0.45f, 1.15f) else 0f
                        LocomotionCategory.ROTOR_HOVER -> when {
                            effectiveSpeed > 0.14f -> (0.70f + effectiveSpeed * 0.35f).coerceIn(0.70f, 1.15f)
                            airborne -> 0.42f
                            else -> 0f
                        }
                        else ->
                            if (effectiveSpeed > 0.14f) (0.45f + effectiveSpeed * 0.55f).coerceIn(0.45f, 1.18f) else 0f
                    }
                    if (activityFactor > 0f) {
                        val idx = cat.ordinal
                        val weightedActivity = weight * activityFactor
                        moveWeightSum[idx] += weightedActivity
                        moveWeightedX[idx] += ux * weightedActivity
                        moveWeightedY[idx] += uy * weightedActivity
                        moveEffectiveCount[idx] += atten * activityFactor
                        if (activityFactor > movePeakFactor[idx]) movePeakFactor[idx] = activityFactor
                        if (distSq < moveBestDistSq[idx]) {
                            moveBestDistSq[idx] = distSq
                            moveNearestX[idx] = ux
                            moveNearestY[idx] = uy
                            moveBestSpeed[idx] = effectiveSpeed
                        }
                    }
                }
            }
        }

        // 1. Shield impact crackle (combat feedback, always active even if ambience volume is 0).
        if (shieldBestDistSq < Float.MAX_VALUE && now >= nextShieldNanos) {
            val pitch = 0.92f + nextUnitFloat() * 0.16f
            if (playSpatialOneShot(engine, Clip.COMBAT_SHIELD_HIT, 0.54f, pitch, shieldX, shieldY, applyAmbienceScale = false)) {
                nextShieldNanos = now + 260_000_000L
            }
        }

        if (ambScale <= 0.01f) return

        // 2. Push source snapshots into all 9 continuous locomotion & building loop slots.
        synchronized(loopLock) {
            updateLocomotionLoopSlot(LoopChannel.TANK_TREAD, LocomotionCategory.TANK_TREAD, 0.42f, zoomDetail, 0.91f, 1.06f)
            updateLocomotionLoopSlot(LoopChannel.HEAVY_MECH, LocomotionCategory.HEAVY_MECH, 0.42f, zoomDetail, 0.80f, 0.94f)
            updateLocomotionLoopSlot(LoopChannel.HOVER_GLIDE, LocomotionCategory.HOVER_GLIDE, 0.34f, zoomDetail, 0.94f, 1.07f)
            updateLocomotionLoopSlot(LoopChannel.JET_FLIGHT, LocomotionCategory.JET_FLIGHT, 0.38f, zoomDetail, 0.93f, 1.10f)
            updateLocomotionLoopSlot(LoopChannel.ROTOR_HOVER, LocomotionCategory.ROTOR_HOVER, 0.36f, zoomDetail, 0.94f, 1.05f)
            updateLocomotionLoopSlot(LoopChannel.NAVAL_WAKE, LocomotionCategory.NAVAL_WAKE, 0.30f, zoomDetail, 0.86f, 0.98f)

            updateBuildingLoopSlot(LoopChannel.BLDG_EXTRACTOR, BuildingAmbience.EXTRACTOR, 0.24f, zoomDetail)
            updateBuildingLoopSlot(LoopChannel.BLDG_POWER_HUM, BuildingAmbience.POWER_HUM, 0.21f, zoomDetail)
            updateBuildingLoopSlot(LoopChannel.BLDG_FACTORY_STEAM, BuildingAmbience.FACTORY_STEAM, 0.25f, zoomDetail)
        }

        // 3. Crisp discrete footsteps for light/medium mechs (trimmed to single 0.44s step).
        val mechIdx = LocomotionCategory.MECH_STEP.ordinal
        val mechMoving = moveWeightSum[mechIdx] > 0f
        if (mechMoving) {
            if (!prevMechMoving && nextMechStepNanos > now + 90_000_000L) {
                nextMechStepNanos = now
            }
            if (now >= nextMechStepNanos) {
                val vol = (0.38f * computeWeightedGroupBoost(moveEffectiveCount[mechIdx]) * movePeakFactor[mechIdx] * zoomDetail)
                    .coerceAtMost(0.54f)
                val pitch = 0.93f + nextUnitFloat() * 0.14f
                val mx = moveNearestX[mechIdx]
                val my = moveNearestY[mechIdx]
                if (playSpatialOneShot(engine, Clip.MOVE_MECH_STEP, vol, pitch, mx, my, applyAmbienceScale = true)) {
                    nextMechStepNanos = now + jitterNanos(460_000_000L, 0.12f)
                }
            }
        }
        prevMechMoving = mechMoving

        // 4. Crisp nano-welding sparks for active builders/construction sites.
        if (weldCount > 0 && now >= nextWeldNanos) {
            val clip = if (weldToggle) Clip.UNIT_WELD_1 else Clip.UNIT_WELD_2
            weldToggle = !weldToggle
            val vol = (0.28f * computeGroupVolumeBoost(weldCount) * zoomDetail).coerceAtMost(0.44f)
            val pitch = 0.92f + nextUnitFloat() * 0.18f
            if (playSpatialOneShot(engine, clip, vol, pitch, weldX, weldY, applyAmbienceScale = true)) {
                nextWeldNanos = now + jitterNanos(980_000_000L, 0.22f)
            }
        }

        // 5. Subtle periodic radar ping near command centers / laser defence.
        val radarIdx = BuildingAmbience.RADAR_ECM.ordinal
        if (bldgWeightSum[radarIdx] > 0f && now >= nextRadarNanos) {
            val vol = (0.20f * computeWeightedGroupBoost(bldgEffectiveCount[radarIdx]) * zoomDetail).coerceAtMost(0.32f)
            val pitch = 0.96f + nextUnitFloat() * 0.08f
            if (playSpatialOneShot(engine, Clip.BLDG_RADAR_ECM, vol, pitch, bldgNearestX[radarIdx], bldgNearestY[radarIdx], applyAmbienceScale = true)) {
                nextRadarNanos = now + jitterNanos(3_100_000_000L, 0.20f)
            }
        }
    }

    private fun updateLocomotionLoopSlot(
        channel: LoopChannel,
        category: LocomotionCategory,
        baseVol: Float,
        zoomDetail: Float,
        minPitch: Float,
        maxPitch: Float,
    ) {
        val slot = loopSlots[channel.ordinal]
        val idx = category.ordinal
        val wSum = moveWeightSum[idx]
        if (wSum <= 0f) {
            // Keep last known world position during fade-out so panning while stopping recedes naturally.
            slot.sourcePresent = false
            slot.baseIntensity = 0f
            return
        }
        val groupBoost = computeWeightedGroupBoost(moveEffectiveCount[idx])
        val speedNorm = (moveBestSpeed[idx] / 1.4f).coerceIn(0f, 1f)
        slot.sourcePresent = true
        slot.nearestX = moveNearestX[idx]
        slot.nearestY = moveNearestY[idx]
        slot.centroidX = moveWeightedX[idx] / wSum
        slot.centroidY = moveWeightedY[idx] / wSum
        slot.baseIntensity = baseVol * movePeakFactor[idx] * groupBoost * zoomDetail
        slot.targetPitch = minPitch + speedNorm * (maxPitch - minPitch)
    }

    private fun updateBuildingLoopSlot(
        channel: LoopChannel,
        category: BuildingAmbience,
        baseVol: Float,
        zoomDetail: Float,
    ) {
        val slot = loopSlots[channel.ordinal]
        val idx = category.ordinal
        val wSum = bldgWeightSum[idx]
        if (wSum <= 0f) {
            slot.sourcePresent = false
            slot.baseIntensity = 0f
            return
        }
        val activeBoost = if (bldgActiveCount[idx] > 0) 1.24f else 1.0f
        val groupBoost = computeWeightedGroupBoost(bldgEffectiveCount[idx])
        slot.sourcePresent = true
        slot.nearestX = bldgNearestX[idx]
        slot.nearestY = bldgNearestY[idx]
        slot.centroidX = bldgWeightedX[idx] / wSum
        slot.centroidY = bldgWeightedY[idx] / wSum
        slot.baseIntensity = baseVol * activeBoost * groupBoost * zoomDetail
        slot.targetPitch = if (bldgActiveCount[idx] > 0) channel.basePitch * 1.04f else channel.basePitch
    }

    private fun stepSpatialLoopMix(
        camX: Float,
        camY: Float,
        viewRadius: Float,
        ambScale: Float,
        masterScale: Float,
        dtSeconds: Float,
    ) {
        synchronized(loopLock) {
            // 1. Recompute live camera-distance targetGain & stereo pan for every continuous loop.
            for (slot in loopSlots) {
                if (slot.channel.spatial) {
                    val dxNearest = slot.nearestX - camX
                    val dyNearest = slot.nearestY - camY
                    val dist = sqrt(dxNearest * dxNearest + dyNearest * dyNearest)
                    val distAtten = computeCameraDistanceAttenuation(dist, viewRadius)
                    slot.targetPan = computeStereoPan(slot.centroidX - camX, viewRadius)
                    slot.targetGain = if (slot.sourcePresent) {
                        (slot.baseIntensity * distAtten * ambScale * masterScale).coerceAtMost(slot.channel.maxGain)
                    } else {
                        0f
                    }
                } else {
                    slot.targetPan = 0f
                    slot.targetGain = if (slot.sourcePresent) {
                        (slot.baseIntensity * ambScale * masterScale).coerceAtMost(slot.channel.maxGain)
                    } else {
                        0f
                    }
                }
                slot.effectiveTargetGain = slot.targetGain
            }

            // 2. Enforce platform channel cap so battle gunfire/explosions are never starved.
            val cap = NativeLoopingAudioBackend.maxConcurrentLoops.coerceAtLeast(1)
            for (i in loopOrderScratch.indices) loopOrderScratch[i] = i
            // Tiny insertion sort over 11 slots (zero allocations).
            for (i in 1 until loopOrderScratch.size) {
                val keyIdx = loopOrderScratch[i]
                val keySlot = loopSlots[keyIdx]
                val keyScore = if (keySlot.targetGain >= LOOP_START_GAIN) {
                    keySlot.targetGain + keySlot.channel.priorityBias
                } else {
                    -1f
                }
                var j = i - 1
                while (j >= 0) {
                    val prevSlot = loopSlots[loopOrderScratch[j]]
                    val prevScore = if (prevSlot.targetGain >= LOOP_START_GAIN) {
                        prevSlot.targetGain + prevSlot.channel.priorityBias
                    } else {
                        -1f
                    }
                    if (prevScore >= keyScore) break
                    loopOrderScratch[j + 1] = loopOrderScratch[j]
                    j--
                }
                loopOrderScratch[j + 1] = keyIdx
            }
            var kept = 0
            for (rank in loopOrderScratch.indices) {
                val slot = loopSlots[loopOrderScratch[rank]]
                if (slot.targetGain >= LOOP_START_GAIN) {
                    kept++
                    if (kept > cap) {
                        slot.effectiveTargetGain = 0f
                    }
                }
            }

            // 3. First step currently playing loops (releasing stopped/faded channels before starting new ones).
            var activeStreams = 0
            for (slot in loopSlots) {
                if (slot.streamId < 0L) continue
                val handle = handles[slot.channel.clip.ordinal]
                if (handle == null) {
                    slot.streamId = -1L
                    slot.currentGain = 0f
                    continue
                }
                slot.currentGain = stepEnvelopeGain(
                    current = slot.currentGain,
                    target = slot.effectiveTargetGain,
                    dtSeconds = dtSeconds,
                    attackSeconds = slot.channel.attackSeconds,
                    releaseSeconds = slot.channel.releaseSeconds,
                )
                slot.currentPan = smoothToward(slot.currentPan, slot.targetPan, dtSeconds, PAN_SMOOTH_SECONDS)
                slot.currentPitch = smoothToward(slot.currentPitch, slot.targetPitch, dtSeconds, PITCH_SMOOTH_SECONDS)

                if (slot.effectiveTargetGain < LOOP_STOP_GAIN && slot.currentGain <= LOOP_STOP_GAIN) {
                    NativeLoopingAudioBackend.stopLoop(handle, slot.streamId)
                    slot.streamId = -1L
                    slot.currentGain = 0f
                } else {
                    NativeLoopingAudioBackend.updateLoop(handle, slot.streamId, slot.currentGain, slot.currentPitch, slot.currentPan)
                    activeStreams++
                }
            }

            // 4. Start newly eligible top-priority loops within channel budget.
            for (rank in loopOrderScratch.indices) {
                val slot = loopSlots[loopOrderScratch[rank]]
                if (slot.streamId >= 0L || slot.effectiveTargetGain < LOOP_START_GAIN) continue
                val handle = handles[slot.channel.clip.ordinal] ?: continue
                if (activeStreams >= cap) {
                    // Reclaim a fading-out lower-priority stream immediately if one exists.
                    val victim = findLowestFadingActiveSlot() ?: break
                    val victimHandle = handles[victim.channel.clip.ordinal]
                    if (victimHandle != null) {
                        NativeLoopingAudioBackend.stopLoop(victimHandle, victim.streamId)
                    }
                    victim.streamId = -1L
                    victim.currentGain = 0f
                    activeStreams--
                }
                slot.currentPan = slot.targetPan
                slot.currentPitch = slot.targetPitch
                val initialGain = stepEnvelopeGain(
                    current = 0f,
                    target = slot.effectiveTargetGain,
                    dtSeconds = dtSeconds,
                    attackSeconds = slot.channel.attackSeconds,
                    releaseSeconds = slot.channel.releaseSeconds,
                ).coerceAtLeast(LOOP_START_GAIN * 0.6f)
                val newId = NativeLoopingAudioBackend.startLoop(handle, initialGain, slot.currentPitch, slot.currentPan)
                if (newId >= 0L) {
                    slot.streamId = newId
                    slot.currentGain = initialGain
                    activeStreams++
                }
            }
        }
    }

    private fun findLowestFadingActiveSlot(): SpatialLoopSlot? {
        var best: SpatialLoopSlot? = null
        for (slot in loopSlots) {
            if (slot.streamId >= 0L && slot.effectiveTargetGain < LOOP_START_GAIN) {
                if (best == null || slot.currentGain < best.currentGain) {
                    best = slot
                }
            }
        }
        return best
    }

    private fun seedInitialTimers(now: Long) {
        nextWeldNanos = now + 350_000_000L
        nextRadarNanos = now + 1_100_000_000L
        nextMechStepNanos = now + 180_000_000L
    }

    private fun computeMasterGameScale(engine: GameEngine): Float {
        var v = engine.settings.masterVolume * engine.settings.gameVolume
        if (engine.touchInputDisabled) v /= 20f
        if (engine.replayEngine.isPlayingReplay && engine.gameSpeed > 1.5f) v /= engine.gameSpeed
        return v.coerceIn(0f, 1.5f)
    }

    private fun isActivelyWelding(unit: OrderableUnit): Boolean {
        val wp = unit.currentWaypoint ?: return false
        val type = wp.getType() ?: return false
        return type == WaypointType.build || type == WaypointType.repair || type == WaypointType.reclaim
    }

    private fun isWaterTileAt(map: NativeMap, worldX: Float, worldY: Float): Boolean {
        val ground = map.groundLayer ?: return false
        val tw = map.tileWidth
        val th = map.tileHeight
        if (tw <= 0 || th <= 0) return false
        val tx = floor(worldX / tw).toInt()
        val ty = floor(worldY / th).toInt()
        if (tx !in 0 until ground.width || ty !in 0 until ground.height) return false
        val tile = ground.getTile(tx, ty) ?: return false
        return tile.water && !tile.waterBridge
    }

    private fun playSpatialOneShot(
        engine: GameEngine,
        clip: Clip,
        baseVolume: Float,
        pitch: Float,
        worldX: Float,
        worldY: Float,
        applyAmbienceScale: Boolean,
    ): Boolean {
        val handle = handles[clip.ordinal] ?: return false
        var vol = baseVolume
        if (applyAmbienceScale) vol *= ambienceVolume()

        val camX = engine.cameraRenderX + engine.viewCenterWorldX
        val camY = engine.cameraRenderY + engine.viewCenterWorldY
        val viewRadius = max(engine.viewCenterWorldX, engine.viewCenterWorldY).coerceAtLeast(220f)
        val dx = worldX - camX
        val dy = worldY - camY
        val dist = sqrt(dx * dx + dy * dy)
        val distAtten = computeCameraDistanceAttenuation(dist, viewRadius)
        if (distAtten <= 0.005f) return false

        vol *= distAtten * computeMasterGameScale(engine)
        if (vol < 0.012f) return false
        vol = vol.coerceAtMost(0.95f)

        val pan = computeStereoPan(dx, viewRadius)
        NativeLoopingAudioBackend.playOneShot(handle, vol, pitch, pan)
        return true
    }

    // -------------------------------------------------------------------------
    // Pure Testable Classification & Mindustry-Style Spatial Mixing Helpers
    // -------------------------------------------------------------------------

    internal fun classifySilentWeapon(
        unitName: String,
        turretName: String,
        hasBeam: Boolean,
        isFlame: Boolean,
        isUnderwater: Boolean,
        isBlink: Boolean,
        isBomber: Boolean,
        hasDamage: Boolean,
    ): SilentWeaponCategory {
        val u = unitName.lowercase()
        val t = turretName.lowercase()
        return when {
            isBlink || "blink" in t || "blink" in u -> SilentWeaponCategory.BLINK
            "plasmatank" in u || "plasma_tank" in u || "mechlaser" in u -> SilentWeaponCategory.PLASMA_CANNON
            "mechflame" in u || isFlame -> SilentWeaponCategory.FLAMETHROWER
            "laserdefense" in u || "laserdefence" in u || "laserdefence" in t -> SilentWeaponCategory.LASER_DEFENSE
            "aabeam" in u || "beamgunship" in u || hasBeam -> SilentWeaponCategory.AA_BEAM
            isBomber || "bomber" in u -> SilentWeaponCategory.BOMB_DROP
            "sub" in u || "nautilus" in u || isUnderwater -> {
                if (hasDamage) SilentWeaponCategory.TORPEDO else SilentWeaponCategory.NONE
            }
            "smallgunturret" in u || "mechgun" in u || "experimentalhover" in u || "plasma" in u -> {
                if (hasDamage) SilentWeaponCategory.PLASMA_BURST else SilentWeaponCategory.NONE
            }
            else -> SilentWeaponCategory.NONE
        }
    }

    internal fun classifyBuildingAmbience(
        internalName: String,
        isExtractor: Boolean,
        isCommandCenter: Boolean,
        isLaserDefence: Boolean,
        isFactory: Boolean,
        isPowerOrSpecial: Boolean,
    ): BuildingAmbience {
        val n = internalName.lowercase()
        return when {
            isExtractor || "extractor" in n -> BuildingAmbience.EXTRACTOR
            isPowerOrSpecial || "fabricator" in n || "nuke" in n || "laboratory" in n || "lab" in n || "repairbay" in n ->
                BuildingAmbience.POWER_HUM
            isFactory || "factory" in n -> BuildingAmbience.FACTORY_STEAM
            isCommandCenter || isLaserDefence || "commandcenter" in n || "outpost" in n || "radar" in n || "laserdefence" in n ->
                BuildingAmbience.RADAR_ECM
            else -> BuildingAmbience.NONE
        }
    }

    internal fun classifyLocomotion(
        internalName: String,
        movementType: MovementType?,
        isBuilding: Boolean,
        isAirUnit: Boolean,
        isUnderwater: Boolean,
    ): LocomotionCategory {
        if (isBuilding) return LocomotionCategory.NONE
        val n = internalName.lowercase()
        if (isAirUnit || movementType == MovementType.AIR) {
            return if ("helicopter" in n || "dropship" in n || "airship" in n || "firebee" in n || "carrier" in n) {
                LocomotionCategory.ROTOR_HOVER
            } else {
                LocomotionCategory.JET_FLIGHT
            }
        }
        if (isUnderwater || movementType == MovementType.WATER || movementType == MovementType.OVER_CLIFF_WATER) {
            return LocomotionCategory.NAVAL_WAKE
        }
        if ("modularspider" in n || "experimentalspider" in n || "mechbunker" in n ||
            "mechartillery" in n || "mechlaser" in n || "mechflame" in n || "mechlightning" in n || "mechminigun" in n
        ) {
            return LocomotionCategory.HEAVY_MECH
        }
        if ("mech" in n || "spider" in n) {
            return LocomotionCategory.MECH_STEP
        }
        if (movementType == MovementType.HOVER || movementType == MovementType.OVER_CLIFF || "hover" in n) {
            return LocomotionCategory.HOVER_GLIDE
        }
        if (movementType == MovementType.LAND && "bug" !in n && "ladybug" !in n) {
            return LocomotionCategory.TANK_TREAD
        }
        return LocomotionCategory.NONE
    }

    /**
     * Smooth Mindustry-style camera-distance attenuation curve:
     * - Full presence (`1.0f`) inside `0.32 * viewRadius`
     * - ~`0.56f` at the visible screen edge (`1.0 * viewRadius`) so audio never drops abruptly
     * - Smoothly fades out over off-screen distance until reaching `0.0f` at `2.45 * viewRadius`
     */
    internal fun computeCameraDistanceAttenuation(distance: Float, viewRadius: Float): Float {
        if (!distance.isFinite() || distance < 0f) return 0f
        val radius = viewRadius.coerceAtLeast(120f)
        val inner = radius * INNER_RADIUS_RATIO
        val outer = radius * OUTER_RADIUS_RATIO
        if (distance <= inner) return 1.0f
        if (distance >= outer) return 0.0f
        val u = ((distance - inner) / (outer - inner)).coerceIn(0f, 1f)
        val oneMinus = 1f - u
        return (oneMinus * oneMinus * (1f + 0.65f * u)).coerceIn(0f, 1f)
    }

    /** Smooth stereo pan (`-0.78f..+0.78f`) relative to camera center. */
    internal fun computeStereoPan(dxFromCenter: Float, viewRadius: Float): Float {
        val denom = viewRadius.coerceAtLeast(120f) * 1.35f
        return (dxFromCenter / denom).coerceIn(-0.78f, 0.78f)
    }

    /**
     * Smooth attack / fast-release gain envelope so continuous vehicle & building loops swell in
     * without pops and fade cleanly to silence in ~0.13-0.16s when units halt.
     */
    internal fun stepEnvelopeGain(
        current: Float,
        target: Float,
        dtSeconds: Float,
        attackSeconds: Float = 0.085f,
        releaseSeconds: Float = 0.13f,
    ): Float {
        val dt = dtSeconds.coerceIn(0.001f, 0.25f)
        val safeTarget = target.coerceAtLeast(0f)
        val safeCurrent = current.coerceAtLeast(0f)
        return if (safeTarget >= safeCurrent) {
            val alpha = 1f - exp(-dt / attackSeconds.coerceAtLeast(0.01f))
            val next = safeCurrent + (safeTarget - safeCurrent) * alpha
            if (safeTarget - next < 0.002f) safeTarget else next
        } else {
            val tau = releaseSeconds.coerceAtLeast(0.01f)
            val alpha = 1f - exp(-dt / tau)
            val expNext = safeCurrent + (safeTarget - safeCurrent) * alpha
            val minLinearDrop = (dt / (tau * 1.4f)) * 0.45f
            val next = minOf(expNext, safeCurrent - minLinearDrop)
            if (next <= safeTarget + 0.002f) safeTarget else next
        }
    }

    private fun smoothToward(current: Float, target: Float, dtSeconds: Float, tauSeconds: Float): Float {
        val alpha = 1f - exp(-dtSeconds.coerceIn(0.001f, 0.25f) / tauSeconds.coerceAtLeast(0.01f))
        return current + (target - current) * alpha
    }

    internal fun computeZoomDetailAttenuation(zoomScale: Float): Float {
        if (!zoomScale.isFinite() || zoomScale <= 0f) return 0f
        return when {
            zoomScale >= 0.75f -> 1.0f
            zoomScale <= 0.25f -> 0.22f
            else -> 0.22f + ((zoomScale - 0.25f) / 0.50f) * 0.78f
        }
    }

    internal fun computeGroupVolumeBoost(count: Int): Float =
        if (count <= 1) 1.0f else (1.0f + 0.16f * ln(count.toFloat())).coerceAtMost(1.48f)

    internal fun computeWeightedGroupBoost(effectiveCount: Float): Float =
        if (effectiveCount <= 1f) 1.0f else (1.0f + 0.16f * ln(effectiveCount)).coerceAtMost(1.45f)

    internal fun computeStereoBalance(dxFromCenter: Float, halfViewWidth: Float): Pair<Float, Float> {
        val pan = computeStereoPan(dxFromCenter, halfViewWidth)
        val left = (1f - pan.coerceAtLeast(0f)).coerceIn(0.22f, 1f)
        val right = (1f + pan.coerceAtMost(0f)).coerceIn(0.22f, 1f)
        return left to right
    }

    private fun jitterNanos(baseNanos: Long, fraction: Float): Long {
        val factor = 1f + (nextUnitFloat() * 2f - 1f) * fraction
        return (baseNanos * factor).toLong().coerceAtLeast(100_000_000L)
    }

    private fun nextUnitFloat(): Float {
        var x = rng
        x = x xor (x shl 13)
        x = x xor (x ushr 17)
        x = x xor (x shl 5)
        rng = x
        return ((x ushr 8) and 0xFFFFFF) / 16_777_216f
    }
}
