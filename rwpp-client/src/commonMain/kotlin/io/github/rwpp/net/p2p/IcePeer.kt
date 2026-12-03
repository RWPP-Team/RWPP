package io.github.rwpp.net.p2p

import java.io.Closeable
import java.net.DatagramSocket
import java.net.InetSocketAddress

internal data class IceCandidate(val address: String, val port: Int, val priority: Long, val type: String)
internal data class IceOffer(val ufrag: String, val password: String, val candidates: List<IceCandidate>)
internal data class IcePath(val socket: DatagramSocket, val remote: InetSocketAddress)
internal class TurnAccess(val url: String, val username: String, val password: String)

internal interface IcePeer : Closeable {
    val offer: IceOffer
    suspend fun nominate(remote: IceOffer): IcePath
}

