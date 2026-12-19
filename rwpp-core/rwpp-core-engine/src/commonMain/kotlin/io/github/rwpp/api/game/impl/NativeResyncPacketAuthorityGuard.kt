/*
 * Copyright 2023-2026 RWPP contributors
 * Use of this source code is governed by the RWPP-Team Shield license.
 */

package io.github.rwpp.api.game.impl

import com.corrodinggames.rts.gameFramework.network.NetworkEngine
import com.corrodinggames.rts.gameFramework.network.Packet
import io.github.rwpp.api.net.InternalPacketType
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.IOException

/** Prevent client-originated native resync saves from replacing the authoritative host world. */
internal object NativeResyncPacketAuthorityGuard {
    private val localConnectionField by lazy {
        NetworkEngine::class.java.getDeclaredField("localConnection").apply { isAccessible = true }
    }

    fun shouldReject(network: NetworkEngine, packet: Packet): Boolean {
        if (!network.isServer || packet.type != InternalPacketType.SYNC.type) return false

        val source = packet.connection ?: return false
        if (source === localConnectionField.get(network)) return false

        // Native type 35 uses its second flag for client desync diagnostics. The server stores
        // that save for debugging and does not load it into the live simulation.
        return !network.saveDesyncSaves || !isDiagnosticSave(packet)
    }

    private fun isDiagnosticSave(packet: Packet): Boolean {
        val bytes = packet.data ?: return false
        return try {
            val input = DataInputStream(ByteArrayInputStream(bytes))
            input.readByte()
            input.readInt()
            input.readInt()
            input.readFloat()
            input.readFloat()
            input.readBoolean()
            if (!input.readBoolean() || input.readUTF() != "gameSave") return false
            val saveSize = input.readInt()
            saveSize >= 0 && saveSize == input.available()
        } catch (_: IOException) {
            false
        }
    }
}
