/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("BlockingMethodInNonBlockingContext", "UNUSED_PARAMETER", "unused")
// Blocking socket and file I/O here runs on dedicated Dispatchers.IO workers.

package io.github.rwpp.net.p2p

import com.eclipsesource.json.Json
import com.eclipsesource.json.JsonObject
import io.github.rwpp.api.logging.logger
import io.github.rwpp.api.net.HostedRoomSnapshot
import io.github.rwpp.api.net.formatServerEndpoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import kotlin.time.Duration.Companion.milliseconds

private const val SIGNAL_TIMEOUT_MS = 15_000L
private const val ICE_TIMEOUT_MS = 9_000L
private const val LOCAL_ACCEPT_TIMEOUT_MS = 12_000
private const val MAX_ICE_CANDIDATES = 8
private val iceFields = Regex("[a-zA-Z0-9+/_-]+")
val p2pRoomId = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")

class GuestGameTunnel(
    private val listener: ServerSocket,
    private val peer: IcePeer,
    private val job: Job,
    val viaRelay: Boolean,
) : Closeable {
    val endpoint: String = formatServerEndpoint(listener.inetAddress.hostAddress, listener.localPort)

    override fun close() {
        job.cancel()
        runCatching { listener.close() }
        peer.close()
    }
}

object RoomP2p {
    // The game socket owns the lifetime of each tunnel once ICE succeeds. A room is
    // normally taken off the listing at match start while its players stay connected.
    private val tunnels = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val hostSlots = Semaphore(8)
    private val loopback = InetAddress.getLoopbackAddress()

    suspend fun acceptOffer(
        socket: WebSocket,
        message: JsonObject,
        room: suspend () -> HostedRoomSnapshot?,
    ) {
        val peerId = message.get("peer")?.takeIf { it.isString }?.asString()
            ?.takeIf(p2pRoomId::matches) ?: return
        val relay = message.getString("mode", "direct") == "relay"
        val turn = if (relay) parseTurnAccess(message) ?: return else null
        val remote = parseIceOffer(message.get("ice")?.takeIf { it.isObject }?.asObject(), relay) ?: return
        if (!hostSlots.tryAcquire()) return
        var handedOff = false
        var ice: IcePeer? = null
        try {
            val initial = room()?.takeIf { it.players < it.maxPlayers } ?: return
            val peer = openIcePeer(controlling = false, turn = turn)
            ice = peer
            if (!socket.send(iceMessage("p2p-answer", peer.offer).add("peer", peerId).toString())) return
            val path = withTimeoutOrNull(ICE_TIMEOUT_MS.milliseconds) { peer.nominate(remote) } ?: return
            val current = room()?.takeIf { it.port == initial.port && it.players < it.maxPlayers } ?: return
            val key = tunnelKey(peer.offer, remote)
            tunnels.launch {
                try {
                    Socket(Proxy.NO_PROXY).use { game ->
                        game.connect(InetSocketAddress(loopback, current.port), 1_500)
                        connectGameTunnel(path, game, host = true, sharedKey = key)
                    }
                } catch (failure: IOException) {
                    logger().debug("RWPP host P2P tunnel ended: {}", failure.javaClass.simpleName)
                } finally {
                    peer.close()
                    hostSlots.release()
                }
            }
            handedOff = true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            logger().debug("RWPP host P2P negotiation failed: {}", failure.javaClass.simpleName)
        } finally {
            if (!handedOff) {
                ice?.close()
                hostSlots.release()
            }
        }
    }

    suspend fun openGuest(client: OkHttpClient, url: String): GuestGameTunnel? {
        for (relay in listOf(false, true)) {
            try {
                val target = if (relay) "$url&mode=relay" else url
                tryGuest(client, target, relay)?.let { return it }
            } catch (_: DirectoryRefusal) {
                return null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                logger().debug("RWPP guest ICE negotiation failed (relay={}): {}", relay, failure.javaClass.simpleName)
            }
        }
        return null
    }

    private suspend fun tryGuest(client: OkHttpClient, url: String, relay: Boolean): GuestGameTunnel? {
        var pending: IcePeer? = null
        var listener: ServerSocket? = null
        var handedOff = false
        try {
            val remote = exchangeOffer(client, url, relay) { turn ->
                val ice = openIcePeer(controlling = true, turn = turn)
                pending = ice
                ice.offer
            } ?: return null
            val peer = checkNotNull(pending)
            val offer = peer.offer
            val path = withTimeoutOrNull(ICE_TIMEOUT_MS.milliseconds) { peer.nominate(remote) } ?: return null
            val local = ServerSocket().also { listener = it }
            withContext(Dispatchers.IO) {
                local.bind(InetSocketAddress(loopback, 0), 1)
                local.soTimeout = LOCAL_ACCEPT_TIMEOUT_MS
            }
            val key = tunnelKey(remote, offer)
            val job = tunnels.launch {
                try {
                    local.accept().use { game ->
                        local.close()
                        connectGameTunnel(path, game, host = false, sharedKey = key)
                    }
                } catch (failure: IOException) {
                    logger().debug("RWPP guest P2P tunnel ended: {}", failure.javaClass.simpleName)
                } finally {
                    local.close()
                    peer.close()
                }
            }
            val result = GuestGameTunnel(local, peer, job, viaRelay = relay)
            handedOff = true
            return result
        } finally {
            if (!handedOff) {
                listener?.close()
                pending?.close()
            }
        }
    }

    private class DirectoryRefusal : IOException()

    private suspend fun exchangeOffer(
        client: OkHttpClient,
        url: String,
        relay: Boolean,
        localOffer: suspend (TurnAccess?) -> IceOffer,
    ): IceOffer? {
        val ready = CompletableDeferred<TurnAccess?>()
        val answer = CompletableDeferred<IceOffer?>()
        fun finish() {
            ready.complete(null)
            answer.complete(null)
        }
        val socket = client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!relay) ready.complete(null)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (text.length > 4_096) {
                    finish()
                    return
                }
                val message = runCatching { Json.parse(text).asObject() }.getOrNull() ?: return finish()
                when (message.get("type")?.takeIf { it.isString }?.asString()) {
                    "relay-ready" -> if (relay) ready.complete(parseTurnAccess(message))
                    "answer" -> answer.complete(parseIceOffer(message.get("ice")?.takeIf { it.isObject }?.asObject(), relay))
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                finish()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                finish()
            }

            override fun onFailure(webSocket: WebSocket, failure: Throwable, response: Response?) {
                // The same room and admission limits apply to both routes. A failed
                // UDP check or an ordinary signaling transport error can still try TURN.
                when (response?.code) {
                    401, 403, 404, 410, 426, 429 -> ready.completeExceptionally(DirectoryRefusal())
                }
                response?.close()
                finish()
            }
        })
        try {
            val sent = withTimeoutOrNull(SIGNAL_TIMEOUT_MS.milliseconds) {
                val turn = ready.await()
                if ((relay && turn == null) || answer.isCompleted) return@withTimeoutOrNull false
                socket.send(iceMessage("offer", localOffer(turn)).toString())
            }
            if (sent != true) return null
            return withTimeoutOrNull(SIGNAL_TIMEOUT_MS.milliseconds) { answer.await() }
        } finally {
            socket.cancel()
        }
    }
}

fun iceMessage(type: String, offer: IceOffer): JsonObject {
    val candidates = Json.array()
    for ((address, port, priority, type) in offer.candidates.take(MAX_ICE_CANDIDATES)) {
        candidates.add(Json.`object`().add("address", address).add("port", port)
            .add("priority", priority).add("type", type))
    }
    return Json.`object`().add("type", type).add("ice", Json.`object`()
        .add("ufrag", offer.ufrag).add("password", offer.password).add("candidates", candidates))
}

private fun parseTurnAccess(message: JsonObject): TurnAccess? = runCatching {
    val turn = message.get("turn")?.asObject() ?: return null
    val url = turn.getString("url", "")
    val user = turn.getString("username", "")
    val password = turn.getString("password", "")
    if (!url.startsWith("turn:") || url.length > 320 || user.length !in 1..128 || password.length !in 1..128) return null
    TurnAccess(url, user, password)
}.getOrNull()

fun parseIceOffer(offer: JsonObject?, relay: Boolean = false): IceOffer? = runCatching {
    if (offer == null) return null
    val name = offer.getString("ufrag", "")
    val password = offer.getString("password", "")
    if (name.length !in 4..256 || password.length !in 22..256 ||
        !iceFields.matches(name) || !iceFields.matches(password)) return null
    val values = offer.get("candidates")?.asArray() ?: return null
    if (values.size() !in 1..MAX_ICE_CANDIDATES) return null
    val candidates = values.map { value ->
        val item = value.asObject()
        val address = item.getString("address", "")
        val port = item.getInt("port", 0)
        val priority = item.getLong("priority", 0)
        val type = item.getString("type", "")
        if (address.length !in 2..39 || !address.all { it == '.' || it == ':' || it.lowercaseChar() in "0123456789abcdef" } ||
            (':' !in address && '.' !in address) || port !in 1..65535 || priority !in 1..Int.MAX_VALUE.toLong() ||
            (if (relay) type != "relay" else type != "host" && type != "srflx")) return null
        IceCandidate(address, port, priority, type)
    }.distinctBy { it.address to it.port }
    IceOffer(name, password, candidates)
}.getOrNull()

private fun tunnelKey(host: IceOffer, guest: IceOffer): ByteArray = MessageDigest.getInstance("SHA-256")
    .digest("RWPP ICE KCP v1:${host.password}:${guest.password}".toByteArray(Charsets.US_ASCII))
