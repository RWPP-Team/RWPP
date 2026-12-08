/*
 * Copyright 2023-2026 RWPP contributors
 * Use of this source code is governed by the RWPP-Team Shield license.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphics

import android.graphics.Paint
import com.corrodinggames.rts.gameFramework.render.GraphicsEngine

expect fun drawScaledMapText(
    graphics: GraphicsEngine, text: String, x: Float, y: Float, paint: Paint, scale: Float, renderScale: Float,
)
