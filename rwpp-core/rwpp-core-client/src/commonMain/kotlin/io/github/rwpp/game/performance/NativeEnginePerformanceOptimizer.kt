/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.game.performance

import android.graphics.RectF
import com.corrodinggames.rts.game.InGameImage
import com.corrodinggames.rts.game.RWGameEngine
import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.Unit as GameUnit
import com.corrodinggames.rts.game.units.UnitTypeInterface
import com.corrodinggames.rts.game.units.custom.CustomTag
import com.corrodinggames.rts.gameFramework.CommonUtils
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.effects.EffectEngine
import com.corrodinggames.rts.gameFramework.localization.LocaleEngine
import com.corrodinggames.rts.gameFramework.trigger.MapTrigger
import com.corrodinggames.rts.gameFramework.trigger.TriggerEngine
import com.corrodinggames.rts.gameFramework.trigger.TriggerType
import com.corrodinggames.rts.gameFramework.trigger.UnitDetectElement
import io.github.rwpp.api.extension.WorldGraphicsBridge
import io.github.rwpp.graphics.drawScaledMapText
import io.github.rwpp.graphics.isMultiplayerWorld
import io.github.rwpp.logic.GameVisualSettings
import java.lang.reflect.Field
import java.util.IdentityHashMap
import java.util.Locale
import kotlin.math.floor
import kotlin.math.max

/**
 * High-impact, multiplayer-sync-safe native engine performance optimizations targeting large
 * multi-player maps (e.g. 12p-30p Europe/World maps with thousands of triggers, mapTexts,
 * unitDetects, and neutral cities):
 *
 * 1. Viewport frustum culling + cached mapText subset for `TriggerEngine.drawMapTexts`.
 * 2. O(1) first-match lookup cache for `TriggerEngine.findTriggerById` / `findTriggerByUniqueId`.
 * 3. Reusable zero-allocation 256px spatial grid + deterministic early-exit for
 *    `UnitDetectElement.isUnitCountInRange` and `TriggerEngine.captureNeutralUnit`.
 * 4. Skip idle full-screen `postDisplacementImage` FBO bind/clear/unbind pass in
 *    `RWGameEngine.drawAll` when no layer-3 displacement effects are active.
 */
internal object NativeEnginePerformanceOptimizer {
    private const val CELL_SHIFT = 8 // 256px world cells
    private const val CELL_SIZE = 1 shl CELL_SHIFT
    private const val MAX_GRID_DIM = 256
    private const val NEUTRAL_CAPTURE_DIST_SQ = 28900.0f // 170px exact vanilla radius^2
    private const val NEUTRAL_CAPTURE_RADIUS = 170.0f

    // -------------------------------------------------------------------------
    // Cached Reflection Accessors (resolved once, zero per-frame allocations)
    // -------------------------------------------------------------------------

    private val hasMapTextsField: Field? by lazy {
        findField(TriggerEngine::class.java, "hasMapTexts")
    }
    private val effectLayerUsedField: Field? by lazy {
        findField(EffectEngine::class.java, "layerUsed")
    }
    private val postDisplacementImageField: Field? by lazy {
        findField(RWGameEngine::class.java, "postDisplacementImage")
    }

    private val udMaxUnitsField: Field? by lazy { findField(UnitDetectElement::class.java, "maxUnits") }
    private val udMinUnitsField: Field? by lazy { findField(UnitDetectElement::class.java, "minUnits") }
    private val udTeamField: Field? by lazy { findField(UnitDetectElement::class.java, "team") }
    private val udUnitTypeField: Field? by lazy { findField(UnitDetectElement::class.java, "unitType") }
    private val udOnlyBuildingsField: Field? by lazy { findField(UnitDetectElement::class.java, "onlyBuildings") }
    private val udOnlyIdleField: Field? by lazy { findField(UnitDetectElement::class.java, "onlyIdle") }
    private val udOnlyMainBuildingsField: Field? by lazy { findField(UnitDetectElement::class.java, "onlyMainBuildings") }
    private val udOnlyOnResourcePoolField: Field? by lazy { findField(UnitDetectElement::class.java, "onlyOnResourcePool") }
    private val udOnlyEmptyQueueField: Field? by lazy { findField(UnitDetectElement::class.java, "onlyEmptyQueue") }
    private val udOnlyBuildersField: Field? by lazy { findField(UnitDetectElement::class.java, "onlyBuilders") }
    private val udOnlyTechLevelField: Field? by lazy { findField(UnitDetectElement::class.java, "onlyTechLevel") }
    private val udOnlyAttackField: Field? by lazy { findField(UnitDetectElement::class.java, "onlyAttack") }
    private val udOnlyAttackAirField: Field? by lazy { findField(UnitDetectElement::class.java, "onlyAttackAir") }
    private val udOnlyIfEmptyField: Field? by lazy { findField(UnitDetectElement::class.java, "onlyIfEmpty") }
    private val udOnlyWithTagField: Field? by lazy { findField(UnitDetectElement::class.java, "onlyWithTag") }
    private val udIncludeIncompleteField: Field? by lazy { findField(UnitDetectElement::class.java, "includeIncomplete") }

    private val unitDetectFieldsReady: Boolean by lazy {
        udMaxUnitsField != null &&
            udMinUnitsField != null &&
            udTeamField != null &&
            udUnitTypeField != null &&
            udOnlyBuildingsField != null &&
            udOnlyIdleField != null &&
            udOnlyMainBuildingsField != null &&
            udOnlyOnResourcePoolField != null &&
            udOnlyEmptyQueueField != null &&
            udOnlyBuildersField != null &&
            udOnlyTechLevelField != null &&
            udOnlyAttackField != null &&
            udOnlyAttackAirField != null &&
            udOnlyIfEmptyField != null &&
            udOnlyWithTagField != null &&
            udIncludeIncompleteField != null
    }

    private fun findField(owner: Class<*>, name: String): Field? =
        runCatching { owner.getDeclaredField(name).apply { isAccessible = true } }.getOrNull()

    // -------------------------------------------------------------------------
    // 1. Viewport-Culled Map Text Rendering (TriggerEngine.drawMapTexts)
    // -------------------------------------------------------------------------

    private var cachedTextMission: TriggerEngine? = null
    private var cachedTextTriggerTotal = -1
    private var cachedLocaleGeneration = Int.MIN_VALUE
    private var cachedMapTexts: Array<MapTrigger> = emptyArray()
    private var cachedMapTextX: FloatArray = FloatArray(0)
    private var cachedMapTextY: FloatArray = FloatArray(0)
    private var cachedResolvedTexts: Array<String?> = emptyArray()

    // Saved original `hasMapTexts` value while native survival HUD portion runs.
    private var suppressedMapTextMission: TriggerEngine? = null
    private var suppressedMapTextPrevValue = false

    /**
     * Renders only viewport-visible `mapText` triggers using a cached subset array.
     * Returns `true` if the entire native `drawMapTexts` body can be cancelled (non-survival maps),
     * or `false` if native `drawMapTexts` should continue solely for survival wave HUD text.
     */
    fun onDrawMapTextsHead(missionObj: Any): Boolean {
        val mission = missionObj as? TriggerEngine ?: return false
        val engine = GameEngine.getInstance() ?: return false
        val field = hasMapTextsField ?: return false
        val hasMapTexts = runCatching { field.getBoolean(mission) }.getOrDefault(false)
        if (!hasMapTexts) {
            return !mission.survivalMap
        }

        ensureMapTextCache(mission)
        val texts = cachedMapTexts
        if (texts.isNotEmpty()) {
            val graphics = engine.graphics
            val camX = engine.cameraRenderX
            val camY = engine.cameraRenderY
            val zoom = engine.zoomScale
            val viewW = engine.gameAreaWidth.coerceAtLeast(engine.screenWidth)
            val viewH = engine.screenHeight
            val scale = GameVisualSettings.mapTextScale(zoom)
            val renderScale = engine.renderScale
            val arrowStrip = EffectEngine.strips?.getOrNull(9)
            val resolvedCache = cachedResolvedTexts

            for (i in texts.indices) {
                val trigger = texts[i]
                if (!trigger.activated) continue
                var sx = (cachedMapTextX[i] - camX) * zoom + trigger.textOffsetX
                var sy = (cachedMapTextY[i] - camY) * zoom + trigger.textOffsetY
                val paint = trigger.textPaint
                val textPx = (paint?.textSize ?: 18f) * scale
                if (!isMapTextPotentiallyVisible(sx, sy, viewW, viewH, textPx, trigger.drawArrow)) {
                    continue
                }
                if (trigger.drawArrow && arrowStrip != null) {
                    arrowStrip.drawFrame(2, sx, sy, paint)
                    sy -= (arrowStrip.frameHeight - 2)
                }
                val resolved = resolvedCache[i]
                if (resolved != null) {
                    if (scale == 1f) {
                        graphics.drawText(resolved, sx, sy, paint)
                    } else {
                        drawScaledMapText(graphics, resolved, sx, sy, paint, scale, renderScale)
                    }
                }
            }
        }

        if (!mission.survivalMap) {
            return true
        }
        // Survival maps still need native lines 651-711 to update timers and render wave banners
        // (unless replaced by SurvivalWaveTextMixin); suppress only the mapText loop.
        suppressedMapTextMission = mission
        suppressedMapTextPrevValue = true
        runCatching { field.setBoolean(mission, false) }
        return false
    }

    fun onDrawMapTextsTail(missionObj: Any) {
        val mission = suppressedMapTextMission ?: return
        if (mission === missionObj) {
            hasMapTextsField?.let { field ->
                runCatching { field.setBoolean(mission, suppressedMapTextPrevValue) }
            }
            suppressedMapTextMission = null
            suppressedMapTextPrevValue = false
        }
    }

    private fun ensureMapTextCache(mission: TriggerEngine) {
        val list = mission.triggers
        val size = list?.size ?: 0
        val localeGen = LocaleEngine.generation
        if (cachedTextMission === mission && cachedTextTriggerTotal == size && cachedLocaleGeneration == localeGen) {
            return
        }
        if (cachedTextMission === mission && cachedTextTriggerTotal == size) {
            // Only locale changed: refresh resolved strings in place.
            cachedLocaleGeneration = localeGen
            val arr = cachedMapTexts
            val resolved = cachedResolvedTexts
            for (i in arr.indices) {
                resolved[i] = arr[i].text?.resolve()?.takeIf { it.isNotEmpty() }
            }
            return
        }
        cachedTextMission = mission
        cachedTextTriggerTotal = size
        cachedLocaleGeneration = localeGen
        if (list == null || size == 0) {
            cachedMapTexts = emptyArray()
            cachedMapTextX = FloatArray(0)
            cachedMapTextY = FloatArray(0)
            cachedResolvedTexts = emptyArray()
            return
        }
        val filtered = ArrayList<MapTrigger>(64)
        for (i in 0 until size) {
            val trigger = list[i] as? MapTrigger ?: continue
            if (trigger.type == TriggerType.mapText && (trigger.text != null || trigger.drawArrow)) {
                filtered.add(trigger)
            }
        }
        val count = filtered.size
        val arr = filtered.toTypedArray()
        val xs = FloatArray(count)
        val ys = FloatArray(count)
        val resolved = arrayOfNulls<String>(count)
        for (i in 0 until count) {
            val t = arr[i]
            xs[i] = t.x.toFloat()
            ys[i] = t.y.toFloat()
            resolved[i] = t.text?.resolve()?.takeIf { it.isNotEmpty() }
        }
        cachedMapTexts = arr
        cachedMapTextX = xs
        cachedMapTextY = ys
        cachedResolvedTexts = resolved
    }

    internal fun isMapTextPotentiallyVisible(
        screenX: Float,
        screenY: Float,
        viewWidth: Float,
        viewHeight: Float,
        scaledTextSize: Float,
        hasArrow: Boolean,
    ): Boolean {
        val safeTextPx = scaledTextSize.coerceIn(10f, 96f)
        val marginX = max(420f, safeTextPx * 24f)
        val marginY = max(160f, safeTextPx * 5f + if (hasArrow) 64f else 0f)
        return screenX >= -marginX &&
            screenX <= viewWidth + marginX &&
            screenY >= -marginY &&
            screenY <= viewHeight + marginY
    }

    // -------------------------------------------------------------------------
    // 2. O(1) Trigger ID / UniqueId Lookup Index (eliminates O(N^2) load time)
    // -------------------------------------------------------------------------

    private var indexedMission: TriggerEngine? = null
    private var indexedTriggerCount = -1
    private val triggerById = HashMap<String, MapTrigger>(256)
    private val triggerByUniqueId = HashMap<String, MapTrigger>(256)

    fun findTriggerByIdFast(missionObj: Any, rawId: String?): MapTrigger? {
        val mission = missionObj as? TriggerEngine ?: return null
        if (rawId == null) return null
        val key = rawId.trim().lowercase(Locale.ROOT)
        ensureTriggerIdIndex(mission)
        return triggerById[key]
    }

    fun findTriggerByUniqueIdFast(missionObj: Any, rawId: String?): MapTrigger? {
        val mission = missionObj as? TriggerEngine ?: return null
        if (rawId == null) return null
        val key = rawId.trim().lowercase(Locale.ROOT)
        ensureTriggerIdIndex(mission)
        return triggerByUniqueId[key]
    }

    private fun ensureTriggerIdIndex(mission: TriggerEngine) {
        val list = mission.triggers
        val size = list?.size ?: 0
        if (indexedMission === mission && indexedTriggerCount == size) return
        indexedMission = mission
        indexedTriggerCount = size
        triggerById.clear()
        triggerByUniqueId.clear()
        if (list == null || size == 0) return
        for (i in 0 until size) {
            val trigger = list[i] as? MapTrigger ?: continue
            val id = trigger.id
            if (id != null) {
                // Keep first match to match linear-scan semantics 100%.
                val lower = id.lowercase(Locale.ROOT)
                if (!triggerById.containsKey(lower)) {
                    triggerById[lower] = trigger
                }
            }
            val uid = trigger.uniqueId
            if (uid != null) {
                val lowerUid = uid.lowercase(Locale.ROOT)
                if (!triggerByUniqueId.containsKey(lowerUid)) {
                    triggerByUniqueId[lowerUid] = trigger
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // 3. Zero-Allocation 256px Spatial Grid for UnitDetect & captureNeutralUnit
    // -------------------------------------------------------------------------

    private var spatialGridActive = false
    private var gridMinCellX = 0
    private var gridMinCellY = 0
    private var gridCols = 0
    private var gridRows = 0
    private var gridHead = IntArray(0)
    private var gridNext = IntArray(256)
    private var gridUnits = arrayOfNulls<OrderableUnit>(256)
    private var gridUnitOrder = IntArray(256)
    private var gridUnitCount = 0
    private var cachedUnitListSize = -1

    private class ParsedUnitDetectSpec(
        val maxUnits: Int?,
        val minUnits: Int,
        val team: Team?,
        val unitType: UnitTypeInterface?,
        val includeIncomplete: Boolean,
        val onlyBuildings: Boolean,
        val onlyIdle: Boolean,
        val onlyMainBuildings: Boolean,
        val onlyOnResourcePool: Boolean,
        val onlyEmptyQueue: Boolean,
        val onlyBuilders: Boolean,
        val onlyTechLevel: Int,
        val onlyAttack: Boolean,
        val onlyAttackAir: Boolean,
        val onlyIfEmpty: Boolean,
        val onlyWithTag: CustomTag?,
    ) {
        val hasExtraFilters: Boolean =
            onlyAttack || onlyAttackAir || onlyBuildings || onlyMainBuildings ||
                onlyOnResourcePool || onlyBuilders || onlyIdle || onlyEmptyQueue ||
                onlyTechLevel != -1 || onlyWithTag != null || onlyIfEmpty
    }

    private var specCacheMission: TriggerEngine? = null
    private val unitDetectSpecs = IdentityHashMap<UnitDetectElement, ParsedUnitDetectSpec>(256)

    private fun specFor(element: UnitDetectElement): ParsedUnitDetectSpec {
        unitDetectSpecs[element]?.let { return it }
        if (unitDetectSpecs.size > 4096) unitDetectSpecs.clear()
        val spec = ParsedUnitDetectSpec(
            maxUnits = udMaxUnitsField!!.get(element) as? Int,
            minUnits = (udMinUnitsField!!.get(element) as? Int) ?: 0,
            team = udTeamField!!.get(element) as? Team,
            unitType = udUnitTypeField!!.get(element) as? UnitTypeInterface,
            includeIncomplete = udIncludeIncompleteField!!.getBoolean(element),
            onlyBuildings = udOnlyBuildingsField!!.getBoolean(element),
            onlyIdle = udOnlyIdleField!!.getBoolean(element),
            onlyMainBuildings = udOnlyMainBuildingsField!!.getBoolean(element),
            onlyOnResourcePool = udOnlyOnResourcePoolField!!.getBoolean(element),
            onlyEmptyQueue = udOnlyEmptyQueueField!!.getBoolean(element),
            onlyBuilders = udOnlyBuildersField!!.getBoolean(element),
            onlyTechLevel = udOnlyTechLevelField!!.getInt(element),
            onlyAttack = udOnlyAttackField!!.getBoolean(element),
            onlyAttackAir = udOnlyAttackAirField!!.getBoolean(element),
            onlyIfEmpty = udOnlyIfEmptyField!!.getBoolean(element),
            onlyWithTag = udOnlyWithTagField!!.get(element) as? CustomTag,
        )
        unitDetectSpecs[element] = spec
        return spec
    }

    fun beginTriggerUpdateTick(missionObj: Any) {
        val mission = missionObj as? TriggerEngine ?: return
        if (specCacheMission !== mission) {
            specCacheMission = mission
            unitDetectSpecs.clear()
        }
        val triggers = mission.triggers
        if (triggers == null || triggers.size < 16 || !unitDetectFieldsReady) {
            spatialGridActive = false
            return
        }
        rebuildOrderableUnitGrid()
        spatialGridActive = gridCols > 0 && gridRows > 0
    }

    fun endTriggerUpdateTick() {
        spatialGridActive = false
    }

    private fun rebuildOrderableUnitGrid() {
        val list = GameUnit.unitList
        val items = list.items()
        val total = list.size
        cachedUnitListSize = total
        gridUnitCount = 0
        if (total == 0) {
            gridCols = 0
            gridRows = 0
            return
        }

        var minCx = Int.MAX_VALUE
        var minCy = Int.MAX_VALUE
        var maxCx = Int.MIN_VALUE
        var maxCy = Int.MIN_VALUE

        if (gridUnits.size < total) {
            val newCap = max(total, gridUnits.size * 2)
            gridUnits = arrayOfNulls(newCap)
            gridNext = IntArray(newCap)
            gridUnitOrder = IntArray(newCap)
        }

        var count = 0
        for (i in 0 until total) {
            val u = items[i]
            if (u is OrderableUnit && u.transportedBy == null) {
                val cx = u.x.toInt() shr CELL_SHIFT
                val cy = u.y.toInt() shr CELL_SHIFT
                if (cx < minCx) minCx = cx
                if (cy < minCy) minCy = cy
                if (cx > maxCx) maxCx = cx
                if (cy > maxCy) maxCy = cy
                gridUnits[count] = u
                gridUnitOrder[count] = i
                count++
            }
        }
        gridUnitCount = count
        if (count == 0) {
            gridCols = 0
            gridRows = 0
            return
        }

        val cols = maxCx - minCx + 1
        val rows = maxCy - minCy + 1
        if (cols <= 0 || rows <= 0 || cols > MAX_GRID_DIM || rows > MAX_GRID_DIM) {
            gridCols = 0
            gridRows = 0
            return
        }
        gridMinCellX = minCx
        gridMinCellY = minCy
        gridCols = cols
        gridRows = rows

        val neededCells = cols * rows
        if (gridHead.size < neededCells) {
            gridHead = IntArray(max(neededCells, gridHead.size * 2)) { -1 }
        } else {
            gridHead.fill(-1, 0, neededCells)
        }

        for (idx in 0 until count) {
            val u = gridUnits[idx]!!
            val cx = (u.x.toInt() shr CELL_SHIFT) - minCx
            val cy = (u.y.toInt() shr CELL_SHIFT) - minCy
            val bucket = cy * cols + cx
            gridNext[idx] = gridHead[bucket]
            gridHead[bucket] = idx
        }
    }

    /**
     * Exact, deterministic replacement for `UnitDetectElement.isUnitCountInRange(MapTrigger)`.
     * Returns `null` only if reflection fields are unavailable (letting vanilla run).
     */
    fun evaluateUnitDetectFast(elementObj: Any, triggerObj: Any): Boolean? {
        if (!unitDetectFieldsReady) return null
        val element = elementObj as? UnitDetectElement ?: return null
        val trigger = triggerObj as? MapTrigger ?: return null
        val rect = trigger.sourceObject?.boundingRect ?: return null
        val spec = specFor(element)
        val maxUnits = spec.maxUnits
        val minUnits = spec.minUnits

        // Ensure spatial grid reflects any unit spawns/removals performed by earlier triggers in the same tick.
        val currentListSize = GameUnit.unitList.size
        if (spatialGridActive && currentListSize != cachedUnitListSize) {
            rebuildOrderableUnitGrid()
            spatialGridActive = gridCols > 0 && gridRows > 0
        }

        if (spatialGridActive) {
            val minCx = (floor(rect.left.toDouble()).toInt() shr CELL_SHIFT) - gridMinCellX
            val maxCx = (floor(rect.right.toDouble()).toInt() shr CELL_SHIFT) - gridMinCellX
            val minCy = (floor(rect.top.toDouble()).toInt() shr CELL_SHIFT) - gridMinCellY
            val maxCy = (floor(rect.bottom.toDouble()).toInt() shr CELL_SHIFT) - gridMinCellY

            val c0 = minCx.coerceAtLeast(0)
            val c1 = maxCx.coerceAtMost(gridCols - 1)
            val r0 = minCy.coerceAtLeast(0)
            val r1 = maxCy.coerceAtMost(gridRows - 1)

            if (c0 > c1 || r0 > r1) {
                return matchesUnitCountRange(0, minUnits, maxUnits)
            }

            val cellSpan = (c1 - c0 + 1) * (r1 - r0 + 1)
            if (cellSpan <= (gridCols * gridRows) / 2 + 4) {
                var matched = 0
                val cols = gridCols
                val heads = gridHead
                val nexts = gridNext
                val units = gridUnits
                for (row in r0..r1) {
                    val rowBase = row * cols
                    for (col in c0..c1) {
                        var node = heads[rowBase + col]
                        while (node != -1) {
                            val unit = units[node]!!
                            if (matchesUnitDetectSpec(unit, rect, spec)) {
                                matched++
                                if (maxUnits == null) {
                                    if (matched >= minUnits) return true
                                } else if (matched > maxUnits) {
                                    return false
                                }
                            }
                            node = nexts[node]
                        }
                    }
                }
                return matchesUnitCountRange(matched, minUnits, maxUnits)
            }
        }

        // Fallback (wide trigger covering most of map or outside updateTriggers): linear scan with early exit.
        var matched = 0
        val items = GameUnit.unitList.items()
        for (i in 0 until currentListSize) {
            val raw = items[i]
            if (raw !is OrderableUnit || raw.transportedBy != null) continue
            if (matchesUnitDetectSpec(raw, rect, spec)) {
                matched++
                if (maxUnits == null) {
                    if (matched >= minUnits) return true
                } else if (matched > maxUnits) {
                    return false
                }
            }
        }
        return matchesUnitCountRange(matched, minUnits, maxUnits)
    }

    internal fun matchesUnitCountRange(count: Int, minUnits: Int, maxUnits: Int?): Boolean =
        count >= minUnits && (maxUnits == null || count <= maxUnits)

    private fun matchesUnitDetectSpec(
        unit: OrderableUnit,
        rect: RectF,
        spec: ParsedUnitDetectSpec,
    ): Boolean {
        val team = spec.team
        if (team != null && unit.team !== team) return false
        if (!rect.contains(unit.x.toInt().toFloat(), unit.y.toInt().toFloat())) return false
        val unitType = spec.unitType
        if (unitType != null && unit.unitTypeInterface !== unitType) return false
        if (!spec.includeIncomplete && !unit.isBuiltAndNotTransported) return false
        if (!spec.hasExtraFilters) return true
        if (spec.onlyAttack && !unit.canAttack()) return false
        if (spec.onlyAttackAir && !(unit.canAttack() && unit.canAttackFlyingUnits())) return false
        if (spec.onlyBuildings && !unit.isBuilding) return false
        if (spec.onlyMainBuildings && !(unit.isBuilding && unit.isFactoryBuilding)) return false
        if (spec.onlyOnResourcePool && !unit.unitTypeInterface.placeOnlyOnResPool()) return false
        if (spec.onlyBuilders && !unit.isBuilder) return false
        if (spec.onlyIdle && !unit.isIdle) return false
        if (spec.onlyEmptyQueue && unit.getQueuedCountOf(null) > 0) return false
        if (spec.onlyTechLevel != -1 && unit.techLevel != spec.onlyTechLevel) return false
        val tag = spec.onlyWithTag
        if (tag != null && !CustomTag.contains(tag, unit.tags)) return false
        if (spec.onlyIfEmpty && unit.transportCapacity > 0) return false
        return true
    }

    /**
     * Exact, deterministic O(N) spatial replacement for `TriggerEngine.captureNeutralUnit()`.
     * Preserves exact `Unit.unitList` tie-breaking order when multiple teams stand near a neutral unit.
     */
    fun captureNeutralUnitFast(): Boolean? {
        val engine = GameEngine.getInstance() ?: return null
        val list = GameUnit.unitList
        val total = list.size
        if (total < 64) return null

        val items = list.items()
        var neutralCount = 0
        for (i in 0 until total) {
            val u = items[i]
            if (u.team === Team.grayTeam && u is OrderableUnit && u.isBuiltAndNotTransported && !u.stayNeutral()) {
                neutralCount++
            }
        }
        if (neutralCount == 0) return false
        if (neutralCount < 3) return null

        rebuildOrderableUnitGrid()
        if (gridCols <= 0 || gridRows <= 0) return null

        val replayOrNet = engine.isReplayOrNetworked()
        val playerTeam = engine.playerTeam
        var capturedAny = false
        val cols = gridCols
        val rows = gridRows
        val heads = gridHead
        val nexts = gridNext
        val units = gridUnits
        val orders = gridUnitOrder

        for (i in 0 until total) {
            val neutral = items[i]
            if (neutral.team !== Team.grayTeam || neutral !is OrderableUnit ||
                !neutral.isBuiltAndNotTransported || neutral.stayNeutral()
            ) {
                continue
            }
            val allowAiCapture = neutral.allowCaptureWhenNeutralByAI()
            val nx = neutral.x
            val ny = neutral.y
            val c0 = ((floor((nx - NEUTRAL_CAPTURE_RADIUS).toDouble()).toInt() shr CELL_SHIFT) - gridMinCellX).coerceAtLeast(0)
            val c1 = ((floor((nx + NEUTRAL_CAPTURE_RADIUS).toDouble()).toInt() shr CELL_SHIFT) - gridMinCellX).coerceAtMost(cols - 1)
            val r0 = ((floor((ny - NEUTRAL_CAPTURE_RADIUS).toDouble()).toInt() shr CELL_SHIFT) - gridMinCellY).coerceAtLeast(0)
            val r1 = ((floor((ny + NEUTRAL_CAPTURE_RADIUS).toDouble()).toInt() shr CELL_SHIFT) - gridMinCellY).coerceAtMost(rows - 1)
            if (c0 > c1 || r0 > r1) continue

            var bestOrder = Int.MAX_VALUE
            var bestCapturer: OrderableUnit? = null

            for (row in r0..r1) {
                val rowBase = row * cols
                for (col in c0..c1) {
                    var node = heads[rowBase + col]
                    while (node != -1) {
                        val order = orders[node]
                        if (order < bestOrder) {
                            val cand = units[node]!!
                            val candTeam = cand.team
                            if (candTeam !== neutral.team && candTeam != null && candTeam.teamId >= 0) {
                                val allowed = if (!replayOrNet) {
                                    candTeam === playerTeam
                                } else {
                                    !candTeam.isAI || allowAiCapture
                                }
                                if (allowed &&
                                    !cand.isAirUnit &&
                                    cand.isBuiltAndNotTransported &&
                                    CommonUtils.distanceSquared(cand.x, cand.y, nx, ny) < NEUTRAL_CAPTURE_DIST_SQ
                                ) {
                                    bestOrder = order
                                    bestCapturer = cand
                                }
                            }
                        }
                        node = nexts[node]
                    }
                }
            }

            if (bestCapturer != null) {
                neutral.setTeam(bestCapturer.team)
                neutral.selectionFlashTimer = 60.0f
                capturedAny = true
            }
        }
        return capturedAny
    }

    // -------------------------------------------------------------------------
    // 4. Skip Idle Full-Screen `postDisplacementImage` FBO Pass in drawAll
    // -------------------------------------------------------------------------

    internal fun shouldSkipDisplacementPass(
        nativeLayer3Used: Boolean,
        hasCustomDisplacementEffects: Boolean,
    ): Boolean = !nativeLayer3Used && !hasCustomDisplacementEffects

    fun isDisplacementPassDisabled(imageObj: Any): Boolean {
        val image = imageObj as? InGameImage ?: return false
        if (image.isDisabled) return true
        val engine = GameEngine.getInstance() as? RWGameEngine ?: return false
        // Vanilla runs the whole pass, including clearing EffectEngine.screenBaseTexture.
        if (engine.isMultiplayerWorld()) return false
        val dispField = postDisplacementImageField ?: return false
        val dispImage = runCatching { dispField.get(engine) }.getOrNull()
        if (dispImage !== image) return false
        val effects = engine.effectEngine ?: return false
        val layerUsed = effectLayerUsedField?.let { runCatching { it.get(effects) as? BooleanArray }.getOrNull() }
            ?: return false
        val nativeLayer3Used = layerUsed.size > 3 && layerUsed[3]
        return shouldSkipDisplacementPass(
            nativeLayer3Used = nativeLayer3Used,
            hasCustomDisplacementEffects = WorldGraphicsBridge.hasCustomDisplacementEffects(),
        )
    }
}
