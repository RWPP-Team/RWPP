/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.net.packets

import io.github.rwpp.api.net.PacketDirection
import io.github.rwpp.api.net.PacketKey
import io.github.rwpp.api.net.nativePacketCodec

/** Shared native-stream codecs at the existing mod-transfer wire IDs. */
object ModPackets {
    val MOD_REQUEST = PacketKey(
        "rwpp.mod_request", ModPacket.MOD_DOWNLOAD_REQUEST,
        PacketDirection.CLIENT_TO_SERVER, nativePacketCodec { ModPacket.RequestPacket() }, 64 * 1024
    )
    val MOD_DATA = PacketKey(
        "rwpp.mod_data", ModPacket.DOWNLOAD_MOD_PACK,
        PacketDirection.SERVER_TO_CLIENT, nativePacketCodec { ModPacket.ModPackPacket() }, PacketKey.MAX_PAYLOAD_BYTES
    )
    val MOD_READY = PacketKey(
        "rwpp.mod_ready", ModPacket.MOD_RELOAD_FINISH,
        PacketDirection.CLIENT_TO_SERVER, nativePacketCodec { ModPacket.ModReloadFinishPacket() }, 16
    )
}
