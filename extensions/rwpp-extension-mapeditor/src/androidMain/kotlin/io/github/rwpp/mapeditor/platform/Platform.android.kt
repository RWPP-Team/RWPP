/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.mapeditor.platform

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwpp.api.ui.core.ExtensionFileBridge
import java.io.File
import kotlinx.coroutines.CompletableDeferred

actual fun imageBitmapFromArgb(width: Int, height: Int, pixels: IntArray): ImageBitmap =
    Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888).asImageBitmap()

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
