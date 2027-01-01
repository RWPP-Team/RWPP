/*
 * Copyright 2023-2026 RWPP contributors
 * Use of this source code is governed by the RWPP-Team Shield license.
 */

package io.github.rwpp.api.mixin.event

import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.utility.FastArrayList
import io.github.rwpp.api.game.impl.RwppRoomProtocol
import kim.der.relaycn.asm.api.annotation.AddInterface
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.Redirect

/** Access to the command payload used by TriggerActivator's event_move action. */
internal interface NativeTriggerCommandAccess {
    fun rwppTriggerUnits(): FastArrayList
}

@AsmMixin("com/corrodinggames/rts/gameFramework/CommandControllerCommand")
@AddInterface("io/github/rwpp/api/mixin/event/NativeTriggerCommandAccess")
abstract class NativeTriggerCommandAccessMixin {
    @kim.der.relaycn.asm.api.annotation.Accessor("units")
    abstract fun rwppTriggerUnits(): FastArrayList
}

/**
 * Trigger event_move iterates Unit.unitList directly.  That list is not a command-order
 * contract, so a replay rebuild or a network client that created an equivalent unit set in a
 * different insertion order could produce a different formation/path command.  The vanilla
 * trigger condition and target remain untouched.  Only the selected units are stably ordered
 * immediately before the native command is finalised in RWPP exclusive network games
 * and their replays. Vanilla peers must retain the original iteration order.
 */
@AsmMixin("com/corrodinggames/rts/gameFramework/trigger/TriggerActivator")
object TriggerMoveDeterminismMixin {
    @Redirect(
        method = "activate(Lcom/corrodinggames/rts/gameFramework/trigger/TriggerEngine;" +
            "Lcom/corrodinggames/rts/gameFramework/trigger/MapTrigger;)V",
        target = "com.corrodinggames.rts.gameFramework.CommandControllerCommand.setMoveWaypoint(FF)V",
        require = 1,
    )
    fun stableTriggerMove(command: Any, x: Float, y: Float) {
        val engine = runCatching { GameEngine.getInstance() }.getOrNull()
        if (engine != null && engine.isReplayOrNetworked()) {
            orderTriggerUnits(command)
        }
        (command as? com.corrodinggames.rts.gameFramework.CommandControllerCommand)
            ?.setMoveWaypoint(x, y)
    }

    internal fun orderTriggerUnits(command: Any) {
        if (!RwppRoomProtocol.movementOptions.exclusive) return
        val units = (command as? NativeTriggerCommandAccess)?.rwppTriggerUnits() ?: return
        val size = units.size
        if (size < 2) return
        val items = units.items()
        // Stable insertion sort avoids allocating a second command list and preserves the
        // original order for the (pathological) case of duplicate IDs.
        for (i in 1 until size) {
            val value = items[i]
            val valueId = (value as? com.corrodinggames.rts.gameFramework.GameObject)?.id ?: return
            var j = i - 1
            while (j >= 0) {
                val previousId = (items[j] as? com.corrodinggames.rts.gameFramework.GameObject)?.id ?: break
                if (previousId <= valueId) break
                items[j + 1] = items[j]
                j--
            }
            items[j + 1] = value
        }
    }
}
