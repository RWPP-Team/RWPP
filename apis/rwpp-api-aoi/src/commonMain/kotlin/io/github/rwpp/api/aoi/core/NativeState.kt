/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

@file:Suppress("UNNECESSARY_NOT_NULL_ASSERTION", "ArrayInDataClass")

package io.github.rwpp.api.aoi.core

import io.github.rwpp.api.aoi.api.i18n.AoiText
import java.io.*
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.Inflater

data class NativeContinuity(
    val controlHash: Long,
    val hitPoints: Float,
    val shield: Float,
    val buildProgress: Float,
    val unitRandomSeed: Int,
    val peaceful: Boolean,
) {
    init {
        require(hitPoints.isFinite() && hitPoints >= 0f)
        require(shield.isFinite() && shield >= 0f)
        require(buildProgress.isFinite() && buildProgress in 0f..1f)
    }
}

/** Only objects already admitted to this player's interest set may appear here. */
data class NativeObjectState(
    val handle: Int,
    val simulationId: Long,
    val type: String,
    val x: Float,
    val y: Float,
    val height: Float,
    val bytes: ByteArray,
    val continuity: NativeContinuity? = null,
) {
    val projectile get() = handle < 0
}
data class NativeStateFrame(
    val tick: Long,
    val objects: List<NativeObjectState>,
    val timeMillis: Int = (tick * 16).toInt(),
    val randomSeed: Int = 0,
)
data class NativeStatePart(val tick: Long, val index: Int, val count: Int, val payload: ByteArray)

/** Reliable native checkpoints: XOR against the last transmitted body, then DEFLATE. */
object NativeStateCodec {
    const val MAX_BODY = 64 * 1024
    const val MAX_FRAME = 64 * 1024 * 1024
    private const val PART = 48_000
    fun encode(frame: NativeStateFrame, baseline: MutableMap<Int, ByteArray>): List<NativeStatePart> {
        require(frame.tick >= 0 && frame.timeMillis >= 0 && frame.objects.size <= 100_000)
        val output = ByteArrayOutputStream()
        val next = HashMap<Int, ByteArray>()
        DataOutputStream(output).use { out ->
            out.writeInt(frame.timeMillis)
            out.writeInt(frame.randomSeed)
            out.writeInt(frame.objects.size)
            frame.objects.forEach { obj ->
                require(obj.handle != 0 && obj.simulationId > 0 && obj.bytes.size in 1..MAX_BODY)
                require(!obj.projectile || obj.continuity == null)
                require(obj.type.length in 1..128 && listOf(obj.x, obj.y, obj.height).all(Float::isFinite))
                require(next.put(obj.handle, obj.bytes.copyOf()) == null)
                val before = baseline[obj.handle]
                val full = compress(obj.bytes)
                val delta = if (before?.size == obj.bytes.size) {
                    compress(ByteArray(before.size) { (before[it].toInt() xor obj.bytes[it].toInt()).toByte() })
                } else {
                    null
                }
                val useDelta = delta != null && delta.size < full.size
                val encoded = if (useDelta) delta!! else full
                out.writeInt(obj.handle)
                out.writeLong(obj.simulationId)
                out.writeUTF(obj.type)
                out.writeFloat(obj.x)
                out.writeFloat(obj.y)
                out.writeFloat(obj.height)
                out.writeBoolean(useDelta)
                out.writeInt(obj.bytes.size)
                out.writeLong(if (useDelta) crc(before!!) else 0)
                out.writeLong(crc(obj.bytes))
                out.writeInt(encoded.size)
                out.write(encoded)
                out.writeBoolean(obj.continuity != null)
                obj.continuity?.let { continuity ->
                    out.writeLong(continuity.controlHash)
                    out.writeFloat(continuity.hitPoints)
                    out.writeFloat(continuity.shield)
                    out.writeFloat(continuity.buildProgress)
                    out.writeInt(continuity.unitRandomSeed)
                    out.writeBoolean(continuity.peaceful)
                }
                require(output.size() <= MAX_FRAME)
            }
        }
        val bytes = output.toByteArray()
        val count = (bytes.size + PART - 1) / PART
        require(count in 1..WireCodec.MAX_PARTS)
        baseline.clear()
        baseline.putAll(next)
        return List(count) { index ->
            NativeStatePart(
                frame.tick,
                index,
                count,
                bytes.copyOfRange(index * PART, minOf(bytes.size, (index + 1) * PART)),
            )
        }
    }
    fun decode(tick: Long, bytes: ByteArray, baseline: Map<Int, ByteArray>): NativeStateFrame {
        require(bytes.size in 12..MAX_FRAME)
        val input = DataInputStream(ByteArrayInputStream(bytes))
        val time = input.readInt()
        val seed = input.readInt()
        require(time >= 0)
        val count = input.readInt()
        require(count in 0..100_000)
        val identities = HashSet<Int>()
        val simulationIds = HashSet<Long>()
        val objects = List(count) {
            val handle = input.readInt()
            val id = input.readLong()
            val type = input.readUTF()
            val x = input.readFloat()
            val y = input.readFloat()
            val z = input.readFloat()
            require(handle != 0 && id > 0 && identities.add(handle) && simulationIds.add(id))
            require(type.length in 1..128 && listOf(x, y, z).all(Float::isFinite))
            require((handle < 0) == (type == "@projectile"))
            val delta = input.readBoolean()
            val size = input.readInt()
            val oldCrc = input.readLong()
            val newCrc = input.readLong()
            val length = input.readInt()
            require(size in 1..MAX_BODY && length in 1..(MAX_BODY + 128) && length <= input.available())
            val body = decompress(ByteArray(length).also(input::readFully), size)
            if (delta) {
                val before = requireNotNull(baseline[handle]) { AoiText.text("veil.nativestate.30eac60d") }
                require(before.size == size && crc(before) == oldCrc)
                body.indices.forEach { body[it] = (body[it].toInt() xor before[it].toInt()).toByte() }
            } else {
                require(oldCrc == 0L)
            }
            require(crc(body) == newCrc) { AoiText.text("veil.nativestate.ea8cec24") }
            val continuity = if (input.readBoolean()) {
                NativeContinuity(
                    input.readLong(),
                    input.readFloat(),
                    input.readFloat(),
                    input.readFloat(),
                    input.readInt(),
                    input.readBoolean(),
                )
            } else {
                null
            }
            require(handle >= 0 || continuity == null)
            NativeObjectState(handle, id, type, x, y, z, body, continuity)
        }
        require(input.available() == 0)
        return NativeStateFrame(tick, objects, time, seed)
    }
    private fun crc(bytes: ByteArray) = CRC32().apply { update(bytes) }.value
    private fun compress(bytes: ByteArray): ByteArray {
        val compressor = Deflater(1)
        try {
            compressor.setInput(bytes)
            compressor.finish()
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            while (!compressor.finished()) {
                val n = compressor.deflate(buffer)
                check(n > 0)
                output.write(buffer, 0, n)
            }
            return output.toByteArray()
        } finally {
            compressor.end()
        }
    }
    private fun decompress(bytes: ByteArray, size: Int): ByteArray {
        val inflater = Inflater()
        try {
            inflater.setInput(bytes)
            val output = ByteArray(size)
            var offset = 0
            while (!inflater.finished() && offset < size) {
                val n = inflater.inflate(output, offset, size - offset)
                require(n > 0)
                offset += n
            }
            // Consume the trailer even if the output buffer was filled exactly.
            if (!inflater.finished()) require(inflater.inflate(ByteArray(1)) == 0)
            require(offset == size && inflater.finished() && inflater.remaining == 0)
            return output
        } finally {
            inflater.end()
        }
    }
}

class NativeStateAssembler(private val maxObjects: Int) {
    private var pendingTick = -1L
    private var count = 0
    private val pending = ByteArrayOutputStream()
    private var index = 0
    private var lastTick = -1L
    private var baseline = emptyMap<Int, ByteArray>()
    fun accept(part: NativeStatePart): NativeStateFrame? {
        require(part.tick >= 0 && part.count in 1..WireCodec.MAX_PARTS && part.index in 0 until part.count)
        require(part.payload.size in 1..48_000)
        if (part.index == 0) {
            require(index == 0 && part.tick >= lastTick)
            pendingTick = part.tick
            count = part.count
            pending.reset()
        }
        require(part.tick == pendingTick && part.count == count && part.index == index++)
        require(pending.size() + part.payload.size <= NativeStateCodec.MAX_FRAME)
        pending.write(part.payload)
        if (index != count) return null
        val frame = NativeStateCodec.decode(part.tick, pending.toByteArray(), baseline)
        require(frame.objects.count { !it.projectile } <= maxObjects)
        baseline = frame.objects.associate { it.handle to it.bytes }
        lastTick = frame.tick
        index = 0
        pending.reset()
        return frame
    }
}
