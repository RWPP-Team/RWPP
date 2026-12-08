/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("ArrayInDataClass")

package io.github.rwpp.api.aoi.client.rwml

import io.github.rwpp.api.aoi.core.CommandReceipt
import io.github.rwpp.api.aoi.core.WireCodec
import io.github.rwpp.api.game.impl.RoomCommandBudget
import io.github.rwpp.api.game.impl.RwppOperationPacket

/** Admission happens on receipt. A paused match cannot accumulate an unbounded input burst. */
internal class AoiInputGate<T : Any>(private val capacity: Int) {
    data class Input<T>(val team: Int, val peer: T, val bytes: ByteArray, val operation: Boolean, val arrival: Long)

    private class Seat<T> {
        val budget = RoomCommandBudget()
        val queued = IntArray(2)
        var receiptPeer: T? = null
        val rejections = LinkedHashSet<Long>()
    }

    private val queue = ArrayDeque<Input<T>>()
    private val seats = HashMap<Int, Seat<T>>()
    private var queuedOperations = 0

    @Synchronized
    fun receive(team: Int, peer: T, bytes: ByteArray, operation: Boolean, now: Long = System.nanoTime(),
                gameplayAllowed: Boolean = true) {
        val seat = seats.getOrPut(team) { Seat() }
        val sequence = if (operation) null else WireCodec.commandSequence(bytes)
        val allowed = when {
            operation -> gameplayAllowed && seat.budget.operation(now)
            sequence != null -> gameplayAllowed && seat.budget.ordinary(now)
            else -> seat.budget.recovery(now, WireCodec.isFullResync(bytes))
        }
        val kind = if (operation) 1 else 0
        val seatLimit = if (operation) 12 else 36
        val pooledSpace = if (operation) queue.size < capacity else queue.size - queuedOperations < capacity * 3 / 4
        if (allowed && seat.queued[kind] < seatLimit && pooledSpace && queue.size < capacity) {
            seat.queued[kind]++
            if (operation) queuedOperations++
            queue.addLast(Input(team, peer, bytes, operation, now))
            return
        }
        if (seat.receiptPeer === peer && seat.rejections.size >= MAX_REJECTIONS) return
        val sequences = if (operation) RwppOperationPacket.sequences(bytes) else sequence?.let { it..it } ?: return
        recordRejection(seat, peer, sequences)
    }

    @Synchronized
    fun reject(team: Int, peer: T, sequences: LongRange) {
        if (!sequences.isEmpty()) seats[team]?.let { recordRejection(it, peer, sequences) }
    }

    private fun recordRejection(seat: Seat<T>, peer: T, sequences: LongRange) {
        if (seat.receiptPeer !== peer) {
            seat.receiptPeer = peer
            seat.rejections.clear()
        }
        for (rejected in sequences) {
            if (seat.rejections.size == MAX_REJECTIONS) break
            seat.rejections.add(rejected)
        }
    }

    @Synchronized
    fun poll(): Input<T>? = queue.removeFirstOrNull()?.also {
        seats.getValue(it.team).queued[if (it.operation) 1 else 0]--
        if (it.operation) queuedOperations--
    }

    @Synchronized
    fun admitExpanded(team: Int, now: Long, commands: Int): Boolean =
        seats[team]?.budget?.expanded(now, commands) == true

    @Synchronized
    fun rejected(team: Int, peer: T): List<CommandReceipt> {
        val seat = seats[team] ?: return emptyList()
        if (seat.receiptPeer !== peer || seat.rejections.isEmpty()) return emptyList()
        return seat.rejections.map { CommandReceipt(it, false) }.also { seat.rejections.clear() }
    }

    @Synchronized
    fun clear() {
        queue.clear()
        seats.clear()
        queuedOperations = 0
    }

    private companion object {
        const val MAX_REJECTIONS = 128
    }
}
