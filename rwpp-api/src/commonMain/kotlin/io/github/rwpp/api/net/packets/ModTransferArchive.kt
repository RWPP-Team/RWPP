/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

package io.github.rwpp.api.net.packets

import io.github.rwpp.api.util.boundedZipBytes
import io.github.rwpp.api.util.zipFolderToByte
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/** AOI sends the terrain separately, so the mod archive must not include complete maps or saves. */
internal fun modArchiveForTransfer(file: File, separateTerrain: Boolean): ByteArray {
    val limit = ModPacket.MAX_MOD_BYTES
    if (file.isDirectory) {
        return if (separateTerrain) file.zipFolderToByte(limit, ::isTransferableAsset) else file.zipFolderToByte(limit)
    }
    require(file.length() <= limit) { "Mod is too large" }
    if (!separateTerrain) return file.readBytes()

    return ZipFile(file).use { source ->
        if (source.entries().asSequence().all { isTransferableAsset(it.name) }) return@use file.readBytes()
        boundedZipBytes(limit) { zip ->
            for (entry in source.entries().asSequence()) {
                if (!isTransferableAsset(entry.name)) continue
                zip.putNextEntry(ZipEntry(entry.name))
                source.getInputStream(entry).use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }
}

private fun isTransferableAsset(name: String): Boolean =
    !name.endsWith(".tmx", ignoreCase = true) && !name.endsWith(".rwsave", ignoreCase = true)
