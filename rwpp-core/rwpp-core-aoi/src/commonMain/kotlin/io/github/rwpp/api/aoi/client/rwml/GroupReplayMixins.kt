/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER")

package io.github.rwpp.api.aoi.client.rwml

import com.corrodinggames.rts.gameFramework.effects.EffectType
import com.corrodinggames.rts.gameFramework.effects.Priority
import com.corrodinggames.rts.gameFramework.sound.SoundHandle
import io.github.rwpp.api.aoi.accessor.EffectEngineAccess
import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.CallbackInfo
import kim.der.relaycn.asm.api.annotation.InjectionPoint

@AsmMixin("com/corrodinggames/rts/gameFramework/sound/SoundEngine")
object GroupReplaySoundMixin {
    @JvmStatic
    @AsmInject(
        method = "playGameSound(Lcom/corrodinggames/rts/gameFramework/sound/SoundHandle;F)V",
        target = InjectionPoint.HEAD,
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun suppressGameSound(callback: CallbackInfo, receiver: Any, sound: SoundHandle?, volume: Float) {
        if (ReplayPresentation.active) callback.cancel()
    }

    @JvmStatic
    @AsmInject(
        method = "playInterfaceSound(Lcom/corrodinggames/rts/gameFramework/sound/SoundHandle;F)V",
        target = InjectionPoint.HEAD,
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun suppressInterfaceSound(callback: CallbackInfo, receiver: Any, sound: SoundHandle?, volume: Float) {
        if (ReplayPresentation.active) callback.cancel()
    }

    @JvmStatic
    @AsmInject(
        method = "playSoundAt(Lcom/corrodinggames/rts/gameFramework/sound/SoundHandle;FFF)V",
        target = InjectionPoint.HEAD,
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun suppressSpatialSound(
        callback: CallbackInfo,
        receiver: Any,
        sound: SoundHandle?,
        volume: Float,
        x: Float,
        y: Float,
    ) {
        if (ReplayPresentation.active) callback.cancel()
    }

    @JvmStatic
    @AsmInject(
        method = "playSoundAt(Lcom/corrodinggames/rts/gameFramework/sound/SoundHandle;FFFF)V",
        target = InjectionPoint.HEAD,
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun suppressPitchedSpatialSound(
        callback: CallbackInfo,
        receiver: Any,
        sound: SoundHandle?,
        volume: Float,
        pitch: Float,
        x: Float,
        y: Float,
    ) {
        if (ReplayPresentation.active) callback.cancel()
    }
}

@AsmMixin("com/corrodinggames/rts/gameFramework/effects/EffectEngine")
object GroupReplayEffectMixin {
    @JvmStatic
    @AsmInject(
        method =
        "spawnEffect(FFFLcom/corrodinggames/rts/gameFramework/effects/EffectType;Z" +
            "Lcom/corrodinggames/rts/gameFramework/effects/Priority;)" +
            "Lcom/corrodinggames/rts/gameFramework/effects/EffectObject;",
        target = InjectionPoint.HEAD,
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun suppressEffect(
        callback: CallbackInfo,
        receiver: Any,
        x: Float,
        y: Float,
        height: Float,
        type: EffectType?,
        visibleToAll: Boolean,
        priority: Priority?,
    ) {
        if (!ReplayPresentation.active) return
        val engine = receiver as EffectEngineAccess
        engine.veilSetPriorityOverride(null)
        engine.veilSetForceOnscreenCheck(false)
        engine.veilSetIgnoreOnscreenCheckOnce(false)
        callback.setReturnValue(null)
    }
}
