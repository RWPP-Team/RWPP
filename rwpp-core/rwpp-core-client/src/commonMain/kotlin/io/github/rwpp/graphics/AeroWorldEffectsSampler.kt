/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphics

import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.WaypointType
import com.corrodinggames.rts.game.units.actions.ActionType
import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwpp.api.game.impl.ReverseMoveProtocol
import io.github.rwpp.config.Settings
import io.github.rwpp.game.camera.connectedMapPeriods
import io.github.rwpp.game.hotkeys.ReverseMoveAction
import io.github.rwpp.game.hotkeys.ReverseMoveController
import io.github.rwpp.game.hud.*
import io.github.rwpp.game.units.comp.EntityRangeUnitComp
import kotlin.math.min
import com.corrodinggames.rts.game.units.Unit as GameUnit

/** Read-only view over a frame-owned unit snapshot; it avoids allocating a second visual list. */
private class SelectedVisualSnapshot(
    private val units: List<Pair<GameUnit, SelectedVisual>>
) : AbstractList<SelectedVisual>() {
    override val size: Int get() = units.size
    override fun get(index: Int): SelectedVisual = units[index].second
}

/**
 * Samples native game state on the caller's game-update thread. All collections handed to
 * [AeroWorldPresentation] are immutable snapshots; scratch storage stays private to this sampler.
 */
internal class AeroWorldEffectsSampler(
    private val rangeSettings: EntityRangeUnitComp,
    private val presentation: AeroWorldPresentation,
) {
    private val footprintScratch = RectF()
    // The HUD samples thousands of healthy units too, so that the first hit animates.
    // Reuse their trail records instead of boxing IDs and rebuilding a live-ID set every scan.
    private class Trail(var value: Float, var scan: Long)
    private val trails = java.util.IdentityHashMap<GameUnit, Trail>()
    private var trailScan = 0L
    private val noTransport = -1 to -1
    private var lastTrailSampleAt = 0L
    private val productionSampler = AeroProductionSampler()
    private val refresh = WorldVisualRefreshSchedule()
    private val visibleUnits = ArrayList<GameUnit>()
    private val trackedVisuals = ArrayList<Pair<GameUnit, SelectedVisual>>()
    private val animatedVisuals = ImmutableFrameListCache<Pair<GameUnit, SelectedVisual>>()
    private val lastAnimatedByUnit = java.util.IdentityHashMap<GameUnit, Pair<GameUnit, SelectedVisual>>()
    private var selectedViewSource: List<Pair<GameUnit, SelectedVisual>>? = null
    private var selectedViewValue: List<SelectedVisual>? = null
    private val trackedRanges = AeroRangeTracker<GameUnit>()
    // Grouping allocates one key per order. Reuse the previous grouped result when
    // a refresh rebuilt an equal order list, which is common while units are idle.
    private var groupedOrdersInput: List<AeroOrder>? = null
    private var groupedOrdersMerged = false
    private var groupedOrdersValue: List<AeroOrder> = emptyList()
    private var sampledSelection: List<GameUnit> = emptyList()
    private var sampledWorld: NativeWorldFrame? = null
    private var sampledGameTime = 0
    private var sampledReverseTargeting = false

    private fun resetWorldState() {
        clearDamageTrails()
        productionSampler.clear()
        visibleUnits.clear()
        trackedVisuals.clear()
        animatedVisuals.publishStable(emptyList())
        lastAnimatedByUnit.clear()
        selectedViewSource = null
        selectedViewValue = null
        trackedRanges.clear()
        groupedOrdersInput = null
        groupedOrdersValue = emptyList()
        sampledSelection = emptyList()
        refresh.reset()
        sampledWorld = null
        sampledGameTime = 0
        sampledReverseTargeting = false
        AeroDamageSignals.clear()
        presentation.clear()
    }

    private fun clearDamageTrails() {
        trails.clear()
        lastTrailSampleAt = 0L
    }

    private fun selectedViewFor(units: List<Pair<GameUnit, SelectedVisual>>): List<SelectedVisual> {
        if (selectedViewSource !== units) {
            selectedViewSource = units
            selectedViewValue = SelectedVisualSnapshot(units)
        }
        return selectedViewValue ?: emptyList()
    }

    /**
     * Native Unit.drawOverlay draws the transport slot grid whenever both display
     * accessors are non-negative. Aero cancels drawOverlay entirely, so the same
     * values have to be sampled here and carried into the replacement bars.
     */
    private fun transportSlots(unit: GameUnit, eligible: Boolean): Pair<Int, Int> {
        if (!eligible || unit.dead || unit.transportedBy != null) return noTransport
        return try {
            val used = unit.usedTransportSlotsForDisplay
            val capacity = unit.transportSlotsForDisplay
            if (used >= 0 && capacity > 0) {
                val bounded = capacity.coerceAtMost(MAX_TRANSPORT_SLOTS)
                used.coerceIn(0, bounded) to bounded
            } else noTransport
        } catch (_: Throwable) {
            noTransport
        }
    }

    fun sampleFrame(
        currentSnapshot: WorldVisuals,
        settings: Settings,
        selectedUnits: List<GameUnit>,
        accent: Color,
        productionPausedLabel: String,
        productionWaitingLabel: String,
        hoverAllowed: Boolean,
        showAllReplayOrders: Boolean,
    ): WorldVisuals {
        val engine = GameEngine.getInstance()
        if (engine == null) {
            resetWorldState()
            return WorldVisuals()
        }
        return synchronized(engine.gameUpdateLock) {
            val world = nativeWorldFrame(engine)
            if (world == null) {
                resetWorldState()
                return@synchronized WorldVisuals()
            }
            if (sampledWorld?.sameWorld(world) != true || engine.gameTimeMillis < sampledGameTime) {
                resetWorldState()
                sampledWorld = world
            }
            sampledGameTime = engine.gameTimeMillis
            sampleActiveFrame(
                world, currentSnapshot, settings, selectedUnits, accent, productionPausedLabel,
                productionWaitingLabel, hoverAllowed, showAllReplayOrders
            )
        }
    }

    private fun sampleActiveFrame(
        world: NativeWorldFrame,
        currentSnapshot: WorldVisuals,
        settings: Settings,
        selectedUnits: List<GameUnit>,
        accent: Color,
        productionPausedLabel: String,
        productionWaitingLabel: String,
        hoverAllowed: Boolean,
        showAllReplayOrders: Boolean,
    ): WorldVisuals {
        val engine = world.engine
        val viewer = world.viewer
        val mapPeriods = connectedMapPeriods(engine)
        AeroDamageSignals.enabled = settings.aeroDamageNumbers
        if (!settings.aeroDamageNumbers) AeroDamageSignals.clear()
        if (settings.aeroProductionLabels) productionSampler.beginFrame() else productionSampler.clear()
        val explicitRanges = rangeSettings.hasExplicitRanges()
        val rangesEnabled =
            explicitRanges || settings.showBuildingAttackRange || settings.showAttackRangeUnit != "Never"
        val replay = engine.replayEngine.isPlayingReplay
        val observing = isAeroLiveObserver(engine)
        val replaying = replay || observing
        val showAllOrders = replaying && showAllReplayOrders
        val showUnitGroups = settings.exclusiveUnitGroups && settings.aeroWorldUnitGroups && !replaying
        val now = System.nanoTime()
        val aeroBars = settings.aeroSelection
        val selectionStyle = if (aeroBars || settings.aeroUnitGlowHighlight) {
            AeroSelectionStyle(accent, settings.aeroUnitGlowHighlight, observing, replay)
        } else null
        val animateDamage = aeroBars && settings.aeroDamageAnimation
        if (!animateDamage && lastTrailSampleAt != 0L) clearDamageTrails()
        val ui = engine.interfaceEngine
        val reverseTargeting = ui.activeSpecialAction === ReverseMoveAction
        if (!aeroBars && !settings.showCollisionBoxes && !settings.showUnitTargetLine && !settings.aeroHoverEffects && !settings.aeroUnitGlowHighlight &&
            !settings.aeroOrderEffects && !rangesEnabled && !settings.aeroDamageNumbers &&
            !settings.aeroRallyPointEffects && !settings.advancedRallyPoints && !settings.aeroProductionLabels &&
            !showAllOrders && !reverseTargeting
        ) {
            sampledReverseTargeting = false
            trackedVisuals.clear()
            trackedRanges.clear()
            animatedVisuals.publishStable(emptyList())
            lastAnimatedByUnit.clear()
            selectedViewFor(emptyList())
            val groupSnapshot = if (!showUnitGroups) {
                if (currentSnapshot.hasDrawableEffects) WorldVisuals() else currentSnapshot
            } else WorldVisuals(
                trackUnitGroups = true, camera = Offset(engine.cameraRenderX, engine.cameraRenderY),
                zoom = engine.zoomScale, width = engine.screenWidth, height = engine.screenHeight,
                mapPeriods = mapPeriods,
            )
            presentation.publishFrameSnapshot(groupSnapshot, emptyList(), emptyList())
            return groupSnapshot
        }

        val selectedUnitCount = ui.getSelectedUnitCount()
        val startingTrail = animateDamage && lastTrailSampleAt == 0L
        val trailElapsed = if (animateDamage && !startingTrail) (now - lastTrailSampleAt) / 1_000_000_000f else 0f
        if (animateDamage) lastTrailSampleAt = now
        fun sampleTrail(unit: GameUnit, hp: Float): Float {
            if (!animateDamage) return hp
            val trail = trails[unit]
            if (trail == null) {
                trails[unit] = Trail(hp, trailScan)
                return hp
            }
            trail.scan = trailScan
            trail.value = damageTrail(trail.value, hp, trailElapsed)
            return trail.value
        }
        val selectionChanged = sampledSelection !== selectedUnits
        val reverseTargetingChanged = sampledReverseTargeting != reverseTargeting
        if (!refresh.due(now, force = selectionChanged || startingTrail || reverseTargeting || reverseTargetingChanged)) {
            // Follow native unit positions each display frame; do not rescan the world or
            // resample range eligibility/radii just to advance the passive overlay animation.
            val animatedTracking = animatedVisuals.update(trackedVisuals) { entry ->
                val unit = entry.first
                val visual = lastAnimatedByUnit[unit]?.second ?: entry.second
                if (unit.dead || unit.transportedBy != null || !nativeUnitVisibleInFrame(world, unit)) {
                    return@update null
                }
                val hp = unitHealthRatio(unit.hp, unit.maxHp)
                val trail = sampleTrail(unit, hp)
                val center = Offset(unit.x, unit.y - unit.height)
                val shield = unitHealthRatio(unit.shield, unit.maxShield)
                val shieldVisible = aeroShieldVisible(aeroBars, unit.shield, unit.maxShield)
                val secondary = if (aeroBars) aeroNonShieldSecondary(unit) else -1f
                val recharging = secondary >= 0f && unit.isRechargingEnergy
                val radius = unit.radius
                val scaledDown = unit.drawnScaledDown
                val (transportUsed, transportCapacity) = transportSlots(
                    unit, aeroBars && visual.transportCapacity > 0
                )
                val next = if (visual.center == center && visual.hp == hp && visual.trail == trail &&
                    visual.shield == shield && visual.shieldVisible == shieldVisible && visual.barRadius == radius &&
                    visual.barScaledDown == scaledDown && visual.transportUsed == transportUsed &&
                    visual.transportCapacity == transportCapacity && visual.secondary == secondary &&
                    visual.secondaryRecharging == recharging
                ) {
                    lastAnimatedByUnit[unit] ?: (unit to visual)
                } else {
                    unit to visual.copy(
                        center = center, hp = hp, trail = trail, shield = shield, shieldVisible = shieldVisible,
                        barRadius = radius, barScaledDown = scaledDown,
                        transportUsed = transportUsed, transportCapacity = transportCapacity,
                        secondary = secondary, secondaryRecharging = recharging
                    )
                }
                lastAnimatedByUnit[unit] = next
                next
            }
            val selectedView = selectedViewFor(animatedTracking)
            val nextRanges = trackedRanges.frame { unit ->
                if (unit.dead || unit.transportedBy != null || !nativeUnitVisibleInFrame(
                        world,
                        unit
                    )
                ) null
                else Offset(unit.x, unit.y)
            }
            val nextDamage = AeroDamageSignals.frame(engine.gameTimeMillis.toLong())
            val nextCamera = Offset(engine.cameraRenderX, engine.cameraRenderY)
            val nextZoom = engine.zoomScale
            val nextWidth = engine.screenWidth.coerceAtLeast(1f)
            val nextHeight = engine.screenHeight.coerceAtLeast(1f)
            val nextPhase = if (currentSnapshot.orders.isNotEmpty()) {
                (now % 2_000_000_000L) / 2_000_000_000f
            } else 0f
            val nextSnapshot = if (
                selectedView === currentSnapshot.selected &&
                selectionStyle == currentSnapshot.selectionStyle &&
                showUnitGroups == currentSnapshot.trackUnitGroups &&
                mapPeriods == currentSnapshot.mapPeriods &&
                nextRanges == currentSnapshot.ranges &&
                nextDamage == currentSnapshot.damageNumbers &&
                nextCamera == currentSnapshot.camera &&
                nextZoom == currentSnapshot.zoom &&
                nextWidth == currentSnapshot.width &&
                nextHeight == currentSnapshot.height &&
                nextPhase == currentSnapshot.phase
            ) {
                currentSnapshot
            } else {
                currentSnapshot.copy(
                    selected = selectedView,
                    selectionStyle = selectionStyle,
                    trackUnitGroups = showUnitGroups,
                    mapPeriods = mapPeriods,
                    ranges = nextRanges,
                    damageNumbers = nextDamage,
                    camera = nextCamera,
                    zoom = nextZoom,
                    width = nextWidth,
                    height = nextHeight,
                    phase = nextPhase,
                )
            }
            presentation.publishFrameSnapshot(nextSnapshot, animatedTracking, trackedRanges.snapshot())
            return nextSnapshot
        }

        sampledSelection = selectedUnits
        sampledReverseTargeting = reverseTargeting
        trackedVisuals.clear()
        trackedRanges.clear()
        visibleUnits.clear()
        val left = engine.cameraRenderX
        val top = engine.cameraRenderY
        val right = left + engine.screenWidth / engine.zoomScale
        val bottom = top + engine.screenHeight / engine.zoomScale
        val units = GameUnit.unitList
        val items = units.items()
        for (i in 0 until units.size) {
            val unit = items[i] ?: continue
            if (!unit.dead && unit.transportedBy == null && nativeUnitVisibleInFrame(world, unit)) {
                visibleUnits.add(unit)
            }
        }
        val allVisible = visibleUnits
        val mouse = Offset(
            ui.pointerX / engine.zoomScale + engine.cameraRenderX,
            ui.pointerY / engine.zoomScale + engine.cameraRenderY
        )
        var hovered: GameUnit? = null
        if (settings.aeroHoverEffects && hoverAllowed) {
            var nearest = Float.POSITIVE_INFINITY
            for (unit in allVisible) {
                val distance = (mapPeriods.imageNear(Offset(unit.x, unit.y - unit.height), mouse) - mouse).getDistanceSquared()
                val radius = unit.radius + 4f / engine.zoomScale
                if (distance <= radius * radius && distance < nearest) {
                    hovered = unit
                    nearest = distance
                }
            }
        }
        val orders = ArrayList<AeroOrder>()
        val circles = ArrayList<AeroRangeCircle>()
        val production = ArrayList<AeroProductionVisual>()
        // The world lock is held for the frame. Checking pause can walk the
        // entire pending path list, so share one result across visible buildings.
        var productionPaused: Boolean? = null
        val collisionBounds = if (settings.showCollisionBoxes) ArrayList<AeroCollisionVisual>() else null
        val targetLines = if (settings.showUnitTargetLine) ArrayList<Pair<Offset, Offset>>() else null
        val viewCenter = Offset((left + right) * .5f, (top + bottom) * .5f)
        trailScan++
        var liveTrails = 0
        allVisible.forEach { unit ->
            val coords = mapPeriods.imageNear(Offset(unit.x, unit.y), viewCenter)
            val inView = coords.x + unit.radius >= left && coords.y + unit.radius >= top &&
                    coords.x - unit.radius <= right && coords.y - unit.radius <= bottom
            if (inView && collisionBounds != null && unit.collisionEnabled) {
                val footprint = if (unit.isBuilding) {
                    unit.getMinimapRect(world.map, footprintScratch)
                    Rect(footprintScratch.left, footprintScratch.top, footprintScratch.right, footprintScratch.bottom)
                } else null
                collisionBounds += AeroCollisionVisual(Offset(unit.x, unit.y), unit.radius, footprint)
            }
            if (inView && targetLines != null && unit is OrderableUnit && unit.maxAttackRange > 70f &&
                (!engine.networkEngine.networked || unit.team.isSameTeam(viewer))
            ) {
                val target = unit.attackTarget
                if (target != null && !target.dead && nativeUnitVisibleInFrame(world, target)) {
                    targetLines += Offset(unit.x, unit.y) to Offset(target.x, target.y)
                }
            }
            if (inView && (aeroBars || unit === hovered)) {
                val hp = unitHealthRatio(unit.hp, unit.maxHp)
                val trail = if (animateDamage && inView) {
                    // A healthy unselected unit may get a visible bar only after taking damage.
                    liveTrails++
                    sampleTrail(unit, hp)
                } else hp
                val construction = unit.constructionProgress
                val secondary = if (inView && aeroBars) aeroNonShieldSecondary(unit) else -1f
                val isHovered = unit === hovered
                val health = aeroHealthVisible(unit.selected, isHovered, engine.settings.showHp, hp, selectedUnitCount) &&
                        nativeUnitHealthBarAllowed(unit)
                val glowHighlight = settings.aeroUnitGlowHighlight && isHovered
                val shieldVisible =
                    aeroShieldVisible(aeroBars, unit.shield, unit.maxShield)
                val (transportUsed, transportCapacity) = transportSlots(
                    unit, aeroBars && inView &&
                            (unit.selected || isHovered || engine.settings.showHp)
                )
                if (inView && (aeroBars &&
                            (health || shieldVisible || construction >= 0f || secondary >= 0f ||
                                    transportCapacity > 0) || isHovered || glowHighlight)
                ) {
                    val enemy = unit.team.isEnemy(viewer)
                    val selectionColor = aeroSelectionHighlightColor(
                        unit.team === engine.playerTeam, enemy, observing, replay, accent
                    )
                    val visual = SelectedVisual(
                        Offset(unit.x, unit.y - unit.height),
                        unit.selectionRadius.coerceAtLeast(8f),
                        hp,
                        unitHealthRatio(unit.shield, unit.maxShield),
                        if (enemy) AeroEnemyHighlight else accent,
                        selected = false,
                        hovered = isHovered,
                        healthVisible = aeroBars && health,
                        construction = if (aeroBars) construction else -1f,
                        secondary = if (aeroBars) secondary else -1f,
                        secondaryRecharging = secondary >= 0f && unit.isRechargingEnergy,
                        shieldVisible = shieldVisible,
                        glowHighlight = glowHighlight,
                        selectionColor = selectionColor,
                        barRadius = unit.radius,
                        barScaledDown = unit.drawnScaledDown,
                        barMini = unit.getAttachmentSlot()?.showMiniHp == true,
                        transportUsed = transportUsed,
                        transportCapacity = transportCapacity,
                        trail = trail,
                    )
                    val last = lastAnimatedByUnit[unit]
                    trackedVisuals += if (last?.second == visual) last else unit to visual
                }
            }
            if (settings.aeroProductionLabels && inView && unit.isBuilding &&
                (unit.team === viewer || settings.aeroAlliedProductionLabels && unit.team.isSameTeam(
                    viewer
                ))
            ) {
                val paused = productionPaused ?: engine.isGamePaused(false).also { productionPaused = it }
                productionSampler.sample(unit, engine.gameTimeMillis.toLong(), paused)
                    ?.let(production::add)
            }
            if (unit is OrderableUnit) {
                val forcedRange = explicitRanges && rangeSettings.isAttackRangeShown(unit)
                if (rangesEnabled && (forcedRange || !settings.aeroEnemyRangesOnly || unit.team.isEnemy(
                        viewer
                    )) &&
                    aeroAttackRangeAllowed(
                        unit.maxAttackRange, unit.movementType, unit.isBuilding,
                        settings.showAttackRangeUnit, settings.showBuildingAttackRange, forcedRange
                    )
                ) {
                    val radius = unit.maxAttackRange
                    if (unit.x + radius >= left && unit.x - radius <= right &&
                        unit.y + radius >= top && unit.y - radius <= bottom
                    ) {
                        val ownership = aeroRangeOwnership(
                            unit.team.teamId, unit.team.allyTeam, Color(unit.team.color), settings.aeroRangeUseTeamColors
                        )
                        val circle = AeroRangeCircle(Offset(unit.x, unit.y), radius, ownership.group, ownership.color)
                        if (circle.hasUsableBounds()) {
                            circles += circle
                            trackedRanges.add(unit, circle)
                        }
                    }
                }
                val hasOrders = (settings.aeroOrderEffects || showAllOrders) && unit.waypointCount > 0
                val checkRally = showAllOrders || unit.selected &&
                        (settings.aeroRallyPointEffects || settings.advancedRallyPoints)
                if (hasOrders || checkRally) {
                    val sameReplayTeam = unit.team === viewer
                    val sharedReplayControl =
                        unit.team != null && viewer != null && unit.team.canControlTeam(
                            viewer
                        )
                    val mayShowOrders = aeroReplayOrderAccess(
                        replaying, showAllOrders, sameReplayTeam,
                        sharedReplayControl, ui.canPlayerControlUnit(unit)
                    )
                    val route = if (mayShowOrders && settings.advancedRallyPoints) AdvancedRally.displayedRoute(unit) else null
                    if (route != null) {
                        var from = Offset(unit.x, unit.y)
                        for ((index, point) in route.withIndex()) {
                            orders += AeroOrder(from, point, false, kind = AeroOrderKind.RALLY, step = index, team = unit.team.teamId)
                            from = point
                        }
                    } else if (((settings.aeroRallyPointEffects && unit.selected) || showAllOrders) && mayShowOrders) {
                        NativeFactoryOverlays.rallyPoint(unit)?.let { point ->
                            val needsFogGate = showAllOrders && !sameReplayTeam && !sharedReplayControl
                            val map = engine.map
                            val destinationVisible = aeroReplayWaypointDestinationVisible(
                                map?.fogOfWarEnabled ?: false, viewer.fogGrid,
                                map?.tileWidth ?: 0, map?.tileHeight ?: 0,
                                map?.mapWidthInTiles ?: 0, map?.mapHeightInTiles ?: 0,
                                point.x, point.y, targetUnitVisible = true, requireCurrentVision = needsFogGate
                            )
                            if (destinationVisible) {
                                orders += AeroOrder(
                                    Offset(unit.x, unit.y), point, false,
                                    kind = AeroOrderKind.RALLY, team = unit.team.teamId
                                )
                            }
                        }
                    }
                    if (hasOrders && mayShowOrders) {
                        var from = Offset(unit.x, unit.y)
                        val count = if (showAllOrders || settings.aeroWaypointEffects) unit.waypointCount
                        else min(1, unit.waypointCount)
                        var firstPatrol = Offset.Unspecified
                        var lastPatrol = Offset.Unspecified
                        var patrolCount = 0
                        for (index in 0 until count) {
                            val waypoint = unit.getWaypoint(index) ?: continue
                            val target = waypoint.targetUnit
                            val targetVisible =
                                target == null || (!target.dead && nativeUnitVisibleInFrame(
                                    world,
                                    target
                                ))
                            val needsFogGate = showAllOrders && !sameReplayTeam && !sharedReplayControl
                            val map = engine.map
                            val destinationVisible = aeroReplayWaypointDestinationVisible(
                                map?.fogOfWarEnabled ?: false, viewer.fogGrid,
                                map?.tileWidth ?: 0, map?.tileHeight ?: 0,
                                map?.mapWidthInTiles ?: 0, map?.mapHeightInTiles ?: 0,
                                waypoint.targetX, waypoint.targetY, targetVisible, needsFogGate
                            )
                            if (!destinationVisible) break
                            val kind = if (waypoint.type == WaypointType.patrol) {
                                AeroOrderKind.PATROL
                            } else if (ReverseMoveProtocol.isReverseMoveWaypoint(waypoint)) {
                                AeroOrderKind.REVERSE_MOVE
                            } else {
                                aeroOrderKind(waypoint.type.name) ?: continue
                            }
                            val to = Offset(waypoint.targetX, waypoint.targetY)
                            val allowed = showAllOrders || when (kind) {
                                AeroOrderKind.GUARD -> settings.aeroGuardEffects
                                AeroOrderKind.BUILD, AeroOrderKind.REPAIR, AeroOrderKind.RECLAIM -> settings.aeroBuildEffects
                                else -> true
                            }
                            if (allowed) {
                                if (kind == AeroOrderKind.PATROL) {
                                    if (patrolCount++ == 0) firstPatrol = to
                                    lastPatrol = to
                                }
                                val radius = target?.radius ?: 16f
                                orders += AeroOrder(
                                    from, to, kind == AeroOrderKind.ATTACK,
                                    kind = kind, step = index, team = unit.team.teamId, radius = radius,
                                    progress = target?.constructionProgress ?: -1f
                                )
                            }
                            from = to
                        }
                        // Native drawWaypointLines closes the visible patrol loop without a second marker.
                        if (patrolCount > 1 && lastPatrol != firstPatrol) {
                            orders += AeroOrder(lastPatrol, firstPatrol, false,
                                kind = AeroOrderKind.PATROL_RETURN, team = unit.team.teamId)
                        }
                    }
                }
            }
        }

        // The native green grid owns placement geometry. Tile snapping, footprint expansion
        // and resource-pool adjustment have already been applied when it is drawn, so the
        // Aero build effect must use those bounds instead of the raw pointer position.
        val action = ui.activeSpecialAction
        if (action === ReverseMoveAction && GameEngine.isDesktopVersion() && engine.settings.mouseSupport && hoverAllowed) {
            val pointerX = engine.primaryPointerX
            val pointerY = engine.primaryPointerY
            if (pointerX <= engine.gameAreaWidth && ui.isPointInGameArea(pointerX, pointerY)) {
                val cursorWorld = Offset(
                    pointerX / engine.zoomScale + engine.cameraRenderX,
                    pointerY / engine.zoomScale + engine.cameraRenderY,
                )
                if (cursorWorld.x.isFinite() && cursorWorld.y.isFinite()) {
                    for (selected in selectedUnits) {
                        val unit = selected as? OrderableUnit ?: continue
                        if (!ReverseMoveController.canControlReverseMoveUnit(engine, unit)) continue
                        orders += AeroOrder(
                            from = Offset(unit.x, unit.y),
                            to = cursorWorld,
                            attack = false,
                            kind = AeroOrderKind.REVERSE_MOVE,
                            team = unit.team.teamId,
                            preview = true,
                        )
                    }
                }
            }
        }
        if (settings.aeroOrderEffects && settings.aeroBuildEffects && action?.actionType == ActionType.placeBuilding) {
            val source = ui.specialActionSourceUnit ?: selectedUnits.firstOrNull()
            val type = action.unitType
            if (source != null && type != null && ui.canPlayerControlUnit(source)) {
                val radius = GameUnit.getPlaceholderOrDefault(type).radius.coerceAtLeast(8f)
                val cells = NativePlacementGrid.snapshot()
                if (cells.isEmpty()) {
                    val to = Offset(
                        ui.placingPointerX / engine.zoomScale + engine.cameraRenderX,
                        ui.placingPointerY / engine.zoomScale + engine.cameraRenderY
                    )
                    orders += AeroOrder(
                        Offset(source.x, source.y), to, false, kind = AeroOrderKind.BUILD,
                        team = source.team.teamId, preview = true, radius = radius
                    )
                } else {
                    // Match the queued-build chain: the first line starts at the builder
                    // and every later square continues from the previous one, in the order
                    // the native placement drag reports them.
                    placementChain(Offset(source.x, source.y), cells).forEachIndexed { index, link ->
                        val cell = cells[index]
                        orders += AeroOrder(
                            link.first, link.second, false, kind = AeroOrderKind.BUILD,
                            team = source.team.teamId, preview = true, radius = radius,
                            step = index,
                            grid = AeroPlacementGrid(
                                cell.left, cell.top, cell.right, cell.bottom, cell.stepX, cell.stepY
                            )
                        )
                    }
                }
                if (!settings.aeroEnemyRangesOnly || source.team.isEnemy(viewer)) {
                    val circle = AeroRangeCircle(
                        Offset(source.x, source.y), source.getBuildRange(type),
                        source.team.teamId, Color(0xff72d8f5), "build"
                    )
                    if (circle.hasUsableBounds()) {
                        circles += circle
                        trackedRanges.add(source, circle)
                    }
                }
            }
        }

        if (animateDamage && liveTrails != trails.size) trails.values.removeAll { it.scan != trailScan }
        productionSampler.endFrame()
        val immutableTracking = animatedVisuals.update(trackedVisuals) { it }
        lastAnimatedByUnit.clear()
        immutableTracking.forEach { lastAnimatedByUnit[it.first] = it }
        val selectedView = selectedViewFor(immutableTracking)
        val groupedOrders = if (!settings.aeroGroupOrders) {
            orders
        } else if (groupedOrdersMerged && groupedOrdersInput == orders) {
            groupedOrdersValue
        } else {
            aeroOrderGroups(orders, merge = true).also {
                groupedOrdersInput = orders
                groupedOrdersMerged = true
                groupedOrdersValue = it
            }
        }
        val snapshot = WorldVisuals(
            selectedView,
            groupedOrders,
            Offset(engine.cameraRenderX, engine.cameraRenderY),
            engine.zoomScale,
            engine.screenWidth.coerceAtLeast(1f),
            engine.screenHeight.coerceAtLeast(1f),
            if (groupedOrders.isNotEmpty()) (now % 2_000_000_000L) / 2_000_000_000f else 0f,
            buildAeroRangeGroups(circles),
            AeroDamageSignals.frame(engine.gameTimeMillis.toLong()),
            settings.aeroRangeEffects,
            production,
            productionPausedLabel,
            productionWaitingLabel,
            collisionBounds = collisionBounds.orEmpty(),
            targetLines = targetLines.orEmpty(),
            selectionStyle = selectionStyle,
            trackUnitGroups = showUnitGroups,
            mapPeriods = mapPeriods,
        )
        presentation.publishFrameSnapshot(snapshot, immutableTracking, trackedRanges.snapshot())
        return snapshot
    }


}

/** A transport with an unreasonable slot count must not stall the HUD frame. */
private const val MAX_TRANSPORT_SLOTS = 64
