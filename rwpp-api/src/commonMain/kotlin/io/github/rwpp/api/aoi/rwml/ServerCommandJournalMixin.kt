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
