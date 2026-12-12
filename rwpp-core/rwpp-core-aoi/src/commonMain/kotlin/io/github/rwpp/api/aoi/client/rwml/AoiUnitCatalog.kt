/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.aoi.client.rwml

import com.corrodinggames.rts.game.units.custom.CustomUnitMetadata
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.network.Connection
import com.corrodinggames.rts.gameFramework.network.NetworkEngine
import io.github.rwpp.api.aoi.api.i18n.AoiText
import io.github.rwpp.api.aoi.rwml.StockTypes
import io.github.rwpp.api.appKoin
import io.github.rwpp.api.coroutines.GameScope
import io.github.rwpp.api.event.EventOwner
import io.github.rwpp.api.event.GlobalEventChannel
import io.github.rwpp.api.event.events.DisconnectEvent
import io.github.rwpp.api.event.events.RoomReturnedEvent
import io.github.rwpp.api.game.Game
import io.github.rwpp.api.game.impl.RwppRoomProtocol
import io.github.rwpp.api.net.Net
import io.github.rwpp.api.net.PacketDirection
import io.github.rwpp.api.net.PayloadCodec
import io.github.rwpp.api.net.PayloadKey
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.milliseconds

/** Match the native unit definitions before enabling any mod unit in the hybrid simulation. */
internal object AoiUnitCatalog {
    const val DIGEST_BYTES = 32
    private const val OFFER_RETRY_NANOS = 2_000_000_000L
    private val codec = object : PayloadCodec<ByteArray> {
        override fun encode(value: ByteArray) = value
        override fun decode(payload: ByteArray) = payload
    }
    private val offer = PayloadKey("rwpp:aoi-mod-catalog", 1, PacketDirection.SERVER_TO_CLIENT, codec, DIGEST_BYTES)
    private val ack = PayloadKey("rwpp:aoi-mod-catalog-ack", 1, PacketDirection.CLIENT_TO_SERVER, codec, DIGEST_BYTES + 1)

    private class Host(val catalog: StockTypes.ModCatalog) {
        val offeredAtNanos = ConcurrentHashMap<Connection, Long>()
        val decisions = ConcurrentHashMap<Connection, Boolean>()
    }
    private data class Guest(val peer: Connection, val catalog: StockTypes.ModCatalog)

    private lateinit var net: Net
    @Volatile private var host: Host? = null
    @Volatile private var guest: Guest? = null

    fun install(owner: EventOwner) {
        net = appKoin.get()
        net.payloadRegistry.register(owner, offer, ::receiveOffer)
        net.payloadRegistry.register(owner, ack, ::receiveAck)
        GlobalEventChannel.filter(DisconnectEvent::class).subscribeAlways(owner) { clear() }
        GlobalEventChannel.filter(RoomReturnedEvent::class).subscribeAlways(owner) { clear() }
    }

    fun hasMods(network: NetworkEngine) = network.modsEnabled && StockTypes.currentMods().isNotEmpty()

    suspend fun prepare(network: NetworkEngine) {
        clearHost()
        if (!network.modsEnabled || !aoiEnabled()) return
        val catalog = StockTypes.catalog(StockTypes.currentMods()) ?: return
        host = Host(catalog)
        withTimeout(20_000.milliseconds) {
            while (!ready(network, null, failIfUnsupported = true)) {
                check(network.networked && network.isServer && aoiEnabled())
                delay(50.milliseconds)
            }
        }
    }

    fun ready(network: NetworkEngine, peer: Connection?, failIfUnsupported: Boolean = false): Boolean {
        val checking = host ?: return !hasMods(network)
        return if (peer != null) readyOrOffer(network, checking, peer, failIfUnsupported)
        else network.connections.filterIsInstance<Connection>().filter { it.connected && it.player != null }
            .map { readyOrOffer(network, checking, it, failIfUnsupported) }.all { it }
    }

    fun activateHost(network: NetworkEngine) {
        val prepared = host?.catalog
        val current = if (network.modsEnabled) StockTypes.currentMods() else emptyList()
        check(if (prepared == null) current.isEmpty() else
            current.size == prepared.byType.size && current.all { prepared.definition(it) != null }
        ) { AoiText.text("veil.nativeRoom.modCatalogChanged") }
        StockTypes.agreedMods = prepared
    }

    fun hostDigest() = host?.catalog?.digest ?: byteArrayOf()

    fun activateGuest(peer: Connection, digest: ByteArray): Boolean {
        val matched = guest?.takeIf { it.peer === peer && it.catalog.digest.contentEquals(digest) }?.catalog
        if (digest.isNotEmpty() && matched == null) return false
        if (matched != null && matched.byType.keys.any { matched.definition(it) == null }) return false
        StockTypes.agreedMods = matched
        return true
    }

    fun clearHost() {
        host = null
        StockTypes.agreedMods = null
    }

    private fun clear() {
        clearHost()
        guest = null
    }

    private fun readyOrOffer(
        network: NetworkEngine,
        checking: Host,
        peer: Connection,
        failIfUnsupported: Boolean,
    ): Boolean {
        when (checking.decisions[peer]) {
            true -> return true
            false -> error(AoiText.text("veil.nativeRoom.modCatalogRejected", peer.player?.name.orEmpty()))
            null -> Unit
        }
        val supported = RwppRoomProtocol.eligiblePeer(network, peer) && net.supportsPayload(peer, offer)
        if (!supported) {
            if (failIfUnsupported) error(AoiText.text("veil.nativeRoom.syncNotReady"))
            return false
        }
        val now = System.nanoTime()
        val previous = checking.offeredAtNanos[peer]
        if (previous == null || now - previous >= OFFER_RETRY_NANOS) {
            checking.offeredAtNanos[peer] = now
            try {
                // Ensure the guest receives current room options ahead of the catalog digest.
                runCatching { RwppRoomProtocol.onPeerPayload(peer, force = previous == null) }
                net.sendPayloadToClient(peer, offer, checking.catalog.digest)
            } catch (failure: Exception) {
                if (previous == null) checking.offeredAtNanos.remove(peer)
                throw failure
            }
        }
        return false
    }

    private fun receiveOffer(peer: Connection?, digest: ByteArray) {
        if (peer == null || digest.size != DIGEST_BYTES) return
        GameScope.launch {
            val network = GameEngine.getInstance()?.networkEngine ?: return@launch
            if (network.isServer || network.clientConnection !== peer) return@launch
            val catalog = runCatching {
                val networkMods = CustomUnitMetadata.pendingNetworkUnits.orEmpty()
                    .filterIsInstance<CustomUnitMetadata>().filter { it.mod != null }
                StockTypes.catalog(networkMods)?.takeIf { it.digest.contentEquals(digest) }
                    ?: StockTypes.catalog(StockTypes.currentMods())?.takeIf { it.digest.contentEquals(digest) }
            }.getOrNull()
            guest = catalog?.let { Guest(peer, it) }
            net.sendPayloadToServer(ack, digest + byteArrayOf(if (catalog == null) 0 else 1))
        }
    }

    private fun receiveAck(peer: Connection?, bytes: ByteArray) {
        val checking = host ?: return
        if (peer == null || bytes.size != DIGEST_BYTES + 1 || bytes.last() !in 0..1 || !checking.offeredAtNanos.containsKey(peer)) return
        if (bytes.copyOf(DIGEST_BYTES).contentEquals(checking.catalog.digest)) {
            checking.decisions.putIfAbsent(peer, bytes.last() == 1.toByte())
        }
    }

    private fun aoiEnabled() = appKoin.get<Game>().gameRoom.rwppOptions.value.aoiEnabled
}
