/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.graphicsext.mixin

import com.corrodinggames.rts.game.map.MapLayer
import io.github.rwpp.graphicsext.lighting.WorldTerrainMutationRegistry
import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.CallbackInfo
import kim.der.relaycn.asm.api.annotation.InjectionPoint

/**
 * Normal map edits flow through `MapLayer.setTile`; notify both Desktop and Android terrain mask
 * caches without polling tiles every frame. Keeps `MapTile` out of the handler descriptor to avoid
 * recursive untransformed class loading.
 */
@AsmMixin("com/corrodinggames/rts/game/map/MapLayer")
object WorldTerrainMutationMixin {
    @AsmInject(
        method = "setTile(IILcom/corrodinggames/rts/game/map/MapTile;Z)V",
        target = InjectionPoint.HEAD,
        require = 1,
    )
    fun markTerrainMutation(
        callback: CallbackInfo,
        self: Any,
        x: Int,
        y: Int,
        tile: Any?,
        randomVariant: Boolean,
    ) {
        WorldTerrainMutationRegistry.onTileChanged(self as MapLayer, x, y)
    }
}
