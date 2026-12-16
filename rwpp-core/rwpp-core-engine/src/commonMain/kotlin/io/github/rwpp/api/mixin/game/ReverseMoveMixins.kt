/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.api.mixin.game

import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.Waypoint
import com.corrodinggames.rts.game.units.actions.ActionId
import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwpp.api.game.impl.NativeWaypointActionIdAccess
import io.github.rwpp.api.game.impl.ReverseMoveProtocol
import kim.der.relaycn.asm.api.annotation.Accessor
import kim.der.relaycn.asm.api.annotation.AddInterface
import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.At
import kim.der.relaycn.asm.api.annotation.CallbackInfo
import kim.der.relaycn.asm.api.annotation.InjectionPoint
import kim.der.relaycn.asm.api.annotation.Operation
import kim.der.relaycn.asm.api.annotation.WrapOperation

@AsmMixin("com/corrodinggames/rts/game/units/Waypoint")
@AddInterface(interfaces = ["io/github/rwpp/api/game/impl/NativeWaypointActionIdAccess"])
abstract class WaypointActionIdAccessorMixin : NativeWaypointActionIdAccess {
    @Accessor("actionId")
    abstract override fun rwppWaypointActionId(): ActionId?

    @Accessor("actionId")
    abstract override fun rwppSetWaypointActionId(value: ActionId?)
}

@AsmMixin("com/corrodinggames/rts/game/units/Waypoint")
object WaypointReverseMoveMixin {
    @AsmInject(
        method = "matches(Lcom/corrodinggames/rts/game/units/Waypoint;)Z",
        target = InjectionPoint.HEAD,
        cancellable = true,
        require = 1,
    )
    fun distinguishReverseMoveWaypoints(callback: CallbackInfo, self: Any, other: Any?) {
        val left = self as Waypoint
        val right = other as? Waypoint ?: return
        if (ReverseMoveProtocol.isReverseMoveWaypoint(left) != ReverseMoveProtocol.isReverseMoveWaypoint(right)) {
            callback.setReturnValue(false)
        }
    }
}

@AsmMixin("com/corrodinggames/rts/game/units/OrderableUnit")
object OrderableUnitReverseMoveMixin {
    private const val UPDATE_MOVE_THROTTLE =
        "updateMoveThrottle(FLcom/corrodinggames/rts/game/units/MoveDirective;Lcom/corrodinggames/rts/game/units/Waypoint;Z)V"
    private const val UPDATE_QUEUE_FOLLOW =
        "updateQueueFollow(FLcom/corrodinggames/rts/game/units/af;Lcom/corrodinggames/rts/game/units/MoveDirective;Lcom/corrodinggames/rts/game/units/Waypoint;)V"
    private const val TURN_BODY_TOWARDS =
        "com/corrodinggames/rts/game/units/OrderableUnit.turnBodyTowards(FFZZ)F"
    private const val TURN_BODY_TOWARDS_POINT =
        "com/corrodinggames/rts/game/units/OrderableUnit.turnBodyTowardsPoint(FF)F"

    private val forcedReverseActive = ThreadLocal<Boolean>()
    private val forcedReverseQueueFollow = ThreadLocal<Boolean>()

    @AsmInject(method = UPDATE_MOVE_THROTTLE, target = InjectionPoint.HEAD, require = 1)
    fun beginThrottleStep(
        callback: CallbackInfo,
        self: Any,
        delta: Float,
        directive: Any?,
        waypoint: Any?,
        canMove: Boolean,
    ) {
        val wp = waypoint as? Waypoint
        val active = wp != null &&
            ReverseMoveProtocol.isReverseMoveWaypoint(wp) &&
            ReverseMoveProtocol.isForcedReverseAllowedInSession(GameEngine.getInstance())
        if (active) forcedReverseActive.set(true) else forcedReverseActive.remove()
    }

    @AsmInject(method = UPDATE_MOVE_THROTTLE, target = InjectionPoint.RETURN, require = 1)
    fun endThrottleStep(callback: CallbackInfo) {
        forcedReverseActive.remove()
    }

    @WrapOperation(
        method = UPDATE_MOVE_THROTTLE,
        at = At(InjectionPoint.INVOKE, target = TURN_BODY_TOWARDS),
        require = 1,
    )
    fun steerReverseMove(
        unit: Any,
        delta: Float,
        targetAngle: Float,
        canSwitchReverse: Boolean,
        allowReverse: Boolean,
        original: Operation<Float>,
    ): Float {
        if (forcedReverseActive.get() == true) {
            val orderable = unit as OrderableUnit
            if (ReverseMoveProtocol.canUnitForcedReverse(orderable)) {
                return ReverseMoveProtocol.turnBodyForForcedReverse(orderable, delta, targetAngle)
            }
        }
        return original.call(unit, delta, targetAngle, canSwitchReverse, allowReverse)
    }

    @AsmInject(method = UPDATE_QUEUE_FOLLOW, target = InjectionPoint.HEAD, require = 1)
    fun beginQueueFollowStep(
        callback: CallbackInfo,
        self: Any,
        delta: Float,
        pathNode: Any?,
        directive: Any?,
        waypoint: Any?,
    ) {
        val wp = waypoint as? Waypoint
        val active = wp != null &&
            ReverseMoveProtocol.isReverseMoveWaypoint(wp) &&
            ReverseMoveProtocol.isForcedReverseAllowedInSession(GameEngine.getInstance())
        if (active) forcedReverseQueueFollow.set(true) else forcedReverseQueueFollow.remove()
    }

    @AsmInject(method = UPDATE_QUEUE_FOLLOW, target = InjectionPoint.RETURN, require = 1)
    fun endQueueFollowStep(callback: CallbackInfo) {
        forcedReverseQueueFollow.remove()
    }

    @WrapOperation(
        method = UPDATE_QUEUE_FOLLOW,
        at = At(InjectionPoint.INVOKE, target = TURN_BODY_TOWARDS_POINT),
        require = 1,
    )
    fun alignReverseQueueFollow(
        unit: Any,
        delta: Float,
        heading: Float,
        original: Operation<Float>,
    ): Float {
        if (forcedReverseQueueFollow.get() == true) {
            val orderable = unit as OrderableUnit
            if (ReverseMoveProtocol.canUnitForcedReverse(orderable)) {
                return ReverseMoveProtocol.turnBodyForForcedReverse(orderable, delta, heading)
            }
        }
        return original.call(unit, delta, heading)
    }
}
