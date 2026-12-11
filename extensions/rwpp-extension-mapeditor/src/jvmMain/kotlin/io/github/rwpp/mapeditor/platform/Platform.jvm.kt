/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.mapeditor.platform

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo

actual fun imageBitmapFromArgb(width: Int, height: Int, pixels: IntArray): ImageBitmap {
    val bytes = ByteArray(width * height * 4)
    for (index in 0 until width * height) {
        val argb = pixels[index]
        val offset = index * 4
        bytes[offset] = argb.toByte()
        bytes[offset + 1] = (argb ushr 8).toByte()
        bytes[offset + 2] = (argb ushr 16).toByte()
        bytes[offset + 3] = (argb ushr 24).toByte()
    }
    val info = ImageInfo(width, height, ColorType.BGRA_8888, ColorAlphaType.UNPREMUL)
    return Image.makeRaster(info, bytes, width * 4).toComposeImageBitmap()
}

private fun showTopMostFileDialog(
    title: String,
    mode: Int,
    configure: (FileDialog) -> Unit = {},
): Pair<String, String>? {
    val owner = Frame().apply {
        isUndecorated = true
        isAlwaysOnTop = true
        setSize(1, 1)
        setLocationRelativeTo(null)
        runCatching { opacity = 0f }
        isVisible = true
        toFront()
    }
    val dialog = FileDialog(owner, title, mode).apply {
        isAlwaysOnTop = true
        configure(this)
    }
    return try {
        dialog.isVisible = true
        val chosenDirectory = dialog.directory ?: return null
        val chosen = dialog.file ?: return null
        chosenDirectory to chosen
    } finally {
        dialog.dispose()
        owner.dispose()
    }
}

actual suspend fun chooseFileToOpen(title: String, directory: File?, extensions: List<String>): File? =
    withContext(Dispatchers.IO) {
        val (chosenDirectory, chosen) = showTopMostFileDialog(title, FileDialog.LOAD) { dialog ->
            directory?.takeIf(File::isDirectory)?.let { dialog.directory = it.absolutePath }
            if (extensions.isNotEmpty()) {
                dialog.setFilenameFilter { _, name -> extensions.any { name.endsWith(".$it", ignoreCase = true) } }
                if (System.getProperty("os.name").startsWith("Windows")) dialog.file = extensions.joinToString(";") { "*.$it" }
            }
        } ?: return@withContext null
        File(chosenDirectory, chosen).takeIf(File::isFile)
    }

actual suspend fun chooseFileToSave(title: String, directory: File?, suggestedName: String): File? =
    withContext(Dispatchers.IO) {
        val (chosenDirectory, chosen) = showTopMostFileDialog(title, FileDialog.SAVE) { dialog ->
            directory?.takeIf(File::isDirectory)?.let { dialog.directory = it.absolutePath }
            dialog.file = suggestedName
        } ?: return@withContext null
        File(chosenDirectory, chosen)
    }

actual suspend fun exportViaPlatformDocument(suggestedName: String, bytes: ByteArray): Result<Boolean> =
    Result.success(false)

actual fun releaseImportedFile(file: File) = Unit

actual fun gameRootDirectory(): File = File(System.getProperty("user.dir")).absoluteFile

actual fun isAndroidPlatform(): Boolean = false
