/*
 * Copyright 2023-2026 RWPP contributors
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */
package io.github.rwpp.api.aoi.client.rwml

import io.github.rwpp.api.aoi.rwml.nativeStages
import io.github.rwpp.api.game.map.MapEdges
import kotlin.math.abs
import kotlin.math.sqrt

/** The engine stores movement costs column first. Never cut through two touching obstacles. */
internal class WalkGrid(
    val width: Int, val height: Int, val tile: Int, val terrain: ByteArray, buildings: ByteArray,
    val edges: MapEdges = MapEdges.Closed,
) {
    val count = width * height
    // Movement crosses between matching edge tile centres, one axis at a time.
    // Keep visibility and steering rays local: they must never jump across the map.
    private fun adjacent(v: Int, size: Int, enabled: Boolean) = when {
        v in 0 until size -> v
        !enabled -> -1
        v < 0 -> size - 1
        else -> 0
    }

    fun neighbor(x: Int, y: Int, dx: Int, dy: Int): Int {
        val a = adjacent(x + dx, width, edges.horizontal && dy == 0)
        val b = adjacent(y + dy, height, edges.vertical && dx == 0)
        return if (open(a, b)) a * height + b else -1
    }

    fun crosses(a: Int, b: Int) = edges != MapEdges.Closed &&
        (abs(a / height - b / height) > 1 || abs(a % height - b % height) > 1)
    var buildings = buildings
        private set
    private val blocksY = (height + 15) / 16
    val blocks = ((width + 15) / 16) * blocksY
    fun block(x: Int, y: Int) = (x shr 4) * blocksY + (y shr 4)

    // MapCosts publishes a replacement array. A new array need not mean a changed map.
    // Include a one-cell halo for diagonal edges and the extra cost next to walls.
    fun updateBuildings(next: ByteArray): BooleanArray? {
        if (buildings === next) return null
        var dirty: BooleanArray? = null
        for (i in 0 until count) {
            if ((buildings[i].toInt() == -1) == (next[i].toInt() == -1)) continue
            if (dirty == null) dirty = BooleanArray(blocks)
            val x = i / height
            val y = i % height
            for (dx in -1..1) for (dy in -1..1) {
                val a = adjacent(x + dx, width, edges.horizontal)
                val b = adjacent(y + dy, height, edges.vertical)
                if (a >= 0 && b >= 0) dirty[block(a, b)] = true
            }
        }
        buildings = next
        return dirty
    }
    fun open(x: Int, y: Int): Boolean {
        if (x !in 0 until width || y !in 0 until height) return false
        val i = x * height + y
        return terrain[i].toInt() != -1 && buildings[i].toInt() != -1
    }

    fun cell(x: Float, y: Float): Int {
        if (x < 0 || y < 0 || !x.isFinite() || !y.isFinite()) return -1
        val a = (x / tile).toInt()
        val b = (y / tile).toInt()
        return if (open(a, b)) a * height + b else -1
    }

    fun x(cell: Int) = (cell / height + .5f) * tile
    fun y(cell: Int) = (cell % height + .5f) * tile

    // Supercover traversal in world coordinates. On an exact corner both side cells must be open.
    fun clear(ax: Float, ay: Float, bx: Float, by: Float): Boolean {
        if (cell(ax, ay) < 0 || cell(bx, by) < 0) return false
        var x = (ax / tile).toInt()
        var y = (ay / tile).toInt()
        val endX = (bx / tile).toInt()
        val endY = (by / tile).toInt()
        val sx = if (bx > ax) 1 else -1
        val sy = if (by > ay) 1 else -1
        val dx = abs(bx - ax)
        val dy = abs(by - ay)
        var tx = abs((if (sx > 0) x + 1 else x) * tile - ax) * dy
        var ty = abs((if (sy > 0) y + 1 else y) * tile - ay) * dx
        while (x != endX || y != endY) {
            val crossX = x != endX && (y == endY || tx <= ty)
            val crossY = y != endY && (x == endX || ty <= tx)
            if (crossX && crossY && (!open(x + sx, y) || !open(x, y + sy))) return false
            if (crossX) { x += sx; tx += tile * dy }
            if (crossY) { y += sy; ty += tile * dx }
            if (!open(x, y)) return false
        }
        return true
    }

    fun corridor(ax: Float, ay: Float, bx: Float, by: Float, padding: Float): Boolean {
        if (!clear(ax, ay, bx, by)) return false
        val dx = bx - ax
        val dy = by - ay
        val length = sqrt(dx * dx + dy * dy)
        if (length < 1f) return true
        val ox = -dy * padding / length
        val oy = dx * padding / length
        return clear(ax + ox, ay + oy, bx + ox, by + oy) && clear(ax - ox, ay - oy, bx - ox, by - oy)
    }
}

/** Reverse Dijkstra shared by all groups heading for one tile. Only expand as far as requested.
 * Costs, tie breaks and the expansion budget are independent of frame time and worker readiness. */
internal class RoomFlowField(val grid: WalkGrid, val goal: Int, var lastUsed: Int, val team: Int = -1) {
    private val distance = IntArray(grid.count) { Int.MAX_VALUE }
    private val toward = IntArray(grid.count) { -1 }
    private val heap = IntArray(grid.count)
    private val position = IntArray(grid.count) { -1 }
    private val firstCost = IntArray(grid.blocks) { Int.MAX_VALUE }
    private val history = IntArray(grid.count)
    private var settledCount = 0
    private var replayFrom = 0
    private var replayUntil = 0
    private var maxStep = 22
    private var size = 0
    init {
        distance[goal] = 0
        toward[goal] = goal
        push(goal)
    }

    private fun earlier(a: Int, b: Int) =
        distance[a] < distance[b] || distance[a] == distance[b] && a < b

    private fun put(index: Int, value: Int) {
        heap[index] = value
        position[value] = index
    }

    private fun push(value: Int) {
        var i = position[value]
        if (i == -1) i = size++
        while (i > 0) {
            val parent = (i - 1) ushr 1
            if (!earlier(value, heap[parent])) break
            put(i, heap[parent])
            i = parent
        }
        put(i, value)
    }

    private fun pop(): Int {
        val result = heap[0]
        val tail = heap[--size]
        position[result] = -2
        if (size > 0) {
            var i = 0
            while (i * 2 + 1 < size) {
                var child = i * 2 + 1
                if (child + 1 < size && earlier(heap[child + 1], heap[child])) child++
                if (!earlier(heap[child], tail)) break
                put(i, heap[child])
                i = child
            }
            put(i, tail)
        }
        return result
    }

    val searching get() = replayFrom < replayUntil || size > 0
    fun settled(cell: Int) = position[cell] == -2

    // Undo only the wavefront that could depend on a dirty block. Retain an
    // outer band of known shortest distances as the seeds for the next search.
    fun repair(dirty: BooleanArray): Boolean {
        var cutoff = Int.MAX_VALUE
        for (i in dirty.indices) if (dirty[i]) cutoff = minOf(cutoff, firstCost[i])
        if (cutoff == Int.MAX_VALUE) return false
        while (size > 0) {
            val cell = heap[--size]
            position[cell] = -1
            distance[cell] = Int.MAX_VALUE
        }
        // Every edge entering the discarded region starts within maxStep of cutoff.
        while (settledCount > 0) {
            val cell = history[settledCount - 1]
            val cost = distance[cell]
            if (cost < cutoff) break
            settledCount--
            legEnds?.set(cell, -1)
            val block = grid.block(cell / grid.height, cell % grid.height)
            if (firstCost[block] == cost) firstCost[block] = Int.MAX_VALUE
            position[cell] = -1
            distance[cell] = Int.MAX_VALUE
        }
        replayUntil = settledCount
        replayFrom = settledCount
        while (replayFrom > 0 && distance[history[replayFrom - 1]] >= cutoff - maxStep) replayFrom--
        if (cutoff == 0) {
            distance[goal] = 0
            push(goal)
        }
        return true
    }

    // state[5] is immutable. The JNI kernel uses the same axis flags and neighbours.
    private val state = IntArray(6).apply {
        this[5] = (if (grid.edges.horizontal) 1 else 0) or (if (grid.edges.vertical) 2 else 0)
    }

    fun expand(start: Int, budget: Int): Int {
        if (budget <= 0 || settled(start) || (replayFrom == replayUntil && size == 0)) return 0
        val backend = nativeStages ?: return expandJvm(start, budget)
        // The same frontier is used by repair(). Limit the time arrays remain pinned.
        state[0] = size
        state[1] = settledCount
        state[2] = replayFrom
        state[3] = replayUntil
        state[4] = maxStep
        var expanded = 0
        while (expanded < budget) {
            val slice = minOf(4096, budget - expanded)
            val used = backend.expand(
                grid.width, grid.height, start, slice, grid.terrain, grid.buildings,
                distance, toward, heap, position, firstCost, history, state,
            )
            check(used in 0..slice) { "Invalid flow field state" }
            expanded += used
            if (used < slice) break
        }
        size = state[0]
        settledCount = state[1]
        replayFrom = state[2]
        maxStep = state[4]
        return expanded
    }

    internal fun expandJvm(start: Int, budget: Int): Int {
        var expanded = 0
        while ((replayFrom < replayUntil || size > 0) && !settled(start) && expanded < budget) {
            val replay = replayFrom < replayUntil
            val i = if (replay) history[replayFrom++] else pop()
            expanded++
            val x = i / grid.height
            val y = i % grid.height
            if (!replay) {
                history[settledCount++] = i
                val block = grid.block(x, y)
                if (firstCost[block] == Int.MAX_VALUE) firstCost[block] = distance[i]
            }
            val nearWall = grid.neighbor(x, y, -1, 0) < 0 || grid.neighbor(x, y, 1, 0) < 0 ||
                grid.neighbor(x, y, 0, -1) < 0 || grid.neighbor(x, y, 0, 1) < 0
            val base = distance[i] + grid.terrain[i].toInt().coerceAtLeast(0) + if (nearWall) 8 else 0
            maxStep = maxOf(maxStep, base - distance[i] + 14)
            for (dx in -1..1) for (dy in -1..1) {
                if (dx == 0 && dy == 0) continue
                val n = grid.neighbor(x, y, dx, dy)
                if (n < 0 || settled(n)) continue
                val diagonal = dx != 0 && dy != 0
                if (diagonal && (!grid.open(x + dx, y) || !grid.open(x, y + dy))) continue
                val cost = base + if (diagonal) 14 else 10
                if (cost >= distance[n]) continue
                distance[n] = cost
                toward[n] = i
                push(n)
            }
        }
        return expanded
    }

    fun next(cell: Int): Int = if (settled(cell)) toward[cell] else -1

    // Cache the first portal on each settled path. Reuse the shared suffix for
    // followers. Repair invalidates precisely the cells returned to the frontier.
    private val legEnds = if (grid.edges == MapEdges.Closed) null else IntArray(grid.count) { -1 }

    fun legEnd(start: Int): Int {
        val ends = legEnds ?: return goal
        if (!settled(start)) return -1
        var cell = start
        while (ends[cell] < 0) {
            val next = toward[cell]
            if (cell == goal || grid.crosses(cell, next)) {
                ends[cell] = cell
                break
            }
            cell = next
        }
        val end = ends[cell]
        cell = start
        while (ends[cell] < 0) {
            ends[cell] = end
            cell = toward[cell]
        }
        return end
    }

    private fun localNext(cell: Int): Int {
        val n = next(cell)
        return if (n >= 0 && grid.crosses(cell, n)) -1 else n
    }

    /** Find a gate on the actual route, not simply the nearest opening. Aim at the
     * right half on approach and beyond the far edge while crossing. A blocked
     * approach, narrow gap or bend retains the normal field guidance. */
    class Lane {
        var x = 0f
        var y = 0f
        var singleFile = false
        var gateX = 0f
        var gateY = 0f
        var dx = 0
        var dy = 0
        var approach = 0f
    }

    /**
     * A short alternative for the rightmost files when two columns meet at a wall.
     * Search only along the dominant travel axis. Require a clear approach,
     * a broad exit and a clear return to the original destination.
     */
    fun flank(start: Int, opposite: Int, x: Float, y: Float, radius: Float, out: Lane): Boolean {
        val end = legEnd(start)
        val gx = grid.x(end)
        val gy = grid.y(end)
        val vx = gx - grid.x(opposite)
        val vy = gy - grid.y(opposite)
        val dx = if (abs(vx) >= 2f * abs(vy)) vx.compareTo(0f) else 0
        val dy = if (abs(vy) >= 2f * abs(vx)) vy.compareTo(0f) else 0
        if (dx == 0 && dy == 0) return false
        val tile = grid.tile.toFloat()
        val side = (y - gy) * dx - (x - gx) * dy
        val ahead = (gx - x) * dx + (gy - y) * dy
        if (side < tile * 8 || ahead < tile * 6 || ahead > abs(vx + vy) + 8 * tile ||
            grid.corridor(x, y, gx, gy, radius)) return false
        val maxForward = minOf(24, (ahead / tile).toInt() - 3)
        var a = start / grid.height
        var b = start % grid.height
        var step = 0
        while (step < maxForward && grid.open(a, b)) {
            a += dx
            b += dy
            step++
        }
        if (grid.open(a, b)) return false
        // Ignore small notches and short obstacles. The normal route handles them.
        if (grid.open(a + dy * 3, b - dx * 3)) return false
        var across = 0
        while (!grid.open(a, b)) {
            if (++across > 14) return false
            a -= dy
            b += dx
        }
        for (i in 1..6) if (!grid.open(a - dy * i, b + dx * i)) return false
        val ex = (a + .5f - dy * 1.5f) * tile
        val ey = (b + .5f + dx * 1.5f) * tile
        val ax = ex - dx * tile * 2
        val ay = ey - dy * tile * 2
        val bx = ex + dx * tile * 2
        val by = ey + dy * tile * 2
        val direct = sqrt(ahead * ahead + side * side)
        val length = sqrt((ax - x) * (ax - x) + (ay - y) * (ay - y)) + 4 * tile +
            sqrt((gx - bx) * (gx - bx) + (gy - by) * (gy - by))
        if (length > direct + 16 * tile || !grid.corridor(bx, by, gx, gy, radius)) return false
        if (grid.corridor(x, y, bx, by, radius)) {
            out.x = bx
            out.y = by
        } else {
            if (step < 2 || !grid.corridor(x, y, ax, ay, radius) ||
                !grid.corridor(ax, ay, bx, by, radius)) return false
            out.x = ax
            out.y = ay
        }
        out.singleFile = false
        return true
    }

    /** Find an exposed end of a wall on this route. Facing a gate with solid
     * sides is handled separately. Try wider arcs first and collapse lanes when
     * the swept hull no longer fits. The tangent never points back up the queue. */
    fun bend(start: Int, x: Float, y: Float, radius: Float, slot: Float, out: Lane): Boolean {
        var cell = start
        for (step in 0..17) {
            val n = localNext(cell)
            if (n < 0 || n == cell) break
            val a = cell / grid.height
            val b = cell % grid.height
            val dx = n / grid.height - a
            val dy = n % grid.height - b
            if (dy != 0 && arc(a, b, 0, dy, x, y, radius, slot, out)) return true
            if (dx != 0 && arc(a, b, dx, 0, x, y, radius, slot, out)) return true
            cell = n
        }
        return false
    }

    private fun arc(a: Int, b: Int, dx: Int, dy: Int, x: Float, y: Float, radius: Float, slot: Float, out: Lane): Boolean {
        val t = grid.tile.toFloat()
        val ax = (a + .5f) * t
        val ay = (b + .5f) * t
        val approach = (ax - x) * dx + (ay - y) * dy
        val end = legEnd(a * grid.height + b)
        if (approach < -t * .5f || (grid.x(end) - ax) * dx + (grid.y(end) - ay) * dy < 3 * t) return false
        for (s in -1..1 step 2) {
            val nx = dy * s
            val ny = -dx * s
            var w = 1
            while (w <= 4 && grid.open(a - nx * w, b - ny * w)) w++
            if (w > 4 || grid.open(a - nx * (w + 1), b - ny * (w + 1)) ||
                grid.open(a - nx * (w + 2), b - ny * (w + 2))) continue
            val edgeX = ax - nx * (w - .5f) * t
            val edgeY = ay - ny * (w - .5f) * t
            val across = (x - edgeX) * nx + (y - edgeY) * ny
            if (across > t * 6f) continue
            val pitch = radius * 2f + 6f
            val inner = maxOf(radius + 5f, t * .85f)
            val preferred = maxOf(across, inner + radius + pitch * slot)
            for (i in 0..4) {
                val offset = preferred - (preferred - inner) * i * .25f
                val ex = edgeX + nx * offset
                val ey = edgeY + ny * offset
                val exitX = ex + dx * 3f * t
                val exitY = ey + dy * 3f * t
                if (!grid.corridor(ex - dx * t, ey - dy * t, exitX, exitY, radius)) continue
                // Slide the pursuit point from the entry tangent to the exit.
                // A hard switch here can steer the rear rows through the same tip.
                val setback = minOf(maxOf(0f, approach), t * .5f + offset * .75f)
                val blend = bendProgress(across, offset, approach, t)
                if (blend > 0f) {
                    val lead = (3f * t + setback) * blend - setback
                    val bx = ex + dx * lead
                    val by = ey + dy * lead
                    if (grid.corridor(x, y, bx, by, radius)) {
                        out.x = bx
                        out.y = by
                        return true
                    }
                }
                val tx = ex - dx * setback
                val ty = ey - dy * setback
                if (offset - across > radius && grid.corridor(x, y, tx, ty, radius)) {
                    out.x = tx
                    out.y = ty
                    return true
                }
            }
        }
        return false
    }

    fun lane(start: Int, x: Float, y: Float, radius: Float, out: Lane): Boolean {
        var cell = start
        for (step in 0..16) {
            val next = localNext(cell)
            if (next < 0 || next == cell) break
            val column = cell / grid.height
            val row = cell % grid.height
            val dx = next / grid.height - column
            val dy = next % grid.height - row
            if (dx != 0 && crossing(column, row, dx, 0, x, y, radius, out)) return true
            if (dy != 0 && crossing(column, row, 0, dy, x, y, radius, out)) return true
            cell = next
        }
        return false
    }

    private fun crossing(column: Int, row: Int, dx: Int, dy: Int, x: Float, y: Float, radius: Float, out: Lane): Boolean {
        val nx = -dy
        val ny = dx
        var left = 1
        var right = 1
        while (left <= 8 && grid.open(column - nx * left, row - ny * left)) left++
        while (left + right <= 9 && grid.open(column + nx * right, row + ny * right)) right++
        val width = left + right - 1
        if (width !in 1..8) return false
        // An entire map cross-section is not an entrance.
        if (width == (if (dx != 0) grid.height else grid.width)) return false
        val tile = grid.tile
        val single = width <= 2
        // Wall footprints may span multiple cells. Both approaches must refer
        // to the same physical gate even when the first cells differ.
        var depth = 0f
        if (single) {
            for (sign in -1..1 step 2) {
                for (step in 1..16) {
                    val ax = column + sign * step * dx
                    val ay = row + sign * step * dy
                    if (grid.open(ax - nx * left, ay - ny * left) ||
                        grid.open(ax + nx * right, ay + ny * right) ||
                        !grid.open(ax, ay) || !grid.open(ax - nx * (left - 1), ay - ny * (left - 1)) ||
                        !grid.open(ax + nx * (right - 1), ay + ny * (right - 1))) break
                    if (step == 16) return false
                    depth += sign * .5f
                }
            }
        }
        val ox = (column + .5f + dx * depth) * tile
        val oy = (row + .5f + dy * depth) * tile
        val approach = (ox - x) * dx + (oy - y) * dy
        val end = legEnd(column * grid.height + row)
        if (approach < -tile * .5f || (grid.x(end) - ox) * dx + (grid.y(end) - oy) * dy < 3 * tile) return false
        if (!single && approach > 10 * tile) return false
        val shift = (width * (if (single) .5f else .75f) - left + .5f) * tile
        val laneX = ox + nx * shift
        val laneY = oy + ny * shift
        // Check both waypoints before committing to this side of the passage.
        val entryX = laneX - dx * tile * 2
        val entryY = laneY - dy * tile * 2
        val exitX = laneX + dx * tile * 2
        val exitY = laneY + dy * tile * 2
        if (!grid.corridor(entryX, entryY, exitX, exitY, radius)) return false
        val stage = approach > tile * 2.5f
        val tx = if (stage) entryX else exitX
        val ty = if (stage) entryY else exitY
        if (!single && !grid.corridor(x, y, tx, ty, radius)) return false
        out.singleFile = single
        out.gateX = laneX
        out.gateY = laneY
        out.dx = dx
        out.dy = dy
        out.approach = approach
        out.x = tx
        out.y = ty
        return true
    }

    fun lookAhead(start: Int, x: Float, y: Float, radius: Float): Int {
        var cursor = start
        var best = -1
        for (step in 1..7) {
            val next = localNext(cursor)
            if (next < 0 || next == cursor) break
            cursor = next
            val tx = grid.x(cursor)
            val ty = grid.y(cursor)
            if (!grid.clear(x, y, tx, ty)) break
            if (step == 1 || grid.corridor(x, y, tx, ty, radius)) best = cursor
        }
        return best
    }
}

/** Only simulated milliseconds and requests from this team count. Vehicles that already
 * entered may finish crossing during the clearance interval. */
internal class Passage(val team: Int, val x: Float, val y: Float, val horizontal: Boolean) {
    var lastUsed = -1
        private set
    private var owner = 0
    private var since = 0
    private var lastOwner = -1
    private var draining = -1

    fun allow(now: Int, direction: Int, committed: Boolean): Boolean {
        if (owner == 0 || now - lastUsed > 2000) grant(now, direction)
        lastUsed = now
        if (draining >= 0 && now - draining >= 1500) grant(now, -owner)
        if (direction == owner) lastOwner = now
        else if (draining < 0 && (now - since >= 11000 || now - lastOwner > 500)) draining = now
        return committed || (draining < 0 && direction == owner)
    }

    private fun grant(now: Int, direction: Int) {
        owner = direction
        since = now
        lastOwner = now
        draining = -1
    }
}

// Resolve crossing priority before running the more expensive circle test.
internal fun isOncoming(along: Float, across: Float) = along < -.1f && -along >= abs(across)

internal fun isCrossing(along: Float, across: Float) = across < -.1f && along <= -across * .65f

internal fun passingTurn(oncoming: Boolean, lateral: Float, clearance: Float, front: Float): Float {
    // Preserve an already established left pass instead of crossing the other lane.
    val side = if (oncoming && lateral > clearance * .55f) -1f else 1f
    val offset = if (oncoming) (clearance + side * lateral).coerceIn(3f, clearance) else clearance * .7f
    return side * (offset / maxOf(front, 1f)).coerceAtMost(.58f)
}

internal fun bendProgress(across: Float, offset: Float, approach: Float, tile: Float): Float {
    if (offset <= 0f || !offset.isFinite()) return 0f
    val f = maxOf((across / offset - .38f) / .49f, 1f - approach / (tile * 2f)).coerceIn(0f, 1f)
    return f * f * (3f - 2f * f)
}

internal fun firingOffset(ox: Float, oy: Float, fx: Float, fy: Float, reach: Float, radius: Float, distance: Float): Float {
    val lateral = oy * fx - ox * fy
    val width = minOf(reach * .65f, radius * 9f)
    val approach = ((distance - reach) / maxOf(radius * 4f, 1f)).coerceIn(0f, 1f)
    return lateral.coerceIn(-width, width) * approach
}

/** A group's provisional lane is measured relative to the line joining the two
 * destinations. The direction is stable even when individual turrets turn or
 * the leading vehicle changes. Rebuilt in simulation order each step. */
internal class MarchColumn {
    var team = -1
    var gx = 0f
    var gy = 0f
    var count = 0
    private var x = 0f
    private var y = 0f
    private var radius = 0f
    private var axisX = 0f
    private var axisY = 0f
    private var width = 0f
    private var nearest = 0f

    fun reset(owner: Int, goalX: Float, goalY: Float) {
        team = owner
        gx = goalX
        gy = goalY
        count = 0
        x = 0f
        y = 0f
        radius = 0f
        nearest = 420f
        width = 0f
    }

    fun add(px: Float, py: Float, r: Float) {
        count++
        x += (px - x) / count
        y += (py - y) / count
        radius = maxOf(radius, r)
    }

    fun consider(other: MarchColumn) {
        if (other === this || other.team != team || count < 2 || other.count < 2) return
        val dx = gx - other.gx
        val dy = gy - other.gy
        val span = sqrt(dx * dx + dy * dy)
        if (span < 160f) return
        val fx = dx / span
        val fy = dy / span
        val front = (other.x - x) * fx + (other.y - y) * fy
        if (front !in -90f..nearest) return
        val right = (y - gy) * fx - (x - gx) * fy
        val left = (other.x - gx) * fy - (other.y - gy) * fx
        if (abs(right) > 160f || abs(left) > 160f || right + left < -100f) return
        if ((gx - x) * fx + (gy - y) * fy < 100f ||
            (other.x - other.gx) * fx + (other.y - other.gy) * fy < 100f) return
        nearest = front
        axisX = fx
        axisY = fy
        width = minOf(95f, radius * (1.8f + sqrt(count.toFloat())))
    }

    fun bias(px: Float, py: Float, fx: Float, fy: Float, ox: Float, oy: Float): Float {
        if (width == 0f || fx * axisX + fy * axisY < .75f) return 0f
        val lateral = (py - gy) * axisX - (px - gx) * axisY
        val slot = (oy * axisX - ox * axisY).coerceIn(-width, width)
        val error = width + .55f * slot - lateral
        if (error <= 0f) return 0f
        return (error / maxOf(95f, nearest * .55f)).coerceAtMost(.45f)
    }
}

/** Time until first contact, or infinity for diverging paths. */
internal fun contactTime(x: Float, y: Float, vx: Float, vy: Float, radius: Float): Float {
    val closing = -(x * vx + y * vy)
    if (closing <= 0f) return Float.POSITIVE_INFINITY
    val speed2 = vx * vx + vy * vy
    if (speed2 < .001f) return Float.POSITIVE_INFINITY
    val time = closing / speed2
    val missX = x + vx * time
    val missY = y + vy * time
    val margin = radius * radius - missX * missX - missY * missY
    if (margin <= 0f) return Float.POSITIVE_INFINITY
    return (time - sqrt(margin / speed2)).coerceAtLeast(0f)
}
