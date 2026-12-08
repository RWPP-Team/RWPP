/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.mixin.graphics

import io.github.rwpp.graphics.ActionImages
import io.github.rwpp.graphics.nativeHudCanvasAvailable

/** drawAllSynchronized owns renderLock through this boundary. */
@kim.der.relaycn.asm.api.annotation.AsmMixin("com/corrodinggames/rts/game/RWGameEngine")
object NativeHudImagesMixin {
    @kim.der.relaycn.asm.api.annotation.AsmInject(
        method = "drawAll(Lcom/corrodinggames/rts/gameFramework/render/CanvasLike;F)V",
        target = kim.der.relaycn.asm.api.annotation.InjectionPoint.RETURN, require = 1
    )
    fun completedFrame(@Suppress("UNUSED_PARAMETER") callback: kim.der.relaycn.asm.api.annotation.CallbackInfo) {
        if (nativeHudCanvasAvailable()) ActionImages.renderPending()
    }
}
