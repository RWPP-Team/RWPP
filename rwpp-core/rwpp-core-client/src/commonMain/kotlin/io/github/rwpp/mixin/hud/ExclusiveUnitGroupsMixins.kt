/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.mixin.hud

import com.corrodinggames.rts.gameFramework.gui.BattleInterface
import com.corrodinggames.rts.gameFramework.gui.UnitHotSelectionGroup
import io.github.rwpp.game.hud.NativeHudGroups
import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.InjectionPoint

@AsmMixin("com/corrodinggames/rts/gameFramework/gui/UnitHotSelectionGroup")
object ExclusiveUnitGroupAssignmentMixin {
    @AsmInject(method = "addSelectedUnits()V", target = InjectionPoint.RETURN, require = 1)
    fun afterAssignment(target: Any) = NativeHudGroups.afterAssignment(target as UnitHotSelectionGroup)
}

@AsmMixin("com/corrodinggames/rts/gameFramework/gui/BattleInterface")
object ExclusiveUnitGroupsRestoreMixin {
    @AsmInject(
        method = "read(Lcom/corrodinggames/rts/gameFramework/network/InputNetStream;Z)V",
        target = InjectionPoint.TAIL, require = 1,
    )
    fun afterRead(target: Any) = NativeHudGroups.afterGroupsRestored(target as BattleInterface)
}
