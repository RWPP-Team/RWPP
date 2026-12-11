/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.mixin.game

import io.github.rwpp.api.State
import io.github.rwpp.api.game.Game
import io.github.rwpp.appKoin
import io.github.rwpp.logic.hud.GameUiPauseState
import io.github.rwpp.ui.UI
import io.github.rwpp.ui.navigatorPausesGameplay
import io.github.rwpp.ui.navigatorPausesMenuBackground
import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.CallbackInfo
import kim.der.relaycn.asm.api.annotation.InjectionPoint
import kim.der.relaycn.asm.api.annotation.ModifyReturnValue

/** Compose menus, mission briefings, and full-screen extension pages pause single-player/menu simulation. */
@AsmMixin("com/corrodinggames/rts/game/RWGameEngine")
object ComposePauseMixin {
    @ModifyReturnValue(method = "isGamePaused(Z)Z", require = 1)
    fun pauseBehindCompose(result: Boolean, checkingNetwork: Boolean): Boolean {
        if (result) return true
        if (navigatorPausesMenuBackground()) return true
        if (!GameUiPauseState.blocked && UI.briefing == null && !navigatorPausesGameplay()) return false
        val game = appKoin.get<Game>()
        return !game.state.multiplayer && game.state.state != State.Menu
    }

    @AsmInject(method = "updateCameraFollow(F)V", target = InjectionPoint.HEAD, cancellable = true, require = 1)
    fun pauseMenuBackgroundCamera(callback: CallbackInfo) {
        if (navigatorPausesMenuBackground()) callback.cancel()
    }
}
