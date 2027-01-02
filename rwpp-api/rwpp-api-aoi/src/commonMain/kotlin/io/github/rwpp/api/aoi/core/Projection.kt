/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.aoi.core


import io.github.rwpp.api.aoi.api.i18n.AoiText
import kotlin.math.floor

/** librg-style chunks are a coarse index, never the visibility authority. */
class ChunkIndex(private val entities: List<EntityState>, private val cellSize: Float = 256f) {
    internal val wholeWorld by lazy(LazyThreadSafetyMode.NONE) { entities.sortedBy { it.id } }
    private val cells = HashMap<Long, MutableList<EntityState>>()
    private val owners = HashMap<Int, MutableList<EntityState>>()
    private var indexed = false
    private var cachedWorld: WorldSnapshot? = null
    private val teamViews = HashMap<Int, List<EntityState>>()

    init {
        require(cellSize.isFinite() && cellSize > 0)
        entities.forEach {
            require(it.x.isFinite() && it.y.isFinite() && it.hitPoints.isFinite() && it.heading.isFinite())
        }
    }

    fun visible(world: WorldSnapshot, team: Int): List<EntityState> {
        if (cachedWorld !== world) {
            cachedWorld = world
            teamViews.clear()
        }
        return teamViews.getOrPut(team) {
            val regions = world.visibility.regions(team)
            val candidates = if (regions == null) world.entities else query(regions, team)
            candidates.filter { it.ownerTeam == team || world.visibility.visible(team, it) }.sortedBy { it.id }
        }
    }

    fun query(regions: List<InterestRegion>, ownerTeam: Int): List<EntityState> {
        if (!indexed) {
            for (entity in entities) {
                cells.getOrPut(key(cell(entity.x), cell(entity.y))) { ArrayList() }.add(entity)
                owners.getOrPut(entity.ownerTeam) { ArrayList() }.add(entity)
            }
            indexed = true
        }
        val result = LinkedHashMap<Long, EntityState>()
        owners[ownerTeam]?.forEach { result[it.id] = it }
        regions.forEach { r ->
            require(listOf(r.minX, r.minY, r.maxX, r.maxY).all(Float::isFinite))
            val x0 = cell(r.minX)
            val x1 = cell(r.maxX)
            val y0 = cell(r.minY)
            val y1 = cell(r.maxY)
            require(x1 >= x0 && y1 >= y0)
            // Large regions iterate occupied cells, avoiding billions of empty bucket lookups.
            val width = x1.toLong() - x0 + 1
            val height = y1.toLong() - y0 + 1
            if (width > 4096 || height > 4096 || width * height > cells.size.toLong() * 4 + 64) {
                cells.forEach { (k, values) ->
                    val x = (k shr 32).toInt()
                    val y = k.toInt()
                    if (x in x0..x1 && y in y0..y1) {
                        values.forEach { result[it.id] = it }
                    }
                }
            } else {
                for (x in x0..x1) {
                    for (y in y0..y1) {
                        cells[key(x, y)]?.forEach { result[it.id] = it }
                    }
                }
            }
        }
        return result.values.toList()
    }

    private fun cell(v: Float) = floor(v.toDouble() / cellSize).toInt()

    private fun key(x: Int, y: Int) = (x.toLong() shl 32) or (y.toLong() and 0xffffffffL)
}

class ProjectionSession(
    val team: Int,
    private val maxVisibleEntities: Int = 100_000,
    private val policy: ReplicationPolicy? = null,
    private val localSimulation: Boolean = false,
    observer: Boolean = false,
    private val fullWorld: Boolean = false,
) {
    private val aliases = HashMap<Long, Int>()
    private val identities = HashMap<Int, Long>()
    private var baseline = HashMap<Int, ReplicaUnit>()
    private var nextHandle = 1
    private var first = true
    private val priorities = HashMap<Int, Long>()
    private val sentTicks = HashMap<Int, Long>()
    private var budget = 0.0
    private var budgetTick = -1L
    private val observations = HashMap<Int, Pair<EntityState, Long>>()
    private var observer = observer
    internal var nativeCorrections = false

    fun setObserver(value: Boolean) {
        observer = value
    }

    fun resolve(handle: Int): Long? = identities[handle]

    fun identities(): Map<Long, Int> = aliases.filterValues { it in baseline }

    fun project(
        world: WorldSnapshot,
        index: ChunkIndex,
        full: Boolean = false,
        excludedIds: Set<Long> = emptySet(),
    ): ProjectionFrame {
        val visible = (if (observer || fullWorld) index.wholeWorld else index.visible(world, team))
            .filterNot { it.id in excludedIds }
        require(visible.size <= maxVisibleEntities) { AoiText.text("veil.projection.14867744") }
        val currentIds = visible.mapTo(HashSet()) { it.id }
        val forgotten = ArrayList<Int>()
        val iterator = aliases.entries.iterator()
        while (iterator.hasNext()) {
            val e = iterator.next()
            if (e.key !in currentIds) {
                if (baseline.containsKey(e.value)) {
                    forgotten.add(e.value)
                }
                identities.remove(e.value)
                baseline.remove(e.value)
                priorities.remove(e.value)
                sentTicks.remove(e.value)
                iterator.remove()
                observations.remove(e.value)
            }
        }
        val current = HashMap<Int, ReplicaUnit>(visible.size)
        visible.forEach { e ->
            val handle = aliases.getOrPut(e.id) {
                check(nextHandle < Int.MAX_VALUE) { AoiText.text("veil.projection.5307cbec") }
                nextHandle++.also { identities[it] = e.id }
            }
            val actions = if (world.visibility.canControl(team, e)) e.actions else emptyList()
            val before = baseline[handle]
            if (localSimulation && !full && before != null && before.type == e.type && before.ownerTeam == e.ownerTeam) {
                // Native guests simulate between samples. Only send changes for already admitted
                // units, staggered by handle so large battles don't burst on the same tick.
                val sample = nativeCorrections && policy != null &&
                    (world.tick + handle) % policy.interval == 0L
                // Idle hover/bob animation is private to each renderer.
                if (sample && (before.x != e.x || before.y != e.y ||
                        before.hitPoints != e.hitPoints || before.shield != e.shield ||
                        before.maxHitPoints != e.maxHitPoints || before.maxShield != e.maxShield)
                ) {
                    current[handle] = before.copy(
                        x = e.x, y = e.y, height = e.height, actions = actions,
                        hitPoints = e.hitPoints.coerceAtLeast(0f), maxHitPoints = e.maxHitPoints,
                        shield = e.shield.coerceAtLeast(0f), maxShield = e.maxShield,
                    )
                } else if (before.actions != actions) current[handle] = before.copy(actions = actions)
                return@forEach
            }
            val observed = observations[handle]
            val elapsed = if (observed == null) 0 else world.tick - observed.second
            val speed = e.moveSpeed.coerceIn(0f, 100f)
            val vx = if (elapsed > 0) ((e.x - observed!!.first.x) / elapsed).coerceIn(-speed, speed) else e.velocityX
            val vy = if (elapsed > 0) ((e.y - observed!!.first.y) / elapsed).coerceIn(-speed, speed) else e.velocityY
            observations[handle] = e to world.tick

            fun quantize(value: Float, scale: Double): Float = if (policy == null) {
                value
            } else {
                (kotlin.math.round(value.toDouble() * scale) / scale).toFloat()
            }
            current[handle] = ReplicaUnit(
                handle,
                e.ownerTeam,
                e.type,
                quantize(e.x, 16.0),
                quantize(e.y, 16.0),
                e.hitPoints,
                quantize(e.heading, 16.0),
                actions,
                e.height,
                e.maxHitPoints,
                e.shield,
                e.maxShield,
                e.buildProgress,
                e.techLevel,
                quantize(vx, 256.0),
                quantize(vy, 256.0),
                e.moveSpeed,
            )
        }
        val isFull = full || first
        if (policy != null && world.tick > budgetTick) {
            val elapsed = if (budgetTick < 0) 1 else world.tick - budgetTick
            budget = minOf(
                policy.bytesPerSecond.toDouble(),
                budget + elapsed * policy.bytesPerSecond.toDouble() / policy.tickHz,
            )
            budgetTick = world.tick
        }
        val upserts = ArrayList<ReplicaUnit>()
        val deltas = ArrayList<UnitDelta>()

        data class Candidate(val unit: ReplicaUnit, val delta: UnitDelta?, val score: Long, val eligible: Boolean)

        val candidates = current.values.mapNotNull { unit ->
            val before = baseline[unit.handle]
            val enter =
                isFull || before == null || before.type != unit.type || before.ownerTeam != unit.ownerTeam
            val delta = if (enter) null else UnitDelta.between(before, unit)
            if (!enter && delta == null) {
                priorities.remove(unit.handle)
                return@mapNotNull null
            }
            val age = world.tick - (sentTicks[unit.handle] ?: world.tick)
            val score = minOf(
                Long.MAX_VALUE / 2,
                (priorities[unit.handle] ?: 0) +
                    (if (unit.ownerTeam == team) 1024 else 512) + minOf(age, 1_000_000) * 12,
            )
            priorities[unit.handle] = score
            val urgent = enter || delta!!.mask and (UnitDelta.HEALTH or UnitDelta.ACTIONS) != 0 ||
                ((before.velocityX != 0f || before.velocityY != 0f) && unit.velocityX == 0f && unit.velocityY == 0f)
            Candidate(unit, delta, score, policy == null || urgent || age >= policy.interval)
        }.sortedWith(compareByDescending<Candidate> { it.score }.thenBy { it.unit.handle })
        candidates.forEach { candidate ->
            if (!candidate.eligible) return@forEach
            val cost =
                if (candidate.delta ==
                    null
                ) {
                    WireCodec.unitBytes(candidate.unit)
                } else {
                    WireCodec.deltaBytes(candidate.delta)
                }
            // Native group entry is atomic; a partial admission would split combat dependencies.
            if (!isFull && policy != null && cost > budget &&
                !(localSimulation && candidate.delta == null)
            ) {
                return@forEach
            }
            if (candidate.delta == null) upserts.add(candidate.unit) else deltas.add(candidate.delta)
            baseline[candidate.unit.handle] = candidate.unit
            sentTicks[candidate.unit.handle] = world.tick
            priorities[candidate.unit.handle] = 0
            if (!isFull && policy != null) {
                budget -= cost
            }
        }
        upserts.sortBy { it.handle }
        deltas.sortBy { it.handle }
        forgotten.sort()
        first = false
        // Hiding and destruction have exactly the same wire representation.
        return ProjectionFrame(world.tick, isFull, upserts, if (isFull) emptyList() else forgotten, deltas)
    }
}
