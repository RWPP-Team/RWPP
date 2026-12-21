/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.mixin

import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.mod.Mod
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.Operation
import kim.der.relaycn.asm.api.annotation.WrapMethod

/** New files in the native mods directory must not become active without user selection. */
@AsmMixin("com/corrodinggames/rts/gameFramework/mod/ModManager")
object DefaultDisabledModsMixin {
    @WrapMethod(method = "refreshModList()Ljava/util/ArrayList;", require = 1)
    fun disableUnselectedMods(
        original: Operation<ArrayList<*>>,
    ): ArrayList<*> {
        val mods = original.call()
        var changed = false
        for (entry in mods) {
            val mod = entry as? Mod ?: continue
            if (mod.knownFromSettings) continue
            mod.disabled = true
            mod.knownFromSettings = true
            changed = true
        }
        if (changed) {
            val engine = GameEngine.getInstance()
            engine.modManager.saveSelection()
            engine.settings.save()
        }
        return mods
    }
}
