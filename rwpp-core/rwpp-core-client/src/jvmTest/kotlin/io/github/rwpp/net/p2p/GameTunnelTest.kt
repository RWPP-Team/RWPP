/*
 * Copyright 2023-2026 RWPP contributors
 * Use of this source code is governed by the RWPP-Team Shield license.
 */

@file:Suppress("BlockingMethodInNonBlockingContext")
// Blocking socket and file I/O here runs on dedicated Dispatchers.IO workers.

package io.github.rwpp.net.p2p

import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.milliseconds

class GameTunnelTest {
    @Test
    fun bridgesBidirectionalTcpStreamsOverAuthenticatedKcpAndClosesAfterBothEofs() = runBlocking {
        val fixture = openFixture()
        val key = ByteArray(32) { (it * 7 + 3).toByte() }
        val hostTunnel = async(Dispatchers.IO) {
            connectGameTunnel(fixture.hostPath, fixture.hostTcp, host = true, sharedKey = key)
        }
        val guestTunnel = async(Dispatchers.IO) {
            connectGameTunnel(fixture.guestPath, fixture.guestTcp, host = false, sharedKey = key)
        }
        val hostPayload = payload(24 * 1024 + 73, 11)
        val guestPayload = payload(17 * 1024 + 29, 37)

        try {
            val atHost = async(Dispatchers.IO) { readExactly(fixture.hostApp, guestPayload.size) }
            val atGuest = async(Dispatchers.IO) { readExactly(fixture.guestApp, hostPayload.size) }
            withContext(Dispatchers.IO) {
                fixture.hostApp.getOutputStream().write(hostPayload)
                fixture.hostApp.getOutputStream().flush()
                fixture.guestApp.getOutputStream().write(guestPayload)
                fixture.guestApp.getOutputStream().flush()
            }

            withTimeout(10_000.milliseconds) {
                assertContentEquals(guestPayload, atHost.await())
                assertContentEquals(hostPayload, atGuest.await())
            }

            fixture.hostApp.close()
            fixture.guestApp.close()
            withTimeout(5_000.milliseconds) {
                hostTunnel.await()
                guestTunnel.await()
            }
            assertTrue(fixture.hostTcp.isClosed)
            assertTrue(fixture.guestTcp.isClosed)
            assertTrue(fixture.hostPath.socket.isClosed)
            assertTrue(fixture.guestPath.socket.isClosed)
        } finally {
            fixture.close()
            hostTunnel.cancelAndJoin()
            guestTunnel.cancelAndJoin()
        }
    }

    @Test
    fun cancellationClosesBothTunnelSocketsPromptly() = runBlocking {
        val fixture = openFixture()
        val key = ByteArray(32) { (it * 13 + 1).toByte() }
        val hostTunnel = async(Dispatchers.IO) {
            connectGameTunnel(fixture.hostPath, fixture.hostTcp, host = true, sharedKey = key)
        }
        val guestTunnel = async(Dispatchers.IO) {
            connectGameTunnel(fixture.guestPath, fixture.guestTcp, host = false, sharedKey = key)
        }
        try {
            hostTunnel.cancelAndJoin()
            assertTrue(fixture.hostTcp.isClosed)
            assertTrue(fixture.hostPath.socket.isClosed)

            guestTunnel.cancelAndJoin()
            assertTrue(fixture.guestTcp.isClosed)
            assertTrue(fixture.guestPath.socket.isClosed)
        } finally {
            fixture.close()
            hostTunnel.cancelAndJoin()
            guestTunnel.cancelAndJoin()
        }
    }

    private suspend fun openFixture(): TunnelFixture {
        val loopback = InetAddress.getByName("127.0.0.1")
        val hostUdp = DatagramSocket(InetSocketAddress(loopback, 0))
        val guestUdp = DatagramSocket(InetSocketAddress(loopback, 0))
        var hostPair: TcpPair? = null
        var guestPair: TcpPair? = null
        try {
            hostPair = openTcpPair(loopback)
            guestPair = openTcpPair(loopback)
            val hostPath = IcePath(hostUdp, guestUdp.localSocketAddress as InetSocketAddress)
            val guestPath = IcePath(guestUdp, hostUdp.localSocketAddress as InetSocketAddress)
            return TunnelFixture(hostPath, hostPair, guestPath, guestPair)
        } catch (failure: Throwable) {
            hostUdp.close()
            guestUdp.close()
            hostPair?.close()
            guestPair?.close()
            throw failure
        }
    }

    private suspend fun openTcpPair(loopback: InetAddress): TcpPair {
        val listener = ServerSocket().apply { bind(InetSocketAddress(loopback, 0), 1) }
        try {
            val app = withContext(Dispatchers.IO) {
                Socket(loopback, listener.localPort).apply { soTimeout = 10_000 }
            }
            val tunnel = withContext(Dispatchers.IO) { listener.accept() }
            return TcpPair(app, tunnel)
        } finally {
            listener.close()
        }
    }

    private suspend fun readExactly(socket: Socket, byteCount: Int): ByteArray = withContext(Dispatchers.IO) {
        val result = ByteArray(byteCount)
        var offset = 0
        while (offset < result.size) {
            val count = socket.getInputStream().read(result, offset, result.size - offset)
            if (count < 0) throw AssertionError("TCP stream ended after $offset of $byteCount bytes")
            if (count > 0) offset += count
        }
        result
    }

    private fun payload(size: Int, seed: Int): ByteArray = ByteArray(size) { index ->
        (index * 31 + seed).toByte()
    }

    private data class TcpPair(val app: Socket, val tunnel: Socket) : AutoCloseable {
        override fun close() {
            runCatching(app::close)
            runCatching(tunnel::close)
        }
    }

    private data class TunnelFixture(
        val hostPath: IcePath,
        val hostPair: TcpPair,
        val guestPath: IcePath,
        val guestPair: TcpPair,
    ) : AutoCloseable {
        val hostTcp: Socket get() = hostPair.tunnel
        val hostApp: Socket get() = hostPair.app
        val guestTcp: Socket get() = guestPair.tunnel
        val guestApp: Socket get() = guestPair.app

        override fun close() {
            hostPair.close()
            guestPair.close()
            hostPath.socket.close()
            guestPath.socket.close()
        }
    }
}
