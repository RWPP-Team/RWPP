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
import com.corrodinggames.rts.game.units.BuilderInterface
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.render.BitmapOrTexture
import com.corrodinggames.rts.gameFramework.render.GraphicsEngine
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Upgraded multi-layered sci-fi nano construction, repair, and reclaim beam renderer replacing
 * vanilla `Builder.drawWorkBeams`'s flat `drawLine` + static 0.5x sprite.
 *
 * Covers ALL builders automatically (Builder, BuilderShip, RepairBay, Combat Engineer, Mech
 * Engineer, Command Center, Experimental Spider, Modular Spider, Experimental Gunship) via the
 * shared `Builder.drawWorkBeams(float, BuilderInterface)` entrypoint.
 *
 * Visual structure:
 * - Pulsing ionized emitter condenser aura + optical flare at the nano-turret muzzle
 * - Multi-layer translucent energy sheath + crisp high-luminance filament core per target point
 * - Animated directional nano-matter pulse packets streaming emitter -> target (build/repair in
 *   vivid emerald-cyan) or target -> emitter (reclaim extraction in glowing amber-crimson)
 * - Subtle holographic perimeter scan filament linking multi-point construction nodes
 * - Rotating optical weld-node flares at each target contact corner
 *
 * Purely client-side visual rendering — zero simulation state mutation and zero per-frame heap
 * allocations.
 */
internal object WorldBuildBeamRenderer {
    private const val RAD_TO_DEG = 57.2957795f

    // Build / Repair nano-beam filters (emerald-cyan energy + mint-white filament core)
    private val buildOuterFilter = LightingColorFilter(0xFF1EE884.toInt(), 0)
    private val buildMidFilter = LightingColorFilter(0xFF52FFB8.toInt(), 0)
    private val buildCoreFilter = LightingColorFilter(0xFFE0FFF2.toInt(), 0)
    private val buildPacketFilter = LightingColorFilter(0xFFA8FFE0.toInt(), 0)
    private val buildScanFilter = LightingColorFilter(0xFF2CE6A8.toInt(), 0)

    // Reclaim nano-beam filters (warm crimson-orange sheath + incandescent amber-gold extraction core)
    private val reclaimOuterFilter = LightingColorFilter(0xFFFF4A1C.toInt(), 0)
    private val reclaimMidFilter = LightingColorFilter(0xFFFF882A.toInt(), 0)
    private val reclaimCoreFilter = LightingColorFilter(0xFFFFF0B8.toInt(), 0)
    private val reclaimPacketFilter = LightingColorFilter(0xFFFFCA68.toInt(), 0)
    private val reclaimScanFilter = LightingColorFilter(0xFFFF6828.toInt(), 0)

    private val beamPaint = Paint().apply {
        setAntiAlias(true)
        setFilterBitmap(true)
    }
    private val dstRect = RectF()

    /**
     * Attempts to draw upgraded sci-fi build/repair/reclaim nano-beams.
     * Returns `true` when handled (caller cancels vanilla flat-line rendering), or `false` to fall
     * back cleanly to vanilla `Builder.drawWorkBeams`.
     */
    fun tryDrawWorkBeams(builder: BuilderInterface): Boolean {
        if (!WorldGraphicsEnhancements.isEnhancedWorldRenderingEnabled() ||
            !WorldGraphicsEnhancements.combatParticlesEnabled()
        ) {
            return false
        }
        val unit = builder as? OrderableUnit ?: return false
        val target = unit.getWorkBeamTarget() ?: return true
        val isReclaiming = unit.isReclaiming()
        if (!isReclaiming && unit.insufficientResources) {
            return true
        }
        val corners = builder.getCornerPoints() ?: return true
        if (corners.isEmpty()) return true

        val engine = GameEngine.getInstance() ?: return false
        val graphics = engine.graphics ?: return false
        val atlas = WorldCombatVfxSprites.getAtlas(graphics) ?: return false

        val camX = engine.cameraRenderX
        val camY = engine.cameraRenderY
        val muzzle = unit.getUpgradeTurretMuzzlePosition()
        val emitterBaseX = muzzle.x - camX
        val emitterBaseY = muzzle.y - muzzle.z - camY - unit.height

        val time = WorldCombatParticles.currentVisualTime()
        val unitPhase = ((unit.id and 255L).toFloat()) * 0.41f
        val breathe = 0.86f + 0.14f * sin(time * 9.5f + unitPhase)

        val outerFilter = if (isReclaiming) reclaimOuterFilter else buildOuterFilter
        val midFilter = if (isReclaiming) reclaimMidFilter else buildMidFilter
        val coreFilter = if (isReclaiming) reclaimCoreFilter else buildCoreFilter
        val packetFilter = if (isReclaiming) reclaimPacketFilter else buildPacketFilter
        val scanFilter = if (isReclaiming) reclaimScanFilter else buildScanFilter

        // 1. Subtle holographic perimeter scan filament connecting adjacent target build corners.
        if (corners.size >= 2) {
            val scanPulse = 0.72f + 0.28f * sin(time * 6.2f + unitPhase)
            val scanAlpha = (76f * scanPulse).toInt().coerceIn(24, 110)
            for (i in corners.indices) {
                val a = corners[i]
                val b = corners[(i + 1) % corners.size]
                if (corners.size == 2 && i == 1) break
                val ax = target.x + a.x - camX
                val ay = target.y - target.height + a.y - camY
                val bx = target.x + b.x - camX
                val by = target.y - target.height + b.y - camY
                drawBeamSegment(
                    graphics = graphics,
                    atlas = atlas,
                    x0 = ax,
                    y0 = ay,
                    x1 = bx,
                    y1 = by,
                    thickness = 2.6f,
                    alpha = scanAlpha,
                    filter = scanFilter,
                )
            }
        }

        // 2. Multi-layered directional nano-beams + flowing energy pulse packets + weld-node flares.
        for (i in corners.indices) {
            val corner = corners[i]
            val sx = emitterBaseX + corner.x * 0.15f
            val sy = emitterBaseY + corner.y * 0.15f
            val tx = target.x + corner.x - camX
            val ty = target.y - target.height + corner.y - camY

            val dx = tx - sx
            val dy = ty - sy
            val len = hypot(dx, dy)
            val cornerPhase = unitPhase + i * 1.37f
            val cornerPulse = 0.84f + 0.16f * sin(time * 12.0f + cornerPhase)

            if (len >= 1.5f) {
                val angleDeg = atan2(dy, dx) * RAD_TO_DEG + 90f
                val mx = (sx + tx) * 0.5f
                val my = (sy + ty) * 0.5f

                // Outer ionized halo sheath
                drawOrientedSprite(
                    graphics = graphics,
                    atlas = atlas,
                    src = WorldCombatVfxSprites.LASER_BEAM_CORE,
                    cx = mx,
                    cy = my,
                    w = (6.8f * breathe).coerceIn(4.8f, 9.5f),
                    h = len + 3.5f,
                    angleDeg = angleDeg,
                    alpha = (118f * cornerPulse).toInt().coerceIn(40, 148),
                    filter = outerFilter,
                )

                // Mid vibrant plasma conduit
                drawOrientedSprite(
                    graphics = graphics,
                    atlas = atlas,
                    src = WorldCombatVfxSprites.LASER_BEAM_CORE,
                    cx = mx,
                    cy = my,
                    w = (3.4f * cornerPulse).coerceIn(2.2f, 4.6f),
                    h = len + 1.5f,
                    angleDeg = angleDeg,
                    alpha = (182f * cornerPulse).toInt().coerceIn(80, 210),
                    filter = midFilter,
                )

                // Crisp incandescent inner nano-filament core
                drawOrientedSprite(
                    graphics = graphics,
                    atlas = atlas,
                    src = WorldCombatVfxSprites.LASER_BEAM_CORE,
                    cx = mx,
                    cy = my,
                    w = 1.45f,
                    h = len + 0.5f,
                    angleDeg = angleDeg,
                    alpha = 225,
                    filter = coreFilter,
                )

                // Animated directional nano-matter packets (emitter -> target when building; target -> emitter when reclaiming)
                val packetCount = if (len > 75f) 3 else 2
                val flowSpeed = if (isReclaiming) 1.55f else 1.35f
                val packetLen = (len * 0.22f).coerceIn(7.5f, 18.0f)
                val packetW = 3.2f
                for (p in 0 until packetCount) {
                    val rawFrac = ((time * flowSpeed + i * 0.29f + p / packetCount.toFloat()) % 1f + 1f) % 1f
                    val u = if (isReclaiming) 1f - rawFrac else rawFrac
                    // Smooth fade near emitter and contact weld so pulses materialize & absorb cleanly
                    val edgeFade = (minOf(u, 1f - u) * 5.2f).coerceIn(0f, 1f)
                    val pAlpha = (210f * edgeFade).toInt()
                    if (pAlpha >= 10) {
                        val px = sx + dx * u
                        val py = sy + dy * u
                        drawOrientedSprite(
                            graphics = graphics,
                            atlas = atlas,
                            src = WorldCombatVfxSprites.LONG_STREAK,
                            cx = px,
                            cy = py,
                            w = packetW,
                            h = packetLen,
                            angleDeg = if (isReclaiming) angleDeg + 180f else angleDeg,
                            alpha = pAlpha,
                            filter = packetFilter,
                        )
                    }
                }
            }

            // Target contact plasma weld halo + gently rotating 4-point optical condenser flare
            val haloR = 7.4f * cornerPulse
            drawCenteredSprite(
                graphics = graphics,
                atlas = atlas,
                src = WorldCombatVfxSprites.SOFT_GLOW,
                cx = tx,
                cy = ty,
                size = haloR * 2f,
                alpha = (155f * cornerPulse).toInt().coerceIn(70, 195),
                filter = outerFilter,
            )
            val flareSpin = (time * (if (isReclaiming) -95f else 78f) + i * 47f) % 360f
            drawOrientedSprite(
                graphics = graphics,
                atlas = atlas,
                src = WorldCombatVfxSprites.OPTICAL_FLARE,
                cx = tx,
                cy = ty,
                w = 8.4f * cornerPulse,
                h = 8.4f * cornerPulse,
                angleDeg = flareSpin,
                alpha = 230,
                filter = coreFilter,
            )
        }

        // 3. Unified pulsing nano-turret emitter condenser glow at the builder's muzzle.
        drawCenteredSprite(
            graphics = graphics,
            atlas = atlas,
            src = WorldCombatVfxSprites.SOFT_GLOW,
            cx = emitterBaseX,
            cy = emitterBaseY,
            size = 11.5f * breathe,
            alpha = (165f * breathe).toInt().coerceIn(80, 200),
            filter = midFilter,
        )
        drawOrientedSprite(
            graphics = graphics,
            atlas = atlas,
            src = WorldCombatVfxSprites.OPTICAL_FLARE,
            cx = emitterBaseX,
            cy = emitterBaseY,
            w = 7.6f * breathe,
            h = 7.6f * breathe,
            angleDeg = (time * 65f + unitPhase * 40f) % 360f,
            alpha = 215,
            filter = coreFilter,
        )

        beamPaint.setColorFilter(null)
        return true
    }

    private fun drawBeamSegment(
        graphics: GraphicsEngine,
        atlas: BitmapOrTexture,
        x0: Float,
        y0: Float,
        x1: Float,
        y1: Float,
        thickness: Float,
        alpha: Int,
        filter: LightingColorFilter,
    ) {
        val dx = x1 - x0
        val dy = y1 - y0
        val len = hypot(dx, dy)
        if (len < 2f || alpha < 6) return
        val angleDeg = atan2(dy, dx) * RAD_TO_DEG + 90f
        drawOrientedSprite(
            graphics = graphics,
            atlas = atlas,
            src = WorldCombatVfxSprites.LASER_BEAM_CORE,
            cx = (x0 + x1) * 0.5f,
            cy = (y0 + y1) * 0.5f,
            w = thickness,
            h = len + 1.0f,
            angleDeg = angleDeg,
            alpha = alpha,
            filter = filter,
        )
    }

    private fun drawCenteredSprite(
        graphics: GraphicsEngine,
        atlas: BitmapOrTexture,
        src: android.graphics.Rect,
        cx: Float,
        cy: Float,
        size: Float,
        alpha: Int,
        filter: LightingColorFilter,
    ) {
        val half = size * 0.5f
        beamPaint.setColorFilter(filter)
        beamPaint.setARGB(alpha, 255, 255, 255)
        dstRect.set(cx - half, cy - half, cx + half, cy + half)
        graphics.drawImage(atlas, src, dstRect, beamPaint)
    }

    private fun drawOrientedSprite(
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
        beamPaint.setColorFilter(filter)
        beamPaint.setARGB(alpha, 255, 255, 255)
        dstRect.set(cx - w * 0.5f, cy - h * 0.5f, cx + w * 0.5f, cy + h * 0.5f)
        graphics.save()
        try {
            graphics.rotate(angleDeg, cx, cy)
            graphics.drawImage(atlas, src, dstRect, beamPaint)
        } finally {
            graphics.restore()
        }
    }
}
