/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.net.packets

import com.corrodinggames.rts.gameFramework.network.InputNetStream
import com.corrodinggames.rts.gameFramework.network.OutputNetStream
import io.github.rwpp.api.net.InternalPacketType
import io.github.rwpp.api.net.Packet

@Suppress("MemberVisibilityCanBePrivate")
object GamePacket {
    fun getPacket(packetType: Int, action: (OutputNetStream) -> Unit): Packet = object : Packet() {
        override val type: Int = packetType

        override fun readPacket(input: InputNetStream) {}

        override fun writePacket(output: OutputNetStream) {
            action(output)
        }
    }

    fun getChatPacket(title: String?, message: String, color: Int): Packet =
        getPacket(InternalPacketType.CHAT.type) { output ->
            output.writeUTF(message)
            output.writeByte(3)
            output.writeNullableUTF(title)
            output.writeInt(0)
            output.writeInt(color)
        }
}
