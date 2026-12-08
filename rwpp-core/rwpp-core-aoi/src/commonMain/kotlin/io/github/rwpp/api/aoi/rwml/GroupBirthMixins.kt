/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.api.aoi.rwml

import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.gameFramework.CommandControllerCommand
import com.corrodinggames.rts.gameFramework.GameObject
import com.corrodinggames.rts.gameFramework.network.NetworkEngine
import io.github.rwpp.api.aoi.accessor.CommandScopeAccess
import io.github.rwpp.api.game.map.NativeMapEdges
import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.CallbackInfo
import kim.der.relaycn.asm.api.annotation.InjectionPoint
import kim.der.relaycn.asm.api.annotation.Redirect

@AsmMixin("com/corrodinggames/rts/game/RWGameEngine")
object GroupBirthUpdateMixin {
    @JvmStatic
    @Redirect(
        method = "updateAllGame(F)V",
        target = "com.corrodinggames.rts.gameFramework.GameObject.update(F)V",
        require = 2,
        allow = 2,
    )
    fun updateObject(receiver: Any, delta: Float) {
        val obj = receiver as GameObject
        if (ServerBirthOrder.recording) ServerObjectStep.update(obj, delta) else NativeMapEdges.update(obj, delta)
    }
}

@AsmMixin("com/corrodinggames/rts/gameFramework/GameObject")
object GroupBirthIdMixin {
    @JvmStatic
    @Redirect(
        method = "<init>(Z)V",
        target = "com.corrodinggames.rts.gameFramework.network.NetworkEngine.getNextUnitId()J",
        require = 1,
        allow = 1,
    )
    fun allocate(network: Any): Long = ServerBirthOrder.allocate(network as NetworkEngine)
}

@AsmMixin("com/corrodinggames/rts/gameFramework/CommandControllerCommand")
object ServerCommandScopeMixin {
    @JvmStatic
    @AsmInject(
        method = "issueCommand()V",
        target = InjectionPoint.HEAD,
        require = 1,
        allow = 1,
    )
    fun enterCommandScope(callback: CallbackInfo, receiver: Any) {
        if (!ServerBirthOrder.recording) return
        val command = receiver as CommandControllerCommand
        command.resolvePendingUnitIds()
        val units = (command as CommandScopeAccess).veilUnits()
        val items = units?.items()
        val unitCount = units?.size ?: 0
        var parentId = Long.MAX_VALUE
        if (items != null) {
            for (index in 0 until unitCount) {
                val id = (items[index] as? OrderableUnit)?.id ?: continue
                if (id > 0 && id < parentId) parentId = id
            }
        }
        ServerBirthOrder.enterParent(parentId.takeIf { it != Long.MAX_VALUE } ?: 0L)
    }

    @JvmStatic
    @AsmInject(
        method = "issueCommand()V",
        target = InjectionPoint.RETURN,
        require = 1,
        allow = -1,
    )
    fun exitCommandScope(callback: CallbackInfo, receiver: Any) {
        if (ServerBirthOrder.recording) ServerBirthOrder.exitParent()
    }
}
