/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.api.net

import com.corrodinggames.rts.gameFramework.network.Connection
import io.github.rwpp.api.appKoin
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.network.Packet as NativePacket

/** Identifies a RWPP extension payload multiplexed through the native lockstep command packet. */
fun NativePacket.isRwppCommandCarrier(fromServer: Boolean): Boolean =
    CommandCarrierBridge.codec?.isCarrier(this, fromServer) ?: false

/**
 * 向这一条连接单独发包。
 *
 * 连接对象就是游戏自己的 [Connection]，因此不需要额外的客户端抽象。
 */
fun Connection.sendPacketToClient(packet: Packet) {
    require(packet.type != PayloadKey.PAYLOAD_ENVELOPE_PACKET_ID) {
        "Native packet 1000 is reserved for the API-owned namespaced payload envelope"
    }
    val net = appKoin.get<Net>()
    val payload = net.packetRegistry.encodeOutgoing(packet, PacketDirection.SERVER_TO_CLIENT)
    sendPacket(CommandCarrierBridge.requireCodec().pack(GameEngine.getInstance().networkEngine, packet.type, payload))
}

/**
 * Sends a namespaced payload to this client after checking that it advertised the same key.
 * The client must have registered the matching codec and completed payload negotiation.
 */
fun <T : Any> Connection.sendPayloadToClient(key: PayloadKey<T>, value: T) {
    appKoin.get<Net>().sendPayloadToClient(this, key, value)
}

/** Starts or refreshes payload capability negotiation with this connected client. */
fun Connection.negotiatePayloadsToClient() {
    appKoin.get<Net>().negotiatePayloadsToClient(this)
}
