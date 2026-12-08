/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.api.net.packets

import io.github.rwpp.api.net.InternalPacketType
import io.github.rwpp.api.net.PacketDirection
import io.github.rwpp.api.net.PacketKey
import io.github.rwpp.api.net.nativePacketCodec

/**
 * The two extension packets of the server-info exchange, kept at their existing wire IDs.
 *
 * Both sides register the same keys, so a client can query any host that implements the protocol and
 * a host can answer any client that asks.
 */
object ServerInfoPackets {
    val QUERY = PacketKey(
        "rwpp.server_query",
        InternalPacketType.PRE_GET_SERVER_INFO_FROM_LIST.type,
        PacketDirection.CLIENT_TO_SERVER,
        nativePacketCodec { ServerPacket.ServerInfoGetPacket() },
        16,
    )

    val INFO = PacketKey(
        "rwpp.server_info",
        InternalPacketType.RECEIVE_SERVER_INFO_FROM_LIST.type,
        PacketDirection.SERVER_TO_CLIENT,
        nativePacketCodec { ServerPacket.ServerInfoReceivePacket() },
        64 * 1024,
    )
}
