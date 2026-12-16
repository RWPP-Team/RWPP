package io.github.rwpp.ui

import io.github.rwpp.api.game.map.Replay
import io.github.rwpp.game.replay.ReplayFiles
import io.github.rwpp.game.replay.ReplayIntegrityStatus
import io.github.rwpp.game.replay.ReplayMapLookup
import io.github.rwpp.game.replay.ReplayTimelineMetadata
import io.github.rwpp.game.replay.parseReplay
import io.github.rwpp.game.replay.sortReplays
import io.github.rwpp.mixin.replay.NativeReplayWriterAccessMixin
import io.github.rwpp.mixin.replay.NativeReplayWriterDrainMixin
import kim.der.relaycn.asm.AsmRegistry
import kim.der.relaycn.asm.transformer.AsmProcessor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import java.time.ZoneId
import kotlin.test.*

class ReplayTimelineMetadataTest {
    @Test
    fun checksRelativeReplayFilesUsingTheAbsoluteStoragePath() {
        val workingDirectory = File(".").canonicalFile.toPath()
        val temporaryDirectory = Files.createTempDirectory(workingDirectory, "rwpp-replay-files-")
        try {
            val companionPath = temporaryDirectory.resolve("sample.replay.map")
            Files.writeString(companionPath, "companion")
            val relativeFile = workingDirectory.relativize(companionPath).toFile()
            assertFalse(relativeFile.isAbsolute)

            var queriedPath: String? = null
            val exists = ReplayFiles.fileExistsAtAbsolutePath(relativeFile) { path ->
                queriedPath = path
                File(path).isAbsolute && File(path).isFile
            }

            assertEquals(relativeFile.absolutePath, queriedPath)
            assertTrue(exists)
        } finally {
            temporaryDirectory.toFile().deleteRecursively()
        }
    }

    @Test
    fun readsCompleteMetadataAfterStreamingPastLargeInitialSave() {
        val result = parse(replayBytes(stoppedFrame = 272, commandCount = 1))

        assertEquals(
            ReplayTimelineMetadata(stoppedFrame = 272, gameTimeMillis = 12_340, commandCount = 1),
            result,
        )
    }

    @Test
    fun preservesZeroCommandCountForTheNativeReaderLimitation() {
        val result = parse(replayBytes(stoppedFrame = 80, commandCount = 0))

        assertEquals(0, result?.commandCount)
        assertEquals(80, result?.stoppedFrame)
    }

    @Test
    fun rejectsIncompleteOrInconsistentEndMetadata() {
        val inconsistentWait = replayBytes(stoppedFrame = 272, commandCount = 1, waitFrame = 271)
        val truncatedMetadata = replayBytes(stoppedFrame = 272, commandCount = 1).dropLast(3).toByteArray()

        assertNull(parse(inconsistentWait))
        assertNull(parse(truncatedMetadata))
    }

    @Test
    fun sortsMixedLocaleReplaysByExactSecondAndFallsBackToFileModifiedTime() {
        fun stubMap(name: String) = object : io.github.rwpp.api.game.map.GameMap(
            id = 1,
            mapName = name,
            mapType = com.corrodinggames.rts.gameFramework.network.GameSetupMapType.skirmishMap,
            inputStreamProvider = { ByteArrayInputStream(byteArrayOf()) },
        ) {
            override fun displayName(): String = name
        }
        val lookup = ReplayMapLookup(listOf(stubMap("Crossing"), stubMap("my_saved_match")))
        val zone = ZoneId.of("UTC")
        val rEnEarlier = parseReplay(
            Replay(1, "Crossing [v1.15] (5 Aug 2025 15.38.30).replay"),
            lookup,
            zoneId = zone,
        )
        val rZhMorning = parseReplay(
            Replay(2, "Crossing [v1.15] (15 12月 2026 09.10.00).replay"),
            lookup,
            zoneId = zone,
        )
        val rZhEvening = parseReplay(
            Replay(3, "Crossing [v1.15] (15 12月 2026 21.31.55).replay"),
            lookup,
            zoneId = zone,
        )
        val rRenamed = parseReplay(
            Replay(4, "my_saved_match.replay"),
            lookup,
            fileLastModifiedMillis = 1_780_000_000_000L, // May 2026 (between Aug 2025 and Dec 2026)
            zoneId = zone,
        )

        val newestFirst = sortReplays(listOf(rEnEarlier, rZhMorning, rRenamed, rZhEvening), sortIndex = 0)
        assertEquals(listOf(3, 2, 4, 1), newestFirst.map { it.id })

        val oldestFirst = sortReplays(listOf(rEnEarlier, rZhMorning, rRenamed, rZhEvening), sortIndex = 1)
        assertEquals(listOf(1, 4, 2, 3), oldestFirst.map { it.id })
    }

    @Test
    fun inspectsAndRepairsMissingFooterAndTruncatedTailReplays() {
        val missingFooter = unfinalizedReplayBytes(frames = listOf(120, 480, 960))
        val missingReport = ReplayFiles.inspect(ByteArrayInputStream(missingFooter))
        assertEquals(ReplayIntegrityStatus.MISSING_FOOTER, missingReport.status)
        assertTrue(missingReport.status.repairable)
        assertNull(missingReport.strictTimeline)
        assertEquals(960, missingReport.recoveredTimeline?.stoppedFrame)
        assertEquals(3, missingReport.recoveredTimeline?.commandCount)

        val repairedFromMissing = ByteArrayOutputStream()
        ReplayFiles.repairStream(openSource = { ByteArrayInputStream(missingFooter) }, output = repairedFromMissing)
        val repairedMeta = ReplayFiles.readTimelineMetadata(ByteArrayInputStream(repairedFromMissing.toByteArray()))
        assertNotNull(repairedMeta)
        assertEquals(960, repairedMeta.stoppedFrame)
        assertEquals(3, repairedMeta.commandCount)
        assertEquals(16_000, repairedMeta.gameTimeMillis)

        // Append a half-written truncated block at the tail to simulate a crash/unflushed buffer.
        val truncatedTail = ByteArrayOutputStream().apply {
            write(missingFooter)
            DataOutputStream(this).apply {
                writeUTF("rc")
                writeInt(64)
                writeInt(1020)
                write(ByteArray(7)) // Truncated mid-block.
            }
        }.toByteArray()

        val truncatedReport = ReplayFiles.inspect(ByteArrayInputStream(truncatedTail))
        assertEquals(ReplayIntegrityStatus.TRUNCATED_TAIL, truncatedReport.status)
        assertTrue(truncatedReport.status.repairable)
        assertEquals(missingFooter.size.toLong(), truncatedReport.lastValidByteOffset)

        val repairedFromTruncated = ByteArrayOutputStream()
        ReplayFiles.repairStream(openSource = { ByteArrayInputStream(truncatedTail) }, output = repairedFromTruncated)
        val verifiedTruncated = ReplayFiles.inspect(ByteArrayInputStream(repairedFromTruncated.toByteArray()))
        assertEquals(ReplayIntegrityStatus.HEALTHY, verifiedTruncated.status)
        assertEquals(960, verifiedTruncated.strictTimeline?.stoppedFrame)
        assertEquals(3, verifiedTruncated.strictTimeline?.commandCount)

        // Corrupt header / truncated gamesave cannot be repaired.
        val corruptSave = ByteArrayOutputStream().apply {
            DataOutputStream(this).use { out ->
                out.writeUTF("rustedWarfareReplay")
                out.writeInt(1)
                out.writeInt(96)
                out.writeUTF("test")
                out.writeBoolean(false)
                out.writeUTF("gamesave")
                out.writeInt(4096)
                out.write(ByteArray(32))
            }
        }.toByteArray()
        val unrecoverable = ReplayFiles.inspect(ByteArrayInputStream(corruptSave))
        assertEquals(ReplayIntegrityStatus.UNRECOVERABLE, unrecoverable.status)
        assertFalse(unrecoverable.status.repairable)
    }

    @Test
    fun replayWriterDrainMixinWeavesCleanlyIntoBackgroundWriter() {
        val targetName = "com/corrodinggames/rts/gameFramework/ReplayEngineBackgroundFileWriteRunnable"
        val loader = ReplayTimelineMetadataTest::class.java.classLoader
        val classBytes = checkNotNull(
            loader.getResourceAsStream("$targetName.class")?.use { it.readBytes() }
        )
        AsmRegistry.clear()
        try {
            AsmRegistry.register(NativeReplayWriterAccessMixin::class.java)
            AsmRegistry.register(NativeReplayWriterDrainMixin::class.java)
            val transformed = AsmProcessor().transform(targetName, classBytes, loader)
            val node = ClassNode()
            ClassReader(transformed).accept(node, 0)
            assertTrue("io/github/rwpp/game/nativeaccess/NativeReplayWriterAccess" in node.interfaces)
            val stopRecording = node.methods.single { it.name == "stopRecording" && it.desc == "()V" }
            val invokesDrain = stopRecording.instructions.toArray().any { insn ->
                insn is MethodInsnNode &&
                    insn.owner == "io/github/rwpp/mixin/replay/NativeReplayWriterDrainMixin" &&
                    insn.name == "drainBeforeStop"
            }
            assertTrue(invokesDrain, "Expected stopRecording() to invoke NativeReplayWriterDrainMixin.drainBeforeStop")
        } finally {
            AsmRegistry.clear()
        }
    }

    private fun unfinalizedReplayBytes(frames: List<Int>): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { replay ->
            replay.writeUTF("rustedWarfareReplay")
            replay.writeInt(1)
            replay.writeInt(96)
            replay.writeUTF("test platform")
            replay.writeBoolean(false)
            writeBlock(replay, "gamesave", ByteArray(256))
            for (frame in frames) {
                val cmd = ByteArrayOutputStream()
                DataOutputStream(cmd).use {
                    it.writeInt(frame)
                    it.write(byteArrayOf(1, 2, 3, 4))
                }
                writeBlock(replay, "rc", cmd.toByteArray())
            }
        }
        return bytes.toByteArray()
    }

    private fun parse(bytes: ByteArray) = ReplayFiles.readTimelineMetadata(ByteArrayInputStream(bytes))

    private fun replayBytes(
        stoppedFrame: Int,
        commandCount: Int,
        waitFrame: Int = stoppedFrame,
    ): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { replay ->
            replay.writeUTF("rustedWarfareReplay")
            replay.writeInt(1) // Engine version code.
            replay.writeInt(96) // Block-based replay save version.
            replay.writeUTF("test platform")
            replay.writeBoolean(false)
            writeBlock(replay, "gamesave", ByteArray(2 * 1024 * 1024))
            val waitBytes = ByteArrayOutputStream()
            DataOutputStream(waitBytes).use { it.writeInt(waitFrame) }
            writeBlock(replay, "wait", waitBytes.toByteArray())
            writeBlock(replay, "end", byteArrayOf())

            val metadataBytes = ByteArrayOutputStream()
            DataOutputStream(metadataBytes).use { metadata ->
                metadata.writeByte(0)
                metadata.writeInt(stoppedFrame)
                metadata.writeInt(12_340)
                metadata.writeInt(commandCount)
                metadata.writeInt(0)
                metadata.writeUTF(
                    "{frames:$stoppedFrame,time:12340,commandCount:$commandCount,resyncCount:0}"
                )
            }
            writeBlock(replay, "endReplayMetaData", metadataBytes.toByteArray())
        }
        return bytes.toByteArray()
    }

    private fun writeBlock(output: DataOutputStream, name: String, payload: ByteArray) {
        output.writeUTF(name)
        output.writeInt(payload.size)
        output.write(payload)
    }
}
