/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.graphicsext.mixin

import com.corrodinggames.rts.game.InGameImage
import com.corrodinggames.rts.game.map.MapLayerBufferBufferImage
import kim.der.relaycn.asm.api.annotation.Accessor
import kim.der.relaycn.asm.api.annotation.AddInterface
import kim.der.relaycn.asm.api.annotation.AsmMixin

@AsmMixin("com/corrodinggames/rts/game/map/MapLayerBuffer")
@AddInterface("io/github/rwpp/graphicsext/lighting/NativeMapBufferAccess")
abstract class NativeMapBufferAccessMixin {
    @Accessor("bufferScale")
    abstract fun rwppBufferScale(): Float

    @Accessor("bufferGrid")
    abstract fun rwppBufferGrid(): Array<Array<MapLayerBufferBufferImage>>?
}


@AsmMixin("com/corrodinggames/rts/game/RWGameEngine")
@AddInterface("io/github/rwpp/graphicsext/lighting/NativeDesktopWorldAccess")
abstract class NativeDesktopWorldAccessMixin {
    @Accessor("postBaseImage")
    abstract fun rwppPostImage(): InGameImage?

    @Accessor("postDisplacementImage")
    abstract fun rwppDisplacementImage(): InGameImage?
}
