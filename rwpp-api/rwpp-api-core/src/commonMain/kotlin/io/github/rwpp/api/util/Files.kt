/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.util

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Path
import java.nio.file.Paths
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

fun File.calculateSize(): Long {
    var size = 0L
    if (this.isFile) {
        return this.length()
    } else {
        this.listFiles()?.forEach {
            size += if (it.isFile) it.length() else it.calculateSize()
        }
    }

    return size
}

@JvmOverloads
fun File.zipFolderToByte(maxBytes: Int = Int.MAX_VALUE): ByteArray = zipFolderToByte(maxBytes) { true }

fun File.zipFolderToByte(maxBytes: Int, include: (String) -> Boolean): ByteArray =
    boundedZipBytes(maxBytes) { zip -> zipRecursive(this, Paths.get(absolutePath), zip, include) }

fun boundedZipBytes(maxBytes: Int, writeEntries: (ZipOutputStream) -> Unit): ByteArray {
    require(maxBytes > 0)
    val byteOut = object : ByteArrayOutputStream(minOf(1024 * 1024, maxBytes)) {
        override fun write(value: Int) {
            check(count < maxBytes) { "Mod archive exceeds $maxBytes bytes" }
            super.write(value)
        }

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            check(length <= maxBytes - count) { "Mod archive exceeds $maxBytes bytes" }
            super.write(bytes, offset, length)
        }
    }
    ZipOutputStream(byteOut).use(writeEntries)
    return byteOut.toByteArray()
}

private fun zipRecursive(sourceFile: File, base: Path, zip: ZipOutputStream, include: (String) -> Boolean) {
    if (sourceFile.isDirectory) {
        val fileList = sourceFile.listFiles() ?: return
        for (file in fileList) {
            zipRecursive(file, base, zip, include)
        }
    } else {
        val entryName = base.relativize(Paths.get(sourceFile.absolutePath)).toString().replace('\\', '/')
        if (!include(entryName)) return
        zip.putNextEntry(ZipEntry(entryName))
        sourceFile.inputStream().use { it.copyTo(zip) }
        zip.closeEntry()
    }
}
