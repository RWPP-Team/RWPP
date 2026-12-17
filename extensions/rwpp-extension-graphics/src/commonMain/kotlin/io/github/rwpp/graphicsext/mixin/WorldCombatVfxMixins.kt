/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.graphicsext.mixin

import android.graphics.LightingColorFilter
import com.corrodinggames.rts.game.Projectile
import com.corrodinggames.rts.game.units.BuilderInterface
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.Unit
import com.corrodinggames.rts.game.units.buildings.Building
import com.corrodinggames.rts.game.units.custom.CustomUnit
import com.corrodinggames.rts.game.units.land.ExperimentalHoverTank
import com.corrodinggames.rts.game.units.land.HeavyHoverTank
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.effects.EffectObject
import io.github.rwpp.graphicsext.lighting.WorldBuildBeamRenderer
import io.github.rwpp.graphicsext.lighting.WorldCombatParticles
import io.github.rwpp.graphicsext.lighting.WorldFactoryAnimations
import io.github.rwpp.graphicsext.lighting.WorldGraphicsEnhancements
import io.github.rwpp.graphicsext.lighting.WorldLaserDefenceVfx
import io.github.rwpp.graphicsext.lighting.WorldProjectileVfxRenderer
import io.github.rwpp.graphicsext.lighting.WorldShieldRippleRenderer
import io.github.rwpp.graphicsext.lighting.WorldTurretHeatRenderer
import io.github.rwpp.graphicsext.lighting.WorldUnitAmbientDetailsRenderer
import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.At
import kim.der.relaycn.asm.api.annotation.CallbackInfo
import kim.der.relaycn.asm.api.annotation.InjectionPoint
import kim.der.relaycn.asm.api.annotation.Operation
import kim.der.relaycn.asm.api.annotation.WrapMethod
import kim.der.relaycn.asm.api.annotation.WrapOperation

/**
 * Replaces bare-dot shells (HeavyTank, GunShip, cannons), HoverTank/HeavyHoverTank plasma blobs,
 * LaserTank/ExperimentalHoverTank flat line beams, and static flamethrower frames with upgraded
 * procedural combat visuals (zero simulation mutation).
 */
@AsmMixin("com/corrodinggames/rts/game/Projectile")
object WorldProjectileVfxMixin {
    @AsmInject(method = "draw(F)Z", target = InjectionPoint.HEAD, cancellable = true, require = 1)
    fun drawEnhancedProjectile(callback: CallbackInfo, self: Any, frameDelta: Float) {
        val handled = WorldProjectileVfxRenderer.tryDrawProjectile(self as Projectile, frameDelta)
        if (handled != null) {
            callback.setReturnValue(handled)
        }
    }

    /**
     * Captures the active firing turret index for Java units that call `Projectile.createProjectile`
     * directly (without `turretNumber`), storing the mapping client-side without mutating game state.
     */
    @WrapMethod(
        method = "createProjectile(Lcom/corrodinggames/rts/game/units/Unit;FF)Lcom/corrodinggames/rts/game/Projectile;",
        require = 1,
    )
    fun captureCreatedProjectileTurret(
        source: Any?,
        x: Float,
        y: Float,
        original: Operation<Any?>,
    ): Any? {
        val created = original.call(source, x, y)
        if (created is Projectile && source is OrderableUnit) {
            WorldTurretHeatRenderer.onProjectileCreated(created, source)
        }
        return created
    }
}

/**
 * Suppresses mismatched native orange explosion sprites (`explode_big`, `explode_bits`,
 * `explode_big2`) at blue plasma, green hover-laser, or lightning impacts so only our
 * color-matched energy detonations appear; suppresses raw vanilla pixel-art `lightning_shock.png`
 * strips (Mammoth Tank, Tesla Mech, Lightning Turrets, Amphibious Jet) so our high-resolution
 * procedural electric-arc detonations replace them cleanly; and recolors HeavyHoverTank's native
 * red `light_50` muzzle/bolt aura to matching emerald laser green.
 */
@AsmMixin("com/corrodinggames/rts/gameFramework/effects/EffectObject")
object WorldChromaticExplosionEffectMixin {
    private const val HOVER_LASER_GREEN_ARGB = 0xFF2EFF78.toInt()
    private val hoverLaserGreenFilter by lazy { LightingColorFilter(HOVER_LASER_GREEN_ARGB, 0) }

    @AsmInject(
        method = "draw(Lcom/corrodinggames/rts/gameFramework/GameEngine;Z)Z",
        target = InjectionPoint.HEAD,
        cancellable = true,
        require = 1,
    )
    fun suppressMismatchedOrangeExplosion(callback: CallbackInfo, self: Any, engine: Any, shadowPass: Boolean) {
        if (shadowPass) return
        val fx = self as EffectObject
        if (WorldGraphicsEnhancements.isEnhancedWorldRenderingEnabled() &&
            WorldGraphicsEnhancements.combatParticlesEnabled() &&
            WorldCombatParticles.isLightningShockEffect(fx)
        ) {
            callback.setReturnValue(true)
            return
        }
        val strip = fx.stripIndex
        if (strip == 2) {
            if (WorldGraphicsEnhancements.isEnhancedWorldRenderingEnabled() &&
                WorldGraphicsEnhancements.combatParticlesEnabled()
            ) {
                val attached = fx.attachedTo
                val isHeavyHoverGlow = attached is HeavyHoverTank ||
                    (attached is Projectile && attached.sourceUnit is HeavyHoverTank)
                if (isHeavyHoverGlow && !WorldProjectileVfxRenderer.isGreenTint(fx.color)) {
                    fx.color = HOVER_LASER_GREEN_ARGB
                    fx.lightingColorFilter = hoverLaserGreenFilter
                }
            }
            return
        }
        if (strip != 1 && strip != 12 && strip != 13 && strip != 14) return
        val attached = fx.attachedTo
        val wx = if (attached != null) fx.x + attached.x else fx.x
        val wy = if (attached != null) fx.y + attached.y else fx.y
        if (WorldCombatParticles.shouldSuppressOrangeExplosionAt(wx, wy, fx.color)) {
            callback.setReturnValue(true)
        }
    }
}

/**
 * Feeds active thermal heat-haze normal-map distortion puffs (flamethrowers, fires, superheated
 * gun barrels, sustained energy beams) directly into the native `layer3` displacement pass on both
 * Desktop and Android.
 */
@AsmMixin("com/corrodinggames/rts/gameFramework/effects/EffectEngine")
object WorldHeatShimmerLayerMixin {
    @WrapMethod(method = "drawEffectsForLayer(FI)I", require = 1)
    fun drawDisplacementWithHeatShimmer(frameDelta: Float, layer: Int, original: Operation<Int>): Int {
        var count = original.call(frameDelta, layer)
        if (layer == EffectObject.layer3 && WorldCombatParticles.hasActiveHeatShimmers()) {
            val engine = GameEngine.getInstance()
            if (engine != null) {
                count += WorldCombatParticles.drawHeatShimmerDisplacement(engine, frameDelta)
            }
        }
        return count
    }

    @WrapMethod(
        method = "spawnLineEffect(FFFFFF)Lcom/corrodinggames/rts/gameFramework/effects/EffectObject;",
        require = 1,
    )
    fun upgradeLaserDefenceInterceptLine(
        x1: Float,
        y1: Float,
        z1: Float,
        x2: Float,
        y2: Float,
        z2: Float,
        original: Operation<Any?>,
    ): Any? {
        val spawned = original.call(x1, y1, z1, x2, y2, z2)
        if (WorldLaserDefenceVfx.isInsideInterceptCall()) {
            WorldLaserDefenceVfx.onInterceptLineSpawned(x1, y1, z1, x2, y2, z2, spawned as? EffectObject)
        }
        return spawned
    }
}

/**
 * Scopes `LaserDefence.tryInterceptProjectile` calls so `EffectEngine.spawnLineEffect` upgrades
 * point-defense intercept beams (both `LaserDefence` buildings and `modularSpider_laserdefense`)
 * into high-definition layered ruby-crimson beams with optical flare & vaporization rings.
 */
@AsmMixin("com/corrodinggames/rts/game/units/buildings/LaserDefence")
object WorldLaserDefenceInterceptMixin {
    @AsmInject(
        method = "tryInterceptProjectile(Lcom/corrodinggames/rts/game/units/OrderableUnit;FFFFF)Z",
        target = InjectionPoint.HEAD,
        require = 1,
    )
    fun enterLaserDefenceIntercept(
        callback: CallbackInfo,
        unit: Any,
        x: Float,
        y: Float,
        z: Float,
        range: Float,
        energyCost: Float,
    ) {
        WorldLaserDefenceVfx.beginInterceptCall()
    }

    @AsmInject(
        method = "tryInterceptProjectile(Lcom/corrodinggames/rts/game/units/OrderableUnit;FFFFF)Z",
        target = InjectionPoint.RETURN,
        require = 1,
    )
    fun exitLaserDefenceIntercept(
        callback: CallbackInfo,
        unit: Any,
        x: Float,
        y: Float,
        z: Float,
        range: Float,
        energyCost: Float,
    ) {
        WorldLaserDefenceVfx.endInterceptCall()
    }
}

/**
 * Adds original animated hydraulic sliding blast doors, interior hangar work-lights, welding
 * sparks, and steam puffs to vanilla Java factories ([LandFactory], [ExperimentalLandFactory],
 * [SeaFactory], [AirFactory]).
 *
 * [LandFactory], [ExperimentalLandFactory], and [SeaFactory] doors render during the under-unit
 * `PENDING_d_float(F)` pass so exiting units cleanly pass OVER the blast gates and UNDER the
 * factory archway roof/piers; [AirFactory] (renderOrder = 1) renders its recessed flight-deck
 * shutters on `draw(F)` RETURN strictly beneath flying aircraft (renderOrder = 3/4).
 */
@AsmMixin("com/corrodinggames/rts/game/units/buildings/Building")
object WorldFactoryDoorBuildingMixin {
    @AsmInject(method = "PENDING_d_float(F)V", target = InjectionPoint.RETURN, require = 1)
    fun drawFactoryDoorsUnderUnits(callback: CallbackInfo, self: Any, frameDelta: Float) {
        WorldFactoryAnimations.onBuildingUnderPass(self as Building, frameDelta)
    }

    @AsmInject(method = "draw(F)Z", target = InjectionPoint.RETURN, require = 1)
    fun drawAirFactoryDeckShutters(callback: CallbackInfo, self: Any, frameDelta: Float) {
        val building = self as Building
        WorldFactoryAnimations.onAfterBuildingDraw(building, frameDelta)
        WorldUnitAmbientDetailsRenderer.onBuildingOverlay(building)
    }
}

/**
 * Gives `mechFactory` / `mechFactoryT2` full animated twin sliding armored hangar blast doors and
 * warm recessed interior hangar work-light strictly on the under-unit `PENDING_d_float(F)` pass
 * (so exiting mechs pass cleanly OVER the doors and UNDER `mechFactoryTop`), renders body-baked
 * MDT barrel heat overlays on fixed-barrel custom units, and renders ambient rotors/plumes/LEDs.
 */
@AsmMixin("com/corrodinggames/rts/game/units/custom/CustomUnit")
object WorldFactoryDoorCustomUnitMixin {
    @AsmInject(method = "PENDING_d_float(F)V", target = InjectionPoint.RETURN, require = 1)
    fun drawMechFactoryDoorsUnderUnits(callback: CallbackInfo, self: Any, frameDelta: Float) {
        WorldFactoryAnimations.onCustomUnitUnderPass(self as CustomUnit, frameDelta)
    }

    @AsmInject(method = "draw(F)Z", target = InjectionPoint.RETURN, require = 1)
    fun drawCustomUnitFixedBodyHeat(callback: CallbackInfo, self: Any, frameDelta: Float) {
        val custom = self as CustomUnit
        WorldShieldRippleRenderer.onAfterCustomUnitDraw(custom)
        WorldTurretHeatRenderer.drawFixedBodyHeatOverlay(custom)
        WorldUnitAmbientDetailsRenderer.onCustomUnitOverlay(custom)
    }
}

/**
 * Captures exact incoming projectile / attacker hit direction inside `Unit.damage` whenever an
 * active energy shield absorbs damage (read-only, zero simulation mutation) so geodesic ripples
 * originate at the real struck spot on the shield dome.
 */
@AsmMixin("com/corrodinggames/rts/game/units/Unit")
object WorldShieldDamageHookMixin {
    @AsmInject(
        method = "damage(Lcom/corrodinggames/rts/game/units/Unit;FLcom/corrodinggames/rts/game/Projectile;)F",
        target = InjectionPoint.HEAD,
        require = 1,
    )
    fun onUnitShieldDamage(
        callback: CallbackInfo,
        self: Any,
        attacker: Any?,
        amount: Float,
        proj: Any?,
    ) {
        WorldShieldRippleRenderer.onUnitBeforeDamage(self as Unit, attacker as? Unit, amount, proj as? Projectile)
    }
}

/**
 * Draws oval-clipped geodesic shield impact ripples strictly inside `ExperimentalHoverTank`'s
 * rotated hull shield on its exact native shield draw layer.
 */
@AsmMixin("com/corrodinggames/rts/game/units/land/ExperimentalHoverTank")
object WorldExperimentalHoverTankShieldMixin {
    @AsmInject(method = "draw(F)Z", target = InjectionPoint.RETURN, require = 1)
    fun drawExperimentalHoverTankShieldRipple(callback: CallbackInfo, self: Any, frameDelta: Float) {
        WorldShieldRippleRenderer.onAfterExperimentalHoverTankDraw(self as ExperimentalHoverTank)
    }
}

/**
 * Suppresses vanilla `mechFactory` `[arm_1]` (`mechFactoryDoor.png`) drawn during `CustomUnit.draw`
 * at `renderOrder = 3` while our under-unit twin sliding hydraulic doors are active, preventing
 * double doors and `renderOrder = 3` clipping over exiting mechs. Also draws under-body leg
 * overlays (such as `experimentalGunship` swivel turbines) immediately after `LegManager.draw`
 * finishes the under-body pass so retracting turbines tuck cleanly beneath the ship's hull.
 */
@AsmMixin("com/corrodinggames/rts/game/units/custom/components/LegManager")
object WorldMechFactoryNativeDoorSuppressMixin {
    @AsmInject(
        method = "draw(Lcom/corrodinggames/rts/game/units/custom/CustomUnit;FZZ)V",
        target = InjectionPoint.HEAD,
        cancellable = true,
        require = 1,
    )
    fun suppressNativeMechFactoryDoor(
        callback: CallbackInfo,
        unit: Any,
        frameDelta: Float,
        drawOnTop: Boolean,
        shadowPass: Boolean,
    ) {
        if (WorldFactoryAnimations.shouldSuppressNativeMechFactoryDoor(unit as CustomUnit)) {
            callback.cancel()
        }
    }

    @AsmInject(
        method = "draw(Lcom/corrodinggames/rts/game/units/custom/CustomUnit;FZZ)V",
        target = InjectionPoint.RETURN,
        require = 1,
    )
    fun drawUnderBodyLegOverlays(
        callback: CallbackInfo,
        unit: Any,
        frameDelta: Float,
        drawOnTop: Boolean,
        underAllUnits: Boolean,
    ) {
        if (!drawOnTop && !underAllUnits) {
            WorldUnitAmbientDetailsRenderer.onAfterCustomUnitLegsUnderBody(unit as CustomUnit)
        }
    }
}

/**
 * Renders shape-exact Mindustry-style per-turret `-heat` overlays directly onto rotatable turrets
 * inside `GameUtils.drawTurret(OrderableUnit, int)`, matching live turret recoil, scale, and
 * rotation 1:1 while ramping progressively with firing heat and charging warmup progress.
 */
@AsmMixin("com/corrodinggames/rts/gameFramework/utility/GameUtils")
object WorldTurretHeatMixin {
    @AsmInject(
        method = "drawTurret(Lcom/corrodinggames/rts/game/units/OrderableUnit;I)V",
        target = InjectionPoint.RETURN,
        require = 1,
    )
    fun drawTurretHeat(callback: CallbackInfo, unit: Any, turretIndex: Int) {
        WorldTurretHeatRenderer.drawTurretHeatOverlay(unit as OrderableUnit, turretIndex)
    }
}

/**
 * Renders shape-exact Mindustry-style `-heat` overlays on vanilla Java building turrets
 * (`TurretGunT1/T2/T3`, `TurretArtillery`, `TurretFlamethrower`, `AntiAirTurret`), which draw
 * their rotating top directly in `Turret.drawTurretTop()` instead of `GameUtils.drawTurret()`.
 */
@AsmMixin("com/corrodinggames/rts/game/units/buildings/turrets/Turret")
object WorldBuildingTurretHeatMixin {
    @AsmInject(method = "drawTurretTop()V", target = InjectionPoint.RETURN, require = 1)
    fun drawBuildingTurretHeat(callback: CallbackInfo, self: Any) {
        WorldTurretHeatRenderer.drawBuildingTurretHeatOverlay(self as OrderableUnit)
    }
}

/**
 * Renders body-baked shape-exact MDT `-heat` overlays on fixed-barrel Java units (ArtilleryTank,
 * HoverTank, HeavyHoverTank) immediately after `OrderableUnit.draw(F)Z`, and tracks active
 * `tryFireTurret -> fireTurret` turret index scopes (read-only) for per-turret heat attribution.
 */
@AsmMixin("com/corrodinggames/rts/game/units/OrderableUnit")
object WorldFixedBodyHeatOrderableUnitMixin {
    @AsmInject(method = "draw(F)Z", target = InjectionPoint.RETURN, require = 1)
    fun drawFixedBodyHeat(callback: CallbackInfo, self: Any, frameDelta: Float) {
        val unit = self as OrderableUnit
        WorldTurretHeatRenderer.drawFixedBodyHeatOverlay(unit)
        WorldUnitAmbientDetailsRenderer.onOrderableUnitOverlay(unit)
    }

    @JvmStatic
    @WrapOperation(
        method = "tryFireTurret(FLcom/corrodinggames/rts/game/units/Unit;I)Z",
        at = At(
            InjectionPoint.INVOKE,
            target = "com/corrodinggames/rts/game/units/OrderableUnit.fireTurret(Lcom/corrodinggames/rts/game/units/Unit;I)V",
        ),
        require = 1,
    )
    fun captureFiringTurretScope(
        unit: Any,
        target: Any?,
        turretIndex: Int,
        original: Operation<Unit>,
    ) {
        val orderable = unit as OrderableUnit
        WorldTurretHeatRenderer.beginFiringTurretScope(orderable.id, turretIndex)
        try {
            original.call(unit, target, turretIndex)
        } finally {
            WorldTurretHeatRenderer.endFiringTurretScope()
        }
    }
}

/**
 * Replaces vanilla flat-line `Builder.drawWorkBeams` (shared by Builder, BuilderShip, RepairBay,
 * and CustomUnit engineers/spiders/gunships/command centers) with multi-layered flowing sci-fi
 * construction, repair, and reclaim nano-beams.
 */
@AsmMixin("com/corrodinggames/rts/game/units/land/Builder")
object WorldBuildBeamMixin {
    @AsmInject(
        method = "drawWorkBeams(FLcom/corrodinggames/rts/game/units/BuilderInterface;)V",
        target = InjectionPoint.HEAD,
        cancellable = true,
        require = 1,
    )
    fun drawEnhancedWorkBeams(callback: CallbackInfo, frameDelta: Float, builder: Any) {
        if (WorldBuildBeamRenderer.tryDrawWorkBeams(builder as BuilderInterface)) {
            callback.cancel()
        }
    }
}
