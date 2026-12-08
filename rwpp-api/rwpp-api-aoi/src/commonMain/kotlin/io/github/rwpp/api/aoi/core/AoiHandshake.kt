/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

package io.github.rwpp.api.aoi.core

import io.github.rwpp.api.net.transport.HandshakeProtocol

// 会话安全由 RWPP API 的传输层实现。这里只保留 AOI 自己的线协议参数与转发入口，
// 使兴趣同步一侧的代码不必知道密钥交换的细节。
typealias PlayerCredential = io.github.rwpp.api.net.transport.PlayerCredential
typealias ServerHandshake = io.github.rwpp.api.net.transport.ServerHandshake
typealias SecureChannel = io.github.rwpp.api.net.transport.SecureChannel

/** AOI 线协议参数：魔数、版本、HKDF 用途标签与单条明文上限。 */
val AOI_PROTOCOL = HandshakeProtocol(
    magic = 0x5645494c,
    version = 12,
    sessionLabel = "aoi-veil/v12/session",
    maximumPlaintext = WireCodec.MAX_PLAINTEXT,
)

/**
 * AOI 的握手入口。
 *
 * KCP 只提供可靠性；这一层提供身份验证、保密与防重放。实现位于 RWPP API 的传输层，这里固定 AOI 的协议参数。
 */
object Handshake {
    const val MAGIC = 0x5645494c
    const val VERSION: Byte = 12

    /** 客户端一侧的握手状态。 */
    class Client(credential: PlayerCredential) {
        private val delegate = io.github.rwpp.api.net.transport.Handshake.Client(AOI_PROTOCOL, credential)

        /** 首帧：玩家号加客户端随机数，附 HMAC。 */
        val login: ByteArray get() = delegate.login

        /** 校验收到的欢迎帧并派生会话密钥。 */
        fun finish(welcome: ByteArray): SecureChannel = delegate.finish(welcome)
    }

    /**
     * 服务端一侧的握手。
     *
     * @param lookup 按玩家号找回凭据；未知玩家返回 null
     */
    fun accept(login: ByteArray, lookup: (Int) -> PlayerCredential?): ServerHandshake =
        io.github.rwpp.api.net.transport.Handshake.accept(AOI_PROTOCOL, login, lookup)

    /** 从双方公钥交换得到的共享密钥派生会话通道。 */
    internal fun derive(
        key: ByteArray,
        client: ByteArray,
        serverNonce: ByteArray,
        server: Boolean,
    ): SecureChannel = io.github.rwpp.api.net.transport.Handshake.derive(AOI_PROTOCOL, key, client, serverNonce, server)
}
