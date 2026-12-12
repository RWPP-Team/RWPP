/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.mapeditor.platform

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwpp.api.ui.core.ExtensionFileBridge
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlin.math.max

actual fun imageBitmapFromArgb(width: Int, height: Int, pixels: IntArray): ImageBitmap =
    Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888).asImageBitmap()

actual fun decodeImageLayerBitmap(bytes: ByteArray, maxDimension: Int, transHex: String?): DecodedImageLayer? {
    if (bytes.isEmpty()) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    val srcW = bounds.outWidth
    val srcH = bounds.outHeight
    if (srcW <= 0 || srcH <= 0) return null
    var sampleSize = 1
    while (max(srcW / sampleSize, srcH / sampleSize) > maxDimension) sampleSize *= 2
    val opts = BitmapFactory.Options().apply {
        inSampleSize = sampleSize
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
    val key = transHex?.trim()?.removePrefix("#")?.takeIf { it.length == 6 }?.toIntOrNull(16)
    val finalBmp = if (key != null) {
        val w = decoded.width
        val h = decoded.height
        val pixels = IntArray(w * h)
        decoded.getPixels(pixels, 0, w, 0, 0, w, h)
        for (i in pixels.indices) if (pixels[i] and 0xFFFFFF == key) pixels[i] = 0
        Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
    } else {
        decoded
    }
    return DecodedImageLayer(finalBmp.asImageBitmap(), srcW, srcH)
}

actual suspend fun chooseFileToOpen(title: String, directory: File?, extensions: List<String>): File? {
    val opener = ExtensionFileBridge.openDocument ?: return null
    val deferred = CompletableDeferred<File?>()
    opener { file -> deferred.complete(file) }
    return deferred.await()
}

actual suspend fun chooseFileToSave(title: String, directory: File?, suggestedName: String): File? = null

actual suspend fun exportViaPlatformDocument(suggestedName: String, bytes: ByteArray): Result<Boolean> {
    val exporter = ExtensionFileBridge.exportDocument ?: return Result.success(false)
    val deferred = CompletableDeferred<Result<Boolean>>()
    exporter(suggestedName, bytes) { result ->
        deferred.complete(result.map { true })
    }
    return deferred.await()
}

actual fun releaseImportedFile(file: File) {
    ExtensionFileBridge.releaseImportedDocument?.invoke(file)
}

actual fun gameRootDirectory(): File {
    val context = runCatching { GameEngine.getInstance()?.context }.getOrNull()
    return context?.filesDir ?: File(".")
}

actual fun isAndroidPlatform(): Boolean = true

@Suppress("DEPRECATION")
actual fun platformCompactTextStyle(base: TextStyle): TextStyle =
    base.copy(platformStyle = PlatformTextStyle(includeFontPadding = false))
