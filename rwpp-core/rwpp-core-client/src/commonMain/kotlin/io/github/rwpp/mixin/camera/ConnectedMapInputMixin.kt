/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.mixin.camera

import android.graphics.RectF
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.CommonUtils
import io.github.rwpp.game.camera.connectedMapPeriods
import io.github.rwpp.game.camera.ConnectedMapPeriods
import io.github.rwpp.game.camera.shortestMapDelta
import io.github.rwpp.game.camera.roomMapEdges
import io.github.rwpp.game.camera.wrapMapPosition
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.CallbackInfo
import kim.der.relaycn.asm.api.annotation.At
import kim.der.relaycn.asm.api.annotation.InjectionPoint
import kim.der.relaycn.asm.api.annotation.ModifyVariable
import kim.der.relaycn.asm.api.annotation.Redirect
import kim.der.relaycn.asm.api.annotation.WrapOperation
import kim.der.relaycn.asm.api.annotation.Operation
import kim.der.relaycn.asm.api.annotation.AddInterface
import kim.der.relaycn.asm.api.annotation.Accessor

@AsmMixin("com/corrodinggames/rts/gameFramework/gui/InterfaceEngine")
object ConnectedMapInputMixin {
    private const val DISTANCE = "com.corrodinggames.rts.gameFramework.CommonUtils.distanceSquared(FFFF)F"
    private val hitPeriods = ThreadLocal<ConnectedMapPeriods>()

    private const val PICK = "getUnitAtPosition(FFZ)Lcom/corrodinggames/rts/game/units/Unit;"
    private const val CIRCLE = "selectUnitsInCircle(FFF)V"

    @AsmInject(method = PICK, target = InjectionPoint.HEAD, require = 1)
    fun beginPick(callback: CallbackInfo) = beginHitTest()

    @AsmInject(method = PICK, target = InjectionPoint.RETURN, require = 1)
    fun endPick(callback: CallbackInfo) = hitPeriods.remove()

    @AsmInject(method = CIRCLE, target = InjectionPoint.HEAD, require = 1)
    fun beginCircle(callback: CallbackInfo) = beginHitTest()

    @AsmInject(method = CIRCLE, target = InjectionPoint.RETURN, require = 1)
    fun endCircle(callback: CallbackInfo) = hitPeriods.remove()

    private fun beginHitTest() {
        hitPeriods.set(GameEngine.getInstance()?.let(::connectedMapPeriods)?.takeIf(ConnectedMapPeriods::active))
    }

    @Redirect(method = PICK, target = DISTANCE, require = 1)
    fun hitDistance(x: Float, y: Float, unitX: Float, unitY: Float): Float {
        val periods = hitPeriods.get() ?: return CommonUtils.distanceSquared(x, y, unitX, unitY)
        val dx = shortestMapDelta(unitX - x, periods.x)
        val dy = shortestMapDelta(unitY - y, periods.y)
        return dx * dx + dy * dy
    }

    @Redirect(method = CIRCLE, target = DISTANCE, require = 1)
    fun circleDistance(x: Float, y: Float, unitX: Float, unitY: Float) = hitDistance(x, y, unitX, unitY)
    @WrapOperation(method = "update(F)V", at = At(InjectionPoint.INVOKE,
        target = "com/corrodinggames/rts/gameFramework/GameEngine.clampCamera()V"), require = 1)
    @Suppress("CAST_NEVER_SUCCEEDS") // RWML attaches ConnectedMapDragAccess during transformation.
    fun clampEdgeScroll(engine: GameEngine, original: Operation<Unit>) {
        val periods = connectedMapPeriods(engine)
        val attemptedX = engine.cameraWorldX
        val attemptedY = engine.cameraWorldY
        original.call(engine)
        val dx = if (periods.x > 0f) engine.cameraWorldX - attemptedX else 0f
        val dy = if (periods.y > 0f) engine.cameraWorldY - attemptedY else 0f
        if (dx != 0f || dy != 0f) {
            val rect = (engine.interfaceEngine.battleInterface as ConnectedMapDragAccess).selectionDragRect()
            // Native edge-scroll subtracts the camera delta from the start of the drag.
            // Cancel the full-period jump before it sees that delta.
            rect.left += dx * engine.zoomScale
            rect.top += dy * engine.zoomScale
        }
    }

    // Native handlePointerEvents computes the world coordinates once, then shares them with
    // selection, ground orders, and point-target special actions.
    @ModifyVariable(method = "handlePointerEvents(F)V", at = At(InjectionPoint.STORE), index = 4, require = 2, allow = 2)
    fun worldX(x: Float): Float {
        val engine = GameEngine.getInstance() ?: return x
        val map = engine.map ?: return x
        return if (roomMapEdges(engine).horizontal) wrapMapPosition(x, map.pixelWidth) else x
    }

    @ModifyVariable(method = "handlePointerEvents(F)V", at = At(InjectionPoint.STORE), index = 5, require = 2, allow = 2)
    fun worldY(y: Float): Float {
        val engine = GameEngine.getInstance() ?: return y
        val map = engine.map ?: return y
        return if (roomMapEdges(engine).vertical) wrapMapPosition(y, map.pixelHeight) else y
    }
}

interface ConnectedMapDragAccess {
    fun selectionDragRect(): RectF
}

@AsmMixin("com/corrodinggames/rts/gameFramework/gui/BattleInterface")
@AddInterface(interfaces = ["io/github/rwpp/mixin/camera/ConnectedMapDragAccess"])
object ConnectedMapDragSelectionMixin : ConnectedMapDragAccess {
    // BattleInterface scans on the game thread. Its private containment test is only called
    // after it converts the screen box to world coordinates, including on release.
    private var dragPeriods = ConnectedMapPeriods.Closed

    @Redirect(method = "handleDragSelection(F)V", target = "android.graphics.RectF.offset(FF)V", require = 1)
    fun offsetSelection(rect: RectF, dx: Float, dy: Float) {
        rect.offset(dx, dy)
        dragPeriods = connectedMapPeriods(GameEngine.getInstance())
    }

    @Accessor("dragSelectionRect")
    override fun selectionDragRect(): RectF = error("Replaced by ASM-Framework")

    @Redirect(
        method = "isUnitInDragSelection(Lcom/corrodinggames/rts/game/units/BaseUnit;)Z",
        target = "android.graphics.RectF.contains(FF)Z", require = 1,
    )
    fun containsUnit(rect: RectF, x: Float, y: Float): Boolean {
        if (rect.contains(x, y)) return true
        val periods = dragPeriods
        return periods.active && periods.contains(rect.left, rect.top, rect.right, rect.bottom, x, y)
    }
}
