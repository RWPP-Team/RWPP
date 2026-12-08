/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.mixin.camera

import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwpp.appKoin
import io.github.rwpp.config.Settings
import io.github.rwpp.game.camera.clampOverscrollCamera
import io.github.rwpp.game.camera.clampConnectedMapCamera
import io.github.rwpp.game.camera.roomMapEdges
import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.CallbackInfo
import kim.der.relaycn.asm.api.annotation.InjectionPoint

@AsmMixin("com/corrodinggames/rts/gameFramework/GameEngine")
object CameraOverscrollMixin {
    @AsmInject(method = "clampCamera()V", target = InjectionPoint.HEAD, cancellable = true, require = 1)
    fun clamp(callback: CallbackInfo, self: Any) {
        val engine = self as GameEngine
        if (clampConnectedMapCamera(engine, roomMapEdges(engine))) {
            callback.cancel()
            return
        }
        val settings = runCatching { appKoin.get<Settings>() }.getOrNull() ?: return
        if (!settings.allowCameraOverscroll || engine.map == null) return
        clampOverscrollCamera(engine, settings.cameraOverscrollPixels)
        callback.cancel()
    }
}
