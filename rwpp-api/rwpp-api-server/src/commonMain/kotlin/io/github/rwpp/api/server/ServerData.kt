/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.server

import io.github.rwpp.api.config.ServerConfig
import io.github.rwpp.api.net.packets.ServerPacket

/**
 * One entry of the multiplayer server list: its configuration plus the last answer it gave.
 *
 * The API only declares the contract, because the observation mechanism belongs to the platform.
 * The client implements [isLoading] and [infoPacket] with Compose state so the server list redraws
 * itself, while the headless server implements them with plain volatile fields.
 */
interface ServerData {
    val config: ServerConfig
    var isLoading: Boolean
    var infoPacket: ServerPacket.ServerInfoReceivePacket?
}
