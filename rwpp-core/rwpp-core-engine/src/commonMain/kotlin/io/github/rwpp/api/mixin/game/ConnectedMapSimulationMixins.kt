/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.api.mixin.game

import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.game.Projectile
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.PassiveTargetCallback
import com.corrodinggames.rts.game.units.TurretPassiveTargetCallback
import com.corrodinggames.rts.game.units.search.UnitGeoIndex
import com.corrodinggames.rts.gameFramework.utility.UnitList
import io.github.rwpp.api.game.map.ConnectedMapSpatial
import io.github.rwpp.api.game.map.ConnectedMapProjectileView
import io.github.rwpp.api.game.map.MapEdges
import io.github.rwpp.api.game.map.NativeMapEdges
import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.At
import kim.der.relaycn.asm.api.annotation.CallbackInfo
import kim.der.relaycn.asm.api.annotation.InjectionPoint
import kim.der.relaycn.asm.api.annotation.ModifyVariable
import kim.der.relaycn.asm.api.annotation.Redirect
import com.corrodinggames.rts.game.map.Map as NativeMap

private const val DISTANCE = "com.corrodinggames.rts.gameFramework.CommonUtils.distanceSquared(FFFF)F"
private const val ANGLE = "com.corrodinggames.rts.gameFramework.CommonUtils.angleBetweenPoints(FFFF)F"
private const val UNIT = "Lcom/corrodinggames/rts/game/units/Unit;"
private const val ORDERABLE = "Lcom/corrodinggames/rts/game/units/OrderableUnit;"
private const val GEO_SEARCH = "(FFF${ORDERABLE}FLcom/corrodinggames/rts/game/units/search/UnitSearchRequest;)V"
private const val COLLECT_NEARBY = "com.corrodinggames.rts.game.units.search.UnitGeoIndex.collectUnitsNearRect(FFFLcom/corrodinggames/rts/gameFramework/utility/UnitList;)V"

@AsmMixin("com/corrodinggames/rts/game/units/custom/CustomUnit")
object ConnectedMapCustomTurretMixin {
    private const val TURRET = "Lcom/corrodinggames/rts/game/units/custom/Turret;"

    @Redirect(method = "checkTurretTargetPosition(${TURRET}IFFZ)Z", target = DISTANCE, require = 1)
    fun pointRange(x: Float, y: Float, toX: Float, toY: Float) = NativeMapEdges.distanceSquared(x, y, toX, toY)

    @Redirect(method = "canTurretTargetUnit(${TURRET}I${UNIT}ZZ)Z", target = DISTANCE, require = 1)
    fun targetRange(x: Float, y: Float, toX: Float, toY: Float) = NativeMapEdges.distanceSquared(x, y, toX, toY)

    @Redirect(method = "canTurretTargetUnit(${TURRET}I${UNIT}ZZ)Z", target = ANGLE, require = 1)
    fun targetAngle(x: Float, y: Float, toX: Float, toY: Float) = NativeMapEdges.angle(x, y, toX, toY)
}

@AsmMixin("com/corrodinggames/rts/game/units/OrderableUnit")
object ConnectedMapUnitMixin {
    private const val WAYPOINT = "Lcom/corrodinggames/rts/game/units/Waypoint;"
    private const val MOVE_DIRECTIVE = "Lcom/corrodinggames/rts/game/units/MoveDirective;"

    @AsmInject(
        method = "updateWaypointMovement(Lcom/corrodinggames/rts/gameFramework/GameEngine;FLcom/corrodinggames/rts/game/units/Waypoint;Lcom/corrodinggames/rts/game/units/MoveDirective;)V",
        target = InjectionPoint.HEAD,
        require = 1,
    )
    fun steer(callback: CallbackInfo, receiver: Any) = NativeMapEdges.steerTowardSeam(receiver as OrderableUnit)

    @Redirect(method = "isTargetInRange(${UNIT})Z", target = DISTANCE, require = 1)
    fun range(x: Float, y: Float, toX: Float, toY: Float) = NativeMapEdges.distanceSquared(x, y, toX, toY)

    @Redirect(method = "canAttackUnit(${UNIT}Z)Z", target = DISTANCE, require = 1)
    fun pursuitRange(x: Float, y: Float, toX: Float, toY: Float) = NativeMapEdges.distanceSquared(x, y, toX, toY)

    @Redirect(method = "chaseAttackTarget(F${UNIT}Lcom/corrodinggames/rts/game/units/MoveDirective;Z)V", target = DISTANCE, require = 2)
    fun chaseRange(x: Float, y: Float, toX: Float, toY: Float) = NativeMapEdges.distanceSquared(x, y, toX, toY)

    @Redirect(method = "processBuildWaypoint(F${WAYPOINT}${MOVE_DIRECTIVE})V", target = DISTANCE, require = 1)
    fun buildRange(x: Float, y: Float, toX: Float, toY: Float) = NativeMapEdges.distanceSquared(x, y, toX, toY)

    // Construction becomes a repair waypoint as soon as the foundation is laid.
    @Redirect(method = "processRepairReclaimWaypoint(F${WAYPOINT}${MOVE_DIRECTIVE})V", target = DISTANCE, require = 3)
    fun repairRange(x: Float, y: Float, toX: Float, toY: Float) = NativeMapEdges.distanceSquared(x, y, toX, toY)

    @Redirect(method = "aimAt(FFF)F", target = ANGLE, require = 2)
    fun pointAim(x: Float, y: Float, toX: Float, toY: Float) = NativeMapEdges.angle(x, y, toX, toY)

    @Redirect(method = "updateTurretFiring(Lcom/corrodinggames/rts/gameFramework/GameEngine;F)V", target = DISTANCE, require = 1)
    fun firingRange(x: Float, y: Float, toX: Float, toY: Float) = NativeMapEdges.distanceSquared(x, y, toX, toY)

    @Redirect(method = "updateTurretFiring(Lcom/corrodinggames/rts/gameFramework/GameEngine;F)V", target = ANGLE, require = 1)
    fun aim(x: Float, y: Float, toX: Float, toY: Float) = NativeMapEdges.angle(x, y, toX, toY)

    @Redirect(method = "updateAllCollisions(F)V", target = COLLECT_NEARBY, require = 1)
    fun collisionCandidates(index: Any, x: Float, y: Float, radius: Float, targets: Any) =
        ConnectedMapSpatial.collectNearby(index as UnitGeoIndex, x, y, radius, targets as UnitList)

    @Redirect(method = "resolveUnitCollision(${UNIT}FZ)V", target = DISTANCE, require = 1)
    fun collisionDistance(x: Float, y: Float, toX: Float, toY: Float) = NativeMapEdges.distanceSquared(x, y, toX, toY)

    @Redirect(method = "resolveUnitCollision(${UNIT}FZ)V", target = ANGLE, require = 1)
    fun collisionDirection(x: Float, y: Float, toX: Float, toY: Float) = NativeMapEdges.angle(x, y, toX, toY)
}

@AsmMixin("com/corrodinggames/rts/game/units/PassiveTargetCallback")
object ConnectedMapTargetMixin {
    @Redirect(method = "callback(${ORDERABLE}F${UNIT})V", target = DISTANCE, require = 1)
    fun range(x: Float, y: Float, toX: Float, toY: Float) = NativeMapEdges.distanceSquared(x, y, toX, toY)
}

@AsmMixin("com/corrodinggames/rts/game/units/TurretPassiveTargetCallback")
object ConnectedMapTurretTargetMixin {
    @Redirect(method = "callback(${ORDERABLE}F${UNIT})V", target = DISTANCE, require = 1)
    fun range(x: Float, y: Float, toX: Float, toY: Float) = NativeMapEdges.distanceSquared(x, y, toX, toY)
}

@AsmMixin("com/corrodinggames/rts/game/units/search/UnitGeoIndex")
object ConnectedMapSearchMixin {
    @AsmInject(method = "searchUnitsInRadius$GEO_SEARCH", target = InjectionPoint.HEAD, cancellable = true, require = 1)
    fun search(callback: CallbackInfo, receiver: Any, x: Float, y: Float, radius: Float, unit: Any?, delta: Float, request: Any?) {
        // Native point queries can have no source unit. Only unit-driven targeting wraps.
        if (unit is OrderableUnit && (request is PassiveTargetCallback || request is TurretPassiveTargetCallback) &&
            ConnectedMapSpatial.search(receiver as UnitGeoIndex, x, y, radius, unit, delta, request)
        ) callback.cancel()
    }
}

@AsmMixin("com/corrodinggames/rts/game/Projectile")
object ConnectedMapProjectileMixin {
    @Redirect(method = "update(F)V", target = DISTANCE, require = 1)
    fun range(x: Float, y: Float, toX: Float, toY: Float) = NativeMapEdges.distanceSquared(x, y, toX, toY)

    @Redirect(method = "update(F)V", target = ANGLE, require = 1)
    fun heading(x: Float, y: Float, toX: Float, toY: Float) = NativeMapEdges.angle(x, y, toX, toY)

    @Redirect(method = "tryAreaDamageUnit(${UNIT}FF)V", target = DISTANCE, require = 1)
    fun splashRange(x: Float, y: Float, toX: Float, toY: Float) = NativeMapEdges.distanceSquared(x, y, toX, toY)

    @Redirect(method = "applyAreaDamage(F)V",
        target = COLLECT_NEARBY,
        require = 1,
    )
    fun splashTargets(index: Any, x: Float, y: Float, radius: Float, targets: Any) =
        ConnectedMapSpatial.collectNearby(index as UnitGeoIndex, x, y, radius, targets as UnitList)

    @AsmInject(method = "draw(F)Z", target = InjectionPoint.HEAD, require = 1)
    fun beginBeam(callback: CallbackInfo, receiver: Any) = ConnectedMapProjectileView.begin(receiver as Projectile)

    @AsmInject(method = "draw(F)Z", target = InjectionPoint.RETURN, require = 1)
    fun endBeam(callback: CallbackInfo) = ConnectedMapProjectileView.end()

    @ModifyVariable(method = "draw(F)Z", at = At(InjectionPoint.STORE), index = 5, require = 1, allow = 1)
    fun beamStartX(x: Float): Float = if (NativeMapEdges.edges == MapEdges.Closed) x else ConnectedMapProjectileView.sourceX(x)

    @ModifyVariable(method = "draw(F)Z", at = At(InjectionPoint.STORE), index = 6, require = 1, allow = 1)
    fun beamStartY(y: Float): Float = if (NativeMapEdges.edges == MapEdges.Closed) y else ConnectedMapProjectileView.sourceY(y)

    @ModifyVariable(method = "draw(F)Z", at = At(InjectionPoint.STORE), index = 7, require = 2, allow = 2)
    fun beamEndX(x: Float): Float = if (NativeMapEdges.edges == MapEdges.Closed) x else ConnectedMapProjectileView.targetX(x)

    @ModifyVariable(method = "draw(F)Z", at = At(InjectionPoint.STORE), index = 8, require = 2, allow = 2)
    fun beamEndY(y: Float): Float = if (NativeMapEdges.edges == MapEdges.Closed) y else ConnectedMapProjectileView.targetY(y)
}

@AsmMixin("com/corrodinggames/rts/game/map/Map")
object ConnectedMapFogMixin {
    @Redirect(method = "revealFogForTeams(FFILcom/corrodinggames/rts/game/Team;Z)V",
        target = "com.corrodinggames.rts.game.map.Map.revealFogForTeam(FFILcom/corrodinggames/rts/game/Team;Z)V",
        require = 2,
    )
    fun reveal(map: Any, x: Float, y: Float, radius: Int, team: Any?, soft: Boolean) {
        if (team is Team) ConnectedMapSpatial.revealFog(map as NativeMap, x, y, radius, team, soft)
    }
}

