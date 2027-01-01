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
import kim.der.relaycn.asm.api.annotation.CallbackInfo
import kim.der.relaycn.asm.api.annotation.InjectionPoint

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

    // Both vanilla call sites stay available to other mods. The point helper delegates
    // to turnBodyTowards, so a single hook can handle either path.
    private val steering = ThreadLocal.withInitial { ReverseSteeringScope() }

    @JvmStatic
    @AsmInject(method = UPDATE_MOVE_THROTTLE, target = InjectionPoint.HEAD, require = 1)
    fun beginThrottle(self: Any, delta: Float, directive: Any?, waypoint: Any?) =
        steering.get().enter(self, waypoint is Waypoint && ReverseMoveProtocol.isReverseMoveWaypoint(waypoint))

    @JvmStatic
    @AsmInject(method = UPDATE_QUEUE_FOLLOW, target = InjectionPoint.HEAD, require = 1)
    fun beginFollow(self: Any, delta: Float, node: Any?, directive: Any?, waypoint: Any?) =
        steering.get().enter(self, waypoint is Waypoint && ReverseMoveProtocol.isReverseMoveWaypoint(waypoint))

    @JvmStatic
    @AsmInject(method = UPDATE_MOVE_THROTTLE, target = InjectionPoint.RETURN, require = 1)
    fun endThrottle() = steering.get().leave()

    @JvmStatic
    @AsmInject(method = UPDATE_QUEUE_FOLLOW, target = InjectionPoint.RETURN, require = 1)
    fun endFollow() = steering.get().leave()

    @JvmStatic
    @AsmInject(method = "turnBodyTowards(FFZZ)F", target = InjectionPoint.HEAD, cancellable = true, require = 1)
    fun steerReverseMove(callback: CallbackInfo, self: Any, delta: Float, angle: Float) {
        if (!steering.get().consume(self)) return
        val unit = self as OrderableUnit
        if (ReverseMoveProtocol.isForcedReverseAllowedInSession(GameEngine.getInstance()) &&
            ReverseMoveProtocol.canUnitForcedReverse(unit)
        ) callback.setReturnValue(ReverseMoveProtocol.turnBodyForForcedReverse(unit, delta, angle))
    }
}

// A redirected turn can itself update a different unit. Keep the outer scope intact,
// and consume its marker before re-entering the vanilla virtual turn method.
internal class ReverseSteeringScope {
    private var units = arrayOfNulls<Any>(2)
    private var depth = 0

    fun enter(unit: Any, reverse: Boolean) {
        if (depth == units.size) units = units.copyOf(depth * 2)
        units[depth++] = if (reverse) unit else null
    }

    fun consume(unit: Any): Boolean {
        if (depth == 0 || units[depth - 1] !== unit) return false
        units[depth - 1] = null
        return true
    }

    fun leave() {
        units[--depth] = null
    }
}
