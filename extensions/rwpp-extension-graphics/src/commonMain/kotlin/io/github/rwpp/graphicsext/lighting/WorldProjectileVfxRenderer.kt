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
import com.corrodinggames.rts.game.units.air.GunShip
import com.corrodinggames.rts.game.units.buildings.turrets.Turret
import com.corrodinggames.rts.game.units.custom.CustomUnit
import com.corrodinggames.rts.game.units.land.ExperimentalHoverTank
import com.corrodinggames.rts.game.units.land.HeavyHoverTank
import com.corrodinggames.rts.game.units.land.HeavyTank
import com.corrodinggames.rts.game.units.land.HoverTank
import com.corrodinggames.rts.game.units.land.LaserTank
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.render.BitmapOrTexture
import com.corrodinggames.rts.gameFramework.render.GraphicsEngine
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Purely client-side visual upgrade renderer for projectiles, hover-tank emerald laser bolts,
 * refined multi-layered precision laser/plasma beams (Laser Tank & Experimental Hovertank),
 * unified fluid flamethrower plumes, and realistic metallic tracer shells (Heavy Tank, Gunship,
 * and bare-dot cannons). Never mutates simulation state.
 */
internal object WorldProjectileVfxRenderer {
    // Shared impact palette codes consumed by WorldCombatParticles for color-matched explosions.
    const val PALETTE_HE = 0
    const val PALETTE_PLASMA_BLUE = 1
    const val PALETTE_LASER_GREEN = 2
    const val PALETTE_LASER_RED = 3
    const val PALETTE_LIGHTNING = 4
    const val PALETTE_FLAME = 5
    const val PALETTE_BEAM_CYAN = 6

    private const val DEG_TO_RAD = (PI / 180.0).toFloat()
    private const val RAD_TO_DEG = (180.0 / PI).toFloat()
    private const val FILTER_CACHE_SIZE = 128

    // Plain Paint (never UniquePaint) so desktop JavaCanvas updates alpha & ColorFilter on every draw.
    private val paint = Paint().apply {
        setAntiAlias(true)
        setFilterBitmap(true)
    }
    private val drawDest = RectF()
    private val filterKeys = IntArray(FILTER_CACHE_SIZE) { -1 }
    private val filterValues = arrayOfNulls<LightingColorFilter>(FILTER_CACHE_SIZE)

    private var tmpR = 1f
    private var tmpG = 1f
    private var tmpB = 1f

    /**
     * Classifies a live projectile's chromatic impact family so both flight visuals and
     * impact explosions stay 100% color-consistent.
     *
     * Important vanilla asset invariants (verified against `projectiles.png`, `projectiles2.png`,
     * and all 131 built-in unit INIs):
     * - `projectiles2.png` (`drawType == 2`) frames 0..5 are neutral white-tintable (0, 2, 4) or
     *   yellow (1, 3, 5) shells: `TurretArtillery` / `turret_t1_artillery` / `turret_t2_artillery`
     *   use `drawType=2, frame=0`; `ExperimentalGunship` / `ExperimentalSpider` use `drawType=2,
     *   frame=4` with warm orange `#e89263` hit flashes; ONLY `plasma_tank` is cyan-blue plasma.
     * - `projectiles.png` (`drawType == 0`) frames 2 & 9 are conventional artillery / battleship /
     *   experimental-tank HE shells (NEVER flame); frames 8 & 11 are ice-blue energy bolts; frame 6
     *   is green organic plasma (unless overridden by a custom `meta.image` like `experimental_carrier`).
     * - Torpedoes (`hitUnderwater`), nukes, ballistic artillery arcs, and smoke-trail missiles are
     *   conventional ordnance (`PALETTE_HE`) regardless of navy-blue `#1E1E96` tinting.
     */
    fun classifyProjectilePalette(proj: Projectile): Int {
        val meta = proj.metadata
        if (meta != null && meta.flameWeapon || proj.spawnFireOnHit) return PALETTE_FLAME
        if (proj.lightningEffect || (meta != null && meta.lightingEffect)) return PALETTE_LIGHTNING

        val src = proj.sourceUnit
        if (src is HoverTank || src is HeavyHoverTank) return PALETTE_LASER_GREEN
        if (src is ExperimentalHoverTank || proj.beamWeapon || isAaBeamGunshipBeam(proj)) {
            return if (isGreenTint(proj.color)) PALETTE_LASER_GREEN else PALETTE_BEAM_CYAN
        }
        if (src is LaserTank) return PALETTE_LASER_RED

        var customTypeName = ""
        if (src is CustomUnit) {
            customTypeName = src.meta?.name?.lowercase().orEmpty()
            if (customTypeName.contains("plasma")) return PALETTE_PLASMA_BLUE
            if (customTypeName.contains("flame")) return PALETTE_FLAME
            if (customTypeName.contains("lightning")) return PALETTE_LIGHTNING
            if (customTypeName == "c_lasertank" || customTypeName.contains("lasertank")) return PALETTE_LASER_RED
            if (customTypeName.contains("mechlaser")) return PALETTE_PLASMA_BLUE
            if (customTypeName.contains("hover")) return PALETTE_LASER_GREEN
        }

        if (proj.drawLineToTarget) {
            return when {
                isBlueOrCyanTint(proj.color) -> PALETTE_PLASMA_BLUE
                isGreenTint(proj.color) -> PALETTE_LASER_GREEN
                else -> PALETTE_LASER_RED
            }
        }

        // Conventional ordnance (torpedoes with navy-blue #1E1E96, nukes, ballistic artillery shells,
        // and smoke-trail rockets/missiles) must NEVER be misclassified as blue/green energy blasts.
        if (proj.nukeWeapon || proj.hitUnderwater || proj.ballistic || proj.smokeTrail) {
            return PALETTE_HE
        }

        val dt = proj.drawType.toInt()
        val fr = proj.frame.toInt()
        val hasCustomImage = meta?.image != null
        val lightCol = meta?.lightColor ?: -1
        val hasWarmLight = isWarmTint(lightCol)

        // Built-in projectiles.png (drawType == 0) chromatic frames ONLY when not using a custom image.
        if (!hasCustomImage && dt == 0) {
            if (fr == 8 || fr == 11) {
                // `mech_gun` uses frame=11 with warm peach projectile light for rapid gun rounds.
                if (customTypeName == "mechgun" || customTypeName == "mech_gun" || customTypeName == "c_mech_gun") {
                    return PALETTE_HE
                }
                return PALETTE_PLASMA_BLUE
            }
            if (fr == 6 && !hasWarmLight) return PALETTE_LASER_GREEN
            if (fr == 3) return PALETTE_FLAME
        }

        // HeavyTank & GunShip use vanilla lime-yellow color (150,230,40) for conventional shells!
        if (src !is HeavyTank && src !is GunShip && !hasWarmLight) {
            if (isLuminousBlueOrCyanTint(lightCol) || isLuminousBlueOrCyanTint(proj.color)) {
                return PALETTE_PLASMA_BLUE
            }
            if (isGreenTint(lightCol) || (fr != -1 && isGreenTint(proj.color))) {
                return PALETTE_LASER_GREEN
            }
        }

        return PALETTE_HE
    }

    /**
     * Returns true ONLY for projectiles fired by flamethrower turrets (`c_turret_t2_flame` /
     * `turret_flamethrower`) or Flame Mech (`mechFlame`) so specialized flame scorching and
     * heat-air distortion stay strictly scoped to those units.
     */
    internal fun isFlamethrowerTurretOrMech(proj: Projectile): Boolean {
        val src = proj.sourceUnit ?: return false
        if (src is CustomUnit) {
            val name = src.meta?.name?.lowercase().orEmpty()
            return name == "mechflame" || name == "c_turret_t2_flame" ||
                name == "turret_flamethrower" || name.contains("turret_t2_flame") ||
                (name.contains("flame") && (name.contains("turret") || name.contains("mech")))
        }
        if (src is Turret) {
            return proj.spawnFireOnHit || proj.metadata?.flameWeapon == true
        }
        return false
    }

    /**
     * Returns true ONLY for the built-in AA Beam Gunship (`aaBeamGunship` / `aaBeamGunship_afterburn`)
     * continuous tracking beam (`beamImage: SHARED:beam3.png`), so custom modded units with bespoke
     * `beamImage` artwork retain their custom sprites while AA Beam Gunship gets HD precision optics.
     */
    internal fun isAaBeamGunshipBeam(proj: Projectile): Boolean {
        val meta = proj.metadata ?: return false
        if (!meta.hasBeamImage || meta.beamImage == null) return false
        val src = proj.sourceUnit as? CustomUnit ?: return false
        val name = src.meta?.name?.lowercase().orEmpty()
        return name == "aabeamgunship" || name.startsWith("aabeamgunship_")
    }

    /**
     * Attempts to render an upgraded visual representation of [proj].
     * Returns `null` to let vanilla `Projectile.draw` proceed untouched, or a [Boolean] return value
     * for `Projectile.draw` when handled.
     */
    fun tryDrawProjectile(proj: Projectile, frameDelta: Float): Boolean? {
        if (!WorldGraphicsEnhancements.isEnhancedWorldRenderingEnabled() ||
            !WorldGraphicsEnhancements.combatParticlesEnabled()
        ) {
            return null
        }

        // Fast-check if this projectile matches one of our upgraded visual archetypes BEFORE touching fog/canvas.
        val meta = proj.metadata
        val src = proj.sourceUnit
        val isAaBeam = isAaBeamGunshipBeam(proj)
        val isCustomBeam = proj.beamWeapon && meta?.beamImage == null
        val isLineLaser = !proj.beamWeapon && meta?.hasBeamImage != true && proj.drawLineToTarget
        val isLightningBolt = !proj.beamWeapon && meta?.hasBeamImage != true && !proj.drawLineToTarget &&
            proj.lightningEffect
        val isHoverLaser = !proj.beamWeapon && !proj.drawLineToTarget && !proj.lightningEffect &&
            meta?.image == null && (src is HoverTank || src is HeavyHoverTank)
        val isFlamethrower = !proj.beamWeapon && !proj.drawLineToTarget &&
            isFlamethrowerTurretOrMech(proj)
        val isBareBallistic = !proj.beamWeapon && meta?.hasBeamImage != true && !proj.drawLineToTarget &&
            !proj.lightningEffect && proj.frame.toInt() == -1 && meta?.image == null

        if (!isAaBeam && !isCustomBeam && !isLineLaser && !isLightningBolt && !isHoverLaser && !isFlamethrower && !isBareBallistic) {
            return null
        }

        // Mirror vanilla visibility, delay, and fog-of-war checks identically.
        if (!proj.visible || proj.delayedStartTimer > 0f) return false
        val engine = GameEngine.getInstance() ?: return null
        val graphics = engine.graphics ?: return null
        val map = engine.map ?: return null

        val tx: Float
        val ty: Float
        val tz: Float
        val target = proj.targetUnit
        if (target != null) {
            tx = target.x; ty = target.y; tz = target.height
        } else {
            tx = proj.staticTargetX; ty = proj.staticTargetY; tz = proj.staticTargetHeight
        }

        if (!proj.fogChecked && !proj.nukeWeapon) {
            val viewer = io.github.rwpp.api.extension.WorldGraphicsBridge.host?.presentationTeam(engine)
                ?: engine.playerTeam
            if (viewer != null) {
                var targetVisible = false
                if (proj.instantHit) {
                    if (target != null) {
                        if (!map.isPositionVisibleToTeam(target.x, target.y, viewer)) {
                            targetVisible = true
                        }
                    } else if (proj.hasStaticTarget &&
                        !map.isPositionVisibleToTeam(proj.staticTargetX, proj.staticTargetY, viewer)
                    ) {
                        targetVisible = true
                    }
                }
                if (!map.isPositionVisibleToTeam(proj.x, proj.y, viewer) && !targetVisible) {
                    return false
                }
            }
            proj.fogChecked = true
        }

        val atlas = WorldCombatVfxSprites.getAtlas(graphics) ?: return null
        val camX = engine.cameraRenderX
        val camY = engine.cameraRenderY

        return when {
            isAaBeam -> {
                drawAaGunshipLaserBeam(proj, graphics, atlas, camX, camY, tx, ty, tz)
                true
            }
            isCustomBeam -> {
                drawPrecisionContinuousBeam(proj, graphics, atlas, camX, camY, tx, ty, tz)
                true
            }
            isLineLaser -> {
                drawPrecisionInstantLaser(proj, graphics, atlas, camX, camY, tx, ty, tz)
                true
            }
            isLightningBolt -> {
                drawHighVoltageLightningBolt(proj, graphics, atlas, camX, camY, tx, ty, tz)
                true
            }
            isHoverLaser -> {
                drawHoverTankGreenLaserBolt(proj, graphics, atlas, camX, camY, isHeavy = src is HeavyHoverTank)
                true
            }
            isFlamethrower -> {
                drawUnifiedFlamethrowerJet(proj, graphics, atlas, camX, camY)
                true
            }
            else -> {
                drawUpgradedTracerShell(proj, graphics, atlas, camX, camY)
                true
            }
        }
    }

    // -------------------------------------------------------------------------
    // 1. Experimental Hovertank & Beam Weapons (Multi-Layer Precision Optics)
    // -------------------------------------------------------------------------

    private fun drawPrecisionContinuousBeam(
        proj: Projectile,
        graphics: GraphicsEngine,
        atlas: BitmapOrTexture,
        camX: Float,
        camY: Float,
        tx: Float,
        ty: Float,
        tz: Float,
    ) {
        val x0 = proj.x - camX
        val y0 = proj.y - camY - proj.height
        val x1 = tx - camX + proj.targetX
        val y1 = ty - tz - camY + proj.targetY
        val dx = x1 - x0
        val dy = y1 - y0
        val len = hypot(dx.toDouble(), dy.toDouble()).toFloat()
        if (len < 1.5f) return

        val charge = proj.getChargeRatio().coerceIn(0.08f, 1.0f)
        val time = WorldCombatParticles.currentVisualTime()
        val pulse = 0.90f + 0.10f * sin(time * 38f + (proj.id and 255L) * 0.7f)
        val midX = (x0 + x1) * 0.5f
        val midY = (y0 + y1) * 0.5f
        val angleDeg = atan2(dy, dx) * RAD_TO_DEG + 90f
        val beamLen = len + 6f

        // Honor custom colors when non-default, otherwise use signature sapphire-cyan plasma optics.
        val rOut: Float; val gOut: Float; val bOut: Float
        val rMid: Float; val gMid: Float; val bMid: Float
        if (proj.color != -1 && isDistinctColor(proj.color)) {
            extractRgb(proj.color)
            rOut = tmpR; gOut = tmpG; bOut = tmpB
            rMid = lerp(tmpR, 1f, 0.42f); gMid = lerp(tmpG, 1f, 0.42f); bMid = lerp(tmpB, 1f, 0.42f)
        } else {
            rOut = 0.14f; gOut = 0.72f; bOut = 1.00f
            rMid = 0.52f; gMid = 0.92f; bMid = 1.00f
        }

        // Layer 1: Wide ionized chromatic bloom sheath.
        val outerW = (10.5f + 13.5f * charge) * pulse
        drawTintedSprite(
            graphics, atlas, WorldCombatVfxSprites.LASER_BEAM_CORE,
            midX, midY, outerW, beamLen, angleDeg,
            rOut, gOut, bOut, alpha = 0.30f + 0.24f * charge,
        )

        // Layer 2: Focused intense inner plasma beam shaft.
        val midW = (4.4f + 5.8f * charge) * (0.94f + 0.06f * pulse)
        drawTintedSprite(
            graphics, atlas, WorldCombatVfxSprites.LASER_BEAM_CORE,
            midX, midY, midW, beamLen, angleDeg,
            rMid, gMid, bMid, alpha = 0.74f + 0.22f * charge,
        )

        // Layer 3: Razor pure-white incandescent optical filament core.
        val coreW = 1.35f + 1.85f * charge
        drawUntintedSprite(
            graphics, atlas, WorldCombatVfxSprites.LASER_BEAM_CORE,
            midX, midY, coreW, len + 2f, angleDeg,
            alpha = 0.88f + 0.12f * charge,
        )

        // Layer 4: Traveling harmonic energy pulse nodes gliding from emitter to impact.
        val nodeCount = (len / 58f).toInt().coerceIn(2, 5)
        val flow = (time * 3.2f) % 1f
        val nodeW = 4.6f + 4.4f * charge
        val nodeH = 12f + 10f * charge
        for (k in 0 until nodeCount) {
            val u = ((k.toFloat() / nodeCount) + flow) % 1f
            val nx = x0 + dx * u
            val ny = y0 + dy * u
            val env = sin(u * PI.toFloat()).coerceIn(0f, 1f)
            drawTintedSprite(
                graphics, atlas, WorldCombatVfxSprites.OPTICAL_FLARE,
                nx, ny, nodeW, nodeH, angleDeg,
                rMid, gMid, bMid, alpha = (0.42f + 0.30f * charge) * env,
            )
        }

        // Layer 5: Muzzle emitter condenser lens flare.
        val muzzleSz = (9f + 9f * charge) * pulse
        drawTintedSprite(
            graphics, atlas, WorldCombatVfxSprites.SOFT_GLOW,
            x0, y0, muzzleSz * 1.45f, muzzleSz * 1.45f, 0f,
            rOut, gOut, bOut, alpha = 0.42f + 0.24f * charge,
        )
        drawTintedSprite(
            graphics, atlas, WorldCombatVfxSprites.OPTICAL_FLARE,
            x0, y0, muzzleSz, muzzleSz, angleDeg,
            rMid, gMid, bMid, alpha = 0.72f + 0.22f * charge,
        )

        // Layer 6: Continuous molten impact focal flare at target contact point.
        val hitSz = (12f + 13f * charge) * pulse
        drawTintedSprite(
            graphics, atlas, WorldCombatVfxSprites.SOFT_GLOW,
            x1, y1, hitSz * 1.65f, hitSz * 1.65f, 0f,
            rOut, gOut, bOut, alpha = 0.48f + 0.26f * charge,
        )
        drawTintedSprite(
            graphics, atlas, WorldCombatVfxSprites.OPTICAL_FLARE,
            x1, y1, hitSz, hitSz, time * 85f,
            rMid, gMid, bMid, alpha = 0.78f + 0.20f * charge,
        )
        drawUntintedSprite(
            graphics, atlas, WorldCombatVfxSprites.SOFT_GLOW,
            x1, y1, hitSz * 0.46f, hitSz * 0.46f, 0f,
            alpha = 0.92f,
        )
        paint.setColorFilter(null)
    }

    // -------------------------------------------------------------------------
    // 1b. AA Beam Gunship High-Frequency Precision Tracking Laser
    // -------------------------------------------------------------------------

    private fun drawAaGunshipLaserBeam(
        proj: Projectile,
        graphics: GraphicsEngine,
        atlas: BitmapOrTexture,
        camX: Float,
        camY: Float,
        tx: Float,
        ty: Float,
        tz: Float,
    ) {
        val x0 = proj.x - camX
        val y0 = proj.y - camY - proj.height
        val x1 = tx - camX + proj.targetX
        val y1 = ty - tz - camY + proj.targetY
        val dx = x1 - x0
        val dy = y1 - y0
        val len = hypot(dx.toDouble(), dy.toDouble()).toFloat()
        if (len < 1.5f) return

        val fade = (proj.lifeTimer / 10f).coerceIn(0.08f, 1.0f)
        val lockRamp = 0.68f + 0.32f * (proj.timeAlive / 20f).coerceIn(0f, 1f)
        val power = fade * lockRamp
        val time = WorldCombatParticles.currentVisualTime()
        val seed = (proj.id and 255L).toFloat()
        val pulse = 0.92f + 0.08f * sin(time * 54f + seed * 0.9f)
        val shimmer = 0.89f + 0.11f * sin(time * 94f + seed * 1.4f)
        val midX = (x0 + x1) * 0.5f
        val midY = (y0 + y1) * 0.5f
        val angleDeg = atan2(dy, dx) * RAD_TO_DEG + 90f
        val beamLen = len + 5f

        // Blend team-tinted proj.color with high-energy electric ice-cyan optics so every faction's
        // AA Beam Gunship stays unmistakably vibrant and readable against clouds, water, and terrain.
        val rOut: Float; val gOut: Float; val bOut: Float
        if (proj.color != -1 && isDistinctColor(proj.color)) {
            extractRgb(proj.color)
            rOut = lerp(tmpR, 0.18f, 0.30f)
            gOut = lerp(tmpG, 0.90f, 0.34f)
            bOut = lerp(tmpB, 1.00f, 0.38f)
        } else {
            rOut = 0.18f; gOut = 0.90f; bOut = 1.00f
        }
        val rMid = lerp(rOut, 1f, 0.48f)
        val gMid = lerp(gOut, 1f, 0.48f)
        val bMid = lerp(bOut, 1f, 0.48f)

        // Layer 1: Wide atmospheric ionization halo along the tracking beam.
        val outerW = (10.5f + 4.2f * power) * pulse
        drawTintedSprite(
            graphics, atlas, WorldCombatVfxSprites.LASER_BEAM_CORE,
            midX, midY, outerW, beamLen, angleDeg,
            rOut, gOut, bOut, alpha = 0.30f * fade,
        )

        // Layer 2: Crisp focused high-frequency main laser shaft.
        val midW = (4.2f + 1.9f * power) * shimmer
        drawTintedSprite(
            graphics, atlas, WorldCombatVfxSprites.LASER_BEAM_CORE,
            midX, midY, midW, beamLen, angleDeg,
            rMid, gMid, bMid, alpha = 0.82f * fade,
        )

        // Layer 3: Razor pure-white incandescent optical filament core.
        val coreW = 1.35f + 0.65f * power
        drawUntintedSprite(
            graphics, atlas, WorldCombatVfxSprites.LASER_BEAM_CORE,
            midX, midY, coreW, len + 2f, angleDeg,
            alpha = 0.94f * fade,
        )

        // Layer 4: High-speed traveling focusing pulses & micro energy rings flowing emitter -> target.
        val nodeCount = (len / 44f).toInt().coerceIn(2, 6)
        val flow = (time * 4.8f + seed * 0.03f) % 1f
        val nodeW = (4.6f + 1.8f * power) * pulse
        val nodeH = 12.5f + 5.5f * power
        val ringSz = 5.6f + 2.4f * power
        for (k in 0 until nodeCount) {
            val u = ((k.toFloat() / nodeCount) + flow) % 1f
            val nx = x0 + dx * u
            val ny = y0 + dy * u
            val env = sin(u * PI.toFloat()).coerceIn(0f, 1f)
            if (env < 0.08f) continue
            drawTintedSprite(
                graphics, atlas, WorldCombatVfxSprites.OPTICAL_FLARE,
                nx, ny, nodeW, nodeH, angleDeg,
                rMid, gMid, bMid, alpha = 0.56f * fade * env,
            )
            if ((k and 1) == 0) {
                drawTintedSprite(
                    graphics, atlas, WorldCombatVfxSprites.ENERGY_PLASMA_RING,
                    nx, ny, ringSz, ringSz * 0.68f, angleDeg,
                    rOut, gOut, bOut, alpha = 0.42f * fade * env,
                )
            }
        }

        // Layer 5: Precision AA turret focusing-lens condenser & aperture ring at muzzle (x0, y0).
        val muzzleSz = (8.8f + 3.2f * power) * pulse
        drawTintedSprite(
            graphics, atlas, WorldCombatVfxSprites.SOFT_GLOW,
            x0, y0, muzzleSz * 1.45f, muzzleSz * 1.45f, 0f,
            rOut, gOut, bOut, alpha = 0.44f * fade,
        )
        drawTintedSprite(
            graphics, atlas, WorldCombatVfxSprites.ENERGY_PLASMA_RING,
            x0, y0, muzzleSz * 0.88f, muzzleSz * 0.88f, time * 72f,
            rMid, gMid, bMid, alpha = 0.52f * fade,
        )
        drawTintedSprite(
            graphics, atlas, WorldCombatVfxSprites.OPTICAL_FLARE,
            x0, y0, muzzleSz, muzzleSz, angleDeg,
            rMid, gMid, bMid, alpha = 0.82f * fade,
        )
        drawUntintedSprite(
            graphics, atlas, WorldCombatVfxSprites.SOFT_GLOW,
            x0, y0, muzzleSz * 0.38f, muzzleSz * 0.38f, 0f,
            alpha = 0.90f * fade,
        )

        // Layer 6: Sweeping target armor-ablation focal star, expanding corona ring & white-hot core at (x1, y1).
        val hitSz = (11.5f + 4.8f * power) * pulse
        drawTintedSprite(
            graphics, atlas, WorldCombatVfxSprites.SOFT_GLOW,
            x1, y1, hitSz * 1.65f, hitSz * 1.65f, 0f,
            rOut, gOut, bOut, alpha = 0.52f * fade,
        )
        val coronaCycle = (time * 3.8f + seed * 0.11f) % 1f
        val coronaSz = 6.5f + coronaCycle * (12.5f * (0.75f + 0.25f * power))
        drawTintedSprite(
            graphics, atlas, WorldCombatVfxSprites.ENERGY_PLASMA_RING,
            x1, y1, coronaSz, coronaSz, time * -110f,
            rMid, gMid, bMid, alpha = (1f - coronaCycle) * 0.62f * fade,
        )
        drawTintedSprite(
            graphics, atlas, WorldCombatVfxSprites.OPTICAL_FLARE,
            x1, y1, hitSz * shimmer, hitSz * shimmer, time * 135f,
            rMid, gMid, bMid, alpha = 0.86f * fade,
        )
        drawUntintedSprite(
            graphics, atlas, WorldCombatVfxSprites.SOFT_GLOW,
            x1, y1, hitSz * 0.44f, hitSz * 0.44f, 0f,
            alpha = 0.95f * fade,
        )
        paint.setColorFilter(null)
    }

    // -------------------------------------------------------------------------
    // 2. Laser Tank / Instant Tactical Laser (`drawLineToTarget`)
    // -------------------------------------------------------------------------

    private fun drawPrecisionInstantLaser(
        proj: Projectile,
        graphics: GraphicsEngine,
        atlas: BitmapOrTexture,
        camX: Float,
        camY: Float,
        tx: Float,
        ty: Float,
        tz: Float,
    ) {
        val x0 = proj.x - camX
        val y0 = proj.y - camY - proj.height
        val x1 = tx - camX + proj.targetX
        val y1 = ty - tz - camY + proj.targetY
        val dx = x1 - x0
        val dy = y1 - y0
        val len = hypot(dx.toDouble(), dy.toDouble()).toFloat()
        if (len < 1.5f) return

        val fade = (proj.lifeTimer / 10f).coerceIn(0.18f, 1.0f)
        val snap = fade * (0.45f + 0.55f * fade)
        val midX = (x0 + x1) * 0.5f
        val midY = (y0 + y1) * 0.5f
        val angleDeg = atan2(dy, dx) * RAD_TO_DEG + 90f
        val beamLen = len + 5f

        val rOut: Float; val gOut: Float; val bOut: Float
        if (isDistinctColor(proj.color)) {
            extractRgb(proj.color)
            rOut = tmpR; gOut = tmpG; bOut = tmpB
        } else {
            // Signature tactical ruby-crimson Laser Tank optics.
            rOut = 1.00f; gOut = 0.16f; bOut = 0.14f
        }
        val rMid = lerp(rOut, 1f, 0.44f)
        val gMid = lerp(gOut, 1f, 0.44f)
        val bMid = lerp(bOut, 1f, 0.44f)

        // Layer 1: Wide chromatic ionized scatter aura.
        drawTintedSprite(
            graphics, atlas, WorldCombatVfxSprites.LASER_BEAM_CORE,
            midX, midY, 13.5f * (0.55f + 0.45f * fade), beamLen, angleDeg,
            rOut, gOut, bOut, alpha = 0.46f * fade,
        )

        // Layer 2: Focused intense beam shaft.
        drawTintedSprite(
            graphics, atlas, WorldCombatVfxSprites.LASER_BEAM_CORE,
            midX, midY, 5.4f * (0.60f + 0.40f * fade), beamLen, angleDeg,
            rMid, gMid, bMid, alpha = 0.90f * fade,
        )

        // Layer 3: Razor-sharp incandescent pure-white optical filament.
        drawUntintedSprite(
            graphics, atlas, WorldCombatVfxSprites.LASER_BEAM_CORE,
            midX, midY, 2.0f * (0.50f + 0.50f * snap), len + 1f, angleDeg,
            alpha = 0.96f * fade,
        )

        // Layer 4: Precision muzzle emitter condenser glint.
        val mSz = 11.5f * (0.55f + 0.45f * snap)
        drawTintedSprite(
            graphics, atlas, WorldCombatVfxSprites.OPTICAL_FLARE,
            x0, y0, mSz, mSz, angleDeg,
            rMid, gMid, bMid, alpha = 0.85f * fade,
        )

        // Layer 5: Target armor-vaporization molten flare & flash core.
        val hitSz = 16.5f * (0.50f + 0.50f * snap)
        drawTintedSprite(
            graphics, atlas, WorldCombatVfxSprites.SOFT_GLOW,
            x1, y1, hitSz * 1.45f, hitSz * 1.45f, 0f,
            rOut, gOut, bOut, alpha = 0.62f * fade,
        )
        drawTintedSprite(
            graphics, atlas, WorldCombatVfxSprites.OPTICAL_FLARE,
            x1, y1, hitSz, hitSz, angleDeg + 45f,
            rMid, gMid, bMid, alpha = 0.92f * fade,
        )
        drawUntintedSprite(
            graphics, atlas, WorldCombatVfxSprites.SOFT_GLOW,
            x1, y1, hitSz * 0.44f, hitSz * 0.44f, 0f,
            alpha = 0.95f * snap,
        )
        paint.setColorFilter(null)
    }

    // -------------------------------------------------------------------------
    // 2B. High-Voltage Lightning Arcs (Mammoth Tank, Tesla Mech, Lightning Turrets)
    // -------------------------------------------------------------------------

    private fun drawHighVoltageLightningBolt(
        proj: Projectile,
        graphics: GraphicsEngine,
        atlas: BitmapOrTexture,
        camX: Float,
        camY: Float,
        tx: Float,
        ty: Float,
        tz: Float,
    ) {
        val x0 = proj.x - camX
        val y0 = proj.y - camY - proj.height
        val x1 = tx - camX
        val y1 = ty - tz - camY
        val dx = x1 - x0
        val dy = y1 - y0
        val len = hypot(dx.toDouble(), dy.toDouble()).toFloat()
        if (len < 1.5f) return

        val invLen = 1f / len
        val dirX = dx * invLen
        val dirY = dy * invLen
        val perpX = -dirY
        val perpY = dirX

        val lifeFade = (proj.lifeTimer / 18f).coerceIn(0.28f, 1.0f)
        val time = WorldCombatParticles.currentVisualTime()
        // Deterministic ~22 Hz crackle phase keyed on projectile id (zero simulation RNG mutation).
        val phase = (time * 22f).toInt()
        val idHash = (proj.id xor (proj.id ushr 16)).toInt()
        val seed = idHash * 374761393 + phase * 668265263

        // Honor custom lightning tint if distinctly colored, else signature high-voltage electric cyan-blue.
        val rOut: Float; val gOut: Float; val bOut: Float
        val rMid: Float; val gMid: Float; val bMid: Float
        if (proj.color != -1 && isDistinctColor(proj.color)) {
            extractRgb(proj.color)
            rOut = tmpR; gOut = tmpG; bOut = tmpB
            rMid = lerp(tmpR, 1f, 0.50f); gMid = lerp(tmpG, 1f, 0.50f); bMid = lerp(tmpB, 1f, 0.50f)
        } else {
            rOut = 0.22f; gOut = 0.64f; bOut = 1.00f
            rMid = 0.64f; gMid = 0.92f; bMid = 1.00f
        }

        val segs = when {
            len < 55f -> 5
            len < 120f -> 8
            len < 220f -> 11
            else -> 14
        }
        val amp = (len * 0.085f).coerceIn(4.5f, 13.5f)
        val heavyScale = if (proj.largeHitEffect || proj.drawSize >= 1.5f) 1.18f else 0.96f

        var prevX = x0
        var prevY = y0
        for (i in 1..segs) {
            val t = i.toFloat() / segs
            val env = sin(t * PI.toFloat())
            val jitter = if (i == segs) 0f else (lightningHash(i, seed) * 2f - 1f) * amp * (0.28f + 0.72f * env)
            val nx = x0 + dx * t + perpX * jitter
            val ny = y0 + dy * t + perpY * jitter

            val sdx = nx - prevX
            val sdy = ny - prevY
            val segLen = hypot(sdx.toDouble(), sdy.toDouble()).toFloat()
            if (segLen > 0.5f) {
                val mx = (prevX + nx) * 0.5f
                val my = (prevY + ny) * 0.5f
                val segAngle = atan2(sdy, sdx) * RAD_TO_DEG + 90f
                val drawLen = segLen + 3.2f

                // Outer ionized atmospheric halo around each jagged segment.
                drawTintedSprite(
                    graphics, atlas, WorldCombatVfxSprites.LASER_BEAM_CORE,
                    mx, my, 9.5f * heavyScale, drawLen + 2.5f, segAngle,
                    rOut, gOut, bOut, alpha = 0.34f * lifeFade,
                )
                // Bright electric plasma mid-sheath.
                drawTintedSprite(
                    graphics, atlas, WorldCombatVfxSprites.LASER_BEAM_CORE,
                    mx, my, 4.1f * heavyScale, drawLen, segAngle,
                    rMid, gMid, bMid, alpha = 0.78f * lifeFade,
                )
                // Razor pure-white incandescent electrical filament core.
                drawUntintedSprite(
                    graphics, atlas, WorldCombatVfxSprites.LASER_BEAM_CORE,
                    mx, my, 1.55f * heavyScale, drawLen, segAngle,
                    alpha = 0.96f * lifeFade,
                )
            }

            // 1-2 crisp forked side branches snapping off mid-bolt for authentic Tesla breakdown geometry.
            if (len > 48f && (i == segs / 3 || i == (segs * 2) / 3) && lightningHash(i + 41, seed) > 0.25f) {
                val side = if (lightningHash(i + 73, seed) < 0.5f) -1f else 1f
                val forkAngle = atan2(dy, dx) + side * (0.42f + lightningHash(i + 97, seed) * 0.42f)
                val forkLen = (len * (0.14f + lightningHash(i + 131, seed) * 0.12f)).coerceIn(10f, 34f)
                val fx1 = nx + cos(forkAngle) * forkLen
                val fy1 = ny + sin(forkAngle) * forkLen
                val fmx = (nx + fx1) * 0.5f
                val fmy = (ny + fy1) * 0.5f
                val fDeg = forkAngle * RAD_TO_DEG + 90f
                drawTintedSprite(
                    graphics, atlas, WorldCombatVfxSprites.LIGHTNING_ARC_BOLT,
                    fmx, fmy, forkLen * 0.72f, forkLen * 1.08f, fDeg,
                    rMid, gMid, bMid, alpha = 0.74f * lifeFade,
                )
            }

            prevX = nx
            prevY = ny
        }

        // Crisp coil-emitter & impact-point electric discharge contact flares.
        val muzzleSz = 14f * heavyScale
        drawTintedSprite(
            graphics, atlas, WorldCombatVfxSprites.OPTICAL_FLARE,
            x0, y0, muzzleSz, muzzleSz, (phase * 29f) % 180f,
            rMid, gMid, bMid, alpha = 0.76f * lifeFade,
        )
        val hitGlow = 20f * heavyScale
        drawTintedSprite(
            graphics, atlas, WorldCombatVfxSprites.SOFT_GLOW,
            x1, y1, hitGlow, hitGlow, 0f,
            rOut, gOut, bOut, alpha = 0.46f * lifeFade,
        )
        drawTintedSprite(
            graphics, atlas, WorldCombatVfxSprites.OPTICAL_FLARE,
            x1, y1, 16f * heavyScale, 16f * heavyScale, (phase * 47f + 30f) % 180f,
            1.0f, 0.98f, 1.0f, alpha = 0.88f * lifeFade,
        )
        paint.setColorFilter(null)
    }

    private fun lightningHash(step: Int, seed: Int): Float {
        var h = step * 374761393 + seed * 1442695041
        h = (h xor (h ushr 13)) * 1274126177
        h = h xor (h ushr 16)
        return (h ushr 8).toFloat() / 16777216f
    }

    // -------------------------------------------------------------------------
    // 3. Hover Tank Family — Sci-Fi Emerald Energy Bolt with Laser-Textured Wake
    // -------------------------------------------------------------------------

    private fun drawHoverTankGreenLaserBolt(
        proj: Projectile,
        graphics: GraphicsEngine,
        atlas: BitmapOrTexture,
        camX: Float,
        camY: Float,
        isHeavy: Boolean,
    ) {
        val sx = proj.x - camX
        val syGround = proj.y - camY
        val sy = syGround - proj.height
        val dirRad = resolveProjectileDirectionRad(proj)
        val dirX = cos(dirRad)
        val dirY = sin(dirRad)
        val angleDeg = dirRad * RAD_TO_DEG + 90f

        val scale = proj.drawSize.coerceIn(0.65f, 2.0f)
        // Compact sleek energy bullet proportions with a laser-textured tapering plasma tail flame.
        val headLen = (if (isHeavy) 11.5f else 8.5f) * scale
        val headW = (if (isHeavy) 6.6f else 5.0f) * scale
        val tailLen = (if (isHeavy) 23.0f else 16.5f) * scale
        val tailOuterW = (if (isHeavy) 7.4f else 5.4f) * scale
        val tailCoreW = (if (isHeavy) 1.85f else 1.35f) * scale
        val pulse = 0.92f + 0.08f * sin(WorldCombatParticles.currentVisualTime() * 48f + (proj.id and 127L) * 0.7f)

        // Subtle ground shadow beneath elevated hover energy round.
        if (proj.height > 0.5f && proj.drawShadow) {
            drawUntintedSprite(
                graphics, atlas, WorldCombatVfxSprites.CASING_SHADOW,
                sx - dirX * (tailLen * 0.20f), syGround - dirY * (tailLen * 0.20f),
                (headLen + tailLen * 0.45f) * 0.65f, tailOuterW * 0.50f, angleDeg - 90f,
                alpha = 0.30f,
            )
        }

        // 1. Laser-textured tapering emerald plasma tail flame trailing smoothly behind the bullet!
        val tailCx = sx - dirX * (tailLen * 0.48f)
        val tailCy = sy - dirY * (tailLen * 0.48f)
        drawTintedSprite(
            graphics, atlas, WorldCombatVfxSprites.LONG_STREAK,
            tailCx, tailCy, tailOuterW * pulse, tailLen, angleDeg,
            0.08f, 1.00f, 0.38f,
            alpha = if (isHeavy) 0.62f else 0.52f,
        )
        drawTintedSprite(
            graphics, atlas, WorldCombatVfxSprites.LASER_BEAM_CORE,
            sx - dirX * (tailLen * 0.36f), sy - dirY * (tailLen * 0.36f),
            tailOuterW * 0.48f, tailLen * 0.76f, angleDeg,
            0.46f, 1.00f, 0.68f,
            alpha = if (isHeavy) 0.88f else 0.80f,
        )
        drawUntintedSprite(
            graphics, atlas, WorldCombatVfxSprites.LONG_STREAK,
            sx - dirX * (tailLen * 0.32f), sy - dirY * (tailLen * 0.32f),
            tailCoreW, tailLen * 0.68f, angleDeg,
            alpha = 0.92f,
        )

        // 2. Compact glowing sci-fi emerald energy warhead slug at leading tip.
        drawTintedSprite(
            graphics, atlas, WorldCombatVfxSprites.SOFT_GLOW,
            sx, sy, headW * 2.15f * pulse, headW * 2.15f * pulse, 0f,
            0.14f, 1.00f, 0.46f,
            alpha = if (isHeavy) 0.42f else 0.34f,
        )
        drawTintedSprite(
            graphics, atlas, WorldCombatVfxSprites.LASER_BEAM_CORE,
            sx, sy, headW, headLen, angleDeg,
            0.36f, 1.00f, 0.60f,
            alpha = 0.96f,
        )
        drawUntintedSprite(
            graphics, atlas, WorldCombatVfxSprites.LASER_BEAM_CORE,
            sx, sy, headW * 0.40f, headLen * 0.78f, angleDeg,
            alpha = 0.98f,
        )

        // 3. Sharp sci-fi emerald optical glint right on the bullet nose.
        val noseX = sx + dirX * (headLen * 0.16f)
        val noseY = sy + dirY * (headLen * 0.16f)
        val flareSz = (if (isHeavy) 9.8f else 7.0f) * scale * pulse
        drawTintedSprite(
            graphics, atlas, WorldCombatVfxSprites.OPTICAL_FLARE,
            noseX, noseY, flareSz, flareSz, angleDeg,
            0.60f, 1.00f, 0.76f,
            alpha = if (isHeavy) 0.88f else 0.78f,
        )
        paint.setColorFilter(null)
    }

    // -------------------------------------------------------------------------
    // 4. Unified Fluid Flamethrower Jet (`flameWeapon` / `spawnFireOnHit`)
    // -------------------------------------------------------------------------

    private fun drawUnifiedFlamethrowerJet(
        proj: Projectile,
        graphics: GraphicsEngine,
        atlas: BitmapOrTexture,
        camX: Float,
        camY: Float,
    ) {
        val sx = proj.x - camX
        val sy = proj.y - camY - proj.height
        val dirRad = resolveProjectileDirectionRad(proj)
        val angleDeg = dirRad * RAD_TO_DEG + 90f

        val ageT = (proj.timeAlive / 52f).coerceIn(0f, 1f)
        val sizeBase = (proj.drawSize.coerceIn(0.45f, 1.6f) * 0.65f + 0.55f)
        val phase = ((proj.id * 37L) and 255L).toFloat() * 0.25f + WorldCombatParticles.currentVisualTime() * 8f

        // Smooth progression: tight hot pressurized ignition jet -> expanding turbulent burning napalm plume.
        val plumeW = lerp(9.5f, 22.5f, ageT) * sizeBase
        val plumeH = lerp(13.5f, 23.0f, ageT) * sizeBase
        val fadeIn = (proj.timeAlive / 4.5f).coerceIn(0.25f, 1f)
        val fadeOut = (1f - ((ageT - 0.62f) / 0.38f).coerceIn(0f, 1f))
        val alpha = (fadeIn * fadeOut * 0.90f).coerceIn(0.08f, 0.92f)

        // Subtle warm thermal glow backing (cohesive with HD flame.png & fire.png).
        drawTintedSprite(
            graphics, atlas, WorldCombatVfxSprites.SOFT_GLOW,
            sx, sy, plumeW * 1.35f, plumeW * 1.35f, 0f,
            1.00f, lerp(0.56f, 0.26f, ageT), 0.06f,
            alpha = alpha * 0.34f,
        )

        // Smooth cross-fade from pressurized directional flame tongue into rolling turbulent flame plume.
        if (ageT < 0.55f) {
            val tongueBlend = 1f - ((ageT - 0.25f) / 0.30f).coerceIn(0f, 1f)
            drawUntintedSprite(
                graphics, atlas, WorldCombatVfxSprites.FLAME_TONGUE,
                sx, sy, plumeW * 0.92f, plumeH * 1.18f, angleDeg + sin(phase) * 7f,
                alpha = alpha * tongueBlend,
            )
        }
        if (ageT > 0.25f) {
            val plumeBlend = ((ageT - 0.25f) / 0.30f).coerceIn(0f, 1f)
            val spinDeg = ((proj.id * 53L) % 360L).toFloat() + proj.timeAlive * (if ((proj.id and 1L) == 0L) 3.4f else -3.4f)
            drawUntintedSprite(
                graphics, atlas, WorldCombatVfxSprites.FLAME_PLUME,
                sx, sy, plumeW, plumeW, spinDeg,
                alpha = alpha * 0.94f * plumeBlend,
            )
        }
        paint.setColorFilter(null)
    }

    // -------------------------------------------------------------------------
    // 5. Upgraded Ballistic Tracer Shells (HeavyTank, GunShip, bare-dot cannons)
    // -------------------------------------------------------------------------

    private fun drawUpgradedTracerShell(
        proj: Projectile,
        graphics: GraphicsEngine,
        atlas: BitmapOrTexture,
        camX: Float,
        camY: Float,
    ) {
        val sx = proj.x - camX
        val syGround = proj.y - camY
        val sy = syGround - proj.height
        val dirRad = resolveProjectileDirectionRad(proj)
        val dirX = cos(dirRad)
        val dirY = sin(dirRad)
        val angleDeg = dirRad * RAD_TO_DEG + 90f

        val src = proj.sourceUnit
        val isHeavyTankShell = src is HeavyTank || (proj.largeHitEffect && proj.drawSize >= 1.8f)
        val isGunShipRound = src is GunShip

        // Exotic custom mod bullet colors (blue/cyan/purple) keep their exact hue via sleek luminous dart.
        val exoticHue = !isHeavyTankShell && !isGunShipRound &&
            (isBlueOrCyanTint(proj.color) || isPurpleOrMagentaTint(proj.color) || isGreenTint(proj.color))

        val shellW: Float
        val shellH: Float
        when {
            isHeavyTankShell -> {
                shellW = 6.2f
                shellH = 16.5f
            }
            isGunShipRound -> {
                shellW = 4.9f
                shellH = 14.2f
            }
            else -> {
                val ds = proj.drawSize.coerceIn(0.8f, 3.0f)
                shellW = (2.8f + ds * 1.35f).coerceIn(3.4f, 6.6f)
                shellH = shellW * 2.55f
            }
        }

        // Crisp ground shadow when airborne.
        if (proj.height > 0.5f && proj.drawShadow) {
            drawUntintedSprite(
                graphics, atlas, WorldCombatVfxSprites.CASING_SHADOW,
                sx, syGround, shellH * 0.55f, shellW * 0.65f, angleDeg - 90f,
                alpha = 0.40f,
            )
        }

        val cx = sx - dirX * (shellH * 0.22f)
        val cy = sy - dirY * (shellH * 0.22f)

        if (exoticHue) {
            extractRgb(proj.color)
            val r = tmpR; val g = tmpG; val b = tmpB
            drawTintedSprite(
                graphics, atlas, WorldCombatVfxSprites.LASER_BEAM_CORE,
                cx, cy, shellW * 1.15f, shellH, angleDeg,
                r, g, b, alpha = 0.72f,
            )
            drawUntintedSprite(
                graphics, atlas, WorldCombatVfxSprites.LASER_BEAM_CORE,
                cx, cy, shellW * 0.36f, shellH * 0.78f, angleDeg,
                alpha = 0.94f,
            )
        } else {
            // Subtle warm atmospheric tracer glint (restrained so units stay readable).
            drawTintedSprite(
                graphics, atlas, WorldCombatVfxSprites.SOFT_GLOW,
                sx, sy, shellW * 1.85f, shellW * 1.85f, 0f,
                1.00f, if (isGunShipRound) 0.78f else 0.64f, 0.20f,
                alpha = if (isHeavyTankShell) 0.36f else 0.28f,
            )
            // Realistic steel/brass APHE tracer shell sprite.
            drawUntintedSprite(
                graphics, atlas, WorldCombatVfxSprites.TRACER_SHELL,
                cx, cy, shellW, shellH, angleDeg,
                alpha = 0.96f,
            )
        }
        paint.setColorFilter(null)
    }

    // -------------------------------------------------------------------------
    // Orientation, Color & Centered Drawing Helpers
    // -------------------------------------------------------------------------

    /**
     * Resolves the projectile's true travel direction in radians (`0 = +X right`, `+PI/2 = +Y down`,
     * `-PI/2 = -Y up`). Vanilla `Projectile.drawAngle` is ALREADY stored in standard screen degrees
     * (`atan2(dy, dx)` in degrees; `GameUtils.drawRotatedImage` adds `+90°` for UP-pointing sprites),
     * so it must NEVER have `90°` subtracted.
     */
    internal fun resolveProjectileDirectionRad(proj: Projectile): Float {
        if (proj.drawAngleInitialized && proj.drawAngle.isFinite()) {
            return proj.drawAngle * DEG_TO_RAD
        }
        val vx = proj.speedX
        val vy = proj.speedY
        if (vx * vx + vy * vy > 0.0025f) {
            return atan2(vy, vx)
        }
        val target = proj.targetUnit
        if (target != null && !target.dead) {
            val dx = (target.x + proj.targetX) - proj.x
            val dy = (target.y + proj.targetY) - proj.y
            if (dx * dx + dy * dy > 1f) {
                return atan2(dy, dx)
            }
        }
        if (proj.hasStaticTarget) {
            val dx = (proj.staticTargetX + proj.targetX) - proj.x
            val dy = (proj.staticTargetY + proj.targetY) - proj.y
            if (dx * dx + dy * dy > 1f) {
                return atan2(dy, dx)
            }
        }
        if (proj.angle.isFinite()) {
            return proj.angle * DEG_TO_RAD
        }
        return 0f
    }

    private fun drawUntintedSprite(
        graphics: GraphicsEngine,
        atlas: BitmapOrTexture,
        src: Rect,
        cx: Float,
        cy: Float,
        w: Float,
        h: Float,
        angleDeg: Float,
        alpha: Float,
    ) {
        val alphaByte = (alpha.coerceIn(0f, 1f) * 255f).toInt()
        if (alphaByte < 3) return
        paint.setColorFilter(null)
        paint.setARGB(alphaByte, 255, 255, 255)
        drawCentered(graphics, atlas, src, cx, cy, w, h, angleDeg)
    }

    private fun drawTintedSprite(
        graphics: GraphicsEngine,
        atlas: BitmapOrTexture,
        src: Rect,
        cx: Float,
        cy: Float,
        w: Float,
        h: Float,
        angleDeg: Float,
        r: Float,
        g: Float,
        b: Float,
        alpha: Float,
    ) {
        val alphaByte = (alpha.coerceIn(0f, 1f) * 255f).toInt()
        if (alphaByte < 3) return
        paint.setColorFilter(getTintFilter(r, g, b))
        paint.setARGB(alphaByte, 255, 255, 255)
        drawCentered(graphics, atlas, src, cx, cy, w, h, angleDeg)
    }

    private fun drawCentered(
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
            graphics.drawImage(atlas, src, drawDest, paint)
            graphics.restoreMatrix()
        } else {
            graphics.drawImage(atlas, src, drawDest, paint)
        }
    }

    private fun getTintFilter(r: Float, g: Float, b: Float): ColorFilter? {
        val r5 = (r.coerceIn(0f, 1f) * 31f + 0.5f).toInt()
        val g5 = (g.coerceIn(0f, 1f) * 31f + 0.5f).toInt()
        val b5 = (b.coerceIn(0f, 1f) * 31f + 0.5f).toInt()
        if (r5 == 31 && g5 == 31 && b5 == 31) return null
        val key = (r5 shl 10) or (g5 shl 5) or b5
        val slot = (key * 2654435761L).toInt() ushr 25
        if (filterKeys[slot] == key) {
            filterValues[slot]?.let { return it }
        }
        val mul = (0xFF shl 24) or ((r5 * 255 / 31) shl 16) or ((g5 * 255 / 31) shl 8) or (b5 * 255 / 31)
        val created = LightingColorFilter(mul, 0)
        filterKeys[slot] = key
        filterValues[slot] = created
        return created
    }

    private fun isDistinctColor(argb: Int): Boolean {
        val a = (argb ushr 24) and 0xFF
        if (a < 24) return false
        val r = ((argb ushr 16) and 0xFF) / 255f
        val g = ((argb ushr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        val maxC = maxOf(r, g, b)
        val minC = minOf(r, g, b)
        return maxC > 0.25f && (maxC - minC) > 0.18f
    }

    internal fun isBlueOrCyanTint(argb: Int): Boolean {
        val a = (argb ushr 24) and 0xFF
        if (a < 24) return false
        val r = ((argb ushr 16) and 0xFF) / 255f
        val g = ((argb ushr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        return b > 0.52f && b > r + 0.18f && g >= r * 0.85f
    }

    /**
     * Stricter luminous electric-blue/cyan check for projectile color heuristics: matches bright
     * plasma/energy blues (`#46ebff`, `#63e6e8`, `#42f2f5`, `#2090ff`) while rejecting dark navy
     * torpedoes (`#1E1E96`), muted violet/lavender (`#BB99DD`), and neutral white/gray (`#EEEEEE`).
     */
    internal fun isLuminousBlueOrCyanTint(argb: Int): Boolean {
        val a = (argb ushr 24) and 0xFF
        if (a < 24) return false
        val r = ((argb ushr 16) and 0xFF) / 255f
        val g = ((argb ushr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        return b > 0.72f && b > r + 0.22f && g >= r * 0.88f && (g > 0.42f || b > 0.88f)
    }

    /** Identifies explicit warm yellow/gold/orange/amber ordnance glow (`#ffe92b`, `#ffc600`, `#e0ac63`, `#e89263`). */
    private fun isWarmTint(argb: Int): Boolean {
        if (argb == -1 || argb == 0) return false
        val a = (argb ushr 24) and 0xFF
        if (a < 24) return false
        val r = ((argb ushr 16) and 0xFF) / 255f
        val g = ((argb ushr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        return r > 0.72f && r > b + 0.22f && g > 0.28f && g >= b
    }

    internal fun isGreenTint(argb: Int): Boolean {
        val a = (argb ushr 24) and 0xFF
        if (a < 24) return false
        val r = ((argb ushr 16) and 0xFF) / 255f
        val g = ((argb ushr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        return g > 0.55f && g > r + 0.16f && g > b + 0.14f
    }

    private fun isPurpleOrMagentaTint(argb: Int): Boolean {
        val a = (argb ushr 24) and 0xFF
        if (a < 24) return false
        val r = ((argb ushr 16) and 0xFF) / 255f
        val g = ((argb ushr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        return r > 0.48f && b > 0.48f && g < minOf(r, b) - 0.18f
    }

    private fun extractRgb(argb: Int) {
        tmpR = ((argb ushr 16) and 0xFF) / 255f
        tmpG = ((argb ushr 8) and 0xFF) / 255f
        tmpB = (argb and 0xFF) / 255f
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t
}
