/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.game.map

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream

actual fun decodeMapPreviewImage(bytes: ByteArray, maxSide: Int): MapPreviewRaster {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    require(
        bounds.outWidth in 1..maxSide && bounds.outHeight in 1..maxSide &&
                bounds.outWidth.toLong() * bounds.outHeight <= 8_000_000L
    ) { "Tileset image dimensions exceed the preview limit" }
    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        ?: error("Tileset image could not be decoded")
    return try {
        val argb = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(argb, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        MapPreviewRaster(bitmap.width, bitmap.height, argb)
    } finally {
        bitmap.recycle()
    }
}

actual fun encodeMapPreviewPng(image: MapPreviewRaster): ByteArray {
    val bitmap = Bitmap.createBitmap(image.pixels, image.width, image.height, Bitmap.Config.ARGB_8888)
    return try {
        ByteArrayOutputStream().use { output ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) { "Preview PNG encoding failed" }
            output.toByteArray()
        }
    } finally {
        bitmap.recycle()
    }
}
