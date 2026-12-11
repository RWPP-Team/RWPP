/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.mixin.building

import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import androidx.compose.ui.geometry.Offset
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwpp.game.building.*
import io.github.rwpp.game.camera.connectedMapPeriods
import io.github.rwpp.logic.GameVisualSettings
import kim.der.relaycn.asm.api.annotation.*
import com.corrodinggames.rts.game.units.Unit as GameUnit

private fun terrainEdgeBuildingEnabled(): Boolean = GameVisualSettings.get()?.terrainEdgeBuilding == true

private val placementCountPaint by lazy {
    Paint().apply {
        isAntiAlias = true
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
    }
}

private const val FIND_PLACEMENTS =
    "com/corrodinggames/rts/gameFramework/gui/InterfaceEngine.findPlacementPositionsAlongLine(" +
            "Lcom/corrodinggames/rts/game/units/OrderableUnit;FFFFZLjava/util/ArrayList;Lcom/corrodinggames/rts/game/units/Unit;)V"

private fun placeAlongTerrainEdge(
    self: Any,
    building: OrderableUnit,
    startX: Float,
    startY: Float,
    endX: Float,
    endY: Float,
    drawPreview: Boolean,
    positions: ArrayList<*>?,
    rangeUnit: GameUnit?,
    original: Operation<kotlin.Unit>,
) {
    val engine = GameEngine.getInstance()
    val periods = connectedMapPeriods(engine)
    val end = periods.imageNear(Offset(endX, endY), placementPointerWorld(engine))
    if (BuildingPlanningController.isRectBuildActive()) {
        val ui = self as? com.corrodinggames.rts.gameFramework.gui.InterfaceEngine
        if (ui != null && PlanningRectBuild.execute(ui, building, startX, startY, end.x, end.y, drawPreview, positions, rangeUnit)) {
            return
        }
    }
    val aligned = if (terrainEdgeBuildingEnabled()) {
        TerrainEdgeBuildAlignment.samples(engine, building, startX, startY, end.x, end.y)
    } else null
    if (aligned == null) {
        original.call(self, building, startX, startY, end.x, end.y, drawPreview, positions, rangeUnit)
    } else {
        val map = engine.map
        val footprint = building.constructionFootprint
        if (map == null || footprint == null) {
            original.call(self, building, startX, startY, end.x, end.y, drawPreview, positions, rangeUnit)
            return
        }

        val candidates = ArrayList<PointF>(MAX_NATIVE_PLACEMENTS)
        val existing = positions?.filterIsInstance<PointF>() ?: emptyList()
        val nativeCandidateBuffer = ArrayList<PointF>(1)
        val (candidateRangeUnit, previewRangeUnit) = terrainEdgeNativeRangeUnits(rangeUnit)
        val originalBuildingX = building.x
        val originalBuildingY = building.y
        fun callNative(
            startX: Float,
            startY: Float,
            endX: Float,
            endY: Float,
            draw: Boolean,
            output: ArrayList<*>?,
            unit: GameUnit?,
        ) {
            try {
                original.call(self, building, startX, startY, endX, endY, draw, output, unit)
            } finally {
                // The native method exits before restoring the unit position when it reaches 29.
                building.x = originalBuildingX
                building.y = originalBuildingY
            }
        }

        val originX = building.minimapOriginX
        val originY = building.minimapOriginY
        val resolved = terrainEdgeResolveNativeSamples(
            samples = aligned.points,
            dragAngleDegrees = aligned.dragAngleDegrees,
            gridStep = aligned.gridStep,
            validateNativePlacement = { point ->
                nativeCandidateBuffer.clear()
                val tile = periods.canonical(Offset(point.x - originX, point.y - originY))
                // Native findPlacementPositionsAlongLine delegates to checkPlacementPosition,
                // which applies canPlaceAt, Blueprint conflicts, fog, footprint and builder range.
                callNative(
                    tile.x, tile.y, tile.x, tile.y,
                    false, nativeCandidateBuffer, candidateRangeUnit,
                )
                nativeCandidateBuffer.firstOrNull()?.let { PointF(it.x, it.y) }
            },
            conflictsWithEarlierDragPlacement = { point, earlierInThisDrag ->
                terrainEdgeCandidateOverlapsEarlierPlacement(
                    point, earlierInThisDrag, existing, building, map.tileWidth, map.tileHeight,
                    footprint.left, footprint.top, footprint.right, footprint.bottom,
                )
            },
            maxPlacements = MAX_NATIVE_PLACEMENTS,
        )
        candidates.addAll(resolved)

        if (drawPreview) {
            // Render precisely the same native-validated points that release will enqueue.
            for (candidate in candidates) {
                val x = candidate.x - building.minimapOriginX
                val y = candidate.y - building.minimapOriginY
                callNative(x, y, x, y, true, null, previewRangeUnit)
            }
            val paint = placementCountPaint
            paint.textSize = 18f * engine.dipScale
            val x = ((end.x - engine.cameraRenderX) * engine.zoomScale)
                .coerceIn(paint.textSize, maxOf(paint.textSize, engine.gameAreaWidth - paint.textSize))
            val y = ((end.y - engine.cameraRenderY) * engine.zoomScale - paint.textSize)
                .coerceIn(paint.textSize, maxOf(paint.textSize, engine.screenHeight - paint.textSize))
            engine.graphics.drawText(candidates.size.toString(), x, y, paint)
        }
        if (!drawPreview && positions != null) {
            @Suppress("UNCHECKED_CAST")
            (positions as ArrayList<PointF>).addAll(candidates)
        }
    }
}

private const val MAX_NATIVE_PLACEMENTS = TERRAIN_EDGE_MAX_NATIVE_PLACEMENTS

/** Higher priority consumes command-candidate ordinal 1 before the preview wrapper is applied. */
@AsmMixin("com/corrodinggames/rts/gameFramework/gui/InterfaceEngine", priority = 1100)
object AeroTerrainEdgeBuildingCommandMixin {
    @WrapOperation(
        method = HANDLE_BUILDING_PLACEMENT,
        ordinal = 1,
        at = At(InjectionPoint.INVOKE, target = FIND_PLACEMENTS),
        require = 1,
    )
    fun candidatesAlongTerrainEdge(
        self: Any,
        building: OrderableUnit,
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        drawPreview: Boolean,
        positions: ArrayList<*>?,
        rangeUnit: GameUnit?,
        original: Operation<kotlin.Unit>,
    ) = placeAlongTerrainEdge(
        self, building, startX, startY, endX, endY, drawPreview, positions, rangeUnit, original
    )
}

/** Applied after the command wrapper, so ordinal 0 remains the native preview call. */
@AsmMixin("com/corrodinggames/rts/gameFramework/gui/InterfaceEngine", priority = 1000)
object AeroTerrainEdgeBuildingPreviewMixin {
    @WrapOperation(
        method = HANDLE_BUILDING_PLACEMENT,
        ordinal = 0,
        at = At(InjectionPoint.INVOKE, target = FIND_PLACEMENTS),
        require = 1,
    )
    fun previewAlongTerrainEdge(
        self: Any,
        building: OrderableUnit,
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        drawPreview: Boolean,
        positions: ArrayList<*>?,
        rangeUnit: GameUnit?,
        original: Operation<kotlin.Unit>,
    ) = placeAlongTerrainEdge(
        self, building, startX, startY, endX, endY, drawPreview, positions, rangeUnit, original
    )
}
