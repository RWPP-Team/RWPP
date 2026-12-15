/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphicsext.lighting

import android.graphics.LightingColorFilter
import android.graphics.Paint
import android.graphics.RectF
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.effects.EffectObject
import com.corrodinggames.rts.gameFramework.render.BitmapOrTexture
import com.corrodinggames.rts.gameFramework.render.GraphicsEngine
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.pow

/**
 * Upgraded high-definition point-defense intercept beam & vaporization VFX for `LaserDefence`
 * (and `modularSpider_laserdefense`).
 *
 * Replaces vanilla's thin 1px flat line with a crisp, layered crimson-ruby / rose-white laser
 * pulse, traveling optical convergence spike, emitter lens starburst flare, and expanding target
 * projectile vaporization shock ring.
 *
 * Purely client-side visual enhancement — zero simulation state mutation and zero per-frame heap
 * allocations.
 */
internal object WorldLaserDefenceVfx {
    private const val MAX_BEAMS = 32
    private const val BEAM_LIFE_SEC = 0.26f
    private const val RAD_TO_DEG = 57.2957795f

    private val inInterceptDepth = ThreadLocal.withInitial { 0 }

    private val lock = Any()
    private val bX1 = FloatArray(MAX_BEAMS)
    private val bY1 = FloatArray(MAX_BEAMS)
    private val bZ1 = FloatArray(MAX_BEAMS)
    private val bX2 = FloatArray(MAX_BEAMS)
    private val bY2 = FloatArray(MAX_BEAMS)
    private val bZ2 = FloatArray(MAX_BEAMS)
    private val bStartTime = FloatArray(MAX_BEAMS) { -10f }
    private val bDuration = FloatArray(MAX_BEAMS)
    private var beamCount = 0

    // Additive ruby-crimson laser filters (zero per-frame allocations)
    private val rubyOuterFilter = LightingColorFilter(0xFFFF1E3C.toInt(), 0)
    private val rubyMidFilter = LightingColorFilter(0xFFFF5A78.toInt(), 0)
    private val rubyCoreFilter = LightingColorFilter(0xFFFFEBF0.toInt(), 0)
    private val interceptGoldFilter = LightingColorFilter(0xFFFFB84A.toInt(), 0)

    private val paint = Paint().apply {
        setAntiAlias(true)
        setFilterBitmap(true)
    }
    private val dstRect = RectF()

    internal fun clear() {
        synchronized(lock) {
            beamCount = 0
        }
    }

    internal fun activeBeamCount(): Int = synchronized(lock) { beamCount }

    fun beginInterceptCall() {
        inInterceptDepth.set((inInterceptDepth.get() ?: 0) + 1)
    }

    fun endInterceptCall() {
        val cur = inInterceptDepth.get() ?: 0
        inInterceptDepth.set((cur - 1).coerceAtLeast(0))
    }

    fun isInsideInterceptCall(): Boolean = (inInterceptDepth.get() ?: 0) > 0

    /**
     * Called when `EffectEngine.spawnLineEffect` executes inside `LaserDefence.tryInterceptProjectile`.
     * Records an upgraded ruby point-defense beam + target vaporization burst and suppresses the flat
     * 1px vanilla line cleanly (`spawned.alpha = 0f`).
     */
    fun onInterceptLineSpawned(
        x1: Float,
        y1: Float,
        z1: Float,
        x2: Float,
        y2: Float,
        z2: Float,
        spawned: EffectObject?,
    ) {
        if (!WorldGraphicsEnhancements.isEnhancedWorldRenderingEnabled() ||
            !WorldGraphicsEnhancements.combatParticlesEnabled()
        ) {
            return
        }
        val now = WorldCombatParticles.currentVisualTime()
        synchronized(lock) {
            val slot = if (beamCount < MAX_BEAMS) {
                beamCount++
            } else {
                var oldest = 0
                var minStart = Float.MAX_VALUE
                for (i in 0 until MAX_BEAMS) {
                    if (bStartTime[i] < minStart) {
                        minStart = bStartTime[i]
                        oldest = i
                    }
                }
                oldest
            }
            bX1[slot] = x1
            bY1[slot] = y1
            bZ1[slot] = z1
            bX2[slot] = x2
            bY2[slot] = y2
            bZ2[slot] = z2
            bStartTime[slot] = now
            bDuration[slot] = BEAM_LIFE_SEC
        }
        // Suppress flat 1px vanilla line cleanly while keeping EffectObject non-null for caller safety.
        if (spawned != null) {
            spawned.alpha = 0f
            spawned.life = 0.01f
        }
        // Emit dynamic ruby spark scatter at the intercepted projectile!
        WorldCombatParticles.emitLaserDefenceInterceptSpark(x2, y2, z2)
    }

    /**
     * Renders all live upgraded Laser Defence intercept beams, emitter lens flares, and expanding
     * vaporization rings on top of units during the front VFX pass.
     */
    fun renderBeams(
        graphics: GraphicsEngine,
        atlas: BitmapOrTexture,
        viewLeft: Float,
        viewTop: Float,
        viewRight: Float,
        viewBottom: Float,
    ) {
        val now = WorldCombatParticles.currentVisualTime()
        synchronized(lock) {
            if (beamCount <= 0) return
            val margin = 96f
            var i = 0
            while (i < beamCount) {
                val age = now - bStartTime[i]
                val dur = bDuration[i]
                if (age < 0f || age >= dur) {
                    val last = beamCount - 1
                    if (i != last) {
                        bX1[i] = bX1[last]; bY1[i] = bY1[last]; bZ1[i] = bZ1[last]
                        bX2[i] = bX2[last]; bY2[i] = bY2[last]; bZ2[i] = bZ2[last]
                        bStartTime[i] = bStartTime[last]; bDuration[i] = bDuration[last]
                    }
                    beamCount = last
                    continue
                }

                val x1 = bX1[i]; val y1 = bY1[i] - bZ1[i]
                val x2 = bX2[i]; val y2 = bY2[i] - bZ2[i]
                val inView = (maxOf(x1, x2) >= viewLeft - margin && minOf(x1, x2) <= viewRight + margin &&
                    maxOf(y1, y2) >= viewTop - margin && minOf(y1, y2) <= viewBottom + margin)

                if (inView) {
                    val t = (age / dur).coerceIn(0f, 1f)
                    val fade = (1f - t).pow(1.45f)
                    val sx1 = x1 - viewLeft
                    val sy1 = y1 - viewTop
                    val sx2 = x2 - viewLeft
                    val sy2 = y2 - viewTop
                    drawSingleInterceptBeam(graphics, atlas, sx1, sy1, sx2, sy2, t, fade)
                }
                i++
            }
            paint.setColorFilter(null)
        }
    }

    private fun drawSingleInterceptBeam(
        graphics: GraphicsEngine,
        atlas: BitmapOrTexture,
        sx1: Float,
        sy1: Float,
        sx2: Float,
        sy2: Float,
        t: Float,
        fade: Float,
    ) {
        val dx = sx2 - sx1
        val dy = sy2 - sy1
        val len = hypot(dx, dy)
        if (len >= 1.5f) {
            val angleDeg = atan2(dy, dx) * RAD_TO_DEG + 90f
            val mx = (sx1 + sx2) * 0.5f
            val my = (sy1 + sy2) * 0.5f

            // 1. Wide crimson-ruby plasma sheath
            drawOriented(
                graphics, atlas, WorldCombatVfxSprites.LASER_BEAM_CORE,
                mx, my,
                w = (8.8f * (0.45f + 0.55f * fade)).coerceAtLeast(2.2f),
                h = len + 4f,
                angleDeg = angleDeg,
                alpha = (165f * fade).toInt().coerceIn(0, 185),
                filter = rubyOuterFilter,
            )
            // 2. Vibrant rose-red beam body
            drawOriented(
                graphics, atlas, WorldCombatVfxSprites.LASER_BEAM_CORE,
                mx, my,
                w = (4.2f * (0.40f + 0.60f * fade)).coerceAtLeast(1.4f),
                h = len + 2f,
                angleDeg = angleDeg,
                alpha = (225f * fade).toInt().coerceIn(0, 235),
                filter = rubyMidFilter,
            )
            // 3. Razor-sharp white-rose incandescent core filament
            drawOriented(
                graphics, atlas, WorldCombatVfxSprites.LASER_BEAM_CORE,
                mx, my,
                w = (1.7f * (0.5f + 0.5f * fade)).coerceAtLeast(0.8f),
                h = len + 1f,
                angleDeg = angleDeg,
                alpha = (250f * fade).toInt().coerceIn(0, 255),
                filter = rubyCoreFilter,
            )

            // 4. High-speed optical convergence pulse racing from dome -> intercepted projectile in first 45% of life
            if (t < 0.48f) {
                val u = (t / 0.48f).coerceIn(0f, 1f)
                val px = sx1 + dx * u
                val py = sy1 + dy * u
                val pAlpha = ((1f - u * 0.65f) * 235f).toInt().coerceIn(0, 240)
                drawOriented(
                    graphics, atlas, WorldCombatVfxSprites.LONG_STREAK,
                    px, py,
                    w = 5.2f,
                    h = (len * 0.34f).coerceIn(10f, 28f),
                    angleDeg = angleDeg,
                    alpha = pAlpha,
                    filter = rubyCoreFilter,
                )
            }
        }

        // 5. Emitter optical dome starburst flare
        val domeSize = (16f + 8f * (1f - t)) * (0.65f + 0.35f * fade)
        drawCentered(graphics, atlas, WorldCombatVfxSprites.SOFT_GLOW, sx1, sy1, domeSize * 1.35f, (175f * fade).toInt(), rubyOuterFilter)
        drawOriented(graphics, atlas, WorldCombatVfxSprites.OPTICAL_FLARE, sx1, sy1, domeSize, domeSize, t * 55f, (240f * fade).toInt(), rubyCoreFilter)

        // 6. Intercepted projectile vaporization flash + expanding defensive energy ring!
        val ringSize = 8f + t * 24f
        val ringAlpha = ((1f - t).pow(1.25f) * 220f).toInt().coerceIn(0, 225)
        drawCentered(graphics, atlas, WorldCombatVfxSprites.ENERGY_PLASMA_RING, sx2, sy2, ringSize, ringAlpha, rubyMidFilter)
        val hitFlare = (14f * (1f - t * 0.55f)).coerceAtLeast(4f)
        drawCentered(graphics, atlas, WorldCombatVfxSprites.SOFT_GLOW, sx2, sy2, hitFlare * 1.5f, (190f * fade).toInt(), interceptGoldFilter)
        drawOriented(graphics, atlas, WorldCombatVfxSprites.OPTICAL_FLARE, sx2, sy2, hitFlare, hitFlare, -t * 90f, (245f * fade).toInt(), rubyCoreFilter)
    }

    private fun drawCentered(
        graphics: GraphicsEngine,
        atlas: BitmapOrTexture,
        src: android.graphics.Rect,
        cx: Float,
        cy: Float,
        size: Float,
        alpha: Int,
        filter: LightingColorFilter,
    ) {
        if (alpha < 6) return
        val h = size * 0.5f
        paint.setColorFilter(filter)
        paint.setARGB(alpha.coerceIn(0, 255), 255, 255, 255)
        dstRect.set(cx - h, cy - h, cx + h, cy + h)
        graphics.drawImage(atlas, src, dstRect, paint)
    }

    private fun drawOriented(
        graphics: GraphicsEngine,
        atlas: BitmapOrTexture,
        src: android.graphics.Rect,
        cx: Float,
        cy: Float,
        w: Float,
        h: Float,
        angleDeg: Float,
        alpha: Int,
        filter: LightingColorFilter,
    ) {
        if (alpha < 6) return
        paint.setColorFilter(filter)
        paint.setARGB(alpha.coerceIn(0, 255), 255, 255, 255)
        dstRect.set(cx - w * 0.5f, cy - h * 0.5f, cx + w * 0.5f, cy + h * 0.5f)
        graphics.save()
        try {
            graphics.rotate(angleDeg, cx, cy)
            graphics.drawImage(atlas, src, dstRect, paint)
        } finally {
            graphics.restore()
        }
    }
}
