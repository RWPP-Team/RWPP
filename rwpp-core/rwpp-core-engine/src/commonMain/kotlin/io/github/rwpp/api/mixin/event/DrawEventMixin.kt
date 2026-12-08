/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.api.mixin.event

import com.corrodinggames.rts.gameFramework.render.CanvasLike
import io.github.rwpp.api.event.hooks.publishNativeDrawFrame
import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.InjectionPoint

@AsmMixin("com/corrodinggames/rts/game/RWGameEngine")
object DrawEventMixin {
    @AsmInject(
        method = "drawAll(Lcom/corrodinggames/rts/gameFramework/render/CanvasLike;F)V",
        target = InjectionPoint.TAIL,
        require = 1
    )
    fun publishFrameDraw(target: Any, canvas: CanvasLike?, deltaTime: Float) =
        publishNativeDrawFrame(target, canvas, deltaTime)
}
