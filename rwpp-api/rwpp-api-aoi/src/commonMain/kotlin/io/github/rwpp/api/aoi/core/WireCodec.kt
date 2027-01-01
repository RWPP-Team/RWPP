/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

@file:Suppress("UNUSED_PARAMETER", "unused", "ArrayInDataClass")

package io.github.rwpp.api.aoi.core

import io.github.rwpp.api.aoi.api.i18n.AoiText
import io.github.rwpp.api.aoi.host.LobbyCodec
import io.github.rwpp.api.aoi.host.LobbyState
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

sealed interface ClientMessage {
    data class Command(val command: ClientCommand) : ClientMessage
    data class Chat(val text: String) : ClientMessage
    data class ProbeReply(val token: Long) : ClientMessage
    data class GroupResync(val refs: List<GroupRef>) : ClientMessage

    /** Asks for a map the client cannot supply, named together with the digest the room announced. */
    data class MapRequest(val map: String, val hash: String) : ClientMessage
    data object Resync : ClientMessage
    data object Ping : ClientMessage
    data object Leave : ClientMessage
}
sealed interface ServerMessage {
    data class Session(val info: SessionInfo) : ServerMessage
    data class Projection(val part: ProjectionPart) : ServerMessage
    data class Receipts(val receipts: List<CommandReceipt>) : ServerMessage
    data class Pong(val tick: Long) : ServerMessage
    data class Player(val state: ReplicaPlayer) : ServerMessage
    data class Fog(val part: FogPart) : ServerMessage

    /** Replaces the current fog grid with a fully cleared grid until a new fog frame arrives. */
    data class FogClear(val tick: Long, val team: Int) : ServerMessage
    data class Native(val part: NativeStatePart) : ServerMessage
    data class Lobby(val state: LobbyState) : ServerMessage
    data class Notice(val text: String) : ServerMessage
    data class Probe(val token: Long) : ServerMessage
    data class Disconnect(val reason: String) : ServerMessage
    data class Group(val part: GroupTickPart) : ServerMessage
    data class GroupReset(val tick: Long) : ServerMessage

    /** One chunk of a map archive the client asked for. */
    data class MapPart(val map: String, val hash: String, val index: Int, val count: Int, val payload: ByteArray) :
        ServerMessage

    /** The server cannot supply the map the client asked for. */
    data class MapUnavailable(val map: String, val reason: String) : ServerMessage
}
data class FogPart(
    val tick: Long,
    val team: Int,
    val width: Int,
    val height: Int,
    val index: Int,
    val count: Int,
    val cells: ByteArray,
)
data class ProjectionPart(
    val tick: Long,
    val full: Boolean,
    val index: Int,
    val count: Int,
    val upserts: List<ReplicaUnit>,
    val forgotten: List<Int>,
    val deltas: List<UnitDelta> = emptyList(),
)

/** Client input is whitelisted; native bodies and group checksums travel only from the authority. */
object WireCodec {
    const val MAX_PLAINTEXT = 60 * 1024 - 30
    const val MAX_PARTS = 4096

    // Including the 30-byte authenticated envelope, this fits the 2048-byte client input cap.
    const val MAX_GROUP_RESYNC = 120
    private const val COMMAND = 10
    private const val RESYNC = 11
    private const val PING = 12
    private const val LEAVE = 13
    private const val CHAT = 14
    private const val PROBE_REPLY = 15
    private const val GROUP_RESYNC = 16
    private const val MAP_REQUEST = 17
    private const val PROJECTION = 20
    private const val RECEIPTS = 21
    private const val PONG = 22
    private const val SESSION = 23
    private const val PLAYER = 24
    private const val FOG = 25
    private const val NATIVE = 26
    private const val LOBBY = 27
    private const val NOTICE = 28
    private const val PROBE = 29
    private const val DISCONNECT = 31
    private const val GROUP = 30
    private const val GROUP_RESET = 32
    private const val MAP_PART = 33
    private const val MAP_UNAVAILABLE = 34
    private const val FOG_CLEAR = 35
    private val mapDigest = Regex("[0-9a-f]{64}")
    fun groupReset(tick: Long) = encode { out ->
        require(tick >= 0)
        out.writeByte(GROUP_RESET)
        out.writeLong(tick)
    }
    fun encodeGroup(part: GroupTickPart) = encode { out ->
        require(part.tick >= 0 && part.count in 1..GroupProtocol.MAX_PARTS && part.index in 0 until part.count)
        require(part.payload.size in 1..GroupProtocol.MAX_PART_BYTES)
        out.writeByte(GROUP)
        out.writeLong(part.tick)
        out.writeShort(part.index)
        out.writeShort(part.count)
        out.writeInt(part.payload.size)
        out.write(part.payload)
    }
    fun groupResync(refs: List<GroupRef>) = encode { out ->
        require(refs.size in 1..MAX_GROUP_RESYNC && refs.distinct().size == refs.size)
        out.writeByte(GROUP_RESYNC)
        out.writeShort(refs.size)
        refs.forEach { ref ->
            require(ref.id > 0 && ref.epoch > 0)
            out.writeLong(ref.id)
            out.writeLong(ref.epoch)
        }
    }
    fun mapRequest(map: String, hash: String) = encode { out ->
        require(map.length in 1..512 && mapDigest.matches(hash))
        out.writeByte(MAP_REQUEST)
        out.writeUTF(map)
        out.writeUTF(hash)
    }
    fun encodeMapPart(part: ServerMessage.MapPart) = encode { out ->
        require(part.map.length in 1..512 && mapDigest.matches(part.hash))
        require(part.count in 1..MapArchive.MAX_PARTS && part.index in 0 until part.count)
        require(part.payload.size in 1..MapArchive.CHUNK)
        out.writeByte(MAP_PART)
        out.writeUTF(part.map)
        out.writeUTF(part.hash)
        out.writeShort(part.index)
        out.writeShort(part.count)
        out.writeInt(part.payload.size)
        out.write(part.payload)
    }
    fun mapUnavailable(map: String, reason: String) = encode { out ->
        require(map.length in 1..512 && reason.toByteArray(Charsets.UTF_8).size <= 512)
        out.writeByte(MAP_UNAVAILABLE)
        out.writeUTF(map)
        out.writeUTF(reason)
    }
    fun disconnect(reason: String) = encode {
        require(reason.toByteArray().size <= 512)
        it.writeByte(DISCONNECT)
        it.writeUTF(reason)
    }

    fun probe(token: Long) = encode {
        it.writeByte(PROBE)
        it.writeLong(token)
    }

    fun probeReply(token: Long) = encode {
        it.writeByte(PROBE_REPLY)
        it.writeLong(token)
    }

    fun chat(text: String) = encode { out ->
        require(text.isNotBlank() && text.toByteArray(Charsets.UTF_8).size <= 512 && text.none(Char::isISOControl))
        out.writeByte(CHAT)
        out.writeUTF(text)
    }

    fun notice(text: String) = encode { out ->
        require(text.toByteArray(Charsets.UTF_8).size <= 2048)
        out.writeByte(NOTICE)
        out.writeUTF(text)
    }

    fun lobby(state: LobbyState) = encode { out ->
        out.writeByte(LOBBY)
        LobbyCodec.write(out, state)
    }
    fun encodeNative(part: NativeStatePart) = encode { out ->
        require(part.payload.size in 1..48_000)
        out.writeByte(NATIVE)
        out.writeLong(part.tick)
        out.writeShort(part.index)
        out.writeShort(part.count)
        out.writeInt(part.payload.size)
        out.write(part.payload)
    }

    fun encodeCommand(c: ClientCommand): ByteArray = encode { out ->
        require(c.unitHandles.size in 1..256)
        out.writeByte(COMMAND)
        out.writeLong(c.sequence)
        out.writeLong(c.executeTick)
        out.writeByte(c.kind.ordinal)
        out.writeShort(c.unitHandles.size)
        c.unitHandles.forEach(out::writeInt)
        out.writeFloat(c.x)
        out.writeFloat(c.y)
        out.writeInt(c.targetHandle ?: 0)
        val action = c.actionId?.toByteArray(Charsets.UTF_8) ?: byteArrayOf()
        require(action.size <= 128)
        out.writeByte(action.size)
        out.write(action)
        out.writeBoolean(c.queued)
        out.writeBoolean(c.cancel)
        out.writeByte(c.attackMode ?: -1)
        out.writeBoolean(c.finishNonBuild)
        out.writeBoolean(c.cancelDuplicate)
    }
    fun commandSequence(bytes: ByteArray): Long? {
        if (bytes.size < 9 || bytes[0] != COMMAND.toByte()) return null
        var sequence = 0L
        for (index in 1..8) sequence = (sequence shl 8) or (bytes[index].toLong() and 0xff)
        return sequence
    }

    fun isFullResync(bytes: ByteArray) = bytes.firstOrNull() == RESYNC.toByte()

    fun resync() = byteArrayOf(RESYNC.toByte())
    fun ping() = byteArrayOf(PING.toByte())
    fun leave() = byteArrayOf(LEAVE.toByte())
    fun pong(tick: Long) = encode {
        it.writeByte(PONG)
        it.writeLong(tick)
    }
    fun encodeSession(info: SessionInfo) = encode { out ->
        out.writeByte(SESSION)
        out.writeInt(info.playerId)
        out.writeInt(info.team)
        out.writeInt(info.tickHz)
        out.writeInt(info.inputDelayTicks)
        out.writeInt(info.maxFutureTicks)
        out.writeInt(info.maxEntities)
    }
    fun encodePlayer(state: ReplicaPlayer) = encode { out ->
        out.writeByte(PLAYER)
        out.writeInt(state.team)
        out.writeDouble(state.credits)
        out.writeInt(state.unitCap)
        out.writeInt(state.unitCount)
        out.writeBoolean(state.defeated)
        out.writeBoolean(state.wipedOut)
        out.writeBoolean(state.observer)
    }
    fun encodeFog(tick: Long, fog: ReplicaFog) = encodeFog(tick, fog, null)

    fun encodeFog(tick: Long, fog: ReplicaFog, compressor: FogCompressor?): List<ByteArray> {
        require(fog.cells.all { it in 0..10 })
        val count = (fog.cells.size + 47_999) / 48_000
        return List(count) { index ->
            encode { out ->
                val from = index * 48_000
                val length = minOf(48_000, fog.cells.size - from)
                val packed = if (compressor != null) compressor.compress(fog.cells, from, length)
                else FogPacking.pack(fog.cells.copyOfRange(from, from + length)).takeIf { it.size < length }
                out.writeByte(FOG)
                out.writeLong(tick)
                out.writeInt(fog.team)
                out.writeInt(fog.width)
                out.writeInt(fog.height)
                out.writeShort(index)
                out.writeShort(count)
                out.writeInt(length)
                out.writeBoolean(packed != null)
                out.writeInt(packed?.size ?: length)
                if (packed == null) out.write(fog.cells, from, length) else out.write(packed)
            }
        }
    }
    fun fogClear(tick: Long, team: Int) = encode { out ->
        require(tick >= 0 && team >= 0)
        out.writeByte(FOG_CLEAR)
        out.writeLong(tick)
        out.writeInt(team)
    }
    fun decodeServer(bytes: ByteArray): ServerMessage {
        require(bytes.isNotEmpty())
        return when (bytes[0].toInt() and 255) {
            GROUP_RESET -> decode(bytes) { input ->
                input.readByte()
                ServerMessage.GroupReset(input.readLong().also { require(it >= 0) })
            }

            GROUP -> decode(bytes) { input ->
                input.readByte()
                val tick = input.readLong()
                val index = input.readUnsignedShort()
                val count = input.readUnsignedShort()
                val size = input.readInt()
                require(tick >= 0 && count in 1..GroupProtocol.MAX_PARTS && index < count)
                require(size in 1..GroupProtocol.MAX_PART_BYTES && size <= input.available())
                ServerMessage.Group(GroupTickPart(tick, index, count, ByteArray(size).also(input::readFully)))
            }

            MAP_PART -> decode(bytes) { input ->
                input.readByte()
                val map = input.readUTF()
                val hash = input.readUTF()
                val index = input.readUnsignedShort()
                val count = input.readUnsignedShort()
                val size = input.readInt()
                require(map.length in 1..512 && mapDigest.matches(hash))
                require(count in 1..MapArchive.MAX_PARTS && index < count)
                require(size in 1..MapArchive.CHUNK && size <= input.available())
                ServerMessage.MapPart(map, hash, index, count, ByteArray(size).also(input::readFully))
            }

            MAP_UNAVAILABLE -> decode(bytes) { input ->
                input.readByte()
                val map = input.readUTF()
                val reason = input.readUTF()
                require(map.length in 1..512 && reason.toByteArray(Charsets.UTF_8).size <= 512)
                ServerMessage.MapUnavailable(map, reason)
            }

            DISCONNECT -> decode(bytes) { input ->
                input.readByte()
                ServerMessage.Disconnect(input.readUTF().also { require(it.toByteArray().size <= 512) })
            }

            PROBE -> decode(bytes) { input ->
                input.readByte()
                ServerMessage.Probe(input.readLong())
            }

            LOBBY -> decode(bytes) { input ->
                input.readByte()
                ServerMessage.Lobby(LobbyCodec.read(input))
            }

            NOTICE -> decode(bytes) { input ->
                input.readByte()
                ServerMessage.Notice(input.readUTF().also { require(it.toByteArray(Charsets.UTF_8).size <= 2048) })
            }

            PROJECTION -> ServerMessage.Projection(decodeProjection(bytes))

            RECEIPTS -> ServerMessage.Receipts(decodeReceipts(bytes))

            PONG -> decode(bytes) { input ->
                input.readByte()
                ServerMessage.Pong(input.readLong().also { require(it >= 0) })
            }

            SESSION -> decode(bytes) { input ->
                input.readByte()
                val info = SessionInfo(
                    input.readInt(),
                    input.readInt(),
                    input.readInt(),
                    input.readInt(),
                    input.readInt(),
                    input.readInt(),
                )
                require(
                    info.playerId >= 0 && info.team >= 0 && info.tickHz in 1..120 && info.inputDelayTicks >= 1 &&
                        info.maxFutureTicks >= info.inputDelayTicks &&
                        info.maxFutureTicks <= 1_000_000 && info.maxEntities in 1..1_000_000,
                )
                ServerMessage.Session(info)
            }

            PLAYER -> decode(bytes) { input ->
                input.readByte()
                val state = ReplicaPlayer(
                    input.readInt(),
                    input.readDouble(),
                    input.readInt(),
                    input.readInt(),
                    input.readBoolean(),
                    input.readBoolean(),
                    input.readBoolean(),
                )
                require(
                    state.team >= 0 && state.credits.isFinite() &&
                        state.unitCap in 1..1_000_000 && state.unitCount in 0..1_000_000,
                )
                ServerMessage.Player(state)
            }

            NATIVE -> decode(bytes) { input ->
                input.readByte()
                val tick = input.readLong()
                val index = input.readUnsignedShort()
                val count = input.readUnsignedShort()
                val size = input.readInt()
                require(tick >= 0 && count in 1..MAX_PARTS && index < count && size in 1..48_000)
                ServerMessage.Native(NativeStatePart(tick, index, count, ByteArray(size).also(input::readFully)))
            }

            FOG -> decode(bytes) { input ->
                input.readByte()
                val tick = input.readLong()
                val team = input.readInt()
                val width = input.readInt()
                val height = input.readInt()
                val index = input.readUnsignedShort()
                val count = input.readUnsignedShort()
                val size = input.readInt()
                require(
                    tick >= 0 && team >= 0 && width > 0 && height > 0 && width.toLong() * height <= 1_000_000 &&
                        count in 1..21 && index < count && size in 1..48_000,
                )
                val compressed = input.readBoolean()
                val payloadSize = input.readInt()
                require(payloadSize in 1..48_000 && (compressed || payloadSize == size))
                val payload = ByteArray(payloadSize).also(input::readFully)
                val cells = if (compressed) FogPacking.unpack(payload, size) else payload
                require(cells.all { it in 0..10 })
                ServerMessage.Fog(FogPart(tick, team, width, height, index, count, cells))
            }

            FOG_CLEAR -> decode(bytes) { input ->
                input.readByte()
                ServerMessage.FogClear(
                    input.readLong().also { require(it >= 0) },
                    input.readInt().also { require(it >= 0) },
                )
            }

            else -> error(AoiText.text("veil.wirecodec.8b756633"))
        }
    }

    fun decodeClient(bytes: ByteArray): ClientMessage = decode(bytes) { input ->
        when (input.readUnsignedByte()) {
            GROUP_RESYNC -> {
                val count = input.readUnsignedShort()
                require(count in 1..MAX_GROUP_RESYNC && count * 16 <= input.available())
                val refs = List(count) { GroupRef(input.readLong(), input.readLong()) }
                require(refs.distinct().size == refs.size && refs.all { it.id > 0 && it.epoch > 0 })
                ClientMessage.GroupResync(refs)
            }

            PROBE_REPLY -> ClientMessage.ProbeReply(input.readLong())

            MAP_REQUEST -> {
                val map = input.readUTF()
                val hash = input.readUTF()
                require(map.length in 1..512 && mapDigest.matches(hash))
                ClientMessage.MapRequest(map, hash)
            }

            CHAT -> {
                val text = input.readUTF()
                require(text.isNotBlank() && text.toByteArray(Charsets.UTF_8).size <= 512)
                require(text.none(Char::isISOControl))
                ClientMessage.Chat(text)
            }

            COMMAND -> {
                val seq = input.readLong()
                val tick = input.readLong()
                val kind =
                    CommandKind.entries.getOrNull(input.readUnsignedByte())
                        ?: error(AoiText.text("veil.wirecodec.c313cd84"))
                val count = input.readUnsignedShort()
                require(count in 1..256)
                val units = List(count) { input.readInt() }
                val x = input.readFloat()
                val y = input.readFloat()
                val target = input.readInt()
                require(target >= 0)
                val actionLength = input.readUnsignedByte()
                require(actionLength <= 128)
                val action = if (actionLength == 0) {
                    null
                } else {
                    ByteArray(actionLength).also(input::readFully).toString(Charsets.UTF_8)
                }
                val queued = input.readBoolean()
                val cancel = input.readBoolean()
                val attackMode = input.readByte().toInt()
                require(attackMode in -1..5)
                ClientMessage.Command(
                    ClientCommand(
                        seq,
                        tick,
                        kind,
                        units,
                        x,
                        y,
                        target.takeIf { it != 0 },
                        action,
                        queued,
                        cancel,
                        attackMode.takeIf { it >= 0 },
                        input.readBoolean(),
                        input.readBoolean(),
                    ),
                )
            }

            RESYNC -> ClientMessage.Resync

            PING -> ClientMessage.Ping

            LEAVE -> ClientMessage.Leave

            else -> error(AoiText.text("veil.wirecodec.e67eb7b9"))
        }
    }

    fun encodeProjection(frame: ProjectionFrame): List<ByteArray> {
        // Action menus have variable sizes. Bound fragments by encoded bytes as well as unit count.
        val upserts = ArrayList<MutableList<ByteArray>>()
        var batch = ArrayList<ByteArray>()
        var batchBytes = 0
        frame.upserts.forEach { unit ->
            val encoded = encodeUnit(unit)
            if (batch.isNotEmpty() && (batch.size == 256 || batchBytes + encoded.size > 24_000)) {
                upserts.add(batch)
                batch = ArrayList()
                batchBytes = 0
            }
            batch.add(encoded)
            batchBytes += encoded.size
        }
        if (batch.isNotEmpty()) upserts.add(batch)
        val patches = ArrayList<MutableList<ByteArray>>()
        batch = ArrayList()
        batchBytes = 0
        frame.deltas.forEach { delta ->
            val bytes = encode { DeltaCodec.write(it, delta) }
            if (batch.isNotEmpty() && (batch.size == 256 || batchBytes + bytes.size > 24_000)) {
                patches.add(batch)
                batch = ArrayList()
                batchBytes = 0
            }
            batch.add(bytes)
            batchBytes += bytes.size
        }
        if (batch.isNotEmpty()) patches.add(batch)
        val forgotten = frame.forgotten.chunked(2048)
        val count = maxOf(1, upserts.size, forgotten.size, patches.size)
        require(count <= MAX_PARTS)
        return List(count) { index ->
            encode { out ->
                out.writeByte(PROJECTION)
                out.writeLong(frame.tick)
                out.writeBoolean(frame.full)
                out.writeShort(index)
                out.writeShort(count)
                val units = upserts.getOrNull(index).orEmpty()
                val hides = forgotten.getOrNull(index).orEmpty()
                out.writeShort(units.size)
                out.writeShort(hides.size)
                units.forEach(out::write)
                hides.forEach(out::writeInt)
                val deltas = patches.getOrNull(index).orEmpty()
                out.writeShort(deltas.size)
                deltas.forEach(out::write)
            }
        }
    }
    fun decodeProjection(bytes: ByteArray): ProjectionPart = decode(bytes) { input ->
        require(input.readUnsignedByte() == PROJECTION)
        val tick = input.readLong()
        val full = input.readBoolean()
        val index = input.readUnsignedShort()
        val count = input.readUnsignedShort()
        require(tick >= 0 && count in 1..MAX_PARTS && index < count)
        val units = input.readUnsignedShort()
        val hides = input.readUnsignedShort()
        require(units <= 256 && hides <= 2048)
        val upserts = List(units) {
            val handle = input.readInt()
            val owner = input.readInt()
            val length = input.readUnsignedByte()
            require(handle > 0 && length in 1..128)
            val type = ByteArray(length).also(input::readFully).toString(Charsets.UTF_8)
            val x = input.readFloat()
            val y = input.readFloat()
            val hp = input.readFloat()
            val heading = input.readFloat()
            require(x.isFinite() && y.isFinite() && hp.isFinite() && heading.isFinite())
            val actionCount = input.readUnsignedByte()
            require(actionCount <= 64)
            val actions = List(actionCount) {
                val actionLength = input.readUnsignedByte()
                require(actionLength in 1..128)
                val action = ByteArray(actionLength).also(input::readFully).toString(Charsets.UTF_8)
                val kind =
                    ActionKind.entries.getOrNull(input.readUnsignedByte())
                        ?: error(AoiText.text("veil.wirecodec.90380774"))
                PublicAction(action, kind, input.readBoolean())
            }
            val height = input.readFloat()
            val maxHp = input.readFloat()
            val shield = input.readFloat()
            val maxShield = input.readFloat()
            val progress = input.readFloat()
            val tech = input.readUnsignedByte()
            val vx = DeltaCodec.finite(input)
            val vy = DeltaCodec.finite(input)
            val speed = DeltaCodec.finite(input)
            require(speed >= 0)
            require(
                height.isFinite() && maxHp.isFinite() && maxHp >= 0 && shield.isFinite() && shield >= 0 &&
                    maxShield.isFinite() && maxShield >= 0 && progress.isFinite() &&
                    progress in 0f..1f && tech in 1..3,
            )
            ReplicaUnit(
                handle,
                owner,
                type,
                x,
                y,
                hp,
                heading,
                actions,
                height,
                maxHp,
                shield,
                maxShield,
                progress,
                tech,
                vx,
                vy,
                speed,
            )
        }
        val forgotten = List(hides) { input.readInt().also { require(it > 0) } }
        val patchCount = input.readUnsignedShort()
        require(patchCount <= 256 && (!full || patchCount == 0))
        ProjectionPart(tick, full, index, count, upserts, forgotten, List(patchCount) { DeltaCodec.read(input) })
    }
    fun encodeReceipts(receipts: List<CommandReceipt>) = encode { out ->
        require(receipts.size <= 1024)
        out.writeByte(RECEIPTS)
        out.writeShort(receipts.size)
        receipts.forEach {
            out.writeLong(it.sequence)
            out.writeBoolean(it.accepted)
        }
    }
    fun decodeReceipts(bytes: ByteArray): List<CommandReceipt> = decode(bytes) { input ->
        require(input.readUnsignedByte() == RECEIPTS)
        val count = input.readUnsignedShort()
        require(count <= 1024)
        List(count) { CommandReceipt(input.readLong(), input.readBoolean()) }
    }
    private fun encodeUnit(u: ReplicaUnit): ByteArray = encode { out ->
        val type = u.type.toByteArray(Charsets.UTF_8)
        require(type.size in 1..128 && u.handle > 0 && u.actions.size <= 64)
        out.writeInt(u.handle)
        out.writeInt(u.ownerTeam)
        out.writeByte(type.size)
        out.write(type)
        out.writeFloat(u.x)
        out.writeFloat(u.y)
        out.writeFloat(u.hitPoints)
        out.writeFloat(u.heading)
        out.writeByte(u.actions.size)
        u.actions.forEach { action ->
            val id = action.id.toByteArray(Charsets.UTF_8)
            require(id.size in 1..128)
            out.writeByte(id.size)
            out.write(id)
            out.writeByte(action.kind.ordinal)
            out.writeBoolean(action.available)
        }
        out.writeFloat(u.height)
        out.writeFloat(u.maxHitPoints)
        out.writeFloat(u.shield)
        out.writeFloat(u.maxShield)
        out.writeFloat(u.buildProgress)
        out.writeByte(u.techLevel)
        out.writeFloat(u.velocityX)
        out.writeFloat(u.velocityY)
        out.writeFloat(u.moveSpeed)
    }
    fun unitBytes(unit: ReplicaUnit): Int =
        59 + unit.type.toByteArray(Charsets.UTF_8).size + actionBytes(unit.actions) - 1
    fun deltaBytes(delta: UnitDelta): Int {
        val mask = delta.mask
        return 5 + (if (mask and UnitDelta.POSITION != 0) 12 else 0) +
            (if (mask and UnitDelta.HEADING != 0) 4 else 0) + (if (mask and UnitDelta.HEALTH != 0) 16 else 0) +
            (if (mask and UnitDelta.ACTIONS != 0) actionBytes(delta.value.actions) else 0) +
            (if (mask and UnitDelta.PROGRESS != 0) 5 else 0) + (if (mask and UnitDelta.MOTION != 0) 12 else 0)
    }
    private fun actionBytes(actions: List<PublicAction>): Int =
        1 + actions.sumOf { 3 + it.id.toByteArray(Charsets.UTF_8).size }
    private fun encode(block: (DataOutputStream) -> Unit): ByteArray {
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).use(block)
        return buffer.toByteArray().also { require(it.size <= MAX_PLAINTEXT) }
    }
    private fun <T> decode(bytes: ByteArray, block: (DataInputStream) -> T): T {
        require(bytes.isNotEmpty() && bytes.size <= MAX_PLAINTEXT)
        return DataInputStream(bytes.inputStream()).use { input ->
            block(input).also { require(input.available() == 0) { AoiText.text("veil.wirecodec.5c4a68c0") } }
        }
    }
}

/** Reference client side: a partial tick never becomes visible, and full resync replaces the view. */
class ReplicaView(private val maxEntities: Int = 100_000) {
    var tick: Long = -1
        private set

    private var units = HashMap<Int, ReplicaUnit>()
    val entities: Map<Int, ReplicaUnit> get() = units.toMap()
    private var pending: ProjectionPart? = null
    private var nextPart = 0
    private var staging = HashMap<Int, ReplicaUnit>()
    private var sampleTicks = HashMap<Int, Long>()
    private var stagingTicks = HashMap<Int, Long>()
    val entityTicks: Map<Int, Long> get() = sampleTicks.toMap()
    fun accept(part: ProjectionPart): Boolean {
        if (part.index == 0) {
            require(pending == null && (part.tick > tick || (part.full && part.tick == tick)))
            pending = part
            nextPart = 0
            staging = if (part.full) HashMap() else HashMap(units)
            stagingTicks = if (part.full) HashMap() else HashMap(sampleTicks)
        }
        val first = requireNotNull(pending)
        require(
            part.index == nextPart && part.tick == first.tick && part.count == first.count && part.full == first.full,
        )
        part.forgotten.forEach { handle ->
            staging.remove(handle)
            stagingTicks.remove(handle)
        }
        part.upserts.forEach { unit ->
            staging[unit.handle] = unit
            stagingTicks[unit.handle] = part.tick
        }
        part.deltas.forEach { delta ->
            staging[delta.handle] =
                delta.apply(requireNotNull(staging[delta.handle]) { AoiText.text("veil.wirecodec.bbd6e122") })
            if (delta.mask and (UnitDelta.POSITION or UnitDelta.MOTION) != 0) stagingTicks[delta.handle] = part.tick
        }
        require(staging.size <= maxEntities)
        nextPart++
        if (nextPart == part.count) {
            units = staging
            sampleTicks = stagingTicks
            tick = part.tick
            pending = null
            return true
        }
        return false
    }
}
