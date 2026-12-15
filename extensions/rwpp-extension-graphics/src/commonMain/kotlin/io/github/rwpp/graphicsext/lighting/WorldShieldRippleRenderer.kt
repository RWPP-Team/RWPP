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
import com.corrodinggames.rts.game.Projectile
import com.corrodinggames.rts.game.units.Unit
import com.corrodinggames.rts.game.units.custom.CustomUnit
import com.corrodinggames.rts.game.units.land.ExperimentalHoverTank
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.render.BitmapOrTexture
import com.corrodinggames.rts.gameFramework.render.GraphicsEngine
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Spherical/elliptical geodesic energy-shield impact ripple renderer strictly clipped to the
 * struck unit's exact shield boundary AND drawn directly inside the native shield render layer
 * ([CustomUnit.draw] & [ExperimentalHoverTank.draw] RETURN).
 *
 * Key guarantees:
 * 1. **Exact real impact localization**: Captures incoming projectile / attacker hit coordinates
 *    inside [Unit.damage] when the shield absorbs damage (zero simulation mutation, lock-free
 *    volatile-published ring buffer across simulation & render threads).
 * 2. **Strict boundary & layer confinement**: Renders a procedural 8-frame `128x128` 3D hemisphere
 *    geodesic ripple flipbook (`512x256` atlas) whose pixels are mathematically zero outside `r <= 1.0`.
 *    Rotating the unit-circle flipbook around the shield center to the exact impact vector (and
 *    applying exact ellipse scaling for [ExperimentalHoverTank]'s oval hull shield) keeps 100% of
 *    the disturbance, warped hex lattice, and expanding wave crests strictly inside the shield
 *    silhouette on the unit's own draw layer.
 * 3. **Zero per-frame allocations** on both simulation and OpenGL/Canvas render paths.
 */
internal object WorldShieldRippleRenderer {
    const val ATLAS_WIDTH = 512
    const val ATLAS_HEIGHT = 256
    const val FRAME_SIZE = 128
    const val FRAME_COUNT = 8
    private const val RIPPLE_DURATION_SEC = 0.48f
    private const val COALESCE_WINDOW_SEC = 0.075f
    private const val COALESCE_ANGLE_RAD = 0.42f

    private const val DEG_TO_RAD = (PI / 180.0).toFloat()
    private const val RAD_TO_DEG = (180.0 / PI).toFloat()

    // Lock-free per-unit multi-ripple state (128 open-addressed unit buckets x 4 simultaneous ripples).
    private const val BUCKET_COUNT = 128
    private const val BUCKET_MASK = BUCKET_COUNT - 1
    private const val RIPPLES_PER_UNIT = 4
    private const val TOTAL_SLOTS = BUCKET_COUNT * RIPPLES_PER_UNIT

    private val bucketUnitId = LongArray(BUCKET_COUNT) { Long.MIN_VALUE }
    private val bucketWriteCursor = IntArray(BUCKET_COUNT)

    // Published fields written BEFORE slotTimeNanos (volatile fence on slotSeq / nanos array read).
    private val slotUnitId = LongArray(TOTAL_SLOTS) { Long.MIN_VALUE }
    private val slotImpactAngleRad = FloatArray(TOTAL_SLOTS)
    private val slotStrength = FloatArray(TOTAL_SLOTS)
    private val slotCritical = BooleanArray(TOTAL_SLOTS)
    private val slotStartNanos = LongArray(TOTAL_SLOTS)
    @Volatile
    private var publishFence: Int = 0

    // Precomputed source rects for the 8-frame geodesic ripple flipbook (4x2 of 128x128, 2px gutter).
    internal val FRAME_RECTS: Array<Rect> = Array(FRAME_COUNT) { i ->
        val col = i and 3
        val row = i ushr 2
        Rect(
            col * FRAME_SIZE + 2,
            row * FRAME_SIZE + 2,
            (col + 1) * FRAME_SIZE - 2,
            (row + 1) * FRAME_SIZE - 2,
        )
    }

    // Color filters (zero per-frame heap allocations).
    private val healthyRippleTint = LightingColorFilter(0xFF56EAFF.toInt(), 0)
    private val damagedRippleTint = LightingColorFilter(0xFF88D4FF.toInt(), 0)
    private val criticalRippleTint = LightingColorFilter(0xFFFF3A96.toInt(), 0)

    private val ripplePaint = Paint().apply {
        setAntiAlias(true)
        setFilterBitmap(true)
    }
    private val dstRect = RectF()

    private var cachedPixels: IntArray? = null
    private var cachedGraphics: GraphicsEngine? = null
    private var cachedTexture: BitmapOrTexture? = null
    private var failed = false

    internal fun clear() {
        bucketUnitId.fill(Long.MIN_VALUE)
        bucketWriteCursor.fill(0)
        slotUnitId.fill(Long.MIN_VALUE)
        slotStartNanos.fill(0L)
        publishFence++
    }

    internal fun dispose() {
        cachedTexture?.disposeBitmap()
        cachedTexture = null
        cachedGraphics = null
        failed = false
    }

    // -------------------------------------------------------------------------
    // Simulation-Thread Hook: Exact Impact Point Capture (Zero Mutation)
    // -------------------------------------------------------------------------

    /**
     * Called at HEAD of `Unit.damage(Unit attacker, float amount, Projectile proj)`.
     * Strictly read-only on game state; records the exact impact angle on the shield dome whenever
     * an active shield (`shield > 0 && shieldCooldown == 0`) absorbs incoming damage.
     */
    fun onUnitBeforeDamage(unit: Unit, attacker: Unit?, amount: Float, proj: Projectile?) {
        if (amount <= 0.01f || unit.dead || unit.shield <= 0f || unit.shieldCooldown != 0f) return
        if (!isEnabled()) return
        if (proj != null && proj.shieldDamageMultiplier <= 0.001f) return

        val impactAngleRad = resolveExactImpactAngleRad(unit, attacker, proj)
        val maxS = unit.maxShield.coerceAtLeast(1f)
        val afterRatio = ((unit.shield - amount * (proj?.shieldDamageMultiplier ?: 1f)) / maxS).coerceIn(0f, 1f)
        val strength = (0.58f + (amount / maxOf(maxS * 0.16f, 22f)) * 0.55f).coerceIn(0.55f, 1.25f)
        recordShieldHit(unit.id, impactAngleRad, strength, critical = afterRatio < 0.25f)
    }

    internal fun resolveExactImpactAngleRad(unit: Unit, attacker: Unit?, proj: Projectile?): Float {
        var dx = 0f
        var dy = 0f
        if (proj != null) {
            val isInstantOrBeam = proj.instantHit || proj.beamWeapon || proj.drawLineToTarget || proj.lightningEffect
            if (isInstantOrBeam) {
                val srcX = attacker?.x ?: proj.x
                val srcY = attacker?.y ?: proj.y
                dx = srcX - unit.x
                dy = srcY - unit.y
            } else {
                dx = proj.x - unit.x
                dy = proj.y - unit.y
                if (dx * dx + dy * dy < 9f) {
                    // Projectile center already crossed unit center: use opposite velocity vector.
                    val spSq = proj.speedX * proj.speedX + proj.speedY * proj.speedY
                    if (spSq > 0.01f) {
                        dx = -proj.speedX
                        dy = -proj.speedY
                    } else if (attacker != null) {
                        dx = attacker.x - unit.x
                        dy = attacker.y - unit.y
                    }
                }
            }
        } else if (attacker != null) {
            dx = attacker.x - unit.x
            dy = attacker.y - unit.y
        }
        return if (dx * dx + dy * dy > 1e-4f) atan2(dy, dx) else -PI.toFloat() * 0.5f
    }

    internal fun recordShieldHit(
        unitId: Long,
        impactAngleRad: Float,
        strength: Float,
        critical: Boolean,
        nowNanos: Long = System.nanoTime(),
    ) {
        val bucket = (((unitId xor (unitId ushr 16)) * 2654435761L) ushr 24).toInt() and BUCKET_MASK
        val base = bucket * RIPPLES_PER_UNIT
        if (bucketUnitId[bucket] != unitId) {
            bucketUnitId[bucket] = unitId
            bucketWriteCursor[bucket] = 0
            for (k in 0 until RIPPLES_PER_UNIT) {
                slotUnitId[base + k] = Long.MIN_VALUE
                slotStartNanos[base + k] = 0L
            }
        } else {
            // Coalesce ultra-rapid hits striking the exact same shield spot within 75ms to avoid muddy overdraw.
            val windowNanos = (COALESCE_WINDOW_SEC * 1_000_000_000.0).toLong()
            for (k in 0 until RIPPLES_PER_UNIT) {
                val idx = base + k
                if (slotUnitId[idx] == unitId && nowNanos - slotStartNanos[idx] in 0L..windowNanos) {
                    var dAng = abs(impactAngleRad - slotImpactAngleRad[idx]) % (2f * PI.toFloat())
                    if (dAng > PI.toFloat()) dAng = 2f * PI.toFloat() - dAng
                    if (dAng <= COALESCE_ANGLE_RAD) {
                        slotStrength[idx] = max(slotStrength[idx], strength)
                        slotCritical[idx] = slotCritical[idx] || critical
                        publishFence++
                        return
                    }
                }
            }
        }
        val cursor = bucketWriteCursor[bucket] and (RIPPLES_PER_UNIT - 1)
        bucketWriteCursor[bucket] = (cursor + 1) and (RIPPLES_PER_UNIT - 1)
        val slot = base + cursor
        slotUnitId[slot] = unitId
        slotImpactAngleRad[slot] = impactAngleRad
        slotStrength[slot] = strength
        slotCritical[slot] = critical
        slotStartNanos[slot] = nowNanos
        publishFence++
    }

    // -------------------------------------------------------------------------
    // Render-Thread Shield Layer Hooks (Strictly Clipped to Shield Area & Layer)
    // -------------------------------------------------------------------------

    /**
     * Drawn at RETURN of `CustomUnit.draw(F)Z` — immediately on top of the unit's own shield sprite
     * inside the exact same unit renderOrder layer!
     */
    fun onAfterCustomUnitDraw(unit: CustomUnit) {
        if (!isEnabled() || unit.dead || unit.removed || unit.shield <= 0f || unit.shieldCooldown != 0f) return
        val meta = unit.meta ?: return
        val shieldImg = unit.getShieldImage() ?: return
        val engine = GameEngine.getInstance() ?: return
        val graphics = engine.graphics ?: return
        val atlas = getAtlas(graphics) ?: return

        // Exact shield screen radius matching CustomUnit.draw bytecode 1:1!
        val sx = unit.x - engine.cameraRenderX
        val sy = unit.y - engine.cameraRenderY - unit.height
        val rx: Float
        val ry: Float
        val bodyRotDeg: Float
        if (!meta.hasShieldImage) {
            // Default shield_mid.png (92x92, visible rim r = 45.28px) scaled by (shieldRenderRadius * 2 / 87) * 1.25.
            val r = (meta.shieldRenderRadius.toFloat() * 1.30f).coerceAtLeast(8f)
            rx = r
            ry = r
            bodyRotDeg = 0f
        } else {
            val refW = shieldImg.width.toFloat().coerceAtLeast(1f)
            val s = (meta.shieldRenderRadius * 2f / refW) * 1.25f
            rx = (shieldImg.width * 0.5f * s * 0.965f).coerceAtLeast(8f)
            ry = (shieldImg.height * 0.5f * s * 0.965f).coerceAtLeast(8f)
            bodyRotDeg = unit.getDrawAngle(false)
        }

        renderUnitShieldRipples(graphics, atlas, unit, sx, sy, rx, ry, bodyRotDeg)
    }

    /**
     * Drawn at RETURN of `ExperimentalHoverTank.draw(F)Z` — immediately on top of its rotated oval
     * `experimental_hovertank_shield.png` (`70x92` vanilla) inside the exact same shield layer!
     */
    fun onAfterExperimentalHoverTankDraw(tank: ExperimentalHoverTank) {
        if (!isEnabled() || tank.dead || tank.removed || tank.shield <= 0f || tank.shieldCooldown != 0f) return
        if (tank.getShieldImage() == null) return
        val engine = GameEngine.getInstance() ?: return
        val graphics = engine.graphics ?: return
        val atlas = getAtlas(graphics) ?: return

        val sx = tank.x - engine.cameraRenderX
        val sy = tank.y - engine.cameraRenderY - tank.height
        // experimental_hovertank_shield.png vanilla size = 70x92, visible outer rim at 96.4% -> rx=33.7, ry=44.4.
        val scale = tank.getRenderScale()
        val rx = 33.7f * scale
        val ry = 44.4f * scale
        val bodyRotDeg = tank.getDrawAngle(false)

        renderUnitShieldRipples(graphics, atlas, tank, sx, sy, rx, ry, bodyRotDeg)
    }

    private fun renderUnitShieldRipples(
        graphics: GraphicsEngine,
        atlas: BitmapOrTexture,
        unit: Unit,
        sx: Float,
        sy: Float,
        rx: Float,
        ry: Float,
        bodyRotDeg: Float,
    ) {
        val _fence = publishFence // acquire fence matching sim-thread publish
        if (_fence < 0) return

        val nowNanos = System.nanoTime()
        val unitId = unit.id
        val bucket = (((unitId xor (unitId ushr 16)) * 2654435761L) ushr 24).toInt() and BUCKET_MASK
        val base = bucket * RIPPLES_PER_UNIT
        val maxShield = unit.maxShield.coerceAtLeast(1f)
        val shieldRatio = (unit.shield / maxShield).coerceIn(0f, 1f)
        val isOval = abs(rx - ry) > 0.5f

        // 1. Render all active exact-impact geodesic ripples strictly clipped inside (rx, ry)!
        if (bucketUnitId[bucket] == unitId) {
            val durNanos = (RIPPLE_DURATION_SEC * 1_000_000_000.0).toLong()
            for (k in 0 until RIPPLES_PER_UNIT) {
                val idx = base + k
                if (slotUnitId[idx] != unitId) continue
                val startNanos = slotStartNanos[idx]
                if (startNanos == 0L) continue
                val elapsedNanos = nowNanos - startNanos
                if (elapsedNanos < 0L || elapsedNanos >= durNanos) continue

                val t = (elapsedNanos.toFloat() / durNanos.toFloat()).coerceIn(0f, 1f)
                val frameIdx = (t * FRAME_COUNT).toInt().coerceIn(0, FRAME_COUNT - 1)
                val impactAngleRad = slotImpactAngleRad[idx]
                val strength = slotStrength[idx]
                val critical = slotCritical[idx] || shieldRatio < 0.25f

                // Smooth attack + lingering harmonic decay curve.
                val fadeIn = (t / 0.08f).coerceIn(0f, 1f)
                val inv = 1f - t
                val envelope = fadeIn * inv * (0.35f + 0.65f * sqrt(inv))
                val alphaByte = (envelope * strength * 238f).roundToInt().coerceIn(0, 245)
                if (alphaByte < 8) continue

                val tint = when {
                    critical -> criticalRippleTint
                    shieldRatio < 0.50f -> damagedRippleTint
                    else -> healthyRippleTint
                }
                drawClippedDomeFrame(
                    graphics = graphics,
                    atlas = atlas,
                    src = FRAME_RECTS[frameIdx],
                    sx = sx,
                    sy = sy,
                    rx = rx,
                    ry = ry,
                    bodyRotDeg = bodyRotDeg,
                    isOval = isOval,
                    impactAngleRad = impactAngleRad,
                    tint = tint,
                    alphaByte = alphaByte,
                )
            }
        }

        // 2. Subtle critical-low shield (< 25%) unstable crimson-violet dome tremor strictly inside shield boundary!
        if (shieldRatio < 0.25f) {
            val tVis = WorldCombatParticles.currentVisualTime()
            val phase = ((unitId and 255L).toFloat()) * 0.61f
            val flick = sin(tVis * 24f + phase * 2.3f) * sin(tVis * 15f + phase)
            if (flick > 0.05f) {
                val severity = ((0.25f - shieldRatio) / 0.25f).coerceIn(0f, 1f)
                val alphaByte = (severity * flick * 140f).roundToInt().coerceIn(0, 145)
                if (alphaByte >= 10) {
                    val spinRad = (tVis * 1.4f + phase) % (2f * PI.toFloat())
                    drawClippedDomeFrame(
                        graphics = graphics,
                        atlas = atlas,
                        src = FRAME_RECTS[5],
                        sx = sx,
                        sy = sy,
                        rx = rx,
                        ry = ry,
                        bodyRotDeg = bodyRotDeg,
                        isOval = isOval,
                        impactAngleRad = spinRad,
                        tint = criticalRippleTint,
                        alphaByte = alphaByte,
                    )
                }
            }
        }

        ripplePaint.setColorFilter(null)
    }

    /**
     * Draws one geodesic ripple frame mathematically guaranteed to stay 100% inside the circular
     * (`rx == ry`) or rotated elliptical (`rx != ry`) shield boundary while aligning its 12-o'clock
     * impact origin to [impactAngleRad].
     */
    private fun drawClippedDomeFrame(
        graphics: GraphicsEngine,
        atlas: BitmapOrTexture,
        src: Rect,
        sx: Float,
        sy: Float,
        rx: Float,
        ry: Float,
        bodyRotDeg: Float,
        isOval: Boolean,
        impactAngleRad: Float,
        tint: LightingColorFilter,
        alphaByte: Int,
    ) {
        ripplePaint.setColorFilter(tint)
        ripplePaint.setARGB(alphaByte, 255, 255, 255)
        graphics.save()
        try {
            if (!isOval) {
                // Circular shield: single rotation maps 12 o'clock (-Y) directly onto impactAngleRad!
                val rotDeg = impactAngleRad * RAD_TO_DEG + 90f
                graphics.rotate(rotDeg, sx, sy)
                dstRect.set(sx - rx, sy - rx, sx + rx, sy + rx)
                graphics.drawImage(atlas, src, dstRect, ripplePaint)
            } else {
                // Oval hull shield (e.g. ExperimentalHoverTank): map impact vector into unit-circle space,
                // then bijectively stretch the clipped circle onto the exact rotated ellipse!
                val localImpactDeg = computeOvalLocalImpactDeg(impactAngleRad, bodyRotDeg, rx, ry)
                graphics.rotate(bodyRotDeg, sx, sy)
                graphics.scaleAroundPoint(1f, ry / rx, sx, sy)
                graphics.rotate(localImpactDeg, sx, sy)
                dstRect.set(sx - rx, sy - rx, sx + rx, sy + rx)
                graphics.drawImage(atlas, src, dstRect, ripplePaint)
            }
        } finally {
            graphics.restore()
        }
    }

    internal fun computeOvalLocalImpactDeg(
        impactAngleRad: Float,
        bodyRotDeg: Float,
        rx: Float,
        ry: Float,
    ): Float {
        val dx = cos(impactAngleRad)
        val dy = sin(impactAngleRad)
        val invBodyRad = -bodyRotDeg * DEG_TO_RAD
        val c = cos(invBodyRad)
        val s = sin(invBodyRad)
        val lx = dx * c - dy * s
        val ly = dx * s + dy * c
        val ux = lx / rx.coerceAtLeast(1f)
        val uy = ly / ry.coerceAtLeast(1f)
        return atan2(uy, ux) * RAD_TO_DEG + 90f
    }

    // -------------------------------------------------------------------------
    // Procedural 8-Frame 3D Spherical Geodesic Shield-Ripple Atlas (512x256)
    // -------------------------------------------------------------------------

    private fun getAtlas(graphics: GraphicsEngine): BitmapOrTexture? {
        if (failed) return null
        val existing = cachedTexture
        if (existing != null && canShareVfxAtlasGraphics(cachedGraphics, graphics)) return existing
        cachedTexture?.disposeBitmap()
        cachedTexture = null
        cachedGraphics = null
        return runCatching {
            val pixels = cachedPixels ?: generateShieldRippleAtlasPixels().also { cachedPixels = it }
            runCatching { graphics.flushBitmap() }
            val texture = graphics.createImageImpl(ATLAS_WIDTH, ATLAS_HEIGHT, true)
            texture.ensurePixelData()
            for (y in 0 until ATLAS_HEIGHT) {
                val row = y * ATLAS_WIDTH
                for (x in 0 until ATLAS_WIDTH) {
                    texture.setPixel(x, y, pixels[row + x])
                }
            }
            texture.commitPixelData()
            configureSmoothVfxAtlasTexture(graphics, texture)
            cachedGraphics = graphics
            cachedTexture = texture
            texture
        }.onFailure {
            failed = true
        }.getOrNull()
    }

    /**
     * Generates the 8-frame `512x256` 3D hemisphere geodesic shield-ripple atlas deterministically.
     *
     * Every pixel outside `r <= 0.992` (unit circle centered in each `128x128` cell) is STRICTLY
     * transparent (`alpha == 0`), guaranteeing zero spillover outside the unit's circular/oval shield!
     */
    internal fun generateShieldRippleAtlasPixels(): IntArray {
        val pixels = IntArray(ATLAS_WIDTH * ATLAS_HEIGHT)
        // Impact origin sits near 12 o'clock on the 3D shield hemisphere: N_hit = (0, -0.80, 0.60).
        val hitY = -0.80f
        val hitZ = sqrt(1f - hitY * hitY) // 0.60f

        for (frame in 0 until FRAME_COUNT) {
            val col = frame and 3
            val row = frame ushr 2
            val ox = col * FRAME_SIZE
            val oy = row * FRAME_SIZE
            // Normalized animation progression t in [0.05 .. 0.95] across frames 0..7.
            val t = (frame + 0.45f) / FRAME_COUNT.toFloat()
            val easedT = 1f - (1f - t) * (1f - t)

            // Primary spherical geodesic wavefront radius (radians across the dome: 0.14 -> 2.38 rad).
            val waveR = 0.14f + easedT * 2.24f
            val waveW = 0.145f + t * 0.085f
            // Secondary trailing interference crest behind primary wavefront ("涟漪" double-ring feel!).
            val wave2R = waveR - 0.34f
            val wave2W = 0.105f + t * 0.055f
            val wave2Gain = smoothstep(0.10f, 0.36f, t) * 0.56f
            // Tertiary fine inner ripple ring
            val wave3R = waveR - 0.62f
            val wave3W = 0.085f + t * 0.045f
            val wave3Gain = smoothstep(0.28f, 0.56f, t) * 0.32f

            // Localized impact core flash fades sharply as energy propagates away as ripples.
            val impactCoreFade = exp(-t * 4.4f)
            val impactDisturbFade = exp(-t * 2.2f)

            val half = (FRAME_SIZE - 4) * 0.5f // 62px radius inside 124x124 usable area (2px gutter)
            val cx = ox + FRAME_SIZE * 0.5f
            val cy = oy + FRAME_SIZE * 0.5f

            for (py in oy + 2 until oy + FRAME_SIZE - 2) {
                val v = (py + 0.5f - cy) / half
                for (px in ox + 2 until ox + FRAME_SIZE - 2) {
                    val u = (px + 0.5f - cx) / half
                    val rSq = u * u + v * v
                    if (rSq >= 0.992f * 0.992f) continue // STRICT mathematical circle clip!

                    val r = sqrt(rSq)
                    val z = sqrt(max(0f, 1f - rSq))
                    // Smooth 1.5px anti-aliased boundary right at the shield's outer edge.
                    val circleClip = 1f - smoothstep(0.952f, 0.992f, r)

                    // 3D spherical geodesic distance from the exact hit point N_hit = (0, hitY, hitZ).
                    val cosGeo = (v * hitY + z * hitZ).coerceIn(-1f, 1f)
                    val geo = acos(cosGeo)

                    // 1. Expanding primary, secondary & tertiary geodesic ripple wavefronts!
                    val d1 = (geo - waveR) / waveW
                    val crest1 = exp(-d1 * d1)
                    val d2 = (geo - wave2R) / wave2W
                    val crest2 = if (wave2R > 0.02f) exp(-d2 * d2) * wave2Gain else 0f
                    val d3 = (geo - wave3R) / wave3W
                    val crest3 = if (wave3R > 0.02f) exp(-d3 * d3) * wave3Gain else 0f

                    // Fine harmonic phase-ripple oscillations inside the disturbed wake behind the leading crest.
                    val behindMask = (1f - smoothstep(waveR - 0.04f, waveR + 0.14f, geo)) *
                        smoothstep(max(0f, waveR - 0.92f), max(0.05f, waveR - 0.18f), geo)
                    val harmonic = (0.5f + 0.5f * sin((geo - waveR) * 26.0f)) * behindMask * 0.30f

                    val waveEnergy = (crest1 + crest2 + crest3 + harmonic).coerceIn(0f, 1.45f)

                    // 2. Physically refracted / disturbed hexagonal honeycomb lattice on the curved dome!
                    // Project onto slightly curved hemisphere coordinates AND displace radially along the passing wave!
                    val domeWarp = 1.0f + (1.0f - z) * 0.36f
                    val dirLen = hypot(u, v - hitY).coerceAtLeast(0.001f)
                    val dispAmt = (sin((geo - waveR) * 16.0f) * crest1 * 0.085f +
                        sin((geo - wave2R) * 18.0f) * crest2 * 0.045f +
                        exp(-geo * 3.8f) * impactDisturbFade * 0.09f)
                    val su = (u * domeWarp + (u / dirLen) * dispAmt) * 5.6f
                    val sv = (v * domeWarp + ((v - hitY) / dirLen) * dispAmt) * 5.6f
                    val hexEdge = hexGridEdgeIntensity(su, sv)

                    // Hex cells illuminate brightly ONLY along the passing disturbance & struck zone (never static!).
                    val hexReveal = (waveEnergy * 0.92f + exp(-geo * 2.9f) * impactDisturbFade * 0.85f).coerceIn(0f, 1.35f)
                    val hexGlow = hexEdge * hexReveal

                    // 3. Localized impact-point energy disturbance & plasma flash (tight at N_hit on early frames).
                    val impactSpot = exp(-(geo * geo) / (0.045f + t * 0.04f)) * impactCoreFade * 1.15f
                    val impactHalo = exp(-geo * 3.4f) * impactDisturbFade * 0.42f

                    // 4. Curved spherical Fresnel shield rim coupling: rim flares cleanly ONLY where the wave wraps past it!
                    val fresnel = (1f - z).pow(2.4f)
                    val rimCoupling = fresnel * (waveEnergy * 0.88f + impactHalo * 0.75f)

                    // Combine layered luminance (white-hot crest + luminous cyan hex mesh + deep electric Fresnel glow).
                    val rawIntensity = (
                        crest1 * 0.72f +
                            crest2 * 0.42f +
                            crest3 * 0.24f +
                            hexGlow * 0.82f +
                            impactSpot * 0.95f +
                            impactHalo * 0.32f +
                            rimCoupling * 0.78f
                        ) * circleClip

                    if (rawIntensity <= 0.008f) continue

                    val alpha = (rawIntensity.coerceIn(0f, 1f).pow(0.84f) * 255f).roundToInt().coerceIn(0, 255)
                    // Hot white core on impact spot & leading crest peak; cool rich cyan-blue in trailing ripples & hex edges.
                    val hotness = ((impactSpot * 0.95f + crest1 * 0.58f + hexGlow * 0.38f) * circleClip).coerceIn(0f, 1f)
                    val rCh = ((0.55f + 0.45f * hotness) * 255f).roundToInt().coerceIn(0, 255)
                    val gCh = ((0.84f + 0.16f * hotness) * 255f).roundToInt().coerceIn(0, 255)
                    val bCh = 255
                    pixels[py * ATLAS_WIDTH + px] = (alpha shl 24) or (rCh shl 16) or (gCh shl 8) or bCh
                }
            }
        }
        return pixels
    }

    /** Crisp anti-aliased hexagonal honeycomb border distance field in [0..1]. */
    private fun hexGridEdgeIntensity(x: Float, y: Float): Float {
        val s3 = 1.7320508f
        val q = (2f / 3f) * x
        val r = (-1f / 3f) * x + (s3 / 3f) * y
        val s = -q - r
        var rq = floor(q + 0.5f)
        var rr = floor(r + 0.5f)
        val rs = floor(s + 0.5f)
        val dq = abs(rq - q)
        val dr = abs(rr - r)
        val ds = abs(rs - s)
        if (dq > dr && dq > ds) {
            rq = -rr - rs
        } else if (dr > ds) {
            rr = -rq - rs
        }
        val hx = 1.5f * rq
        val hy = s3 * (rr + 0.5f * rq)
        val lx = abs(x - hx)
        val ly = abs(y - hy)
        val hexDist = max(ly * 0.8660254f + lx * 0.5f, lx)
        // Bright sharp hexagonal lattice edge near hexDist = 0.866, plus subtle inner cell sheen.
        val border = smoothstep(0.66f, 0.84f, hexDist)
        val innerFacet = (1f - smoothstep(0.0f, 0.82f, hexDist)) * 0.16f
        return (border + innerFacet).coerceIn(0f, 1f)
    }

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / (edge1 - edge0).coerceAtLeast(1e-5f)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun isEnabled(): Boolean =
        WorldGraphicsEnhancements.isEnhancedWorldRenderingEnabled() &&
            WorldGraphicsEnhancements.combatParticlesEnabled()
}
