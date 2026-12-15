/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.graphicsext.mixin

import com.corrodinggames.rts.gameFramework.render.BitmapOrTexture
import io.github.rwpp.graphicsext.textures.WorldHdTextures
import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.CallbackInfo
import kim.der.relaycn.asm.api.annotation.InjectionPoint
import kim.der.relaycn.asm.api.annotation.Operation
import kim.der.relaycn.asm.api.annotation.WrapMethod

/**
 * Registers vanilla tileset bitmaps as they load via [TileSet.loadTilesetBitmap] (ignoring
 * custom `[EMBED]` map tilesets) so [WorldHdTextures] can supply matching 4x HD tilesets.
 */
@AsmMixin("com/corrodinggames/rts/game/map/TileSet")
object WorldHdTileSetLoadMixin {
    @WrapMethod(
        method = "loadTilesetBitmap(Ljava/lang/String;)Lcom/corrodinggames/rts/gameFramework/render/BitmapOrTexture;",
        require = 1,
    )
    fun registerTilesetBitmap(
        imageName: String,
        original: Operation<BitmapOrTexture>,
    ): BitmapOrTexture = original.call(imageName).also { loaded ->
        WorldHdTextures.onTilesetBitmapLoaded(imageName, loaded)
    }
}

/**
 * Upgrades `Map.metaTileSetFull` and `Map.metaTileSetHalf` atlases after `Map.loadSmoothFog()`
 * so packed terrain tiles preserve full HD resolution with 1px extruded seamless borders instead
 * of being crushed back down to 20x20 vanilla pixels.
 */
@AsmMixin("com/corrodinggames/rts/game/map/Map")
object WorldHdMetaTileSetAtlasMixin {
    @AsmInject(
        method = "loadSmoothFog()V",
        target = InjectionPoint.RETURN,
        require = 1,
    )
    fun upgradeMetaTileAtlases(callback: CallbackInfo) {
        WorldHdTextures.upgradeMapMetaTileAtlases()
    }
}

/**
 * Allows `MapLayerBuffer` terrain cache cells to render above 1.0x scale when zoomed in with
 * HD tilesets active, matching screen resolution cleanly up to 2.5x on desktop (1.5x on Android).
 */
@AsmMixin("com/corrodinggames/rts/game/map/MapLayerBuffer")
object WorldHdMapLayerBufferScaleMixin {
    @WrapMethod(
        method = "getBufferScale()F",
        require = 1,
    )
    fun resolveHdBufferScale(original: Operation<Float>): Float =
        WorldHdTextures.resolveHdTerrainBufferScale(original.call())
}
