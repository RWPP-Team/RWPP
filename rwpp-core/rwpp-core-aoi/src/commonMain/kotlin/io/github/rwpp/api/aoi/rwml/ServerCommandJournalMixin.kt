/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.api.aoi.rwml

import com.corrodinggames.rts.gameFramework.CommandControllerCommand
import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.CallbackInfo

/** Legacy dedicated-host hook retained with its source history; not compiled into the client host core. */
@AsmMixin("com/corrodinggames/rts/gameFramework/CommandControllerCommand")
object ServerCommandJournalMixin {
    @JvmStatic
    @AsmInject(method = "issueCommand()V", require = 1, allow = 1)
    fun dispatched(callback: CallbackInfo, self: Any) {
        NativeCommandJournal.record(self as CommandControllerCommand)
    }
}
