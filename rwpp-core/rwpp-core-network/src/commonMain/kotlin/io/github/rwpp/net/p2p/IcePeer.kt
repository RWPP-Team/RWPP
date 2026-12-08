/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.net.p2p

import java.io.Closeable
import java.net.DatagramSocket
import java.net.InetSocketAddress

data class IceCandidate(val address: String, val port: Int, val priority: Long, val type: String)
data class IceOffer(val ufrag: String, val password: String, val candidates: List<IceCandidate>)
data class IcePath(val socket: DatagramSocket, val remote: InetSocketAddress)
class TurnAccess(val url: String, val username: String, val password: String)

interface IcePeer : Closeable {
    val offer: IceOffer
    suspend fun nominate(remote: IceOffer): IcePath
}

