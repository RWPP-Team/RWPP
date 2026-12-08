/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

package io.github.rwpp.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.geometry.Rect
import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwpp.api.extension.TerritoryHighlights

private val TERRITORY_WARNING = Color(0xffffd400)

/**
 * Paints extension-declared no-build areas in yellow while the player is placing a building.
 * It reads the native camera once per game frame; the canvas itself takes no input.
 */
@Composable
internal fun GameScreen.TerritoryHighlightOverlay(visible: Boolean) {
    if (!visible) return
    val rectangles by TerritoryHighlights.highlights.collectAsState()
    var placement by remember { mutableStateOf(false) }
    var cameraX by remember { mutableStateOf(0f) }
    var cameraY by remember { mutableStateOf(0f) }
    var zoom by remember { mutableStateOf(1f) }
    OnGameUpdate {
        val engine = GameEngine.getInstance() ?: return@OnGameUpdate
        placement = engine.interfaceEngine?.placingBuilding == true
        cameraX = engine.cameraRenderX
        cameraY = engine.cameraRenderY
        zoom = engine.zoomScale.takeIf { it > 0f && it.isFinite() } ?: 1f
    }
    if (!placement || rectangles.isEmpty() || !zoom.isFinite() || zoom <= 0f) return
    Canvas(Modifier.fillMaxSize()) {
        val shape = Path()
        for (rect in rectangles) {
            val left = (rect.left - cameraX) * zoom
            val top = (rect.top - cameraY) * zoom
            val right = (rect.right - cameraX) * zoom
            val bottom = (rect.bottom - cameraY) * zoom
            if (right < 0f || bottom < 0f || left > size.width || top > size.height) continue
            shape.addRect(Rect(left, top, right, bottom))
        }
        drawPath(shape, TERRITORY_WARNING.copy(alpha = 0.28f))
    }
}
