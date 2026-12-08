/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

@file:Suppress("ArrayInDataClass")

package io.github.rwpp.api.aoi.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

data class GroupRef(val id: Long, val epoch: Long)
data class SimulationGroup(val ref: GroupRef, val members: List<Long>, val engaged: Boolean)
data class GroupCommand(
    val playerId: Int,
    val sequence: Long,
    val team: Int,
    val unitIds: List<Long>,
    val kind: CommandKind,
    val x: Float = 0f,
    val y: Float = 0f,
    val targetId: Long? = null,
    val actionId: String? = null,
    val queued: Boolean = false,
    val cancel: Boolean = false,
    val attackMode: Int? = null,
    val finishNonBuild: Boolean = false,
    val cancelDuplicate: Boolean = false,
    /** Server-only native payload; it cannot be submitted through the client command protocol. */
    val nativeBytes: ByteArray? = null,
)
data class GroupPath(
    val unitId: Long,
    val revision: Long,
    val effectiveTick: Long,
    val nodes: List<PathPoint>,
    val truncated: Boolean = false,
    val total: Int = nodes.size,
)
data class PathPoint(val x: Int, val y: Int)
data class GroupDigest(val ref: GroupRef, val hash: Long)
data class GroupBirth(val parentId: Long, val ordinal: Int, val simulationId: Long)
data class GroupTeamState(val team: Int, val credits: Double, val rules: GlobalTeamRules? = null)

class GlobalTeamRules(val allyTeam: Int, val nativeState: ByteArray) {
    override fun equals(other: Any?) = other is GlobalTeamRules && allyTeam == other.allyTeam &&
        nativeState.contentEquals(other.nativeState)

    override fun hashCode() = 31 * allyTeam + nativeState.contentHashCode()
}
data class GroupWorkUpdate(
    val handle: Int,
    val progress: Float,
    val rate: Float,
    val orderKey: Int? = null,
    val finished: Boolean = false,
)
data class GroupCombatContact(val handle: Int, val visible: Boolean)
data class GroupFeedback(
    val work: List<GroupWorkUpdate>,
    val contacts: List<GroupCombatContact>,
)
data class GroupTick(
    val tick: Long,
    val timeMillis: Int,
    val randomSeed: Int,
    val groups: List<SimulationGroup> = emptyList(),
    val retired: List<GroupRef> = emptyList(),
    val commands: List<GroupCommand> = emptyList(),
    val paths: List<GroupPath> = emptyList(),
    val digests: List<GroupDigest> = emptyList(),
    val births: List<GroupBirth> = emptyList(),
    val teams: List<GroupTeamState> = emptyList(),
    val stepDelta: Float = 1f,
    val feedback: GroupFeedback? = null,
)
data class GroupTickPart(val tick: Long, val index: Int, val count: Int, val payload: ByteArray)

/** Shared simulation timeline encoded as a bounded, optionally compressed binary frame. */
object GroupProtocol {
    const val MAX_FRAME = 16 * 1024 * 1024
    const val MAX_PART_BYTES = 48_000
    const val MAX_PARTS = 4096
    const val MAX_NATIVE_BYTES = 64 * 1024
    private const val MAGIC = 0x47545031
    private const val FIXED_STEP_VERSION = 4
    private const val VARIABLE_STEP_VERSION = 5
    private const val FIXED_STEP_FEEDBACK_VERSION = 6
    private const val VARIABLE_STEP_FEEDBACK_VERSION = 7
    private const val FIXED_STEP_GLOBAL_VERSION = 8
    private const val VARIABLE_STEP_GLOBAL_VERSION = 9
    private const val WORK_SECTION = 1
    private const val CONTACT_SECTION = 2
    private const val MAX_GROUP_ITEMS = 100_000
    private const val MAX_COMMANDS = 4096
    private const val MAX_COMMAND_UNITS = 10_000
    private const val MAX_PATHS = 100_000
    private const val MAX_PATH_POINTS = 120
    private const val MAX_TEAMS = 1024
    private const val MAX_TEAM_RULE_BYTES = 16 * 1024
    private const val MAX_TEAM_CREDITS = 1.0e15
    private const val MAX_ACTION_BYTES = 128
    private const val MAX_ZIGZAG_DELTA = 8_589_934_590L

    fun encode(frame: GroupTick): List<GroupTickPart> {
        validate(frame)
        val raw = ByteArrayOutputStream()
        DataOutputStream(raw).use { out -> writeFrame(out, frame) }
        val body = raw.toByteArray()
        require(body.size in 1..MAX_FRAME)
        val compressed = compress(body)
        val useCompression = compressed.size < body.size
        val payload = if (useCompression) compressed else body
        val envelopeBuffer = ByteArrayOutputStream()
        DataOutputStream(envelopeBuffer).use { out ->
            out.writeByte(if (useCompression) 1 else 0)
            out.writeInt(body.size)
            out.write(payload)
        }
        val bytes = envelopeBuffer.toByteArray()
        require(bytes.size in 1..MAX_FRAME)
        val count = (bytes.size + MAX_PART_BYTES - 1) / MAX_PART_BYTES
        require(count in 1..MAX_PARTS)
        return List(count) { index ->
            val start = index * MAX_PART_BYTES
            GroupTickPart(
                frame.tick,
                index,
                count,
                bytes.copyOfRange(start, minOf(bytes.size, start + MAX_PART_BYTES)),
            )
        }
    }

    fun decode(tick: Long, bytes: ByteArray): GroupTick {
        require(tick >= 0 && bytes.size in 5..MAX_FRAME)
        val envelope = DataInputStream(ByteArrayInputStream(bytes))
        val compressed = when (envelope.readUnsignedByte()) {
            0 -> false
            1 -> true
            else -> throw IllegalArgumentException()
        }
        val rawLength = envelope.readInt()
        require(rawLength in 1..MAX_FRAME)
        val encoded = ByteArray(envelope.available()).also(envelope::readFully)
        require(encoded.isNotEmpty())
        val body = if (compressed) {
            decompress(encoded, rawLength)
        } else {
            require(encoded.size == rawLength)
            encoded
        }
        val input = DataInputStream(ByteArrayInputStream(body))
        val frame = readFrame(input, tick)
        require(input.available() == 0)
        validate(frame)
        return frame
    }

    private fun writeFrame(out: DataOutputStream, frame: GroupTick) {
        out.writeInt(MAGIC)
        val variableStep = frame.stepDelta != 1f
        val globalRules = frame.teams.any { it.rules != null }
        out.writeByte(when {
            globalRules -> if (variableStep) VARIABLE_STEP_GLOBAL_VERSION else FIXED_STEP_GLOBAL_VERSION
            frame.feedback == null -> if (variableStep) VARIABLE_STEP_VERSION else FIXED_STEP_VERSION
            variableStep -> VARIABLE_STEP_FEEDBACK_VERSION
            else -> FIXED_STEP_FEEDBACK_VERSION
        })
        out.writeInt(frame.timeMillis)
        out.writeInt(frame.randomSeed)
        if (variableStep) out.writeFloat(frame.stepDelta)
        out.writeInt(frame.groups.size)
        frame.groups.forEach { group ->
            writeRef(out, group.ref)
            out.writeBoolean(group.engaged)
            out.writeInt(group.members.size)
            group.members.forEach(out::writeLong)
            require(out.size() <= MAX_FRAME)
        }
        out.writeInt(frame.retired.size)
        frame.retired.forEach {
            writeRef(out, it)
            require(out.size() <= MAX_FRAME)
        }
        out.writeInt(frame.commands.size)
        frame.commands.forEach { command ->
            out.writeInt(command.playerId)
            out.writeLong(command.sequence)
            out.writeInt(command.team)
            out.writeShort(command.unitIds.size)
            command.unitIds.forEach(out::writeLong)
            out.writeByte(command.kind.ordinal)
            out.writeFloat(command.x)
            out.writeFloat(command.y)
            out.writeBoolean(command.targetId != null)
            command.targetId?.let(out::writeLong)
            val action = command.actionId?.let(::encodeUtf8)
            out.writeBoolean(action != null)
            action?.let {
                out.writeByte(it.size)
                out.write(it)
            }
            out.writeBoolean(command.queued)
            out.writeBoolean(command.cancel)
            out.writeByte(command.attackMode ?: -1)
            out.writeBoolean(command.finishNonBuild)
            out.writeBoolean(command.cancelDuplicate)
            out.writeBoolean(command.nativeBytes != null)
            command.nativeBytes?.let { nativeBytes ->
                out.writeInt(nativeBytes.size)
                out.write(nativeBytes)
            }
            require(out.size() <= MAX_FRAME)
        }
        out.writeInt(frame.paths.size)
        frame.paths.forEach { path ->
            out.writeLong(path.unitId)
            out.writeLong(path.revision)
            out.writeLong(path.effectiveTick)
            out.writeBoolean(path.truncated)
            out.writeInt(path.total)
            out.writeByte(path.nodes.size)
            var previousX = 0
            var previousY = 0
            path.nodes.forEach { point ->
                writeSignedVarLong(out, point.x.toLong() - previousX.toLong())
                writeSignedVarLong(out, point.y.toLong() - previousY.toLong())
                previousX = point.x
                previousY = point.y
            }
            require(out.size() <= MAX_FRAME)
        }
        out.writeInt(frame.digests.size)
        frame.digests.forEach { digest ->
            writeRef(out, digest.ref)
            out.writeLong(digest.hash)
            require(out.size() <= MAX_FRAME)
        }
        out.writeInt(frame.births.size)
        var previousParent = 0L
        var previousBirth = 0L
        frame.births.forEach { birth ->
            // Ordinary shells are simulated locally. Their identity bookkeeping must not cost
            // a full 20-byte row per shot; XOR also handles sparse/nonmonotonic IDs losslessly.
            writeIdentityVarLong(out, birth.parentId xor previousParent)
            writeIdentityVarLong(out, birth.ordinal.toLong())
            writeIdentityVarLong(out, birth.simulationId xor previousBirth)
            previousParent = birth.parentId
            previousBirth = birth.simulationId
            require(out.size() <= MAX_FRAME)
        }
        out.writeInt(frame.teams.size)
        frame.teams.forEach { team ->
            out.writeInt(team.team)
            out.writeDouble(team.credits)
            if (globalRules) {
                out.writeBoolean(team.rules != null)
                team.rules?.let { rules ->
                    out.writeInt(rules.allyTeam)
                    out.writeShort(rules.nativeState.size)
                    out.write(rules.nativeState)
                }
            }
            require(out.size() <= MAX_FRAME)
        }
        if (globalRules) out.writeBoolean(frame.feedback != null)
        frame.feedback?.let { writeFeedback(out, it) }
    }

    private fun writeFeedback(out: DataOutputStream, feedback: GroupFeedback) {
        val sections = (if (feedback.work.isNotEmpty()) WORK_SECTION else 0) or
            (if (feedback.contacts.isNotEmpty()) CONTACT_SECTION else 0)
        out.writeByte(sections)
        if (sections and WORK_SECTION != 0) {
            writeIdentityVarLong(out, feedback.work.size.toLong())
            feedback.work.forEach { work ->
                writeIdentityVarLong(out, (work.handle.toLong() shl 3) or
                    (if (work.orderKey != null) 1L else 0L) or
                    (if (work.finished) 2L else 0L) or (if (work.rate != 0f) 4L else 0L))
                work.orderKey?.let(out::writeInt)
                if (!work.finished || work.orderKey == null) out.writeFloat(work.progress)
                if (work.rate != 0f) out.writeFloat(work.rate)
            }
        }
        if (sections and CONTACT_SECTION != 0) {
            writeIdentityVarLong(out, feedback.contacts.size.toLong())
            feedback.contacts.forEach { contact ->
                writeIdentityVarLong(out, (contact.handle.toLong() shl 1) or if (contact.visible) 1L else 0L)
            }
        }
        require(out.size() <= MAX_FRAME)
    }

    private fun readFrame(input: DataInputStream, tick: Long): GroupTick {
        require(input.readInt() == MAGIC)
        val version = input.readUnsignedByte()
        require(version in FIXED_STEP_VERSION..VARIABLE_STEP_GLOBAL_VERSION)
        val globalRules = version >= FIXED_STEP_GLOBAL_VERSION
        val timeMillis = input.readInt()
        val randomSeed = input.readInt()
        val stepDelta = if (version == VARIABLE_STEP_VERSION || version == VARIABLE_STEP_FEEDBACK_VERSION ||
            version == VARIABLE_STEP_GLOBAL_VERSION
        ) {
            input.readFloat()
        } else 1f
        val groupCount = readCount(input, MAX_GROUP_ITEMS)
        var itemCount = groupCount.toLong()
        val groups = ArrayList<SimulationGroup>(groupCount)
        repeat(groupCount) {
            val ref = readRef(input)
            val engaged = readBoolean(input)
            val memberCount = readCount(input, MAX_GROUP_ITEMS)
            itemCount += memberCount
            require(itemCount <= MAX_GROUP_ITEMS)
            val members = List(memberCount) { input.readLong() }
            groups += SimulationGroup(ref, members, engaged)
        }
        val retiredCount = readCount(input, MAX_GROUP_ITEMS)
        val retired = List(retiredCount) { readRef(input) }
        val commandCount = readCount(input, MAX_COMMANDS)
        val commands = List(commandCount) {
            val playerId = input.readInt()
            val sequence = input.readLong()
            val team = input.readInt()
            val unitCount = input.readUnsignedShort()
            require(unitCount in 1..MAX_COMMAND_UNITS)
            val unitIds = List(unitCount) { input.readLong() }
            val kind = CommandKind.entries.getOrNull(input.readUnsignedByte()) ?: throw IllegalArgumentException()
            val x = input.readFloat()
            val y = input.readFloat()
            val targetId = if (readBoolean(input)) input.readLong() else null
            val actionId = if (readBoolean(input)) {
                val length = input.readUnsignedByte()
                require(length in 1..MAX_ACTION_BYTES)
                decodeUtf8(ByteArray(length).also(input::readFully))
            } else {
                null
            }
            val queued = readBoolean(input)
            val cancel = readBoolean(input)
            val attackMode = input.readByte().toInt().takeIf { it != -1 }
            require(attackMode == null || attackMode in 0..5)
            val finishNonBuild = readBoolean(input)
            val cancelDuplicate = readBoolean(input)
            val nativeBytes = if (readBoolean(input)) {
                val size = input.readInt()
                require(size in 0..MAX_NATIVE_BYTES && size <= input.available())
                ByteArray(size).also(input::readFully)
            } else {
                null
            }
            GroupCommand(
                playerId,
                sequence,
                team,
                unitIds,
                kind,
                x,
                y,
                targetId,
                actionId,
                queued,
                cancel,
                attackMode,
                finishNonBuild,
                cancelDuplicate,
                nativeBytes,
            )
        }
        val pathCount = readCount(input, MAX_PATHS)
        val paths = List(pathCount) {
            val unitId = input.readLong()
            val revision = input.readLong()
            val effectiveTick = input.readLong()
            val truncated = readBoolean(input)
            val total = input.readInt()
            val pointCount = input.readUnsignedByte()
            require(pointCount <= MAX_PATH_POINTS)
            var previousX = 0
            var previousY = 0
            val nodes = List(pointCount) {
                val x = previousX.toLong() + readSignedVarLong(input)
                val y = previousY.toLong() + readSignedVarLong(input)
                require(x in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong())
                require(y in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong())
                previousX = x.toInt()
                previousY = y.toInt()
                PathPoint(previousX, previousY)
            }
            GroupPath(unitId, revision, effectiveTick, nodes, truncated, total)
        }
        val digestCount = readCount(input, MAX_GROUP_ITEMS)
        val digests = List(digestCount) { GroupDigest(readRef(input), input.readLong()) }
        val birthCount = readCount(input, MAX_GROUP_ITEMS)
        var previousParent = 0L
        var previousBirth = 0L
        val births = List(birthCount) {
            val parent = readIdentityVarLong(input) xor previousParent
            val ordinal = readIdentityVarLong(input)
            require(ordinal <= Int.MAX_VALUE)
            val id = readIdentityVarLong(input) xor previousBirth
            previousParent = parent
            previousBirth = id
            GroupBirth(parent, ordinal.toInt(), id)
        }
        val teamCount = readCount(input, MAX_TEAMS)
        val teams = List(teamCount) {
            val team = input.readInt()
            val credits = input.readDouble()
            val rules = if (globalRules && readBoolean(input)) {
                val allyTeam = input.readInt()
                val size = input.readUnsignedShort()
                require(size in 1..MAX_TEAM_RULE_BYTES)
                GlobalTeamRules(allyTeam, ByteArray(size).also(input::readFully))
            } else null
            GroupTeamState(team, credits, rules)
        }
        val feedback = if (if (globalRules) readBoolean(input) else version >= FIXED_STEP_FEEDBACK_VERSION) readFeedback(input) else null
        return GroupTick(tick, timeMillis, randomSeed, groups, retired, commands, paths, digests, births, teams, stepDelta, feedback)
    }

    private fun readFeedback(input: DataInputStream): GroupFeedback {
        val sections = input.readUnsignedByte()
        require(sections in 1..(WORK_SECTION or CONTACT_SECTION))
        val work = if (sections and WORK_SECTION != 0) {
            val count = readIdentityVarLong(input)
            require(count in 1..MAX_GROUP_ITEMS.toLong())
            List(count.toInt()) {
                val flags = readIdentityVarLong(input)
                val handle = flags ushr 3
                require(handle in 1..Int.MAX_VALUE.toLong())
                val key = if (flags and 1L != 0L) input.readInt() else null
                val finished = flags and 2L != 0L
                val progress = if (finished && key != null) 0f else input.readFloat()
                val rate = if (flags and 4L != 0L) input.readFloat() else 0f
                GroupWorkUpdate(handle.toInt(), progress, rate, key, finished)
            }
        } else emptyList()
        val contacts = if (sections and CONTACT_SECTION != 0) {
            val count = readIdentityVarLong(input)
            require(count in 1..MAX_GROUP_ITEMS.toLong())
            List(count.toInt()) {
                val value = readIdentityVarLong(input)
                val handle = value ushr 1
                require(handle in 1..Int.MAX_VALUE.toLong())
                GroupCombatContact(handle.toInt(), value and 1L != 0L)
            }
        } else emptyList()
        return GroupFeedback(work, contacts)
    }

    private fun validate(frame: GroupTick) {
        require(frame.tick >= 0 && frame.timeMillis >= 0)
        require(frame.stepDelta.isFinite() && frame.stepDelta >= 0f)
        require(frame.groups.size <= MAX_GROUP_ITEMS && frame.retired.size <= MAX_GROUP_ITEMS)
        require(frame.commands.size <= MAX_COMMANDS && frame.paths.size <= MAX_PATHS)
        require(frame.digests.size <= MAX_GROUP_ITEMS && frame.births.size <= MAX_GROUP_ITEMS)
        require(frame.teams.size <= MAX_TEAMS)
        frame.feedback?.let { feedback ->
            require(feedback.work.isNotEmpty() || feedback.contacts.isNotEmpty())
            require(feedback.work.size <= MAX_GROUP_ITEMS && feedback.contacts.size <= MAX_GROUP_ITEMS)
            val work = HashSet<Long>()
            feedback.work.forEach { update ->
                require(update.handle > 0 && update.progress in 0f..1f && update.rate in 0f..1f)
                require(work.add((update.handle.toLong() shl 1) or if (update.orderKey == null) 0L else 1L))
                if (update.finished) {
                    require(update.rate == 0f && (update.orderKey == null || update.progress == 0f))
                }
            }
            val contacts = HashSet<Int>()
            feedback.contacts.forEach { require(it.handle > 0 && contacts.add(it.handle)) }
        }

        val activeRefs = HashSet<GroupRef>()
        val activeIds = HashSet<Long>()
        val members = HashSet<Long>()
        var itemCount = frame.groups.size.toLong()
        frame.groups.forEach { group ->
            validateRef(group.ref)
            require(activeRefs.add(group.ref) && activeIds.add(group.ref.id))
            itemCount += group.members.size
            require(itemCount <= MAX_GROUP_ITEMS)
            group.members.forEach { member ->
                require(member > 0 && members.add(member))
            }
        }

        val retired = HashSet<GroupRef>()
        frame.retired.forEach { ref ->
            validateRef(ref)
            require(retired.add(ref) && ref !in activeRefs)
        }

        val commandSequences = HashSet<Pair<Int, Long>>()
        frame.commands.forEach { command ->
            require(command.playerId >= -1 && command.sequence >= 0 && command.team >= 0)
            require(command.unitIds.size in 1..MAX_COMMAND_UNITS)
            require(command.unitIds.all { it > 0 } && command.unitIds.toSet().size == command.unitIds.size)
            require(commandSequences.add(command.playerId to command.sequence))
            require(command.x.isFinite() && command.y.isFinite())
            require(command.targetId == null || command.targetId > 0)
            command.actionId?.let(::validateActionId)
            require(command.attackMode == null || command.attackMode in 0..5)
            require(command.nativeBytes == null || command.nativeBytes.size <= MAX_NATIVE_BYTES)
        }

        val pathUnits = HashSet<Long>()
        frame.paths.forEach { path ->
            require(path.unitId > 0 && path.revision >= 0 && path.effectiveTick >= 0)
            require(pathUnits.add(path.unitId))
            require(
                path.nodes.size <= MAX_PATH_POINTS && path.total >= path.nodes.size &&
                    (path.truncated || path.total == path.nodes.size),
            )
        }

        val digestRefs = HashSet<GroupRef>()
        frame.digests.forEach { digest ->
            validateRef(digest.ref)
            require(digestRefs.add(digest.ref))
        }

        val birthOrdinals = HashSet<Pair<Long, Int>>()
        val birthIds = HashSet<Long>()
        frame.births.forEach { birth ->
            require(birth.parentId >= 0 && birth.ordinal >= 0 && birth.simulationId > 0)
            require(birthOrdinals.add(birth.parentId to birth.ordinal) && birthIds.add(birth.simulationId))
        }

        val teamIds = HashSet<Int>()
        frame.teams.forEach { team ->
            require(team.team >= 0 && teamIds.add(team.team))
            require(team.credits.isFinite() && kotlin.math.abs(team.credits) <= MAX_TEAM_CREDITS)
            team.rules?.let { require(it.nativeState.size in 1..MAX_TEAM_RULE_BYTES) }
        }
    }

    private fun validateRef(ref: GroupRef) {
        require(ref.id > 0 && ref.epoch > 0)
    }

    private fun writeRef(out: DataOutputStream, ref: GroupRef) {
        out.writeLong(ref.id)
        out.writeLong(ref.epoch)
    }

    private fun readRef(input: DataInputStream) = GroupRef(input.readLong(), input.readLong())

    private fun readCount(input: DataInputStream, maximum: Int): Int = input.readInt().also {
        require(it in 0..maximum)
    }

    private fun readBoolean(input: DataInputStream): Boolean = when (input.readUnsignedByte()) {
        0 -> false
        1 -> true
        else -> throw IllegalArgumentException()
    }

    private fun encodeUtf8(value: String): ByteArray = try {
        val encoded = Charsets.UTF_8.newEncoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .encode(CharBuffer.wrap(value))
        ByteArray(encoded.remaining()).also { encoded.get(it) }
    } catch (_: CharacterCodingException) {
        throw IllegalArgumentException()
    }

    private fun validateActionId(value: String) {
        require(value.length in 1..MAX_ACTION_BYTES)
        require(encodeUtf8(value).size in 1..MAX_ACTION_BYTES)
    }

    private fun decodeUtf8(bytes: ByteArray): String = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (_: CharacterCodingException) {
        throw IllegalArgumentException()
    }

    private fun writeIdentityVarLong(out: DataOutputStream, value: Long) {
        require(value >= 0)
        var remaining = value
        while (remaining >= 128L) {
            out.writeByte(((remaining and 127L) or 128L).toInt())
            remaining = remaining ushr 7
        }
        out.writeByte(remaining.toInt())
    }

    private fun readIdentityVarLong(input: DataInputStream): Long {
        var value = 0L
        for (index in 0 until 9) {
            val next = input.readUnsignedByte()
            value = value or ((next and 127).toLong() shl (index * 7))
            if ((next and 128) == 0) {
                require(index == 0 || (next and 127) != 0)
                return value
            }
        }
        throw IllegalArgumentException()
    }

    private fun writeSignedVarLong(out: DataOutputStream, value: Long) {
        var encoded = (value shl 1) xor (value shr 63)
        while ((encoded and 0x7fL.inv()) != 0L) {
            out.writeByte(((encoded and 0x7fL) or 0x80L).toInt())
            encoded = encoded ushr 7
        }
        out.writeByte(encoded.toInt())
    }

    private fun readSignedVarLong(input: DataInputStream): Long {
        var encoded = 0L
        var shift = 0
        for (index in 0 until 5) {
            val next = input.readUnsignedByte()
            require(index < 4 || (next and 0xe0) == 0)
            encoded = encoded or ((next and 0x7f).toLong() shl shift)
            if ((next and 0x80) == 0) {
                require(index == 0 || (next and 0x7f) != 0)
                require(encoded <= MAX_ZIGZAG_DELTA)
                return (encoded ushr 1) xor -(encoded and 1L)
            }
            shift += 7
        }
        throw IllegalArgumentException()
    }

    private fun compress(bytes: ByteArray): ByteArray {
        val compressor = Deflater(1)
        try {
            compressor.setInput(bytes)
            compressor.finish()
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            while (!compressor.finished()) {
                val count = compressor.deflate(buffer)
                check(count > 0)
                output.write(buffer, 0, count)
            }
            return output.toByteArray()
        } finally {
            compressor.end()
        }
    }

    private fun decompress(bytes: ByteArray, expectedLength: Int): ByteArray {
        val inflater = Inflater()
        try {
            inflater.setInput(bytes)
            val output = ByteArray(expectedLength)
            var offset = 0
            while (!inflater.finished() && offset < expectedLength) {
                val count = inflater.inflate(output, offset, expectedLength - offset)
                if (count == 0) {
                    require(inflater.finished())
                }
                offset += count
            }
            if (!inflater.finished()) {
                val overflow = ByteArray(1)
                val count = inflater.inflate(overflow)
                require(count == 0 && inflater.finished())
            }
            require(offset == expectedLength && inflater.finished() && inflater.remaining == 0)
            return output
        } catch (_: DataFormatException) {
            throw IllegalArgumentException()
        } finally {
            inflater.end()
        }
    }
}

/** Commits a timeline frame only after every ordered part has arrived and decoded. */
class GroupTickAssembler(private val maxPendingParts: Int = GroupProtocol.MAX_PARTS) {
    private var active = false
    private var pendingTick = -1L
    private var pendingCount = 0
    private var nextIndex = 0
    private val pending = ByteArrayOutputStream()
    private var lastTick = -1L

    init {
        require(maxPendingParts in 1..GroupProtocol.MAX_PARTS)
    }

    fun accept(part: GroupTickPart): GroupTick? {
        require(part.tick >= 0 && part.count in 1..maxPendingParts && part.index in 0 until part.count)
        require(part.payload.size in 1..GroupProtocol.MAX_PART_BYTES)
        if (!active) {
            require(part.index == 0)
            require(lastTick < 0 || (lastTick < Long.MAX_VALUE && part.tick == lastTick + 1))
            active = true
            pendingTick = part.tick
            pendingCount = part.count
            nextIndex = 0
            pending.reset()
        }
        require(part.tick == pendingTick && part.count == pendingCount && part.index == nextIndex)
        require(pending.size().toLong() + part.payload.size <= GroupProtocol.MAX_FRAME)
        pending.write(part.payload)
        nextIndex++
        if (nextIndex != pendingCount) return null

        val frame = GroupProtocol.decode(part.tick, pending.toByteArray())
        lastTick = frame.tick
        active = false
        pendingTick = -1L
        pendingCount = 0
        nextIndex = 0
        pending.reset()
        return frame
    }

    fun reset() {
        active = false
        pendingTick = -1L
        pendingCount = 0
        nextIndex = 0
        lastTick = -1L
        pending.reset()
    }
}
