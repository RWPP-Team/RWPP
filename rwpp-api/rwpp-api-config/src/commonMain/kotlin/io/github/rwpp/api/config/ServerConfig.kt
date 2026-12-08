/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.config

import kotlinx.serialization.Serializable

/**
 * Describes the configuration of the various kinds of server entries.
 *
 * [useAsDefaultList] applies when [type] is [ServerType.RoomList]. While it is true, this list is
 * opened first every time the multiplayer screen starts.
 *
 * Reading the RWPP server-info protocol from a [ServerType.Server] entry is a network operation and
 * therefore belongs to `ServerInfoQuery`, not to this data class.
 */
@Serializable
data class ServerConfig @JvmOverloads constructor(
    var ip: String,
    var name: String,
    var type: ServerType,
    var useAsDefaultList: Boolean = false,
    var editable: Boolean = true,
    var customRoomListProvider: String? = null,
    var customRoomHostProtocol: String? = null,
)
