package io.github.rwpp.net.p2p

import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertNull

class GameTunnelCryptoTest {
    private val key = ByteArray(32) { it.toByte() }
    private val payload = ByteArray(24) { (it + 1).toByte() }

    @Test
    fun preservesV1WireFormatAndReceivesFromSocketBufferSlice() {
        val host = TunnelDatagramCrypto(key, host = true)
        val guest = TunnelDatagramCrypto(key, host = false)
        val nonce = ByteBuffer.allocate(12).put("RWPH".encodeToByteArray()).putLong(0L).array()
        val header = byteArrayOf(1) + nonce
        val legacy = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            updateAAD(header)
        }
        val expected = header + legacy.doFinal(payload)
        assertContentEquals(expected, host.encrypt(payload))
        val buffer = ByteArray(5) + expected + ByteArray(11)
        assertNull(host.decrypt(buffer, 5, expected.size))
        assertContentEquals(payload, guest.decrypt(buffer, 5, expected.size))
        assertNull(guest.decrypt(buffer, 5, expected.size))
    }

    @Test
    fun forgedOrOutOfOrderPacketsCannotEvictUnseenCounters() {
        val host = TunnelDatagramCrypto(key, host = true)
        val guest = TunnelDatagramCrypto(key, host = false)
        val packets = List(258) { host.encrypt(payload) }
        fun receive(bytes: ByteArray) = guest.decrypt(bytes, 0, bytes.size)
        val forged = packets.last().copyOf()
        ByteBuffer.wrap(forged).putLong(5, Long.MAX_VALUE)
        assertNull(receive(forged))
        assertContentEquals(payload, receive(packets[0]))
        assertContentEquals(payload, receive(packets[257]))
        assertNull(receive(packets[1])) // 256 behind the highest authenticated counter
        assertContentEquals(payload, receive(packets[2]))
        assertNull(receive(packets[2]))
    }
}
