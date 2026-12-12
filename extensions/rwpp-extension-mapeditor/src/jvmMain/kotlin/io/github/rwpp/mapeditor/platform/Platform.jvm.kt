/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.mapeditor.platform

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.text.TextStyle
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas as SkiaCanvas
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Rect as SkiaRect
import org.jetbrains.skia.SamplingMode
import kotlin.math.max
import kotlin.math.roundToInt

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

actual fun decodeImageLayerBitmap(bytes: ByteArray, maxDimension: Int, transHex: String?): DecodedImageLayer? {
    if (bytes.isEmpty()) return null
    val source = runCatching { Image.makeFromEncoded(bytes) }.getOrNull() ?: return null
    val srcW = source.width
    val srcH = source.height
    if (srcW <= 0 || srcH <= 0) return null
    val key = transHex?.trim()?.removePrefix("#")?.takeIf { it.length == 6 }?.toIntOrNull(16)
    val scale = if (max(srcW, srcH) > maxDimension) maxDimension.toFloat() / max(srcW, srcH).toFloat() else 1f
    if (scale >= 1f && key == null) {
        return DecodedImageLayer(source.toComposeImageBitmap(), srcW, srcH)
    }
    val dstW = max(1, (srcW * scale).roundToInt())
    val dstH = max(1, (srcH * scale).roundToInt())
    val bmp = Bitmap()
    bmp.allocPixels(ImageInfo(dstW, dstH, ColorType.BGRA_8888, ColorAlphaType.UNPREMUL))
    val canvas = SkiaCanvas(bmp)
    canvas.drawImageRect(
        source,
        SkiaRect.makeWH(srcW.toFloat(), srcH.toFloat()),
        SkiaRect.makeWH(dstW.toFloat(), dstH.toFloat()),
        SamplingMode.LINEAR,
        null,
        true,
    )
    if (key != null) {
        val raw = bmp.readPixels(ImageInfo(dstW, dstH, ColorType.BGRA_8888, ColorAlphaType.UNPREMUL), dstW * 4, 0, 0)
        if (raw != null) {
            val kr = (key ushr 16) and 0xFF
            val kg = (key ushr 8) and 0xFF
            val kb = key and 0xFF
            var i = 0
            while (i + 3 < raw.size) {
                val b = raw[i].toInt() and 0xFF
                val g = raw[i + 1].toInt() and 0xFF
                val r = raw[i + 2].toInt() and 0xFF
                if (r == kr && g == kg && b == kb) {
                    raw[i] = 0; raw[i + 1] = 0; raw[i + 2] = 0; raw[i + 3] = 0
                }
                i += 4
            }
            val keyed = Image.makeRaster(ImageInfo(dstW, dstH, ColorType.BGRA_8888, ColorAlphaType.UNPREMUL), raw, dstW * 4)
            return DecodedImageLayer(keyed.toComposeImageBitmap(), srcW, srcH)
        }
    }
    return DecodedImageLayer(Image.makeFromBitmap(bmp).toComposeImageBitmap(), srcW, srcH)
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

actual fun platformCompactTextStyle(base: TextStyle): TextStyle = base
