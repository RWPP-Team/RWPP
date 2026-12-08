/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.ui.color

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance

private val _teamColors = listOf(
    Color.Green,
    Color.Red,
    Color.Blue,
    Color.Yellow,
    Color.Cyan,
    Color(249, 246, 238),
    Color.Black,
    Color(255, 0, 255),
    Color(237, 112, 20),
    Color(51, 0, 102)
)

@Suppress("MemberVisibilityCanBePrivate")
val teamColors
    get() = _teamColors

fun getTeamColor(team: Int): Color = teamColors.getOrNull(team) ?: Color.Gray

fun playerNameColor(configuredArgb: Int?, surface: Color, foreground: Color): Color {
    val native = configuredArgb?.let { Color(it) } ?: return Color.White
    val background = surface.luminance() + 0.05f
    for (step in 0..5) {
        val candidate = lerp(native, foreground, step * 0.2f)
        val luminance = candidate.luminance() + 0.05f
        if (maxOf(luminance, background) >= 4.5f * minOf(luminance, background)) return candidate
    }
    return foreground
}
