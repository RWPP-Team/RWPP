/*
 * Copyright 2023-2026 RWPP contributors
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */
@file:Suppress("CAST_NEVER_SUCCEEDS")
package io.github.rwpp.api.aoi.client.rwml

import com.corrodinggames.rts.game.units.MovementType
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.Waypoint
import com.corrodinggames.rts.game.units.WaypointType
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.CommonUtils
import io.github.rwpp.api.aoi.accessor.OrderableUnitPathAccess
import io.github.rwpp.api.game.impl.ReverseMoveProtocol
import io.github.rwpp.api.game.impl.RwppRoomProtocol
import io.github.rwpp.api.game.map.MapEdges
import io.github.rwpp.api.game.map.NativeMapEdges
import kotlin.math.abs
import kotlin.math.sqrt
import com.corrodinggames.rts.game.units.Unit as GameUnit

// Quantize velocities without atan2. Boundaries may round to either sector,
// so include both boundary sectors in the conservative encounter mask below.
internal fun trafficSector(x: Float, y: Float): Int {
    val ax = abs(x)
    val ay = abs(y)
    val quadrant = if (ax >= ay) {
        if (ay <= ax * .41421356f) 0 else 1
    } else if (ax <= ay * .41421356f) 3 else 2
    val upper = if (x < 0f) 7 - quadrant else quadrant
    return if (y < 0f) 15 - upper else upper
}

// Steering responds to oncoming traffic (135..225 degrees) or a
// crossing from the right. The along/across test excludes angles >303°.
internal fun encounterMask(fx: Float, fy: Float): Int {
    val bits = 0x3ff shl (trafficSector(fx, fy) + 5)
    return (bits or (bits ushr 16)) and 0xffff
}

// Round the look-ahead point to the nearest 64-unit grid intersection.
// Its four adjacent cells cover at least 32 units in every direction.
internal fun trafficPivot(position: Float, forward: Float): Int =
    (position + forward * 32f + 32f).toInt() shr 6

// A quantized avoidance correction can alternate signs every tick even on
// a straight leg. Dampen only the last few degrees, using the simulated
// heading so no per-unit filter history is needed on rejoin or resync.
internal fun steadyTravelHeading(current: Float, requested: Float): Float {
    val delta = NativeMapEdges.offset(requested - current, 360f)
    val magnitude = abs(delta)
    if (magnitude >= 8f) return requested
    if (magnitude <= .3f) return current
    val gain = .3f + .7f * ((magnitude - 3f) / 5f).coerceAtLeast(0f)
    return current + delta * gain
}

internal fun travelOrder(type: WaypointType): Boolean = when (type) {
    WaypointType.move, WaypointType.attackMove, WaypointType.patrol, WaypointType.attack,
    WaypointType.guard, WaypointType.guardAt, WaypointType.follow, WaypointType.repair,
    WaypointType.build, WaypointType.reclaim, WaypointType.touchTarget, WaypointType.loadInto,
    WaypointType.loadUp, WaypointType.unloadAt -> true
    else -> false
}

/** Only called on the native simulation thread. No camera, visibility, wall clock or local input. */
internal object RoomNavigation {
    private const val MAX_CELLS = 512 * 512
    private const val MAX_CONNECTED_CELLS = 1_000_000 // JNI expansion limit
    private const val MAX_FIELDS = 6
    private const val EXPANSIONS_PER_TICK = 4096
    private val fields = ArrayList<RoomFlowField>(MAX_FIELDS)
    private val passages = ArrayList<Passage>()
    private var grid: WalkGrid? = null
    private var tick = -1
    private var budget = 0
    private var traffic: Traffic? = null
    private var easing: OrderableUnit? = null
    private var limit = 1f
    private val diagnostics = java.lang.Boolean.getBoolean("rwpp.navigation.log")
    private var guided = 0
    private var yielded = 0
    private var retained = 0
    private val lane = RoomFlowField.Lane()
    private var lanes = 0
    private var waits = 0
    private var predictions = 0
    private var regrouped = 0
    private var steering: OrderableUnit? = null
    private var useGuide = false
    private var inPassage = false
    private var rounding = false
    private var bends = 0
    private var deployed = 0
    private var guideX = 0f
    private var guideY = 0f
    private var encounters = 0
    private var formed = 0
    private val orderSamples = IntArray(WaypointType.values().size)

    // The original collision response completes a moving unit's order when it touches
    // ANY stopped member of its formation. That can propagate a stop back through a choke.
    fun canFinishOnContact(unit: OrderableUnit): Boolean {
        val options = RwppRoomProtocol.movementOptions
        val order = unit.currentWaypoint ?: return true
        if (options.aoiEnabled || SessionMode.visibilityRestricted ||
            (order.type != WaypointType.move && order.type != WaypointType.attackMove) || order.automatic || order.addedByAction ||
            ReverseMoveProtocol.isReverseMoveWaypoint(order) || unit.movementType != MovementType.LAND ||
            GameEngine.getInstance().replayEngine?.isPlayingReplay == true) return true
        val dx = unit.x - order.targetX
        val dy = unit.y - order.targetY
        val radius = maxOf(36f, unit.radius * (2f + 1.25f * sqrt(maxOf(1, unit.formationSlotCount.toInt()).toFloat())))
        // Building updates can discard the shared field while the last vehicles
        // are still moving. Arrival must not depend on the lifetime of that cache.
        val area = grid ?: return true
        val costs = GameEngine.getInstance().pathEngine?.costsLand ?: return true
        if (area.terrain !== costs.terrainCost || area.edges != options.mapEdges ||
            area.cell(order.targetX, order.targetY) < 0 || unit.radius !in 1f..area.tile.toFloat()) return true
        if (dx * dx + dy * dy <= radius * radius && area.clear(unit.x, unit.y, order.targetX, order.targetY)) return true
        if (diagnostics && ++retained % 500 == 1) println("RWPP navigation retained=$retained")
        return false
    }

    private var routingConnected = false

    fun guide(engine: GameEngine, unit: OrderableUnit, order: Waypoint?) {
        // Resolve the actual goal before any fallback can substitute a seam tile.
        // One HEAD hook owns both paths, independent of mixin registration order.
        routingConnected = false
        route(engine, unit, order)
        if (!routingConnected && NativeMapEdges.edges != MapEdges.Closed) NativeMapEdges.steerTowardSeam(unit)
    }

    private fun route(engine: GameEngine, unit: OrderableUnit, order: Waypoint?) {
        easing = null
        steering = null
        useGuide = false
        inPassage = false
        rounding = false
        if (order == null || !travelOrder(order.type)) return
        val options = RwppRoomProtocol.movementOptions
        if (!options.exclusive || options.aoiEnabled ||
            engine.replayEngine?.isPlayingReplay == true || SessionMode.visibilityRestricted ||
            order.automatic || order.addedByAction ||
            ReverseMoveProtocol.isReverseMoveWaypoint(order) || unit.currentWaypoint !== order ||
            unit.movementType != MovementType.LAND || unit.flowFieldFollower != null ||
            unit.directMoveSpeed != 0f || unit.moveSpeed <= 0f || !unit.canReceiveOrders()) return
        val connected = options.mapEdges != MapEdges.Closed
        val access = unit as? OrderableUnitPathAccess ?: return
        if (!access.mapMoveActive()) return
        val map = engine.map ?: return
        val tile = map.tileWidth
        if (tile !in 1..64 || tile != map.tileHeight || unit.radius !in 1f..tile.toFloat()) return
        val costs = engine.pathEngine?.costsLand ?: return
        val maxCells = if (connected) MAX_CONNECTED_CELLS else MAX_CELLS
        if (costs.width.toLong() * costs.height !in 1L..maxCells.toLong()) return
        val terrain = costs.terrainCost ?: return
        val buildings = costs.unitBlocked ?: return
        val previous = grid
        val now = engine.simulationTick
        if (terrain.size < costs.width * costs.height || buildings.size < costs.width * costs.height) return
        val area = if (previous == null || previous.terrain !== terrain || previous.width != costs.width ||
            previous.height != costs.height || previous.edges != options.mapEdges || now < tick || previous.tile != tile) {
            fields.clear()
            passages.clear()
            traffic = null
            budget = EXPANSIONS_PER_TICK
            WalkGrid(costs.width, costs.height, tile, terrain, buildings, options.mapEdges).also { grid = it }
        } else {
            val changed = previous.updateBuildings(buildings)
            if (changed != null) {
                var repaired = 0
                for (i in fields.lastIndex downTo 0) {
                    val f = fields[i]
                    if (!previous.open(f.goal / previous.height, f.goal % previous.height)) fields.removeAt(i)
                    else if (f.repair(changed)) repaired++
                }
                if (diagnostics) println("RWPP navigation changedBlocks=${changed.count { it }} repaired=$repaired fields=${fields.size} tick=$now")
            }
            previous
        }
        if (now != tick) {
            tick = now
            budget = EXPANSIONS_PER_TICK
            for (i in fields.lastIndex downTo 0) if (now - fields[i].lastUsed > 180) fields.removeAt(i)
            for (i in passages.lastIndex downTo 0) if (engine.gameTimeMillis - passages[i].lastUsed > 2000) passages.removeAt(i)
        }

        // Guard, patrol and attack-move can temporarily chase a different unit.
        // The native movement goal already includes the command's current intent.
        val gx = access.mapMoveX()
        val gy = access.mapMoveY()
        val start = area.cell(unit.x, unit.y)
        if (start < 0 || !gx.isFinite() || !gy.isFinite()) return
        val dxGoal = gx - unit.x
        val dyGoal = gy - unit.y
        // Attack-move can divert to a live target. Only the uninterrupted
        // travel leg may use the same path nodes as an ordinary move.
        val advance = order.type == WaypointType.attackMove && unit.attackTarget == null &&
            gx == order.targetX && gy == order.targetY
        val fixedMove = order.type == WaypointType.move || advance
        val distance2 = dxGoal * dxGoal + dyGoal * dyGoal
        if (!fixedMove && distance2 < tile * tile * 9f) return
        steering = unit
        if (!connected && access.veilPendingPath() != null && order.type == WaypointType.move) return
        var goal = area.cell(gx, gy)
        if (goal < 0 && !fixedMove && order.requiresTargetUnit()) {
            // A building's centre is impassable. Route to a walkable approach,
            // leaving the last stretch and interaction range to the engine.
            val step = tile / sqrt(distance2)
            for (n in 1..5) {
                goal = area.cell(gx - dxGoal * (step * n), gy - dyGoal * (step * n))
                if (goal >= 0) break
            }
        }
        if (goal < 0 || start == goal) return
        if (!connected && fixedMove && order.group == null && unit.queueLeader == null && unit.followerCount == 0 && unit.formationGroupId == 0) return
        val radius = minOf(unit.radius * .85f, tile * .45f)
        val team = unit.team?.teamId ?: return
        var field = fields.firstOrNull { it.goal == goal && it.team == team }
        val combat = order.type == WaypointType.attack || order.type == WaypointType.attackMove ||
            order.type == WaypointType.patrol || order.type == WaypointType.guard
        if (field == null) {
            // A clear straight line may still be longer than a wrapped route.
            // Bound total cached cells on large maps and don't evict a field
            // another formation was still using on the preceding tick.
            val capacity = minOf(MAX_FIELDS, MAX_FIELDS * MAX_CELLS / area.count)
            if (connected && fields.size >= capacity) {
                val oldest = fields.minBy { it.lastUsed }
                if (now - oldest.lastUsed > 1) fields.remove(oldest)
            }
            if (fields.size >= capacity ||
                !connected && (budget <= 0 || area.clear(unit.x, unit.y, area.x(goal), area.y(goal)))) {
                if (combat) deploy(unit, area, gx, gy, radius)
                return
            }
            field = RoomFlowField(area, goal, now, team)
            fields.add(field)
        }
        field.lastUsed = now
        if (!field.settled(start)) {
            budget -= field.expand(start, budget)
            if (!field.settled(start)) {
                if (connected && fixedMove && field.searching) {
                    routingConnected = true
                    access.roomSetPathCooldown(2f)
                    easing = unit
                    limit = 0f
                }
                return
            }
        }

        routingConnected = connected
        val leg = field.legEnd(start)
        val crossing = leg != goal
        if (crossing) {
            // Only commit a crossing when close to the actual entrance. No
            // waypoint substitution: formation arrival must not fire at a seam.
            val ex = area.x(leg)
            val ey = area.y(leg)
            if (abs(ex - unit.x) <= tile && abs(ey - unit.y) <= tile) {
                val exit = field.next(leg)
                NativeMapEdges.scheduleCrossing(ex, ey, area.x(exit), area.y(exit))
            }
        }
        if (connected && fixedMove && access.veilPendingPath() != null) access.veilSetPendingPath(null)

        // An offset belongs at the destination, never on the opposite side of a wall.
        // Keep the native relative slot, bounded so a long column can regroup at the end.
        var destX = if (fixedMove && !crossing) gx else area.x(leg)
        var destY = if (fixedMove && !crossing) gy else area.y(leg)
        if (!crossing && fixedMove && (unit.formationOffsetX != 0f || unit.formationOffsetY != 0f)) {
            val ox = unit.formationOffsetX
            val oy = unit.formationOffsetY
            val scale = minOf(.75f, tile * 4f / maxOf(1f, sqrt(ox * ox + oy * oy)))
            if (area.corridor(gx, gy, gx + ox * scale, gy + oy * scale, radius)) {
                destX += ox * scale
                destY += oy * scale
            }
        }
        var tx = destX
        var ty = destY
        // One-way traffic can use the full opening. Only reserve half when
        // another active destination of this team lies in the opposite direction.
        val forwardGoalX = if (crossing) destX else gx
        val forwardGoalY = if (crossing) destY else gy
        val opposing = fields.any { other ->
            other !== field && other.team == team && now - other.lastUsed <= 30 &&
                (area.x(other.goal) - unit.x) * (forwardGoalX - unit.x) +
                (area.y(other.goal) - unit.y) * (forwardGoalY - unit.y) < 0f
        }
        // Only the outer files of two converging formations may take an open
        // flank. Commands, combat targets and the shared shortest path stay intact.
        if (fields.size > 1 && order.group != null && unit.attackTarget == null &&
            (fixedMove || order.type == WaypointType.patrol)) {
            rounding = fields.any { other ->
                other !== field && other.team == team && now - other.lastUsed <= 30 &&
                    field.flank(start, other.goal, unit.x, unit.y, radius, lane)
            }
        }
        // Once the first column has cleared a single-file gate its field can
        // expire. Keep lining up the second column until the last unit exits.
        var inLane = rounding || (opposing || passages.isNotEmpty()) &&
            field.lane(start, unit.x, unit.y, radius, lane) && (opposing || lane.singleFile)
        val single = inLane && lane.singleFile
        if (single) {
            val passage = passages.firstOrNull {
                it.team == team && it.x == lane.gateX && it.y == lane.gateY && it.horizontal == (lane.dx != 0)
            } ?: Passage(team, lane.gateX, lane.gateY, lane.dx != 0).also { passages.add(it) }
            val lateral = (unit.y - passage.y) * lane.dx - (unit.x - passage.x) * lane.dy
            val committed = lane.approach < tile * 1.65f && abs(lateral) < tile * 1.2f
            if (!passage.allow(engine.gameTimeMillis, lane.dx + lane.dy, committed)) {
                // Stage beside the exit, keeping the through lane empty. Never pop a
                // waypoint just because the waiting vehicle reached its staging point.
                val back = tile * 4f
                val side = tile * 3.5f
                lane.x = passage.x - lane.dx * back - lane.dy * side
                lane.y = passage.y - lane.dy * back + lane.dx * side
                if ((lane.approach <= back + tile * 2 && lateral >= tile * 1.6f) ||
                    !area.corridor(unit.x, unit.y, lane.x, lane.y, radius)) {
                    easing = unit
                    limit = 0f
                    lane.x = unit.x + lane.dx * back
                    lane.y = unit.y + lane.dy * back
                }
                if (diagnostics) waits++
            } else {
                // Once aligned, follow the centre line all the way through. Requiring
                // full clearance from an off-centre start can trap a unit at the lip.
                val exitX = passage.x + lane.dx * tile * 3
                val exitY = passage.y + lane.dy * tile * 3
                if (area.clear(unit.x, unit.y, exitX, exitY)) {
                    lane.x = exitX
                    lane.y = exitY
                } else if (lane.approach < tile * 3f && abs(lateral) < tile * 2f) {
                    // A vehicle pushed against either corner must first slide
                    // along the face, not cut diagonally through the wall.
                    val alignX = unit.x + lane.dy * lateral
                    val alignY = unit.y - lane.dx * lateral
                    if (area.clear(unit.x, unit.y, alignX, alignY)) {
                        lane.x = alignX
                        lane.y = alignY
                    } else inLane = false
                } else {
                    inLane = false
                }
            }
        }
        inPassage = single && inLane
        var terminal = !inLane && area.corridor(unit.x, unit.y, tx, ty, radius)
        if (!inLane && !terminal && passages.isEmpty() && (combat || fixedMove)) {
            val slot = ((abs(unit.formationOffsetX) + abs(unit.formationOffsetY)) /
                (unit.radius * 3f)).coerceIn(0f, 4f)
            rounding = field.bend(start, unit.x, unit.y, radius, slot, lane)
            if (rounding) {
                inLane = true
                if (diagnostics) bends++
            }
        }
        if (inLane) {
            tx = lane.x
            ty = lane.y
            if (diagnostics) lanes++
        } else if (!crossing && terminal && fixedMove && (destX != gx || destY != gy)) {
            // Fan out into the original slots after the choke, not while crossing.
            // Advance a row at a time and discard offsets that would hit a wall.
            val vx = gx - unit.x
            val vy = gy - unit.y
            val span = sqrt(vx * vx + vy * vy)
            if (span > tile * 7f) {
                val fraction = tile * 5f / span
                val rx = unit.x + vx * fraction + (destX - gx) * .55f
                val ry = unit.y + vy * fraction + (destY - gy) * .55f
                if (area.corridor(unit.x, unit.y, rx, ry, radius) &&
                    area.corridor(rx, ry, destX, destY, radius)) {
                    tx = rx
                    ty = ry
                    terminal = false
                    if (diagnostics) regrouped++
                }
            }
        } else if (!terminal) {
            val point = field.lookAhead(start, unit.x, unit.y, radius)
            if (point < 0) return
            tx = area.x(point)
            ty = area.y(point)
            // Bias through traffic to the right of the route. Test the entire
            // swept segment so the bias disappears in a one-tile opening.
            val vx = tx - unit.x
            val vy = ty - unit.y
            val span = sqrt(vx * vx + vy * vy)
            if (!single && span > tile * 2 && point != leg) {
                val shift = radius * 1.5f / span
                val laneX = tx - vy * shift
                val laneY = ty + vx * shift
                if (area.corridor(unit.x, unit.y, laneX, laneY, radius)) {
                    tx = laneX
                    ty = laneY
                }
            }
        }
        if (!fixedMove || access.veilPendingPath() != null) {
            // Non-move orders retain their queue leader and path. The heading
            // override lasts one simulation step and only covers an obstruction.
            if (crossing || !terminal) {
                guideX = tx
                guideY = ty
                useGuide = true
            } else if (combat && !deploy(unit, area, gx, gy, radius)) {
                // Do not re-acquire a leader's old path on the wrong side of
                // the corner. The engine still decides whether to drive or fire.
                guideX = destX
                guideY = destY
                useGuide = true
            }
            return
        }
        val dx = tx - unit.x
        val dy = ty - unit.y
        val distance = sqrt(dx * dx + dy * dy)
        if (!single && !rounding && distance > tile * 1.5f) {
            val neighbors = traffic ?: Traffic(area).also { traffic = it }
            neighbors.refresh(now)
            val forwardX = dx / distance
            val forwardY = dy / distance
            val other = neighbors.ahead(unit, forwardX, forwardY)
            if (other != null) {
                val rx = other.x - unit.x
                val ry = other.y - unit.y
                val lateral = ry * forwardX - rx * forwardY
                val gap = rx * forwardX + ry * forwardY - unit.radius - other.radius
                val theirGoal = other.currentWaypoint
                val same = theirGoal != null && (theirGoal.type == WaypointType.move ||
                    (theirGoal.type == WaypointType.attackMove && other.attackTarget == null)) &&
                    theirGoal.targetX == gx && theirGoal.targetY == gy
                // Oncoming traffic keeps right. For parallel lanes move away from the nearer flank.
                val side = if (!same || abs(lateral) < 1f) 1f else if (lateral < 0f) 1f else -1f
                val offset = side * maxOf(3f, unit.radius + other.radius + 3f - abs(lateral))
                val length = minOf(distance, tile * 2.25f)
                val ax = unit.x + forwardX * length - forwardY * offset
                val ay = unit.y + forwardY * length + forwardX * offset
                val canPass = (!inLane || !other.isMoving) &&
                    (!same || abs(lateral) > unit.radius * .55f || !other.isMoving) &&
                    area.corridor(unit.x, unit.y, ax, ay, radius)
                if (canPass) {
                    tx = ax
                    ty = ay
                    terminal = false
                }
                // A car alongside us is not a stopped obstacle. Account for the
                // front vehicle's motion instead of braking every row of the convoy.
                if (!canPass && neighbors.impact < 12f && gap > 2f) {
                    easing = unit
                    limit = .65f + neighbors.impact * .025f
                    if (diagnostics) predictions++
                } else if (!canPass && abs(lateral) < unit.radius && gap < 7f) {
                    easing = unit
                    val moving = same && other.isMoving
                    val pace = if (moving) abs(other.moveThrottle) * other.moveSpeed / unit.moveSpeed else 0f
                    // Avoid propagating a momentary deceleration down a moving file.
                    val minimum = if (!moving) .52f else if (inLane) .88f else .72f
                    limit = (pace + (gap - 2f) * .045f).coerceIn(minimum, 1f)
                }
            }
        }
        // Commit only after we have a usable route. Native queue follow would
        // override these nodes and may finish the move on the far side of a wall.
        // The waypoint, group and destination slot stay with this unit.
        if (unit.queueLeader != null) unit.setQueueLeader(null)
        // Long traversals can retain a timer from the previous corner. Reset it only
        // when the next guide point advances beyond the previous one.
        val old = unit.firstPathNode
        if (old != null && !terminal && (abs(old.a - tx) + abs(old.b - ty) > tile)) unit.pathStuckTimer = 0f
        // The engine can advance close alignment nodes before turning.
        // Keep steering towards the current leg, including any passing offset.
        if (inPassage || rounding || crossing) {
            useGuide = true
            guideX = tx
            guideY = ty
        } else steering = null
        if (crossing) terminal = false
        unit.setPathNode(0, tx, ty)
        if (!terminal) unit.setPathNode(1, destX, destY)
        val count = if (terminal) 1 else 2
        access.veilSetActivePathCount(count)
        access.veilSetPathNodeTotal(count)
        access.veilSetPathTruncated(!terminal)
        access.roomSetPathCooldown(2f)
        if (diagnostics && ++guided % 10000 == 1) {
            println("RWPP navigation guided=$guided fields=${fields.size} yielded=$yielded lanes=$lanes waits=$waits predicted=$predictions regrouped=$regrouped bends=$bends tick=$tick")
        }
    }

    /** Spread the approach by weapon reach, then yield to native firing and
     * chase rules. No synthetic targets, waypoints or attack orders. */
    private fun deploy(unit: OrderableUnit, area: WalkGrid, gx: Float, gy: Float, radius: Float): Boolean {
        val enemy = unit.attackTarget ?: unit.currentWaypoint?.targetUnit ?: return false
        if (enemy.dead || !unit.team.isEnemy(enemy.team) ||
            abs(gx - enemy.x) + abs(gy - enemy.y) > area.tile * 2f) return false
        val reach = unit.getAttackRangeAgainst(enemy)
        if (reach < unit.radius * 3f || !reach.isFinite()) return false
        val dx = gx - unit.x
        val dy = gy - unit.y
        val span = sqrt(dx * dx + dy * dy)
        if (span <= reach || span > reach + area.tile * 12f) return false
        val spread = firingOffset(unit.formationOffsetX, unit.formationOffsetY, dx / span, dy / span,
            reach, unit.radius, span)
        val tx = gx - dy / span * spread
        val ty = gy + dx / span * spread
        if (!area.corridor(unit.x, unit.y, tx, ty, radius)) return false
        guideX = tx
        guideY = ty
        useGuide = true
        if (diagnostics && abs(spread) > 1f) deployed++
        return true
    }

    fun ease(unit: OrderableUnit) {
        steering = null
        // Formation members can stop one or two tiles from an attack-move
        // centre after the route fans out. Finish only a clear, targetless
        // travel leg so live attack targets keep stock completion semantics.
        val order = unit.currentWaypoint
        val access = unit as? OrderableUnitPathAccess
        if (order != null && order.type == WaypointType.attackMove &&
            unit.attackTarget == null && access?.mapMoveActive() == true) {
            val area = grid
            val gx = access.mapMoveX()
            val gy = access.mapMoveY()
            val dx = gx - unit.x
            val dy = gy - unit.y
            if (area != null && dx * dx + dy * dy <= area.tile * area.tile * 18f &&
                area.clear(unit.x, unit.y, gx, gy)) {
                unit.popWaypoint()
                if (diagnostics) println("RWPP navigation completedAttackMove id=${unit.id}")
                return
            }
        }
        if (unit !== easing) return
        easing = null
        if (unit.moveThrottle > limit) {
            unit.moveThrottle = limit
            if (diagnostics) yielded++
        }
    }

    fun travelAngle(x: Float, y: Float, tx: Float, ty: Float): Float {
        val unit = steering ?: return CommonUtils.angleBetweenPoints(x, y, tx, ty)
        steering = null
        val area = grid ?: return CommonUtils.angleBetweenPoints(x, y, tx, ty)
        val order = unit.currentWaypoint ?: return CommonUtils.angleBetweenPoints(x, y, tx, ty)
        val dx = if (useGuide) guideX - x else tx - x
        val dy = if (useGuide) guideY - y else (ty - y) * unit.moveYAxisScaling
        val length = sqrt(dx * dx + dy * dy)
        if (length < 1f || !length.isFinite()) return CommonUtils.angleBetweenPoints(x, y, tx, ty)
        val fx = dx / length
        val fy = dy / length
        var side = 0f
        val neighbors = traffic ?: Traffic(area).also { traffic = it }
        if (!inPassage && length > unit.radius * 2 && easing !== unit) {
            neighbors.refresh(tick)
            side = if (rounding || useGuide) neighbors.projectedTurn(unit, fx, fy)
                else neighbors.encounter(unit, order, fx, fy)
            if (!useGuide && side == 0f && length > unit.radius * 4 && unit.attackTarget == null) {
                side = neighbors.form(unit, order, fx, fy)
                if (diagnostics && side != 0f) formed++
            }
            if (side != 0f) {
                val reach = minOf(length, area.tile * 3.5f)
                val padding = minOf(area.tile * .45f, unit.radius * .85f)
                if (!area.corridor(x, y, x + (fx - fy * side) * reach, y + (fy + fx * side) * reach, padding)) {
                    side = 0f
                    easing = unit
                    limit = if (useGuide) .9f else .55f
                } else if (diagnostics) encounters++
            }
        }
        if (diagnostics) {
            val n = ++orderSamples[order.type.ordinal]
            if (n == 1 || n % 5000 == 0) println("RWPP steering type=${order.type} samples=$n encounters=$encounters formed=$formed bends=$bends deployed=$deployed guided=$useGuide")
        }
        if (!useGuide && side == 0f) return CommonUtils.angleBetweenPoints(x, y, tx, ty)
        val requested = CommonUtils.angleBetweenPoints(
            x, y, x + dx - dy * side, y + (dy + dx * side) * unit.moveYAxisScaleReciprocal,
        )
        if (!useGuide || inPassage || length <= area.tile * 2f || unit.reversing || unit.isMoveIgnoringBody ||
            unit.moveThrottle <= 0f || unit.attackTarget != null ||
            (order.type != WaypointType.move && order.type != WaypointType.attackMove)) return requested
        return steadyTravelHeading(unit.angle, requested)
    }

    /** A small, reusable grid for predicting friendly contacts before the collision pass. */
    private class Traffic(grid: WalkGrid) {
        private val reciprocal = ReciprocalAvoidance()
        private var solved = -1
        private val width = (grid.width * grid.tile + 63) / 64
        private val height = (grid.height * grid.tile + 63) / 64
        private val heads = IntArray(width * height)
        // A homogeneous marching cell only needs native spacing. Skip the whole
        // cell for reciprocal turns when its members share our destination.
        private val destinations = LongArray(width * height)
        private val directions = IntArray(width * height)
        // Only direction heads whose bits are set in this frame are readable.
        private val directionHeads = IntArray(width * height * 16)
        private var directionNext = IntArray(0)
        private var movingSlots = IntArray(0)
        private var movingCount = 0
        private var indexed = false
        private var travel = LongArray(0)
        private var next = IntArray(0)
        private var members = arrayOfNulls<OrderableUnit>(0)
        private var vx = FloatArray(0)
        private var vy = FloatArray(0)
        private var count = 0
        private var last = -1
        private val columns = Array(24) { MarchColumn() }
        private var used = 0
        private var recent = 0

        fun projectedTurn(unit: OrderableUnit, fx: Float, fy: Float): Float {
            if (solved != last) {
                solved = last
                reciprocal.begin(count)
                for (i in 0 until count) {
                    val u = members[i] ?: continue
                    val cx = u.x.toInt() shr 6
                    val cy = u.y.toInt() shr 6
                    for (x in maxOf(0, cx - 1)..minOf(width - 1, cx + 1)) {
                        for (y in maxOf(0, cy - 1)..minOf(height - 1, cy + 1)) {
                            var j = heads[x * height + y]
                            while (j > i) {
                                val k = j
                                j = next[k]
                                val other = members[k] ?: continue
                                if ((!u.isMoving && !other.isMoving) || other.team !== u.team ||
                                    other.collisionLayer != u.collisionLayer) continue
                                val dx = other.x - u.x
                                val dy = other.y - u.y
                                val gap = u.radius + other.radius + 4f
                                val search = minOf(60f, gap + 16f)
                                if (dx * dx + dy * dy >= search * search) continue
                                reciprocal.add(i, k, dx, dy, vx[i] - vx[k], vy[i] - vy[k], gap)
                            }
                        }
                    }
                }
                reciprocal.solve(count, diagnostics)
            }
            val cx = unit.x.toInt() shr 6
            val cy = unit.y.toInt() shr 6
            if (cx !in 0 until width || cy !in 0 until height) return 0f
            var index = heads[cx * height + cy]
            while (index >= 0 && members[index] !== unit) index = next[index]
            val x = reciprocal.x(index)
            val y = reciprocal.y(index)
            val speed = maxOf(.5f, unit.moveSpeed)
            val forward = (x * fx + y * fy) / speed
            if (forward < -.1f) {
                easing = unit
                limit = (1f + forward * .7f).coerceIn(.55f, 1f)
            }
            return ((y * fx - x * fy) / speed).coerceIn(-.36f, .36f)
        }

        private fun destination(order: Waypoint?): Long {
            if (order == null || (order.type != WaypointType.attackMove &&
                    order.type != WaypointType.move && order.type != WaypointType.patrol)) return 0L
            return (order.targetX.toBits().toLong() shl 32) or (order.targetY.toBits().toLong() and 0xffffffffL)
        }

        private fun column(team: Int, gx: Float, gy: Float): MarchColumn? {
            val cached = columns[recent]
            if (recent < used && cached.team == team && cached.gx == gx && cached.gy == gy) return cached
            for (i in 0 until used) {
                val c = columns[i]
                if (c.team == team && c.gx == gx && c.gy == gy) {
                    recent = i
                    return c
                }
            }
            return null
        }

        fun form(u: OrderableUnit, order: Waypoint, fx: Float, fy: Float): Float {
            if (used < 2 || order.group == null) return 0f
            val c = column(u.team.teamId, order.targetX, order.targetY) ?: return 0f
            return c.bias(u.x, u.y, fx, fy, u.formationOffsetX, u.formationOffsetY)
        }
        var impact = Float.POSITIVE_INFINITY
            private set

        fun refresh(tick: Int) {
            if (tick == last) return
            last = tick
            heads.fill(-1)
            val units = GameUnit.unitList
            val items = units.items()
            if (next.size < units.size) {
                next = IntArray(units.size + 256)
                members = arrayOfNulls(next.size)
                vx = FloatArray(next.size)
                vy = FloatArray(next.size)
                travel = LongArray(next.size)
                directionNext = IntArray(next.size)
                movingSlots = IntArray(next.size * 2)
            }
            val previous = count
            count = 0
            used = 0
            movingCount = 0
            indexed = false
            for (i in 0 until units.size) {
                val u = items[i] as? OrderableUnit ?: continue
                if (u.dead || !u.collisionEnabled || u.movementType != MovementType.LAND) continue
                val x = u.x.toInt() shr 6
                val y = u.y.toInt() shr 6
                if (x !in 0 until width || y !in 0 until height) continue
                val j = count++
                members[j] = u
                val pace = if (u.isMoving) u.moveSpeed * u.moveThrottle else 0f
                if (pace == 0f) {
                    vx[j] = u.speedX
                    vy[j] = u.speedY
                } else {
                    val heading = if (u.isMoveIgnoringBody) u.moveHeading else u.angle
                    vx[j] = u.speedX + CommonUtils.cos(heading) * pace
                    vy[j] = u.speedY + CommonUtils.sin(heading) * pace * u.moveYAxisScaling
                }
                val slot = x * height + y
                next[j] = heads[slot]
                heads[slot] = j
                val order = u.currentWaypoint
                // Keep resting bodies in the spacing grid. Only moving bodies
                // can request right of way in the directional index.
                if (u.isMoving && (vx[j] != 0f || vy[j] != 0f)) {
                    movingSlots[movingCount++] = slot
                    movingSlots[movingCount++] = j
                    travel[j] = if (u.attackTarget == null) destination(order) else 0L
                }
                if (order == null) continue
                if (order.group == null || order.automatic || order.addedByAction || u.attackTarget != null ||
                    !travelOrder(order.type) || ReverseMoveProtocol.isReverseMoveWaypoint(order)) continue
                val team = u.team?.teamId ?: continue
                val gx = order.targetX
                val gy = order.targetY
                var c = column(team, gx, gy)
                if (c == null && used < columns.size) {
                    recent = used++
                    c = columns[recent]
                    c.reset(team, gx, gy)
                }
                c?.add(u.x, u.y, u.radius)
            }
            for (i in 0 until used) for (j in 0 until used) columns[i].consider(columns[j])
            if (count < previous) members.fill(null, count, previous)
        }

        // Pure spacing and shared flow guidance need no direction lists.
        // If requested, build them once in simulation order from the snapshot.
        private fun indexDirections() {
            directions.fill(0)
            var k = 0
            while (k < movingCount) {
                val slot = movingSlots[k++]
                val j = movingSlots[k++]
                val sector = trafficSector(vx[j], vy[j])
                val index = slot * 16 + sector
                val bit = 1 shl sector
                val bits = directions[slot]
                directionNext[j] = if (bits and bit == 0) -1 else directionHeads[index]
                directionHeads[index] = j
                directions[slot] = bits or bit
                if (bits == 0) destinations[slot] = travel[j]
                else if (destinations[slot] != travel[j]) destinations[slot] = 0L
            }
            indexed = true
        }

        // Search ahead of the formation, not behind it. Reciprocal right turns
        // split opposing traffic. At a crossing only the vehicle with traffic
        // on its right slows to pass behind the other one.
        fun encounter(unit: OrderableUnit, order: Waypoint, fx: Float, fy: Float): Float {
            if (movingCount == 0) return 0f
            if (!indexed) indexDirections()
            val cx = trafficPivot(unit.x, fx)
            val cy = trafficPivot(unit.y, fy)
            val speed = unit.moveSpeed * abs(unit.moveThrottle).coerceAtLeast(.65f)
            val intent = if (unit.attackTarget == null) destination(order) else 0L
            val mask = encounterMask(fx, fy)
            var soonest = 32f
            var turn = 0f
            val ux = unit.x
            val uy = unit.y
            val radius = unit.radius
            // Predict nearby conflicts along the next 64 units of travel. Distant
            // cross traffic enters this window as it approaches the column.
            search@ for (x in maxOf(0, cx - 1)..minOf(width - 1, cx)) {
                for (y in maxOf(0, cy - 1)..minOf(height - 1, cy)) {
                    val cell = x * height + y
                    var sectors = directions[cell] and mask
                    if (sectors == 0 || intent != 0L && destinations[cell] == intent) continue
                    while (sectors != 0) {
                        var i = directionHeads[cell * 16 + sectors.countTrailingZeroBits()]
                        sectors = sectors and (sectors - 1)
                        while (i >= 0) {
                            val j = i
                            i = directionNext[j]
                            if (intent != 0L && travel[j] == intent) continue
                            val along = fx * vx[j] + fy * vy[j]
                            val across = fx * vy[j] - fy * vx[j]
                            val oncoming = isOncoming(along, across)
                            if (!oncoming && !isCrossing(along, across)) continue
                            val other = members[j] ?: continue
                            val dx = other.x - ux
                            val dy = other.y - uy
                            val front = dx * fx + dy * fy
                            if (front < radius || front > 100f) continue
                            val lateral = dy * fx - dx * fy
                            if (!oncoming && lateral <= 0f) continue
                            val combined = radius + other.radius + 4f
                            if (other === unit || other.team !== unit.team || other.dead ||
                                other.collisionLayer != unit.collisionLayer || !other.isMoving) continue
                            val eta = contactTime(front, lateral, along - speed, across, combined)
                            if (eta >= soonest) continue
                            soonest = eta
                            turn = passingTurn(oncoming, lateral, combined, front)
                            // Times are clamped to zero. Keep the first tie in sector order.
                            if (eta == 0f) break@search
                        }
                    }
                }
            }
            if (turn != 0f && soonest < 12f) {
                easing = unit
                limit = .68f + .02f * soonest
            }
            return turn
        }

        fun ahead(unit: OrderableUnit, fx: Float, fy: Float): OrderableUnit? {
            val cx = unit.x.toInt() shr 6
            val cy = unit.y.toInt() shr 6
            var nearest: OrderableUnit? = null
            var best = Float.POSITIVE_INFINITY
            impact = Float.POSITIVE_INFINITY
            val speed = unit.moveSpeed * abs(unit.moveThrottle).coerceAtLeast(.5f)
            for (x in maxOf(0, cx - 1)..minOf(width - 1, cx + 1)) {
                for (y in maxOf(0, cy - 1)..minOf(height - 1, cy + 1)) {
                    var i = heads[x * height + y]
                    while (i >= 0) {
                        val j = i
                        val other = members[j]
                        i = next[j]
                        if (other == null || other === unit || other.team !== unit.team ||
                            other.collisionLayer != unit.collisionLayer || other.dead) continue
                        val dx = other.x - unit.x
                        val dy = other.y - unit.y
                        val ahead = dx * fx + dy * fy
                        val combined = unit.radius + other.radius
                        if (ahead < combined * .35f || ahead > combined + 28f) continue
                        val lateral = abs(dx * fy - dy * fx)
                        if (lateral > combined + 20f) continue
                        val time = contactTime(dx, dy, vx[j] - fx * speed, vy[j] - fy * speed, combined + 1.5f)
                        val near = ahead <= combined + 16f && lateral < combined * .95f
                        if (!near && time >= 12f) continue
                        val rank = if (time < 12f) time else ahead + 12f
                        if (rank >= best) continue
                        best = rank
                        impact = time
                        nearest = other
                    }
                }
            }
            return nearest
        }
    }
}
