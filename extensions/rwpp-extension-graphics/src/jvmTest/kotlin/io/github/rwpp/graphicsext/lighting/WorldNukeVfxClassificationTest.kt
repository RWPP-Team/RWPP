/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphicsext.lighting

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WorldNukeVfxClassificationTest {
    @Test
    fun matchesOnlyNativeNuclearShockwaveSignature() {
        // Projectile.java:1269 (nukeWeapon && explodeEffect == null) -> spawnShockwaveLarge(x, y, z, -1127220)
        // stripIndex = 11 ("shockwave_large"), scaleTo = 5.0f, lifeMax = 65.0f, lightingColorFilter != null.
        assertTrue(
            WorldCombatParticles.isNativeNukeShockwaveEffect(
                isShockwaveLargeStrip = true,
                scaleTo = 5.0f,
                lifeMax = 65.0f,
                hasLightingFilter = true,
            ),
        )
    }

    @Test
    fun rejectsFlakArtilleryBlinkLaunchWavesAndLargeUnitDeaths() {
        // Flak / AA turret (areaRadius = 80..100 -> spawnShockwave strip 6, scaleTo = 3.2..4.0, lifeMax = 25).
        assertFalse(
            WorldCombatParticles.isNativeNukeShockwaveEffect(
                isShockwaveLargeStrip = false,
                scaleTo = 3.6f,
                lifeMax = 25.0f,
                hasLightingFilter = true,
            ),
        )
        assertFalse(
            WorldCombatParticles.isNativeNukeShockwaveEffect(
                isShockwaveLargeStrip = false,
                scaleTo = 5.0f,
                lifeMax = 65.0f,
                hasLightingFilter = true,
            ),
        )

        // Blink / heavy AA ship / bomber / artillery shockwaves on strip 6 ("shockwave").
        assertFalse(
            WorldCombatParticles.isNativeNukeShockwaveEffect(
                isShockwaveLargeStrip = false,
                scaleTo = 4.0f,
                lifeMax = 35.0f,
                hasLightingFilter = true,
            ),
        )

        // Nuke silo launch wave (effect_nukeLaunch_wave: shockwave, scaleTo = 2.5, lifeMax = 40).
        assertFalse(
            WorldCombatParticles.isNativeNukeShockwaveEffect(
                isShockwaveLargeStrip = false,
                scaleTo = 2.5f,
                lifeMax = 40.0f,
                hasLightingFilter = true,
            ),
        )

        // Large unit / building death (OrderableUnit.java:5050/5071, NukeLauncher.java:92: shockwave_large, scaleTo = 2.0, lifeMax = 45).
        assertFalse(
            WorldCombatParticles.isNativeNukeShockwaveEffect(
                isShockwaveLargeStrip = true,
                scaleTo = 2.0f,
                lifeMax = 45.0f,
                hasLightingFilter = true,
            ),
        )

        // Unfiltered shockwave_large must also be rejected.
        assertFalse(
            WorldCombatParticles.isNativeNukeShockwaveEffect(
                isShockwaveLargeStrip = true,
                scaleTo = 5.0f,
                lifeMax = 65.0f,
                hasLightingFilter = false,
            ),
        )
    }

    @Test
    fun filtersWaterEntryRipplesAndLandingRingsWithoutSuppressingCombatExplosions() {
        // SubmarineUnit.updateDepth / AmphibiousJet / LegManager mech water footstep ->
        // EffectEngine.spawnShockwaveMoving / spawnShockwaveRing: strip 6 ("shockwave"), layer5 (5),
        // lifeMax = 120f, alpha = 0.5f, scaleTo = 0.9f.
        assertTrue(
            WorldCombatParticles.isNonExplosionShockwaveEffect(
                isShockwaveStrip = true,
                isShockwaveLargeStrip = false,
                layer = com.corrodinggames.rts.gameFramework.effects.EffectObject.layer5,
                lifeMax = 120.0f,
                alpha = 0.5f,
                scaleTo = 0.9f,
                hasLightingFilter = false,
            ),
        )
        // Blue-tinted spawnShockwaveMoving (var4 != 0) on layer5 is still a water ripple.
        assertTrue(
            WorldCombatParticles.isNonExplosionShockwaveEffect(
                isShockwaveStrip = true,
                isShockwaveLargeStrip = false,
                layer = com.corrodinggames.rts.gameFramework.effects.EffectObject.layer5,
                lifeMax = 120.0f,
                alpha = 0.5f,
                scaleTo = 0.9f,
                hasLightingFilter = true,
            ),
        )
        // CustomUnit fall/splashdown ring (CustomUnit.java:1703 -> spawnShockwaveLarge(x, y, h, 0)).
        assertTrue(
            WorldCombatParticles.isNonExplosionShockwaveEffect(
                isShockwaveStrip = false,
                isShockwaveLargeStrip = true,
                layer = 0,
                lifeMax = 60.0f,
                alpha = 1.0f,
                scaleTo = 1.4f,
                hasLightingFilter = false,
            ),
        )

        // Real combat blast shockwaves (Projectile / OrderableUnit / Nuke) must NOT be filtered out.
        assertFalse(
            WorldCombatParticles.isNonExplosionShockwaveEffect(
                isShockwaveStrip = true,
                isShockwaveLargeStrip = false,
                layer = 0,
                lifeMax = 30.0f,
                alpha = 1.0f,
                scaleTo = 1.3f,
                hasLightingFilter = false,
            ),
        )
        assertFalse(
            WorldCombatParticles.isNonExplosionShockwaveEffect(
                isShockwaveStrip = false,
                isShockwaveLargeStrip = true,
                layer = 0,
                lifeMax = 45.0f,
                alpha = 1.0f,
                scaleTo = 2.0f,
                hasLightingFilter = true,
            ),
        )
        assertFalse(
            WorldCombatParticles.isNonExplosionShockwaveEffect(
                isShockwaveStrip = false,
                isShockwaveLargeStrip = true,
                layer = 0,
                lifeMax = 65.0f,
                alpha = 1.0f,
                scaleTo = 5.0f,
                hasLightingFilter = true,
            ),
        )
    }

    @Test
    fun nukeImpactTrackRejectsLiftoffAndHighAltitudeProjectiles() {
        // Silo liftoff (timeAlive < 45) must never arm tracking, even near the ground.
        assertFalse(WorldCombatParticles.shouldArmNukeImpactTrack(altitudeZ = 6f, timeAlive = 10f, dxToHit = 0f, dyToHit = 0f, lifeTimer = 300f))
        assertFalse(WorldCombatParticles.shouldArmNukeImpactTrack(altitudeZ = 18f, timeAlive = 40f, dxToHit = 0f, dyToHit = 0f, lifeTimer = 300f))
        // High-altitude flight passing over target must never arm tracking.
        assertFalse(WorldCombatParticles.shouldArmNukeImpactTrack(altitudeZ = 80f, timeAlive = 120f, dxToHit = 5f, dyToHit = 5f, lifeTimer = 200f))
        // Low altitude but far from target and not expiring.
        assertFalse(WorldCombatParticles.shouldArmNukeImpactTrack(altitudeZ = 12f, timeAlive = 120f, dxToHit = 90f, dyToHit = 0f, lifeTimer = 100f))
        // Genuine low-altitude terminal impact arms cleanly.
        assertTrue(WorldCombatParticles.shouldArmNukeImpactTrack(altitudeZ = 10f, timeAlive = 140f, dxToHit = 12f, dyToHit = -8f, lifeTimer = 50f))
        assertTrue(WorldCombatParticles.shouldArmNukeImpactTrack(altitudeZ = 16f, timeAlive = 140f, dxToHit = 60f, dyToHit = 0f, lifeTimer = 3f))
    }

    @Test
    fun fallbackNukeExplosionRejectsNearbyOrdinaryBlastsAndLiveNukes() {
        // Explosion near a still-flying/live nuke must NEVER be classified as a nuclear detonation.
        assertFalse(WorldCombatParticles.isFallbackNukeExplosionCandidate(scale = 2.5f, ageSec = 0.02f, distSq = 100f, projectileStillAlive = true))
        // Small ordinary explosion (e.g. tank shell / turret / flak) even right after detonation.
        assertFalse(WorldCombatParticles.isFallbackNukeExplosionCandidate(scale = 1.1f, ageSec = 0.02f, distSq = 100f, projectileStillAlive = false))
        // Too far from tracked nuke impact (> 32f).
        assertFalse(WorldCombatParticles.isFallbackNukeExplosionCandidate(scale = 2.2f, ageSec = 0.02f, distSq = 40f * 40f, projectileStillAlive = false))
        // Too late (> 0.14s) after tracked nuke vanished.
        assertFalse(WorldCombatParticles.isFallbackNukeExplosionCandidate(scale = 2.2f, ageSec = 0.20f, distSq = 100f, projectileStillAlive = false))
        // Large explosion immediately at the vanished nuke's impact spot matches.
        assertTrue(WorldCombatParticles.isFallbackNukeExplosionCandidate(scale = 2.0f, ageSec = 0.03f, distSq = 10f * 10f, projectileStillAlive = false))
    }
}
