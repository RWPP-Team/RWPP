/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.api.aoi.host

/** Who controls the room, and what happens between matches. Server-side only; never on the wire. */
enum class HostMode {
    /** The first player holds the room and may hand it over with -afk. */
    ELECTED,

    /** One reserved slot owns the room for its whole lifetime. */
    FIXED,

    /** Nobody owns the room. Settings are fixed and the match starts by itself. */
    NONE,
}

data class HostPolicy(
    val mode: HostMode = HostMode.ELECTED,
    /** Slot that owns the room under [HostMode.FIXED]. Ignored otherwise. */
    val ownerSlot: Int = 0,
    /** Slots that may override the room even while it is locked or already started. */
    val adminSlots: Set<Int> = emptySet(),
    /** Reject room setting changes from everyone but the console. */
    val lockedSettings: Boolean = false,
    /** Start the match by countdown once enough human players have joined. */
    val autoStart: Boolean = false,
    val autoStartMinPlayers: Int = 2,
    val autoStartSeconds: Int = 10,
    /** Seconds between the end of a match and the next phase change. */
    val matchEndSeconds: Int = 15,
    /** Start the next match after that pause instead of waiting in the lobby. */
    val autoRestart: Boolean = false,
    /** Seconds a match must run before it can be called. Guards the pre-spawn window. */
    val minMatchSeconds: Int = 20,
) {
    init {
        require(ownerSlot in 0..99)
        require(adminSlots.all { it in 0..99 })
        require(autoStartMinPlayers in 2..100)
        require(autoStartSeconds in 0..60 && matchEndSeconds in 0..300 && minMatchSeconds in 0..3600)
    }

    /** Settings are immutable once the room is ownerless or the server locked them. */
    val settingsLocked: Boolean get() = lockedSettings || mode == HostMode.NONE

    /** The room is a match server: nobody configures it and matches follow each other. */
    val unattended: Boolean get() = mode == HostMode.NONE
}

/** Why the room left the lobby or the match. Drives what the network layer rebuilds. */
enum class RoomPhase {
    LOBBY,
    MATCH,
    RESULT,
}
