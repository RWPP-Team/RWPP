/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.game.replay

import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.files.FileLoader
import io.github.rwpp.api.game.map.Replay
import java.io.*

internal data class ReplayTimelineMetadata(
    /** Absolute, zero-based tick written by the replay writer's final wait block. */
    val stoppedFrame: Int,
    val gameTimeMillis: Int,
    val commandCount: Int,
)

internal enum class ReplayIntegrityStatus {
    HEALTHY,
    MISSING_FOOTER,
    TRUNCATED_TAIL,
    UNRECOVERABLE,
    ;

    val repairable: Boolean
        get() = this == MISSING_FOOTER || this == TRUNCATED_TAIL
}

internal data class ReplayInspectionReport(
    val status: ReplayIntegrityStatus,
    val lastValidByteOffset: Long,
    val stoppedFrame: Int,
    val estimatedTimeMillis: Int,
    val commandCount: Int,
    val resyncCount: Int,
    val strictTimeline: ReplayTimelineMetadata?,
    val recoveredTimeline: ReplayTimelineMetadata?,
    val rwppMarked: Boolean = false,
)

/** Use the same abstract replay directory and mounted-storage backend as the game. */
internal object ReplayFiles {
    internal data class ReplaySeekCheckpoint(
        val file: File,
        val baseTick: Int,
        val baseTimeMillis: Int,
    )

    /**
     * Build a short replay stream from the latest native resync before [targetTick].
     * The native reader still owns the game state, while the expensive prefix is
     * replaced with the already recorded save contained in the resync block.
     */
    internal fun createSeekCheckpoint(replayName: String, targetTick: Int): ReplaySeekCheckpoint? {
        val source = try { FileLoader.openByPath(file(replayName)) } catch (_: Exception) { null } ?: return null
        val checkpoint = try {
            source.use { scanSeekCheckpoint(it, targetTick) }
        } catch (_: Exception) {
            null
        } ?: return null

        val temporary = try { File.createTempFile("rwpp-replay-seek-", ".replay") } catch (_: Exception) { return null }
        try {
            val output = DataOutputStream(BufferedOutputStream(FileOutputStream(temporary)))
            output.use { out ->
                out.writeUTF("rustedWarfareReplay")
                out.writeInt(checkpoint.versionCode)
                out.writeInt(checkpoint.saveVersion)
                out.writeUTF(checkpoint.platformDetails)
                out.writeBoolean(checkpoint.demoVersion)
                writeBlock(out, "gamesave", checkpoint.snapshot)
                writeResyncBlock(out, checkpoint)

                val second = try { FileLoader.openByPath(file(replayName)) } catch (_: Exception) { null }
                    ?: error("Cannot reopen replay")
                second.use { input ->
                    val data = DataInputStream(BufferedInputStream(input))
                    data.readUTF()
                    data.readInt()
                    data.readInt()
                    data.readUTF()
                    data.readBoolean()
                    var index = 0
                    while (true) {
                        val name = try { data.readUTF() } catch (_: EOFException) { break }
                        val length = data.readInt()
                        require(length in 0..MAX_SINGLE_BLOCK_BYTES) { "Invalid replay block length" }
                        val payload = ByteArray(length)
                        data.readFully(payload)
                        if (index++ <= checkpoint.blockIndex) continue
                        if (name == "endReplayMetaData") continue
                        writeBlock(out, name, payload)
                        if (name == "end") break
                    }
                }
            }
            temporary.deleteOnExit()
            return ReplaySeekCheckpoint(temporary, checkpoint.frame, checkpoint.timeMillis)
        } catch (_: Exception) {
            runCatching { temporary.delete() }
            return null
        }
    }
    /** FileLoader treats relative paths as virtual asset paths on desktop. File-based
     * replay APIs resolve the same File using its absolute path, so use that form
     * for existence checks as well (including SAF mounted paths on Android).
     */
    internal fun fileExistsAtAbsolutePath(file: File, exists: (String) -> Boolean): Boolean =
        exists(file.absolutePath)

    private fun fileExists(file: File): Boolean =
        fileExistsAtAbsolutePath(file) { FileLoader.fileExists(it) }

    private fun file(name: String, suffix: String = ""): File {
        require(name.isNotBlank() && name != "." && name != ".." && '/' !in name && '\\' !in name) {
            "Invalid replay filename"
        }
        return GameEngine.getInstance().replayEngine.getReplayFile(name + suffix, true)
    }

    private fun file(replay: Replay, suffix: String = ""): File = file(replay.name, suffix)

    private fun validateNewName(value: String): String {
        val name = value.trim()
        require(name.isNotEmpty() && name != "." && name != "..") { "Replay name cannot be empty" }
        require(name.none { it.isISOControl() || it in charArrayOf('/', '\\', ':', '*', '?', '"', '<', '>', '|') }) {
            "Replay name contains characters that are not allowed in a filename"
        }
        require(!name.endsWith(' ') && !name.endsWith('.')) { "Replay name cannot end with a space or period" }
        return name
    }

    fun open(replay: Replay): InputStream = checkNotNull(FileLoader.openByPath(file(replay))) {
        "Cannot open replay ${replay.name}"
    }

    fun lastModifiedMillis(replay: Replay): Long? =
        runCatching { file(replay).lastModified().takeIf { it > 0L } }.getOrNull()

    fun readMapSidecar(replay: Replay, read: (InputStream) -> ByteArray): ByteArray? {
        val sidecar = file(replay, ".map")
        if (!fileExists(sidecar)) return null
        return FileLoader.openByPath(sidecar)?.use(read)
    }

    /** Reads and validates complete end metadata while streaming past the potentially large save block. */
    fun readTimelineMetadata(replayName: String): ReplayTimelineMetadata? {
        val source = try {
            FileLoader.openByPath(file(replayName))
        } catch (_: Exception) {
            null
        } ?: return null
        return try {
            source.use { readTimelineMetadata(it) }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Reads complete end metadata, falling back to a recovered timeline for unfinalized or
     * truncated-tail replays that still contain a valid initial save and recorded blocks.
     */
    fun readTimelineMetadataOrRecover(replayName: String): ReplayTimelineMetadata? {
        val report = inspect(replayName) ?: return null
        return report.strictTimeline ?: report.recoveredTimeline
    }

    internal fun readTimelineMetadata(source: InputStream): ReplayTimelineMetadata? =
        inspect(source).strictTimeline

    fun inspect(replay: Replay): ReplayInspectionReport? = inspect(replay.name)

    fun inspect(replayName: String): ReplayInspectionReport? {
        val source = try {
            FileLoader.openByPath(file(replayName))
        } catch (_: Exception) {
            null
        } ?: return null
        return try {
            source.use { inspect(it) }
        } catch (_: Exception) {
            null
        }
    }

    internal fun inspect(source: InputStream): ReplayInspectionReport {
        val counting = CountingInputStream(BufferedInputStream(source))
        val input = DataInputStream(counting)
        var rwppReplayMarked = false
        try {
            if (input.readUTF() != "rustedWarfareReplay") return unrecoverableReport()
            input.readInt() // Engine version code.
            val saveVersion = input.readInt()
            if (saveVersion < 11) return unrecoverableReport()
            val platformDetails = input.readUTF()
            rwppReplayMarked = platformDetails.startsWith("RWPP_REPLAY|")
            input.readBoolean() // Demo version.
        } catch (_: Exception) {
            return unrecoverableReport()
        }

        var sawGameSave = false
        var sawEnd = false
        var sawTruncatedTail = false
        var lastValidPreEndOffset = 0L
        var finalWaitFrame: Int? = null
        var maxFrame = 0
        var commandCount = 0
        var resyncCount = 0
        var lastResyncFrame = 0
        var lastResyncTimeMillis: Int? = null
        var previousBlockName: String? = null

        while (true) {
            val blockStartOffset = counting.bytesRead
            val blockName = try {
                input.readUTF()
            } catch (_: EOFException) {
                if (counting.bytesRead > blockStartOffset) sawTruncatedTail = true
                break
            } catch (_: Exception) {
                sawTruncatedTail = true
                break
            }
            val blockLength = try {
                input.readInt()
            } catch (_: Exception) {
                sawTruncatedTail = true
                break
            }
            if (blockLength < 0 || blockLength > MAX_SINGLE_BLOCK_BYTES) {
                sawTruncatedTail = true
                break
            }

            try {
                when (blockName) {
                    "gamesave" -> {
                        if (sawGameSave || sawEnd) {
                            sawTruncatedTail = true
                            break
                        }
                        skipFully(input, blockLength)
                        sawGameSave = true
                        lastValidPreEndOffset = counting.bytesRead
                    }

                    "rc" -> {
                        if (!sawGameSave || sawEnd || blockLength < Int.SIZE_BYTES) {
                            sawTruncatedTail = true
                            break
                        }
                        val frame = input.readInt()
                        skipFully(input, blockLength - Int.SIZE_BYTES)
                        if (frame >= 0 && frame != Int.MAX_VALUE) maxFrame = maxOf(maxFrame, frame)
                        commandCount++
                        lastValidPreEndOffset = counting.bytesRead
                    }

                    "wait" -> {
                        if (!sawGameSave || sawEnd || blockLength != Int.SIZE_BYTES) {
                            sawTruncatedTail = true
                            break
                        }
                        val frame = input.readInt()
                        finalWaitFrame = frame
                        if (frame >= 0 && frame != Int.MAX_VALUE) maxFrame = maxOf(maxFrame, frame)
                        lastValidPreEndOffset = counting.bytesRead
                    }

                    "cs", "es", "chat" -> {
                        if (!sawGameSave || sawEnd) {
                            sawTruncatedTail = true
                            break
                        }
                        if (blockLength >= Int.SIZE_BYTES) {
                            val frame = input.readInt()
                            skipFully(input, blockLength - Int.SIZE_BYTES)
                            if (frame >= 0 && frame != Int.MAX_VALUE) maxFrame = maxOf(maxFrame, frame)
                        } else {
                            skipFully(input, blockLength)
                        }
                        lastValidPreEndOffset = counting.bytesRead
                    }

                    "resync" -> {
                        if (!sawGameSave || sawEnd) {
                            sawTruncatedTail = true
                            break
                        }
                        if (blockLength >= Int.SIZE_BYTES * 3) {
                            val frame = input.readInt()
                            val resyncTick = input.readInt()
                            val resyncTime = input.readInt()
                            skipFully(input, blockLength - Int.SIZE_BYTES * 3)
                            val effectiveFrame = maxOf(frame, resyncTick)
                            if (effectiveFrame >= 0 && effectiveFrame != Int.MAX_VALUE) {
                                maxFrame = maxOf(maxFrame, effectiveFrame)
                                lastResyncFrame = effectiveFrame
                            }
                            if (resyncTime >= 0) lastResyncTimeMillis = resyncTime
                        } else {
                            skipFully(input, blockLength)
                        }
                        resyncCount++
                        lastValidPreEndOffset = counting.bytesRead
                    }

                    "end" -> {
                        if (!sawGameSave || sawEnd || blockLength != 0 || finalWaitFrame == null) {
                            sawTruncatedTail = true
                            break
                        }
                        sawEnd = true
                    }

                    "endReplayMetaData" -> {
                        if (!sawGameSave || !sawEnd || previousBlockName != "end" ||
                            blockLength > MAX_REPLAY_METADATA_BYTES
                        ) {
                            sawTruncatedTail = true
                            break
                        }
                        val payload = ByteArray(blockLength)
                        input.readFully(payload)
                        val metadata = DataInputStream(ByteArrayInputStream(payload))
                        val metadataVersion = metadata.readByte().toInt()
                        val stoppedFrame = metadata.readInt()
                        val stoppedTimeMillis = metadata.readInt()
                        val metaCommandCount = metadata.readInt()
                        val metaResyncCount = metadata.readInt()
                        val textMetadata = metadata.readUTF()
                        val expectedText =
                            "{frames:$stoppedFrame,time:$stoppedTimeMillis,commandCount:$metaCommandCount,resyncCount:$metaResyncCount}"

                        if (metadata.available() == 0 && metadataVersion == 0 &&
                            stoppedFrame >= 0 && stoppedFrame != Int.MAX_VALUE &&
                            stoppedTimeMillis >= 0 && metaCommandCount >= 0 && metaResyncCount >= 0 &&
                            finalWaitFrame == stoppedFrame && textMetadata == expectedText
                        ) {
                            val strict = ReplayTimelineMetadata(
                                stoppedFrame = stoppedFrame,
                                gameTimeMillis = stoppedTimeMillis,
                                commandCount = metaCommandCount,
                            )
                            return ReplayInspectionReport(
                                status = ReplayIntegrityStatus.HEALTHY,
                                lastValidByteOffset = counting.bytesRead,
                                stoppedFrame = stoppedFrame,
                                estimatedTimeMillis = stoppedTimeMillis,
                                commandCount = metaCommandCount,
                                resyncCount = metaResyncCount,
                                strictTimeline = strict,
                                recoveredTimeline = strict,
                                rwppMarked = rwppReplayMarked,
                            )
                        }
                        sawTruncatedTail = true
                        break
                    }

                    else -> {
                        if (!sawGameSave || sawEnd || !isPlausibleBlockName(blockName)) {
                            sawTruncatedTail = true
                            break
                        }
                        skipFully(input, blockLength)
                        lastValidPreEndOffset = counting.bytesRead
                    }
                }
            } catch (_: Exception) {
                sawTruncatedTail = true
                break
            }
            previousBlockName = blockName
        }

        if (!sawGameSave || lastValidPreEndOffset <= 0L) return unrecoverableReport()

        val recoveredFrame = maxOf(maxFrame, (finalWaitFrame ?: 0).coerceAtLeast(0))
        val estimatedTimeMillis = estimateReplayTimeMillis(
            stoppedFrame = recoveredFrame,
            lastResyncFrame = lastResyncFrame,
            lastResyncTimeMillis = lastResyncTimeMillis,
        )
        val recovered = ReplayTimelineMetadata(
            stoppedFrame = recoveredFrame,
            gameTimeMillis = estimatedTimeMillis,
            commandCount = commandCount,
        )
        val status = if (sawTruncatedTail || sawEnd) {
            ReplayIntegrityStatus.TRUNCATED_TAIL
        } else {
            ReplayIntegrityStatus.MISSING_FOOTER
        }
        return ReplayInspectionReport(
            status = status,
            lastValidByteOffset = lastValidPreEndOffset,
            stoppedFrame = recoveredFrame,
            estimatedTimeMillis = estimatedTimeMillis,
            commandCount = commandCount,
            resyncCount = resyncCount,
            strictTimeline = null,
            recoveredTimeline = recovered,
            rwppMarked = rwppReplayMarked,
        )
    }

    /**
     * Repairs an unfinalized or trailing-truncated replay stream by preserving every intact block
     * up to [ReplayInspectionReport.lastValidByteOffset] and writing the canonical native footer.
     */
    internal fun repairStream(
        openSource: () -> InputStream,
        output: OutputStream,
    ): ReplayInspectionReport {
        val report = openSource().use { inspect(it) }
        if (report.status == ReplayIntegrityStatus.HEALTHY) return report
        require(report.status.repairable) { "Replay cannot be repaired: header or initial save is damaged" }

        val bufferedOut = BufferedOutputStream(output)
        openSource().use { source ->
            copyExactBytes(source, bufferedOut, report.lastValidByteOffset)
        }
        val dataOut = DataOutputStream(bufferedOut)
        writeCanonicalFooter(
            output = dataOut,
            stoppedFrame = report.stoppedFrame,
            stoppedTimeMillis = report.estimatedTimeMillis,
            commandCount = report.commandCount,
            resyncCount = report.resyncCount,
        )
        dataOut.flush()
        bufferedOut.flush()
        return report
    }

    /** Safely repairs a damaged replay file in-place with verification and automatic rollback. */
    fun repair(replay: Replay): ReplayInspectionReport {
        val target = file(replay)
        val initial = inspect(replay) ?: error("Cannot open replay ${replay.name}")
        if (initial.status == ReplayIntegrityStatus.HEALTHY) return initial
        require(initial.status.repairable) { "Replay header or initial save is damaged and cannot be repaired" }

        val originalModified = runCatching { target.lastModified() }.getOrDefault(0L)
        val tempFile = file(replay, ".repair.tmp")
        val backupFile = file(replay, ".repair.bak")
        if (fileExists(tempFile)) FileLoader.deleteFile(tempFile)
        if (fileExists(backupFile)) FileLoader.deleteFile(backupFile)

        try {
            val out = checkNotNull(FileLoader.openOutput(tempFile, false)) {
                "Cannot create temporary repair file for ${replay.name}"
            }
            out.use {
                repairStream(openSource = { open(replay) }, output = it)
            }
            val verified = FileLoader.openByPath(tempFile)?.use { inspect(it) }
                ?: error("Cannot read back repaired replay ${replay.name}")
            check(verified.status == ReplayIntegrityStatus.HEALTHY) {
                "Repaired replay failed verification (${verified.status})"
            }
            if (originalModified > 0L) runCatching { tempFile.setLastModified(originalModified) }

            check(FileLoader.renameFile(target, backupFile)) { "Cannot stage backup for ${replay.name}" }
            try {
                check(FileLoader.renameFile(tempFile, target)) { "Cannot replace replay ${replay.name}" }
            } catch (failure: Throwable) {
                runCatching { FileLoader.renameFile(backupFile, target) }
                throw failure
            }
            runCatching { FileLoader.deleteFile(backupFile) }
            return verified
        } catch (failure: Throwable) {
            runCatching { if (fileExists(tempFile)) FileLoader.deleteFile(tempFile) }
            throw failure
        }
    }

    private fun writeCanonicalFooter(
        output: DataOutputStream,
        stoppedFrame: Int,
        stoppedTimeMillis: Int,
        commandCount: Int,
        resyncCount: Int,
    ) {
        val waitBytes = ByteArrayOutputStream(Int.SIZE_BYTES).apply {
            DataOutputStream(this).writeInt(stoppedFrame)
        }.toByteArray()
        writeBlock(output, "wait", waitBytes)
        writeBlock(output, "end", ByteArray(0))

        val textMetadata =
            "{frames:$stoppedFrame,time:$stoppedTimeMillis,commandCount:$commandCount,resyncCount:$resyncCount}"
        val metaBytes = ByteArrayOutputStream(128).apply {
            DataOutputStream(this).use { meta ->
                meta.writeByte(0)
                meta.writeInt(stoppedFrame)
                meta.writeInt(stoppedTimeMillis)
                meta.writeInt(commandCount)
                meta.writeInt(resyncCount)
                meta.writeUTF(textMetadata)
            }
        }.toByteArray()
        writeBlock(output, "endReplayMetaData", metaBytes)
    }

    private fun writeBlock(output: DataOutputStream, name: String, payload: ByteArray) {
        output.writeUTF(name)
        output.writeInt(payload.size)
        output.write(payload)
    }

    private data class SeekScan(
        val versionCode: Int,
        val saveVersion: Int,
        val platformDetails: String,
        val demoVersion: Boolean,
        val frame: Int,
        val timeSeconds: Int,
        val timeMillis: Int,
        val currentStepRate: Float,
        val stepRate: Float,
        val snapshot: ByteArray,
        val blockIndex: Int,
    )

    private fun scanSeekCheckpoint(source: InputStream, targetTick: Int): SeekScan? {
        val data = DataInputStream(BufferedInputStream(source))
        if (data.readUTF() != "rustedWarfareReplay") return null
        val versionCode = data.readInt()
        val saveVersion = data.readInt()
        val platformDetails = data.readUTF()
        val demoVersion = data.readBoolean()
        var index = 0
        var best: SeekScan? = null
        while (true) {
            val name = try { data.readUTF() } catch (_: EOFException) { break }
            val length = data.readInt()
            if (length !in 0..MAX_SINGLE_BLOCK_BYTES) return best
            val payload = ByteArray(length)
            data.readFully(payload)
            if (name == "resync") {
                val parsed = parseResyncPayload(payload)
                if (parsed != null && parsed.frame <= targetTick &&
                    (best == null || parsed.frame > best.frame)
                ) {
                    best = SeekScan(
                        versionCode, saveVersion, platformDetails, demoVersion,
                        parsed.frame, parsed.timeSeconds, parsed.timeMillis, parsed.currentStepRate,
                        parsed.stepRate, parsed.snapshot, index,
                    )
                }
            }
            index++
        }
        return best
    }

    private data class ParsedResync(
        val frame: Int,
        val timeSeconds: Int,
        val timeMillis: Int,
        val currentStepRate: Float,
        val stepRate: Float,
        val snapshot: ByteArray,
    )

    private fun parseResyncPayload(payload: ByteArray): ParsedResync? = try {
        val data = DataInputStream(ByteArrayInputStream(payload))
        val frame = data.readInt()
        val timeSeconds = data.readInt()
        val timeMillis = data.readInt()
        val currentStepRate = data.readFloat()
        val stepRate = data.readFloat()
        val length = data.readInt()
        if (frame < 0 || length !in 1..MAX_SINGLE_BLOCK_BYTES || length > data.available()) return null
        val snapshot = ByteArray(length)
        data.readFully(snapshot)
        ParsedResync(frame, timeSeconds, timeMillis, currentStepRate, stepRate, snapshot)
    } catch (_: Exception) {
        null
    }

    private fun writeResyncBlock(output: DataOutputStream, checkpoint: SeekScan) {
        val payload = ByteArrayOutputStream(checkpoint.snapshot.size + 32).also { bytes ->
            DataOutputStream(bytes).use { data ->
                data.writeInt(checkpoint.frame)
                data.writeInt(checkpoint.timeSeconds)
                data.writeInt(checkpoint.timeMillis)
                data.writeFloat(checkpoint.currentStepRate)
                data.writeFloat(checkpoint.stepRate)
                data.writeInt(checkpoint.snapshot.size)
                data.write(checkpoint.snapshot)
            }
        }.toByteArray()
        writeBlock(output, "resync", payload)
    }

    private fun estimateReplayTimeMillis(
        stoppedFrame: Int,
        lastResyncFrame: Int,
        lastResyncTimeMillis: Int?,
    ): Int {
        val estimatedLong = if (lastResyncTimeMillis != null) {
            val deltaFrames = (stoppedFrame - lastResyncFrame).coerceAtLeast(0).toLong()
            lastResyncTimeMillis.toLong() + (deltaFrames * 1000L) / 60L
        } else {
            (stoppedFrame.coerceAtLeast(0).toLong() * 1000L) / 60L
        }
        return estimatedLong.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    }

    private fun isPlausibleBlockName(name: String): Boolean =
        name.length in 1..64 && name.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' || it == '-' }

    private fun unrecoverableReport(): ReplayInspectionReport = ReplayInspectionReport(
        status = ReplayIntegrityStatus.UNRECOVERABLE,
        lastValidByteOffset = 0L,
        stoppedFrame = 0,
        estimatedTimeMillis = 0,
        commandCount = 0,
        resyncCount = 0,
        strictTimeline = null,
        recoveredTimeline = null,
        rwppMarked = false,
    )

    private fun copyExactBytes(source: InputStream, output: OutputStream, byteCount: Long) {
        var remaining = byteCount
        val buffer = ByteArray(16 * 1024)
        while (remaining > 0L) {
            val chunk = minOf(buffer.size.toLong(), remaining).toInt()
            val read = source.read(buffer, 0, chunk)
            if (read < 0) throw EOFException("Unexpected EOF while copying replay bytes")
            if (read > 0) {
                output.write(buffer, 0, read)
                remaining -= read.toLong()
            }
        }
    }

    private class CountingInputStream(input: InputStream) : FilterInputStream(input) {
        var bytesRead: Long = 0L
            private set

        override fun read(): Int {
            val b = super.read()
            if (b >= 0) bytesRead++
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val count = super.read(b, off, len)
            if (count > 0) bytesRead += count.toLong()
            return count
        }

        override fun skip(n: Long): Long {
            val skipped = super.skip(n)
            if (skipped > 0L) bytesRead += skipped
            return skipped
        }
    }

    private fun skipFully(input: DataInputStream, byteCount: Int) {
        var remaining = byteCount
        val buffer = ByteArray(8192)
        while (remaining > 0) {
            val read = input.read(buffer, 0, minOf(buffer.size, remaining))
            if (read < 0) throw EOFException("Truncated replay block")
            if (read == 0) {
                if (input.read() < 0) throw EOFException("Truncated replay block")
                remaining--
            } else {
                remaining -= read
            }
        }
    }

    private const val MAX_REPLAY_METADATA_BYTES = 4096
    private const val MAX_SINGLE_BLOCK_BYTES = 256 * 1024 * 1024

    fun sourcePath(replay: Replay): String = file(replay).absolutePath

    /** Rename the replay and its optional companion map through the game's storage backend. */
    fun rename(replay: Replay, requestedName: String): String {
        val oldName = replay.name
        val oldHasExtension = oldName.endsWith(".replay", ignoreCase = true)
        val requested = validateNewName(requestedName)
        val newName = if (oldHasExtension && !requested.endsWith(".replay", ignoreCase = true)) {
            "$requested.replay"
        } else {
            requested
        }
        validateNewName(newName)

        if (newName.equals(oldName, ignoreCase = true)) return oldName

        val source = file(oldName)
        val destination = file(newName)
        val sourceCompanion = file(oldName, ".map")
        val destinationCompanion = file(newName, ".map")
        val hasSourceCompanion = fileExists(sourceCompanion)
        check(!fileExists(destination)) { "A replay named $newName already exists" }
        check(
            !fileExists(destinationCompanion) || sourceCompanion.absolutePath.equals(
                destinationCompanion.absolutePath,
                ignoreCase = true
            )
        ) {
            "A companion map for $newName already exists"
        }

        check(FileLoader.renameFile(source, destination)) { "Cannot rename replay $oldName" }
        if (hasSourceCompanion) {
            try {
                check(FileLoader.renameFile(sourceCompanion, destinationCompanion)) {
                    "Cannot rename companion map for $oldName"
                }
            } catch (failure: Throwable) {
                val rolledBack = runCatching { FileLoader.renameFile(destination, source) }.getOrDefault(false)
                if (!rolledBack) {
                    throw IllegalStateException(
                        "Replay was renamed to $newName but its companion map could not be moved and rollback failed",
                        failure,
                    )
                }
                throw failure
            }
        }
        return newName
    }

    fun delete(replay: Replay) {
        check(FileLoader.deleteFile(file(replay))) { "Cannot delete replay ${replay.name}" }
        // The game keeps a companion map beside some recordings.
        val companion = file(replay, ".map")
        if (fileExists(companion)) {
            check(FileLoader.deleteFile(companion)) { "Cannot delete companion map for ${replay.name}" }
        }
    }
}
