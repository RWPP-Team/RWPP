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
import com.corrodinggames.rts.game.map.Map as NativeMap
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.buildings.AirFactory
import com.corrodinggames.rts.game.units.buildings.Building
import com.corrodinggames.rts.game.units.buildings.ExperimentalLandFactory
import com.corrodinggames.rts.game.units.buildings.LandFactory
import com.corrodinggames.rts.game.units.buildings.SeaFactory
import com.corrodinggames.rts.game.units.custom.CustomUnit
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.render.BitmapOrTexture
import com.corrodinggames.rts.gameFramework.render.GraphicsEngine
import kotlin.math.abs
import kotlin.math.sin

/**
 * Purely client-side mechanical factory door opening/closing animations and hangar bay ambiance
 * (warm interior work-lights, periodic welding sparks while assembling, and pressurized hydraulic
 * steam puffs when doors actuate).
 *
 * Covers:
 * - [LandFactory]: twin sliding steel blast doors framed inside the concrete tunnel archway
 * - [ExperimentalLandFactory]: massive twin hydraulic blast gates sliding into the gantry stanchions
 * - [SeaFactory]: retractable shipyard drydock slipway floodgates between the piers
 * - [AirFactory]: recessed parting flight-deck hatch shutters preserving T1 (crimson-red) vs
 *   T2 (bright yellow-gold) outer X-rail corners, tier-matched deck stripes, and central lock beacon
 * - `mechFactory` / `mechFactoryT2` ([CustomUnit]): full twin sliding armored hydraulic mech-bay
 *   blast doors framed inside the archway, warm recessed interior hangar illumination, welding
 *   sparks, and pressurized hydraulic door steam
 */
internal object WorldFactoryAnimations {
    private const val MAX_TRACKED_FACTORIES = 128

    // Normalized bay openings measured directly against the vanilla/HD factory sprites.
    private const val LAND_U0 = 0.335f
    private const val LAND_U1 = 0.665f
    private const val LAND_V0 = 0.675f
    private const val LAND_V1 = 0.818f

    private const val EXP_U0 = 0.190f
    private const val EXP_U1 = 0.810f
    private const val EXP_V0 = 0.768f
    private const val EXP_V1 = 0.952f

    // Measured directly against sea_factory.png (360x396): the upper hydraulic drydock bulkhead
    // ends at V = 0.468 and the open slipway throat between the piers spans U = 0.331..0.644
    // immediately below it (right where newly-built ships spawn at getSpawnExitYOffset() = -20).
    private const val SEA_U0 = 0.326f
    private const val SEA_U1 = 0.650f
    private const val SEA_V0 = 0.460f
    private const val SEA_V1 = 0.592f

    // Inset inside the AirFactory launch pit so the 4 outer colored X-rail tips (T1 red vs T2 gold)
    // remain clearly visible even when the armored flight-deck hatch is closed!
    private const val AIR_U0 = 0.210f
    private const val AIR_U1 = 0.790f
    private const val AIR_V0 = 0.380f
    private const val AIR_V1 = 0.822f

    // Measured directly against mech_factory_top.png / mech_factory_top_t2.png (222x318 -> 74x106):
    // archway opening spans U = 0.171..0.820, straight vertical pillars V = 0.664..0.865.
    private const val MECH_GLOW_U0 = 0.168f
    private const val MECH_GLOW_U1 = 0.824f
    private const val MECH_GLOW_V0 = 0.638f
    private const val MECH_GLOW_V1 = 0.868f

    private const val MECH_DOOR_U0 = 0.168f
    private const val MECH_DOOR_U1 = 0.824f
    private const val MECH_DOOR_V0 = 0.656f
    private const val MECH_DOOR_V1 = 0.866f

    // Tier-distinct tint filters for AirFactory T1 (crimson-red) vs T2 (vivid yellow-gold) shutter accents.
    private val airT1RedGlowFilter = LightingColorFilter(0xFFFF5232.toInt(), 0)
    private val airT2GoldFilter = LightingColorFilter(0xFFFFD428.toInt(), 0)
    private val airT2GoldBrightFilter = LightingColorFilter(0xFFFFEA66.toInt(), 0)
    private val airT2ArmorFilter = LightingColorFilter(0xFFF6E8C2.toInt(), 0)
    private val mechRectScratch = RectF()

    // Open-addressed fixed state pool keyed by unit.id (zero per-frame heap allocations).
    private val slotUnitId = LongArray(MAX_TRACKED_FACTORIES) { Long.MIN_VALUE }
    private val slotOpen = FloatArray(MAX_TRACKED_FACTORIES)
    private val slotHoldTimer = FloatArray(MAX_TRACKED_FACTORIES)
    private val slotLastProgress = FloatArray(MAX_TRACKED_FACTORIES) { -1f }
    private val slotWasProducing = BooleanArray(MAX_TRACKED_FACTORIES)
    private val slotSteamOpenFired = BooleanArray(MAX_TRACKED_FACTORIES)
    private val slotSparkTimer = FloatArray(MAX_TRACKED_FACTORIES)
    private val slotLastTickTime = FloatArray(MAX_TRACKED_FACTORIES) { -10f }
    private var activeMap: NativeMap? = null

    private val doorPaint = Paint().apply {
        setAntiAlias(true)
        setFilterBitmap(true)
    }
    private val trimPaint = Paint().apply {
        setAntiAlias(true)
        setStyle(Paint.Style.FILL)
    }
    private val srcRect = Rect()
    private val dstRect = RectF()
    private var rng = 0x4F4C1D7B

    internal fun clear() {
        slotUnitId.fill(Long.MIN_VALUE)
        slotOpen.fill(0f)
        slotHoldTimer.fill(0f)
        slotLastProgress.fill(-1f)
        slotWasProducing.fill(false)
        slotSteamOpenFired.fill(false)
        slotSparkTimer.fill(0f)
        slotLastTickTime.fill(-10f)
        activeMap = null
    }

    /**
     * Called at RETURN of `Building.PENDING_d_float(F)` (the under-unit floor pass executed BEFORE
     * all `renderOrder >= 1` units and factory archway roofs!).
     *
     * Draws interior bay glow + animated sliding blast gates for [LandFactory],
     * [ExperimentalLandFactory], and [SeaFactory] cleanly:
     * `Floor (overlayImage) -> Bay Glow + Sliding Doors -> Exiting Unit (renderOrder=2) -> Archway Roof/Piers`.
     */
    fun onBuildingUnderPass(building: Building, frameDelta: Float) {
        if (building !is LandFactory && building !is ExperimentalLandFactory && building !is SeaFactory) return
        if (!shouldAnimate(building)) return
        val engine = GameEngine.getInstance() ?: return
        val graphics = engine.graphics ?: return
        val atlas = WorldCombatVfxSprites.getAtlas(graphics) ?: return
        val rect = building.getScreenRect() ?: return
        if (rect.width() < 4f || rect.height() < 4f) return

        val progress = building.constructionProgress
        val isProducing = progress in 0f..1.001f && !building.isQueueEmpty()
        val bayYOffset = when (building) {
            is ExperimentalLandFactory -> rect.height() * 0.35f
            is LandFactory -> rect.height() * 0.26f
            else -> rect.height() * 0.04f // SeaFactory bulkhead throat sits just below sprite center!
        }
        val bayHalfWidth = rect.width() * when (building) {
            is ExperimentalLandFactory -> 0.28f
            is LandFactory -> 0.15f
            else -> 0.15f
        }
        val holdSec = if (building is ExperimentalLandFactory) 2.75f else 2.25f
        val slot = stepFactoryState(
            engine = engine,
            unit = building,
            frameDelta = frameDelta,
            isProducing = isProducing,
            progress = if (isProducing) progress else -1f,
            openThreshold = 0.70f,
            bayWorldX = building.x,
            bayWorldY = building.y + bayYOffset,
            bayHalfWidth = bayHalfWidth,
            holdAfterCompleteSec = holdSec,
        )
        val open = smoothStep(slotOpen[slot])
        when (building) {
            is LandFactory -> {
                drawSlidingTwinBlastDoors(
                    graphics, atlas, rect,
                    LAND_U0, LAND_U1, LAND_V0, LAND_V1,
                    open = open,
                    isProducing = isProducing,
                    leaveEdgeStub = 0.04f,
                    bayGlowAlpha = 0.68f,
                )
            }
            is ExperimentalLandFactory -> {
                drawSlidingTwinBlastDoors(
                    graphics, atlas, rect,
                    EXP_U0, EXP_U1, EXP_V0, EXP_V1,
                    open = open,
                    isProducing = isProducing,
                    leaveEdgeStub = 0.06f,
                    bayGlowAlpha = 0.62f,
                )
            }
            else -> {
                // SeaFactory drydock floodgates tucked cleanly under the upper bulkhead throat.
                drawSlidingTwinBlastDoors(
                    graphics, atlas, rect,
                    SEA_U0, SEA_U1, SEA_V0, SEA_V1,
                    open = open,
                    isProducing = isProducing,
                    leaveEdgeStub = 0.05f,
                    bayGlowAlpha = 0.42f,
                )
            }
        }
    }

    /**
     * Called at RETURN of `Building.draw(F)` — draws recessed parting flight-deck shutters for
     * [AirFactory] (which sits at `renderOrder = 1`, already cleanly beneath flying aircraft at
     * `renderOrder = 3/4`).
     */
    fun onAfterBuildingDraw(building: Building, frameDelta: Float) {
        if (building !is AirFactory) return
        if (!shouldAnimate(building)) return
        val engine = GameEngine.getInstance() ?: return
        val graphics = engine.graphics ?: return
        val atlas = WorldCombatVfxSprites.getAtlas(graphics) ?: return
        val rect = building.getScreenRect() ?: return
        if (rect.width() < 4f || rect.height() < 4f) return

        val progress = building.constructionProgress
        val isProducing = progress in 0f..1.001f && !building.isQueueEmpty()
        val slot = stepFactoryState(
            engine = engine,
            unit = building,
            frameDelta = frameDelta,
            isProducing = isProducing,
            progress = if (isProducing) progress else -1f,
            openThreshold = 0.64f,
            bayWorldX = building.x,
            bayWorldY = building.y + rect.height() * 0.08f,
            bayHalfWidth = rect.width() * 0.30f,
            holdAfterCompleteSec = 1.95f,
        )
        val open = smoothStep(slotOpen[slot])
        val isT2 = building.techLevel >= 2
        drawSlidingTwinBlastDoors(
            graphics, atlas, rect,
            AIR_U0, AIR_U1, AIR_V0, AIR_V1,
            open = open,
            isProducing = isProducing,
            leaveEdgeStub = 0.0f,
            bayGlowAlpha = 0.36f,
            drawInteriorGlow = false,
            doorTintFilter = if (isT2) airT2ArmorFilter else null,
        )
        drawAirFactoryTierAccents(
            graphics, atlas, rect,
            open = open,
            isT2 = isT2,
            isProducing = isProducing,
            unitId = building.id,
        )
    }

    /**
     * Called at RETURN of `CustomUnit.PENDING_d_float(F)` (immediately after `mechFactoryBottom`
     * draws on the under-unit floor pass, strictly BEFORE exiting mechs at `renderOrder = 2` and
     * BEFORE `mechFactoryTop` archway roof at `renderOrder = 3`).
     */
    fun onCustomUnitUnderPass(unit: CustomUnit, frameDelta: Float) {
        if (!isMechFactory(unit)) return
        if (!shouldAnimate(unit)) return
        val engine = GameEngine.getInstance() ?: return
        val graphics = engine.graphics ?: return
        val atlas = WorldCombatVfxSprites.getAtlas(graphics) ?: return
        val rect = resolveMechFactoryScreenRect(unit, engine) ?: return
        if (rect.width() < 4f || rect.height() < 4f) return

        val progress = unit.constructionProgress
        val isProducing = progress in 0f..1.001f && !unit.isQueueEmpty()
        val slot = stepFactoryState(
            engine = engine,
            unit = unit,
            frameDelta = frameDelta,
            isProducing = isProducing,
            progress = if (isProducing) progress else -1f,
            openThreshold = 0.70f,
            bayWorldX = unit.x,
            bayWorldY = unit.y + rect.height() * 0.27f,
            bayHalfWidth = rect.width() * 0.28f,
            holdAfterCompleteSec = 2.75f,
        )
        val open = smoothStep(slotOpen[slot])
        val isT2 = unit.meta?.name.equals("mechFactoryT2", ignoreCase = true)

        // 1. Warm recessed interior hangar work-light spilling out onto the bay floor.
        val glowStrength = (if (isProducing) 0.32f else 0.06f) + open * 0.72f
        if (glowStrength > 0.04f && (open > 0.02f || isProducing)) {
            val bayL = rect.left + rect.width() * MECH_GLOW_U0
            val bayR = rect.left + rect.width() * MECH_GLOW_U1
            val bayT = rect.top + rect.height() * MECH_GLOW_V0
            val bayB = rect.top + rect.height() * MECH_GLOW_V1
            drawBayGlow(graphics, atlas, bayL, bayT, bayR, bayB, (glowStrength * 0.78f).coerceIn(0f, 0.84f))
        }

        // 2. Twin sliding armored hydraulic blast doors cleanly UNDER exiting mechs & archway roof.
        drawSlidingTwinBlastDoors(
            graphics = graphics,
            atlas = atlas,
            buildingRect = rect,
            u0 = MECH_DOOR_U0,
            u1 = MECH_DOOR_U1,
            v0 = MECH_DOOR_V0,
            v1 = MECH_DOOR_V1,
            open = open,
            isProducing = isProducing,
            leaveEdgeStub = 0.055f,
            bayGlowAlpha = 0.65f,
            drawInteriorGlow = false,
        )

        // 3. Crisp weathered industrial gold armor lintel stripe on T2 Mech Factory doors.
        if (isT2) {
            val closedFraction = (1f - open * (1f - 0.055f)).coerceIn(0f, 1f)
            if (closedFraction > 0.08f) {
                val bayL = rect.left + rect.width() * MECH_DOOR_U0
                val bayR = rect.left + rect.width() * MECH_DOOR_U1
                val bayT = rect.top + rect.height() * MECH_DOOR_V0
                val bayH = rect.height() * (MECH_DOOR_V1 - MECH_DOOR_V0)
                val leafW = (bayR - bayL) * 0.5f * closedFraction
                val trimH = (bayH * 0.13f).coerceIn(1.5f, 3.6f)
                trimPaint.setARGB(210, 214, 174, 42)
                dstRect.set(bayL + 0.5f, bayT + 0.5f, bayL + leafW - 0.5f, bayT + 0.5f + trimH)
                graphics.drawRect(dstRect, trimPaint)
                dstRect.set(bayR - leafW + 0.5f, bayT + 0.5f, bayR - 0.5f, bayT + 0.5f + trimH)
                graphics.drawRect(dstRect, trimPaint)
            }
        }
    }

    /**
     * Suppresses vanilla `mechFactory` `[arm_1]` (`mechFactoryDoor.png`) drawn inside `CustomUnit.draw`
     * at `renderOrder = 3` (which would otherwise double-draw over our under-unit sliding doors and
     * clip over exiting mechs).
     */
    fun shouldSuppressNativeMechFactoryDoor(unit: CustomUnit): Boolean =
        isMechFactory(unit) && shouldAnimate(unit)

    private fun isMechFactory(unit: CustomUnit): Boolean {
        if (!unit.isBuilding) return false
        val name = unit.meta?.name ?: return false
        return name.equals("mechFactory", ignoreCase = true) ||
            name.equals("mechFactoryT2", ignoreCase = true)
    }

    private fun resolveMechFactoryScreenRect(unit: CustomUnit, engine: GameEngine): RectF? {
        if (unit.usingTextureSize) {
            val body = unit.getBodyImage()
            if (body != null && body.width > 0 && body.height > 0) {
                val scale = unit.renderScale.coerceIn(0.25f, 4.0f)
                val hw = body.width * 0.5f * scale
                val hh = body.height * 0.5f * scale
                val cx = unit.x - engine.cameraRenderX
                val cy = unit.y - engine.cameraRenderY - unit.height
                mechRectScratch.set(cx - hw, cy - hh, cx + hw, cy + hh)
                return mechRectScratch
            }
        }
        return unit.getScreenRect()
    }

    // -------------------------------------------------------------------------
    // Animation State Machine & Twin Sliding Hydraulic Door Renderer
    // -------------------------------------------------------------------------

    private fun shouldAnimate(unit: OrderableUnit): Boolean {
        if (!WorldGraphicsEnhancements.isEnhancedWorldRenderingEnabled() ||
            !WorldGraphicsEnhancements.combatParticlesEnabled()
        ) {
            return false
        }
        if (unit.dead || unit.removed || unit.buildProgress < 1f) return false
        return true
    }

    private fun stepFactoryState(
        engine: GameEngine,
        unit: OrderableUnit,
        frameDelta: Float,
        isProducing: Boolean,
        progress: Float,
        openThreshold: Float,
        bayWorldX: Float,
        bayWorldY: Float,
        bayHalfWidth: Float,
        holdAfterCompleteSec: Float = 1.85f,
    ): Int {
        val map = engine.map
        if (activeMap !== map) {
            clear()
            activeMap = map
        }
        val slot = findOrAllocSlot(unit.id)
        val now = WorldCombatParticles.currentVisualTime()
        val paused = engine.isGamePaused(false)
        // Guard against multiple draws in the same frame (e.g. shadow/material passes).
        val dt = if (paused || now - slotLastTickTime[slot] < 0.002f) {
            0f
        } else {
            (frameDelta.coerceIn(0f, 4f) / 60f)
        }
        if (dt > 0f) {
            slotLastTickTime[slot] = now
            val prevProd = slotWasProducing[slot]
            val prevProg = slotLastProgress[slot]

            // Detect unit completion & rollout (progress wrapped from >= 0.65 down to low, or queue just emptied).
            val justCompletedUnit = prevProd && prevProg >= 0.55f && (!isProducing || progress < prevProg - 0.35f)
            if (justCompletedUnit) {
                slotHoldTimer[slot] = holdAfterCompleteSec
            } else if (slotHoldTimer[slot] > 0f) {
                slotHoldTimer[slot] = (slotHoldTimer[slot] - dt).coerceAtLeast(0f)
            }

            val shouldBeOpen = slotHoldTimer[slot] > 0f || (isProducing && progress >= openThreshold)
            val targetOpen = if (shouldBeOpen) 1f else 0f
            val curOpen = slotOpen[slot]
            val speed = if (targetOpen > curOpen) 1.95f else 1.35f
            val nextOpen = when {
                curOpen < targetOpen -> (curOpen + speed * dt).coerceAtMost(targetOpen)
                curOpen > targetOpen -> (curOpen - speed * dt).coerceAtLeast(targetOpen)
                else -> curOpen
            }

            // Emit subtle hydraulic steam puffs when blast doors begin sliding open or latch shut.
            if (!slotSteamOpenFired[slot] && curOpen < 0.15f && nextOpen >= 0.15f) {
                slotSteamOpenFired[slot] = true
                WorldCombatParticles.emitFactorySteamPuff(bayWorldX - bayHalfWidth * 0.72f, bayWorldY, unit.height, -14f, 6f)
                WorldCombatParticles.emitFactorySteamPuff(bayWorldX + bayHalfWidth * 0.72f, bayWorldY, unit.height, 14f, 6f)
            } else if (slotSteamOpenFired[slot] && nextOpen <= 0.06f) {
                slotSteamOpenFired[slot] = false
                WorldCombatParticles.emitFactorySteamPuff(bayWorldX, bayWorldY, unit.height, 0f, 9f)
            }

            // Periodic fine welding sparks inside the bay while assembling a unit.
            if (isProducing) {
                slotSparkTimer[slot] -= dt
                if (slotSparkTimer[slot] <= 0f) {
                    slotSparkTimer[slot] = 0.24f + nextRand() * 0.42f
                    val sparkX = bayWorldX + (nextRand() * 2f - 1f) * bayHalfWidth * 0.55f
                    WorldCombatParticles.emitFactoryWeldingSpark(sparkX, bayWorldY - 1.5f, unit.height)
                }
            }

            slotOpen[slot] = nextOpen
            slotWasProducing[slot] = isProducing
            slotLastProgress[slot] = progress
        }
        return slot
    }

    private fun drawSlidingTwinBlastDoors(
        graphics: GraphicsEngine,
        atlas: BitmapOrTexture,
        buildingRect: RectF,
        u0: Float,
        u1: Float,
        v0: Float,
        v1: Float,
        open: Float,
        isProducing: Boolean,
        leaveEdgeStub: Float,
        bayGlowAlpha: Float,
        drawInteriorGlow: Boolean = true,
        doorTintFilter: LightingColorFilter? = null,
    ) {
        val bayL = buildingRect.left + buildingRect.width() * u0
        val bayR = buildingRect.left + buildingRect.width() * u1
        val bayT = buildingRect.top + buildingRect.height() * v0
        val bayB = buildingRect.top + buildingRect.height() * v1
        val bayW = bayR - bayL
        val bayH = bayB - bayT
        if (bayW < 2f || bayH < 2f) return

        // 1. Warm recessed interior hangar light spilling out as the doors slide apart (or softly glowing while building).
        if (drawInteriorGlow) {
            val glowA = ((if (isProducing) 0.30f else 0.05f) + open * 0.70f) * bayGlowAlpha
            if (glowA > 0.04f && (open > 0.02f || isProducing)) {
                drawBayGlow(graphics, atlas, bayL, bayT, bayR, bayB, glowA.coerceIn(0f, 0.85f))
            }
        }

        // 2. Twin sliding steel hydraulic door leaves clipped strictly inside [bayL, bayR]
        //    so each leaf physically retracts into the left & right factory pockets!
        val closedFraction = (1f - open * (1f - leaveEdgeStub)).coerceIn(0f, 1f)
        if (closedFraction <= 0.015f) return

        val halfBayW = bayW * 0.5f
        val leafW = halfBayW * closedFraction
        val doorSrc = WorldCombatVfxSprites.FACTORY_DOOR_PANEL
        val srcMidX = (doorSrc.left + doorSrc.right) / 2
        val halfSrcW = (doorSrc.right - srcMidX)
        val visibleSrcW = (halfSrcW * closedFraction).toInt().coerceAtLeast(1)

        doorPaint.setColorFilter(doorTintFilter)
        doorPaint.setARGB(255, 255, 255, 255)

        // Left door leaf: anchored at left wall [bayL .. bayL + leafW], slides left into wall pocket.
        srcRect.set(srcMidX - visibleSrcW, doorSrc.top, srcMidX, doorSrc.bottom)
        dstRect.set(bayL, bayT, bayL + leafW, bayB)
        graphics.drawImage(atlas, srcRect, dstRect, doorPaint)

        // Right door leaf: anchored at right wall [bayR - leafW .. bayR], slides right into wall pocket.
        srcRect.set(srcMidX, doorSrc.top, srcMidX + visibleSrcW, doorSrc.bottom)
        dstRect.set(bayR - leafW, bayT, bayR, bayB)
        graphics.drawImage(atlas, srcRect, dstRect, doorPaint)
        if (doorTintFilter != null) {
            doorPaint.setColorFilter(null)
        }

        // 3. Subtle warm amber work-light seeping through the narrow vertical seam while assembling behind closed doors!
        if (isProducing && open < 0.14f) {
            val seamX = bayL + halfBayW
            val seamW = (bayW * 0.07f).coerceIn(1.2f, 3.6f)
            val pulse = 0.55f + 0.45f * sin(WorldCombatParticles.currentVisualTime() * 7.5f)
            val seamAlpha = ((0.32f + pulse * 0.24f) * (1f - open / 0.14f) * 255f).toInt().coerceIn(0, 175)
            if (seamAlpha > 6) {
                doorPaint.setARGB(seamAlpha, 255, 255, 255)
                dstRect.set(seamX - seamW, bayT, seamX + seamW, bayB)
                graphics.drawImage(atlas, WorldCombatVfxSprites.FACTORY_BAY_GLOW, dstRect, doorPaint)
            }
        }
    }

    /**
     * Renders unmistakable T1 (crimson-red) vs T2 (bright yellow-gold) tier markings directly onto
     * the sliding AirFactory flight-deck shutters + pulsing central hatch lock beacon so T1 and T2
     * Air Factories remain 100% distinguishable at any zoom level even while idle/closed.
     */
    private fun drawAirFactoryTierAccents(
        graphics: GraphicsEngine,
        atlas: BitmapOrTexture,
        buildingRect: RectF,
        open: Float,
        isT2: Boolean,
        isProducing: Boolean,
        unitId: Long,
    ) {
        val closedFraction = (1f - open).coerceIn(0f, 1f)
        if (closedFraction <= 0.06f) return

        val bayL = buildingRect.left + buildingRect.width() * AIR_U0
        val bayR = buildingRect.left + buildingRect.width() * AIR_U1
        val bayT = buildingRect.top + buildingRect.height() * AIR_V0
        val bayB = buildingRect.top + buildingRect.height() * AIR_V1
        val bayW = bayR - bayL
        val bayH = bayB - bayT
        if (bayW < 2f || bayH < 2f) return

        val leafW = bayW * 0.5f * closedFraction
        val midX = (bayL + bayR) * 0.5f
        val midY = (bayT + bayB) * 0.5f
        val t = WorldCombatParticles.currentVisualTime()
        val phase = (unitId and 255L).toFloat() * 0.37f
        val livePulse = if (isProducing) (0.76f + 0.24f * sin(t * 8.0f + phase)) else (0.72f + 0.28f * sin(t * 2.8f + phase))

        if (isT2) {
            // T2 AirFactory: crisp painted twin bright yellow-gold deck stripes (top & bottom) + golden seam rails!
            val barH = (bayH * 0.125f).coerceIn(1.8f, 4.4f)
            val padY = bayH * 0.10f
            val stripeAlpha = (224f * closedFraction).toInt().coerceIn(0, 228)
            trimPaint.setARGB(stripeAlpha, 242, 204, 42)
            // Top golden deck bars (left & right leaves)
            dstRect.set(bayL + 1.0f, bayT + padY, bayL + leafW - 0.8f, bayT + padY + barH)
            graphics.drawRect(dstRect, trimPaint)
            dstRect.set(bayR - leafW + 0.8f, bayT + padY, bayR - 1.0f, bayT + padY + barH)
            graphics.drawRect(dstRect, trimPaint)
            // Bottom golden deck bars (left & right leaves)
            dstRect.set(bayL + 1.0f, bayB - padY - barH, bayL + leafW - 0.8f, bayB - padY)
            graphics.drawRect(dstRect, trimPaint)
            dstRect.set(bayR - leafW + 0.8f, bayB - padY - barH, bayR - 1.0f, bayB - padY)
            graphics.drawRect(dstRect, trimPaint)

            // Twin bright golden vertical seam rails framing the T2 central launch lock
            if (closedFraction > 0.25f) {
                val railW = (bayW * 0.055f).coerceIn(1.1f, 2.5f)
                trimPaint.setARGB((210f * closedFraction).toInt().coerceIn(0, 215), 252, 224, 78)
                dstRect.set(bayL + leafW - railW - 0.4f, bayT + padY, bayL + leafW - 0.4f, bayB - padY)
                graphics.drawRect(dstRect, trimPaint)
                dstRect.set(bayR - leafW + 0.4f, bayT + padY, bayR - leafW + railW + 0.4f, bayB - padY)
                graphics.drawRect(dstRect, trimPaint)
            }
        } else {
            // T1 AirFactory: crisp painted single crimson-red deck indicator bar across the center of each shutter leaf!
            val barH = (bayH * 0.115f).coerceIn(1.6f, 3.8f)
            val stripeAlpha = (212f * closedFraction).toInt().coerceIn(0, 218)
            trimPaint.setARGB(stripeAlpha, 210, 56, 40)
            dstRect.set(bayL + 1.2f, midY - barH * 0.5f, bayL + leafW - 1.0f, midY + barH * 0.5f)
            graphics.drawRect(dstRect, trimPaint)
            dstRect.set(bayR - leafW + 1.0f, midY - barH * 0.5f, bayR - 1.2f, midY + barH * 0.5f)
            graphics.drawRect(dstRect, trimPaint)
        }

        // Central launch-deck hatch lock beacon (T1: glowing crimson-red; T2: radiant bright gold-yellow) while closed!
        if (open < 0.30f) {
            val lockVis = (1f - open / 0.30f).coerceIn(0f, 1f)
            val beaconR = (minOf(bayW, bayH) * (if (isT2) 0.30f else 0.25f)).coerceIn(3.5f, 13f)
            doorPaint.setColorFilter(if (isT2) airT2GoldFilter else airT1RedGlowFilter)
            doorPaint.setARGB((lockVis * livePulse * (if (isT2) 235f else 210f)).toInt().coerceIn(0, 240), 255, 255, 255)
            dstRect.set(midX - beaconR, midY - beaconR, midX + beaconR, midY + beaconR)
            graphics.drawImage(atlas, WorldCombatVfxSprites.SOFT_GLOW, dstRect, doorPaint)

            val coreR = beaconR * (if (isT2) 0.62f else 0.52f)
            doorPaint.setColorFilter(if (isT2) airT2GoldBrightFilter else airT1RedGlowFilter)
            doorPaint.setARGB((lockVis * (190f + 55f * livePulse)).toInt().coerceIn(0, 245), 255, 255, 255)
            dstRect.set(midX - coreR, midY - coreR, midX + coreR, midY + coreR)
            graphics.drawImage(atlas, WorldCombatVfxSprites.OPTICAL_FLARE, dstRect, doorPaint)
        }

        doorPaint.setColorFilter(null)
    }

    private fun drawBayGlow(
        graphics: GraphicsEngine,
        atlas: BitmapOrTexture,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        alpha: Float,
    ) {
        val alphaByte = (alpha.coerceIn(0f, 1f) * 255f).toInt()
        if (alphaByte < 4) return
        doorPaint.setColorFilter(null)
        doorPaint.setARGB(alphaByte, 255, 255, 255)
        dstRect.set(left, top, right, bottom)
        graphics.drawImage(atlas, WorldCombatVfxSprites.FACTORY_BAY_GLOW, dstRect, doorPaint)
    }

    private fun findOrAllocSlot(unitId: Long): Int {
        val start = (abs((unitId xor (unitId ushr 16)).toInt()) and (MAX_TRACKED_FACTORIES - 1))
        var oldestSlot = start
        var oldestTime = Float.MAX_VALUE
        for (probe in 0 until 8) {
            val idx = (start + probe) and (MAX_TRACKED_FACTORIES - 1)
            val id = slotUnitId[idx]
            if (id == unitId) return idx
            if (id == Long.MIN_VALUE) {
                resetSlot(idx, unitId)
                return idx
            }
            if (slotLastTickTime[idx] < oldestTime) {
                oldestTime = slotLastTickTime[idx]
                oldestSlot = idx
            }
        }
        resetSlot(oldestSlot, unitId)
        return oldestSlot
    }

    private fun resetSlot(idx: Int, unitId: Long) {
        slotUnitId[idx] = unitId
        slotOpen[idx] = 0f
        slotHoldTimer[idx] = 0f
        slotLastProgress[idx] = -1f
        slotWasProducing[idx] = false
        slotSteamOpenFired[idx] = false
        slotSparkTimer[idx] = 0.25f
        slotLastTickTime[idx] = -10f
    }

    private fun smoothStep(t: Float): Float {
        val c = t.coerceIn(0f, 1f)
        return c * c * (3f - 2f * c)
    }

    private fun nextRand(): Float {
        var x = rng
        x = x xor (x shl 13)
        x = x xor (x ushr 17)
        x = x xor (x shl 5)
        rng = x
        return (x ushr 8).toFloat() / 16777216f
    }
}
