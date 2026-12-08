/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.game.map

import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

actual fun decodeMapPreviewImage(bytes: ByteArray, maxSide: Int): MapPreviewRaster {
    val input = ImageIO.createImageInputStream(ByteArrayInputStream(bytes))
        ?: error("Tileset image could not be opened")
    input.use {
        val reader = ImageIO.getImageReaders(input).asSequence().firstOrNull()
            ?: error("Unsupported tileset image format")
        reader.input = input
        try {
            val width = reader.getWidth(0)
            val height = reader.getHeight(0)
            require(width in 1..maxSide && height in 1..maxSide && width.toLong() * height <= 8_000_000L) {
                "Tileset image dimensions exceed the preview limit"
            }
            val image = reader.read(0)
            val pixels = image.getRGB(0, 0, width, height, null, 0, width)
            return MapPreviewRaster(width, height, pixels)
        } finally {
            reader.dispose()
        }
    }
}

actual fun encodeMapPreviewPng(image: MapPreviewRaster): ByteArray {
    val buffered = BufferedImage(image.width, image.height, BufferedImage.TYPE_INT_ARGB)
    buffered.setRGB(0, 0, image.width, image.height, image.pixels, 0, image.width)
    return ByteArrayOutputStream().use { output ->
        check(ImageIO.write(buffered, "png", output)) { "Preview PNG encoding failed" }
        output.toByteArray()
    }
}
