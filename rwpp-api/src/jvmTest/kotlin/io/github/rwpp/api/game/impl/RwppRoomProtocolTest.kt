package io.github.rwpp.api.game.impl

import io.github.rwpp.api.game.RwppRoomOptions
import io.github.rwpp.api.game.RwppRoomRules
import io.github.rwpp.api.game.map.MapEdges
import kotlin.test.*

class RwppRoomProtocolTest {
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
        assertEquals(RwppRoomHello.MISSING, RwppRoomHello.parse(original))
        val encoded = RwppRoomHello.append(original)
        assertContentEquals(original, encoded.copyOfRange(0, original.size))
        assertSame(encoded, RwppRoomHello.append(encoded))
        assertEquals(RwppRoomHello.VERSION, RwppRoomHello.parse(encoded))
    }

    @Test
    fun detectsMissingAndIncompatibleVersions() {
        val encoded = RwppRoomHello.append(byteArrayOf(12))
        encoded[1] = 99
        assertEquals(99, RwppRoomHello.parse(encoded))
        assertEquals(RwppRoomHello.MISSING, RwppRoomHello.parse(encoded.copyOf(encoded.size - 1)))
        assertFailsWith<IllegalArgumentException> { RwppRoomOptions(aoiEnabled = true) }
    }
}
