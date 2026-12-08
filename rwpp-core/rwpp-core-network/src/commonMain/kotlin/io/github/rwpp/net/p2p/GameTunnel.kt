/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("BlockingMethodInNonBlockingContext", "ArrayInDataClass")
// Blocking socket and file I/O here runs on dedicated Dispatchers.IO workers.

package io.github.rwpp.net.p2p

import io.github.rwpp.api.net.kcp.Kcp
import java.io.IOException
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.GeneralSecurityException
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Duration.Companion.milliseconds

/**
 * Relays the native TCP game stream over an authenticated KCP session on a nominated ICE path.
 * This function owns both sockets and suspends until both TCP halves close, a link fails, or the
 * caller is cancelled. The UDP path must be dedicated to this tunnel after nomination.
 */
suspend fun connectGameTunnel(path: IcePath, tcp: Socket, host: Boolean, sharedKey: ByteArray) {
    require(sharedKey.size == SHARED_KEY_BYTES) { "P2P tunnel key must contain 32 bytes" }
    require(path.remote.port in 1..65_535 && path.remote.address != null) { "ICE path is unresolved" }
    require(!path.socket.isClosed) { "ICE path socket is closed" }
    require(!tcp.isClosed && tcp.isConnected) { "Game TCP socket is not connected" }

    val crypto = TunnelDatagramCrypto(sharedKey, host)
    val kcpMutex = Mutex()
    val wakeTimer = Channel<Unit>(Channel.CONFLATED)
    val sendSpace = Channel<Unit>(Channel.CONFLATED)
    val outbound = Channel<ByteArray>(OUTBOUND_FRAME_CAPACITY)
    val inbound = Channel<TcpWrite>(INBOUND_FRAME_CAPACITY)
    val completed = CompletableDeferred<Unit>()
    val workerFailure = CompletableDeferred<Exception>()
    val localFin = AtomicLong(0)
    val localFinSubmitted = AtomicLong(0)
    val remoteFinSeen = AtomicLong(0)
    val remoteOutputShutdown = AtomicLong(0)
    val lastAuthenticatedReceive = AtomicLong(monotonicMillis())

    val kcp = Kcp(
        conv = conversationId(sharedKey),
        mtu = KCP_MTU,
        sendWindow = KCP_WINDOW,
        receiveWindow = KCP_WINDOW,
        intervalMillis = KCP_INTERVAL_MILLIS,
        maxQueuedBytes = KCP_QUEUE_BYTES,
        ackNoDelay = true,
    ) { datagram ->
        val encrypted = crypto.encrypt(datagram)
        if (encrypted.size > MAX_UDP_DATAGRAM_BYTES) throw IOException("Oversized encrypted P2P datagram")
        path.socket.send(DatagramPacket(encrypted, encrypted.size, path.remote))
    }

    try {
        // The supervisor closes both sockets before waiting for their blocking I/O workers.
        tcp.soTimeout = 0
        path.socket.soTimeout = 0
        tcp.tcpNoDelay = true
        supervisorScope {
            suspend fun reportWorkerFailure(work: suspend () -> Unit) {
                try {
                    work()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    workerFailure.complete(failure)
                }
            }

            suspend fun completeIfDrained() {
                if (localFinSubmitted.get() == 0L || remoteOutputShutdown.get() == 0L) return
                if (kcpMutex.withLock { kcp.pendingSegments == 0 }) completed.complete(Unit)
            }

            val workers = listOf(
                launch(Dispatchers.IO) {
                    reportWorkerFailure { tcpToKcp(tcp.getInputStream(), outbound, localFin) }
                },
                launch(Dispatchers.IO) {
                    reportWorkerFailure {
                        kcpToTcp(path.socket, path.remote, inbound, outbound, kcp, kcpMutex, wakeTimer, sendSpace, crypto,
                            remoteFinSeen, lastAuthenticatedReceive, completed, ::completeIfDrained)
                    }
                },
                launch(Dispatchers.IO) {
                    reportWorkerFailure { tcpWriter(tcp, inbound, remoteOutputShutdown, ::completeIfDrained) }
                },
                launch {
                    reportWorkerFailure { kcpTimer(kcp, kcpMutex, wakeTimer) }
                },
                launch {
                    reportWorkerFailure { keepalive(outbound, localFin, remoteFinSeen, lastAuthenticatedReceive) }
                },
                launch { reportWorkerFailure { idleMonitor(lastAuthenticatedReceive) } },
                launch(Dispatchers.IO) {
                    reportWorkerFailure {
                        kcpWriter(outbound, kcp, kcpMutex, wakeTimer, sendSpace, localFinSubmitted, ::completeIfDrained)
                    }
                },
            )
            try {
                select {
                    completed.onAwait { }
                    workerFailure.onAwait { throw it }
                }
            } finally {
                // Closing before joining releases blocking TCP writes/reads and UDP receives.
                runCatching { tcp.close() }
                runCatching { path.socket.close() }
                workers.forEach { it.cancel() }
                outbound.close()
                inbound.close()
                workers.forEach { it.cancelAndJoin() }
            }
        }
    } finally {
        runCatching { tcp.close() }
        runCatching { path.socket.close() }
        outbound.close()
        inbound.close()
        wakeTimer.close()
        sendSpace.close()
    }
}

private suspend fun tcpToKcp(
    input: InputStream,
    outbound: Channel<ByteArray>,
    localFin: AtomicLong,
) {
    val buffer = ByteArray(TCP_DATA_BYTES)
    while (currentCoroutineContext().isActive) {
        val count = input.read(buffer)
        if (count < 0) {
            outbound.send(byteArrayOf(FRAME_FIN))
            localFin.set(1)
            return
        }
        if (count == 0) continue
        val frame = ByteArray(count + 1)
        frame[0] = FRAME_DATA
        buffer.copyInto(frame, destinationOffset = 1, startIndex = 0, endIndex = count)
        outbound.send(frame)
    }
}

private suspend fun kcpWriter(
    outbound: Channel<ByteArray>,
    kcp: Kcp,
    mutex: Mutex,
    wakeTimer: Channel<Unit>,
    sendSpace: Channel<Unit>,
    localFinSubmitted: AtomicLong,
    completeIfDrained: suspend () -> Unit,
) {
    for (frame in outbound) {
        while (currentCoroutineContext().isActive) {
            val accepted = mutex.withLock {
                if (kcp.isDead) throw IOException("P2P KCP session is dead")
                val idle = !kcp.needsTimer
                val queued = kcp.send(frame)
                if (queued && idle) wakeTimer.trySend(Unit)
                queued
            }
            if (accepted) {
                if (frame[0] == FRAME_FIN) localFinSubmitted.set(1)
                completeIfDrained()
                break
            }
            sendSpace.receive()
        }
    }
}

private suspend fun kcpToTcp(
    udp: DatagramSocket,
    remote: InetSocketAddress,
    inbound: Channel<TcpWrite>,
    outbound: Channel<ByteArray>,
    kcp: Kcp,
    mutex: Mutex,
    wakeTimer: Channel<Unit>,
    sendSpace: Channel<Unit>,
    crypto: TunnelDatagramCrypto,
    remoteFinSeen: AtomicLong,
    lastAuthenticatedReceive: AtomicLong,
    completed: CompletableDeferred<Unit>,
    completeIfDrained: suspend () -> Unit,
) {
    val buffer = ByteArray(MAX_UDP_DATAGRAM_BYTES + 1)
    val packet = DatagramPacket(buffer, buffer.size)
    while (currentCoroutineContext().isActive && !completed.isCompleted) {
        packet.length = buffer.size
        try {
            udp.receive(packet)
        } catch (_: SocketTimeoutException) {
            continue
        } catch (failure: SocketException) {
            currentCoroutineContext().ensureActive()
            throw failure
        }
        if (packet.length !in MIN_UDP_DATAGRAM_BYTES..MAX_UDP_DATAGRAM_BYTES) continue
        if (packet.port != remote.port || packet.address != remote.address) continue
        val plaintext = crypto.decrypt(packet.data, packet.offset, packet.length) ?: continue

        val frames = mutex.withLock {
            val idle = !kcp.needsTimer
            val pending = kcp.pendingSegments
            val now = monotonicMillis32()
            if (!kcp.input(plaintext, now)) return@withLock null
            if (kcp.pendingSegments < pending) sendSpace.trySend(Unit)
            kcp.update(now)
            if (kcp.isDead) throw IOException("P2P KCP session is dead")
            val received = ArrayList<ByteArray>()
            while (true) received.add(kcp.receive() ?: break)
            if (idle && kcp.needsTimer) wakeTimer.trySend(Unit)
            received
        } ?: continue
        lastAuthenticatedReceive.set(monotonicMillis())

        for (frame in frames) {
            if (frame.isEmpty()) throw IOException("Empty P2P tunnel frame")
            when (frame[0]) {
                FRAME_DATA -> {
                    if (frame.size !in 2..(TCP_DATA_BYTES + 1) || remoteFinSeen.get() != 0L) {
                        throw IOException("Invalid or post-FIN P2P data frame")
                    }
                    inbound.send(TcpWrite.Data(frame))
                }

                FRAME_PING -> {
                    if (frame.size != 1) throw IOException("Invalid P2P keepalive frame")
                    outbound.send(byteArrayOf(FRAME_PONG))
                }

                FRAME_PONG -> if (frame.size != 1) throw IOException("Invalid P2P keepalive response")

                FRAME_FIN -> {
                    if (frame.size != 1 || !remoteFinSeen.compareAndSet(0, 1)) {
                        throw IOException("Invalid or duplicate P2P FIN frame")
                    }
                    inbound.send(TcpWrite.HalfClose)
                }

                else -> throw IOException("Unknown P2P tunnel frame type")
            }
        }
        completeIfDrained()
    }
}

private suspend fun tcpWriter(
    tcp: Socket,
    inbound: Channel<TcpWrite>,
    remoteOutputShutdown: AtomicLong,
    completeIfDrained: suspend () -> Unit,
) {
    val output = tcp.getOutputStream()
    for (frame in inbound) {
        when (frame) {
            is TcpWrite.Data -> output.write(frame.bytes, 1, frame.bytes.size - 1)

            TcpWrite.HalfClose -> {
                if (!tcp.isOutputShutdown) tcp.shutdownOutput()
                remoteOutputShutdown.set(1)
                completeIfDrained()
            }
        }
    }
}

private suspend fun kcpTimer(kcp: Kcp, mutex: Mutex, wakeTimer: Channel<Unit>) {
    while (currentCoroutineContext().isActive) {
        val active = mutex.withLock {
            if (kcp.needsTimer) kcp.update(monotonicMillis32())
            if (kcp.isDead) throw IOException("P2P KCP session is dead")
            kcp.needsTimer
        }
        if (active) delay(KCP_INTERVAL_MILLIS.milliseconds) else wakeTimer.receive()
    }
}

private suspend fun keepalive(
    outbound: Channel<ByteArray>,
    localFin: AtomicLong,
    remoteFinSeen: AtomicLong,
    lastAuthenticatedReceive: AtomicLong,
) {
    while (localFin.get() == 0L && remoteFinSeen.get() == 0L) {
        val remaining = KEEPALIVE_INTERVAL_MILLIS - (monotonicMillis() - lastAuthenticatedReceive.get())
        if (remaining > 0L) {
            delay(remaining.milliseconds)
        } else {
            outbound.send(byteArrayOf(FRAME_PING))
            delay(KEEPALIVE_INTERVAL_MILLIS.milliseconds)
        }
    }
}

private suspend fun idleMonitor(lastAuthenticatedReceive: AtomicLong) {
    while (currentCoroutineContext().isActive) {
        val remaining = IDLE_TIMEOUT_MILLIS - (monotonicMillis() - lastAuthenticatedReceive.get())
        if (remaining <= 0L) throw SocketTimeoutException("P2P game tunnel idle timeout")
        delay(remaining.milliseconds)
    }
}

private sealed interface TcpWrite {
    data class Data(val bytes: ByteArray) : TcpWrite
    data object HalfClose : TcpWrite
}

class TunnelDatagramCrypto(sharedKey: ByteArray, host: Boolean) {
    private val key = SecretKeySpec(sharedKey, "AES")
    private val localDomain = if (host) HOST_DOMAIN else GUEST_DOMAIN
    private val remoteDomain = if (host) GUEST_DOMAIN else HOST_DOMAIN
    // KCP serializes output. A separate receiver reads a reusable UDP buffer.
    private val encryptor = Cipher.getInstance("AES/GCM/NoPadding")
    private val decryptor = Cipher.getInstance("AES/GCM/NoPadding")
    private var sendCounter = 0L
    private var highestReceived = -1L
    private val receivedCounters = LongArray(REPLAY_WINDOW_SIZE) { -1L }

    fun encrypt(plaintext: ByteArray): ByteArray {
        val counter = sendCounter++
        if (counter < 0) throw IOException("P2P nonce counter exhausted")
        val wire = ByteArray(WIRE_HEADER_BYTES + plaintext.size + GCM_TAG_BYTES)
        ByteBuffer.wrap(wire).put(WIRE_VERSION).putInt(localDomain).putLong(counter)
        initialize(encryptor, Cipher.ENCRYPT_MODE, wire, 0)
        encryptor.doFinal(plaintext, 0, plaintext.size, wire, WIRE_HEADER_BYTES)
        return wire
    }

    fun decrypt(wire: ByteArray, offset: Int, length: Int): ByteArray? {
        if (length !in MIN_UDP_DATAGRAM_BYTES..MAX_UDP_DATAGRAM_BYTES ||
            offset < 0 || offset > wire.size - length || wire[offset] != WIRE_VERSION) return null
        val header = ByteBuffer.wrap(wire, offset + 1, GCM_NONCE_BYTES)
        if (header.int != remoteDomain) return null
        val counter = header.long
        if (counter < 0 || highestReceived - counter >= REPLAY_WINDOW_SIZE) return null
        val slot = (counter % REPLAY_WINDOW_SIZE).toInt()
        if (receivedCounters[slot] == counter) return null

        initialize(decryptor, Cipher.DECRYPT_MODE, wire, offset)
        val plaintext = try {
            decryptor.doFinal(wire, offset + WIRE_HEADER_BYTES, length - WIRE_HEADER_BYTES)
        } catch (_: AEADBadTagException) {
            return null
        }
        // Only authenticated counters may evict a slot, including after a large gap.
        receivedCounters[slot] = counter
        highestReceived = maxOf(highestReceived, counter)
        return plaintext
    }

    private fun initialize(cipher: Cipher, mode: Int, wire: ByteArray, offset: Int) {
        try {
            cipher.init(mode, key, GCMParameterSpec(GCM_TAG_BITS, wire, offset + 1, GCM_NONCE_BYTES))
            cipher.updateAAD(wire, offset, WIRE_HEADER_BYTES)
        } catch (failure: GeneralSecurityException) {
            throw IOException("Could not initialize AES-GCM for P2P tunnel", failure)
        }
    }
}

private fun conversationId(sharedKey: ByteArray): Int = ByteBuffer.wrap(sharedKey, 0, Int.SIZE_BYTES)
    .order(ByteOrder.LITTLE_ENDIAN).int

private fun monotonicMillis(): Long = System.nanoTime() / 1_000_000L
private fun monotonicMillis32(): Int = monotonicMillis().toInt()

private const val SHARED_KEY_BYTES = 32
private const val GCM_NONCE_BYTES = 12
private const val GCM_TAG_BITS = 128
private const val GCM_TAG_BYTES = GCM_TAG_BITS / 8
private const val WIRE_HEADER_BYTES = 1 + GCM_NONCE_BYTES
private const val MIN_UDP_DATAGRAM_BYTES = WIRE_HEADER_BYTES + GCM_TAG_BYTES + Kcp.HEADER_SIZE
private const val MAX_UDP_DATAGRAM_BYTES = 1_200
private const val WIRE_VERSION: Byte = 1
private const val HOST_DOMAIN = 0x52575048 // RWPH
private const val GUEST_DOMAIN = 0x52575047 // RWPG
private const val KCP_MTU = MAX_UDP_DATAGRAM_BYTES - WIRE_HEADER_BYTES - GCM_TAG_BYTES
private const val KCP_WINDOW = 128
private const val KCP_INTERVAL_MILLIS = 10
private const val KCP_QUEUE_BYTES = 512 * 1024
private const val TCP_DATA_BYTES = KCP_MTU - Kcp.HEADER_SIZE - 1
private const val OUTBOUND_FRAME_CAPACITY = 64
private const val INBOUND_FRAME_CAPACITY = 64
private const val KEEPALIVE_INTERVAL_MILLIS = 15_000L
private const val IDLE_TIMEOUT_MILLIS = 60_000L
private const val REPLAY_WINDOW_SIZE = 256
private const val FRAME_DATA: Byte = 1
private const val FRAME_PING: Byte = 2
private const val FRAME_PONG: Byte = 3
private const val FRAME_FIN: Byte = 4
