/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

package io.github.rwpp.api.aoi.api.runtime

import io.github.rwpp.api.aoi.api.i18n.AoiText
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/** A runtime root belongs to one side, including its extensions and extension data. */
class RuntimeDirectory private constructor(private val channel: FileChannel, private val lock: FileLock) :
    AutoCloseable {
    override fun close() {
        channel.use {
            lock.release()
        }
    }

    companion object {
        fun claim(directory: Path, side: String): RuntimeDirectory {
            require(side == "server" || side == "client")
            Files.createDirectories(directory)
            val root = directory.toRealPath()
            val channel = FileChannel.open(
                root.resolve(".aoi-veil-runtime"),
                StandardOpenOption.CREATE,
                StandardOpenOption.READ,
                StandardOpenOption.WRITE,
            )
            try {
                val lock = checkNotNull(channel.tryLock()) { AoiText.text("veil.runtimedirectory.eb51aac5", root) }
                val buffer = ByteBuffer.allocate(64)
                channel.read(buffer)
                buffer.flip()
                val existing = Charsets.UTF_8.decode(buffer).toString().trim()
                check(existing.isEmpty() || existing == side) {
                    AoiText.text("veil.runtimedirectory.d1093b0c", existing, root)
                }
                if (existing.isEmpty()) {
                    channel.position(0)
                    channel.write(ByteBuffer.wrap(side.toByteArray(Charsets.UTF_8)))
                    channel.force(true)
                }
                return RuntimeDirectory(channel, lock)
            } catch (failure: Throwable) {
                channel.close()
                throw failure
            }
        }
    }
}
