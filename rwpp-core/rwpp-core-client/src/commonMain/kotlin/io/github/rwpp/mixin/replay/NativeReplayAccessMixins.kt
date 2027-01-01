/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.mixin.replay

import io.github.rwpp.game.nativeaccess.NativeReplayWriterAccess
import io.github.rwpp.game.nativeaccess.NativeReplayFileLoaderAccess
import kim.der.relaycn.asm.api.annotation.*
import kim.der.relaycn.asm.api.annotation.AddInterface
import kim.der.relaycn.asm.api.annotation.Invoker
import java.util.concurrent.ConcurrentLinkedQueue
import java.io.File

@AsmMixin("com/corrodinggames/rts/game/RWGameEngine")
@AddInterface("io/github/rwpp/game/nativeaccess/NativeReplaySeekAccess")
abstract class NativeReplaySeekAccessMixin {
    @Accessor("pendingGameStepTime")
    abstract fun rwppPendingGameStepTime(value: Float)
}

@AsmMixin("com/corrodinggames/rts/gameFramework/ReplayEngine")
@AddInterface("io/github/rwpp/game/nativeaccess/NativeReplayFileNameAccess")
abstract class NativeReplayFileNameAccessMixin {
    @Accessor("replayFileName")
    abstract fun rwppReplayFileName(): String?
}

@AsmMixin("com/corrodinggames/rts/gameFramework/ReplayEngine")
@AddInterface("io/github/rwpp/game/nativeaccess/NativeReplayFileLoaderAccess")
abstract class NativeReplayFileLoaderAccessMixin {
    @Invoker("loadReplayFile")
    abstract fun rwppLoadReplayFile(name: String, file: File): Boolean
}

@AsmMixin("com/corrodinggames/rts/gameFramework/ReplayEngineBackgroundFileWriteRunnable")
@AddInterface("io/github/rwpp/game/nativeaccess/NativeReplayWriterAccess")
abstract class NativeReplayWriterAccessMixin {
    @Accessor("pendingCommands")
    abstract fun rwppPendingCommands(): ConcurrentLinkedQueue<*>?

    @Accessor("running")
    abstract fun rwppWriterRunning(): Boolean

    @Accessor("stopped")
    abstract fun rwppWriterStopped(): Boolean
}

/**
 * Native stopRecording() immediately flips `running = false`, causing the writer loop to exit
 * without draining queued commands. Wait briefly for the background writer to finish pending
 * blocks before finalizing the footer so recordings do not drop trailing frames/commands.
 */
@AsmMixin("com/corrodinggames/rts/gameFramework/ReplayEngineBackgroundFileWriteRunnable")
object NativeReplayWriterDrainMixin {
    @AsmInject(method = "stopRecording()V", target = InjectionPoint.HEAD, require = 1)
    fun drainBeforeStop(self: Any) {
        val access = self as? NativeReplayWriterAccess ?: return
        val pending = access.rwppPendingCommands() ?: return
        if (!access.rwppWriterRunning() || access.rwppWriterStopped() || pending.isEmpty()) return
        val deadline = System.nanoTime() + 500_000_000L
        var lastSize = pending.size
        var stalledSince = System.nanoTime()
        while (access.rwppWriterRunning() && !access.rwppWriterStopped()) {
            val size = pending.size
            if (size == 0) break
            val now = System.nanoTime()
            if (now >= deadline) break
            if (size < lastSize) {
                lastSize = size
                stalledSince = now
            } else if (now - stalledSince >= 100_000_000L) {
                break
            }
            try {
                Thread.sleep(5L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            }
        }
    }
}
