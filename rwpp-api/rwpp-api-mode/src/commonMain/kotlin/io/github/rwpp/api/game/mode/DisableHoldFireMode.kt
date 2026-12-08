/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.game.mode

import com.corrodinggames.rts.game.units.AttackMode
import com.corrodinggames.rts.gameFramework.CommandControllerCommand
import io.github.rwpp.api.event.GlobalEventChannel
import io.github.rwpp.api.event.events.CommandQueueEvent
import io.github.rwpp.api.event.events.SimulationBeforeTickEvent

/** Reject new hold-fire orders where the host accepts native commands. */
object DisableHoldFireMode : GameMode {
    const val ID = "rwpp:disable-hold-fire"
    override val id: String = ID
    override val displayName: String = "Disable hold fire"
    override val requiresHostAuthority: Boolean = true
    override val requiresRwppRoom: Boolean = true

    override fun onEnable(context: GameModeContext) {
        GlobalEventChannel.filter(CommandQueueEvent::class).subscribeAlways(context.eventOwner) { event ->
            if (event.command.attackMode == AttackMode.holdFire && context.session.hasNativeAuthority()) {
                event.cancel()
            }
        }
        GlobalEventChannel.filter(SimulationBeforeTickEvent::class).subscribeAlways(context.eventOwner) { event ->
            val engine = event.engine
            if (engine.networkEngine.networked || !context.session.hasNativeAuthority(engine)) return@subscribeAlways
            engine.commandController.localPendingCommands.removeAll {
                (it as? CommandControllerCommand)?.attackMode == AttackMode.holdFire
            }
        }
    }
}
