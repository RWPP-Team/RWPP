/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.game.nativeaccess

import java.util.concurrent.ConcurrentLinkedQueue
import java.io.File

/** Setter for the frame accumulator that bounds the native replay update loop. */
internal interface NativeReplaySeekAccess {
    fun rwppPendingGameStepTime(value: Float)
}

internal interface NativeReplayFileNameAccess {
    fun rwppReplayFileName(): String?
}

internal interface NativeReplayFileLoaderAccess {
    fun rwppLoadReplayFile(name: String, file: File): Boolean
}

internal interface NativeReplayWriterAccess {
    fun rwppPendingCommands(): ConcurrentLinkedQueue<*>?
    fun rwppWriterRunning(): Boolean
    fun rwppWriterStopped(): Boolean
}
