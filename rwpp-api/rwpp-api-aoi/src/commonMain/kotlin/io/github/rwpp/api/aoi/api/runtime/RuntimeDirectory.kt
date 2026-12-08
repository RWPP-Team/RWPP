/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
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
