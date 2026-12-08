/*
 * Copyright 2023-2026 RWPP contributors
 * Use of this source code is governed by the RWPP-Team Shield license.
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
