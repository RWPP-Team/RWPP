/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.event.events

import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.gameFramework.network.Connection

/** Where a native chat message is being processed. */
enum class ChatOrigin {
    LOCAL_SEND,
    REMOTE_RELAY,
    RECEIVE,
}

/** A chat message submitted or received through the native room. */
class ChatMessageEvent(
    var sender: String,
    var message: String,
    val player: Team?,
    var color: Int,
    val origin: ChatOrigin = ChatOrigin.RECEIVE,
    val connection: Connection? = null,
) : GameEvent() {
    override val propagateListenerFailures: Boolean
        get() = true
}

/** A system message sent by the native room. */
class SystemMessageEvent(val message: String) : GameEvent()
