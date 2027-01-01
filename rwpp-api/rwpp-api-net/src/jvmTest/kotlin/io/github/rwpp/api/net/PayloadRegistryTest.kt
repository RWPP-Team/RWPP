package io.github.rwpp.api.net

import com.corrodinggames.rts.gameFramework.network.Connection
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PayloadRegistryTest {
    private val key = PayloadKey(
        namespace = "rwpp:test-sync",
        version = 1,
        direction = PacketDirection.SERVER_TO_CLIENT,
        codec = object : PayloadCodec<ByteArray> {
            override fun encode(value: ByteArray): ByteArray = value
            override fun decode(payload: ByteArray): ByteArray = payload
        },
        maxPayloadBytes = 64,
    )

    @Test
    fun admissionAdvertisesOnlyInstalledMandatoryReceivers() {
        val registry = PayloadRegistry()
        val extra = PayloadKey("rwpp:optional", 1, key.direction, key.codec, 64)
        val required = listOf(key)
        kotlin.test.assertNull(registry.registrationCapabilities(required))
        registry.registerType(key)
        kotlin.test.assertNull(registry.registrationCapabilities(required))
        registry.register(key) { _, _ -> }
        val expected = registry.encodeCapabilitiesFrame()
        registry.register(extra) { _, _ -> }
        kotlin.test.assertContentEquals(expected, registry.registrationCapabilities(required))
        kotlin.test.assertContentEquals(registry.encodeCapabilitiesFrame(), registry.registrationCapabilities(listOf(key, extra)))
        val peer = stubConnection().apply { connected = false }
        registry.dispatchEnvelope(expected, peer, PacketDirection.CLIENT_TO_SERVER, true)
        peer.connected = true
        assertTrue(registry.supports(peer, key, true))
        assertFalse(registry.supports(peer, extra, true))
    }

    private fun stubConnection(): Connection {
        val unsafe = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }
            .get(null) as sun.misc.Unsafe
        return (unsafe.allocateInstance(Connection::class.java) as Connection).apply {
            connected = true
        }
    }

    @Test
    fun clientRepliesToHostRenegotiationAfterCooldownWithoutPingPongLoop() {
        val server = PayloadRegistry()
        val client = PayloadRegistry()
        var now = 1_000_000_000L
        server.clockNanos = { now }
        client.clockNanos = { now }

        server.register(key) { _, _ -> }
        client.register(key) { _, _ -> }

        val serverSidePeer = stubConnection()
        val clientSidePeer = stubConnection()

        assertFalse(server.hasRemoteCapabilities(serverSidePeer))
        assertFalse(client.hasRemoteCapabilities(clientSidePeer))

        val serverCaps = server.encodeCapabilitiesFrame()
        val clientCaps = client.encodeCapabilitiesFrame()
        assertTrue(client.isCapabilitiesFrame(serverCaps))
        assertFalse(client.isCapabilitiesFrame(byteArrayOf(0, 1, 2)))

        // First contact: client stores host capabilities and replies immediately.
        assertTrue(
            client.dispatchEnvelope(
                payload = serverCaps,
                connection = clientSidePeer,
                incomingDirection = PacketDirection.SERVER_TO_CLIENT,
                isServer = false,
            ),
        )
        assertTrue(client.hasRemoteCapabilities(clientSidePeer))
        assertTrue(client.supports(clientSidePeer, key, isServer = false))

        // Immediate bounce from host within cooldown must not trigger an infinite ping-pong loop.
        now += 50_000_000L
        assertFalse(
            client.dispatchEnvelope(
                payload = serverCaps,
                connection = clientSidePeer,
                incomingDirection = PacketDirection.SERVER_TO_CLIENT,
                isServer = false,
            ),
        )

        // After cooldown, an explicit host re-negotiation retry receives a fresh client reply so
        // a dropped initial client reply can still recover optional routes.
        now += 1_000_000_000L
        assertTrue(
            client.dispatchEnvelope(
                payload = serverCaps,
                connection = clientSidePeer,
                incomingDirection = PacketDirection.SERVER_TO_CLIENT,
                isServer = false,
            ),
        )

        // Server accepts client reply once and does not loop on repeated client frames.
        assertTrue(
            server.dispatchEnvelope(
                payload = clientCaps,
                connection = serverSidePeer,
                incomingDirection = PacketDirection.CLIENT_TO_SERVER,
                isServer = true,
            ),
        )
        assertTrue(server.hasRemoteCapabilities(serverSidePeer))
        assertTrue(server.supports(serverSidePeer, key, isServer = true))
        server.forgetPeer(serverSidePeer)
        assertFalse(server.hasRemoteCapabilities(serverSidePeer))
        assertFalse(server.supports(serverSidePeer, key, isServer = true))

        // Re-register peer capabilities for remaining assertions.
        assertTrue(
            server.dispatchEnvelope(
                payload = clientCaps,
                connection = serverSidePeer,
                incomingDirection = PacketDirection.CLIENT_TO_SERVER,
                isServer = true,
            ),
        )
        assertTrue(server.supports(serverSidePeer, key, isServer = true))
        now += 2_000_000_000L
        assertFalse(
            server.dispatchEnvelope(
                payload = clientCaps,
                connection = serverSidePeer,
                incomingDirection = PacketDirection.CLIENT_TO_SERVER,
                isServer = true,
            ),
        )

        val dataFrame = server.encodeOutgoing(
            key = key,
            value = byteArrayOf(7, 8),
            connection = serverSidePeer,
            outgoingDirection = PacketDirection.SERVER_TO_CLIENT,
            isServer = true,
        )
        assertFalse(client.isCapabilitiesFrame(dataFrame))
    }
}
