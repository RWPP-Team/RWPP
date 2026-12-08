/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.api.aoi.client.network

import io.github.rwpp.api.aoi.core.PlayerCredential
import io.github.rwpp.api.aoi.host.ServerEndpoint
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest

/** Automatically managed private reconnect tokens, never user-editable connection properties. */
class ResumeCredentialStore(private val directory: Path) {
    private fun file(endpoint: ServerEndpoint): Path {
        val digest = MessageDigest.getInstance("SHA-256").digest(endpoint.toString().lowercase().toByteArray())
        return directory.resolve(digest.joinToString("") { "%02x".format(it) } + ".bin")
    }

    fun read(endpoint: ServerEndpoint): PlayerCredential? = runCatching {
        val path = file(endpoint)
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) !in 44..1024) return null
        DataInputStream(Files.newInputStream(path)).use {
            require(it.readInt() == 0x56435231)
            require(it.readUTF() == endpoint.toString().lowercase())
            val id = it.readInt()
            val team = it.readInt()
            require(id in 0..99 && team in 0..99)
            PlayerCredential(id, team, ByteArray(32).also(it::readFully)).also { _ -> require(it.read() == -1) }
        }
    }.getOrNull()

    fun write(endpoint: ServerEndpoint, credential: PlayerCredential) {
        Files.createDirectories(directory)
        val temporary = Files.createTempFile(directory, "resume-", ".tmp")
        try {
            // Whether a store answers for POSIX permissions is the platform's own choice, and a
            // credential that cannot be locked down is still worth more than one that is not saved.
            runCatching {
                if (Files.getFileStore(temporary).supportsFileAttributeView("posix")) {
                    Files.setPosixFilePermissions(temporary, PosixFilePermissions.fromString("rw-------"))
                }
            }
            DataOutputStream(Files.newOutputStream(temporary)).use {
                it.writeInt(0x56435231)
                it.writeUTF(endpoint.toString().lowercase())
                it.writeInt(credential.playerId)
                it.writeInt(credential.team)
                it.write(credential.key)
            }
            try {
                Files.move(
                    temporary,
                    file(endpoint),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temporary, file(endpoint), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(temporary)
        }
    }
}
