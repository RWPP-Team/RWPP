/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.mixin.graphics

import android.graphics.Paint
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.render.GraphicsEngine
import io.github.rwpp.game.camera.connectedMapPeriods
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.Redirect

@AsmMixin("com/corrodinggames/rts/game/units/Unit")
object ConnectedMapWaypointMixin {
    @Redirect(method = "drawWaypointLines()V",
        target = "com.corrodinggames.rts.gameFramework.render.GraphicsEngine.drawLine(FFFFLandroid/graphics/Paint;)V",
        require = 2,
    )
    fun line(graphics: GraphicsEngine, x: Float, y: Float, toX: Float, toY: Float, paint: Paint) {
        val engine = GameEngine.getInstance()
        if (engine == null) {
            graphics.drawLine(x, y, toX, toY, paint)
            return
        }
        val periods = connectedMapPeriods(engine)
        if (!periods.active) {
            graphics.drawLine(x, y, toX, toY, paint)
            return
        }
        periods.forEachSegment(Offset(x, y), Offset(toX, toY), Rect(0f, 0f, engine.viewWidth, engine.viewHeight)) { from, to ->
            graphics.drawLine(from.x, from.y, to.x, to.y, paint)
        }
    }
}
