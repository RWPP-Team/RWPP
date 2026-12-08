/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.net

import io.github.rwpp.game.room.isPublicRoomAddress

import com.eclipsesource.json.Json
import com.eclipsesource.json.JsonObject
import io.github.rwpp.api.config.ServerConfig
import io.github.rwpp.api.config.ServerType
import io.github.rwpp.api.net.HostedRoomSnapshot
import io.github.rwpp.api.net.isRcnRoomCode
import io.github.rwpp.api.net.RoomDescription
import io.github.rwpp.api.net.RoomListProtocol
import io.github.rwpp.api.net.RoomListUpdate
import io.github.rwpp.api.net.RoomPublicationStatus
import io.github.rwpp.api.net.formatServerEndpoint
import io.github.rwpp.net.p2p.GuestGameTunnel
import io.github.rwpp.net.p2p.RoomP2p
import io.github.rwpp.net.p2p.p2pRoomId
import io.github.rwpp.net.p2p.isPublicIceAddress
import io.github.rwpp.net.p2p.literalAddress
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.Proxy
import java.net.UnknownHostException
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds

object Ipv6RoomDirectory : RoomListProtocol {
    const val PROVIDER = "rwppIpv6LiveList"
    private const val HOST = "ipv6.rwpp-team.top"
    private const val BASE = "wss://$HOST/api/v1/ipv6/"
    private const val REFRESH_MS = 15_000L
    private const val HEARTBEAT_MS = 30_000L
    private const val INITIAL_RETRY_MS = 5_000L
    private const val MAX_RETRY_MS = 60_000L
    private const val MAX_ROOMS = 48

    fun config() = ServerConfig(BASE + "watch", "RWPP 列表", ServerType.RoomList,
        editable = false, customRoomListProvider = PROVIDER)

    fun matches(config: ServerConfig?) = config?.type == ServerType.RoomList && config.customRoomListProvider == PROVIDER

    suspend fun openPeer(client: OkHttpClient, room: RoomDescription): GuestGameTunnel? {
        if (!p2pRoomId.matches(room.uuid) || room.customIp?.let(::isRcnRoomCode) == true) return null
        return RoomP2p.openGuest(client, BASE + "peer?room=" + room.uuid)
    }

    fun isPublishedRoom(room: RoomDescription, published: RoomPublicationStatus.Published?): Boolean {
        if (published == null) return false
        val endpoint = published.endpoint
        if (endpoint == room.addressProvider()) return true
        // The directory may compress the address differently in the watch stream and the acknowledgement.
        if (!endpoint.startsWith('[') || endpoint.substringAfterLast(':').toLongOrNull() != room.port) return false
        val host = endpoint.substringAfter('[').substringBefore(']')
        return runCatching {
            publicIpv6(host) && publicIpv6(room.netWorkAddress) &&
                InetAddress.getByName(host) == InetAddress.getByName(room.netWorkAddress)
        }.getOrDefault(false)
    }

    private sealed interface Status {
        data object Connecting : Status
        data object Paused : Status
        data object Retry : Status
        data object Limited : Status
        data object NoPublicAddress : Status
        data object DnsUnavailable : Status
        data object ConnectionUnavailable : Status
        data object SourceAddressRejected : Status
        data object RegistrationRejected : Status
        data class Listed(val rooms: List<RoomDescription>) : Status
        data class Published(val endpoint: String) : Status
    }

    override fun watch(client: OkHttpClient): Flow<RoomListUpdate> = watch(client, BASE + "watch")

    fun watch(client: OkHttpClient, url: String): Flow<RoomListUpdate> = connect(client, url, null).mapNotNull {
        when (it) {
            is Status.Listed -> RoomListUpdate.Listed(it.rooms)
            Status.Connecting -> RoomListUpdate.Connecting
            Status.Limited -> RoomListUpdate.Limited
            else -> RoomListUpdate.Retrying
        }
    }

    override fun publish(client: OkHttpClient, room: suspend () -> HostedRoomSnapshot?): Flow<RoomPublicationStatus> =
        publish(client, BASE + "host", room)

    override fun publishRelay(client: OkHttpClient, room: suspend () -> HostedRoomSnapshot?): Flow<RoomPublicationStatus> =
        publish(client, BASE + "host?transport=rcn", room)

    fun publish(client: OkHttpClient, url: String, room: suspend () -> HostedRoomSnapshot?): Flow<RoomPublicationStatus> =
        connect(client, url, room).mapNotNull {
            when (it) {
                is Status.Published -> RoomPublicationStatus.Published(it.endpoint)
                Status.Connecting -> RoomPublicationStatus.Connecting
                Status.Paused -> RoomPublicationStatus.Paused
                Status.Limited -> RoomPublicationStatus.Limited
                Status.NoPublicAddress -> RoomPublicationStatus.NoPublicIpv6
                Status.DnsUnavailable -> RoomPublicationStatus.Ipv6DnsUnavailable
                Status.ConnectionUnavailable -> RoomPublicationStatus.Ipv6ConnectionUnavailable
                Status.SourceAddressRejected -> RoomPublicationStatus.SourceAddressRejected
                Status.RegistrationRejected -> RoomPublicationStatus.RegistrationRejected
                Status.Retry -> RoomPublicationStatus.Retrying
                is Status.Listed -> null
            }
        }

    private class JoinFailure(val status: Status, val retryMs: Long = 0) : IOException()

    private fun connect(client: OkHttpClient, url: String, room: (suspend () -> HostedRoomSnapshot?)?): Flow<Status> = flow {
        val builder = client.newBuilder().pingInterval(25, TimeUnit.SECONDS)
        if (room != null && url == BASE + "host") {
            builder.proxy(Proxy.NO_PROXY).dns(publicationDns(client))
        }
        val socketClient = builder.build()
        var backoff = INITIAL_RETRY_MS
        emit(Status.Connecting)
        while (currentCoroutineContext().isActive) {
            if (room != null && room() == null) {
                emit(Status.Paused)
                delay(1_000.milliseconds)
                backoff = INITIAL_RETRY_MS
                continue
            }
            var minimumDelay = 0L
            var disconnect: Status = Status.Retry
            session(socketClient, url, room).catch { failure ->
                if (failure is JoinFailure) {
                    minimumDelay = failure.retryMs
                    disconnect = failure.status
                } else if (room != null) {
                    minimumDelay = MAX_RETRY_MS
                    disconnect = when {
                        hasNetworkInterface() == false -> Status.NoPublicAddress
                        failure is UnknownHostException -> Status.DnsUnavailable
                        else -> Status.ConnectionUnavailable
                    }
                }
            }.collect { event ->
                backoff = INITIAL_RETRY_MS
                emit(event)
            }
            if (room != null && room() == null) continue
            emit(disconnect)
            delay((maxOf(backoff, minimumDelay) + Random.nextLong(0, 1_000)).milliseconds)
            backoff = (backoff * 2).coerceAtMost(MAX_RETRY_MS)
        }
    }

    private fun session(client: OkHttpClient, url: String, room: (suspend () -> HostedRoomSnapshot?)?): Flow<Status> = callbackFlow {
        val opened = AtomicBoolean()
        var sender: Job? = null
        var p2pEnabled = false
        val request = Request.Builder().url(url).build()
        val socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                opened.set(true)
                if (room == null) return
                sender = launch {
                    var last: HostedRoomSnapshot? = null
                    var sinceSent = HEARTBEAT_MS
                    while (isActive) {
                        val current = room() ?: run {
                            channel.close()
                            return@launch
                        }
                        if (current != last || sinceSent >= HEARTBEAT_MS) {
                            if (!webSocket.send(current.toMessage())) {
                                channel.close(IOException("IPv6 room socket is closed"))
                                return@launch
                            }
                            last = current
                            sinceSent = 0
                        }
                        delay(REFRESH_MS.milliseconds)
                        sinceSent += REFRESH_MS
                    }
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (text.length > 32_768) {
                    channel.close(IOException("Oversized IPv6 room response"))
                    return
                }
                val message = runCatching { Json.parse(text).asObject() }.getOrNull() ?: return
                if (room == null) {
                    parseList(message)?.let { trySend(Status.Listed(it)) }
                } else when (message.get("type")?.takeIf { it.isString }?.asString()) {
                    "published" -> {
                        val endpoint = message.get("endpoint")?.takeIf { it.isString }?.asString() ?: return
                        trySend(Status.Published(endpoint))
                        if (!p2pEnabled &&
                            message.get("p2pProtocol")?.takeIf { it.isNumber }?.toString() == "1"
                        ) {
                            p2pEnabled = webSocket.send("""{"type":"p2p-ready","relayProtocol":1}""")
                        }
                    }
                    "p2p-offer" -> if (p2pEnabled) launch { RoomP2p.acceptOffer(webSocket, message, room) }
                    else -> Unit
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                channel.close()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                channel.close()
            }

            override fun onFailure(webSocket: WebSocket, failure: Throwable, response: Response?) {
                val retryMs = (response?.header("Retry-After")?.toLongOrNull() ?: 0L).coerceIn(0, 86_400) * 1_000
                val reason = when (response?.code) {
                    403 -> if (room == null) failure else {
                        val error = runCatching { Json.parse(response.peekBody(512).string()).asObject().getString("error", "") }.getOrNull()
                        val status = if (error == "public_ipv6_required" || error == "public_address_required") {
                            Status.SourceAddressRejected
                        } else Status.RegistrationRejected
                        JoinFailure(status, MAX_RETRY_MS)
                    }
                    429, 503 -> JoinFailure(Status.Limited, retryMs.coerceAtLeast(30_000))
                    else -> failure
                }
                response?.close()
                channel.close(reason)
            }
        })
        awaitClose {
            sender?.cancel()
            if (opened.get()) socket.close(1000, null) else socket.cancel()
        }
    }

    private fun HostedRoomSnapshot.toMessage(): String = Json.`object`().add("type", "room")
        .apply { if (relayRoom == null) add("port", port) else add("relayRoom", relayRoom) }
        .add("version", version).add("name", name.forDirectory(48).ifEmpty { "RWPP" }).add("map", map.forDirectory(96))
        .add("players", players).add("maxPlayers", maxPlayers).add("password", password).toString()

    private fun String.forDirectory(limit: Int): String =
        substring(0, offsetByCodePoints(0, minOf(limit, codePointCount(0, length)))).trim()

    private fun hasPublicInterface(): Boolean? = runCatching {
        NetworkInterface.getNetworkInterfaces()?.asSequence()?.filter { it.isUp && !it.isLoopback }
            ?.flatMap { it.inetAddresses.asSequence() }?.filterIsInstance<Inet6Address>()
            ?.any { publicIpv6(it.hostAddress.orEmpty().substringBefore('%')) } ?: false
    }.getOrNull()

    private fun hasNetworkInterface(): Boolean? = runCatching {
        NetworkInterface.getNetworkInterfaces()?.asSequence()?.any { it.isUp && !it.isLoopback } ?: false
    }.getOrNull()

    private fun publicationDns(client: OkHttpClient): Dns {
        val windowsResolver by lazy { windowsDnsClient(client) }
        return Dns { host ->
            val system = runCatching { client.dns.lookup(host) }.getOrDefault(emptyList())
            val ipv6 = system.filterIsInstance<Inet6Address>().ifEmpty {
                if (host == HOST && hasPublicInterface() != false) {
                    // A literal endpoint can resolve the directory when the local resolver filters AAAA.
                    publicDnsAnswers(client, "https://1.1.1.1/dns-query") { windowsResolver }.ifEmpty {
                        publicDnsAnswers(client, "https://cloudflare-dns.com/dns-query") { windowsResolver }
                    }
                } else emptyList()
            }
            (ipv6 + system.filterIsInstance<Inet4Address>()).ifEmpty { throw UnknownHostException(host) }
        }
    }

    private fun windowsDnsClient(client: OkHttpClient): OkHttpClient? {
        if (!System.getProperty("os.name", "").startsWith("Windows", ignoreCase = true)) return null
        return runCatching {
            val roots = KeyStore.getInstance("Windows-ROOT").apply { load(null, null) }
            val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(roots) }
            val manager = factory.trustManagers.filterIsInstance<X509TrustManager>().single()
            val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(manager), null) }
            client.newBuilder().sslSocketFactory(context.socketFactory, manager).build()
        }.getOrNull()
    }

    private fun publicDnsAnswers(
        client: OkHttpClient, resolver: String, windowsResolver: () -> OkHttpClient?,
    ): List<Inet6Address> {
        val request = Request.Builder().url("$resolver?name=$HOST&type=AAAA")
            .header("Accept", "application/dns-json").build()
        return try {
            readDnsAnswers(client, request)
        } catch (_: SSLHandshakeException) {
            // Some Windows networks install a TLS inspection root in the OS store only.
            val fallback = windowsResolver() ?: return emptyList()
            runCatching { readDnsAnswers(fallback, request) }.getOrDefault(emptyList())
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun readDnsAnswers(client: OkHttpClient, request: Request): List<Inet6Address> {
        val lookup = client.newCall(request)
        lookup.timeout().timeout(4, TimeUnit.SECONDS)
        return lookup.execute().use { response ->
            if (!response.isSuccessful) return@use emptyList()
            val result = Json.parse(response.peekBody(8_192).string()).asObject()
            if (result.getInt("Status", -1) != 0) return@use emptyList()
            result.get("Answer")?.takeIf { it.isArray }?.asArray()?.mapNotNull { value ->
                val record = value.takeIf { it.isObject }?.asObject() ?: return@mapNotNull null
                val address = record.getString("data", "")
                if (record.getInt("type", 0) == 28 && runCatching { publicIpv6(address) }.getOrDefault(false)) {
                    InetAddress.getByName(address) as Inet6Address
                } else null
            }.orEmpty()
        }
    }

    fun parseList(message: JsonObject): List<RoomDescription>? {
        if (message.get("type")?.takeIf { it.isString }?.asString() != "rooms") return null
        val rooms = message.get("rooms")?.takeIf { it.isArray }?.asArray() ?: return null
        if (rooms.size() > MAX_ROOMS) return null
        return rooms.mapNotNull { item ->
            if (!item.isObject) return@mapNotNull null
            runCatching {
                val entry = item.asObject()
                val id = entry.getString("id", "")
                val ipv6 = entry.getString("ipv6", "")
                val ipv4 = entry.getString("ipv4", "")
                val host = ipv6.takeIf(::publicIpv6) ?: ipv4.takeIf(::publicIpv4).orEmpty()
                val relay = entry.getString("relayRoom", "")
                val port = entry.getInt("port", 0)
                val name = entry.getString("name", "")
                val players = entry.getInt("players", 0)
                val maxPlayers = entry.getInt("maxPlayers", 0)
                val version = entry.getInt("version", 0)
                if (id.isBlank() || id.length > 64 || name.isBlank() || players !in 1..maxPlayers || maxPlayers > 100 || version <= 0 ||
                    (if (relay.isEmpty()) port !in 1..65535 || host.isEmpty() else !isRcnRoomCode(relay))
                ) return@runCatching null
                val map = entry.getString("map", "")
                RoomDescription(uuid = id, creator = name, roomOwner = name, gameVersion = version,
                    netWorkAddress = host, port = port.toLong(), isOpen = true,
                    requiredPassword = entry.getBoolean("password", false), mapName = map, displayMapName = map,
                    status = if (relay.isEmpty()) "battleroom" else "RCN", version = "RWPP",
                    playerCurrentCount = players, playerMaxCount = maxPlayers,
                    customIp = relay.ifEmpty { formatServerEndpoint(host, port) })
            }.getOrNull()
        }.distinctBy(RoomDescription::uuid)
    }


    private fun publicIpv6(host: String): Boolean {
        if (':' !in host || host.length > 39 || host.any { it !in "0123456789abcdefABCDEF:" }) return false
        return (literalAddress(host) as? Inet6Address)?.isPublicRoomAddress() == true
    }

    private fun publicIpv4(host: String): Boolean {
        val address = literalAddress(host) as? Inet4Address ?: return false
        return host == address.hostAddress && address.isPublicIceAddress()
    }
}
