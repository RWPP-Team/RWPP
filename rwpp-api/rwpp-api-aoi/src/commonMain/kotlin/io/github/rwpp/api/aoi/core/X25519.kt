/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

package io.github.rwpp.api.aoi.core

import java.math.BigInteger
import java.security.SecureRandom

/**
 * X25519 key agreement as RFC 7748 defines it, computed without a provider.
 *
 * Android's only provider is Conscrypt, and it answers for EC but not for XDH: asking it for a
 * X25519 key pair raises `NoSuchAlgorithmException`. The scalar multiplication therefore happens
 * here. The wire format is untouched, still a 44-byte SubjectPublicKeyInfo wrapping the 32-byte
 * little-endian coordinate, and the shared secret is the same little-endian coordinate the platform
 * computes, so an installation that still uses the platform agrees with this one byte for byte.
 */
internal object X25519 {
    private val FIELD = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))

    /** (A - 2) / 4 for curve25519, as the ladder formula names it. */
    private val A24 = BigInteger.valueOf(121665)

    private const val LADDER_BITS = 254

    /** @return a fresh 32-byte private scalar, left unclamped as the platform leaves it */
    fun privateKey(random: SecureRandom): ByteArray = ByteArray(32).also(random::nextBytes)

    /** @return the base point multiple, as the 32-byte little-endian coordinate */
    fun publicKey(privateKey: ByteArray): ByteArray {
        val base = ByteArray(32)
        base[0] = 9
        return scalarMultiply(privateKey, base)
    }

    /** @return the shared coordinate, as the 32-byte little-endian value the platform reports */
    fun sharedSecret(privateKey: ByteArray, publicKey: ByteArray): ByteArray = scalarMultiply(privateKey, publicKey)

    /**
     * The Montgomery ladder over the field, one bit per step.
     *
     * A ladder rather than a plain multiply is what keeps the step count independent of the scalar,
     * which is the only protection a scalar multiplication can offer without constant-time
     * arithmetic.
     */
    private fun scalarMultiply(privateKey: ByteArray, publicKey: ByteArray): ByteArray {
        require(privateKey.size == 32) { "a private scalar is 32 bytes" }
        require(publicKey.size == 32) { "a public key is 32 bytes" }
        val scalar = clamped(privateKey)
        // The top bit of the coordinate is ignored, so two encodings of the same point agree.
        val coordinate = publicKey.copyOf().also { it[31] = (it[31].toInt() and 0x7f).toByte() }
        val base = littleEndian(coordinate)
        var x2 = BigInteger.ONE
        var z2 = BigInteger.ZERO
        var x3 = base
        var z3 = BigInteger.ONE
        var swap = 0
        for (bit in LADDER_BITS downTo 0) {
            val current = if (scalar.testBit(bit)) 1 else 0
            swap = swap xor current
            if (swap == 1) {
                val x = x2
                x2 = x3
                x3 = x
                val z = z2
                z2 = z3
                z3 = z
            }
            swap = current
            val a = x2.add(z2).mod(FIELD)
            val b = x2.subtract(z2).mod(FIELD)
            val c = x3.add(z3).mod(FIELD)
            val d = x3.subtract(z3).mod(FIELD)
            val aa = a.multiply(a).mod(FIELD)
            val bb = b.multiply(b).mod(FIELD)
            val e = aa.subtract(bb).mod(FIELD)
            val da = d.multiply(a).mod(FIELD)
            val cb = c.multiply(b).mod(FIELD)
            x3 = da.add(cb).let { it.multiply(it) }.mod(FIELD)
            z3 = base.multiply(da.subtract(cb).let { it.multiply(it) }).mod(FIELD)
            x2 = aa.multiply(bb).mod(FIELD)
            z2 = e.multiply(aa.add(A24.multiply(e))).mod(FIELD)
        }
        if (swap == 1) {
            x2 = x3
            z2 = z3
        }
        // A public key from a small subgroup drives the denominator to zero; RFC 7748 outputs zero.
        if (z2.signum() == 0) {
            return ByteArray(32)
        }
        return bytes(x2.multiply(z2.modInverse(FIELD)).mod(FIELD))
    }

    /** RFC 7748 clears the three low bits and the top bit, and sets the second highest. */
    private fun clamped(raw: ByteArray): BigInteger {
        val key = raw.copyOf()
        key[0] = (key[0].toInt() and 248).toByte()
        key[31] = (key[31].toInt() and 127 or 64).toByte()
        return littleEndian(key)
    }

    private fun littleEndian(bytes: ByteArray): BigInteger {
        val reversed = ByteArray(bytes.size)
        for (index in bytes.indices) {
            reversed[bytes.lastIndex - index] = bytes[index]
        }
        return BigInteger(1, reversed)
    }

    private fun bytes(value: BigInteger): ByteArray {
        val magnitude = value.toByteArray()
        val output = ByteArray(32)
        for (index in output.indices) {
            val source = magnitude.size - 1 - index
            output[index] = if (source >= 0) magnitude[source] else 0
        }
        return output
    }
}
