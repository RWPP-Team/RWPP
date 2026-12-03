package io.github.rwpp.mixin.graphics

import com.corrodinggames.rts.game.ScorchMark
import com.corrodinggames.rts.game.map.MapLayerBuffer
import com.corrodinggames.rts.gameFramework.GameEngine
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
