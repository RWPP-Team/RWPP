/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "ktlint:standard:filename")

package io.github.rwpp.api.aoi.client.rwml

import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.Waypoint
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.CommonUtils
import io.github.rwpp.api.game.impl.RwppRoomProtocol
import io.github.rwpp.api.aoi.rwml.AuthoritativePaths
import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.CallbackInfo
import kim.der.relaycn.asm.api.annotation.InjectionPoint
import kim.der.relaycn.asm.api.annotation.Redirect

@AsmMixin("com/corrodinggames/rts/game/units/OrderableUnit")
object ClientGroupPathMixin {
    // Both sides of a contact use the same completion rule. Leave the native push intact.
    @Redirect(
        method = "resolveUnitCollision(Lcom/corrodinggames/rts/game/units/Unit;FZ)V",
        target = "com.corrodinggames.rts.game.units.OrderableUnit.popWaypoint()V",
        require = 2,
    )
    fun completeOnContact(self: Any) {
        val unit = self as OrderableUnit
        if (!RwppRoomProtocol.movementOptions.exclusive || RoomNavigation.canFinishOnContact(unit)) {
            unit.popWaypoint()
        }
    }

    private const val MOVEMENT = "updateWaypointMovement(Lcom/corrodinggames/rts/gameFramework/GameEngine;FLcom/corrodinggames/rts/game/units/Waypoint;Lcom/corrodinggames/rts/game/units/MoveDirective;)V"

    @JvmStatic
    @AsmInject(method = MOVEMENT, target = InjectionPoint.HEAD, require = 1)
    fun guide(callback: CallbackInfo, self: Any, engine: Any, delta: Float, waypoint: Any?, directive: Any?) {
        if (RwppRoomProtocol.movementOptions.exclusive) {
            RoomNavigation.guide(engine as GameEngine, self as OrderableUnit, waypoint as? Waypoint)
        }
    }

    // Redirect only the travel heading. Native target selection, range checks,
    // waypoint completion and turret aiming still use their original inputs.
    @Redirect(
        method = "updateMoveThrottle(FLcom/corrodinggames/rts/game/units/MoveDirective;Lcom/corrodinggames/rts/game/units/Waypoint;Z)V",
        target = "com.corrodinggames.rts.gameFramework.CommonUtils.angleBetweenPoints(FFFF)F",
        require = 1,
    )
    fun travelAngle(x: Float, y: Float, tx: Float, ty: Float): Float =
        if (RwppRoomProtocol.movementOptions.exclusive) RoomNavigation.travelAngle(x, y, tx, ty)
        else CommonUtils.angleBetweenPoints(x, y, tx, ty)

    @JvmStatic
    @AsmInject(method = MOVEMENT, target = InjectionPoint.TAIL, require = 1)
    fun ease(callback: CallbackInfo, self: Any) {
        if (RwppRoomProtocol.movementOptions.exclusive) RoomNavigation.ease(self as OrderableUnit)
    }

    private const val APPLY_PATH = "applyPendingPath(Lcom/corrodinggames/rts/gameFramework/GameEngine;)V"
    @JvmStatic
    @AsmInject(
        method = APPLY_PATH,
        target = InjectionPoint.HEAD,
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun gateUncommittedPath(callback: CallbackInfo, self: Any, engine: Any) {
        if (SessionMode.aoi && CommittedPaths.active) {
            if (CommittedPaths.intercept(self as OrderableUnit)) callback.cancel()
        } else if (SessionMode.nativeHost && !AuthoritativePaths.gate(self as OrderableUnit)) {
            callback.cancel()
        }
    }

    @JvmStatic
    @AsmInject(method = APPLY_PATH, target = InjectionPoint.TAIL, require = 1, allow = 1)
    fun captureHostPath(self: Any) {
        if (SessionMode.nativeHost) AuthoritativePaths.consumed(self as OrderableUnit)
    }
}
