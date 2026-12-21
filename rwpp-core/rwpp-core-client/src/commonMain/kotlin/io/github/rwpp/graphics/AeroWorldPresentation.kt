/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphics

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import io.github.rwpp.game.camera.ConnectedMapPeriods
import io.github.rwpp.game.camera.connectedMapPeriods
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwpp.game.hud.NativeHudGroups
import io.github.rwpp.ui.requestWorldPresentationFrame
import java.util.*
import java.util.concurrent.CopyOnWriteArrayList
import com.corrodinggames.rts.game.units.Unit as GameUnit

/**
 * Single-writer structural-sharing cache for immutable frame lists. Its scratch buffer is never
 * published, so render/Compose readers can keep using earlier snapshots while the game thread
 * prepares the next one.
 */
internal class ImmutableFrameListCache<T> {
    private var current: List<T> = emptyList()
    private val scratch = ArrayList<T>()

    fun publishStable(items: List<T>) {
        current = items
        scratch.clear()
    }

    fun update(source: List<T>, transform: (T) -> T?): List<T> {
        scratch.clear()
        var changed = false
        for (item in source) {
            val updated = transform(item)
            if (updated == null) {
                changed = true
            } else {
                if (current.getOrNull(scratch.size) !== updated) changed = true
                scratch.add(updated)
            }
        }
        if (scratch.size != current.size) changed = true
        if (!changed) return current
        current = scratch.toList()
        return current
    }
}

/** Immutable tracking inputs published by HUD sampling, consumed after actual native world draw. */
internal class AeroWorldPresentation {
    private data class Samples(
        val world: NativeWorldFrame,
        val gameTime: Int,
        val frame: WorldVisuals,
        val units: List<Pair<GameUnit, SelectedVisual>>,
        val ranges: List<Pair<GameUnit, AeroRangeCircle>>,
    )

    @Volatile
    private var samples: Samples? = null
    val frame = mutableStateOf<WorldVisuals?>(null)
    private val groupClusters = AeroUnitGroupClusters()
    private var trackingGroups = false
    private var selectionFrame: List<AeroSelectionMark> = emptyList()
    private val selectionScratch = ArrayList<AeroSelectionMark>()
    private var hoveredSelectionIndex = -1
    private val denseSelection = AeroDenseSelection()
    private var denseSource: List<AeroSelectionMark>? = null
    private var denseReferenceSide = 0f
    private var denseAccent = Color.Unspecified
    private var densePlan = AeroDenseSelectionPlan.Empty

    private data class CapturedUnitVisual(val sampled: SelectedVisual, val presented: SelectedVisual)
    private data class CapturedRangeState(val x: Float, val y: Float, val visible: Boolean)

    // Native world draw can run faster than HUD sampling. Reuse projected visual objects and
    // immutable lists across those intervening frames when unit state did not change.
    private var unitSource: List<Pair<GameUnit, SelectedVisual>>? = null
    private val unitVisuals = IdentityHashMap<GameUnit, CapturedUnitVisual>()
    private val selectedScratch = ArrayList<SelectedVisual>()
    private var selectedFrame: List<SelectedVisual> = emptyList()

    // Camera motion changes the shader projection, but not range geometry. Avoid rebuilding
    // every circle and group on each native draw when their owners and fog visibility are stable.
    private var rangeSource: List<Pair<GameUnit, AeroRangeCircle>>? = null
    private var rangeViewer: Team? = null
    private val rangeStates = IdentityHashMap<GameUnit, CapturedRangeState>()
    private var rangeFrame: List<AeroRangeGroup> = emptyList()

    @Volatile
    private var resetCapturedCache = false

    fun publish(
        visuals: WorldVisuals, units: List<Pair<GameUnit, SelectedVisual>>,
        ranges: List<Pair<GameUnit, AeroRangeCircle>>
    ) {
        if (!visuals.hasDrawableEffects) {
            clear()
        } else publishSamples(visuals, units.toList(), ranges)
    }

    /** The frame path hands over fresh collections that it never mutates after this call. */
    fun publishFrameSnapshot(
        visuals: WorldVisuals,
        units: List<Pair<GameUnit, SelectedVisual>>,
        ranges: List<Pair<GameUnit, AeroRangeCircle>>
    ) {
        if (!visuals.hasDrawableEffects) {
            clear()
        } else publishSamples(visuals, units, ranges)
    }

    private fun publishSamples(
        visuals: WorldVisuals, units: List<Pair<GameUnit, SelectedVisual>>,
        ranges: List<Pair<GameUnit, AeroRangeCircle>>
    ) {
        val engine = GameEngine.getInstance()
        if (engine == null) {
            clear(); return
        }
        synchronized(engine.gameUpdateLock) {
            val world = nativeWorldFrame(engine)
            if (world == null) clear()
            else samples = Samples(world, engine.gameTimeMillis, visuals, units, ranges)
        }
    }

    fun clear() {
        if (samples == null && frame.value == null) return
        samples = null; frame.value = null
        // clear() can be called by Compose disposal while capture() runs on the native draw
        // thread. Let that single writer reset its own scratch state on its next capture.
        resetCapturedCache = true
    }

    private fun resetCapturedStateIfRequested() {
        if (!resetCapturedCache) return
        unitSource = null; unitVisuals.clear(); selectedScratch.clear(); selectedFrame = emptyList()
        rangeSource = null; rangeViewer = null; rangeStates.clear(); rangeFrame = emptyList()
        groupClusters.clear(); trackingGroups = false
        selectionScratch.clear(); selectionFrame = emptyList()
        hoveredSelectionIndex = -1
        denseSource = null; densePlan = AeroDenseSelectionPlan.Empty
        resetCapturedCache = false
    }

    private fun captureUnits(
        source: List<Pair<GameUnit, SelectedVisual>>,
        world: NativeWorldFrame,
    ): List<SelectedVisual> {
        if (unitSource !== source) {
            unitSource = source
            unitVisuals.clear()
            selectedFrame = emptyList()
        }

        selectedScratch.clear()
        var changed = false
        for ((unit, visual) in source) {
            if (unit.dead || unit.transportedBy != null || !nativeUnitVisibleInFrame(
                    world,
                    unit
                )
            ) continue
            val center = Offset(unit.x, unit.y - unit.height)
            val selected = visual.selected && unit.selected
            val shieldVisible = visual.shieldVisible && unit.maxShield > 0f && unit.shield < unit.maxShield
            val barRadius = unit.radius
            val barScaledDown = unit.drawnScaledDown
            val previous = unitVisuals[unit]
            val presented = if (previous != null && previous.sampled === visual &&
                previous.presented.center == center && previous.presented.selected == selected &&
                previous.presented.barRadius == barRadius && previous.presented.barScaledDown == barScaledDown &&
                previous.presented.shieldVisible == shieldVisible
            ) {
                previous.presented
            } else {
                visual.copy(
                    center = center, selected = selected, shieldVisible = shieldVisible,
                    barRadius = barRadius, barScaledDown = barScaledDown
                ).also { unitVisuals[unit] = CapturedUnitVisual(visual, it) }
            }
            if (selectedFrame.getOrNull(selectedScratch.size) !== presented) changed = true
            selectedScratch += presented
        }
        if (selectedScratch.size != selectedFrame.size) changed = true
        if (!changed) return selectedFrame
        selectedFrame = selectedScratch.toList()
        return selectedFrame
    }

    private fun captureRanges(
        source: List<Pair<GameUnit, AeroRangeCircle>>,
        world: NativeWorldFrame
    ): List<AeroRangeGroup> {
        val viewer = world.viewer
        if (rangeSource === source && rangeViewer === viewer) {
            var unchanged = true
            for ((unit, _) in source) {
                val visible =
                    !unit.dead && unit.transportedBy == null && nativeUnitVisibleInFrame(world, unit)
                val previous = rangeStates[unit]
                if (previous == null || previous.visible != visible ||
                    visible && (previous.x != unit.x || previous.y != unit.y)
                ) {
                    unchanged = false
                    break
                }
            }
            if (unchanged) return rangeFrame
        }

        val builder = AeroRangeGroupBuilder()
        rangeStates.clear()
        for ((unit, circle) in source) {
            val visible =
                !unit.dead && unit.transportedBy == null && nativeUnitVisibleInFrame(world, unit)
            rangeStates[unit] = CapturedRangeState(unit.x, unit.y, visible)
            if (visible) builder.add(circle.copy(center = Offset(unit.x, unit.y)))
        }
        rangeFrame = builder.build()
        rangeSource = source
        rangeViewer = viewer
        return rangeFrame
    }

    private fun captureGroups(world: NativeWorldFrame, view: Rect?, enabled: Boolean): List<AeroUnitGroupVisual> {
        if (!enabled || view == null) {
            if (trackingGroups) groupClusters.clear()
            trackingGroups = false
            return emptyList()
        }
        trackingGroups = true
        val engine = world.engine
        val area = view.inflate(AERO_GROUP_MERGE_RANGE + 26f)
        groupClusters.beginFrame()
        NativeHudGroups.forEachMember(engine) { number, unit ->
            if (unit !is OrderableUnit || unit.dead || unit.transportedBy != null) return@forEachMember
            val x = unit.x
            val y = unit.y - unit.height
            if (x < area.left || x > area.right || y < area.top || y > area.bottom ||
                !nativeUnitVisibleInFrame(world, unit) || !engine.interfaceEngine.canPlayerControlUnit(unit)
            ) return@forEachMember
            val radius = if (unit.radius.isFinite()) unit.radius.coerceIn(6f, 26f) else 6f
            groupClusters.add(number, x, y, radius)
        }
        return groupClusters.build()
    }

    private fun captureSelection(
        world: NativeWorldFrame, source: Samples, periods: ConnectedMapPeriods, centerOfView: Offset,
    ): List<AeroSelectionMark> {
        val style = source.frame.selectionStyle
        val engine = world.engine
        val selection = engine.interfaceEngine.selectedUnits
        hoveredSelectionIndex = -1
        if (style == null || selection.isEmpty()) {
            selectionFrame = emptyList()
            return selectionFrame
        }
        val hovered = source.units.firstOrNull { it.second.hovered }?.first
        selectionScratch.clear()
        var changed = false
        for (entry in selection) {
            val unit = entry as? GameUnit ?: continue
            if (!unit.selected || unit.dead || unit.transportedBy != null) continue
            val radius = unit.selectionRadius.coerceAtLeast(8f)
            val y = unit.y - unit.height
            if (!radius.isFinite() || !y.isFinite() || !nativeUnitVisibleInFrame(world, unit)) continue
            val center = periods.imageNear(Offset(unit.x, y), centerOfView)
            val color = aeroSelectionHighlightColor(
                unit.team === engine.playerTeam, unit.team.isEnemy(world.viewer), style.observing, style.replay, style.accent
            )
            if (unit === hovered) hoveredSelectionIndex = selectionScratch.size
            val previous = selectionFrame.getOrNull(selectionScratch.size)
            if (previous != null && previous.center == center && previous.radius == radius &&
                previous.color == color && previous.emphasized == style.emphasized
            ) selectionScratch += previous else {
                selectionScratch += AeroSelectionMark(center, radius, color, style.emphasized)
                changed = true
            }
        }
        if (changed || selectionScratch.size != selectionFrame.size) selectionFrame = selectionScratch.toList()
        return selectionFrame
    }

    private fun captureDenseSelection(
        world: NativeWorldFrame, marks: List<AeroSelectionMark>, style: AeroSelectionStyle?,
    ): AeroDenseSelectionPlan {
        val map = world.map
        val referenceSide = aeroDenseSelectionReferenceSide(
            map.tileWidth.toFloat() * map.mapWidthInTiles, map.tileHeight.toFloat() * map.mapHeightInTiles,
        )
        val accent = style?.accent ?: Color.Unspecified
        if (denseSource !== marks || denseReferenceSide != referenceSide || denseAccent != accent) {
            denseSource = marks
            denseReferenceSide = referenceSide
            denseAccent = accent
            densePlan = denseSelection.layout(marks, referenceSide, accent, densePlan)
        }
        return densePlan
    }

    fun capture(engine: GameEngine) {
        // Do not even lock an engine that has already been replaced by the host.
        if (GameEngine.getInstance() !== engine) {
            clear(); return
        }
        // Fast lock-free exit when no world effects are active, avoiding 300Hz gameUpdateLock contention.
        if (samples == null && !resetCapturedCache && frame.value == null) return
        synchronized(engine.gameUpdateLock) {
            resetCapturedStateIfRequested()
            val world = nativeWorldFrame(engine)
            val source = samples
            if (world == null || source != null && (!source.world.sameWorld(world) || engine.gameTimeMillis < source.gameTime)) {
                clear()
                resetCapturedStateIfRequested()
                frame.value = WorldVisuals()
                return@synchronized
            }
            if (source == null) return@synchronized
            val camera = Offset(engine.cameraRenderX, engine.cameraRenderY)
            val width = engine.screenWidth.coerceAtLeast(1f)
            val height = engine.screenHeight.coerceAtLeast(1f)
            val zoom = engine.zoomScale
            // Native keeps gameAreaHeight == screenHeight and viewHeight == gameAreaHeight / zoom,
            // so both axes already agree with ConnectedMapDraw's visible window.
            val view = if (zoom.isFinite() && zoom > 0f) Rect(
                camera.x, camera.y, camera.x + engine.viewWidth, camera.y + engine.viewHeight
            ) else null
            val selected = captureUnits(source.units, world)
            val ranges = captureRanges(source.ranges, world)
            val periods = connectedMapPeriods(engine)
            val selectionMarks = captureSelection(world, source, periods, view?.center ?: camera)
            val nextUnitGroups = captureGroups(world, view, source.frame.trackUnitGroups)
            val nextDenseSelection = captureDenseSelection(world, selectionMarks, source.frame.selectionStyle)
            val nextPhase = if (source.frame.orders.isNotEmpty()) {
                (System.nanoTime() % 2_000_000_000L) / 2_000_000_000f
            } else 0f
            val previous = frame.value
            val unchanged = previous != null &&
                previous.selected === selected &&
                previous.ranges === ranges &&
                previous.unitGroups == nextUnitGroups &&
                previous.selectionMarks === selectionMarks &&
                previous.denseSelection === nextDenseSelection &&
                previous.hoveredSelectionIndex == hoveredSelectionIndex &&
                previous.camera == camera &&
                previous.zoom == zoom &&
                previous.width == width &&
                previous.height == height &&
                previous.mapPeriods == periods &&
                previous.phase == nextPhase &&
                previous.orders === source.frame.orders &&
                previous.damageNumbers === source.frame.damageNumbers &&
                previous.production === source.frame.production &&
                previous.collisionBounds === source.frame.collisionBounds &&
                previous.targetLines === source.frame.targetLines &&
                previous.selectionStyle == source.frame.selectionStyle &&
                previous.detailedRangeStyle == source.frame.detailedRangeStyle &&
                previous.trackUnitGroups == source.frame.trackUnitGroups
            if (!unchanged) {
                frame.value = source.frame.copy(
                    selected = selected, ranges = ranges,
                    unitGroups = nextUnitGroups,
                    selectionMarks = selectionMarks,
                    denseSelection = nextDenseSelection,
                    hoveredSelectionIndex = hoveredSelectionIndex,
                    camera = camera, zoom = zoom, width = width, height = height,
                    mapPeriods = periods,
                    phase = nextPhase,
                )
            }
            requestWorldPresentationFrame()
        }
    }

}

/** Follow tracked effects, selected units and native group members without scanning the world. */
internal object NativeWorldPresentation {
    private val listeners = CopyOnWriteArrayList<AeroWorldPresentation>()

    fun clearForModReload() {
        listeners.forEach(AeroWorldPresentation::clear)
    }

    fun register(presentation: AeroWorldPresentation): AutoCloseable {
        listeners.add(presentation)
        return AutoCloseable { listeners.remove(presentation); presentation.clear() }
    }

    fun capture(engine: GameEngine) {
        listeners.forEach { it.capture(engine) }
    }
}

