/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.mixin.graphics

import com.corrodinggames.rts.gameFramework.render.CanvasLike
import com.corrodinggames.rts.gameFramework.utility.GameObjectList
import kim.der.relaycn.asm.api.annotation.Accessor
import kim.der.relaycn.asm.api.annotation.AddInterface
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.Invoker

@AsmMixin("com/corrodinggames/rts/game/RWGameEngine")
@AddInterface("io/github/rwpp/graphics/NativeWorldAccess")
abstract class NativeWorldAccessMixin {
    @Accessor("allOnScreenObjects")
    abstract fun rwppVisibleObjects(): GameObjectList

    @Invoker("drawGame")
    abstract fun rwppDrawWorld(canvas: CanvasLike?, delta: Float)

    @Accessor("fps")
    abstract fun rwppFramesPerSecond(): Int
}
