/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

package io.github.rwpp.ui.color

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

internal fun playerNameColor(configuredArgb: Int?, surface: Color, foreground: Color): Color {
    val native = configuredArgb?.let { Color(it) } ?: return Color.White
    val background = surface.luminance() + 0.05f
    for (step in 0..5) {
        val candidate = lerp(native, foreground, step * 0.2f)
        val luminance = candidate.luminance() + 0.05f
        if (maxOf(luminance, background) >= 4.5f * minOf(luminance, background)) return candidate
    }
    return foreground
}
