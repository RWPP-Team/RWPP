/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("CAST_NEVER_SUCCEEDS")

package io.github.rwpp.api.game.impl

import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.Waypoint
import com.corrodinggames.rts.game.units.WaypointType
import com.corrodinggames.rts.game.units.actions.ActionId
import com.corrodinggames.rts.gameFramework.CommandControllerCommand
import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwpp.api.aoi.api.runtime.ProtectedSessionBridge
import io.github.rwpp.api.appKoin
import io.github.rwpp.api.game.Game

/** Package-private `Waypoint.actionId` accessor attached by [io.github.rwpp.api.mixin.game.WaypointActionIdAccessorMixin]. */
interface NativeWaypointActionIdAccess {
    fun rwppWaypointActionId(): ActionId?
    fun rwppSetWaypointActionId(value: ActionId?)
}

/**
 * Shared protocol and simulation rules for forced reverse movement across single-player,
 * exclusive RWPP vanilla-lockstep rooms, replays, and AOI protected rooms.
 *
 * Uses `Waypoint.actionId` on `WaypointType.move` waypoints (unused by vanilla move execution,
 * yet natively serialized by `Waypoint.write/read`, copied by `Waypoint.copyFrom`, and cleared
 * by `Waypoint.resetToMove`) so savegames, replays, lockstep packets, and AOI checkpoints stay
 * stream-compatible without adding custom wire framing to native classes.
 */
object ReverseMoveProtocol {
    const val WAYPOINT_MARKER_ID = "rwpp:reverse_move"
    val WAYPOINT_MARKER: ActionId = ActionId.getOrCreate(WAYPOINT_MARKER_ID)
    private const val MIN_REVERSE_SPEED_PERCENTAGE = 0.01f

    fun isReverseMoveWaypoint(waypoint: Waypoint?): Boolean {
        if (waypoint == null || waypoint.type != WaypointType.move) return false
        return (waypoint as? NativeWaypointActionIdAccess)?.rwppWaypointActionId() === WAYPOINT_MARKER
    }

    /** Rejects forged or unexpected `actionId` values attached to ordinary move waypoints. */
    fun hasUnknownMoveActionId(waypoint: Waypoint?): Boolean {
        if (waypoint == null || waypoint.type != WaypointType.move) return false
        val id = (waypoint as? NativeWaypointActionIdAccess)?.rwppWaypointActionId() ?: return false
        return id !== WAYPOINT_MARKER
    }

    fun markReverseMoveWaypoint(waypoint: Waypoint?) {
        if (waypoint == null || waypoint.type != WaypointType.move) return
        (waypoint as? NativeWaypointActionIdAccess)?.rwppSetWaypointActionId(WAYPOINT_MARKER)
    }

    fun setReverseMoveWaypoint(command: CommandControllerCommand, x: Float, y: Float) {
        command.setMoveWaypoint(x, y)
        markReverseMoveWaypoint(command.waypoint)
    }

    /**
     * Forced reverse simulation is active in single-player, replays, AOI protected rooms, and
     * RWPP exclusive lockstep rooms (where all peers share the matching protocol version).
     * Mixed multiplayer rooms with unmodded vanilla clients return false so lockstep stays 100% synced.
     */
    fun isForcedReverseAllowedInSession(engine: GameEngine?): Boolean {
        if (engine == null) return false
        if (engine.replayEngine?.isPlayingReplay == true) return true
        val network = engine.networkEngine ?: return true
        if (!network.networked || network.singlePlayerServer) return true
        val bridge = ProtectedSessionBridge.current
        if (bridge.nativeHost || bridge.nativeGuest) return true
        return runCatching { appKoin.get<Game>().gameRoom.rwppOptions.value.exclusive }.getOrDefault(false)
    }

    fun canUnitForcedReverse(unit: OrderableUnit): Boolean =
        !unit.isMoveIgnoringBody && unit.reverseSpeedPercentage > MIN_REVERSE_SPEED_PERCENTAGE

    /**
     * Forces the unit into reversing state and aligns its rear toward [targetAngle] (nose toward
     * `targetAngle + 180°`) using the unit's native turn-rate and turn-acceleration physics.
     */
    fun turnBodyForForcedReverse(unit: OrderableUnit, delta: Float, targetAngle: Float): Float {
        if (!unit.reversing) {
            unit.setAllTurretIdleHoldTime(25)
            unit.reversing = true
        }
        val error = unit.turnBodyTowards(delta, targetAngle + 180f, false, false)
        unit.moveHeading = targetAngle
        return error
    }
}
