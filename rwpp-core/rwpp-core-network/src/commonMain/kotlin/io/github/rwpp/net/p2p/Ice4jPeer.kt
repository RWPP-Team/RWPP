/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.net.p2p

import com.eclipsesource.json.Json
import java.beans.PropertyChangeListener
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.net.URISyntaxException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.logging.Level
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.ice4j.Transport
import org.ice4j.TransportAddress
import org.ice4j.ice.Agent
import org.ice4j.ice.CandidateType
import org.ice4j.ice.Component
import org.ice4j.ice.IceMediaStream
import org.ice4j.ice.IceProcessingState
import org.ice4j.ice.KeepAliveStrategy
import org.ice4j.ice.RemoteCandidate
import org.ice4j.ice.harvest.StunCandidateHarvester
import org.ice4j.ice.harvest.TurnCandidateHarvester
import org.ice4j.security.LongTermCredential
import kotlin.time.Duration.Companion.milliseconds

suspend fun openIcePeer(controlling: Boolean, turn: TurnAccess? = null): IcePeer =
    openIce4jPeer(controlling, if (turn == null) cloudflareStunAddresses() else emptyList(), turn = turn)

suspend fun openIce4jPeer(
    controlling: Boolean,
    stunAddresses: List<InetAddress>,
    publicCandidatesOnly: Boolean = true,
    turn: TurnAccess? = null,
): IcePeer {
    iceDefaults
    var agent: Agent? = null
    try {
        return withContext(Dispatchers.IO) {
            val ice = (if (turn == null) Agent() else RelayIceAgent()).also { agent = it }
            ice.loggingLevel = Level.WARNING
            ice.setControlling(controlling)
            ice.setUseDynamicPorts(true)
            if (turn == null) {
                for (address in stunAddresses) {
                    ice.addCandidateHarvester(StunCandidateHarvester(TransportAddress(address, 3478, Transport.UDP)))
                }
            } else {
                ice.harvesters.clear()
                val endpoint = parseTurnUdpUri(turn.url)
                val credential = LongTermCredential(turn.username, turn.password)
                for (address in InetAddress.getAllByName(endpoint.host).distinct()) {
                    ice.addCandidateHarvester(TurnCandidateHarvester(TransportAddress(address, endpoint.port, Transport.UDP), credential))
                }
            }
            val stream = ice.createMediaStream("rwpp")
            val component = ice.createComponent(stream, KeepAliveStrategy.SELECTED_ONLY, true)
            val candidateTypes = if (turn == null) directCandidateTypes else relayCandidateTypes
            val ranked = component.localCandidates
                .filter { it.transport == Transport.UDP && it.type in candidateTypes }
                .filter { !publicCandidatesOnly || it.transportAddress.address.isPublicIceAddress() }
                .sortedByDescending { it.priority }
            val preferredMappings = ranked
                .filter { it.type == CandidateType.SERVER_REFLEXIVE_CANDIDATE }
                .distinctBy { it.transportAddress.isIPv6 }
            val candidates = (preferredMappings + ranked).asSequence()
                .distinctBy { it.transportAddress }
                .take(MAX_CANDIDATES)
                .map {
                    val endpoint = it.transportAddress
                    IceCandidate(endpoint.address.hostAddress.substringBefore('%'), endpoint.port, it.priority, it.type.toString())
                }
                .toList()
            if (candidates.isEmpty()) {
                throw IOException(if (turn == null) "ICE did not find an address to advertise" else "TURN did not allocate a relay address")
            }
            Ice4jPeer(ice, stream, component, IceOffer(ice.localUfrag, ice.localPassword, candidates), publicCandidatesOnly, candidateTypes)
        }
    } catch (failure: Throwable) {
        runCatching { agent?.free() }.onFailure(failure::addSuppressed)
        throw failure
    }
}

private class Ice4jPeer(
    private val agent: Agent,
    private val stream: IceMediaStream,
    private val component: Component,
    override val offer: IceOffer,
    private val publicCandidatesOnly: Boolean,
    private val candidateTypes: Set<CandidateType>,
) : IcePeer {
    private val closed = AtomicBoolean()
    private val started = AtomicBoolean()

    override suspend fun nominate(remote: IceOffer): IcePath {
        check(started.compareAndSet(false, true)) { "ICE peer already used" }
        val finished = CompletableDeferred<IceProcessingState>()
        val listener = PropertyChangeListener { event ->
            val state = event.newValue as? IceProcessingState
            if (state != null && state.isOver) finished.complete(state)
        }
        try {
            beginNomination(remote, listener)
            val state = withTimeoutOrNull(NOMINATION_TIMEOUT_MS.milliseconds) { finished.await() }
                ?: throw IOException("ICE connectivity check timed out")
            val pair = component.selectedPair
            if (!state.isEstablished || pair == null || closed.get()) throw IOException("ICE found no path ($state)")
            if (agent is RelayIceAgent &&
                (pair.localCandidate.type !in relayCandidateTypes || pair.remoteCandidate.type !in relayCandidateTypes)
            ) throw IOException("ICE selected a candidate outside the TURN relay")
            return IcePath(component.componentSocket, pair.remoteCandidate.transportAddress)
        } catch (failure: Throwable) {
            runCatching { close() }.onFailure(failure::addSuppressed)
            throw failure
        } finally {
            agent.removeStateChangeListener(listener)
        }
    }

    @Synchronized
    private fun beginNomination(remote: IceOffer, listener: PropertyChangeListener) {
        check(!closed.get()) { "ICE peer already closed" }
        agent.addStateChangeListener(listener)
        stream.remoteUfrag = remote.ufrag
        stream.remotePassword = remote.password
        for ((index, candidate) in remote.candidates.take(MAX_CANDIDATES).withIndex()) {
            val address = literalAddress(candidate.address) ?: continue
            if (publicCandidatesOnly && !address.isPublicIceAddress()) continue
            if (candidate.port !in 1..65_535 || candidate.priority !in 1..MAX_PRIORITY) continue
            val type = candidateTypes.firstOrNull { it.toString() == candidate.type } ?: continue
            val transport = TransportAddress(address, candidate.port, Transport.UDP)
            component.addRemoteCandidate(RemoteCandidate(transport, component, type, index.toString(), candidate.priority, null))
        }
        if (component.remoteCandidateCount == 0) throw IOException("ICE offer contains no usable address")
        agent.startConnectivityEstablishment()
    }

    @Synchronized
    override fun close() {
        if (closed.compareAndSet(false, true)) agent.free()
    }
}

private class RelayIceAgent : Agent() {
    override fun initCheckLists() {
        super.initCheckLists()
        // TURN needs host sockets to authenticate and keep its allocations alive.
        // Keep those sockets open and omit their direct paths from connectivity checks.
        for (stream in streams) {
            stream.checkList.removeIf { it.localCandidate.type !in relayCandidateTypes }
        }
    }

    override fun incomingCheckReceived(
        remoteAddress: TransportAddress,
        localAddress: TransportAddress,
        priority: Long,
        remoteUfrag: String?,
        localUfrag: String?,
        useCandidate: Boolean,
    ): Boolean {
        if (findLocalCandidate(localAddress)?.type !in relayCandidateTypes ||
            findRemoteCandidate(remoteAddress)?.type !in relayCandidateTypes
        ) return false
        return super.incomingCheckReceived(remoteAddress, localAddress, priority, remoteUfrag, localUfrag, useCandidate)
    }
}

data class TurnUdpEndpoint(val host: String, val port: Int)

fun parseTurnUdpUri(url: String): TurnUdpEndpoint {
    try {
        val uri = URI(url)
        if (!uri.scheme.equals("turn", ignoreCase = true) || !uri.isOpaque || uri.rawFragment != null) {
            throw IOException("Expected a TURN UDP URL")
        }
        val endpoint = uri.rawSchemeSpecificPart
        if ('?' in endpoint && endpoint.substringAfter('?') != "transport=udp") {
            throw IOException("Only TURN over UDP is supported")
        }
        val server = URI("udp://" + endpoint.substringBefore('?'))
        val host = server.host?.removeSurrounding("[", "]")
        val port = if (server.port == -1) 3478 else server.port
        if (host.isNullOrEmpty() || server.rawUserInfo != null || !server.rawPath.isNullOrEmpty() ||
            server.rawAuthority.endsWith(':') || port !in 1..65_535
        ) throw IOException("Invalid TURN server address")
        return TurnUdpEndpoint(host, port)
    } catch (failure: URISyntaxException) {
        throw IOException("Invalid TURN server URL")
    }
}

private const val MAX_CANDIDATES = 8
private const val MAX_PRIORITY = 0xffff_ffffL
private const val NOMINATION_TIMEOUT_MS = 12_000L
private const val STUN_HOST = "stun.cloudflare.com"
private const val DNS_ENDPOINT = "https://1.1.1.1/dns-query"
private val iceDefaults by lazy {
    System.setProperty("ice4j.harvest.mapping.aws.enabled", "false")
    Unit
}
private val directCandidateTypes = setOf(CandidateType.HOST_CANDIDATE, CandidateType.SERVER_REFLEXIVE_CANDIDATE)
private val relayCandidateTypes = setOf(CandidateType.RELAYED_CANDIDATE)
private val dnsClient by lazy { OkHttpClient.Builder().callTimeout(3, TimeUnit.SECONDS).build() }

private suspend fun cloudflareStunAddresses(): List<InetAddress> = coroutineScope {
    // A DNS proxy can replace the system STUN answers with unroutable addresses.
    listOf(1, 28).map { type ->
        async(Dispatchers.IO) {
            runInterruptible {
                val request = Request.Builder().url("$DNS_ENDPOINT?name=$STUN_HOST&type=$type")
                    .header("Accept", "application/dns-json").build()
                try {
                    dnsClient.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) return@use emptyList()
                        val body = response.peekBody(8_192).string()
                        val result = runCatching { Json.parse(body).asObject() }.getOrNull() ?: return@use emptyList()
                        if (result.getInt("Status", -1) != 0) return@use emptyList()
                        result.get("Answer")?.takeIf { it.isArray }?.asArray()?.mapNotNull { value ->
                            val record = value.takeIf { it.isObject }?.asObject() ?: return@mapNotNull null
                            if (record.getInt("type", 0) != type) return@mapNotNull null
                            literalAddress(record.getString("data", ""))?.takeIf { it.isPublicIceAddress() }
                        }.orEmpty()
                    }
                } catch (_: IOException) {
                    emptyList()
                }
            }
        }
    }.awaitAll().flatten().distinct()
}

private val ipv4Literal = Regex("""(?:[0-9]{1,3}\.){3}[0-9]{1,3}""")
private val ipv6Literal = Regex("[0-9A-Fa-f:.]{2,45}")

fun literalAddress(value: String): InetAddress? {
    if (value.length !in 2..45) return null
    if (':' in value) {
        if (!ipv6Literal.matches(value)) return null
    } else if (!ipv4Literal.matches(value)) return null
    return try {
        InetAddress.getByName(value)
    } catch (_: UnknownHostException) {
        null
    }
}

fun InetAddress.isPublicIceAddress(): Boolean {
    if (isAnyLocalAddress || isLoopbackAddress || isLinkLocalAddress || isSiteLocalAddress || isMulticastAddress) return false
    val bytes = address.map { it.toInt() and 255 }
    val (a, b, c, d) = bytes
    return when (this) {
        is Inet4Address -> when (a) {
            0 -> false
            100 -> b !in 64..127
            192 -> !(b == 0 && c in setOf(0, 2) || b == 88 && c == 99)
            198 -> !(b in 18..19 || b == 51 && c == 100)
            203 -> !(b == 0 && c == 113)
            else -> a < 224
        }
        is Inet6Address -> a in 0x20..0x3f &&
            !(a == 0x20 && b == 0x01 && (c == 0x0d && d == 0xb8 || c < 2)) &&
            !(a == 0x3f && b == 0xff)
        else -> false
    }
}
