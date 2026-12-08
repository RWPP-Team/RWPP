/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

@file:JvmName("colorKt")
@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.api.ui.core

fun parseColorToArgb(color: String): Int {
    val hash = color.hashCode()
    val alpha = 0xFF shl 24
    val red = (hash shr 16) and 0xFF
    val green = (hash shr 8) and 0xFF
    val blue = hash and 0xFF
    return alpha or (red shl 16) or (green shl 8) or blue
}

fun argb(alpha: Int, red: Int, green: Int, blue: Int): Int = (alpha shl 24) or (red shl 16) or (green shl 8) or blue

fun rgbaToArgb(rgba: Int): Int {
    val r = (rgba shr 24) and 0xFF
    val g = (rgba shr 16) and 0xFF
    val b = (rgba shr 8) and 0xFF
    val a = rgba and 0xFF
    return (a shl 24) or (r shl 16) or (g shl 8) or b
}