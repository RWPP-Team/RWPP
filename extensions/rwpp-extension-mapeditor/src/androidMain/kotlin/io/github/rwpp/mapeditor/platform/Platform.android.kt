/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.mapeditor.platform

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.ui.graphics.asAndroidBitmap
import io.github.rwpp.mapeditor.game.previewMarkers
import io.github.rwpp.mapeditor.tmx.TmxMap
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

actual fun decodeImageLayerBitmap(
    bytes: ByteArray, maxDimension: Int, transHex: String?, fullSizePixelLimit: Long?,
): DecodedImageLayer? {
    if (bytes.isEmpty()) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    val srcW = bounds.outWidth
    val srcH = bounds.outHeight
    if (srcW <= 0 || srcH <= 0) return null
    if (fullSizePixelLimit != null && (max(srcW, srcH) > maxDimension || srcW.toLong() * srcH > fullSizePixelLimit)) return null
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
    val opener = checkNotNull(ExtensionFileBridge.openDocumentResult) {
        io.github.rwpp.api.i18n.readI18n("rwpp.files.pickerUnavailable")
    }
    val types = when {
        extensions == listOf("png") -> arrayOf("image/png")
        "png" in extensions && "tsx" !in extensions -> arrayOf("image/*")
        else -> arrayOf("*/*")
    }
    return kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
        opener(types) { result ->
            result.fold(
                onSuccess = { file ->
                    continuation.resume(file) { _, unused, _ -> unused?.let(::releaseImportedFile) }
                },
                onFailure = { continuation.resumeWith(Result.failure(it)) },
            )
        }
    }
}

actual suspend fun chooseFileToSave(title: String, directory: File?, suggestedName: String): File? = null

actual suspend fun exportViaPlatformDocument(suggestedName: String, bytes: ByteArray): Result<Boolean> {
    val mime = if (suggestedName.endsWith(".png", true)) "image/png" else "application/octet-stream"
    return saveDocument(suggestedName, mime) { it.write(bytes) }
}

private suspend fun saveDocument(
    name: String, mime: String, write: (java.io.OutputStream) -> Unit,
): Result<Boolean> {
    val save = ExtensionFileBridge.saveDocument
        ?: return Result.failure(IllegalStateException("Document export is unavailable"))
    val done = CompletableDeferred<Result<Boolean>>()
    save(name, mime, write) { done.complete(it) }
    return done.await()
}

internal actual suspend fun exportMapPreview(
    name: String, target: File?, render: (maxEdge: Int) -> ImageBitmap,
): Boolean {
    // Leave space for the editor's tilesets, decoder buffers and the system picker.
    val vm = Runtime.getRuntime()
    val remaining = vm.maxMemory() - (vm.totalMemory() - vm.freeMemory())
    val edge = when {
        remaining < 24L * 1024 * 1024 -> 768
        remaining < 64L * 1024 * 1024 -> 1280
        else -> 2048
    }
    val bitmap = try {
        render(edge).asAndroidBitmap()
    } catch (_: OutOfMemoryError) {
        render(edge / 2).asAndroidBitmap()
    }
    try {
        return saveDocument(name, "image/png") { output ->
            try {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) { "Preview PNG encoding failed" }
            } finally {
                // Release before the user spends time in the document picker.
                bitmap.recycle()
            }
        }.getOrThrow()
    } finally {
        // A full cache or unavailable host can fail before the writer is invoked.
        if (!bitmap.isRecycled) bitmap.recycle()
    }
}

internal actual fun releasePreviewBitmap(bitmap: ImageBitmap) = bitmap.asAndroidBitmap().recycle()

internal actual fun drawPreviewMarkers(map: TmxMap, bitmap: ImageBitmap) {
    val canvas = Canvas(bitmap.asAndroidBitmap())
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }
    map.previewMarkers(bitmap.width, bitmap.height) { label, x, y, radius, color ->
        paint.style = Paint.Style.FILL
        paint.color = if (label == "$") 0xed142614.toInt() else 0xbb000000.toInt()
        canvas.drawCircle(x, y, radius, paint)
        paint.color = color
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = max(1f, radius * .08f)
        canvas.drawCircle(x, y, radius, paint)
        paint.style = Paint.Style.FILL
        paint.textSize = (radius * 1.32f).toInt().coerceAtLeast(1).toFloat()
        canvas.drawText(label, x, y - (paint.descent() + paint.ascent()) / 2, paint)
    }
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
