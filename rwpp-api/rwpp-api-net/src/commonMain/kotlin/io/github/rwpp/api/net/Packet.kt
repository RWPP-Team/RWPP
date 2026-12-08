/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.api.net

import com.corrodinggames.rts.gameFramework.network.InputNetStream
import com.corrodinggames.rts.gameFramework.network.OutputNetStream
import com.corrodinggames.rts.gameFramework.network.Packet as GamePacket

/** Extension packet using the native game stream format. */
abstract class Packet {
    abstract val type: Int

    abstract fun readPacket(input: InputNetStream)

    abstract fun writePacket(output: OutputNetStream)

    fun toBytes(): ByteArray {
        val gameOutput = OutputNetStream()
        writePacket(gameOutput)
        return gameOutput.toByteArray()
    }

    /**
     * 转成游戏原生的包，交给游戏的网络引擎发送。
     */
    fun toGamePacket(): GamePacket = GamePacket(type).apply { data = toBytes() }

    companion object {
        /** 读取游戏原生包的类型。 */
        @JvmStatic
        fun typeOf(gamePacket: GamePacket): Int = gamePacket.type
    }
}
