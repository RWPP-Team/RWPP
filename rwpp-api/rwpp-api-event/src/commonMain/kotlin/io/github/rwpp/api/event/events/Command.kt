/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.event.events

import com.corrodinggames.rts.gameFramework.CommandControllerCommand
import io.github.rwpp.api.event.AbstractEvent

/** A native command submission before it enters the command queue. */
class CommandQueueEvent(val command: CommandControllerCommand) : GameEvent() {
    override val propagateListenerFailures: Boolean
        get() = true
}

/** Native pathfinding completed for a command. */
data class CommandPathsReadyEvent(val command: CommandControllerCommand) : AbstractEvent()

/** Lifecycle of a local command handed to an extension-owned multiplayer transport. */
data class LocalCommandTransportEvent(val command: CommandControllerCommand, val stage: Stage) : AbstractEvent() {
    enum class Stage { Submitted, Accepted, Rejected }
}
