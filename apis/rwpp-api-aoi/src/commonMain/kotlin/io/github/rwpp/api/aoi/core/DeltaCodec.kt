/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

package io.github.rwpp.api.aoi.core

import io.github.rwpp.api.aoi.api.i18n.AoiText
import java.io.DataInputStream
import java.io.DataOutputStream

internal object DeltaCodec {
    fun write(out: DataOutputStream, d: UnitDelta) {
        out.writeInt(d.handle)
        out.writeByte(d.mask)
        val v = d.value
        if (d.mask and UnitDelta.POSITION != 0) {
            out.writeFloat(v.x)
            out.writeFloat(v.y)
            out.writeFloat(v.height)
        }
        if (d.mask and UnitDelta.HEADING != 0) out.writeFloat(v.heading)
        if (d.mask and UnitDelta.HEALTH != 0) {
            out.writeFloat(v.hitPoints)
            out.writeFloat(v.maxHitPoints)
            out.writeFloat(v.shield)
            out.writeFloat(v.maxShield)
        }
        if (d.mask and UnitDelta.ACTIONS != 0) writeActions(out, v.actions)
        if (d.mask and UnitDelta.PROGRESS != 0) {
            out.writeFloat(v.buildProgress)
            out.writeByte(v.techLevel)
        }
        if (d.mask and UnitDelta.MOTION != 0) {
            out.writeFloat(v.velocityX)
            out.writeFloat(v.velocityY)
            out.writeFloat(v.moveSpeed)
        }
    }
    fun read(input: DataInputStream): UnitDelta {
        val handle = input.readInt()
        val mask = input.readUnsignedByte()
        require(handle > 0 && mask in 1..63)
        var v = ReplicaUnit(handle, 0, "", 0f, 0f, 1f, 0f)
        if (mask and UnitDelta.POSITION != 0) v = v.copy(x = finite(input), y = finite(input), height = finite(input))
        if (mask and UnitDelta.HEADING != 0) v = v.copy(heading = finite(input))
        if (mask and UnitDelta.HEALTH !=
            0
        ) {
            v = v.copy(
                hitPoints = nonnegative(input),
                maxHitPoints = nonnegative(input),
                shield = nonnegative(input),
                maxShield = nonnegative(input),
            )
        }
        if (mask and UnitDelta.ACTIONS != 0) v = v.copy(actions = readActions(input))
        if (mask and UnitDelta.PROGRESS != 0) {
            val progress = finite(input)
            val tech = input.readUnsignedByte()
            require(progress in 0f..1f && tech in 1..3)
            v = v.copy(buildProgress = progress, techLevel = tech)
        }
        if (mask and UnitDelta.MOTION !=
            0
        ) {
            v = v.copy(velocityX = finite(input), velocityY = finite(input), moveSpeed = nonnegative(input))
        }
        return UnitDelta(handle, mask, v)
    }
    fun writeActions(out: DataOutputStream, actions: List<PublicAction>) {
        require(actions.size <= 64)
        out.writeByte(actions.size)
        actions.forEach { action ->
            val bytes = action.id.toByteArray(Charsets.UTF_8)
            require(bytes.size in 1..128)
            out.writeByte(bytes.size)
            out.write(bytes)
            out.writeByte(action.kind.ordinal)
            out.writeBoolean(action.available)
        }
    }
    fun readActions(input: DataInputStream): List<PublicAction> {
        val count = input.readUnsignedByte()
        require(count <= 64)
        return List(count) {
            val length = input.readUnsignedByte()
            require(length in 1..128)
            val id = ByteArray(length).also(input::readFully).toString(Charsets.UTF_8)
            val kind =
                ActionKind.entries.getOrNull(input.readUnsignedByte())
                    ?: error(AoiText.text("veil.deltacodec.90380774"))
            PublicAction(id, kind, input.readBoolean())
        }
    }
    fun finite(input: DataInputStream): Float = input.readFloat().also { require(it.isFinite()) }
    private fun nonnegative(input: DataInputStream): Float = finite(input).also { require(it >= 0) }
}
