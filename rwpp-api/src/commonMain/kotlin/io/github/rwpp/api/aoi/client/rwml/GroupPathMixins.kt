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
