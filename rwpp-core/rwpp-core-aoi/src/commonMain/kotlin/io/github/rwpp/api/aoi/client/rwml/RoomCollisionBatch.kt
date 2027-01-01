/*
 * Copyright 2023-2026 RWPP contributors
 * Use of this source code is governed by the RWPP-Team Shield license.
 */
package io.github.rwpp.api.aoi.client.rwml

import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.WaypointType
import com.corrodinggames.rts.game.units.Unit as GameUnit
import com.corrodinggames.rts.gameFramework.utility.UnitList
import io.github.rwpp.api.game.RwppRoomOptions
import io.github.rwpp.api.game.map.MapEdges
import kotlin.math.sqrt

/** One simultaneous projection per tick. No native neighbour cache or per-pair JNI. */
internal object RoomCollisionBatch {
    private val local = ThreadLocal.withInitial { Frame() }

    fun enabled(options: RwppRoomOptions) = options.exclusive && options.mapEdges == MapEdges.Closed

    fun update(list: UnitList, delta: Float, tick: Int) {
        val frame = local.get()
        try {
            frame.capture(list)
            frame.solve(delta, tick)
        } finally {
            frame.clear()
        }
    }

    private class Frame {
        private val grid = ContactGrid()
        private var refs = arrayOfNulls<GameUnit>(0)
        private var push = FloatArray(0)
        private var weights = FloatArray(0)
        private var lastContact = IntArray(0)
        private var count = 0
        private var moving = false

        fun clear() {
            refs.fill(null, 0, count)
            count = 0
            moving = false
        }

        fun capture(list: UnitList) {
            val size = list.size
            if (size > refs.size) {
                val capacity = maxOf(64, size, refs.size * 2)
                refs = arrayOfNulls(capacity)
                push = FloatArray(capacity * 2)
                weights = FloatArray(capacity)
                lastContact = IntArray(capacity)
                grid.reserve(capacity)
            }
            val items = list.items()
            for (i in 0 until size) {
                val u = items[i]
                val layer = when {
                    !u.collisionEnabled || u.transportedBy != null || u.dead -> -1
                    u.isAirUnit -> 3
                    u.isUnderwater -> 2
                    else -> 1
                }
                u.collisionLayer = layer
                if (layer < 0 || u.radius < 0f || !u.radius.isFinite()) continue
                val x = u.x + u.pendingPushX
                val y = u.y + u.pendingPushY
                if (!x.isFinite() || !y.isFinite()) continue
                val mobile = u is OrderableUnit && u.canReceiveOrders()
                val active = mobile && (u.positionDirty || u.needsCollisionRecheck || u.isMoving)
                if (u is OrderableUnit) {
                    if (u.nearbyCollisionCount.toInt() != 0) {
                        u.nearbyCollisionCount = 0
                        u.nearbyCollisionUnits?.fill(null)
                    }
                    u.needsCollisionRecheck = false
                }
                moving = moving || active
                weights[count] = if (mobile) weight(u) else 0f
                refs[count] = u
                grid.set(count++, x, y, u.radius, if (active) layer else -layer)
            }
        }

        fun solve(delta: Float, tick: Int) {
            if (!moving || count < 2) return
            val contacts = grid.find(count)
            if (contacts == 0) return
            push.fill(0f, 0, 2 * count)
            lastContact.fill(-1, 0, count)
            // Each run has one owner. Keep its running push in registers, including
            // contributions it received as a target of a previous run.
            val targets = grid.targets
            val offsets = grid.offsets
            var k = 0
            for (run in 0 until grid.runs) {
                val i = grid.owners[run]
                val end = grid.ends[run]
                val a = refs[i]!!
                val source = grid.active(i)
                val ma = weights[i]
                var px = push[i * 2]
                var py = push[i * 2 + 1]
                var last = lastContact[i]
                while (k < end) {
                    val at = k++
                    val j = targets[at]
                    val b = refs[j]!!
                    if (a.interactTargetUnit === b || b.interactTargetUnit === a) continue
                    val first = (if (source) a else b) as OrderableUnit
                    val other = if (source) b else a
                    if (other.applyDamage(first, delta) || first.applyDamage(other, delta)) continue

                    val soft = maxOf(a.getSoftCollisionOnAll(b), b.getSoftCollisionOnAll(a))
                    val scale = if (soft > 0) minOf(1f, delta / soft) else 1f
                    val mb = weights[j]
                    val share = when {
                        ma == 0f -> 1f
                        mb == 0f -> 0f
                        else -> ma / (ma + mb)
                    }
                    val dx = offsets[at * 2] * scale
                    val dy = offsets[at * 2 + 1] * scale
                    px -= dx * (1f - share)
                    py -= dy * (1f - share)
                    push[j * 2] += dx * share
                    push[j * 2 + 1] += dy * share
                    last = j
                    lastContact[j] = i
                    if (other is OrderableUnit && first.formationGroupId != 0 &&
                        first.formationGroupId == other.formationGroupId) {
                        if (first.currentWaypoint == null) finishMove(other)
                        else if (other.currentWaypoint == null) finishMove(first)
                    }
                }
                push[i * 2] = px
                push[i * 2 + 1] = py
                lastContact[i] = last
            }
            for (i in 0 until count) {
                val contact = lastContact[i]
                if (contact < 0) continue
                val u = refs[i] as? OrderableUnit ?: continue
                u.lastCollisionTick = tick
                u.lastCollisionUnit = refs[contact]
                val dx = push[i * 2]
                val dy = push[i * 2 + 1]
                // Bound the sum in dense piles, not each neighbour's contribution.
                val d2 = dx * dx + dy * dy
                // Let a balanced pile rest instead of waking it for rounding noise.
                if (d2 < 1f / 65536f) continue
                val scale = if (d2 > 9f) 3f / sqrt(d2) else 1f
                u.pendingPushX += dx * scale
                u.pendingPushY += dy * scale
            }
        }

        private fun weight(u: OrderableUnit): Float {
            val mass = u.getDamageOutput()
            if (!(mass > 0f && mass < 1e30f)) return 1f
            return if (u.inFormation && u.queueLeader == null) mass * 2f else mass
        }

        private fun finishMove(unit: OrderableUnit) {
            val type = unit.currentWaypoint?.type ?: return
            if ((type == WaypointType.move || type == WaypointType.attackMove) &&
                RoomNavigation.canFinishOnContact(unit)) unit.popWaypoint()
        }
    }
}

/**
 * Cell slots wrap in memory only. Exact world-space distance rejects aliases.
 * Small bodies own pairs with earlier small bodies. Larger radii own the mixed
 * pairs, so a single oversized building cannot inflate every unit's query.
 */
internal class ContactGrid {
    private companion object {
        const val SIDE = 128
        const val CELLS = SIDE * SIDE
        const val CELL_SIZE = 24f
        const val MAX_CONTACTS = 16
    }

    var data = FloatArray(0)
        private set
    private var links = IntArray(0)
    var runs = 0
        private set
    var owners = IntArray(0)
        private set
    var ends = IntArray(0)
        private set
    var targets = IntArray(0)
        private set
    var offsets = FloatArray(0)
        private set

    fun reserve(capacity: Int) {
        if (capacity <= data.size / 4) return
        require(capacity <= Int.MAX_VALUE / (2 * MAX_CONTACTS))
        data = FloatArray(4 * capacity)
        links = IntArray(CELLS + 2 * capacity)
        owners = IntArray(capacity)
        ends = IntArray(capacity)
        targets = IntArray(MAX_CONTACTS * capacity)
        offsets = FloatArray(2 * targets.size)
    }

    fun set(i: Int, x: Float, y: Float, radius: Float, signedLayer: Int) {
        data[4 * i] = x
        data[4 * i + 1] = y
        data[4 * i + 2] = radius
        data[4 * i + 3] = signedLayer.toFloat()
    }

    fun active(i: Int) = data[4 * i + 3] > 0f

    private fun cell(value: Float) = kotlin.math.floor(value / CELL_SIZE).toInt()
    private fun slot(x: Int, y: Int) = (x and 127) + ((y and 127) shl 7)

    fun find(count: Int): Int {
        runs = 0
        if (count < 2) return 0
        val d = data
        val chain = links
        chain.fill(-1, 0, CELLS)
        // Insert small discs as we query. The grid contains only preceding
        // bodies, so even rejected candidates are never visited in reverse.
        var largeCount = 0
        var out = 0
        for (i in 0 until count) {
            if (d[i * 4 + 2] > CELL_SIZE / 2) {
                chain[CELLS + count + largeCount++] = i
                continue
            }
            out = query(i, true, out)
        }
        for (k in 0 until largeCount) insert(chain[CELLS + count + k])
        for (k in 0 until largeCount) out = query(chain[CELLS + count + k], false, out)
        return out / 2
    }

    private fun insert(i: Int) {
        val s = slot(cell(data[4 * i]), cell(data[4 * i + 1]))
        links[CELLS + i] = links[s]
        links[s] = i
    }

    // Specialize the two callers so the common small-disc loop has a fixed
    // three-row span and no ownership test for larger radii.
    @Suppress("NOTHING_TO_INLINE")
    private inline fun query(i: Int, small: Boolean, start: Int): Int {
        val d = data
        val chain = links
        var out = start
        val x = d[i * 4]
        val y = d[i * 4 + 1]
        val r = d[i * 4 + 2]
        val layer = d[i * 4 + 3]
        val cx = cell(x)
        val cy = cell(y)
        val span = if (small) 1 else kotlin.math.ceil(r * 2f / CELL_SIZE).toInt().coerceAtMost(SIDE / 2)
        val end = minOf(span, SIDE / 2 - 1)
        val limit = out + MAX_CONTACTS * 2
        val absLayer = kotlin.math.abs(layer)
        val targets = targets
        val offsets = offsets
        rows@ for (oy in -span..end) {
            val row = ((cy + oy) and 127) shl 7
            var ox = -span
            while (ox <= end) {
                var next = chain[row + ((cx + ox++) and 127)]
                while (next >= 0) {
                    val j = next
                    next = chain[CELLS + j]
                    val b = 4 * j
                    val other = d[b + 2]
                    val dx = d[b] - x
                    val dy = d[b + 1] - y
                    val d2 = dx * dx + dy * dy
                    val sum = r + other
                    if (!(d2 < sum * sum)) continue
                    if (!small && (other > r || (other == r && j >= i))) continue
                    val target = d[b + 3]
                    if ((layer < 0f && target < 0f) || absLayer != kotlin.math.abs(target)) continue
                    val distance = sqrt(d2)
                    val step = minOf(3f, (sum - distance) * 0.55f)
                    targets[out shr 1] = j
                    if (distance > 0f) {
                        val scale = step / distance
                        offsets[out] = dx * scale
                        offsets[out + 1] = dy * scale
                    } else {
                        offsets[out] = step
                        offsets[out + 1] = 0f
                    }
                    out += 2
                    if (out == limit) break@rows
                }
            }
        }
        if (out != start) {
            owners[runs] = i
            ends[runs++] = out shr 1
        }
        // Small discs are visited in insertion order. Reuse this query's cell.
        if (small) {
            val slot = slot(cx, cy)
            chain[CELLS + i] = chain[slot]
            chain[slot] = i
        }
        return out
    }
}
