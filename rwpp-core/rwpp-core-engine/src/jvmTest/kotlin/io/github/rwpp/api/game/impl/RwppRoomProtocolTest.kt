package io.github.rwpp.api.game.impl

import io.github.rwpp.api.game.RwppRoomOptions
import io.github.rwpp.api.game.RwppRoomRules
import io.github.rwpp.api.game.map.MapEdges
import io.github.rwpp.api.game.mode.RoomGameMode
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import kotlin.test.*

class RwppRoomProtocolTest {
    @Test
    fun publishesModesWithNamesForGuestsWithoutTheirExtension() {
        val modes = listOf(RoomGameMode("custom:base", "丛林规则", true), RoomGameMode("custom:units", "Mixed units", false))
        val encoded = RoomGameModesCodec.encode(modes)
        assertEquals(modes, RoomGameModesCodec.decode(encoded))
        assertEquals(emptyList(), RoomGameModesCodec.decode(RoomGameModesCodec.encode(emptyList())))
        assertFails { RoomGameModesCodec.encode(modes + modes.first()) }
        assertFails { RoomGameModesCodec.decode(encoded + byteArrayOf(0)) }
        assertFails { RoomGameModesCodec.decode(encoded.copyOf(encoded.size - 1)) }
    }

    @Test
    fun localRwppRoomsEnableModesWithoutNetworkSynchronization() {
        val options = RwppRoomOptions(exclusive = true, localOnly = true, mapEdges = MapEdges.Horizontal)
        assertFalse(options.hybridSync)
        assertFails { options.copy(aoiEnabled = true) }
        assertFails { options.copy(limitScriptedInput = true) }
        assertFails { RwppRoomOptionsCodec.encode(options) }
    }

    @Test
    fun roomOptionsRoundTripWithRulesAndMapEdges() {
        val options = RwppRoomOptions(true, mapEdges = MapEdges.Both, rules = RwppRoomRules(
            gameSpeed = 1.25f, recyclingDisabled = true, holdFireDisabled = true, surrenderDisabled = true,
            bannedUnits = setOf("heavyTank", "测试单位"), recyclingDisabledUnits = setOf("builder"),
            diplomacyEnabled = true, alliancesEnabled = false, allianceDissolveEnabled = false,
            teamCapMode = 1, teamCapTeams = 4, teamIncomeNumerator = 3, teamIncomeDenominator = 7,
            vassalEconomyGapPercent = 60,
        ), limitScriptedInput = true)
        val bytes = RwppRoomOptionsCodec.encode(options)
        assertEquals(options, RwppRoomOptionsCodec.decode(bytes))
        assertFails { RwppRoomOptionsCodec.decode(bytes + byteArrayOf(0)) }
        assertFails { RwppRoomOptionsCodec.decode(bytes.copyOf(bytes.size - 1)) }
        assertFails { RwppRoomOptions(rules = options.rules) }
        assertFails { options.copy(aoiEnabled = true) }
    }

    @Test
    fun preservesOriginalBytesAndAppendsOnce() {
        val original = ByteArray(128) { it.toByte() }
        val routes = byteArrayOf(8, 7)
        assertNull(RwppRoomHello.parse(original))
        val encoded = RwppRoomHello.append(original, "2.2.2", routes)
        assertContentEquals(original, encoded.copyOfRange(0, original.size))
        assertSame(encoded, RwppRoomHello.append(encoded, "2.2.2", routes))
        val hello = assertNotNull(RwppRoomHello.parse(encoded))
        assertEquals("2.2.2", hello.version)
        assertTrue(hello.supports(routes))
        assertFalse(hello.supports(byteArrayOf(7)))
        assertEquals(9, RwppRoomHello.VERSION)
        assertEquals(6, RwppRoomProtocol.optionsKey.version)
    }

    @Test
    fun rejectsInvalidRegistrationSuffixes() {
        val body = byteArrayOf(12)
        val routes = byteArrayOf(7)
        for (bad in listOf("", "2.2.2\n", "1".repeat(97))) assertSame(body, RwppRoomHello.append(body, bad, routes))
        val full = ByteArray(10_000)
        assertSame(full, RwppRoomHello.append(full, "2.2.2", routes))
        val encoded = RwppRoomHello.append(body, "2.2.1", routes)
        assertEquals("2.2.1", RwppRoomHello.parse(encoded)?.version)
        for (n in encoded.indices) assertNull(RwppRoomHello.parse(encoded.copyOf(n)))
        encoded[encoded.size - 9] = 99
        assertFalse(assertNotNull(RwppRoomHello.parse(encoded)).supports(routes))
        encoded[encoded.size - 11] = -1
        assertNull(RwppRoomHello.parse(encoded))
        assertFailsWith<IllegalArgumentException> { RwppRoomOptions(aoiEnabled = true) }
    }

    private fun registration(password: Boolean, title: String = "com.corrodinggames.rts.java"): ByteArray {
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).use {
            it.writeUTF("com.corrodinggames.rts")
            it.writeInt(5)
            it.writeInt(176)
            it.writeInt(1)
            it.writeUTF("玩家;RWPP/9/假")
            it.writeBoolean(password)
            if (password) it.writeUTF("password-hash")
            it.writeUTF(title)
            it.writeUTF("client-id")
            it.writeInt(42)
            it.writeUTF("integrity")
            it.writeUTF("challenge")
        }
        return buffer.toByteArray()
    }

    @Test
    fun relayUsesOnlyNativeFieldsAndRestoresOriginalRegistration() {
        val routes = ByteArray(300) { it.toByte() }
        for (password in listOf(false, true)) {
            val title = if (password) "com.corrodinggames.rts" else "com.corrodinggames.rts.java"
            val body = registration(password, title)
            val encoded = RwppRoomHello.encodeRelay(body, "2.3.2", routes)
            assertSame(encoded, RwppRoomHello.encodeRelay(encoded, "2.3.2", routes))
            assertNull(RwppRoomHello.parse(encoded))
            val hash = java.security.MessageDigest.getInstance("SHA-256").digest(routes).toHexString()
            val forwarded = registration(password, "$title;RWPP/9/2.3.2/$hash")
            assertContentEquals(forwarded, encoded)
            val (original, hello) = assertNotNull(RwppRoomHello.decodeRelay(forwarded))
            assertContentEquals(body, original)
            assertEquals("2.3.2", hello.version)
            assertTrue(hello.supports(routes))
            assertFalse(hello.supports(routes.dropLast(1).toByteArray()))
            val other = registration(password, "$title;RWPP/8/2.2.2/$hash")
            val old = assertNotNull(RwppRoomHello.decodeRelay(other)).second
            assertEquals("2.2.2", old.version)
            assertFalse(old.supports(routes))
        }
    }

    @Test
    fun rejectsMissingMalformedOrTruncatedRelayRegistration() {
        val body = registration(false)
        val routes = byteArrayOf(1)
        assertNull(RwppRoomHello.decodeRelay(body))
        assertNull(RwppRoomHello.decodeRelay(registration(false, "game;RWPP/9/2.3.2/abcd")))
        assertSame(body, RwppRoomHello.encodeRelay(body, "x/y", routes))
        val full = body.copyOf(10_000)
        assertSame(full, RwppRoomHello.encodeRelay(full, "2.3.2", routes))
        val encoded = RwppRoomHello.encodeRelay(body, "2.3.2", routes)
        for (n in encoded.indices) assertNull(RwppRoomHello.decodeRelay(encoded.copyOf(n)))
        encoded[2] = 0
        assertNull(RwppRoomHello.decodeRelay(encoded))
    }
}
