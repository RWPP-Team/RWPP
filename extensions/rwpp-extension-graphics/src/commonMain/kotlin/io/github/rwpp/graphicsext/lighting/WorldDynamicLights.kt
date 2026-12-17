/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphicsext.lighting

import com.corrodinggames.rts.game.Projectile
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.effects.EffectEngine
import com.corrodinggames.rts.gameFramework.effects.ImageStrip
import kotlin.math.floor

internal const val WORLD_MAX_DYNAMIC_LIGHTS = 6

/**
 * Reusable zero-allocation snapshot of the brightest visible combat light sources on screen
 * (explosions, flames, native light glows, shockwaves, beams, lightning, missiles and shells).
 * Coordinates are stored in post-shader scene UV space so both Desktop OpenGL and Android SkSL
 * share the exact same evaluation code without extra render targets.
 */
internal class WorldDynamicLightSet {
    val positions = FloatArray(WORLD_MAX_DYNAMIC_LIGHTS * 4)
    val colors = FloatArray(WORLD_MAX_DYNAMIC_LIGHTS * 4)
    private val scores = FloatArray(WORLD_MAX_DYNAMIC_LIGHTS)
    private val worldX = FloatArray(WORLD_MAX_DYNAMIC_LIGHTS)
    private val worldY = FloatArray(WORLD_MAX_DYNAMIC_LIGHTS)
    var count: Int = 0
        private set

    private var cachedStrips: Array<ImageStrip>? = null
    private var stripKinds = IntArray(0)

    // Primitive per-frame sampling state so submit()/isVisible()/resolveColorInto() allocate zero objects or boxed Floats.
    private var curOriginX = 0f
    private var curOriginY = 0f
    private var curViewW = 0f
    private var curViewH = 0f
    private var curInvViewW = 0f
    private var curInvViewH = 0f
    private var curFogEnabled = false
    private var curFogGrid: Array<ByteArray>? = null
    private var curTileW = 0
    private var curTileH = 0
    private var curMapW = 0
    private var curMapH = 0
    private var tmpR = 1f
    private var tmpG = 1f
    private var tmpB = 1f

    fun clear() {
        count = 0
    }

    fun sample(
        engine: GameEngine,
        worldOriginX: Float,
        worldOriginY: Float,
        viewWorldWidth: Float,
        viewWorldHeight: Float,
        uvExtentX: Float,
        uvExtentY: Float,
    ) {
        count = 0
        if (!WorldGraphicsEnhancements.dynamicLightsEnabled()) return
        if (!viewWorldWidth.isFinite() || viewWorldWidth <= 1f || !viewWorldHeight.isFinite() || viewWorldHeight <= 1f) return
        val world = nativeWorldFrame(engine) ?: return
        val map = world.map
        val invViewW = uvExtentX / viewWorldWidth
        val invViewH = uvExtentY / viewWorldHeight
        // Fast path: project top-6 world-space lights already clustered off-thread by RWPP-VfxLogic
        // into current-frame UV space (<0.001ms, zero locks, zero EffectEngine/Projectile scans).
        val asyncCount = WorldCombatParticles.projectAsyncDynamicLights(
            map = map,
            worldOriginX = worldOriginX,
            worldOriginY = worldOriginY,
            invViewW = invViewW,
            invViewH = invViewH,
            outPositions = positions,
            outColors = colors,
        )
        if (asyncCount >= 0) {
            count = asyncCount
            return
        }
        curOriginX = worldOriginX
        curOriginY = worldOriginY
        curViewW = viewWorldWidth
        curViewH = viewWorldHeight
        curInvViewW = invViewW
        curInvViewH = invViewH
        curFogEnabled = map.fogOfWarEnabled
        curFogGrid = world.viewer.fogGrid
        curTileW = map.tileWidth
        curTileH = map.tileHeight
        curMapW = map.mapWidthInTiles
        curMapH = map.mapHeightInTiles

        try {
            synchronized(engine.gameUpdateLock) {
                sampleEffects()
                sampleProjectiles()
                sampleChargingTurrets(world)
            }
        } finally {
            curFogGrid = null
        }
    }

    private fun isVisible(wx: Float, wy: Float): Boolean {
        val fogGrid = curFogGrid
        if (!curFogEnabled || fogGrid == null) return true
        if (curTileW <= 0 || curTileH <= 0) return false
        val tx = floor(wx / curTileW).toInt()
        val ty = floor(wy / curTileH).toInt()
        return tx in 0 until curMapW && ty in 0 until curMapH &&
            tx < fogGrid.size && ty < fogGrid[tx].size &&
            fogGrid[tx][ty].toInt() < 5
    }

    private fun submit(
        wx: Float,
        wy: Float,
        height: Float,
        radiusWorld: Float,
        intensity: Float,
        r: Float,
        g: Float,
        b: Float,
    ) {
        if (!wx.isFinite() || !wy.isFinite() || intensity <= 0.02f || radiusWorld <= 4f) return
        val screenY = wy - height.coerceAtLeast(0f)
        val margin = radiusWorld * 1.15f
        if (wx < curOriginX - margin || wx > curOriginX + curViewW + margin ||
            screenY < curOriginY - margin || screenY > curOriginY + curViewH + margin
        ) return
        if (!isVisible(wx, wy)) return

        // Merge tightly clustered puffs (e.g. multi-particle explosions) into one stronger light.
        for (i in 0 until count) {
            val dx = worldX[i] - wx
            val dy = worldY[i] - screenY
            if (dx * dx + dy * dy <= MERGE_RADIUS_SQ) {
                val base = i * 4
                val oldIntensity = positions[base + 3]
                val combinedIntensity = (oldIntensity + intensity * 0.30f).coerceAtMost(0.92f)
                val combinedRadius = maxOf(positions[base + 2], radiusWorld)
                val blend = (intensity / (oldIntensity + intensity)).coerceIn(0.15f, 0.55f)
                positions[base + 2] = combinedRadius
                positions[base + 3] = combinedIntensity
                colors[base] = colors[base] + (r - colors[base]) * blend
                colors[base + 1] = colors[base + 1] + (g - colors[base + 1]) * blend
                colors[base + 2] = colors[base + 2] + (b - colors[base + 2]) * blend
                scores[i] = combinedIntensity * combinedRadius
                return
            }
        }

        val score = intensity * radiusWorld
        var slot = count
        if (slot < WORLD_MAX_DYNAMIC_LIGHTS) {
            count = slot + 1
        } else {
            var weakest = 0
            var weakestScore = scores[0]
            for (i in 1 until WORLD_MAX_DYNAMIC_LIGHTS) {
                if (scores[i] < weakestScore) {
                    weakestScore = scores[i]
                    weakest = i
                }
            }
            if (score <= weakestScore) return
            slot = weakest
        }

        val base = slot * 4
        positions[base] = (wx - curOriginX) * curInvViewW
        positions[base + 1] = (screenY - curOriginY) * curInvViewH
        positions[base + 2] = radiusWorld
        positions[base + 3] = intensity.coerceAtMost(0.92f)
        colors[base] = r.coerceIn(0f, 1.5f)
        colors[base + 1] = g.coerceIn(0f, 1.5f)
        colors[base + 2] = b.coerceIn(0f, 1.5f)
        colors[base + 3] = (height.coerceAtLeast(0f) / 60f).coerceIn(0f, 1f)
        scores[slot] = score
        worldX[slot] = wx
        worldY[slot] = screenY
    }

    private fun sampleChargingTurrets(world: NativeWorldFrame) {
        // Reuse the charging-muzzle list already harvested by WorldCombatParticles this frame
        // so we avoid a redundant full visible-unit walk every single frame.
        if (WorldCombatParticles.hasFreshChargeCache(world.map)) {
            val cachedCount = WorldCombatParticles.cachedChargeCount()
            for (i in 0 until cachedCount) {
                val progress = WorldCombatParticles.cachedChargeProgress(i)
                if (progress < 0.28f) continue
                val radius = 22f + progress * 24f
                val intensity = 0.12f + progress * progress * 0.28f
                submit(
                    WorldCombatParticles.cachedChargeX(i),
                    WorldCombatParticles.cachedChargeY(i),
                    WorldCombatParticles.cachedChargeZ(i),
                    radius,
                    intensity,
                    0.42f + progress * 0.35f,
                    0.86f + progress * 0.12f,
                    1.0f,
                )
            }
            return
        }
        val objects = visibleWorldObjects(world.engine) ?: return
        val items = objects.items()
        val size = objects.size
        for (i in 0 until size) {
            val unit = items[i] as? com.corrodinggames.rts.game.units.OrderableUnit ?: continue
            if (unit.team == null || unit.dead || unit.transportedBy != null || unit.attachedToUnit != null ||
                unit.isVirtualUnit || unit.turretCount <= 0
            ) continue
            val turrets = unit.turrets ?: continue
            val tCount = minOf(unit.turretCount, turrets.size)
            for (t in 0 until tCount) {
                val inst = turrets[t] ?: continue
                if (inst.warmupTimer <= 0.01f) continue
                // Only genuine charge-up weapons (exclude staggered-salvo warmup timers and nano turrets).
                if (!WorldTurretHeatRenderer.isMuzzleChargeOrbTurret(unit, t)) continue
                val warmup = unit.getTurretWarmup(t)
                val progress = (inst.warmupTimer / warmup).coerceIn(0f, 1f)
                if (progress < 0.28f) continue
                if (!nativeUnitVisible(world, unit)) break
                val muzzle = unit.getTurretMuzzlePosition(t) ?: continue
                val radius = 22f + progress * 24f
                val intensity = 0.12f + progress * progress * 0.28f
                submit(
                    muzzle.x,
                    muzzle.y,
                    (unit.height + muzzle.z).coerceAtLeast(0f),
                    radius,
                    intensity,
                    0.42f + progress * 0.35f,
                    0.86f + progress * 0.12f,
                    1.0f,
                )
            }
        }
    }

    private fun ensureStripKinds() {
        val strips = EffectEngine.strips ?: return
        if (strips === cachedStrips && stripKinds.size == strips.size) return
        cachedStrips = strips
        stripKinds = IntArray(strips.size) { index ->
            val name = strips[index]?.name?.lowercase().orEmpty()
            when {
                name == "light_50" -> KIND_LIGHT_GLOW
                name.startsWith("explode_big") -> KIND_EXPLOSION
                name == "fire" || name == "flame" -> KIND_FLAME
                name == "shockwave_large" -> KIND_SHOCKWAVE_LARGE
                name.startsWith("shockwave") -> KIND_SHOCKWAVE
                else -> KIND_NONE
            }
        }
    }

    private fun sampleEffects() {
        val pool = EffectEngine.pool ?: return
        ensureStripKinds()
        val limit = EffectEngine.poolActiveSize.coerceIn(0, pool.size)
        for (i in 0 until limit) {
            val fx = pool[i] ?: continue
            if (!fx.active || fx.delayedStartTimer > 0f || fx.alpha <= 0.04f) continue
            val strip = fx.stripIndex
            val kind = if (strip in stripKinds.indices) stripKinds[strip] else KIND_NONE
            if (kind == KIND_NONE && fx.lightingColorFilter == null) continue
            if ((kind == KIND_SHOCKWAVE || kind == KIND_SHOCKWAVE_LARGE) &&
                WorldCombatParticles.isNonExplosionShockwaveEffect(
                    isShockwaveStrip = kind == KIND_SHOCKWAVE,
                    isShockwaveLargeStrip = kind == KIND_SHOCKWAVE_LARGE,
                    layer = fx.layer,
                    lifeMax = fx.lifeMax,
                    alpha = fx.alpha,
                    scaleTo = fx.scaleTo,
                    hasLightingFilter = fx.lightingColorFilter != null,
                )
            ) {
                continue
            }

            val lifeRatio = if (fx.lifeMax > 0.001f) (fx.life / fx.lifeMax).coerceIn(0f, 1f) else 0.7f
            val fade = if (fx.fadeOut) lifeRatio * lifeRatio else lifeRatio.coerceAtLeast(0.35f)
            val scale = maxOf(fx.scaleFrom, fx.scaleTo).coerceIn(0.35f, 4.5f)
            val alpha = fx.alpha.coerceIn(0f, 1f)
            when (kind) {
                KIND_EXPLOSION -> {
                    val radius = (72f + scale * 34f).coerceAtMost(175f)
                    val intensity = (0.64f * fade * alpha.coerceAtLeast(0.45f)).coerceAtMost(0.76f)
                    // Explosions flash warm amber on birth and cool into deep fiery orange.
                    val g = 0.42f + 0.34f * lifeRatio
                    val b = 0.08f + 0.18f * lifeRatio * lifeRatio
                    submit(fx.x, fx.y, fx.height, radius, intensity, 1.0f, g, b)
                }
                KIND_FLAME -> {
                    val radius = (44f + scale * 22f).coerceAtMost(96f)
                    val intensity = (0.34f * fade * alpha).coerceAtMost(0.46f)
                    submit(fx.x, fx.y, fx.height, radius, intensity, 1.0f, 0.50f, 0.12f)
                }
                KIND_SHOCKWAVE, KIND_SHOCKWAVE_LARGE -> {
                    val radius = (82f + scale * 40f).coerceAtMost(195f)
                    val intensity = (0.56f * fade * alpha).coerceAtMost(0.72f)
                    resolveColorInto(fx.color, 1.0f, 0.80f, 0.44f)
                    submit(fx.x, fx.y, fx.height, radius, intensity, tmpR, tmpG, tmpB)
                }
                else -> {
                    // KIND_LIGHT_GLOW or explicit lightingColorFilter
                    val radius = (54f + scale * 26f).coerceAtMost(135f)
                    val intensity = (0.42f * fade * alpha).coerceAtMost(0.56f)
                    resolveColorInto(fx.color, 1.0f, 0.68f, 0.28f)
                    submit(fx.x, fx.y, fx.height, radius, intensity, tmpR, tmpG, tmpB)
                }
            }
        }
    }

    private fun sampleProjectiles() {
        val list = Projectile.allProjectiles ?: return
        val items = list.items() ?: return
        val size = list.size.coerceIn(0, items.size)
        for (i in 0 until size) {
            val proj = items[i] as? Projectile ?: continue
            if (proj.removed || !proj.visible || proj.delayedStartTimer > 0f) continue
            val isNuke = proj.nukeWeapon
            val isBeam = proj.beamWeapon || proj.drawLineToTarget || proj.metadata.hasBeamImage
            val isLightning = proj.lightningEffect
            // Only truly heavy splash ordnance emits a soft ground bounce light; standard bullets,
            // tank shells, rockets, and energy bolts stay crisp and never wash themselves out.
            val isHeavy = proj.areaRadius > 22f || proj.largeHitEffect
            if (!isNuke && !isBeam && !isLightning && !isHeavy) continue

            val radius: Float
            val intensity: Float
            when {
                isNuke -> {
                    tmpR = 1.0f; tmpG = 0.72f; tmpB = 0.24f
                    radius = 165f; intensity = 0.72f
                }
                isLightning -> {
                    resolveColorInto(proj.color, 0.35f, 0.82f, 1.0f)
                    radius = 96f; intensity = 0.46f
                }
                isBeam -> {
                    resolveColorInto(proj.color, 0.48f, 0.84f, 1.0f)
                    radius = 88f; intensity = 0.42f
                }
                else -> {
                    resolveColorInto(proj.color, 1.0f, 0.64f, 0.20f)
                    radius = (42f + proj.areaRadius * 0.42f).coerceIn(46f, 96f)
                    intensity = 0.24f
                }
            }
            submit(proj.x, proj.y, proj.height, radius, intensity, tmpR, tmpG, tmpB)
        }
    }

    private fun resolveColorInto(argb: Int, fallbackR: Float, fallbackG: Float, fallbackB: Float) {
        val r = ((argb ushr 16) and 0xff) / 255f
        val g = ((argb ushr 8) and 0xff) / 255f
        val b = (argb and 0xff) / 255f
        val maxCh = maxOf(r, maxOf(g, b))
        // Pure black/transparent or completely neutral grey defaults to the warm/energy palette.
        if (maxCh < 0.12f) {
            tmpR = fallbackR; tmpG = fallbackG; tmpB = fallbackB
            return
        }
        val norm = 1f / maxCh
        tmpR = r * norm
        tmpG = g * norm
        tmpB = b * norm
    }

    private companion object {
        const val KIND_NONE = 0
        const val KIND_LIGHT_GLOW = 1
        const val KIND_EXPLOSION = 2
        const val KIND_FLAME = 3
        const val KIND_SHOCKWAVE = 4
        const val KIND_SHOCKWAVE_LARGE = 5
        const val MERGE_RADIUS_SQ = 22f * 22f
    }
}
