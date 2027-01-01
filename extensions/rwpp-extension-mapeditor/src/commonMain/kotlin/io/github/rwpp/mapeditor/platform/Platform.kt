/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.mapeditor.platform

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextStyle
import java.io.File

/** Decoded bitmap plus original image pixel dimensions (preserved when downsampled for huge layers). */
class DecodedImageLayer(
    val bitmap: ImageBitmap,
    val sourceWidth: Int,
    val sourceHeight: Int,
)

/** Builds an immutable bitmap from non-premultiplied ARGB pixels. */
expect fun imageBitmapFromArgb(width: Int, height: Int, pixels: IntArray): ImageBitmap

/** Image layers can be downsampled. Tilesets need exact source rectangles, so reject oversized
 * sources before allocating their pixels when [fullSizePixelLimit] is supplied. */
expect fun decodeImageLayerBitmap(
    bytes: ByteArray, maxDimension: Int = 2048, transHex: String? = null, fullSizePixelLimit: Long? = null,
): DecodedImageLayer?

/** Shows the platform file chooser (AWT on desktop, SAF OpenDocument on Android); returns null if cancelled. */
expect suspend fun chooseFileToOpen(title: String, directory: File?, extensions: List<String>): File?

/** Shows the platform save dialog on desktop; returns null on platforms that export through SAF streams. */
expect suspend fun chooseFileToSave(title: String, directory: File?, suggestedName: String): File?

/** Exports [bytes] directly through Android SAF CreateDocument, returning true if handled natively. */
expect suspend fun exportViaPlatformDocument(suggestedName: String, bytes: ByteArray): Result<Boolean>

/** Releases any temporary staged import file copied from Android ContentResolver. */
expect fun releaseImportedFile(file: File)

/** Game install / data root directory. */
expect fun gameRootDirectory(): File

/** True when running on Android / touch-primary host. */
expect fun isAndroidPlatform(): Boolean

/** Removes platform-specific extra font padding on compact single-line controls (Android). */
expect fun platformCompactTextStyle(base: TextStyle): TextStyle

/** Only for bitmaps owned by a single synchronous preview render, never editor caches. */
internal expect fun releasePreviewBitmap(bitmap: ImageBitmap)
internal expect fun drawPreviewMarkers(map: io.github.rwpp.mapeditor.tmx.TmxMap, bitmap: ImageBitmap)

internal expect suspend fun exportMapPreview(
    name: String, target: File?, render: (maxEdge: Int) -> ImageBitmap,
): Boolean
