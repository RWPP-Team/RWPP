/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (http://www.apache.org/licenses/LICENSE-2.0).
 */

package io.github.rwpp.api.net

import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.gameFramework.network.NetworkEngine
import com.corrodinggames.rts.gameFramework.network.Packet as NativePacket

/** Runtime bridge implemented by the engine layer for native command-packet multiplexing. */
interface CommandCarrierCodec {
    fun isCarrier(packet: NativePacket, fromServer: Boolean): Boolean
    fun pack(network: NetworkEngine, type: Int, payload: ByteArray): NativePacket
    fun guestPacket(team: Team, type: Int, payload: ByteArray): NativePacket
    fun unpack(packet: NativePacket, fromServer: Boolean): NativePacket?
}

object CommandCarrierBridge {
    @Volatile
    var codec: CommandCarrierCodec? = null

    fun requireCodec(): CommandCarrierCodec =
        checkNotNull(codec) { "RWPP network runtime command carrier codec is not installed" }
}
