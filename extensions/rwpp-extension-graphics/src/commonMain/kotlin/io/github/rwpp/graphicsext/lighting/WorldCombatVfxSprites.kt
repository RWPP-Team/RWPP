/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphicsext.lighting

import android.graphics.Rect
import com.corrodinggames.rts.gameFramework.render.BitmapOrTexture
import com.corrodinggames.rts.gameFramework.render.GraphicsEngine
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Procedural 512x1024 realistic combat VFX sprite atlas baked once on demand into a single
 * GPU-friendly [BitmapOrTexture] (power-of-two dimensions, linear filtering, 2px gutters).
 *
 * Replaces bare geometric vector primitives with organic FBM-textured sprites tailored to Rusted
 * Warfare's gritty realistic aesthetic:
 * - 8-frame animated volumetric explosion fireball flipbook (incandescent core -> fiery billow -> dark soot)
 * - Directional forward-arc muzzle blast fan + explosive micro-particle arc spray (cannon heft & impulse)
 * - Feathered elliptical & circular atmospheric shockwaves + forward bow-shock crescent
 * - Jagged charred ground scorch crater decal (drawn under units on land)
 * - Directional top-left shaded billowing smoke clouds, earthy dust clumps, and foamy water splashes
 * - Tapered glowing impulse streaks, hot spark flecks, optical 4-point flares, charge vortex, and jagged shrapnel
 * - High-resolution 128x128 anti-aliased branching high-voltage lightning starbursts, forked arcs, & corona rings
 */
internal object WorldCombatVfxSprites {
    const val ATLAS_WIDTH = 512
    const val ATLAS_HEIGHT = 1024
    const val ATLAS_SIZE = ATLAS_WIDTH

    // Sprite cell Rects (with 2px transparent inner padding to prevent bilinear bleeding).
    val FIREBALL_FRAMES: Array<Rect> = Array(8) { i ->
        Rect(i * 64 + 2, 2, (i + 1) * 64 - 2, 62)
    }
    val MUZZLE_BLAST_FAN = Rect(2, 66, 126, 190)
    val ELLIPTICAL_SHOCKWAVE = Rect(130, 66, 254, 126)
    val SOFT_MIST_SHOCK = Rect(130, 130, 254, 190)
    val CIRCULAR_SHOCKWAVE = Rect(258, 66, 382, 190)
    val GROUND_SCORCH = Rect(386, 66, 510, 190)

    val SMOKE_PUFF_A = Rect(2, 194, 62, 254)
    val SMOKE_PUFF_B = Rect(66, 194, 126, 254)
    val DUST_CLUMP = Rect(130, 194, 190, 254)
    val WATER_SPLASH = Rect(194, 194, 254, 254)
    val OPTICAL_FLARE = Rect(258, 194, 318, 254)
    val SOFT_GLOW = Rect(322, 194, 382, 254)
    val MUZZLE_FLASH_CORE = Rect(386, 194, 446, 254)
    val CHARGE_VORTEX = Rect(450, 194, 510, 254)

    val LONG_STREAK = Rect(2, 258, 62, 318)
    val SPARK_FLECK = Rect(66, 258, 126, 318)
    val DEBRIS_SHARD_A = Rect(130, 258, 190, 318)
    val DEBRIS_SHARD_B = Rect(194, 258, 254, 318)
    val DEBRIS_SHARD_C = Rect(258, 258, 318, 318)
    val SHELL_CASING = Rect(450, 258, 510, 318)
    val IMPULSE_ARC_BURST = Rect(322, 258, 446, 382)
    val SHOCK_ARC_CRESCENT = Rect(2, 322, 126, 382)
    val WATER_RING = Rect(130, 322, 254, 382)
    val CASING_SHADOW = Rect(258, 322, 318, 382)
    val BOW_WAVE_CHEVRON = Rect(2, 386, 126, 446)
    val WAKE_FOAM_STREAK = Rect(130, 386, 254, 446)
    val TRACER_SHELL = Rect(258, 386, 318, 446)
    val LASER_BEAM_CORE = Rect(322, 386, 382, 446)
    val ENERGY_PLASMA_BURST = Rect(386, 386, 446, 446)
    val ENERGY_PLASMA_RING = Rect(450, 386, 510, 446)

    // Row 7: Barrel overheat sleeve, refractive heat-shimmer normal puff, unified flame plumes, factory doors & bay glow.
    val BARREL_HEAT_GLOW = Rect(2, 450, 62, 510)
    val HEAT_SHIMMER_NORMAL = Rect(66, 450, 126, 510)
    val FLAME_TONGUE = Rect(130, 450, 190, 510)
    val FLAME_PLUME = Rect(194, 450, 254, 510)
    val FACTORY_DOOR_PANEL = Rect(258, 450, 382, 510)
    val FACTORY_BAY_GLOW = Rect(386, 450, 510, 510)

    // Rows 8-9 (y = 512..640): 128x128 HD anti-aliased high-voltage lightning detonation sprites.
    val LIGHTNING_BURST_A = Rect(2, 514, 126, 638)
    val LIGHTNING_BURST_B = Rect(130, 514, 254, 638)
    val LIGHTNING_ARC_BOLT = Rect(258, 514, 382, 638)
    val LIGHTNING_CORONA_RING = Rect(386, 514, 510, 638)

    // Rows 10-11 (y = 640..768): 128x128 HD VTOL turbine rotor blades, supersonic afterburner plume, Laser Defence reticle, & hex shield ripple.
    val TURBINE_ROTOR_BLADES = Rect(2, 642, 126, 766)
    val AFTERBURNER_PLUME = Rect(130, 642, 254, 766)
    val LASER_DEFENCE_RETICLE = Rect(258, 642, 382, 766)
    val HEX_SHIELD_RIPPLE = Rect(386, 642, 510, 766)

    // Rows 12-13 (y = 768..896): supersonic vapor cone, tank tread tracks, 3D deep impact crater, naval oil slick, & holo construction blueprint.
    val SONIC_BOOM_CONE = Rect(2, 770, 126, 894)
    val TREAD_TRACK_MARK = Rect(130, 770, 190, 894)
    val CRATER_DEEP_3D = Rect(194, 770, 318, 894)
    val OIL_SLICK_IRIDESCENT = Rect(322, 770, 446, 894)
    val HOLO_BLUEPRINT_SCAN = Rect(450, 770, 510, 894)

    private var cachedPixels: IntArray? = null
    private var cachedGraphics: GraphicsEngine? = null
    private var cachedTexture: BitmapOrTexture? = null
    private var failed = false

    fun getAtlas(graphics: GraphicsEngine): BitmapOrTexture? {
        if (failed) return null
        val existing = cachedTexture
        if (existing != null && canShareVfxAtlasGraphics(cachedGraphics, graphics)) return existing
        cachedTexture?.disposeBitmap()
        cachedTexture = null
        cachedGraphics = null
        return runCatching {
            val pixels = cachedPixels ?: generateAtlasPixels().also { cachedPixels = it }
            runCatching { graphics.flushBitmap() }
            val texture = graphics.createImageImpl(ATLAS_WIDTH, ATLAS_HEIGHT, true)
            texture.hasTransparency = true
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
        }.onFailure { err ->
            failed = true
            runCatching {
                com.corrodinggames.rts.gameFramework.GameEngine.logWarning(
                    "RWPP combat VFX atlas init failed: ${err.message}",
                )
            }
        }.getOrNull()
    }

    fun dispose() {
        cachedTexture?.disposeBitmap()
        cachedTexture = null
        cachedGraphics = null
        failed = false
    }

    /** Generates the complete 512x1024 ARGB pixel buffer deterministically in pure Kotlin. */
    internal fun generateAtlasPixels(): IntArray {
        val pixels = IntArray(ATLAS_WIDTH * ATLAS_HEIGHT)

        // Row 0: 8-frame volumetric animated explosion fireball flipbook.
        for (frame in 0 until 8) {
            paintFireballFrame(pixels, frame * 64, 0, 64, frame)
        }

        // Rows 1-2: Hero muzzle blast, shockwaves, and ground scorch.
        paintMuzzleBlastFan(pixels, 0, 64, 128)
        paintEllipticalShockwave(pixels, 128, 64, 128, 64, tight = true)
        paintEllipticalShockwave(pixels, 128, 128, 128, 64, tight = false)
        paintCircularShockwave(pixels, 256, 64, 128)
        paintGroundScorch(pixels, 384, 64, 128)

        // Row 3: Shaded smoke clouds, dust, water splash, flares, charge vortex.
        paintSmokePuff(pixels, 0, 192, 64, seed = 11, wispy = false)
        paintSmokePuff(pixels, 64, 192, 64, seed = 37, wispy = true)
        paintDustClump(pixels, 128, 192, 64)
        paintWaterSplash(pixels, 192, 192, 64)
        paintOpticalFlare(pixels, 256, 192, 64)
        paintSoftGlow(pixels, 320, 192, 64)
        paintMuzzleFlashCore(pixels, 384, 192, 64)
        paintChargeVortex(pixels, 448, 192, 64)

        // Rows 4-5: High-speed streaks, sparks, jagged shrapnel, and forward-arc impulse particle burst.
        paintLongStreak(pixels, 0, 256, 64)
        paintSparkFleck(pixels, 64, 256, 64)
        paintDebrisShard(pixels, 128, 256, 64, variant = 0)
        paintDebrisShard(pixels, 192, 256, 64, variant = 1)
        paintDebrisShard(pixels, 256, 256, 64, variant = 2)
        paintShellCasing(pixels, 448, 256, 64)
        paintImpulseArcBurst(pixels, 320, 256, 128)
        paintShockArcCrescent(pixels, 0, 320, 128, 64)
        paintWaterRing(pixels, 128, 320, 128, 64)
        paintCasingShadow(pixels, 256, 320, 64)
        paintBowWaveChevron(pixels, 0, 384, 128, 64)
        paintWakeFoamStreak(pixels, 128, 384, 128, 64)
        paintTracerShell(pixels, 256, 384, 64)
        paintLaserBeamCore(pixels, 320, 384, 64)
        paintEnergyPlasmaBurst(pixels, 384, 384, 64)
        paintEnergyPlasmaRing(pixels, 448, 384, 64)

        // Row 7: Directional barrel overheat sleeve, heat-shimmer normal puff, unified flames, factory blast doors.
        paintBarrelHeatGlow(pixels, 0, 448, 64)
        paintHeatShimmerNormal(pixels, 64, 448, 64)
        paintFlameTongue(pixels, 128, 448, 64, billowing = false)
        paintFlameTongue(pixels, 192, 448, 64, billowing = true)
        paintFactoryDoorPanel(pixels, 256, 448, 128, 64)
        paintFactoryBayGlow(pixels, 384, 448, 128, 64)

        // Rows 8-9: 128x128 HD anti-aliased high-voltage lightning starbursts, forked arcs, and corona ring.
        paintLightningBurst(pixels, 0, 512, 128, seed = 2111, webLoops = false)
        paintLightningBurst(pixels, 128, 512, 128, seed = 3467, webLoops = true)
        paintLightningArcBolt(pixels, 256, 512, 128)
        paintLightningCoronaRing(pixels, 384, 512, 128)

        // Rows 10-11: 128x128 VTOL turbine rotor blades, supersonic jet afterburner plume, Laser Defence reticle, & hex shield ripple.
        paintTurbineRotorBlades(pixels, 0, 640, 128)
        paintAfterburnerPlume(pixels, 128, 640, 128)
        paintLaserDefenceReticle(pixels, 256, 640, 128)
        paintHexShieldRipple(pixels, 384, 640, 128)

        // Rows 12-13: supersonic vapor cone, tank tread tracks, 3D deep impact crater, naval oil slick, & holo construction blueprint.
        paintSonicBoomCone(pixels, 0, 768, 128)
        paintTreadTrackMark(pixels, 128, 768, 64, 128)
        paintDeep3dCrater(pixels, 192, 768, 128)
        paintIridescentOilSlick(pixels, 320, 768, 128)
        paintHoloBlueprintScan(pixels, 448, 768, 64, 128)

        return pixels
    }

    // -------------------------------------------------------------------------
    // Individual Realistic Sprite Painters
    // -------------------------------------------------------------------------

    /**
     * 8-frame organic turbulent fireball flipbook (pre-colored full RGBA):
     * Frame 0: incandescent white-hot flash + jagged blast spikes
     * Frame 1-2: violent billowing yellow-orange combustion core with first soot rims
     * Frame 3-4: rolling orange fire seams encased in dark charcoal smoke pockets
     * Frame 5-7: cooling red embers fading inside dispersing charred smoke tendrils
     */
    private fun paintFireballFrame(buf: IntArray, ox: Int, oy: Int, size: Int, frame: Int) {
        val t = frame / 7f
        val radius = when (frame) {
            0 -> 0.48f
            1 -> 0.68f
            2 -> 0.80f
            3 -> 0.88f
            4 -> 0.92f
            5 -> 0.96f
            6 -> 0.98f
            else -> 1.0f
        }
        val heatScale = when (frame) {
            0 -> 1.20f
            1 -> 0.96f
            2 -> 0.72f
            3 -> 0.46f
            4 -> 0.24f
            5 -> 0.10f
            6 -> 0.03f
            else -> 0.0f
        }
        val hollow = smoothstep(0.28f, 0.86f, t) * 0.62f
        val radialZoom = 1f / (0.60f + t * 0.78f)
        val drift = t * 1.35f
        val spikeStr = (1f - smoothstep(0f, 0.42f, t)) * 0.28f
        val maxR = min(1.02f, radius * 1.75f)
        val maxRSq = maxR * maxR

        for (py in 2 until size - 2) {
            val ny = (py + 0.5f) / size * 2f - 1f
            val nySq = ny * ny
            if (nySq > maxRSq) continue
            for (px in 2 until size - 2) {
                val nx = (px + 0.5f) / size * 2f - 1f
                val rSq = nx * nx + nySq
                if (rSq > maxRSq) continue
                val r = sqrt(rSq)

                // Radially expanding + curling domain-warped FBM so every frame visibly billows & breaks up.
                val ex = nx * radialZoom
                val ey = ny * radialZoom
                val wx = ex * 2.5f + fbm(ex * 2.2f + 3.1f + drift, ey * 2.2f - drift * 0.7f, 4, 101) * 0.85f
                val wy = ey * 2.5f + fbm(ex * 2.2f - 5.4f - drift * 0.6f, ey * 2.2f + drift, 4, 137) * 0.85f
                val cloud = fbm(wx + t * 0.5f, wy - t * 0.4f, 4, 211)
                val fine = fbm(ex * 6.0f - t * 2.1f, ey * 6.0f + t * 1.7f, 3, 277)

                // Sharp ignition blast spikes in frames 0-2 only.
                val spikes = if (spikeStr > 0.001f) {
                    val ang = atan2(ny, nx)
                    val rayNoise = valueNoise(ang * 4.2f + 7.2f, r * 1.8f - t * 2.4f, 313)
                    rayNoise * rayNoise * spikeStr
                } else {
                    0f
                }

                val effectiveR = r / radius
                // Late frames erode into broken wispy smoke curls instead of a solid dark blob.
                val erode = smoothstep(0.50f, 1.0f, t) * (0.48f - cloud * 0.46f)
                val edge = 1f - effectiveR + (cloud - 0.48f) * (0.50f + t * 0.36f) + (fine - 0.5f) * 0.18f + spikes - erode
                val hollowCut = hollow * (1f - smoothstep(0.05f, 0.74f, effectiveR)) * (0.55f + (1f - cloud) * 0.90f)
                val density = (edge - hollowCut) * (1f - smoothstep(0.84f, 1.0f, r))
                if (density <= 0.02f) continue

                val alphaBase = smoothstep(0.03f, 0.24f + t * 0.28f, density) * (1f - smoothstep(0.45f, 1.0f, t) * 0.86f)
                if (alphaBase <= 0.01f) continue

                // Temperature field: hot furnace core + incandescent turbulent seams inside billowing smoke.
                val coreBias = (1f - effectiveR * 0.82f).coerceIn(0f, 1f)
                val seamHot = smoothstep(0.32f, 0.78f, cloud * 0.68f + fine * 0.38f)
                val temp = (coreBias * 0.84f + seamHot * 0.52f) * heatScale +
                    (if (frame == 0) (1f - r).coerceIn(0f, 1f) * 0.72f else 0f)

                val shade = (0.72f - (nx * 0.24f + ny * 0.24f) + (cloud - 0.5f) * 0.42f).coerceIn(0.26f, 1.16f)
                var cr = 0.17f * shade
                var cg = 0.14f * shade
                var cb = 0.13f * shade

                if (temp > 0.18f) {
                    val fRed = smoothstep(0.18f, 0.42f, temp)
                    val fOrg = smoothstep(0.36f, 0.66f, temp)
                    val fYel = smoothstep(0.62f, 0.88f, temp)
                    val fWht = smoothstep(0.84f, 1.12f, temp)

                    cr = lerp(cr, 0.80f, fRed)
                    cg = lerp(cg, 0.19f, fRed)
                    cb = lerp(cb, 0.04f, fRed)

                    cr = lerp(cr, 1.00f, fOrg)
                    cg = lerp(cg, 0.50f, fOrg)
                    cb = lerp(cb, 0.08f, fOrg)

                    cr = lerp(cr, 1.00f, fYel)
                    cg = lerp(cg, 0.88f, fYel)
                    cb = lerp(cb, 0.36f, fYel)

                    cr = lerp(cr, 1.00f, fWht)
                    cg = lerp(cg, 0.99f, fWht)
                    cb = lerp(cb, 0.92f, fWht)
                }

                val sootEdge = smoothstep(0.30f, 0.04f, density) * smoothstep(0.08f, 0.45f, t)
                cr = lerp(cr, 0.11f * shade, sootEdge * 0.78f)
                cg = lerp(cg, 0.09f * shade, sootEdge * 0.78f)
                cb = lerp(cb, 0.085f * shade, sootEdge * 0.78f)

                setPixel(buf, ox + px, oy + py, cr, cg, cb, alphaBase)
            }
        }
    }

    /**
     * Signature cannon-fire forward-arc blast plume (128x128, origin at (64, 114), pointing -Y).
     * Bursts abruptly from a point into a ~116° forward shock-spray arc with:
     * - blazing point-source muzzle root
     * - ragged supersonic radial gas filaments & turbulent spray jets
     * - leading compressed bow-shock crescent riding the front of the arc
     */
    private fun paintMuzzleBlastFan(buf: IntArray, ox: Int, oy: Int, size: Int) {
        val anchorX = size * 0.5f
        val anchorY = size * 0.89f
        val maxDist = size * 0.80f
        val maxDistSq = maxDist * maxDist
        val halfCone = 0.96f // ~55 deg half-angle (~110 deg total forward fan)

        for (py in 2 until size - 2) {
            val dy = anchorY - (py + 0.5f) // +Y here means forward along barrel
            if (dy < -10f || dy > maxDist) continue
            val dySq = dy * dy
            for (px in 2 until size - 2) {
                val dx = (px + 0.5f) - anchorX
                val distSq = dx * dx + dySq
                if (distSq > maxDistSq) continue
                val angle = atan2(dx, max(dy, 0.001f)) // 0 = straight ahead, +-PI/2 = sideways
                val absAng = abs(angle)
                if (absAng > halfCone + 0.24f && distSq > 144f) continue
                val dist = sqrt(distSq)
                val rn = (dist / maxDist).coerceIn(0f, 1f)

                // Ragged high-frequency radial spray rays shooting outward from the muzzle point.
                val ray1 = valueNoise(angle * 16.0f + 2.3f, rn * 2.2f, 401)
                val ray2 = valueNoise(angle * 31.0f - 4.1f, rn * 3.8f, 439)
                val rayMix = ray1 * 0.62f + ray2 * 0.38f
                val rays = rayMix * sqrt(rayMix)

                // Turbulent powder-gas breakup along the spray length.
                val gas = fbm(dx * 0.075f + 1.7f, dy * 0.055f - 2.3f, 4, 467)
                val coneMask = 1f - smoothstep(halfCone * 0.42f, halfCone + (rays - 0.3f) * 0.22f, absAng)

                // Length falloff with ragged jagged tips per ray.
                val angNorm = absAng / (halfCone + 0.2f)
                val tipReach = (0.58f + rays * 0.42f + (gas - 0.45f) * 0.24f) * (1f - angNorm * angNorm * 0.36f)
                val body = coneMask * (1f - smoothstep(tipReach * 0.35f, tipReach, rn)) * (0.45f + rays * 0.72f + gas * 0.35f)

                // Compact blazing ignition root right at muzzle mouth.
                val muzzleRoot = exp(-(dx * dx * 0.022f + sq(dy - 4f) * 0.014f)) * smoothstep(-6f, 4f, dy)

                // Compressed crescent bow-shock arc riding ahead of the blast spray!
                val bowCenter = 0.68f + (gas - 0.5f) * 0.08f
                val bowWidth = 0.11f
                val bowRing = exp(-sq((rn - bowCenter) / bowWidth)) *
                    (1f - smoothstep(halfCone * 0.55f, halfCone * 1.05f, absAng)) *
                    (0.55f + ray2 * 0.55f) * 0.68f

                // Scattered fine forward impulse sparks embedded inside the blast fan.
                val sparkField = valueNoise(angle * 48f, rn * 28f, 509)
                val microSparks = smoothstep(0.84f, 0.97f, sparkField) * coneMask * smoothstep(0.15f, 0.45f, rn) * (1f - smoothstep(0.75f, 0.98f, rn))

                val alpha = (body * 0.72f + muzzleRoot * 1.00f + bowRing * 0.70f + microSparks * 0.90f) *
                    (1f - smoothstep(0.84f, 1.0f, rn))
                if (alpha <= 0.012f) continue

                // Pre-colored blackbody cannon blast: pale-gold throat -> fiery orange-amber spray -> dark gunsmoke tips!
                val invRn = 1f - rn
                val temp = (muzzleRoot * 1.15f + microSparks * 0.95f + invRn * (0.30f + 0.70f * sqrt(invRn)) * (0.48f + rays * 0.42f)).coerceIn(0f, 1.15f)
                val fOrg = smoothstep(0.20f, 0.52f, temp)
                val fYel = smoothstep(0.50f, 0.82f, temp)
                val fWht = smoothstep(0.84f, 1.12f, temp)

                // Dark warm charcoal-umber powder smoke base at outer tips for real depth & contrast.
                var r = 0.24f + gas * 0.12f
                var g = 0.20f + gas * 0.09f
                var b = 0.17f + gas * 0.07f

                r = lerp(r, 0.96f, fOrg)
                g = lerp(g, 0.42f, fOrg)
                b = lerp(b, 0.08f, fOrg)

                r = lerp(r, 1.00f, fYel)
                g = lerp(g, 0.78f, fYel)
                b = lerp(b, 0.26f, fYel)

                r = lerp(r, 1.00f, fWht)
                g = lerp(g, 0.97f, fWht)
                b = lerp(b, 0.84f, fWht)
                setPixel(buf, ox + px, oy + py, r, g, b, alpha.coerceIn(0f, 0.96f))
            }
        }
    }

    /**
     * Secondary forward-arc explosive micro-particle spray (128x128, origin at (64, 114), pointing -Y).
     * Creates that sharp, gritty shotgun/cannon impulse cloud of dozens of hot shredded particles
     * & powder flecks bursting suddenly into a forward arc!
     */
    private fun paintImpulseArcBurst(buf: IntArray, ox: Int, oy: Int, size: Int) {
        val anchorX = size * 0.5f
        val anchorY = size * 0.89f
        val maxDist = size * 0.82f

        // Stamp 44 deterministic sharp radial impulse flecks & mini-streaks along a forward arc (-58°..+58°).
        var rng = 0x1A2B3C4D
        fun rand(): Float {
            rng = rng xor (rng shl 13)
            rng = rng xor (rng ushr 17)
            rng = rng xor (rng shl 5)
            return (rng ushr 8).toFloat() / 16777216f
        }

        // First lay down a subtle wispy arc shock mist so the particles feel connected to a blast wave.
        val maxDistSq = maxDist * maxDist
        for (py in 2 until size - 2) {
            val dy = anchorY - (py + 0.5f)
            if (dy < -4f || dy > maxDist) continue
            val dySq = dy * dy
            for (px in 2 until size - 2) {
                val dx = (px + 0.5f) - anchorX
                val distSq = dx * dx + dySq
                if (distSq < 36f || distSq > maxDistSq) continue
                val ang = atan2(dx, max(dy, 0.001f))
                val absAng = abs(ang)
                if (absAng > 1.12f) continue
                val rn = sqrt(distSq) / maxDist

                val band = exp(-sq((rn - 0.62f) / 0.22f))
                if (band < 0.03f) continue
                val angMask = 1f - smoothstep(0.62f, 1.08f, absAng)
                val n = fbm(dx * 0.11f, dy * 0.11f, 3, 557)
                val mist = band * angMask * smoothstep(0.30f, 0.76f, n) * 0.42f
                if (mist > 0.01f) {
                    // Warm smoky charcoal-brown powder cloud behind the incandescent sparks (gives depth, NOT white!).
                    val s = 0.26f + n * 0.20f
                    setPixel(buf, ox + px, oy + py, s * 1.06f, s * 0.94f, s * 0.84f, mist)
                }
            }
        }

        // Now paint crisp tapered radial impulse streaks & ember shards exploding outward across the full arc.
        val count = 64
        for (i in 0 until count) {
            val spread = (rand() - 0.5f) * 2f
            val angle = spread * 1.04f // +-60 deg forward arc
            val arcBias = 1f - abs(spread) * 0.24f
            val outerBurst = i >= 26
            val rStart = (if (outerBurst) (28f + rand() * 44f) else (6f + rand() * 34f)) * arcBias
            val streakLen = if (outerBurst) (5f + rand() * 14f) else (10f + rand() * 24f)
            val halfWidth = if (outerBurst) (0.65f + rand() * 1.25f) else (0.95f + rand() * 1.55f)
            val brightness = 0.68f + rand() * 0.32f

            val sinA = sin(angle)
            val cosA = cos(angle)
            val cx = anchorX + sinA * (rStart + streakLen * 0.5f)
            val cy = anchorY - cosA * (rStart + streakLen * 0.5f)
            val bound = (streakLen * 0.65f + halfWidth * 2.5f).toInt() + 2
            val minX = max(2, floor(cx - bound).toInt())
            val maxX = min(size - 3, floor(cx + bound).toInt())
            val minY = max(2, floor(cy - bound).toInt())
            val maxY = min(size - 3, floor(cy + bound).toInt())

            for (py in minY..maxY) {
                for (px in minX..maxX) {
                    val rx = (px + 0.5f) - cx
                    val ry = cy - (py + 0.5f) // +Y along forward
                    // Project onto streak local axes (along = forward along ray, perp = sideways).
                    val along = rx * sinA + ry * cosA
                    val perp = abs(rx * cosA - ry * sinA)
                    val u = (along / (streakLen * 0.5f)).coerceIn(-1.2f, 1.2f)
                    if (abs(u) >= 1f) continue
                    val oneMinusU2 = 1f - u * u
                    val sqrtOneMinusU2 = sqrt(oneMinusU2)
                    // Tapered spearhead: sharper tip at leading front (u -> +1), soft trailing tail (u -> -1).
                    val localW = halfWidth * (sqrtOneMinusU2 * (0.70f + 0.30f * oneMinusU2)) * (0.72f + 0.28f * (u * 0.5f + 0.5f))
                    if (perp > localW * 2.2f) continue

                    val core = exp(-sq(perp / max(localW * 0.55f, 0.35f)))
                    val halo = exp(-sq(perp / max(localW * 1.45f, 0.7f))) * 0.45f
                    val longitudinal = sqrtOneMinusU2 * (0.85f + 0.15f * oneMinusU2)
                    val a = ((core + halo) * longitudinal * brightness).coerceIn(0f, 1f)
                    if (a > 0.01f) {
                        val hot = core * longitudinal
                        // Rich fiery orange-amber streaks with crisp pale-gold cores (no washed-out white!).
                        val r = lerp(0.95f, 1.00f, hot)
                        val g = lerp(0.42f, 0.88f, hot)
                        val b = lerp(0.08f, 0.44f, hot)
                        blendOver(buf, ox + px, oy + py, r, g, b, a)
                    }
                }
            }
        }
    }

    /**
     * Feathered elliptical muzzle blast shockwave (128x64, perpendicular to barrel).
     * Organic striated compression wave with bright inner rim and smooth atmospheric feathering.
     */
    private fun paintEllipticalShockwave(buf: IntArray, ox: Int, oy: Int, w: Int, h: Int, tight: Boolean) {
        val ringR = if (tight) 0.76f else 0.72f
        val innerW = if (tight) 0.14f else 0.20f
        val outerW = if (tight) 0.11f else 0.18f

        for (py in 2 until h - 2) {
            val ny = (py + 0.5f) / h * 2f - 1f
            val nySq = ny * ny
            if (nySq > 0.9604f) continue
            for (px in 2 until w - 2) {
                val nx = (px + 0.5f) / w * 2f - 1f
                val rSq = nx * nx + nySq
                if (rSq > 0.9604f || rSq < 0.0324f) continue
                val r = sqrt(rSq)
                val ang = atan2(ny, nx)
                val striation = valueNoise(ang * 14f + (if (tight) 1.5f else 6.1f), r * 3.5f, 601)
                val turb = fbm(nx * 4.2f, ny * 4.2f, 3, if (tight) 617 else 641)

                val warpedR = r + (turb - 0.5f) * 0.06f
                val delta = warpedR - ringR
                val width = if (delta < 0f) innerW else outerW
                val wave = exp(-sq(delta / width))
                val crest = exp(-sq(delta / (width * 0.38f))) * 0.55f

                val modulation = (0.70f + striation * 0.35f + (turb - 0.5f) * 0.25f).coerceIn(0.35f, 1.25f)
                val alpha = ((wave * 0.52f + crest * 0.58f) * modulation * (1f - smoothstep(0.86f, 0.98f, r))).coerceIn(0f, 0.72f)
                if (alpha <= 0.01f) continue

                // Subtle smoky-warm translucent pressure ring (darker inner trail, soft warm crest — NOT a white donut!).
                val innerTrail = smoothstep(0.08f, -0.14f, delta)
                val cr = lerp(0.86f, 0.44f, innerTrail)
                val cg = lerp(0.80f, 0.38f, innerTrail)
                val cb = lerp(0.72f, 0.33f, innerTrail)
                setPixel(buf, ox + px, oy + py, cr, cg, cb, alpha)
            }
        }
    }

    /**
     * Forward-curved supersonic crescent shockwave (128x64, anchored bottom-center, arching forward -Y).
     */
    private fun paintShockArcCrescent(buf: IntArray, ox: Int, oy: Int, w: Int, h: Int) {
        val cx = w * 0.5f
        val cy = h * 1.18f
        val targetR = h * 0.88f

        val minRSq = sq(0.42f * targetR)
        val maxRSq = sq(1.24f * targetR)
        for (py in 2 until h - 2) {
            val dy = cy - (py + 0.5f)
            val dySq = dy * dy
            for (px in 2 until w - 2) {
                val dx = (px + 0.5f) - cx
                val rSq = dx * dx + dySq
                if (rSq < minRSq || rSq > maxRSq) continue
                val ang = atan2(dx, max(dy, 0.001f))
                val absAng = abs(ang)
                if (absAng > 1.18f) continue
                val r = sqrt(rSq) / targetR

                val turb = fbm(dx * 0.09f, dy * 0.09f, 3, 683)
                val delta = r - (0.94f + (turb - 0.5f) * 0.05f)
                val width = if (delta < 0f) 0.18f else 0.09f
                val band = exp(-sq(delta / width))
                val taper = 1f - smoothstep(0.45f, 1.10f, absAng)
                val edgeFade = (1f - smoothstep(0.95f, 1.18f, abs(dx) / (w * 0.48f)))
                val a = (band * taper * edgeFade * (0.58f + turb * 0.36f)).coerceIn(0f, 0.72f)
                if (a > 0.01f) {
                    val innerShade = smoothstep(0.05f, -0.15f, delta)
                    setPixel(buf, ox + px, oy + py, lerp(0.92f, 0.48f, innerShade), lerp(0.82f, 0.40f, innerShade), lerp(0.68f, 0.34f, innerShade), a)
                }
            }
        }
    }

    /**
     * Feathered atmospheric circular explosion shockwave (128x128).
     */
    private fun paintCircularShockwave(buf: IntArray, ox: Int, oy: Int, size: Int) {
        val ringR = 0.78f
        for (py in 2 until size - 2) {
            val ny = (py + 0.5f) / size * 2f - 1f
            val nySq = ny * ny
            if (nySq > 0.9604f) continue
            for (px in 2 until size - 2) {
                val nx = (px + 0.5f) / size * 2f - 1f
                val rSq = nx * nx + nySq
                if (rSq > 0.9604f || rSq < 0.16f) continue
                val r = sqrt(rSq)
                val ang = atan2(ny, nx)
                val radial = valueNoise(ang * 18f, r * 4f, 709)
                val turb = fbm(nx * 4.5f, ny * 4.5f, 3, 733)
                val delta = (r + (turb - 0.5f) * 0.05f) - ringR
                val width = if (delta < 0f) 0.16f else 0.09f
                val wave = exp(-sq(delta / width))
                val sharpCrest = exp(-sq(delta / 0.038f)) * 0.58f
                val alpha = ((wave * 0.48f + sharpCrest * 0.55f) * (0.72f + radial * 0.36f) * (1f - smoothstep(0.88f, 0.98f, r))).coerceIn(0f, 0.72f)
                if (alpha <= 0.01f) continue
                val innerTrail = smoothstep(0.06f, -0.14f, delta)
                setPixel(buf, ox + px, oy + py, lerp(0.88f, 0.45f, innerTrail), lerp(0.82f, 0.39f, innerTrail), lerp(0.72f, 0.34f, innerTrail), alpha)
            }
        }
    }

    /**
     * Jagged charred blast crater & radial soot rays (128x128, drawn UNDER units on land).
     */
    private fun paintGroundScorch(buf: IntArray, ox: Int, oy: Int, size: Int) {
        for (py in 2 until size - 2) {
            val ny = (py + 0.5f) / size * 2f - 1f
            val nySq = ny * ny
            if (nySq > 0.9604f) continue
            for (px in 2 until size - 2) {
                val nx = (px + 0.5f) / size * 2f - 1f
                val rSq = nx * nx + nySq
                if (rSq > 0.9604f) continue
                val r = sqrt(rSq)
                val ang = atan2(ny, nx)

                // Jagged radial soot rays spraying out unevenly from blast crater.
                val rayA = valueNoise(ang * 9.5f + 1.2f, r * 1.5f, 809)
                val rayB = valueNoise(ang * 21.0f - 3.7f, r * 2.8f, 829)
                val rayMix = rayA * 0.6f + rayB * 0.4f
                val sootRays = rayMix * sqrt(rayMix)
                val grit = fbm(nx * 6.5f, ny * 6.5f, 4, 857)

                val craterCore = (1f - smoothstep(0.04f, 0.30f, r + (grit - 0.5f) * 0.26f))
                val rayReach = 0.48f + sootRays * 0.46f + (grit - 0.5f) * 0.24f
                val rayAlpha = (1f - smoothstep(rayReach * 0.22f, rayReach, r)) * (0.36f + sootRays * 0.62f) * (0.55f + grit * 0.55f)

                val alpha = (craterCore * 0.56f + rayAlpha * 0.46f) * (1f - smoothstep(0.76f, 0.96f, r))
                if (alpha <= 0.015f) continue

                // Natural earthy dark-umber & ash crater (blends organically onto grass, sand & rock).
                val coreDark = smoothstep(0.15f, 0.70f, craterCore)
                val ashRim = smoothstep(0.20f, 0.42f, r) * (1f - smoothstep(0.42f, 0.64f, r)) * grit
                val cr = lerp(0.18f, 0.07f, coreDark) + ashRim * 0.08f
                val cg = lerp(0.14f, 0.055f, coreDark) + ashRim * 0.065f
                val cb = lerp(0.11f, 0.045f, coreDark) + ashRim * 0.05f
                setPixel(buf, ox + px, oy + py, cr, cg, cb, alpha.coerceIn(0f, 0.72f))
            }
        }
    }

    /**
     * Directional top-left self-shadowed organic billowing smoke puff (64x64, grayscale for tinting).
     * Precomputes the 64x64 density field once (5x faster than re-evaluating 5 FBM queries per pixel).
     */
    private fun paintSmokePuff(buf: IntArray, ox: Int, oy: Int, size: Int, seed: Int, wispy: Boolean) {
        val freq = if (wispy) 3.4f else 2.5f
        val density = FloatArray(size * size)
        for (py in 0 until size) {
            val ny = (py + 0.5f) / size * 2f - 1f
            val nySq = ny * ny
            if (nySq >= 0.9604f) continue
            val row = py * size
            for (px in 0 until size) {
                val nx = (px + 0.5f) / size * 2f - 1f
                val rSq = nx * nx + nySq
                if (rSq >= 0.9604f) continue
                val r = sqrt(rSq)
                val wx = nx * freq + fbm(nx * 2.2f + 1.9f, ny * 2.2f - 2.1f, 3, seed + 17) * 0.65f
                val wy = ny * freq + fbm(nx * 2.2f - 3.3f, ny * 2.2f + 1.4f, 3, seed + 41) * 0.65f
                val n = fbm(wx, wy, 4, seed)
                val lobes = if (wispy) (n - 0.38f) * 1.38f else (n - 0.30f) * 1.40f
                val radial = 1f - smoothstep(0.10f, 0.94f, r)
                density[row + px] = (radial * (0.46f + lobes * 0.90f)).coerceIn(0f, 1f)
            }
        }

        // Step of 2 pixels in 64x64 equals eps ~= 0.0625 in [-1, 1] space.
        for (py in 2 until size - 2) {
            val ny = (py + 0.5f) / size * 2f - 1f
            val row = py * size
            for (px in 2 until size - 2) {
                val d = density[row + px]
                if (d <= 0.02f) continue
                val nx = (px + 0.5f) / size * 2f - 1f

                // Finite-difference slope from precomputed density grid for 3D sun-lit highlights (sun top-left).
                val dx = density[row + px + 2] - density[row + px - 2]
                val dy = density[(py + 2) * size + px] - density[(py - 2) * size + px]
                val sunDot = (dx * 0.55f + dy * 0.55f)
                val lit = (0.70f + sunDot * 1.15f - (nx * 0.16f + ny * 0.18f) + d * 0.18f).coerceIn(0.32f, 0.98f)
                val a = smoothstep(0.03f, 0.52f, d) * (if (wispy) 0.72f else 0.80f)
                setPixel(buf, ox + px, oy + py, lit, lit * 0.98f, lit * 0.95f, a)
            }
        }
    }

    /**
     * Gritty speckled dust/earth burst clump (64x64, grayscale/warm-neutral for earthy tinting).
     */
    private fun paintDustClump(buf: IntArray, ox: Int, oy: Int, size: Int) {
        for (py in 2 until size - 2) {
            val ny = (py + 0.5f) / size * 2f - 1f
            val nySq = ny * ny
            if (nySq > 0.9216f) continue
            for (px in 2 until size - 2) {
                val nx = (px + 0.5f) / size * 2f - 1f
                val rSq = nx * nx + nySq
                if (rSq > 0.9216f) continue
                val r = sqrt(rSq)
                val cloud = fbm(nx * 4.4f + 2.1f, ny * 4.4f - 1.3f, 4, 911)
                val grit = valueNoise(nx * 20f, ny * 20f, 947)
                val specks = smoothstep(0.62f, 0.88f, grit) * (1f - smoothstep(0.38f, 0.94f, r))
                val base = (1f - smoothstep(0.12f, 0.86f, r + (cloud - 0.5f) * 0.40f)) * (0.40f + cloud * 0.65f)
                val a = (base * 0.68f + specks * 0.94f).coerceIn(0f, 1f)
                if (a <= 0.015f) continue
                val shade = (0.68f + cloud * 0.28f - specks * 0.25f - (nx + ny) * 0.12f).coerceIn(0.32f, 0.98f)
                setPixel(buf, ox + px, oy + py, shade, shade * 0.92f, shade * 0.84f, a)
            }
        }
    }

    /**
     * Realistic foaming water impact plume with upward-spraying foam & detached droplets (64x64).
     */
    private fun paintWaterSplash(buf: IntArray, ox: Int, oy: Int, size: Int) {
        for (py in 2 until size - 2) {
            val ny = (py + 0.5f) / size * 2f - 1f
            val nyS = ny * 0.92f
            val nySSq = nyS * nyS
            val xScale = 1.0f + max(0f, -ny) * 0.35f
            for (px in 2 until size - 2) {
                val nx = (px + 0.5f) / size * 2f - 1f
                // Teardrop/plume silhouette wider at bottom-middle, spraying droplets upward (-Y).
                val sx = nx * xScale
                val rSq = sx * sx + nySSq
                if (rSq > 0.9604f) continue
                val r = sqrt(rSq)
                val ang = atan2(nx, -ny + 0.45f)
                val spray = valueNoise(ang * 12f, r * 4.5f, 977)
                val foam = fbm(nx * 5.2f, ny * 4.2f, 4, 991)
                val drops = smoothstep(0.76f, 0.94f, valueNoise(nx * 19f, ny * 19f, 1013)) * (1f - smoothstep(0.50f, 0.96f, r))

                val plume = (1f - smoothstep(0.22f, 0.88f, r + (spray - 0.5f) * 0.28f + (foam - 0.5f) * 0.22f)) *
                    (0.45f + foam * 0.65f)
                val a = (plume * 0.85f + drops * 0.92f).coerceIn(0f, 1f)
                if (a <= 0.015f) continue
                val crest = smoothstep(0.35f, 0.85f, foam + drops * 0.4f)
                val cr = lerp(0.78f, 0.99f, crest)
                val cg = lerp(0.90f, 1.00f, crest)
                val cb = lerp(0.97f, 1.00f, crest)
                setPixel(buf, ox + px, oy + py, cr, cg, cb, a)
            }
        }
    }

    /**
     * Expanding frothy water ripple ring (128x64, drawn on water surface under explosions).
     */
    private fun paintWaterRing(buf: IntArray, ox: Int, oy: Int, w: Int, h: Int) {
        for (py in 2 until h - 2) {
            val ny = (py + 0.5f) / h * 2f - 1f
            val nySq = ny * ny
            if (nySq > 0.9409f) continue
            for (px in 2 until w - 2) {
                val nx = (px + 0.5f) / w * 2f - 1f
                val rSq = nx * nx + nySq
                if (rSq > 0.9409f || rSq < 0.04f) continue
                val r = sqrt(rSq)
                val ring1 = exp(-sq((r - 0.78f) / 0.11f))
                val ring2 = exp(-sq((r - 0.54f) / 0.09f)) * 0.48f
                val ringSum = ring1 + ring2
                if (ringSum <= 0.01f) continue
                val foam = fbm(nx * 7f, ny * 7f, 3, 1039)
                val a = (ringSum * (0.55f + foam * 0.60f) * (1f - smoothstep(0.86f, 0.97f, r))).coerceIn(0f, 0.92f)
                if (a <= 0.01f) continue
                setPixel(buf, ox + px, oy + py, 0.86f, 0.95f, 1.0f, a)
            }
        }
    }

    /**
     * Soft exponential-falloff 4-point optical flare + radial core (64x64, white for tinting).
     */
    private fun paintOpticalFlare(buf: IntArray, ox: Int, oy: Int, size: Int) {
        for (py in 2 until size - 2) {
            val ny = (py + 0.5f) / size * 2f - 1f
            val nySq = ny * ny
            if (nySq > 0.9604f) continue
            for (px in 2 until size - 2) {
                val nx = (px + 0.5f) / size * 2f - 1f
                val rSq = nx * nx + nySq
                if (rSq > 0.9604f) continue
                val r = sqrt(rSq)
                val core = exp(-rSq * 14.0f)
                val halo = exp(-rSq * 3.8f) * 0.58f
                val spikeH = exp(-abs(ny) * 18.0f) * exp(-abs(nx) * 2.4f) * 0.72f
                val spikeV = exp(-abs(nx) * 18.0f) * exp(-abs(ny) * 2.4f) * 0.72f
                val diag = (exp(-abs(nx + ny) * 18.0f) * exp(-abs(nx - ny) * 4.5f) +
                    exp(-abs(nx - ny) * 18.0f) * exp(-abs(nx + ny) * 4.5f)) * 0.24f
                val v = ((core + halo + spikeH + spikeV + diag) * (1f - smoothstep(0.82f, 0.98f, r))).coerceIn(0f, 1f)
                if (v <= 0.008f) continue
                setPixel(buf, ox + px, oy + py, 1f, 1f, 1f, v)
            }
        }
    }

    /**
     * Smooth radial Gaussian light bloom wash (64x64, white for tinting).
     */
    private fun paintSoftGlow(buf: IntArray, ox: Int, oy: Int, size: Int) {
        for (py in 2 until size - 2) {
            val ny = (py + 0.5f) / size * 2f - 1f
            val nySq = ny * ny
            if (nySq > 0.9604f) continue
            for (px in 2 until size - 2) {
                val nx = (px + 0.5f) / size * 2f - 1f
                val rSq = nx * nx + nySq
                if (rSq > 0.9604f) continue
                val r = sqrt(rSq)
                val v = (exp(-rSq * 4.6f) * 0.85f + exp(-rSq * 18.0f) * 0.35f) * (1f - smoothstep(0.80f, 0.98f, r))
                if (v <= 0.006f) continue
                setPixel(buf, ox + px, oy + py, 1f, 1f, 1f, v.coerceIn(0f, 1f))
            }
        }
    }

    /**
     * Jagged forward-bursting multi-prong muzzle fire star (64x64, anchored near bottom-center, pointing -Y).
     */
    private fun paintMuzzleFlashCore(buf: IntArray, ox: Int, oy: Int, size: Int) {
        val ax = size * 0.5f
        val ay = size * 0.82f
        val maxR = size * 0.76f
        val maxRSq = maxR * maxR

        for (py in 2 until size - 2) {
            val dy = ay - (py + 0.5f)
            val dySq = dy * dy
            if (dySq > maxRSq) continue
            for (px in 2 until size - 2) {
                val dx = (px + 0.5f) - ax
                val distSq = dx * dx + dySq
                if (distSq > maxRSq) continue
                val rn = sqrt(distSq) / maxR
                val ang = atan2(dx, dy)

                // Main forward spear tongue + 2 angled side vents (classic realistic tank muzzle brake flash!).
                val mainJet = exp(-abs(ang) * 4.5f) * (1f - smoothstep(0.15f, 0.96f, rn))
                val sideVents = (exp(-abs(abs(ang) - 1.12f) * 7.5f)) * (1f - smoothstep(0.08f, 0.62f, rn)) * 0.82f
                val subJets = (exp(-abs(abs(ang) - 0.52f) * 8.5f)) * (1f - smoothstep(0.10f, 0.72f, rn)) * 0.72f
                val turb = valueNoise(ang * 14f, rn * 4f, 1087)
                val root = exp(-rn * rn * 18f)

                val intensity = ((mainJet + sideVents + subJets) * (0.72f + turb * 0.42f) + root * 1.15f) *
                    (1f - smoothstep(0.82f, 1.0f, rn))
                if (intensity <= 0.015f) continue

                val hot = smoothstep(0.35f, 1.05f, intensity)
                setPixel(
                    buf, ox + px, oy + py,
                    1f,
                    lerp(0.68f, 0.99f, hot),
                    lerp(0.28f, 0.94f, hot),
                    intensity.coerceIn(0f, 1f),
                )
            }
        }
    }

    /**
     * Spiraling feathered energy filaments converging toward center for weapon charging (64x64).
     */
    private fun paintChargeVortex(buf: IntArray, ox: Int, oy: Int, size: Int) {
        for (py in 2 until size - 2) {
            val ny = (py + 0.5f) / size * 2f - 1f
            val nySq = ny * ny
            if (nySq > 0.9216f) continue
            for (px in 2 until size - 2) {
                val nx = (px + 0.5f) / size * 2f - 1f
                val rSq = nx * nx + nySq
                if (rSq > 0.9216f) continue
                val r = sqrt(rSq)
                val ang = atan2(ny, nx)
                val spiral = sin(ang * 5f + r * 7.5f) * 0.5f + 0.5f
                val sp2 = spiral * spiral
                val arms = sp2 * spiral * smoothstep(0.08f, 0.35f, r) * (1f - smoothstep(0.55f, 0.95f, r))
                val ring = exp(-sq((r - 0.58f) / 0.14f)) * 0.42f
                val core = exp(-rSq * 16f) * 0.85f
                val a = (arms * 0.85f + ring + core).coerceIn(0f, 1f)
                if (a <= 0.01f) continue
                setPixel(buf, ox + px, oy + py, 1f, 1f, 1f, a)
            }
        }
    }

    /**
     * Tapered luminous high-speed impulse streak pointing -Y (64x64, white for tinting).
     * Sharp glowing spearhead at top, smoothly tapering feathered tail toward bottom.
     */
    private fun paintLongStreak(buf: IntArray, ox: Int, oy: Int, size: Int) {
        for (py in 2 until size - 2) {
            val ny = (py + 0.5f) / size * 2f - 1f // -1 = leading tip, +1 = trailing tail
            val taper = (1f - ny * ny).coerceIn(0f, 1f).pow(0.75f)
            val widthScale = (0.12f + (1f - (ny + 1f) * 0.5f) * 0.10f) * taper
            if (widthScale <= 0.005f) continue
            val tipHot = exp(-sq((ny + 0.45f) / 0.48f)) * 0.45f + 0.55f
            val invCoreW = 1f / max(widthScale * 0.42f, 0.01f)
            val invHaloW = 1f / max(widthScale * 1.45f, 0.02f)

            for (px in 2 until size - 2) {
                val nx = (px + 0.5f) / size * 2f - 1f
                val ax = abs(nx)
                if (ax > widthScale * 3.8f) continue
                val core = exp(-sq(ax * invCoreW))
                val halo = exp(-sq(ax * invHaloW)) * 0.52f
                val a = ((core + halo) * taper * tipHot).coerceIn(0f, 1f)
                if (a <= 0.008f) continue
                setPixel(buf, ox + px, oy + py, 1f, 1f, 1f, a)
            }
        }
    }

    /**
     * Crisp hot glowing ember/spark fleck with tight incandescent core & soft halo (64x64, white for tinting).
     */
    private fun paintSparkFleck(buf: IntArray, ox: Int, oy: Int, size: Int) {
        for (py in 2 until size - 2) {
            val ny = (py + 0.5f) / size * 2f - 1f
            val nySq = ny * ny
            if (nySq > 0.9216f) continue
            for (px in 2 until size - 2) {
                val nx = (px + 0.5f) / size * 2f - 1f
                val rSq = nx * nx + nySq
                if (rSq > 0.9216f) continue
                val diamond = abs(nx) * 1.15f + abs(ny) * 0.78f
                val solid = 1f - smoothstep(0.16f, 0.32f, diamond)
                val halo = exp(-rSq * 6.5f) * 0.72f
                val a = (solid + halo).coerceIn(0f, 1f)
                if (a <= 0.01f) continue
                setPixel(buf, ox + px, oy + py, 1f, 1f, 1f, a)
            }
        }
    }

    /**
     * Jagged polygonal tumbling shrapnel / armor / earth debris chunks (64x64, pre-colored RGBA).
     */
    private fun paintDebrisShard(buf: IntArray, ox: Int, oy: Int, size: Int, variant: Int) {
        val sxScale = if (variant == 1) 1.85f else 1.15f
        val syScale = when (variant) {
            1 -> 0.72f
            2 -> 1.10f
            else -> 0.92f
        }
        val facetFreq = if (variant == 1) 3.5f else 5.0f
        val facetOff = variant * 4.7f
        val facetSeed = 1151 + variant * 31
        val grainSeed = 1217 + variant * 19
        for (py in 2 until size - 2) {
            val ny = (py + 0.5f) / size * 2f - 1f
            val sy = ny * syScale
            val sySq = sy * sy
            if (sySq > 0.74f) continue
            for (px in 2 until size - 2) {
                val nx = (px + 0.5f) / size * 2f - 1f
                val sx = nx * sxScale
                val rSq = sx * sx + sySq
                if (rSq > 0.74f) continue
                val r = sqrt(rSq)
                val ang = atan2(sy, sx)
                val facets = valueNoise(ang * facetFreq + facetOff, 1.5f, facetSeed)
                val edgeR = 0.46f + facets * 0.34f
                val alpha = 1f - smoothstep(edgeR - 0.08f, edgeR + 0.04f, r)
                if (alpha <= 0.02f) continue

                val grain = fbm(nx * 8f + variant * 3f, ny * 8f, 3, grainSeed)
                val bevel = (0.72f - (nx * 0.32f + ny * 0.36f) + grain * 0.30f).coerceIn(0.25f, 1.18f)
                val cr: Float
                val cg: Float
                val cb: Float
                when (variant) {
                    0 -> { // Dark charred steel plate with metallic highlight
                        val glint = smoothstep(0.88f, 1.12f, bevel) * 0.25f
                        cr = 0.22f * bevel + glint
                        cg = 0.23f * bevel + glint
                        cb = 0.25f * bevel + glint
                    }
                    1 -> { // Twisted hot-edged shrapnel splinter
                        val hotEdge = smoothstep(edgeR - 0.20f, edgeR - 0.02f, r) * smoothstep(0.35f, 0.75f, grain)
                        cr = lerp(0.20f * bevel, 0.96f, hotEdge)
                        cg = lerp(0.18f * bevel, 0.44f, hotEdge)
                        cb = lerp(0.17f * bevel, 0.12f, hotEdge)
                    }
                    else -> { // Dark earthy rock/concrete clod
                        cr = 0.34f * bevel
                        cg = 0.27f * bevel
                        cb = 0.22f * bevel
                    }
                }
                setPixel(buf, ox + px, oy + py, cr.coerceIn(0f, 1f), cg.coerceIn(0f, 1f), cb.coerceIn(0f, 1f), alpha)
            }
        }
    }

    /**
     * Gleaming cylindrical brass shell casing (64x64, horizontal capsule with bottleneck neck,
     * metallic top-left specular highlight, bronze underside, and crisp subtle edge contrast
     * so even tiny 4-7px casings read unmistakably as ejected brass on any terrain).
     */
    private fun paintShellCasing(buf: IntArray, ox: Int, oy: Int, size: Int) {
        for (py in 2 until size - 2) {
            val ny = (py + 0.5f) / size * 2f - 1f
            if (abs(ny) > 0.48f) continue
            for (px in 2 until size - 2) {
                val nx = (px + 0.5f) / size * 2f - 1f
                if (abs(nx) > 0.86f) continue

                // Bottleneck profile: base rim on left (-0.82..-0.66), main body (-0.66..+0.42), tapered neck (+0.42..+0.82).
                val halfH = when {
                    nx < -0.68f -> 0.36f // slight extractor rim flange
                    nx < -0.60f -> 0.28f // extractor groove
                    nx < 0.38f -> 0.34f  // main brass cylinder
                    nx < 0.58f -> lerp(0.34f, 0.23f, (nx - 0.38f) / 0.20f) // bottleneck shoulder
                    else -> 0.23f        // casing mouth neck
                }
                val ay = abs(ny)
                val endDist = max(0f, abs(nx) - 0.78f) * 3.5f
                val edgeDist = ay - halfH + endDist
                if (edgeDist > 0.08f) continue

                val alpha = 1f - smoothstep(0.0f, 0.07f, edgeDist)
                if (alpha <= 0.01f) continue

                // Cylindrical metallic shading: bright specular band along upper-mid (-0.35), warm gold center, deep bronze bottom.
                val cylY = (ny / max(halfH, 0.1f)).coerceIn(-1f, 1f)
                val spec = exp(-sq((cylY + 0.38f) / 0.34f))
                val shade = (0.82f - cylY * 0.34f).coerceIn(0.35f, 1.15f)
                // Slight dark casing mouth opening on far right (+0.74..+0.82).
                val mouthDark = smoothstep(0.70f, 0.82f, nx)
                // Dark bronze rim groove at -0.64.
                val grooveDark = exp(-sq((nx + 0.64f) / 0.045f)) * 0.42f
                // Subtle dark outline near outer silhouette so tiny casings pop on bright sand too.
                val rimDark = smoothstep(-0.06f, 0.03f, edgeDist) * 0.45f

                var cr = lerp(0.88f * shade, 1.00f, spec * 0.72f)
                var cg = lerp(0.68f * shade, 0.95f, spec * 0.72f)
                var cb = lerp(0.22f * shade, 0.62f, spec * 0.68f)

                val darken = (1f - grooveDark) * (1f - mouthDark * 0.72f) * (1f - rimDark)
                cr *= darken; cg *= darken; cb *= darken

                setPixel(buf, ox + px, oy + py, cr.coerceIn(0f, 1f), cg.coerceIn(0f, 1f), cb.coerceIn(0f, 1f), alpha)
            }
        }
    }

    /** Soft elliptical ground shadow drawn underneath airborne brass shell casings (64x64). */
    private fun paintCasingShadow(buf: IntArray, ox: Int, oy: Int, size: Int) {
        for (py in 2 until size - 2) {
            val ny = (py + 0.5f) / size * 2f - 1f
            val sySq = sq(ny * 1.95f)
            if (sySq > 0.9216f) continue
            for (px in 2 until size - 2) {
                val nx = (px + 0.5f) / size * 2f - 1f
                val rSq = sq(nx * 1.05f) + sySq
                if (rSq > 0.9216f) continue
                val r = sqrt(rSq)
                val a = exp(-rSq * 3.8f) * 0.52f * (1f - smoothstep(0.72f, 0.96f, r))
                if (a > 0.008f) setPixel(buf, ox + px, oy + py, 0.04f, 0.04f, 0.04f, a)
            }
        }
    }

    /**
     * Crisp water-splitting bow wave crest ("劈波", 128x64, apex pointing UP along -Y).
     * Features a bright frothy prow foam lip sweeping smoothly back into lacy Kelvin V-arms.
     */
    private fun paintBowWaveChevron(buf: IntArray, ox: Int, oy: Int, w: Int, h: Int) {
        for (py in 2 until h - 2) {
            val ny = (py + 0.5f) / h * 2f - 1f // -1 (prow tip) .. +1 (trailing wings)
            for (px in 2 until w - 2) {
                val nx = (px + 0.5f) / w * 2f - 1f
                val ax = abs(nx)
                // Parabolic / Kelvin V-wave curve: apex at ny = -0.62, sweeping back to ny = +0.72 at ax = 0.86
                val curveY = -0.62f + 1.56f * (ax * 0.65f + ax * ax * 0.62f)
                val dy = ny - curveY
                val n1 = fbm(nx * 5.2f + 4.1f, ny * 5.2f - 2.3f, 3, 701)
                val n2 = fbm(nx * 11.5f - 1.8f, ny * 9.8f + 6.4f, 2, 733)
                val jitter = (n1 - 0.5f) * 0.14f
                val dist = dy - jitter
                // Sharp white leading foam lip on front of wave, softer lacy foam wash behind it.
                val frontFalloff = if (dist < 0f) exp(-sq(dist / 0.11f)) else exp(-sq(dist / (0.28f + ax * 0.16f)))
                val edgeFade = (1f - smoothstep(0.58f, 0.94f, ax)) *
                    smoothstep(-0.92f, -0.58f, ny) * (1f - smoothstep(0.55f, 0.95f, ny))
                val lacy = smoothstep(0.24f, 0.78f, n2 * 0.65f + frontFalloff * 0.55f)
                val crestCore = exp(-sq(dist / 0.085f)) * (1f - ax * 0.35f)
                val alpha = ((frontFalloff * lacy * 0.72f + crestCore * 0.68f) * edgeFade).coerceIn(0f, 0.94f)
                if (alpha <= 0.015f) continue
                val foamBright = (crestCore * 0.85f + n2 * 0.25f).coerceIn(0f, 1f)
                val cr = lerp(0.58f, 0.97f, foamBright)
                val cg = lerp(0.84f, 0.99f, foamBright)
                val cb = lerp(0.95f, 1.00f, foamBright)
                setPixel(buf, ox + px, oy + py, cr, cg, cb, alpha)
            }
        }
    }

    /**
     * Frothy churning V-wake / stern foam ribbon ("斩浪", 128x64, oriented horizontally along X).
     * Softly aerated turquoise-white turbulence that streams behind vessels & hovercraft.
     */
    private fun paintWakeFoamStreak(buf: IntArray, ox: Int, oy: Int, w: Int, h: Int) {
        for (py in 2 until h - 2) {
            val ny = (py + 0.5f) / h * 2f - 1f
            for (px in 2 until w - 2) {
                val nx = (px + 0.5f) / w * 2f - 1f
                // Slight taper toward tail (+X) and crisp leading foam head (-X)
                val widthEnv = (0.48f + (nx + 1f) * 0.18f).coerceIn(0.32f, 0.82f)
                val yNorm = abs(ny) / widthEnv
                if (yNorm > 1.05f) continue
                val xEnv = smoothstep(-0.96f, -0.52f, nx) * (1f - smoothstep(0.18f, 0.96f, nx))
                val yEnv = 1f - smoothstep(0.18f, 1.0f, yNorm)
                val n1 = fbm(nx * 4.4f + 7.2f, ny * 6.8f - 3.1f, 3, 811)
                val n2 = fbm(nx * 10.5f - 5.4f, ny * 11.2f + 2.7f, 2, 857)
                // Twin frothy rails with frothy aerated bubbles inside
                val rail = exp(-sq((yNorm - 0.52f) / 0.26f)) * 0.55f + (1f - yNorm) * 0.45f
                val bubbles = smoothstep(0.28f, 0.84f, n1 * 0.55f + n2 * 0.45f)
                val alpha = (xEnv * yEnv * (0.28f + 0.72f * bubbles) * (0.48f + 0.52f * rail) * 0.82f).coerceIn(0f, 0.88f)
                if (alpha <= 0.015f) continue
                val foam = (bubbles * 0.65f + rail * 0.35f).coerceIn(0f, 1f)
                val cr = lerp(0.54f, 0.96f, foam)
                val cg = lerp(0.82f, 0.99f, foam)
                val cb = lerp(0.94f, 1.00f, foam)
                setPixel(buf, ox + px, oy + py, cr, cg, cb, alpha)
            }
        }
    }

    /**
     * Realistic metallic armor-piercing tracer shell pointing UP (-Y) (64x64, pre-colored RGBA).
     * Features a chamfered gunmetal/brass ogive nose, incandescent tracer base band, and sleek
     * tapering fiery aerodynamic tail so heavy tank & gunship rounds read crisply in flight.
     */
    private fun paintTracerShell(buf: IntArray, ox: Int, oy: Int, size: Int) {
        for (py in 2 until size - 2) {
            val ny = (py + 0.5f) / size * 2f - 1f // -1 = nose tip, +1 = tail end
            for (px in 2 until size - 2) {
                val nx = (px + 0.5f) / size * 2f - 1f
                val ax = abs(nx)

                // 1. Metallic projectile warhead body (-0.82 .. -0.02)
                var bodyAlpha = 0f
                var br = 0f; var bg = 0f; var bb = 0f
                if (ny in -0.84f..0.02f) {
                    val u = ((ny + 0.84f) / 0.86f).coerceIn(0f, 1f) // 0 at sharp tip, 1 at base
                    val halfW = when {
                        u < 0.48f -> 0.24f * sqrt((u / 0.48f).coerceIn(0f, 1f))
                        else -> 0.24f * (1f - (u - 0.48f) * 0.12f)
                    }
                    val edge = ax - halfW
                    if (edge < 0.06f) {
                        val a = (1f - smoothstep(-0.01f, 0.055f, edge)) *
                            smoothstep(-0.84f, -0.74f, ny) *
                            (1f - smoothstep(-0.04f, 0.02f, ny))
                        if (a > 0.01f) {
                            val cyl = (nx / max(halfW, 0.04f)).coerceIn(-1f, 1f)
                            val spec = exp(-sq((cyl + 0.34f) / 0.38f))
                            val tipBrass = smoothstep(0.55f, 0.92f, u) // brass driving band near base
                            val shade = (0.78f - cyl * 0.28f).coerceIn(0.36f, 1.12f)
                            val steelR = lerp(0.58f * shade, 0.98f, spec * 0.65f)
                            val steelG = lerp(0.56f * shade, 0.95f, spec * 0.62f)
                            val steelB = lerp(0.52f * shade, 0.88f, spec * 0.55f)
                            br = lerp(steelR, 0.96f * shade, tipBrass * 0.72f)
                            bg = lerp(steelG, 0.74f * shade, tipBrass * 0.72f)
                            bb = lerp(steelB, 0.32f * shade, tipBrass * 0.72f)
                            // Heated incandescent base collar right behind shell
                            val hotBase = smoothstep(0.78f, 1.0f, u)
                            br = lerp(br, 1.00f, hotBase * 0.82f)
                            bg = lerp(bg, 0.86f, hotBase * 0.82f)
                            bb = lerp(bb, 0.46f, hotBase * 0.82f)
                            bodyAlpha = a
                        }
                    }
                }

                // 2. Luminous tapering tracer tail (-0.12 .. +0.94)
                var tailAlpha = 0f
                var tr = 1f; var tg = 0.72f; var tb = 0.24f
                if (ny > -0.22f) {
                    val v = ((ny + 0.14f) / 1.08f).coerceIn(0f, 1f)
                    val tailW = (0.23f * (1f - v * 0.74f)).coerceAtLeast(0.03f)
                    if (ax < tailW * 3.2f) {
                        val core = exp(-sq(ax / (tailW * 0.48f)))
                        val halo = exp(-sq(ax / (tailW * 1.45f))) * 0.52f
                        val longitudinal = smoothstep(-0.22f, -0.02f, ny) * (1f - smoothstep(0.18f, 0.96f, v))
                        val flicker = 0.86f + 0.14f * valueNoise(nx * 14f, ny * 10f, 1301)
                        val a = ((core * 0.96f + halo) * longitudinal * flicker).coerceIn(0f, 0.95f)
                        if (a > 0.01f) {
                            val heat = ((1f - v) * 0.78f + core * 0.42f).coerceIn(0f, 1f)
                            tr = 1.00f
                            tg = lerp(0.32f, 0.96f, heat)
                            tb = lerp(0.06f, 0.72f, heat * heat)
                            tailAlpha = a
                        }
                    }
                }

                if (bodyAlpha <= 0.01f && tailAlpha <= 0.01f) continue
                // Composite metallic shell cleanly over its own tracer tail
                val outA = bodyAlpha + tailAlpha * (1f - bodyAlpha)
                val invA = 1f / max(outA, 0.001f)
                val r = (br * bodyAlpha + tr * tailAlpha * (1f - bodyAlpha)) * invA
                val g = (bg * bodyAlpha + tg * tailAlpha * (1f - bodyAlpha)) * invA
                val b = (bb * bodyAlpha + tb * tailAlpha * (1f - bodyAlpha)) * invA
                setPixel(buf, ox + px, oy + py, r, g, b, outA.coerceIn(0f, 1f))
            }
        }
    }

    /**
     * Precision multi-layered optical laser beam cross-section along Y (64x64, pure white for crisp tinting).
     * Razor Gaussian filament spine + smooth ionized plasma jacket + soft feathered scatter halo.
     */
    private fun paintLaserBeamCore(buf: IntArray, ox: Int, oy: Int, size: Int) {
        for (py in 2 until size - 2) {
            val ny = (py + 0.5f) / size * 2f - 1f
            // Soft end caps near -1/+1 so beams and laser bolts never show hard rectangular quad edges.
            val yCap = smoothstep(-0.98f, -0.82f, ny) * (1f - smoothstep(0.82f, 0.98f, ny))
            if (yCap <= 0.005f) continue
            val harmonic = 0.92f + 0.08f * sin(ny * 18.85f)
            for (px in 2 until size - 2) {
                val nx = (px + 0.5f) / size * 2f - 1f
                val ax = abs(nx)
                if (ax > 0.94f) continue
                val core = exp(-sq(ax / 0.14f))
                val inner = exp(-sq(ax / 0.34f)) * 0.62f
                val outer = exp(-sq(ax / 0.68f)) * 0.24f * (1f - smoothstep(0.68f, 0.94f, ax))
                val a = ((core + inner + outer) * yCap * harmonic).coerceIn(0f, 1f)
                if (a <= 0.006f) continue
                setPixel(buf, ox + px, oy + py, 1f, 1f, 1f, a)
            }
        }
    }

    /**
     * Neutral-white turbulent FBM plasma detonation cloud (64x64) engineered for pure color tinting
     * via LightingColorFilter (electric cyan-blue for Plasma Tank, emerald for Hover Tanks, violet for Tesla).
     */
    private fun paintEnergyPlasmaBurst(buf: IntArray, ox: Int, oy: Int, size: Int) {
        for (py in 2 until size - 2) {
            val ny = (py + 0.5f) / size * 2f - 1f
            val nySq = ny * ny
            if (nySq > 0.9604f) continue
            for (px in 2 until size - 2) {
                val nx = (px + 0.5f) / size * 2f - 1f
                val rSq = nx * nx + nySq
                if (rSq > 0.9604f) continue
                val r = sqrt(rSq)
                val ang = atan2(ny, nx)
                val wx = nx * 2.8f + fbm(nx * 2.6f + 4.3f, ny * 2.6f - 1.7f, 3, 1409) * 0.72f
                val wy = ny * 2.8f + fbm(nx * 2.6f - 2.9f, ny * 2.6f + 3.5f, 3, 1433) * 0.72f
                val cloud = fbm(wx, wy, 4, 1451)
                val rays = valueNoise(ang * 11f + 1.8f, r * 3.0f, 1471)
                val core = exp(-rSq * 7.2f)
                val corona = (1f - smoothstep(0.18f, 0.92f, r + (cloud - 0.5f) * 0.42f - rays * 0.18f)) *
                    (0.45f + cloud * 0.65f + rays * 0.25f)
                val a = ((core * 0.95f + corona * 0.78f) * (1f - smoothstep(0.84f, 0.98f, r))).coerceIn(0f, 1f)
                if (a <= 0.01f) continue
                // Bright high-value core fading into mid-luma ionized filaments so tint stays vibrant & dimensional.
                val lum = (0.58f + core * 0.42f + cloud * 0.16f).coerceIn(0.42f, 1.0f)
                setPixel(buf, ox + px, oy + py, lum, lum, lum, a)
            }
        }
    }

    /**
     * Crisp neutral-white ionized circular energy shockwave ring (64x64) for clean chromatic tinting.
     */
    private fun paintEnergyPlasmaRing(buf: IntArray, ox: Int, oy: Int, size: Int) {
        for (py in 2 until size - 2) {
            val ny = (py + 0.5f) / size * 2f - 1f
            val nySq = ny * ny
            if (nySq > 0.9604f) continue
            for (px in 2 until size - 2) {
                val nx = (px + 0.5f) / size * 2f - 1f
                val rSq = nx * nx + nySq
                if (rSq > 0.9604f || rSq < 0.12f) continue
                val r = sqrt(rSq)
                val ang = atan2(ny, nx)
                val ripple = valueNoise(ang * 16f, r * 5f, 1511)
                val delta = r - (0.76f + (ripple - 0.5f) * 0.04f)
                val width = if (delta < 0f) 0.15f else 0.08f
                val band = exp(-sq(delta / width))
                val crest = exp(-sq(delta / 0.038f)) * 0.72f
                val a = ((band * 0.58f + crest * 0.65f) * (0.75f + ripple * 0.35f) * (1f - smoothstep(0.86f, 0.98f, r))).coerceIn(0f, 0.95f)
                if (a <= 0.01f) continue
                val lum = (0.72f + crest * 0.28f).coerceIn(0.65f, 1f)
                setPixel(buf, ox + px, oy + py, lum, lum, lum, a)
            }
        }
    }

    /**
     * Directional tapered gun-barrel overheat sleeve pointing UP (-Y) (64x64, white for blackbody tinting).
     * Hottest near muzzle mouth (-Y), smoothly cooling back along the cylindrical barrel sleeve (+Y).
     */
    private fun paintBarrelHeatGlow(buf: IntArray, ox: Int, oy: Int, size: Int) {
        for (py in 2 until size - 2) {
            val ny = (py + 0.5f) / size * 2f - 1f // -1 = muzzle end, +1 = breech end
            // Peak thermal radiation near muzzle (-0.65..-0.15), tapering gracefully toward breech (+0.85)
            val axial = smoothstep(-0.96f, -0.58f, ny) * (1f - smoothstep(-0.12f, 0.92f, ny))
            if (axial <= 0.008f) continue
            val barrelHalfW = lerp(0.24f, 0.34f, (ny + 1f) * 0.5f)
            for (px in 2 until size - 2) {
                val nx = (px + 0.5f) / size * 2f - 1f
                val ax = abs(nx)
                if (ax > barrelHalfW * 2.8f) continue
                val sleeve = exp(-sq(ax / (barrelHalfW * 0.72f)))
                val aura = exp(-sq(ax / (barrelHalfW * 1.65f))) * 0.42f
                val a = ((sleeve * 0.88f + aura) * axial).coerceIn(0f, 1f)
                if (a <= 0.008f) continue
                // Slightly brighter center crown of the hot steel barrel
                val lum = (0.68f + sleeve * 0.32f).coerceIn(0.60f, 1f)
                setPixel(buf, ox + px, oy + py, lum, lum, lum, a)
            }
        }
    }

    /**
     * Silky-smooth radial thermal heat-field mask (64x64) for `DISPLACEMENT_FRAGMENT_SHADER` (`layer3`).
     * Encodes exact neutral RG `(128, 128)` with `B = 0` across the entire cell so bilinear filtering
     * NEVER introduces static RG offset noise or edge bleed; alpha blends `B` smoothly down from `255`
     * (cold air) toward `0` (blistering hot air around flamethrower streams), driving continuous
     * world-space animated convective mirage refraction in the GPU shader.
     */
    private fun paintHeatShimmerNormal(buf: IntArray, ox: Int, oy: Int, size: Int) {
        val neutralRg = 128f / 255f
        for (py in 0 until size) {
            val ny = (py + 0.5f) / size * 2f - 1f
            val nySq = ny * ny
            for (px in 0 until size) {
                val nx = (px + 0.5f) / size * 2f - 1f
                val rSq = nx * nx + nySq
                val alpha = if (rSq >= 0.8464f) {
                    0f
                } else {
                    val r = sqrt(rSq)
                    val bell = 1f - smoothstep(0.06f, 0.92f, r)
                    (bell * bell * (0.42f + 0.58f * bell) * 0.94f).coerceIn(0f, 1f)
                }
                setPixel(buf, ox + px, oy + py, neutralRg, neutralRg, 0f, alpha)
            }
        }
    }

    /**
     * Unified realistic military fuel-flame sprite (64x64, pre-colored RGBA matching HD `flame.png`/`fire.png`).
     * `billowing = false`: directional pressurized flamethrower tongue pointing UP (-Y).
     * `billowing = true`: rolling turbulent burning napalm plume for mid-stream & ground fire.
     */
    private fun paintFlameTongue(buf: IntArray, ox: Int, oy: Int, size: Int, billowing: Boolean) {
        val seed = if (billowing) 1723 else 1667
        for (py in 2 until size - 2) {
            val ny = (py + 0.5f) / size * 2f - 1f // -1 = leading tip, +1 = nozzle root
            val nySq = ny * ny
            if (nySq > 0.9604f) continue
            for (px in 2 until size - 2) {
                val nx = (px + 0.5f) / size * 2f - 1f
                val sx = if (billowing) nx * 1.08f else nx * (1.25f + (1f - (ny + 1f) * 0.5f) * 0.55f)
                val rSq = sx * sx + nySq
                if (rSq > 0.9604f) continue
                val r = sqrt(rSq)

                val wx = nx * 3.2f + fbm(nx * 2.4f + 1.5f, ny * 2.8f - 2.2f, 3, seed) * 0.78f
                val wy = ny * 3.2f + fbm(nx * 2.4f - 3.1f, ny * 2.8f + 1.9f, 3, seed + 29) * 0.78f
                val turb = fbm(wx, wy, 4, seed + 61)
                val fine = fbm(nx * 6.5f, ny * 6.5f, 3, seed + 97)

                val edge = 1f - r + (turb - 0.46f) * 0.56f + (fine - 0.5f) * 0.22f
                val density = edge * (1f - smoothstep(0.80f, 0.98f, r))
                if (density <= 0.03f) continue
                val alpha = smoothstep(0.03f, 0.34f, density) * (if (billowing) 0.90f else 0.94f)
                if (alpha <= 0.012f) continue

                // Cohesive realistic fuel-flame temperature ramp:
                // pale-gold ignition core -> vivid orange-amber body -> deep crimson-scarlet licking tips.
                val coreBias = if (billowing) (1f - r * 0.85f) else (1f - r * 0.72f) * (0.72f + (ny + 1f) * 0.16f)
                val temp = (coreBias * 0.80f + turb * 0.36f + fine * 0.14f).coerceIn(0f, 1.15f)
                val fOrg = smoothstep(0.24f, 0.54f, temp)
                val fYel = smoothstep(0.54f, 0.82f, temp)
                val fWht = smoothstep(0.82f, 1.06f, temp)

                var cr = 0.78f
                var cg = 0.15f
                var cb = 0.03f

                cr = lerp(cr, 1.00f, fOrg)
                cg = lerp(cg, 0.48f, fOrg)
                cb = lerp(cb, 0.07f, fOrg)

                cr = lerp(cr, 1.00f, fYel)
                cg = lerp(cg, 0.86f, fYel)
                cb = lerp(cb, 0.30f, fYel)

                cr = lerp(cr, 1.00f, fWht)
                cg = lerp(cg, 0.97f, fWht)
                cb = lerp(cb, 0.78f, fWht)

                setPixel(buf, ox + px, oy + py, cr, cg, cb, alpha)
            }
        }
    }

    /**
     * Heavy weathered steel hydraulic factory blast door slab (128x64, pre-colored RGBA).
     * Matches HD military factory metalwork: dark gunmetal corrugated armor ribs, recessed bolts,
     * beveled steel edge frames, and muted industrial amber-black hazard chevrons along bottom sill.
     */
    private fun paintFactoryDoorPanel(buf: IntArray, ox: Int, oy: Int, w: Int, h: Int) {
        for (py in 2 until h - 2) {
            val v = (py - 2f) / (h - 4f) // 0 = top, 1 = bottom
            for (px in 2 until w - 2) {
                val u = (px - 2f) / (w - 4f) // 0 = left, 1 = right
                val grit = fbm(u * 14f + 2.3f, v * 8f - 1.1f, 3, 1801)
                val grime = fbm(u * 6f - 4.7f, v * 5f + 3.2f, 3, 1831)

                // Horizontal corrugated steel armor ribs across mid-body
                val ribWave = sin(v * 6f * 3.1415927f * 2f) * 0.5f + 0.5f
                val inHazardBand = v >= 0.78f && v <= 0.93f
                val topFrame = v < 0.12f
                val bottomLip = v > 0.93f
                val sideFrame = u < 0.055f || u > 0.945f

                // Base gunmetal steel shading matching HD land/experimental/mech factories
                var baseVal = 0.25f + ribWave * 0.07f + (grit - 0.5f) * 0.08f - grime * 0.06f
                // Vertical top-to-bottom ambient occlusion (darker under arch overhang at top & ground at bottom)
                val ao = (0.76f + 0.26f * sin(v * 3.1415927f)).coerceIn(0.62f, 1.04f)
                baseVal *= ao

                var cr = baseVal * 0.98f
                var cg = baseVal * 1.03f
                var cb = baseVal * 1.12f

                if (topFrame || sideFrame || bottomLip) {
                    val bevel = if (v < 0.05f || u < 0.025f) 1.24f else 0.72f
                    cr = (0.28f * bevel + (grit - 0.5f) * 0.05f)
                    cg = (0.30f * bevel + (grit - 0.5f) * 0.05f)
                    cb = (0.33f * bevel + (grit - 0.5f) * 0.05f)
                }

                // Subtle vertical panel seam lines at 1/3 and 2/3 width
                val seam = min(abs(u - 0.333f), abs(u - 0.667f))
                if (seam < 0.012f && !inHazardBand) {
                    val s = smoothstep(0f, 0.012f, seam)
                    cr *= 0.55f + 0.45f * s
                    cg *= 0.55f + 0.45f * s
                    cb *= 0.55f + 0.45f * s
                }

                // Muted worn industrial amber/charcoal diagonal hazard chevron strip along bottom sill
                if (inHazardBand && !sideFrame) {
                    val stripePhase = ((u * 10f + v * 4.5f) % 1f + 1f) % 1f
                    val isYellow = stripePhase < 0.48f
                    val wear = (0.78f + (grit - 0.5f) * 0.26f - grime * 0.14f).coerceIn(0.45f, 1.02f)
                    if (isYellow) {
                        cr = 0.74f * wear
                        cg = 0.54f * wear
                        cb = 0.14f * wear
                    } else {
                        cr = 0.12f * wear
                        cg = 0.12f * wear
                        cb = 0.13f * wear
                    }
                    // Dark top/bottom border rule framing hazard strip
                    if (v < 0.80f || v > 0.91f) {
                        cr *= 0.55f; cg *= 0.55f; cb *= 0.55f
                    }
                }

                // Rivet dots along top and bottom rails
                if ((abs(v - 0.07f) < 0.032f || abs(v - 0.72f) < 0.028f) && !sideFrame) {
                    val rCell = ((u * 8f) % 1f) - 0.5f
                    val rY = (if (v < 0.4f) v - 0.07f else v - 0.72f) * 3.5f
                    val rDistSq = rCell * rCell + rY * rY
                    if (rDistSq < 0.045f) {
                        val rivetLit = 1f - smoothstep(0.01f, 0.045f, rDistSq)
                        cr = lerp(cr, 0.52f, rivetLit * 0.65f)
                        cg = lerp(cg, 0.56f, rivetLit * 0.65f)
                        cb = lerp(cb, 0.62f, rivetLit * 0.65f)
                    }
                }

                // Crisp dark outer edge border so closed door seams read sharply at zoom 1.0x
                val edgeDark = if (u < 0.02f || u > 0.98f || v < 0.025f || v > 0.975f) 0.48f else 1.0f
                setPixel(
                    buf, ox + px, oy + py,
                    (cr * edgeDark).coerceIn(0f, 1f),
                    (cg * edgeDark).coerceIn(0f, 1f),
                    (cb * edgeDark).coerceIn(0f, 1f),
                    1.0f,
                )
            }
        }
    }

    /**
     * Warm tungsten-amber recessed hangar bay interior work-light gradient (128x64, pre-colored RGBA).
     * Brightest beneath the top overhead factory lintel, spilling softly downward into the open bay.
     */
    private fun paintFactoryBayGlow(buf: IntArray, ox: Int, oy: Int, w: Int, h: Int) {
        for (py in 2 until h - 2) {
            val v = (py - 2f) / (h - 4f) // 0 = top inside hangar, 1 = apron floor
            val vFalloff = smoothstep(0.0f, 0.14f, v) * exp(-sq((v - 0.16f) / 0.56f))
            if (vFalloff <= 0.008f) continue
            for (px in 2 until w - 2) {
                val u = (px - 2f) / (w - 4f) * 2f - 1f // -1..+1
                val hFalloff = 1f - smoothstep(0.28f, 0.98f, abs(u))
                val lampTwin = exp(-sq((abs(u) - 0.34f) / 0.36f)) * 0.45f + exp(-sq(u / 0.55f)) * 0.65f
                val a = (vFalloff * hFalloff * lampTwin * 0.86f).coerceIn(0f, 0.88f)
                if (a <= 0.008f) continue
                val hot = (vFalloff * lampTwin).coerceIn(0f, 1f)
                val cr = 1.00f
                val cg = lerp(0.54f, 0.84f, hot)
                val cb = lerp(0.14f, 0.46f, hot * hot)
                setPixel(buf, ox + px, oy + py, cr, cg, cb, a)
            }
        }
    }

    /**
     * High-resolution 128x128 anti-aliased radial high-voltage Tesla lightning starburst (white-tinted
     * filament core + smooth cyan-white ionized plasma glow so runtime color tinting stays vivid and
     * razor-crisp with zero pixel-art staircase artifacts).
     */
    private fun paintLightningBurst(buf: IntArray, ox: Int, oy: Int, size: Int, seed: Int, webLoops: Boolean) {
        val cx = size * 0.5f
        val cy = size * 0.5f
        val maxR = size * 0.455f
        val coreField = FloatArray(size * size)
        val glowField = FloatArray(size * size)

        // Blazing compact ionized plasma nucleus at center.
        for (py in 2 until size - 2) {
            val dy = py + 0.5f - cy
            for (px in 2 until size - 2) {
                val dx = px + 0.5f - cx
                val r = sqrt(dx * dx + dy * dy) / maxR
                if (r > 0.72f) continue
                val n = fbm(dx * 0.14f + seed * 0.01f, dy * 0.14f - seed * 0.01f, 3, seed + 19)
                val core = exp(-sq(r / (0.14f + n * 0.05f))) * 0.92f
                val halo = exp(-sq(r / 0.36f)) * (0.34f + n * 0.18f)
                val idx = py * size + px
                coreField[idx] = max(coreField[idx], core)
                glowField[idx] = max(glowField[idx], halo)
            }
        }

        // 8 asymmetric jagged branching electric arcs radiating outward from the breakdown core.
        val boltCount = if (webLoops) 9 else 8
        val midX = FloatArray(boltCount)
        val midY = FloatArray(boltCount)
        for (b in 0 until boltCount) {
            val baseAng = (b.toFloat() / boltCount) * 6.2831855f +
                (hash2(b, 1, seed) - 0.5f) * (if (webLoops) 0.42f else 0.34f)
            val reach = maxR * (0.68f + hash2(b, 2, seed) * 0.30f)
            val endX = cx + cos(baseAng) * reach
            val endY = cy + sin(baseAng) * reach
            val startR = 3.0f + hash2(b, 3, seed) * 3.0f
            val sx = cx + cos(baseAng) * startR
            val sy = cy + sin(baseAng) * startR

            val branchPt = paintJaggedArcPath(
                coreField, glowField, size,
                sx, sy, endX, endY,
                steps = 9,
                jitter = 5.4f + hash2(b, 4, seed) * 3.2f,
                coreWidth = if (webLoops) 1.15f else 1.32f,
                glowWidth = if (webLoops) 4.4f else 5.0f,
                intensity = 1.0f,
                seed = seed + b * 97,
            )
            midX[b] = branchPt[0]
            midY[b] = branchPt[1]

            // 1-2 forked secondary dielectric breakdown branches splitting off each primary arc.
            val forkCount = if (b % 2 == 0) 2 else 1
            for (f in 0 until forkCount) {
                val fx0 = if (f == 0) branchPt[0] else branchPt[2]
                val fy0 = if (f == 0) branchPt[1] else branchPt[3]
                val side = if (((b + f) and 1) == 0) 1f else -1f
                val forkAng = baseAng + side * (0.44f + hash2(b * 7 + f, 5, seed) * 0.46f)
                val forkLen = reach * (0.28f + hash2(b * 7 + f, 6, seed) * 0.24f)
                val fx1 = (fx0 + cos(forkAng) * forkLen).coerceIn(5f, size - 5f)
                val fy1 = (fy0 + sin(forkAng) * forkLen).coerceIn(5f, size - 5f)
                paintJaggedArcPath(
                    coreField, glowField, size,
                    fx0, fy0, fx1, fy1,
                    steps = 5,
                    jitter = 3.1f,
                    coreWidth = 0.85f,
                    glowWidth = 3.2f,
                    intensity = 0.82f,
                    seed = seed + b * 211 + f * 43,
                )
            }
        }

        // Secondary spider-web cross-arcs jumping between adjacent radial tendrils in variant B.
        if (webLoops) {
            for (b in 0 until boltCount) {
                if (hash2(b, 17, seed) < 0.35f) continue
                val next = (b + 1) % boltCount
                paintJaggedArcPath(
                    coreField, glowField, size,
                    midX[b], midY[b], midX[next], midY[next],
                    steps = 5,
                    jitter = 3.0f,
                    coreWidth = 0.78f,
                    glowWidth = 2.9f,
                    intensity = 0.68f,
                    seed = seed + b * 313 + 7,
                )
            }
        }

        commitElectricFields(buf, ox, oy, size, coreField, glowField)
    }

    /**
     * Directional 128x128 high-voltage jagged forked lightning whip/arc (anchored at bottom-center
     * `(64, 114)` shooting upward to `(64, 14)`). Used for hull-grounding discharge whips and
     * multi-segment lightning bolt arcs.
     */
    private fun paintLightningArcBolt(buf: IntArray, ox: Int, oy: Int, size: Int) {
        val coreField = FloatArray(size * size)
        val glowField = FloatArray(size * size)
        val sx = size * 0.5f
        val sy = size * 0.90f
        val ex = size * 0.5f
        val ey = size * 0.10f

        val pts = paintJaggedArcPath(
            coreField, glowField, size,
            sx, sy, ex, ey,
            steps = 11,
            jitter = 9.5f,
            coreWidth = 1.55f,
            glowWidth = 5.8f,
            intensity = 1.0f,
            seed = 4129,
        )
        // Secondary intertwined high-voltage filament hugging the primary discharge channel.
        paintJaggedArcPath(
            coreField, glowField, size,
            sx, sy, ex, ey,
            steps = 9,
            jitter = 11.5f,
            coreWidth = 0.85f,
            glowWidth = 3.4f,
            intensity = 0.66f,
            seed = 4397,
        )
        // Two sharp side forks peeling off mid-bolt.
        paintJaggedArcPath(
            coreField, glowField, size,
            pts[0], pts[1],
            (pts[0] - 24f).coerceIn(8f, size - 8f), (pts[1] - 26f).coerceIn(8f, size - 8f),
            steps = 5, jitter = 4.0f, coreWidth = 0.92f, glowWidth = 3.5f, intensity = 0.80f, seed = 4513,
        )
        paintJaggedArcPath(
            coreField, glowField, size,
            pts[2], pts[3],
            (pts[2] + 22f).coerceIn(8f, size - 8f), (pts[3] - 22f).coerceIn(8f, size - 8f),
            steps = 5, jitter = 3.8f, coreWidth = 0.88f, glowWidth = 3.3f, intensity = 0.76f, seed = 4651,
        )
        commitElectricFields(buf, ox, oy, size, coreField, glowField)
    }

    /**
     * 128x128 high-voltage electromagnetic corona shock ring with crackling jagged perimeter arcs
     * and ionized plasma sheath (no blurry flat circle, zero pixel art).
     */
    private fun paintLightningCoronaRing(buf: IntArray, ox: Int, oy: Int, size: Int) {
        val cx = size * 0.5f
        val cy = size * 0.5f
        val ringR = size * 0.375f
        val coreField = FloatArray(size * size)
        val glowField = FloatArray(size * size)

        // Subtle electromagnetic plasma pressure ring.
        for (py in 2 until size - 2) {
            val dy = py + 0.5f - cy
            for (px in 2 until size - 2) {
                val dx = px + 0.5f - cx
                val dist = sqrt(dx * dx + dy * dy)
                val ang = atan2(dy, dx)
                val ripple = (fbm(cos(ang) * 3.2f + 2.1f, sin(ang) * 3.2f - 1.7f, 3, 5209) - 0.5f) * 4.5f
                val d = abs(dist - (ringR + ripple))
                if (d > 14f) continue
                val ringGlow = exp(-sq(d / 5.2f)) * 0.52f
                val ringEdge = exp(-sq(d / 1.65f)) * 0.42f
                val idx = py * size + px
                glowField[idx] = max(glowField[idx], ringGlow)
                coreField[idx] = max(coreField[idx], ringEdge)
            }
        }

        // Crackling segmented electric arc loop dancing around the expanding ring perimeter!
        val segs = 18
        var prevX = cx + ringR
        var prevY = cy
        for (i in 1..segs) {
            val ang = (i.toFloat() / segs) * 6.2831855f
            val rOff = if (i == segs) 0f else (hash2(i, 3, 5501) - 0.5f) * 8.5f
            val nx = cx + cos(ang) * (ringR + rOff)
            val ny = cy + sin(ang) * (ringR + rOff)
            if (hash2(i, 9, 5501) > 0.14f) {
                paintJaggedArcPath(
                    coreField, glowField, size,
                    prevX, prevY, nx, ny,
                    steps = 3,
                    jitter = 3.2f,
                    coreWidth = 0.95f,
                    glowWidth = 3.8f,
                    intensity = 0.88f,
                    seed = 5501 + i * 71,
                )
            }
            prevX = nx
            prevY = ny
        }

        commitElectricFields(buf, ox, oy, size, coreField, glowField)
    }

    /**
     * Rasterizes a smooth anti-aliased jagged electric arc path into [coreField] & [glowField]
     * and returns two mid-path anchor coordinates `[mx0, my0, mx1, my1]` for spawning forked branches.
     */
    private fun paintJaggedArcPath(
        coreField: FloatArray,
        glowField: FloatArray,
        size: Int,
        x0: Float,
        y0: Float,
        x1: Float,
        y1: Float,
        steps: Int,
        jitter: Float,
        coreWidth: Float,
        glowWidth: Float,
        intensity: Float,
        seed: Int,
    ): FloatArray {
        val dx = x1 - x0
        val dy = y1 - y0
        val len = sqrt(dx * dx + dy * dy).coerceAtLeast(1f)
        val perpX = -dy / len
        val perpY = dx / len
        var px = x0
        var py = y0
        val anchors = floatArrayOf(lerp(x0, x1, 0.42f), lerp(y0, y1, 0.42f), lerp(x0, x1, 0.68f), lerp(y0, y1, 0.68f))
        val anchorIdx0 = (steps * 0.42f).toInt().coerceIn(1, max(1, steps - 1))
        val anchorIdx1 = (steps * 0.68f).toInt().coerceIn(1, max(1, steps - 1))

        for (i in 1..steps) {
            val t = i.toFloat() / steps
            val env = sin(t * 3.1415927f)
            val disp = if (i == steps) 0f else (hash2(i, 11, seed) - 0.5f) * 2f * jitter * (0.35f + 0.65f * env)
            val nx = (x0 + dx * t + perpX * disp).coerceIn(3f, size - 4f)
            val ny = (y0 + dy * t + perpY * disp).coerceIn(3f, size - 4f)
            if (i == anchorIdx0) { anchors[0] = nx; anchors[1] = ny }
            if (i == anchorIdx1) { anchors[2] = nx; anchors[3] = ny }
            val segTaper = (1f - t * 0.42f) * intensity
            stampElectricSegment(
                coreField, glowField, size,
                px, py, nx, ny,
                coreWidth * (1f - t * 0.35f),
                glowWidth * (1f - t * 0.25f),
                segTaper,
            )
            px = nx
            py = ny
        }
        return anchors
    }

    private fun stampElectricSegment(
        coreField: FloatArray,
        glowField: FloatArray,
        size: Int,
        ax: Float,
        ay: Float,
        bx: Float,
        by: Float,
        coreW: Float,
        glowW: Float,
        intensity: Float,
    ) {
        val pad = (glowW * 2.2f).toInt() + 2
        val minX = max(2, min(ax, bx).toInt() - pad)
        val maxX = min(size - 3, max(ax, bx).toInt() + pad)
        val minY = max(2, min(ay, by).toInt() - pad)
        val maxY = min(size - 3, max(ay, by).toInt() + pad)
        val abx = bx - ax
        val aby = by - ay
        val abLenSq = (abx * abx + aby * aby).coerceAtLeast(0.0001f)
        val invCore = 1f / coreW.coerceAtLeast(0.45f)
        val invGlow = 1f / glowW.coerceAtLeast(1.2f)
        val maxDistSq = sq(glowW * 2.3f)

        for (py in minY..maxY) {
            val fy = py + 0.5f
            val apy = fy - ay
            val row = py * size
            for (px in minX..maxX) {
                val fx = px + 0.5f
                val apx = fx - ax
                val proj = ((apx * abx + apy * aby) / abLenSq).coerceIn(0f, 1f)
                val cx = ax + abx * proj
                val cy = ay + aby * proj
                val dSq = sq(fx - cx) + sq(fy - cy)
                if (dSq > maxDistSq) continue
                val d = sqrt(dSq)
                val core = exp(-sq(d * invCore)) * intensity
                val glow = exp(-sq(d * invGlow)) * intensity * 0.85f
                val idx = row + px
                if (core > coreField[idx]) coreField[idx] = core
                if (glow > glowField[idx]) glowField[idx] = glow
            }
        }
    }

    /**
     * Converts separated filament core + ionization corona fields into pre-shaded white/electric-cyan
     * ARGB pixels so tinting keeps an incandescent white core surrounded by saturated ionized glow.
     */
    private fun commitElectricFields(
        buf: IntArray,
        ox: Int,
        oy: Int,
        size: Int,
        coreField: FloatArray,
        glowField: FloatArray,
    ) {
        for (py in 2 until size - 2) {
            val row = py * size
            for (px in 2 until size - 2) {
                val idx = row + px
                val c = coreField[idx].coerceIn(0f, 1f)
                val g = glowField[idx].coerceIn(0f, 1f)
                val alpha = (c * 0.98f + g * 0.72f * (1f - c * 0.55f)).coerceIn(0f, 1f)
                if (alpha <= 0.012f) continue
                // White-hot filament core fading into crisp luminous cyan-white glow (fully tintable).
                val hot = smoothstep(0.16f, 0.76f, c)
                val r = lerp(0.56f, 1.00f, hot)
                val gr = lerp(0.88f, 1.00f, hot)
                val b = 1.00f
                setPixel(buf, ox + px, oy + py, r, gr, b, alpha)
            }
        }
    }

    // -------------------------------------------------------------------------
    // Noise & Pixel Utilities
    // -------------------------------------------------------------------------

    private fun sq(v: Float): Float = v * v

    private fun fastFloor(x: Float): Int {
        val xi = x.toInt()
        return if (x < xi) xi - 1 else xi
    }

    private fun hash2(ix: Int, iy: Int, seed: Int): Float {
        var h = ix * 374761393 + iy * 668265263 + seed * 1442695041
        h = (h xor (h ushr 13)) * 1274126177
        h = h xor (h ushr 16)
        return (h ushr 8).toFloat() / 16777216f
    }

    private fun valueNoise(x: Float, y: Float, seed: Int): Float {
        val ix = fastFloor(x)
        val iy = fastFloor(y)
        val fx = x - ix
        val fy = y - iy
        val ux = fx * fx * (3f - 2f * fx)
        val uy = fy * fy * (3f - 2f * fy)
        val a = hash2(ix, iy, seed)
        val b = hash2(ix + 1, iy, seed)
        val c = hash2(ix, iy + 1, seed)
        val d = hash2(ix + 1, iy + 1, seed)
        return lerp(lerp(a, b, ux), lerp(c, d, ux), uy)
    }

    private fun fbm(x: Float, y: Float, octaves: Int, seed: Int): Float {
        var sum = 0f
        var amp = 0.5f
        var norm = 0f
        var px = x
        var py = y
        for (i in 0 until octaves) {
            sum += valueNoise(px, py, seed + i * 53) * amp
            norm += amp
            // Slight domain rotation per octave avoids grid alignment artifacts.
            val nx = px * 1.62f - py * 1.18f + 13.7f
            val ny = px * 1.18f + py * 1.62f - 7.3f
            px = nx
            py = ny
            amp *= 0.5f
        }
        return if (norm > 0f) sum / norm else 0f
    }

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        if (edge0 == edge1) return if (x < edge0) 0f else 1f
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    private fun setPixel(buf: IntArray, x: Int, y: Int, r: Float, g: Float, b: Float, a: Float) {
        if (x !in 0 until ATLAS_WIDTH || y !in 0 until ATLAS_HEIGHT) return
        val ai = (a.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
        val ri = (r.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
        val gi = (g.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
        val bi = (b.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
        buf[y * ATLAS_WIDTH + x] = (ai shl 24) or (ri shl 16) or (gi shl 8) or bi
    }

    private fun blendOver(buf: IntArray, x: Int, y: Int, r: Float, g: Float, b: Float, a: Float) {
        if (x !in 0 until ATLAS_WIDTH || y !in 0 until ATLAS_HEIGHT) return
        val idx = y * ATLAS_WIDTH + x
        val dst = buf[idx]
        val da = ((dst ushr 24) and 0xFF) / 255f
        val dr = ((dst ushr 16) and 0xFF) / 255f
        val dg = ((dst ushr 8) and 0xFF) / 255f
        val db = (dst and 0xFF) / 255f
        val sa = a.coerceIn(0f, 1f)
        val outA = sa + da * (1f - sa)
        if (outA <= 0.001f) return
        val invOutA = 1f / outA
        val outR = (r * sa + dr * da * (1f - sa)) * invOutA
        val outG = (g * sa + dg * da * (1f - sa)) * invOutA
        val outB = (b * sa + db * da * (1f - sa)) * invOutA
        setPixel(buf, x, y, outR, outG, outB, outA)
    }

    /**
     * 128x128 realistic 4-blade sculpted dark-steel VTOL turbine rotor with bright machined leading
     * edges, subtle trailing rotational motion-sweep arcs (for crisp readable spin at 60fps without
     * strobing), and a riveted central spinner hub. Drawn in normal alpha mode (untinted).
     */
    private fun paintTurbineRotorBlades(buf: IntArray, ox: Int, oy: Int, size: Int) {
        val twoPi = 6.2831855f
        val bladeStep = twoPi / 4f
        for (py in 2 until size - 2) {
            val ny = (py + 0.5f) / size * 2f - 1f
            for (px in 2 until size - 2) {
                val nx = (px + 0.5f) / size * 2f - 1f
                val r = sqrt(nx * nx + ny * ny)
                if (r > 0.96f) continue

                val ang = ((atan2(ny, nx) % twoPi) + twoPi) % twoPi
                // Subtle forward-swept curved airfoil blade angle as radius grows
                val sweptAng = ((ang - r * 0.24f) % bladeStep + bladeStep) % bladeStep
                // Distance from blade centerline (0 = leading/center, trailing sweep extends behind blade)
                val distCenter = min(sweptAng, bladeStep - sweptAng)
                val isTrailing = sweptAng < bladeStep * 0.55f

                // Tapered aerodynamic fan blade half-width (wider mid-span, sleek near tip)
                val radialSpan = smoothstep(0.14f, 0.26f, r) * (1f - smoothstep(0.84f, 0.95f, r))
                val bladeHalfAng = lerp(0.32f, 0.14f, r) * (0.85f + 0.25f * sin(r * 3.14159f))

                var colR = 0f
                var colG = 0f
                var colB = 0f
                var alpha = 0f

                // 1. Subtle translucent rotational motion-blur arc behind each blade for smooth visual spin
                if (radialSpan > 0.01f && isTrailing && sweptAng < bladeStep * 0.48f) {
                    val trailT = 1f - sweptAng / (bladeStep * 0.48f)
                    val trailA = trailT * trailT * 0.34f * radialSpan
                    colR = 0.58f; colG = 0.64f; colB = 0.70f; alpha = trailA
                }

                // 2. Crisp solid machined metallic airfoil blade
                if (radialSpan > 0.01f && distCenter < bladeHalfAng * 1.25f) {
                    val bladeMask = (1f - smoothstep(bladeHalfAng * 0.68f, bladeHalfAng * 1.12f, distCenter)) * radialSpan
                    if (bladeMask > 0.01f) {
                        // Leading edge gets a crisp silver metallic highlight; trailing edge shades darker gunmetal
                        val chord = if (sweptAng < bladeStep * 0.5f) {
                            (sweptAng / max(bladeHalfAng, 0.05f)).coerceIn(0f, 1f)
                        } else {
                            -((bladeStep - sweptAng) / max(bladeHalfAng, 0.05f)).coerceIn(0f, 1f)
                        }
                        val leadSpec = exp(-((chord + 0.42f) / 0.36f) * ((chord + 0.42f) / 0.36f))
                        val tipStripe = smoothstep(0.76f, 0.85f, r) * (1f - smoothstep(0.88f, 0.94f, r))
                        val baseMetal = 0.22f + 0.28f * (1f - chord * 0.5f) + leadSpec * 0.44f
                        val br = (baseMetal * 0.95f + tipStripe * 0.28f).coerceIn(0f, 1f)
                        val bg = (baseMetal * 0.98f + tipStripe * 0.26f).coerceIn(0f, 1f)
                        val bb = (baseMetal * 1.05f + tipStripe * 0.22f).coerceIn(0f, 1f)
                        val ba = (bladeMask * 0.96f).coerceIn(0f, 1f)
                        val outA = ba + alpha * (1f - ba)
                        if (outA > 0.001f) {
                            colR = (br * ba + colR * alpha * (1f - ba)) / outA
                            colG = (bg * ba + colG * alpha * (1f - ba)) / outA
                            colB = (bb * ba + colB * alpha * (1f - ba)) / outA
                            alpha = outA
                        }
                    }
                }

                // 3. Machined center spinner cap & dark shadow ring
                if (r < 0.26f) {
                    val hubMask = 1f - smoothstep(0.19f, 0.24f, r)
                    val rimDark = smoothstep(0.14f, 0.20f, r) * (1f - smoothstep(0.20f, 0.25f, r))
                    val dirLight = (0.58f - (nx * 1.4f + ny * 1.4f) * 0.55f).coerceIn(0.24f, 1.0f)
                    val hr = (dirLight * 0.72f * (1f - rimDark * 0.55f)).coerceIn(0f, 1f)
                    val hg = (dirLight * 0.76f * (1f - rimDark * 0.55f)).coerceIn(0f, 1f)
                    val hb = (dirLight * 0.82f * (1f - rimDark * 0.55f)).coerceIn(0f, 1f)
                    val outA = hubMask + alpha * (1f - hubMask)
                    if (outA > 0.001f) {
                        colR = (hr * hubMask + colR * alpha * (1f - hubMask)) / outA
                        colG = (hg * hubMask + colG * alpha * (1f - hubMask)) / outA
                        colB = (hb * hubMask + colB * alpha * (1f - hubMask)) / outA
                        alpha = outA
                    }
                }

                if (alpha > 0.006f) {
                    setPixel(buf, ox + px, oy + py, colR, colG, colB, alpha)
                }
            }
        }
    }

    /**
     * 128x128 aerodynamic supersonic jet/ion afterburner plume pointing DOWN (+Y tail exhaust,
     * nozzle mouth anchored near top y = 0.08, tapering to sharp supersonic tip at y = 0.94) with
     * glowing nozzle throat and 3 crisp Mach shock diamonds along the exhaust centerline.
     * Pure white RGB + sculpted intensity in Alpha so any aircraft tint filter renders cleanly!
     */
    private fun paintAfterburnerPlume(buf: IntArray, ox: Int, oy: Int, size: Int) {
        for (py in 2 until size - 2) {
            val v = (py + 0.5f) / size  // 0 = nozzle top, 1 = exhaust tail tip
            val t = ((v - 0.04f) / 0.92f).coerceIn(0f, 1f)
            if (v < 0.02f || v > 0.98f) continue
            // Envelope rises swiftly at nozzle mouth, tapers smoothly to a fine supersonic spear tip
            val mouthIn = smoothstep(0.02f, 0.11f, v)
            val tailOut = (1f - t).pow(1.22f)
            // Aerodynamic cone half-width narrows smoothly toward the tail
            val halfW = lerp(0.34f, 0.035f, t.pow(0.78f)) * (0.72f + 0.28f * mouthIn)
            // 3 supersonic Mach shock diamonds spaced cleanly along exhaust axis
            val d1 = exp(-((t - 0.16f) / 0.075f) * ((t - 0.16f) / 0.075f))
            val d2 = exp(-((t - 0.37f) / 0.075f) * ((t - 0.37f) / 0.075f)) * 0.78f
            val d3 = exp(-((t - 0.58f) / 0.085f) * ((t - 0.58f) / 0.085f)) * 0.52f
            val machDiamonds = (d1 + d2 + d3).coerceIn(0f, 1.2f)

            for (px in 2 until size - 2) {
                val nx = ((px + 0.5f) / size - 0.5f) * 2f  // -1..+1
                val ax = abs(nx)
                val radialOuter = exp(-(ax / max(halfW, 0.02f)).pow(2.1f))
                val radialCore = exp(-(ax / max(halfW * 0.42f, 0.012f)).pow(2.0f))

                val sheath = radialOuter * mouthIn * tailOut * 0.78f
                val core = radialCore * mouthIn * (1f - t).pow(0.95f) * (0.58f + machDiamonds * 0.55f)
                val alpha = (sheath + core * 0.85f).coerceIn(0f, 1f)
                if (alpha > 0.008f) {
                    setPixel(buf, ox + px, oy + py, 1f, 1f, 1f, alpha)
                }
            }
        }
    }

    /**
     * 128x128 crisp sci-fi segmented optical aperture targeting reticle ring for Laser Defence
     * (4 curved arc quadrants + fine cardinal ticks + soft inner lens halo). Pure white RGB + Alpha.
     */
    private fun paintLaserDefenceReticle(buf: IntArray, ox: Int, oy: Int, size: Int) {
        val twoPi = 6.2831855f
        val qStep = twoPi / 4f
        for (py in 2 until size - 2) {
            val ny = (py + 0.5f) / size * 2f - 1f
            for (px in 2 until size - 2) {
                val nx = (px + 0.5f) / size * 2f - 1f
                val r = sqrt(nx * nx + ny * ny)
                if (r > 0.96f) continue

                val ang = ((atan2(ny, nx) % qStep) + qStep) % qStep
                val distGap = min(ang, qStep - ang)
                // 4 crisp arc segments at r = 0.74 with clean gaps at 0/90/180/270 deg
                val arcRing = exp(-((r - 0.74f) / 0.065f) * ((r - 0.74f) / 0.065f)) * smoothstep(0.18f, 0.28f, distGap)
                // 4 fine inward tick marks at the cardinal gaps
                val tickAng = exp(-((distGap / 0.065f) * (distGap / 0.065f)))
                val tickRad = smoothstep(0.50f, 0.58f, r) * (1f - smoothstep(0.84f, 0.92f, r))
                val ticks = tickAng * tickRad * 0.88f
                // Soft glowing inner optical lens ring
                val innerLens = exp(-((r - 0.30f) / 0.14f) * ((r - 0.30f) / 0.14f)) * 0.42f

                val alpha = (arcRing * 0.92f + ticks + innerLens).coerceIn(0f, 1f)
                if (alpha > 0.008f) {
                    setPixel(buf, ox + px, oy + py, 1f, 1f, 1f, alpha)
                }
            }
        }
    }

    /**
     * 128x128 sci-fi hexagonal honeycomb energy shield impact ripple (pure white RGB + sculpted Alpha
     * so cyan / blue / violet / crimson critical shield states tint cleanly!).
     */
    private fun paintHexShieldRipple(buf: IntArray, ox: Int, oy: Int, size: Int) {
        val s3 = 1.7320508f
        val cellScale = 5.4f
        for (py in 2 until size - 2) {
            val ny = (py + 0.5f) / size * 2f - 1f
            for (px in 2 until size - 2) {
                val nx = (px + 0.5f) / size * 2f - 1f
                val r = sqrt(nx * nx + ny * ny)
                if (r > 0.96f) continue
                // Axial hexagonal grid distance to nearest hex border
                val u = nx * cellScale
                val v = ny * cellScale
                val sx = 1.0f
                val sy = s3
                val gx1 = ((u % sx) + sx) % sx - 0.5f * sx
                val gy1 = ((v % sy) + sy) % sy - 0.5f * sy
                val gx2 = (((u + 0.5f * sx) % sx) + sx) % sx - 0.5f * sx
                val gy2 = (((v + 0.5f * sy) % sy) + sy) % sy - 0.5f * sy
                val d1 = gx1 * gx1 + gy1 * gy1
                val d2 = gx2 * gx2 + gy2 * gy2
                val lx = abs(if (d1 < d2) gx1 else gx2)
                val ly = abs(if (d1 < d2) gy1 else gy2)
                val hexDist = max(lx * 0.8660254f + ly * 0.5f, ly)
                val borderDist = abs(0.5f - hexDist)
                val hexLine = 1f - smoothstep(0.03f, 0.11f, borderDist)
                // Expanding shock crest at r = 0.72 + soft glowing impact core + hex lattice inside crest
                val shockRing = exp(-sq((r - 0.72f) / 0.14f))
                val coreGlow = exp(-sq(r / 0.34f)) * 0.65f
                val envelope = (1f - smoothstep(0.76f, 0.96f, r))
                val hexReveal = (shockRing * 0.95f + exp(-sq((r - 0.42f) / 0.28f)) * 0.55f) * hexLine
                val alpha = ((shockRing * 0.55f + hexReveal * 0.88f + coreGlow * 0.55f) * envelope).coerceIn(0f, 1f)
                if (alpha > 0.008f) {
                    setPixel(buf, ox + px, oy + py, 1f, 1f, 1f, alpha)
                }
            }
        }
    }

    /**
     * 128x128 Prandtl-Glauert supersonic vapor condensation cone (apex pointing forward -Y, swept
     * shock collar flaring cleanly aft +Y with crisp Mach vapor striations). Pure white RGB + Alpha.
     */
    private fun paintSonicBoomCone(buf: IntArray, ox: Int, oy: Int, size: Int) {
        for (py in 2 until size - 2) {
            val v = (py + 0.5f) / size  // 0 = forward apex, 1 = aft trail
            if (v < 0.10f || v > 0.92f) continue
            val t = ((v - 0.12f) / 0.76f).coerceIn(0f, 1f)
            // Curved supersonic collar profile
            val coneEdge = 0.06f + 0.84f * t.pow(0.76f)
            val aftFade = 1f - smoothstep(0.52f, 0.96f, t)
            val frontIn = smoothstep(0.0f, 0.14f, t)
            for (px in 2 until size - 2) {
                val nx = abs((px + 0.5f) / size * 2f - 1f)
                if (nx > coneEdge + 0.14f) continue
                val turb = fbm(nx * 6.5f, v * 8.0f, 3, 919)
                // Crisp outer Mach shock lip + translucent vapor skirt interior
                val distLip = abs(nx - coneEdge)
                val shockLip = exp(-sq(distLip / (0.045f + 0.035f * t)))
                val interior = (1f - smoothstep(coneEdge * 0.78f, coneEdge + 0.02f, nx)) * smoothstep(0.05f, 0.42f, t) * (1f - smoothstep(0.32f, 0.82f, t))
                val alpha = ((shockLip * 0.92f + interior * 0.46f) * frontIn * aftFade * (0.72f + 0.36f * turb)).coerceIn(0f, 1f)
                if (alpha > 0.008f) {
                    setPixel(buf, ox + px, oy + py, 1f, 1f, 1f, alpha)
                }
            }
        }
    }

    /**
     * 64x128 realistic twin parallel armored tank tread tracks with staggered grouser bars
     * and soft compressed earth margins.
     */
    private fun paintTreadTrackMark(buf: IntArray, ox: Int, oy: Int, w: Int, h: Int) {
        for (py in 2 until h - 2) {
            val v = (py + 0.5f) / h
            val endFade = smoothstep(0.02f, 0.14f, v) * (1f - smoothstep(0.86f, 0.98f, v))
            val ribPhase = sin(py * 0.85f)
            val grouser = 0.58f + 0.42f * smoothstep(-0.2f, 0.45f, ribPhase)
            for (px in 2 until w - 2) {
                val nx = abs((px + 0.5f) / w * 2f - 1f) // 0 = center, 1 = edge
                // Two parallel track lanes centered at nx = 0.62, half-width = 0.20
                val trackDist = abs(nx - 0.62f)
                if (trackDist > 0.26f) continue
                val laneMask = 1f - smoothstep(0.15f, 0.25f, trackDist)
                val grit = valueNoise(px * 0.45f, py * 0.45f, 947)
                val alpha = (laneMask * grouser * endFade * (0.58f + 0.34f * grit) * 0.66f).coerceIn(0f, 0.72f)
                if (alpha > 0.01f) {
                    val dark = 0.10f + 0.06f * grit
                    setPixel(buf, ox + px, oy + py, dark * 1.15f, dark * 0.98f, dark * 0.76f, alpha)
                }
            }
        }
    }

    /**
     * 128x128 3D parallax-shaded blasted impact crater matching RWPP's top-left directional sun:
     * deep charred interior bowl, dark shaded upper-left inner wall, warm sunlit lower-right inner
     * rim, ragged raised blasted-earth berm, and faint radial scorch streaks.
     */
    private fun paintDeep3dCrater(buf: IntArray, ox: Int, oy: Int, size: Int) {
        for (py in 2 until size - 2) {
            val ny = (py + 0.5f) / size * 2f - 1f
            for (px in 2 until size - 2) {
                val nx = (px + 0.5f) / size * 2f - 1f
                val r = sqrt(nx * nx + ny * ny)
                if (r > 0.96f) continue
                val ang = atan2(ny, nx)
                val jagged = (fbm(cos(ang) * 2.8f + 4.1f, sin(ang) * 2.8f + 1.9f, 3, 971) - 0.5f) * 0.14f
                val grit = fbm(nx * 5.2f + 2.3f, ny * 5.2f + 7.1f, 3, 991)
                val wr = r + jagged
                if (wr > 0.95f) continue

                // Directional lighting dot with top-left sun (-0.707, -0.707)
                val sunDir = if (r > 0.001f) (nx * 0.7071f + ny * 0.7071f) / r else 0f
                val bowl = 1f - smoothstep(0.42f, 0.62f, wr)
                val rimBand = exp(-sq((wr - 0.64f) / 0.11f))
                val blastRays = (1f - smoothstep(0.54f, 0.94f, wr)) * (0.45f + 0.55f * valueNoise(ang * 9f, wr * 3f, 997))

                var cr = 0.08f
                var cg = 0.07f
                var cb = 0.06f
                var alpha = 0f

                if (bowl > 0.01f) {
                    // Concave interior wall: upper-left faces away from sun (deep shadow), lower-right catches warm sunlight!
                    val slopeLight = (0.28f + sunDir * 0.42f) * smoothstep(0.10f, 0.52f, wr)
                    val soil = (0.10f + slopeLight * 0.34f) * (0.78f + 0.36f * grit)
                    cr = soil * 1.18f
                    cg = soil * 0.96f
                    cb = soil * 0.74f
                    alpha = max(alpha, bowl * 0.92f)
                }
                if (rimBand > 0.02f) {
                    // Convex raised outer earth berm: upper-left catches sun, lower-right casts shadow!
                    val bermLight = (0.36f - sunDir * 0.28f) * (0.75f + 0.40f * grit)
                    val br = bermLight * 1.15f
                    val bg = bermLight * 0.95f
                    val bb = bermLight * 0.74f
                    val ba = rimBand * 0.76f
                    val outA = ba + alpha * (1f - ba)
                    if (outA > 0.001f) {
                        cr = (br * ba + cr * alpha * (1f - ba)) / outA
                        cg = (bg * ba + cg * alpha * (1f - ba)) / outA
                        cb = (bb * ba + cb * alpha * (1f - ba)) / outA
                        alpha = outA
                    }
                }
                if (blastRays > 0.02f) {
                    val sa = blastRays * 0.38f
                    val outA = alpha + sa * (1f - alpha)
                    if (outA > 0.001f) {
                        cr = (cr * alpha + 0.08f * sa * (1f - alpha)) / outA
                        cg = (cg * alpha + 0.07f * sa * (1f - alpha)) / outA
                        cb = (cb * alpha + 0.06f * sa * (1f - alpha)) / outA
                        alpha = outA
                    }
                }
                if (alpha > 0.01f) {
                    setPixel(buf, ox + px, oy + py, cr, cg, cb, alpha.coerceIn(0f, 0.92f))
                }
            }
        }
    }

    /**
     * 128x128 dark naval sinking oil slick with subtle thin-film petrol rainbow sheen (muted teal,
     * violet, amber-gold interference bands) organically feathered into water.
     */
    private fun paintIridescentOilSlick(buf: IntArray, ox: Int, oy: Int, size: Int) {
        for (py in 2 until size - 2) {
            val ny = (py + 0.5f) / size * 2f - 1f
            for (px in 2 until size - 2) {
                val nx = (px + 0.5f) / size * 2f - 1f
                val r = sqrt(nx * nx + ny * ny)
                if (r > 0.96f) continue
                val swirl = fbm(nx * 3.4f + 5.2f, ny * 3.4f + 2.7f, 3, 1013)
                val wr = r + (swirl - 0.5f) * 0.24f
                if (wr > 0.94f) continue
                val body = 1f - smoothstep(0.46f, 0.92f, wr)
                val ring = exp(-sq((wr - 0.58f) / 0.16f))
                // Thin-film interference rainbow sheen along swirling oil thickness bands
                val film = (swirl * 6.8f + wr * 4.5f)
                val iridR = 0.22f + 0.22f * sin(film)
                val iridG = 0.24f + 0.22f * sin(film + 2.094f)
                val iridB = 0.28f + 0.24f * sin(film + 4.188f)
                val sheen = ring * 0.72f
                val cr = lerp(0.05f, iridR, sheen)
                val cg = lerp(0.06f, iridG, sheen)
                val cb = lerp(0.08f, iridB, sheen)
                val alpha = (body * (0.48f + 0.26f * swirl)).coerceIn(0f, 0.68f)
                if (alpha > 0.01f) {
                    setPixel(buf, ox + px, oy + py, cr, cg, cb, alpha)
                }
            }
        }
    }

    /**
     * 64x128 cyan sci-fi holographic construction blueprint scanline grid + glowing bottom
     * laser-weld materialization seam.
     */
    private fun paintHoloBlueprintScan(buf: IntArray, ox: Int, oy: Int, w: Int, h: Int) {
        for (py in 2 until h - 2) {
            val v = (py + 0.5f) / h  // 0 = top hologram edge, 1 = bottom active weld seam
            val topFade = smoothstep(0.02f, 0.20f, v)
            val scanline = if ((py and 3) == 0) 0.95f else 0.34f
            // Bright horizontal glowing laser-weld frontier at the bottom edge (v ~ 0.91..0.97)
            val weldSeam = exp(-sq((v - 0.93f) / 0.032f))
            for (px in 2 until w - 2) {
                val u = (px + 0.5f) / w
                val sideEdge = smoothstep(0.02f, 0.12f, u) * (1f - smoothstep(0.88f, 0.98f, u))
                val gridLine = if (((px and 7) == 0) || ((py and 7) == 0)) 0.68f else 0.0f
                val holoBody = (0.28f * scanline + 0.32f * gridLine) * topFade * sideEdge
                val alpha = (holoBody + weldSeam * 0.96f * sideEdge).coerceIn(0f, 1f)
                if (alpha > 0.01f) {
                    val cr = lerp(0.18f, 0.88f, weldSeam)
                    val cg = lerp(0.86f, 0.99f, weldSeam)
                    val cb = 1.00f
                    setPixel(buf, ox + px, oy + py, cr, cg, cb, alpha)
                }
            }
        }
    }
}
