package io.github.rwpp.api.net

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertFalse
import kotlin.test.assertNull

class ServerAddressTest {
    @Test
    fun recognizesRcnRoomIdsInIndentedRelayBanners() {
        val banner = listOf(
            "{{RELAY-CN}} Room ID : R33795",
            "为了避免造成误解, 房间在列表的状态请参考聊天栏 ! 此处不再显示",
            "RELAY-CN Node: ZhenJiang-BGP QQ公告群: 1021856166 / 1047021031",
        ).joinToString("\n") { " ".repeat(16) + it }

        assertEquals("R33795", rcnRoomCode(banner))
        assertEquals("R33795", rcnRoomCode(banner.replace("\n", "\r\n")))
        assertEquals("R33795", rcnRoomCode("R33795"))
        assertNull(rcnRoomCode(null))
        assertNull(rcnRoomCode("{{RELAY-CN}} Room ID : Rnewupp10"))
    }

    @Test
    fun relayBannerWhitespaceDoesNotRelaxRoomCodeValidation() {
        for (code in listOf("R1", "S33795", "R1234567890")) {
            for (indent in listOf("", " ".repeat(16), "\t \t")) {
                for (newline in listOf("\n", "\r\n")) {
                    val banner = "Relay welcome$newline${indent}{{RELAY-CN}} Room ID\t:\t$code \t$newline" +
                        "${indent}RELAY-CN Node: test"
                    assertEquals(code, rcnRoomCode(banner))
                }
            }
        }
        for (invalid in listOf("R", "Rnewp10", "Rmodp10", "R12345678901", "R123suffix", "R123 extra")) {
            assertNull(rcnRoomCode("  {{RELAY-CN}} Room ID : $invalid\r\n"))
        }
        assertNull(rcnRoomCode("player: {{RELAY-CN}} Room ID : R123"))
        assertNull(rcnRoomCode("  {{RELAY-CN}} Room ID : \nR123"))
    }

    @Test
    fun recognizesRcnJoinAndAllocationQueriesWithoutTreatingDirectOrScnAsRcn() {
        for (query in listOf("R12345", "Rnewp10", "Rnewupp12", "rmodp20")) assertTrue(isRcnRoomQuery(query))
        for (query in listOf(null, "", "Snewp10", "relay-key", "Rnewp", "r.example.com")) assertFalse(isRcnRoomQuery(query))
        assertTrue(isRcnJoinAddress("[TCP]r.relay.corrodinggames.com/Rmodp10"))
        assertFalse(isRcnJoinAddress("127.0.0.1:5123"))
    }

    @Test
    fun theHostingProcessRecognizesOnlyItsOwnSocketEndpoint() {
        assertTrue(targetsLocalListener("[0:0:0:0:0:0:0:1]:6123", 6123))
        assertTrue(targetsLocalListener("127.0.0.1:6123", 6123))
        assertFalse(targetsLocalListener("[::1]:6124", 6123))
        assertFalse(targetsLocalListener("[2001:db8::1]:6123", 6123))
        assertFalse(targetsLocalListener("[::1]:6123/relay", 6123))
    }

    @Test
    fun ipv6LiteralsKeepEverySegmentAndUseTheDefaultPortWhenBare() {
        assertEquals("[2001:db8::abcd]:5123", nativeServerAddress("2001:db8::abcd"))
        assertEquals("[2001:db8::]:5123", nativeServerAddress("[2001:db8::]"))
        assertEquals("[2001:db8::5123]:5123", nativeServerAddress("2001:db8::5123"))
        assertEquals("[2001:db8:0:0:0:0:0:1]:65535", nativeServerAddress("[2001:db8:0:0:0:0:0:1]:65535"))
        assertEquals("[TCP][fe80::1%7]:6123/relay-key", nativeServerAddress("[TCP][fe80::1%7]:6123/relay-key"))
    }

    @Test
    fun directAndRoomListServerEndpointsKeepTheirExistingFormats() {
        assertEquals("127.0.0.1:6123", nativeServerAddress(" 127.0.0.1:6123 "))
        assertEquals("example.com:6123/query", nativeServerAddress("example.com:6123/query"))
        assertEquals("get|some-id|1|false|5123", nativeServerAddress("get|some-id|1|false|5123"))
        assertEquals(ServerEndpoint("fe80::1%7", 6123), parseServerEndpoint("[fe80::1%7]:6123"))
        assertEquals(ServerEndpoint("2001:db8::1", 5123), parseServerEndpoint("2001:db8::1"))
        assertEquals(ServerEndpoint("server.example", 6123), parseServerEndpoint("server.example:6123"))
        assertEquals("[2001:db8::1]:6123", RoomDescription("room", netWorkAddress = "2001:db8::1", port = 6123).addressProvider())
    }
}
