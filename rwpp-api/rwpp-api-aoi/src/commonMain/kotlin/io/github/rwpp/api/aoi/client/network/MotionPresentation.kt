/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.aoi.client.network

import io.github.rwpp.api.aoi.core.CommandKind
import io.github.rwpp.api.aoi.core.CommandReceipt
import io.github.rwpp.api.aoi.core.ReplicaUnit
import kotlin.math.exp
import kotlin.math.hypot

data class PresentedPosition(val x: Float, val y: Float)

/** Bounded visual prediction only. Authority, fog, health, production and resources never change here. */
class MotionPresentation(private val team: Int, private val tickHz: Int, private val horizonMillis: Int) {
    init {
        require(team >= 0 && tickHz in 1..120 && horizonMillis in 50..500)
    }

    private data class Track(
        var unit: ReplicaUnit,
        var sampleTick: Long,
        var sampledAt: Long,
        var x: Float,
        var y: Float,
    )

    private class Order(val submission: CommandSubmission, val intent: CommandIntent, val createdAt: Long) {
        val handles = intent.unitHandles.toMutableSet()
        var accepted = false
    }
    private val tracks = LinkedHashMap<Int, Track>()
    private val orders = LinkedHashMap<Long, Order>()
    private val active = HashMap<Int, Order>()
    private var lastFrame = 0L

    fun accept(units: Map<Int, ReplicaUnit>, sampleTicks: Map<Int, Long>, tick: Long, now: Long) {
        (tracks.keys - units.keys).forEach { handle ->
            tracks.remove(handle)
            retire(handle)
        }
        units.forEach { (handle, unit) ->
            val sample = sampleTicks[handle] ?: tick
            val track = tracks[handle]
            val sampledAt = now - ((tick - sample).coerceAtLeast(0) * 1_000_000_000L / tickHz)
            if (track == null || track.unit.type != unit.type || track.unit.ownerTeam != unit.ownerTeam) {
                retire(handle)
                tracks[handle] = Track(unit, sample, sampledAt, unit.x, unit.y)
            } else {
                if (sample != track.sampleTick) {
                    val error = hypot((track.x - unit.x).toDouble(), (track.y - unit.y).toDouble())
                    val snap = maxOf(32.0, unit.moveSpeed * tickHz * horizonMillis / 500.0)
                    if (error > snap) {
                        track.x = unit.x
                        track.y = unit.y
                    }
                    track.sampleTick = sample
                    track.sampledAt = sampledAt
                }
                track.unit = unit
            }
            val order = active[handle]
            if (order != null &&
                (unit.ownerTeam != team || (order.accepted && sample >= order.submission.executeTick))
            ) {
                retire(handle)
            }
        }
    }

    fun predict(intent: CommandIntent, submission: CommandSubmission, now: Long) {
        // A fresh unsupported order supersedes previous movement without predicting combat/economy.
        intent.unitHandles.forEach(::retire)
        if (intent.kind !in setOf(CommandKind.MOVE, CommandKind.REVERSE_MOVE, CommandKind.STOP) ||
            !intent.x.isFinite() || !intent.y.isFinite() || orders.size >= 128
        ) {
            return
        }
        val eligible = intent.unitHandles.filter { tracks[it]?.unit?.ownerTeam == team }
        if (eligible.isEmpty()) return
        val order = Order(submission, intent.copy(unitHandles = eligible.toList()), now)
        orders[submission.sequence] = order
        eligible.forEach { active[it] = order }
    }

    fun receipts(receipts: List<CommandReceipt>) {
        receipts.forEach { receipt ->
            val order = orders[receipt.sequence] ?: return@forEach
            if (!receipt.accepted) order.handles.toList().forEach(::retire) else order.accepted = true
        }
    }

    /** Passability examines public terrain; a rejected segment freezes prediction until correction. */
    fun advance(
        now: Long,
        passable: (Int, Float, Float, Float, Float) -> Boolean = { _, _, _, _, _ -> true },
    ): Map<Int, PresentedPosition> {
        val dt = if (lastFrame == 0L) 0.0 else ((now - lastFrame) / 1_000_000_000.0).coerceIn(0.0, 0.05)
        lastFrame = now
        orders.values.toList().filter { now - it.createdAt >= horizonMillis * 1_000_000L }
            .forEach { it.handles.toList().forEach(::retire) }
        val result = LinkedHashMap<Int, PresentedPosition>(tracks.size)
        tracks.forEach { (handle, track) ->
            val unit = track.unit
            val order = active[handle]
            var x: Float
            var y: Float
            if (order != null) {
                x = track.x
                y = track.y
                if (order.intent.kind == CommandKind.MOVE || order.intent.kind == CommandKind.REVERSE_MOVE) {
                    val dx = order.intent.x - x
                    val dy = order.intent.y - y
                    val distance = hypot(dx.toDouble(), dy.toDouble())
                    if (distance > 0) {
                        val step = minOf(distance, unit.moveSpeed * tickHz * dt)
                        x += (dx / distance * step).toFloat()
                        y += (dy / distance * step).toFloat()
                    }
                }
            } else {
                val age = ((now - track.sampledAt) / 1_000_000_000.0).coerceIn(0.0, horizonMillis / 1000.0)
                val targetX = unit.x + (unit.velocityX * tickHz * age).toFloat()
                val targetY = unit.y + (unit.velocityY * tickHz * age).toFloat()
                val blend = (1 - exp(-dt / 0.08)).toFloat()
                x = track.x + (targetX - track.x) * blend
                y = track.y + (targetY - track.y) * blend
            }
            if (x.isFinite() && y.isFinite() && passable(handle, track.x, track.y, x, y)) {
                track.x = x
                track.y = y
            } else if (order == null) {
                // Public terrain limits speculative movement, never an authoritative correction.
                track.x = unit.x
                track.y = unit.y
            }
            result[handle] = PresentedPosition(track.x, track.y)
        }
        return result
    }
    private fun retire(handle: Int) {
        val order = active.remove(handle) ?: return
        order.handles.remove(handle)
        if (order.handles.isEmpty()) orders.remove(order.submission.sequence)
    }
    fun clear() {
        tracks.clear()
        active.clear()
        orders.clear()
        lastFrame = 0
    }
}
