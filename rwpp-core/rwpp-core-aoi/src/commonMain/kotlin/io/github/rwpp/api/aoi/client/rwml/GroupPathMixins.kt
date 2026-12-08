/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "ktlint:standard:filename")

package io.github.rwpp.api.aoi.client.rwml

import com.corrodinggames.rts.game.units.OrderableUnit
import io.github.rwpp.api.aoi.rwml.AuthoritativePaths
import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.CallbackInfo
import kim.der.relaycn.asm.api.annotation.InjectionPoint

@AsmMixin("com/corrodinggames/rts/game/units/OrderableUnit")
object ClientGroupPathMixin {
    private const val APPLY_PATH = "applyPendingPath(Lcom/corrodinggames/rts/gameFramework/GameEngine;)V"
    @JvmStatic
    @AsmInject(
        method = APPLY_PATH,
        target = InjectionPoint.HEAD,
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun gateUncommittedPath(callback: CallbackInfo, self: Any, engine: Any) {
        if (SessionMode.aoi && CommittedPaths.active) {
            if (CommittedPaths.intercept(self as OrderableUnit)) callback.cancel()
        } else if (SessionMode.nativeHost && !AuthoritativePaths.gate(self as OrderableUnit)) {
            callback.cancel()
        }
    }

    @JvmStatic
    @AsmInject(method = APPLY_PATH, target = InjectionPoint.TAIL, require = 1, allow = 1)
    fun captureHostPath(self: Any) {
        if (SessionMode.nativeHost) AuthoritativePaths.consumed(self as OrderableUnit)
    }
}
