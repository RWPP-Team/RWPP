/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.api.aoi.core

import io.github.rwpp.api.aoi.api.i18n.AoiText
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.security.SecureRandom

data class PublicAdmission(val handshake: ServerHandshake, val name: String)
data class PublicWelcome(val playerId: Int, val team: Int, val channel: SecureChannel, val credential: PlayerCredential)

/** Ephemeral session keys need no player files. Slots and permissions always come from the server. */
object PublicHandshake {
    private const val HELLO = 4
    private const val WELCOME = 5

    /** SubjectPublicKeyInfo for an X25519 key: a fixed 12-byte prefix, then the coordinate. */
    private val PUBLIC_KEY_PREFIX = byteArrayOf(
        0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x6e, 0x03, 0x21, 0x00,
    )
    private const val PUBLIC_KEY_LENGTH = 44
    private val random = SecureRandom()

    fun rejection(message: String): ByteArray = ByteArrayOutputStream().also { buffer ->
        DataOutputStream(buffer).use {
            require(message.toByteArray().size <= 512)
            it.writeInt(Handshake.MAGIC)
            it.writeByte(Handshake.VERSION.toInt())
            it.writeByte(6)
            it.writeUTF(message)
        }
    }.toByteArray()
    fun rejectionMessage(bytes: ByteArray): String? {
        if (bytes.size < 8 || bytes[5] != 6.toByte()) return null
        return DataInputStream(ByteArrayInputStream(bytes)).use {
            require(
                it.readInt() == Handshake.MAGIC && it.readByte() == Handshake.VERSION && it.readByte() == 6.toByte(),
            )
            it.readUTF().also { message -> require(message.toByteArray().size <= 512 && it.available() == 0) }
        }
    }

    class Client(name: String) {
        private val secret = X25519.privateKey(random)
        val login = packet(HELLO, encoded(X25519.publicKey(secret)), name)

        fun finish(bytes: ByteArray): PublicWelcome {
            val input = DataInputStream(ByteArrayInputStream(bytes))
            val publicKey = readHeader(input, WELCOME)
            val headerLength = bytes.size - input.available()
            val header = bytes.copyOfRange(0, headerLength)
            val channel = derive(secret, publicKey, login, header, server = false)
            val assignment = channel.open(ByteArray(input.available()).also(input::readFully))
            require(assignment.size == 40)
            val values = DataInputStream(ByteArrayInputStream(assignment))
            val player = values.readInt()
            val team = values.readInt()
            val key = ByteArray(32).also(values::readFully)
            return PublicWelcome(player, team, channel, PlayerCredential(player, team, key)).also {
                require(it.playerId >= 0 && it.team >= 0)
            }
        }
    }

    fun accept(bytes: ByteArray, slot: Int, team: Int = slot): PublicAdmission {
        require(slot in 0..99 && team in 0..99 && bytes.size <= 256)
        val input = DataInputStream(ByteArrayInputStream(bytes))
        val publicKey = readHeader(input, HELLO)
        val name = input.readUTF()
        validateName(name)
        require(input.available() == 0)
        val secret = X25519.privateKey(random)
        val header = packet(WELCOME, encoded(X25519.publicKey(secret)))
        val channel = derive(secret, publicKey, bytes, header, server = true)
        val credential = PlayerCredential(slot, team, ByteArray(32).also(random::nextBytes))
        val assignment = ByteArrayOutputStream().also { buffer ->
            DataOutputStream(buffer).use {
                it.writeInt(slot)
                it.writeInt(team)
                it.write(credential.key)
            }
        }.toByteArray()
        // The following encrypted Ping proves possession of this fresh key before slot ownership is granted.
        return PublicAdmission(ServerHandshake(credential, header + channel.seal(assignment), channel), name)
    }

    private fun packet(kind: Int, publicKey: ByteArray, name: String? = null): ByteArray {
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).use {
            it.writeInt(Handshake.MAGIC)
            it.writeByte(Handshake.VERSION.toInt())
            it.writeByte(kind)
            it.write(ByteArray(32).also(random::nextBytes))
            it.writeShort(publicKey.size)
            it.write(publicKey)
            if (name != null) {
                validateName(name)
                it.writeUTF(name)
            }
        }
        return buffer.toByteArray()
    }

    private fun validateName(name: String) {
        require(name.isNotBlank() && name.toByteArray(Charsets.UTF_8).size <= 64 && name.none(Char::isISOControl))
    }

    private fun readHeader(input: DataInputStream, kind: Int): ByteArray {
        require(input.readInt() == Handshake.MAGIC && input.readByte() == Handshake.VERSION)
        require(input.readUnsignedByte() == kind)
        input.readFully(ByteArray(32))
        val length = input.readUnsignedShort()
        require(length == PUBLIC_KEY_LENGTH && length <= input.available()) {
            AoiText.text("veil.publichandshake.7a7ebb71")
        }
        return ByteArray(length).also(input::readFully)
    }

    private fun encoded(publicKey: ByteArray): ByteArray = PUBLIC_KEY_PREFIX + publicKey

    private fun decode(encoded: ByteArray): ByteArray {
        require(
            encoded.size == PUBLIC_KEY_LENGTH &&
                encoded.copyOfRange(0, PUBLIC_KEY_PREFIX.size).contentEquals(PUBLIC_KEY_PREFIX),
        ) { AoiText.text("veil.publichandshake.7a7ebb71") }
        return encoded.copyOfRange(PUBLIC_KEY_PREFIX.size, encoded.size)
    }

    private fun derive(
        privateKey: ByteArray,
        publicKey: ByteArray,
        login: ByteArray,
        welcome: ByteArray,
        server: Boolean,
    ): SecureChannel {
        val digest = MessageDigest.getInstance("SHA-256")
        return Handshake.derive(
            X25519.sharedSecret(privateKey, decode(publicKey)),
            digest.digest(login),
            digest.digest(welcome),
            server,
        )
    }
}
