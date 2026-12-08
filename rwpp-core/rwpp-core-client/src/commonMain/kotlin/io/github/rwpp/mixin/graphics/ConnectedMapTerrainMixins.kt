/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.mixin.graphics

import android.graphics.Rect
import com.corrodinggames.rts.game.ScorchMark
import com.corrodinggames.rts.game.map.MapLayerBuffer
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.render.GraphicsEngine
import io.github.rwpp.game.camera.ConnectedMapDraw
import io.github.rwpp.game.camera.ConnectedMapTerrain
import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.CallbackInfo
import kim.der.relaycn.asm.api.annotation.InjectionPoint
import kim.der.relaycn.asm.api.annotation.Redirect

@AsmMixin("com/corrodinggames/rts/game/RWGameEngine")
object ConnectedMapTerrainLoadMixin {
    @AsmInject(
        method = "loadMap(ZZLcom/corrodinggames/rts/gameFramework/GameEngineMapType;)V",
        target = InjectionPoint.TAIL,
        require = 1,
    )
    fun prepare(callback: CallbackInfo, receiver: Any) =
        ConnectedMapTerrain.prepareForLoadedMap(receiver as GameEngine)
}

@AsmMixin("com/corrodinggames/rts/game/map/Map")
object ConnectedMapTerrainDrawMixin {
    @Redirect(
        method = "updateAndDrawLayerBuffers(F)V",
        target = "com.corrodinggames.rts.game.map.MapLayerBuffer.updateAndDraw(F)V",
        require = 1,
    )
    fun drawTerrain(buffer: MapLayerBuffer, delta: Float) =
        ConnectedMapTerrain.draw(ConnectedMapDraw.terrainCopy(), buffer, ConnectedMapDraw.terrainDelta(delta))
}

@AsmMixin("com/corrodinggames/rts/game/map/MapLayerBuffer")
object ConnectedMapTerrainBufferMixin {
    @Redirect(
        method = "updateAndDraw(F)V",
        target = "com.corrodinggames.rts.gameFramework.render.GraphicsEngine.clipRect(Landroid/graphics/Rect;)V",
        require = 1,
    )
    fun clipTerrain(graphics: GraphicsEngine, rect: Rect) = ConnectedMapDraw.clip(graphics, rect)

    @AsmInject(method = "markTileDirty(IIZ)V", target = InjectionPoint.RETURN, require = 1)
    fun dirtyTile(callback: CallbackInfo, receiver: Any, x: Int, y: Int, fade: Boolean) =
        ConnectedMapTerrain.markTileDirty(receiver, x, y, fade)

    @AsmInject(method = "invalidateAll()V", target = InjectionPoint.RETURN, require = 1)
    fun invalidate(callback: CallbackInfo, receiver: Any) = ConnectedMapTerrain.invalidate(receiver)

    @AsmInject(
        method = "redrawScorchMark(Lcom/corrodinggames/rts/game/ScorchMark;)V",
        target = InjectionPoint.RETURN,
        require = 1,
    )
    fun scorch(callback: CallbackInfo, receiver: Any, mark: ScorchMark) =
        ConnectedMapTerrain.redrawScorchMark(receiver, mark)
}
