/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphicsext.lighting

import com.corrodinggames.rts.game.Projectile
import com.corrodinggames.rts.game.ProjectileMetadata
import com.corrodinggames.rts.game.RWGameEngine
import com.corrodinggames.rts.game.units.UnitTurretInstance
import com.corrodinggames.rts.game.units.buildings.turrets.AntiAirTurret
import com.corrodinggames.rts.game.units.buildings.turrets.Turret as BuildingTurret
import com.corrodinggames.rts.game.units.custom.CustomUnit
import com.corrodinggames.rts.game.units.custom.CustomUnitMetadata
import com.corrodinggames.rts.game.units.custom.Turret as CustomTurretTemplate
import com.corrodinggames.rts.game.units.custom.logicBooleans.LogicBoolean
import com.corrodinggames.rts.game.units.land.ArtilleryTank
import com.corrodinggames.rts.game.units.land.ExperimentalHoverTank
import com.corrodinggames.rts.game.units.land.ExperimentalTank
import com.corrodinggames.rts.game.units.land.HeavyTank
import com.corrodinggames.rts.game.units.land.LaserTank
import com.corrodinggames.rts.game.units.land.MammothTank
import com.corrodinggames.rts.game.units.land.MegaTank
import com.corrodinggames.rts.game.units.water.BattleShip
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.render.BitmapOrTexture
import sun.misc.Unsafe
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WorldTurretHeatAttributionTest {
    private val unsafe: Unsafe = Unsafe::class.java.getDeclaredField("theUnsafe").apply {
        isAccessible = true
    }.get(null) as Unsafe

    private val engineField = GameEngine::class.java.getDeclaredField("al").apply {
        isAccessible = true
    }
    private var previousEngine: Any? = null

    @BeforeTest
    fun setUp() {
        previousEngine = engineField.get(null)
        if (previousEngine == null) {
            engineField.set(null, unsafe.allocateInstance(RWGameEngine::class.java))
        }
        WorldTurretHeatRenderer.clear()
    }

    @AfterTest
    fun tearDown() {
        WorldTurretHeatRenderer.clear()
        engineField.set(null, previousEngine)
    }

    @Test
    fun negativeTurretIndicesAreRejectedAndNeverBleedIntoTurretZero() {
        WorldTurretHeatRenderer.enqueueShotHeat(unitId = 1001L, turretIdx = -1, heatAdd = 0.7f, cooldownSec = 2.0f)
        WorldTurretHeatRenderer.drainPendingForTesting(now = 1.0f)
        assertEquals(0f, WorldTurretHeatRenderer.queryFiringHeat(1001L, 0))
        assertEquals(0f, WorldTurretHeatRenderer.queryFiringHeat(1001L, -1))

        WorldTurretHeatRenderer.applyShotHeatOnRenderThread(unitId = 1001L, turretIdx = -1, heatAdd = 0.7f, coolRate = 1.0f, now = 1.0f)
        assertEquals(0f, WorldTurretHeatRenderer.queryFiringHeat(1001L, 0))
    }

    @Test
    fun carrierStyleMultiWeaponCustomUnitAttributesEachWeaponCorrectly() {
        // Mirrors Experiemental_carrier.ini layout:
        // [0] flakPivotPoint (visible, canShoot=false)
        // [1] leftMissilePod (invisible, attachedTo=0)
        // [2] rightMissilePod (invisible, attachedTo=0, linkDelayWithTurret=1, warmup=55)
        // [3] torpedos (invisible, unattached)
        // [4] plasma1 (visible secondary turret)
        // [5] plasma2 (visible secondary turret)
        // [6] laserDefence (invisible, canShoot=false)
        // [7] antiNuke (invisible, canShoot=false)
        // [8] repairTurret (invisible, canShoot=false, warmup=30)
        val defaultTurretTex = BitmapOrTexture()
        val flakTex = BitmapOrTexture()
        val plasmaTex = BitmapOrTexture()
        val leftPod = CustomTurretTemplate().apply {
            canAttack = true
            invisible = LogicBoolean.trueBoolean
            attachedToTurretIndex = 0
            linkedTurretIndex = 0
            warmup = 0f
        }
        val templates = arrayOf(
            CustomTurretTemplate().apply {
                canAttack = false
                image = flakTex
            },
            leftPod,
            CustomTurretTemplate().apply {
                canAttack = true
                invisible = LogicBoolean.trueBoolean
                attachedToTurretIndex = 0
                linkedTurretIndex = 0
                linkDelayWithTurret = leftPod
                warmup = 55f
            },
            CustomTurretTemplate().apply {
                canAttack = true
                invisible = LogicBoolean.trueBoolean
            },
            CustomTurretTemplate().apply {
                canAttack = true
                image = plasmaTex
            },
            CustomTurretTemplate().apply {
                canAttack = true
                image = plasmaTex
            },
            CustomTurretTemplate().apply {
                canAttack = false
                invisible = LogicBoolean.trueBoolean
            },
            CustomTurretTemplate().apply {
                canAttack = false
                invisible = LogicBoolean.trueBoolean
            },
            CustomTurretTemplate().apply {
                canAttack = false
                invisible = LogicBoolean.trueBoolean
                warmup = 30f
            },
        )
        // Even with non-null default meta.image_turret (just like Experiemental_carrier.ini),
        // invisible:true turrets must return null from getTurretImage() and resolve accurately.
        val carrier = allocateCustomUnit(id = 4200L, templates = templates, defaultTurretImage = defaultTurretTex)

        // Secondary plasma turret [4] fires a normal projectile (turretNumber=4, parentTurretNumber=-1).
        val plasmaShot = Projectile(true).apply {
            id = 70001L
            turretNumber = 4
            parentTurretNumber = -1
        }
        val rawPlasma = WorldTurretHeatRenderer.resolveAuthoritativeTurretIndex(plasmaShot, carrier)
        assertEquals(4, rawPlasma)
        val heatPlasma = WorldTurretHeatRenderer.resolveHeatTargetTurretIndex(carrier, rawPlasma)
        assertEquals(4, heatPlasma)

        WorldTurretHeatRenderer.enqueueShotHeat(carrier.id, heatPlasma, heatAdd = 0.55f, cooldownSec = 2.2f)
        WorldTurretHeatRenderer.drainPendingForTesting(now = 1.0f)

        // Plasma [4] heats up; AA flak gun [0] and sibling plasma [5] remain completely cold!
        assertTrue(WorldTurretHeatRenderer.computeEffectiveTurretHeat(carrier, 4) > 0.5f)
        assertEquals(0f, WorldTurretHeatRenderer.computeEffectiveTurretHeat(carrier, 0))
        assertEquals(0f, WorldTurretHeatRenderer.computeEffectiveTurretHeat(carrier, 5))

        // Unattributed projectile (turretNumber=-1, parentTurretNumber=-1) must NOT coerce to turret 0.
        val orphanProj = Projectile(true).apply {
            id = 70002L
            turretNumber = -1
            parentTurretNumber = -1
        }
        assertEquals(-1, WorldTurretHeatRenderer.resolveAuthoritativeTurretIndex(orphanProj, carrier))

        // Invisible AA flak slave barrels [1] & [2] attached to visible non-shooting pivot [0] forward heat to [0].
        assertEquals(0, WorldTurretHeatRenderer.resolveHeatTargetTurretIndex(carrier, 1))
        assertEquals(0, WorldTurretHeatRenderer.resolveHeatTargetTurretIndex(carrier, 2))

        // Invisible unattached torpedo [3] & anti-nuke [7] keep their own index and never heat [0]/[4]/[5].
        assertEquals(3, WorldTurretHeatRenderer.resolveHeatTargetTurretIndex(carrier, 3))
        assertEquals(7, WorldTurretHeatRenderer.resolveHeatTargetTurretIndex(carrier, 7))

        // Staggered-salvo warmup on [2] and nano warmup on [8] must NEVER generate charge heat or orbs.
        carrier.turrets[2].warmupTimer = 45f
        carrier.turrets[8].warmupTimer = 25f
        assertEquals(WorldTurretHeatRenderer.WarmupHeatMode.NONE, WorldTurretHeatRenderer.classifyWarmupHeatMode(carrier, 2))
        assertEquals(WorldTurretHeatRenderer.WarmupHeatMode.NONE, WorldTurretHeatRenderer.classifyWarmupHeatMode(carrier, 8))
        assertFalse(WorldTurretHeatRenderer.isMuzzleChargeOrbTurret(carrier, 2))
        assertFalse(WorldTurretHeatRenderer.isMuzzleChargeOrbTurret(carrier, 8))
        assertEquals(0f, WorldTurretHeatRenderer.computeEffectiveTurretHeat(carrier, 0))
    }

    @Test
    fun visibleTurretMountedOnVisibleBaseHeatsOnlyItselfNotBase() {
        // Mirrors laser_tank / mammoth_tank / experimental_spider mainCannon attached to visible base.
        val barrelTex = BitmapOrTexture()
        val baseTex = BitmapOrTexture()
        val chargeTex = BitmapOrTexture()
        val templates = arrayOf(
            CustomTurretTemplate().apply {
                canAttack = true
                image = barrelTex
                attachedToTurretIndex = 1
                linkedTurretIndex = 1
                warmup = 60f
                chargeEffectImage = chargeTex
            },
            CustomTurretTemplate().apply {
                canAttack = false
                image = baseTex
            },
        )
        val tank = allocateCustomUnit(id = 4300L, templates = templates)
        assertEquals(0, WorldTurretHeatRenderer.resolveHeatTargetTurretIndex(tank, 0))
        assertEquals(WorldTurretHeatRenderer.WarmupHeatMode.CHARGE, WorldTurretHeatRenderer.classifyWarmupHeatMode(tank, 0))

        tank.turrets[0].warmupTimer = 45f
        assertTrue(WorldTurretHeatRenderer.computeEffectiveTurretHeat(tank, 0) > 0.6f)
        // Base [1] must NOT inherit charge heat from a child turret that has its own visible image!
        assertEquals(0f, WorldTurretHeatRenderer.computeEffectiveTurretHeat(tank, 1))
    }

    @Test
    fun javaMultiTurretScopeCaptureAndBuildingTurretForwardingWorkWithoutGameMutation() {
        // ExperimentalTank: cannons 0..3 visible, AA missiles 4..5 invisible; uses createProjectile (turretNumber=-1).
        val expTank = allocateUnit(ExperimentalTank::class.java, id = 5001L, turretCount = 6)
        val cannon2Proj = Projectile(true).apply {
            id = 80001L
            turretNumber = -1
            parentTurretNumber = -1
        }
        val aaMissileProj = Projectile(true).apply {
            id = 80002L
            turretNumber = -1
            parentTurretNumber = -1
        }
        WorldTurretHeatRenderer.beginFiringTurretScope(expTank.id, 2)
        try {
            WorldTurretHeatRenderer.onProjectileCreated(cannon2Proj, expTank)
        } finally {
            WorldTurretHeatRenderer.endFiringTurretScope()
        }
        WorldTurretHeatRenderer.beginFiringTurretScope(expTank.id, 5)
        try {
            WorldTurretHeatRenderer.onProjectileCreated(aaMissileProj, expTank)
        } finally {
            WorldTurretHeatRenderer.endFiringTurretScope()
        }
        // Zero mutation on native Projectile fields!
        assertEquals(-1, cannon2Proj.turretNumber.toInt())
        assertEquals(-1, aaMissileProj.turretNumber.toInt())
        // Yet authoritative attribution resolves exact turret 2 and turret 5!
        assertEquals(2, WorldTurretHeatRenderer.resolveAuthoritativeTurretIndex(cannon2Proj, expTank))
        assertEquals(5, WorldTurretHeatRenderer.resolveAuthoritativeTurretIndex(aaMissileProj, expTank))
        assertEquals(2, WorldTurretHeatRenderer.resolveHeatTargetTurretIndex(expTank, 2))
        assertEquals(5, WorldTurretHeatRenderer.resolveHeatTargetTurretIndex(expTank, 5))
        // Staggered salvo warmup on ExperimentalTank cannons 1..3 is NOT a charge weapon.
        assertEquals(WorldTurretHeatRenderer.WarmupHeatMode.NONE, WorldTurretHeatRenderer.classifyWarmupHeatMode(expTank, 2))

        // AntiAirTurret T2 (subclass of BuildingTurret): firing turret 1 or 2 heats visual top turret 0.
        val aaT2 = allocateUnit(AntiAirTurret::class.java, id = 5002L, turretCount = 3).apply {
            setTechLevel(2)
        }
        assertEquals(0, WorldTurretHeatRenderer.resolveHeatTargetTurretIndex(aaT2, 1))
        assertEquals(0, WorldTurretHeatRenderer.resolveHeatTargetTurretIndex(aaT2, 2))
        assertEquals(WorldTurretHeatRenderer.WarmupHeatMode.NONE, WorldTurretHeatRenderer.classifyWarmupHeatMode(aaT2, 2))

        // Vanilla Java BuildingTurret (TurretGunT1/T2/T3/Artillery/Flame) maps turret 0 -> 0.
        val gunTurret = allocateUnit(BuildingTurret::class.java, id = 5003L, turretCount = 1)
        assertEquals(0, WorldTurretHeatRenderer.resolveHeatTargetTurretIndex(gunTurret, 0))

        // HeavyTank & MegaTank hull AA missiles (ballistic=true) are flagged so they never heat cannon turret 0.
        val heavyTank = allocateUnit(HeavyTank::class.java, id = 5004L, turretCount = 1)
        val megaTank = allocateUnit(MegaTank::class.java, id = 5005L, turretCount = 1)
        val groundShell = Projectile(true).apply { ballistic = false }
        val hullAaMissile = Projectile(true).apply { ballistic = true }
        assertFalse(WorldTurretHeatRenderer.isHullSecondaryMissile(groundShell, heavyTank))
        assertTrue(WorldTurretHeatRenderer.isHullSecondaryMissile(hullAaMissile, heavyTank))
        assertTrue(WorldTurretHeatRenderer.isHullSecondaryMissile(hullAaMissile, megaTank))
    }

    @Test
    fun warmupModesSeparateTrueChargeAndSpinupFromStaggeredSalvos() {
        // BattleShip turret 1 has warmup=30 for staggered salvo -> NONE!
        val battleship = allocateUnit(BattleShip::class.java, id = 6001L, turretCount = 2)
        assertEquals(WorldTurretHeatRenderer.WarmupHeatMode.NONE, WorldTurretHeatRenderer.classifyWarmupHeatMode(battleship, 1))
        assertFalse(WorldTurretHeatRenderer.isMuzzleChargeOrbTurret(battleship, 1))

        // LaserTank / MammothTank / ExperimentalHoverTank turret 0 -> CHARGE!
        val laserTank = allocateUnit(LaserTank::class.java, id = 6002L, turretCount = 1)
        val mammothTank = allocateUnit(MammothTank::class.java, id = 6003L, turretCount = 1)
        val expHover = allocateUnit(ExperimentalHoverTank::class.java, id = 6004L, turretCount = 1)
        assertEquals(WorldTurretHeatRenderer.WarmupHeatMode.CHARGE, WorldTurretHeatRenderer.classifyWarmupHeatMode(laserTank, 0))
        assertEquals(WorldTurretHeatRenderer.WarmupHeatMode.CHARGE, WorldTurretHeatRenderer.classifyWarmupHeatMode(mammothTank, 0))
        assertEquals(WorldTurretHeatRenderer.WarmupHeatMode.CHARGE, WorldTurretHeatRenderer.classifyWarmupHeatMode(expHover, 0))
        assertTrue(WorldTurretHeatRenderer.isMuzzleChargeOrbTurret(laserTank, 0))
        assertFalse(WorldTurretHeatRenderer.isMuzzleChargeOrbTurret(expHover, 0)) // warmup=8 < 25

        // CustomUnit with warmupNoReset=true (e.g., Minigun Mech / Heavy Interceptor / Flame T2) -> SPINUP!
        val spinupTemplates = arrayOf(
            CustomTurretTemplate().apply {
                canAttack = true
                warmup = 200f
                warmupNoReset = true
            },
        )
        val minigunMech = allocateCustomUnit(id = 6005L, templates = spinupTemplates)
        assertEquals(WorldTurretHeatRenderer.WarmupHeatMode.SPINUP, WorldTurretHeatRenderer.classifyWarmupHeatMode(minigunMech, 0))
        assertFalse(WorldTurretHeatRenderer.isMuzzleChargeOrbTurret(minigunMech, 0))
        minigunMech.turrets[0].warmupTimer = 150f
        assertTrue(WorldTurretHeatRenderer.computeEffectiveMaxUnitHeat(minigunMech) > 0.65f)
    }

    @Test
    fun fixedBodyHeatFiltersOutVisibleTurretsAndSupportsMoreThanFourTurrets() {
        val visibleTex = BitmapOrTexture()
        val templates = Array(6) { idx ->
            when (idx) {
                0 -> CustomTurretTemplate().apply { canAttack = true; image = visibleTex }
                1 -> CustomTurretTemplate().apply { canAttack = false; warmup = 40f }
                5 -> CustomTurretTemplate().apply { canAttack = true }
                else -> CustomTurretTemplate().apply { canAttack = false }
            }
        }
        val unit = allocateCustomUnit(id = 7001L, templates = templates)
        unit.turrets[1].warmupTimer = 35f

        // Visible turret [0] heating must NOT bleed into fixed-body overlay.
        WorldTurretHeatRenderer.applyShotHeatOnRenderThread(unit.id, 0, heatAdd = 0.8f, coolRate = 1.0f, now = 1.0f)
        assertFalse(WorldTurretHeatRenderer.isFixedBodyWeaponTurret(unit, 0))
        assertFalse(WorldTurretHeatRenderer.isFixedBodyWeaponTurret(unit, 1))
        assertTrue(WorldTurretHeatRenderer.isFixedBodyWeaponTurret(unit, 5))
        assertEquals(0f, WorldTurretHeatRenderer.computeEffectiveMaxUnitHeat(unit))

        // Fixed-body weapon at index 5 (beyond old < 4 cap) DOES drive fixed-body heat!
        WorldTurretHeatRenderer.applyShotHeatOnRenderThread(unit.id, 5, heatAdd = 0.6f, coolRate = 1.0f, now = 1.0f)
        assertTrue(WorldTurretHeatRenderer.computeEffectiveMaxUnitHeat(unit) > 0.55f)

        // Vanilla Java ArtilleryTank (fixed body, getTurretImage(0)==null) also passes filter.
        val artillery = allocateUnit(ArtilleryTank::class.java, id = 7002L, turretCount = 1)
        assertTrue(WorldTurretHeatRenderer.isFixedBodyWeaponTurret(artillery, 0))
    }

    @Test
    fun aaBeamGunshipBeamMatchesUpgradedLaserVfxWithoutCapturingUnrelatedMods() {
        val beamTex = BitmapOrTexture()
        val beamMeta = ProjectileMetadata().apply {
            hasBeamImage = true
            beamImage = beamTex
        }
        val aaGunship = allocateCustomUnit(id = 7101L, templates = arrayOf(CustomTurretTemplate())).apply {
            meta.name = "aaBeamGunship"
        }
        val aaAfterburn = allocateCustomUnit(id = 7102L, templates = arrayOf(CustomTurretTemplate())).apply {
            meta.name = "aaBeamGunship_afterburn"
        }
        val customModBeamUnit = allocateCustomUnit(id = 7103L, templates = arrayOf(CustomTurretTemplate())).apply {
            meta.name = "moddedOrbitalBeam"
        }

        val aaProj = Projectile(true).apply {
            sourceUnit = aaGunship
            metadata = beamMeta
            color = android.graphics.Color.argb(255, 66, 242, 245)
        }
        val afterburnProj = Projectile(true).apply {
            sourceUnit = aaAfterburn
            metadata = beamMeta
            color = android.graphics.Color.argb(255, 66, 242, 245)
        }
        val modProj = Projectile(true).apply {
            sourceUnit = customModBeamUnit
            metadata = beamMeta
        }

        assertTrue(WorldProjectileVfxRenderer.isAaBeamGunshipBeam(aaProj))
        assertTrue(WorldProjectileVfxRenderer.isAaBeamGunshipBeam(afterburnProj))
        assertFalse(WorldProjectileVfxRenderer.isAaBeamGunshipBeam(modProj))
        assertEquals(
            WorldProjectileVfxRenderer.PALETTE_BEAM_CYAN,
            WorldProjectileVfxRenderer.classifyProjectilePalette(aaProj),
        )
    }

    private fun allocateCustomUnit(
        id: Long,
        templates: Array<CustomTurretTemplate>,
        defaultTurretImage: BitmapOrTexture? = null,
    ): CustomUnit {
        val meta = (unsafe.allocateInstance(CustomUnitMetadata::class.java) as CustomUnitMetadata).apply {
            turretTemplates = templates
            image_turret = defaultTurretImage
            turretTeamColors = null
        }
        val unit = unsafe.allocateInstance(CustomUnit::class.java) as CustomUnit
        unit.id = id
        unit.meta = meta
        unit.turrets = Array(templates.size) { UnitTurretInstance() }
        return unit
    }

    private fun <T : com.corrodinggames.rts.game.units.OrderableUnit> allocateUnit(
        clazz: Class<T>,
        id: Long,
        turretCount: Int,
    ): T {
        @Suppress("UNCHECKED_CAST")
        val unit = unsafe.allocateInstance(clazz) as T
        unit.id = id
        unit.turrets = Array(turretCount) { UnitTurretInstance() }
        return unit
    }
}
