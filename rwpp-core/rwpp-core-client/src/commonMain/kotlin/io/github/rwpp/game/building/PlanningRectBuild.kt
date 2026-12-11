/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.game.building

import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.Rect
import androidx.compose.ui.geometry.Offset
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.gui.InterfaceEngine
import io.github.rwpp.game.camera.connectedMapPeriods
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import com.corrodinggames.rts.game.units.Unit as GameUnit

internal const val MAX_PLANNING_RECT_PLACEMENTS = TERRAIN_EDGE_MAX_NATIVE_PLACEMENTS
internal const val MAX_PLANNING_RECT_INSPECT_CELLS = 256

internal data class PlanningRectGrid(
    val cols: Int,
    val rows: Int,
    val dirX: Int,
    val dirY: Int,
    val cells: List<PointF>,
)

internal data class PlanningRectPlan(
    val cols: Int,
    val rows: Int,
    val totalCells: Int,
    val valid: List<PointF>,
    val blocked: List<PointF>,
    val overLimit: List<PointF>,
)

/**
 * Tile stride for tightly tiling a building in a 2D rectangular grid without footprint overlap.
 * Non-building placeable units fall back to their diameter in tiles when footprint is smaller.
 */
internal fun planningBuildingTileSpan(
    footprintLeft: Int,
    footprintTop: Int,
    footprintRight: Int,
    footprintBottom: Int,
    isBuilding: Boolean,
    radius: Float,
    tileWidth: Int,
    tileHeight: Int,
): Pair<Int, Int> {
    val fpW = (footprintRight - footprintLeft + 1).coerceAtLeast(1)
    val fpH = (footprintBottom - footprintTop + 1).coerceAtLeast(1)
    if (isBuilding) return fpW to fpH
    val minW = if (tileWidth > 0 && radius.isFinite() && radius > 0f) {
        ceil((radius * 2f) / tileWidth).toInt().coerceAtLeast(1)
    } else 1
    val minH = if (tileHeight > 0 && radius.isFinite() && radius > 0f) {
        ceil((radius * 2f) / tileHeight).toInt().coerceAtLeast(1)
    } else 1
    return maxOf(fpW, minW) to maxOf(fpH, minH)
}

/**
 * Builds an MDT-style 2D rectangular placement grid from [anchorX]/[anchorY] toward
 * [targetX]/[targetY], emitting cells in serpentine order so builders walk row-by-row without
 * backtracking across the whole width on every row.
 */
internal fun planningRectGridLayout(
    anchorX: Float,
    anchorY: Float,
    targetX: Float,
    targetY: Float,
    stepX: Float,
    stepY: Float,
    maxInspectCells: Int = MAX_PLANNING_RECT_INSPECT_CELLS,
): PlanningRectGrid? {
    if (!anchorX.isFinite() || !anchorY.isFinite() || !targetX.isFinite() || !targetY.isFinite() ||
        !stepX.isFinite() || !stepY.isFinite() || stepX <= 0f || stepY <= 0f || maxInspectCells <= 0
    ) return null

    val dx = targetX - anchorX
    val dy = targetY - anchorY
    val dirX = if (dx >= 0f) 1 else -1
    val dirY = if (dy >= 0f) 1 else -1
    val cols = (floor(abs(dx) / stepX + 1e-4f).toInt() + 1).coerceAtLeast(1)
    val rows = (floor(abs(dy) / stepY + 1e-4f).toInt() + 1).coerceAtLeast(1)
    val totalLong = cols.toLong() * rows.toLong()
    val inspectCount = minOf(totalLong, maxInspectCells.toLong()).toInt()
    val cells = ArrayList<PointF>(inspectCount)

    outer@ for (row in 0 until rows) {
        val colRange = if (row % 2 == 0) (0 until cols) else (cols - 1 downTo 0)
        for (col in colRange) {
            if (cells.size >= inspectCount) break@outer
            cells.add(PointF(anchorX + col * dirX * stepX, anchorY + row * dirY * stepY))
        }
    }
    return PlanningRectGrid(cols, rows, dirX, dirY, cells)
}

internal fun planningRectResolvePlacements(
    grid: PlanningRectGrid,
    validateCell: (PointF) -> PointF?,
    conflictsWithEarlier: (PointF, List<PointF>) -> Boolean = { _, _ -> false },
    maxPlacements: Int = MAX_PLANNING_RECT_PLACEMENTS,
): PlanningRectPlan {
    val cap = maxPlacements.coerceIn(0, MAX_PLANNING_RECT_PLACEMENTS)
    val valid = ArrayList<PointF>(minOf(cap, grid.cells.size))
    val blocked = ArrayList<PointF>()
    val overLimit = ArrayList<PointF>()

    for (cell in grid.cells) {
        val candidate = validateCell(cell)
        if (candidate == null || conflictsWithEarlier(candidate, valid)) {
            blocked.add(PointF(cell.x, cell.y))
        } else if (valid.size < cap) {
            valid.add(PointF(candidate.x, candidate.y))
        } else {
            overLimit.add(PointF(cell.x, cell.y))
        }
    }
    val total = (grid.cols.toLong() * grid.rows.toLong()).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    return PlanningRectPlan(
        cols = grid.cols,
        rows = grid.rows,
        totalCells = total,
        valid = valid,
        blocked = blocked,
        overLimit = overLimit,
    )
}

internal fun planningRectCellWorldRect(
    centerX: Float,
    centerY: Float,
    originX: Float,
    originY: Float,
    tileWidth: Float,
    tileHeight: Float,
    footprintLeft: Int,
    footprintTop: Int,
    footprintRight: Int,
    footprintBottom: Int,
): BuildingPlanningScreenRect {
    val tileX = floor((centerX - originX) / tileWidth + 1e-4f).toInt()
    val tileY = floor((centerY - originY) / tileHeight + 1e-4f).toInt()
    return BuildingPlanningScreenRect(
        left = (tileX + footprintLeft) * tileWidth,
        top = (tileY + footprintTop) * tileHeight,
        right = (tileX + footprintRight + 1) * tileWidth,
        bottom = (tileY + footprintBottom + 1) * tileHeight,
    )
}

internal fun planningRectOuterWorldRect(
    anchorX: Float,
    anchorY: Float,
    dirX: Int,
    dirY: Int,
    cols: Int,
    rows: Int,
    stepX: Float,
    stepY: Float,
    originX: Float,
    originY: Float,
    tileWidth: Float,
    tileHeight: Float,
    footprintLeft: Int,
    footprintTop: Int,
    footprintRight: Int,
    footprintBottom: Int,
): BuildingPlanningScreenRect {
    val first = planningRectCellWorldRect(
        anchorX, anchorY, originX, originY, tileWidth, tileHeight,
        footprintLeft, footprintTop, footprintRight, footprintBottom,
    )
    val lastX = anchorX + (cols - 1).coerceAtLeast(0) * dirX * stepX
    val lastY = anchorY + (rows - 1).coerceAtLeast(0) * dirY * stepY
    val last = planningRectCellWorldRect(
        lastX, lastY, originX, originY, tileWidth, tileHeight,
        footprintLeft, footprintTop, footprintRight, footprintBottom,
    )
    return BuildingPlanningScreenRect(
        left = min(first.left, last.left),
        top = min(first.top, last.top),
        right = max(first.right, last.right),
        bottom = max(first.bottom, last.bottom),
    )
}

internal fun planningRectCountLabel(cols: Int, rows: Int, validCount: Int, totalCells: Int): String =
    if (validCount == totalCells) "${cols}×${rows} (${validCount})"
    else "${cols}×${rows} (${validCount}/${totalCells})"

internal object PlanningRectBuild {
    private val outlinePaint by lazy {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(235, 60, 205, 255)
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }
    }

    private val blockedPaint by lazy {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(225, 255, 86, 86)
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }
    }

    private val blockedFillPaint by lazy {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(56, 255, 72, 72)
            style = Paint.Style.FILL
        }
    }

    private val overLimitPaint by lazy {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(210, 255, 196, 64)
            style = Paint.Style.STROKE
            strokeWidth = 1.5f
        }
    }

    private val countTextShadowPaint by lazy {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(210, 8, 16, 26)
            style = Paint.Style.FILL
            textAlign = Paint.Align.CENTER
        }
    }

    private val countTextPaint by lazy {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
            textAlign = Paint.Align.CENTER
        }
    }

    fun execute(
        ui: InterfaceEngine,
        building: OrderableUnit,
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        drawPreview: Boolean,
        positions: ArrayList<*>?,
        rangeUnit: GameUnit?,
    ): Boolean {
        val engine = GameEngine.getInstance()
        val map = engine.map ?: return false
        val footprint = building.constructionFootprint ?: return false
        val tileW = map.tileWidth
        val tileH = map.tileHeight
        if (tileW <= 0 || tileH <= 0) return false

        val originX = building.minimapOriginX
        val originY = building.minimapOriginY
        val periods = connectedMapPeriods(engine)
        val anchor = snapWorldPoint(map, startX, startY, originX, originY, tileW, tileH, periods.active)
        val target = snapWorldPoint(map, endX - originX, endY - originY, originX, originY, tileW, tileH, periods.active)

        val (spanX, spanY) = planningBuildingTileSpan(
            footprintLeft = footprint.left,
            footprintTop = footprint.top,
            footprintRight = footprint.right,
            footprintBottom = footprint.bottom,
            isBuilding = building.isBuilding,
            radius = building.radius,
            tileWidth = tileW,
            tileHeight = tileH,
        )
        val stepX = spanX * tileW.toFloat()
        val stepY = spanY * tileH.toFloat()
        val grid = planningRectGridLayout(anchor.x, anchor.y, target.x, target.y, stepX, stepY) ?: return false

        val existing = positions?.filterIsInstance<PointF>() ?: emptyList()
        val originalX = building.x
        val originalY = building.y
        try {
            val plan = planningRectResolvePlacements(
                grid = grid,
                validateCell = { cell ->
                    val canonical = periods.canonical(Offset(cell.x, cell.y))
                    val ok = ui.checkPlacementPosition(building, canonical.x, canonical.y, false, false, rangeUnit)
                    if (ok) PointF(canonical.x, canonical.y) else null
                },
                conflictsWithEarlier = { candidate, earlier ->
                    terrainEdgeCandidateOverlapsEarlierPlacement(
                        candidate = candidate,
                        current = earlier,
                        existing = existing,
                        building = building,
                        tileWidth = tileW,
                        tileHeight = tileH,
                        footprintLeft = footprint.left,
                        footprintTop = footprint.top,
                        footprintRight = footprint.right,
                        footprintBottom = footprint.bottom,
                    )
                },
                maxPlacements = MAX_PLANNING_RECT_PLACEMENTS,
            )

            if (drawPreview) {
                val tileWF = tileW.toFloat()
                val tileHF = tileH.toFloat()
                val outerWorld = planningRectOuterWorldRect(
                    anchorX = anchor.x,
                    anchorY = anchor.y,
                    dirX = grid.dirX,
                    dirY = grid.dirY,
                    cols = grid.cols,
                    rows = grid.rows,
                    stepX = stepX,
                    stepY = stepY,
                    originX = originX,
                    originY = originY,
                    tileWidth = tileWF,
                    tileHeight = tileHF,
                    footprintLeft = footprint.left,
                    footprintTop = footprint.top,
                    footprintRight = footprint.right,
                    footprintBottom = footprint.bottom,
                )
                drawWorldRect(engine, outerWorld, outlinePaint)

                for (cell in plan.valid) {
                    ui.checkPlacementPosition(building, cell.x, cell.y, true, false, rangeUnit)
                }
                for (cell in plan.blocked) {
                    val cellRect = planningRectCellWorldRect(
                        cell.x, cell.y, originX, originY, tileWF, tileHF,
                        footprint.left, footprint.top, footprint.right, footprint.bottom,
                    )
                    drawWorldRect(engine, cellRect, blockedFillPaint)
                    drawWorldRect(engine, cellRect, blockedPaint)
                }
                for (cell in plan.overLimit) {
                    val cellRect = planningRectCellWorldRect(
                        cell.x, cell.y, originX, originY, tileWF, tileHF,
                        footprint.left, footprint.top, footprint.right, footprint.bottom,
                    )
                    drawWorldRect(engine, cellRect, overLimitPaint)
                }

                val label = planningRectCountLabel(plan.cols, plan.rows, plan.valid.size, plan.totalCells)
                val textSize = 18f * engine.dipScale.coerceAtLeast(1f)
                countTextPaint.textSize = textSize
                countTextShadowPaint.textSize = textSize
                val screenX = ((endX - engine.cameraRenderX) * engine.zoomScale)
                    .coerceIn(textSize * 2f, maxOf(textSize * 2f, engine.gameAreaWidth - textSize * 2f))
                val screenY = ((endY - engine.cameraRenderY) * engine.zoomScale - textSize)
                    .coerceIn(textSize, maxOf(textSize, engine.screenHeight - textSize))
                engine.graphics.drawText(label, screenX + 1.5f, screenY + 1.5f, countTextShadowPaint)
                engine.graphics.drawText(label, screenX, screenY, countTextPaint)
            } else if (positions != null) {
                @Suppress("UNCHECKED_CAST")
                (positions as ArrayList<PointF>).addAll(plan.valid)
            }
            return true
        } finally {
            building.x = originalX
            building.y = originalY
        }
    }

    private fun snapWorldPoint(
        map: com.corrodinggames.rts.game.map.Map,
        worldX: Float,
        worldY: Float,
        originX: Float,
        originY: Float,
        tileW: Int,
        tileH: Int,
        connectedPeriodsActive: Boolean,
    ): PointF {
        if (connectedPeriodsActive) {
            val snappedX = floor(worldX / tileW) * tileW
            val snappedY = floor(worldY / tileH) * tileH
            return PointF(snappedX + originX, snappedY + originY)
        }
        map.snapToTile(worldX, worldY)
        return PointF(map.fogRevealTileX + originX, map.fogRevealTileY + originY)
    }

    private fun drawWorldRect(engine: GameEngine, rect: BuildingPlanningScreenRect, paint: Paint) {
        val scale = engine.zoomScale.takeIf { it > 0f && it.isFinite() } ?: 1f
        val left = ((rect.left - engine.cameraRenderX) * scale).toInt()
        val top = ((rect.top - engine.cameraRenderY) * scale).toInt()
        val right = ((rect.right - engine.cameraRenderX) * scale).toInt()
        val bottom = ((rect.bottom - engine.cameraRenderY) * scale).toInt()
        if (right <= left || bottom <= top) return
        engine.graphics.drawRectAlt(Rect(left, top, right, bottom), paint)
    }
}
