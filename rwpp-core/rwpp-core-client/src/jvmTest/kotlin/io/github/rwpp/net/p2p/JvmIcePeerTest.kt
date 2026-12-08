/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("BlockingMethodInNonBlockingContext")
// Blocking socket and file I/O here runs on dedicated Dispatchers.IO workers.

package io.github.rwpp.net.p2p

import java.io.IOException
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.NetworkInterface
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking

class JvmIcePeerTest {
    @Test
    fun onlyStandardTurnUdpUrlsAreAccepted() {
        assertEquals(TurnUdpEndpoint("relay.example.org", 3478), parseTurnUdpUri("turn:relay.example.org"))
        assertEquals(TurnUdpEndpoint("2001:db8::1", 5349), parseTurnUdpUri("turn:[2001:db8::1]:5349?transport=udp"))
        assertFailsWith<IOException> { parseTurnUdpUri("turn:relay.example.org?transport=tcp") }
        assertFailsWith<IOException> { parseTurnUdpUri("turns:relay.example.org") }
        assertFailsWith<IOException> { parseTurnUdpUri("turn:user@relay.example.org") }
        assertFailsWith<IOException> { parseTurnUdpUri("turn:relay.example.org:") }
    }

    @Test
    fun turnPathCarriesDatagramsUsingOnlyRelayCandidates() = runBlocking {
        val url = System.getenv("RWPP_TEST_TURN_URL") ?: return@runBlocking
        val turn = TurnAccess(url, "rwpp-local-test", "rwpp-local-password")
        openIce4jPeer(true, emptyList(), publicCandidatesOnly = false, turn = turn).use { host ->
            openIce4jPeer(false, emptyList(), publicCandidatesOnly = false, turn = turn).use { guest ->
                assertTrue((host.offer.candidates + guest.offer.candidates).all { it.type == "relay" })
                val hostTask = async { host.nominate(guest.offer) }
                val guestTask = async { guest.nominate(host.offer) }
                val hostPath = hostTask.await()
                val guestPath = guestTask.await()
                assertDatagram(hostPath, guestPath, "relayed host")
                assertDatagram(guestPath, hostPath, "relayed guest")
            }
        }
    }

    @Test
    fun nominatedPathCarriesDatagramsInBothDirections() = runBlocking {
        val localAddress = NetworkInterface.getNetworkInterfaces().asSequence()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.asSequence() }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress }
            ?.hostAddress ?: return@runBlocking
        openIce4jPeer(true, emptyList(), publicCandidatesOnly = false).use { host ->
            openIce4jPeer(false, emptyList(), publicCandidatesOnly = false).use { guest ->
                fun IceOffer.onLocalInterface(): IceOffer {
                    val candidates = candidates.filter { it.address == localAddress }
                    assertTrue(candidates.isNotEmpty(), "ICE must harvest the live IPv4 interface")
                    return copy(candidates = candidates)
                }

                val hostTask = async { host.nominate(guest.offer.onLocalInterface()) }
                val guestTask = async { guest.nominate(host.offer.onLocalInterface()) }
                val hostPath = hostTask.await()
                val guestPath = guestTask.await()

                assertDatagram(hostPath, guestPath, "host")
                assertDatagram(guestPath, hostPath, "guest")
            }
        }
    }

    private fun assertDatagram(sender: IcePath, receiver: IcePath, message: String) {
        val payload = message.encodeToByteArray()
        sender.socket.send(DatagramPacket(payload, payload.size, sender.remote))
        receiver.socket.soTimeout = 2_000
        val received = DatagramPacket(ByteArray(64), 64)
        receiver.socket.receive(received)
        assertContentEquals(payload, received.data.copyOfRange(received.offset, received.offset + received.length))
    }
}
