/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNNECESSARY_NOT_NULL_ASSERTION")

package io.github.rwpp.api.aoi.client.rwml

import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.gameFramework.GameObject
import io.github.rwpp.api.aoi.accessor.OrderableUnitPathAccess
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import com.corrodinggames.rts.game.units.Unit as GameUnit

/** Appended to opaque native bytes; these collision/path fields are absent from native write/read. */
internal object NativeCollisionStateSidecar {
    private const val MAGIC = 0x414f4353 // AOCS
    private const val FOOTER = 0x53434f41 // SCOA
    private const val VERSION = 1
    private const val MAX_NEIGHBORS = 10
    private const val MAX_PAYLOAD = 256

    data class State(
        val unitId: Long,
        val collisionLayer: Int,
        val flags: Int,
        val nextCollisionCheckMillis: Int,
        val lastCollisionUnitId: Long,
        val lastCollisionTick: Int,
        val pathRetryCount: Byte,
        val neighbors: List<Pair<Long, Float>>,
    )

    /** Out-of-component and stale neighbors use the owning unit as a safe no-op sentinel. */
    fun append(unit: OrderableUnit, nativeBytes: ByteArray, memberIds: Set<Long>, tick: Int): ByteArray {
        val count = unit.nearbyCollisionCount.toInt()
        check(count in 0..MAX_NEIGHBORS) { "Invalid collision count for unit ${unit.id}" }
        val cachedUnits = unit.nearbyCollisionUnits
        val cachedDists = unit.nearbyCollisionDists
        check(
            count == 0 || (
                cachedUnits != null && cachedDists != null &&
                    cachedUnits.size >= count && cachedDists.size >= count
                ),
        ) {
            "Collision cache is incomplete for unit ${unit.id}"
        }
        val neighbors = ArrayList<Pair<Long, Float>>(count)
        for (index in 0 until count) {
            val candidate = cachedUnits!![index]
            val distance = cachedDists!![index]
            check(distance.isFinite() && distance >= 0f) { "Invalid collision distance for unit ${unit.id}" }
            val range = unit.radius + (candidate?.radius ?: 0f) + if (unit.isMoving) 7f else 5f
            val relevant = candidate != null && !candidate.removed && candidate.id in memberIds &&
                kotlin.math.abs(unit.x - candidate.x) <= range &&
                kotlin.math.abs(unit.y - candidate.y) <= range
            neighbors += (if (relevant) candidate!!.id else unit.id) to distance
        }

        val last = unit.lastCollisionUnit
        val lastRange = unit.radius + (last?.radius ?: 0f) + 7f
        val lastId = if (last != null && !last.removed && last.id in memberIds &&
            kotlin.math.abs(unit.x - last.x) <= lastRange &&
            kotlin.math.abs(unit.y - last.y) <= lastRange &&
            (unit.lastCollisionTick == tick || unit.lastCollisionTick == tick - 1)
        ) {
            last.id
        } else {
            0L
        }
        val flags = (if (unit.positionDirty) 1 else 0) or
            (if (unit.needsCollisionRecheck) 2 else 0)
        val payloadBytes = ByteArrayOutputStream(128)
        DataOutputStream(payloadBytes).use { output ->
            output.writeInt(MAGIC)
            output.writeInt(VERSION)
            output.writeLong(unit.id)
            output.writeInt(unit.collisionLayer)
            output.writeByte(flags)
            output.writeInt(unit.nextCollisionCheckMillis)
            output.writeLong(lastId)
            output.writeInt(unit.lastCollisionTick)
            output.writeByte((unit as OrderableUnitPathAccess).veilPathRetryCount().toInt())
            output.writeByte(count)
            neighbors.forEach { (id, distance) ->
                output.writeLong(id)
                output.writeFloat(distance)
            }
        }
        val payload = payloadBytes.toByteArray()
        check(payload.size <= MAX_PAYLOAD)
        val result = ByteArray(nativeBytes.size + payload.size + 8)
        nativeBytes.copyInto(result)
        val trailer = ByteArrayOutputStream(payload.size + 8)
        DataOutputStream(trailer).use { output ->
            output.writeInt(payload.size)
            output.writeInt(FOOTER)
        }
        payload.copyInto(result, nativeBytes.size)
        trailer.toByteArray().copyInto(result, nativeBytes.size + payload.size)
        return result
    }

    /** Null means absent or malformed. Production group restore treats that as a failed baseline. */
    fun read(bytes: ByteArray, expectedUnitId: Long, memberIds: Set<Long>): State? {
        if (bytes.size < 8) return null
        val footerInput = DataInputStream(ByteArrayInputStream(bytes, bytes.size - 8, 8))
        val payloadLength = footerInput.readInt()
        if (footerInput.readInt() != FOOTER || payloadLength !in 39..MAX_PAYLOAD) return null
        val start = bytes.size - 8 - payloadLength
        if (start < 0) return null
        return runCatching {
            DataInputStream(ByteArrayInputStream(bytes, start, payloadLength)).use { input ->
                if (input.readInt() != MAGIC || input.readInt() != VERSION) return null
                val unitId = input.readLong()
                val collisionLayer = input.readInt()
                val flags = input.readUnsignedByte()
                val nextCheck = input.readInt()
                val lastId = input.readLong()
                val lastTime = input.readInt()
                val retry = input.readByte()
                val count = input.readUnsignedByte()
                if (unitId != expectedUnitId || flags and 0xfc != 0 || count > MAX_NEIGHBORS ||
                    input.available() != count * 12 || (lastId != 0L && lastId !in memberIds)
                ) {
                    return null
                }
                val neighbors = ArrayList<Pair<Long, Float>>(count)
                repeat(count) {
                    val id = input.readLong()
                    val distance = input.readFloat()
                    if (id != unitId && id !in memberIds) return null
                    if (!distance.isFinite() || distance < 0f) return null
                    neighbors += id to distance
                }
                State(unitId, collisionLayer, flags, nextCheck, lastId, lastTime, retry, neighbors)
            }
        }.getOrNull()
    }

    fun restore(unit: OrderableUnit, state: State, objectsById: Map<Long, GameObject>): Boolean {
        if (unit.id != state.unitId) return false
        val resolved = state.neighbors.map { (id, distance) ->
            val target = objectsById[id] as? GameUnit ?: return false
            target to distance
        }
        val last = if (state.lastCollisionUnitId == 0L) {
            null
        } else {
            objectsById[state.lastCollisionUnitId] as? GameUnit ?: return false
        }
        val units = arrayOfNulls<GameUnit>(MAX_NEIGHBORS)
        val distances = FloatArray(MAX_NEIGHBORS)
        resolved.forEachIndexed { index, (target, distance) ->
            units[index] = target
            distances[index] = distance
        }
        unit.collisionLayer = state.collisionLayer
        unit.positionDirty = state.flags and 1 != 0
        unit.needsCollisionRecheck = state.flags and 2 != 0
        unit.nextCollisionCheckMillis = state.nextCollisionCheckMillis
        unit.lastCollisionUnit = last
        unit.lastCollisionTick = state.lastCollisionTick
        unit.nearbyCollisionUnits = units
        unit.nearbyCollisionDists = distances
        unit.nearbyCollisionCount = resolved.size.toByte()
        (unit as OrderableUnitPathAccess).veilSetPathRetryCount(state.pathRetryCount)
        return true
    }
}
