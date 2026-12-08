/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.api.aoi.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

/**
 * The server info of the original protocol, and the mark a room of this project leaves in it.
 *
 * <p>A client joins a room by address, and the address does not say who answers it: the original
 * game and this project both listen on the port a player types. The join therefore asks the way
 * the game asks. It opens a TCP connection and sends the server-info request the game sends when
 * it joins, and whoever answers writes the server info the game understands. A room of this
 * project writes one field more than the original server does, and that field is what tells the
 * two apart.</p>
 *
 * <p>Every byte here belongs to the original protocol. A frame is the payload length, the packet
 * type and the payload, and the payload is the stream encoding the game uses; no private question
 * travels on a transport of its own, and nothing is sent over UDP.</p>
 */
object ServerInfo {
    /** The request the original client sends once its socket is open. */
    const val REQUEST = 160

    /** The answer that describes a room. */
    const val REPLY = 106

    /** The largest server info either side reads. */
    const val MAX_PAYLOAD = 2048

    private const val MAGIC = "com.corrodinggames.rts"

    /** The mark a room of this project writes as the last field of its server info. */
    private const val MARKER = "aoi-veil/1"

    /** The request layout the original client declares. */
    private const val REQUEST_VERSION = 4

    /** The server-info layout this project writes, the newest the original client understands. */
    private const val INFO_VERSION = 8

    /** @return the framed bytes a client writes to an open socket */
    fun request(playerName: String): ByteArray {
        val payload = ByteArrayOutputStream()
        DataOutputStream(payload).use { out ->
            out.writeUTF(MAGIC)
            out.writeInt(REQUEST_VERSION)
            out.writeInt(0)
            out.writeInt(1)
            out.writeBoolean(false)
            out.writeUTF(playerName.take(16))
            out.writeUTF("")
            out.writeUTF("")
        }
        return frame(REQUEST, payload.toByteArray())
    }

    /**
     * @return the framed bytes a room of this project answers with
     *
     * <p>The fields are the ones the original server writes, so the answer is a server info and
     * not a signal of its own. The original client stops reading at the random seed, which is
     * where the mark is left.</p>
     */
    fun reply(
        mapName: String = "",
        startingCredits: Int = 0,
        startingUnits: Int = 1,
        aiDifficulty: Int = 0,
        randomSeed: Int = 0,
    ): ByteArray {
        val payload = ByteArrayOutputStream()
        DataOutputStream(payload).use { out ->
            out.writeUTF(MAGIC)
            out.writeInt(0)
            out.writeInt(0)
            out.writeUTF(mapName.take(512))
            out.writeInt(startingCredits)
            out.writeInt(0)
            out.writeBoolean(false)
            out.writeInt(aiDifficulty)
            out.writeByte(INFO_VERSION)
            out.writeBoolean(false)
            out.writeBoolean(false)
            out.writeInt(0)
            out.writeInt(0)
            out.writeInt(startingUnits)
            out.writeFloat(1f)
            out.writeBoolean(false)
            out.writeBoolean(false)
            // No custom unit metadata follows: the room's definitions are the client's own assets.
            out.writeBoolean(false)
            out.writeBoolean(false)
            out.writeBoolean(false)
            out.writeBoolean(false)
            out.writeBoolean(true)
            out.writeBoolean(false)
            out.writeInt(randomSeed)
            out.writeUTF(MARKER)
        }
        return frame(REPLY, payload.toByteArray())
    }

    /**
     * @param body the bytes a peer sent behind the length prefix of its frame
     * @return whether the peer asked for the server info
     */
    fun isRequest(body: ByteArray): Boolean = readInt(body, 0) == REQUEST

    /** @return whether [payload] is the server info of a room of this project */
    fun isProjected(payload: ByteArray): Boolean = runCatching {
        val input = DataInputStream(ByteArrayInputStream(payload))
        check(input.readUTF() == MAGIC)
        input.readInt()
        input.readInt()
        input.readUTF()
        input.readInt()
        input.readInt()
        input.readBoolean()
        input.readInt()
        val version = input.readByte().toInt()
        input.readBoolean()
        input.readBoolean()
        if (version >= 1) {
            input.readInt()
            input.readInt()
        }
        if (version >= 2) {
            input.readInt()
            input.readFloat()
            input.readBoolean()
            input.readBoolean()
        }
        // Custom unit metadata would follow here; a room of this project never sends any.
        if (version >= 3) check(!input.readBoolean())
        if (version >= 4) input.readBoolean()
        if (version >= 5) input.readBoolean()
        if (version >= 6) input.readBoolean()
        if (version >= 7) {
            input.readBoolean()
            input.readBoolean()
        }
        if (version >= 8) input.readInt()
        input.readUTF() == MARKER
    }.getOrDefault(false)

    private fun frame(type: Int, payload: ByteArray): ByteArray {
        require(payload.size in 0..MAX_PAYLOAD)
        val bytes = ByteArrayOutputStream(8 + payload.size)
        DataOutputStream(bytes).use { out ->
            out.writeInt(payload.size)
            out.writeInt(type)
            out.write(payload)
        }
        return bytes.toByteArray()
    }

    private fun readInt(bytes: ByteArray, offset: Int): Int {
        if (offset < 0 || offset + 4 > bytes.size) return -1
        return (bytes[offset].toInt() and 255 shl 24) or (bytes[offset + 1].toInt() and 255 shl 16) or
            (bytes[offset + 2].toInt() and 255 shl 8) or (bytes[offset + 3].toInt() and 255)
    }
}
