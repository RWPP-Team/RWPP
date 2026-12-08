/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.net.packets

import com.corrodinggames.rts.gameFramework.network.InputNetStream
import com.corrodinggames.rts.gameFramework.network.OutputNetStream
import io.github.rwpp.api.net.Packet

@Suppress("MemberVisibilityCanBePrivate")
sealed class ModPacket : Packet() {

    class RequestPacket : ModPacket() {

        var mods: String = ""

        override val type: Int = MOD_DOWNLOAD_REQUEST

        override fun readPacket(input: InputNetStream) {
            mods = input.readUTF()
        }

        override fun writePacket(output: OutputNetStream) {
            output.writeUTF(mods)
        }
    }

    class ModPackPacket : ModPacket() {
        var index: Int = 0
        var name: String = ""
        var modBytes: ByteArray = byteArrayOf()

        override val type: Int = DOWNLOAD_MOD_PACK

        override fun readPacket(input: InputNetStream) {
            index = input.readInt()
            name = input.readUTF()
            modBytes = input.readByteArray()
            require(index >= 0) { "Downloaded mod index must be non-negative" }
            require(name.isNotBlank() && '/' !in name && '\\' !in name && ':' !in name) {
                "Invalid downloaded mod name"
            }
        }

        override fun writePacket(output: OutputNetStream) {
            require(modBytes.size <= MAX_MOD_BYTES) { "Mod is too large" }
            output.writeInt(index)
            output.writeUTF(name)
            output.writeBytesWithLength(modBytes)
        }
    }

    class ModReloadFinishPacket : ModPacket() {
        override val type: Int = MOD_RELOAD_FINISH

        override fun readPacket(input: InputNetStream) {
            require(input.readInt() == 1) { "Unsupported mod reload completion marker" }
        }

        override fun writePacket(output: OutputNetStream) {
            output.writeInt(1)
        }
    }

    companion object {
        const val MAX_MOD_BYTES = 48_000_000
        const val MOD_DOWNLOAD_REQUEST = 500
        const val DOWNLOAD_MOD_PACK = 510
        const val MOD_RELOAD_FINISH = 502
    }
}
