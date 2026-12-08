package io.github.rwpp.ui

import androidx.compose.ui.graphics.Color
import io.github.rwpp.game.playerColorOverrideSelection
import io.github.rwpp.game.room.formatRoomMaxPlayerCount
import io.github.rwpp.game.room.normalizeRoomMaxPlayerCount
import io.github.rwpp.game.room.joinServerAddressInput
import io.github.rwpp.game.room.roomNetworkAddresses
import io.github.rwpp.api.ui.color.playerNameColor
import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertEquals

class RoomJoinConfigurationRegressionTest {
    @Test
    fun pastedIpv6DoesNotLoseTheAddressAtTheNewline() {
        val full = "[2001:db8:aaaa:bbbb:cccc:dddd:eeee:ffff]:65535"
        assertEquals(full, joinServerAddressInput(full))
        assertEquals(full, joinServerAddressInput("\r\n  $full\r\n"))
        assertEquals("2001:db8::", joinServerAddressInput("2001:db8::"))
    }

    @Test
    fun roomStatusFormatsIpv4AndIpv6AsPasteReadyEndpoints() {
        val addresses = listOf("192.0.2.10", "2606:4700::50", "fe80::1%3", "fd00::2", "::1", "2001:db8::3")
            .map(InetAddress::getByName)
        val status = roomNetworkAddresses(true, addresses, 6123)
        assertEquals(listOf("192.0.2.10:6123"), status.ipv4)
        assertEquals(listOf("[2606:4700:0:0:0:0:0:50]:6123"), status.ipv6)
    }

    @Test
    fun roomStatusPrioritizesThePublishedEndpointWhileItMatchesTheHost() {
        val previous = InetAddress.getByName("2606:4700::50")
        val current = InetAddress.getByName("240e:100::50")
        val currentEndpoint = "[240e:100:0:0:0:0:0:50]:6123"
        val published = "[2606:4700::50]:6123"

        assertEquals(listOf(published, currentEndpoint),
            roomNetworkAddresses(true, listOf(current, previous), 6123, published).ipv6)
        assertEquals(listOf(currentEndpoint),
            roomNetworkAddresses(true, listOf(current), 6123, published).ipv6)
        assertEquals(listOf(currentEndpoint, "[2606:4700:0:0:0:0:0:50]:6123"),
            roomNetworkAddresses(true, listOf(current, previous), 6123, "[2606:4700::50]:5123").ipv6)
    }

    @Test
    fun playerColorDropdownUsesTheNativeOverrideIndex() {
        assertEquals(-1, playerColorOverrideSelection(null))
        assertEquals(4, playerColorOverrideSelection(4))
    }

    @Test
    fun playerNameIsWhiteUntilAColorIsExplicitlySet() {
        assertEquals(Color.White, playerNameColor(null, Color.Black, Color.White))
        assertEquals(Color.White, playerNameColor(null, Color.White, Color.Black))
        val red = 0xffed3e3e.toInt()
        assertEquals(Color(red), playerNameColor(red, Color.Black, Color.White))
    }

    @Test
    fun maxPlayerCountAlwaysSnapsAndDisplaysAsAnInteger() {
        assertEquals(12, normalizeRoomMaxPlayerCount(11.7f, currentPlayerCount = 2))
        assertEquals(7, normalizeRoomMaxPlayerCount(2.4f, currentPlayerCount = 7))
        assertEquals(100, normalizeRoomMaxPlayerCount(120f, currentPlayerCount = 2))
        assertEquals("12", formatRoomMaxPlayerCount(12f))
    }
}
