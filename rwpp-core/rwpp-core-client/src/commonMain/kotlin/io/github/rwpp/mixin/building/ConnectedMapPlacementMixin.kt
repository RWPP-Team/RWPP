/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.mixin.building

import android.graphics.Paint
import androidx.compose.ui.geometry.Offset
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.gameFramework.CommonUtils
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.render.GraphicsEngine
import io.github.rwpp.game.camera.connectedMapPeriods
import io.github.rwpp.game.camera.shortestMapDelta
import kim.der.relaycn.asm.api.annotation.*
import com.corrodinggames.rts.game.map.Map as NativeMap

internal const val HANDLE_BUILDING_PLACEMENT = "handleBuildingPlacement(FFLandroid/graphics/Point;)V"
private const val ORDERABLE = "Lcom/corrodinggames/rts/game/units/OrderableUnit;"
private const val GAME_UNIT = "Lcom/corrodinggames/rts/game/units/Unit;"
private const val CHECK_PLACEMENT = "checkPlacementPosition(${ORDERABLE}FFZZ${GAME_UNIT})Z"
private const val FIND_PLACEMENTS = "findPlacementPositionsAlongLine(${ORDERABLE}FFFFZLjava/util/ArrayList;${GAME_UNIT})V"
private const val SNAP = "com.corrodinggames.rts.game.map.Map.snapToTile(FF)V"
private const val DISTANCE = "com.corrodinggames.rts.gameFramework.CommonUtils.distanceSquared(FFFF)F"

internal fun placementPointerWorld(engine: GameEngine) = Offset(
    engine.interfaceEngine.placingPointerX / engine.zoomScale + engine.cameraRenderX,
    engine.interfaceEngine.placingPointerY / engine.zoomScale + engine.cameraRenderY,
)

@AsmMixin("com/corrodinggames/rts/gameFramework/gui/InterfaceEngine")
object ConnectedMapPlacementMixin {
    @Redirect(method = HANDLE_BUILDING_PLACEMENT, target = SNAP, require = 1)
    fun snapPlacement(map: Any, x: Float, y: Float) {
        val point = connectedMapPeriods(GameEngine.getInstance()).canonical(Offset(x, y))
        (map as NativeMap).snapToTile(point.x, point.y)
    }

    // The first snap positions the start of the line in its visible copy. Only the
    // second snap (each sampled build site) should enter the canonical map here.
    @WrapOperation(
        method = FIND_PLACEMENTS,
        ordinal = 1,
        at = At(InjectionPoint.INVOKE, target = "com/corrodinggames/rts/game/map/Map.snapToTile(FF)V"),
        require = 1,
    )
    fun snapDragSite(map: Any, x: Float, y: Float, original: Operation<Unit>) {
        val point = connectedMapPeriods(GameEngine.getInstance()).canonical(Offset(x, y))
        original.call(map, point.x, point.y)
    }

    @Redirect(method = HANDLE_BUILDING_PLACEMENT, target = DISTANCE, require = 1)
    fun placementRange(x: Float, y: Float, targetX: Float, targetY: Float): Float {
        val periods = connectedMapPeriods(GameEngine.getInstance())
        if (!periods.active) return CommonUtils.distanceSquared(x, y, targetX, targetY)
        val dx = shortestMapDelta(targetX - x, periods.x)
        val dy = shortestMapDelta(targetY - y, periods.y)
        return dx * dx + dy * dy
    }

    @Redirect(method = CHECK_PLACEMENT, target = DISTANCE, require = 1)
    fun previewRange(x: Float, y: Float, targetX: Float, targetY: Float) =
        placementRange(x, y, targetX, targetY)

    @WrapOperation(
        method = CHECK_PLACEMENT,
        at = At(InjectionPoint.INVOKE, target = "com/corrodinggames/rts/game/units/OrderableUnit.PENDING_d_float(F)V"),
        require = 1,
    )
    fun positionGhost(building: OrderableUnit, delta: Float, original: Operation<Unit>) {
        val engine = GameEngine.getInstance()
        val periods = connectedMapPeriods(engine)
        if (periods.active && engine.interfaceEngine.activeSpecialAction != null) {
            val site = Offset(building.x, building.y)
            val visible = periods.imageNear(site, placementPointerWorld(engine))
            // Native checkPlacementPosition saves and restores this graphics transform.
            if (visible != site) engine.graphics.translate(visible.x - site.x, visible.y - site.y)
        }
        original.call(building, delta)
    }

    @WrapOperation(
        method = HANDLE_BUILDING_PLACEMENT,
        ordinal = -1,
        at = At(InjectionPoint.INVOKE, target =
            "com/corrodinggames/rts/gameFramework/render/GraphicsEngine.drawLine(FFFFLandroid/graphics/Paint;)V"),
        require = 2,
    )
    fun positionDragGuide(
        graphics: GraphicsEngine, endX: Float, endY: Float, startX: Float, startY: Float,
        paint: Paint, original: Operation<Unit>,
    ) {
        if (io.github.rwpp.game.building.BuildingPlanningController.isRectBuildActive()) return
        val engine = GameEngine.getInstance()
        val periods = connectedMapPeriods(engine)
        if (!periods.active) {
            original.call(graphics, endX, endY, startX, startY, paint)
            return
        }
        val zoom = engine.zoomScale
        val camera = Offset(engine.cameraRenderX, engine.cameraRenderY)
        val end = periods.imageNear(camera + Offset(endX, endY) / zoom, placementPointerWorld(engine))
        val screenEnd = (end - camera) * zoom
        original.call(graphics, screenEnd.x, screenEnd.y, startX, startY, paint)
    }
}
