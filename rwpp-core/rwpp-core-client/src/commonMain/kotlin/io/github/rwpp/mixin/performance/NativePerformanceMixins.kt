/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.mixin.performance

import io.github.rwpp.game.performance.NativeEnginePerformanceOptimizer
import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.At
import kim.der.relaycn.asm.api.annotation.CallbackInfo
import kim.der.relaycn.asm.api.annotation.InjectionPoint
import kim.der.relaycn.asm.api.annotation.Redirect

@AsmMixin("com/corrodinggames/rts/gameFramework/trigger/TriggerEngine")
object NativeTriggerEnginePerfMixin {
    @AsmInject(
        method = "drawMapTexts(F)V",
        target = InjectionPoint.HEAD,
        cancellable = true,
        require = 1,
    )
    fun cullAndDrawMapTexts(callback: CallbackInfo, self: Any, delta: Float) {
        if (NativeEnginePerformanceOptimizer.onDrawMapTextsHead(self)) {
            callback.cancel()
        }
    }

    @AsmInject(
        method = "drawMapTexts(F)V",
        target = InjectionPoint.TAIL,
        require = 1,
    )
    fun restoreMapTextState(self: Any, delta: Float) {
        NativeEnginePerformanceOptimizer.onDrawMapTextsTail(self)
    }

    @AsmInject(
        method = "findTriggerById(Ljava/lang/String;)Lcom/corrodinggames/rts/gameFramework/trigger/MapTrigger;",
        target = InjectionPoint.HEAD,
        cancellable = true,
        require = 1,
    )
    fun findTriggerByIdFast(callback: CallbackInfo, self: Any, id: String?) {
        callback.setReturnValue(NativeEnginePerformanceOptimizer.findTriggerByIdFast(self, id))
    }

    @AsmInject(
        method = "findTriggerByUniqueId(Ljava/lang/String;)Lcom/corrodinggames/rts/gameFramework/trigger/MapTrigger;",
        target = InjectionPoint.HEAD,
        cancellable = true,
        require = 1,
    )
    fun findTriggerByUniqueIdFast(callback: CallbackInfo, self: Any, uniqueId: String?) {
        callback.setReturnValue(NativeEnginePerformanceOptimizer.findTriggerByUniqueIdFast(self, uniqueId))
    }

    @AsmInject(
        method = "updateTriggers(I)V",
        target = InjectionPoint.HEAD,
        require = 1,
    )
    fun beginTriggerUpdateSpatialGrid(self: Any, gameTimeMillis: Int) {
        NativeEnginePerformanceOptimizer.beginTriggerUpdateTick(self)
    }

    @AsmInject(
        method = "updateTriggers(I)V",
        target = InjectionPoint.TAIL,
        require = 1,
    )
    fun endTriggerUpdateSpatialGrid(self: Any, gameTimeMillis: Int) {
        NativeEnginePerformanceOptimizer.endTriggerUpdateTick()
    }

    @AsmInject(
        method = "captureNeutralUnit()Z",
        target = InjectionPoint.HEAD,
        cancellable = true,
        require = 1,
    )
    fun captureNeutralUnitFast(callback: CallbackInfo, self: Any) {
        val result = NativeEnginePerformanceOptimizer.captureNeutralUnitFast()
        if (result != null) {
            callback.setReturnValue(result)
        }
    }
}

@AsmMixin("com/corrodinggames/rts/gameFramework/trigger/UnitDetectElement")
object NativeUnitDetectPerfMixin {
    @AsmInject(
        method = "isUnitCountInRange(Lcom/corrodinggames/rts/gameFramework/trigger/MapTrigger;)Z",
        target = InjectionPoint.HEAD,
        cancellable = true,
        require = 1,
    )
    fun evaluateSpatialUnitDetect(callback: CallbackInfo, self: Any, trigger: Any) {
        val result = NativeEnginePerformanceOptimizer.evaluateUnitDetectFast(self, trigger)
        if (result != null) {
            callback.setReturnValue(result)
        }
    }
}

@AsmMixin("com/corrodinggames/rts/game/RWGameEngine")
object NativePostDisplacementSkipMixin {
    @Redirect(
        method = "drawAll(Lcom/corrodinggames/rts/gameFramework/render/CanvasLike;F)V",
        at = At(
            value = InjectionPoint.INVOKE,
            target = "com/corrodinggames/rts/game/InGameImage.isDisabled()Z",
        ),
        require = 1,
    )
    fun skipUnusedDisplacementFboPass(image: Any): Boolean =
        NativeEnginePerformanceOptimizer.isDisplacementPassDisabled(image)
}
